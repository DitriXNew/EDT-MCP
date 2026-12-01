/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.proxy;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;

import com.google.gson.JsonObject;

/**
 * One discovered EDT-MCP instance, addressed by its port on localhost.
 * <p>
 * Owns the MCP client-side sessions against that instance - one shared by the proxy's own
 * traffic and one per proxy client, all of them a {@link SessionState}: established
 * lazily on first use ({@link #ensureSession()}), cached, and transparently re-established
 * once when the backend reports it stale (HTTP 404 on {@link #forward(String)}).
 * All requests mirror the wire behaviour of the e2e harness client: JSON body and the
 * {@code Mcp-Session-Id} header echoed back verbatim once the backend issues one. The
 * {@code Accept} header defaults to {@code application/json, text/event-stream} for every
 * internal caller (the session handshake, {@link #callToolBlocking}, the fan-out path) since
 * they all parse the response themselves and tolerate either framing; the ROUTED pass-through
 * ({@link #forward(String, String)}) instead forwards the end client's own {@code Accept}
 * header, so the backend answers in the framing that client actually asked for and the
 * byte-for-byte relay stays correct.
 */
public final class Backend
{
    /** MCP protocol version this proxy speaks to its backends. */
    static final String PROTOCOL_VERSION = "2025-11-25"; //$NON-NLS-1$

    private static final String HEADER_SESSION_ID = "Mcp-Session-Id"; //$NON-NLS-1$
    private static final String HEADER_PROTOCOL_VERSION = "MCP-Protocol-Version"; //$NON-NLS-1$
    private static final String CONTENT_TYPE_JSON = "application/json; charset=utf-8"; //$NON-NLS-1$
    private static final String ACCEPT_JSON_AND_SSE = "application/json, text/event-stream"; //$NON-NLS-1$

    /** Health probes must stay cheap: a hung port must not stall a whole registry scan. */
    private static final int HEALTH_TIMEOUT_SECONDS = 2;

    /** The MCP handshake is two tiny requests; it never needs the long per-call budget. */
    private static final int HANDSHAKE_TIMEOUT_SECONDS = 10;

    private final int port;
    private final HttpClient client;
    private final int timeoutSeconds;
    private final URI mcpUri;
    private final URI healthUri;
    private final String authToken;
    private final AtomicLong authenticationRequestSequence = new AtomicLong();
    private final AtomicReference<AuthenticationObservation> authentication =
        new AtomicReference<>(new AuthenticationObservation(0, 0));

    private record AuthenticationObservation(long sequence, int failureStatus)
    {
    }
    private final AtomicLong requestId = new AtomicLong(0);

    /** The prefix of the ids of the proxy's own requests: random per process, so no client id can mean the same. */
    private static final String INTERNAL_ID_PREFIX =
        "edt-mcp-proxy-" + java.util.UUID.randomUUID().toString().substring(0, 8) + "-"; //$NON-NLS-1$ //$NON-NLS-2$

    /**
     * One lazily opened MCP session against this backend: the handshake runs on first use, its result is cached,
     * and it is dropped when the backend reports exactly that session stale. The shared session and every
     * client's session are instances of this one mechanism; what differs between them - who may use a session,
     * eviction, closing - is kept around it ({@link ClientSession}).
     * <p>
     * No monitor is held over the handshake's network I/O: one caller performs it and the others wait for its
     * result, so {@link #close()} never waits for a backend.
     */
    private final class SessionState
    {
        private boolean open;
        private String id;
        private boolean handshaking;
        private boolean closed;

        /**
         * Returns the session, performing the handshake first when there is none.
         *
         * @return the backend-issued session id, or {@code null} when the backend is session-less
         * @throws ClientSessionClosedException when the session was closed, also while its handshake ran: an id
         *             issued then is deleted on the backend and never handed out
         */
        String ensure() throws IOException, InterruptedException
        {
            synchronized (this)
            {
                while (true)
                {
                    if (closed)
                    {
                        throw new ClientSessionClosedException();
                    }
                    if (open)
                    {
                        return id;
                    }
                    if (!handshaking)
                    {
                        handshaking = true;
                        break;
                    }
                    wait();
                }
            }
            String issued = null;
            boolean published = false;
            try
            {
                issued = handshake();
                synchronized (this)
                {
                    if (!closed)
                    {
                        id = issued;
                        open = true;
                        published = true;
                    }
                }
            }
            finally
            {
                synchronized (this)
                {
                    handshaking = false;
                    notifyAll();
                }
            }
            if (!published)
            {
                // Closed while the handshake ran: nobody will hold this id.
                if (issued != null)
                {
                    deleteBackendSessionLater(issued);
                }
                throw new ClientSessionClosedException();
            }
            return issued;
        }

        /**
         * Drops the cached session ONLY if it is still exactly the session that was just
         * presented and rejected with a stale-session {@code 404} - a compare-and-invalidate.
         * Without this guard, two callers racing a stale session both retry: the first
         * re-handshakes and caches a fresh session, and the second (slower to reach this point)
         * would unconditionally wipe that fresh session out from under the first, forcing a
         * needless third handshake.
         *
         * @param staleSession the session id that was presented and rejected with 404
         */
        synchronized void invalidateIfCurrent(String staleSession)
        {
            if (open && Objects.equals(id, staleSession))
            {
                invalidate();
            }
        }

