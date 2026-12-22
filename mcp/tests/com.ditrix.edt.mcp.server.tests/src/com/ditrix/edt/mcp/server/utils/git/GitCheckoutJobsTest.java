// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils.git;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.core.runtime.ICoreRunnable;
import org.eclipse.core.runtime.jobs.Job;
import org.junit.After;
import org.junit.Test;

import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.ApplicationUpdateJobs;
import com.ditrix.edt.mcp.server.utils.BackgroundJobAdmission;
import com.ditrix.edt.mcp.server.utils.BackgroundJobPolling;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.CancellationOutcome;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.BranchBindingLock;
import com.ditrix.edt.mcp.server.utils.McpJobs;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** The job mode of switch_git_branch and create_git_branch's checkout (#1080). */
public class GitCheckoutJobsTest
{
    private static final String TOOL = "switch_git_branch"; //$NON-NLS-1$
    private static final String ANSWER = "{\"success\":true,\"previousBranch\":\"main\",\"branch\":\"feature\"}"; //$NON-NLS-1$
    private static final String CANCELLED = ToolResult.error("cancelled while waiting for the lock").toJson(); //$NON-NLS-1$
    private static final String BUDGET = ToolResult.error("budget ran out before the checkout").toJson(); //$NON-NLS-1$

    private final List<BackgroundJobs> registries = new ArrayList<>();

    @After
    public void closeRegistries()
    {
        registries.forEach(BackgroundJobs::close);
    }

    private BackgroundJobs jobs()
    {
        BackgroundJobs jobs = new BackgroundJobs(10, 2);
        registries.add(jobs);
        return jobs;
    }

    private static GitCheckoutJobs.Call call(String project)
    {
        Map<String, Object> identity = new LinkedHashMap<>();
        identity.put("branch", "feature"); //$NON-NLS-1$ //$NON-NLS-2$
        return new GitCheckoutJobs.Call(TOOL, project, "Accepted: waiting for the lock.", CANCELLED, //$NON-NLS-1$
            "The job is gone.", identity); //$NON-NLS-1$
    }

