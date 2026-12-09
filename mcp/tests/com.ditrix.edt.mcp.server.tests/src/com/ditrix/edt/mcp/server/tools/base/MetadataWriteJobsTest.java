// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.base;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.After;
import org.junit.Test;

import com.ditrix.edt.mcp.server.utils.BackgroundJobs;

/**
 * #582 job mode of a metadata writer: the hand-off check is the job's tryCommit for a writing call only; a preview
 * never commits and stays abandonable; a cancel before the commit wins, after it the job is already committed.
 */
public class MetadataWriteJobsTest
{
    private final BackgroundJobs jobs = new BackgroundJobs(10, 2);

    @After
    public void closeJobs()
    {
        jobs.close();
    }

    /** A reporter that counts tryCommit and can be cancelled or run out of budget. */
    private static final class Reporter implements BackgroundJobs.ProgressReporter
    {
        final AtomicInteger commits = new AtomicInteger();
        volatile boolean cancelled;
        volatile long remaining = Long.MAX_VALUE;
        final AtomicInteger retained = new AtomicInteger();

        @Override
        public Runnable retainSlot()
        {
            retained.incrementAndGet();
            return retained::decrementAndGet;
        }

        @Override
        public void add(String message)
        {
            // not recorded
        }

        @Override
        public boolean tryCommit()
        {
            commits.incrementAndGet();
            return !cancelled;
        }

        @Override
        public boolean isCancellationRequested()
        {
            return cancelled;
        }

        @Override
        public long remainingMillis()
        {
            return remaining;
        }
    }

    @Test
    public void previewInJobModeNeverCommits()
    {
        Reporter reporter = new Reporter();
        AtomicBoolean committed = new AtomicBoolean();
        AbstractMetadataWriteTool.WriteRun run = MetadataWriteJobs.writeRun(1000L, false, reporter, committed);
        assertTrue(run.beforeHandOff().getAsBoolean());
        assertEquals("a preview never calls tryCommit", 0, reporter.commits.get()); //$NON-NLS-1$
        assertFalse(committed.get());
        reporter.cancelled = true;
        assertFalse("a cancelled preview does not go on", run.beforeHandOff().getAsBoolean()); //$NON-NLS-1$
        assertEquals(0, reporter.commits.get());
        assertEquals(1000L, run.readyWaitMs());
    }

    @Test
    public void aConfirmCommitsImmediatelyBeforeTheHandOff()
    {
        Reporter reporter = new Reporter();
        AtomicBoolean committed = new AtomicBoolean();
        AbstractMetadataWriteTool.WriteRun run = MetadataWriteJobs.writeRun(1000L, true, reporter, committed);
        assertTrue(run.beforeHandOff().getAsBoolean());
        assertEquals(1, reporter.commits.get());
        assertTrue(committed.get());
    }

    @Test
    public void aConfirmWhoseCommitLostDoesNotHandOff()
    {
        Reporter reporter = new Reporter();
        reporter.cancelled = true;
        AtomicBoolean committed = new AtomicBoolean();
        assertFalse(MetadataWriteJobs.writeRun(1000L, true, reporter, committed).beforeHandOff().getAsBoolean());
        assertFalse(committed.get());
    }

    @Test
    public void aSpentBudgetCountsAsCancelledForTheWait()
    {
        Reporter reporter = new Reporter();
        AbstractMetadataWriteTool.WriteRun run = MetadataWriteJobs.writeRun(1000L, false, reporter, new AtomicBoolean());
        assertFalse(run.cancelled().getAsBoolean());
        reporter.remaining = 0L;
        assertTrue(run.cancelled().getAsBoolean());
    }

    @Test
    public void aBoundedHandOffRetainsTheJobSlotUntilTheUiWorkEnds()
    {
        Reporter reporter = new Reporter();
        AbstractMetadataWriteTool.WriteRun run = MetadataWriteJobs.writeRun(1000L, true, reporter, new AtomicBoolean());
        Runnable release = run.handOffHold().get();
        assertEquals("the hand-off holds the slot (and the project reservation)", 1, reporter.retained.get()); //$NON-NLS-1$
        release.run();
        assertEquals(0, reporter.retained.get());
    }

