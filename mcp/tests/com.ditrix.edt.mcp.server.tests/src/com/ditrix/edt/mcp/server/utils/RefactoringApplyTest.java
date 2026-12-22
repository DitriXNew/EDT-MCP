// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IMarker;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResourceChangeEvent;
import org.eclipse.core.resources.IResourceChangeListener;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.ICoreRunnable;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.Path;
import org.eclipse.core.runtime.Platform;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.IJobChangeEvent;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.core.runtime.jobs.JobChangeAdapter;
import org.eclipse.swt.widgets.Display;
import org.junit.Test;

import com._1c.g5.v8.derived.pipeline.DerivedDataSegmentBucket;
import com._1c.g5.v8.derived.DerivedDataStatus;
import com._1c.g5.v8.derived.IDerivedDataManager;
import com._1c.g5.v8.derived.pipeline.PipelineStatus;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import com.ditrix.edt.mcp.server.protocol.McpConstants;

/** {@link RefactoringApply} keeps EDT from seeing a half-applied refactoring's files. */
public class RefactoringApplyTest
{
    private final IWorkspace workspace = ResourcesPlugin.getWorkspace();

    @Test
    public void theChangesOfAnApplyAreDeliveredOnlyAfterIt() throws CoreException
    {
        IProject project = workspace.getRoot().getProject("RefactoringApplyTest"); //$NON-NLS-1$
        project.create(null);
        AtomicInteger changedFiles = new AtomicInteger();
        IResourceChangeListener listener = event -> countFiles(event, project, changedFiles);
        try
        {
            project.open(null);
            workspace.addResourceChangeListener(listener, IResourceChangeEvent.POST_CHANGE);
            AtomicInteger seenDuring = new AtomicInteger(-1);

            assertNull(RefactoringApply.run("test_tool", anyProject(), List.of(), () -> { //$NON-NLS-1$
                write(project.getFile("a.txt")); //$NON-NLS-1$
                write(project.getFile("b.txt")); //$NON-NLS-1$
                seenDuring.set(changedFiles.get());
                assertSame(workspace.getRoot(), Job.getJobManager().currentRule());
            }));

            assertEquals("no change is announced while the refactoring runs", 0, seenDuring.get()); //$NON-NLS-1$
            assertEquals(2, changedFiles.get());
            assertNull(Job.getJobManager().currentRule());
        }
        finally
        {
            workspace.removeResourceChangeListener(listener);
            project.delete(true, true, null);
        }
    }

    /** EDT's UI thread waits only its short bound; the refusal names the bound that was used. */
    @Test
    public void theUiThreadWaitsOnlyItsShortBound() throws InterruptedException
    {
        assumeTrue("SWT UI tests require Windows or an available display", //$NON-NLS-1$
            Platform.OS_WIN32.equals(Platform.getOS()) || System.getenv("DISPLAY") != null); //$NON-NLS-1$
        Display current = Display.getCurrent();
        Display own = current == null ? new Display() : null;
        try
        {
            String refusal = refusedWhileHeld(() -> {
                // An interrupt ends the wait at once, so the bound is read, not waited for.
                Thread.currentThread().interrupt();
                return RefactoringApply.run("test_tool", anyProject(), List.of(), () -> { }); //$NON-NLS-1$
            });

            assertTrue(refusal, refusal.contains("not free within " //$NON-NLS-1$
                + BoundedRule.UI_THREAD_RULE_WAIT_MS / 1000L + " s")); //$NON-NLS-1$
        }
        finally
        {
            if (own != null)
            {
                own.dispose();
            }
        }
    }

