/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.*;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com.ditrix.edt.mcp.server.tools.impl.CleanProjectTool.CleanJobHooks;
import com.ditrix.edt.mcp.server.tools.impl.CleanProjectTool.CleanRunner;
import com.ditrix.edt.mcp.server.utils.BackgroundJobRenderer;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.BoundedJob;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.CancellationOutcome;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.Status;
import com.ditrix.edt.mcp.server.utils.CleanProjectJobs;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** The job mode of clean_project: admission, the pending answer, the commit point and the budget. */
public class CleanProjectToolJobTest
{
    private static final String DONE_JSON = "{\"success\":true,\"projectsCleaned\":1,\"projects\":[\"X\"]}"; //$NON-NLS-1$

    private static final String BUILDING_JSON =
        "{\"busyProjects\":[\"X\"],\"success\":false,\"error\":\"EDT did not start the clean build\"}"; //$NON-NLS-1$

    private BackgroundJobs jobs;
    private final CountDownLatch release = new CountDownLatch(1);

    @Before
    public void setUp()
    {
        jobs = new BackgroundJobs(10, 4);
    }

    @After
    public void tearDown()
    {
        release.countDown();
        jobs.close();
    }

    private CleanRunner blocked(AtomicInteger calls)
    {
        return (name, timeoutMs, hooks) -> {
            calls.incrementAndGet();
            assertTrue(release.await(10, TimeUnit.SECONDS));
            return DONE_JSON;
        };
    }

    private CleanProjectTool tool(CleanRunner runner)
    {
        return new CleanProjectTool(jobs, runner, () -> false);
    }

    private static Map<String, String> params(String... keyValues)
    {
        Map<String, String> map = new HashMap<>();
        for (int i = 0; i < keyValues.length; i += 2)
        {
            map.put(keyValues[i], keyValues[i + 1]);
        }
        return map;
    }

    /**
     * Runs a call that follows an earlier call's finished job. That job is DONE a moment before its worker returns
     * the admission slot (the production contract: one clean per server, held until its platform work has ended), so
     * a refusal naming such a holder is retried once its slot is released; a holder that never lets go still fails.
     */
    private String settled(CleanProjectTool tool, Map<String, String> params)
    {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (true)
        {
            String out = tool.execute(params);
            JsonObject answer = json(out);
            String holder = answer.has("blockingJobId") ? answer.get("blockingJobId").getAsString()
                : answer.has("success") && !answer.get("success").getAsBoolean() && answer.has("jobId")
                    ? answer.get("jobId").getAsString() : null;
            if (holder == null || System.nanoTime() > deadline)
            {
                return out;
            }
            JobSnapshot job = jobs.get(holder);
            while (job != null && job.isSlotHeld() && System.nanoTime() < deadline)
            {
                Thread.onSpinWait();
                Thread.yield();
                job = jobs.get(holder);
            }
        }
    }

    private static JsonObject json(String text)
    {
        return JsonParser.parseString(text).getAsJsonObject();
    }

    @Test
    public void invalidWaitSecondsIsRefusedBeforeAnyJob()
    {
        AtomicInteger calls = new AtomicInteger();
        CleanProjectTool tool = tool(blocked(calls));
        for (String bad : new String[] { "-1", "46", "1.5", "2147483648", "x" })
        {
            JsonObject answer = json(tool.execute(params("projectName", "X", "waitSeconds", bad)));
            assertFalse(answer.toString(), answer.get("success").getAsBoolean());
            String error = answer.get("error").getAsString();
            assertTrue(error, error.contains("waitSeconds") && error.contains("0 to 45"));
            assertFalse(answer.has("jobId"));
            assertFalse(answer.has("blockingJobId"));
        }
        assertEquals(0, calls.get());
        assertTrue(jobs.running().isEmpty());
    }

    @Test
    public void waitSecondsDefaultsTo20AndAccepts0And45()
    {
        assertEquals(20, CleanProjectTool.DEFAULT_WAIT_SECONDS);
        assertEquals(45, CleanProjectTool.MAX_WAIT_SECONDS);
        CleanProjectTool fast = tool((name, timeoutMs, hooks) -> DONE_JSON);
        assertEquals(DONE_JSON, fast.execute(params("projectName", "X")));
        assertEquals(DONE_JSON, settled(fast, params("projectName", "X", "waitSeconds", "45")));
        AtomicInteger calls = new AtomicInteger();
        JsonObject pending = json(tool(blocked(calls)).execute(params("projectName", "Y", "waitSeconds", "0")));
        assertEquals("running", pending.get("status").getAsString());
    }

