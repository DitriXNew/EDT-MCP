/** Copyright (c) 2026 DitriX. Licensed under AGPL-3.0-or-later. */
package com.ditrix.edt.mcp.proxy;

import static com.ditrix.edt.mcp.proxy.McpTestClient.errorText;
import static com.ditrix.edt.mcp.proxy.McpTestClient.isToolError;
import static com.ditrix.edt.mcp.proxy.McpTestClient.projectArgs;
import static com.ditrix.edt.mcp.proxy.McpTestClient.structuredContent;
import static com.ditrix.edt.mcp.proxy.ProxyRoutingIT.*;
import static org.junit.Assert.*;

import java.util.List;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.Timeout;

import com.ditrix.edt.mcp.proxy.ProxyRoutingIT.ProxyFixture;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Exercises the public proxy endpoint with duplicate projects in distinct workspaces. */
public class WorkspaceRoutingIT
{
    @Rule
    public final Timeout timeout = Timeout.seconds(60);

    private static final String SECOND_FOLDER = "C:\\Work\\ERP-task-2";
    private static final String FIRST = WorkspaceId.of("C:\\Work\\ERP-task-1");
    private static final String SECOND = WorkspaceId.of(SECOND_FOLDER);
    private int[] ports;
    private FakeBackend first;
    private FakeBackend second;
    private FakeBackend third;
    private java.util.concurrent.ScheduledExecutorService scheduler;
    private ProxyFixture proxy;
    private McpTestClient client;

    @Before
    public void setUp() throws Exception
    {
        // Keep every scan to three ports, including the slot for the late workspace.
        List<FakeBackend> started = FakeBackend.startAdjacent(
            port -> new FakeBackend(port, List.of("ERP", "Unique")),
            port -> new FakeBackend(port, List.of("ERP")),
            port -> new FakeBackend(port, List.of("Third")));
        first = started.get(0);
        second = started.get(1);
        third = started.get(2);
        ports = new int[] {first.getPort(), second.getPort(), third.getPort()};
        first.setWorkspace(FIRST);
        second.setWorkspace(SECOND);
        proxy = new ProxyFixture(ports[0], ports[2], 1);
        proxy.start(third::stop);
        client = new McpTestClient(proxy.port());
        client.handshake();
    }

    @After
    public void tearDown()
    {
        if (scheduler != null)
        {
            scheduler.shutdownNow();
        }
        if (proxy != null)
        {
            proxy.stop();
        }
        stopQuietly(first);
        stopQuietly(second);
        stopQuietly(third);
    }

    @Test
    public void duplicateRequiresWorkspaceAndEachCopyIsAddressable() throws Exception
    {
        JsonObject ambiguous = client.callTool(FakeBackend.TOOL_ECHO_PORT, projectArgs("ERP"));
        assertTrue(isToolError(ambiguous));
        String message = errorText(ambiguous);
        assertTrue(message, message.contains(WorkspaceRouting.WORKSPACE));
        assertTrue(message, message.contains(FIRST));
        assertTrue(message, message.contains(SECOND));
        assertPort(ports[0], client.callTool(FakeBackend.TOOL_ECHO_PORT, scoped("ERP", FIRST)));
        assertPort(ports[1], client.callTool(FakeBackend.TOOL_ECHO_PORT, scoped("ERP", SECOND)));
        assertFalse(second.lastToolArguments().has(WorkspaceRouting.WORKSPACE));
        assertEquals("ERP", second.lastToolArguments().get("projectName").getAsString());
        assertPort(ports[0], client.callTool(FakeBackend.TOOL_ECHO_PORT, projectArgs("Unique")));
    }

