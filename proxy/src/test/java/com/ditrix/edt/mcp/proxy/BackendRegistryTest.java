/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.proxy;

import static com.ditrix.edt.mcp.proxy.ProxyRoutingIT.reserveFreePorts;
import static com.ditrix.edt.mcp.proxy.ProxyRoutingIT.stopQuietly;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;

import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.Timeout;

import com.google.gson.JsonObject;

/**
 * Unit tests for {@link BackendRegistry}: a real {@link BackendRegistry#refresh()} scan
 * against {@link FakeBackend} instances builds the live/owner/duplicate snapshot, an empty
 * scan range yields no live backends without opening a single socket, the {@code tools/list}
 * cache round-trips, and {@link BackendRegistry#parseProjectNames} parses defensively.
 */
public class BackendRegistryTest
{
    /**
     * Hard cap per test so a stuck socket fails fast instead of wedging the build. Generous
     * enough to comfortably fit the discovery-timeout test below, which deliberately waits
     * out a real ~10s HTTP timeout.
     */
    @Rule
    public final Timeout globalTimeout = Timeout.seconds(60);

    private FakeBackend backendOne;
    private FakeBackend backendTwo;

    /** Stops whichever fakes a test started (null/double-stop safe). */
    @After
    public void tearDown()
    {
        stopQuietly(backendOne);
        stopQuietly(backendTwo);
    }

    // ---- refresh() against 2 FakeBackends builds the map ----

    @Test
    public void testRefreshAgainstTwoBackendsBuildsTheProjectMap() throws IOException
    {
        int[] ports = reserveFreePorts(2);
        backendOne = new FakeBackend(ports[0], "ProjectA"); //$NON-NLS-1$
        backendTwo = new FakeBackend(ports[1], "ProjectB"); //$NON-NLS-1$
        backendOne.start();
        backendTwo.start();
        BackendRegistry registry = new BackendRegistry(scanningConfig(ports[0], ports[1]));

        registry.refresh();

        List<Backend> live = registry.live();
        assertEquals(2, live.size());
        assertEquals(ports[0], live.get(0).getPort());
        assertEquals(ports[1], live.get(1).getPort());
        assertEquals(ports[0], BackendRegistry.holding(registry.backendViews(), "ProjectA", null).get(0).backend().getPort()); //$NON-NLS-1$
        assertEquals(ports[1], BackendRegistry.holding(registry.backendViews(), "ProjectB", null).get(0).backend().getPort()); //$NON-NLS-1$
        assertEquals(List.of("ProjectA", "ProjectB"), knownProjects(registry)); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("a completed refresh must record a timestamp", registry.lastRefreshMillis() > 0); //$NON-NLS-1$
    }

    /**
     * A scan on a thread the proxy's stop interrupted ({@code ProxyServer.stop} interrupts its workers) is cut short
     * before it reaches every EDT: it knows less than the snapshot it would replace, so it publishes nothing - and
     * {@code router_refresh}, which a stop can catch the same way, answers with the snapshot before it.
     */
    @Test
    public void aScanTheStopCutsShortPublishesNothing() throws IOException
    {
        int[] ports = reserveFreePorts(2);
        backendOne = new FakeBackend(ports[0], "ProjectA"); //$NON-NLS-1$
        backendTwo = new FakeBackend(ports[1], "ProjectB"); //$NON-NLS-1$
        backendOne.start();
        backendTwo.start();
        BackendRegistry registry = new BackendRegistry(scanningConfig(ports[0], ports[1]));
        registry.refresh();
        List<Backend> live = registry.live();
        assertEquals(2, live.size());
        long refreshed = registry.lastRefreshMillis();

        String status;
        Thread.currentThread().interrupt();
        try
        {
            registry.refresh();
            status = RouterTools.routerRefresh(registry, 1, true);
        }
        finally
        {
            assertTrue("the interrupt stays set for whoever owns the thread", Thread.interrupted()); //$NON-NLS-1$
        }

        assertEquals("the EDTs of the scan before", live, registry.live()); //$NON-NLS-1$
        assertEquals(List.of("ProjectA", "ProjectB"), knownProjects(registry)); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("and its time", refreshed, registry.lastRefreshMillis()); //$NON-NLS-1$
        assertTrue(status, status.contains("OK - backends: 2")); //$NON-NLS-1$
    }