    @Test
    public void timeoutStaysClampedAndSetsTheJobBudget()
    {
        for (long[] row : new long[][] { { 5, 10 }, { 99999, 3600 } })
        {
            AtomicReference<Long> cleanMs = new AtomicReference<>();
            AtomicReference<CleanJobHooks> seen = new AtomicReference<>();
            long before = System.nanoTime();
            settled(tool((name, timeoutMs, hooks) -> {
                cleanMs.set(timeoutMs);
                seen.set(hooks);
                return DONE_JSON;
            }), params("projectName", "X", "timeout", String.valueOf(row[0])));
            long after = System.nanoTime();
            assertEquals(row[1] * 1000L, cleanMs.get().longValue());
            long budgetNanos = TimeUnit.SECONDS.toNanos(row[1] + 180);
            assertTrue("the job budget is the clamped timeout plus 180 s",
                seen.get().deadlineNanos() - after <= budgetNanos + TimeUnit.MILLISECONDS.toNanos(50));
            assertTrue(seen.get().deadlineNanos() - before > budgetNanos - TimeUnit.SECONDS.toNanos(5));
        }
    }

    @Test
    public void fastCleanAnswersInlineByteForByte()
    {
        assertEquals(DONE_JSON, tool((name, timeoutMs, hooks) -> DONE_JSON).execute(params("projectName", "X")));
    }

    @Test
    public void blockedCleanAnswersPendingAcceptedOnly()
    {
        JsonObject answer = json(tool(blocked(new AtomicInteger())).execute(params("projectName", "X",
            "waitSeconds", "0")));
        assertTrue(answer.get("success").getAsBoolean());
        assertEquals("running", answer.get("status").getAsString());
        assertNotNull(jobs.get(answer.get("jobId").getAsString()));
        String message = answer.get("message").getAsString();
        assertTrue(message, message.contains("get_job_status") && message.contains("cancel_job"));
        assertFalse(answer.has("projectsCleaned"));
        assertFalse(answer.has("projects"));
    }

    @Test(timeout = 5000)
    public void uiThreadCallerNeverWaits()
    {
        CleanProjectTool tool = new CleanProjectTool(jobs, blocked(new AtomicInteger()), () -> true);
        JsonObject answer = json(tool.execute(params("projectName", "X", "waitSeconds", "45")));
        assertEquals("running", answer.get("status").getAsString());
    }

    @Test
    public void duplicateOfTheSameScopeNamesTheRunningCleanAndRunsOnce()
    {
        AtomicInteger calls = new AtomicInteger();
        CleanProjectTool tool = tool(blocked(calls));
        Map<String, String> call = params("projectName", "X", "waitSeconds", "0");
        String first = json(tool.execute(call)).get("jobId").getAsString();
        JsonObject second = json(tool.execute(call));
        assertFalse(second.toString(), second.get("success").getAsBoolean());
        assertEquals(first, second.get("jobId").getAsString());
        assertFalse(second.has("blockingJobId"));
        release.countDown();
        assertEquals(Status.DONE, jobs.await(first, 5000).getStatus());
        assertEquals(1, calls.get());
    }

    @Test
    public void duplicateCleanAllRunsOnce()
    {
        AtomicInteger calls = new AtomicInteger();
        CleanProjectTool tool = tool(blocked(calls));
        String first = json(tool.execute(params("waitSeconds", "0"))).get("jobId").getAsString();
        JsonObject second = json(tool.execute(params("projectName", "", "waitSeconds", "0")));
        assertEquals(first, second.get("jobId").getAsString());
        release.countDown();
        assertEquals(Status.DONE, jobs.await(first, 5000).getStatus());
        assertEquals(1, calls.get());
    }

