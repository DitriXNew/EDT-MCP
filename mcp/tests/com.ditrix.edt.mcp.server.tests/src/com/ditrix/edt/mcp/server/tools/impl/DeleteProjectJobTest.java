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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CountDownLatch;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.runtime.ICoreRunnable;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.base.OperationJob;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.CancellationOutcome;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.Status;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** A confirmed delete_project runs as a job (#1080): the answers, the point of no return and the project hold. */
public class DeleteProjectJobTest
{
    private static final String PROJECT = "Project"; //$NON-NLS-1$

    @Rule
    public final TemporaryFolder temporary = new TemporaryFolder();

    private final BackgroundJobs jobs = new BackgroundJobs(10, 2);
    private final IProject project = mock(IProject.class);
    private final IWorkspace workspace = mock(IWorkspace.class);
    private final IWorkspaceRoot root = mock(IWorkspaceRoot.class);
    private final CountDownLatch waitingForRule = new CountDownLatch(1);
    private final CountDownLatch rule = new CountDownLatch(1);
    private final CountDownLatch deleting = new CountDownLatch(1);
    private final CountDownLatch deleted = new CountDownLatch(1);
    private volatile IPath folder;

    @Before
    public void workspaceRule() throws Exception
    {
        Path workspaceFolder = temporary.newFolder("workspace").toPath(); //$NON-NLS-1$
        folder = path(temporary.newFolder("workspace", PROJECT).toPath()); //$NON-NLS-1$
        when(project.getName()).thenReturn(PROJECT);
        when(project.getWorkspace()).thenReturn(workspace);
        when(project.exists()).thenReturn(true);
        when(project.getLocation()).thenAnswer(call -> folder);
        when(workspace.getRoot()).thenReturn(root);
        when(root.getLocation()).thenReturn(path(workspaceFolder));
        // The platform's rule wait: it polls the monitor and gives up when that is cancelled.
        doAnswer(call -> {
            waitingForRule.countDown();
            await(rule);
            IProgressMonitor monitor = call.getArgument(3);
            if (monitor.isCanceled())
            {
                throw new OperationCanceledException();
            }
            ((ICoreRunnable)call.getArgument(0)).run(monitor);
            return null;
        }).when(workspace).run(any(ICoreRunnable.class), same(root), eq(IWorkspace.AVOID_UPDATE),
            any(IProgressMonitor.class));
        doAnswer(call -> {
            deleting.countDown();
            await(deleted);
            return null;
        }).when(project).delete(anyBoolean(), eq(true), any(IProgressMonitor.class));
    }

    @After
    public void close()
    {
        rule.countDown();
        deleted.countDown();
        jobs.close();
    }

    private String delete(int waitSeconds)
    {
        IPath confirmed = folder;
        return DeleteProjectTool.runJob(jobs, PROJECT, true, waitSeconds, steps -> DeleteProjectTool.deleteProject(
            project, PROJECT, true, () -> null, () -> DeleteProjectTool.deleteProjectResources(project, true, false,
                DeleteProjectTool.gate(steps), confirmed)));
    }

    @Test
    public void aDeletionThatEndsInTimeAnswersItsJsonUnchanged()
    {
        rule.countDown();
        deleted.countDown();

        String answer = delete(30);

        assertEquals(DeleteProjectTool.deleteOutcome(PROJECT, true, false, false), answer);
        assertNull(OperationJob.busyRefusal(jobs, DeleteProjectTool.call(PROJECT, true)));
    }

    @Test
    public void aLongDeletionAnswersItsJobIdAndGetJobStatusDeliversTheSameAnswer()
    {
        JsonObject pending = json(delete(0));

        assertTrue(pending.get("success").getAsBoolean()); //$NON-NLS-1$
        assertEquals("running", pending.get("status").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(PROJECT, pending.get("project").getAsString()); //$NON-NLS-1$
        assertFalse("an unfinished deletion is not 'deleted'", pending.has("action")); //$NON-NLS-1$ //$NON-NLS-2$
        String id = pending.get("jobId").getAsString(); //$NON-NLS-1$

        // The project is held: neither a second deletion nor its consent prompt starts.
        assertEquals(id, json(delete(0)).get("blockingJobId").getAsString()); //$NON-NLS-1$
        assertEquals(id, json(OperationJob.busyRefusal(jobs, DeleteProjectTool.call(PROJECT, true)))
            .get("blockingJobId").getAsString()); //$NON-NLS-1$

        rule.countDown();
        deleted.countDown();
        String status = new GetJobStatusTool(jobs).execute(Map.of("jobId", id, "waitSeconds", "30")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(status, status.endsWith(DeleteProjectTool.deleteOutcome(PROJECT, true, false, false)));
    }

    @Test
    public void aCancellationBeforeTheDeletionDeletesNothingAndFreesTheProject() throws Exception
    {
        String id = json(delete(0)).get("jobId").getAsString(); //$NON-NLS-1$
        await(waitingForRule);

        assertEquals(CancellationOutcome.CANCELLED, jobs.cancel(id).getOutcome());
        rule.countDown();

        JobSnapshot cancelled = jobs.await(id, 30_000L);
        assertEquals(Status.CANCELLED, cancelled.getStatus());
        assertTrue(String.valueOf(cancelled.getResult()).contains("it was cancelled before the first change. Nothing ran.")); //$NON-NLS-1$
        // The name stays held until the cancelled worker has unwound.
        awaitFree();
        verify(project, never()).delete(anyBoolean(), anyBoolean(), any(IProgressMonitor.class));
        deleted.countDown();
        assertEquals("deleted", json(delete(30)).get("action").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void aStartedDeletionRefusesTheCancellation()
    {
        rule.countDown();
        String id = json(delete(0)).get("jobId").getAsString(); //$NON-NLS-1$
        await(deleting);

        assertEquals(CancellationOutcome.ALREADY_COMMITTED, jobs.cancel(id).getOutcome());
        deleted.countDown();

        assertEquals(Status.DONE, jobs.await(id, 30_000L).getStatus());
    }

    @Test
    public void aDeletionThatFailsHalfwayFailsTheJobWithItsMarker() throws Exception
    {
        rule.countDown();
        doAnswer(call -> {
            throw new IllegalStateException("half way"); //$NON-NLS-1$
        }).when(project).delete(anyBoolean(), eq(true), any(IProgressMonitor.class));

        JsonObject error = json(delete(30));

        assertFalse(error.get("success").getAsBoolean()); //$NON-NLS-1$
        assertTrue(error.get(ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN).getAsBoolean());
    }

    @Test
    public void aFolderMovedAfterTheConfirmationIsNotDeleted() throws Exception
    {
        String id = json(delete(0)).get("jobId").getAsString(); //$NON-NLS-1$
        await(waitingForRule);
        folder = path(temporary.newFolder("workspace", "Moved").toPath()); //$NON-NLS-1$ //$NON-NLS-2$
        rule.countDown();

        JobSnapshot job = jobs.await(id, 30_000L);

        assertEquals(Status.FAILED, job.getStatus());
        assertTrue(job.getErrorMessage(), job.getErrorMessage().contains("changed after its deletion was confirmed")); //$NON-NLS-1$
        assertNull(job.getErrorMarker());
        verify(project, never()).delete(anyBoolean(), anyBoolean(), any(IProgressMonitor.class));
    }

    private static IPath path(Path folder)
    {
        return IPath.fromOSString(folder.toString());
    }

    private static JsonObject json(String answer)
    {
        return JsonParser.parseString(answer).getAsJsonObject();
    }

    /** Ignores interrupts but keeps the flag, as a rule wait that only polls its monitor. */
    private static void await(CountDownLatch latch)
    {
        boolean interrupted = false;
        while (latch.getCount() != 0)
        {
            try
            {
                latch.await();
            }
            catch (InterruptedException e)
            {
                interrupted = true;
            }
        }
        if (interrupted)
        {
            Thread.currentThread().interrupt();
        }
    }

    @Test
    public void aReleaseThatOutlivesTheAnswerKeepsTheNameUntilEdtHasReleasedIt() throws Exception
    {
        java.util.concurrent.atomic.AtomicBoolean released = new java.util.concurrent.atomic.AtomicBoolean();
        String answer = DeleteProjectTool.runJob(jobs, PROJECT, true, 30, steps -> {
            assertTrue(steps.commit("deleting")); //$NON-NLS-1$
            DeleteProjectTool.awaitLateRelease(PROJECT, 30_000L, () -> {
                pause();
                return released.get();
            });
            return DeleteProjectTool.deleteOutcome(PROJECT, true, false, true);
        });
        assertEquals("releasing", json(answer).get("state").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        String refusal = OperationJob.busyRefusal(jobs, DeleteProjectTool.call(PROJECT, true));
        assertTrue(refusal, refusal != null && refusal.contains("still runs and keeps what the job held")); //$NON-NLS-1$

        released.set(true);
        awaitFree();
    }

    @Test
    public void aReleaseThatNeverComesFreesTheNameAfterItsLimit() throws Exception
    {
        DeleteProjectTool.runJob(jobs, PROJECT, true, 30, steps -> {
            DeleteProjectTool.awaitLateRelease(PROJECT, 100L, () -> {
                pause();
                return false;
            });
            return DeleteProjectTool.deleteOutcome(PROJECT, true, false, true);
        });
        awaitFree();
    }

    private void awaitFree() throws InterruptedException
    {
        long end = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(30);
        while (OperationJob.busyRefusal(jobs, DeleteProjectTool.call(PROJECT, true)) != null)
        {
            assertTrue("the name was never released", System.nanoTime() < end); //$NON-NLS-1$
            Thread.sleep(10);
        }
    }

    private static void pause()
    {
        try
        {
            Thread.sleep(10);
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
        }
    }
}