    /**
     * A scan once the proxy is marked as stopping ({@link BackendRegistry#stop}) asks no EDT and publishes nothing,
     * interrupt or not.
     */
    @Test
    public void aScanAfterTheStopPublishesNothing() throws IOException
    {
        int[] ports = reserveFreePorts(2);
        backendOne = new FakeBackend(ports[0], "ProjectA"); //$NON-NLS-1$
        backendTwo = new FakeBackend(ports[1], "ProjectB"); //$NON-NLS-1$
        backendOne.start();
        backendTwo.start();
        BackendRegistry registry = new BackendRegistry(scanningConfig(ports[0], ports[1]));
        registry.refresh();
        List<Backend> live = registry.live();
        assertEquals(2, live.size());
        long refreshed = registry.lastRefreshMillis();

        registry.stop();
        backendTwo.stop();
        try (FakeBackend.RequestGate health = backendOne.holdHealth())
        {
            registry.refresh();
            assertEquals("no EDT is asked", 0, health.held()); //$NON-NLS-1$
        }

        assertEquals("the EDTs of the scan before", live, registry.live()); //$NON-NLS-1$
        assertEquals("and its time", refreshed, registry.lastRefreshMillis()); //$NON-NLS-1$
    }

    /** As above, when the proxy is marked as stopping while the scan is under way. */
    @Test
    public void aScanTheStopCatchesUnderWayPublishesNothing() throws Exception
    {
        int[] ports = reserveFreePorts(2);
        backendOne = new FakeBackend(ports[0], "ProjectA"); //$NON-NLS-1$
        backendTwo = new FakeBackend(ports[1], "ProjectB"); //$NON-NLS-1$
        backendOne.start();
        backendTwo.start();
        BackendRegistry registry = new BackendRegistry(scanningConfig(ports[0], ports[1]));
        registry.refresh();
        List<Backend> live = registry.live();
        assertEquals(2, live.size());
        long refreshed = registry.lastRefreshMillis();

        Thread scan = new Thread(registry::refresh, "test-scan"); //$NON-NLS-1$
        try (FakeBackend.RequestGate health = backendOne.holdHealth())
        {
            scan.start();
            Poller.waitUntil("the scan asks the first EDT", () -> health.held() == 1); //$NON-NLS-1$
            registry.stop();
        }
        scan.join(Poller.PATIENCE_MS);

        assertFalse("the scan ends", scan.isAlive()); //$NON-NLS-1$
        assertEquals("the EDTs of the scan before", live, registry.live()); //$NON-NLS-1$
        assertEquals("and its time", refreshed, registry.lastRefreshMillis()); //$NON-NLS-1$
    }

    // ---- duplicateProjects() with overlapping projects ----

    @Test
    public void testDuplicateProjectsWithOverlappingOwnership() throws IOException
    {
        int[] ports = reserveFreePorts(2);
        backendOne = new FakeBackend(ports[0], "Shared"); //$NON-NLS-1$
        backendTwo = new FakeBackend(ports[1], "Shared"); //$NON-NLS-1$
        backendOne.start();
        backendTwo.start();
        BackendRegistry registry = new BackendRegistry(scanningConfig(ports[0], ports[1]));

        registry.refresh();

        Map<String, List<Integer>> duplicates = BackendRegistry.duplicateProjects(registry.backendViews());
        assertEquals(List.of(ports[0], ports[1]), duplicates.get("Shared")); //$NON-NLS-1$
        assertEquals("both duplicate holders must still be live", 2, registry.live().size()); //$NON-NLS-1$
    }

    // ---- discovery timeout bounds a hung list_projects (defect #2) ----