    @Test
    public void cleanOfAnotherScopeIsRefusedWithBlockingJobId()
    {
        AtomicInteger calls = new AtomicInteger();
        CleanProjectTool tool = tool(blocked(calls));
        String running = json(tool.execute(params("projectName", "X", "waitSeconds", "0"))).get("jobId")
            .getAsString();
        for (Map<String, String> other : List.of(params("projectName", "Y", "waitSeconds", "0"),
            params("waitSeconds", "0")))
        {
            JsonObject answer = json(tool.execute(other));
            assertFalse(answer.toString(), answer.get("success").getAsBoolean());
            assertEquals(running, answer.get("blockingJobId").getAsString());
            assertFalse(answer.has("jobId"));
        }
        // The runner counts on the worker thread: let the one admitted clean finish before counting.
        release.countDown();
        assertEquals(Status.DONE, jobs.await(running, 5000).getStatus());
        assertEquals("no second clean was started", 1, calls.get());
    }

    @Test
    public void refusalAfterTheOwnerEndedButItsBuildIsAliveSaysSo()
    {
        AtomicReference<Runnable> slot = new AtomicReference<>();
        CleanProjectTool tool = tool((name, timeoutMs, hooks) -> {
            slot.set(hooks.retainSlot().get());
            return DONE_JSON;
        });
        // the first call ends inline (DONE) but its CLEAN_BUILD is alive: the project stays held
        assertEquals(DONE_JSON, tool.execute(params("projectName", "X")));
        JsonObject answer = json(tool.execute(params("projectName", "Y", "waitSeconds", "0")));
        assertFalse(answer.toString(), answer.get("success").getAsBoolean());
        assertTrue(answer.toString(), answer.get("error").getAsString().contains("ended its wait"));
        assertTrue(answer.has("blockingJobId"));
        slot.get().run();
        assertEquals(DONE_JSON, settled(tool, params("projectName", "Y")));
    }

    @Test
    public void duplicateOfAFinishedHolderThatKeepsItsSlotIsNotReportedAsRunning()
    {
        AtomicReference<Runnable> slot = new AtomicReference<>();
        CleanProjectTool tool = tool((name, timeoutMs, hooks) -> {
            slot.set(hooks.retainSlot().get());
            return DONE_JSON;
        });
        assertEquals(DONE_JSON, tool.execute(params("projectName", "X")));
        JsonObject answer = json(tool.execute(params("projectName", "X", "waitSeconds", "0")));
        assertFalse(answer.toString(), answer.get("success").getAsBoolean());
        String error = answer.get("error").getAsString();
        assertTrue(error, error.contains("ended its wait"));
        assertFalse(error, error.contains("already running"));
        assertTrue(answer.toString(), answer.has("jobId"));
        assertFalse(answer.has("blockingJobId"));
        slot.get().run();
        assertEquals(DONE_JSON, settled(tool, params("projectName", "X")));
    }

    @Test
    public void revalidationCleanHandsItsJobOverWhenItOutlivesTheWaitAndTheJobEndsWithTheCleansJson()
    {
        AtomicInteger calls = new AtomicInteger();
        JsonObject answer = json(CleanProjectTool.revalidationClean(jobs, blocked(calls), "X", 60_000, 50));
        assertTrue("the pending answer is the tool's own: accepted, " + answer, answer.get("success").getAsBoolean());
        assertEquals("running", answer.get("status").getAsString());
        assertFalse("nothing is claimed cleaned yet", answer.has("projectsCleaned"));
        String id = answer.get("jobId").getAsString();
        release.countDown();
        JobSnapshot done = jobs.await(id, 5000);
        assertEquals(Status.DONE, done.getStatus());
        assertEquals("get_job_status delivers the clean's own JSON", DONE_JSON, String.valueOf(done.getResult()));
        assertEquals(1, calls.get());
    }

    @Test
    public void revalidationCleanThatEndsInTimeAnswersWithTheCleansOwnJson()
    {
        assertEquals(DONE_JSON, CleanProjectTool.revalidationClean(jobs, (name, timeoutMs, hooks) -> DONE_JSON, "X",
            60_000, 5_000));
    }

