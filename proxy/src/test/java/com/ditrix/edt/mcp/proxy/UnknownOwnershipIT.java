/**
 * MCP Server for EDT - Multi-EDT proxy
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.proxy;

import static com.ditrix.edt.mcp.proxy.ProxyRoutingIT.stopQuietly;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.Timeout;

import com.google.gson.JsonObject;

/**
 * A live EDT that does not answer the project listing has UNKNOWN projects, not none: while its ownership is
 * unknown, a call that names only a project is refused rather than routed to the one EDT known to hold it - the
 * silent one may hold a project of that name too, and a write must not reach the wrong workspace.
 */
public class UnknownOwnershipIT
{
    private static final String SHARED = "SharedProject"; //$NON-NLS-1$
    private static final String WORKSPACE_A = "C:/workspaces/a"; //$NON-NLS-1$
    private static final String WORKSPACE_B = "C:/workspaces/b"; //$NON-NLS-1$

    @Rule
    public final Timeout globalTimeout = Timeout.seconds(60);

    private FakeBackend backendA;
    private FakeBackend backendB;
    private ProxyRoutingIT.ProxyFixture proxy;
    private McpProxyHandler handler;
    private String session;

    @Before
    public void setUp() throws Exception
    {
        List<FakeBackend> started = FakeBackend.startAdjacent(port -> backend(port, WORKSPACE_A),
            port -> backend(port, WORKSPACE_B));
        backendA = started.get(0);
        backendB = started.get(1);
        proxy = new ProxyRoutingIT.ProxyFixture(backendA.getPort(), backendB.getPort());
        proxy.start();
        handler = proxy.handler();
        session = RecordingExchange.openSession(handler);
    }

    @After
    public void tearDown()
    {
        if (proxy != null)
        {
            proxy.stop();
        }
        stopQuietly(backendA);
        stopQuietly(backendB);
    }

    @Test
    public void aProjectOnlyCallIsRefusedWhileAnEdtThatMayHoldTheProjectDoesNotAnswerTheListing()
    {
        // B is too busy to list its projects; its /health still answers.
        backendB.listProjectsAnswers(FakeBackend.ListProjects.BUSY);
        String status = call(ProjectRouter.TOOL_ROUTER_REFRESH, new JsonObject());
        assertTrue("the status names the EDT whose projects are unknown: " + status, //$NON-NLS-1$
            status.contains("\"unansweredBackends\":[" + backendB.getPort() + "]")); //$NON-NLS-1$ //$NON-NLS-2$

        String refused = call(FakeBackend.TOOL_ECHO_PORT, project(SHARED));

        assertTrue("refused, not routed to the one EDT known to hold it: " + refused, //$NON-NLS-1$
            McpTestClient.isToolError(refused)); //$NON-NLS-1$
        assertTrue("the call reached no EDT", backendA.toolCallSessions(FakeBackend.TOOL_ECHO_PORT).isEmpty()); //$NON-NLS-1$
        assertTrue("it says which EDT refused the project listing, in its words: " + refused, //$NON-NLS-1$
            refused.contains(Backend.label(backendB.getPort()) + " " + McpWire.REFUSED_PROJECT_LISTING + ": " //$NON-NLS-1$ //$NON-NLS-2$
                + FakeBackend.BUSY_WHY));
        assertTrue("it says the proxy did not send it, in the words every such refusal uses: " + refused, //$NON-NLS-1$
            refused.contains(McpWire.NOT_SENT));
        assertTrue("and what to do: " + refused, refused.contains(WorkspaceRouting.WORKSPACE)); //$NON-NLS-1$
    }