    /**
     * A backend that answers {@code /health} promptly but hangs on {@code list_projects} must
     * not be able to stall a whole {@link BackendRegistry#refresh()}: the internal discovery
     * call is bounded by the SHORT discovery timeout, independent of the much longer end-user
     * {@code backendTimeoutSeconds} budget. The backend still ends up LIVE (health is
     * unaffected) with an EMPTY project set (the timed-out call is treated like any other
     * {@code list_projects} failure).
     */
    @Test
    public void testDiscoveryTimeoutBoundsAHungListProjectsWithoutBlockingHealth() throws IOException
    {
        int[] ports = reserveFreePorts(1);
        backendOne = new FakeBackend(ports[0], "SlowProject"); //$NON-NLS-1$
        backendOne.setListProjectsDelayMillis(60_000L); // far longer than the discovery timeout
        backendOne.start();
        ProxyConfig config = scanningConfig(ports[0], ports[0]);
        BackendRegistry registry = new BackendRegistry(config);
        assertTrue("the discovery timeout is its own, far below the end-user budget of a forwarded call", //$NON-NLS-1$
            registry.discoveryTimeoutSeconds * 10 <= config.backendTimeoutSeconds);
        registry.discoveryTimeoutSeconds = 1;

        long start = System.currentTimeMillis();
        registry.refresh();
        long elapsedMillis = System.currentTimeMillis() - start;

        assertTrue("a hung list_projects must not block the scan anywhere near its own 60s delay: " //$NON-NLS-1$
            + elapsedMillis + "ms", elapsedMillis < 10_000); //$NON-NLS-1$
        assertEquals("the slow backend must still be reported live - only list_projects hung, not /health", //$NON-NLS-1$
            1, registry.live().size());
        assertTrue("a backend whose list_projects didn't return in time must contribute no projects", //$NON-NLS-1$
            knownProjects(registry).isEmpty());
    }

    /**
     * A discovery poll the registry stopped waiting for is cancelled at the EDT, under the session it went out on:
     * waiting in that EDT's queue, it would hold a place there that later listings need.
     */
    @Test
    public void testADiscoveryPollTheRegistryGaveUpOnIsCancelledAtTheEdtThatQueuedIt() throws Exception
    {
        int[] ports = reserveFreePorts(1);
        backendOne = new FakeBackend(ports[0], "ProjectA"); //$NON-NLS-1$
        backendOne.queueListings();
        backendOne.start();
        BackendRegistry registry = new BackendRegistry(scanningConfig(ports[0], ports[0]));
        registry.discoveryTimeoutSeconds = FakeBackend.GATED_DISCOVERY_TIMEOUT_SECONDS;

        registry.refresh();

        assertEquals(List.of(ports[0]), BackendRegistry.portsWith(registry.backendViews(), BackendRegistry.Listing.UNANSWERED));
        Poller.waitUntil("the EDT has the poll", () -> !backendOne.toolCalls(ProjectRouter.TOOL_LIST_PROJECTS).isEmpty()); //$NON-NLS-1$
        FakeBackend.ToolCall poll = backendOne.toolCalls(ProjectRouter.TOOL_LIST_PROJECTS).get(0);
        Poller.waitUntil("the EDT is told the registry no longer waits for its poll, under its session", //$NON-NLS-1$
            () -> backendOne.cancellations().stream().anyMatch(cancellation -> poll.session().equals(
                cancellation.session()) && cancellation.names(WireIds.key(com.google.gson.JsonParser.parseString(poll.id())))));
        Poller.waitUntil("and the poll left the EDT's queue at once", () -> backendOne.queuedListings() == 0); //$NON-NLS-1$
    }