    /** The export before the clean starts a build of its own; nothing ran while the clean was refused. */
    @Test
    public void revalidationCleanWaitsForTheBuildTheExportStarted()
    {
        AtomicInteger calls = new AtomicInteger();
        assertEquals(DONE_JSON, CleanProjectTool.revalidationClean(jobs, (name, timeoutMs, hooks) -> {
            hooks.progress().accept("resolving");
            return calls.incrementAndGet() < 3 ? BUILDING_JSON : DONE_JSON;
        }, "X", 60_000, 10_000));
        assertEquals(3, calls.get());
    }

    /** A build that does not end: the refusal is the answer once the wait or the job's own budget has run out. */
    @Test
    public void revalidationCleanGivesUpOnABuildThatDoesNotEnd() throws Exception
    {
        AtomicLong clock = new AtomicLong();
        AtomicInteger calls = new AtomicInteger();
        CleanRunner building = (name, timeoutMs, hooks) -> {
            clock.addAndGet(TimeUnit.SECONDS.toNanos(30));
            calls.incrementAndGet();
            return BUILDING_JSON;
        };
        assertEquals(BUILDING_JSON, CleanProjectTool.cleanOnceBuildEnded(building, "X", 60_000,
            CleanProjectTool.CleanJobHooks.sync(60_000), new BoundedJob.Deadline(60_000, clock::get)));
        assertEquals("at 30 s of 60 it is repeated, at 60 s it is not", 2, calls.get());

        calls.set(0);
        CleanProjectTool.CleanJobHooks spent = new CleanProjectTool.CleanJobHooks(() -> true, () -> () -> { },
            line -> { }, System.nanoTime() - 1);
        assertEquals(BUILDING_JSON, CleanProjectTool.cleanOnceBuildEnded(building, "X", 60_000, spent,
            new BoundedJob.Deadline(3_600_000)));
        assertEquals("the job's own budget ends it too", 1, calls.get());
    }

    @Test
    public void revalidationCleanIsNotRepeatedForAnotherRefusal()
    {
        String unknown = BUILDING_JSON.replace("\"X\"", "");
        AtomicInteger calls = new AtomicInteger();
        assertEquals(unknown, CleanProjectTool.revalidationClean(jobs, (name, timeoutMs, hooks) -> {
            calls.incrementAndGet();
            return unknown;
        }, "X", 60_000, 10_000));
        assertEquals(1, calls.get());
    }

    @Test
    public void revalidationCleanIsNotRepeatedOnceItHasBegun()
    {
        AtomicInteger calls = new AtomicInteger();
        assertEquals(BUILDING_JSON, CleanProjectTool.revalidationClean(jobs, (name, timeoutMs, hooks) -> {
            calls.incrementAndGet();
            assertTrue(hooks.commit().getAsBoolean());
            return BUILDING_JSON;
        }, "X", 60_000, 10_000));
        assertEquals(1, calls.get());
    }

    @Test
    public void aRevalidationCleanWaitingForTheBuildCanBeCancelled() throws Exception
    {
        // Two runs: the job is past its first refusal and in the wait, or right before the next one.
        CountDownLatch refusals = new CountDownLatch(2);
        JsonObject answer = json(CleanProjectTool.revalidationClean(jobs, (name, timeoutMs, hooks) -> {
            refusals.countDown();
            return BUILDING_JSON;
        }, "X", 60_000, 0));
        String id = answer.get("jobId").getAsString();
        assertTrue("the clean is repeated while the project builds", refusals.await(10, TimeUnit.SECONDS));
        jobs.cancel(id);
        assertEquals(Status.CANCELLED, jobs.await(id, 5_000).getStatus());
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (jobs.get(id).isSlotHeld())
        {
            assertTrue("the wait must end with the job", System.nanoTime() - deadline < 0);
            Thread.yield();
        }
    }

