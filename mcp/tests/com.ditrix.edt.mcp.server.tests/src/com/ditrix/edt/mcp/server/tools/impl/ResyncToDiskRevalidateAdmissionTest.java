/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.*;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.Test;

import com.ditrix.edt.mcp.server.utils.BackgroundJobAdmission;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.Status;
import com.ditrix.edt.mcp.server.utils.CleanProjectJobs;

/**
 * resync_to_disk revalidate=true takes the clean_project reservation, so it cannot run on top of a clean job. Inside
 * its own waitForReadySeconds job (MetadataWriteJobs reserves the project) the clean runs under that reservation.
 */
public class ResyncToDiskRevalidateAdmissionTest
{
    private static final String DONE_JSON = "{\"success\":true,\"projectsCleaned\":1}"; //$NON-NLS-1$

    /** A resync_to_disk job as MetadataWriteJobs starts it: the project reserved, the revalidation run inside. */
    private static JobSnapshot revalidateInsideAResyncJob(BackgroundJobs jobs, String project,
        CleanProjectTool.CleanRunner runner, AtomicReference<Thread> worker)
    {
        String id = new BackgroundJobAdmission(jobs, "resync_to_disk", "resync_to_disk accepted") //$NON-NLS-1$ //$NON-NLS-2$
            .startProject(project, null, progress -> {
                worker.set(Thread.currentThread());
                return String.valueOf(ResyncToDiskTool.runOptionalRevalidation(project, true, true,
                    name -> CleanProjectTool.cleanProject(jobs, runner, name, 60_000, 2_000)));
            }).job().getId();
        return jobs.await(id, 10_000);
    }

    @Test
    public void revalidateInsideTheResyncJobRunsUnderItsReservation()
    {
        // One worker: a clean submitted as a second pool job could never start while the resync job waits for it.
        try (BackgroundJobs jobs = new BackgroundJobs(10, 1))
        {
            AtomicReference<Thread> cleanThread = new AtomicReference<>();
            AtomicInteger commits = new AtomicInteger();
            AtomicReference<Thread> jobThread = new AtomicReference<>();
            JobSnapshot done = revalidateInsideAResyncJob(jobs, "X", (name, timeoutMs, hooks) -> { //$NON-NLS-1$
                cleanThread.set(Thread.currentThread());
                if (hooks.commit().getAsBoolean())
                {
                    commits.incrementAndGet();
                }
                return DONE_JSON;
            }, jobThread);
            assertEquals(Status.DONE, done.getStatus());
            assertEquals("not refused by its own reservation: no warning", "null", done.getResult()); //$NON-NLS-1$ //$NON-NLS-2$
            assertNotNull("the clean ran", cleanThread.get()); //$NON-NLS-1$
            assertSame("inline on the resync job's worker, not a second pool job", jobThread.get(), //$NON-NLS-1$
                cleanThread.get());
            assertEquals("the clean commits through the holder job", 1, commits.get()); //$NON-NLS-1$
            assertTrue(done.getProgress().stream().anyMatch(p -> p.getMessage().contains("inside this job"))); //$NON-NLS-1$
        }
    }

    @Test
    public void anotherCleanJobStillRefusesTheRevalidationInsideTheResyncJob() throws Exception
    {
        try (BackgroundJobs jobs = new BackgroundJobs(10, 2))
        {
            CountDownLatch release = new CountDownLatch(1);
            String other = CleanProjectJobs.admission(jobs, "Y", 60_000).startExclusive("Y", false, progress -> { //$NON-NLS-1$ //$NON-NLS-2$
                release.await(10, TimeUnit.SECONDS);
                return DONE_JSON;
            }).job().getId();
            try
            {
                AtomicInteger runs = new AtomicInteger();
                JobSnapshot done = revalidateInsideAResyncJob(jobs, "X", (name, timeoutMs, hooks) -> { //$NON-NLS-1$
                    runs.incrementAndGet();
                    return DONE_JSON;
                }, new AtomicReference<>());
                String warning = String.valueOf(done.getResult());
                assertTrue(warning, warning.startsWith("Revalidation after resync did not complete: ")); //$NON-NLS-1$
                assertTrue("names the clean that holds the slot: " + warning, warning.contains(other)); //$NON-NLS-1$
                assertEquals("one clean per server", 0, runs.get()); //$NON-NLS-1$
            }
            finally
            {
                release.countDown();
                jobs.await(other, 5000);
            }
        }
    }

    @Test
    public void synchronousRevalidateStillRunsItsCleanAsItsOwnJob()
    {
        try (BackgroundJobs jobs = new BackgroundJobs(10, 2))
        {
            AtomicReference<Thread> cleanThread = new AtomicReference<>();
            assertNull(ResyncToDiskTool.runOptionalRevalidation("X", true, true, //$NON-NLS-1$
                name -> CleanProjectTool.cleanProject(jobs, (n, t, hooks) -> {
                    cleanThread.set(Thread.currentThread());
                    return DONE_JSON;
                }, name, 60_000, 5_000)));
            assertNotSame("no job on the caller: the clean takes the reservation itself, in a job", //$NON-NLS-1$
                Thread.currentThread(), cleanThread.get());
        }
    }

    @Test
    public void revalidateWhileACleanJobHoldsTheProjectIsAWarning() throws Exception
    {
        BackgroundJobs shared = BackgroundJobs.shared();
        CountDownLatch release = new CountDownLatch(1);
        String project = "ResyncRevalidateAdmission"; //$NON-NLS-1$
        String id = CleanProjectJobs.admission(shared, project, 60_000)
            .startExclusive(project, false, progress -> {
                release.await(10, TimeUnit.SECONDS);
                return "{\"success\":true}"; //$NON-NLS-1$
            }).job().getId();
        try
        {
            String warning = ResyncToDiskTool.revalidateWarningFrom(CleanProjectTool.cleanProject(project));
            assertNotNull("a refused revalidation is surfaced, not silently skipped", warning);
            assertTrue(warning, warning.startsWith("Revalidation after resync did not complete: "));
            assertTrue(warning, warning.contains(id));
        }
        finally
        {
            release.countDown();
            shared.await(id, 5000);
        }
    }

    @Test
    public void aPendingCleanAnswerIsAWarningNotASuccess()
    {
        String pending = "{\"success\":true,\"status\":\"running\",\"jobId\":\"job-7\"}"; //$NON-NLS-1$
        String warning = ResyncToDiskTool.revalidateWarningFrom(pending);
        assertNotNull("a still-running revalidation must not read as finished", warning);
        assertTrue(warning, warning.contains("job-7"));
        assertNull(ResyncToDiskTool.revalidateWarningFrom("{\"success\":true,\"projectsCleaned\":1}")); //$NON-NLS-1$
    }
}
