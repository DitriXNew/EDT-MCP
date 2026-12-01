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
import java.util.ArrayDeque;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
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
 * lazily on first use, cached, and transparently re-established once when the backend reports
 * it stale (HTTP 404). All requests mirror the wire behaviour of the e2e harness client: JSON
 * body and the {@code Mcp-Session-Id} header echoed back verbatim once the backend issues one.
 * The {@code Accept} header defaults to {@code application/json, text/event-stream} for every
 * request whose answer the proxy reads itself (the session handshake, {@link #send},
 * {@link #listProjects}), since it tolerates either framing; the routed pass-through
 * ({@link #forward}) instead forwards the end client's own {@code Accept} header, so the
 * backend answers in the framing that client actually asked for and the byte-for-byte relay
 * stays correct.
 */
public final class Backend
{
    /** MCP protocol version this proxy speaks to its backends. */
    static final String PROTOCOL_VERSION = "2025-11-25"; //$NON-NLS-1$

    private static final String HEADER_PROTOCOL_VERSION = "MCP-Protocol-Version"; //$NON-NLS-1$
    private static final String ACCEPT_JSON_AND_SSE = "application/json, text/event-stream"; //$NON-NLS-1$

    /**
     * The {@code status} values of the EDT plugin's {@code /health}: ready, and the two it reports while it is not
     * (its {@code JsonUtils.HEALTH_STATUS_*}; {@code MirroredSourcesTest} compares them).
     */
    static final String HEALTH_STATUS_OK = "ok"; //$NON-NLS-1$
    static final String HEALTH_STATUS_STARTING = "starting"; //$NON-NLS-1$
    static final String HEALTH_STATUS_DEGRADED = "degraded"; //$NON-NLS-1$

    /** The member of a {@code /health} answer that carries one of those values (the plugin's {@code KEY_STATUS}). */
    static final String HEALTH_KEY_STATUS = "status"; //$NON-NLS-1$

    /** The member, and its value, by which the proxy's own {@code /health} says it is a proxy and not an EDT. */
    static final String HEALTH_KEY_ROLE = "role"; //$NON-NLS-1$
    static final String HEALTH_ROLE_PROXY = "proxy"; //$NON-NLS-1$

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
     * keeps eviction off a session in use. {@code inFlight} is guarded by the instance; whether it is closed is its
     * {@link SessionState}'s one flag, closed under the instance's monitor. The monitors are only ever taken in that
     * order - this instance, then its state - never the other way round.
     */
    private static final class ClientSession
    {
        private final SessionState state;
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

    /** Who the proxy says it is when it opens a session with an EDT. */
    private static final String CLIENT_NAME = "edt-mcp-proxy"; //$NON-NLS-1$

    /** The threads that send notifications to every backend; package-visible so the README's number is pinned. */
    static final int NOTIFIER_THREADS = 4;

    /** How many of the {@link #NOTIFIER_THREADS} work for one backend at most. */
    static final int NOTIFIER_THREADS_PER_BACKEND = NOTIFIER_THREADS / 2;

    /** How many notifications wait for one backend at most, by default. */
    static final int NOTIFIER_QUEUE = 256;

    /**
     * What the proxy tells a backend off the request threads: a client's cancellation, and the DELETE of a session
     * the proxy closed. One pool for both, and each backend gets at most {@link #NOTIFIER_THREADS_PER_BACKEND} of
     * its threads: a backend that is slow to answer holds up its own notifications, not every other backend's. Its
     * queue holds at most that many tasks per backend; what waits beyond them waits in the backend's own bounded
     * queue ({@link #waitingNotifications}), so a flood cannot grow memory.
     */
    private static final ThreadPoolExecutor NOTIFIER = new ThreadPoolExecutor(NOTIFIER_THREADS, NOTIFIER_THREADS, 30L,
        TimeUnit.SECONDS, new LinkedBlockingQueue<>(), DaemonThreads.named("edt-mcp-proxy-backend-notifier")); //$NON-NLS-1$

    static
    {
        NOTIFIER.allowCoreThreadTimeOut(true);
    }

    /** This backend's notifications that wait for one of its pool threads; guards {@link #notifying}. */
    private final ArrayDeque<Runnable> waitingNotifications = new ArrayDeque<>();

    /** How many pool threads work for this backend now. */
    private int notifying;

    /** How many notifications may wait for this backend; package-visible so a test can lower it. */
    int maxWaitingNotifications = NOTIFIER_QUEUE;

    /**
     * Runs a notification to this backend off the calling thread.
     *
     * @param notification sends it
     * @return false when too many are waiting for this backend already: this one is dropped, and its caller says
     *         what that means
     */
    boolean notifyLater(Runnable notification)
    {
        synchronized (waitingNotifications)
        {
            if (notifying >= NOTIFIER_THREADS_PER_BACKEND)
            {
                if (waitingNotifications.size() >= maxWaitingNotifications)
                {
                    return false;
                }
                waitingNotifications.add(notification);
                return true;
            }
            notifying++;
        }
        return startInTurn(notification);
    }

    /**
     * Starts a pool thread for this backend, holding a share {@link #notifying} counts already; the share is given
     * back when the thread cannot be started.
     *
     * @return false when the pool refused it: the notification is dropped
     */
    private boolean startInTurn(Runnable notification)
    {
        boolean started = false;
        try
        {
            NOTIFIER.execute(() -> notifyInTurn(notification));
            started = true;
        }
        catch (java.util.concurrent.RejectedExecutionException e)
        {
            LOG.log(java.util.logging.Level.WARNING, "The notifier pool refused a notification to backend :" + port, e); //$NON-NLS-1$
        }
        finally
        {
            if (!started)
            {
                synchronized (waitingNotifications)
                {
                    notifying--;
                }
            }
        }
        return started;
    }

    /** @return how many notifications to this backend run or wait; package-visible for tests */
    int notificationsUnderWay()
    {
        synchronized (waitingNotifications)
        {
            return notifying + waitingNotifications.size();
        }
    }

    /**
     * Runs a notification, then whatever waits for this backend, on one of its pool threads. A notification that
     * throws an {@link Error} ends this thread, not this backend's share of the pool: what waits goes on in a
     * thread of its own.
     */
    private void notifyInTurn(Runnable first)
    {
        Runnable next = first;
        while (next != null)
        {
            boolean ran = false;
            try
            {
                next.run();
                ran = true;
            }
            catch (RuntimeException e)
            {
                ran = true;
                LOG.log(java.util.logging.Level.WARNING, "A notification to backend :" + port + " failed", e); //$NON-NLS-1$ //$NON-NLS-2$
            }
            finally
            {
                if (!ran)
                {
                    Runnable rest;
                    synchronized (waitingNotifications)
                    {
                        rest = waitingNotifications.poll();
                        if (rest == null)
                        {
                            notifying--;
                        }
                    }
                    if (rest != null)
                    {
                        startInTurn(rest);
                    }
                }
            }
            synchronized (waitingNotifications)
            {
                next = waitingNotifications.poll();
                if (next == null)
                {
                    notifying--;
                }
            }
        }
    }

    /**
     * Creates a backend handle for an EDT-MCP instance on {@code 127.0.0.1:<port>}.
     *
     * @param port the backend's HTTP port
     * @param client the shared HTTP client to send requests through
     * @param timeoutSeconds the per-forwarded-call timeout in seconds
     * @param authToken the token of this local backend port only, or {@code null}
     */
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
     * @return {@link Health#OK} when the backend answered 200 with {@code status == "ok"} and is not itself a
     *         proxy; {@link Health#TIMED_OUT} when the probe timed out; {@link Health#NOT_READY} when the backend
     *         answered 200 with a JSON object whose {@code status} is one EDT reports while not ready
     *         ({@code starting}, {@code degraded}) and is not a proxy; {@link Health#GONE} otherwise - any other
     *         {@code status}, a refused
     *         or broken connection, another HTTP status, a body that is not a JSON object with a {@code status}
     */
    public Health probeHealth()
    {
        HttpRequest request = HttpRequest.newBuilder(healthUri)
            .timeout(Duration.ofSeconds(HEALTH_TIMEOUT_SECONDS))
            .GET()
            .build();
        try
        {
            HttpResponse<InputStream> response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
            String text;
            try (InputStream in = response.body())
            {
                // Whatever answers on a scanned port decides how big this is: read under the cap like every
                // other body the proxy holds.
                text = response.statusCode() == 200 ? McpProxyHandler.readBounded(in) : null;
            }
            JsonObject body = Json.parseObject(text);
            String status = Json.str(body, HEALTH_KEY_STATUS);
            if (status == null || HEALTH_ROLE_PROXY.equals(Json.str(body, HEALTH_KEY_ROLE)))
            {
                return Health.GONE;
            }
            if (HEALTH_STATUS_OK.equals(status))
            {
                return Health.OK;
            }
            // Only a status EDT reports while it is not ready keeps a live backend in doubt: a program that took the
            // port after EDT exited - a 404, a page that is not JSON, a health endpoint of its own - would otherwise
            // keep it live, its projects unknown, for good.
            return HEALTH_STATUS_STARTING.equals(status) || HEALTH_STATUS_DEGRADED.equals(status) ? Health.NOT_READY
                : Health.GONE;
        }
        catch (java.net.http.HttpTimeoutException e)
        {
            return Health.TIMED_OUT;
        }
        catch (IOException e)
        {
            return Health.GONE;
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            return Health.GONE;
        }
    }

    /** What a {@code /health} probe found. */
    public enum Health
    {
        /** A live EDT-MCP backend. */
        OK,
        /**
         * The port did not answer in time. Whether it serves is unknown: a backend that was live stays live with its
         * projects unknown, one that was not stays out.
         */
        TIMED_OUT,
        /** The port answered as EDT does while not ok - starting, degraded. Unknown as {@link #TIMED_OUT} is. */
        NOT_READY,
        /**
         * Nothing serves on the port (the connection was refused or broke), or what does is no backend: another
         * HTTP status, a body that is not EDT's, a proxy.
         */
        GONE;

        /** @return whether the probe leaves it unknown whether the backend serves */
        boolean unsure()
        {
            return this == TIMED_OUT || this == NOT_READY;
        }
    }

    /**
     * Whether a failure to talk to a backend is the backend saying nothing within the time it was given.
     *
     * @param failure the failure
     * @return {@code true} for a timeout, also one {@link OutcomeUnknownException} carries
     */
    static boolean timedOut(Exception failure)
    {
        return failure instanceof java.net.http.HttpTimeoutException
            || failure.getCause() instanceof java.net.http.HttpTimeoutException;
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
                if (!session.state.isClosed())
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
        String held;
        synchronized (session)
        {
            held = session.state.close();
        }
        deleteHeld(held);
    }

    /** Deletes on the backend the id a client session held when it was closed, if it held one. */
    private void deleteHeld(String held)
    {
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
                idle = candidate.inFlight == 0 && !candidate.state.isClosed();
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
        String held;
        synchronized (victim)
        {
            // Checked again under its monitor, where a request takes it: one that started using it since the
            // scan keeps it, and the scan runs again.
            if (victim.inFlight != 0 || victim.state.isClosed() || !clientSessions.remove(oldest, victim))
            {
                return true;
            }
            held = victim.state.close();
        }
        deleteHeld(held);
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
            .header(McpWire.HEADER_SESSION_ID, id)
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

    /**
     * The two-request MCP handshake: {@code initialize} (capturing the {@code Mcp-Session-Id} response header)
     * followed by {@code notifications/initialized}. Its result is cached by {@link SessionState} until the
     * backend reports it stale; a session-less backend (no header issued, and no error reported) is cached too. A
     * JSON-RPC error in the reply means the backend REFUSED - whether or not it minted a session on the way - and
     * is thrown, never cached.
     *
     * @return the issued session id, or {@code null} for a session-less backend
     */
    private String handshake() throws IOException, InterruptedException
    {
        HttpRequest initialize = newPostRequest(
            buildJsonRpcRequest(McpWire.METHOD_INITIALIZE, McpRequests.initializeParams(CLIENT_NAME)), null,
            HANDSHAKE_TIMEOUT_SECONDS);
        HttpResponse<InputStream> response = sendMcpRequest(initialize, HttpResponse.BodyHandlers.ofInputStream());
        if (response.statusCode() != 200)
        {
            closeQuietly(response.body());
            throw new IOException("initialize against backend :" + port + " failed with HTTP " //$NON-NLS-1$ //$NON-NLS-2$
                + response.statusCode());
        }
        String issued = response.headers().firstValue(McpWire.HEADER_SESSION_ID).orElse(null);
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
        // With its SSE framing stripped, because this handshake asks for SSE like every other request
        // and the payload therefore arrives inside a data: frame - reading the raw body would
        // simply never parse, and the check would pass everything.
        boolean completed = false;
        try
        {
            String handshakeBody = readResponse(response, McpWire.METHOD_INITIALIZE);
            if (Json.isJsonRpcError(handshakeBody))
            {
                throw new IOException("initialize against backend :" + port + " was refused: " //$NON-NLS-1$ //$NON-NLS-2$
                    + Json.jsonRpcErrorMessage(Json.parseObject(handshakeBody)));
            }

            String initialized = Json.compact(McpRequests.initializedNotification());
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
     * Forwards a raw JSON-RPC request body to the backend's {@code /mcp} endpoint - the routed pass-through. On
     * HTTP 404 (the backend no longer knows the session, e.g. it was restarted) the session is re-established ONCE
     * (via {@link SessionState#invalidateIfCurrent}, a compare-and-invalidate so a concurrent caller's freshly
     * re-established session is not wiped out) and the request retried; a second 404 is returned to the caller
     * as-is. An explicit workspace selection is verified first in the same backend session as the forwarded call;
     * {@code dispatch} learns which backend session each attempt goes out under, right before it is sent - so a
     * cancellation can name that session - and may refuse the send of a call already cancelled.
     * <p>
     * The response body is an {@link InputStream} so the caller can stream it back to the client byte-for-byte
     * without buffering; the caller owns closing it. {@code acceptHeader} should be the end client's own
     * {@code Accept} header, so the backend answers in the framing that client actually asked for.
     *
     * @param rawBody the raw JSON-RPC request body to forward unchanged
     * @param acceptHeader the {@code Accept} header to send; {@code null} or blank falls back to the default
     *            {@code application/json, text/event-stream}
     * @param workspacePath the workspace the backend must confirm first, or {@code null}
     * @param dispatch the observer, or {@code null}
     * @param client the client, or {@code null} for the shared session
     * @return the backend's HTTP response with a streaming body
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
            return callsForRescan(cause)
                ? new OutcomeUnknownException("the connection broke (" + describe(cause) + ")", true, cause) //$NON-NLS-1$ //$NON-NLS-2$
                : new OutcomeUnknownException("it did not answer within " + timeoutSeconds + " s", false, cause); //$NON-NLS-1$ //$NON-NLS-2$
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

    /**
     * Whether a failure to talk to a backend calls for a registry rescan: the one rule for every request path. A
     * connection that was refused or broke may be an EDT that is gone, and one that names another workspace than
     * the snapshot says was replaced. A timeout is an EDT that is busy, not a dead one, and one that did not
     * confirm its workspace, like one whose answer is larger than the proxy can buffer, is there and answering - a
     * rescan would only find it so again; an interrupted wait says nothing about the backend - a rescan would only
     * make every backend answer a probe.
     *
     * @param failure the failure
     * @return {@code true} when the registry should rescan
     */
    static boolean callsForRescan(IOException failure)
    {
        if (failure instanceof OutcomeUnknownException outcomeUnknown)
        {
            return outcomeUnknown.connectionBroke();
        }
        return !(timedOut(failure) || failure instanceof WorkspaceUnconfirmedException
            || failure instanceof ResponseTooLargeException || failure instanceof AuthenticationException
            || failure instanceof ClientSessionClosedException || failure instanceof CancelledBeforeSendException);
    }

    /**
     * What a failure to talk to a backend was, in words: its message, or - for one that carries none, as a refused
     * connection does on some platforms, or the JDK's HTTP client wrapping a cause without one - its cause's, or
     * what a failure of its kind means. Every text built from such a failure takes it from here.
     *
     * @param failure the failure
     * @return the description; never {@code null} or blank
     */
    static String describe(Exception failure)
    {
        java.util.Set<Throwable> seen = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        for (Throwable each = failure; each != null && seen.add(each); each = each.getCause())
        {
            String message = each.getMessage();
            if (message != null && !message.isBlank())
            {
                return message;
            }
            if (each instanceof java.net.ConnectException)
            {
                return "connection refused"; //$NON-NLS-1$
            }
            if (each instanceof java.nio.channels.ClosedChannelException || each instanceof java.io.EOFException)
            {
                return "the connection was closed"; //$NON-NLS-1$
            }
        }
        return "no further detail"; //$NON-NLS-1$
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
        // Sent here, not through listProjects: it must go out under exactly this session, inside the attempt that
        // is about to use it.
        HttpResponse<InputStream> response = sendMcpRequest(newPostRequest(listingRequest(), session,
            HANDSHAKE_TIMEOUT_SECONDS), HttpResponse.BodyHandlers.ofInputStream());
        if (isStaleSession(response, session))
        {
            closeQuietly(response.body());
            return false;
        }
        ProjectListing listing = readListing(response);
        BackendRegistry.ProjectsUnknown unknown = BackendRegistry.ProjectsUnknown.of(listing);
        if (unknown != null)
        {
            // An EDT that did not say which workspace it runs is not one that names another. It answered, so
            // nothing promises that waiting helps: what it said is quoted - or, for a list that was cut or that an
            // old plugin gives without its machine part, why no workspace can be read from it.
            throw new WorkspaceUnconfirmedException("EDT at :" + port //$NON-NLS-1$
                + " did not confirm its workspace; " + McpProxyHandler.CALL_NOT_SENT + ". " //$NON-NLS-1$ //$NON-NLS-2$
                + (listing.answered() ? "It " + unknown.text() + "." //$NON-NLS-1$ //$NON-NLS-2$
                    : "The EDT answered: " + listing.unansweredReason())); //$NON-NLS-1$
        }
        String actual = listing.workspacePath();
        if (!expected.equals(actual))
        {
            throw new WorkspaceMismatchException("Backend :" + port + " no longer confirms workspacePath '" //$NON-NLS-1$ //$NON-NLS-2$
                + expected + "' (reported: " + actual + "). Call router_refresh and select the workspace again."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return true;
    }

    /** The backend answered the workspace check, and named another workspace or none. */
    static final class WorkspaceMismatchException extends IOException
    {
        private static final long serialVersionUID = 1L;

        WorkspaceMismatchException(String message)
        {
            super(message);
        }
    }

    /**
     * The backend did not answer the workspace check (busy, or the request refused), or answered it with a list that
     * gives no workspace (cut by the output size cap, or an old plugin's): the call was not sent.
     */
    static final class WorkspaceUnconfirmedException extends IOException
    {
        private static final long serialVersionUID = 1L;

        WorkspaceUnconfirmedException(String message)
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
     * Sends a request whose answer the proxy reads itself - {@code tools/list} - under the shared session, with
     * the default {@code Accept} (see the class javadoc) and this backend's own timeout, and reads the whole
     * response with its SSE framing stripped.
     *
     * @param rawBody the request
     * @param what what it asks for, for the failure message
     * @return the plain JSON-RPC response
     * @throws ResponseTooLargeException when the answer is larger than the proxy can hold
     */
    String send(String rawBody, String what) throws IOException, InterruptedException
    {
        return readResponse(sendWithStaleSessionRetry(rawBody, null, timeoutSeconds, null, null, null), what);
    }

    /**
     * Asks the backend for its machine project listing ({@link ProjectListing}) under the shared session. Used by
     * the registry (during a scan, bounded by the SHORT discovery timeout so one hung backend cannot stall a whole
     * scan) and by the fan-out path.
     *
     * @param timeoutSecondsOverride the per-call timeout in seconds; {@code <= 0} for this backend's own
     * @param workspacePath the workspace the backend must confirm first, or {@code null}
     * @return the decoded answer
     */
    ProjectListing listProjects(int timeoutSecondsOverride, String workspacePath)
        throws IOException, InterruptedException
    {
        int effectiveTimeoutSeconds = timeoutSecondsOverride > 0 ? timeoutSecondsOverride : timeoutSeconds;
        return readListing(
            sendWithStaleSessionRetry(listingRequest(), null, effectiveTimeoutSeconds, workspacePath, null, null));
    }

    /** The machine {@code list_projects} request, with an id of the proxy's own. */
    private String listingRequest()
    {
        return buildJsonRpcRequest(McpWire.METHOD_TOOLS_CALL,
            McpRequests.toolCallParams(ProjectRouter.TOOL_LIST_PROJECTS, ProjectListing.arguments()));
    }

    /** Reads and decodes the answer to {@link #listingRequest()}. */
    private ProjectListing readListing(HttpResponse<InputStream> response) throws IOException
    {
        return ProjectListing.decode(response.statusCode(), readResponse(response, ProjectRouter.TOOL_LIST_PROJECTS));
    }

    /**
     * A response larger than the proxy can hold in memory ({@link McpProxyHandler#MAX_BODY_BYTES}): the backend
     * answered, so it is no backend that stopped responding, and the same request meets the same answer. Its message
     * is the one text for it, without a final period.
     */
    static final class ResponseTooLargeException extends IOException
    {
        private static final long serialVersionUID = 1L;

        ResponseTooLargeException(String message)
        {
            super(message);
        }
    }

    /**
     * Reads a response the proxy decodes itself: the whole body, held under the cap, with its SSE framing
     * stripped.
     *
     * @param what what the response answers, for the failure message
     * @throws ResponseTooLargeException when it is larger than the cap
     */
    private String readResponse(HttpResponse<InputStream> response, String what) throws IOException
    {
        String body;
        try (InputStream in = response.body())
        {
            body = McpProxyHandler.readBounded(in);
        }
        if (body == null)
        {
            // It arrives on a discovery, fan-out or request worker, where an unterminated or huge body would
            // grow unopposed.
            throw new ResponseTooLargeException("Response to '" + what + "' from backend port " + port //$NON-NLS-1$ //$NON-NLS-2$
                + " exceeds the " + McpProxyHandler.MAX_BODY_BYTES //$NON-NLS-1$
                + "-byte limit the proxy can buffer; call that backend directly for a result " //$NON-NLS-1$
                + "this large"); //$NON-NLS-1$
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
        if (SseBody.isBareJson(trimmed))
        {
            return trimmed;
        }
        String last = SseBody.lastPayload(trimmed);
        return last == null ? trimmed : last;
    }

    /** Package-visible so a test can pin the id shape of the proxy's own requests. */
    String buildJsonRpcRequest(String method, JsonObject params)
    {
        // A string id of the proxy's own: a request such as the workspace check goes out under a client's backend
        // session, next to that client's calls, and a numeric id could equal one of theirs - the backend would then
        // register the two under one key, and a cancellation could reach the wrong one.
        return Json.compact(
            JsonRpc.request(INTERNAL_ID_PREFIX + requestId.incrementAndGet(), method, params));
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
            .header(McpWire.HEADER_CONTENT_TYPE, McpWire.APPLICATION_JSON_UTF8)
            .header(McpWire.HEADER_ACCEPT, acceptHeader)
            .header(HEADER_PROTOCOL_VERSION, PROTOCOL_VERSION)
            .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        if (session != null)
        {
            builder.header(McpWire.HEADER_SESSION_ID, session);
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