        /** Drops the cached session so the next {@link #ensure()} re-handshakes. */
        synchronized void invalidate()
        {
            open = false;
            id = null;
        }

        /**
         * Closes the session for good: nothing is handed out or published from now on.
         *
         * @return the backend session id it held, for its one caller to delete on the backend; {@code null} when
         *         it held none
         */
        synchronized String close()
        {
            closed = true;
            String held = open ? id : null;
            invalidate();
            notifyAll();
            return held;
        }

        synchronized boolean isClosed()
        {
            return closed;
        }
    }

    /** The session of the proxy's own traffic: discovery, {@code tools/list}, the fan-out. Never closed. */
    private final SessionState shared = new SessionState();

    /**
     * The backend sessions of the proxy's clients, by the client's proxy session id. A client's routed
     * requests go out under its own backend session, so a request id - which only its client keeps unique -
     * is unique on the backend too, and a cancellation can only reach that client's calls.
     */
    private final ConcurrentHashMap<String, ClientSession> clientSessions = new ConcurrentHashMap<>();

    /**
     * The proxy client a forwarded request belongs to.
     *
     * @param session the client's proxy session id
     * @param open whether that proxy session is still open; once it answers {@code false} it never answers
     *            {@code true} again
     */
    record Client(String session, java.util.function.BooleanSupplier open)
    {
    }

    /**
     * One client's backend session, with what only client sessions have: each forwarded request holds its exact
     * instance from start to end ({@link #acquireClientSession}/{@link #releaseClientSession}), which is what
     * keeps eviction off a session in use. {@code closing} and {@code inFlight} are guarded by the instance.
     */
    private static final class ClientSession
    {
        private final SessionState state;
        private boolean closing;
        private int inFlight;
        /** Last use, for evicting the least recently used idle session past the cap. */
        private volatile long lastUsed = System.nanoTime();

        ClientSession(SessionState state)
        {
            this.state = state;
        }

        /**
         * @throws ClientSessionClosedException when the client's proxy session, or this backend session, is closed
         */
        void requireOpen(Client client) throws ClientSessionClosedException
        {
            if (state.isClosed() || !client.open().getAsBoolean())
            {
                throw new ClientSessionClosedException();
            }
        }
    }

    /** The cap on {@link #clientSessions}; package-visible so a test can lower it. */
    int maxClientSessions = MAX_CLIENT_SESSIONS;

    /**
     * Client sessions kept per backend. A client that disappears without {@code DELETE /mcp} leaves its
     * session behind; past this many, the least recently used idle one is closed (its client, if it
     * returns, simply opens a new one).
     */
    static final int MAX_CLIENT_SESSIONS = 256;

    private static final Logger LOG = Logger.getLogger(Backend.class.getName());

    private static final int NOTIFIER_THREADS = 4;
    private static final int NOTIFIER_QUEUE = 256;

    /**
     * What the proxy tells a backend off the request threads: a client's cancellation, and the DELETE of a session
     * the proxy closed. One pool for both, bounded in threads and in queue: a backend that is slow to answer holds
     * one of its threads and not every other backend's notification, and a flood cannot grow memory.
     */
    private static final ThreadPoolExecutor NOTIFIER = new ThreadPoolExecutor(NOTIFIER_THREADS, NOTIFIER_THREADS, 30L,
        TimeUnit.SECONDS, new ArrayBlockingQueue<>(NOTIFIER_QUEUE), r -> {
            Thread thread = new Thread(r, "edt-mcp-proxy-backend-notifier"); //$NON-NLS-1$
            thread.setDaemon(true);
            return thread;
        });

    static
    {
        NOTIFIER.allowCoreThreadTimeOut(true);
    }

    /**
     * Runs a notification to a backend off the calling thread.
     *
     * @param notification sends it
     * @return false when too many are waiting already: this one is dropped, and its caller says what that means
     */
    static boolean notifyLater(Runnable notification)
    {
        try
        {
            NOTIFIER.execute(notification);
            return true;
        }
        catch (RejectedExecutionException e)
        {
            return false;
        }
    }

    /**
     * Creates a backend handle for an EDT-MCP instance on {@code 127.0.0.1:<port>}.
     *
     * @param port the backend's HTTP port
     * @param client the shared HTTP client to send requests through
     * @param timeoutSeconds the per-forwarded-call timeout in seconds
     */
    public Backend(int port, HttpClient client, int timeoutSeconds)
    {
        this(port, client, timeoutSeconds, null);
    }

    /** The configured token belongs only to this local backend port. */
    Backend(int port, HttpClient client, int timeoutSeconds, String authToken)
    {
        this.port = port;
        this.client = client;
        this.timeoutSeconds = timeoutSeconds;
        this.mcpUri = URI.create("http://127.0.0.1:" + port + "/mcp"); //$NON-NLS-1$ //$NON-NLS-2$
        this.healthUri = URI.create("http://127.0.0.1:" + port + "/health"); //$NON-NLS-1$ //$NON-NLS-2$
        this.authToken = authToken;
    }

    /**
     * Returns the backend's port.
     *
     * @return the port this backend listens on
     */
    public int getPort()
    {
        return port;
    }