    private static String run(BackgroundJobAdmission admission, GitCheckoutJobs.Call call, int wait,
        GitCheckoutJobs.Work work)
    {
        return GitCheckoutJobs.run(admission, call, List.of(call.projectName()), "refreshing", wait, work, //$NON-NLS-1$
            reason -> GitCheckoutJobs.nothingChanged(TOOL, reason));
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
            throw new AssertionError(e);
        }
    }

    @Test
    public void aJobThatEndsInTimeAnswersTheToolsJsonWithItsJobIdAndStatus()
    {
        BackgroundJobs jobs = jobs();
        GitCheckoutJobs.Call call = call("A"); //$NON-NLS-1$

        String answer = run(GitCheckoutJobs.admission(jobs, call, BUDGET), call, 30, steps -> {
            assertTrue(steps.beforeCheckout());
            return ANSWER;
        });

        JsonObject result = json(answer);
        assertTrue(answer, result.get("success").getAsBoolean()); //$NON-NLS-1$
        assertEquals("feature", result.get("branch").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("main", result.get("previousBranch").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("done", result.get(GitJobAnswer.KEY_STATUS).getAsString()); //$NON-NLS-1$
        assertTrue(answer, result.has(GitJobAnswer.KEY_JOB_ID));
    }

    @Test
    public void aLongJobAnswersItsJobIdAndStageAndGetJobStatusDeliversTheAnswer()
    {
        BackgroundJobs jobs = jobs();
        GitCheckoutJobs.Call call = call("B"); //$NON-NLS-1$
        CountDownLatch reached = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(1);

        String pending = run(GitCheckoutJobs.admission(jobs, call, BUDGET), call, 0, steps -> {
            assertTrue(steps.beforeCheckout());
            steps.reached("Waiting for EDT to load the branch."); //$NON-NLS-1$
            reached.countDown();
            await(finish);
            return ANSWER;
        });

        JsonObject running = json(pending);
        assertTrue(pending, running.get("success").getAsBoolean()); //$NON-NLS-1$
        assertEquals("running", running.get(GitJobAnswer.KEY_STATUS).getAsString()); //$NON-NLS-1$
        assertEquals("feature", running.get("branch").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        String nextStep = running.get(GitJobAnswer.KEY_NEXT_STEP).getAsString();
        assertTrue(nextStep, nextStep.contains("get_job_status")); //$NON-NLS-1$
        assertTrue(nextStep, nextStep.contains(GitCheckoutJobs.CANCEL_SCOPE));
        assertTrue(nextStep, nextStep.contains("list_git_branches") && nextStep.contains("list_projects")); //$NON-NLS-1$ //$NON-NLS-2$
        String id = running.get(GitJobAnswer.KEY_JOB_ID).getAsString();

        await(reached);
        // The stage the job reached is what a later running answer names.
        assertTrue(GitCheckoutJobs.render(call, "Waiting for EDT to load the branch.", jobs.get(id)) //$NON-NLS-1$
            .contains("Waiting for EDT to load the branch.")); //$NON-NLS-1$
        // A second checkout of the same project is not admitted while the first runs.
        String second = run(GitCheckoutJobs.admission(jobs, call, BUDGET), call, 0, steps -> ANSWER);
        assertTrue(second, ToolResult.isErrorPayload(second));
        assertTrue(second, second.contains(id));

        finish.countDown();
        JobSnapshot done = BackgroundJobPolling.await(jobs, id, 30);
        assertEquals(BackgroundJobs.Status.DONE, done.getStatus());
        assertEquals(ANSWER, done.getResult());
        JsonObject finished = json(GitCheckoutJobs.render(call, "", done)); //$NON-NLS-1$
        assertEquals("done", finished.get(GitJobAnswer.KEY_STATUS).getAsString()); //$NON-NLS-1$
        assertEquals(id, finished.get(GitJobAnswer.KEY_JOB_ID).getAsString());
    }

    @Test
    public void anErrorAfterTheCheckoutKeepsItsMutationMarkerInTheJobAndTheAnswer()
    {
        BackgroundJobs jobs = jobs();
        GitCheckoutJobs.Call call = call("C"); //$NON-NLS-1$

        String answer = run(GitCheckoutJobs.admission(jobs, call, BUDGET), call, 30, steps -> {
            assertTrue(steps.beforeCheckout());
            return ToolResult.errorAfterMutation("Switched, but moved away meanwhile.").toJson(); //$NON-NLS-1$
        });

        JsonObject result = json(answer);
        assertFalse(answer, result.get("success").getAsBoolean()); //$NON-NLS-1$
        assertTrue(answer, result.get(ToolResult.KEY_MUTATION_COMMITTED).getAsBoolean());
        assertEquals("failed", result.get(GitJobAnswer.KEY_STATUS).getAsString()); //$NON-NLS-1$
        JobSnapshot failed = jobs.get(result.get(GitJobAnswer.KEY_JOB_ID).getAsString());
        assertEquals(ToolResult.KEY_MUTATION_COMMITTED, failed.getErrorMarker());
    }

    @Test
    public void aCancelBeforeTheCheckoutWinsAndTheCheckoutIsNeverScheduled()
    {
        BackgroundJobs jobs = jobs();
        GitCheckoutJobs.Call call = call("D"); //$NON-NLS-1$
        CountDownLatch waiting = new CountDownLatch(1);
        CountDownLatch proceed = new CountDownLatch(1);
        AtomicInteger scheduled = new AtomicInteger();
        CountDownLatch ended = new CountDownLatch(1);

        String pending = run(GitCheckoutJobs.admission(jobs, call, BUDGET), call, 0, steps -> {
            try
            {
                waiting.countDown();
                proceed.await(30, TimeUnit.SECONDS);
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
            }
            try
            {
                if (!steps.beforeCheckout())
                {
                    return null;
                }
                scheduled.incrementAndGet();
                return ANSWER;
            }
            finally
            {
                ended.countDown();
            }
        });
        String id = json(pending).get(GitJobAnswer.KEY_JOB_ID).getAsString();
        await(waiting);

        assertEquals(CancellationOutcome.CANCELLED, jobs.cancel(id).getOutcome());
        proceed.countDown();
        await(ended);

        assertEquals(0, scheduled.get());
        JobSnapshot cancelled = BackgroundJobPolling.await(jobs, id, 30);
        assertEquals(BackgroundJobs.Status.CANCELLED, cancelled.getStatus());
        JsonObject answer = json(GitCheckoutJobs.render(call, "", cancelled)); //$NON-NLS-1$
        assertEquals("cancelled while waiting for the lock", answer.get("error").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("cancelled", answer.get(GitJobAnswer.KEY_STATUS).getAsString()); //$NON-NLS-1$
    }

    @Test
    public void aCancelAfterTheCheckoutIsScheduledIsRefusedAndTheJobReportsItsOwnOutcome()
    {
        BackgroundJobs jobs = jobs();
        GitCheckoutJobs.Call call = call("E"); //$NON-NLS-1$
        CountDownLatch committed = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(1);

        String pending = run(GitCheckoutJobs.admission(jobs, call, BUDGET), call, 0, steps -> {
            assertTrue(steps.beforeCheckout());
            committed.countDown();
            await(finish);
            return ANSWER;
        });
        String id = json(pending).get(GitJobAnswer.KEY_JOB_ID).getAsString();
        await(committed);

        assertEquals(CancellationOutcome.ALREADY_COMMITTED, jobs.cancel(id).getOutcome());
        finish.countDown();

        JobSnapshot done = BackgroundJobPolling.await(jobs, id, 30);
        assertEquals(BackgroundJobs.Status.DONE, done.getStatus());
        assertEquals(ANSWER, done.getResult());
    }

    @Test
    public void aBudgetThatRunsOutBeforeTheCheckoutFailsTheJobWithItsOwnErrorAndNothingIsScheduled()
    {
        BackgroundJobs jobs = jobs();
        GitCheckoutJobs.Call call = call("F"); //$NON-NLS-1$
        AtomicInteger scheduled = new AtomicInteger();
        CountDownLatch ended = new CountDownLatch(1);

        String pending = run(GitCheckoutJobs.admission(jobs, call, BUDGET, 200), call, 0, steps -> {
            try
            {
                // Held until the budget runs out and interrupts it; the handshake below then decides.
                new CountDownLatch(1).await(30, TimeUnit.SECONDS);
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
            }
            try
            {
                if (!steps.beforeCheckout())
                {
                    return null;
                }
                scheduled.incrementAndGet();
                return ANSWER;
            }
            finally
            {
                ended.countDown();
            }
        });
        String id = json(pending).get(GitJobAnswer.KEY_JOB_ID).getAsString();
        await(ended);

        assertEquals(0, scheduled.get());
        JobSnapshot failed = BackgroundJobPolling.await(jobs, id, 30);
        assertEquals(BackgroundJobs.Status.FAILED, failed.getStatus());
        JsonObject answer = json(GitCheckoutJobs.render(call, "", failed)); //$NON-NLS-1$
        assertEquals("budget ran out before the checkout", answer.get("error").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void aLostJobIsReportedWithAnUnknownOutcome()
    {
        JsonObject answer = json(GitCheckoutJobs.render(call("G"), "", null)); //$NON-NLS-1$ //$NON-NLS-2$

        assertTrue(answer.get(ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN).getAsBoolean());
        assertEquals("The job is gone.", answer.get("error").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * The branch-binding lock is taken and released on the job's own thread, so a job that outlives its call still
     * releases it - here a job cancelled while it held the lock, before its checkout was scheduled.
     */
    @Test(timeout = 60_000)
    public void theJobReleasesTheBranchBindingLockAfterItsCallHasReturned() throws Exception
    {
        BackgroundJobs jobs = jobs();
        GitCheckoutJobs.Call call = call("H"); //$NON-NLS-1$
        CountDownLatch held = new CountDownLatch(1);
        AtomicReference<GitCheckoutSupport.CheckoutOutcome> outcome = new AtomicReference<>();
        CountDownLatch ended = new CountDownLatch(1);

        String pending = run(GitCheckoutJobs.admission(jobs, call, BUDGET), call, 0, steps -> {
            try
            {
                outcome.set(GitCheckoutSupport.checkout(null, null, "refs/heads/feature", //$NON-NLS-1$
                    new GitCheckoutSupport.CheckoutSteps()
                    {
                        @Override
                        public boolean beforeCheckout()
                        {
                            held.countDown();
                            try
                            {
                                new CountDownLatch(1).await(30, TimeUnit.SECONDS);
                            }
                            catch (InterruptedException e)
                            {
                                Thread.currentThread().interrupt();
                            }
                            return steps.beforeCheckout();
                        }
                    }));
                return outcome.get().abandoned() ? null : ANSWER;
            }
            finally
            {
                ended.countDown();
            }
        });
        String id = json(pending).get(GitJobAnswer.KEY_JOB_ID).getAsString();
        await(held);
        assertEquals("running", json(pending).get(GitJobAnswer.KEY_STATUS).getAsString()); //$NON-NLS-1$

        assertEquals(CancellationOutcome.CANCELLED, jobs.cancel(id).getOutcome());
        await(ended);

        assertTrue(outcome.get().abandoned());
        assertFalse(outcome.get().ranToCompletion());
        assertNull(outcome.get().result());
        // The lock is free again: another binding change takes it at once.
        AtomicReference<Boolean> taken = new AtomicReference<>();
        Thread other = new Thread(() -> {
            boolean got = BranchBindingLock.tryLock();
            taken.set(Boolean.valueOf(got));
            if (got)
            {
                BranchBindingLock.unlock();
            }
        });
        long start = System.nanoTime();
        other.start();
        other.join(30_000);
        assertEquals(Boolean.TRUE, taken.get());
        assertTrue("the lock must be free, not waited for", //$NON-NLS-1$
            TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - start) < 10);
    }

    @Test
    public void aDeclinedCheckoutReleasesTheLockAndSchedulesNothing() throws Exception
    {
        GitCheckoutSupport.CheckoutOutcome declined = GitCheckoutSupport.checkout(null, null, "refs/heads/feature", //$NON-NLS-1$
            new GitCheckoutSupport.CheckoutSteps()
            {
                @Override
                public boolean beforeCheckout()
                {
                    assertTrue(BranchBindingLock.isHeldByCurrentThread());
                    return false;
                }
            });

        assertTrue(declined.abandoned());
        assertFalse(declined.busy());
        assertFalse(declined.timedOut());
        assertFalse(BranchBindingLock.isHeldByCurrentThread());
    }

    @Test
    public void aCheckoutIsRefusedWhileASiblingProjectIsPublishedAndHoldsTheSiblingItself()
    {
        BackgroundJobs jobs = jobs();
        CountDownLatch publish = new CountDownLatch(1);
        CountDownLatch checkout = new CountDownLatch(1);
        List<String> workTree = List.of("Base", "Extension"); //$NON-NLS-1$ //$NON-NLS-2$
        GitCheckoutJobs.Call call = call("Base"); //$NON-NLS-1$
        try
        {
            var update = new ApplicationUpdateJobs(jobs).start("Extension", "app", () -> { //$NON-NLS-1$ //$NON-NLS-2$
                await(publish);
                return "{}"; //$NON-NLS-1$
            });
            String asked = GitCheckoutJobs.activeJobRefusal(jobs, workTree, reason -> GitCheckoutJobs.nothingChanged(TOOL, reason));
            assertTrue(asked, ToolResult.isErrorPayload(asked) && asked.contains(update.job().getId()));
            String refused = GitCheckoutJobs.run(GitCheckoutJobs.admission(jobs, call, BUDGET), call, workTree,
                "refreshing", 0, steps -> ANSWER, reason -> GitCheckoutJobs.nothingChanged(TOOL, reason)); //$NON-NLS-1$
            assertTrue(refused, refused.contains(update.job().getId()) && refused.contains("Nothing ran.")); //$NON-NLS-1$

            String pending = GitCheckoutJobs.run(GitCheckoutJobs.admission(jobs, call, BUDGET), call,
                List.of("Base", "Sibling"), "refreshing", 0, steps -> { //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    await(checkout);
                    return ANSWER;
                }, reason -> GitCheckoutJobs.nothingChanged(TOOL, reason));
            assertEquals(json(pending).get(GitJobAnswer.KEY_JOB_ID).getAsString(),
                BackgroundJobAdmission.activeProjectJob(jobs, "Sibling").getId()); //$NON-NLS-1$
        }
        finally
        {
            publish.countDown();
            checkout.countDown();
        }
    }

    @Test
    public void aCheckoutThatOutlivesItsWaitKeepsItsProjectsUntilItEnds() throws Exception
    {
        BackgroundJobs jobs = jobs();
        CountDownLatch checkout = new CountDownLatch(1);
        GitCheckoutJobs.Call call = call("A"); //$NON-NLS-1$
        try
        {
            String answer = run(GitCheckoutJobs.admission(jobs, call, BUDGET), call, 30, steps -> {
                assertTrue(steps.beforeCheckout());
                McpJobs.schedule(Job.createSystem("checkout", (ICoreRunnable)monitor -> { //$NON-NLS-1$
                    await(checkout);
                }));
                return ANSWER;
            });
            assertEquals(json(answer).get(GitJobAnswer.KEY_JOB_ID).getAsString(),
                BackgroundJobAdmission.activeProjectJob(jobs, "A").getId()); //$NON-NLS-1$
        }
        finally
        {
            checkout.countDown();
        }
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (BackgroundJobAdmission.activeProjectJob(jobs, "A") != null) //$NON-NLS-1$
        {
            assertTrue("the project was never released", System.nanoTime() < end); //$NON-NLS-1$
            Thread.sleep(10);
        }
    }
}