    @Test
    public void aListingRefusedAsARequestLeavesTheEdtsProjectsUnknownNotItsPluginUnsupported()
    {
        for (FakeBackend.ListProjects refusal : new FakeBackend.ListProjects[] { FakeBackend.ListProjects.REFUSED, FakeBackend.ListProjects.UNAVAILABLE })
        {
            // Not a tool that ran and failed: the request itself is refused - with a JSON-RPC error under HTTP 200,
            // or with an HTTP failure and no JSON-RPC message at all.
            backendB.listProjectsAnswers(refusal);
            String status = call(ProjectRouter.TOOL_ROUTER_REFRESH, new JsonObject());
            assertTrue(refusal + " - unknown, not an old plugin: " + status, //$NON-NLS-1$
                status.contains("\"unansweredBackends\":[" + backendB.getPort() + "]") //$NON-NLS-1$ //$NON-NLS-2$
                    && status.contains("\"unsupportedBackends\":[]")); //$NON-NLS-1$

            String refused = call(FakeBackend.TOOL_ECHO_PORT, project(SHARED));

            assertTrue(refusal + " - refused, not routed: " + refused, //$NON-NLS-1$
                McpTestClient.isToolError(refused)); //$NON-NLS-1$
            assertTrue("the call reached no EDT", backendA.toolCallSessions(FakeBackend.TOOL_ECHO_PORT).isEmpty()); //$NON-NLS-1$
        }
    }

    @Test
    public void aListingTheEdtRefusedIsQuotedAndWaitingIsNotPromised()
    {
        backendB.listProjectsAnswers(FakeBackend.ListProjects.BUSY);
        String status = call(ProjectRouter.TOOL_ROUTER_REFRESH, new JsonObject());
        assertTrue("the status says why B's projects are unknown: " + status, //$NON-NLS-1$
            status.contains(FakeBackend.BUSY_WHY));

        String refused = call(FakeBackend.TOOL_ECHO_PORT, project(SHARED));

        assertTrue(refused, McpTestClient.isToolError(refused));
        assertTrue("it quotes what B said: " + refused, refused.contains(FakeBackend.BUSY_WHY));
        assertEquals("one outcome - of this call, not of B's listing: " + refused, //$NON-NLS-1$
            refused.indexOf(McpWire.NOTHING_RAN), refused.lastIndexOf(McpWire.NOTHING_RAN));
        assertFalse("B answered, so waiting is not promised to help: " + refused, //$NON-NLS-1$
            refused.contains(McpWire.RETRY_SAME_CALL) || refused.contains("still starting")); //$NON-NLS-1$
    }

    @Test
    public void aListingThatTimesOutKeepsTheGuessThatWaitingHelps()
    {
        proxy.registry().discoveryTimeoutSeconds = FakeBackend.GATED_DISCOVERY_TIMEOUT_SECONDS;
        try (FakeBackend.RequestGate silent = backendB.holdListings())
        {
            call(ProjectRouter.TOOL_ROUTER_REFRESH, new JsonObject());

            String refused = call(FakeBackend.TOOL_ECHO_PORT, project(SHARED));

            assertTrue(refused, McpTestClient.isToolError(refused));
            assertTrue("B said nothing: " + refused, refused.contains("busy, or still starting") //$NON-NLS-1$ //$NON-NLS-2$
                && refused.contains(McpWire.RETRY_SAME_CALL_LATER));
        }
    }

    @Test
    public void anEdtWithoutAMachineListIsReportedWhenItBeginsNotOnEveryScan()
    {
        List<String> told = new CopyOnWriteArrayList<>();
        Handler listener = new Handler()
        {
            @Override
            public void publish(LogRecord record)
            {
                if (record.getLevel().intValue() >= Level.INFO.intValue()
                    && record.getMessage().startsWith(Backend.label(backendB.getPort())))
                {
                    told.add(record.getLevel() + " " + record.getMessage()); //$NON-NLS-1$
                }
            }

            @Override
            public void flush()
            {
                // nothing is buffered
            }

            @Override
            public void close()
            {
                // nothing is held
            }
        };
        Logger logger = Logger.getLogger(BackendRegistry.class.getName());
        logger.addHandler(listener);
        try (ProblemLog problems = ProblemLog.of(BackendRegistry.class))
        {
            backendB.listProjectsAnswers(FakeBackend.ListProjects.LEGACY);
            for (int scan = 0; scan < 3; scan++)
            {
                call(ProjectRouter.TOOL_ROUTER_REFRESH, new JsonObject());
            }
            assertEquals("told once, when it began: " + told, 1, told.size()); //$NON-NLS-1$
            problems.assertNone("a state that lasts"); //$NON-NLS-1$
        }
        finally
        {
            logger.removeHandler(listener);
        }
    }

