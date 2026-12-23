/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.BooleanSupplier;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.debug.core.ILaunch;
import org.junit.After;
import org.junit.Test;
import org.mockito.Mockito;

import com.ditrix.edt.mcp.server.protocol.jsonrpc.ToolAnnotationClassifier;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool.ResponseType;
import com.ditrix.edt.mcp.server.tools.base.OperationJob;
import com.ditrix.edt.mcp.server.utils.BackgroundJobAdmission;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.CancellationOutcome;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.ConsentPreview;
import com.ditrix.edt.mcp.server.utils.DestructiveConsentGate;
import com.ditrix.edt.mcp.server.utils.DestructiveConsentGate.ConsentDecision;
import com.ditrix.edt.mcp.server.utils.InfobaseSessionSupport.ReadResult;
import com.ditrix.edt.mcp.server.utils.InfobaseSessionSupport.SessionInfo;
import com.ditrix.edt.mcp.server.utils.LaunchLifecycleUtils;
import com.ditrix.edt.mcp.server.utils.StandaloneServerPortConflictPolicy;
import com.ditrix.edt.mcp.server.utils.StandaloneServerStateRecovery;
import com.ditrix.edt.mcp.server.utils.StandaloneServerStateRecoveryTest.ServerBackedApplication;
import com.ditrix.edt.mcp.server.utils.StandaloneServerSupport;
import com.e1c.g5.dt.applications.ApplicationException;
import com.e1c.g5.dt.applications.ExecutionContext;
import com.e1c.g5.dt.applications.IApplication;
import com.e1c.g5.dt.applications.IApplicationManager;
import com.e1c.g5.dt.applications.IApplicationType;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Contract and behaviour tests for {@link StandaloneServerTool}: the surface, the validation that
 * runs before any platform access, the type refusal, the preview that stops nothing, the
 * process-exit verification after a stop, and the hold a stop leaves for later starts.
 */
public class StandaloneServerToolTest
{
    private static final String APPLICATION_ID = "ServerApplication.Test"; //$NON-NLS-1$

    private final StandaloneServerTool tool = new StandaloneServerTool();
    private final List<IProject> heldProjects = new ArrayList<>();
    /** A test wait that outlasts EDT's own bound on a stop or start, so the call sees its answer. */
    private static final int PAST_THE_EDT_BOUND = 120;

    private final long originalExitTimeout = StandaloneServerTool.processExitTimeoutMs;

    @After
    public void tearDown()
    {
        StandaloneServerTool.processExitTimeoutMs = originalExitTimeout;
        for (IProject project : heldProjects)
        {
            StandaloneServerStateRecovery.releaseHold(project, APPLICATION_ID);
        }
    }

    // ==================== surface ====================

