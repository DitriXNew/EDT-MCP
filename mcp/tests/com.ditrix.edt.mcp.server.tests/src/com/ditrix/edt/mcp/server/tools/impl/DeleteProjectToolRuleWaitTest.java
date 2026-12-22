// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.runtime.ICoreRunnable;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import org.junit.Test;

import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.impl.DeleteProjectTool.IReleaseWait;
import com.ditrix.edt.mcp.server.utils.WriteStartGate;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** delete_project bounds its wait for the workspace root rule after consent (#1352). */
public class DeleteProjectToolRuleWaitTest
{
    private static final long BOUND_MS = 30_000L;

    /** A clock the rule wait moves; the gate expires at {@link #BOUND_MS}. */
    private final long[] now = { 0L };

    private WriteStartGate gate()
    {
        return WriteStartGate.of(() -> now[0] >= BOUND_MS, () -> true, BOUND_MS);
    }

    private final IProject project = mock(IProject.class);
    private final IWorkspace workspace = mock(IWorkspace.class);
    private final IWorkspaceRoot root = mock(IWorkspaceRoot.class);

    /** Another holder keeps the root rule for {@code polls} polls of 10 s each, like the platform's rule wait. */
    private void holdRootRule(int[] polls, Runnable afterGrant) throws Exception
    {
        when(project.getName()).thenReturn("Project"); //$NON-NLS-1$
        when(project.getWorkspace()).thenReturn(workspace);
        when(project.exists()).thenReturn(true);
        when(workspace.getRoot()).thenReturn(root);
        doAnswer(call -> {
            IProgressMonitor monitor = call.getArgument(3);
            while (polls[0] > 0)
            {
                if (monitor.isCanceled())
                {
                    throw new OperationCanceledException();
                }
                polls[0]--;
                now[0] += 10_000L;
            }
            afterGrant.run();
            ((ICoreRunnable)call.getArgument(0)).run(monitor);
            return null;
        }).when(workspace).run(any(ICoreRunnable.class), same(root), eq(IWorkspace.AVOID_UPDATE),
            any(IProgressMonitor.class));
    }

    private static void assertNothingDeleted(String result)
    {
        JsonObject json = JsonParser.parseString(result).getAsJsonObject();
        assertFalse(result, json.get("success").getAsBoolean()); //$NON-NLS-1$
        assertTrue(result, result.contains(McpConstants.NOTHING_RAN_RETRY_IS_SAFE));
        assertFalse(result, json.has(ToolResult.KEY_MUTATION_COMMITTED));
        assertFalse(result, json.has(ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN));
    }

    @Test
    public void aRootRuleHeldPastTheBoundDeletesNothingEvenAfterItIsReleased() throws Exception
    {
        int[] polls = { 10 };
        holdRootRule(polls, () -> { });
        AtomicInteger awaits = new AtomicInteger();
        AtomicInteger cleanups = new AtomicInteger();
        IReleaseWait waiter = new IReleaseWait()
        {
            @Override
            public boolean await(long timeoutMs)
            {
                awaits.incrementAndGet();
                return true;
            }

            @Override
            public void cleanup()
            {
                cleanups.incrementAndGet();
            }
        };
        WriteStartGate gate = gate();

        String result = DeleteProjectTool.deleteProject(project, "Project", false, () -> waiter, //$NON-NLS-1$
            () -> DeleteProjectTool.deleteProjectResources(project, false, false, gate, null));

        assertNothingDeleted(result);
        assertTrue(result, result.contains("\"reason\":\"workspaceBusy\"")); //$NON-NLS-1$
        assertTrue(result, result.contains("the workspace root")); //$NON-NLS-1$
        assertFalse(gate.entered());
        // The armed release listener is removed and never awaited for a deletion that did not run.
        assertEquals(0, awaits.get());
        assertEquals(1, cleanups.get());
        // The holder releases the rule; the call that gave up never deletes.
        polls[0] = 0;
        assertFalse(gate.enter());
        verify(project, never()).delete(anyBoolean(), anyBoolean(), any(IProgressMonitor.class));
        // The same deletion with a new gate goes through: the rule was the only obstacle.
        now[0] = 0L;
        assertNull(DeleteProjectTool.deleteProjectResources(project, false, false, gate(), null));
        verify(project).delete(eq(false), eq(true), any(IProgressMonitor.class));
    }

    @Test
    public void theBoundPassingAfterTheRuleIsGrantedStillDeletesNothing() throws Exception
    {
        int[] polls = { 0 };
        // Granted at once, but the bound passes before the deletion is admitted.
        holdRootRule(polls, () -> now[0] = BOUND_MS);
        WriteStartGate gate = gate();

        String result = DeleteProjectTool.deleteProjectResources(project, false, false, gate, null);

        assertNothingDeleted(result);
        verify(project, never()).delete(anyBoolean(), anyBoolean(), any(IProgressMonitor.class));
    }

    @Test
    public void aCancellationAfterTheDeletionEnteredIsNeverReportedAsNothingDeleted() throws Exception
    {
        int[] polls = { 0 };
        holdRootRule(polls, () -> { });
        doThrow(new OperationCanceledException()).when(project).delete(eq(false), eq(true),
            any(IProgressMonitor.class));

        String result = DeleteProjectTool.deleteProject(project, "Project", false, () -> null, //$NON-NLS-1$
            () -> DeleteProjectTool.deleteProjectResources(project, false, false, gate(), null));

        JsonObject json = JsonParser.parseString(result).getAsJsonObject();
        assertFalse(result, json.get("success").getAsBoolean()); //$NON-NLS-1$
        assertTrue(result, json.has(ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN));
        assertFalse(result, result.contains(McpConstants.NOTHING_RAN));
    }

    @Test
    public void aFreeRuleDeletesAsBefore() throws Exception
    {
        int[] polls = { 0 };
        holdRootRule(polls, () -> { });
        WriteStartGate gate = gate();

        assertNull(DeleteProjectTool.deleteProjectResources(project, false, false, gate, null));

        assertTrue(gate.entered());
        verify(project).delete(eq(false), eq(true), any(IProgressMonitor.class));
    }
}
