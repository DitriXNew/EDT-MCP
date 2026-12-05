/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.proxy;

import static com.ditrix.edt.mcp.proxy.McpTestClient.projectArgs;
import static com.ditrix.edt.mcp.proxy.McpTestClient.toolCall;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;

import com.ditrix.edt.mcp.proxy.ProjectRouter.RouteResult;
import com.google.gson.JsonObject;

/**
 * Unit tests for {@link ProjectRouter}: every {@link RouteResult.Kind}, the project-scoped
 * lookup rules (known owner / duplicate / on-miss rescan) and the unscoped fallback.
 * <p>
 * The router never talks to a backend itself - it only reads {@link BackendRegistry}'s
 * routing snapshot - so these tests drive a real registry through its package-private test
 * seams ({@code installStateForTest} / {@code setRefreshForTest}) instead of real sockets,
 * per the spec's "keep it SIMPLE" guidance.
 */
public class ProjectRouterTest
{
    private static Backend backend(int port)
    {
        return FakeBackend.handleAt(port);
    }

    private static BackendRegistry newRegistry(int scanFrom, int scanTo)
    {
        ProxyConfig cfg = ProxyConfig.parse(new String[] { "--scan", scanFrom + "-" + scanTo }, Map.of()); //$NON-NLS-1$ //$NON-NLS-2$
        return new BackendRegistry(cfg);
    }

    /** The arguments of a call that names its project by the older argument {@code project}. */
    private static JsonObject legacyProjectArgs(String projectName)
    {
        JsonObject arguments = new JsonObject();
        arguments.addProperty("project", projectName); //$NON-NLS-1$
        return arguments;
    }

    // ---- router_status / router_refresh -> PROXY_SELF ----

    @Test
    public void testRouterStatusIsProxySelf()
    {
        ProjectRouter router = new ProjectRouter(newRegistry(20000, 20001));

        RouteResult result =
            router.route(McpWire.METHOD_TOOLS_CALL, toolCall("1", ProjectRouter.TOOL_ROUTER_STATUS, new JsonObject())); //$NON-NLS-1$

        assertEquals(RouteResult.Kind.PROXY_SELF, result.kind);
    }

    @Test
    public void testRouterRefreshIsProxySelf()
    {
        ProjectRouter router = new ProjectRouter(newRegistry(20000, 20001));

        RouteResult result =
            router.route(McpWire.METHOD_TOOLS_CALL, toolCall("1", ProjectRouter.TOOL_ROUTER_REFRESH, new JsonObject())); //$NON-NLS-1$

        assertEquals(RouteResult.Kind.PROXY_SELF, result.kind);
    }

    // ---- list_projects -> FAN_OUT_LIST_PROJECTS ----

    @Test
    public void testListProjectsIsFanOut()
    {
        ProjectRouter router = new ProjectRouter(newRegistry(20000, 20001));

        RouteResult result =
            router.route(McpWire.METHOD_TOOLS_CALL, toolCall("1", ProjectRouter.TOOL_LIST_PROJECTS, new JsonObject())); //$NON-NLS-1$

        assertEquals(RouteResult.Kind.FAN_OUT_LIST_PROJECTS, result.kind);
    }

    // ---- known project -> BACKEND(owner) ----

