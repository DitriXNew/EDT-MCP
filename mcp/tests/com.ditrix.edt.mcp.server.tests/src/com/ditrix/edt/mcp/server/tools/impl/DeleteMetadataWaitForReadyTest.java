// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.After;
import org.junit.Test;

import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.BackgroundJobAdmission;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;

import com.ditrix.edt.mcp.server.utils.MetadataCascadeBudget;
import com.ditrix.edt.mcp.server.utils.MetadataDeleteBatch;
import com.ditrix.edt.mcp.server.utils.WriteReadinessWait;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * #582 waitForReadySeconds on delete_metadata: omitted/0 is the old synchronous call (no job); positive runs the call as
 * a background job. A fake lifecycle that becomes ready after N reads proceeds, one that never does ends the job DONE
 * with the ordinary refusal naming the wait; the inline answer, the polled job result and the sync answer are the same
 * bytes; a second call on the project gets the running jobId; cancel_job stops the wait with nothing run.
 */
public class DeleteMetadataWaitForReadyTest
{
    private static final String REFUSAL = "EDT is restarting project 'TestConfiguration'. Nothing ran. " //$NON-NLS-1$
        + "delete_metadata was refused before any change. Please wait and retry."; //$NON-NLS-1$

    private final AtomicInteger settles = new AtomicInteger();
    private final AtomicInteger gateCalls = new AtomicInteger();
    private final AtomicInteger uiWork = new AtomicInteger();
    private final java.util.concurrent.atomic.AtomicLong boundSeen = new java.util.concurrent.atomic.AtomicLong(-1L);
    private final AtomicInteger outsideWaitReads = new AtomicInteger();
    private volatile boolean stackAware;
    private volatile String outsideRefusal = REFUSAL;
    private volatile boolean outsideOpen;
    private volatile boolean closedThroughoutWait;
    private volatile String preUiAnswer;
    private final AtomicInteger registryAsked = new AtomicInteger();
    private final BackgroundJobs jobs = new BackgroundJobs(20, 4);

    @After
    public void closeJobs()
    {
        jobs.close();
    }

    private static boolean inWait()
    {
        for (StackTraceElement frame : Thread.currentThread().getStackTrace())
        {
            if (frame.getClassName().endsWith("WriteReadinessWait")) //$NON-NLS-1$
            {
                return true;
            }
        }
        return false;
    }

    /** A delete whose lifecycle refuses the first {@code closedReads} reads, then opens ({@code -1}: never). */
    private DeleteMetadataTool delete(int closedReads)
    {
        return new DeleteMetadataTool((tool, preview) -> {
            throw new AssertionError("consent requested"); //$NON-NLS-1$
        }, (projectName, timeoutMs) -> {
            settles.incrementAndGet();
            return "settled-refusal"; //$NON-NLS-1$
        })
        {
            @Override
            protected String lifecycleRefusalOrNull(String projectName)
            {
                int read = gateCalls.incrementAndGet();
                if (stackAware)
                {
                    if (inWait())
                    {
                        return read == 1 || closedThroughoutWait ? REFUSAL : null; // closed once, then open for the whole quiet period
                    }
                    outsideWaitReads.incrementAndGet();
                    return outsideOpen ? null : outsideRefusal;
                }
                return closedReads < 0 || read <= closedReads ? REFUSAL : null;
            }

            @Override
            protected String buildingRefusalOrNull(String projectName)
            {
                return null; // no workspace in a unit test; the build gate is the lifecycle's sibling
            }

            @Override
            protected String beforeUiThreadOrError(Map<String, String> params)
            {
                boundSeen.set(DeleteMetadataTool.resolveDeleteTimeoutMs(params));
                return preUiAnswer != null ? preUiAnswer : super.beforeUiThreadOrError(params);
            }

            @Override
            protected BackgroundJobs backgroundJobs()
            {
                registryAsked.incrementAndGet();
                return jobs;
            }

            @Override
            protected long waitForReadyQuietMs()
            {
                return 30L;
            }

            @Override
            protected String executeOnUiThread(Map<String, String> params)
            {
                uiWork.incrementAndGet();
                throw new AssertionError("UI work started"); //$NON-NLS-1$
            }
        };
    }