    @Test
    public void aBusyWorkspaceIsRefusedAndTheApplyNeverRuns() throws InterruptedException
    {
        AtomicBoolean ran = new AtomicBoolean();

        JsonObject refusal = JsonParser.parseString(refusedWhileHeld(() -> RefactoringApply.run(workspace,
            WriteStartGate.within(200L), "test_tool", () -> false, () -> ran.set(true)))).getAsJsonObject(); //$NON-NLS-1$

        assertEquals("workspaceBusy", refusal.get("reason").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(refusal.toString(), refusal.get("busyWith").toString().contains("Test workspace holder")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(ran.get());
    }

    /** Runs {@code apply} while another job holds the workspace root. */
    private String refusedWhileHeld(Supplier<String> apply) throws InterruptedException
    {
        CountDownLatch holding = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Job holder = Job.create("Test workspace holder", monitor -> { //$NON-NLS-1$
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
        holder.schedule();
        try
        {
            assertTrue(holding.await(30, TimeUnit.SECONDS));
            return apply.get();
        }
        finally
        {
            Thread.interrupted();
            release.countDown();
            holder.join(30_000L, new NullProgressMonitor());
        }
    }

    @Test
    public void aFailureOfTheApplyReachesTheCaller()
    {
        IllegalStateException failure = new IllegalStateException("boom"); //$NON-NLS-1$

        assertSame(failure, assertThrows(IllegalStateException.class, () -> RefactoringApply.run("test_tool", anyProject(), List.of(), () -> { //$NON-NLS-1$
            throw failure;
        })));
        assertNull(Job.getJobManager().currentRule());
    }

    /** Eclipse delivers an operation's changes 1.5 s after another thread's nested operation asks for it. */
    @Test
    public void anotherThreadsMarkerDoesNotDeliverTheChangesDuringTheApply() throws CoreException
    {
        AtomicBoolean deliveryAsked = new AtomicBoolean();
        AtomicBoolean deliveryQueued = new AtomicBoolean(true);
        JobChangeAdapter asked = new JobChangeAdapter()
        {
            @Override
            public void scheduled(IJobChangeEvent event)
            {
                if (isEarlyDelivery(event.getJob()))
                {
                    deliveryAsked.set(true);
                }
            }
        };
        Job.getJobManager().addJobChangeListener(asked);
        IProject project = workspace.getRoot().getProject("RefactoringApplyMarkerTest"); //$NON-NLS-1$
        project.create(null);
        AtomicInteger changedFiles = new AtomicInteger();
        IResourceChangeListener listener = event -> countFiles(event, project, changedFiles);
        try
        {
            project.open(null);
            workspace.addResourceChangeListener(listener, IResourceChangeEvent.POST_CHANGE);
            AtomicInteger seenDuring = new AtomicInteger(-1);

            assertNull(RefactoringApply.run("test_tool", anyProject(), List.of(), () -> { //$NON-NLS-1$
                write(project.getFile("a.txt")); //$NON-NLS-1$
                markFromAnotherThread(project);
                // Unless it was cancelled, the job is either still in the job manager or has already delivered.
                deliveryQueued.set(isEarlyDeliveryQueued());
                seenDuring.set(changedFiles.get());
            }));

            assertTrue("the marker asked for an early delivery", deliveryAsked.get()); //$NON-NLS-1$
            assertFalse("the early delivery was cancelled", deliveryQueued.get()); //$NON-NLS-1$
            assertEquals("no change is announced while the refactoring runs", 0, seenDuring.get()); //$NON-NLS-1$
            assertEquals(1, changedFiles.get());
        }
        finally
        {
            Job.getJobManager().removeJobChangeListener(asked);
            workspace.removeResourceChangeListener(listener);
            project.delete(true, true, null);
        }
    }

    /** EDT's import first waits for Eclipse's refresh, which needs the workspace root itself. */
    @Test
    public void anImportThatNeedsTheWorkspaceRootIsWaitedForWithoutHoldingIt()
    {
        AtomicBoolean imported = new AtomicBoolean();
        AtomicBoolean importedBeforeApply = new AtomicBoolean();
        AtomicBoolean scheduled = new AtomicBoolean();
        Job refresh = Job.create("Test refresh", (ICoreRunnable)monitor -> imported.set(true)); //$NON-NLS-1$
        refresh.setRule(workspace.getRoot());

        assertNull(RefactoringApply.run(workspace, WriteStartGate.within(30_000L), "test_tool", () -> { //$NON-NLS-1$
            // First asked under the root, so the job cannot run until the root is released.
            if (scheduled.compareAndSet(false, true))
            {
                refresh.schedule();
            }
            return !imported.get();
        }, () -> importedBeforeApply.set(imported.get())));

        assertTrue(importedBeforeApply.get());
    }

    @Test
    public void aRefreshThatHasNotRunYetIsPending() throws InterruptedException
    {
        Job refresh = new Job("Test refresh") //$NON-NLS-1$
        {
            @Override
            protected IStatus run(IProgressMonitor monitor)
            {
                return Status.OK_STATUS;
            }

            @Override
            public boolean belongsTo(Object family)
            {
                return family == ResourcesPlugin.FAMILY_AUTO_REFRESH;
            }
        };
        refresh.schedule(600_000L);
        try
        {
            assertTrue(ProjectStateChecker.isWorkspaceRefreshPending());
        }
        finally
        {
            refresh.cancel();
            refresh.join();
        }
    }

    @Test
    public void anImportThatDoesNotEndIsRefusedAndTheApplyNeverRuns()
    {
        AtomicBoolean ran = new AtomicBoolean();

        String refusal = RefactoringApply.run(workspace, WriteStartGate.within(200L), "test_tool", () -> true, //$NON-NLS-1$
            () -> ran.set(true));

        assertTrue(refusal, refusal.contains("EDT did not start test_tool: EDT is still importing changed project files.")); //$NON-NLS-1$
        assertTrue(refusal, refusal.contains(McpConstants.NOTHING_RAN_RETRY_IS_SAFE));
        assertFalse(ran.get());
        assertNull(Job.getJobManager().currentRule());
    }

    /** The import shows only under the root: the root is free, so nothing but the gate ends the retries. */
    @Test(timeout = 60_000L)
    public void anImportSeenOnlyUnderTheRootIsRefusedWhenTheGateCloses()
    {
        AtomicBoolean ran = new AtomicBoolean();

        String refusal = RefactoringApply.run(workspace, WriteStartGate.within(200L), "test_tool", //$NON-NLS-1$
            () -> workspace.getRoot().equals(Job.getJobManager().currentRule()), () -> ran.set(true));

        assertTrue(refusal, refusal.contains("EDT is still importing changed project files.")); //$NON-NLS-1$
        assertFalse(ran.get());
    }

    @Test
    public void everyDependentProjectIsInScopeWhateverTheCallerPlanned()
    {
        IProject target = mock(IProject.class);
        IProject planned = mock(IProject.class);
        IProject dependent = mock(IProject.class);

        assertEquals(Set.of(target, dependent),
            RefactoringApply.scope(target, List.of(), project -> List.of(dependent)));
        assertEquals(Set.of(target, planned, dependent),
            RefactoringApply.scope(target, List.of(planned), project -> List.of(dependent)));
        assertEquals(Set.of(target, planned), RefactoringApply.scope(target, List.of(planned), project -> null));
        assertEquals(Set.of(target, planned), RefactoringApply.scope(target, List.of(planned), project -> {
            throw new IllegalStateException("registry is closed"); //$NON-NLS-1$
        }));
    }

    @Test
    public void onlyAPipelineThatHasNotLeftTheImportStageIsImporting()
    {
        assertTrue(importing(DerivedDataSegmentBucket.SYNC, PipelineStatus.READY));
        assertTrue(importing(DerivedDataSegmentBucket.SYNC, PipelineStatus.WAITING_STAGE_PROCCESING_END));
        assertFalse(importing(DerivedDataSegmentBucket.SYNC, PipelineStatus.EMPTY));
        assertFalse(importing(DerivedDataSegmentBucket.AFTER_BUILD, PipelineStatus.READY));
        assertFalse(RefactoringApply.isImporting(null));
    }

    private static boolean importing(DerivedDataSegmentBucket stage, PipelineStatus pipeline)
    {
        DerivedDataStatus status = mock(DerivedDataStatus.class);
        when(status.getActiveStage()).thenReturn(stage);
        when(status.getPipelineStatus()).thenReturn(pipeline);
        IDerivedDataManager manager = mock(IDerivedDataManager.class);
        when(manager.getDerivedDataStatus()).thenReturn(status);
        return RefactoringApply.isImporting(manager);
    }

    private static void markFromAnotherThread(IProject project)
    {
        AtomicReference<Exception> failure = new AtomicReference<>();
        Thread other = new Thread(() -> {
            try
            {
                project.createMarker(IMarker.TASK);
            }
            catch (CoreException e)
            {
                failure.set(e);
            }
        });
        other.start();
        try
        {
            other.join(30_000L);
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
        }
        assertFalse(other.isAlive());
        assertNull(failure.get());
    }

    private static boolean isEarlyDelivery(Job job)
    {
        return RefactoringApply.EARLY_DELIVERY_JOB.equals(job.getClass().getName());
    }

    private static boolean isEarlyDeliveryQueued()
    {
        return Arrays.stream(Job.getJobManager().find(null)).anyMatch(RefactoringApplyTest::isEarlyDelivery);
    }

    private IProject anyProject()
    {
        return workspace.getRoot().getProject("RefactoringApplyTarget"); //$NON-NLS-1$
    }

    private static void write(IFile file)
    {
        try
        {
            file.create(new byte[] { 1 }, true, false, null);
        }
        catch (CoreException e)
        {
            throw new IllegalStateException(e);
        }
    }

    private static void countFiles(IResourceChangeEvent event, IProject project, AtomicInteger changedFiles)
    {
        for (String name : new String[] { "a.txt", "b.txt" }) //$NON-NLS-1$ //$NON-NLS-2$
        {
            if (event.getDelta().findMember(project.getFullPath().append(new Path(name))) != null)
            {
                changedFiles.incrementAndGet();
            }
        }
    }
}