    @Test
    public void aWorkspaceSelectedCallReachesTheEdtWithItsArgumentsMemberForMember() throws Exception
    {
        JsonObject args = scoped("ERP", SECOND); //$NON-NLS-1$
        JsonObject properties = new JsonObject();
        properties.add("comment", com.google.gson.JsonNull.INSTANCE); //$NON-NLS-1$
        args.add("properties", properties); //$NON-NLS-1$

        assertPort(ports[1], client.callTool(FakeBackend.TOOL_ECHO_PORT, args));

        JsonObject received = second.lastToolArguments();
        assertFalse(received.has(WorkspaceRouting.WORKSPACE));
        assertEquals("an explicit null is an argument too: " + received, properties, //$NON-NLS-1$
            received.getAsJsonObject("properties")); //$NON-NLS-1$
    }

    @Test
    public void exposesWorkspaceInStatusMachineListAndHumanList() throws Exception
    {
        JsonArray backends = structuredContent(client.callTool(ProjectRouter.TOOL_ROUTER_STATUS, new JsonObject()))
            .getAsJsonArray("backends");
        assertEquals(FIRST, backends.get(0).getAsJsonObject().get(WorkspaceRouting.WORKSPACE).getAsString());
        assertEquals(SECOND, backends.get(1).getAsJsonObject().get(WorkspaceRouting.WORKSPACE).getAsString());
        JsonObject args = new JsonObject();
        args.addProperty("format", "json");
        JsonObject list = structuredContent(client.callTool(ProjectRouter.TOOL_LIST_PROJECTS, args));
        assertFalse("a merged list cannot claim the first backend's workspace", list.has(WorkspaceRouting.WORKSPACE));
        JsonArray projects = list.getAsJsonArray("projects");
        assertEquals(3, projects.size());
        assertEquals(FIRST, projects.get(0).getAsJsonObject().get(WorkspaceRouting.WORKSPACE).getAsString());
        assertEquals(SECOND, projects.get(2).getAsJsonObject().get(WorkspaceRouting.WORKSPACE).getAsString());
        String human = client.callTool(ProjectRouter.TOOL_LIST_PROJECTS, new JsonObject()).toString();
        assertTrue(human, human.contains("Workspace"));
        assertTrue(human, human.contains("ERP-task-1~"));
        assertTrue(human, human.contains("ERP-task-2~"));
    }

    @Test
    public void anOlderPluginIsSelectedByTheIdOfItsFolderWhichNoAnswerNames() throws Exception
    {
        // The second EDT runs a plugin that reports its workspace folder rather than an id.
        second.setWorkspace(null);
        second.setLegacyWorkspacePath(SECOND_FOLDER);
        client.callTool(ProjectRouter.TOOL_ROUTER_REFRESH, new JsonObject());

        JsonObject status = client.callTool(ProjectRouter.TOOL_ROUTER_STATUS, new JsonObject());
        assertEquals(SECOND, structuredContent(status).getAsJsonArray("backends").get(1).getAsJsonObject()
            .get(WorkspaceRouting.WORKSPACE).getAsString());
        JsonObject ambiguous = client.callTool(FakeBackend.TOOL_ECHO_PORT, projectArgs("ERP"));
        assertTrue(errorText(ambiguous), errorText(ambiguous).contains(SECOND));
        assertPort(ports[1], client.callTool(FakeBackend.TOOL_ECHO_PORT, scoped("ERP", SECOND)));
        JsonObject json = new JsonObject();
        json.addProperty("format", "json"); //$NON-NLS-1$ //$NON-NLS-2$
        JsonObject list = client.callTool(ProjectRouter.TOOL_LIST_PROJECTS, json);
        assertEquals(SECOND, structuredContent(list).getAsJsonArray("projects").get(2).getAsJsonObject()
            .get(WorkspaceRouting.WORKSPACE).getAsString());
        for (JsonObject answer : List.of(status, ambiguous, list,
            client.callTool(ProjectRouter.TOOL_LIST_PROJECTS, new JsonObject())))
        {
            String text = answer.toString().replace("\\\\", "\\"); //$NON-NLS-1$ //$NON-NLS-2$
            assertFalse(text, text.contains(SECOND_FOLDER));
        }
    }

