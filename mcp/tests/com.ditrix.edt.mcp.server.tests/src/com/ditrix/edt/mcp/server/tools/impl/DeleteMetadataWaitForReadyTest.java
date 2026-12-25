// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.After;
import org.junit.Test;

import com.ditrix.edt.mcp.server.tools.base.AbstractMetadataWriteTool.WriteJobStage;
import com.ditrix.edt.mcp.server.tools.metadata.write.DeleteMetadataDeadline;
import com.ditrix.edt.mcp.server.tools.metadata.write.DeleteMetadataPolicy;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.BackgroundJobAdmission;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.MetadataCascadeBudget;
import com.ditrix.edt.mcp.server.utils.MetadataDeleteBatch;
import com.ditrix.edt.mcp.server.utils.FollowUpBuildProbe;
import com.ditrix.edt.mcp.server.utils.WriteReadinessWait;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * #582 waitForReadySeconds on delete_metadata: omitted/0 is the old synchronous call (no job); positive runs the call as
 * a background job. A fake lifecycle that becomes ready after N reads proceeds, one that never does ends the job DONE
 * with the ordinary refusal naming the wait; the inline answer, the polled job result and the sync answer are the same
 * bytes; a second call on the project gets the running jobId; cancel_job stops the wait with nothing run. A confirmed
 * delete runs as a job without the wait too (#1080), and its unfinished answer says whether it committed.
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
    /** Keeps the lifecycle closed until the test opens it. */
    private volatile java.util.concurrent.CountDownLatch opened = new java.util.concurrent.CountDownLatch(0);
    private volatile String preUiAnswer;
    private final AtomicInteger registryAsked = new AtomicInteger();
    private final BackgroundJobs jobs = new BackgroundJobs(20, 4);
    /** Open the pre-flight (settle) so the call reaches the hand-off. */
    private volatile boolean preUiOpen;
    /** Runs in the worker immediately before the hand-off (the last read before tryCommit). */
    private volatile Runnable atHandOff;
    /** The UI work's answer once handed off ({@code null}: the hand-off is a test failure). */
    private volatile java.util.function.Supplier<String> uiAnswer;
    /** A job budget override ({@code -1}: the tool's own). */
    private volatile long budgetMs = -1L;
    /** A UI-thread bound override ({@code -1}: the tool's own). */
    private volatile long boundMs = -1L;
    /** The clock of the UI-thread bound; a test that moves it does not depend on how fast the worker starts. */
    private volatile java.util.function.LongSupplier boundClock = System::nanoTime;
    private volatile boolean onUiThread;
    /** Runs in the worker in place of the post-delete export wait ({@code null}: the real one). */
    private volatile Runnable atExport;

    private String previousApplication;
    private boolean headlessSet;

    @After
    public void closeJobs()
    {
        jobs.close();
        if (!headlessSet)
        {
            return;
        }
        if (previousApplication != null)
        {
            System.setProperty("eclipse.application", previousApplication); //$NON-NLS-1$
        }
        else
        {
            System.clearProperty("eclipse.application"); //$NON-NLS-1$
        }
    }

    /** The hand-off as in a headless EDT (the UI work runs on the calling thread); undone after the test. */
    private void headless()
    {
        headlessSet = true;
        previousApplication = System.getProperty("eclipse.application"); //$NON-NLS-1$
        System.setProperty("eclipse.application", com.ditrix.edt.mcp.server.host.HostKind.APPLICATION_ID); //$NON-NLS-1$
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
                return closedReads < 0 || read <= closedReads || opened.getCount() != 0 ? REFUSAL : null;
            }

            @Override
            protected String buildingRefusalOrNull(String projectName)
            {
                return null; // no workspace in a unit test; the build gate is the lifecycle's sibling
            }

            @Override
            protected String beforeUiThreadOrError(Map<String, String> params)
            {
                boundSeen.set(DeleteMetadataDeadline.resolveDeleteTimeoutMs(params));
                if (preUiOpen)
                {
                    return null;
                }
                return preUiAnswer != null ? preUiAnswer : super.beforeUiThreadOrError(params);
            }

            @Override
            protected Boolean registeredBeforeHandOffOrNull(String projectName)
            {
                Runnable hook = atHandOff;
                if (hook != null)
                {
                    hook.run();
                }
                return Boolean.TRUE;
            }

            @Override
            protected String checkoutReloadOnUiThreadOrNull(String projectName)
            {
                return null;
            }

            @Override
            protected String uiThreadLifecycleRefusalOrNull(String projectName, boolean registeredBefore)
            {
                return null;
            }

            @Override
            protected long jobBudgetMs(Map<String, String> params)
            {
                return budgetMs >= 0L ? budgetMs : super.jobBudgetMs(params);
            }

            @Override
            protected long uiThreadBoundMs(Map<String, String> params)
            {
                return boundMs >= 0L ? boundMs : super.uiThreadBoundMs(params);
            }

            @Override
            protected com.ditrix.edt.mcp.server.utils.ConsentOperationBudget consentOperationBudget(
                Map<String, String> params)
            {
                // The real bound is at least a minute: a shorter override makes the bounded wait testable.
                return boundMs > 0L ? new com.ditrix.edt.mcp.server.utils.ConsentOperationBudget(boundMs,
                    com.ditrix.edt.mcp.server.host.HostKind.HEADLESS, boundClock) : super.consentOperationBudget(params);
            }

            @Override
            protected boolean callerOnUiThread()
            {
                return onUiThread;
            }

            @Override
            protected BackgroundJobs backgroundJobs()
            {
                registryAsked.incrementAndGet();
                return jobs;
            }

            @Override
            protected String awaitDiskExport(Map<String, String> params, String result,
                com.ditrix.edt.mcp.server.utils.WriteScope scope)
            {
                Runnable hook = atExport;
                if (hook == null)
                {
                    return super.awaitDiskExport(params, result, scope);
                }
                hook.run();
                return result;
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
                java.util.function.Supplier<String> answer = uiAnswer;
                if (answer == null)
                {
                    throw new AssertionError("UI work started"); //$NON-NLS-1$
                }
                return answer.get();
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
        assertEquals(5, DeleteMetadataPolicy.readyWaitSeconds(batch));
        batch.put(WriteReadinessWait.KEY, "-3"); //$NON-NLS-1$
        MetadataDeleteBatch parsed = MetadataDeleteBatch.parse(batch);
        assertEquals(1, parsed.errors.size());
        assertEquals("invalidNow", parsed.errors.get(0).get("reason")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(parsed.errors.get(0).get("error").toString().contains(WriteReadinessWait.KEY)); //$NON-NLS-1$
    }

    @Test
    public void theWaitNoLongerLowersTheDeleteBound()
    {
        long plain = DeleteMetadataDeadline.resolveDeleteTimeoutMs(params(null));
        assertEquals(plain, DeleteMetadataDeadline.resolveDeleteTimeoutMs(params("0"))); //$NON-NLS-1$
        assertEquals("the wait is a separate deadline, not taken from the delete bound", plain, //$NON-NLS-1$
            DeleteMetadataDeadline.resolveDeleteTimeoutMs(params(String.valueOf(MetadataCascadeBudget.MAX_READY_WAIT_SECONDS))));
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
        opened = new java.util.concurrent.CountDownLatch(1);
        String jobId = pendingJobId(delete(8).execute(params("10", "0"))); //$NON-NLS-1$ //$NON-NLS-2$
        opened.countDown();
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
    public void secondCallOnTheSameProjectIsRefusedNamingTheHolderAndStartsNothing()
    {
        String jobId = pendingJobId(delete(-1).execute(params("30", "0"))); //$NON-NLS-1$ //$NON-NLS-2$
        JsonObject second = json(delete(-1).execute(params("30", "0"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(second.toString(), second.get("success").getAsBoolean()); //$NON-NLS-1$
        assertFalse("the holder's id is not this call's jobId", second.has("jobId")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(jobId, second.get("blockingJobId").getAsString()); //$NON-NLS-1$
        assertEquals(WriteReadinessWait.REASON_BUSY, second.get("reason").getAsString()); //$NON-NLS-1$
        String error = second.get("error").getAsString(); //$NON-NLS-1$
        assertTrue(error, error.contains("was refused") && error.contains("Nothing ran.") && error.contains(jobId) //$NON-NLS-1$
            && error.contains("CommonModule.Calc") && error.contains("Repeat this call after that job ends")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(error, error.contains("Poll get_job_status with this jobId")); //$NON-NLS-1$
        assertEquals(1, jobs.running().size());
        JsonObject batch = json(delete(-1).execute(batch("30"))); //$NON-NLS-1$
        assertEquals(jobId, batch.get("blockingJobId").getAsString()); //$NON-NLS-1$
        assertTrue(batch.toString(), batch.getAsJsonObject("retry").get("safe").getAsBoolean()); //$NON-NLS-1$ //$NON-NLS-2$
        String instruction = batch.getAsJsonObject("retry").get("instruction").getAsString(); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(instruction, instruction.contains("Another job holds the project") //$NON-NLS-1$
            && instruction.contains("repeat this call after that job ends")); //$NON-NLS-1$
        assertEquals(WriteReadinessWait.REASON_BUSY,
            batch.getAsJsonObject("failedOperation").get("reason").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        jobs.cancel(jobId);
        finished(jobId);
    }

    @Test
    public void aUiThreadCallerNeverWaitsForTheJob()
    {
        onUiThread = true;
        long start = System.nanoTime();
        String jobId = pendingJobId(delete(-1).execute(params("30", "45"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("returned at once", (System.nanoTime() - start) / 1_000_000L < 2_000L); //$NON-NLS-1$
        jobs.cancel(jobId);
        assertEquals(BackgroundJobs.Status.CANCELLED, finished(jobId).getStatus());
    }

    @Test
    public void atMostTwoWriteJobsWaitAtOnce()
    {
        Map<String, String> first = params("30", "0"); //$NON-NLS-1$ //$NON-NLS-2$
        Map<String, String> second = params("30", "0"); //$NON-NLS-1$ //$NON-NLS-2$
        second.put("projectName", "Second"); //$NON-NLS-1$ //$NON-NLS-2$
        Map<String, String> third = params("30", "0"); //$NON-NLS-1$ //$NON-NLS-2$
        third.put("projectName", "Third"); //$NON-NLS-1$ //$NON-NLS-2$
        String a = pendingJobId(delete(-1).execute(first));
        String b = pendingJobId(delete(-1).execute(second));
        try
        {
            JsonObject refused = json(delete(-1).execute(third));
            assertFalse(refused.toString(), refused.get("success").getAsBoolean()); //$NON-NLS-1$
            assertEquals(WriteReadinessWait.REASON_BUSY, refused.get("reason").getAsString()); //$NON-NLS-1$
            assertTrue(refused.toString(), refused.get("error").getAsString().contains("limit of 2")); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals("the third started nothing", 2, jobs.running().size()); //$NON-NLS-1$
        }
        finally
        {
            jobs.cancel(a);
            jobs.cancel(b);
            finished(a);
            finished(b);
        }
    }

    private Map<String, String> confirm(String wait, String waitSeconds)
    {
        Map<String, String> params = params(wait, waitSeconds);
        params.put("confirm", "true"); //$NON-NLS-1$ //$NON-NLS-2$
        return params;
    }

    private String runningJobId()
    {
        return jobs.running().get(0).getId();
    }

    @Test
    public void aBoundedHandOffThatTimesOutKeepsTheProjectHeldUntilTheUiWorkEnds() throws Exception
    {
        headless();
        preUiOpen = true;
        boundMs = 300L; // the caller's bound ends long before the UI work does
        java.util.concurrent.CountDownLatch uiEnds = new java.util.concurrent.CountDownLatch(1);
        uiAnswer = () -> {
            try
            {
                uiEnds.await(30, java.util.concurrent.TimeUnit.SECONDS);
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
            }
            return "{\"success\":true,\"action\":\"executed\",\"fqn\":\"CommonModule.Calc\"}"; //$NON-NLS-1$
        };
        try
        {
            String jobId = pendingJobId(delete(0).execute(confirm("5", "0"))); //$NON-NLS-1$ //$NON-NLS-2$
            BackgroundJobs.JobSnapshot ended = finished(jobId);
            assertTrue("the UI work still runs: the ended job keeps its slot (handOffHold wired)", //$NON-NLS-1$
                jobs.get(jobId).isSlotHeld());
            assertTrue(ended.getStatus() != BackgroundJobs.Status.RUNNING);
            JsonObject second = json(delete(0).execute(params("5", "0"))); //$NON-NLS-1$ //$NON-NLS-2$
            assertFalse(second.toString(), second.get("success").getAsBoolean()); //$NON-NLS-1$
            assertEquals(jobId, second.get("blockingJobId").getAsString()); //$NON-NLS-1$
            String error = second.get("error").getAsString(); //$NON-NLS-1$
            assertTrue(error, error.contains("UI work") && error.contains("Nothing ran.")); //$NON-NLS-1$ //$NON-NLS-2$
            assertFalse("the ended holder is not signalled by get_job_status", error.contains("get_job_status")); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals("only the first call handed anything over", 1, uiWork.get()); //$NON-NLS-1$
            uiEnds.countDown();
            long start = System.nanoTime();
            while (jobs.get(jobId).isSlotHeld()
                && (System.nanoTime() - start) < java.util.concurrent.TimeUnit.SECONDS.toNanos(10))
            {
                Thread.sleep(10L);
            }
            assertFalse("released when the UI work ended", jobs.get(jobId).isSlotHeld()); //$NON-NLS-1$
        }
        finally
        {
            uiEnds.countDown();
        }
    }

    @Test
    public void aCancelLandingJustBeforeTheHandOffWinsAndNothingIsHandedOver()
    {
        preUiOpen = true;
        atHandOff = () -> jobs.cancel(runningJobId());
        String answer = delete(0).execute(confirm("5", "10")); //$NON-NLS-1$ //$NON-NLS-2$
        JsonObject json = json(answer);
        assertFalse(answer, json.get("success").getAsBoolean()); //$NON-NLS-1$
        String jobId = json.get("jobId").getAsString(); //$NON-NLS-1$
        assertEquals(BackgroundJobs.Status.CANCELLED, finished(jobId).getStatus());
        assertEquals("nothing handed over", 0, uiWork.get()); //$NON-NLS-1$
    }

    @Test
    public void aBudgetExpiringJustBeforeTheHandOffFailsTheJobAndNothingIsHandedOver()
    {
        preUiOpen = true;
        budgetMs = 1_000L;
        atHandOff = () -> {
            String jobId = runningJobId();
            long start = System.nanoTime();
            while (jobs.get(jobId).getStatus() == BackgroundJobs.Status.RUNNING
                && (System.nanoTime() - start) < 5_000_000_000L)
            {
                try
                {
                    Thread.sleep(10L);
                }
                catch (InterruptedException e)
                {
                    Thread.currentThread().interrupt(); // the deadline cancels the uncommitted worker
                    return;
                }
            }
        };
        String answer = delete(0).execute(confirm("5", "10")); //$NON-NLS-1$ //$NON-NLS-2$
        JsonObject json = json(answer);
        assertFalse(answer, json.get("success").getAsBoolean()); //$NON-NLS-1$
        assertTrue(answer, json.get("error").getAsString().contains("expired before the write")); //$NON-NLS-1$ //$NON-NLS-2$
        BackgroundJobs.JobSnapshot failed = finished(json.get("jobId").getAsString()); //$NON-NLS-1$
        assertEquals(BackgroundJobs.Status.FAILED, failed.getStatus());
        assertTrue("a poller sees the finished JSON answer", ToolResult.isErrorPayload(failed.getErrorMessage())); //$NON-NLS-1$
        long start = System.nanoTime();
        while (jobs.get(failed.getId()).isSlotHeld() && (System.nanoTime() - start) < 5_000_000_000L)
        {
            Thread.onSpinWait();
        }
        assertEquals("nothing handed over", 0, uiWork.get()); //$NON-NLS-1$
    }

    @Test
    public void budgetExpiryAfterCommitKeepsTheDeleteOutcome()
    {
        headless();
        preUiOpen = true;
        budgetMs = 500L;
        boundMs = 0L; // the direct hand-off: the UI work itself outlives the budget
        uiAnswer = () -> {
            try
            {
                Thread.sleep(1_200L);
            }
            catch (InterruptedException e)
            {
                throw new AssertionError("a committed worker is not interrupted by the deadline", e); //$NON-NLS-1$
            }
            return "{\"success\":true,\"action\":\"executed\",\"fqn\":\"CommonModule.Calc\"}"; //$NON-NLS-1$
        };
        String jobId = pendingJobId(delete(0).execute(confirm("5", "0"))); //$NON-NLS-1$ //$NON-NLS-2$
        BackgroundJobs.JobSnapshot done = finished(jobId);
        assertEquals("the deadline after the commit does not fail the job", BackgroundJobs.Status.DONE, //$NON-NLS-1$
            done.getStatus());
        // The job's result is the delete's own answer (its post-delete phase needs a workspace, absent here), never
        // the budget's "nothing ran" failure.
        String result = String.valueOf(done.getResult());
        assertFalse(result, result.contains("expired before the write")); //$NON-NLS-1$
        assertEquals("handed over exactly once", 1, uiWork.get()); //$NON-NLS-1$
        assertTrue("the budget expiry after the commit is recorded", done.getProgress().stream() //$NON-NLS-1$
            .anyMatch(entry -> entry.getMessage().contains("expired after the write was handed to EDT"))); //$NON-NLS-1$
    }

    @Test
    public void anErrorAfterTheCommitFailsTheJobAsOutcomeUnknownWithTheBatchFacts()
    {
        headless();
        preUiOpen = true;
        boundMs = 0L;
        uiAnswer = () -> {
            throw new LinkageError("boom"); //$NON-NLS-1$
        };
        Map<String, String> batch = batch("5"); //$NON-NLS-1$
        batch.put("confirm", "true"); //$NON-NLS-1$ //$NON-NLS-2$
        batch.put(WriteReadinessWait.KEY_WAIT_SECONDS, "10"); //$NON-NLS-1$
        String answer = delete(0).execute(batch);
        JsonObject json = json(answer);
        assertTrue(answer, json.get(ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN).getAsBoolean());
        assertFalse(answer, json.getAsJsonObject("retry").get("safe").getAsBoolean()); //$NON-NLS-1$ //$NON-NLS-2$
        BackgroundJobs.JobSnapshot failed = finished(json.get("jobId").getAsString()); //$NON-NLS-1$
        assertEquals(BackgroundJobs.Status.FAILED, failed.getStatus());
        assertEquals(ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN, failed.getErrorMarker());
        JsonObject polled = json(failed.getErrorMessage());
        assertTrue("get_job_status keeps the batch facts", polled.has("failedOperation") && polled.has("retry")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(polled.getAsJsonObject("retry").get("safe").getAsBoolean()); //$NON-NLS-1$ //$NON-NLS-2$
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
            assertEquals(export.getId(), second.get("blockingJobId").getAsString()); //$NON-NLS-1$
            assertFalse(second.has("jobId")); //$NON-NLS-1$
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

    private static final String EXECUTED = "{\"success\":true,\"action\":\"executed\",\"fqn\":\"CommonModule.Calc\"}"; //$NON-NLS-1$

    private Map<String, String> confirmOnly(String waitSeconds)
    {
        Map<String, String> params = params(null);
        params.put("confirm", "true"); //$NON-NLS-1$ //$NON-NLS-2$
        if (waitSeconds != null)
        {
            params.put(WriteReadinessWait.KEY_WAIT_SECONDS, waitSeconds);
        }
        return params;
    }

    private static void await(java.util.function.BooleanSupplier condition, String what) throws InterruptedException
    {
        long start = System.nanoTime();
        while (!condition.getAsBoolean() && (System.nanoTime() - start) < 10_000_000_000L)
        {
            Thread.sleep(10L);
        }
        assertTrue(what, condition.getAsBoolean());
    }

    private static boolean progressHas(BackgroundJobs.JobSnapshot job, String text)
    {
        return job.getProgress().stream().anyMatch(entry -> entry.getMessage().contains(text));
    }

    @Test
    public void aConfirmWithoutReadyWaitRunsAsAJobAndAnswersInlineWhenItEndsInTime()
    {
        headless();
        preUiOpen = true;
        boundMs = 0L;
        atExport = () -> {
            // no workspace in a unit test
        };
        uiAnswer = () -> EXECUTED;
        String answer = delete(0).execute(confirmOnly(null));
        assertEquals("the final answer, inline", EXECUTED, answer); //$NON-NLS-1$
        assertEquals("the confirm ran as a job", 1, registryAsked.get()); //$NON-NLS-1$
        assertEquals("handed over once", 1, uiWork.get()); //$NON-NLS-1$
    }

    @Test
    public void aPreviewWithoutReadyWaitStaysInline()
    {
        assertEquals("settled-refusal", error(delete(0).execute(params(null)))); //$NON-NLS-1$
        assertEquals("a preview creates no job", 0, registryAsked.get()); //$NON-NLS-1$
    }

    @Test
    public void waitSecondsIsAcceptedWithConfirmAndStillRangeChecked()
    {
        assertEquals(null, DeleteMetadataPolicy.INSTANCE.validateRequest(confirmOnly("0"))); //$NON-NLS-1$
        String message = error(delete(-1).execute(confirmOnly("46"))); //$NON-NLS-1$
        assertTrue(message, message.startsWith("waitSeconds must be an integer from 0 to 45")); //$NON-NLS-1$
        Map<String, String> batch = batch(null);
        batch.put("confirm", "true"); //$NON-NLS-1$ //$NON-NLS-2$
        batch.put(WriteReadinessWait.KEY_WAIT_SECONDS, "0"); //$NON-NLS-1$
        assertTrue(MetadataDeleteBatch.parse(batch).errors.toString(), MetadataDeleteBatch.parse(batch).errors.isEmpty());
        assertEquals(0, gateCalls.get() + registryAsked.get());
    }

    @Test
    public void aPreviewIsStillRefusedWaitSecondsNamingConfirm()
    {
        String message = error(delete(-1).execute(params(null, "5"))); //$NON-NLS-1$
        assertTrue(message, message.contains("confirm=true") && message.contains("Omit waitSeconds")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void anUnfinishedConfirmSaysItStartedAndIsNotCancellableThenThatItCommitted() throws Exception
    {
        headless();
        preUiOpen = true;
        boundMs = 0L;
        java.util.concurrent.CountDownLatch uiEnds = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch exportEnds = new java.util.concurrent.CountDownLatch(1);
        uiAnswer = () -> {
            try
            {
                uiEnds.await(30, java.util.concurrent.TimeUnit.SECONDS);
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
            }
            com.ditrix.edt.mcp.server.utils.WriteScope.recordMutationCommitted();
            return EXECUTED;
        };
        atExport = () -> {
            try
            {
                exportEnds.await(30, java.util.concurrent.TimeUnit.SECONDS);
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
            }
        };
        try
        {
            JsonObject started = json(delete(0).execute(confirmOnly("2"))); //$NON-NLS-1$
            String jobId = pendingJobId(started.toString());
            assertFalse(started.toString(), started.get("cancellable").getAsBoolean()); //$NON-NLS-1$
            assertFalse(started.toString(), started.get("deleteCommitted").getAsBoolean()); //$NON-NLS-1$
            String message = started.get("message").getAsString(); //$NON-NLS-1$
            assertTrue(message, message.contains("can no longer be cancelled") //$NON-NLS-1$
                && message.contains("do not repeat the delete")); //$NON-NLS-1$
            assertTrue(progressHas(jobs.get(jobId), "The delete started and can no longer be cancelled")); //$NON-NLS-1$
            assertEquals("a started delete is not cancelled", BackgroundJobs.CancellationOutcome.ALREADY_COMMITTED, //$NON-NLS-1$
                jobs.cancel(jobId).getOutcome());
            uiEnds.countDown();
            await(() -> progressHas(jobs.get(jobId), "The delete committed to the model"), "commit recorded"); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals(BackgroundJobs.Status.RUNNING, jobs.get(jobId).getStatus());
            exportEnds.countDown();
            BackgroundJobs.JobSnapshot done = finished(jobId);
            assertEquals(BackgroundJobs.Status.DONE, done.getStatus());
            assertEquals(EXECUTED, String.valueOf(done.getResult()));
            assertEquals("handed over once", 1, uiWork.get()); //$NON-NLS-1$
        }
        finally
        {
            uiEnds.countDown();
            exportEnds.countDown();
        }
    }

    @Test
    public void aRefusedConfirmRecordsThatNothingCommitted()
    {
        headless();
        preUiOpen = true;
        boundMs = 0L;
        atExport = () -> {
            // no workspace in a unit test
        };
        java.util.concurrent.CountDownLatch answered = new java.util.concurrent.CountDownLatch(1);
        uiAnswer = () -> {
            try
            {
                assertTrue(answered.await(30, java.util.concurrent.TimeUnit.SECONDS));
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
            }
            return ToolResult.error("Consent was denied.").toJson(); //$NON-NLS-1$
        };
        String jobId = pendingJobId(delete(0).execute(confirmOnly("0"))); //$NON-NLS-1$
        answered.countDown();
        BackgroundJobs.JobSnapshot done = finished(jobId);
        assertEquals(BackgroundJobs.Status.DONE, done.getStatus());
        assertTrue(progressHas(done, "ended without a recorded commit")); //$NON-NLS-1$
        assertFalse(progressHas(done, "committed to the model")); //$NON-NLS-1$
    }

    @Test
    public void theConfirmPendingAnswerTracksEveryStage()
    {
        DeleteMetadataTool tool = delete(0);
        Map<String, String> confirm = confirmOnly(null);
        JsonObject queued = json(tool.jobPendingAnswer(confirm, "j", "running", WriteJobStage.NOT_HANDED_OFF)); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(queued.get("cancellable").getAsBoolean()); //$NON-NLS-1$
        assertFalse(queued.get("deleteCommitted").getAsBoolean()); //$NON-NLS-1$
        assertTrue(queued.get("message").getAsString().contains("cancel_job stops it before the delete starts")); //$NON-NLS-1$ //$NON-NLS-2$
        JsonObject committed = json(tool.jobPendingAnswer(confirm, "j", "running", WriteJobStage.COMMITTED)); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(committed.get("cancellable").getAsBoolean()); //$NON-NLS-1$
        assertTrue(committed.get("deleteCommitted").getAsBoolean()); //$NON-NLS-1$
        JsonObject refused = json(tool.jobPendingAnswer(confirm, "j", "running", WriteJobStage.NOT_COMMITTED)); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(refused.get("cancellable").getAsBoolean() || refused.get("deleteCommitted").getAsBoolean()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("a preview keeps the shared pending answer", null, //$NON-NLS-1$
            tool.jobPendingAnswer(params("5"), "j", "running", WriteJobStage.NOT_HANDED_OFF)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    public void aCancelBeforeTheHandOffStillStopsAConfirmWithoutReadyWait()
    {
        preUiOpen = true;
        atHandOff = () -> jobs.cancel(runningJobId());
        JsonObject json = json(delete(0).execute(confirmOnly("10"))); //$NON-NLS-1$
        assertFalse(json.toString(), json.get("success").getAsBoolean()); //$NON-NLS-1$
        assertEquals(BackgroundJobs.Status.CANCELLED, finished(json.get("jobId").getAsString()).getStatus()); //$NON-NLS-1$
        assertEquals("nothing handed over", 0, uiWork.get()); //$NON-NLS-1$
    }

    /** #1617: the pre-flight has built, so the delete owes a follow-up although its UI work never starts. */
    @Test
    public void aDeleteCancelledBetweenThePreflightAndTheHandOffIsStillFollowedByABuild()
    {
        preUiOpen = true;
        try (FollowUpBuildProbe followUp = new FollowUpBuildProbe())
        {
            atHandOff = () -> {
                followUp.assertNone("the call still runs"); //$NON-NLS-1$
                jobs.cancel(runningJobId());
            };
            String jobId = json(delete(0).execute(confirm("5", "10"))).get("jobId").getAsString(); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            assertEquals(BackgroundJobs.Status.CANCELLED, finished(jobId).getStatus());

            followUp.awaitOne();
            assertEquals("nothing handed over", 0, uiWork.get()); //$NON-NLS-1$
        }
    }

    @Test
    public void theFollowUpBuildWaitsForUiWorkThatOutlivesTheCall() throws Exception
    {
        headless();
        preUiOpen = true;
        boundMs = 300L;
        java.util.concurrent.atomic.AtomicLong nanos = new java.util.concurrent.atomic.AtomicLong();
        boundClock = nanos::get;
        CountDownLatch uiEntered = new CountDownLatch(1);
        CountDownLatch uiEnds = new CountDownLatch(1);
        uiAnswer = () -> {
            uiEntered.countDown();
            try
            {
                uiEnds.await(30, TimeUnit.SECONDS);
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
            }
            return "{\"success\":true}"; //$NON-NLS-1$
        };
        try (FollowUpBuildProbe followUp = new FollowUpBuildProbe())
        {
            String jobId = pendingJobId(delete(0).execute(confirm("5", "0"))); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue("the UI work never started", uiEntered.await(30, TimeUnit.SECONDS)); //$NON-NLS-1$
            nanos.addAndGet(TimeUnit.MILLISECONDS.toNanos(300));
            finished(jobId);
            followUp.assertNone("EDT still deletes"); //$NON-NLS-1$
            uiEnds.countDown();
            followUp.awaitOne();
        }
        finally
        {
            uiEnds.countDown();
        }
    }

    @Test
    public void theFollowUpBuildPrecedesTheExportWait() throws Exception
    {
        headless();
        preUiOpen = true;
        boundMs = 30_000L;
        uiAnswer = () -> "{\"success\":true}"; //$NON-NLS-1$
        try (FollowUpBuildProbe followUp = new FollowUpBuildProbe())
        {
            CompletableFuture<Void> scheduledByTheExport = new CompletableFuture<>();
            atExport = () -> {
                try
                {
                    followUp.awaitOne();
                    scheduledByTheExport.complete(null);
                }
                catch (AssertionError e)
                {
                    scheduledByTheExport.completeExceptionally(e);
                }
            };
            Map<String, String> direct = params(null);
            direct.put("confirm", "true"); //$NON-NLS-1$ //$NON-NLS-2$
            delete(0).execute(direct);

            // Fails when the export hook never ran, too.
            scheduledByTheExport.get(60, TimeUnit.SECONDS);
            assertEquals(1, uiWork.get());
        }
    }

    /** A form member is deleted on its own content model: no pre-flight, so nothing to follow up. */
    @Test
    public void aDeleteWithoutACascadeSchedulesNoBuild()
    {
        headless();
        boundMs = 0L; // the direct hand-off: a follow-up would be scheduled before the call returns
        uiAnswer = () -> "{\"success\":true}"; //$NON-NLS-1$
        atExport = () -> { };
        Map<String, String> member = params(null);
        member.put("fqn", "Catalog.C.Form.F.Command.A"); //$NON-NLS-1$ //$NON-NLS-2$
        try (FollowUpBuildProbe followUp = new FollowUpBuildProbe())
        {
            delete(0).execute(member);
            assertEquals(1, uiWork.get());
            followUp.assertNone("no cascade was planned"); //$NON-NLS-1$
        }
    }
}