    @Test
    public void cancelWhileQueuedNeverReachesTheRunnerAndFreesTheScope() throws Exception
    {
        try (BackgroundJobs single = new BackgroundJobs(10, 1))
        {
            CountDownLatch hold = new CountDownLatch(1);
            single.start("other", 60_000, "blocker", progress -> { hold.await(10, TimeUnit.SECONDS); return "ok"; }); //$NON-NLS-1$ //$NON-NLS-2$
            AtomicInteger calls = new AtomicInteger();
            CleanProjectTool tool = new CleanProjectTool(single, (name, timeoutMs, hooks) -> {
                calls.incrementAndGet();
                return DONE_JSON;
            }, () -> false);
            String id = json(tool.execute(params("projectName", "X", "waitSeconds", "0"))).get("jobId")
                .getAsString();
            assertEquals(CancellationOutcome.CANCELLED, single.cancel(id).getOutcome());
            hold.countDown();
            assertEquals(0, calls.get());
            JsonObject again = json(tool.execute(params("projectName", "X", "waitSeconds", "0")));
            if (again.has("jobId"))
            {
                String nextId = again.get("jobId").getAsString();
                assertNotEquals(id, nextId);
                JobSnapshot done = single.await(nextId, 5000);
                assertNotNull(again.toString(), done);
                assertEquals(Status.DONE, done.getStatus());
                assertEquals(DONE_JSON, done.getResult());
            }
            else
            {
                assertEquals(json(DONE_JSON), again);
            }
            assertEquals(1, calls.get());
        }
    }

    @Test
    public void cancelAfterCommitIsAlreadyCommittedAndTheCleanContinues() throws Exception
    {
        CountDownLatch committed = new CountDownLatch(1);
        CleanProjectTool tool = tool((name, timeoutMs, hooks) -> {
            assertTrue(hooks.commit().getAsBoolean());
            committed.countDown();
            assertTrue(release.await(10, TimeUnit.SECONDS));
            return DONE_JSON;
        });
        String id = json(tool.execute(params("projectName", "X", "waitSeconds", "0"))).get("jobId").getAsString();
        assertTrue(committed.await(5, TimeUnit.SECONDS));
        assertEquals(CancellationOutcome.ALREADY_COMMITTED, jobs.cancel(id).getOutcome());
        release.countDown();
        JobSnapshot done = jobs.await(id, 5000);
        assertEquals(Status.DONE, done.getStatus());
        assertEquals(DONE_JSON, done.getResult());
    }

    @Test
    public void budgetExpiryBeforeCommitIsARetrySafeFailureWithOwnerText()
    {
        var admission = CleanProjectJobs.admission(jobs, "X", 200);
        var submission = admission.startExclusive("X", false, progress -> {
            release.await(10, TimeUnit.SECONDS);
            return DONE_JSON;
        });
        JobSnapshot ended = jobs.await(submission.job().getId(), 5000);
        assertEquals(Status.FAILED, ended.getStatus());
        assertTrue(ended.getErrorMessage(), ended.getErrorMessage().startsWith("EDT did not start the clean build: "));
        assertTrue(ended.getErrorMessage(), ended.getErrorMessage().contains("Retrying is safe"));
        JsonObject answer = json(CleanProjectJobs.answer(ended, ended.getId()));
        assertFalse(answer.get("success").getAsBoolean());
        assertEquals(ended.getId(), answer.get("jobId").getAsString());
    }

    @Test
    public void budgetIsCountedFromSubmissionIncludingQueue() throws Exception
    {
        try (BackgroundJobs single = new BackgroundJobs(10, 1))
        {
            CountDownLatch hold = new CountDownLatch(1);
            single.start("other", 60_000, "blocker", progress -> { hold.await(10, TimeUnit.SECONDS); return "ok"; }); //$NON-NLS-1$ //$NON-NLS-2$
            AtomicReference<CleanJobHooks> seen = new AtomicReference<>();
            CleanProjectTool tool = new CleanProjectTool(single, (name, timeoutMs, hooks) -> {
                seen.set(hooks);
                return DONE_JSON;
            }, () -> false);
            String id = json(tool.execute(params("projectName", "X", "waitSeconds", "0", "timeout", "120")))
                .get("jobId").getAsString();
            long submitted = System.nanoTime();
            Thread.sleep(300);
            hold.countDown();
            assertEquals(Status.DONE, single.await(id, 5000).getStatus());
            long full = TimeUnit.SECONDS.toNanos(120 + 180);
            assertTrue("the queue time is already spent from the budget: the deadline is not restarted by the worker",
                seen.get().deadlineNanos() - submitted <= full + TimeUnit.MILLISECONDS.toNanos(50));
        }
    }