    @Test
    public void selectorIsDiscoverableAndInjectionIsIdempotent() throws Exception
    {
        JsonObject list = client.listTools();
        for (JsonElement item : list.getAsJsonObject("result").getAsJsonArray("tools"))
        {
            JsonObject tool = item.getAsJsonObject();
            JsonObject schema = tool.getAsJsonObject("inputSchema");
            if (tool.get("name").getAsString().startsWith("router_"))
            {
                assertFalse(schema.getAsJsonObject("properties").has(WorkspaceRouting.WORKSPACE));
            }
            else
            {
                assertEquals("string", schema.getAsJsonObject("properties")
                    .getAsJsonObject(WorkspaceRouting.WORKSPACE).get("type").getAsString());
            }
        }
        String injected = RouterTools.injectIntoToolsList(list.toString());
        assertEquals(Json.parseObject(list.toString()), Json.parseObject(injected));
    }

    @Test
    public void selectorMustNeverFallBackToAnotherWorkspace() throws Exception
    {
        JsonObject missing = client.callTool(FakeBackend.TOOL_ECHO_PORT, scoped("Unique", SECOND));
        assertTrue(isToolError(missing));
        assertTrue(errorText(missing), errorText(missing).contains(SECOND));
        JsonObject typo = client.callTool(FakeBackend.TOOL_ECHO_PORT, scoped("ERP", FIRST + "-typo"));
        assertTrue(isToolError(typo));
        assertTrue(errorText(typo), errorText(typo).contains(ProjectRouter.TOOL_ROUTER_REFRESH));
        for (JsonElement invalid : List.of(Json.parseObject("{\"x\":4}").get("x"),
            new JsonObject(), com.google.gson.JsonNull.INSTANCE, new com.google.gson.JsonPrimitive(" ")))
        {
            JsonObject args = projectArgs("Unique");
            args.add(WorkspaceRouting.WORKSPACE, invalid);
            JsonObject failure = client.callTool(FakeBackend.TOOL_ECHO_PORT, args);
            assertTrue(failure.toString(), isToolError(failure));
            assertTrue(errorText(failure), errorText(failure).contains(WorkspaceRouting.WORKSPACE));
        }
    }

    @Test
    public void workspaceCanScopeUnscopedCallsAndProjectLists() throws Exception
    {
        JsonObject args = new JsonObject();
        args.addProperty(WorkspaceRouting.WORKSPACE, SECOND);
        assertPort(ports[1], client.callTool(FakeBackend.TOOL_ECHO_PORT, args));
        args.addProperty("format", "json");
        JsonArray projects = structuredContent(client.callTool(ProjectRouter.TOOL_LIST_PROJECTS, args)).getAsJsonArray("projects");
        assertEquals(1, projects.size());
        assertEquals("ERP", projects.get(0).getAsJsonObject().get("name").getAsString());
        assertEquals(SECOND, projects.get(0).getAsJsonObject().get(WorkspaceRouting.WORKSPACE).getAsString());
    }

    @Test
    public void restartInDifferentWorkspaceOnSamePortDoesNotReceiveSelectedCall() throws Exception
    {
        assertPort(ports[1], client.callTool(FakeBackend.TOOL_ECHO_PORT, scoped("ERP", SECOND)));
        second.stop();
        second = new FakeBackend(ports[1], List.of("ERP"));
        second.setWorkspace("Other~0003");
        second.invalidateSessions();
        second.start();
        int scans = proxy.registry().scanCount();
        JsonObject failure = client.callTool(FakeBackend.TOOL_ECHO_PORT, scoped("ERP", SECOND));
        assertTrue(failure.toString(), isToolError(failure));
        assertTrue(errorText(failure), errorText(failure).contains("no longer confirms workspace"));
        McpTestClient.assertNotSent(errorText(failure), false);
        assertEquals("an EDT that names another workspace is rescanned", scans + 1, proxy.registry().scanCount()); //$NON-NLS-1$
        assertFalse("only discovery may reach the replacement", second.lastToolArguments().has("projectName"));
    }

