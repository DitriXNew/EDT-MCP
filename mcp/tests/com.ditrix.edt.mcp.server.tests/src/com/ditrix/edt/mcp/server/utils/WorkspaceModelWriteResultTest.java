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

import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.derived.IDerivedDataManager;
import com._1c.g5.v8.derived.operations.WrappingOperation;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.core.platform.IDerivedDataManagerProvider;
import com._1c.g5.v8.dt.core.platform.IDtProject;

/** Uses the real native finish runnable; no workbench or EDT process is needed. */
public class WorkspaceModelWriteResultTest
{
    private static final class Fixture
    {
        final IWorkspace workspace = mock(IWorkspace.class);
        final IDerivedDataManager manager = mock(IDerivedDataManager.class);
        final AtomicReference<WrappingOperation> operation = new AtomicReference<>();

        Runnable onEntry = () -> { };

        Fixture(boolean workspaceFailure) throws Exception
        {
            when(manager.scheduleOperation(any(), any(), eq(true), any())).thenAnswer(call -> {
                operation.set(call.getArgument(0));
                return null;
            });
            doAnswer(call -> {
                onEntry.run();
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

    private static final class Binding
    {
        final EdtAccess.Projects projects = mock(EdtAccess.Projects.class);
        final IBmModelManager models = mock(IBmModelManager.class);
        final IDerivedDataManagerProvider provider = mock(IDerivedDataManagerProvider.class);
        final IBmModel model = mock(IBmModel.class);
        final IDtProject project = mock(IDtProject.class);

        Binding(IDerivedDataManager manager)
        {
            when(projects.getBmModelManager()).thenReturn(models);
            when(projects.getDerivedDataManagerProvider()).thenReturn(provider);
            when(models.getDtProject(model)).thenReturn(project);
            when(models.getModel(project)).thenReturn(model);
            when(provider.get(project)).thenReturn(manager);
        }

        void assertRefused(Fixture fixture)
        {
            var failure = assertThrows(IllegalStateException.class, () -> WorkspaceModelWrite.run(
                fixture.workspace, model, "clone", () -> {
                    fail("A stale model or operation must never enter the mutation");
                    return "committed";
                }, result -> fail("A refusal cannot publish a result"), () -> projects));
            assertTrue(failure instanceof Refusals.Marker);
            assertEquals("Derived-data services are unavailable. Wait for the project to finish loading "
                + "and retry clone. Nothing was changed.", failure.getMessage());
        }
    }

    @Test
    public void stableModelAndManagerCommitExactlyOnce() throws Exception
    {
        Fixture fixture = new Fixture(false);
        Binding binding = new Binding(fixture.manager);
        AtomicReference<String> captured = new AtomicReference<>();
        String result = WorkspaceModelWrite.run(fixture.workspace, binding.model, "clone", () -> "ok",
            value -> assertTrue(captured.compareAndSet(null, value)), () -> binding.projects);
        assertEquals("ok", result);
        assertEquals(result, captured.get());
        assertTrue(fixture.operation.get().isFinished());
    }

    @Test
    public void unavailableManagerKeepsTheOriginalRefusal() throws Exception
    {
        Fixture fixture = new Fixture(false);
        Binding binding = new Binding(null);
        binding.assertRefused(fixture);
        verifyNoMoreInteractions(fixture.workspace, fixture.manager);
    }

    @Test
    public void staleModelRefusesBeforeScheduling() throws Exception
    {
        Fixture fixture = new Fixture(false);
        Binding binding = new Binding(fixture.manager);
        IBmModel replacement = mock(IBmModel.class);
        when(binding.models.getModel(binding.project)).thenReturn(replacement);
        binding.assertRefused(fixture);
        verifyNoMoreInteractions(fixture.workspace, fixture.manager);
    }

    @Test
    public void reloadWhileWaitingForRootRuleRefusesAndFinishesOriginalOperation() throws Exception
    {
        for (boolean replaceModel : new boolean[] {true, false})
        {
            Fixture fixture = new Fixture(false);
            Binding binding = new Binding(fixture.manager);
            IBmModel replacementModel = mock(IBmModel.class);
            IDerivedDataManager replacementManager = mock(IDerivedDataManager.class);
            fixture.onEntry = () -> {
                if (replaceModel)
                {
                    when(binding.models.getModel(binding.project)).thenReturn(replacementModel);
                }
                else
                {
                    when(binding.provider.get(binding.project)).thenReturn(replacementManager);
                }
            };
            binding.assertRefused(fixture);
            assertTrue(fixture.operation.get().isFinished());
            verifyNoMoreInteractions(replacementManager);
        }
    }
}
