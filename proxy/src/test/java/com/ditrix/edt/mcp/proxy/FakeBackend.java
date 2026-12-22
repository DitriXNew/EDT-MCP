/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.proxy;

import java.io.IOException;
import java.io.OutputStream;
import java.net.BindException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.IntFunction;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/**
 * In-process fake EDT-MCP backend for the proxy tests (unit and integration).
 * <p>
 * Mirrors the wire surface of the plugin's transport that the proxy relies on:
 * <ul>
 * <li>{@code GET /health} — {@code 200 {"status":"ok"}};</li>
 * <li>{@code /mcp/plaintext} — the same surface; a session belongs to the endpoint that issued it, as on the
 *     plugin, and {@code echo_port} there answers with its whole payload as text;</li>
 * <li>{@code POST /mcp initialize} — issues its own {@code Mcp-Session-Id} header
 *     ({@code fake-<port>}) and answers framed per the request's {@code Accept} header (see
 *     below);</li>
 * <li>{@code notifications/*} — {@code 202} with an empty body;</li>
 * <li>ANY other call presenting no session — {@code 400}; presenting one this fake did not
 *     issue — {@code 404}. Both can be switched off with {@link #setIssuesSessions(boolean)},
 *     which makes the fake behave like a plugin from before sessions were validated;</li>
 * <li>{@code tools/list} — two fake tools;</li>
 * <li>{@code tools/call list_projects} — a result whose {@code structuredContent.projects}
 *     holds the CONFIGURABLE project list, optionally delayed by
 *     {@link #setListProjectsDelayMillis(long)};</li>
 * <li>{@code tools/call echo_port} — a result containing this fake's port, so a routing
 *     test can prove WHICH backend served the call.</li>
 * </ul>
 * <p>
 * <b>Framing.</b> Every response mirrors the plugin's real transport: SSE
 * ({@code event:}/{@code id:}/{@code data:} lines) when the request's {@code Accept} header
 * contains {@code text/event-stream}, plain JSON otherwise. The tests' default
 * {@code Accept: application/json, text/event-stream} client always gets SSE (the pre-existing
 * behaviour); a client sending {@code Accept: application/json} ONLY gets a plain JSON body.
 * <p>
 * Binds port 0 by default (the OS picks a free port; read it via {@link #getPort()}), or a
 * caller-chosen port so a registry scan range can cover it.
 */
public final class FakeBackend
{

    final AtomicInteger stateless = new AtomicInteger();
    volatile com.sun.net.httpserver.Headers mirrored;
    volatile String modernBody;

    private final int requestedPort;
    private volatile List<String> projects;
    private volatile String workspace;
    private volatile String legacyWorkspacePath;
    private volatile JsonObject lastToolArguments;
    private volatile Runnable afterNextListProjects;
    private volatile ListProjects listProjectsAnswer = ListProjects.LISTS;
    private volatile int answerPaddingBytes;
    private volatile RequestGate deleteGate;
    private final AtomicReference<RequestGate> nextDeleteGate = new AtomicReference<>();
    private final AtomicInteger deletesToDrop = new AtomicInteger();
    private final AtomicInteger droppedDeletes = new AtomicInteger();
    private volatile RequestGate cutGate;
    private volatile long listProjectsDelayMillis;

    private HttpServer server;
    private ExecutorService executor;

    private final AtomicInteger sessionGeneration = new AtomicInteger(0);
    private final AtomicInteger initializeCount = new AtomicInteger(0);
    private volatile String currentSessionId;

    /** Whether this fake runs the MCP session layer at all - see {@link #setIssuesSessions}. */
    private volatile boolean issuesSessions = true;

    /** Whether initialize answers a JSON-RPC error instead of a result - see {@link #setRefusesInitialize}. */
    private volatile boolean refusesInitialize;
    private volatile String proofToken;

    void setProofToken(String token)
    {
        proofToken = token;
    }

    private volatile String authToken;
    private volatile String lastAuthorization;
    private volatile int authFailureStatus = 401;
    private final AtomicInteger rejectedAuthCount = new AtomicInteger();
    private final AtomicInteger toolsListCount = new AtomicInteger();
    private final AtomicReference<RequestGate> nextRequestGate = new AtomicReference<>();
    private final AtomicReference<RequestGate> nextInitializeGate = new AtomicReference<>();
    /**
     * Whether every {@code initialize} issues a session of its own, all valid at once - the plugin's behaviour, see
     * {@link #startedWithOwnSessions} - instead of the single current session the other tests pin.
     */
    private volatile boolean distinctSessions;
    private volatile boolean dropConnectionOnCancel;
    private volatile boolean endCallsOfDeletedSessions;
    private final java.util.Set<String> liveSessions = java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** The endpoint that issued each session: only that endpoint knows it, as on the plugin. */
    private final java.util.Map<String, String> sessionEndpoints = new java.util.concurrent.ConcurrentHashMap<>();
    private final List<String> initializeEndpoints = new java.util.concurrent.CopyOnWriteArrayList<>();
    private final List<String> deleteEndpoints = new java.util.concurrent.CopyOnWriteArrayList<>();
    private final AtomicInteger distinctSessionCounter = new AtomicInteger();
    private final List<String> deletedSessions = new java.util.concurrent.CopyOnWriteArrayList<>();
    private final List<ToolCall> toolCalls = new java.util.concurrent.CopyOnWriteArrayList<>();
    private final List<String> cancelledCallIds = new java.util.concurrent.CopyOnWriteArrayList<>();

    /** A {@code tools/call} this backend received: the tool, the session and the endpoint it came on. */
    record ToolCall(String tool, String session, String id, String endpoint) { }

    /** @return the endpoint path of each {@code initialize}, in arrival order */
    List<String> initializeEndpoints()
    {
        return List.copyOf(initializeEndpoints);
    }

    /** @return the endpoint path of each session {@code DELETE}, in arrival order */
    List<String> deleteEndpoints()
    {
        return List.copyOf(deleteEndpoints);
    }

    int toolsListCount()
    {
        return toolsListCount.get();
    }

    RequestGate pauseNextRequest()
    {
        RequestGate gate = new RequestGate();
        nextRequestGate.set(gate);
        return gate;
    }

    /** As {@link #pauseNextRequest()}, for the next {@code initialize} only: a handshake held at the backend. */
    RequestGate pauseNextInitialize()
    {
        RequestGate gate = new RequestGate();
        nextInitializeGate.set(gate);
        return gate;
    }

    /**
     * The one way this backend holds a request until the test lets it go: the next request of a kind
     * ({@link #pauseNextRequest}, {@link #pauseNextInitialize}), or every one of a kind ({@link #holdDeletes},
     * {@link #holdCancellations}, {@link #holdHealth}, {@link #holdListings}). {@link #close()} releases what it
     * holds and what comes after.
     */
    static final class RequestGate implements AutoCloseable
    {
        /** Longer than any wait a test makes on what a hold delays. */
        static final long MAX_HOLD_SECONDS = 30;

        /** Counted down when the gate holds its first request. */
        final CountDownLatch entered = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);
        private final AtomicInteger held = new AtomicInteger();