    @Test
    public void anOlderPluginThatSpellsItsFolderAnotherWayIsRefusedUnderItsOldId() throws Exception
    {
        // The same folder spelled another way is another id: the call is refused, never sent, and told to re-read.
        second.setWorkspace(null);
        second.setLegacyWorkspacePath(SECOND_FOLDER);
        client.callTool(ProjectRouter.TOOL_ROUTER_REFRESH, new JsonObject());
        assertPort(ports[1], client.callTool(FakeBackend.TOOL_ECHO_PORT, scoped("ERP", SECOND)));
        second.setLegacyWorkspacePath(SECOND_FOLDER.toLowerCase(java.util.Locale.ROOT));
        second.invalidateSessions();
        JsonObject failure = client.callTool(FakeBackend.TOOL_ECHO_PORT, scoped("ERP", SECOND));
        assertTrue(failure.toString(), isToolError(failure));
        String text = errorText(failure);
        assertTrue(text, text.contains("no longer confirms workspace '" + SECOND + "'")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(text, text.contains(WorkspaceId.of(SECOND_FOLDER.toLowerCase(java.util.Locale.ROOT))));
        assertTrue("the caller is told to re-read the id: " + text, text.contains(ProjectRouter.TOOL_LIST_PROJECTS)); //$NON-NLS-1$
        assertFalse(text, text.contains(SECOND_FOLDER.toLowerCase(java.util.Locale.ROOT)));
        McpTestClient.assertNotSent(text, false);
    }

    @Test
    public void selectedWorkspaceRecoversOnNewPortWithSameClientSession() throws Exception
    {
        assertPort(ports[1], client.callTool(FakeBackend.TOOL_ECHO_PORT, scoped("ERP", SECOND)));
        second.stop();
        client.callTool(ProjectRouter.TOOL_ROUTER_REFRESH, new JsonObject());
        assertTrue(isToolError(client.callTool(FakeBackend.TOOL_ECHO_PORT, scoped("ERP", SECOND))));
        first.stop();
        first = new FakeBackend(ports[0], List.of("ERP"));
        first.setWorkspace(SECOND);
        first.invalidateSessions();
        first.start();
        assertPort(ports[0], client.callTool(FakeBackend.TOOL_ECHO_PORT, scoped("ERP", SECOND)));
    }

    @Test
    public void workspaceChangeBetweenVerificationAndCallCannotReplayIntoAnotherCopy() throws Exception
    {
        second.afterNextListProjects(() -> {
            second.setWorkspace("Replacement~0004");
            second.invalidateSessions();
        });
        JsonObject failure = client.callTool(FakeBackend.TOOL_ECHO_PORT, scoped("ERP", SECOND));
        assertTrue(failure.toString(), isToolError(failure));
        assertTrue(errorText(failure), errorText(failure).contains(ProjectRouter.TOOL_ROUTER_REFRESH));
        assertFalse(second.lastToolArguments().has("projectName"));
        // Four handshakes, each one required: the proxy's shared session (discovery), this client's own
        // backend session, that session again once the backend dropped it, and the shared session again
        // when the workspace mismatch makes the registry rescan.
        assertEquals("the stale session must have required a new handshake", 4, second.getInitializeCount());
    }

    @Test
    public void aWorkspaceCheckTheProxyGaveUpOnIsCancelledAtTheEdtThatQueuedIt() throws Exception
    {
        // Every slot of the EDT's list_projects lane is taken: the check waits in its queue for longer than the proxy
        // waits for it.
        second.queueListings();
        Backend handle = proxy.registry().live().stream().filter(backend -> backend.getPort() == ports[1])
            .findFirst().orElseThrow();
        handle.workspaceCheckSeconds = 1;
        int before = second.toolCalls(ProjectRouter.TOOL_LIST_PROJECTS).size();

        JsonObject failure = client.callTool(FakeBackend.TOOL_ECHO_PORT, scoped("ERP", SECOND));

        assertTrue(failure.toString(), isToolError(failure));
        McpTestClient.assertNotSent(errorText(failure), true);
        FakeBackend.ToolCall check = second.toolCalls(ProjectRouter.TOOL_LIST_PROJECTS).get(before);
        Poller.waitUntil("the EDT is told the proxy no longer waits for the check, under its session", //$NON-NLS-1$
            () -> second.cancellations().stream().anyMatch(cancellation -> check.session().equals(cancellation.session())
                && cancellation.names(WireIds.key(com.google.gson.JsonParser.parseString(check.id())))));
        Poller.waitUntil("and the check left the EDT's queue at once", () -> second.queuedListings() == 0); //$NON-NLS-1$
        assertTrue("the call was not sent", second.toolCallIds(FakeBackend.TOOL_ECHO_PORT).isEmpty()); //$NON-NLS-1$
    }

    @Test
    public void aBusyEdtThatDoesNotConfirmItsWorkspaceIsNotReportedAsAnotherWorkspace() throws Exception
    {
        // The workspace check is a list_projects of its own; a busy EDT answers it with "not started".
        second.listProjectsAnswers(FakeBackend.ListProjects.BUSY);
        int scans = proxy.registry().scanCount();

        JsonObject failure = client.callTool(FakeBackend.TOOL_ECHO_PORT, scoped("ERP", SECOND));

        assertTrue(failure.toString(), isToolError(failure));
        String text = errorText(failure);
        assertTrue(text, text.contains(Backend.label(ports[1]) + Backend.WORKSPACE_UNCONFIRMED));
        assertFalse("it answered, so waiting is not promised to help: " + text, text.contains("shortly")); //$NON-NLS-1$ //$NON-NLS-2$
        McpTestClient.assertNotSent(text, true);
        assertTrue("the EDT's own words are passed on: " + text, text.contains(FakeBackend.BUSY_WHY)); //$NON-NLS-1$
        assertTrue("as why the call was not sent - before what became of it: " + text, //$NON-NLS-1$
            text.indexOf(FakeBackend.BUSY_WHY) < text.indexOf(McpWire.NOT_SENT));
        // The EDT spoke of its listing, not of this call: one outcome, and no second advice.
        assertEquals("one outcome: " + text, text.indexOf(McpWire.NOTHING_RAN), text.lastIndexOf(McpWire.NOTHING_RAN)); //$NON-NLS-1$
        assertFalse("no second advice: " + text, text.contains(McpWire.RETRY_SAME_CALL)); //$NON-NLS-1$
        assertFalse(text, text.contains("no longer confirms")); //$NON-NLS-1$
        assertTrue("the call was not sent", second.toolCallIds(FakeBackend.TOOL_ECHO_PORT).isEmpty()); //$NON-NLS-1$
        assertEquals("a busy EDT is no reason to rescan", scans, proxy.registry().scanCount()); //$NON-NLS-1$

        // Once it answers again, the same selection reaches it.
        second.listProjectsAnswers(FakeBackend.ListProjects.LISTS);
        assertPort(ports[1], client.callTool(FakeBackend.TOOL_ECHO_PORT, scoped("ERP", SECOND)));
    }

    @Test
    public void aProjectListingNamesTheEdtThatDidNotAnswerIt() throws Exception
    {
        second.listProjectsAnswers(FakeBackend.ListProjects.BUSY);
        JsonObject args = new JsonObject();
        args.addProperty("format", "json"); //$NON-NLS-1$ //$NON-NLS-2$

        JsonObject partial = client.callTool(ProjectRouter.TOOL_LIST_PROJECTS, args);

        assertFalse(partial.toString(), isToolError(partial));
        JsonObject listed = structuredContent(partial);
        assertEquals(2, listed.getAsJsonArray("projects").size()); //$NON-NLS-1$
        assertTrue("the listing says it is partial: " + listed, listed.has("warnings")); //$NON-NLS-1$ //$NON-NLS-2$
        String warnings = listed.getAsJsonArray("warnings").toString(); //$NON-NLS-1$
        assertTrue(warnings, warnings.contains(Backend.label(ports[1]) + " " + McpWire.REFUSED_PROJECT_LISTING)); //$NON-NLS-1$
        assertTrue("the EDT's own words are passed on: " + warnings, warnings.contains(FakeBackend.BUSY_WHY)); //$NON-NLS-1$

        // No EDT answered: that is said, with each EDT's reason - not that no EDT runs.
        first.listProjectsAnswers(FakeBackend.ListProjects.BUSY);
        JsonObject none = client.callTool(ProjectRouter.TOOL_LIST_PROJECTS, args);

        assertTrue(none.toString(), isToolError(none));
        String text = errorText(none);
        assertTrue(text, text.contains(Backend.label(ports[0]) + " " + McpWire.REFUSED_PROJECT_LISTING)); //$NON-NLS-1$
        assertTrue(text, text.contains(Backend.label(ports[1]) + " " + McpWire.REFUSED_PROJECT_LISTING)); //$NON-NLS-1$
        assertFalse(text, text.contains(FanOut.MSG_NO_BACKENDS));
    }

    @Test
    public void duplicateWorkspaceIdentitiesAndLegacyBackendsFailClosed() throws Exception
    {
        second.setWorkspace(FIRST);
        client.callTool(ProjectRouter.TOOL_ROUTER_REFRESH, new JsonObject());
        assertTrue(isToolError(client.callTool(FakeBackend.TOOL_ECHO_PORT, scoped("ERP", FIRST))));
        second.setWorkspace(null);
        client.callTool(ProjectRouter.TOOL_ROUTER_REFRESH, new JsonObject());
        JsonObject ambiguous = client.callTool(FakeBackend.TOOL_ECHO_PORT, projectArgs("ERP"));
        assertTrue(isToolError(ambiguous));
        assertTrue(errorText(ambiguous), errorText(ambiguous).contains("update"));
        assertTrue(isToolError(client.callTool(FakeBackend.TOOL_ECHO_PORT, scoped("ERP", SECOND))));
        assertPort(ports[0], client.callTool(FakeBackend.TOOL_ECHO_PORT, scoped("ERP", FIRST)));
    }

    @Test
    public void periodicRefreshDiscoversThirdWorkspaceWithoutClientReconnect() throws Exception
    {
        scheduler = java.util.concurrent.Executors.newSingleThreadScheduledExecutor();
        proxy.startPeriodicRefresh(scheduler);
        third.setWorkspace("third~0005");
        third.start();
        awaitBackendCount(3);
        assertPort(ports[2], client.callTool(FakeBackend.TOOL_ECHO_PORT, scoped("Third", "third~0005")));
        third.stop();
        awaitBackendCount(2);
        third.start();
        third.invalidateSessions();
        awaitBackendCount(3);
        assertPort(ports[2], client.callTool(FakeBackend.TOOL_ECHO_PORT, scoped("Third", "third~0005")));
    }

    private void awaitBackendCount(int count) throws Exception
    {
        // Longer than Poller's default: a periodic scan comes every second and may meet a port that is just closing.
        Poller.waitUntil("periodic discovery reports " + count + " backends", 15_000, () -> {
            try
            {
                return structuredContent(client.callTool(ProjectRouter.TOOL_ROUTER_STATUS, new JsonObject()))
                    .getAsJsonArray("backends").size() == count;
            }
            catch (java.io.IOException e)
            {
                throw new java.io.UncheckedIOException(e);
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
                return false;
            }
        });
    }

    private static JsonObject scoped(String project, String workspace)
    {
        JsonObject args = projectArgs(project);
        args.addProperty(WorkspaceRouting.WORKSPACE, workspace);
        return args;
    }

}
