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
import java.util.HashSet;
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


/**
 * Discovery registry of running EDT-MCP instances.
 * <p>
 * {@link #refresh()} port-scans the configured range, health-probes every port, asks each
 * live backend for its workspace projects ({@code list_projects}, bounded by the SHORT
 * {@link #DISCOVERY_TIMEOUT_SECONDS} so one backend hung on a tool call cannot stall the
 * whole scan), and atomically swaps in a new immutable routing snapshot: the live backends, the projects and
 * the workspace each reported, and why the projects of each other one are unknown ({@link ProjectsUnknown}).
 * Who holds a project, and which projects are held twice, are read from one snapshot's {@link #backendViews()}
 * ({@link #holding}, {@link #duplicateProjects}). Readers always see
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

    /** Whether the proxy stops ({@link #stop}): the one mark, shared with every EDT handle this registry makes. */
    private final StopMark stopMark = new StopMark();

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
     * skipped just because a previous scan finished recently - unless the proxy stops: then nothing is scanned
     * ({@link #doScan}). A caller that instead finds a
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
     * snapshot - unless the proxy stops ({@link #stopping()}): a proxy that stops asks no further EDT, a scan cut
     * short publishes nothing, and the snapshot before it stays. Always called with {@link #scanLock} held, so at
     * most one invocation runs at a time; {@link #scanCount} is incremented exactly once per
     * call the stop does not refuse, regardless of whether the scan finds anything.
     */
    private void doScan()
    {
        if (stopping())
        {
            // No EDT is noticed by a proxy that stops: whoever asks for a rescan, nothing is scanned.
            return;
        }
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
        Map<Integer, ProjectsUnknown> unknown = new TreeMap<>();
        Snapshot previous = snapshot;
        for (int port = cfg.scanFrom; port <= cfg.scanTo; port++)
        {
            if (stopping())
            {
                break;
            }
            Backend backend = backendsByPort.computeIfAbsent(port,
                p -> new Backend(p, client, cfg.backendTimeoutSeconds, cfg.credentials.backendToken(p), stopMark));
            Backend.Health health = backend.probeHealth();
            ProjectsProbe probe;
            if (health.unsure() && previous.live.contains(backend))
            {
                // A live EDT whose probe timed out or answered not ok is still there: dropping it for a scan would make a
                // project it shares with another EDT look routable. It stays live, its projects unknown.
                probe = ProjectsProbe.unknown(ProjectsUnknown.of(health));
            }
            else if (health == Backend.Health.OK)
            {
                probe = fetchProjectNames(backend, discoveryTimeoutSeconds);
            }
            else
            {
                continue;
            }
            live.add(backend);
            // A backend that did not answer keeps the workspace it reported last: a call that names it can still
            // select it, and the workspace check before the send confirms it. One whose list was cut or whose plugin
            // gives none keeps no workspace: the check reads the workspace from that same list, so it could never
            // confirm one, and a call naming it is refused here rather than at that check.
            String workspace = ProjectsUnknown.listingOf(probe.unknown()) == Listing.UNANSWERED
                ? previous.workspaces.get(port) : probe.workspace();
            if (workspace != null)
            {
                workspaces.put(port, workspace);
            }
            if (probe.unknown() != null)
            {
                unknown.put(port, probe.unknown());
                // An unanswered listing - refused, or a tool error of a CURRENT plugin ("EDT is busy" above all) -
                // passes with the next scan that gets an answer; a cut or a missing machine list lasts, and the
                // operator is told when it begins or changes, not on every scan.
                if (probe.unknown().listing() != Listing.UNANSWERED && !probe.unknown().equals(previous.unknown.get(port)))
                {
                    LOGGER.info(Json.singleLine(probe.unknown().sentence(port)));
                }
            }
            for (String project : probe.names())
            {
                holders.computeIfAbsent(project, k -> new ArrayList<>()).add(backend);
            }
        }
        if (stopping())
        {
            // A scan the stop cut short knows less than the snapshot it would replace: nothing is published.
            return;
        }

        snapshot = Snapshot.build(live, holders, unknown, workspaces);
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
     * Marks the proxy as stopping, then stops the calls of every EDT it knows ({@link Backend#stopCalls}). The mark
     * comes first and is what tells a stop from an EDT's failure ({@link StopMark#seen}): a thread the stop wakes by
     * closing the body it reads is not interrupted, and one it interrupts may meet a JDK that drops the interrupt.
     * <p>
     * The calls of every EDT are stopped even when stopping those of one fails: that failure loses the answers of
     * that EDT's waiting calls alone, not those of the others.
     *
     * @return the answers of the calls that waited for a thread, and the failure to stop the calls of an EDT
     */
    Stopped stop()
    {
        stopMark.set();
        List<Runnable> answers = new ArrayList<>();
        RuntimeException failure = null;
        for (Backend backend : known())
        {
            try
            {
                answers.addAll(backend.stopCalls());
            }
            catch (RuntimeException e)
            {
                if (failure == null)
                {
                    failure = e;
                }
                else if (failure != e)
                {
                    failure.addSuppressed(e);
                }
            }
        }
        return new Stopped(answers, failure);
    }

    /**
     * What {@link #stop} leaves to whoever stops the proxy.
     *
     * @param answers the answers of the calls that waited for a thread, each to run once
     * @param failure the first failure to stop the calls of an EDT, with those of other EDTs suppressed in it; or
     *            {@code null} when the calls of every EDT stopped
     */
    record Stopped(List<Runnable> answers, RuntimeException failure)
    {
    }

    /** @return whether the proxy stops, as {@link StopMark#seen} tells it for a thread that met no failure */
    boolean stopping()
    {
        return stopMark.seen(null);
    }

    /**
     * @param failure what the current thread met
     * @return whether that failure is the proxy stopping, as {@link StopMark#seen} tells it
     */
    boolean stopping(Throwable failure)
    {
        return stopMark.seen(failure);
    }

    /**
     * Whether the proxy stops: the one fact behind every decision that tells a stop from an EDT's failure, read
     * through {@link #seen} alone. {@link BackendRegistry#stop} sets it once, before it interrupts or closes anything,
     * and nothing unsets it; the registry and every EDT handle it makes share one.
     */
    static final class StopMark
    {
        private volatile boolean set;

        /** Marks the proxy as stopping, for good. */
        void set()
        {
            set = true;
        }

        /**
         * The one test of a stop. Once the proxy is marked as stopping, every failure is the stop's - an EDT that
         * breaks off or times out meanwhile included: its outcome is unknown either way, and a rescan would find
         * nothing the proxy keeps. Short of the mark, the stop is this thread's interrupt, or a failure that
         * interrupt caused, the read it woke having taken the interrupt: nothing else in the proxy interrupts a
         * thread, and the periodic scan's scheduler is stopped before the mark is set.
         *
         * @param failure what the current thread met, or {@code null} when it met none
         * @return whether it is the proxy stopping
         */
        boolean seen(Throwable failure)
        {
            return set || Thread.currentThread().isInterrupted()
                || failure instanceof java.nio.channels.ClosedByInterruptException
                || failure != null && failure.getCause() instanceof InterruptedException;
        }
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
        List<BackendView> views = views(snapshot);
        Runnable afterRead = afterViewsReadForTest;
        if (afterRead != null)
        {
            afterRead.run();
        }
        return views;
    }

    private static List<BackendView> views(Snapshot current)
    {
        List<BackendView> views = new ArrayList<>();
        for (Backend backend : current.live)
        {
            int port = backend.getPort();
            views.add(new BackendView(backend, current.workspaces.get(port), current.projectsByPort.get(port),
                current.unknown.get(port)));
        }
        return List.copyOf(views);
    }

    /**
     * Test seam: runs right after {@link #backendViews()} has read its snapshot, so a test can publish another
     * one at exactly that point - what a refresh does to a caller that reads the registry twice.
     */
    volatile Runnable afterViewsReadForTest;

    /**
     * The ports, among the backends one snapshot saw, whose project listing ended one way.
     *
     * @param views the views of one {@link #backendViews()} read
     * @param listing how it ended
     * @return the ports, ascending; possibly empty
     */
    static List<Integer> portsWith(List<BackendView> views, Listing listing)
    {
        return portsOf(views.stream().filter(view -> view.listing() == listing).toList());
    }

    /**
     * The backends, among those one snapshot saw, that a selector names: who holds a project, who runs in a
     * workspace, or both. The one answer to "who serves this" - routing asks it for a call, and the duplicate
     * report asks it for every project; more than one backend in it is an ambiguity. A backend whose projects are
     * unknown is named by its workspace alone: the workspace check before the send confirms it, and the EDT itself
     * answers for the project.
     *
     * @param views the views of one {@link #backendViews()} read
     * @param project the project name, or {@code null} for any
     * @param workspace the workspace id, or {@code null} for any
     * @return the matching views, by ascending port; possibly empty
     */
    static List<BackendView> holding(List<BackendView> views, String project, String workspace)
    {
        return views.stream()
            .filter(view -> project == null || view.projects().contains(project)
                || workspace != null && !view.projectsKnown())
            .filter(view -> workspace == null || workspace.equals(view.workspace()))
            .toList();
    }

    /**
     * The projects more than one of the backends of a snapshot holds.
     *
     * @param views the views of one {@link #backendViews()} read
     * @return an unmodifiable map of project name to the ascending ports holding it, by name; only entries with
     *         two or more ports are present
     */
    static Map<String, List<Integer>> duplicateProjects(List<BackendView> views)
    {
        // One pass: how many names an EDT lists is that EDT's say, so this must not grow with their square.
        Map<String, List<BackendView>> holders = new TreeMap<>();
        for (BackendView view : views)
        {
            for (String project : new HashSet<>(view.projects()))
            {
                holders.computeIfAbsent(project, name -> new ArrayList<>()).add(view);
            }
        }
        Map<String, List<Integer>> duplicates = new TreeMap<>();
        holders.forEach((project, held) -> {
            if (held.size() > 1)
            {
                duplicates.put(project, portsOf(held));
            }
        });
        return Collections.unmodifiableMap(duplicates);
    }

    /** The ports of some views, in their order. */
    static List<Integer> portsOf(List<BackendView> views)
    {
        return ports(views.stream().map(BackendView::backend).toList());
    }

    /**
     * One live backend as one snapshot saw it.
     *
     * @param backend the backend
     * @param workspace the workspace it reported, or {@code null}
     * @param projects the projects it listed
     * @param unknown why its projects are unknown, or {@code null} when its last listing was answered - carried
     *            with the view, so that a routing decision and the status read "who holds it" and "why a backend
     *            cannot be routed" from the same snapshot
     */
    record BackendView(Backend backend, String workspace, List<String> projects, ProjectsUnknown unknown)
    {
        /** @return how its last project listing ended */
        Listing listing()
        {
            return ProjectsUnknown.listingOf(unknown);
        }

        /**
         * @return {@code false} when its last project listing gave no project list the proxy can read - no answer
         *         (a timeout, a broken connection, a refused request, a tool error such as "EDT is busy", a health
         *         probe that timed out), a list the output size cap cut, or a plugin too old to give one. Its
         *         projects are then UNKNOWN, which is not "none": it may hold a project that another backend is
         *         known to hold, so a call naming only that project cannot be routed safely. One answered listing
         *         makes it {@code true} again; a backend whose port is gone is not live at all, and one that refuses
         *         the proxy's credentials is known to serve nothing.
         */
        boolean projectsKnown()
        {
            return unknown == null;
        }
    }

    /** How a backend's last project listing ended. */
    enum Listing
    {
        /** It answered with its machine project list (or refused the proxy's credentials: it serves nothing). */
        ANSWERED,
        /** It did not answer: its projects are unknown. */
        UNANSWERED,
        /** It answered with a machine project list the output size cap cut, so it does not parse. */
        TRUNCATED,
        /** It answered without a machine project list: its plugin predates {@code format=json}. */
        UNSUPPORTED
    }

    /**
     * Why a live backend's projects are unknown, in words an agent can act on - the one place they are worded,
     * for the routing refusal, the {@code list_projects} fan-out and {@code router_status} alike.
     *
     * @param listing how its last listing ended; never {@link Listing#ANSWERED}
     * @param why what happened, worded to follow "EDT at :port "
     * @param silent whether the EDT said nothing within the time it was given: only then is it guessed to be busy
     *            or still starting, and waiting may help. One that answered is quoted, and nothing is promised
     */
    record ProjectsUnknown(Listing listing, String why, boolean silent)
    {
        /**
         * @param unknown why the projects of a backend are unknown, or {@code null} when its listing was answered
         * @return how that listing ended
         */
        static Listing listingOf(ProjectsUnknown unknown)
        {
            return unknown == null ? Listing.ANSWERED : unknown.listing();
        }

        /** For a listing that ended as it did with nothing more to say - and for a test-installed snapshot. */
        static ProjectsUnknown of(Listing listing)
        {
            return switch (listing)
            {
                case TRUNCATED -> new ProjectsUnknown(listing,
                    "answered with a project list that was CUT by the output size cap, so it no longer parses and the" //$NON-NLS-1$
                        + " proxy cannot tell which projects it holds - that is a size problem, not an old plugin:" //$NON-NLS-1$
                        + " shorten the project list of that EDT", //$NON-NLS-1$
                    false);
                case UNSUPPORTED -> new ProjectsUnknown(listing,
                    "runs an EDT-MCP plugin version too old to list its projects for routing (" //$NON-NLS-1$
                        + ProjectRouter.TOOL_LIST_PROJECTS + " with format=json) - update the plugin in that EDT", //$NON-NLS-1$
                    false);
                default -> new ProjectsUnknown(Listing.UNANSWERED, McpWire.UNANSWERED_PROJECT_LISTING, true);
            };
        }

        /**
         * Why a listing leaves the projects of its EDT unknown: a refusal or a tool error in the EDT's own words, a
         * list the output size cap cut, a plugin too old to give one.
         *
         * @return the reason; {@code null} when the listing was answered with a project list
         */
        static ProjectsUnknown of(ProjectListing listing)
        {
            Listing kind = listing.kind();
            return switch (kind)
            {
                case ANSWERED -> null;
                case UNANSWERED -> new ProjectsUnknown(kind, McpWire.REFUSED_PROJECT_LISTING + ": " //$NON-NLS-1$
                    + withoutFinalPeriod(listing.unansweredReason()), false);
                default -> of(kind);
            };
        }

        /** A listing that failed on the way: a timeout is the EDT saying nothing. */
        static ProjectsUnknown of(Exception failure)
        {
            if (failure instanceof Backend.HandshakeRefusedException refused)
            {
                return new ProjectsUnknown(Listing.UNANSWERED, refused.reason(), false);
            }
            return new ProjectsUnknown(Listing.UNANSWERED,
                McpWire.UNANSWERED_PROJECT_LISTING + ": " + withoutFinalPeriod(Backend.describe(failure)), //$NON-NLS-1$
                Backend.timedOut(failure));
        }

        /** A backend that was live and whose health probe now leaves it unsure. */
        static ProjectsUnknown of(Backend.Health health)
        {
            return health == Backend.Health.TIMED_OUT
                ? new ProjectsUnknown(Listing.UNANSWERED, McpWire.UNANSWERED_HEALTH_PROBE, true)
                : new ProjectsUnknown(Listing.UNANSWERED, McpWire.NOT_READY_BY_HEALTH_CHECK, false);
        }

        /** @return {@link #why}, with the guess a silent EDT gets */
        String text()
        {
            return silent ? why + " - busy, or still starting" : why; //$NON-NLS-1$
        }

        /**
         * @param port the backend's port
         * @return the sentence that names the backend and says why, without a final period
         */
        String sentence(int port)
        {
            return Backend.label(port) + " " + text(); //$NON-NLS-1$
        }

        private static String withoutFinalPeriod(String text)
        {
            String stripped = text.strip();
            return stripped.endsWith(".") ? stripped.substring(0, stripped.length() - 1) : stripped; //$NON-NLS-1$
        }
    }

    /**
     * The backends whose {@code tools/list} the proxy may publish, from one snapshot, best first: the live ones
     * that accept the proxy's credentials, those that support the machine contract before those that do not, and
     * those that did not answer their last project listing last of all, each group by ascending port.
     * <p>
     * In a mixed-version fleet the lowest port may run an old plugin, and publishing ITS descriptors
     * would advertise a {@code list_projects} without the {@code format} parameter - hiding the
     * machine contract from schema-driven clients even though the proxy and the other backends
     * support it.
     *
     * @return the donors; empty when no live backend is eligible
     */
    List<Backend> toolsListDonors()
    {
        // One that did not answer its listing may not answer this either: it is asked last. The sort is stable, so
        // each group keeps the ascending ports of the snapshot.
        return views(snapshot).stream()
            .filter(view -> view.backend().authenticationError() == null)
            .sorted(Comparator.comparingInt(view -> switch (view.listing())
            {
                case UNANSWERED -> 2;
                case UNSUPPORTED -> 1;
                default -> 0;
            }))
            .map(BackendView::backend)
            .toList();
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
     * Test seam: installs a routing snapshot directly, bypassing the port scan, so router rules can be unit-tested
     * without sockets: the live backends, who holds which project, how each backend's listing ended and the
     * workspace each reported. Package-private on purpose.
     *
     * @param liveBackends the backends to expose as live (any order; sorted by port here)
     * @param projectHolders project name to the backends holding it (any order)
     * @param listings port to how its listing ended; a port not in it answered
     * @param workspaces port to the workspace id that backend reported
     */
    void installStateForTest(List<Backend> liveBackends, Map<String, List<Backend>> projectHolders,
        Map<Integer, Listing> listings, Map<Integer, String> workspaces)
    {
        Map<Integer, ProjectsUnknown> unknown = new TreeMap<>();
        listings.forEach((port, listing) -> {
            if (listing != Listing.ANSWERED)
            {
                unknown.put(port, ProjectsUnknown.of(listing));
            }
        });
        snapshot = Snapshot.build(liveBackends, projectHolders, unknown, workspaces);
    }

    /**
     * Fetches a backend's project names via {@code list_projects}, defensively: any transport failure, refused
     * request or tool error leaves its projects unknown and the backend live. Bounded by the SHORT discovery
     * timeout rather than the backend's own end-user {@link ProxyConfig#backendTimeoutSeconds} - a backend that
     * answers {@code /health} but hangs on this call must not be able to stall the whole scan.
     *
     * @param backend the live backend to query
     * @param timeoutSeconds how long to wait for its answer
     * @return the project names, or why they are unknown
     */
    private static ProjectsProbe fetchProjectNames(Backend backend, int timeoutSeconds)
    {
        try
        {
            // The MACHINE format: a plugin that supports it answers with a machine project list. One that ignores
            // the parameter (an older MCP version) answers with the human Markdown only - which this proxy
            // deliberately does NOT parse; such a backend is reported as an unsupported plugin version instead.
            ProjectListing listing = backend.listProjects(timeoutSeconds, null);
            ProjectsUnknown unknown = ProjectsUnknown.of(listing);
            if (unknown == null)
            {
                return new ProjectsProbe(listing.names(), null, listing.workspace());
            }
            // The operator is told by the scan, once per change (refresh); here only for a trace.
            LOGGER.fine(Json.singleLine(unknown.sentence(backend.getPort())));
            return ProjectsProbe.unknown(unknown);
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            return ProjectsProbe.unknown(ProjectsUnknown.of(e));
        }
        catch (Backend.AuthenticationException e)
        {
            // An answer, and a lasting one: this backend refuses the proxy's credentials, so nothing can be
            // routed to it at all. It is reported as such (Backend.authenticationError) and, unlike a backend
            // that is merely busy, does not hold up the routing of the others.
            LOGGER.log(Level.FINE, "list_projects was refused on the " + Backend.label(backend.getPort()), e); //$NON-NLS-1$
            return new ProjectsProbe(List.of(), null, null);
        }
        catch (IOException | RuntimeException e)
        {
            LOGGER.log(Level.FINE,
                "list_projects failed on the " + Backend.label(backend.getPort()) + " - its projects are unknown", e); //$NON-NLS-1$ //$NON-NLS-2$
            return ProjectsProbe.unknown(ProjectsUnknown.of(e));
        }
    }

    /**
     * The outcome of probing one backend for its projects.
     *
     * @param names the projects it listed
     * @param unknown why its projects are unknown, or {@code null} when it answered
     * @param workspace the workspace it reported, or {@code null}
     */
    private record ProjectsProbe(List<String> names, ProjectsUnknown unknown, String workspace)
    {
        static ProjectsProbe unknown(ProjectsUnknown why)
        {
            return new ProjectsProbe(List.of(), why, null);
        }
    }

    private static void logChange(Snapshot previous, Snapshot current)
    {
        List<Integer> before = ports(previous.live);
        List<Integer> after = ports(current.live);
        if (!before.equals(after))
        {
            // The names are the backends' words: one must not forge a line of this log.
            LOGGER.info(Json.singleLine("Live EDT backends changed: " + before + " -> " + after //$NON-NLS-1$ //$NON-NLS-2$
                + ", projects: " + current.knownProjects)); //$NON-NLS-1$
        }
        else
        {
            LOGGER.fine(Json.singleLine("Backend refresh completed: live=" + after + ", projects=" //$NON-NLS-1$ //$NON-NLS-2$
                + current.knownProjects));
        }
    }

    private static List<Integer> ports(List<Backend> backends)
    {
        return backends.stream().map(Backend::getPort).toList();
    }

    /**
     * One immutable, internally consistent routing state. Built off-line and swapped in
     * with a single volatile write, so readers never observe a half-updated registry.
     */
    private static final class Snapshot
    {
        static final Snapshot EMPTY = build(List.of(), Map.of(), Map.of(), Map.of());

        final List<Backend> live;
        final List<String> knownProjects;
        final Map<Integer, List<String>> projectsByPort;
        final Map<Integer, String> workspaces;

        /** By port, the live backends whose projects are unknown, and why; a port not in it answered its listing. */
        final Map<Integer, ProjectsUnknown> unknown;

        private Snapshot(List<Backend> live, List<String> knownProjects, Map<Integer, List<String>> projectsByPort,
            Map<Integer, ProjectsUnknown> unknown, Map<Integer, String> workspaces)
        {
            this.live = live;
            this.knownProjects = knownProjects;
            this.projectsByPort = projectsByPort;
            this.unknown = unknown;
            this.workspaces = workspaces;
        }

        static Snapshot build(List<Backend> liveIn, Map<String, List<Backend>> holders,
            Map<Integer, ProjectsUnknown> unknown, Map<Integer, String> workspaces)
        {
            List<Backend> live = new ArrayList<>(liveIn);
            live.sort(Comparator.comparingInt(Backend::getPort));

            Map<Integer, List<String>> byPort = new TreeMap<>();
            for (Backend backend : live)
            {
                byPort.put(backend.getPort(), new ArrayList<>());
            }

            List<String> projectNames = new ArrayList<>(holders.keySet());
            Collections.sort(projectNames);
            for (String project : projectNames)
            {
                for (Backend backend : holders.get(project))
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
                Collections.unmodifiableList(projectNames),
                Collections.unmodifiableMap(frozenByPort),
                Map.copyOf(unknown),
                Map.copyOf(workspaces));
        }
    }
}
