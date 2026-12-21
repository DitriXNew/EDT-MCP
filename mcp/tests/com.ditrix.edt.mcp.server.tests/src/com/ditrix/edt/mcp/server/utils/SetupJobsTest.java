// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.After;
import org.junit.Test;

import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.CancellationOutcome;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.Status;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** The job mode shared by create_project, create_infobase and delete_infobase (#1080). */
public class SetupJobsTest
{
    private static final String ANSWER = "{\"success\":true,\"action\":\"created\"}"; //$NON-NLS-1$

    private static final SetupJobs.Call CALL = new SetupJobs.Call("create_project", "the creation of project 'New'", //$NON-NLS-1$ //$NON-NLS-2$
        "Check list_projects.", Map.of("project", "New")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

    private final BackgroundJobs jobs = new BackgroundJobs(10, 1);

    @After
    public void closeRegistry()
    {
        jobs.close();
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
        assertEquals(ANSWER, SetupJobs.run(jobs, CALL, 30, steps -> {
            assertTrue(steps.commit("Creating.")); //$NON-NLS-1$
            return ANSWER;
        }));
    }

    @Test
    public void aLongJobAnswersItsJobIdAndGetJobStatusDeliversTheSameAnswer()
    {
        CountDownLatch committed = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(1);
        JsonObject pending = json(SetupJobs.run(jobs, CALL, 0, steps -> {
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
        String running = json(SetupJobs.await(jobs, CALL, id, 0)).get("message").getAsString(); //$NON-NLS-1$
        assertTrue(running, running.contains("get_job_status") && running.contains("do not call create_project again")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(running, running.contains("which has begun") && running.contains("Check list_projects.")); //$NON-NLS-1$ //$NON-NLS-2$

        // Past the commit nothing recalls the work.
        assertEquals(CancellationOutcome.ALREADY_COMMITTED, jobs.cancel(id).getOutcome());
        finish.countDown();
        JobSnapshot done = BackgroundJobPolling.poll(jobs, id, 30);
        assertEquals(Status.DONE, done.getStatus());
        assertEquals(ANSWER, done.getResult());
    }

    @Test
    public void aCancelBeforeTheCommitWinsAndNothingIsChanged()
    {
        CountDownLatch started = new CountDownLatch(1);
        AtomicBoolean changed = new AtomicBoolean();
        String id = json(SetupJobs.run(jobs, CALL, 0, steps -> {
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
        JsonObject answer = json(SetupJobs.render(CALL, cancelled));
        assertFalse(answer.get("success").getAsBoolean()); //$NON-NLS-1$
        assertTrue(answer.toString(), answer.get("error").getAsString() //$NON-NLS-1$
            .contains(McpConstants.NOTHING_RAN_RETRY_IS_SAFE));
        assertFalse(answer.has(ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN));
        // get_job_status shows the same answer.
        assertEquals(SetupJobs.render(CALL, cancelled), cancelled.getResult());
    }

    @Test
    public void anErrorSaysThatSomethingMayHaveChangedOnlyAfterTheCommit()
    {
        String error = ToolResult.error("refused").toJson(); //$NON-NLS-1$
        assertEquals(error, SetupJobs.run(jobs, CALL, 30, steps -> error));

        AtomicReference<String> id = new AtomicReference<>();
        JsonObject after = json(SetupJobs.run(jobs, CALL, 30, steps -> {
            steps.commit("Creating."); //$NON-NLS-1$
            id.set(jobs.running().get(0).getId());
            return error;
        }));
        assertEquals("refused", after.get("error").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(after.toString(), after.get(ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN).getAsBoolean());
        assertEquals(ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN, jobs.get(id.get()).getErrorMarker());

        // A stronger statement of the tool itself stays.
        JsonObject known = json(SetupJobs.run(jobs, CALL, 30, steps -> {
            steps.commit("Creating."); //$NON-NLS-1$
            return ToolResult.errorAfterMutation("created, not bound").toJson(); //$NON-NLS-1$
        }));
        assertTrue(known.toString(), known.get(ToolResult.KEY_MUTATION_COMMITTED).getAsBoolean());
        assertFalse(known.toString(), known.has(ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN));
    }

    @Test
    public void aFailureThrownAfterTheCommitNamesWhatToCheck()
    {
        JsonObject answer = json(SetupJobs.run(jobs, CALL, 30, steps -> {
            steps.commit("Creating."); //$NON-NLS-1$
            throw new IllegalStateException("password-do-not-echo"); //$NON-NLS-1$
        }));
        assertTrue(answer.toString(), answer.get(ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN).getAsBoolean());
        assertTrue(answer.toString(), answer.get("error").getAsString().contains("Check list_projects.")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(answer.toString(), answer.toString().contains("password-do-not-echo")); //$NON-NLS-1$
    }

    @Test
    public void aProjectHeldByAnotherJobIsNotTakenTwiceAndIsFreeAfterIt()
    {
        CountDownLatch finish = new CountDownLatch(1);
        JobSnapshot first = SetupJobs.startOnProject(jobs, CALL, "New", steps -> { //$NON-NLS-1$
            await(finish);
            return ANSWER;
        });
        try
        {
            SetupJobs.startOnProject(jobs, CALL, "New", steps -> ANSWER); //$NON-NLS-1$
            throw new AssertionError("the project is held"); //$NON-NLS-1$
        }
        catch (java.util.concurrent.RejectedExecutionException held)
        {
            JsonObject refusal = json(SetupJobs.notStarted(CALL, held));
            assertTrue(refusal.toString(), refusal.get("error").getAsString().contains(first.getId())); //$NON-NLS-1$
        }
        finish.countDown();
        assertEquals(ANSWER, SetupJobs.await(jobs, CALL, first.getId(), 30));
        assertEquals(ANSWER, SetupJobs.await(jobs, CALL,
            SetupJobs.startOnProject(jobs, CALL, "New", steps -> ANSWER).getId(), 30)); //$NON-NLS-1$
    }

    @Test
    public void aStoppedRegistryStartsNothingAndALostRecordIsAnUnknownOutcome()
    {
        jobs.close();
        String refused = SetupJobs.run(jobs, CALL, 0, steps -> ANSWER);
        assertTrue(refused, refused.contains(McpConstants.NOTHING_RAN_RETRY_IS_SAFE));
        JsonObject lost = json(SetupJobs.render(CALL, null));
        assertTrue(lost.toString(), lost.get(ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN).getAsBoolean());
    }

    @Test
    public void theWaitIsAnIntegerFromZeroToTheAnswerBudget()
    {
        assertEquals(Integer.valueOf(20), SetupJobs.readWaitSeconds(Map.of()));
        assertEquals(Integer.valueOf(0), SetupJobs.readWaitSeconds(Map.of("waitSeconds", "0"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(Integer.valueOf(45), SetupJobs.readWaitSeconds(Map.of("waitSeconds", "45"))); //$NON-NLS-1$ //$NON-NLS-2$
        Map<String, String> tooLong = Map.of("waitSeconds", "46"); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(SetupJobs.readWaitSeconds(tooLong));
        assertTrue(SetupJobs.waitSecondsError(tooLong).contains("0 to 45")); //$NON-NLS-1$
    }
}