    @Test
    public void anEdtWithoutAMachineListBlocksProjectOnlyRoutingAndIsNamedInTheListing()
    {
        backendB.listProjectsAnswers(FakeBackend.ListProjects.LEGACY);
        String status = call(ProjectRouter.TOOL_ROUTER_REFRESH, new JsonObject());
        assertTrue(status, status.contains("\"unsupportedBackends\":[" + backendB.getPort() + "]")); //$NON-NLS-1$ //$NON-NLS-2$

        String refused = call(FakeBackend.TOOL_ECHO_PORT, project(SHARED));
        JsonObject scoped = project(SHARED);
        scoped.addProperty(WorkspaceRouting.WORKSPACE, WORKSPACE_A);
        String routed = call(FakeBackend.TOOL_ECHO_PORT, scoped);
        String listing = call(ProjectRouter.TOOL_LIST_PROJECTS, new JsonObject());

        assertTrue("B may hold the project too: " + refused, McpTestClient.isToolError(refused)); //$NON-NLS-1$
        assertTrue("it says what to do: " + refused, refused.contains("update the plugin") //$NON-NLS-1$ //$NON-NLS-2$
            && refused.contains(WorkspaceRouting.WORKSPACE)); //$NON-NLS-1$
        assertFalse("a named workspace still routes: " + routed, McpTestClient.isToolError(routed)); //$NON-NLS-1$
        assertEquals(1, backendA.toolCallSessions(FakeBackend.TOOL_ECHO_PORT).size());
        assertTrue("the listing names the EDT whose projects it lacks: " + listing, //$NON-NLS-1$
            listing.contains(BackendRegistry.ProjectsUnknown.of(BackendRegistry.Listing.UNSUPPORTED).sentence(backendB.getPort())));
    }

    @Test
    public void anEdtThatDidNotAnswerItsListingIsAskedLast()
    {
        // A, on the lower port, does not list its projects while the test runs.
        proxy.registry().discoveryTimeoutSeconds = FakeBackend.GATED_DISCOVERY_TIMEOUT_SECONDS;
        try (FakeBackend.RequestGate silent = backendA.holdListings())
        {
            call(ProjectRouter.TOOL_ROUTER_REFRESH, new JsonObject());
            int toolsListsOfA = backendA.toolsListCount();

            RecordingExchange.post(session, McpTestClient.toolsListRequest("3")) //$NON-NLS-1$
                .handledBy(handler);
            String unscoped = call(FakeBackend.TOOL_ECHO_PORT, new JsonObject());
            long asked = System.nanoTime();
            String listing = call(ProjectRouter.TOOL_LIST_PROJECTS, new JsonObject());
            long waited = System.nanoTime() - asked;

            assertEquals("tools/list went to the EDT that answered", toolsListsOfA, backendA.toolsListCount()); //$NON-NLS-1$
            assertFalse(unscoped, McpTestClient.isToolError(unscoped));
            assertEquals("a call that names no project went to the EDT that answered", 1, //$NON-NLS-1$
                backendB.toolCallSessions(FakeBackend.TOOL_ECHO_PORT).size());
            assertTrue(listing, listing.contains(Backend.label(backendA.getPort()) + " " + McpWire.UNANSWERED_PROJECT_LISTING)); //$NON-NLS-1$
            // The call timeout could not have ended the wait for A before it ran out.
            assertTrue("the fan-out asked A with the short discovery timeout, not the call timeout: " //$NON-NLS-1$
                + java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(waited) + " ms", //$NON-NLS-1$
                waited < java.util.concurrent.TimeUnit.SECONDS.toNanos(proxy.config().backendTimeoutSeconds));
        }
    }