    /**
     * A live backend whose project listing times out has UNKNOWN projects - reported as such, and a call that
     * names only a project another backend is known to hold is refused instead of routed there. One answered
     * listing ends that.
     */
    @Test
    public void testATimedOutProjectListingLeavesTheBackendsProjectsUnknownUntilItAnswers() throws IOException
    {
        List<FakeBackend> started = FakeBackend.startAdjacent(port -> new FakeBackend(port, "Shared"), //$NON-NLS-1$
            port -> new FakeBackend(port, "Shared")); //$NON-NLS-1$
        backendOne = started.get(0);
        backendTwo = started.get(1);
        int[] ports = { backendOne.getPort(), backendTwo.getPort() };
        BackendRegistry registry = new BackendRegistry(scanningConfig(ports[0], ports[1]));
        registry.discoveryTimeoutSeconds = FakeBackend.GATED_DISCOVERY_TIMEOUT_SECONDS;
        JsonObject request =
            McpTestClient.toolCall("1", FakeBackend.TOOL_ECHO_PORT, McpTestClient.projectArgs("Shared")); //$NON-NLS-1$ //$NON-NLS-2$

        try (FakeBackend.RequestGate silent = backendTwo.holdListings())
        {
            registry.refresh();

            assertEquals("both are live", 2, registry.live().size()); //$NON-NLS-1$
            assertEquals("the silent one's projects are unknown", List.of(ports[1]), BackendRegistry.portsWith(registry.backendViews(), BackendRegistry.Listing.UNANSWERED)); //$NON-NLS-1$
            ProjectRouter.RouteResult refused = new ProjectRouter(registry).route(McpWire.METHOD_TOOLS_CALL, request);
            assertEquals("not routed to the one backend known to hold the project", //$NON-NLS-1$
                ProjectRouter.RouteResult.Kind.ERROR, refused.kind);
            assertTrue(refused.message(true), refused.message(true).contains(McpWire.UNANSWERED_PROJECT_LISTING) //$NON-NLS-1$
                && refused.message(true).contains(String.valueOf(ports[1])));
        }

        backendTwo.setProjects("Other"); //$NON-NLS-1$
        registry.refresh();

        assertTrue("an answered listing makes it known again", BackendRegistry.portsWith(registry.backendViews(), BackendRegistry.Listing.UNANSWERED).isEmpty()); //$NON-NLS-1$
        ProjectRouter.RouteResult routed = new ProjectRouter(registry).route(McpWire.METHOD_TOOLS_CALL, request);
        assertEquals(ProjectRouter.RouteResult.Kind.BACKEND, routed.kind);
        assertEquals(ports[0], routed.backend.getPort());
    }

    // ---- concurrent refresh() calls coalesce into one scan (defect #3) ----

    /**
     * Two threads calling {@link BackendRegistry#refresh()} at the same time against a
     * registry whose scan is artificially slowed must still only run the scan body ONCE: the
     * thread that loses the race waits for the in-flight scan, then reuses its fresh result
     * instead of starting a redundant duplicate scan.
     */
    @Test
    public void testConcurrentRefreshCallsCoalesceIntoASingleScan() throws Exception
    {
        int[] ports = reserveFreePorts(1);
        backendOne = new FakeBackend(ports[0], "ProjectA"); //$NON-NLS-1$
        backendOne.setListProjectsDelayMillis(500L); // wide enough to guarantee overlap below
        backendOne.start();
        BackendRegistry registry = new BackendRegistry(scanningConfig(ports[0], ports[0]));

        CountDownLatch bothReady = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        Runnable callRefresh = () -> {
            bothReady.countDown();
            Poller.quietly(go);
            registry.refresh();
        };
        Thread first = new Thread(callRefresh, "refresh-1"); //$NON-NLS-1$
        Thread second = new Thread(callRefresh, "refresh-2"); //$NON-NLS-1$
        first.start();
        second.start();
        bothReady.await();
        go.countDown();
        first.join();
        second.join();

        assertEquals("two overlapping refresh() calls must coalesce into ONE scan", 1, registry.scanCount()); //$NON-NLS-1$
        assertEquals(1, registry.live().size());
        assertEquals(List.of("ProjectA"), knownProjects(registry)); //$NON-NLS-1$
    }

    // ---- empty scan range -> live() empty ----

    @Test
    public void testEmptyScanRangeYieldsNoLiveBackends()
    {
        // FROM > TO is the documented empty-range configuration - no socket is ever opened.
        BackendRegistry registry = new BackendRegistry(scanningConfig(2, 1));
        assertEquals(0L, registry.lastRefreshMillis());

        registry.refresh();

        assertTrue(registry.live().isEmpty());
        assertTrue(knownProjects(registry).isEmpty());
        assertTrue(BackendRegistry.duplicateProjects(registry.backendViews()).isEmpty());
        assertTrue("refresh() must still record that it ran", registry.lastRefreshMillis() > 0); //$NON-NLS-1$
    }

