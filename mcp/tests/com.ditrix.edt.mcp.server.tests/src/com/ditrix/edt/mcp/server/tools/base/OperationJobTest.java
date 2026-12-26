// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.base;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.core.runtime.IStatus;
import org.junit.After;
import org.junit.Test;

import com.ditrix.edt.mcp.server.PluginLog;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.MutationMarkers;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.BackgroundJobPolling;
import com.ditrix.edt.mcp.server.utils.BackgroundJobAdmission;
import com.ditrix.edt.mcp.server.utils.BackgroundJobAdmission.ProjectUse;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.CancellationOutcome;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.Status;
import com.ditrix.edt.mcp.server.utils.CleanProjectJobs;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** The one job mode of the tools that run an operation of their own (#1080). */
public class OperationJobTest
{
    private static final String ANSWER = "{\"success\":true,\"action\":\"created\"}"; //$NON-NLS-1$

    private static final OperationJob.Call CALL = call(OperationJob.Hold.NOTHING, "Check list_projects."); //$NON-NLS-1$

    private static final OperationJob.Call ON_PROJECT = call(OperationJob.Hold.project("New"), "Check list_projects."); //$NON-NLS-1$ //$NON-NLS-2$

    private static final OperationJob.Call READ = call(OperationJob.Hold.NOTHING, null);

    private final BackgroundJobs jobs = new BackgroundJobs(10, 1);

    @After
    public void closeRegistry()
    {
        jobs.close();
    }

    private static OperationJob.Call call(OperationJob.Hold hold, String inspect)
    {
        return new OperationJob.Call("create_project", "the creation of project 'New'", inspect, //$NON-NLS-1$ //$NON-NLS-2$
            OperationJob.DEFAULT_BUDGET_MS, hold, Map.of("project", "New")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static OperationJob.Call onApplication(String id)
    {
        return call(new OperationJob.Hold("application '" + id + "'", id, ProjectUse.EXCLUSIVE, Set.of()), "Check it."); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    private static JsonObject json(String answer)
    {
        return JsonParser.parseString(answer).getAsJsonObject();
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

    @Test
    public void aJobThatEndsInTimeAnswersTheToolsJsonUnchanged()
    {
        assertEquals(ANSWER, OperationJob.run(jobs, CALL, 30, steps -> {
            assertTrue(steps.commit("Creating.")); //$NON-NLS-1$
            return ANSWER;
        }));
    }

    @Test
    public void aLongJobAnswersItsJobIdAndGetJobStatusDeliversTheSameAnswer()
    {
        CountDownLatch committed = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(1);
        JsonObject pending = json(OperationJob.run(jobs, CALL, 0, steps -> {
            steps.commit("Creating."); //$NON-NLS-1$
            committed.countDown();
            await(finish);
            return ANSWER;
        }));
        assertTrue(pending.toString(), pending.get("success").getAsBoolean()); //$NON-NLS-1$
        assertEquals("running", pending.get("status").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("New", pending.get("project").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        String id = pending.get("jobId").getAsString(); //$NON-NLS-1$

        await(committed);
        String running = json(OperationJob.await(jobs, CALL, id, 0)).get("message").getAsString(); //$NON-NLS-1$
        assertTrue(running, running.contains("get_job_status") && running.contains("do not call create_project again")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(running, running.contains("which has begun") && running.contains("Check list_projects.")); //$NON-NLS-1$ //$NON-NLS-2$

        // Past the commit nothing recalls the work.
        assertEquals(CancellationOutcome.ALREADY_COMMITTED, jobs.cancel(id).getOutcome());
        finish.countDown();
        JobSnapshot done = BackgroundJobPolling.poll(jobs, id, 30);
        assertEquals(Status.DONE, done.getStatus());
        assertEquals(ANSWER, done.getResult());
    }

    /** The UI thread must not wait for a job: EDT would freeze, and the job may need that thread to end. */
    @Test(timeout = 20_000)
    public void aCallerOnTheUiThreadGetsTheRunningJobWithoutWaiting()
    {
        CountDownLatch finish = new CountDownLatch(1);
        String id = json(OperationJob.run(jobs, READ, 0, steps -> {
            await(finish);
            return ANSWER;
        })).get("jobId").getAsString(); //$NON-NLS-1$
        try
        {
            assertEquals("running", OperationJob.await(jobs, READ, id, 45, job -> job.getStatus().value(), true)); //$NON-NLS-1$
        }
        finally
        {
            finish.countDown();
        }
        assertEquals(ANSWER, OperationJob.await(jobs, READ, id, 45, job -> "still running", false)); //$NON-NLS-1$
    }

    /** #1651: a read has nothing to commit, so what it had found by its cancellation is its answer. */
    @Test
    public void aCancelledReadAnswersTheReportItHandedIn()
    {
        CountDownLatch started = new CountDownLatch(1);
        String id = json(OperationJob.run(jobs, READ, 0, steps -> {
            started.countDown();
            await(new CountDownLatch(1)); // Ended by the cancellation's interrupt.
            steps.cancellationResult("partial"); //$NON-NLS-1$
            return "partial"; //$NON-NLS-1$
        })).get("jobId").getAsString(); //$NON-NLS-1$
        await(started);

        assertEquals(CancellationOutcome.CANCELLED, jobs.cancel(id).getOutcome());

        JobSnapshot ended = BackgroundJobPolling.poll(jobs, id, 30);
        assertEquals(Status.CANCELLED, ended.getStatus());
        assertEquals("partial", ended.getResult()); //$NON-NLS-1$
        assertEquals("partial", OperationJob.render(READ, ended)); //$NON-NLS-1$
    }

    @Test
    public void aCancelBeforeTheCommitWinsAndNothingIsChanged()
    {
        CountDownLatch started = new CountDownLatch(1);
        AtomicBoolean changed = new AtomicBoolean();
        String id = json(OperationJob.run(jobs, CALL, 0, steps -> {
            started.countDown();
            await(new CountDownLatch(1)); // Ended by the cancellation's interrupt.
            if (steps.commit("Creating.")) //$NON-NLS-1$
            {
                changed.set(true);
            }
            return null;
        })).get("jobId").getAsString(); //$NON-NLS-1$
        await(started);
        assertEquals(CancellationOutcome.CANCELLED, jobs.cancel(id).getOutcome());

        JobSnapshot cancelled = BackgroundJobPolling.poll(jobs, id, 30);
        assertEquals(Status.CANCELLED, cancelled.getStatus());
        assertFalse(changed.get());
        JsonObject answer = json(OperationJob.render(CALL, cancelled));
        assertFalse(answer.get("success").getAsBoolean()); //$NON-NLS-1$
        assertTrue(answer.toString(), answer.get("error").getAsString() //$NON-NLS-1$
            .contains(McpConstants.NOTHING_RAN_RETRY_IS_SAFE));
        assertFalse(answer.has(ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN));
        // get_job_status shows the same answer.
        assertEquals(OperationJob.render(CALL, cancelled), cancelled.getResult());
    }

    @Test
    public void anErrorSaysThatSomethingMayHaveChangedOnlyAfterTheCommit()
    {
        String error = ToolResult.error("refused").toJson(); //$NON-NLS-1$
        assertEquals(error, OperationJob.run(jobs, CALL, 30, steps -> steps.markUnproven(error)));
        // A tool that marks every error itself is believed: its unmarked error proves that nothing changed.
        assertEquals(error, OperationJob.run(jobs, CALL, 30, steps -> {
            steps.commit("Creating."); //$NON-NLS-1$
            return error;
        }));

        AtomicReference<String> id = new AtomicReference<>();
        JsonObject after = json(OperationJob.run(jobs, CALL, 30, steps -> {
            steps.commit("Creating."); //$NON-NLS-1$
            id.set(jobs.running().get(0).getId());
            return steps.markUnproven(error);
        }));
        assertEquals("refused", after.get("error").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(after.toString(), after.get(ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN).getAsBoolean());
        assertEquals(ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN, jobs.get(id.get()).getErrorMarker());

        // A stronger statement of the tool itself stays.
        JsonObject known = json(OperationJob.run(jobs, CALL, 30, steps -> {
            steps.commit("Creating."); //$NON-NLS-1$
            return steps.markUnproven(ToolResult.errorAfterMutation("created, not bound").toJson()); //$NON-NLS-1$
        }));
        assertTrue(known.toString(), known.get(ToolResult.KEY_MUTATION_COMMITTED).getAsBoolean());
        assertFalse(known.toString(), known.has(ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN));
    }

    @Test
    public void aFailureThrownAfterTheCommitNamesWhatToCheck()
    {
        JsonObject answer;
        List<IStatus> logged;
        try (PluginLog log = PluginLog.of(status -> true))
        {
            answer = json(OperationJob.run(jobs, CALL, 30, steps -> {
                steps.commit("Creating."); //$NON-NLS-1$
                throw new IllegalStateException("password-do-not-echo", //$NON-NLS-1$
                    new IllegalArgumentException("connection string with password-do-not-echo")); //$NON-NLS-1$
            }));
            logged = log.records();
        }
        assertEquals(1, logged.size());
        StringWriter text = new StringWriter();
        logged.get(0).getException().printStackTrace(new PrintWriter(text, true));
        String line = logged.get(0).getMessage() + text;
        assertFalse(line, line.contains("password-do-not-echo")); //$NON-NLS-1$
        assertTrue(line, line.contains("java.lang.IllegalStateException") //$NON-NLS-1$
            && line.contains("java.lang.IllegalArgumentException") && line.contains("OperationJobTest.java")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(answer.toString(), answer.get(ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN).getAsBoolean());
        assertTrue(answer.toString(), answer.get("error").getAsString().contains("Check list_projects.")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(answer.toString(), answer.toString().contains("password-do-not-echo")); //$NON-NLS-1$
    }

    @Test
    public void aProjectHeldByAnotherJobIsNotTakenTwiceAndIsFreeAfterIt()
    {
        CountDownLatch finish = new CountDownLatch(1);
        JobSnapshot first = OperationJob.start(jobs, ON_PROJECT, steps -> {
            await(finish);
            return ANSWER;
        });
        String busy = OperationJob.busyRefusal(jobs, ON_PROJECT);
        assertEquals(first.getId(), json(busy).get("blockingJobId").getAsString()); //$NON-NLS-1$
        assertTrue(busy, ToolResult.isErrorPayload(busy) && busy.contains(McpConstants.NOTHING_RAN));
        assertFalse("the holder is not this call's job", json(busy).has("jobId")); //$NON-NLS-1$ //$NON-NLS-2$
        try
        {
            OperationJob.start(jobs, ON_PROJECT, steps -> ANSWER);
            throw new AssertionError("the project is held"); //$NON-NLS-1$
        }
        catch (OperationJob.Refused held)
        {
            assertEquals(busy, held.answer());
        }
        finish.countDown();
        assertEquals(ANSWER, OperationJob.await(jobs, ON_PROJECT, first.getId(), 30));
        assertNull(OperationJob.busyRefusal(jobs, ON_PROJECT));
        assertEquals(ANSWER, OperationJob.run(jobs, ON_PROJECT, 30, steps -> ANSWER));
    }

    @Test
    public void aRefusalNamesTheHoldersOperationAndClaimsNothingAboutItsState()
    {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(1);
        JobSnapshot holder = OperationJob.start(jobs, ON_PROJECT, steps -> {
            assertTrue(steps.commit("Creating.")); //$NON-NLS-1$
            started.countDown();
            await(finish);
            return ANSWER;
        });
        await(started);
        String busy = json(OperationJob.busyRefusal(jobs, ON_PROJECT)).get("error").getAsString(); //$NON-NLS-1$
        String clean = json(CleanProjectJobs.refusal(new BackgroundJobAdmission.Submission(jobs.get(holder.getId()), false),
            "P")).get("error").getAsString(); //$NON-NLS-1$ //$NON-NLS-2$
        finish.countDown();
        for (String refusal : List.of(busy, clean))
        {
            assertTrue(refusal, refusal.contains("(job " + holder.getId() + ", " + ON_PROJECT.operation() + ")")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            assertFalse(refusal, refusal.contains("Accepted") || refusal.contains("changed yet")); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    @Test
    public void anApplicationIsHeldAgainstItsToolAndAnotherApplicationIsFree()
    {
        CountDownLatch release = new CountDownLatch(1);
        String jobId = json(OperationJob.run(jobs, onApplication("app"), 0, steps -> { //$NON-NLS-1$
            await(release);
            return ANSWER;
        })).get("jobId").getAsString(); //$NON-NLS-1$

        String busy = OperationJob.busyRefusal(jobs, onApplication("app")); //$NON-NLS-1$
        assertEquals(jobId, json(busy).get("blockingJobId").getAsString()); //$NON-NLS-1$
        assertTrue(busy, ToolResult.isErrorPayload(busy));
        assertNull(OperationJob.busyRefusal(jobs, onApplication("other"))); //$NON-NLS-1$
        assertEquals(busy, OperationJob.run(jobs, onApplication("app"), 45, steps -> { //$NON-NLS-1$
            throw new AssertionError("a second operation must not run"); //$NON-NLS-1$
        }));

        release.countDown();
        assertEquals(Status.DONE, jobs.await(jobId, 30_000L).getStatus());
        assertNull(OperationJob.busyRefusal(jobs, onApplication("app"))); //$NON-NLS-1$
    }

    @Test
    public void anErrorThrownAfterTheCommitHasAnUnknownOutcomeAndBeforeItNone()
    {
        AtomicReference<String> id = new AtomicReference<>();
        JsonObject after = json(OperationJob.run(jobs, CALL, 30, steps -> {
            steps.commit("Creating."); //$NON-NLS-1$
            id.set(jobs.running().get(0).getId());
            throw new NoClassDefFoundError("half way"); //$NON-NLS-1$
        }));
        assertTrue(after.toString(), after.get(ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN).getAsBoolean());
        assertFalse(after.toString(), after.toString().contains(McpConstants.NOTHING_RAN));
        // get_job_status shows the same answer and marker.
        assertEquals(after, json(jobs.get(id.get()).getErrorMessage()));
        assertEquals(ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN, jobs.get(id.get()).getErrorMarker());

        JsonObject before = json(OperationJob.run(jobs, CALL, 30, steps -> {
            throw new NoClassDefFoundError("half way"); //$NON-NLS-1$
        }));
        assertFalse(before.toString(), before.has(ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN));
        assertTrue(before.toString(), before.get("error").getAsString() //$NON-NLS-1$
            .endsWith(McpConstants.NOTHING_RAN_RETRY_IS_SAFE));
    }

    @Test
    public void aLostRecordOfAReadHasNoUnknownOutcomeAndItsRunningAnswerCanBeCancelled()
    {
        assertFalse(json(OperationJob.render(READ, null)).has(ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN));
        CountDownLatch finish = new CountDownLatch(1);
        String message = json(OperationJob.run(jobs, READ, 0, steps -> {
            await(finish);
            return ANSWER;
        })).get("message").getAsString(); //$NON-NLS-1$
        finish.countDown();
        assertTrue(message, message.contains("cancel_job can stop it: it changes nothing.")); //$NON-NLS-1$
    }

    @Test
    public void theMarkerOfAnErrorIsItsStrongestEvidence()
    {
        assertEquals("mutationCommitted", MutationMarkers.markerOf(ToolResult.errorAfterMutation("x").toJson())); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("mutationOutcomeUnknown", //$NON-NLS-1$
            MutationMarkers.markerOf(ToolResult.errorWithUnknownMutationOutcome("x").toJson())); //$NON-NLS-1$
        assertNull(MutationMarkers.markerOf(ToolResult.error("x").toJson())); //$NON-NLS-1$
        assertNull(MutationMarkers.markerOf(ToolResult.success().put("mutationCommitted", true).toJson())); //$NON-NLS-1$
        assertNull(MutationMarkers.markerOf(null));
    }

    @Test
    public void aStoppedRegistryStartsNothingAndALostRecordIsAnUnknownOutcome()
    {
        jobs.close();
        String refused = OperationJob.run(jobs, CALL, 0, steps -> ANSWER);
        assertTrue(refused, json(refused).get("error").getAsString().endsWith(McpConstants.NOTHING_RAN_RETRY_IS_SAFE)); //$NON-NLS-1$
        JsonObject lost = json(OperationJob.render(CALL, null));
        assertTrue(lost.toString(), lost.get(ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN).getAsBoolean());
    }

    @Test
    public void theWaitIsAnIntegerFromZeroToTheAnswerBudget()
    {
        assertEquals(Integer.valueOf(20), OperationJob.readWaitSeconds(Map.of()));
        assertEquals(Integer.valueOf(0), OperationJob.readWaitSeconds(Map.of("waitSeconds", "0"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(Integer.valueOf(45), OperationJob.readWaitSeconds(Map.of("waitSeconds", "45"))); //$NON-NLS-1$ //$NON-NLS-2$
        Map<String, String> tooLong = Map.of("waitSeconds", "46"); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(OperationJob.readWaitSeconds(tooLong));
        assertTrue(OperationJob.waitSecondsError(tooLong).contains("0 to 45")); //$NON-NLS-1$
    }
}