    /** A froze after the scan that listed its projects, so nothing told the proxy to expect silence. */
    @Test
    public void anEdtThatFrozeAfterItsListingHoldsNoListingForTheCallTimeout()
    {
        proxy.registry().discoveryTimeoutSeconds = FakeBackend.GATED_DISCOVERY_TIMEOUT_SECONDS;
        try (FakeBackend.RequestGate frozen = backendA.holdListings();
            FakeBackend.RequestGate noTools = backendA.holdToolsLists())
        {
            long asked = System.nanoTime();
            String listing = call(ProjectRouter.TOOL_LIST_PROJECTS, new JsonObject());
            long listed = System.nanoTime();
            String tools = RecordingExchange.post(session, McpTestClient.toolsListRequest("3")) //$NON-NLS-1$
                .handledBy(handler).body();
            long waited = Math.max(listed - asked, System.nanoTime() - listed);

            assertTrue(listing, listing.contains(Backend.label(backendA.getPort()) + " " + McpWire.UNANSWERED_PROJECT_LISTING)); //$NON-NLS-1$
            assertEquals("tools/list went to A first", 1, noTools.held()); //$NON-NLS-1$
            assertTrue("and then to B: " + tools, tools.contains(FakeBackend.TOOL_ECHO_PORT)); //$NON-NLS-1$
            assertTrue("each ended with the discovery timeout, not the call timeout", //$NON-NLS-1$
                waited < java.util.concurrent.TimeUnit.SECONDS.toNanos(proxy.config().backendTimeoutSeconds));
        }
    }

    @Test
    public void aToolsListAnEdtRefusesIsAskedOfTheNextOneAndNotCached()
    {
        backendA.refuseToolsList();
        String fromB = RecordingExchange.post(session, McpTestClient.toolsListRequest("3")).handledBy(handler).body(); //$NON-NLS-1$
        assertTrue(fromB, fromB.contains(FakeBackend.TOOL_ECHO_PORT));

        backendB.refuseToolsList();
        String cached = RecordingExchange.post(session, McpTestClient.toolsListRequest("4")).handledBy(handler).body(); //$NON-NLS-1$
        assertTrue("the last tool list, not the refusal: " + cached, cached.contains(FakeBackend.TOOL_ECHO_PORT)); //$NON-NLS-1$

        proxy.registry().cacheToolsListResponse(null);
        String refused = RecordingExchange.post(session, McpTestClient.toolsListRequest("5")).handledBy(handler).body(); //$NON-NLS-1$
        assertTrue("with none, the EDT's own words: " + refused, refused.contains(FakeBackend.TOOLS_LIST_REFUSAL)); //$NON-NLS-1$
    }

    @Test
    public void aCallNamingTheWorkspaceOfAnEdtWhoseProjectsAreUnknownGoesToThatEdt()
    {
        // B's health probe times out on every scan, so its projects stay unknown; its /mcp still answers, the
        // workspace check included.
        FakeBackend.RequestGate release = backendB.holdHealth();
        String answer;
        try
        {
            call(ProjectRouter.TOOL_ROUTER_REFRESH, new JsonObject());
            JsonObject arguments = project(SHARED);
            arguments.addProperty(WorkspaceRouting.WORKSPACE, WORKSPACE_B);
            answer = call(FakeBackend.TOOL_ECHO_PORT, arguments);
        }
        finally
        {
            release.close();
        }

        assertFalse(answer, McpTestClient.isToolError(answer));
        assertEquals("the named workspace's EDT served it", 1, backendB.toolCallSessions(FakeBackend.TOOL_ECHO_PORT).size()); //$NON-NLS-1$
    }