    // ---- cachedToolsListResponse round-trip ----

    @Test
    public void testCachedToolsListResponseRoundTrip()
    {
        BackendRegistry registry = new BackendRegistry(scanningConfig(2, 1));
        assertNull(registry.cachedToolsListResponse());

        registry.cacheToolsListResponse("{\"jsonrpc\":\"2.0\"}"); //$NON-NLS-1$

        assertEquals("{\"jsonrpc\":\"2.0\"}", registry.cachedToolsListResponse()); //$NON-NLS-1$
    }

    // ---- parseProjectNames: package-private, directly unit-testable ----

    @Test
    public void testParseProjectNamesValid()
    {
        String raw = "{\"result\":{\"structuredContent\":{\"projects\":" //$NON-NLS-1$
            + "[{\"name\":\"A\"},{\"name\":\"B\"}]}}}"; //$NON-NLS-1$

        assertEquals(List.of("A", "B"), names(raw)); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testParseProjectNamesNullOrMalformedYieldsEmpty()
    {
        assertTrue(names(null).isEmpty());
        assertTrue(names("not json at all {").isEmpty()); //$NON-NLS-1$
    }

    @Test
    public void testParseProjectNamesMissingLevelsYieldsEmpty()
    {
        assertTrue(names("{}").isEmpty()); //$NON-NLS-1$
        assertTrue(names("{\"result\":{}}").isEmpty()); //$NON-NLS-1$
        assertTrue(names("{\"result\":{\"structuredContent\":{}}}").isEmpty()); //$NON-NLS-1$
        assertTrue(names(
            "{\"result\":{\"structuredContent\":{\"projects\":\"not-an-array\"}}}").isEmpty()); //$NON-NLS-1$
    }

    @Test
    public void testParseProjectNamesSkipsBlankAndNonObjectEntries()
    {
        String raw = "{\"result\":{\"structuredContent\":{\"projects\":" //$NON-NLS-1$
            + "[{\"name\":\"A\"},{\"name\":\"  \"},\"oops\",{}]}}}"; //$NON-NLS-1$

        assertEquals(List.of("A"), names(raw)); //$NON-NLS-1$
    }

    @Test
    public void testParseProjectNamesRejectsAFailedPayload()
    {
        // A payload that declares failure is not a project list, even with a projects array -
        // accepting it would register phantom projects for routing.
        String raw = "{\"result\":{\"structuredContent\":{\"success\":false," //$NON-NLS-1$
            + "\"projects\":[{\"name\":\"Phantom\"}]}}}"; //$NON-NLS-1$
        assertTrue(names(raw).isEmpty());
        assertFalse(hasMachineList(raw));
    }

    @Test
    public void testPlainTextModeStillYieldsTheMachineList()
    {
        // Plain-text mode (the Cursor-compatibility preference) delivers the SAME JSON payload as
        // content text instead of structuredContent - that is still the machine contract, so such a
        // backend must be supported and routable, not reported as an unsupported plugin version.
        String payload = "{\"success\":true,\"projects\":[{\"name\":\"Trade\"}]}"; //$NON-NLS-1$
        String raw = textResult(payload);
        assertTrue(hasMachineList(raw));
        assertEquals(List.of("Trade"), names(raw)); //$NON-NLS-1$
    }

    @Test
    public void testMarkdownOnlyResponseIsNotAMachineList()
    {
        // A genuinely old plugin answers with the human table only - no Markdown scraping, so it
        // yields nothing and is classified as unsupported by the caller.
        String md = "| Name | State |\n|---|---|\n| Trade | ready |\n"; //$NON-NLS-1$
        assertFalse(hasMachineList(textResult(md)));
        assertTrue(names(textResult(md)).isEmpty());
    }

    @Test
    public void testToolErrorWithStaleProjectsContributesNothing()
    {
        // isError:true is checked FIRST, so a failed response that still carries a partial/stale
        // projects array cannot register those names for routing.
        String raw = "{\"result\":{\"isError\":true,\"structuredContent\":{\"success\":true," //$NON-NLS-1$
            + "\"projects\":[{\"name\":\"Stale\"}]}}}"; //$NON-NLS-1$
        // The response DOES carry a machine list, so only the isError-FIRST ordering keeps those
        // names out of the routing table (the probe returns no projects for a tool error).
        assertTrue("the response must be recognised as a tool error", //$NON-NLS-1$
            ProjectListing.decode(200, raw).toolError());
        assertTrue("...even though it also carries a projects array", //$NON-NLS-1$
            hasMachineList(raw));
    }

    // ---- helpers ----

    /** A tools/call response whose only content is a plain text block (plain-text mode shape). */
    private static String textResult(String text)
    {
        com.google.gson.JsonObject item = new com.google.gson.JsonObject();
        item.addProperty("type", "text"); //$NON-NLS-1$ //$NON-NLS-2$
        item.addProperty("text", text); //$NON-NLS-1$
        com.google.gson.JsonArray content = new com.google.gson.JsonArray();
        content.add(item);
        com.google.gson.JsonObject result = new com.google.gson.JsonObject();
        result.add("content", content); //$NON-NLS-1$
        com.google.gson.JsonObject response = new com.google.gson.JsonObject();
        response.add("result", result); //$NON-NLS-1$
        return response.toString();
    }

    /** The project names a raw {@code list_projects} answer lists. */
    private static List<String> names(String raw)
    {
        return ProjectListing.decode(200, raw).names();
    }

    /** Whether a raw {@code list_projects} answer carries the machine project list. */
    private static boolean hasMachineList(String raw)
    {
        return ProjectListing.decode(200, raw).projects() != null;
    }

    private static ProxyConfig scanningConfig(int from, int to)
    {
        return ProxyConfig.parse(new String[] { "--scan", from + "-" + to }, Map.of()); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * A backend whose machine list the output cap CUT is a size problem, not an old plugin: telling
     * the operator to upgrade would send them after the wrong thing. Discovery must classify it the
     * way the fan-out already does.
     */
    @Test
    public void testAFailureWithoutAMessageOfItsOwnIsDescribedInWords()
    {
        // How the JDK's HTTP client wraps a failure whose cause carries no message.
        assertEquals("the connection was closed", //$NON-NLS-1$
            Backend.describe(new IOException(null, new java.nio.channels.ClosedChannelException())));
        assertEquals("the connection was closed", Backend.describe(new java.io.EOFException())); //$NON-NLS-1$
        assertEquals("connection refused", Backend.describe(new java.net.ConnectException())); //$NON-NLS-1$
        assertEquals("the cause's own words", "reset by peer", //$NON-NLS-1$ //$NON-NLS-2$
            Backend.describe(new IOException(null, new IOException("reset by peer")))); //$NON-NLS-1$
        assertEquals("no further detail", Backend.describe(new IOException())); //$NON-NLS-1$
        assertEquals("an anonymous class has no name to read", "no further detail", //$NON-NLS-1$ //$NON-NLS-2$
            Backend.describe(new IOException() { private static final long serialVersionUID = 1L; }));
        assertEquals("its own message first", "refused: busy", //$NON-NLS-1$ //$NON-NLS-2$
            Backend.describe(new IOException("refused: busy", new java.io.EOFException()))); //$NON-NLS-1$
    }

    @Test
    public void testATruncatedPayloadIsNotReportedAsAnUnsupportedPlugin()
    {
        JsonObject result = Json.parseObject("{\"content\":[{\"type\":\"text\",\"text\":" //$NON-NLS-1$
            + "\"{\\\"success\\\":true,\\\"projects\\\":[{\\\"name\\\":\\\"Pro\\n\\n---\\n" //$NON-NLS-1$
            + "[OUTPUT TRUNCATED] cut here\"}]}"); //$NON-NLS-1$

        assertTrue("a cut machine payload must be recognised", //$NON-NLS-1$
            ProjectListing.ofResult(result).truncated());

        JsonObject legacy = Json.parseObject("{\"content\":[{\"type\":\"text\",\"text\":" //$NON-NLS-1$
            + "\"| Project |\\n|---|\\n| Legacy |\"}]}"); //$NON-NLS-1$
        assertFalse("an old plugin's markdown table is NOT a truncation", //$NON-NLS-1$
            ProjectListing.ofResult(legacy).truncated());
    }

    /**
     * In a mixed-version fleet the lowest port may run an old plugin; publishing ITS tools/list would
     * advertise a list_projects without the 'format' parameter and hide the machine contract.
     */
    @Test
    public void testToolsListDonorSkipsAnUnsupportedBackend()
    {
        BackendRegistry registry = new BackendRegistry(ProxyConfig.parse(new String[0], Map.of()));
        Backend old = FakeBackend.handleAt(8765);
        Backend current = FakeBackend.handleAt(8766);
        registry.installStateForTest(List.of(old, current), Map.of(), Map.of(8765, BackendRegistry.Listing.UNSUPPORTED), Map.of());

        assertEquals("the donor must be the supported backend", //$NON-NLS-1$
            8766, registry.toolsListDonors().get(0).getPort());

        // With no supported backend at all, the lowest port still has to serve something.
        registry.installStateForTest(List.of(old), Map.of(), Map.of(8765, BackendRegistry.Listing.UNSUPPORTED), Map.of());
        assertEquals(8765, registry.toolsListDonors().get(0).getPort());

        registry.installStateForTest(List.of(), Map.of(), Map.of(), Map.of());
        assertTrue("no live backend means no donor", registry.toolsListDonors().isEmpty()); //$NON-NLS-1$
    }

    /** The projects the live backends of a registry's snapshot listed, sorted, each once. */
    static List<String> knownProjects(BackendRegistry registry)
    {
        return registry.backendViews().stream().flatMap(view -> view.projects().stream()).distinct().sorted().toList();
    }

    /** An answer within the body cap can name over a hundred thousand projects. */
    @Test
    public void theDuplicateReportReadsEachProjectListOnceNotOncePerName()
    {
        int count = 2_000;
        var reads = new java.util.concurrent.atomic.AtomicInteger();
        List<String> names = new java.util.AbstractList<>()
        {
            @Override
            public String get(int index)
            {
                reads.incrementAndGet();
                return "Project" + index; //$NON-NLS-1$
            }

            @Override
            public int size()
            {
                return count;
            }
        };
        List<BackendRegistry.BackendView> views = List.of(
            new BackendRegistry.BackendView(FakeBackend.handleAt(8765), null, names, null),
            new BackendRegistry.BackendView(FakeBackend.handleAt(8766), null, List.of("Project1999", "Other", "Other"), null)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        assertEquals(Map.of("Project1999", List.of(8765, 8766)), BackendRegistry.duplicateProjects(views)); //$NON-NLS-1$
        assertTrue("read " + reads + " times", reads.get() <= 4 * count); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void aBackendsProjectNameCannotForgeALineOfTheLog() throws IOException
    {
        backendOne = new FakeBackend(reserveFreePorts(1)[0], "P\nSEVERE: forged\u001b[31m"); //$NON-NLS-1$
        backendOne.start();
        BackendRegistry registry = new BackendRegistry(scanningConfig(backendOne.getPort(), backendOne.getPort()));
        List<String> logged = new java.util.concurrent.CopyOnWriteArrayList<>();
        java.util.logging.Logger logger = java.util.logging.Logger.getLogger(BackendRegistry.class.getName());
        java.util.logging.Handler handler = new java.util.logging.Handler()
        {
            @Override
            public void publish(java.util.logging.LogRecord entry)
            {
                logged.add(entry.getMessage());
            }

            @Override
            public void flush()
            {
                // Nothing is buffered.
            }

            @Override
            public void close()
            {
                // Nothing to close.
            }
        };
        logger.addHandler(handler);
        try
        {
            registry.refresh();
        }
        finally
        {
            logger.removeHandler(handler);
        }

        assertTrue("the change was logged: " + logged, logged.stream().anyMatch(line -> line.contains("P SEVERE: forged [31m"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("on one line: " + logged, logged.stream().noneMatch(line -> line.matches("(?s).*[\\n\\x1b].*"))); //$NON-NLS-1$ //$NON-NLS-2$
    }
}