    private static Map<String, String> params(String wait, String waitSeconds)
    {
        Map<String, String> params = params(wait);
        params.put(WriteReadinessWait.KEY_WAIT_SECONDS, waitSeconds);
        return params;
    }

    private static Map<String, String> batch(String wait)
    {
        Map<String, String> batch = new LinkedHashMap<>();
        batch.put("projectName", "TestConfiguration"); //$NON-NLS-1$ //$NON-NLS-2$
        batch.put("operations", "[{\"action\":\"delete\",\"fqn\":\"Catalog.C.Form.F.Command.A\"}]"); //$NON-NLS-1$ //$NON-NLS-2$
        if (wait != null)
        {
            batch.put(WriteReadinessWait.KEY, wait);
        }
        return batch;
    }

    private static JsonObject json(String result)
    {
        return JsonParser.parseString(result).getAsJsonObject();
    }

    /** The pending JSON of a job that did not end within waitSeconds: success = accepted, with its jobId. */
    private static String pendingJobId(String result)
    {
        JsonObject json = json(result);
        assertTrue(result, json.get("success").getAsBoolean()); //$NON-NLS-1$
        assertEquals(result, "running", json.get("status").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse("accepted is not deleted", json.has("action")); //$NON-NLS-1$ //$NON-NLS-2$
        return json.get("jobId").getAsString(); //$NON-NLS-1$
    }

    private BackgroundJobs.JobSnapshot finished(String jobId)
    {
        BackgroundJobs.JobSnapshot snapshot = jobs.await(jobId, 10_000L);
        assertTrue("job ended: " + snapshot.getStatus(), snapshot.getStatus() != BackgroundJobs.Status.RUNNING);
        return snapshot;
    }

    private static Map<String, String> params(String wait)
    {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("projectName", "TestConfiguration"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("fqn", "CommonModule.Calc"); //$NON-NLS-1$ //$NON-NLS-2$
        if (wait != null)
        {
            params.put(WriteReadinessWait.KEY, wait);
        }
        return params;
    }

    private static String error(String result)
    {
        JsonObject json = JsonParser.parseString(result).getAsJsonObject();
        assertFalse(result, json.get("success").getAsBoolean()); //$NON-NLS-1$
        assertFalse("a refusal before any change is no mutation", json.has("mutationCommitted")); //$NON-NLS-1$ //$NON-NLS-2$
        return json.get("error").getAsString(); //$NON-NLS-1$
    }

    @Test
    public void theToolKeyIsTheSharedKey()
    {
        assertEquals(WriteReadinessWait.KEY, DeleteMetadataTool.KEY_WAIT_FOR_READY);
        assertEquals(WriteReadinessWait.KEY_WAIT_SECONDS, DeleteMetadataTool.KEY_WAIT_SECONDS);
    }

    @Test
    public void omittedAndZeroRefuseAtOnceWithTheUnchangedRefusal()
    {
        assertEquals(REFUSAL, error(delete(-1).execute(params(null))));
        assertEquals(1, gateCalls.get());
        gateCalls.set(0);
        assertEquals(REFUSAL, error(delete(-1).execute(params("0")))); //$NON-NLS-1$
        assertEquals("0 is no wait: one read, as omitted", 1, gateCalls.get()); //$NON-NLS-1$
        assertEquals("the synchronous path creates no job", 0, registryAsked.get()); //$NON-NLS-1$
    }

    @Test
    public void aProjectThatBecomesReadyWithinTheWaitProceedsToTheOrdinaryFlow()
    {
        String result = delete(4).execute(params("5")); //$NON-NLS-1$
        assertTrue("polled until ready", gateCalls.get() > 4); //$NON-NLS-1$
        assertEquals("the settle ran: the call went on", 1, settles.get()); //$NON-NLS-1$
        assertEquals("settled-refusal", error(result)); //$NON-NLS-1$
        assertEquals(0, uiWork.get());
    }

    @Test
    public void aProjectThatNeverBecomesReadyIsRefusedAfterTheWaitNamingIt()
    {
        long start = System.nanoTime();
        String message = error(delete(-1).execute(params("1"))); //$NON-NLS-1$
        long elapsedMs = (System.nanoTime() - start) / 1_000_000L;
        assertTrue(message, message.startsWith(REFUSAL));
        assertTrue(message, message.contains("Waited 1 s") && message.contains("waitForReadySeconds")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("waited about the bound: " + elapsedMs, elapsedMs >= 900L && elapsedMs < 5_000L); //$NON-NLS-1$
        assertEquals("nothing ran", 0, settles.get() + uiWork.get()); //$NON-NLS-1$
        assertEquals("the call ran as a job", 1, registryAsked.get()); //$NON-NLS-1$
    }

    @Test
    public void cancelBeforeCommitCancelsTheWaitAndNothingRan()
    {
        String jobId = pendingJobId(delete(-1).execute(params("30", "0"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(BackgroundJobs.CancellationOutcome.CANCELLED, jobs.cancel(jobId).getOutcome());
        assertEquals(BackgroundJobs.Status.CANCELLED, finished(jobId).getStatus());
        int reads = gateCalls.get();
        long start = System.nanoTime();
        while ((System.nanoTime() - start) / 1_000_000L < 500L && jobs.get(jobId).isSlotHeld())
        {
            Thread.onSpinWait();
        }
        assertFalse("the cancelled wait released the worker", jobs.get(jobId).isSlotHeld()); //$NON-NLS-1$
        assertTrue("the wait stopped reading the gate", gateCalls.get() <= reads + 2); //$NON-NLS-1$
        assertEquals("nothing ran", 0, settles.get() + uiWork.get()); //$NON-NLS-1$
    }

    @Test
    public void invalidValuesAreRefusedBeforeTheGateIsRead()
    {
        for (String bad : new String[] {"-1", "abc", "1.5", String.valueOf(MetadataCascadeBudget.MAX_READY_WAIT_SECONDS + 1), "264000"}) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            String message = error(delete(-1).execute(params(bad)));
            assertTrue(bad + ": " + message, message.startsWith(WriteReadinessWait.KEY + " must be an integer from 0 to ")); //$NON-NLS-1$ //$NON-NLS-2$
        }
        assertEquals(0, gateCalls.get());
        assertEquals("invalid input starts no job", 0, registryAsked.get()); //$NON-NLS-1$
    }

    @Test
    public void theBatchAcceptsAValidWaitAndRefusesAnInvalidOneWithTheTypedPreflight()
    {
        Map<String, String> batch = batch("5"); //$NON-NLS-1$
        assertTrue(MetadataDeleteBatch.parse(batch).errors.toString(), MetadataDeleteBatch.parse(batch).errors.isEmpty());
        assertEquals(5, DeleteMetadataTool.readyWaitSeconds(batch));
        batch.put(WriteReadinessWait.KEY, "-3"); //$NON-NLS-1$
        MetadataDeleteBatch parsed = MetadataDeleteBatch.parse(batch);
        assertEquals(1, parsed.errors.size());
        assertEquals("invalidNow", parsed.errors.get(0).get("reason")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(parsed.errors.get(0).get("error").toString().contains(WriteReadinessWait.KEY)); //$NON-NLS-1$
    }

    @Test
    public void theWaitNoLongerLowersTheDeleteBound()
    {
        long plain = DeleteMetadataTool.resolveDeleteTimeoutMs(params(null));
        assertEquals(plain, DeleteMetadataTool.resolveDeleteTimeoutMs(params("0"))); //$NON-NLS-1$
        assertEquals("the wait is a separate deadline, not taken from the delete bound", plain, //$NON-NLS-1$
            DeleteMetadataTool.resolveDeleteTimeoutMs(params(String.valueOf(MetadataCascadeBudget.MAX_READY_WAIT_SECONDS))));
        error(delete(4).execute(params("5"))); //$NON-NLS-1$
        assertEquals(plain, boundSeen.get());
    }

    @Test
    public void waitSecondsWithoutReadyWaitIsRefusedBeforeAnyJob()
    {
        for (String wait : new String[] {null, "0"}) //$NON-NLS-1$
        {
            String message = error(delete(-1).execute(params(wait, "5"))); //$NON-NLS-1$
            assertTrue(message, message.startsWith("waitSeconds applies only with waitForReadySeconds > 0")); //$NON-NLS-1$
        }
        String batchMessage = delete(-1).execute(withWaitSeconds(batch(null), "5")); //$NON-NLS-1$
        assertTrue(batchMessage, batchMessage.contains("waitSeconds applies only with")); //$NON-NLS-1$
        assertEquals(0, gateCalls.get() + registryAsked.get());
    }

    @Test
    public void waitSecondsOutOfRangeIsRefusedBeforeAnyJob()
    {
        for (String bad : new String[] {"-1", "46", "abc"}) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            String message = error(delete(-1).execute(params("5", bad))); //$NON-NLS-1$
            assertTrue(bad + ": " + message, message.startsWith("waitSeconds must be an integer from 0 to 45")); //$NON-NLS-1$ //$NON-NLS-2$
        }
        assertEquals(0, gateCalls.get() + registryAsked.get());
    }

    private static Map<String, String> withWaitSeconds(Map<String, String> params, String waitSeconds)
    {
        params.put(WriteReadinessWait.KEY_WAIT_SECONDS, waitSeconds);
        return params;
    }

    @Test
    public void readyWithinWaitSecondsAnswersInlineWithTheSyncAnswerBytes()
    {
        String sync = delete(0).execute(params(null));
        String job = delete(0).execute(params("5")); //$NON-NLS-1$
        assertEquals(sync, job);
        assertEquals(1, registryAsked.get());
        assertEquals(2, settles.get());
    }

    @Test
    public void notReadyWithinWaitSecondsReturnsPendingJobIdAndTheJobLaterCarriesTheSameAnswer()
    {
        String sync = delete(0).execute(params(null));
        gateCalls.set(0);
        String jobId = pendingJobId(delete(8).execute(params("10", "0"))); //$NON-NLS-1$ //$NON-NLS-2$
        BackgroundJobs.JobSnapshot done = finished(jobId);
        assertEquals(BackgroundJobs.Status.DONE, done.getStatus());
        assertEquals("get_job_status carries the sync answer verbatim", sync, String.valueOf(done.getResult())); //$NON-NLS-1$
        assertTrue(com.ditrix.edt.mcp.server.utils.BackgroundJobRenderer.render(done).contains(sync));
    }

    @Test
    public void readinessDeadlineEndsDoneWithRefusalNothingHandedOver()
    {
        String jobId = pendingJobId(delete(-1).execute(params("1", "0"))); //$NON-NLS-1$ //$NON-NLS-2$
        BackgroundJobs.JobSnapshot done = finished(jobId);
        assertEquals("a domain refusal is DONE, not a job failure", BackgroundJobs.Status.DONE, done.getStatus()); //$NON-NLS-1$
        String message = error(String.valueOf(done.getResult()));
        assertTrue(message, message.startsWith(REFUSAL) && message.contains("Waited 1 s")); //$NON-NLS-1$
        assertEquals("nothing handed over", 0, settles.get() + uiWork.get()); //$NON-NLS-1$
        JsonObject batch = json(delete(-1).execute(batch("1"))); //$NON-NLS-1$
        assertFalse(batch.toString(), batch.get("success").getAsBoolean()); //$NON-NLS-1$
        assertTrue(batch.toString(), batch.getAsJsonObject("retry").get("safe").getAsBoolean()); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(batch.toString(), batch.has("failedOperation")); //$NON-NLS-1$
    }

    @Test
    public void secondCallOnTheSameProjectGetsTheRunningJobIdAndStartsNothing()
    {
        String jobId = pendingJobId(delete(-1).execute(params("30", "0"))); //$NON-NLS-1$ //$NON-NLS-2$
        JsonObject second = json(delete(-1).execute(params("30", "0"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(second.toString(), second.get("success").getAsBoolean()); //$NON-NLS-1$
        assertEquals(jobId, second.get("jobId").getAsString()); //$NON-NLS-1$
        assertTrue(second.toString(), second.get("error").getAsString().contains("no second job was started")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(1, jobs.running().size());
        jobs.cancel(jobId);
        finished(jobId);
    }

    @Test
    public void aProjectHeldByAnExportJobIsNotDeletedFromAndGetsThatJobId() throws Exception
    {
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        BackgroundJobs.JobSnapshot export = new BackgroundJobAdmission(jobs, "export_configuration_to_xml", "x") //$NON-NLS-1$ //$NON-NLS-2$
            .startProject("TestConfiguration", null, progress -> {
                release.await();
                return null;
            }).job(); //$NON-NLS-1$
        try
        {
            JsonObject second = json(delete(0).execute(params("5"))); //$NON-NLS-1$
            assertEquals(export.getId(), second.get("jobId").getAsString()); //$NON-NLS-1$
            assertEquals("nothing ran", 0, settles.get() + gateCalls.get()); //$NON-NLS-1$
        }
        finally
        {
            release.countDown();
        }
    }

    @Test
    public void jobResultPreservesTheMutationFactsOfAnOutcomeUnknownAnswer()
    {
        preUiAnswer = ToolResult.errorWithUnknownMutationOutcome("The delete may have run.") //$NON-NLS-1$
            .put("possibleApplied", "x").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
        String sync = delete(0).execute(batch(null));
        String job = delete(0).execute(batch("5")); //$NON-NLS-1$
        assertEquals("the job answer is the full sync answer", sync, job); //$NON-NLS-1$
        JsonObject json = json(job);
        assertTrue(job, json.get(ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN).getAsBoolean());
        assertFalse(job, json.getAsJsonObject("retry").get("safe").getAsBoolean()); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(job, json.has("failedOperation")); //$NON-NLS-1$
    }

    @Test
    public void theOrdinaryGatesStillRunAfterASuccessfulWait()
    {
        stackAware = true;
        String message = error(delete(0).execute(params("5"))); //$NON-NLS-1$
        assertEquals("the plain refusal of the gate that closed again", REFUSAL, message); //$NON-NLS-1$
        assertTrue("the gate was read after the wait", outsideWaitReads.get() >= 1); //$NON-NLS-1$
        assertEquals("no preflight", 0, settles.get()); //$NON-NLS-1$
        assertEquals("no UI work", 0, uiWork.get()); //$NON-NLS-1$
    }

    @Test
    public void aGateThatOpensAtTheLastMomentLetsTheCallGoOn()
    {
        stackAware = true;
        closedThroughoutWait = true;
        outsideOpen = true; // the one more read after the timeout (and the ordinary gates) find it open
        String message = error(delete(0).execute(params("1"))); //$NON-NLS-1$
        assertEquals("the call went on to the preflight", "settled-refusal", message); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(1, settles.get());
    }

    @Test
    public void aTimedOutWaitRefusesWithTheTextOfTheLastRead()
    {
        stackAware = true;
        closedThroughoutWait = true;
        outsideRefusal = "EDT is rebuilding project 'TestConfiguration'. Nothing ran."; //$NON-NLS-1$
        String message = error(delete(0).execute(params("1"))); //$NON-NLS-1$
        assertTrue(message, message.startsWith(outsideRefusal));
        assertTrue(message, message.contains("Waited 1 s")); //$NON-NLS-1$
        assertEquals(0, settles.get() + uiWork.get());
    }
}
