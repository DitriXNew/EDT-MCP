/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.proxy;

import java.io.IOException;
import java.net.ProxySelector;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;
import java.util.logging.Level;
import java.util.logging.Logger;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * Discovery registry of running EDT-MCP instances.
 * <p>
 * {@link #refresh()} port-scans the configured range, health-probes every port, asks each
 * live backend for its workspace projects ({@code list_projects}, bounded by the SHORT
 * {@link #DISCOVERY_TIMEOUT_SECONDS} so one backend hung on a tool call cannot stall the
 * whole scan), and atomically swaps in a new immutable routing snapshot: the live backend
 * list, the project-to-backend owner map, and the duplicate-project map. Readers always see
 * a consistent snapshot; a failed or mid-flight refresh never exposes a half-built state.
 * <p>
 * {@link Backend} instances are cached per port across refreshes so their MCP sessions
 * survive periodic rescans (no re-handshake every cycle).
 * <p>
 * {@link #refresh()} is called concurrently from the periodic scheduler AND from every HTTP
 * thread's on-miss rescan ({@link ProjectRouter}); see its javadoc for how overlapping calls
 * coalesce into a single scan without starving a legitimate sequential rescan.
 */
public final class BackendRegistry
{
    private static final Logger LOGGER = Logger.getLogger(BackendRegistry.class.getName());

    /** Connect timeout for all backend HTTP traffic; a dead port must fail a scan fast. */
    private static final int CONNECT_TIMEOUT_SECONDS = 2;

    /**
     * Timeout, in seconds, for the internal {@code list_projects} call a scan makes to each
     * live backend. Deliberately SHORT and independent of {@link ProxyConfig#backendTimeoutSeconds}
     * (the end-user routed-call budget, 600s by default): discovery only needs to know whether a
     * backend answers promptly, and a backend that answers {@code /health} but hangs on a tool
     * call must not be able to wedge the single-threaded periodic refresh, {@code Main}'s
     * synchronous first refresh (delays server start), or the inline on-miss rescan running on
     * the HTTP request thread ({@link ProjectRouter#route}).
     */
    private static final int DISCOVERY_TIMEOUT_SECONDS = 10;

    /** The discovery timeout in effect; package-visible so a test can shorten it. */
    int discoveryTimeoutSeconds = DISCOVERY_TIMEOUT_SECONDS;

    /**
     * How long a just-built snapshot is considered fresh enough that a caller who had to WAIT
     * for an in-flight scan can reuse it instead of starting a duplicate one right behind it.
     * This absorbs an on-miss stampede (many HTTP threads missing the same or different
     * projects at once, or the periodic cycle colliding with one of them) without delaying
     * anything: the periodic cycle ({@link ProxyConfig#refreshSeconds}) is an order of
     * magnitude longer than this window. See {@link #refresh()} for exactly when this applies
     * - a caller that finds the scan lock FREE always performs a real scan, so a legitimate
     * sequential on-miss rescan (e.g. right after a hot-plugged backend started) is never
     * starved by this debounce.
     */
    private static final long DEBOUNCE_MILLIS = 1000;

    /** {@code list_projects} argument selecting the machine payload. */
    private static final String ARG_FORMAT = "format"; //$NON-NLS-1$

    /** {@link #ARG_FORMAT} value asking for the machine-readable project list. */
    private static final String FORMAT_JSON = "json"; //$NON-NLS-1$

    private final ProxyConfig cfg;
    private final HttpClient client;

    /** Per-port backend cache: instances (and their sessions) survive refreshes. */
    private final Map<Integer, Backend> backendsByPort = new ConcurrentHashMap<>();

    /** Guards the scan body so at most one thread scans at a time; see {@link #refresh()}. */
    private final ReentrantLock scanLock = new ReentrantLock();

    /** Test seam: counts how many times the scan body actually ran (debounced/coalesced
     * calls do not increment it). Package-private for direct assertion in concurrency tests. */
    private final AtomicInteger scanCount = new AtomicInteger(0);

    private volatile Snapshot snapshot = Snapshot.EMPTY;
    private volatile String cachedToolsList;
    private volatile long lastRefreshMillis;

    /** Test seam: when set, {@link #refresh()} runs this instead of scanning real ports. */
    private volatile Runnable refreshOverride;

    /**
     * Creates a registry scanning the range configured in {@code cfg}.
     *
     * @param cfg the proxy configuration (scan range, per-call timeout, refresh period)
     */
    public BackendRegistry(ProxyConfig cfg)
    {
        this.cfg = cfg;
        this.client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(CONNECT_TIMEOUT_SECONDS))
            .proxy(ProxySelector.of(null))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();
    }

    /**
     * Returns the proxy configuration this registry was built with (scan range, timeouts).
     * Exposed so the routing/status layers can report the scan range without re-plumbing
     * the config through every collaborator.
     *
     * @return the proxy configuration
     */
    public ProxyConfig getConfig()
    {
        return cfg;
    }

    /**
     * Rescans the configured port range and atomically rebuilds the routing snapshot,
     * coalescing overlapping calls into a single scan.
     * <p>
     * For every port in {@code scanFrom..scanTo} (inclusive): probe {@code /health}; when
     * live, fetch the backend's project names via {@code list_projects}. A backend whose
     * project list cannot be fetched stays LIVE (it is still reachable for unscoped calls and
     * fan-out) with its projects UNKNOWN - not "none": see {@link BackendView#projectsKnown()}.
     * The new snapshot replaces the old one in a single volatile write, so readers never observe
     * a half-updated registry.
     * <p>
     * <b>Concurrency.</b> A caller that acquires {@link #scanLock} uncontended (the common
     * case for a lone periodic tick, or a sequential on-miss rescan such as the one right
     * after a hot-plugged backend started) ALWAYS performs a real scan - never starved or
     * skipped just because a previous scan finished recently. A caller that instead finds a
     * scan already IN FLIGHT waits for it, then, once it holds the lock, reuses that scan's
     * result when it is still fresher than {@link #DEBOUNCE_MILLIS} instead of starting a
     * redundant duplicate scan right behind it. This is what absorbs an on-miss stampede
     * (several HTTP threads missing at once) without ever delaying a genuinely new scan.
     */
    public void refresh()
    {
        if (scanLock.tryLock())
        {
            try
            {
                doScan();
            }
            finally
            {
                scanLock.unlock();
            }
            return;
        }

        // Another thread is scanning right now - wait for it, then decide whether its
        // result is fresh enough to reuse instead of scanning again immediately behind it.
        scanLock.lock();
        try
        {
            if (System.currentTimeMillis() - lastRefreshMillis >= DEBOUNCE_MILLIS)
            {
                doScan();
            }
        }
        finally
        {
            scanLock.unlock();
        }
    }

    /**
     * Performs one real scan (or runs the test override) and swaps in the resulting
     * snapshot. Always called with {@link #scanLock} held, so at most one invocation runs at
     * a time; {@link #scanCount} is incremented exactly once per call, regardless of whether
     * the scan finds anything.
     */
    private void doScan()
    {
        scanCount.incrementAndGet();

        Runnable override = refreshOverride;
        if (override != null)
        {
            override.run();
            lastRefreshMillis = System.currentTimeMillis();
            return;
        }

        List<Backend> live = new ArrayList<>();
        Map<String, List<Backend>> holders = new LinkedHashMap<>();
        Map<Integer, String> workspaces = new LinkedHashMap<>();
        List<Integer> unsupported = new ArrayList<>();
        List<Integer> truncated = new ArrayList<>();
        List<Integer> unanswered = new ArrayList<>();
        for (int port = cfg.scanFrom; port <= cfg.scanTo; port++)
        {
            if (Thread.currentThread().isInterrupted())
            {
                break;
            }
            Backend backend = backendsByPort.computeIfAbsent(port,
                p -> new Backend(p, client, cfg.backendTimeoutSeconds, cfg.credentials.backendToken(p)));
            if (!backend.probeHealth())
            {
                continue;
            }
            live.add(backend);
            ProjectsProbe probe = fetchProjectNames(backend, discoveryTimeoutSeconds);
            if (probe.workspacePath != null)
            {
                workspaces.put(port, probe.workspacePath);
            }
            if (!probe.answered)
            {
                unanswered.add(backend.getPort());
            }
            else if (probe.truncated)
            {
                truncated.add(backend.getPort());
            }
            else if (!probe.supported)
            {
                unsupported.add(backend.getPort());
            }
            for (String project : probe.names)
            {
                holders.computeIfAbsent(project, k -> new ArrayList<>()).add(backend);
            }
        }

        Snapshot previous = snapshot;
        snapshot = Snapshot.build(live, holders, unsupported, truncated, unanswered, workspaces);
        lastRefreshMillis = System.currentTimeMillis();
        logChange(previous, snapshot);
    }

    /**
     * Test seam: reports how many times the real scan body ({@link #doScan()}) actually ran,
     * so a concurrency test can prove overlapping {@link #refresh()} calls coalesced into a
     * single scan. Package-private on purpose.
     *
     * @return the number of completed scans (real or overridden) since construction
     */
    int scanCount()
    {
        return scanCount.get();
    }

    /**
     * Returns the live backends of the current snapshot, in ascending port order.
     *
     * @return an unmodifiable snapshot list; never {@code null}
     */
    public List<Backend> live()
    {
        return snapshot.live;
    }

    /**
     * Returns every backend this registry has created - live or missed by the latest scan - whose state
     * (client sessions above all) survives refreshes.
     *
     * @return a snapshot list; never {@code null}
     */
    List<Backend> known()
    {
        return List.copyOf(backendsByPort.values());
    }

    /** One immutable view keeps workspace identity and projects on the same discovery snapshot. */
    List<BackendView> backendViews()
    {
        Snapshot current = snapshot;
        List<BackendView> views = new ArrayList<>();
        for (Backend backend : current.live)
        {
            views.add(new BackendView(backend, current.workspaces.get(backend.getPort()),
                current.projectsByPort.get(backend.getPort()), !current.unanswered.contains(backend.getPort())));
        }
        Runnable afterRead = afterViewsReadForTest;
        if (afterRead != null)
        {
            afterRead.run();
        }
        return List.copyOf(views);
    }

    /**
     * Test seam: runs right after {@link #backendViews()} has read its snapshot, so a test can publish another
     * one at exactly that point - what a refresh does to a caller that reads the registry twice.
     */
    volatile Runnable afterViewsReadForTest;

    /**
     * One live backend as one snapshot saw it.
     *
     * @param backend the backend
     * @param workspacePath the workspace it reported, or {@code null}
     * @param projects the projects it listed
     * @param projectsKnown {@code false} when its last project listing got no answer - a timeout, a broken
     *            connection, a refused request, a tool error such as "EDT is busy". Its projects are then UNKNOWN,
     *            which is not "none": it may hold a project that another backend is known to hold, so a call
     *            naming only that project cannot be routed safely. Carried with the view, so that a routing
     *            decision reads "who holds it" and "whose answer is missing" from the same snapshot. One answered
     *            listing makes it {@code true} again; a backend whose {@code /health} stops answering is not live
     *            at all, and one that refuses the proxy's credentials is known to serve nothing.
     */
    record BackendView(Backend backend, String workspacePath, List<String> projects, boolean projectsKnown)
    {
    }

    /**
     * Resolves the backend that owns a project. When a project is served by MULTIPLE
     * backends this returns the lowest-port holder; callers that must not route an
     * ambiguous project check {@link #duplicateProjects()} first.
     *
     * @param projectName the EDT project name
     * @return the owning backend, or {@code null} when no live backend serves the project
     */
    public Backend byProject(String projectName)
    {
        return projectName == null ? null : snapshot.owners.get(projectName);
    }

    /**
     * Returns the projects served by MORE than one live backend.
     *
     * @return an unmodifiable map of project name to the ascending ports holding it;
     *         only entries with two or more ports are present
     */
    public Map<String, List<Integer>> duplicateProjects()
    {
        return snapshot.duplicates;
    }

    /**
     * Returns all project names known to the current snapshot, sorted alphabetically.
     *
     * @return an unmodifiable sorted list; never {@code null}
     */
    public List<String> knownProjects()
    {
        return snapshot.knownProjects;
    }

    /**
     * Returns the projects of every live backend, keyed by ascending port. A live backend
     * with no (fetchable) projects maps to an empty list; a duplicated project appears
     * under every backend that holds it. Used to render actionable routing errors and the
     * {@code router_status} payload.
     *
     * @return an unmodifiable map of port to its sorted project names
     */
    public Map<Integer, List<String>> projectsByPort()
    {
        return snapshot.projectsByPort;
    }

    /**
     * Ports of live backends that DO support the machine project list but whose last answer was CUT
     * by the output size cap, so it could not be parsed. Reported separately from
     * {@link #unsupportedBackends()}: the fix is a smaller list, not a plugin upgrade.
     *
     * @return the ascending ports, possibly empty
     */
    public List<Integer> truncatedBackends()
    {
        return snapshot.truncated;
    }

    /**
     * Both unroutable-backend classifications taken from ONE snapshot.
     * <p>
     * Reading {@link #unsupportedBackends()} and {@link #truncatedBackends()} separately can straddle
     * a refresh and report the same port in both lists, which would tell the operator two different
     * causes for one backend.
     *
     * @return the classifications of the current snapshot
     */
    public UnroutableBackends unroutableBackends()
    {
        Snapshot current = snapshot;
        return new UnroutableBackends(current.unsupported, current.truncated);
    }

    /** The ports that cannot serve routing, by cause - see {@link #unroutableBackends()}. */
    public static final class UnroutableBackends
    {
        private final List<Integer> unsupported;
        private final List<Integer> truncated;

        private UnroutableBackends(List<Integer> unsupported, List<Integer> truncated)
        {
            this.unsupported = unsupported;
            this.truncated = truncated;
        }

        /** @return ports whose plugin has no machine project list at all */
        public List<Integer> unsupported()
        {
            return unsupported;
        }

        /** @return ports whose machine project list was CUT by the output size cap */
        public List<Integer> truncated()
        {
            return truncated;
        }
    }

    /**
     * The backend whose {@code tools/list} the proxy should publish: the lowest-port live backend
     * that supports the machine contract, falling back to the lowest-port live one when none does.
     * <p>
     * In a mixed-version fleet the lowest port may run an old plugin, and publishing ITS descriptors
     * would advertise a {@code list_projects} without the {@code format} parameter - hiding the
     * machine contract from schema-driven clients even though the proxy and the other backends
     * support it.
     *
     * @return the donor backend, or {@code null} when no live backend is eligible
     */
    public Backend toolsListDonor()
    {
        List<Backend> candidates = toolsListDonors();
        return candidates.isEmpty() ? null : candidates.get(0);
    }

    /** Eligible donors from one snapshot, preferring the machine contract and then ascending ports. */
    List<Backend> toolsListDonors()
    {
        Snapshot current = snapshot;
        List<Backend> candidates = new ArrayList<>();
        for (Backend backend : current.live)
        {
            if (backend.authenticationError() == null)
            {
                candidates.add(backend);
            }
        }
        candidates.sort(java.util.Comparator.comparing(backend -> current.unsupported.contains(backend.getPort())));
        return List.copyOf(candidates);
    }

    /**
     * Ports of live backends whose EDT-MCP plugin does NOT support the machine project list
     * ({@code list_projects} with {@code format=json}) - an unsupported plugin version. Their
     * projects cannot be routed; surfaced so a routing failure can say so instead of just
     * "unknown project".
     *
     * @return an unmodifiable list of ports, ascending; empty when every live backend is supported
     */
    public List<Integer> unsupportedBackends()
    {
        return snapshot.unsupported;
    }

    /**
     * Returns the last successfully forwarded raw {@code tools/list} JSON-RPC response,
     * kept so the proxy can keep serving a tool list while zero backends are alive.
     *
     * @return the cached raw response, or {@code null} when none was stored yet
     */
    public String cachedToolsListResponse()
    {
        return cachedToolsList;
    }

    /**
     * Stores a raw {@code tools/list} JSON-RPC response for later zero-backend serving.
     * Called by the request handler after a successful forward.
     *
     * @param raw the raw JSON-RPC response string
     */
    public void cacheToolsListResponse(String raw)
    {
        this.cachedToolsList = raw;
    }

    /**
     * Returns the wall-clock time of the last completed {@link #refresh()}.
     *
     * @return epoch milliseconds, or {@code 0} when no refresh ran yet
     */
    public long lastRefreshMillis()
    {
        return lastRefreshMillis;
    }

    /**
     * Schedules {@link #refresh()} at the configured fixed delay on the given executor.
     * A failing refresh is logged and never kills the schedule.
     *
     * @param ses the executor that owns the periodic task
     */
    public void startPeriodicRefresh(ScheduledExecutorService ses)
    {
        ses.scheduleWithFixedDelay(() -> {
            try
            {
                refresh();
            }
            catch (RuntimeException e)
            {
                LOGGER.log(Level.WARNING, "Periodic backend refresh failed", e); //$NON-NLS-1$
            }
        }, cfg.refreshSeconds, cfg.refreshSeconds, TimeUnit.SECONDS);
    }

    /**
     * Test seam: replaces the scan performed by {@link #refresh()} with the given action
     * (typically one that calls {@link #installStateForTest}). {@code null} restores the
     * real port scan. Package-private on purpose — production code never calls this.
     *
     * @param override the refresh replacement, or {@code null} for the real scan
     */
    void setRefreshForTest(Runnable override)
    {
        this.refreshOverride = override;
    }

    /**
     * Test seam: installs a routing snapshot directly, bypassing the port scan, so router
     * rules can be unit-tested without sockets. Package-private on purpose.
     *
     * @param liveBackends the backends to expose as live (any order; sorted by port here)
     * @param projectHolders project name to the backends holding it (any order)
     */
    void installStateForTest(List<Backend> liveBackends, Map<String, List<Backend>> projectHolders)
    {
        installStateForTest(liveBackends, projectHolders, List.of());
    }

    /**
     * As {@link #installStateForTest(List, Map)}, but marking some ports as running a plugin without
     * the machine project list - so donor selection and the operator-facing notes can be tested.
     *
     * @param liveBackends the backends to expose as live (any order; sorted by port here)
     * @param projectHolders project name to the backends holding it (any order)
     * @param unsupportedPorts ports whose plugin does not support the machine list
     */
    void installStateForTest(List<Backend> liveBackends, Map<String, List<Backend>> projectHolders,
        List<Integer> unsupportedPorts)
    {
        snapshot = Snapshot.build(liveBackends, projectHolders, unsupportedPorts);
    }

    /**
     * As {@link #installStateForTest(List, Map)}, with the ports whose project listing got no answer and the
     * workspace each backend reported - so the routing rules that depend on them can be tested without sockets.
     *
     * @param liveBackends the backends to expose as live (any order; sorted by port here)
     * @param projectHolders project name to the backends holding it (any order)
     * @param unansweredPorts ports whose projects are unknown
     * @param workspaces port to the workspace path that backend reported
     */
    void installStateForTest(List<Backend> liveBackends, Map<String, List<Backend>> projectHolders,
        List<Integer> unansweredPorts, Map<Integer, String> workspaces)
    {
        snapshot = Snapshot.build(liveBackends, projectHolders, List.of(), List.of(), unansweredPorts, workspaces);
    }

    /**
     * Fetches a backend's project names via {@code list_projects}, defensively: any
     * transport failure, refused request or tool error yields {@link ProjectsProbe#unanswered()} and the backend
     * stays live. Bounded by the SHORT discovery timeout rather than the backend's own end-user
     * {@link ProxyConfig#backendTimeoutSeconds} - a backend that answers {@code /health} but
     * hangs on this call must not be able to stall the whole scan.
     *
     * @param backend the live backend to query
     * @param timeoutSeconds how long to wait for its answer
     * @return the project names; unanswered on any failure
     */
    private static ProjectsProbe fetchProjectNames(Backend backend, int timeoutSeconds)
    {
        try
        {
            // Ask for the MACHINE format: a plugin that supports it answers with
            // structuredContent.projects. One that ignores the parameter (an older MCP version)
            // answers with the human Markdown only - which this proxy deliberately does NOT parse;
            // such a backend is reported as an unsupported plugin version instead.
            JsonObject arguments = new JsonObject();
            arguments.addProperty(ARG_FORMAT, FORMAT_JSON);
            Backend.ToolResponse response = backend.callTool("list_projects", arguments, timeoutSeconds, null); //$NON-NLS-1$
            String raw = response.body();
            if (response.status() / 100 != 2 || Json.isJsonRpcError(raw))
            {
                // The request itself was refused - an HTTP failure, a JSON-RPC error. That says nothing about the
                // plugin's version and nothing about the workspace: the listing went unanswered.
                LOGGER.log(Level.FINE, "list_projects(format=json) was refused on backend :" + backend.getPort() //$NON-NLS-1$
                    + " (HTTP " + response.status() + ") - its projects are unknown"); //$NON-NLS-1$ //$NON-NLS-2$
                return ProjectsProbe.unanswered();
            }
            if (isToolError(raw))
            {
                // A CURRENT plugin can fail this call transiently (its own ToolResult.error - "EDT is busy"
                // above all). That is not evidence of an unsupported version, and not an empty workspace
                // either: its projects are unknown (checked FIRST, so a failed response carrying a
                // partial/stale projects array cannot register names) until the next scan gets an answer.
                LOGGER.log(Level.FINE, "list_projects(format=json) returned a tool error on backend :" //$NON-NLS-1$
                    + backend.getPort() + " - its projects are unknown"); //$NON-NLS-1$
                return ProjectsProbe.unanswered();
            }
            if (!hasStructuredProjects(raw))
            {
                JsonObject result = Json.obj(Json.parseObject(Backend.stripSseFraming(raw)), "result"); //$NON-NLS-1$
                if (hasTruncatedMachineProjects(result))
                {
                    // A CURRENT plugin whose payload the output cap cut in half. Telling the operator
                    // to upgrade would send them after the wrong problem.
                    LOGGER.warning("Backend :" + backend.getPort() //$NON-NLS-1$
                        + " answered list_projects(format=json) with a project list that was CUT by" //$NON-NLS-1$
                        + " the output size cap, so it no longer parses; its projects are not" //$NON-NLS-1$
                        + " routable until the list gets smaller."); //$NON-NLS-1$
                    return ProjectsProbe.truncated();
                }
                LOGGER.warning("Backend :" + backend.getPort() //$NON-NLS-1$
                    + " did not answer list_projects(format=json) with a machine project list" //$NON-NLS-1$
                    + " - unsupported EDT-MCP plugin version; its projects are not routable."); //$NON-NLS-1$
                return ProjectsProbe.unsupported();
            }
            JsonObject result = Json.obj(Json.parseObject(Backend.stripSseFraming(raw)), "result"); //$NON-NLS-1$
            return new ProjectsProbe(parseProjectNames(raw), true, false,
                WorkspaceRouting.workspacePath(machinePayload(result)));
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            return ProjectsProbe.unanswered();
        }
        catch (Backend.AuthenticationException e)
        {
            // An answer, and a lasting one: this backend refuses the proxy's credentials, so nothing can be
            // routed to it at all. It is reported as such (Backend.authenticationError) and, unlike a backend
            // that is merely busy, does not hold up the routing of the others.
            LOGGER.log(Level.FINE, "list_projects was refused on backend :" + backend.getPort(), e); //$NON-NLS-1$
            return ProjectsProbe.unauthenticated();
        }
        catch (IOException | RuntimeException e)
        {
            LOGGER.log(Level.FINE,
                "list_projects failed on backend :" + backend.getPort() + " - its projects are unknown", e); //$NON-NLS-1$ //$NON-NLS-2$
            return ProjectsProbe.unanswered();
        }
    }

    /**
     * Whether a raw {@code list_projects} response carries the machine contract
     * {@code result.structuredContent.projects} (a JSON array). Its ABSENCE means the backend's
     * plugin predates the {@code format=json} parameter - an unsupported MCP version for routing.
     *
     * @param rawResponse the raw JSON-RPC response string; may be anything
     * @return {@code true} when the structured projects array is present
     */
    static boolean hasStructuredProjects(String rawResponse)
    {
        return machineProjects(rawResponse) != null;
    }

    /**
     * The machine project list of a {@code list_projects(format=json)} response, or {@code null} when
     * the backend did not produce one (its plugin predates {@code format=json}).
     * <p>
     * Read from {@code result.structuredContent.projects} normally, and - when the backend runs in
     * PLAIN-TEXT mode (the Cursor-compatibility preference, which delivers a JSON tool result as
     * text instead of structuredContent) - from the JSON carried in {@code result.content[*].text}.
     * That is the SAME machine contract in the other transport channel, not a Markdown fallback: a
     * current plugin with plain-text mode enabled must not be misreported as an unsupported version.
     *
     * @param rawResponse the raw JSON-RPC response string; may be anything
     * @return the projects array, or {@code null} when the machine contract is absent
     */
    private static JsonArray machineProjects(String rawResponse)
    {
        JsonObject response = Json.parseObject(rawResponse);
        return response == null ? null : machineProjects(Json.obj(response, "result")); //$NON-NLS-1$
    }

    /**
     * The result-object form of {@link #machineProjects(String)}, shared with the fan-out merge so
     * both paths accept the machine list from {@code structuredContent} AND from plain-text mode.
     *
     * @param result the JSON-RPC {@code result} object (may be {@code null})
     * @return the projects array, or {@code null} when the machine contract is absent
     */
    static JsonArray machineProjects(JsonObject result)
    {
        return projectsArray(machinePayload(result));
    }

    /** The complete machine payload, from structured or plain-text transport. */
    static JsonObject machinePayload(JsonObject result)
    {
        if (result == null)
        {
            return null;
        }
        JsonObject structured = Json.obj(result, "structuredContent"); //$NON-NLS-1$
        if (projectsArray(structured) != null)
        {
            return structured;
        }
        // Plain-text mode: the same JSON payload arrives as content text.
        JsonElement content = result.get("content"); //$NON-NLS-1$
        if (content == null || !content.isJsonArray())
        {
            return null;
        }
        for (JsonElement item : content.getAsJsonArray())
        {
            if (!item.isJsonObject())
            {
                continue;
            }
            JsonObject text = Json.parseObject(Json.str(item.getAsJsonObject(), "text")); //$NON-NLS-1$
            if (projectsArray(text) != null)
            {
                return text;
            }
        }
        return null;
    }

    /** The notice the plugin appends when its output size guard cuts a result. */
    private static final String TRUNCATION_MARKER = "[OUTPUT TRUNCATED]"; //$NON-NLS-1$

    /**
     * Whether a result carries a machine payload that was CUT by the output cap: the content text
     * begins like the {@code {"success":...,"projects":[...]}} envelope but no longer parses.
     * <p>
     * Only a plain-text-mode backend can hit this - there the payload travels as content text and is
     * capped like any other text. Such a backend is NOT an old plugin without the machine list, and
     * saying so would send the operator after the wrong problem.
     *
     * @param result the {@code result} object of a {@code list_projects} response
     * @return {@code true} when a machine payload is present but unparseable
     */
    static boolean hasTruncatedMachineProjects(JsonObject result)
    {
        if (result == null || machineProjects(result) != null)
        {
            return false;
        }
        JsonElement content = result.get("content"); //$NON-NLS-1$
        if (content == null || !content.isJsonArray())
        {
            return false;
        }
        for (JsonElement item : content.getAsJsonArray())
        {
            if (!item.isJsonObject())
            {
                continue;
            }
            String text = Json.str(item.getAsJsonObject(), "text"); //$NON-NLS-1$
            if (text == null)
            {
                continue;
            }
            // Both halves are required: the machine envelope's opening AND the plugin's own
            // truncation marker. Text that merely fails to parse is not evidence of a size cut.
            String head = text.stripLeading();
            if (head.startsWith("{") && head.contains("\"projects\"") //$NON-NLS-1$ //$NON-NLS-2$
                && text.contains(TRUNCATION_MARKER))
            {
                return true;
            }
        }
        return false;
    }

    /** The {@code projects} array of a payload object, or {@code null} when absent/not an array. */
    private static JsonArray projectsArray(JsonObject payload)
    {
        if (payload == null)
        {
            return null;
        }
        // A payload that declares FAILURE is not a project list, even if it happens to carry a
        // 'projects' array - accepting it would register phantom projects for routing.
        JsonElement success = payload.get("success"); //$NON-NLS-1$
        if (success != null && success.isJsonPrimitive() && success.getAsJsonPrimitive().isBoolean()
            && !success.getAsBoolean())
        {
            return null;
        }
        JsonElement projects = payload.get("projects"); //$NON-NLS-1$
        return projects != null && projects.isJsonArray() ? projects.getAsJsonArray() : null;
    }

    /**
     * Whether a raw response is a TOOL-LEVEL error ({@code result.isError == true}) - a transient
     * execution failure of a CURRENT plugin, not evidence that the plugin lacks {@code format=json}.
     *
     * @param rawResponse the raw JSON-RPC response string
     * @return {@code true} when the tool reported an error
     */
    static boolean isToolError(String rawResponse)
    {
        JsonObject result = Json.obj(Json.parseObject(rawResponse), "result"); //$NON-NLS-1$
        if (result == null)
        {
            return false;
        }
        JsonElement isError = result.get("isError"); //$NON-NLS-1$
        return isError != null && isError.isJsonPrimitive() && isError.getAsJsonPrimitive().isBoolean()
            && isError.getAsBoolean();
    }

    /**
     * The outcome of probing one backend for its projects: the discovered names, plus whether the
     * backend's plugin SUPPORTS the machine contract at all (an unsupported one contributes no
     * routable projects and is reported to the operator).
     */
    private static final class ProjectsProbe
    {
        final List<String> names;
        final boolean supported;
        final String workspacePath;

        /** The plugin DOES support the machine list, but this answer was cut by the output cap. */
        final boolean truncated;

        /** Whether the backend answered the listing at all; {@code false} leaves its projects unknown. */
        final boolean answered;

        private ProjectsProbe(List<String> names, boolean supported, boolean truncated, String workspacePath)
        {
            this(names, supported, truncated, workspacePath, true);
        }

        private ProjectsProbe(List<String> names, boolean supported, boolean truncated, String workspacePath,
            boolean answered)
        {
            this.names = names;
            this.supported = supported;
            this.truncated = truncated;
            this.workspacePath = workspacePath;
            this.answered = answered;
        }

        static ProjectsProbe unanswered()
        {
            return new ProjectsProbe(List.of(), true, false, null, false);
        }

        static ProjectsProbe unauthenticated()
        {
            return new ProjectsProbe(List.of(), true, false, null);
        }

        static ProjectsProbe unsupported()
        {
            return new ProjectsProbe(List.of(), false, false, null);
        }

        static ProjectsProbe truncated()
        {
            return new ProjectsProbe(List.of(), false, true, null);
        }
    }

    /**
     * Parses the project names out of a raw {@code list_projects} JSON-RPC response:
     * {@code result.structuredContent.projects[*].name}. Any missing level or unexpected
     * shape yields the names collected so far (usually an empty list) — never an exception.
     * Package-private for direct unit testing.
     *
     * @param rawResponse the raw JSON-RPC response string; may be anything
     * @return the project names; never {@code null}
     */
    static List<String> parseProjectNames(String rawResponse)
    {
        List<String> names = new ArrayList<>();
        JsonArray projects = machineProjects(rawResponse);
        if (projects == null)
        {
            return names;
        }
        for (JsonElement element : projects)
        {
            if (!element.isJsonObject())
            {
                continue;
            }
            String name = Json.str(element.getAsJsonObject(), "name"); //$NON-NLS-1$
            if (name != null && !name.isBlank())
            {
                names.add(name);
            }
        }
        return names;
    }

    private static void logChange(Snapshot previous, Snapshot current)
    {
        List<Integer> before = ports(previous.live);
        List<Integer> after = ports(current.live);
        if (!before.equals(after))
        {
            LOGGER.info("Live EDT backends changed: " + before + " -> " + after //$NON-NLS-1$ //$NON-NLS-2$
                + ", projects: " + current.knownProjects); //$NON-NLS-1$
        }
        else
        {
            LOGGER.fine("Backend refresh completed: live=" + after + ", projects=" + current.knownProjects); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    private static List<Integer> ports(List<Backend> backends)
    {
        List<Integer> ports = new ArrayList<>(backends.size());
        for (Backend backend : backends)
        {
            ports.add(backend.getPort());
        }
        return ports;
    }

    /**
     * One immutable, internally consistent routing state. Built off-line and swapped in
     * with a single volatile write, so readers never observe a half-updated registry.
     */
    private static final class Snapshot
    {
        static final Snapshot EMPTY = build(List.of(), Map.of(), List.of());

        final List<Backend> live;
        final Map<String, Backend> owners;
        final Map<String, List<Integer>> duplicates;
        final List<String> knownProjects;
        final Map<Integer, List<String>> projectsByPort;
        final Map<Integer, String> workspaces;
        /** Ports of live backends whose plugin does not support the machine project list. */
        final List<Integer> unsupported;

        /** Ports of live backends that DO support it but whose answer the output cap cut. */
        final List<Integer> truncated;

        /** Ports of live backends whose project listing got no answer: their projects are unknown. */
        final List<Integer> unanswered;

        private Snapshot(List<Backend> live, Map<String, Backend> owners, Map<String, List<Integer>> duplicates,
            List<String> knownProjects, Map<Integer, List<String>> projectsByPort, List<Integer> unsupported,
            List<Integer> truncated, List<Integer> unanswered, Map<Integer, String> workspaces)
        {
            this.unsupported = unsupported;
            this.truncated = truncated;
            this.unanswered = unanswered;
            this.live = live;
            this.owners = owners;
            this.duplicates = duplicates;
            this.knownProjects = knownProjects;
            this.projectsByPort = projectsByPort;
            this.workspaces = workspaces;
        }

        static Snapshot build(List<Backend> liveIn, Map<String, List<Backend>> holders,
            List<Integer> unsupportedIn)
        {
            return build(liveIn, holders, unsupportedIn, List.of());
        }

        static Snapshot build(List<Backend> liveIn, Map<String, List<Backend>> holders,
            List<Integer> unsupportedIn, List<Integer> truncatedIn)
        {
            return build(liveIn, holders, unsupportedIn, truncatedIn, List.of(), Map.of());
        }

        static Snapshot build(List<Backend> liveIn, Map<String, List<Backend>> holders,
            List<Integer> unsupportedIn, List<Integer> truncatedIn, List<Integer> unansweredIn,
            Map<Integer, String> workspaces)
        {
            List<Backend> live = new ArrayList<>(liveIn);
            live.sort(Comparator.comparingInt(Backend::getPort));

            Map<String, Backend> owners = new LinkedHashMap<>();
            Map<String, List<Integer>> duplicates = new LinkedHashMap<>();
            Map<Integer, List<String>> byPort = new TreeMap<>();
            for (Backend backend : live)
            {
                byPort.put(backend.getPort(), new ArrayList<>());
            }

            List<String> projectNames = new ArrayList<>(holders.keySet());
            Collections.sort(projectNames);
            for (String project : projectNames)
            {
                List<Backend> holding = new ArrayList<>(holders.get(project));
                holding.sort(Comparator.comparingInt(Backend::getPort));
                if (holding.isEmpty())
                {
                    continue;
                }
                owners.put(project, holding.get(0));
                if (holding.size() > 1)
                {
                    List<Integer> dupPorts = new ArrayList<>(holding.size());
                    for (Backend backend : holding)
                    {
                        dupPorts.add(backend.getPort());
                    }
                    duplicates.put(project, Collections.unmodifiableList(dupPorts));
                }
                for (Backend backend : holding)
                {
                    // a holder outside the live list (test-injected) still gets an entry
                    byPort.computeIfAbsent(backend.getPort(), p -> new ArrayList<>()).add(project);
                }
            }

            Map<Integer, List<String>> frozenByPort = new LinkedHashMap<>();
            for (Map.Entry<Integer, List<String>> entry : byPort.entrySet())
            {
                Collections.sort(entry.getValue());
                frozenByPort.put(entry.getKey(), Collections.unmodifiableList(entry.getValue()));
            }

            return new Snapshot(
                Collections.unmodifiableList(live),
                Collections.unmodifiableMap(owners),
                Collections.unmodifiableMap(duplicates),
                Collections.unmodifiableList(projectNames),
                Collections.unmodifiableMap(frozenByPort),
                Collections.unmodifiableList(new ArrayList<>(unsupportedIn)),
                Collections.unmodifiableList(new ArrayList<>(truncatedIn)),
                List.copyOf(unansweredIn),
                Map.copyOf(workspaces));
        }
    }
}