    /**
     * Probes the backend's {@code /health} endpoint.
     * <p>
     * The plugin's health handler always answers HTTP 200 and distinguishes readiness in
     * the {@code status} field ({@code ok} / {@code starting} / {@code degraded}), so the
     * probe requires BOTH a 200 status AND {@code "status":"ok"} in the JSON body.
     * <p>
     * A healthy responder that declares {@code "role":"proxy"} is REJECTED: that is another
     * edt-mcp-proxy - or this very proxy, when its own port falls inside the scan range.
     * Registering a proxy as a backend makes every forwarded request re-enter a proxy and
     * recurse without bound, exhausting memory or the request pool.
     *
     * @return {@code true} when the backend answered 200 with {@code status == "ok"} and is
     *         not itself a proxy
     */
    public boolean probeHealth()
    {
        HttpRequest request = HttpRequest.newBuilder(healthUri)
            .timeout(Duration.ofSeconds(HEALTH_TIMEOUT_SECONDS))
            .GET()
            .build();
        try
        {
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200)
            {
                return false;
            }
            JsonObject body = Json.parseObject(response.body());
            return body != null && "ok".equals(Json.str(body, "status")) //$NON-NLS-1$ //$NON-NLS-2$
                && !"proxy".equals(Json.str(body, "role")); //$NON-NLS-1$ //$NON-NLS-2$
        }
        catch (IOException e)
        {
            return false;
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /**
     * Ensures an MCP session against the backend, performing the lazy handshake on first
     * use: {@code initialize} (capturing the {@code Mcp-Session-Id} response header) followed
     * by {@code notifications/initialized}. The result is cached until
     * {@link #invalidateSession()}; a session-less backend (no header issued, and no error
     * reported) is cached too, so the handshake runs at most once per (in)validation cycle. A
     * JSON-RPC error in the reply means the backend REFUSED - whether or not it minted a session
     * on the way - and is thrown, never cached.
     *
     * @return the backend-issued session id, or {@code null} when the backend is session-less
     * @throws IOException when the handshake request fails or the backend rejects it
     * @throws InterruptedException when the calling thread is interrupted mid-handshake
     */
    public String ensureSession() throws IOException, InterruptedException
    {
        return shared.ensure();
    }

    /**
     * Takes a client's backend session for one request: the same instance stays with the request until
     * {@link #releaseClientSession}, whatever closes or evicts it meanwhile. A closing instance is never handed
     * out; the client gets a fresh one. Past the cap the least recently used idle session is evicted.
     *
     * @param client the client
     * @return the session, counted in use
     * @throws ClientSessionClosedException when the client's proxy session is closed: it gets no backend session
     */
    private ClientSession acquireClientSession(Client client) throws ClientSessionClosedException
    {
        ClientSession acquired;
        while (true)
        {
            ClientSession session =
                clientSessions.computeIfAbsent(client.session(), key -> new ClientSession(new SessionState()));
            synchronized (session)
            {
                if (!session.closing)
                {
                    session.inFlight++;
                    session.lastUsed = System.nanoTime();
                    acquired = session;
                    break;
                }
            }
            clientSessions.remove(client.session(), session);
        }
        // Asked only now that the session is in the map: a proxy session closed before this point is seen here,
        // and one closed after it finds the session there (closeClientSession) - neither order leaves one behind.
        if (!client.open().getAsBoolean())
        {
            releaseClientSession(acquired);
            closeClientSession(client.session());
            throw new ClientSessionClosedException();
        }
        while (clientSessions.size() > maxClientSessions && evictIdleClientSession(client.session()))
        {
            // each round detaches one idle session
        }
        return acquired;
    }

    /** Ends one request's use of a session. */
    private static void releaseClientSession(ClientSession session)
    {
        synchronized (session)
        {
            session.inFlight--;
        }
    }

    /**
     * Ends a client's backend session when the client ended its proxy session. The session is closed here and
     * now - no handshake is published for it and no request is sent on it afterwards - and the id it held is
     * deleted on the backend off this thread, at once: also while a request still waits on it there, because a
     * call waiting in EDT's queue is ended by that very DELETE, as a direct client's would be. Best effort: a
     * backend that cannot be reached has lost the session anyway.
     *
     * @param client the client's proxy session id
     */
    void closeClientSession(String client)
    {
        ClientSession session = client == null ? null : clientSessions.remove(client);
        if (session == null)
        {
            return;
        }
        synchronized (session)
        {
            session.closing = true;
        }
        dispose(session);
    }

    /**
     * Ends a client session that is out of the map and marked closing, whichever way it got there: nothing is
     * handed out or published on it from now on, and the id it held is deleted on the backend.
     */
    private void dispose(ClientSession session)
    {
        String held = session.state.close();
        if (held != null)
        {
            deleteBackendSessionLater(held);
        }
    }

    /**
     * Detaches the least recently used idle client session, synchronously - so the cap holds - and deletes it
     * on the backend later. Its client, if it returns, opens a new one.
     *
     * @return false when no idle session could be detached
     */
    private boolean evictIdleClientSession(String keep)
    {
        String oldest = null;
        ClientSession victim = null;
        long oldestUse = Long.MAX_VALUE;
        for (var entry : clientSessions.entrySet())
        {
            ClientSession candidate = entry.getValue();
            boolean idle;
            synchronized (candidate)
            {
                idle = candidate.inFlight == 0 && !candidate.closing;
            }
            if (!entry.getKey().equals(keep) && idle && candidate.lastUsed < oldestUse)
            {
                oldest = entry.getKey();
                victim = candidate;
                oldestUse = candidate.lastUsed;
            }
        }
        if (victim == null)
        {
            return false;
        }
        synchronized (victim)
        {
            // Checked again under its monitor, where a request takes it: one that started using it since the
            // scan keeps it, and the scan runs again.
            if (victim.inFlight != 0 || victim.closing || !clientSessions.remove(oldest, victim))
            {
                return true;
            }
            victim.closing = true;
        }
        dispose(victim);
        return true;
    }

    private void deleteBackendSessionLater(String id)
    {
        if (!notifyLater(() -> deleteBackendSession(id)))
        {
            LOG.info("Too many notifications to backends are waiting; the DELETE of a closed session on backend :" //$NON-NLS-1$
                + port + " is dropped, and the session stays there until that backend forgets it"); //$NON-NLS-1$
        }
    }

    /** {@code DELETE /mcp} for one backend session id. */
    private void deleteBackendSession(String id)
    {
        HttpRequest.Builder delete = HttpRequest.newBuilder(mcpUri)
            .timeout(Duration.ofSeconds(HANDSHAKE_TIMEOUT_SECONDS))
            .header(HEADER_PROTOCOL_VERSION, PROTOCOL_VERSION)
            .header(HEADER_SESSION_ID, id)
            .DELETE();
        try
        {
            sendMcpRequest(BearerAuthentication.addHeader(delete, authToken).build(), HttpResponse.BodyHandlers.discarding());
        }
        catch (IOException e)
        {
            // The backend is gone or restarted; its session went with it.
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
        }
    }

    /** The two-request MCP handshake; returns the issued session id, or {@code null} for a session-less backend. */
    private String handshake() throws IOException, InterruptedException
    {
        JsonObject clientInfo = new JsonObject();
        clientInfo.addProperty("name", "edt-mcp-proxy"); //$NON-NLS-1$ //$NON-NLS-2$
        clientInfo.addProperty("version", "1"); //$NON-NLS-1$ //$NON-NLS-2$
        JsonObject params = new JsonObject();
        params.addProperty("protocolVersion", PROTOCOL_VERSION); //$NON-NLS-1$
        params.add("capabilities", new JsonObject()); //$NON-NLS-1$
        params.add("clientInfo", clientInfo); //$NON-NLS-1$

        HttpRequest initialize =
            newPostRequest(buildJsonRpcRequest("initialize", params), null, HANDSHAKE_TIMEOUT_SECONDS); //$NON-NLS-1$
        HttpResponse<String> response = sendMcpRequest(initialize, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200)
        {
            throw new IOException("initialize against backend :" + port + " failed with HTTP " //$NON-NLS-1$ //$NON-NLS-2$
                + response.statusCode());
        }
        String issued = response.headers().firstValue(HEADER_SESSION_ID).orElse(null);
        // A REFUSED handshake also arrives as 200: JSON-RPC puts its errors in the body, and the
        // plugin answers its session-cap that way - 200, a JSON-RPC error, no session header.
        // Caching that as "a backend that issues no sessions" would be wrong twice over: the
        // refusal is discarded, and every later call would present no session, be answered 400,
        // and be retried as if this were a pre-session plugin - two calls per request, forever,
        // with the real reason never reaching the caller.
        //
        // Judged on the BODY alone, not on whether a session came with it. A backend is free to
        // mint a session and still report the handshake as failed, and "it gave me an id" is no
        // evidence that it agreed to talk - accepting that would send notifications/initialized
        // and forward calls into an initialization that never completed.
        // Through stripSseFraming, because this handshake asks for SSE like every other request
        // and the payload therefore arrives inside a data: frame - reading the raw body would
        // simply never parse, and the check would pass everything.
        boolean completed = false;
        try
        {
            String handshakeBody = stripSseFraming(response.body());
            if (Json.isJsonRpcError(handshakeBody))
            {
                throw new IOException("initialize against backend :" + port + " was refused: " //$NON-NLS-1$ //$NON-NLS-2$
                    + Json.jsonRpcErrorMessage(handshakeBody));
            }

            String initialized = "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\",\"params\":{}}"; //$NON-NLS-1$
            sendMcpRequest(newPostRequest(initialized, issued, HANDSHAKE_TIMEOUT_SECONDS),
                HttpResponse.BodyHandlers.discarding());
            completed = true;
            return issued;
        }
        finally
        {
            if (!completed && issued != null)
            {
                // Nobody will hold this id: close it now rather than leave it counting toward the backend's cap.
                deleteBackendSessionLater(issued);
            }
        }
    }

    /**
     * Drops the cached shared session so the next {@link #ensureSession()} re-handshakes.
     */
    public void invalidateSession()
    {
        shared.invalidate();
    }

    /**
     * Forwards a raw JSON-RPC request body to the backend's {@code /mcp} endpoint using the
     * cached session and the default {@code Accept} header (see the class javadoc). Equivalent
     * to {@code forward(rawBody, null)}.
     *
     * @param rawBody the raw JSON-RPC request body to forward unchanged
     * @return the backend's HTTP response with a streaming body
     * @throws IOException when the request (or the re-handshake) fails at the HTTP level
     * @throws InterruptedException when the calling thread is interrupted mid-call
     */
    public HttpResponse<InputStream> forward(String rawBody) throws IOException, InterruptedException
    {
        return forward(rawBody, null);
    }

    /**
     * Forwards a raw JSON-RPC request body to the backend's {@code /mcp} endpoint using the
     * cached session and the given {@code Accept} header. On HTTP 404 (the backend no longer
     * knows the session, e.g. it was restarted) the session is re-established ONCE (via
     * {@link SessionState#invalidateIfCurrent}, a compare-and-invalidate so a concurrent caller's
     * freshly re-established session is not wiped out) and the request retried; a second 404
     * is returned to the caller as-is.
     * <p>
     * The response body is an {@link InputStream} so the caller can stream it back to the
     * client byte-for-byte without buffering; the caller owns closing it. This is the ROUTED
     * pass-through's entry point: {@code acceptHeader} should be the end client's own
     * {@code Accept} header so the backend answers in the framing that client actually asked
     * for, and the byte-for-byte relay stays correct.
     *
     * @param rawBody the raw JSON-RPC request body to forward unchanged
     * @param acceptHeader the {@code Accept} header to send; {@code null} or blank falls back
     *            to the default {@code application/json, text/event-stream}
     * @return the backend's HTTP response with a streaming body
     * @throws IOException when the request (or the re-handshake) fails at the HTTP level
     * @throws InterruptedException when the calling thread is interrupted mid-call
     */
    public HttpResponse<InputStream> forward(String rawBody, String acceptHeader)
        throws IOException, InterruptedException
    {
        return sendWithStaleSessionRetry(rawBody, acceptHeader, timeoutSeconds);
    }

    /** Verifies explicit workspace selection in the same backend session as the forwarded call. */
    HttpResponse<InputStream> forward(String rawBody, String acceptHeader, String workspacePath)
        throws IOException, InterruptedException
    {
        return forward(rawBody, acceptHeader, workspacePath, null, null);
    }

    /**
     * As {@link #forward(String, String, String)}, under the backend session of one proxy client, and telling
     * {@code dispatch} which backend session each attempt goes out under, right before it is sent - so a
     * cancellation can name that session - and letting it refuse the send of a call already cancelled.
     *
     * @param dispatch the observer, or {@code null}
     * @param client the client, or {@code null} for the shared session
     * @throws ClientSessionClosedException when the client's proxy session is closed: nothing is sent for it,
     *             and no session is opened or reopened
     * @throws OutcomeUnknownException when the request was handed to the backend and no response came back
     */
    HttpResponse<InputStream> forward(String rawBody, String acceptHeader, String workspacePath, Dispatch dispatch,
        Client client) throws IOException, InterruptedException
    {
        return sendWithStaleSessionRetry(rawBody, acceptHeader, timeoutSeconds, workspacePath, dispatch, client);
    }

    /** Observes the send of a forwarded call. */
    interface Dispatch
    {
        /**
         * Another attempt is about to begin (a handshake, a workspace check, then the send).
         *
         * @throws CancelledBeforeSendException when the client already cancelled the call
         */
        default void beforeAttempt() throws CancelledBeforeSendException
        {
        }

        /**
         * The call is about to go out under {@code session}.
         *
         * @param session the backend session (may be {@code null} for a session-less backend)
         * @throws CancelledBeforeSendException when the client already cancelled the call
         */
        void sending(String session) throws CancelledBeforeSendException;
    }

    /** The client's proxy session is closed: nothing is sent for it, and its backend session is not (re)opened. */
    static final class ClientSessionClosedException extends IOException
    {
        private static final long serialVersionUID = 1L;

        ClientSessionClosedException()
        {
            super("The client's session is closed"); //$NON-NLS-1$
        }
    }

    /**
     * A request was handed to the backend and no response came back: whatever it asked for may have run, or may
     * still be running. Every failure BEFORE that hand-over - a handshake, a workspace check, a connection that
     * was never made - stays a plain {@link IOException}: then nothing ran.
     */
    static final class OutcomeUnknownException extends IOException
    {
        private static final long serialVersionUID = 1L;

        private final boolean connectionBroke;

        private OutcomeUnknownException(String what, boolean connectionBroke, Exception cause)
        {
            super(what, cause);
            this.connectionBroke = connectionBroke;
        }

        /** The backend did not answer within the timeout, or the connection to it broke. */
        static OutcomeUnknownException of(IOException cause, int timeoutSeconds)
        {
            return cause instanceof java.net.http.HttpTimeoutException
                ? new OutcomeUnknownException("it did not answer within " + timeoutSeconds + " s", false, cause) //$NON-NLS-1$ //$NON-NLS-2$
                : new OutcomeUnknownException("the connection broke (" + cause.getMessage() + ")", true, cause); //$NON-NLS-1$ //$NON-NLS-2$
        }

        /** The proxy's worker was interrupted while it waited for the answer. */
        static OutcomeUnknownException interrupted(InterruptedException cause)
        {
            return new OutcomeUnknownException("the proxy stopped waiting for its answer", false, cause); //$NON-NLS-1$
        }

        /**
         * @return whether the connection to the backend broke - it may be gone - rather than the backend being
         *         merely slower than the timeout, or the proxy giving up the wait
         */
        boolean connectionBroke()
        {
            return connectionBroke;
        }
    }

    /** The client cancelled a call before it was sent: the backend never saw it. */
    static final class CancelledBeforeSendException extends IOException
    {
        private static final long serialVersionUID = 1L;

        CancelledBeforeSendException()
        {
            super("The client cancelled the call before it was sent"); //$NON-NLS-1$
        }
    }

    /**
     * Sends a notification under the given backend session - the one the call it refers to went out
     * under. No re-handshake: a session the backend no longer knows no longer holds that call.
     *
     * @param rawBody the notification
     * @param session the backend session, {@code null} for a session-less backend
     * @throws IOException when the backend cannot be reached
     * @throws InterruptedException when the calling thread is interrupted
     */
    void sendNotification(String rawBody, String session) throws IOException, InterruptedException
    {
        sendMcpRequest(newPostRequest(rawBody, session, HANDSHAKE_TIMEOUT_SECONDS), HttpResponse.BodyHandlers.discarding());
    }

    private HttpResponse<InputStream> sendWithStaleSessionRetry(String rawBody, String acceptHeader,
        int requestTimeoutSeconds) throws IOException, InterruptedException
    {
        return sendWithStaleSessionRetry(rawBody, acceptHeader, requestTimeoutSeconds, null, null, null);
    }

    private HttpResponse<InputStream> sendWithStaleSessionRetry(String rawBody, String acceptHeader,
        int requestTimeoutSeconds, String workspacePath, Dispatch dispatch, Client client)
        throws IOException, InterruptedException
    {
        String accept = acceptHeader == null || acceptHeader.isBlank() ? ACCEPT_JSON_AND_SSE : acceptHeader;
        // Held for the whole request, so eviction cannot take it from under the call.
        ClientSession owner = client == null ? null : acquireClientSession(client);
        try
        {
            return sendAttempts(rawBody, accept, requestTimeoutSeconds, workspacePath, dispatch, client, owner);
        }
        finally
        {
            if (owner != null)
            {
                releaseClientSession(owner);
            }
        }
    }

    private HttpResponse<InputStream> sendAttempts(String rawBody, String accept,
        int requestTimeoutSeconds, String workspacePath, Dispatch dispatch, Client client, ClientSession owner)
        throws IOException, InterruptedException
    {
        SessionState state = owner == null ? shared : owner.state;
        for (int attempt = 0; attempt < 2; attempt++)
        {
            if (dispatch != null)
            {
                dispatch.beforeAttempt();
            }
            if (owner != null)
            {
                // Before the handshake, and before the retry after a stale session: a closed client gets neither.
                owner.requireOpen(client);
            }
            String session = state.ensure();
            if (workspacePath != null && !verifyWorkspace(session, workspacePath))
            {
                state.invalidateIfCurrent(session);
                continue;
            }
            if (owner != null)
            {
                owner.requireOpen(client);
            }
            if (dispatch != null)
            {
                dispatch.sending(session);
            }
            HttpResponse<InputStream> response =
                dispatch(newPostRequest(rawBody, session, requestTimeoutSeconds, accept), requestTimeoutSeconds);
            if (attempt == 0 && isStaleSession(response, session))
            {
                closeQuietly(response.body());
                state.invalidateIfCurrent(session);
                continue;
            }
            return response;
        }
        throw new WorkspaceMismatchException("Backend :" + port //$NON-NLS-1$
            + " kept changing sessions while verifying workspacePath '" + workspacePath //$NON-NLS-1$
            + "'; call router_refresh and retry."); //$NON-NLS-1$
    }

    /**
     * Hands the request itself to the backend - the point past which a failure no longer means "nothing ran".
     * A refused authentication and a connection that was never made are still the latter.
     */
    private HttpResponse<InputStream> dispatch(HttpRequest request, int requestTimeoutSeconds) throws IOException
    {
        try
        {
            return sendMcpRequest(request, HttpResponse.BodyHandlers.ofInputStream());
        }
        catch (AuthenticationException | java.net.ConnectException | java.net.http.HttpConnectTimeoutException e)
        {
            throw e;
        }
        catch (IOException e)
        {
            throw OutcomeUnknownException.of(e, requestTimeoutSeconds);
        }
        catch (InterruptedException e)
        {
            // The backend may have the request already. The interrupt stays set for whoever owns this thread.
            Thread.currentThread().interrupt();
            throw OutcomeUnknownException.interrupted(e);
        }
    }

    private static boolean isStaleSession(HttpResponse<?> response, String session)
    {
        return response.statusCode() == 404 || (response.statusCode() == 400 && session == null);
    }

    private boolean verifyWorkspace(String session, String expected) throws IOException, InterruptedException
    {
        if (session == null)
        {
            throw new WorkspaceMismatchException("Cannot verify workspacePath '" + expected //$NON-NLS-1$
                + "' on session-less backend :" + port + "; update its EDT-MCP plugin and call router_refresh."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        JsonObject arguments = new JsonObject();
        arguments.addProperty("format", "json"); //$NON-NLS-1$ //$NON-NLS-2$
        JsonObject params = new JsonObject();
        params.addProperty("name", "list_projects"); //$NON-NLS-1$ //$NON-NLS-2$
        params.add("arguments", arguments); //$NON-NLS-1$
        HttpResponse<InputStream> response = sendMcpRequest(newPostRequest(
            buildJsonRpcRequest("tools/call", params), session, HANDSHAKE_TIMEOUT_SECONDS), //$NON-NLS-1$
            HttpResponse.BodyHandlers.ofInputStream());
        if (isStaleSession(response, session))
        {
            closeQuietly(response.body());
            return false;
        }
        String raw = readToolResponse(response, "list_projects"); //$NON-NLS-1$
        JsonObject result = Json.obj(Json.parseObject(raw), "result"); //$NON-NLS-1$
        String actual = WorkspaceRouting.workspacePath(BackendRegistry.machinePayload(result));
        if (response.statusCode() != 200 || BackendRegistry.isToolError(raw) || !expected.equals(actual))
        {
            throw new WorkspaceMismatchException("Backend :" + port + " no longer confirms workspacePath '" //$NON-NLS-1$ //$NON-NLS-2$
                + expected + "' (reported: " + actual + "). Call router_refresh and select the workspace again."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return true;
    }

    static final class WorkspaceMismatchException extends IOException
    {
        private static final long serialVersionUID = 1L;

        WorkspaceMismatchException(String message)
        {
            super(message);
        }
    }

    /** No backend response body or token is included in authentication diagnostics. */
    static final class AuthenticationException extends IOException
    {
        private static final long serialVersionUID = 1L;

        AuthenticationException(String message)
        {
            super(message);
        }
    }

    String authenticationError()
    {
        int status = authentication.get().failureStatus();
        return status == 0 ? null : authenticationError(status);
    }

    private String authenticationError(int status)
    {
        return "EDT backend :" + port + " rejected authentication (HTTP " + status
            + "). Check backend." + port + ".token or backend." + port
            + ".tokenEnv and restart the proxy after changing credentials.";
    }

    private <T> HttpResponse<T> sendMcpRequest(HttpRequest request, HttpResponse.BodyHandler<T> handler)
        throws IOException, InterruptedException
    {
        long sequence = authenticationRequestSequence.incrementAndGet();
        HttpResponse<T> response = client.send(request, handler);
        checkAuthentication(response, sequence);
        return response;
    }

    private void checkAuthentication(HttpResponse<?> response, long sequence) throws AuthenticationException
    {
        if (response.statusCode() == 401 || response.statusCode() == 403)
        {
            recordAuthentication(sequence, response.statusCode());
            if (response.body() instanceof InputStream body)
            {
                closeQuietly(body);
            }
            throw new AuthenticationException(authenticationError(response.statusCode()));
        }
        if (response.statusCode() >= 200 && response.statusCode() < 300)
        {
            recordAuthentication(sequence, 0);
        }
    }

    private void recordAuthentication(long sequence, int failureStatus)
    {
        // Atomic ordering covers both late successes and late failures. Health probes never
        // participate: a public 200 from /health proves nothing about the backend credential.
        authentication.updateAndGet(previous -> sequence > previous.sequence()
            ? new AuthenticationObservation(sequence, failureStatus) : previous);
    }

    /**
     * Calls one tool on the backend and returns the inner JSON-RPC response string, using the
     * backend's own configured per-call timeout. Equivalent to
     * {@code callToolBlocking(toolName, arguments, -1)}.
     *
     * @param toolName the tool to call
     * @param arguments the tool arguments; {@code null} means no arguments
     * @return the JSON-RPC response as a compact JSON string
     * @throws IOException when the HTTP call fails
     * @throws InterruptedException when the calling thread is interrupted mid-call
     */
    public String callToolBlocking(String toolName, JsonObject arguments) throws IOException, InterruptedException
    {
        return callToolBlocking(toolName, arguments, -1);
    }

    /**
     * Calls one tool on the backend and returns the inner JSON-RPC response string.
     * <p>
     * Builds a {@code tools/call} JSON-RPC request, forwards it (default {@code Accept}, see
     * the class javadoc) bounded by {@code timeoutSecondsOverride} instead of the backend's own
     * configured timeout, reads the whole response body, and strips the SSE framing (the
     * {@code "data: "} payload of the message event) so the caller gets the plain JSON-RPC
     * response. A plain-JSON (non-SSE) body is returned unchanged. Used by the registry
     * ({@code list_projects} during a scan, bounded by the SHORT discovery timeout so one
     * hung backend cannot stall a whole scan) and by the fan-out path (the normal end-user
     * timeout, no override).
     *
     * @param toolName the tool to call
     * @param arguments the tool arguments; {@code null} means no arguments
     * @param timeoutSecondsOverride the per-call timeout in seconds; {@code <= 0} means "use
     *            this backend's own configured timeout" (no override)
     * @return the JSON-RPC response as a compact JSON string
     * @throws IOException when the HTTP call fails
     * @throws InterruptedException when the calling thread is interrupted mid-call
     */
    public String callToolBlocking(String toolName, JsonObject arguments, int timeoutSecondsOverride)
        throws IOException, InterruptedException
    {
        return callToolBlocking(toolName, arguments, timeoutSecondsOverride, null);
    }

    String callToolBlocking(String toolName, JsonObject arguments, int timeoutSecondsOverride, String workspacePath)
        throws IOException, InterruptedException
    {
        return callTool(toolName, arguments, timeoutSecondsOverride, workspacePath).body();
    }

    /**
     * A backend's answer to a tool call, with the HTTP status it came under: a body alone cannot tell an answer
     * from a refusal.
     *
     * @param status the HTTP status
     * @param body the JSON-RPC response, its SSE framing stripped
     */
    record ToolResponse(int status, String body)
    {
    }

    /**
     * As {@link #callToolBlocking(String, JsonObject, int)}, keeping the HTTP status of the answer.
     *
     * @param workspacePath the workspace the backend must confirm first, or {@code null}
     */
    ToolResponse callTool(String toolName, JsonObject arguments, int timeoutSecondsOverride, String workspacePath)
        throws IOException, InterruptedException
    {
        JsonObject params = new JsonObject();
        params.addProperty("name", toolName); //$NON-NLS-1$
        params.add("arguments", arguments == null ? new JsonObject() : arguments); //$NON-NLS-1$

        int effectiveTimeoutSeconds = timeoutSecondsOverride > 0 ? timeoutSecondsOverride : timeoutSeconds;
        HttpResponse<InputStream> response =
            sendWithStaleSessionRetry(buildJsonRpcRequest("tools/call", params), null, effectiveTimeoutSeconds, //$NON-NLS-1$
                workspacePath, null, null);
        return new ToolResponse(response.statusCode(), readToolResponse(response, toolName));
    }

    private String readToolResponse(HttpResponse<InputStream> response, String toolName) throws IOException
    {
        String body;
        try (InputStream in = response.body())
        {
            // Bounded by the same cap the proxy applies everywhere else it buffers a body
            // (McpProxyHandler.MAX_BODY_BYTES): this response is held whole in memory to strip
            // its SSE framing, and it arrives on a discovery/fan-out worker where an
            // unterminated or huge body would grow unopposed.
            byte[] bytes = in.readNBytes(McpProxyHandler.MAX_BODY_BYTES + 1);
            if (bytes.length > McpProxyHandler.MAX_BODY_BYTES)
            {
                throw new IOException("Response to '" + toolName + "' from backend port " + port //$NON-NLS-1$ //$NON-NLS-2$
                    + " exceeds the " + McpProxyHandler.MAX_BODY_BYTES //$NON-NLS-1$
                    + "-byte limit the proxy can buffer; call that backend directly for a result " //$NON-NLS-1$
                    + "this large."); //$NON-NLS-1$
            }
            body = new String(bytes, StandardCharsets.UTF_8);
        }
        return stripSseFraming(body);
    }

    /**
     * Extracts the JSON-RPC payload from a Streamable-HTTP response body: a bare JSON
     * object is returned trimmed; an SSE body ({@code event:}/{@code id:}/{@code data:}
     * lines) yields the data payload of the LAST event, mirroring the e2e harness client.
     * Package-private for direct unit testing.
     *
     * @param body the raw HTTP response body
     * @return the inner JSON-RPC message, or the trimmed body when no SSE frame is present
     */
    static String stripSseFraming(String body)
    {
        String trimmed = body == null ? "" : body.trim(); //$NON-NLS-1$
        if (trimmed.startsWith("{")) //$NON-NLS-1$
        {
            return trimmed;
        }
        List<String> events = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (String line : trimmed.split("\r?\n", -1)) //$NON-NLS-1$
        {
            if (line.startsWith("data:")) //$NON-NLS-1$
            {
                if (current.length() > 0)
                {
                    current.append('\n');
                }
                current.append(line.substring(5).stripLeading());
            }
            else if (line.isBlank() && current.length() > 0)
            {
                events.add(current.toString());
                current.setLength(0);
            }
        }
        if (current.length() > 0)
        {
            events.add(current.toString());
        }
        if (events.isEmpty())
        {
            return trimmed;
        }
        return events.get(events.size() - 1);
    }

    /** Package-visible so a test can pin the id shape of the proxy's own requests. */
    String buildJsonRpcRequest(String method, JsonObject params)
    {
        JsonObject request = new JsonObject();
        request.addProperty("jsonrpc", "2.0"); //$NON-NLS-1$ //$NON-NLS-2$
        // A string id of the proxy's own: a request such as the workspace check goes out under a client's backend
        // session, next to that client's calls, and a numeric id could equal one of theirs - the backend would then
        // register the two under one key, and a cancellation could reach the wrong one.
        request.addProperty("id", INTERNAL_ID_PREFIX + requestId.incrementAndGet()); //$NON-NLS-1$
        request.addProperty("method", method); //$NON-NLS-1$
        request.add("params", params); //$NON-NLS-1$
        return Json.compact(request);
    }

    /** Builds a POST request with the default {@code Accept} header (the session handshake). */
    private HttpRequest newPostRequest(String body, String session, int requestTimeoutSeconds)
    {
        return newPostRequest(body, session, requestTimeoutSeconds, ACCEPT_JSON_AND_SSE);
    }

    /** Builds a POST request with an explicit {@code Accept} header (the routed pass-through). */
    private HttpRequest newPostRequest(String body, String session, int requestTimeoutSeconds, String acceptHeader)
    {
        HttpRequest.Builder builder = HttpRequest.newBuilder(mcpUri)
            .timeout(Duration.ofSeconds(requestTimeoutSeconds))
            .header("Content-Type", CONTENT_TYPE_JSON) //$NON-NLS-1$
            .header("Accept", acceptHeader) //$NON-NLS-1$
            .header(HEADER_PROTOCOL_VERSION, PROTOCOL_VERSION)
            .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        if (session != null)
        {
            builder.header(HEADER_SESSION_ID, session);
        }
        return BearerAuthentication.addHeader(builder, authToken).build();
    }

    static void closeQuietly(InputStream in)
    {
        try
        {
            in.close();
        }
        catch (IOException ignored)
        {
            // the stale-session body is irrelevant; only the retry matters
        }
    }
}
