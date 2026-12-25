/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import org.eclipse.debug.core.model.IStackFrame;
import org.eclipse.debug.core.model.IThread;
import org.junit.After;
import org.junit.Test;

import com.ditrix.edt.mcp.server.utils.ToolWaitBudget;
import com.ditrix.edt.mcp.server.tools.IMcpTool.ResponseType;
import com.ditrix.edt.mcp.server.utils.DebugSessionRegistry;

/**
 * Tests for {@link WaitForBreakTool}.
 * <p>
 * This tool has no argument-validation branch reachable before live EDT: after
 * reading params it immediately registers a debug listener (live
 * {@code DebugPlugin}), and the only "applicationId is required" return is
 * gated behind a live launch-manager enumeration, not the in-memory registry.
 * So the headless surface is limited to the static contract; the wait behaviour
 * is covered by the E2E suite.
 */
public class WaitForBreakToolTest
{
    @Test
    public void testName()
    {
        assertEquals("wait_for_break", new WaitForBreakTool().getName()); //$NON-NLS-1$
    }

    @Test
    public void testNameConstant()
    {
        assertEquals(WaitForBreakTool.NAME, new WaitForBreakTool().getName());
    }

    @Test
    public void testResponseTypeJson()
    {
        assertEquals(ResponseType.JSON, new WaitForBreakTool().getResponseType());
    }

    @Test
    public void testDescriptionNotEmpty()
    {
        String desc = new WaitForBreakTool().getDescription();
        assertNotNull(desc);
        assertTrue(desc.length() > 0);
    }

