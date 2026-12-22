// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.Job;
import org.junit.After;
import org.junit.Test;

import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.impl.CreateProjectTool.CreateStatus;
import com.ditrix.edt.mcp.server.tools.impl.CreateProjectTool.Creation;
import com.ditrix.edt.mcp.server.utils.BackgroundJobAdmission;
import com.ditrix.edt.mcp.server.utils.BackgroundJobPolling;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.CancellationOutcome;
import com.ditrix.edt.mcp.server.utils.WorkspacePaths;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** create_project's job: its commit point, its name claim and how long that claim lasts (#1080). */
public class CreateProjectJobTest
{
    private static final String CREATED = "{\"success\":true,\"action\":\"created\"}"; //$NON-NLS-1$

    private final BackgroundJobs jobs = new BackgroundJobs(10, 1);
    private final String name = "Job" + UUID.randomUUID().toString().replace("-", ""); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    private final CountDownLatch entered = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);
    private final AtomicInteger creates = new AtomicInteger();

    /** Stands for EDT's create, which does not react to a cancel. */
    private final Job create = new Job("create " + name) //$NON-NLS-1$
    {
        @Override
        protected IStatus run(IProgressMonitor monitor)
        {
            creates.incrementAndGet();
            entered.countDown();
            await(release);
            return Status.OK_STATUS;
        }
    };

    @After
    public void endCreate() throws Exception
    {
        release.countDown();
        assertTrue(create.join(30_000L, null));
        jobs.close();
    }

    private static void await(CountDownLatch latch)
    {
        try
        {
            assertTrue(latch.await(30, TimeUnit.SECONDS));
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
        }
    }

    private static JsonObject json(String answer)
    {
        return JsonParser.parseString(answer).getAsJsonObject();
    }

    private String createAsJob(int waitSeconds, long timeoutMs)
    {
        return CreateProjectTool.createAsJob(jobs, waitSeconds,
            new Creation(name, null, "configuration", create, timeoutMs), //$NON-NLS-1$
            result -> result.status == CreateStatus.OK ? CREATED : result.errorJson);
    }

    @Test
    public void aCreateThatEndsInTimeAnswersInlineAndFreesTheName()
    {
        release.countDown();
        assertEquals(CREATED, createAsJob(30, 30_000L));
        assertEquals(1, creates.get());
        assertNull(ImportConfigurationFromXmlTool.importClaimedAt(name));
        assertNull(BackgroundJobAdmission.activeProjectJob(jobs, name));
    }

    @Test
    public void aLongCreateAnswersItsJobAndHoldsTheNameAgainstCreatesAndImports()
    {
        JsonObject pending = json(createAsJob(0, 30_000L));
        assertEquals("running", pending.get("status").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(name, pending.get("project").getAsString()); //$NON-NLS-1$
        assertEquals("configuration", pending.get("projectKind").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        String id = pending.get("jobId").getAsString(); //$NON-NLS-1$

        await(entered);
        assertEquals(CancellationOutcome.ALREADY_COMMITTED, jobs.cancel(id).getOutcome());
        String second = json(createAsJob(0, 30_000L)).get("error").getAsString(); //$NON-NLS-1$
        assertTrue(second, second.startsWith("The creation of project `" + name + "` is already in progress")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(second, second.contains(id));
        assertNotNull(ImportConfigurationFromXmlTool.importClaimedAt(name));
        assertEquals(id, BackgroundJobAdmission.activeProjectJob(jobs, name).getId());
        assertTrue("delete_project waits too", CreateProjectTool.creationRefusal(name).contains(id)); //$NON-NLS-1$

        release.countDown();
        assertEquals(CREATED, BackgroundJobPolling.poll(jobs, id, 30).getResult());
        assertEquals(1, creates.get());
        assertNull(ImportConfigurationFromXmlTool.importClaimedAt(name));
        assertNull(CreateProjectTool.creationRefusal(name));
    }

    @Test
    public void aCancelWhileQueuedCreatesNothingAndFreesTheName()
    {
        CountDownLatch busy = new CountDownLatch(1);
        jobs.start("other", 60_000L, "busy", progress -> { //$NON-NLS-1$ //$NON-NLS-2$
            await(busy);
            return null;
        });
        String id = json(createAsJob(0, 30_000L)).get("jobId").getAsString(); //$NON-NLS-1$
        assertNotNull(ImportConfigurationFromXmlTool.importClaimedAt(name));

        assertEquals(CancellationOutcome.CANCELLED, jobs.cancel(id).getOutcome());
        assertNull(ImportConfigurationFromXmlTool.importClaimedAt(name));
        assertNull(BackgroundJobAdmission.activeProjectJob(jobs, name));
        busy.countDown();
        assertEquals(0, creates.get());
    }

    @Test
    public void aCreateThatOutlivesTheJobsWaitKeepsTheNameUntilItEnds() throws Exception
    {
        // Long enough for the scheduler to start the create, which then outlives the wait.
        JsonObject timedOut = json(createAsJob(30, 2_000L));
        assertEquals("the create runs", 0, entered.getCount()); //$NON-NLS-1$
        assertTrue(timedOut.toString(), timedOut.get("error").getAsString().contains("project creation timed out")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(timedOut.toString(), timedOut.get(ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN).getAsBoolean());
        assertNotNull("EDT is still creating the project", ImportConfigurationFromXmlTool.importClaimedAt(name)); //$NON-NLS-1$

        CountDownLatch ended = new CountDownLatch(1);
        create.addJobChangeListener(new org.eclipse.core.runtime.jobs.JobChangeAdapter()
        {
            @Override
            public void done(org.eclipse.core.runtime.jobs.IJobChangeEvent event)
            {
                ended.countDown();
            }
        });
        release.countDown();
        // Listeners run in the order they were added, so the claim's own ran before this one.
        await(ended);
        assertNull(ImportConfigurationFromXmlTool.importClaimedAt(name));
    }

    @Test
    public void aFolderTakenMeanwhileIsRefusedUnderTheClaimWithoutAMarker() throws Exception
    {
        Path folder = WorkspacePaths.defaultProjectFolder(name);
        Files.createDirectories(folder);
        try
        {
            String answer = createAsJob(30, 30_000L);
            assertFalse(json(answer).get("success").getAsBoolean()); //$NON-NLS-1$
            assertFalse(answer, answer.contains(ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN));
            assertEquals(0, creates.get());
        }
        finally
        {
            Files.delete(folder);
        }
    }
}
