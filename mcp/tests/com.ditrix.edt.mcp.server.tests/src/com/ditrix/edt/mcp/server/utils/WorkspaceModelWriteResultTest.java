// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.IWorkspaceRunnable;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.jobs.ISchedulingRule;
import org.junit.Test;

import com._1c.g5.v8.derived.IDerivedDataManager;
import com._1c.g5.v8.derived.operations.WrappingOperation;

/** Uses the real native finish runnable; no workbench or EDT process is needed. */
public class WorkspaceModelWriteResultTest
{
    private static final class Fixture
    {
        final IWorkspace workspace = mock(IWorkspace.class);
        final IDerivedDataManager manager = mock(IDerivedDataManager.class);
        final AtomicReference<WrappingOperation> operation = new AtomicReference<>();

        Fixture(boolean workspaceFailure) throws Exception
        {
            when(manager.scheduleOperation(any(), any(), eq(true), any())).thenAnswer(call -> {
                operation.set(call.getArgument(0));
                return null;
            });
            doAnswer(call -> {
                ((IWorkspaceRunnable)call.getArgument(0)).run(null);
                if (workspaceFailure) throw new IllegalStateException("workspace release failed");
                return null;
            }).when(workspace).run(any(IWorkspaceRunnable.class), nullable(ISchedulingRule.class), anyInt(),
                nullable(IProgressMonitor.class));
        }
    }

    @Test
    public void committedInventoryIsCapturedBeforeFinishOrWorkspaceReleaseCanThrow() throws Exception
    {
        for (boolean workspaceFailure : new boolean[] {false, true})
        {
            Fixture fixture = new Fixture(workspaceFailure);
            AtomicReference<String> captured = new AtomicReference<>();
            AtomicReference<String> atCleanup = new AtomicReference<>();
            String inventory = "{\"fqns\":[\"Catalog.A\",\"Role.B\"],\"resources\":[{\"file\":\"A.mdo\"}]}";
            java.util.function.Supplier<String> write = () -> {
                fixture.operation.get().setAsyncEventScheduler(() -> atCleanup.set(captured.get()));
                return inventory;
            };
            if (workspaceFailure)
            {
                var failure = assertThrows(IllegalStateException.class, () -> WorkspaceModelWrite.run(fixture.workspace,
                    fixture.manager, "clone", write, captured::set));
                assertEquals("workspace release failed", failure.getMessage());
            }
            else
            {
                assertEquals(inventory, WorkspaceModelWrite.run(fixture.workspace, fixture.manager, "clone", write,
                    captured::set));
            }
            assertEquals(inventory, captured.get());
            assertEquals(inventory, atCleanup.get());
            assertTrue(fixture.operation.get().isFinished());
        }
    }

    @Test
    public void failedTransactionDoesNotPublishACommittedResult() throws Exception
    {
        Fixture fixture = new Fixture(false);
        AtomicReference<String> captured = new AtomicReference<>();
        assertThrows(IllegalStateException.class, () -> WorkspaceModelWrite.run(fixture.workspace, fixture.manager,
            "clone", () -> { throw new IllegalStateException("rollback"); }, captured::set));
        assertNull(captured.get());
        assertTrue(fixture.operation.get().isFinished());
    }
}