    @Test
    public void aSlotRetainedForTheUiWorkKeepsTheProjectReservedAfterTheWorkerReturns() throws Exception
    {
        CountDownLatch uiEnds = new CountDownLatch(1);
        com.ditrix.edt.mcp.server.utils.BackgroundJobAdmission admission =
            new com.ditrix.edt.mcp.server.utils.BackgroundJobAdmission(jobs, "delete_metadata", "accepted"); //$NON-NLS-1$ //$NON-NLS-2$
        BackgroundJobs.JobSnapshot job = admission.startProject("P", null, progress -> { //$NON-NLS-1$
            Runnable release = MetadataWriteJobs.writeRun(0L, true, progress, new AtomicBoolean()).handOffHold().get();
            Thread ui = new Thread(() -> {
                try
                {
                    uiEnds.await();
                }
                catch (InterruptedException e)
                {
                    Thread.currentThread().interrupt();
                }
                release.run();
            });
            ui.start();
            return "bounded wait ended first"; //$NON-NLS-1$
        }).job();
        assertEquals(BackgroundJobs.Status.DONE, jobs.await(job.getId(), 5_000L).getStatus());
        com.ditrix.edt.mcp.server.utils.BackgroundJobAdmission.Submission second =
            admission.startProject("P", null, progress -> "second"); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse("the UI work still runs: the project stays reserved", second.admitted()); //$NON-NLS-1$
        uiEnds.countDown();
        long start = System.nanoTime();
        while (jobs.get(job.getId()).isSlotHeld() && (System.nanoTime() - start) < TimeUnit.SECONDS.toNanos(5))
        {
            Thread.sleep(10L);
        }
        assertTrue("released when the UI work ended", //$NON-NLS-1$
            admission.startProject("P", null, progress -> "third").admitted()); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void aRefusalNamingAHolderThatEndedButKeepsItsSlotDoesNotPointToJobStatus() throws Exception
    {
        com.ditrix.edt.mcp.server.utils.BackgroundJobAdmission admission =
            new com.ditrix.edt.mcp.server.utils.BackgroundJobAdmission(jobs, "delete_metadata", "accepted"); //$NON-NLS-1$ //$NON-NLS-2$
        BackgroundJobs.JobSnapshot job = admission.startProject("P", null, progress -> { //$NON-NLS-1$
            MetadataWriteJobs.writeRun(0L, true, progress, new AtomicBoolean()).handOffHold().get();
            return "bounded wait ended first"; //$NON-NLS-1$
        }).job();
        BackgroundJobs.JobSnapshot ended = jobs.await(job.getId(), 5_000L);
        assertEquals(BackgroundJobs.Status.DONE, ended.getStatus());
        String ending = MetadataWriteJobs.busy("delete_metadata", "project 'P' is held", jobs.get(job.getId())); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(ending, ending.contains("UI work") && !ending.contains("get_job_status")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void theDirectRunNeverWaitsAndAlwaysHandsOff()
    {
        assertEquals(null, AbstractMetadataWriteTool.WriteRun.DIRECT.handOffHold().get());
        assertEquals(0L, AbstractMetadataWriteTool.WriteRun.DIRECT.readyWaitMs());
        assertTrue(AbstractMetadataWriteTool.WriteRun.DIRECT.beforeHandOff().getAsBoolean());
        assertFalse(AbstractMetadataWriteTool.WriteRun.DIRECT.cancelled().getAsBoolean());
    }

    @Test
    public void cancelAfterCommitIsAlreadyCommitted() throws Exception
    {
        CountDownLatch handedOff = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        BackgroundJobs.JobSnapshot job = jobs.start("delete_metadata", 60_000L, "accepted", progress -> { //$NON-NLS-1$ //$NON-NLS-2$
            AbstractMetadataWriteTool.WriteRun run = MetadataWriteJobs.writeRun(1000L, true, progress, new AtomicBoolean());
            boolean go = run.beforeHandOff().getAsBoolean();
            handedOff.countDown();
            release.await();
            return go ? "{\"success\":true}" : "refused"; //$NON-NLS-1$ //$NON-NLS-2$
        });
        assertTrue(handedOff.await(5, TimeUnit.SECONDS));
        assertEquals(BackgroundJobs.CancellationOutcome.ALREADY_COMMITTED, jobs.cancel(job.getId()).getOutcome());
        release.countDown();
        BackgroundJobs.JobSnapshot done = jobs.await(job.getId(), 5_000L);
        assertEquals(BackgroundJobs.Status.DONE, done.getStatus());
        assertEquals("{\"success\":true}", done.getResult()); //$NON-NLS-1$
    }

    @Test
    public void budgetExpiryBeforeCommitFailsRetrySafe() throws Exception
    {
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean handedOff = new AtomicBoolean();
        BackgroundJobs.JobSnapshot job = jobs.startWithTimeoutMessages("delete_metadata", 100L, "accepted", //$NON-NLS-1$ //$NON-NLS-2$
            new BackgroundJobs.TimeoutMessages("before: nothing ran", "after"), progress -> { //$NON-NLS-1$ //$NON-NLS-2$
                release.await(5, TimeUnit.SECONDS);
                AbstractMetadataWriteTool.WriteRun run = MetadataWriteJobs.writeRun(1000L, true, progress,
                    new AtomicBoolean());
                handedOff.set(run.beforeHandOff().getAsBoolean());
                return "late"; //$NON-NLS-1$
            });
        BackgroundJobs.JobSnapshot failed = jobs.await(job.getId(), 5_000L);
        assertEquals(BackgroundJobs.Status.FAILED, failed.getStatus());
        assertEquals("before: nothing ran", failed.getErrorMessage()); //$NON-NLS-1$
        release.countDown();
        long start = System.nanoTime();
        while (jobs.get(job.getId()).isSlotHeld() && (System.nanoTime() - start) < TimeUnit.SECONDS.toNanos(5))
        {
            Thread.sleep(10L);
        }
        assertFalse("the expired job never hands off", handedOff.get()); //$NON-NLS-1$
    }
}
