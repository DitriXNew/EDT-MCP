/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.Test;

import com.ditrix.edt.mcp.server.execution.ActiveToolCall;
import com.ditrix.edt.mcp.server.execution.ToolCallResponder;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.Status;

/** A client cancellation of the call that waits for its own job cancels that job (#1370). */
public class BackgroundJobPollingCancellationTest
{
    private static final long BUDGET_MS = 30_000L;

    private static ActiveToolCall call()
    {
        return new ActiveToolCall(mock(ToolCallResponder.class), "search_in_code", 1, null); //$NON-NLS-1$
    }

    /** Work that runs until its worker is interrupted, which only a cancellation does. */
    private static BackgroundJobs.JobWork untilInterrupted(CountDownLatch started, Runnable onStart)
    {
        return progress -> {
            started.countDown();
            onStart.run();
            new CountDownLatch(1).await();
            return "unreachable"; //$NON-NLS-1$
        };
    }

    @Test
    public void aCancellationDuringTheWaitCancelsTheJobAndLeavesNoInterrupt() throws Exception
    {
        try (BackgroundJobs jobs = new BackgroundJobs(4, 2))
        {
            ActiveToolCall call = call();
            CountDownLatch started = new CountDownLatch(1);
            // The dispatcher's cancellation, selected from the job's own thread: before or during the wait.
            JobSnapshot job = jobs.start("search_in_code", BUDGET_MS, "Scanning", //$NON-NLS-1$ //$NON-NLS-2$
                untilInterrupted(started, () -> call.select(ActiveToolCall.Outcome.CANCELLED, null)));

            BackgroundJobPolling.awaitFor(jobs, job.getId(), 25, call, false);

            assertFalse("the watch's wake-up must not leak into the caller", Thread.currentThread().isInterrupted()); //$NON-NLS-1$
            JobSnapshot end = jobs.await(job.getId(), BUDGET_MS);
            assertEquals("the job is cancelled, as cancel_job would", Status.CANCELLED, end.getStatus()); //$NON-NLS-1$
        }
    }

    @Test
    public void aCallCancelledBeforeTheWaitCancelsItsJobAtOnce() throws Exception
    {
        try (BackgroundJobs jobs = new BackgroundJobs(4, 2))
        {
            CountDownLatch started = new CountDownLatch(1);
            JobSnapshot job = jobs.start("search_in_code", BUDGET_MS, "Scanning", untilInterrupted(started, () -> { })); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(started.await(BUDGET_MS, TimeUnit.MILLISECONDS));
            ActiveToolCall call = call();
            call.select(ActiveToolCall.Outcome.CANCELLED, null);

            BackgroundJobPolling.awaitFor(jobs, job.getId(), 25, call, false);

            assertFalse(Thread.currentThread().isInterrupted());
            assertEquals(Status.CANCELLED, jobs.await(job.getId(), BUDGET_MS).getStatus());
        }
    }

    @Test
    public void anotherEndOfTheCallOrAnEndAfterTheWaitLeavesTheJobRunning() throws Exception
    {
        try (BackgroundJobs jobs = new BackgroundJobs(4, 2))
        {
            CountDownLatch release = new CountDownLatch(1);
            JobSnapshot job = jobs.start("search_in_code", BUDGET_MS, "Scanning", progress -> { //$NON-NLS-1$ //$NON-NLS-2$
                release.await();
                return "done"; //$NON-NLS-1$
            });
            ActiveToolCall timedOut = call();
            timedOut.select(ActiveToolCall.Outcome.TIMED_OUT, null);
            assertEquals("a transport deadline is not a client cancellation", Status.RUNNING, //$NON-NLS-1$
                BackgroundJobPolling.awaitFor(jobs, job.getId(), 1, timedOut, false).getStatus());

            ActiveToolCall answered = call();
            assertEquals(Status.RUNNING, BackgroundJobPolling.awaitFor(jobs, job.getId(), 1, answered, false).getStatus());
            answered.select(ActiveToolCall.Outcome.CANCELLED, null);
            assertEquals("a cancellation after the wait returned the job id leaves the job to its client", //$NON-NLS-1$
                Status.RUNNING, jobs.get(job.getId()).getStatus());

            release.countDown();
            assertEquals(Status.DONE, jobs.await(job.getId(), BUDGET_MS).getStatus());
        }
    }