    @Test
    public void errorBeforeCommitIsARetrySafeFailure()
    {
        JsonObject answer = json(tool((name, timeoutMs, hooks) -> { throw new IllegalStateException("boom"); })
            .execute(params("projectName", "X")));
        assertFalse(answer.get("success").getAsBoolean());
        assertTrue(answer.toString(), answer.get("error").getAsString().contains("Retrying is safe"));
        assertFalse(answer.has("mutationOutcomeUnknown"));
        assertTrue(answer.has("jobId"));
    }

    @Test
    public void errorAfterCommitIsAMarkedUnknownFailure()
    {
        CleanProjectTool tool = tool((name, timeoutMs, hooks) -> {
            hooks.commit().getAsBoolean();
            throw new IllegalStateException("boom");
        });
        JsonObject answer = json(tool.execute(params("projectName", "X")));
        assertFalse(answer.get("success").getAsBoolean());
        assertTrue(answer.toString(), answer.get("mutationOutcomeUnknown").getAsBoolean());
        String id = answer.get("jobId").getAsString();
        assertEquals("mutationOutcomeUnknown", jobs.get(id).getErrorMarker());
    }

    @Test
    public void registryRejectionStartsNothingAndLeavesNoReservation()
    {
        jobs.close();
        CleanProjectTool tool = tool((name, timeoutMs, hooks) -> DONE_JSON);
        for (int i = 0; i < 2; i++)
        {
            JsonObject answer = json(tool.execute(params("projectName", "X")));
            assertFalse(answer.get("success").getAsBoolean());
            assertTrue(answer.toString(), answer.get("error").getAsString().startsWith("EDT did not start the clean build"));
            assertFalse(answer.has("blockingJobId"));
            assertFalse(answer.has("jobId"));
        }
    }

    @Test
    public void evictedJobAnswersUnknownOutcome()
    {
        JsonObject answer = json(CleanProjectJobs.answer(null, "gone"));
        assertFalse(answer.get("success").getAsBoolean());
        assertTrue(answer.get("mutationOutcomeUnknown").getAsBoolean());
        assertEquals("gone", answer.get("jobId").getAsString());
    }

    @Test
    public void jobResultKeepsEveryDomainFact()
    {
        String domain = "{\"success\":false,\"error\":\"restart unconfirmed\",\"phase\":\"lifecycleRestart\"," //$NON-NLS-1$
            + "\"mutationOutcomeUnknown\":true,\"notRestarted\":[\"X\"],\"restartStates\":[{\"project\":\"X\"}]," //$NON-NLS-1$
            + "\"lifecycleWaits\":{\"X\":\"timeout\"},\"recovered\":[],\"derivedData\":{\"X\":\"PENDING\"}}"; //$NON-NLS-1$
        // Held until the pending answer is read: a job that ends first is answered inline, without a jobId.
        CleanProjectTool tool = tool((name, timeoutMs, hooks) -> {
            assertTrue(release.await(10, TimeUnit.SECONDS));
            return domain;
        });
        String id = json(tool.execute(params("projectName", "X", "waitSeconds", "0"))).get("jobId").getAsString();
        release.countDown();
        JobSnapshot done = jobs.await(id, 5000);
        assertEquals(Status.DONE, done.getStatus());
        assertEquals(domain, done.getResult());
        String rendered = BackgroundJobRenderer.render(done);
        assertTrue(rendered, rendered.contains("## Result"));
        assertTrue(rendered, rendered.contains("lifecycleWaits") && rendered.contains("derivedData"));
        assertEquals(domain, CleanProjectJobs.answer(done, id));
    }

    @Test
    public void schemaDeclaresWaitSecondsAndPendingFields()
    {
        CleanProjectTool tool = new CleanProjectTool();
        JsonObject input = json(tool.getInputSchema()).getAsJsonObject("properties");
        assertTrue(input.has("waitSeconds"));
        assertTrue(input.getAsJsonObject("timeout").get("description").getAsString().contains("clamped"));
        JsonObject output = json(tool.getOutputSchema()).getAsJsonObject("properties");
        for (String key : new String[] { "jobId", "status", "blockingJobId" })
        {
            assertTrue(key, output.has(key));
        }
    }
}