    @Test
    public void testSurfaceDeclaresADestructiveConsentGatedJsonTool()
    {
        assertEquals("standalone_server", StandaloneServerTool.NAME); //$NON-NLS-1$
        assertEquals(StandaloneServerTool.NAME, tool.getName());
        assertEquals(ResponseType.JSON, tool.getResponseType());
        assertTrue(tool.returnsInfobaseData());
        String description = tool.getDescription();
        assertTrue(description, description.contains("get_tool_guide('standalone_server')")); //$NON-NLS-1$
        assertTrue("the preview-then-confirm protocol must stay in the description", //$NON-NLS-1$
            description.contains("WITHOUT confirm") && description.contains("confirm=true")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(description, description.contains("DESTRUCTIVE")); //$NON-NLS-1$
        assertTrue(ToolAnnotationClassifier.classify(StandaloneServerTool.NAME).getDestructiveHint());
        assertTrue(DestructiveConsentGate.GATED_TOOLS.contains(StandaloneServerTool.NAME));
    }

    @Test
    public void testInputSchemaHasExactlyTheDeclaredParameters()
    {
        JsonObject schema = JsonParser.parseString(tool.getInputSchema()).getAsJsonObject();
        Set<String> keys = new TreeSet<>(schema.getAsJsonObject("properties").keySet()); //$NON-NLS-1$
        assertEquals(new TreeSet<>(Set.of("projectName", "applicationId", "action", "confirm", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "standaloneServerPortConflict", "waitSeconds")), keys); //$NON-NLS-1$ //$NON-NLS-2$
        JsonArray required = schema.getAsJsonArray("required"); //$NON-NLS-1$
        assertEquals(1, required.size());
        assertEquals("projectName", required.get(0).getAsString()); //$NON-NLS-1$
        JsonArray actions = schema.getAsJsonObject("properties").getAsJsonObject("action") //$NON-NLS-1$ //$NON-NLS-2$
            .getAsJsonArray("enum"); //$NON-NLS-1$
        List<String> values = new ArrayList<>();
        actions.forEach(value -> values.add(value.getAsString()));
        assertEquals(List.of("status", "stop", "start", "restart"), values); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    }

    @Test
    public void testOutputSchemaDeclaresTheReportedFields()
    {
        JsonObject properties = JsonParser.parseString(tool.getOutputSchema()).getAsJsonObject()
            .getAsJsonObject("properties"); //$NON-NLS-1$
        for (String key : List.of("success", "action", "state", "liveLaunch", "processAlive", "pid", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
            "heldStopped", "fileInfobase", "infobaseUrl", "sessions", "clientLaunches", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            "debugTargets", "confirmationRequired", "alreadyStopped", "alreadyRunning", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "portsReassigned", "mutationCommitted", "mutationOutcomeUnknown", "jobId", "status")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        {
            assertTrue(key, properties.has(key));
        }
        assertFalse("an unprovable lock claim must not be advertised", properties.has("infobaseLocked")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse("the infobase directory is a host folder", properties.has("databaseDirectory")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    // ==================== no host folder in answers ====================

    @Test
    public void testAnswersSayFileInfobaseWithoutItsDirectory()
    {
        StandaloneServerTool.processExitTimeoutMs = 300L;
        Fixture status = new Fixture("StandaloneServerNoDirStatusProject", 2, true); //$NON-NLS-1$
        String read = StandaloneServerTool.run(request("status", false), status.manager, //$NON-NLS-1$
            status.project, status.application, status.env);
        Fixture stop = new Fixture("StandaloneServerNoDirStopProject", 2, true); //$NON-NLS-1$
        String stopped = StandaloneServerTool.run(request("stop", true), stop.manager, //$NON-NLS-1$
            stop.project, stop.application, stop.env);
        Fixture lingering = new Fixture("StandaloneServerNoDirLingeringProject", 2, true); //$NON-NLS-1$
        lingering.env.alive = true;
        String failed = StandaloneServerTool.run(request("stop", true), lingering.manager, //$NON-NLS-1$
            lingering.project, lingering.application, lingering.env);

        for (String answer : List.of(read, stopped, failed))
        {
            JsonObject json = JsonParser.parseString(answer).getAsJsonObject();
            assertFalse(answer, answer.contains("bases")); //$NON-NLS-1$
            assertFalse(answer, json.has("databaseDirectory")); //$NON-NLS-1$
            assertTrue(answer, json.get("fileInfobase").getAsBoolean()); //$NON-NLS-1$
        }
        assertTrue(stopped, JsonParser.parseString(stopped).getAsJsonObject().get("message").getAsString() //$NON-NLS-1$
            .contains("EDT's hold on the file infobase is released")); //$NON-NLS-1$
        assertTrue(failed, JsonParser.parseString(failed).getAsJsonObject().get("error").getAsString() //$NON-NLS-1$
            .contains("the file infobase may still be locked")); //$NON-NLS-1$
    }

    @Test
    public void testADbmsOrUnreadableDatabaseIsNotCalledAFileInfobase()
    {
        Fixture dbms = new Fixture("StandaloneServerDbmsProject", 2, true); //$NON-NLS-1$
        dbms.env.fileInfobase = Boolean.FALSE;
        String stopped = StandaloneServerTool.run(request("stop", true), dbms.manager, //$NON-NLS-1$
            dbms.project, dbms.application, dbms.env);
        JsonObject json = JsonParser.parseString(stopped).getAsJsonObject();
        assertFalse(stopped, json.get("fileInfobase").getAsBoolean()); //$NON-NLS-1$
        assertFalse(stopped, json.get("message").getAsString().contains("file infobase")); //$NON-NLS-1$ //$NON-NLS-2$

        Fixture unread = new Fixture("StandaloneServerUnreadDatabaseProject", 2, true); //$NON-NLS-1$
        unread.env.fileInfobase = null;
        String status = StandaloneServerTool.run(request("status", false), unread.manager, //$NON-NLS-1$
            unread.project, unread.application, unread.env);
        assertFalse("an unreadable kind is not reported", //$NON-NLS-1$
            JsonParser.parseString(status).getAsJsonObject().has("fileInfobase")); //$NON-NLS-1$
    }

    // ==================== validation (before any platform access) ====================

    @Test
    public void testStopAndRestartWithoutConfirmAreThePreviewNotAnError()
    {
        assertNull(StandaloneServerTool.validate("stop", false, null)); //$NON-NLS-1$
        assertNull(StandaloneServerTool.validate("restart", false, null)); //$NON-NLS-1$
        assertNull(StandaloneServerTool.validate("stop", true, null)); //$NON-NLS-1$
        assertNull(StandaloneServerTool.validate("status", false, null)); //$NON-NLS-1$
        assertNull(StandaloneServerTool.validate("start", false, "reassign")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testValidationRefusesWhatCannotApply()
    {
        assertEquals("confirm applies only to action='stop' and action='restart'.", //$NON-NLS-1$
            StandaloneServerTool.validate("status", true, null)); //$NON-NLS-1$
        assertEquals("confirm applies only to action='stop' and action='restart'.", //$NON-NLS-1$
            StandaloneServerTool.validate("start", true, null)); //$NON-NLS-1$
        assertEquals("Unknown action: 'kill'. Allowed values: status, stop, start, restart.", //$NON-NLS-1$
            StandaloneServerTool.validate("kill", false, null)); //$NON-NLS-1$
        String badPolicy = StandaloneServerTool.validate("start", false, "ignore"); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(badPolicy, badPolicy.contains("'ignore'") && badPolicy.contains("cancel, reassign")); //$NON-NLS-1$ //$NON-NLS-2$
        String policyOnStop = StandaloneServerTool.validate("stop", false, "cancel"); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(policyOnStop, policyOnStop.contains("only to action='start'")); //$NON-NLS-1$
    }

    @Test
    public void testExecuteRefusesBeforeTouchingThePlatform()
    {
        assertError(tool.execute(Map.of()), "projectName"); //$NON-NLS-1$
        Map<String, String> params = new HashMap<>(Map.of("projectName", "P", "action", "kill")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertError(tool.execute(params), "Allowed values: status, stop, start, restart"); //$NON-NLS-1$
        params = new HashMap<>(Map.of("projectName", "P", "action", "start", "confirm", "true")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
        assertError(tool.execute(params), "confirm applies only"); //$NON-NLS-1$
        params = new HashMap<>(Map.of("projectName", "P", "action", "start", "waitSeconds", "46")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
        assertError(tool.execute(params), "waitSeconds must be an integer from 0 to 45"); //$NON-NLS-1$
    }

    @Test
    public void testANonServerApplicationIsRefusedWithItsType()
    {
        IApplication application = Mockito.mock(IApplication.class);
        IApplicationType type = Mockito.mock(IApplicationType.class);
        Mockito.when(type.getId()).thenReturn("com.e1c.g5.dt.applications.type.file-infobase"); //$NON-NLS-1$
        Mockito.when(application.getType()).thenReturn(type);
        Mockito.when(application.getId()).thenReturn("InfobaseApplication.Test"); //$NON-NLS-1$
        String refusal = StandaloneServerTool.typeRefusal("P", application); //$NON-NLS-1$
        assertNotNull(refusal);
        assertTrue(refusal, refusal.contains("InfobaseApplication.Test")); //$NON-NLS-1$
        assertTrue(refusal, refusal.contains("file-infobase")); //$NON-NLS-1$
        assertTrue(refusal, refusal.contains(StandaloneServerSupport.WST_SERVER_APP_TYPE));
        assertTrue(refusal, refusal.contains("get_applications")); //$NON-NLS-1$
    }

    // ==================== stop ====================

    @Test
    public void testThePreviewStopsNothingAndNamesWhatWouldEnd()
    {
        Fixture fixture = new Fixture("StandaloneServerPreviewProject", 2, true); //$NON-NLS-1$
        String result = StandaloneServerTool.run(request("stop", false), fixture.manager, //$NON-NLS-1$
            fixture.project, fixture.application, fixture.env);

        JsonObject json = JsonParser.parseString(result).getAsJsonObject();
        assertTrue(result, json.get("success").getAsBoolean()); //$NON-NLS-1$
        assertEquals("preview", json.get("action").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(json.get("confirmationRequired").getAsBoolean()); //$NON-NLS-1$
        assertEquals(2, json.getAsJsonObject("sessions").get("count").getAsInt()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(1, json.getAsJsonObject("sessions").get("designerCount").getAsInt()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(1, json.get("clientLaunches").getAsInt()); //$NON-NLS-1$
        assertEquals(1, json.get("debugTargets").getAsInt()); //$NON-NLS-1$
        assertFalse("a preview holds nothing", json.get("heldStopped").getAsBoolean()); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse("session rows in the preview carry no user names", result.contains("alice")); //$NON-NLS-1$ //$NON-NLS-2$
        Mockito.verify(fixture.manager, Mockito.never()).cleanup(Mockito.any(), Mockito.any(),
            Mockito.any());
        assertEquals("a preview asks nobody for consent", 0, fixture.env.consents.get()); //$NON-NLS-1$
        assertEquals(2, fixture.server.getServerState());
    }

    @Test
    public void testAStopWhoseProcessOutlivesItIsReportedAsAFailureWithThePid() throws Exception
    {
        StandaloneServerTool.processExitTimeoutMs = 300L;
        Fixture fixture = new Fixture("StandaloneServerLingeringProject", 2, true); //$NON-NLS-1$
        fixture.env.alive = true;
        String result = StandaloneServerTool.run(request("stop", true), fixture.manager, //$NON-NLS-1$
            fixture.project, fixture.application, fixture.env);

        JsonObject json = JsonParser.parseString(result).getAsJsonObject();
        assertFalse(result, json.get("success").getAsBoolean()); //$NON-NLS-1$
        assertTrue(json.get("processAlive").getAsBoolean()); //$NON-NLS-1$
        assertEquals(4242L, json.get("pid").getAsLong()); //$NON-NLS-1$
        assertTrue(result, json.get("error").getAsString().contains("pid 4242")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(result, json.get("error").getAsString().contains("Do not kill it with OS tools")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(json.get("mutationCommitted").getAsBoolean()); //$NON-NLS-1$
        assertTrue("a lingering process keeps the server held", json.get("heldStopped").getAsBoolean()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(1, fixture.cleanups.get());
    }

    @Test
    public void testAConfirmedStopVerifiesTheExitAndHoldsTheServerUntilStart()
    {
        Fixture fixture = new Fixture("StandaloneServerStopStartProject", 2, true); //$NON-NLS-1$
        String stopped = StandaloneServerTool.run(request("stop", true), fixture.manager, //$NON-NLS-1$
            fixture.project, fixture.application, fixture.env);

        JsonObject json = JsonParser.parseString(stopped).getAsJsonObject();
        assertTrue(stopped, json.get("success").getAsBoolean()); //$NON-NLS-1$
        assertEquals("stop", json.get("action").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(json.get("processAlive").getAsBoolean()); //$NON-NLS-1$
        assertTrue(json.get("mutationCommitted").getAsBoolean()); //$NON-NLS-1$
        assertTrue(json.get("heldStopped").getAsBoolean()); //$NON-NLS-1$
        assertEquals("STOPPED", json.get("state").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(1, fixture.env.consents.get());
        try
        {
            StandaloneServerStateRecovery.ensureStartable(fixture.project, fixture.application,
                APPLICATION_ID, fixture.manager);
            throw new AssertionError("a held server must refuse update_database/launch starts"); //$NON-NLS-1$
        }
        catch (ApplicationException refused)
        {
            assertTrue(refused.getMessage(), refused.getMessage().contains("standalone_server(action='start'")); //$NON-NLS-1$
        }

        String started = StandaloneServerTool.run(request("start", false), fixture.manager, //$NON-NLS-1$
            fixture.project, fixture.application, fixture.env);
        JsonObject start = JsonParser.parseString(started).getAsJsonObject();
        assertTrue(started, start.get("success").getAsBoolean()); //$NON-NLS-1$
        assertTrue(start.get("mutationCommitted").getAsBoolean()); //$NON-NLS-1$
        assertFalse(start.get("heldStopped").getAsBoolean()); //$NON-NLS-1$
        assertEquals("STARTED", start.get("state").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        StandaloneServerStateRecovery.ensureStartable(fixture.project, fixture.application,
            APPLICATION_ID, fixture.manager);
    }

    @Test
    public void testAnAlreadyStoppedServerIsHeldWithoutConsentOrCleanup()
    {
        Fixture fixture = new Fixture("StandaloneServerAlreadyStoppedProject", 4, false); //$NON-NLS-1$
        String result = StandaloneServerTool.run(request("stop", true), fixture.manager, //$NON-NLS-1$
            fixture.project, fixture.application, fixture.env);

        JsonObject json = JsonParser.parseString(result).getAsJsonObject();
        assertTrue(result, json.get("success").getAsBoolean()); //$NON-NLS-1$
        assertTrue(json.get("alreadyStopped").getAsBoolean()); //$NON-NLS-1$
        assertTrue(json.get("heldStopped").getAsBoolean()); //$NON-NLS-1$
        assertEquals(0, fixture.cleanups.get());
        assertEquals(0, fixture.env.consents.get());
    }

    @Test
    public void testADeniedConsentStopsNothing()
    {
        Fixture fixture = new Fixture("StandaloneServerDeniedProject", 2, true); //$NON-NLS-1$
        fixture.env.decision = ConsentDecision.REJECT;
        String result = StandaloneServerTool.run(request("stop", true), fixture.manager, //$NON-NLS-1$
            fixture.project, fixture.application, fixture.env);
        assertTrue(result, ToolResult.isErrorPayload(result));
        assertEquals(0, fixture.cleanups.get());
        assertNull(StandaloneServerStateRecovery.heldSince(fixture.project, APPLICATION_ID));
    }

    @Test
    public void testStatusReleasesAHoldOnAServerStartedOutsideTheTool()
    {
        Fixture fixture = new Fixture("StandaloneServerStatusReleaseProject", 2, true); //$NON-NLS-1$
        StandaloneServerStateRecovery.holdStopped(fixture.project, APPLICATION_ID);
        String result = StandaloneServerTool.run(request("status", false), fixture.manager, //$NON-NLS-1$
            fixture.project, fixture.application, fixture.env);

        JsonObject json = JsonParser.parseString(result).getAsJsonObject();
        assertTrue(result, json.get("success").getAsBoolean()); //$NON-NLS-1$
        assertEquals("STARTED", json.get("state").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(json.get("liveLaunch").getAsBoolean()); //$NON-NLS-1$
        assertEquals(4242L, json.get("pid").getAsLong()); //$NON-NLS-1$
        assertFalse(json.get("heldStopped").getAsBoolean()); //$NON-NLS-1$
        assertTrue(result, json.get("message").getAsString().contains("hold released")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(0, fixture.cleanups.get());
    }

    @Test
    public void testStatusDuringAnInFlightStopKeepsTheHold() throws Exception
    {
        Fixture fixture = new Fixture("StandaloneServerInFlightStatusProject", 2, true); //$NON-NLS-1$
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Mockito.doAnswer(invocation -> {
            fixture.cleanups.incrementAndGet();
            entered.countDown();
            release.await(30, TimeUnit.SECONDS);
            fixture.server.state = 4;
            fixture.server.launch = null;
            return null;
        }).when(fixture.manager).cleanup(Mockito.same(fixture.application),
            Mockito.any(ExecutionContext.class), Mockito.any(IProgressMonitor.class));
        AtomicReference<String> stopped = new AtomicReference<>();
        Thread stopper = new Thread(() -> stopped.set(StandaloneServerTool.run(request("stop", true), //$NON-NLS-1$
            fixture.manager, fixture.project, fixture.application, fixture.env)),
            "test: explicit stop in flight"); //$NON-NLS-1$
        stopper.setDaemon(true);
        stopper.start();
        try
        {
            assertTrue(entered.await(10, TimeUnit.SECONDS));
            // The server still reads STARTED under a live launch while EDT's cleanup runs - the
            // very state a start from EDT's Servers view leaves. The hold must not be released.
            String status = StandaloneServerTool.run(request("status", false), fixture.manager, //$NON-NLS-1$
                fixture.project, fixture.application, fixture.env);
            JsonObject json = JsonParser.parseString(status).getAsJsonObject();
            assertTrue(status, json.get("heldStopped").getAsBoolean()); //$NON-NLS-1$
            assertFalse(status, status.contains("hold released")); //$NON-NLS-1$
        }
        finally
        {
            release.countDown();
            stopper.join(30_000L);
        }
        assertTrue(stopped.get(), JsonParser.parseString(stopped.get()).getAsJsonObject()
            .get("success").getAsBoolean()); //$NON-NLS-1$
        assertNotNull("the concluded stop must leave the server held", //$NON-NLS-1$
            StandaloneServerStateRecovery.heldSince(fixture.project, APPLICATION_ID));
    }

    @Test
    public void testStatusOmitsProcessAliveWhenNoProcessIdWasRead()
    {
        Fixture fixture = new Fixture("StandaloneServerStaleStatusProject", 2, false); //$NON-NLS-1$
        String result = StandaloneServerTool.run(request("status", false), fixture.manager, //$NON-NLS-1$
            fixture.project, fixture.application, fixture.env);
        JsonObject json = JsonParser.parseString(result).getAsJsonObject();
        assertTrue(result, json.get("success").getAsBoolean()); //$NON-NLS-1$
        assertEquals("STARTED", json.get("state").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse("a stale server may still run an ibsrv nobody can name", //$NON-NLS-1$
            json.has("processAlive")); //$NON-NLS-1$
        assertFalse(json.has("pid")); //$NON-NLS-1$
    }

    @Test
    public void testAStopEdtRanAndFailedDoesNotClaimNothingWasDispatched()
    {
        Fixture fixture = new Fixture("StandaloneServerDispatchedFailureProject", 2, true); //$NON-NLS-1$
        Mockito.doAnswer(invocation -> {
            fixture.cleanups.incrementAndGet();
            throw new ApplicationException("EDT refused to stop it"); //$NON-NLS-1$
        }).when(fixture.manager).cleanup(Mockito.same(fixture.application),
            Mockito.any(ExecutionContext.class), Mockito.any(IProgressMonitor.class));
        String result = StandaloneServerTool.run(request("stop", true), fixture.manager, //$NON-NLS-1$
            fixture.project, fixture.application, fixture.env);
        JsonObject json = JsonParser.parseString(result).getAsJsonObject();
        assertFalse(result, json.get("success").getAsBoolean()); //$NON-NLS-1$
        assertFalse(result, result.contains("Nothing was dispatched")); //$NON-NLS-1$
        assertTrue(result, result.contains("ran and failed")); //$NON-NLS-1$
        assertTrue(json.get("mutationOutcomeUnknown").getAsBoolean()); //$NON-NLS-1$
        assertFalse("still running, so nothing may stay held", json.get("heldStopped").getAsBoolean()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(1, fixture.cleanups.get());
    }

    @Test
    public void testAStopRefusedBeforeDispatchSaysSo()
    {
        Fixture fixture = new Fixture("StandaloneServerRefusedStopProject", 2, true); //$NON-NLS-1$
        StandaloneServerStateRecovery.StartClaim claim = StandaloneServerStateRecovery
            .claimStartWithinBound(fixture.project, APPLICATION_ID, (IProgressMonitor)null);
        assertNotNull(claim);
        try
        {
            String result = StandaloneServerTool.run(request("stop", true), fixture.manager, //$NON-NLS-1$
                fixture.project, fixture.application, fixture.env);
            assertTrue(result, ToolResult.isErrorPayload(result));
            assertTrue(result, result.contains("Nothing was dispatched to EDT")); //$NON-NLS-1$
            assertEquals(0, fixture.cleanups.get());
        }
        finally
        {
            claim.close();
        }
    }

    @Test
    public void testAServerFoundStoppedUnderTheGuardHasTheAlreadyStoppedShape()
    {
        Fixture fixture = new Fixture("StandaloneServerStoppedMeanwhileProject", 2, true); //$NON-NLS-1$
        fixture.env.onConsent = () -> {
            fixture.server.state = 4;
            fixture.server.launch = null;
        };
        String result = StandaloneServerTool.run(request("stop", true), fixture.manager, //$NON-NLS-1$
            fixture.project, fixture.application, fixture.env);
        JsonObject json = JsonParser.parseString(result).getAsJsonObject();
        assertTrue(result, json.get("success").getAsBoolean()); //$NON-NLS-1$
        assertTrue(result, json.get("alreadyStopped").getAsBoolean()); //$NON-NLS-1$
        assertFalse("nothing was stopped by this call", json.has("mutationCommitted")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(json.get("heldStopped").getAsBoolean()); //$NON-NLS-1$
        assertEquals(0, fixture.cleanups.get());
    }

    @Test
    public void testHoldingAnAlreadyStoppedServerRespectsAStartClaim()
    {
        Fixture fixture = new Fixture("StandaloneServerClaimedStoppedProject", 4, false); //$NON-NLS-1$
        StandaloneServerStateRecovery.StartClaim claim = StandaloneServerStateRecovery
            .claimStartWithinBound(fixture.project, APPLICATION_ID, (IProgressMonitor)null);
        assertNotNull(claim);
        try
        {
            String result = StandaloneServerTool.run(request("stop", true), fixture.manager, //$NON-NLS-1$
                fixture.project, fixture.application, fixture.env);
            assertTrue(result, ToolResult.isErrorPayload(result));
            assertTrue(result, result.contains("another standalone start currently claims")); //$NON-NLS-1$
            assertNull("a claimed server must not be held behind its start", //$NON-NLS-1$
                StandaloneServerStateRecovery.heldSince(fixture.project, APPLICATION_ID));
        }
        finally
        {
            claim.close();
        }
    }

    @Test
    public void testTheStoppedProcessIsReadUnderTheGuardRightBeforeTheStop()
    {
        Fixture fixture = new Fixture("StandaloneServerGuardedCaptureProject", 2, true); //$NON-NLS-1$
        // The hold is installed under the recovery guard just before EDT's cleanup is dispatched,
        // so a process read made at that point sees it; a read made before the guard does not.
        fixture.env.captureProbe = () -> StandaloneServerStateRecovery.heldSince(fixture.project,
            APPLICATION_ID) != null;
        String result = StandaloneServerTool.run(request("stop", true), fixture.manager, //$NON-NLS-1$
            fixture.project, fixture.application, fixture.env);
        assertTrue(result, JsonParser.parseString(result).getAsJsonObject().get("success").getAsBoolean()); //$NON-NLS-1$
        assertEquals("the verified process must be read once, under the guard, before the stop", //$NON-NLS-1$
            List.of(Boolean.TRUE), fixture.env.captures);
    }

    @Test
    public void testAStartThatDoesNotReachStartedIsNotReportedStarted()
    {
        Fixture fixture = new Fixture("StandaloneServerUnprovenStartProject", 4, false); //$NON-NLS-1$
        StandaloneServerStateRecovery.holdStopped(fixture.project, APPLICATION_ID);
        fixture.env.startedState = 1;
        String result = StandaloneServerTool.run(request("start", false), fixture.manager, //$NON-NLS-1$
            fixture.project, fixture.application, fixture.env);
        JsonObject json = JsonParser.parseString(result).getAsJsonObject();
        assertFalse(result, json.get("success").getAsBoolean()); //$NON-NLS-1$
        assertTrue(result, json.get("mutationOutcomeUnknown").getAsBoolean()); //$NON-NLS-1$
        assertEquals("STARTING", json.get("state").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(json.get("heldStopped").getAsBoolean()); //$NON-NLS-1$
    }

    @Test
    public void testARestartWhoseStoppedProcessWasNotVerifiedDoesNotStartAgain()
    {
        Fixture fixture = new Fixture("StandaloneServerUnverifiedRestartProject", 2, true); //$NON-NLS-1$
        fixture.env.noProcess = true;
        String result = StandaloneServerTool.run(request("restart", true), fixture.manager, //$NON-NLS-1$
            fixture.project, fixture.application, fixture.env);
        JsonObject json = JsonParser.parseString(result).getAsJsonObject();
        assertFalse(result, json.get("success").getAsBoolean()); //$NON-NLS-1$
        assertTrue("the stop itself happened", json.get("mutationCommitted").getAsBoolean()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("STOPPED", json.get("state").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(json.get("heldStopped").getAsBoolean()); //$NON-NLS-1$
        assertFalse("an unread process is not a verified exit", json.has("processAlive")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(result, json.get("error").getAsString().contains("action='start'")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("nothing may be started while the old ibsrv may still run", 4, //$NON-NLS-1$
            fixture.server.getServerState());
        assertEquals(1, fixture.cleanups.get());
    }

    @Test
    public void testAStartASuspendedJobManagerHoldsIsReportedInconclusive() throws Exception
    {
        Fixture fixture = new Fixture("StandaloneServerSuspendedStartProject", 4, false); //$NON-NLS-1$
        StandaloneServerStateRecovery.holdStopped(fixture.project, APPLICATION_ID);
        org.eclipse.core.runtime.jobs.IJobManager jobs = org.eclipse.core.runtime.jobs.Job.getJobManager();
        String result;
        jobs.suspend();
        try
        {
            result = StandaloneServerTool.run(request("start", false), fixture.manager, //$NON-NLS-1$
                fixture.project, fixture.application, fixture.env);
        }
        finally
        {
            jobs.resume();
        }
        JsonObject json = JsonParser.parseString(result).getAsJsonObject();
        assertFalse(result, json.get("success").getAsBoolean()); //$NON-NLS-1$
        assertTrue(result, json.get("mutationOutcomeUnknown").getAsBoolean()); //$NON-NLS-1$
        assertTrue(json.get("heldStopped").getAsBoolean()); //$NON-NLS-1$
        awaitNoStartClaim(fixture);
    }

    @Test
    public void testAStopASuspendedJobManagerHoldsIsReportedInconclusive() throws Exception
    {
        Fixture fixture = new Fixture("StandaloneServerSuspendedStopProject", 2, true); //$NON-NLS-1$
        org.eclipse.core.runtime.jobs.IJobManager jobs = org.eclipse.core.runtime.jobs.Job.getJobManager();
        String result;
        jobs.suspend();
        try
        {
            result = StandaloneServerTool.run(request("stop", true, PAST_THE_EDT_BOUND), fixture.manager, //$NON-NLS-1$
                fixture.project, fixture.application, fixture.env);
        }
        finally
        {
            jobs.resume();
        }
        JsonObject json = JsonParser.parseString(result).getAsJsonObject();
        assertFalse(result, json.get("success").getAsBoolean()); //$NON-NLS-1$
        assertTrue(result, json.get("mutationOutcomeUnknown").getAsBoolean()); //$NON-NLS-1$
        assertTrue("a stop that may still run keeps the server held", //$NON-NLS-1$
            json.get("heldStopped").getAsBoolean()); //$NON-NLS-1$
        long deadline = System.currentTimeMillis() + 10_000L;
        while (StandaloneServerStateRecovery.stopInFlightSeconds(fixture.project, APPLICATION_ID) != null
            && System.currentTimeMillis() < deadline)
        {
            Thread.sleep(20L);
        }
        assertNull(StandaloneServerStateRecovery.stopInFlightSeconds(fixture.project, APPLICATION_ID));
    }

    @Test
    public void testAQueuedReassignStartSaysThePortsMayStillMove() throws Exception
    {
        Fixture fixture = new Fixture("StandaloneServerQueuedReassignProject", 4, false); //$NON-NLS-1$
        StandaloneServerStateRecovery.holdStopped(fixture.project, APPLICATION_ID);
        org.eclipse.core.runtime.jobs.IJobManager jobs = org.eclipse.core.runtime.jobs.Job.getJobManager();
        String result;
        jobs.suspend();
        try
        {
            result = StandaloneServerTool.run(new StandaloneServerTool.Request("P", "start", false, //$NON-NLS-1$ //$NON-NLS-2$
                StandaloneServerPortConflictPolicy.REASSIGN, PAST_THE_EDT_BOUND), fixture.manager, fixture.project,
                fixture.application, fixture.env);
        }
        finally
        {
            jobs.resume();
        }
        JsonObject json = JsonParser.parseString(result).getAsJsonObject();
        assertTrue(result, json.get("mutationOutcomeUnknown").getAsBoolean()); //$NON-NLS-1$
        assertFalse("an unfinished start must not claim the ports stayed", //$NON-NLS-1$
            json.has("portsReassigned")); //$NON-NLS-1$
        assertTrue(result, json.get("error").getAsString().contains("may still move the server")); //$NON-NLS-1$ //$NON-NLS-2$
        awaitNoStartClaim(fixture);
    }

    // ==================== job mode (#1080) ====================

    private static String change(Fixture fixture, BackgroundJobs jobs, String action, boolean confirm,
        int waitSeconds)
    {
        return StandaloneServerTool.changeServer(request(action, confirm, waitSeconds), fixture.manager,
            fixture.project, fixture.application, fixture.env, jobs);
    }

    private static JsonObject json(String answer)
    {
        return JsonParser.parseString(answer).getAsJsonObject();
    }

    /** Makes the fixture's stop wait for {@code release} once it runs. */
    private static CountDownLatch holdCleanup(Fixture fixture, CountDownLatch release)
    {
        CountDownLatch entered = new CountDownLatch(1);
        Mockito.doAnswer(invocation -> {
            fixture.cleanups.incrementAndGet();
            entered.countDown();
            release.await(30, TimeUnit.SECONDS);
            fixture.server.state = 4;
            fixture.server.launch = null;
            return null;
        }).when(fixture.manager).cleanup(Mockito.same(fixture.application), Mockito.any(ExecutionContext.class),
            Mockito.any(IProgressMonitor.class));
        return entered;
    }

    @Test
    public void testAnUnfinishedStopAnswersItsJobIdAndRefusesACancelAndASecondCall() throws Exception
    {
        Fixture fixture = new Fixture("StandaloneServerJobStopProject", 2, true); //$NON-NLS-1$
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch entered = holdCleanup(fixture, release);
        try (BackgroundJobs jobs = new BackgroundJobs(10, 2))
        {
            JsonObject pending = json(change(fixture, jobs, "stop", true, 0)); //$NON-NLS-1$
            assertTrue(pending.toString(), pending.get("success").getAsBoolean()); //$NON-NLS-1$
            assertEquals("running", pending.get("status").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals("stop", pending.get("action").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
            assertFalse("a running stop claims no result", pending.has("mutationCommitted")); //$NON-NLS-1$ //$NON-NLS-2$
            String jobId = pending.get("jobId").getAsString(); //$NON-NLS-1$
            assertTrue(entered.await(30, TimeUnit.SECONDS));

            assertEquals(CancellationOutcome.ALREADY_COMMITTED, jobs.cancel(jobId).getOutcome());
            JsonObject second = json(change(fixture, jobs, "stop", true, 0)); //$NON-NLS-1$
            assertFalse(second.get("success").getAsBoolean()); //$NON-NLS-1$
            assertEquals(jobId, second.get("blockingJobId").getAsString()); //$NON-NLS-1$
            assertEquals("a busy server asks nobody", 1, fixture.env.consents.get()); //$NON-NLS-1$

            release.countDown();
            JobSnapshot done = jobs.await(jobId, 30_000L);
            assertEquals(BackgroundJobs.Status.DONE, done.getStatus());
            JsonObject answer = json((String)done.getResult());
            assertTrue(answer.get("mutationCommitted").getAsBoolean()); //$NON-NLS-1$
            assertEquals("STOPPED", answer.get("state").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
            assertFalse(answer.has("jobId")); //$NON-NLS-1$
            assertEquals(1, fixture.cleanups.get());
            var lock = LaunchLifecycleUtils.lockFor("P", APPLICATION_ID); //$NON-NLS-1$
            assertTrue("the ended job must release the infobase lock", lock.tryAcquire(0L, null).acquired()); //$NON-NLS-1$
            lock.unlock();
        }
        finally
        {
            release.countDown();
        }
    }

    @Test
    public void testAStopAndADeletionOfTheProjectRefuseEachOtherAndAPreviewIsNotRefused() throws Exception
    {
        Fixture fixture = new Fixture("StandaloneServerJobDeleteProject", 2, true); //$NON-NLS-1$
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch deletion = new CountDownLatch(1);
        CountDownLatch entered = holdCleanup(fixture, release);
        try (BackgroundJobs jobs = new BackgroundJobs(10, 2))
        {
            String deleting = OperationJob.start(jobs, DeleteProjectTool.call("P", false), steps -> { //$NON-NLS-1$
                try
                {
                    deletion.await();
                }
                catch (InterruptedException e)
                {
                    Thread.currentThread().interrupt();
                }
                return "{}"; //$NON-NLS-1$
            }).getId();
            for (String action : List.of("stop", "restart")) //$NON-NLS-1$ //$NON-NLS-2$
            {
                assertEquals(deleting, json(change(fixture, jobs, action, true, 0)).get("blockingJobId").getAsString()); //$NON-NLS-1$
                assertTrue("a preview changes nothing", //$NON-NLS-1$
                    json(change(fixture, jobs, action, false, 0)).get("success").getAsBoolean()); //$NON-NLS-1$
            }
            assertEquals(deleting, json(change(fixture, jobs, "start", false, 0)).get("blockingJobId").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals(0, fixture.env.consents.get());
            deletion.countDown();
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
            while (OperationJob.busyRefusal(jobs, DeleteProjectTool.call("P", false)) != null) //$NON-NLS-1$
            {
                assertTrue("the project was never released", System.nanoTime() < end); //$NON-NLS-1$
                Thread.sleep(10);
            }

            String stopping = json(change(fixture, jobs, "stop", true, 0)).get("jobId").getAsString(); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(entered.await(30, TimeUnit.SECONDS));
            String refusal = OperationJob.busyRefusal(jobs, DeleteProjectTool.call("P", false)); //$NON-NLS-1$
            assertEquals(stopping, json(refusal).get("blockingJobId").getAsString()); //$NON-NLS-1$
            assertEquals("a deletion of its infobase too", stopping, BackgroundJobAdmission.activeProjectJob(jobs, //$NON-NLS-1$
                BackgroundJobAdmission.ProjectUse.DELETE_INFOBASE, List.of("P")).getId()); //$NON-NLS-1$
            release.countDown();
            jobs.await(stopping, 30_000L);
        }
        finally
        {
            deletion.countDown();
            release.countDown();
        }
    }

    @Test
    public void testAStartCancelledWhileItWaitsForTheLockStartsNothing()
    {
        Fixture fixture = new Fixture("StandaloneServerJobCancelProject", 4, false); //$NON-NLS-1$
        var lock = LaunchLifecycleUtils.lockFor("P", APPLICATION_ID); //$NON-NLS-1$
        assertTrue(lock.tryAcquire(0L, null).acquired());
        try (BackgroundJobs jobs = new BackgroundJobs(10, 2))
        {
            String jobId = json(change(fixture, jobs, "start", false, 0)).get("jobId").getAsString(); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals(CancellationOutcome.CANCELLED, jobs.cancel(jobId).getOutcome());
            assertEquals(BackgroundJobs.Status.CANCELLED, jobs.await(jobId, 30_000L).getStatus());
        }
        finally
        {
            lock.unlock();
        }
        assertEquals("the server must stay stopped", 4, fixture.server.getServerState()); //$NON-NLS-1$
    }

    @Test
    public void testACancelThatComesJustBeforeTheLockWaitEndsItToo() throws Exception
    {
        Fixture fixture = new Fixture("StandaloneServerJobEarlyCancelProject", 4, false); //$NON-NLS-1$
        Thread caller = Thread.currentThread();
        CountDownLatch beforeTheWait = new CountDownLatch(1);
        CountDownLatch interrupted = new CountDownLatch(1);
        Mockito.when(fixture.application.getId()).thenAnswer(invocation -> {
            // The job reads the id right before it asks for the lock: the cancel's interrupt lands here.
            if (Thread.currentThread() != caller && beforeTheWait.getCount() != 0)
            {
                beforeTheWait.countDown();
                try
                {
                    new CountDownLatch(1).await(30, TimeUnit.SECONDS);
                }
                catch (InterruptedException e)
                {
                    interrupted.countDown();
                    Thread.currentThread().interrupt();
                }
            }
            return APPLICATION_ID;
        });
        var lock = LaunchLifecycleUtils.lockFor("P", APPLICATION_ID); //$NON-NLS-1$
        assertTrue(lock.tryAcquire(0L, null).acquired());
        try (BackgroundJobs jobs = new BackgroundJobs(10, 2))
        {
            String jobId = json(change(fixture, jobs, "start", false, 0)).get("jobId").getAsString(); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(beforeTheWait.await(30, TimeUnit.SECONDS));
            assertEquals(CancellationOutcome.CANCELLED, jobs.cancel(jobId).getOutcome());
            assertTrue(interrupted.await(30, TimeUnit.SECONDS));
            assertEquals(BackgroundJobs.Status.CANCELLED, jobs.await(jobId, 10_000L).getStatus());
        }
        finally
        {
            lock.unlock();
        }
        assertEquals("the server must stay stopped", 4, fixture.server.getServerState()); //$NON-NLS-1$
    }

    @Test
    public void testOnlyAnApprovedOperationBecomesAJobAndAFinishedOneAnswersInline()
    {
        Fixture fixture = new Fixture("StandaloneServerJobInlineProject", 2, true); //$NON-NLS-1$
        // A closed registry refuses every job: whatever still answers never asked for one.
        BackgroundJobs closed = new BackgroundJobs(10, 1);
        closed.close();
        assertEquals("preview", json(change(fixture, closed, "stop", false, 0)).get("action").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        fixture.env.decision = ConsentDecision.REJECT;
        String denied = change(fixture, closed, "restart", true, 0); //$NON-NLS-1$
        assertEquals("restart", json(denied).get("action").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        fixture.env.decision = ConsentDecision.ALLOW;
        String refused = change(fixture, closed, "stop", true, 0); //$NON-NLS-1$
        assertTrue(refused, refused.contains(McpConstants.NOTHING_RAN_RETRY_IS_SAFE));
        assertEquals(0, fixture.cleanups.get());

        try (BackgroundJobs jobs = new BackgroundJobs(10, 1))
        {
            JsonObject stopped = json(change(fixture, jobs, "stop", true, 45)); //$NON-NLS-1$
            assertTrue(stopped.toString(), stopped.get("mutationCommitted").getAsBoolean()); //$NON-NLS-1$
            assertFalse(stopped.has("jobId")); //$NON-NLS-1$
            assertFalse(stopped.has("status")); //$NON-NLS-1$
        }
    }

    @Test
    public void testAnExceptionAfterTheHandOverIsNotReportedAsNothingChanged()
    {
        Fixture fixture = new Fixture("StandaloneServerJobThrowsProject", 4, false); //$NON-NLS-1$
        fixture.env.serviceFailure = new IllegalStateException("service lookup failed"); //$NON-NLS-1$
        try (BackgroundJobs jobs = new BackgroundJobs(10, 1))
        {
            JsonObject failed = json(change(fixture, jobs, "start", false, 45)); //$NON-NLS-1$
            assertFalse(failed.get("success").getAsBoolean()); //$NON-NLS-1$
            assertTrue(failed.get("mutationOutcomeUnknown").getAsBoolean()); //$NON-NLS-1$
            assertTrue(failed.get("error").getAsString().contains("service lookup failed")); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    private static void awaitNoStartClaim(Fixture fixture) throws InterruptedException
    {
        long deadline = System.currentTimeMillis() + 10_000L;
        while (StandaloneServerStateRecovery.startClaimSeconds(fixture.project, APPLICATION_ID) != null
            && System.currentTimeMillis() < deadline)
        {
            Thread.sleep(20L);
        }
        assertNull(StandaloneServerStateRecovery.startClaimSeconds(fixture.project, APPLICATION_ID));
    }

    // ==================== helpers ====================

    private StandaloneServerTool.Request request(String action, boolean confirm)
    {
        return request(action, confirm, 45);
    }

    private static StandaloneServerTool.Request request(String action, boolean confirm, int waitSeconds)
    {
        return new StandaloneServerTool.Request("P", action, confirm, //$NON-NLS-1$
            StandaloneServerPortConflictPolicy.CANCEL, waitSeconds);
    }

    private static void assertError(String result, String text)
    {
        assertTrue(result, ToolResult.isErrorPayload(result));
        assertTrue(result, result.contains(text));
    }

    private static ILaunch launch(boolean terminated)
    {
        return (ILaunch)Proxy.newProxyInstance(ILaunch.class.getClassLoader(),
            new Class<?>[] { ILaunch.class }, (proxy, method, args) -> {
                if ("isTerminated".equals(method.getName())) //$NON-NLS-1$
                {
                    return Boolean.valueOf(terminated);
                }
                if ("getProcesses".equals(method.getName())) //$NON-NLS-1$
                {
                    return null;
                }
                if ("hashCode".equals(method.getName())) //$NON-NLS-1$
                {
                    return Integer.valueOf(System.identityHashCode(proxy));
                }
                if ("equals".equals(method.getName())) //$NON-NLS-1$
                {
                    return Boolean.valueOf(proxy == args[0]);
                }
                return null;
            });
    }

    /** A wst-server application over a fake WST server whose cleanup stops it. */
    private final class Fixture
    {
        final IProject project = Mockito.mock(IProject.class);
        final IApplication application;
        final ToolFakeServer server;
        final IApplicationManager manager = Mockito.mock(IApplicationManager.class);
        final AtomicInteger cleanups = new AtomicInteger();
        final FakeEnvironment env;

        Fixture(String projectName, int state, boolean liveLaunch)
        {
            heldProjects.add(project);
            Mockito.when(project.getName()).thenReturn(projectName);
            server = new ToolFakeServer(state, liveLaunch ? launch(false) : null);
            IApplicationType type = Mockito.mock(IApplicationType.class);
            Mockito.when(type.getId()).thenReturn(StandaloneServerSupport.WST_SERVER_APP_TYPE);
            application = Mockito.mock(IApplication.class,
                Mockito.withSettings().extraInterfaces(ServerBackedApplication.class));
            Mockito.when(application.getType()).thenReturn(type);
            Mockito.when(application.getId()).thenReturn(APPLICATION_ID);
            Mockito.when(application.getName()).thenReturn("Test"); //$NON-NLS-1$
            Mockito.when(((ServerBackedApplication)application).getServer()).thenReturn(server);
            Mockito.doAnswer(invocation -> {
                cleanups.incrementAndGet();
                server.state = 4;
                server.launch = null;
                return null;
            }).when(manager).cleanup(Mockito.same(application), Mockito.any(ExecutionContext.class),
                Mockito.any(IProgressMonitor.class));
            env = new FakeEnvironment(server);
        }
    }

    /** A WST server as the tool reads it: state, launch and name. */
    public static final class ToolFakeServer
    {
        volatile int state;
        volatile Object launch;

        ToolFakeServer(int state, Object launch)
        {
            this.state = state;
            this.launch = launch;
        }

        public int getServerState()
        {
            return state;
        }

        public Object getLaunch()
        {
            return launch;
        }

        public String getName()
        {
            return "Test server"; //$NON-NLS-1$
        }
    }

    /** A standalone-server service whose start brings the fake server up under a live launch. */
    public static final class FakeService
    {
        private final ToolFakeServer server;
        private final int startedState;

        FakeService(ToolFakeServer server, int startedState)
        {
            this.server = server;
            this.startedState = startedState;
        }

        public IStatus startServer(Object passedServer, String launchMode, Object monitor)
        {
            server.state = startedState;
            server.launch = launch(false);
            return Status.OK_STATUS;
        }
    }

    /** Scripted platform reads; counts the consent prompts. */
    private static final class FakeEnvironment implements StandaloneServerTool.Environment
    {
        private final ToolFakeServer server;
        final AtomicInteger consents = new AtomicInteger();
        volatile boolean alive;
        volatile ConsentDecision decision = ConsentDecision.ALLOW;
        volatile int startedState = 2;
        volatile boolean noProcess;
        volatile Runnable onConsent;
        volatile BooleanSupplier captureProbe;
        volatile RuntimeException serviceFailure;
        volatile Boolean fileInfobase = Boolean.TRUE;
        final List<Boolean> captures = new java.util.concurrent.CopyOnWriteArrayList<>();

        FakeEnvironment(ToolFakeServer server)
        {
            this.server = server;
        }

        @Override
        public StandaloneServerTool.LiveProcess liveProcess(Object passedServer)
        {
            BooleanSupplier probe = captureProbe;
            if (probe != null)
            {
                captures.add(Boolean.valueOf(probe.getAsBoolean()));
            }
            return server.launch == null || noProcess ? null
                : new StandaloneServerTool.LiveProcess(4242L, () -> alive);
        }

        @Override
        public ReadResult listSessions(IApplication application)
        {
            return ReadResult.readable(List.of(
                new SessionInfo("11111111-1111-1111-1111-111111111111", 1L, "Designer", "agent", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    "host", null, null, true, "1"), //$NON-NLS-1$ //$NON-NLS-2$
                new SessionInfo("22222222-2222-2222-2222-222222222222", 2L, "1CV8C", "alice", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    "host", null, null, false, "2"))); //$NON-NLS-1$ //$NON-NLS-2$
        }

        @Override
        public int clientLaunches(String applicationId)
        {
            return 1;
        }

        @Override
        public int debugTargets(String applicationId)
        {
            return 1;
        }

        @Override
        public ConsentDecision consent(ConsentPreview preview)
        {
            consents.incrementAndGet();
            Runnable hook = onConsent;
            if (hook != null)
            {
                hook.run();
            }
            return decision;
        }

        @Override
        public Object service()
        {
            if (serviceFailure != null)
            {
                throw serviceFailure;
            }
            return new FakeService(server, startedState);
        }

        @Override
        public Optional<Boolean> fileInfobase(IApplication application)
        {
            return Optional.ofNullable(fileInfobase);
        }

        @Override
        public String infobaseUrl(IApplication application)
        {
            return null;
        }
    }
}
