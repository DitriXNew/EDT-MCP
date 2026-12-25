// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.rename;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.jobs.ISchedulingRule;
import org.eclipse.core.runtime.jobs.Job;
import org.junit.After;
import org.junit.Test;

import com._1c.g5.v8.dt.refactoring.core.IRefactoring;
import com.ditrix.edt.mcp.server.host.HostKind;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.BackgroundJobAdmission;
import com.ditrix.edt.mcp.server.utils.BackgroundJobRenderer;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.CancellationOutcome;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.Status;
import com.ditrix.edt.mcp.server.utils.FollowUpBuildProbe;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * A confirmed rename runs as a job (#1080), driven here through the production apply ({@link RenameExecution}) and
 * the production deadline ({@link RenameDeadline}) with a refactoring the test controls.
 */
public class RenameConfirmJobsTest
{
    private static final String PROJECT = "Demo"; //$NON-NLS-1$
    private static final String FQN = "Catalog.Old"; //$NON-NLS-1$
    private static final String NEW_NAME = "New"; //$NON-NLS-1$
    private static final long TIMEOUT_MS = 120_000L;

    private final BackgroundJobs jobs = new BackgroundJobs(10, 2);
    private final AtomicInteger settles = new AtomicInteger();
    private final IRefactoring refactoring = mock(IRefactoring.class);
    /** Every latch a job may wait on, so that a failed assertion never leaves a worker behind. */
    private final CountDownLatch release = new CountDownLatch(1);

    @After
    public void close()
    {
        release.countDown();
        jobs.close();
    }

    @Test
    public void aRenameThatEndsInTimeAnswersItsReportUnchanged() throws Exception
    {
        String answer = confirm(30, () -> null);

        assertTrue(answer, answer.startsWith(RenameReports.EXECUTED_PREFIX));
        assertFalse("no job wording in an inline answer: " + answer, answer.contains("jobId")); //$NON-NLS-1$ //$NON-NLS-2$
        verify(refactoring).perform();
        assertEquals(1, settles.get());
        assertNull("the project is free again", BackgroundJobAdmission.activeProjectJob(jobs, PROJECT)); //$NON-NLS-1$
    }

    @Test
    public void edtAppliesTheRenameUnderTheWorkspaceRoot() throws Exception
    {
        AtomicReference<ISchedulingRule> held = new AtomicReference<>();
        doAnswer(invocation -> {
            held.set(Job.getJobManager().currentRule());
            return null;
        }).when(refactoring).perform();

        String answer = confirm(30, () -> null);

        assertTrue(answer, answer.startsWith(RenameReports.EXECUTED_PREFIX));
        assertEquals(ResourcesPlugin.getWorkspace().getRoot(), held.get());
    }

    @Test
    public void aLongRenameAnswersItsJobIdHoldsTheProjectAndDeliversTheSameReport() throws Exception
    {
        CountDownLatch checking = new CountDownLatch(1);
        String pending = confirm(0, () -> {
            checking.countDown();
            await(release);
            return null;
        });

        assertTrue(pending, pending.startsWith("**Pending:**")); //$NON-NLS-1$
        assertTrue(pending, pending.contains("Nothing is renamed yet")); //$NON-NLS-1$
        String id = jobId(pending);
        await(checking);

        JsonObject second = error(confirm(0, () -> null));
        assertEquals(id, second.get("blockingJobId").getAsString()); //$NON-NLS-1$
        assertFalse(second.has(ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN));
        assertEquals("the refused rename did not even settle", 1, settles.get()); //$NON-NLS-1$

        release.countDown();
        JobSnapshot done = jobs.await(id, 30_000L);
        assertEquals(Status.DONE, done.getStatus());
        assertEquals("the polled result is the report the inline answer would be", confirm(30, () -> null), //$NON-NLS-1$
            done.getResult());
    }

    @Test
    public void aCancellationDuringTheLastCheckStopsTheRenameAndKeepsTheProjectUntilEdtIsDone() throws Exception
    {
        CountDownLatch checking = new CountDownLatch(1);
        String id = jobId(confirm(0, () -> {
            checking.countDown();
            await(release);
            return null;
        }));
        await(checking);

        assertEquals(CancellationOutcome.CANCELLED, jobs.cancel(id).getOutcome());
        JobSnapshot cancelled = jobs.await(id, 30_000L);
        assertEquals(Status.CANCELLED, cancelled.getStatus());
        assertTrue(BackgroundJobRenderer.render(cancelled).contains("before the first change. Nothing ran.")); //$NON-NLS-1$
        assertEquals("EDT still runs the check, so the project stays held", id, //$NON-NLS-1$
            BackgroundJobAdmission.activeProjectJob(jobs, PROJECT).getId());

        release.countDown();
        awaitProjectFree();
        verify(refactoring, never()).perform();
    }

    /** No deadline closes here, so the job's refusal alone must keep the cascade from starting. */
    @Test
    public void aRefusedCommitAloneKeepsTheCascadeFromStarting() throws Exception
    {
        stubRefactoring();
        RenameProgress refused = new RenameProgress();
        refused.admitApplyWith(() -> false);

        JsonObject error = error(perform(refused, () -> null));

        assertTrue(error.toString(), error.get("error").getAsString() //$NON-NLS-1$
            .endsWith(com.ditrix.edt.mcp.server.protocol.McpConstants.NOTHING_RAN_RETRY_IS_SAFE));
        verify(refactoring, never()).perform();

        RenameProgress admitted = new RenameProgress();
        admitted.admitApplyWith(() -> true);
        perform(admitted, () -> null);
        verify(refactoring).perform();
    }

    @Test
    public void aStartedRenameIsNotCancellableAndReportsItsOutcome() throws Exception
    {
        CountDownLatch performing = new CountDownLatch(1);
        doAnswer(call -> {
            performing.countDown();
            await(release);
            return null;
        }).when(refactoring).perform();
        String id = jobId(confirm(0, () -> null));
        await(performing);

        assertEquals(CancellationOutcome.ALREADY_COMMITTED, jobs.cancel(id).getOutcome());
        JobSnapshot running = jobs.get(id);
        assertTrue(running.isCommitted());
        assertTrue(BackgroundJobRenderer.render(running).contains("from here it cannot be cancelled")); //$NON-NLS-1$

        release.countDown();
        JobSnapshot done = jobs.await(id, 30_000L);
        assertEquals(Status.DONE, done.getStatus());
        assertTrue(String.valueOf(done.getResult()).startsWith(RenameReports.EXECUTED_PREFIX));
    }

    @Test
    public void aRenameLostHalfwayNeverSaysNothingWasRenamed() throws Exception
    {
        doThrow(new NoClassDefFoundError("half way")).when(refactoring).perform(); //$NON-NLS-1$

        String answer = confirm(30, () -> null);

        JsonObject error = error(answer);
        assertTrue(answer, error.get(ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN).getAsBoolean());
        assertFalse(answer, answer.contains("Nothing")); //$NON-NLS-1$
        awaitProjectFree();
    }

    @Test
    public void aSettleRefusalIsTheAnswerAndNothingRuns() throws Exception
    {
        RenameConfirmJobs confirms = new RenameConfirmJobs((project, timeout) -> "still building", jobs, name -> null); //$NON-NLS-1$

        JsonObject error = error(confirms.submit(PROJECT, FQN, NEW_NAME, TIMEOUT_MS, 30, (commit, slot) -> {
            throw new AssertionError("renamed a building project"); //$NON-NLS-1$
        }));

        assertEquals("still building", error.get("error").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(error.has(ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN));
    }

    @Test
    public void anUnknownProjectIsRefusedInTheCallWithoutAJob()
    {
        RenameConfirmJobs confirms = new RenameConfirmJobs((project, timeout) -> {
            throw new AssertionError("settled an unknown project"); //$NON-NLS-1$
        }, jobs, name -> "Project not found: " + name); //$NON-NLS-1$

        JsonObject error = error(confirms.submit(PROJECT, FQN, NEW_NAME, TIMEOUT_MS, 0, (commit, slot) -> null));

        assertEquals("Project not found: " + PROJECT, error.get("error").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(jobs.running().isEmpty());
    }

    /** #1617: the pre-flight has built, so the call owes a follow-up although its rename never starts. */
    @Test
    public void aCancellationDuringTheSettleIsStillFollowedByABuild() throws Exception
    {
        CountDownLatch settling = new CountDownLatch(1);
        AtomicInteger applied = new AtomicInteger();
        RenameConfirmJobs confirms = new RenameConfirmJobs((project, timeout) -> {
            settling.countDown();
            await(release);
            return null;
        }, jobs, name -> null);
        try (FollowUpBuildProbe followUp = new FollowUpBuildProbe())
        {
            String id = jobId(confirms.submit(PROJECT, FQN, NEW_NAME, TIMEOUT_MS, 0, (commit, slot) -> {
                applied.incrementAndGet();
                return null;
            }));
            await(settling);
            followUp.assertNone("the pre-flight still runs"); //$NON-NLS-1$

            assertEquals(CancellationOutcome.CANCELLED, jobs.cancel(id).getOutcome());
            release.countDown();

            followUp.awaitOne();
            assertEquals(0, applied.get());
        }
    }

    /** The report waits for the validation, so the follow-up build must be pending by then, and not before. */
    @Test
    public void theFollowUpBuildComesAfterTheCascadeAndBeforeTheReport() throws Exception
    {
        RenameConfirmJobs confirms = new RenameConfirmJobs((project, timeout) -> null, jobs, name -> null);
        try (FollowUpBuildProbe followUp = new FollowUpBuildProbe())
        {
            String answer = confirms.submit(PROJECT, FQN, NEW_NAME, TIMEOUT_MS, 30, (commit, slot) -> {
                Runnable cascadeEnded = slot.get();
                followUp.assertNone("the cascade still runs"); //$NON-NLS-1$
                cascadeEnded.run();
                followUp.awaitOne();
                return "reported"; //$NON-NLS-1$
            });

            assertEquals("reported", answer); //$NON-NLS-1$
            followUp.awaitOne();
        }
    }

    /** The confirm as production runs it, with {@code lastCheck} as the plan's last guard before the apply. */
    private String confirm(int waitSeconds, Supplier<String> lastCheck)
    {
        stubRefactoring();
        RenameConfirmJobs confirms = new RenameConfirmJobs((project, timeout) -> {
            settles.incrementAndGet();
            return null;
        }, jobs, name -> null);
        return confirms.submit(PROJECT, FQN, NEW_NAME, TIMEOUT_MS, waitSeconds,
            (commit, slot) -> RenameDeadline.runRenameBounded(FQN, NEW_NAME, true, TIMEOUT_MS, (progress, monitor) -> {
                progress.admitApplyWith(commit);
                return perform(progress, lastCheck);
            }, slot.get()));
    }

    private void stubRefactoring()
    {
        when(refactoring.getItems()).thenReturn(List.of());
        when(refactoring.getTitle()).thenReturn("Rename"); //$NON-NLS-1$
    }

    /** Headless consent, so that no dialog is asked; the property is read on every decision. */
    private String perform(RenameProgress progress, Supplier<String> lastCheck)
    {
        String property = "eclipse.application"; //$NON-NLS-1$
        String original = System.setProperty(property, HostKind.APPLICATION_ID);
        Supplier<String> restoring = () -> {
            restore(property, original);
            return lastCheck.get();
        };
        try
        {
            return new RenameExecution(new MetadataRenameService(RenameTextPolicy.DEFAULT, ignored -> null)).performRename(null, FQN,
                NEW_NAME, new RenameRun(true, DisableRequest.parse(null), null, 0, progress),
                new RenameExecution.ApplyPlan(List.of(refactoring), "metadata object", List.of(), restoring)); //$NON-NLS-1$
        }
        finally
        {
            restore(property, original);
        }
    }

    private static void restore(String property, String original)
    {
        if (original == null)
        {
            System.clearProperty(property);
        }
        else
        {
            System.setProperty(property, original);
        }
    }

    private void awaitProjectFree() throws InterruptedException
    {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (BackgroundJobAdmission.activeProjectJob(jobs, PROJECT) != null)
        {
            assertTrue("the project was never released", System.nanoTime() < end); //$NON-NLS-1$
            Thread.sleep(10);
        }
    }

    private static JsonObject error(String answer)
    {
        assertTrue(answer, ToolResult.isErrorPayload(answer));
        return JsonParser.parseString(answer).getAsJsonObject();
    }

    private static String jobId(String answer)
    {
        Matcher matcher = Pattern.compile("(?m)^\\| jobId \\| ([^|]+) \\|\\s*$").matcher(answer); //$NON-NLS-1$
        assertTrue("Missing jobId: " + answer, matcher.find()); //$NON-NLS-1$
        return matcher.group(1).trim();
    }

    /** Ignores interrupts, as EDT's own work does. */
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
}
