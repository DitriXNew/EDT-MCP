/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.impl;

import com.ditrix.edt.mcp.server.tools.resync.ResyncRevalidation;

import static org.junit.Assert.*;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.Test;

import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.CleanProjectJobs;

/** resync_to_disk revalidate=true takes the clean_project reservation, so it cannot run on top of a clean job. */
public class ResyncToDiskRevalidateAdmissionTest
{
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
            String warning = ResyncRevalidation.revalidateWarningFrom(CleanProjectTool.revalidationClean(project, 1000));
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
        String warning = ResyncRevalidation.revalidateWarningFrom(pending);
        assertNotNull("a still-running revalidation must not read as finished", warning);
        assertTrue(warning, warning.contains("job-7"));
        assertNull(ResyncRevalidation.revalidateWarningFrom("{\"success\":true,\"projectsCleaned\":1}")); //$NON-NLS-1$
    }

    /**
     * Pins the precondition of the revalidation path: resync_to_disk has no job mode, so its internal clean never
     * runs inside a job that already reserves the project (it would be refused by that reservation).
     */
    @Test
    public void resyncToDiskNeverRunsAsAJob()
    {
        ResyncToDiskTool tool = new ResyncToDiskTool();
        assertFalse(tool.jobModeRequested(java.util.Map.of("projectName", "P", "waitForReadySeconds", "30"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    }
}