        /** @return how many requests this gate has held */
        int held()
        {
            return held.get();
        }

        /** Holds the calling request until {@link #close()}; the request fails if the test never releases it. */
        private void hold() throws IOException
        {
            held.incrementAndGet();
            entered.countDown();
            if (!Poller.quietly(release, MAX_HOLD_SECONDS * 1000))
            {
                throw new IOException("The test did not release a held request"); //$NON-NLS-1$
            }
        }

        @Override
        public void close()
        {
            release.countDown();
        }
    }

    /** Holds the request at {@code gate}; a {@code null} gate holds nothing. */
    private static void holdAt(RequestGate gate) throws IOException
    {
        if (gate != null)
        {
            gate.hold();
        }
    }

    void setAuthToken(String token)
    {
        authToken = token;
        proofToken = token;
    }

    void setAuthFailureStatus(int status)
    {
        authFailureStatus = status;
    }

    String lastAuthorization()
    {
        return lastAuthorization;
    }

    int rejectedAuthCount()
    {
        return rejectedAuthCount.get();
    }

    /**
     * Creates a fake backend on an OS-chosen free port (port 0).
     *
     * @param projects the project names {@code list_projects} reports
     */
    public FakeBackend(String... projects)
    {
        this(0, projects);
    }

    /**
     * Creates a fake backend bound to a specific port (so a scan range can cover it).
     *
     * @param port the port to bind, or {@code 0} for an OS-chosen free port
     * @param projects the project names {@code list_projects} reports
     */
    public FakeBackend(int port, String... projects)
    {
        this.requestedPort = port;
        this.projects = new ArrayList<>(Arrays.asList(projects));
    }

    /**
     * Creates a fake backend bound to a specific port, taking the project names as a list
     * (the integration tests' preferred call shape).
     *
     * @param port the port to bind, or {@code 0} for an OS-chosen free port
     * @param projects the project names {@code list_projects} reports
     */
    public FakeBackend(int port, java.util.List<String> projects)
    {
        this.requestedPort = port;
        this.projects = new ArrayList<>(projects);
    }

    /**
     * A started backend that, like the plugin, issues every {@code initialize} a session of its own.
     *
     * @param port the port to bind, or {@code 0} for an OS-chosen free port
     * @param projects the project names {@code list_projects} reports
     * @return the backend, listening
     */
    static FakeBackend startedWithOwnSessions(int port, String... projects) throws IOException
    {
        FakeBackend backend = withOwnSessions(port, projects);
        backend.start();
        return backend;
    }

    /**
     * A backend that, like the plugin, issues every {@code initialize} a session of its own; not started.
     *
     * @param port the port to bind, or {@code 0} for an OS-chosen free port
     * @param projects the project names {@code list_projects} reports
     * @return the backend
     */
    static FakeBackend withOwnSessions(int port, String... projects)
    {
        FakeBackend backend = new FakeBackend(port, projects);
        backend.distinctSessions = true;
        return backend;
    }

    /** How many runs of adjacent ports {@link #startAdjacent} tries: the ports after the one the OS gives may be taken. */
    static final int ADJACENT_RUNS = 50;

    /** The highest TCP port. */
    private static final int MAX_PORT = 65535;

    /**
     * Starts EDTs on adjacent ports, so a scan range covers them and nothing else: the first binds a port the OS gives
     * it, each next one the port after, each binding its port itself. A port found free by a socket that is closed
     * again before the EDT binds it can be taken in between - by an outgoing connection of this JVM - and that bind
     * then fails. A port of a run that is taken makes another run, after what that run bound is stopped.
     *
     * @param backends for a port, the EDT to bind it, not started: the first gets {@code 0}
     * @return the EDTs, started, in the order given and of ascending ports
     * @throws IOException when no run of {@link #ADJACENT_RUNS} binds, or a backend cannot start for another reason
     */
    @SafeVarargs
    static List<FakeBackend> startAdjacent(IntFunction<FakeBackend>... backends) throws IOException
    {
        for (int run = 0; run < ADJACENT_RUNS; run++)
        {
            List<FakeBackend> started = new ArrayList<>();
            boolean bound = false;
            try
            {
                FakeBackend first = backends[0].apply(0);
                started.add(first);
                first.start();
                int port = first.getPort();
                if (port + backends.length - 1 <= MAX_PORT)
                {
                    for (int i = 1; i < backends.length; i++)
                    {
                        FakeBackend next = backends[i].apply(port + i);
                        started.add(next);
                        next.start();
                    }
                    bound = true;
                    return started;
                }
            }
            catch (BindException taken)
            {
                // A port of this run is in use: another run.
            }
            finally
            {
                if (!bound)
                {
                    started.forEach(FakeBackend::stop);
                }
            }
        }
        throw new IOException("Could not bind " + backends.length + " adjacent test ports"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Starts the HTTP server.
     *
     * @throws IOException when the port cannot be bound
     */
    public synchronized void start() throws IOException
    {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", requestedPort), 0);
        executor = Executors.newCachedThreadPool();
        server.setExecutor(executor);
        for (com.sun.net.httpserver.HttpContext context : List.of(server.createContext("/health", this::handleHealth),
            server.createContext("/mcp", this::handleMcp), server.createContext("/mcp/plaintext", this::handleMcp)))
        {
            context.getFilters().add(com.sun.net.httpserver.Filter.beforeHandler("Connection: close when asked", //$NON-NLS-1$
                exchange -> {
                    if (closesConnections)
                    {
                        exchange.getResponseHeaders().set("Connection", "close"); //$NON-NLS-1$ //$NON-NLS-2$
                    }
                }));
        }
        server.start();
    }

    /** Whether every answer ends its connection ({@link #closeConnectionsAfterEachAnswer}). */
    private volatile boolean closesConnections;

    /**
     * From now on every answer ends its connection, so a client keeps none open to this EDT: once it stops, a request
     * cannot go out on a connection the client has not yet seen closed, and fails to connect.
     */
    void closeConnectionsAfterEachAnswer()
    {
        closesConnections = true;
    }

    /**
     * Stops the HTTP server and its executor. Safe to call twice.
     */
    public synchronized void stop()
    {
        if (server != null)
        {
            server.stop(0);
            server = null;
        }
        if (executor != null)
        {
            executor.shutdownNow();
            executor = null;
        }
    }

    /**
     * Returns the actual bound port.
     *
     * @return the port the fake listens on
     */
    public synchronized int getPort()
    {
        if (server != null)
        {
            return server.getAddress().getPort();
        }
        if (requestedPort == 0)
        {
            throw new IllegalStateException("FakeBackend not started yet - the OS port is unknown");
        }
        return requestedPort;
    }

    /**
     * Replaces the project list {@code list_projects} reports (hot-reconfiguration).
     *
     * @param newProjects the new project names
     */
    public void setProjects(String... newProjects)
    {
        this.projects = new ArrayList<>(Arrays.asList(newProjects));
    }

    /** How {@code tools/call list_projects} answers, while {@code /health} keeps answering. */
    enum ListProjects
    {
        /** With the machine project list - a current plugin. */
        LISTS,
        /** A tool error (HTTP 200, {@code isError}) - an EDT too busy to list its projects. */
        BUSY,
        /** The human table only, no {@code structuredContent} - a plugin from before the machine project list. */
        LEGACY,
        /** The machine list as text, CUT by the plugin's output size cap - a plain-text-mode plugin, a long list. */
        TRUNCATED,
        /** A JSON-RPC {@code error} under HTTP 200: the request itself refused, not a tool that ran and failed. */
        REFUSED,
        /** HTTP 503 and a body that is no JSON-RPC message at all. */
        UNAVAILABLE
    }

    /**
     * Sets how {@code tools/call list_projects} answers from now on.
     *
     * @param answer the kind of answer; {@link ListProjects#LISTS} restores the normal one
     */
    void listProjectsAnswers(ListProjects answer)
    {
        this.listProjectsAnswer = answer;
    }

    /**
     * Pads the {@code /health} and {@code initialize} answers with that many bytes of otherwise valid JSON: a
     * responder whose small control answers are not small.
     *
     * @param bytes the size of the padding, {@code 0} for none
     */
    void setAnswerPadding(int bytes)
    {
        this.answerPaddingBytes = bytes;
    }

    private volatile int echoPaddingBytes;

    /**
     * Pads the structured answer of {@link #TOOL_ECHO_PORT} to make it larger - and no other answer.
     *
     * @param bytes the size of the padding, {@code 0} for none
     */
    void setEchoPadding(int bytes)
    {
        this.echoPaddingBytes = bytes;
    }

    /**
     * Holds every {@code DELETE /mcp} before it is recorded, until the returned gate is closed: a backend that is
     * slow to close a session.
     */
    RequestGate holdDeletes()
    {
        RequestGate gate = new RequestGate();
        deleteGate = gate;
        return gate;
    }

    /**
     * Closes the connection of the next {@code count} {@code DELETE /mcp}s without an answer and without closing
     * their sessions: what EDT's HTTP server does with a connection its full queue does not take.
     */
    void dropNextDeletes(int count)
    {
        deletesToDrop.set(count);
    }

    /** @return how many {@code DELETE /mcp}s {@link #dropNextDeletes} dropped */
    int droppedDeletes()
    {
        return droppedDeletes.get();
    }

    /** As {@link #holdDeletes()}, for the next {@code DELETE /mcp} only: the ones after it are served at once. */
    RequestGate pauseNextDelete()
    {
        RequestGate gate = new RequestGate();
        nextDeleteGate.set(gate);
        return gate;
    }

    /**
     * Holds every {@link #TOOL_CUT_RESPONSE} and {@link #METHOD_CUT_RESPONSE} answer after its first bytes are sent,
     * until the returned gate is closed: an answer that stalls under way. {@link RequestGate#entered} opens once
     * those bytes are flushed.
     */
    RequestGate holdCutResponses()
    {
        RequestGate gate = new RequestGate();
        cutGate = gate;
        return gate;
    }

    private volatile RequestGate initializeBodyGate;
    private volatile RequestGate listingBodyGate;

    /**
     * Holds every answer to {@code initialize} after its headers and all of its body but the last byte, until the
     * returned gate is closed: a handshake whose answer stalls under way. {@link RequestGate#entered} opens once
     * those bytes are flushed.
     */
    RequestGate holdInitializeBodies()
    {
        RequestGate gate = new RequestGate();
        initializeBodyGate = gate;
        return gate;
    }

    /** As {@link #holdInitializeBodies()}, for every project listing ({@code tools/call list_projects}) it answers. */
    RequestGate holdListingBodies()
    {
        RequestGate gate = new RequestGate();
        listingBodyGate = gate;
        return gate;
    }

    /**
     * Delays every {@code tools/call list_projects} response by the given number of
     * milliseconds (0 = no delay, the default) before answering - simulates a backend that
     * answers {@code /health} promptly but hangs on a tool call, for testing the registry's
     * discovery timeout and its {@code refresh()} concurrency coalescing.
     *
     * @param delayMillis how long to sleep before answering {@code list_projects}
     */
    public void setListProjectsDelayMillis(long delayMillis)
    {
        this.listProjectsDelayMillis = delayMillis;
    }

    /**
     * Makes {@code initialize} REFUSE: {@code HTTP 200} carrying a JSON-RPC error and no session
     * header - the shape the plugin's session cap answers with. A handshake that looks
     * successful at the HTTP level but issued no session is the case a client must not mistake
     * for a backend that simply does not use sessions.
     *
     * @param refuses whether initialize answers a JSON-RPC error
     */
    public void setRefusesInitialize(boolean refuses)
    {
        this.refusesInitialize = refuses;
    }

    /**
     * Switches between a backend that runs the MCP session layer and one that does not.
     * <p>
     * {@code false} is a plugin from before sessions were validated: {@code initialize} issues
     * no {@code Mcp-Session-Id} and every later call is served without one. {@code true} (the
     * default) is the current plugin: it issues one, answers {@code 400} to a call that presents
     * none and {@code 404} to one that presents an id it did not issue. Flipping it mid-test is
     * how a client that handshook with the old plugin meets the upgraded one.
     *
     * @param issues whether this backend issues and requires a session
     */
    public void setIssuesSessions(boolean issues)
    {
        this.issuesSessions = issues;
    }

    /**
     * Invalidates every session issued so far: the next non-initialize call answers 404
     * until the client re-handshakes. Exercises the proxy's stale-session retry.
     */
    public void invalidateSessions()
    {
        sessionGeneration.incrementAndGet();
        currentSessionId = null;
        liveSessions.clear();
    }

    /**
     * Makes a cancelled {@link #TOOL_WAIT_FOR_CANCEL} drop its connection, as a plugin does that cannot yet end a
     * cancelled call with an empty 202.
     */
    void setDropConnectionOnCancel(boolean drop)
    {
        dropConnectionOnCancel = drop;
    }

    /** @return the sessions closed with {@code DELETE /mcp} */
    List<String> deletedSessions()
    {
        return List.copyOf(deletedSessions);
    }

    /**
     * @param tool the tool name
     * @return the calls of that tool received so far, in arrival order: each with its session and its id as JSON text
     */
    List<ToolCall> toolCalls(String tool)
    {
        return toolCalls.stream().filter(call -> call.tool().equals(tool)).toList();
    }

    /**
     * @param tool the tool name
     * @return the session ids the calls of that tool arrived on, in order
     */
    List<String> toolCallSessions(String tool)
    {
        return toolCalls.stream().filter(call -> call.tool().equals(tool)).map(ToolCall::session).toList();
    }

    /**
     * @param tool the tool name
     * @return the request ids the calls of that tool arrived with, each as its client wrote it, in order
     */
    List<String> toolCallIds(String tool)
    {
        return toolCalls.stream().filter(call -> call.tool().equals(tool)).map(ToolCall::id).toList();
    }

    /** @return the ids, as their clients wrote them, of the {@link #TOOL_WAIT_FOR_CANCEL} calls a cancellation ended */
    List<String> cancelledCallIds()
    {
        return List.copyOf(cancelledCallIds);
    }

    /** @return how many {@code list_projects} calls arrived - each registry scan makes one */
    int listProjectsCount()
    {
        return toolCallIds(ProjectRouter.TOOL_LIST_PROJECTS).size();
    }

    /**
     * Returns how many {@code initialize} requests this fake has served — proves whether
     * a client re-handshook or reused its cached session.
     *
     * @return the initialize request count
     */
    public int getInitializeCount()
    {
        return initializeCount.get();
    }

    private volatile String healthStatus = Backend.HEALTH_STATUS_OK;
    private volatile RequestGate healthGate;

    /**
     * Makes {@code /health} report another status - {@code starting} or {@code degraded}, as the plugin does - or
     * {@code ok} again.
     */
    void setHealthStatus(String status)
    {
        healthStatus = status;
    }

    /**
     * Holds every {@code /health} answer until the returned gate is closed: an EDT too slow to answer its health
     * probe in time, while its port stays open.
     */
    RequestGate holdHealth()
    {
        RequestGate gate = new RequestGate();
        healthGate = gate;
        return gate;
    }

    /** What {@link #answerHealthAsAnotherProgram} makes {@code /health} answer; {@code null} for the EDT answer. */
    private record HealthAnswer(int httpStatus, String body) {}

    private volatile HealthAnswer otherProgram;

    /**
     * Makes {@code /health} answer as a program that is not EDT would - another server that took the port - or, with
     * {@code body == null}, as EDT again.
     *
     * @param httpStatus the HTTP status of the answer
     * @param body the body, served as text; {@code null} restores the EDT answer
     */
    void answerHealthAsAnotherProgram(int httpStatus, String body)
    {
        otherProgram = body == null ? null : new HealthAnswer(httpStatus, body);
    }

    private void handleHealth(HttpExchange exchange) throws IOException
    {
        try
        {
            holdAt(healthGate);
            com.ditrix.edt.mcp.server.protocol.EndpointProof.answer(exchange, proofToken, false);
            HealthAnswer other = otherProgram;
            if (other != null)
            {
                sendPlain(exchange, other.httpStatus(), "text/html", other.body());
                return;
            }
            sendPlain(exchange, 200, McpWire.APPLICATION_JSON, "{\"status\":\"" + healthStatus
                + "\",\"edt_version\":\"fake\",\"padding\":\"" + "x".repeat(answerPaddingBytes) + "\"}");
        }
        finally
        {
            exchange.close();
        }
    }

    private void handleMcp(HttpExchange exchange) throws IOException
    {
        try
        {
            String authorization = exchange.getRequestHeaders().getFirst("Authorization");
            lastAuthorization = authorization;
            boolean authorized = authToken == null || ("Bearer " + authToken).equals(authorization);
            int rejectedStatus = authFailureStatus;
            holdAt(nextRequestGate.getAndSet(null));
            if (!authorized)
            {
                rejectedAuthCount.incrementAndGet();
                sendPlain(exchange, rejectedStatus, McpWire.APPLICATION_JSON, "{\"error\":\"Unauthorized\"}");
                return;
            }
            String endpoint = exchange.getHttpContext().getPath();
            if (McpWire.HTTP_METHOD_DELETE.equals(exchange.getRequestMethod()))
            {
                String closing = exchange.getRequestHeaders().getFirst(McpWire.HEADER_SESSION_ID);
                deleteEndpoints.add(endpoint);
                if (deletesToDrop.getAndUpdate(left -> Math.max(0, left - 1)) > 0)
                {
                    droppedDeletes.incrementAndGet();
                    return;
                }
                holdAt(nextDeleteGate.getAndSet(null));
                holdAt(deleteGate);
                if (closing != null && endpoint.equals(sessionEndpoints.getOrDefault(closing, endpoint)))
                {
                    liveSessions.remove(closing);
                    deletedSessions.add(closing);
                    synchronized (cancellations)
                    {
                        cancellations.notifyAll();
                    }
                }
                if (bookkeepingBodyGate != null)
                {
                    stallInBody(exchange, bookkeepingBodyGate);
                    return;
                }
                sendPlain(exchange, 200, "text/plain", "");
                return;
            }
            if (!McpWire.HTTP_METHOD_POST.equals(exchange.getRequestMethod()))
            {
                sendPlain(exchange, 405, "text/plain", "method not allowed");
                return;
            }
            String acceptHeader = exchange.getRequestHeaders().getFirst(McpWire.HEADER_ACCEPT);
            boolean acceptsSse = acceptHeader != null && acceptHeader.contains(McpWire.TEXT_EVENT_STREAM);
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            JsonObject request = Json.parseObject(body);
            String method = request != null && request.get(McpWire.KEY_METHOD) != null
                && request.get(McpWire.KEY_METHOD).isJsonPrimitive() ? request.get(McpWire.KEY_METHOD).getAsString() : "";
            JsonElement id = request == null ? null : request.get(McpWire.KEY_ID);

            if ("2026-07-28".equals(exchange.getRequestHeaders().getFirst("MCP-Protocol-Version")))
            {
                mirrored = exchange.getRequestHeaders();
                modernBody = body;
                stateless.incrementAndGet();
                if (!method.equals(mirrored.getFirst("Mcp-Method")))
                {
                    sendPlain(exchange, 400, McpWire.APPLICATION_JSON, JsonRpc.error(-32020, "Mismatch", 7));
                    return;
                }
                sendPlain(exchange, 200, McpWire.APPLICATION_JSON, body);
                return;
            }
            if (McpWire.METHOD_INITIALIZE.equals(method))
            {
                holdAt(nextInitializeGate.getAndSet(null));
                initializeCount.incrementAndGet();
                initializeEndpoints.add(endpoint);
                if (issuesSessions)
                {
                    exchange.getResponseHeaders().add(McpWire.HEADER_SESSION_ID, issueSessionId(endpoint));
                }
                if (deepInitializeRefusal)
                {
                    sendFramed(exchange, "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"error\":{\"code\":-32603,\"message\":\"no\",\"data\":" //$NON-NLS-1$ //$NON-NLS-2$
                        + TOO_DEEP + "}}", acceptsSse); //$NON-NLS-1$
                    return;
                }
                if (refusesInitialize)
                {
                    // A REFUSED handshake, HTTP 200 - JSON-RPC reports failure inside the body.
                    // Whether a session header came with it is up to the backend: the plugin's
                    // session cap sends none (setIssuesSessions(false) here), while a backend
                    // that mints one first sends both. Neither is a completed handshake.
                    sendFramed(exchange, JsonRpc.error(McpWire.ERROR_INTERNAL, SESSION_LIMIT_REFUSAL, JsonRpc.answerableId(id)),
                        acceptsSse);
                    return;
                }
                sendFramed(exchange, JsonRpc.result(paddedInitializeResult(), JsonRpc.answerableId(id)), acceptsSse,
                    initializeBodyGate);
                return;
            }

            String presented = exchange.getRequestHeaders().getFirst(McpWire.HEADER_SESSION_ID);
            if (issuesSessions)
            {
                if (presented == null || presented.isBlank())
                {
                    // Mirrors the plugin: a call that presents no session at all is 400.
                    sendPlain(exchange, 400, "text/plain", "missing " + McpWire.HEADER_SESSION_ID);
                    return;
                }
                String issued = currentSessionId;
                boolean known = (distinctSessions ? liveSessions.contains(presented) : presented.equals(issued))
                    && endpoint.equals(sessionEndpoints.getOrDefault(presented, endpoint));
                if (!known)
                {
                    // Mirrors the plugin: a call outside a known session is 404.
                    sendPlain(exchange, 404, "text/plain", "session not found");
                    return;
                }
            }

            if (method.startsWith(McpWire.NOTIFICATION_PREFIX))
            {
                if (McpWire.METHOD_CANCELLED.equals(method))
                {
                    holdAt(cancellationGate);
                    JsonObject params = request.get(McpWire.KEY_PARAMS) != null && request.get(McpWire.KEY_PARAMS).isJsonObject()
                        ? request.getAsJsonObject(McpWire.KEY_PARAMS) : new JsonObject();
                    synchronized (cancellations)
                    {
                        cancellations.add(new Cancellation(presented, String.valueOf(params.get(McpWire.KEY_REQUEST_ID)), body));
                        cancellations.notifyAll();
                    }
                }
                if (bookkeepingBodyGate != null)
                {
                    stallInBody(exchange, bookkeepingBodyGate);
                    return;
                }
                exchange.sendResponseHeaders(202, -1);
                return;
            }
            if (McpWire.METHOD_TOOLS_LIST.equals(method))
            {
                toolsListCount.incrementAndGet();
                holdAt(toolsListGate);
                if (refusesToolsList)
                {
                    sendFramed(exchange, JsonRpc.error(McpWire.ERROR_INTERNAL, TOOLS_LIST_REFUSAL, JsonRpc.answerableId(id)),
                        acceptsSse);
                    return;
                }
                sendFramed(exchange, JsonRpc.result(toolsListResult(), JsonRpc.answerableId(id)), acceptsSse);
                return;
            }
            if (McpWire.METHOD_TOOLS_CALL.equals(method))
            {
                handleToolCall(exchange, request, id, acceptsSse, presented, endpoint);
                return;
            }
            if (METHOD_CUT_RESPONSE.equals(method))
            {
                sendCut(exchange);
                return;
            }
            // ping and anything else: an empty result
            sendFramed(exchange, JsonRpc.result(new JsonObject(), JsonRpc.answerableId(id)), acceptsSse);
        }
        finally
        {
            exchange.close();
        }
    }

    private void handleToolCall(HttpExchange exchange, JsonObject request, JsonElement id, boolean acceptsSse,
        String presented, String endpoint) throws IOException
    {
        JsonObject params = request.get(McpWire.KEY_PARAMS) != null && request.get(McpWire.KEY_PARAMS).isJsonObject()
            ? request.getAsJsonObject(McpWire.KEY_PARAMS) : new JsonObject();
        lastToolArguments = Json.obj(params, McpWire.KEY_ARGUMENTS);
        String toolName = params.get(McpWire.KEY_NAME) != null && params.get(McpWire.KEY_NAME).isJsonPrimitive()
            ? params.get(McpWire.KEY_NAME).getAsString() : "";
        // Recorded before anything a test waits on, so a snapshot taken after the wait includes it.
        toolCalls.add(new ToolCall(toolName, String.valueOf(presented), String.valueOf(id), endpoint));
        if (ProjectRouter.TOOL_LIST_PROJECTS.equals(toolName))
        {
            if (queuesListings && awaitInQueue(presented, WireIds.key(id)))
            {
                // Mirrors the plugin: a call cancelled while it waits leaves the queue and ends with an empty 202.
                exchange.sendResponseHeaders(202, -1);
                return;
            }
            holdAt(listingGate);
            sleepIfDelayConfigured();
            switch (listProjectsAnswer)
            {
                case REFUSED:
                    sendPlain(exchange, 200, McpWire.APPLICATION_JSON, JsonRpc.error(McpWire.ERROR_INTERNAL, "EDT cannot take the request now", JsonRpc.answerableId(id)));
                    return;
                case UNAVAILABLE:
                    sendPlain(exchange, 503, "text/plain", "service unavailable");
                    return;
                case BUSY:
                    JsonObject busy = textResult(BUSY_REFUSAL);
                    busy.addProperty(McpWire.KEY_IS_ERROR, true);
                    sendFramed(exchange, JsonRpc.result(busy, JsonRpc.answerableId(id)), acceptsSse);
                    return;
                case LEGACY:
                    sendFramed(exchange, JsonRpc.result(textResult("| Name |\n|---|\n| " + String.join(" |\n| ", projects) + " |"), JsonRpc.answerableId(id)), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        acceptsSse);
                    return;
                case TRUNCATED:
                    String payload = Json.compact(listProjectsResult().get(McpWire.KEY_STRUCTURED_CONTENT));
                    sendFramed(exchange, JsonRpc.result(textResult(payload.substring(0, payload.length() / 2) + "\n\n" //$NON-NLS-1$
                        + ProjectListing.TRUNCATION_MARKER), JsonRpc.answerableId(id)), acceptsSse);
                    return;
                case LISTS:
                default:
                    break;
            }
            JsonObject listed = listProjectsResult();
            Runnable callback = afterNextListProjects;
            afterNextListProjects = null;
            if (callback != null)
            {
                callback.run();
            }
            sendFramed(exchange, JsonRpc.result(listed, JsonRpc.answerableId(id)), acceptsSse, listingBodyGate);
            return;
        }
        if (TOOL_WAIT_FOR_CANCEL.equals(toolName))
        {
            // Mirrors the plugin: the call runs until its own session cancels it, and a cancelled call
            // ends with an empty 202 - no JSON-RPC response.
            if (awaitCancellation(presented, WireIds.key(id)))
            {
                cancelledCallIds.add(String.valueOf(id));
                if (!dropConnectionOnCancel)
                {
                    exchange.sendResponseHeaders(202, -1);
                }
                return;
            }
            sendFramed(exchange, JsonRpc.result(textResult("not cancelled"), JsonRpc.answerableId(id)), acceptsSse);
            return;
        }
        if (TOOL_ECHO_PORT.equals(toolName))
        {
            JsonObject echoed = echoPortResult();
            if (DeliveryMode.PLAIN_TEXT.path().equals(endpoint))
            {
                // The plugin's plain-text delivery of a JSON tool: the whole payload as text, and structured.
                echoed.add(McpWire.KEY_CONTENT, JsonRpc.textContent(Json.compact(echoed.get(McpWire.KEY_STRUCTURED_CONTENT))));
            }
            sendFramed(exchange, JsonRpc.result(echoed, JsonRpc.answerableId(id)), acceptsSse);
            return;
        }
        if (TOOL_CUT_RESPONSE.equals(toolName))
        {
            sendCut(exchange);
            return;
        }
        if (TOOL_LARGE_ANSWER.equals(toolName) || TOOL_LARGE_ANSWER_WITHOUT_LENGTH.equals(toolName)
            || TOOL_LARGE_ANSWER_CUT.equals(toolName))
        {
            sendLarge(exchange, JsonRpc.result(largeResult(), JsonRpc.answerableId(id)), toolName);
            return;
        }
        if (TOOL_DEEP_ANSWER.equals(toolName))
        {
            sendFramed(exchange, "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"result\":{\"structuredContent\":{\"deep\":" //$NON-NLS-1$ //$NON-NLS-2$
                + TOO_DEEP + "}}}", acceptsSse); //$NON-NLS-1$
            return;
        }
        if (TOOL_DROP_CONNECTION.equals(toolName))
        {
            // No response at all: the caller's connection ends with the request accepted and nothing said.
            return;
        }
        if (TOOL_END_WITHOUT_RESULT.equals(toolName))
        {
            // What an older plugin answers a call nobody cancelled when its MCP server stops.
            exchange.sendResponseHeaders(202, -1);
            return;
        }
        sendFramed(exchange, JsonRpc.result(textResult("fake tool '" + toolName + "' executed"), JsonRpc.answerableId(id)), acceptsSse);
    }

    /**
     * A {@code notifications/cancelled} this backend received: the session it came on, its requestId as JSON text
     * exactly as it arrived, and the whole message.
     */
    record Cancellation(String session, String requestId, String body)
    {
        /**
         * Whether it names the request with this id key - by {@link WireIds}, the rule EDT and the proxy name a
         * request by, so that this fake ends exactly the calls a real backend would.
         */
        boolean names(String idKey)
        {
            return idKey != null && idKey.equals(WireIds.key(JsonParser.parseString(requestId)));
        }
    }

    /**
     * How long the proxy's handle a test makes itself ({@link #handleAt}) waits for one call: longer than any wait of a
     * test ({@link Poller}), so a test that fails does so in its own assertion, not in the handle's timeout.
     */
    static final int HANDLE_TIMEOUT_SECONDS = 30;

    /**
     * The proxy's handle on the EDT at a port - a fake that runs there, or nothing at all - made as a registry makes
     * one, without a token: the one way a test builds a {@link Backend} itself.
     *
     * @param port the port
     * @return the handle
     */
    static Backend handleAt(int port)
    {
        return new Backend(port, java.net.http.HttpClient.newHttpClient(), HANDLE_TIMEOUT_SECONDS, null,
            new BackendRegistry.StopMark());
    }

    /** What the plugin refuses an {@code initialize} past its open sessions with - the same text as the proxy's. */
    static final String SESSION_LIMIT_REFUSAL =
        String.format(java.util.Locale.ROOT, McpWire.REFUSAL_SESSION_LIMIT, SessionManager.MAX_SESSIONS);

    /** {@link #SESSION_LIMIT_REFUSAL} without the advice it gives its own client: why, and nothing else. */
    static final String SESSION_LIMIT_REASON = SESSION_LIMIT_REFUSAL.substring(0, SESSION_LIMIT_REFUSAL.indexOf(';'));

    /** Why a busy EDT ({@link ListProjects#BUSY}) did not list its projects: {@link #BUSY_REFUSAL} begins with it. */
    static final String BUSY_WHY = "Not started: EDT is busy"; //$NON-NLS-1$

    /** How long a busy EDT asks for before the same call is repeated, in s: any wait the proxy must not repeat. */
    private static final int BUSY_RETRY_SECONDS = 5;

    /**
     * What a busy EDT answers its project listing with: the plugin's form of a call it refused - why, that nothing
     * ran, and when to repeat it.
     */
    static final String BUSY_REFUSAL = BUSY_WHY + ". " + McpWire.NOTHING_RAN_RETRY_IS_SAFE + " " //$NON-NLS-1$ //$NON-NLS-2$
        + McpWire.retrySameCallIn(BUSY_RETRY_SECONDS);

    /** The tool that answers with this backend's port, so a test can tell which backend served a call. */
    static final String TOOL_ECHO_PORT = "echo_port";

    /** The tool whose response breaks off after its headers and the first bytes of its body. */
    static final String TOOL_CUT_RESPONSE = "cut_response";

    /** The method other than {@code tools/call} whose response breaks off as {@link #TOOL_CUT_RESPONSE}'s does. */
    static final String METHOD_CUT_RESPONSE = "test/cut_response";

    /** The tool whose answer is larger than the proxy holds in memory, sent with its length. */
    static final String TOOL_LARGE_ANSWER = "large_answer";

    /** As {@link #TOOL_LARGE_ANSWER}, chunked: sent without a length. */
    static final String TOOL_LARGE_ANSWER_WITHOUT_LENGTH = "large_answer_without_length";

    /** As {@link #TOOL_LARGE_ANSWER}, broken off after more than the proxy holds in memory, short of its length. */
    static final String TOOL_LARGE_ANSWER_CUT = "large_answer_cut";

    /**
     * How much of {@link #TOOL_LARGE_ANSWER_CUT}'s answer is sent: a byte past what the proxy holds before it
     * writes ({@code MAX_BODY_BYTES + 1}), and short of the whole - the envelope around the padding of
     * {@code MAX_BODY_BYTES} is longer than that one byte.
     */
    static final int LARGE_ANSWER_CUT_AT = McpProxyHandler.MAX_BODY_BYTES + 2;

    /** The tool that takes the request and closes the connection without a response. */
    static final String TOOL_DROP_CONNECTION = "drop_connection";

    /** The tool whose call ends with an empty 202 and no JSON-RPC message, though its client did not cancel it. */
    static final String TOOL_END_WITHOUT_RESULT = "end_without_result";

    /** The tool that runs until its own session cancels it (at most 10 s). */
    static final String TOOL_WAIT_FOR_CANCEL = "wait_for_cancel";

    private final List<Cancellation> cancellations = new java.util.ArrayList<>();
    private volatile RequestGate cancellationGate;
    private volatile RequestGate listingGate;
    /** A value nested deeper than the proxy reads ({@link Json#MAX_DEPTH}). */
    private static final String TOO_DEEP = "[".repeat(Json.MAX_DEPTH + 1) + "]".repeat(Json.MAX_DEPTH + 1); //$NON-NLS-1$ //$NON-NLS-2$

    /** A tool whose {@code structuredContent} is {@link #TOO_DEEP}. */
    static final String TOOL_DEEP_ANSWER = "deep_answer"; //$NON-NLS-1$

    private volatile boolean deepInitializeRefusal;
    private volatile RequestGate bookkeepingBodyGate;

    private volatile boolean bookkeepingBodiesSilent;

    /**
     * Answers every notification and every {@code DELETE} with a body that stalls until the gate is closed.
     *
     * @param silent whether not one byte of the body is sent until then
     */
    RequestGate holdBookkeepingBodies(boolean silent)
    {
        RequestGate gate = new RequestGate();
        bookkeepingBodiesSilent = silent;
        bookkeepingBodyGate = gate;
        return gate;
    }

    private static final int STALLED_BODY_BYTES = 1_000_000;

    private final AtomicInteger bodiesGivenUp = new AtomicInteger();

    /** @return how many of the {@link #holdBookkeepingBodies(boolean) stalled} answers lost their connection to the client */
    int bodiesGivenUp()
    {
        return bodiesGivenUp.get();
    }

    private void stallInBody(HttpExchange exchange, RequestGate gate) throws IOException
    {
        gate.held.incrementAndGet();
        exchange.sendResponseHeaders(200, STALLED_BODY_BYTES);
        try
        {
            // The server keeps the headers of an announced body until the first flush.
            exchange.getResponseBody().flush();
            if (bookkeepingBodiesSilent)
            {
                Poller.quietly(gate.release, RequestGate.MAX_HOLD_SECONDS * 1000);
                // Only a write tells that the client is gone, and the first ones may still be buffered.
                byte[] part = new byte[1000];
                for (int sent = 0; sent < STALLED_BODY_BYTES; sent += part.length)
                {
                    exchange.getResponseBody().write(part);
                    exchange.getResponseBody().flush();
                }
                return;
            }
            while (!Poller.quietly(gate.release, 50))
            {
                exchange.getResponseBody().write('x');
                exchange.getResponseBody().flush();
            }
        }
        catch (IOException e)
        {
            bodiesGivenUp.incrementAndGet();
            throw e;
        }
    }

    /** Refuses every {@code initialize} from now on with an error the proxy cannot read, session header included. */
    void refuseInitializeTooDeepToRead()
    {
        deepInitializeRefusal = true;
    }

    private volatile RequestGate toolsListGate;
    private volatile boolean refusesToolsList;

    /** What {@link #refuseToolsList} answers. */
    static final String TOOLS_LIST_REFUSAL = "no tool list now"; //$NON-NLS-1$

    /** Holds every {@code tools/list} until the returned gate is closed, all other requests being served. */
    RequestGate holdToolsLists()
    {
        RequestGate gate = new RequestGate();
        toolsListGate = gate;
        return gate;
    }

    /** Answers every {@code tools/list} from now on with a JSON-RPC error. */
    void refuseToolsList()
    {
        refusesToolsList = true;
    }
    private volatile boolean queuesListings;
    private final AtomicInteger queuedListings = new AtomicInteger();

    /**
     * A discovery timeout for a test in which a gate keeps one EDT from answering its listing in time and another EDT
     * must answer its own: long enough for an EDT nothing holds to answer on a loaded machine, and shorter than any
     * hold ({@link RequestGate#MAX_HOLD_SECONDS}; {@link Poller#PATIENCE_MS} for {@link #queueListings}), as
     * {@link FakeBackendTest} pins.
     */
    static final int GATED_DISCOVERY_TIMEOUT_SECONDS = 3;

    /**
     * Mirrors the plugin's {@code list_projects} lane with its slots all taken: from now on every listing waits in its
     * queue until its own session cancels it - it then leaves the queue at once - or for at most
     * {@link Poller#PATIENCE_MS}, and is then answered.
     */
    void queueListings()
    {
        queuesListings = true;
    }

    /** @return how many listings wait in the queue of {@link #queueListings} */
    int queuedListings()
    {
        return queuedListings.get();
    }

    /** @return whether the listing was cancelled while it waited in the queue */
    private boolean awaitInQueue(String session, String idKey)
    {
        queuedListings.incrementAndGet();
        try
        {
            return awaitCancellation(session, idKey);
        }
        finally
        {
            queuedListings.decrementAndGet();
        }
    }

    /**
     * Holds every {@code tools/call list_projects} before it is answered, until the returned gate is closed: an EDT
     * slow to list its projects - to a fan-out, to a scan, to a workspace check alike.
     */
    RequestGate holdListings()
    {
        RequestGate gate = new RequestGate();
        listingGate = gate;
        return gate;
    }

    /**
     * Holds every {@code notifications/cancelled} before it is recorded, until the returned gate is closed: a slow
     * backend, while the call it names keeps running. {@link RequestGate#held()} counts the cancellations it held.
     */
    RequestGate holdCancellations()
    {
        RequestGate gate = new RequestGate();
        cancellationGate = gate;
        return gate;
    }

    /** @return the cancellations received so far */
    List<Cancellation> cancellations()
    {
        synchronized (cancellations)
        {
            return List.copyOf(cancellations);
        }
    }

    /** @return how many {@link #TOOL_WAIT_FOR_CANCEL} calls have started */
    int waitingCalls()
    {
        return toolCallIds(TOOL_WAIT_FOR_CANCEL).size();
    }

    /**
     * Mirrors the plugin: the DELETE of a session ends the calls of that session, each with an empty 202. Off by
     * default, so that a test can watch a call outlive its session's DELETE.
     */
    void endCallsOfDeletedSessions()
    {
        endCallsOfDeletedSessions = true;
    }

    /**
     * Waits until no notification to these backends runs or waits. A cancellation or a {@code DELETE} is queued for
     * its backend before the request that caused it is answered, and its sending ends with the backend's answer; so
     * once this returns, every one the proxy was going to send has reached its backend - the end state that proves
     * one was NOT sent.
     *
     * @param backends the backends
     */
    static void notificationsDone(Iterable<Backend> backends) throws InterruptedException
    {
        for (Backend backend : backends)
        {
            Poller.waitUntil("every notification to backend :" + backend.getPort() + " has run", //$NON-NLS-1$ //$NON-NLS-2$
                () -> backend.notificationsUnderWay() == 0);
        }
    }

    private boolean awaitCancellation(String session, String idKey)
    {
        long deadline = System.currentTimeMillis() + Poller.PATIENCE_MS;
        synchronized (cancellations)
        {
            while (true)
            {
                for (Cancellation cancellation : cancellations)
                {
                    if (java.util.Objects.equals(cancellation.session(), session) && cancellation.names(idKey))
                    {
                        return true;
                    }
                }
                if (endCallsOfDeletedSessions && session != null && deletedSessions.contains(session))
                {
                    return true;
                }
                long left = deadline - System.currentTimeMillis();
                if (left <= 0)
                {
                    return false;
                }
                try
                {
                    cancellations.wait(left);
                }
                catch (InterruptedException e)
                {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
        }
    }

    private void sleepIfDelayConfigured()
    {
        long delay = listProjectsDelayMillis;
        if (delay > 0)
        {
            try
            {
                Thread.sleep(delay);
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
            }
        }
    }

    private String issueSessionId(String endpoint)
    {
        int generation = sessionGeneration.get();
        String issued = generation == 0 ? "fake-" + getPort() : "fake-" + getPort() + "-g" + generation;
        if (distinctSessions)
        {
            issued = issued + "-c" + distinctSessionCounter.incrementAndGet();
            liveSessions.add(issued);
        }
        sessionEndpoints.put(issued, endpoint);
        currentSessionId = issued;
        return issued;
    }

    private static JsonObject initializeResult()
    {
        JsonObject serverInfo = new JsonObject();
        serverInfo.addProperty("name", "fake-backend");
        serverInfo.addProperty("version", "0");
        JsonObject capabilities = new JsonObject();
        capabilities.add("tools", new JsonObject());
        JsonObject result = new JsonObject();
        result.addProperty("protocolVersion", "2025-11-25");
        result.add("capabilities", capabilities);
        result.add("serverInfo", serverInfo);
        return result;
    }

    private JsonObject paddedInitializeResult()
    {
        JsonObject result = initializeResult();
        result.addProperty("padding", "x".repeat(answerPaddingBytes));
        return result;
    }

    private static JsonObject toolsListResult()
    {
        JsonArray tools = new JsonArray();
        tools.add(toolDescriptor("fake_tool_one", "First fake tool"));
        JsonObject echoPort = toolDescriptor(TOOL_ECHO_PORT, "Echoes the port of the backend that served the call");
        // A structured result, as the plugin's JSON tools declare it.
        JsonObject outputSchema = new JsonObject();
        outputSchema.addProperty("type", "object");
        echoPort.add("outputSchema", outputSchema);
        tools.add(echoPort);
        JsonObject result = new JsonObject();
        result.add("tools", tools);
        return result;
    }

    private static JsonObject toolDescriptor(String name, String description)
    {
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "object");
        JsonObject tool = new JsonObject();
        tool.addProperty("name", name);
        tool.addProperty("description", description);
        tool.add("inputSchema", schema);
        return tool;
    }

    private JsonObject listProjectsResult()
    {
        JsonArray array = new JsonArray();
        for (String project : projects)
        {
            JsonObject entry = new JsonObject();
            entry.addProperty("name", project);
            entry.addProperty("state", "ready");
            array.add(entry);
        }
        JsonObject structured = new JsonObject();
        structured.addProperty("success", true);
        structured.add("projects", array);
        if (workspace != null)
        {
            structured.addProperty(WorkspaceRouting.WORKSPACE, workspace);
        }
        if (legacyWorkspacePath != null)
        {
            structured.addProperty(WorkspaceRouting.LEGACY_WORKSPACE_PATH, legacyWorkspacePath);
        }
        JsonObject result = textResult("projects listed");
        result.add(McpWire.KEY_STRUCTURED_CONTENT, structured);
        return result;
    }

    /** Reports a workspace id, as a current plugin does. */
    void setWorkspace(String id)
    {
        workspace = id;
    }

    /** Reports the workspace folder instead of an id, as an older plugin does. */
    void setLegacyWorkspacePath(String path)
    {
        legacyWorkspacePath = path;
    }

    JsonObject lastToolArguments()
    {
        return lastToolArguments;
    }

    void afterNextListProjects(Runnable callback)
    {
        afterNextListProjects = callback;
    }

    private JsonObject echoPortResult()
    {
        int port = getPort();
        JsonObject structured = new JsonObject();
        structured.addProperty("success", true);
        structured.addProperty("port", port);
        if (echoPaddingBytes > 0)
        {
            structured.addProperty("padding", "x".repeat(echoPaddingBytes)); //$NON-NLS-1$ //$NON-NLS-2$
        }
        JsonObject result = textResult("port " + port);
        result.add(McpWire.KEY_STRUCTURED_CONTENT, structured);
        return result;
    }

    private static JsonObject textResult(String text)
    {
        JsonObject result = new JsonObject();
        result.add(McpWire.KEY_CONTENT, JsonRpc.textContent(text));
        result.addProperty(McpWire.KEY_IS_ERROR, false);
        return result;
    }

    /**
     * Headers that promise more than is written: closing the exchange then drops the connection - at once, or once
     * {@link #holdCutResponses()} lets it go.
     */
    private void sendCut(HttpExchange exchange) throws IOException
    {
        byte[] head = "{\"jsonrpc\":\"2.0\",".getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add(McpWire.HEADER_CONTENT_TYPE, McpWire.APPLICATION_JSON);
        exchange.sendResponseHeaders(200, head.length + 1000L);
        exchange.getResponseBody().write(head);
        exchange.getResponseBody().flush();
        holdAt(cutGate);
    }

    /** A tool result whose structured payload alone is larger than the proxy holds in memory. */
    private static JsonObject largeResult()
    {
        JsonObject structured = new JsonObject();
        structured.addProperty("padding", "x".repeat(McpProxyHandler.MAX_BODY_BYTES)); //$NON-NLS-1$ //$NON-NLS-2$
        JsonObject result = textResult("large"); //$NON-NLS-1$
        result.add(McpWire.KEY_STRUCTURED_CONTENT, structured);
        return result;
    }

    /** Sends a large answer as plain JSON: with its length, without one, or cut short of its length. */
    private static void sendLarge(HttpExchange exchange, String json, String tool) throws IOException
    {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add(McpWire.HEADER_CONTENT_TYPE, McpWire.APPLICATION_JSON);
        exchange.sendResponseHeaders(200, TOOL_LARGE_ANSWER_WITHOUT_LENGTH.equals(tool) ? 0 : bytes.length);
        OutputStream out = exchange.getResponseBody();
        if (TOOL_LARGE_ANSWER_CUT.equals(tool))
        {
            out.write(bytes, 0, LARGE_ANSWER_CUT_AT);
            out.flush();
            return;
        }
        try (out)
        {
            out.write(bytes);
        }
    }

    /**
     * Sends one JSON-RPC response framed per the request's {@code Accept} header: SSE when
     * {@code sse} is {@code true}, a bare plain-JSON body (status 200,
     * {@code Content-Type: application/json}) otherwise.
     */
    private static void sendFramed(HttpExchange exchange, String json, boolean sse) throws IOException
    {
        if (sse)
        {
            sendSseRaw(exchange, json);
        }
        else
        {
            sendPlain(exchange, 200, McpWire.APPLICATION_JSON, json);
        }
    }

    /** As {@link #sendFramed(HttpExchange, String, boolean)}; a gate holds the body before its last byte. */
    private static void sendFramed(HttpExchange exchange, String json, boolean sse, RequestGate bodyGate)
        throws IOException
    {
        if (bodyGate == null)
        {
            sendFramed(exchange, json, sse);
            return;
        }
        byte[] bytes = (sse ? SseBody.sseEvent(1, json) : json).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add(McpWire.HEADER_CONTENT_TYPE, sse ? McpWire.TEXT_EVENT_STREAM
            : McpWire.APPLICATION_JSON);
        exchange.sendResponseHeaders(200, bytes.length);
        try (OutputStream os = exchange.getResponseBody())
        {
            os.write(bytes, 0, bytes.length - 1);
            os.flush();
            holdAt(bodyGate);
            os.write(bytes, bytes.length - 1, 1);
        }
    }

    private static void sendSseRaw(HttpExchange exchange, String data) throws IOException
    {
        // The plugin's SSE framing, which the proxy's own writer is pinned to.
        byte[] bytes = SseBody.sseEvent(1, data).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add(McpWire.HEADER_CONTENT_TYPE, McpWire.TEXT_EVENT_STREAM);
        exchange.getResponseHeaders().add(McpWire.HEADER_CACHE_CONTROL, McpWire.VALUE_NO_CACHE);
        exchange.sendResponseHeaders(200, bytes.length);
        try (OutputStream os = exchange.getResponseBody())
        {
            os.write(bytes);
        }
    }

    private static void sendPlain(HttpExchange exchange, int status, String contentType, String body)
        throws IOException
    {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add(McpWire.HEADER_CONTENT_TYPE, contentType);
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody())
        {
            os.write(bytes);
        }
    }
}
