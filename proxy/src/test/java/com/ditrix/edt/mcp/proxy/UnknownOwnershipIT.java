/**
 * MCP Server for EDT - Multi-EDT proxy
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.proxy;

import static com.ditrix.edt.mcp.proxy.ProxyRoutingIT.reserveFreePorts;
import static com.ditrix.edt.mcp.proxy.ProxyRoutingIT.stopQuietly;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.List;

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
    private static final String ECHO = FakeBackend.TOOL_ECHO_PORT;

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
        int[] ports = reserveFreePorts(2);
        backendA = new FakeBackend(ports[0], List.of(SHARED));
        backendB = new FakeBackend(ports[1], List.of(SHARED));
        backendA.setWorkspacePath(WORKSPACE_A);
        backendB.setWorkspacePath(WORKSPACE_B);
        backendA.start();
        backendB.start();
        proxy = new ProxyRoutingIT.ProxyFixture(ports[0], ports[1]);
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
        backendB.setFailingListProjects(true);
        String status = call("router_refresh", new JsonObject()); //$NON-NLS-1$
        assertTrue("the status names the EDT whose projects are unknown: " + status, //$NON-NLS-1$
            status.contains("\"unansweredBackends\":[" + backendB.getPort() + "]")); //$NON-NLS-1$ //$NON-NLS-2$

        String refused = call(ECHO, project(SHARED));

        assertTrue("refused, not routed to the one EDT known to hold it: " + refused, //$NON-NLS-1$
            refused.contains("\"isError\":true")); //$NON-NLS-1$
        assertTrue("the call reached no EDT", backendA.toolCallSessions(ECHO).isEmpty()); //$NON-NLS-1$
        assertTrue("it says which EDT did not answer the project listing: " + refused, //$NON-NLS-1$
            refused.contains(String.valueOf(backendB.getPort())) && refused.contains("did not answer")); //$NON-NLS-1$
        assertTrue("and what to do: " + refused, refused.contains("workspacePath")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void aListingRefusedAsARequestLeavesTheEdtsProjectsUnknownNotItsPluginUnsupported()
    {
        for (int httpStatus : new int[] { 200, 503 })
        {
            // Not a tool that ran and failed: the request itself is refused - with a JSON-RPC error under HTTP 200,
            // or with an HTTP failure and no JSON-RPC message at all.
            backendB.setListProjectsRefusal(httpStatus);
            String status = call("router_refresh", new JsonObject()); //$NON-NLS-1$
            assertTrue("HTTP " + httpStatus + " - unknown, not an old plugin: " + status, //$NON-NLS-1$ //$NON-NLS-2$
                status.contains("\"unansweredBackends\":[" + backendB.getPort() + "]") //$NON-NLS-1$ //$NON-NLS-2$
                    && status.contains("\"unsupportedBackends\":[]")); //$NON-NLS-1$

            String refused = call(ECHO, project(SHARED));

            assertTrue("HTTP " + httpStatus + " - refused, not routed: " + refused, //$NON-NLS-1$ //$NON-NLS-2$
                refused.contains("\"isError\":true")); //$NON-NLS-1$
            assertTrue("the call reached no EDT", backendA.toolCallSessions(ECHO).isEmpty()); //$NON-NLS-1$
        }
    }

    @Test
    public void anExplicitWorkspaceStillRoutesWhileAnotherEdtsProjectsAreUnknown()
    {
        backendB.setFailingListProjects(true);
        call("router_refresh", new JsonObject()); //$NON-NLS-1$

        JsonObject arguments = project(SHARED);
        arguments.addProperty(WorkspaceRouting.WORKSPACE_PATH, WORKSPACE_A);
        String answer = call(ECHO, arguments);

        assertFalse(answer, answer.contains("\"isError\":true")); //$NON-NLS-1$
        assertEquals("the named workspace's EDT served it", 1, backendA.toolCallSessions(ECHO).size()); //$NON-NLS-1$
    }

    @Test
    public void oneAnsweredListingMakesTheEdtsProjectsKnownAgain()
    {
        backendB.setFailingListProjects(true);
        call("router_refresh", new JsonObject()); //$NON-NLS-1$
        assertTrue(call(ECHO, project(SHARED)).contains("\"isError\":true")); //$NON-NLS-1$

        // B answers again, and it turns out not to hold the project.
        backendB.setProjects("OtherProject"); //$NON-NLS-1$
        backendB.setFailingListProjects(false);
        call("router_refresh", new JsonObject()); //$NON-NLS-1$
        String answer = call(ECHO, project(SHARED));

        assertFalse(answer, answer.contains("\"isError\":true")); //$NON-NLS-1$
        assertEquals("routed to the one EDT that holds it", 1, backendA.toolCallSessions(ECHO).size()); //$NON-NLS-1$
    }

    @Test
    public void anEdtThatIsGoneDoesNotKeepTheRouteRefused()
    {
        backendB.setFailingListProjects(true);
        call("router_refresh", new JsonObject()); //$NON-NLS-1$
        assertTrue(call(ECHO, project(SHARED)).contains("\"isError\":true")); //$NON-NLS-1$

        stopQuietly(backendB);
        backendB = null;
        call("router_refresh", new JsonObject()); //$NON-NLS-1$
        String answer = call(ECHO, project(SHARED));

        assertFalse(answer, answer.contains("\"isError\":true")); //$NON-NLS-1$
        assertEquals(1, backendA.toolCallSessions(ECHO).size());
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
