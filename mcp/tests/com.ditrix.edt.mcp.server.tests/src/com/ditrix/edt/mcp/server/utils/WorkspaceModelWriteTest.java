// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.Job;
import org.junit.Test;

import com._1c.g5.v8.derived.IDerivedDataManager;
import com._1c.g5.v8.derived.operations.WrappingOperation;

/** Failure paths must finish the native operation and release its notifications outside the rule. */
public class WorkspaceModelWriteTest
{
    @Test
    public void failedWriteStillFinishesItsNativeOperationOutsideTheRule() throws Exception
    {
        var workspace = ResourcesPlugin.getWorkspace();
        var manager = mock(IDerivedDataManager.class);
        var scheduled = new AtomicReference<WrappingOperation>();
        var delivered = new AtomicBoolean();
        when(manager.scheduleOperation(any(), any(), eq(true), any())).thenAnswer(call -> {
            scheduled.set(call.getArgument(0));
            return null;
        });
        var failure = new IllegalStateException("mutation failed");
        try
        {
            WorkspaceModelWrite.run(workspace, manager, "test failed write", () -> {
                assertTrue(Job.getJobManager().currentRule().contains(workspace.getRoot()));
                scheduled.get().setAsyncEventScheduler(() -> {
                    assertNull(Job.getJobManager().currentRule());
                    delivered.set(true);
                });
                throw failure;
            });
            fail("The mutation failure must escape");
        }
        catch (IllegalStateException actual) { assertSame(failure, actual); }
        assertTrue("An unfinished important operation can prevent project shutdown", scheduled.get().isFinished());
        assertTrue(delivered.get());
        assertNull(Job.getJobManager().currentRule());
        verify(manager, never()).disableAutoWrapping();
        verify(manager, never()).disableImplicitWaiting();
        verify(manager, never()).implicitDerivedDataWait(any());
    }

    @Test
    public void failedSchedulingCannotEnterTheMutation() throws Exception
    {
        var manager = mock(IDerivedDataManager.class);
        var mutated = new AtomicBoolean();
        var failure = new IllegalStateException("project stopped");
        when(manager.scheduleOperation(any(), any(), eq(true), any())).thenThrow(failure);
        try
        {
            WorkspaceModelWrite.run(ResourcesPlugin.getWorkspace(), manager, "test refused write", () -> {
                mutated.set(true);
                return null;
            });
            fail("The scheduling failure must escape");
        }
        catch (IllegalStateException actual) { assertSame(failure, actual); }
        assertFalse(mutated.get());
        assertNull(Job.getJobManager().currentRule());
    }

    // === the bounded wait for the root rule (#1352) ===

    @Test
    public void aRootRuleHeldPastTheBoundWritesNothingAndStillFinishesTheOperation() throws Exception
    {
        var workspace = ResourcesPlugin.getWorkspace();
        var manager = mock(IDerivedDataManager.class);
        var scheduled = new AtomicReference<WrappingOperation>();
        when(manager.scheduleOperation(any(), any(), eq(true), any())).thenAnswer(call -> {
            scheduled.set(call.getArgument(0));
            return null;
        });
        var holding = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        Job holder = Job.create("Test build holding the workspace", monitor -> { //$NON-NLS-1$
            holding.countDown();
            try
            {
                release.await(30, TimeUnit.SECONDS);
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
            }
            return Status.OK_STATUS;
        });
        holder.setRule(workspace.getRoot());
        holder.setSystem(true);
        holder.schedule();
        var wrote = new AtomicBoolean();
        // The bound has passed: the wait gives up whenever it looks, and the holder never lets go before.
        var gate = WriteStartGate.of(() -> true, () -> true, 5_000L);
        try
        {
            assertTrue(holding.await(30, TimeUnit.SECONDS));
            WorkspaceModelWrite.run(workspace, manager, "adopt_metadata_object", () -> { //$NON-NLS-1$
                wrote.set(true);
                return null;
            }, committed -> { }, gate);
            fail("A write that never got the rule must refuse");
        }
        catch (IllegalStateException refusal)
        {
            assertTrue(refusal.getMessage(), refusal.getMessage().startsWith(
                "EDT did not start adopt_metadata_object: the workspace lock on the workspace was not free within 5 s; ")); //$NON-NLS-1$
            assertTrue(refusal.getMessage(), refusal.getMessage().contains("Test build holding the workspace")); //$NON-NLS-1$
            assertTrue(refusal.getMessage(), refusal.getMessage().contains(
                com.ditrix.edt.mcp.server.protocol.McpConstants.NOTHING_RAN_RETRY_IS_SAFE));
        }
        finally
        {
            release.countDown();
            holder.join(30_000L, new NullProgressMonitor());
        }
        assertFalse("the write that gave up never runs after the rule is released", wrote.get());
        assertFalse(gate.enter());
        assertTrue("the derived-data operation is finished on the refusal too", scheduled.get().isFinished());
        assertNull(Job.getJobManager().currentRule());
        // The rule is free now: the same write goes through.
        assertEquals("done", WorkspaceModelWrite.run(workspace, manager, "adopt_metadata_object", () -> "done")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void aBoundThatPassesAsTheRootRuleIsGrantedWritesNothing() throws Exception
    {
        var manager = mock(IDerivedDataManager.class);
        var wrote = new AtomicBoolean();
        try
        {
            WorkspaceModelWrite.run(ResourcesPlugin.getWorkspace(), manager, "clone_metadata_object", () -> { //$NON-NLS-1$
                wrote.set(true);
                return null;
            }, committed -> { }, WriteStartGate.of(() -> true, () -> true, 5_000L));
            fail("An expired gate admits nothing");
        }
        catch (IllegalStateException refusal)
        {
            assertTrue(refusal.getMessage(), refusal.getMessage().contains("did not start clone_metadata_object")); //$NON-NLS-1$
        }
        assertFalse(wrote.get());
    }

    @Test
    public void aLaterWriteThatGivesUpDoesNotClaimNothingRan()
    {
        // adopt_metadata_object writes a form and its dependencies one by one (#1352).
        var scope = new WriteScope();
        scope.setPrecededByCommit();
        String[] message = new String[1];
        WriteScope.runWithScope(scope, () -> {
            try
            {
                WorkspaceModelWrite.run(ResourcesPlugin.getWorkspace(), mock(IDerivedDataManager.class),
                    "adopt_metadata_object", () -> null, committed -> { }, //$NON-NLS-1$
                    WriteStartGate.of(() -> true, () -> true, 5_000L));
            }
            catch (IllegalStateException refusal)
            {
                message[0] = refusal.getMessage();
            }
            catch (Exception e)
            {
                throw new IllegalStateException(e);
            }
        });
        assertTrue(message[0], message[0].contains("An earlier write of this call had already committed")); //$NON-NLS-1$
        assertFalse(message[0], message[0].contains("Nothing ran")); //$NON-NLS-1$
        assertFalse(message[0], message[0].contains("Retrying is safe")); //$NON-NLS-1$
    }
}
