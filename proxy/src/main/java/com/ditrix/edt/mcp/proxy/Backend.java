/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.proxy;

import com.ditrix.edt.mcp.server.protocol.EndpointProof;
import com.ditrix.edt.mcp.server.protocol.McpVersions;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;

import com.google.gson.JsonObject;

/**
 * One discovered EDT-MCP instance, addressed by its port on localhost.
 * <p>
 * Owns the MCP client-side sessions against that instance - one shared by the proxy's own
 * traffic and one per proxy client and endpoint ({@link DeliveryMode}), all of them a {@link SessionState}: established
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

    /**
     * The protocol versions the proxy accepts from a client in {@code initialize}, latest first: the plugin's
     * {@code McpConstants.SUPPORTED_VERSIONS}, which is {@link McpVersions#LEGACY} ({@code MirroredSourcesTest}).
     */
    static final List<String> SUPPORTED_PROTOCOL_VERSIONS = List.copyOf(McpVersions.LEGACY);

    static final String HEADER_PROTOCOL_VERSION = "MCP-Protocol-Version"; //$NON-NLS-1$
    static final String ACCEPT_JSON_AND_SSE = McpWire.APPLICATION_JSON + ", " + McpWire.TEXT_EVENT_STREAM; //$NON-NLS-1$

    /**
     * The {@code status} values of the EDT plugin's {@code /health}: ready, and the two it reports while it is not
     * (its {@code ServerResponses.HEALTH_STATUS_*}; {@code MirroredSourcesTest} compares them).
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

    /**
     * How long the workspace check before a call waits for its project listing, in s: the handshake's wait.
     * Package-visible so a test can lower it.
     */
    int workspaceCheckSeconds = HANDSHAKE_TIMEOUT_SECONDS;

    private final int port;
    private final HttpClient client;
    private final int timeoutSeconds;
    private final URI mcpUri;
    private final URI plainTextUri;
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
        /** The endpoint the session is opened on: every request under it, its DELETE too, goes there. */
        private final DeliveryMode mode;
        private boolean open;
        private String id;
        private boolean handshaking;
        private boolean closed;

        SessionState(DeliveryMode mode)
        {
            this.mode = mode;
        }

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
                issued = handshake(mode);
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
                // Closed while the handshake ran: nobody will hold this id, and no call went out on it.
                if (issued != null)
                {
                    deleteBackendSession(issued, mode, false);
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
        /** @return the endpoint the session is opened on */
        DeliveryMode mode()
        {
            return mode;
        }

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
    private final SessionState shared = new SessionState(DeliveryMode.STRUCTURED);

    /**
     * The backend sessions of the proxy's clients, by the client's proxy session id and endpoint. A client's routed
     * requests go out under its own backend session, so a request id - which only its client keeps unique -
     * is unique on the backend too, and a cancellation can only reach that client's calls. The endpoint is part of
     * the key: a session of one endpoint is never used for a request of the other.
     */
    private final ConcurrentHashMap<ClientKey, ClientSession> clientSessions = new ConcurrentHashMap<>();

    /** Whose a client's backend session is: its proxy session, on one endpoint. */
    private record ClientKey(String session, DeliveryMode mode)
    {
    }

    /**
     * The proxy client a forwarded request belongs to.
     *
     * @param session the client's proxy session id
     * @param open whether that proxy session is still open; once it answers {@code false} it never answers
     *            {@code true} again
     * @param mode the endpoint the client's session is open on: its backend session is opened on the same one
     */
    record Client(String session, java.util.function.BooleanSupplier open, DeliveryMode mode)
    {
        /** A client of the {@code /mcp} endpoint. */
        Client(String session, java.util.function.BooleanSupplier open)
        {
            this(session, open, DeliveryMode.STRUCTURED);
        }

        private ClientKey key()
        {
            return new ClientKey(session, mode);
        }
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

    /** How long an idle notifier thread stays, in s. */
    private static final long NOTIFIER_IDLE_SECONDS = 30L;

    /** How many notifications wait for one backend at most, by default. */
    static final int NOTIFIER_QUEUE = 256;

    /**
     * What the proxy tells a backend off the request threads: a client's cancellation. (The DELETE of a session the
     * proxy closed does not go through here: it must not be dropped, see {@link #deleteBackendSession}.) Each
     * backend gets at most {@link #NOTIFIER_THREADS_PER_BACKEND} of its threads: a backend that is slow to answer
     * holds up its own notifications, not every other backend's. Its
     * queue holds at most that many tasks per backend; what waits beyond them waits in the backend's own bounded
     * queue ({@link #waitingNotifications}), so a flood cannot grow memory.
     */
    private static final ThreadPoolExecutor NOTIFIER = DaemonThreads.pool(NOTIFIER_THREADS, new LinkedBlockingQueue<>(),
        NOTIFIER_IDLE_SECONDS, DaemonThreads.named("edt-mcp-proxy-backend-notifier")); //$NON-NLS-1$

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
            LOG.log(java.util.logging.Level.WARNING, "The notifier pool refused a notification to the " + label(port), e); //$NON-NLS-1$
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

    /** @return how many notifications and session DELETEs to this backend run or wait; package-visible for tests */
    int notificationsUnderWay()
    {
        synchronized (waitingNotifications)
        {
            return notifying + waitingNotifications.size() + deletesUnderWay.get();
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
                LOG.log(java.util.logging.Level.WARNING, "A notification to the " + label(port) + " failed", e); //$NON-NLS-1$ //$NON-NLS-2$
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
     * The calls that wait on this EDT at once ({@code L}). A call routed to this EDT takes one of them, is run by one
     * of {@link #calls} and gives it back once its answer is written, so a long call holds no thread of the proxy's
     * worker pool and the calls to one EDT never keep out those to another. 28: what the proxy waited on for all its
     * EDTs together before each had a budget of its own, so in front of one EDT it takes what it took. It is bounded
     * by the plugin's {@code list_projects} lane, which the workspace check of each of these calls uses:
     * {@code MAX_CALLS + McpProxyHandler.FAN_OUTS + 1 <= LIST_PROJECTS_SLOTS + LIST_PROJECTS_QUEUE_LIMIT}
     * ({@code MirroredSourcesTest} compares them).
     * <p>
     * That sum counts the listings the proxy waits for. One it gave up on - a workspace check, a discovery poll, or a
     * fan-out's listing of an EDT that did not answer its last one, past its short wait; any other listing past its
     * EDT's call timeout; any listing when the proxy stops - is cancelled ({@link #abandonListing}) and, waiting in
     * the lane's queue, leaves it at once. What
     * the sum does not cover: up to {@code LIST_PROJECTS_SLOTS} given-up listings that already run keep their slots
     * until they return, and one whose cancellation was dropped ({@link #notifyLater} full), could not be sent (its
     * {@link #cancelLater} logs the {@link IOException}) or is still on its way, or that is not cancelled because its
     * connection broke, keeps its place in the queue until the plugin's queue wait ({@link #TOOL_QUEUE_WAIT_MS}) ends
     * it. A call that finds the lane full meanwhile is refused by the EDT as not started, and says so.
     */
    static final int MAX_CALLS = 28;

    private final java.util.concurrent.Semaphore callSlots = new java.util.concurrent.Semaphore(MAX_CALLS);

    /**
     * The threads that run this EDT's calls, one per slot of {@link #MAX_CALLS}, and as many places in the queue in
     * front of them: a call is handed here only with a slot, so the queue always takes it - a call queues only for
     * the moment between a finishing call giving its slot back and its thread taking the next. Package-visible so a
     * test can install threads that never start.
     */
    ThreadPoolExecutor calls;

    /** A call handed to this EDT's threads ({@link #hand}). */
    interface HandedCall extends Runnable
    {
        /**
         * The threads would not run it - they are stopped, or could not start one: it was not sent, and its client is
         * told so here. Runs on the thread that found out, once and instead of {@link #run()}.
         *
         * @param why why, for that answer
         */
        void notRun(String why);
    }

    /** What a call is told when the proxy stops before it ran. */
    static final String PROXY_STOPPING = "the proxy is stopping"; //$NON-NLS-1$

    /** What a call is told when no thread could be started for it. */
    private static final String NO_THREAD = "the proxy has no thread to run it on"; //$NON-NLS-1$

    /** A handed call and its slot, which it gives back once, however it ends. */
    private final class Slot implements Runnable
    {
        private final HandedCall call;
        /** Whether it ran or was answered as not run: one of the two happens, once. */
        private final AtomicBoolean ended = new AtomicBoolean();

        Slot(HandedCall call)
        {
            this.call = call;
        }

        @Override
        public void run()
        {
            if (!ended.compareAndSet(false, true))
            {
                return;
            }
            try
            {
                call.run();
            }
            finally
            {
                callSlots.release();
            }
        }

        void notRun(String why)
        {
            if (!ended.compareAndSet(false, true))
            {
                return;
            }
            try
            {
                call.notRun(why);
            }
            finally
            {
                callSlots.release();
            }
        }
    }

    /**
     * Hands a call to this EDT's threads, when one of its {@link #MAX_CALLS} slots is free. Threads that will not take
     * it answer it through {@link HandedCall#notRun} at once.
     *
     * @param call the call
     * @return false when every slot is taken: nothing was handed over, and the caller answers the call
     */
    boolean hand(HandedCall call)
    {
        if (!callSlots.tryAcquire())
        {
            return false;
        }
        Slot slot = new Slot(call);
        try
        {
            calls.execute(slot);
        }
        catch (RuntimeException | Error e)
        {
            // Refused by threads the stop ended, or no thread could be had for it - Thread.start found none to give
            // ("unable to create native thread"), or the thread factory failed, which the pool passes on as it is:
            // either way it is answered and gives its slot and bytes back. Should the pool have queued it all the
            // same, whichever of this and its run comes first is the one that happens.
            boolean refused = e instanceof java.util.concurrent.RejectedExecutionException;
            boolean stopping = refused && stopMark.seen(null);
            try
            {
                if (!stopping)
                {
                    LOG.log(refused ? java.util.logging.Level.WARNING : java.util.logging.Level.SEVERE,
                        "No thread could be started for a call to the " + label(port), e); //$NON-NLS-1$
                }
            }
            finally
            {
                // Whatever becomes of that line - it allocates, where the pool may have failed for want of memory, and
                // a log handler may throw: the answer and the slot do not wait on it.
                slot.notRun(stopping ? PROXY_STOPPING : NO_THREAD);
            }
        }
        return true;
    }

    /**
     * Stops this EDT's calls, for a proxy that stops: the running calls are interrupted and the bodies of the answers
     * they relay closed - each then answers for itself, "outcome unknown" once it was sent - and the ones still
     * waiting for a thread are taken off the queue, their answers "not sent" returned to the caller, who writes them
     * where nothing waits for a client to read them.
     * Calls handed over afterwards are answered so at once, and no session DELETE is sent from now on
     * ({@link #deleteBackendSession}). Called once the proxy is marked as stopping ({@link BackendRegistry#stop}).
     *
     * @return the answers of the calls that waited for a thread - at most {@link #MAX_CALLS} - each to run once
     */
    List<Runnable> stopCalls()
    {
        synchronized (deleteDecision)
        {
            // Held once, after the mark: an attempt of a DELETE let through before the mark is counted by now, and
            // none is let through after it.
        }
        List<Runnable> answers = new ArrayList<>();
        for (Runnable waiting : calls.shutdownNow())
        {
            Slot slot = (Slot)waiting;
            answers.add(() -> slot.notRun(PROXY_STOPPING));
        }
        // After the interrupt, not before: a thread the close wakes first could meet the interrupt while it writes
        // its answer, which closes its client's connection.
        List<InputStream> relayedNow;
        synchronized (relayedBodies)
        {
            relayedNow = new ArrayList<>(relayedBodies);
            relayedBodies.clear();
        }
        for (InputStream body : relayedNow)
        {
            try
            {
                closeQuietly(body);
            }
            catch (RuntimeException e)
            {
                // Its close cancels the JDK's subscription: a failure there leaves no other body open and loses no
                // answer.
                LOG.log(java.util.logging.Level.WARNING,
                    "The body of an answer from the " + label(port) + " could not be closed", e); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        return answers;
    }

    /** @return how many of the {@link #MAX_CALLS} slots are taken; package-visible for tests */
    int callsInUse()
    {
        return MAX_CALLS - callSlots.availablePermits();
    }

    /**
     * Creates a backend handle for an EDT-MCP instance on {@code 127.0.0.1:<port>}.
     *
     * @param port the backend's HTTP port
     * @param client the shared HTTP client to send requests through
     * @param timeoutSeconds the per-forwarded-call timeout in seconds
     * @param authToken the token of this local backend port only, or {@code null}
     * @param stopMark the proxy's stop, which this handle reads as its registry does
     */
    Backend(int port, HttpClient client, int timeoutSeconds, String authToken, BackendRegistry.StopMark stopMark)
    {
        this.port = port;
        this.stopMark = stopMark;
        this.client = client;
        this.timeoutSeconds = timeoutSeconds;
        this.mcpUri = URI.create("http://127.0.0.1:" + port + DeliveryMode.STRUCTURED.path()); //$NON-NLS-1$
        this.plainTextUri = URI.create("http://127.0.0.1:" + port + DeliveryMode.PLAIN_TEXT.path()); //$NON-NLS-1$
        this.healthUri = URI.create("http://127.0.0.1:" + port + "/health"); //$NON-NLS-1$ //$NON-NLS-2$
        this.authToken = authToken;
        this.calls = DaemonThreads.pool(MAX_CALLS, new LinkedBlockingQueue<>(MAX_CALLS), ProxyServer.IDLE_THREAD_SECONDS,
            DaemonThreads.numbered("edt-mcp-proxy-calls-:" + port)); //$NON-NLS-1$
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
     * How every text an agent or an operator reads names one EDT: by the port the proxy reaches it on.
     *
     * @param port the EDT's port
     * @return {@code EDT at :<port>}
     */
    static String label(int port)
    {
        return "EDT at :" + port; //$NON-NLS-1$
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
            HttpResponse<InputStream> response = client.send(request, InterruptibleBody.bounded(HEALTH_TIMEOUT_SECONDS));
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
                clientSessions.computeIfAbsent(client.key(), key -> new ClientSession(new SessionState(key.mode())));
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
            clientSessions.remove(client.key(), session);
        }
        // Asked only now that the session is in the map: a proxy session closed before this point is seen here,
        // and one closed after it finds the session there (closeClientSession) - neither order leaves one behind.
        if (!client.open().getAsBoolean())
        {
            releaseClientSession(acquired);
            closeClientSession(client.session(), client.mode());
            throw new ClientSessionClosedException();
        }
        while (clientSessions.size() > maxClientSessions && evictIdleClientSession(client.key()))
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
     * deleted on the backend at once, as {@link #deleteBackendSession} does: also while a request still waits on
     * it there, because a call waiting in EDT's queue is ended by that very DELETE, as a direct client's would be.
     *
     * @param client the client's proxy session id
     * @return completes once the backend has the DELETE, as {@link #deleteBackendSession} says; at once when this
     *         client held no session here
     */
    CompletableFuture<Void> closeClientSession(String client)
    {
        return CompletableFuture.allOf(closeClientSession(client, DeliveryMode.STRUCTURED),
            closeClientSession(client, DeliveryMode.PLAIN_TEXT));
    }

    /**
     * As {@link #closeClientSession(String)}, for the client's backend session on one endpoint only.
     *
     * @param client the client's proxy session id
     * @param mode the endpoint its proxy session is open on
     * @return completes once the backend has the DELETE; at once when this client held no session there
     */
    CompletableFuture<Void> closeClientSession(String client, DeliveryMode mode)
    {
        ClientSession session = client == null ? null : clientSessions.remove(new ClientKey(client, mode));
        if (session == null)
        {
            return CompletableFuture.completedFuture(null);
        }
        String held;
        synchronized (session)
        {
            held = session.state.close();
        }
        return deleteHeld(held, mode, true);
    }

    /**
     * Deletes on the backend the id a client session held when it was closed, if it held one.
     *
     * @param mode the endpoint the session was opened on
     * @param callsMayWait whether a call of that session may still wait in EDT's queue
     */
    private CompletableFuture<Void> deleteHeld(String held, DeliveryMode mode, boolean callsMayWait)
    {
        return held == null ? CompletableFuture.completedFuture(null) : deleteBackendSession(held, mode, callsMayWait);
    }

    /** @return the milliseconds since {@code nanoTime} */
    private static long millisSince(long nanoTime)
    {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - nanoTime);
    }

    /**
     * Detaches the least recently used idle client session, synchronously - so the cap holds - and deletes it
     * on the backend later. Its client, if it returns, opens a new one.
     *
     * @return false when no idle session could be detached
     */
    private boolean evictIdleClientSession(ClientKey keep)
    {
        ClientKey oldest = null;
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
        // Idle: no call of it waits anywhere.
        deleteHeld(held, oldest.mode(), false);
        return true;
    }

    /**
     * How long one attempt to DELETE a backend session may take before it is sent again, in milliseconds. A chosen
     * bound, not a derived one: EDT answers a DELETE without running anything, so an attempt that takes this long met
     * an EDT whose HTTP server has not taken the connection yet; it is the bound a handshake with that EDT gets.
     */
    static final long DELETE_ATTEMPT_MILLIS = TimeUnit.SECONDS.toMillis(HANDSHAKE_TIMEOUT_SECONDS);

    /** How long the body of an answer to a notification or a DELETE may stay silent; package-visible so a test can lower it. */
    long discardedBodyMillis = TimeUnit.SECONDS.toMillis(HANDSHAKE_TIMEOUT_SECONDS);

    /** {@link #DELETE_ATTEMPT_MILLIS} in effect; package-visible so a test can lower it. */
    long deleteAttemptMillis = DELETE_ATTEMPT_MILLIS;

    /**
     * How long EDT keeps a tool call waiting for a slot before it answers it "not started" and drops it, in ms: the
     * plugin's {@code McpServer.TOOL_QUEUE_WAIT_MS}, which the proxy does not compile against ({@code MirroredSourcesTest}
     * compares the two).
     */
    static final long TOOL_QUEUE_WAIT_MS = 30_000L;

    /**
     * For how long the DELETE of a closed client's backend session is sent again, in ms, while its EDT leaves it
     * unanswered: as long as a call of that session can still wait in EDT's queue ({@link #TOOL_QUEUE_WAIT_MS}). EDT
     * counts that wait from when it admits a call, so past it every call admitted before the first attempt has
     * started or been dropped; one EDT admits later - its request not yet read at the first attempt - may outlast it.
     * A stated limit: it needs an EDT that takes no DELETE for that long while it admits calls, and the alternative
     * is a retry without a bound. Package-visible so a test can shorten it.
     */
    long deleteRetryMillis = TOOL_QUEUE_WAIT_MS;

    /**
     * Whether the proxy stops ({@link BackendRegistry.StopMark#seen}): a DELETE is then neither sent nor sent again,
     * the body of an answer {@link #forward} returns is closed at once, and nothing of an attempt goes out
     * ({@link #stopBeforeSend}).
     */
    private final BackendRegistry.StopMark stopMark;

    /**
     * Held while an attempt of a DELETE is let through and counted, and by {@link #stopCalls} once the proxy is
     * marked as stopping: once that returns, every attempt let through is counted and none is sent further.
     */
    private final Object deleteDecision = new Object();

    /** How many session DELETEs to this backend are not answered yet. */
    private final AtomicInteger deletesUnderWay = new AtomicInteger();

    /**
     * {@code DELETE /mcp} for one backend session id, sent at once and without a thread of the proxy's waiting on
     * it. Any answer ends it, and so does a refused connection: an EDT that is gone or restarted lost the session with
     * it.
     * <p>
     * Where a call of the session may still wait in EDT's queue - a client that closed its session - the DELETE is
     * what takes it out, so one EDT did not answer is sent again, at most once per {@link #deleteAttemptMillis}: one
     * it did not answer in time, and one whose connection it closed unanswered, as its HTTP server does with a
     * connection its full queue does not take. That goes on for {@link #deleteRetryMillis} from the first attempt
     * (what that window leaves out is stated there), and then the proxy gives the DELETE up. Where
     * no call can wait - the id of a handshake that failed or was closed under way, an idle session evicted - one
     * attempt is made. A proxy that stops sends none further.
     *
     * @param id the backend session id
     * @param mode the endpoint that issued it: only that endpoint knows it
     * @param callsMayWait whether a call of the session may still wait in EDT's queue
     * @return completes when the backend answered the DELETE, or when the proxy gave it up
     */
    private CompletableFuture<Void> deleteBackendSession(String id, DeliveryMode mode, boolean callsMayWait)
    {
        CompletableFuture<Void> deleted = new CompletableFuture<>();
        deletesUnderWay.incrementAndGet();
        deleted.whenComplete((result, failure) -> deletesUnderWay.decrementAndGet());
        sendDelete(id, mode, deleted, callsMayWait ? System.nanoTime() : NO_RETRY);
        return deleted;
    }

    /** The attempts of session DELETEs sent to this EDT so far. */
    private final AtomicInteger deletesSent = new AtomicInteger();

    /** @return how many attempts of session DELETEs were sent to this EDT; package-visible for tests */
    int deletesSent()
    {
        return deletesSent.get();
    }

    /** The first attempt of a DELETE that is not sent again ({@link #deleteBackendSession}). */
    private static final long NO_RETRY = Long.MIN_VALUE;

    /**
     * @param firstAttempt {@link System#nanoTime()} of the first attempt, or {@link #NO_RETRY}
     */
    private void sendDelete(String id, DeliveryMode mode, CompletableFuture<Void> deleted, long firstAttempt)
    {
        boolean send;
        synchronized (deleteDecision)
        {
            send = !stopMark.seen(null);
            if (send)
            {
                deletesSent.incrementAndGet();
            }
        }
        if (!send)
        {
            deleted.complete(null);
            return;
        }
        long attempt = System.nanoTime();
        HttpRequest.Builder delete = HttpRequest.newBuilder(endpoint(mode))
            .timeout(Duration.ofMillis(deleteAttemptMillis))
            .header(HEADER_PROTOCOL_VERSION, PROTOCOL_VERSION)
            .header(McpWire.HEADER_SESSION_ID, id)
            .DELETE();
        long sequence = authenticationRequestSequence.incrementAndGet();
        verifyEndpoint(sequence).thenCompose(ignored -> client.sendAsync(
            BearerAuthentication.addHeader(delete, authToken).build(), DiscardedBody.within(discardedBodyMillis)))
            .whenComplete((response, failure) -> {
                if (response == null && firstAttempt != NO_RETRY && !stopMark.seen(null) && unwrapped(failure) instanceof IOException e
                    && !(e instanceof java.net.ConnectException) && !(e instanceof AuthenticationException))
                {
                    if (millisSince(firstAttempt) < deleteRetryMillis)
                    {
                        // Not sooner than an attempt that timed out would be: a connection EDT closes at once must
                        // not turn into a loop.
                        long pause = Math.max(0, deleteAttemptMillis - millisSince(attempt));
                        CompletableFuture.delayedExecutor(pause, TimeUnit.MILLISECONDS, Runnable::run)
                            .execute(() -> sendDelete(id, mode, deleted, firstAttempt));
                        return;
                    }
                    LOG.info("The " + label(port) + " did not take the DELETE of a closed client's session within " //$NON-NLS-1$ //$NON-NLS-2$
                        + deleteRetryMillis + " ms (" + describe(e) + "); the proxy gives it up: by now EDT has started" //$NON-NLS-1$ //$NON-NLS-2$
                        + " or dropped every call of that session it had admitted"); //$NON-NLS-1$
                }
                if (response != null)
                {
                    try
                    {
                        checkAuthentication(response, sequence);
                    }
                    catch (AuthenticationException e)
                    {
                        // Recorded for router_status; asking again would meet the same refusal.
                    }
                }
                deleted.complete(null);
            });
    }

    /** @return the failure an asynchronous send completed with, without the wrapper the future adds */
    private static Throwable unwrapped(Throwable failure)
    {
        return failure instanceof java.util.concurrent.CompletionException && failure.getCause() != null
            ? failure.getCause() : failure;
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
    private String handshake(DeliveryMode mode) throws IOException, InterruptedException
    {
        HttpRequest initialize = newPostRequest(mode,
            buildJsonRpcRequest(McpWire.METHOD_INITIALIZE, McpRequests.initializeParams(CLIENT_NAME)), null,
            HANDSHAKE_TIMEOUT_SECONDS);
        HttpResponse<InputStream> response = sendMcpRequest(initialize, () -> InterruptibleBody.bounded(HANDSHAKE_TIMEOUT_SECONDS));
        if (response.statusCode() != 200)
        {
            closeQuietly(response.body());
            throw new IOException("initialize against the " + label(port) + " failed with HTTP " //$NON-NLS-1$ //$NON-NLS-2$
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
            JsonObject answer = Json.parseObject(handshakeBody);
            if (answer == null || answer.has(McpWire.KEY_ERROR))
            {
                // One the proxy cannot read is no consent either.
                throw new HandshakeRefusedException(port, Json.jsonRpcErrorMessage(answer));
            }

            String initialized = Json.compact(McpRequests.initializedNotification());
            sendMcpRequest(newPostRequest(mode, initialized, issued, HANDSHAKE_TIMEOUT_SECONDS),
                () -> DiscardedBody.within(discardedBodyMillis));
            completed = true;
            return issued;
        }
        finally
        {
            if (!completed && issued != null)
            {
                // Nobody will hold this id: close it now rather than leave it counting toward the backend's cap. No
                // call went out on it, so one attempt does.
                deleteBackendSession(issued, mode, false);
            }
        }
    }

    /**
     * Forwards a raw JSON-RPC request body to the backend's endpoint of the client's {@link DeliveryMode} - the
     * routed pass-through. On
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
     * @param workspace the workspace the backend must confirm first, or {@code null}
     * @param dispatch the observer, or {@code null}
     * @param client the client, or {@code null} for the shared session
     * @return the backend's HTTP response with a streaming body
     * @throws ClientSessionClosedException when the client's proxy session is closed: nothing is sent for it,
     *             and no session is opened or reopened
     * @throws OutcomeUnknownException when the request was handed to the backend and no response came back
     */
    HttpResponse<InputStream> forward(String rawBody, String acceptHeader, String workspace, Dispatch dispatch,
        Client client) throws IOException, InterruptedException
    {
        return relayed(sendWithStaleSessionRetry(rawBody, acceptHeader, timeoutSeconds, workspace, dispatch,
            client));
    }

    HttpResponse<InputStream> stateless(String body, com.sun.net.httpserver.Headers headers, DeliveryMode mode,
        String workspace, String project) throws IOException, InterruptedException
    {
        stopBeforeSend();
        if (workspace != null)
        {
            ProjectListing listing = listProjects(workspaceCheckSeconds, null);
            if (BackendRegistry.ProjectsUnknown.of(listing) != null || !workspace.equals(listing.workspace())
                || project != null && !listing.names().contains(project))
            {
                throw new WorkspaceMismatchException("EDT no longer confirms the selected workspace or project.");
            }
        }
        HttpRequest.Builder builder = HttpRequest.newBuilder(endpoint(mode))
            .timeout(Duration.ofSeconds(timeoutSeconds))
            .header(McpWire.HEADER_CONTENT_TYPE, McpWire.APPLICATION_JSON_UTF8)
            .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        headers.forEach((key, values) -> {
            if (HEADER_PROTOCOL_VERSION.equalsIgnoreCase(key) || "Mcp-Method".equalsIgnoreCase(key)
                || "Mcp-Name".equalsIgnoreCase(key) || McpWire.HEADER_ACCEPT.equalsIgnoreCase(key)
                || key.regionMatches(true, 0, "Mcp-Param-", 0, "Mcp-Param-".length()))
            {
                for (String value : values) { builder.header(key, value); }
            }
        });
        long sequence = verifiedSequence();
        stopBeforeSend();
        return relayed(dispatch(BearerAuthentication.addHeader(builder, authToken).build(), timeoutSeconds, sequence));
    }

    /**
     * The bodies of this EDT's answers that {@link #forward} returned and their relay has not closed yet
     * ({@link #closeRelayed}). A stop closes them ({@link #stopCalls}): a close from another thread wakes the thread
     * that waits for the body's next bytes, whatever its JDK does with an interrupt.
     */
    private final java.util.Set<InputStream> relayedBodies = new java.util.HashSet<>();

    /** Keeps the body of an answer {@link #forward} returns for a stop to close; closes it at once after the stop. */
    private HttpResponse<InputStream> relayed(HttpResponse<InputStream> response)
    {
        synchronized (relayedBodies)
        {
            if (!stopMark.seen(null))
            {
                relayedBodies.add(response.body());
                return response;
            }
        }
        closeQuietly(response.body());
        return response;
    }

    /**
     * Closes the body of an answer {@link #forward} returned, once its relay is over.
     *
     * @param body the body
     */
    void closeRelayed(InputStream body)
    {
        synchronized (relayedBodies)
        {
            relayedBodies.remove(body);
        }
        closeQuietly(body);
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
     * What became of the answer to a request the backend had, when the proxy's worker was interrupted before the
     * answer was in - by the proxy stopping ({@code ProxyServer.stop}), the one thing that interrupts it.
     */
    static final String PROXY_STOPPED_WAITING = "the proxy stopped waiting for its answer"; //$NON-NLS-1$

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

        /**
         * The proxy stopped while its worker waited for the answer: the worker was interrupted, or the wait failed
         * once the proxy was marked as stopping ({@link BackendRegistry.StopMark#seen}).
         */
        static OutcomeUnknownException stopped(Exception cause)
        {
            return new OutcomeUnknownException(PROXY_STOPPED_WAITING, false, cause);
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
            || failure instanceof HandshakeRefusedException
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
        sendNotification(rawBody, session, DeliveryMode.STRUCTURED);
    }

    /**
     * As {@link #sendNotification(String, String)}, to the endpoint that issued the session.
     *
     * @param mode the endpoint the session was opened on
     */
    void sendNotification(String rawBody, String session, DeliveryMode mode) throws IOException, InterruptedException
    {
        sendMcpRequest(newPostRequest(mode, rawBody, session, HANDSHAKE_TIMEOUT_SECONDS),
            () -> DiscardedBody.within(discardedBodyMillis));
    }

    private HttpResponse<InputStream> sendWithStaleSessionRetry(String rawBody, String acceptHeader,
        int requestTimeoutSeconds, String workspace, Dispatch dispatch, Client client)
        throws IOException, InterruptedException
    {
        String accept = acceptHeader == null || acceptHeader.isBlank() ? ACCEPT_JSON_AND_SSE : acceptHeader;
        // Held for the whole request, so eviction cannot take it from under the call.
        ClientSession owner = client == null ? null : acquireClientSession(client);
        try
        {
            return sendAttempts(rawBody, accept, requestTimeoutSeconds, workspace, dispatch, client, owner);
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
        int requestTimeoutSeconds, String workspace, Dispatch dispatch, Client client, ClientSession owner)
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
            // Nor does a proxy that stops: a session it opens now, it would never close.
            stopBeforeSend();
            String session = state.ensure();
            if (workspace != null && !verifyWorkspace(session, state.mode(), workspace))
            {
                state.invalidateIfCurrent(session);
                continue;
            }
            // Proof may block. Do it before marking the operation sent, then recheck the client and stop.
            long sequence = verifiedSequence();
            if (owner != null)
            {
                owner.requireOpen(client);
            }
            stopBeforeSend();
            if (dispatch != null)
            {
                dispatch.sending(session);
            }
            HttpResponse<InputStream> response =
                dispatch(newPostRequest(state.mode(), rawBody, session, requestTimeoutSeconds, accept), requestTimeoutSeconds,
                    sequence);
            if (attempt == 0 && isStaleSession(response, session))
            {
                closeQuietly(response.body());
                state.invalidateIfCurrent(session);
                continue;
            }
            return response;
        }
        throw new WorkspaceMismatchException(McpWire.notSent(label(port)
            + " kept changing sessions while verifying workspace '" + workspace + "'", true) //$NON-NLS-1$ //$NON-NLS-2$
            + " Call " + ProjectRouter.TOOL_ROUTER_REFRESH + " first."); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Hands the request itself to the backend - the point past which a failure no longer means "nothing ran".
     * A refused authentication and a connection that was never made are still the latter.
     */
    private HttpResponse<InputStream> dispatch(HttpRequest request, int requestTimeoutSeconds, long sequence)
        throws IOException
    {
        try
        {
            return sendVerified(request, InterruptibleBody.bounded(requestTimeoutSeconds), sequence);
        }
        catch (AuthenticationException | java.net.ConnectException | java.net.http.HttpConnectTimeoutException e)
        {
            throw e;
        }
        catch (IOException e)
        {
            if (stopMark.seen(e))
            {
                // The proxy stopping, not the EDT failing: the stop's answer - no rescan, and no EDT blamed.
                throw OutcomeUnknownException.stopped(e);
            }
            throw OutcomeUnknownException.of(e, requestTimeoutSeconds);
        }
        catch (InterruptedException e)
        {
            // The backend may have the request already. The interrupt stays set for whoever owns this thread.
            Thread.currentThread().interrupt();
            throw OutcomeUnknownException.stopped(e);
        }
    }

    /**
     * Before each request of an attempt goes out - its handshake, its workspace check, then the request itself: a
     * proxy that stops sends none. The JDK's client would send nothing on an interrupted thread either, but its
     * InterruptedException reads as a wait given up on - outcome unknown, a listing to cancel - and a stop that reached
     * no thread is no interrupt at all.
     *
     * @throws InterruptedException the stop, before the request went out; an interrupt the thread had stays set
     */
    private void stopBeforeSend() throws InterruptedException
    {
        if (stopMark.seen(null))
        {
            throw new InterruptedException(PROXY_STOPPING);
        }
    }

    private static boolean isStaleSession(HttpResponse<?> response, String session)
    {
        return response.statusCode() == 404 || (response.statusCode() == 400 && session == null);
    }

    private boolean verifyWorkspace(String session, DeliveryMode mode, String expected)
        throws IOException, InterruptedException
    {
        if (session == null)
        {
            throw new WorkspaceMismatchException(McpWire.notSent("Cannot verify workspace '" + expected //$NON-NLS-1$
                + "' on the " + label(port) + ", which issues no session", false) //$NON-NLS-1$ //$NON-NLS-2$
                + " Update its EDT-MCP plugin and call " + ProjectRouter.TOOL_ROUTER_REFRESH + "."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        // Sent here, not through listProjects: it must go out under exactly this session, inside the attempt that
        // is about to use it - and not once the proxy stops, as a listing never sent is never cancelled.
        stopBeforeSend();
        String id = internalId();
        HttpResponse<InputStream> response;
        try
        {
            response = sendMcpRequest(newPostRequest(mode, listingRequest(id), session, workspaceCheckSeconds),
                () -> InterruptibleBody.bounded(workspaceCheckSeconds));
        }
        catch (java.net.http.HttpTimeoutException | InterruptedException e)
        {
            // Given up on once sent: its wait is over, or the proxy stops. One that never connected was not sent.
            if (!(e instanceof java.net.http.HttpConnectTimeoutException))
            {
                abandonListing(id, session, mode);
            }
            throw e;
        }
        if (isStaleSession(response, session))
        {
            closeQuietly(response.body());
            return false;
        }
        ProjectListing listing = readListing(response);
        BackendRegistry.ProjectsUnknown unknown = BackendRegistry.ProjectsUnknown.of(listing);
        if (unknown != null)
        {
            // An EDT that did not say which workspace it runs is not one that names another. Why is said in the one
            // wording of a listing that leaves projects unknown: the EDT's own words for a refusal - which may pass,
            // so a retry may help - or, for a list that was cut or that an old plugin gives without its machine part,
            // why no workspace can be read from it.
            throw new WorkspaceUnconfirmedException(McpWire.notSent(
                label(port) + WORKSPACE_UNCONFIRMED + ": it " + unknown.text(), !listing.answered())); //$NON-NLS-1$
        }
        String actual = listing.workspace();
        if (!expected.equals(actual))
        {
            throw new WorkspaceMismatchException(McpWire.notSent(label(port) + " no longer confirms workspace '" //$NON-NLS-1$
                + expected + "' (reported: " + actual + ")", false) + " Call " + ProjectRouter.TOOL_ROUTER_REFRESH //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + ", re-read the workspace id from " + ProjectRouter.TOOL_LIST_PROJECTS //$NON-NLS-1$
                + " and select the workspace again."); //$NON-NLS-1$
        }
        return true;
    }

    /** What the workspace check says of an EDT that answered without naming a workspace, after its {@link #label}. */
    static final String WORKSPACE_UNCONFIRMED = " did not confirm its workspace"; //$NON-NLS-1$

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
        if (status == -1)
        {
            return label(port) + " failed endpoint proof. Check the EDT version and backend." + port + ".token";
        }
        return label(port) + " rejected authentication (HTTP " + status
            + "). Check backend." + port + ".token or backend." + port
            + ".tokenEnv and restart the proxy after changing credentials.";
    }

    /** Recheck even for an established MCP session. A port can change owners between scans. */
    private CompletableFuture<Void> verifyEndpoint(long sequence)
    {
        if (authToken == null)
        {
            return CompletableFuture.completedFuture(null);
        }
        String nonce = EndpointProof.challenge();
        HttpRequest challenge = HttpRequest.newBuilder(healthUri)
            .timeout(Duration.ofSeconds(HEALTH_TIMEOUT_SECONDS))
            .header(EndpointProof.CHALLENGE, nonce).build();
        return client.sendAsync(challenge, InterruptibleBody.HANDLER).thenCompose(reply -> {
            closeQuietly(reply.body());
            if (reply.statusCode() == 200 && EndpointProof.matches(authToken, false, port, nonce,
                reply.headers().firstValue(EndpointProof.PROOF).orElse(null)))
            {
                return CompletableFuture.completedFuture(null);
            }
            recordAuthentication(sequence, -1);
            return CompletableFuture.failedFuture(new AuthenticationException(authenticationError(-1)));
        });
    }

    private <T> HttpResponse<T> sendMcpRequest(HttpRequest request,
        java.util.function.Supplier<HttpResponse.BodyHandler<T>> handler)
        throws IOException, InterruptedException
    {
        long sequence = verifiedSequence();
        return sendVerified(request, handler.get(), sequence);
    }

    private long verifiedSequence() throws IOException, InterruptedException
    {
        long sequence = authenticationRequestSequence.incrementAndGet();
        try
        {
            verifyEndpoint(sequence).get();
        }
        catch (java.util.concurrent.ExecutionException e)
        {
            if (e.getCause() instanceof IOException failure)
            {
                throw failure;
            }
            throw new IOException("Cannot verify EDT endpoint", e.getCause());
        }
        return sequence;
    }

    private <T> HttpResponse<T> sendVerified(HttpRequest request, HttpResponse.BodyHandler<T> handler, long sequence)
        throws IOException, InterruptedException
    {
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
     * the default {@code Accept} (see the class javadoc), and reads the whole response with its SSE framing stripped.
     *
     * @param rawBody the request
     * @param what what it asks for, for the failure message
     * @param requestTimeoutSeconds how long the EDT may take, in seconds
     * @return the plain JSON-RPC response
     * @throws ResponseTooLargeException when the answer is larger than the proxy can hold
     */
    String send(String rawBody, String what, int requestTimeoutSeconds) throws IOException, InterruptedException
    {
        return readResponse(sendWithStaleSessionRetry(rawBody, null, requestTimeoutSeconds, null, null, null), what);
    }

    /**
     * Asks the backend for its machine project listing ({@link ProjectListing}) under the shared session. Used by
     * the registry (during a scan, bounded by the SHORT discovery timeout so one hung backend cannot stall a whole
     * scan) and by the fan-out path.
     *
     * @param timeoutSecondsOverride the per-call timeout in seconds; {@code <= 0} for this backend's own
     * @param workspace the workspace the backend must confirm first, or {@code null}
     * @return the decoded answer
     */
    ProjectListing listProjects(int timeoutSecondsOverride, String workspace)
        throws IOException, InterruptedException
    {
        int effectiveTimeoutSeconds = timeoutSecondsOverride > 0 ? timeoutSecondsOverride : timeoutSeconds;
        String id = internalId();
        Sent sent = new Sent();
        try
        {
            return readListing(sendWithStaleSessionRetry(listingRequest(id), null, effectiveTimeoutSeconds,
                workspace, sent, null));
        }
        catch (OutcomeUnknownException e)
        {
            // Sent, and given up on: its wait is over, or the proxy stops. One whose connection broke is not cancelled:
            // that EDT may be gone, and one that still queues the listing ends it at its own queue wait (MAX_CALLS).
            if (sent.sent && !e.connectionBroke())
            {
                abandonListing(id, sent.session, DeliveryMode.STRUCTURED);
            }
            throw e;
        }
    }

    /** Learns whether, and under which session, a request of the proxy's own went out. */
    private static final class Sent implements Dispatch
    {
        private boolean sent;
        private String session;

        @Override
        public void sending(String sentUnder)
        {
            sent = true;
            session = sentUnder;
        }
    }

    /** The machine {@code list_projects} request, with an id of the proxy's own. */
    private static String listingRequest(String id)
    {
        return Json.compact(JsonRpc.request(id, McpWire.METHOD_TOOLS_CALL,
            McpRequests.toolCallParams(ProjectRouter.TOOL_LIST_PROJECTS, ProjectListing.arguments())));
    }

    /**
     * Cancels at this EDT a project listing of the proxy's own that the proxy stopped waiting for: a workspace check,
     * a discovery poll, or a fan-out's listing of an EDT that did not answer its last one, past its short wait; any
     * other listing past its EDT's call timeout; any listing when the proxy stops. The EDT keeps a listing waiting
     * for a slot of its {@code list_projects} lane longer than the proxy waits for it; a cancelled one leaves that
     * queue at once, so the listings the proxy gave up on take no place there that later ones need
     * ({@link #MAX_CALLS}). One already running is not stopped: it keeps its slot until it returns.
     *
     * @param id the id the proxy gave the listing
     * @param session the backend session it went out under; {@code null} for a session-less backend, which cannot
     *            tell whose request a cancellation names: nothing is sent there
     * @param mode the endpoint the session was opened on
     */
    private void abandonListing(String id, String session, DeliveryMode mode)
    {
        if (session != null && !cancelLater(Json.compact(McpRequests.cancellation(id)), session, mode, () -> true))
        {
            LOG.info("Too many notifications waiting for the " + label(port) //$NON-NLS-1$
                + "; the cancellation of a project listing the proxy gave up on is dropped"); //$NON-NLS-1$
        }
    }

    /**
     * Tells this EDT, off the calling thread, that a request sent under {@code session} is no longer waited for: the
     * one way every cancellation the proxy sends goes - a client's, relayed, and the proxy's own. A failure to send it
     * is logged: a notification has no answer to carry it.
     *
     * @param cancellation the {@code notifications/cancelled}
     * @param session the backend session the request went out under
     * @param mode the endpoint the session was opened on
     * @param stillWanted read when it is about to be sent: false drops it
     * @return false when too many notifications wait for this backend: it is dropped
     */
    boolean cancelLater(String cancellation, String session, DeliveryMode mode,
        java.util.function.BooleanSupplier stillWanted)
    {
        return notifyLater(() -> {
            if (!stillWanted.getAsBoolean())
            {
                return;
            }
            try
            {
                sendNotification(cancellation, session, mode);
            }
            catch (IOException e)
            {
                LOG.info("Could not send " + McpWire.METHOD_CANCELLED + " to the " + label(port) + ": " //$NON-NLS-1$ //$NON-NLS-2$
                    + describe(e));
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
            }
        });
    }

    /** Reads and decodes the answer to {@link #listingRequest()}. */
    private ProjectListing readListing(HttpResponse<InputStream> response) throws IOException, InterruptedException
    {
        return ProjectListing.decode(response.statusCode(), readResponse(response, ProjectRouter.TOOL_LIST_PROJECTS));
    }

    /**
     * A response larger than the proxy can hold in memory ({@link McpProxyHandler#MAX_BODY_BYTES}): the backend
     * answered, so it is no backend that stopped responding, and the same request meets the same answer. Its message
     * is the one text for it, without a final period: why, then what to do.
     */
    static final class ResponseTooLargeException extends IOException
    {
        private static final long serialVersionUID = 1L;

        private final String why;

        /** @param why {@link McpWire#RESPONSE_TOO_LARGE} of the answer */
        ResponseTooLargeException(String why)
        {
            super(why + " - " + McpWire.CALL_EDT_DIRECTLY); //$NON-NLS-1$
            this.why = why;
        }

        /** @return why alone, for a text that says more before what to do */
        String why()
        {
            return why;
        }
    }

    /**
     * The EDT answered the proxy's {@code initialize} with an error: it is there and answering - no rescan finds it
     * otherwise - and nothing was sent. Its words are the reason, and only that: advice the EDT gives with them, such as
     * its session limit's "close idle sessions with DELETE /mcp", is for the client of that session - the proxy - not
     * for the agent, which can do none of it. Its message, without a final period, names the EDT; {@link #reason} does
     * not.
     */
    static final class HandshakeRefusedException extends IOException
    {
        private static final long serialVersionUID = 1L;

        /** The advice the EDT's session limit gives its own client: {@link McpWire#REFUSAL_SESSION_LIMIT} from its ';'. */
        private static final String SESSION_LIMIT_ADVICE =
            McpWire.REFUSAL_SESSION_LIMIT.substring(McpWire.REFUSAL_SESSION_LIMIT.indexOf(';'));

        private final String reason;

        HandshakeRefusedException(int port, String edtMessage)
        {
            this(reasonOf(edtMessage), port);
        }

        private HandshakeRefusedException(String reason, int port)
        {
            super(label(port) + " " + reason); //$NON-NLS-1$
            this.reason = reason;
        }

        /** @return why, without the EDT's label and without a final period */
        String reason()
        {
            return reason;
        }

        private static String reasonOf(String edtMessage)
        {
            String words = edtMessage == null || edtMessage.isBlank() ? "no further detail" : edtMessage.strip(); //$NON-NLS-1$
            if (words.endsWith(SESSION_LIMIT_ADVICE))
            {
                words = words.substring(0, words.length() - SESSION_LIMIT_ADVICE.length());
            }
            else if (words.endsWith(".")) //$NON-NLS-1$
            {
                words = words.substring(0, words.length() - 1);
            }
            return McpWire.REFUSED_SESSION + ": " + words; //$NON-NLS-1$
        }
    }

    /**
     * Reads a response the proxy decodes itself: the whole body, held under the cap, with its SSE framing
     * stripped.
     *
     * @param what what the response answers, for the failure message
     * @throws ResponseTooLargeException when it is larger than the cap
     * @throws InterruptedException when the read failed and the proxy stops: the interrupt stays set
     */
    private String readResponse(HttpResponse<InputStream> response, String what)
        throws IOException, InterruptedException
    {
        String body;
        try (InputStream in = response.body())
        {
            body = McpProxyHandler.readBounded(in);
        }
        catch (IOException e)
        {
            if (stopMark.seen(e))
            {
                // The proxy stopping (ProxyServer.stop), not the EDT failing: thrown as the interrupt it is, which
                // every caller answers as a stop - no rescan, and no EDT blamed.
                Thread.currentThread().interrupt();
                InterruptedException stop = new InterruptedException(e.getMessage());
                stop.initCause(e);
                throw stop;
            }
            throw e;
        }
        if (body == null)
        {
            // It arrives on a discovery, fan-out or request worker, where an unterminated or huge body would
            // grow unopposed.
            throw new ResponseTooLargeException(
                String.format(Locale.ROOT, McpWire.RESPONSE_TOO_LARGE, what, label(port), McpProxyHandler.MAX_BODY_BYTES));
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
        return Json.compact(JsonRpc.request(internalId(), method, params));
    }

    /** @return a new id of the proxy's own, for a request it sends itself */
    private String internalId()
    {
        // A string id of the proxy's own: a request such as the workspace check goes out under a client's backend
        // session, next to that client's calls, and a numeric id could equal one of theirs - the backend would then
        // register the two under one key, and a cancellation could reach the wrong one.
        return INTERNAL_ID_PREFIX + requestId.incrementAndGet();
    }

    /** Builds a POST request with the default {@code Accept} header (the session handshake). */
    private HttpRequest newPostRequest(DeliveryMode mode, String body, String session, int requestTimeoutSeconds)
    {
        return newPostRequest(mode, body, session, requestTimeoutSeconds, ACCEPT_JSON_AND_SSE);
    }

    /** Builds a POST request with an explicit {@code Accept} header (the routed pass-through). */
    private HttpRequest newPostRequest(DeliveryMode mode, String body, String session, int requestTimeoutSeconds,
        String acceptHeader)
    {
        HttpRequest.Builder builder = HttpRequest.newBuilder(endpoint(mode))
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

    /** @return this EDT's endpoint of a delivery mode */
    private URI endpoint(DeliveryMode mode)
    {
        return mode.plainText() ? plainTextUri : mcpUri;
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