    /** The UI thread must not wait for a job: EDT would freeze, and the job may need that thread to end. */
    @Test(timeout = 20_000)
    public void aCallerOnTheUiThreadGetsTheRunningJobWithoutWaiting()
    {
        try (BackgroundJobs jobs = new BackgroundJobs(4, 2))
        {
            CountDownLatch release = new CountDownLatch(1);
            JobSnapshot job = jobs.start("search_in_code", BUDGET_MS, "Scanning", progress -> { //$NON-NLS-1$ //$NON-NLS-2$
                release.await();
                return "done"; //$NON-NLS-1$
            });
            assertEquals(Status.RUNNING, BackgroundJobPolling.poll(jobs, job.getId(), 45, true).getStatus());
            assertEquals(Status.RUNNING, BackgroundJobPolling.awaitFor(jobs, job.getId(), 45, call(), true).getStatus());
            assertEquals(Status.RUNNING, BackgroundJobPolling.awaitFor(jobs, job.getId(), 45, null, true).getStatus());
            release.countDown();
            assertEquals(Status.DONE, BackgroundJobPolling.poll(jobs, job.getId(), 45, false).getStatus());
        }
    }

    @Test
    public void committedWorkIsLeftRunning() throws Exception
    {
        try (BackgroundJobs jobs = new BackgroundJobs(4, 2))
        {
            ActiveToolCall call = call();
            CountDownLatch release = new CountDownLatch(1);
            JobSnapshot job = jobs.start("write_module_source", BUDGET_MS, "Writing", progress -> { //$NON-NLS-1$ //$NON-NLS-2$
                assertTrue(progress.tryCommit());
                call.select(ActiveToolCall.Outcome.CANCELLED, null);
                release.await();
                return "written"; //$NON-NLS-1$
            });

            assertEquals(Status.RUNNING, BackgroundJobPolling.awaitFor(jobs, job.getId(), 25, call, false).getStatus());
            assertFalse(Thread.currentThread().isInterrupted());

            release.countDown();
            assertEquals("handed-over work is never recalled", Status.DONE, //$NON-NLS-1$
                jobs.await(job.getId(), BUDGET_MS).getStatus());
        }
    }

    @Test
    public void aCancelledJobThatUnwindsAtOnceStaysReadable() throws Exception
    {
        AtomicReference<BackgroundJobs> registry = new AtomicReference<>();
        AtomicReference<String> jobId = new AtomicReference<>();
        // The stop's interrupt returns only when the worker has unwound: the cancelling call then sees the job ended.
        try (BackgroundJobs jobs = new BackgroundJobs(4, 1, BUDGET_MS, work -> new Thread(work, "steps-through-a-stop") //$NON-NLS-1$
        {
            @Override
            public void interrupt()
            {
                super.interrupt();
                JobSnapshot stopped = registry.get().await(jobId.get(), BUDGET_MS);
                while (stopped != null && stopped.isSlotHeld())
                {
                    Thread.onSpinWait();
                    stopped = registry.get().get(jobId.get());
                }
            }
        }))
        {
            registry.set(jobs);
            CountDownLatch started = new CountDownLatch(1);
            JobSnapshot job = jobs.start("search_in_code", BUDGET_MS, "Scanning", untilInterrupted(started, () -> { })); //$NON-NLS-1$ //$NON-NLS-2$
            jobId.set(job.getId());
            assertTrue(started.await(BUDGET_MS, TimeUnit.MILLISECONDS));
            ActiveToolCall call = call();
            call.select(ActiveToolCall.Outcome.CANCELLED, null);

            assertEquals("the call sees the job already ended", Status.CANCELLED, //$NON-NLS-1$
                BackgroundJobPolling.awaitFor(jobs, job.getId(), 25, call, false).getStatus());
            BackgroundJobPolling.discardAnsweredBy(jobs, job.getId(), call);

            JobSnapshot kept = jobs.get(job.getId());
            assertNotNull("the client got no answer, so the outcome stays readable", kept); //$NON-NLS-1$
            assertEquals(Status.CANCELLED, kept.getStatus());
        }
    }

    @Test
    public void onlyTheCallsOwnResultForgetsTheJob() throws Exception
    {
        try (BackgroundJobs jobs = new BackgroundJobs(20, 2))
        {
            for (ActiveToolCall.Outcome outcome : ActiveToolCall.Outcome.values())
            {
                JobSnapshot job = jobs.start("search_in_code", BUDGET_MS, "Scanning", progress -> "done"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                assertEquals(Status.DONE, jobs.await(job.getId(), BUDGET_MS).getStatus());
                ActiveToolCall call = call();

                BackgroundJobPolling.discardAnsweredBy(jobs, job.getId(), call);
                assertNotNull("nothing is forgotten before the call has ended", jobs.get(job.getId())); //$NON-NLS-1$
                call.select(outcome, null);

                assertEquals(outcome.name(), outcome != ActiveToolCall.Outcome.RESULT, jobs.get(job.getId()) != null);
            }
        }
    }

    @Test
    public void getJobStatusPollingIgnoresTheCall() throws Exception
    {
        try (BackgroundJobs jobs = new BackgroundJobs(4, 2))
        {
            JobSnapshot job = jobs.start("search_in_code", BUDGET_MS, "Scanning", progress -> "done"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            assertEquals(Status.DONE, BackgroundJobPolling.poll(jobs, job.getId(), 25).getStatus());
        }
    }
}