    @Test
    public void testSchemaDeclaresParameters()
    {
        String schema = new WaitForBreakTool().getInputSchema();
        assertNotNull(schema);
        assertTrue(schema, schema.contains("\"maximum\":498")); //$NON-NLS-1$
        assertTrue(schema.contains("\"applicationId\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"timeout\"")); //$NON-NLS-1$
        assertTrue(schema, schema.contains("max: " + ToolWaitBudget.MAX_DEBUG_WAIT_SECONDS + ")")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testOutputSchemaDeclaresSnapshotFields()
    {
        String schema = new WaitForBreakTool().getOutputSchema();
        assertNotNull(schema);
        assertTrue(schema.contains("\"hit\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"reason\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"applicationId\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"threadId\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"frames\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"topFrameRef\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"serverTarget\"")); //$NON-NLS-1$
    }

    // ==================== Timeout clamping (pure, no live debug session) ====================

    @Test
    public void testClampTimeoutNormalValuePassesThrough()
    {
        assertEquals(45, WaitForBreakTool.clampTimeout(45));
    }

    @Test
    public void testClampTimeoutAboveMaxIsCapped()
    {
        assertEquals(ToolWaitBudget.MAX_DEBUG_WAIT_SECONDS, WaitForBreakTool.clampTimeout(Integer.MAX_VALUE));
        // The issue's 590-second request must finish its wait before the response deadline.
        assertEquals(ToolWaitBudget.MAX_DEBUG_WAIT_SECONDS, WaitForBreakTool.clampTimeout(590));
    }

    @Test
    public void testClampTimeoutAtMaxIsUnchanged()
    {
        int max = ToolWaitBudget.MAX_DEBUG_WAIT_SECONDS;
        assertEquals(max - 1, WaitForBreakTool.clampTimeout(max - 1));
        assertEquals(max, WaitForBreakTool.clampTimeout(max));
        assertEquals(max, WaitForBreakTool.clampTimeout(max + 1));
    }

    @Test
    public void testClampTimeoutBelowOneIsRaisedToOne()
    {
        assertEquals(1, WaitForBreakTool.clampTimeout(0));
        assertEquals(1, WaitForBreakTool.clampTimeout(-5));
    }

    // ==================== Snapshot (hit) response: serverTarget flag ====================
    // buildSnapshotResponse is exercised headlessly: injectSuspend registers a
    // mocked thread in the in-memory registry, no live DebugPlugin involved.

    /** Keep the shared singleton registry clean between cases that mutate it. */
    @After
    public void clearRegistry()
    {
        DebugSessionRegistry.get().clear();
    }

    @Test
    public void testHitResponseCarriesServerTargetWhenResolvedViaServerPath() throws Exception
    {
        DebugSessionRegistry registry = DebugSessionRegistry.get();
        registry.clear();
        IThread thread = mock(IThread.class);
        when(thread.getName()).thenReturn("server thread"); //$NON-NLS-1$
        when(thread.getStackFrames()).thenReturn(new IStackFrame[0]);
        String appId = "ServerApplication.TestApp"; //$NON-NLS-1$
        registry.injectSuspend(appId, thread);
        DebugSessionRegistry.SuspendSnapshot snapshot = registry.getSnapshot(appId);
        assertNotNull(snapshot);

        String json = WaitForBreakTool.buildSnapshotResponse(snapshot, registry, appId, false, true);

        assertTrue(json.contains("\"hit\":true")); //$NON-NLS-1$
        // serverTarget is declared in the output schema; a hit resolved via the
        // server-target path must report it, just like the timeout response does.
        assertTrue(json.contains("\"serverTarget\":true")); //$NON-NLS-1$
        assertTrue(json.contains("\"applicationId\":\"ServerApplication.TestApp\"")); //$NON-NLS-1$
    }

    @Test
    public void testHitResponseOmitsServerTargetForLaunchThread() throws Exception
    {
        DebugSessionRegistry registry = DebugSessionRegistry.get();
        registry.clear();
        IThread thread = mock(IThread.class);
        when(thread.getName()).thenReturn("client thread"); //$NON-NLS-1$
        when(thread.getStackFrames()).thenReturn(new IStackFrame[0]);
        String appId = "launch:TestCfg"; //$NON-NLS-1$
        registry.injectSuspend(appId, thread);

        String json = WaitForBreakTool.buildSnapshotResponse(registry.getSnapshot(appId), registry,
            appId, false, false);

        assertTrue(json.contains("\"hit\":true")); //$NON-NLS-1$
        // Same emit-only-when-true convention as the timeout path.
        assertFalse(json.contains("serverTarget")); //$NON-NLS-1$
    }

    @Test
    public void testHitResponseCarriesAutoResolvedAndTopFrameRefWithFrames() throws Exception
    {
        // A snapshot with one (mocked) stack frame: the response must register the
        // frame, expose its frameRef as topFrameRef, and flag autoResolved when set.
        DebugSessionRegistry registry = DebugSessionRegistry.get();
        registry.clear();
        IThread thread = mock(IThread.class);
        when(thread.getName()).thenReturn("auto thread"); //$NON-NLS-1$
        IStackFrame frame = mock(IStackFrame.class);
        when(frame.getName()).thenReturn("Module.Method"); //$NON-NLS-1$
        when(frame.getLineNumber()).thenReturn(42);
        when(thread.getStackFrames()).thenReturn(new IStackFrame[] { frame });
        String appId = "launch:AutoCfg"; //$NON-NLS-1$
        registry.injectSuspend(appId, thread);

        String json = WaitForBreakTool.buildSnapshotResponse(registry.getSnapshot(appId), registry,
            appId, true, false);

        assertTrue(json.contains("\"hit\":true")); //$NON-NLS-1$
        assertTrue(json.contains("\"autoResolved\":true")); //$NON-NLS-1$
        assertTrue(json.contains("\"frameIndex\":0")); //$NON-NLS-1$
        assertTrue(json.contains("\"topFrameRef\":")); //$NON-NLS-1$
        assertTrue(json.contains("\"line\":42")); //$NON-NLS-1$
    }

    // ==================== execute(): headless-reachable branches ====================

    @Test
    public void testExecuteBlankApplicationIdWithNoActiveSessionIsError()
    {
        // No active launch/server session exists headless, so a blank applicationId
        // cannot be auto-resolved: the tool must return the structured error BEFORE
        // entering any blocking wait.
        DebugSessionRegistry.get().clear();
        Map<String, String> params = new HashMap<>();
        params.put("timeout", "1"); //$NON-NLS-1$ //$NON-NLS-2$
        String result = new WaitForBreakTool().execute(params);
        assertTrue(result.contains("applicationId is required")); //$NON-NLS-1$
    }

    @Test
    public void testExecuteReturnsExistingSnapshotImmediatelyAsHit() throws Exception
    {
        // An explicit id with a pre-existing snapshot resolves to no live target
        // headless, falls through with that id, and waitForSuspend returns the
        // already-present snapshot immediately — no blocking, a clean hit.
        DebugSessionRegistry registry = DebugSessionRegistry.get();
        registry.clear();
        IThread thread = mock(IThread.class);
        when(thread.getName()).thenReturn("pre-suspended"); //$NON-NLS-1$
        when(thread.getStackFrames()).thenReturn(new IStackFrame[0]);
        String appId = "launch:PreCfg"; //$NON-NLS-1$
        registry.injectSuspend(appId, thread);

        Map<String, String> params = new HashMap<>();
        params.put("applicationId", appId); //$NON-NLS-1$
        params.put("timeout", "1"); //$NON-NLS-1$ //$NON-NLS-2$
        String result = new WaitForBreakTool().execute(params);

        assertTrue(result.contains("\"hit\":true")); //$NON-NLS-1$
        assertTrue(result.contains("\"applicationId\":\"launch:PreCfg\"")); //$NON-NLS-1$
    }

    @Test
    public void testExecuteOnAnEndedSessionAnswersTerminatedAtOnce()
    {
        // A session that ended (TERMINATE event or terminate_launch) is marked in the registry: a wait
        // on its id answers "terminated" at once instead of waiting out the window as a "timeout".
        // "At once" is proved by the wait never starting, not by a clock: the call is scheduled as a
        // job, and a busy runner can delay that by seconds while the answer itself is immediate.
        DebugSessionRegistry registry = DebugSessionRegistry.get();
        registry.clear();
        registry.markEnded("launch:EndedCfg"); //$NON-NLS-1$
        List<String> waits = new CopyOnWriteArrayList<>();
        WaitForBreakTool.waitStarted = waits::add;
        try
        {
            Map<String, String> params = new HashMap<>();
            params.put("applicationId", "launch:EndedCfg"); //$NON-NLS-1$ //$NON-NLS-2$
            params.put("timeout", "20"); //$NON-NLS-1$ //$NON-NLS-2$
            String result = new WaitForBreakTool().execute(params);

            assertTrue(result, result.contains("\"hit\":false")); //$NON-NLS-1$
            assertTrue(result, result.contains("\"reason\":\"terminated\"")); //$NON-NLS-1$
            assertTrue("an ended session must not be waited on, waits: " + waits, waits.isEmpty()); //$NON-NLS-1$
        }
        finally
        {
            WaitForBreakTool.waitStarted = null;
        }
    }

    @Test
    public void testExecuteOnAnUnknownIdStillTimesOut()
    {
        // An id nothing is known about keeps the benign timeout: it may belong to a session that is
        // about to suspend before the listener saw it. It is waited on, which also shows the wait seam
        // the ended-session test relies on is reached.
        DebugSessionRegistry.get().clear();
        List<String> waits = new CopyOnWriteArrayList<>();
        WaitForBreakTool.waitStarted = waits::add;
        try
        {
            Map<String, String> params = new HashMap<>();
            params.put("applicationId", "launch:NeverSeenCfg"); //$NON-NLS-1$ //$NON-NLS-2$
            params.put("timeout", "1"); //$NON-NLS-1$ //$NON-NLS-2$
            String result = new WaitForBreakTool().execute(params);

            assertTrue(result, result.contains("\"reason\":\"timeout\"")); //$NON-NLS-1$
            assertEquals(List.of("launch:NeverSeenCfg"), waits); //$NON-NLS-1$
        }
        finally
        {
            WaitForBreakTool.waitStarted = null;
        }
    }
}