    @Test
    public void testKnownProjectRoutesToItsOwner()
    {
        BackendRegistry registry = newRegistry(20000, 20010);
        Backend alpha = backend(20001);
        registry.installStateForTest(List.of(alpha), Map.of("Alpha", List.of(alpha)), Map.of(), Map.of()); //$NON-NLS-1$
        ProjectRouter router = new ProjectRouter(registry);

        RouteResult result = router.route(McpWire.METHOD_TOOLS_CALL,
            toolCall("1", "some_tool", projectArgs("Alpha"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        assertEquals(RouteResult.Kind.BACKEND, result.kind);
        assertSame(alpha, result.backend);
    }

    @Test
    public void testKnownProjectViaLegacyProjectArgument()
    {
        BackendRegistry registry = newRegistry(20000, 20010);
        Backend alpha = backend(20001);
        registry.installStateForTest(List.of(alpha), Map.of("Alpha", List.of(alpha)), Map.of(), Map.of()); //$NON-NLS-1$
        ProjectRouter router = new ProjectRouter(registry);

        RouteResult result = router.route(McpWire.METHOD_TOOLS_CALL,
            toolCall("1", "some_tool", legacyProjectArgs("Alpha"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        assertEquals(RouteResult.Kind.BACKEND, result.kind);
        assertSame(alpha, result.backend);
    }

    // ---- duplicate project -> ERROR naming the ports ----

    @Test
    public void testDuplicateProjectYieldsErrorNamingBothPorts()
    {
        BackendRegistry registry = newRegistry(20000, 20010);
        Backend one = backend(20001);
        Backend two = backend(20002);
        registry.installStateForTest(List.of(one, two), Map.of("Dup", List.of(one, two)), Map.of(), Map.of()); //$NON-NLS-1$
        ProjectRouter router = new ProjectRouter(registry);

        RouteResult result = router.route(McpWire.METHOD_TOOLS_CALL,
            toolCall("1", "some_tool", projectArgs("Dup"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        assertEquals(RouteResult.Kind.ERROR, result.kind);
        assertTrue(result.message(true), result.message(true).contains("20001")); //$NON-NLS-1$
        assertTrue(result.message(true), result.message(true).contains("20002")); //$NON-NLS-1$
        assertTrue(result.message(true), result.message(true).contains("Dup")); //$NON-NLS-1$
        assertTrue(result.message(true), result.message(true).contains("ambiguous")); //$NON-NLS-1$
        assertTrue(result.message(true), result.message(true).contains("router_refresh")); //$NON-NLS-1$
        // A refusal of routing, in the one form: the same call meets the same answer until the duplicate goes.
        McpTestClient.assertNotSent(result.message(true), false);
    }

    // ---- unknown project -> ONE on-miss rescan, then re-lookup ----

    @Test
    public void testUnknownProjectRescansOnceThenRoutesWhenHotPlugged()
    {
        BackendRegistry registry = newRegistry(20000, 20010);
        AtomicInteger refreshCount = new AtomicInteger();
        Backend beta = backend(20003);
        registry.setRefreshForTest(() -> {
            refreshCount.incrementAndGet();
            registry.installStateForTest(List.of(beta), Map.of("Beta", List.of(beta)), Map.of(), Map.of()); //$NON-NLS-1$
        });
        ProjectRouter router = new ProjectRouter(registry);

        RouteResult result = router.route(McpWire.METHOD_TOOLS_CALL,
            toolCall("1", "some_tool", projectArgs("Beta"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        assertEquals("hot-plug must be noticed by exactly one on-miss rescan", 1, refreshCount.get()); //$NON-NLS-1$
        assertEquals(RouteResult.Kind.BACKEND, result.kind);
        assertSame(beta, result.backend);
    }

    @Test
    public void testUnknownProjectStillUnknownAfterRescanYieldsActionableError()
    {
        BackendRegistry registry = newRegistry(20000, 20010);
        AtomicInteger refreshCount = new AtomicInteger();
        registry.setRefreshForTest(refreshCount::incrementAndGet);
        ProjectRouter router = new ProjectRouter(registry);

        RouteResult result = router.route(McpWire.METHOD_TOOLS_CALL,
            toolCall("1", "some_tool", projectArgs("Ghost"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        assertEquals("exactly one on-miss rescan, never a loop", 1, refreshCount.get()); //$NON-NLS-1$
        assertEquals(RouteResult.Kind.ERROR, result.kind);
        assertTrue(result.message(true),
            result.message(true).contains(ProjectRouter.NO_EDT_SERVES_PROJECT + " 'Ghost'")); //$NON-NLS-1$
        assertTrue(result.message(true), result.message(true).contains("Live EDTs: none")); //$NON-NLS-1$
        assertTrue(result.message(true), result.message(true).contains("router_refresh")); //$NON-NLS-1$
        assertTrue(result.message(true), result.message(true).contains(McpWire.RETRY_SAME_CALL_LATER));
        McpTestClient.assertNotSent(result.message(true), true);
    }

    /**
     * A route miss whose rescan the proxy is marked as stopping under ({@link BackendRegistry#stop}) gets the stop's
     * answer, not one to wait for an EDT: that scan noticed nothing.
     */
    @Test
    public void aRouteMissWhoseRescanTheStopCatchesIsAnsweredWithTheStop()
    {
        BackendRegistry registry = newRegistry(20000, 20010);
        registry.setRefreshForTest(registry::stop);
        ProjectRouter router = new ProjectRouter(registry);

        RouteResult result = router.route(McpWire.METHOD_TOOLS_CALL,
            toolCall("1", "some_tool", projectArgs("Ghost"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        assertEquals(RouteResult.Kind.ERROR, result.kind);
        String message = result.message(true);
        McpTestClient.assertNotSent(message, true);
        assertTrue("it says why: " + message, //$NON-NLS-1$
            message.toLowerCase(java.util.Locale.ROOT).contains(Backend.PROXY_STOPPING));
        assertFalse("not a route miss to wait out: " + message, message.contains(ProjectRouter.NO_EDT_SERVES_PROJECT)); //$NON-NLS-1$
    }

    // ---- one known owner, and a live backend whose projects are unknown ----

    /**
     * A router over two live backends: {@code owner} (port 8765, workspace {@code /work/a}) holds project
     * "Alpha", and the project listing of the one on port 8766 went unanswered.
     */
    private static ProjectRouter routerWithASilentBackendNextTo(Backend owner)
    {
        BackendRegistry registry = newRegistry(8765, 8766);
        registry.installStateForTest(List.of(owner, backend(8766)), Map.of("Alpha", List.of(owner)), Map.of(8766, BackendRegistry.Listing.UNANSWERED), //$NON-NLS-1$
            Map.of(8765, "/work/a")); //$NON-NLS-1$
        return new ProjectRouter(registry);
    }

    @Test
    public void testProjectOnlyCallIsRefusedWhileALiveBackendDidNotAnswerTheProjectListing()
    {
        Backend owner = backend(8765);
        ProjectRouter router = routerWithASilentBackendNextTo(owner);

        ProjectRouter.RouteResult result =
            router.route(McpWire.METHOD_TOOLS_CALL, toolCall("1", "some_tool", projectArgs("Alpha"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        assertEquals("the silent backend may hold a project of that name too", //$NON-NLS-1$
            ProjectRouter.RouteResult.Kind.ERROR, result.kind);
        assertTrue(result.message(true), result.message(true).contains("8766") //$NON-NLS-1$
            && result.message(true).contains(McpWire.UNANSWERED_PROJECT_LISTING) //$NON-NLS-1$
            && result.message(true).contains(WorkspaceRouting.WORKSPACE_PATH)); //$NON-NLS-1$
        McpTestClient.assertNotSent(result.message(true), true);
        assertTrue("waiting may help, and it is advised in the words of every routing refusal it may help: " //$NON-NLS-1$
            + result.message(true), result.message(true).endsWith(ProjectRouter.WAIT_FOR_EDT));
    }

    @Test
    public void testProjectOnlyCallIsRefusedWhileALiveBackendsListWasCutOrIsUnsupported()
    {
        String[][] causes = { { "TRUNCATED", "CUT by the output size cap" }, { "UNSUPPORTED", "update the plugin" } }; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        for (String[] cause : causes)
        {
            BackendRegistry registry = newRegistry(8765, 8766);
            Backend owner = backend(8765);
            Backend other = backend(8766);
            registry.installStateForTest(List.of(owner, other), Map.of("Alpha", List.of(owner)), //$NON-NLS-1$
                Map.of(8766, BackendRegistry.Listing.valueOf(cause[0])), Map.of(8765, "/work/a")); //$NON-NLS-1$
            ProjectRouter router = new ProjectRouter(registry);

            ProjectRouter.RouteResult refused =
                router.route(McpWire.METHOD_TOOLS_CALL, toolCall("1", "some_tool", projectArgs("Alpha"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            JsonObject scoped = projectArgs("Alpha"); //$NON-NLS-1$ //$NON-NLS-2$
            scoped.addProperty(WorkspaceRouting.WORKSPACE_PATH, "/work/a"); //$NON-NLS-1$
            ProjectRouter.RouteResult selected = router.route(McpWire.METHOD_TOOLS_CALL, toolCall("1", "some_tool", scoped)); //$NON-NLS-1$

            assertEquals(cause[0] + ": the other EDT may hold a project of that name too", //$NON-NLS-1$
                ProjectRouter.RouteResult.Kind.ERROR, refused.kind);
            assertTrue(cause[0] + ": " + refused.message(true), refused.message(true).contains(Backend.label(8766)) //$NON-NLS-1$
                && refused.message(true).contains(cause[1])
                && refused.message(true).contains(McpWire.NOTHING_RAN)
                && refused.message(true).contains(WorkspaceRouting.WORKSPACE_PATH)); //$NON-NLS-1$
            assertFalse(cause[0] + ": waiting does not help: " + refused.message(true), //$NON-NLS-1$
                refused.message(true).contains(McpWire.RETRY_SAME_CALL));
            assertSame(cause[0] + ": a named workspace still routes", owner, selected.backend); //$NON-NLS-1$

            // One answered listing of that EDT clears it.
            registry.installStateForTest(List.of(owner, other), Map.of("Alpha", List.of(owner)), Map.of(), Map.of()); //$NON-NLS-1$
            assertSame(cause[0], owner, router.route(McpWire.METHOD_TOOLS_CALL,
                toolCall("1", "some_tool", projectArgs("Alpha"))).backend); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
    }

    @Test
    public void testWaitingIsOfferedOnlyWhenItMayHelpForEveryEdtWhoseProjectsAreUnknown()
    {
        BackendRegistry registry = newRegistry(8765, 8767);
        Backend owner = backend(8765);
        registry.installStateForTest(List.of(owner, backend(8766), backend(8767)), Map.of("Alpha", List.of(owner)), //$NON-NLS-1$
            Map.of(8766, BackendRegistry.Listing.UNANSWERED, 8767, BackendRegistry.Listing.UNSUPPORTED), Map.of());

        ProjectRouter.RouteResult refused = new ProjectRouter(registry)
            .route(McpWire.METHOD_TOOLS_CALL, toolCall("1", "some_tool", projectArgs("Alpha"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        assertEquals(ProjectRouter.RouteResult.Kind.ERROR, refused.kind);
        assertTrue(refused.message(true), refused.message(true).contains(Backend.label(8766))
            && refused.message(true).contains(Backend.label(8767)));
        assertFalse("the old plugin stays, so waiting cannot help: " + refused.message(true), //$NON-NLS-1$
            refused.message(true).contains(McpWire.RETRY_SAME_CALL));
    }

    @Test
    public void testARefreshBetweenTwoRegistryReadsCannotRouteACallNeitherSnapshotPermits()
    {
        BackendRegistry registry = newRegistry(8765, 8766);
        Backend first = backend(8765);
        Backend second = backend(8766);
        // Before the refresh: the first backend holds the project and the second did not say what it holds.
        registry.installStateForTest(List.of(first, second), Map.of("Alpha", List.of(first)), Map.of(8766, BackendRegistry.Listing.UNANSWERED), //$NON-NLS-1$
            Map.of());
        // After it: both hold the project. Either way the call must not be routed.
        registry.afterViewsReadForTest = () -> {
            registry.afterViewsReadForTest = null;
            registry.installStateForTest(List.of(first, second), Map.of("Alpha", List.of(first, second)), Map.of(), //$NON-NLS-1$
                Map.of());
        };

        ProjectRouter.RouteResult result = new ProjectRouter(registry)
            .route(McpWire.METHOD_TOOLS_CALL, toolCall("1", "some_tool", projectArgs("Alpha"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        assertEquals("one snapshot says unknown, the other says ambiguous: neither routes it", //$NON-NLS-1$
            ProjectRouter.RouteResult.Kind.ERROR, result.kind);
    }

    @Test
    public void testARoutingErrorDescribesTheSnapshotThatFoundNothing()
    {
        BackendRegistry registry = newRegistry(8765, 8766);
        registry.setRefreshForTest(() -> { });
        Backend first = backend(8765);
        Backend second = backend(8766);
        registry.installStateForTest(List.of(first, second), Map.of(), Map.of(8766, BackendRegistry.Listing.UNANSWERED),
            Map.of());
        // The lookup after the rescan finds nothing; a refresh that publishes right after it finds the project, and
        // finds the second backend's listing cut instead of unanswered.
        int[] reads = new int[1];
        registry.afterViewsReadForTest = () -> {
            if (++reads[0] == 2)
            {
                registry.installStateForTest(List.of(first, second), Map.of("Ghost", List.of(first)), //$NON-NLS-1$
                    Map.of(8766, BackendRegistry.Listing.TRUNCATED), Map.of());
            }
        };

        ProjectRouter.RouteResult result = new ProjectRouter(registry)
            .route(McpWire.METHOD_TOOLS_CALL, toolCall("1", "some_tool", projectArgs("Ghost"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        assertEquals(ProjectRouter.RouteResult.Kind.ERROR, result.kind);
        assertFalse("the error must not list as live the very owner it says is missing: " + result.message(true), //$NON-NLS-1$
            result.message(true).contains("(projects: Ghost)")); //$NON-NLS-1$
        assertTrue("the cause it names is that snapshot's: " + result.message(true), //$NON-NLS-1$
            result.message(true).contains(McpWire.UNANSWERED_PROJECT_LISTING) //$NON-NLS-1$
                && !result.message(true).contains("CUT by the output size cap")); //$NON-NLS-1$
    }

    @Test
    public void testAWorkspaceScopedListProjectsCarriesTheBackendItSelected()
    {
        BackendRegistry registry = newRegistry(8765, 8766);
        Backend first = backend(8765);
        Backend second = backend(8766);
        registry.installStateForTest(List.of(first, second), Map.of(), Map.of(), Map.of(8765, "/work/a", 8766, "/work/b")); //$NON-NLS-1$ //$NON-NLS-2$
        JsonObject arguments = new JsonObject();
        arguments.addProperty(WorkspaceRouting.WORKSPACE_PATH, "/work/b"); //$NON-NLS-1$

        ProjectRouter.RouteResult result = new ProjectRouter(registry)
            .route(McpWire.METHOD_TOOLS_CALL, toolCall("1", ProjectRouter.TOOL_LIST_PROJECTS, arguments));

        assertEquals(ProjectRouter.RouteResult.Kind.FAN_OUT_LIST_PROJECTS, result.kind);
        assertSame("the listing goes to the backend the route selected, not to a later lookup", second, result.backend); //$NON-NLS-1$
    }

    @Test
    public void testExplicitWorkspaceRoutesWhileALiveBackendDidNotAnswerTheProjectListing()
    {
        Backend owner = backend(8765);
        ProjectRouter router = routerWithASilentBackendNextTo(owner);
        JsonObject arguments = projectArgs("Alpha"); //$NON-NLS-1$ //$NON-NLS-2$
        arguments.addProperty(WorkspaceRouting.WORKSPACE_PATH, "/work/a"); //$NON-NLS-1$

        ProjectRouter.RouteResult result = router.route(McpWire.METHOD_TOOLS_CALL, toolCall("1", "some_tool", arguments)); //$NON-NLS-1$

        assertEquals("the caller named the EDT itself", ProjectRouter.RouteResult.Kind.BACKEND, result.kind); //$NON-NLS-1$
        assertSame(owner, result.backend);
    }

    @Test
    public void testProjectOnlyCallRoutesWhenEveryLiveBackendAnsweredTheProjectListing()
    {
        BackendRegistry registry = newRegistry(8765, 8766);
        Backend owner = backend(8765);
        Backend other = backend(8766);
        registry.installStateForTest(List.of(owner, other), Map.of("Alpha", List.of(owner)), Map.of(), //$NON-NLS-1$
            Map.of(8765, "/work/a", 8766, "/work/b")); //$NON-NLS-1$ //$NON-NLS-2$
        ProjectRouter router = new ProjectRouter(registry);

        ProjectRouter.RouteResult result =
            router.route(McpWire.METHOD_TOOLS_CALL, toolCall("1", "some_tool", projectArgs("Alpha"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        assertEquals(ProjectRouter.RouteResult.Kind.BACKEND, result.kind);
        assertSame(owner, result.backend);
    }

    // ---- no project arg -> the first live backend ----

    @Test
    public void testNoProjectArgRoutesToFirstLiveBackendByAscendingPort()
    {
        BackendRegistry registry = newRegistry(20000, 20010);
        Backend high = backend(20005);
        Backend low = backend(20002);
        registry.installStateForTest(List.of(high, low), Map.of(), Map.of(), Map.of());
        ProjectRouter router = new ProjectRouter(registry);

        RouteResult result =
            router.route(McpWire.METHOD_TOOLS_CALL, toolCall("1", "some_unscoped_tool", new JsonObject())); //$NON-NLS-1$

        assertEquals(RouteResult.Kind.BACKEND, result.kind);
        assertEquals(20002, result.backend.getPort());
    }

    @Test
    public void testNonToolsCallMethodIgnoresProjectArgAndRoutesUnscoped()
    {
        BackendRegistry registry = newRegistry(20000, 20010);
        Backend only = backend(20002);
        registry.installStateForTest(List.of(only), Map.of(), Map.of(), Map.of());
        ProjectRouter router = new ProjectRouter(registry);
        JsonObject request = toolCall("1", "irrelevant_tool", projectArgs("Whatever")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        // Method is "ping", not "tools/call" - the tool-name / project rules never apply,
        // even though the request body itself carries a params.arguments.projectName.
        RouteResult result = router.route(McpWire.METHOD_PING, request);

        assertEquals(RouteResult.Kind.BACKEND, result.kind);
        assertSame(only, result.backend);
    }

    @Test
    public void testMalformedRequestRoutesUnscoped()
    {
        BackendRegistry registry = newRegistry(20000, 20010);
        Backend only = backend(20002);
        registry.installStateForTest(List.of(only), Map.of(), Map.of(), Map.of());
        ProjectRouter router = new ProjectRouter(registry);

        RouteResult result = router.route(McpWire.METHOD_TOOLS_CALL, null);

        assertEquals(RouteResult.Kind.BACKEND, result.kind);
        assertSame(only, result.backend);
    }

    // ---- zero live -> ERROR mentioning the scan range ----

    @Test
    public void testZeroLiveBackendsYieldsErrorMentioningScanRange()
    {
        BackendRegistry registry = newRegistry(21000, 21005);
        ProjectRouter router = new ProjectRouter(registry);

        RouteResult result =
            router.route(McpWire.METHOD_TOOLS_CALL, toolCall("1", "some_unscoped_tool", new JsonObject())); //$NON-NLS-1$

        assertEquals(RouteResult.Kind.ERROR, result.kind);
        assertTrue(result.message(true), result.message(true).contains("21000-21005")); //$NON-NLS-1$
        assertTrue(result.message(true), result.message(true).contains("router_refresh")); //$NON-NLS-1$
        // The same refusal as a project no running EDT serves, in the same words: an EDT may still be starting.
        McpTestClient.assertNotSent(result.message(true), true);
        assertTrue(result.message(true), result.message(true).endsWith(ProjectRouter.WAIT_FOR_EDT));
    }

    // ---- extractProjectArg ----

    @Test
    public void testExtractProjectArgPrefersProjectNameOverProject()
    {
        JsonObject arguments = new JsonObject();
        arguments.addProperty("projectName", "Alpha"); //$NON-NLS-1$ //$NON-NLS-2$
        arguments.addProperty("project", "Beta"); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals("Alpha", ProjectRouter.extractProjectArg(toolCall("1", "some_tool", arguments))); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testExtractProjectArgFallsBackToProject()
    {
        JsonObject request = toolCall("1", "some_tool", legacyProjectArgs("Beta")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        assertEquals("Beta", ProjectRouter.extractProjectArg(request)); //$NON-NLS-1$
    }

    @Test
    public void testExtractProjectArgBlankProjectNameFallsBackToProject()
    {
        JsonObject arguments = new JsonObject();
        arguments.addProperty("projectName", "   "); //$NON-NLS-1$ //$NON-NLS-2$
        arguments.addProperty("project", "Beta"); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals("Beta", //$NON-NLS-1$
            ProjectRouter.extractProjectArg(toolCall("1", "some_tool", arguments))); //$NON-NLS-1$
    }

    @Test
    public void testExtractProjectArgAbsentReturnsNull()
    {
        assertNull(ProjectRouter.extractProjectArg(null));
        assertNull(ProjectRouter.extractProjectArg(new JsonObject()));
        assertNull(ProjectRouter.extractProjectArg(toolCall("1", "some_tool", new JsonObject()))); //$NON-NLS-1$
    }
}
