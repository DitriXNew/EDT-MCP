// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.base;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.Test;

import com.ditrix.edt.mcp.server.tools.base.AbstractMetadataWriteTool.WriteJobStage;
import com.ditrix.edt.mcp.server.tools.impl.AdoptMetadataObjectTool;
import com.ditrix.edt.mcp.server.tools.impl.CloneMetadataObjectTool;
import com.ditrix.edt.mcp.server.tools.impl.CreateMetadataTool;
import com.ditrix.edt.mcp.server.tools.impl.DeleteMetadataTool;
import com.ditrix.edt.mcp.server.tools.impl.ModifyMetadataTool;
import com.ditrix.edt.mcp.server.tools.impl.RenameMetadataObjectTool;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.CancellationOutcome;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.WriteReadinessWait;
import com.google.gson.JsonParser;

/**
 * #1080 runs a confirmed delete_metadata as a background job by default. The writers that share its base keep their
 * behaviour: a call without waitForReadySeconds stays synchronous, and their unfinished job keeps the shared answer.
 */
public class MetadataWriteDefaultJobModeTest
{
    private static Map<String, String> confirmed(String readyWait)
    {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("projectName", "TestConfiguration"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("fqn", "Catalog.Products"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("confirm", "true"); //$NON-NLS-1$ //$NON-NLS-2$
        if (readyWait != null)
        {
            params.put(WriteReadinessWait.KEY, readyWait);
        }
        return params;
    }

    private static List<AbstractMetadataWriteTool> siblings()
    {
        return List.of(new CreateMetadataTool(), new ModifyMetadataTool(), new AdoptMetadataObjectTool(),
            new CloneMetadataObjectTool());
    }

    @Test
    public void siblingsStaySynchronousWithoutAReadinessWait()
    {
        for (AbstractMetadataWriteTool tool : siblings())
        {
            assertFalse(tool.getName(), tool.jobModeRequested(confirmed(null)));
            assertFalse(tool.getName(), tool.jobModeRequested(confirmed("0"))); //$NON-NLS-1$
        }
    }

    @Test
    public void siblingsKeepTheSharedPendingAnswerAndNotes()
    {
        for (AbstractMetadataWriteTool tool : siblings())
        {
            for (WriteJobStage stage : WriteJobStage.values())
            {
                assertNull(tool.getName(), tool.jobPendingAnswer(confirmed("5"), "j", "running", stage)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                assertNull(tool.getName(), tool.jobStageNote(stage));
            }
        }
    }

    @Test
    public void onlyAConfirmedDeleteRunsAsAJobByDefault()
    {
        AbstractMetadataWriteTool delete = new DeleteMetadataTool();
        assertTrue(delete.jobModeRequested(confirmed(null)));
        Map<String, String> preview = confirmed(null);
        preview.remove("confirm"); //$NON-NLS-1$
        assertFalse("a preview stays inline", delete.jobModeRequested(preview)); //$NON-NLS-1$
        assertTrue("a readiness wait still makes a preview a job", delete.jobModeRequested(confirmedPreview("5"))); //$NON-NLS-1$
    }

    @Test
    public void aDeleteThatWonTheHandshakeIsNotCancellableBeforeItsStageIsPublished() throws Exception
    {
        // The interval between tryCommit and the HANDED_OFF stage: the stage still reads NOT_HANDED_OFF.
        assertCancellableMatchesCancelJob(true, false, CancellationOutcome.ALREADY_COMMITTED);
    }

    @Test
    public void aDeleteBeforeTheHandshakeIsCancellableAndCancelJobStopsIt() throws Exception
    {
        assertCancellableMatchesCancelJob(false, true, CancellationOutcome.CANCELLED);
    }

    private static void assertCancellableMatchesCancelJob(boolean commitFirst, boolean cancellable,
        CancellationOutcome outcome) throws Exception
    {
        try (BackgroundJobs jobs = new BackgroundJobs(4, 2))
        {
            CountDownLatch atInterval = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            JobSnapshot job = jobs.start(DeleteMetadataTool.NAME, 30_000L, "accepted", progress -> { //$NON-NLS-1$
                boolean won = commitFirst && progress.tryCommit();
                atInterval.countDown();
                release.await(30, TimeUnit.SECONDS);
                return won ? "done" : null; //$NON-NLS-1$
            });
            try
            {
                assertTrue(atInterval.await(10, TimeUnit.SECONDS));
                String answer = MetadataWriteJobs.answer(new DeleteMetadataTool(), confirmed(null),
                    jobs.get(job.getId()), WriteJobStage.NOT_HANDED_OFF);
                assertEquals(answer, cancellable,
                    JsonParser.parseString(answer).getAsJsonObject().get("cancellable").getAsBoolean()); //$NON-NLS-1$
                assertEquals(answer, outcome, jobs.cancel(job.getId()).getOutcome());
            }
            finally
            {
                release.countDown();
            }
        }
    }

    @Test
    public void renameDoesNotShareThisBase()
    {
        assertFalse("rename_metadata_object has its own confirm job (ConfirmedWriteJob)", //$NON-NLS-1$
            AbstractMetadataWriteTool.class.isAssignableFrom(RenameMetadataObjectTool.class));
    }

    private static Map<String, String> confirmedPreview(String readyWait)
    {
        Map<String, String> params = confirmed(readyWait);
        params.put("confirm", "false"); //$NON-NLS-1$ //$NON-NLS-2$
        return params;
    }
}