    @Test
    public void anEdtWhoseListIsCutOrUnsupportedCannotBeSelectedByTheWorkspaceItReportedBefore()
    {
        for (FakeBackend.ListProjects incomplete : new FakeBackend.ListProjects[] { FakeBackend.ListProjects.TRUNCATED,
            FakeBackend.ListProjects.LEGACY })
        {
            // B reported its workspace with its first listing; now its listing gives none.
            backendB.listProjectsAnswers(incomplete);
            String status = call(ProjectRouter.TOOL_ROUTER_REFRESH, new JsonObject());
            String kind = incomplete == FakeBackend.ListProjects.TRUNCATED ? "truncatedBackends" : "unsupportedBackends"; //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(incomplete + ": " + status, status.contains("\"" + kind + "\":[" + backendB.getPort() + "]")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            assertFalse(incomplete + " - no workspace the check could confirm is kept: " + status, //$NON-NLS-1$
                status.contains(WORKSPACE_B));

            JsonObject arguments = project(SHARED);
            arguments.addProperty(WorkspaceRouting.WORKSPACE, WORKSPACE_B);
            String refused = call(FakeBackend.TOOL_ECHO_PORT, arguments);

            assertTrue(incomplete + ": " + refused, McpTestClient.isToolError(refused));
            assertTrue(incomplete + " - not routed there: " + refused, //$NON-NLS-1$
                refused.contains(ProjectRouter.NO_EDT_SERVES_PROJECT));
            assertTrue(incomplete + " - and it says why: " + refused, refused.contains(Backend.label(backendB.getPort()))); //$NON-NLS-1$
            assertTrue("the call reached no EDT", backendB.toolCallSessions(FakeBackend.TOOL_ECHO_PORT).isEmpty()); //$NON-NLS-1$
            backendB.listProjectsAnswers(FakeBackend.ListProjects.LISTS);
            call(ProjectRouter.TOOL_ROUTER_REFRESH, new JsonObject());
        }
    }

    @Test
    public void aWorkspaceCheckAnsweredWithACutOrUnsupportedListSaysSoAndSendsNothing()
    {
        String[][] cases = { { "TRUNCATED", "CUT by the output size cap", "shorten" }, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            { "LEGACY", "too old to list its projects", "update the plugin" } }; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        for (String[] each : cases)
        {
            // The snapshot still holds B's workspace from its last answered listing; the check before the call meets
            // a listing that gives none.
            backendB.listProjectsAnswers(FakeBackend.ListProjects.valueOf(each[0]));
            int scans = proxy.registry().scanCount();
            JsonObject arguments = project(SHARED);
            arguments.addProperty(WorkspaceRouting.WORKSPACE, WORKSPACE_B);

            String refused = call(FakeBackend.TOOL_ECHO_PORT, arguments);

            assertTrue(each[0] + ": " + refused, McpTestClient.isToolError(refused));
            assertTrue(each[0] + ": " + refused, //$NON-NLS-1$
                refused.contains(Backend.label(backendB.getPort()) + Backend.WORKSPACE_UNCONFIRMED));
            McpTestClient.assertNotSent(refused, false);
            assertTrue(each[0] + " - why: " + refused, refused.contains(each[1])); //$NON-NLS-1$
            assertTrue(each[0] + " - what to do: " + refused, refused.contains(each[2])); //$NON-NLS-1$
            assertFalse(each[0] + ": " + refused, refused.contains("reported: null")); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue("the call was not sent", backendB.toolCallSessions(FakeBackend.TOOL_ECHO_PORT).isEmpty()); //$NON-NLS-1$
            assertEquals(each[0] + " - the EDT is there and answering: no rescan", scans, proxy.registry().scanCount()); //$NON-NLS-1$
        }
    }

    @Test
    public void aCallNamingTheWorkspaceAnUnansweredEdtReportedIsNotSentToAnotherEdtNowOnItsPort()
    {
        FakeBackend.RequestGate release = backendB.holdHealth();
        String refused;
        try
        {
            // B's health probe times out: it stays live, its projects unknown, with the workspace it reported.
            call(ProjectRouter.TOOL_ROUTER_REFRESH, new JsonObject());
            // Another EDT now answers on B's port, in another workspace.
            backendB.setWorkspace("C:/workspaces/other"); //$NON-NLS-1$
            backendB.invalidateSessions();
            int scans = proxy.registry().scanCount();
            JsonObject arguments = project(SHARED);
            arguments.addProperty(WorkspaceRouting.WORKSPACE, WORKSPACE_B);

            refused = call(FakeBackend.TOOL_ECHO_PORT, arguments);

            assertEquals("an EDT that names another workspace is rescanned once", scans + 1, //$NON-NLS-1$
                proxy.registry().scanCount());
        }
        finally
        {
            release.close();
        }
        assertTrue(refused, McpTestClient.isToolError(refused));
        assertTrue("the mismatch is said: " + refused, refused.contains("no longer confirms workspace")); //$NON-NLS-1$ //$NON-NLS-2$
        McpTestClient.assertNotSent(refused, false);
        assertTrue("the call was not sent", backendB.toolCallSessions(FakeBackend.TOOL_ECHO_PORT).isEmpty()); //$NON-NLS-1$
    }

    @Test
    public void anEdtWhoseHealthAnswerIsLargerThanTheProxyReadsIsDropped()
    {
        // Both EDTs hold the project, so a call that names only the project is ambiguous.
        assertTrue(McpTestClient.isToolError(call(FakeBackend.TOOL_ECHO_PORT, project(SHARED))));
        backendB.setAnswerPadding(McpProxyHandler.MAX_BODY_BYTES);

        String status = call(ProjectRouter.TOOL_ROUTER_REFRESH, new JsonObject());
        String answer = call(FakeBackend.TOOL_ECHO_PORT, project(SHARED));

        assertFalse("B is dropped, not kept with its projects unknown: " + status, //$NON-NLS-1$
            status.contains("\"unansweredBackends\":[" + backendB.getPort() + "]")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse("the project is routable by name again: " + answer, McpTestClient.isToolError(answer)); //$NON-NLS-1$
        assertEquals(1, backendA.toolCallSessions(FakeBackend.TOOL_ECHO_PORT).size());
    }

    @Test
    public void anExplicitWorkspaceStillRoutesWhileAnotherEdtsProjectsAreUnknown()
    {
        backendB.listProjectsAnswers(FakeBackend.ListProjects.BUSY);
        call(ProjectRouter.TOOL_ROUTER_REFRESH, new JsonObject());

        JsonObject arguments = project(SHARED);
        arguments.addProperty(WorkspaceRouting.WORKSPACE, WORKSPACE_A);
        String answer = call(FakeBackend.TOOL_ECHO_PORT, arguments);

        assertFalse(answer, McpTestClient.isToolError(answer)); //$NON-NLS-1$
        assertEquals("the named workspace's EDT served it", 1, backendA.toolCallSessions(FakeBackend.TOOL_ECHO_PORT).size()); //$NON-NLS-1$
    }

    @Test
    public void oneAnsweredListingMakesTheEdtsProjectsKnownAgain()
    {
        backendB.listProjectsAnswers(FakeBackend.ListProjects.BUSY);
        call(ProjectRouter.TOOL_ROUTER_REFRESH, new JsonObject());
        assertTrue(McpTestClient.isToolError(call(FakeBackend.TOOL_ECHO_PORT, project(SHARED)))); //$NON-NLS-1$

        // B answers again, and it turns out not to hold the project.
        backendB.setProjects("OtherProject"); //$NON-NLS-1$
        backendB.listProjectsAnswers(FakeBackend.ListProjects.LISTS);
        call(ProjectRouter.TOOL_ROUTER_REFRESH, new JsonObject());
        String answer = call(FakeBackend.TOOL_ECHO_PORT, project(SHARED));

        assertFalse(answer, McpTestClient.isToolError(answer)); //$NON-NLS-1$
        assertEquals("routed to the one EDT that holds it", 1, backendA.toolCallSessions(FakeBackend.TOOL_ECHO_PORT).size()); //$NON-NLS-1$
    }

    @Test
    public void anEdtWhoseHealthProbeTimesOutOrIsNotOkKeepsItsProjectsUnknown()
    {
        // Both EDTs hold the project, so a call that names only the project is ambiguous.
        assertTrue(McpTestClient.isToolError(call(FakeBackend.TOOL_ECHO_PORT, project(SHARED)))); //$NON-NLS-1$
        FakeBackend.RequestGate release = backendB.holdHealth();
        try
        {
            // B's port is open, but its /health does not answer in time - a GC pause, a busy EDT.
            assertStillLiveWithUnknownProjects("a health probe that timed out");
        }
        finally
        {
            release.close();
        }
        backendB.setHealthStatus("starting"); //$NON-NLS-1$
        assertStillLiveWithUnknownProjects("a health answer that is not ok");
        assertTrue("the call reached no EDT", backendA.toolCallSessions(FakeBackend.TOOL_ECHO_PORT).isEmpty()); //$NON-NLS-1$
    }

    @Test
    public void anEdtThatWasNeverLiveIsNotRegisteredWhileItsHealthProbeTimesOutOrIsNotOk()
    {
        // A registry that has not seen B yet: only a backend that was live is kept with its projects unknown.
        int port = backendB.getPort();
        BackendRegistry fresh = new BackendRegistry(ProxyConfig.parse(new String[] { "--scan", port + "-" + port }, //$NON-NLS-1$ //$NON-NLS-2$
            java.util.Map.of()));
        try (FakeBackend.RequestGate held = backendB.holdHealth())
        {
            fresh.refresh();
            assertTrue("a health probe that timed out registers nothing: " + fresh.live(), fresh.live().isEmpty()); //$NON-NLS-1$
        }
        backendB.setHealthStatus(Backend.HEALTH_STATUS_STARTING);
        fresh.refresh();
        assertTrue("an EDT still starting is not registered: " + fresh.live(), fresh.live().isEmpty()); //$NON-NLS-1$

        backendB.setHealthStatus(Backend.HEALTH_STATUS_OK);
        fresh.refresh();
        assertEquals("once it is ok, it is", 1, fresh.live().size()); //$NON-NLS-1$
    }

    private void assertStillLiveWithUnknownProjects(String cause)
    {
        String status = call(ProjectRouter.TOOL_ROUTER_REFRESH, new JsonObject());
        assertTrue(cause + " leaves B live with its projects unknown: " + status, //$NON-NLS-1$
            status.contains("\"unansweredBackends\":[" + backendB.getPort() + "]")); //$NON-NLS-1$ //$NON-NLS-2$
        String refused = call(FakeBackend.TOOL_ECHO_PORT, project(SHARED));
        assertTrue(cause + " - refused, not routed to the one EDT known to hold it: " + refused, //$NON-NLS-1$
            McpTestClient.isToolError(refused)); //$NON-NLS-1$
    }

    @Test
    public void anEdtThatIsGoneDoesNotKeepTheRouteRefused()
    {
        backendB.listProjectsAnswers(FakeBackend.ListProjects.BUSY);
        call(ProjectRouter.TOOL_ROUTER_REFRESH, new JsonObject());
        assertTrue(McpTestClient.isToolError(call(FakeBackend.TOOL_ECHO_PORT, project(SHARED)))); //$NON-NLS-1$

        stopQuietly(backendB);
        backendB = null;
        call(ProjectRouter.TOOL_ROUTER_REFRESH, new JsonObject());
        String answer = call(FakeBackend.TOOL_ECHO_PORT, project(SHARED));

        assertFalse(answer, McpTestClient.isToolError(answer)); //$NON-NLS-1$
        assertEquals(1, backendA.toolCallSessions(FakeBackend.TOOL_ECHO_PORT).size());
    }

    @Test
    public void aProjectListingWhileAnEdtOfTheSnapshotIsStoppedListsTheOthersAndNamesIt()
    {
        int stopped = backendB.getPort();
        stopQuietly(backendB);
        backendB = null;
        int scans = proxy.registry().scanCount();

        RecordingExchange listing = RecordingExchange.post(session,
            McpTestClient.toolCallRequest("2", ProjectRouter.TOOL_LIST_PROJECTS, null)).handledBy(handler); //$NON-NLS-1$

        assertEquals("a tool result, not an internal error", List.of(200), listing.headerWrites()); //$NON-NLS-1$
        String answer = listing.body();
        assertFalse(answer, McpTestClient.isToolError(answer));
        assertTrue("the other EDT's projects: " + answer, answer.contains(SHARED)); //$NON-NLS-1$
        assertTrue("it names the EDT whose projects are missing: " + answer, //$NON-NLS-1$
            answer.contains(Backend.label(stopped) + " " + McpWire.UNANSWERED_PROJECT_LISTING)); //$NON-NLS-1$
        assertFalse(answer, answer.contains("null")); //$NON-NLS-1$
        assertEquals("a refused connection may be a gone EDT: one rescan", scans + 1, proxy.registry().scanCount()); //$NON-NLS-1$
    }

    @Test
    public void anEdtWhosePortNowAnswersAsAnotherProgramIsDropped()
    {
        String[][] others = { { "404", "Not Found" }, { "200", "<html>a web server</html>" }, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            // A health endpoint of another program, with a status EDT never reports.
            { "200", "{\"status\":\"UP\"}" }, //$NON-NLS-1$ //$NON-NLS-2$
            // Another proxy took the port.
            { "200", "{\"status\":\"ok\",\"role\":\"proxy\"}" } }; //$NON-NLS-1$ //$NON-NLS-2$
        int routed = 0;
        for (String[] other : others)
        {
            // Both EDTs hold the project, so a call that names only the project is ambiguous.
            call(ProjectRouter.TOOL_ROUTER_REFRESH, new JsonObject());
            assertTrue(McpTestClient.isToolError(call(FakeBackend.TOOL_ECHO_PORT, project(SHARED)))); //$NON-NLS-1$

            // EDT B exited and another program took its port.
            backendB.answerHealthAsAnotherProgram(Integer.parseInt(other[0]), other[1]);
            String status = call(ProjectRouter.TOOL_ROUTER_REFRESH, new JsonObject());
            String answer = call(FakeBackend.TOOL_ECHO_PORT, project(SHARED));

            String cause = "HTTP " + other[0] + " " + other[1]; //$NON-NLS-1$ //$NON-NLS-2$
            assertFalse(cause + " - B is dropped, not kept with its projects unknown: " + status, //$NON-NLS-1$
                status.contains("\"unansweredBackends\":[" + backendB.getPort() + "]")); //$NON-NLS-1$ //$NON-NLS-2$
            assertFalse(cause + " - the project is routable by name again: " + answer, //$NON-NLS-1$
                McpTestClient.isToolError(answer));
            assertEquals(cause, ++routed, backendA.toolCallSessions(FakeBackend.TOOL_ECHO_PORT).size());
            backendB.answerHealthAsAnotherProgram(0, null);
        }
    }

    /** An EDT that serves {@link #SHARED} in {@code workspace}; not started. */
    private static FakeBackend backend(int port, String workspace)
    {
        FakeBackend backend = new FakeBackend(port, List.of(SHARED));
        backend.setWorkspace(workspace);
        return backend;
    }

    private static JsonObject project(String name)
    {
        return McpTestClient.projectArgs(name);
    }

    /** Calls a tool through the proxy and returns the response body. */
    private String call(String tool, JsonObject arguments)
    {
        return RecordingExchange.post(session, McpTestClient.toolCallRequest("1", tool, arguments)) //$NON-NLS-1$
            .handledBy(handler).body();
    }
}
