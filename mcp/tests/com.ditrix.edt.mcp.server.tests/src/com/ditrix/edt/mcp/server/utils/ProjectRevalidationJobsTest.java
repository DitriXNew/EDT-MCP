// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

import java.lang.reflect.Field;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import org.junit.Test;

import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.Status;
import com.ditrix.edt.mcp.server.utils.ProjectRevalidationJobs.Submission;

/** Terminal status is pollable before the owner releases its slot; admission must wait for both. */
public class ProjectRevalidationJobsTest
{
    @Test
    public void doneOwnerKeepsProjectAndRecordUntilSlotRelease() throws Exception
    {
        assertAdmissionUntilSlotRelease(false);
    }

    @Test
    public void failedOwnerKeepsProjectAndRecordUntilSlotRelease() throws Exception
    {
        assertAdmissionUntilSlotRelease(true);
    }

    private static void assertAdmissionUntilSlotRelease(boolean failWork) throws Exception
    {
        CountDownLatch finishWork = new CountDownLatch(1);
        CountDownLatch published = new CountDownLatch(1);
        CountDownLatch releaseWorker = new CountDownLatch(1);
        try (BackgroundJobs jobs = new BackgroundJobs(1, 2))
        {
            try
            {
                ProjectRevalidationJobs admission = new ProjectRevalidationJobs(jobs);
                Submission first = admission.start("Test", progress -> { //$NON-NLS-1$
                    assertTrue(finishWork.await(5, TimeUnit.SECONDS));
                    if (failWork)
                    {
                        throw new IllegalStateException("retained failure"); //$NON-NLS-1$
                    }
                    return "retained result"; //$NON-NLS-1$
                });
                assertTrue(first.admitted());
                String id = first.job().getId();
                Future<?> worker = holdAfterTerminalStatus(jobs, id, published, releaseWorker);
                finishWork.countDown();
                assertTrue(published.await(5, TimeUnit.SECONDS));

                JobSnapshot terminal = jobs.get(id);
                assertEquals(failWork ? Status.FAILED : Status.DONE, terminal.getStatus());
                assertFalse(worker.isDone());
                Submission duplicate = admission.start("Test", progress -> "must not run"); //$NON-NLS-1$ //$NON-NLS-2$
                assertFalse("terminal status must not release the project", duplicate.admitted()); //$NON-NLS-1$
                assertEquals(id, duplicate.job().getId());
                assertTrue(terminal.isClaimed());
                assertThrows("a claimed terminal record must not be evicted", RejectedExecutionException.class, //$NON-NLS-1$
                    () -> admission.start("Other", progress -> "must not run")); //$NON-NLS-1$ //$NON-NLS-2$
                assertEquals(id, jobs.get(id).getId());
                if (failWork)
                {
                    assertEquals("retained failure", terminal.getErrorMessage()); //$NON-NLS-1$
                }
                else
                {
                    assertEquals("retained result", terminal.getResult()); //$NON-NLS-1$
                }

                releaseWorker.countDown();
                // Future completion follows the callable's slot-release finally, unlike status publication.
                worker.get(5, TimeUnit.SECONDS);
                assertFalse(jobs.get(id).isClaimed());
                Submission retry = admission.start("Test", progress -> "retry result"); //$NON-NLS-1$ //$NON-NLS-2$
                assertTrue(retry.admitted());
                assertNotEquals(id, retry.job().getId());
                JobSnapshot done = jobs.await(retry.job().getId(), 5000);
                assertEquals(Status.DONE, done.getStatus());
                assertEquals("retry result", done.getResult()); //$NON-NLS-1$
            }
            finally
            {
                finishWork.countDown();
                releaseWorker.countDown();
            }
        }
    }

    private static Future<?> holdAfterTerminalStatus(BackgroundJobs jobs, String id,
        CountDownLatch published, CountDownLatch releaseWorker) throws Exception
    {
        // Intercept the existing deadline cancellation, after DONE/FAILED but before runWork returns.
        // Inspect the hidden record only in tests; no production delay or lifecycle hook is needed.
        Field recordsField = BackgroundJobs.class.getDeclaredField("jobs"); //$NON-NLS-1$
        recordsField.setAccessible(true);
        Object record = ((Map<?, ?>)recordsField.get(jobs)).get(id);
        Field deadlineField = record.getClass().getDeclaredField("deadlineFuture"); //$NON-NLS-1$
        deadlineField.setAccessible(true);
        Field workerField = record.getClass().getDeclaredField("workFuture"); //$NON-NLS-1$
        workerField.setAccessible(true);
        synchronized (record)
        {
            ScheduledFuture<?> realDeadline = (ScheduledFuture<?>)deadlineField.get(record);
            ScheduledFuture<?> heldDeadline = mock(ScheduledFuture.class);
            doAnswer(invocation -> {
                boolean cancelled = realDeadline.cancel(false);
                published.countDown();
                assertTrue(releaseWorker.await(5, TimeUnit.SECONDS));
                return cancelled;
            }).when(heldDeadline).cancel(false);
            deadlineField.set(record, heldDeadline);
            return (Future<?>)workerField.get(record);
        }
    }
}
