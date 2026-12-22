/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.launch;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.debug.core.ILaunch;
import org.junit.After;
import org.junit.Test;

import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.launch.ClientLaunchResult.AlreadyRunningContext;
import com.ditrix.edt.mcp.server.utils.ApplicationUpdateJobs;
import com.ditrix.edt.mcp.server.utils.BackgroundJobAdmission;
import com.ditrix.edt.mcp.server.utils.BackgroundJobAdmission.ProjectUse;
import com.ditrix.edt.mcp.server.utils.BackgroundJobRenderer;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.LaunchLifecycleUtils;
import com.ditrix.edt.mcp.server.utils.LaunchLifecycleUtils.LaunchOperation;
import com.ditrix.edt.mcp.server.utils.LaunchLifecycleUtils.ExistingClientSession;
import com.ditrix.edt.mcp.server.utils.clientwindow.WindowRequest;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** The job mode of a launch whose dispatch holds the caller (headless EDT, isolated window). */
public class LaunchJobsTest
{
    private static final String DONE = "{\"success\":true,\"status\":\"launching\"}"; //$NON-NLS-1$

    private final BackgroundJobs jobs = new BackgroundJobs(10, 2);
    private final ApplicationUpdateJobs updates = new ApplicationUpdateJobs(jobs);

    @After
    public void tearDown()
    {
        jobs.close();
    }

    private static LaunchJobs.Lease lease(String project, String applicationId)
    {
        return new LaunchJobs.Lease(project, applicationId, () -> null);
    }

    @Test
    public void aHeadlessHostDispatchesSynchronously()
    {
        // The unit runtime has no workbench: there EDT's launch delegate runs on the caller.
        assertTrue(LaunchJobs.synchronous(WindowRequest.parse(null, null)));
        assertTrue(LaunchJobs.synchronous(WindowRequest.parse("isolated", null))); //$NON-NLS-1$
    }

    @Test
    public void aLaunchFinishedWithinTheWaitAnswersAsTheInlineLaunch()
    {
        String answer = new LaunchJobs.Registries(jobs, updates).run(null, lease("P", "app"), true, RestartTermination.State.NONE, "Cfg", 10, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            held -> DONE);
        assertEquals(DONE, answer);
    }

    @Test
    public void aLongLaunchReturnsItsJobAsTheTargetsUpdateJobAndFinishesThroughThePoll() throws Exception
    {
        CountDownLatch release = new CountDownLatch(1);
        String answer = new LaunchJobs.Registries(jobs, updates).run(null, lease("P", "app"), true, RestartTermination.State.NONE, "Cfg", 0, held -> { //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            await(release);
            return DONE;
        });
        JsonObject json = JsonParser.parseString(answer).getAsJsonObject();
        assertTrue(answer, json.get("success").getAsBoolean()); //$NON-NLS-1$
        String jobId = json.get("jobId").getAsString(); //$NON-NLS-1$
        assertEquals("running", json.get("status").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        String message = json.get("message").getAsString(); //$NON-NLS-1$
        assertTrue(message, message.contains("loads the configuration into the infobase, then starts the client of 'Cfg'")); //$NON-NLS-1$
        assertTrue(message, message.contains("get_job_status")); //$NON-NLS-1$
        // update_database and another launch see the launch as the target's running update.
        assertEquals(jobId, updates.runningJobId("P", "app")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(LaunchTool.NAME, jobs.get(jobId).getOwningTool());

        release.countDown();
        JobSnapshot finished = jobs.await(jobId, 10_000L);
        assertEquals(BackgroundJobs.Status.DONE, finished.getStatus());
        assertEquals(DONE, finished.getResult());
    }

    @Test
    public void aLaunchWithoutAnUpdateIsAPlainJobNamingOnlyTheClientStart()
    {
        CountDownLatch release = new CountDownLatch(1);
        try
        {
            String answer = new LaunchJobs.Registries(jobs, updates).run(null, lease("P", "app"), false, RestartTermination.State.NONE, "Cfg", 0, held -> { //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                await(release);
                return DONE;
            });
            JsonObject json = JsonParser.parseString(answer).getAsJsonObject();
            String message = json.get("message").getAsString(); //$NON-NLS-1$
            assertTrue(message, message.contains("EDT starts the client of 'Cfg'")); //$NON-NLS-1$
            assertFalse(message, message.contains("infobase")); //$NON-NLS-1$
            assertNull("a launch that does not update is no update job", updates.runningJobId("P", "app")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        finally
        {
            release.countDown();
        }
    }

    @Test
    public void aRunningUpdateRefusesTheLaunchBeforeItsDispatch() throws Exception
    {
        CountDownLatch release = new CountDownLatch(1);
        ApplicationUpdateJobs.Submission update = updates.start("P", "app", () -> { //$NON-NLS-1$ //$NON-NLS-2$
            await(release);
            return DONE;
        });
        try
        {
            AtomicBoolean dispatched = new AtomicBoolean();
            String answer = new LaunchJobs.Registries(jobs, updates).run(null, lease("P", "app"), true, RestartTermination.State.NONE, "Cfg", 5, held -> { //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                dispatched.set(true);
                return DONE;
            });
            assertTrue(answer, ToolResult.isErrorPayload(answer));
            JsonObject json = JsonParser.parseString(answer).getAsJsonObject();
            assertEquals(update.job().getId(), json.get("jobId").getAsString()); //$NON-NLS-1$
            assertTrue(answer, answer.contains("Nothing was launched")); //$NON-NLS-1$
            assertFalse(dispatched.get());
        }
        finally
        {
            release.countDown();
        }
    }

    @Test
    public void aRefusalAfterARestartReportsTheTerminatedSession() throws Exception
    {
        CountDownLatch release = new CountDownLatch(1);
        ApplicationUpdateJobs.Submission update = updates.start("P", "app", () -> { //$NON-NLS-1$ //$NON-NLS-2$
            await(release);
            return DONE;
        });
        try
        {
            AtomicBoolean dispatched = new AtomicBoolean();
            String answer = new LaunchJobs.Registries(jobs, updates).run(null, lease("P", "app"), true, RestartTermination.State.CONFIRMED, "Cfg", 5, held -> { //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                dispatched.set(true);
                return DONE;
            });
            assertTrue(answer, ToolResult.isErrorPayload(answer));
            JsonObject json = JsonParser.parseString(answer).getAsJsonObject();
            assertTrue(answer, json.get(ToolResult.KEY_MUTATION_COMMITTED).getAsBoolean());
            assertEquals(update.job().getId(), json.get("jobId").getAsString()); //$NON-NLS-1$
            assertTrue(answer, answer.contains("restartIfRunning=true already terminated the running session of 'Cfg'")); //$NON-NLS-1$
            assertFalse(answer, answer.contains("Nothing was launched")); //$NON-NLS-1$
            assertFalse(answer, answer.contains(McpConstants.NOTHING_RAN));
            assertFalse(dispatched.get());
        }
        finally
        {
            release.countDown();
        }
    }

    @Test
    public void aRefusalAfterAnUnconfirmedRestartIsAnUnknownOutcome() throws Exception
    {
        // restartIfRunning met a client whose end was not confirmed, then the job was refused admission.
        ILaunch running = mock(ILaunch.class);
        when(running.canTerminate()).thenReturn(true);
        when(running.isTerminated()).thenThrow(new IllegalStateException("launch gone")); //$NON-NLS-1$
        RestartTermination terminated = new RestartTermination();
        assertNull(ClientLaunchSessions.handleExistingClientSession(new ExistingClientSession(running, null, "run"), //$NON-NLS-1$
            "app", true, terminated, new AlreadyRunningContext("msg"))); //$NON-NLS-1$ //$NON-NLS-2$
        CountDownLatch release = new CountDownLatch(1);
        updates.start("P", "app", () -> { //$NON-NLS-1$ //$NON-NLS-2$
            await(release);
            return DONE;
        });
        try
        {
            String answer = new LaunchJobs.Registries(jobs, updates).run(null, lease("P", "app"), true, terminated.state(), "Cfg", 5, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                held -> DONE);
            JsonObject json = JsonParser.parseString(answer).getAsJsonObject();
            assertTrue(answer, ToolResult.isErrorPayload(answer));
            assertTrue(answer, json.get(ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN).getAsBoolean());
            assertFalse(answer, json.has(ToolResult.KEY_MUTATION_COMMITTED));
            assertFalse(answer, answer.contains("already terminated")); //$NON-NLS-1$
            assertTrue(answer, answer.contains("restartIfRunning=true tried to terminate the running session of 'Cfg', " //$NON-NLS-1$
                + "but its end was not confirmed")); //$NON-NLS-1$
            assertFalse(answer, answer.contains(McpConstants.NOTHING_RAN));
        }
        finally
        {
            release.countDown();
        }
    }

    @Test
    public void aCancelledLaunchAnswersNothingRanOnlyWithoutARestart() throws Exception
    {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        JobSnapshot started = jobs.start(LaunchTool.NAME, Long.MAX_VALUE, "x", progress -> { //$NON-NLS-1$
            entered.countDown();
            await(release);
            return progress.tryCommit() ? DONE : null;
        });
        assertTrue(entered.await(10, TimeUnit.SECONDS));
        jobs.cancel(started.getId());
        release.countDown();
        JobSnapshot cancelled = jobs.await(started.getId(), 10_000L);
        assertEquals(BackgroundJobs.Status.CANCELLED, cancelled.getStatus());

        String plain = LaunchJobs.render(cancelled, "Cfg", false, RestartTermination.State.NONE); //$NON-NLS-1$
        assertTrue(plain, plain.contains(McpConstants.NOTHING_RAN_RETRY_IS_SAFE));
        assertFalse(plain, JsonParser.parseString(plain).getAsJsonObject().has(ToolResult.KEY_MUTATION_COMMITTED));

        String restarted = LaunchJobs.render(cancelled, "Cfg", false, RestartTermination.State.CONFIRMED); //$NON-NLS-1$
        JsonObject json = JsonParser.parseString(restarted).getAsJsonObject();
        assertTrue(restarted, json.get(ToolResult.KEY_MUTATION_COMMITTED).getAsBoolean());
        assertTrue(restarted, restarted.contains("already terminated the running session of 'Cfg'")); //$NON-NLS-1$
        assertFalse(restarted, restarted.contains(McpConstants.NOTHING_RAN));
        assertEquals(started.getId(), json.get("jobId").getAsString()); //$NON-NLS-1$
    }

    @Test
    public void aDispatchFailureInTheJobIsAnUnknownOutcome()
    {
        String answer = new LaunchJobs.Registries(jobs, updates).run(null, lease("P", "app"), false, RestartTermination.State.NONE, "Cfg", 10, held -> { //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            throw new IllegalStateException("delegate broke"); //$NON-NLS-1$
        });
        JsonObject json = JsonParser.parseString(answer).getAsJsonObject();
        assertTrue(answer, ToolResult.isErrorPayload(answer));
        assertTrue(answer, json.get(ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN).getAsBoolean());
        assertTrue(answer, answer.contains("delegate broke")); //$NON-NLS-1$
    }

    @Test
    public void theJobTakesTheReleasedLeaseOnItsOwnThreadWhileOthersAreRefused() throws Exception
    {
        // Production registries: the lease check reads the shared update registry.
        String project = "LaunchJobs_" + UUID.randomUUID(); //$NON-NLS-1$
        String app = "app"; //$NON-NLS-1$
        LaunchOperation held = LaunchLifecycleUtils.tryLaunchOperation(project, app);
        assertNull(held.error());
        CountDownLatch inside = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicReference<String> jobLease = new AtomicReference<>("unset"); //$NON-NLS-1$
        String answer = LaunchJobs.run(held,
            new LaunchJobs.Lease(project, app, () -> LaunchLifecycleUtils.tryLaunchOperation(project, app)), true,
            RestartTermination.State.NONE, "Cfg", 0, operation -> { //$NON-NLS-1$
                try (operation)
                {
                    jobLease.set(operation.error());
                    inside.countDown();
                    await(release);
                    return DONE;
                }
            });
        String jobId = JsonParser.parseString(answer).getAsJsonObject().get("jobId").getAsString(); //$NON-NLS-1$
        try
        {
            assertTrue(inside.await(10, TimeUnit.SECONDS));
            assertNull("the launch job holds its own target", jobLease.get());
            try (LaunchOperation other = LaunchLifecycleUtils.tryLaunchOperation(project, app))
            {
                assertNotNull("a second launch is refused while the job holds the target", other.error());
                assertTrue(other.error(), other.error().contains(jobId));
            }
        }
        finally
        {
            release.countDown();
        }
        assertEquals(BackgroundJobs.Status.DONE, BackgroundJobs.shared().await(jobId, 10_000L).getStatus());
    }

    /** #1080: a lease taken by another operation between the caller's release and the job's re-take. */
    @Test(timeout = 60_000)
    public void aLeaseTakenByAnotherOperationKeepsTheRestartOutcome() throws Exception
    {
        for (RestartTermination.State state : RestartTermination.State.values())
        {
            String project = "LaunchJobs_" + UUID.randomUUID(); //$NON-NLS-1$
            String app = "app"; //$NON-NLS-1$
            LaunchOperation held = LaunchLifecycleUtils.tryLaunchOperation(project, app);
            assertNull(held.error());
            CountDownLatch retaking = new CountDownLatch(1);
            CountDownLatch competitorHolds = new CountDownLatch(1);
            CountDownLatch competitorRelease = new CountDownLatch(1);
            Thread competitor = new Thread(() -> {
                await(retaking);
                try (LaunchOperation other = LaunchLifecycleUtils.tryLaunchOperation(project, app))
                {
                    assertNull(other.error());
                    competitorHolds.countDown();
                    await(competitorRelease);
                }
            });
            competitor.start();
            AtomicBoolean dispatched = new AtomicBoolean();
            try
            {
                String answer = new LaunchJobs.Registries(jobs, updates).run(held, new LaunchJobs.Lease(project, app, () -> {
                    retaking.countDown();
                    await(competitorHolds);
                    return LaunchLifecycleUtils.tryLaunchOperation(project, app);
                }), false, state, "Cfg", 30, operation -> { //$NON-NLS-1$
                    dispatched.set(true);
                    return DONE;
                });
                JsonObject json = JsonParser.parseString(answer).getAsJsonObject();
                assertTrue(answer, ToolResult.isErrorPayload(answer));
                assertFalse("a refused lease dispatches nothing", dispatched.get()); //$NON-NLS-1$
                assertTrue(answer, answer.contains("Wait for that operation to finish and retry launch.")); //$NON-NLS-1$
                assertFalse(answer, answer.contains("Failed to launch")); //$NON-NLS-1$
                assertRestartMarkers(state, answer, json);
            }
            finally
            {
                competitorRelease.countDown();
                competitor.join(10_000);
            }
        }
    }

    /** #1080: a launch cancelled while queued keeps the restart's outcome in its job record. */
    @Test(timeout = 120_000)
    public void aLaunchCancelledWhileQueuedKeepsTheRestartOutcomeInItsRecord() throws Exception
    {
        for (boolean updating : new boolean[] {false, true})
        {
            for (RestartTermination.State state : RestartTermination.State.values())
            {
                CountDownLatch occupied = new CountDownLatch(2);
                CountDownLatch release = new CountDownLatch(1);
                for (int i = 0; i < 2; i++)
                {
                    jobs.start("test_busy", Long.MAX_VALUE, "busy", progress -> { //$NON-NLS-1$ //$NON-NLS-2$
                        occupied.countDown();
                        await(release);
                        return DONE;
                    });
                }
                try
                {
                    assertTrue(occupied.await(10, TimeUnit.SECONDS));
                    AtomicBoolean dispatched = new AtomicBoolean();
                    String project = "Q_" + UUID.randomUUID(); //$NON-NLS-1$
                    String pending = new LaunchJobs.Registries(jobs, updates).run(null, lease(project, "app"), updating, state, "Cfg", //$NON-NLS-1$ //$NON-NLS-2$
                        0, held -> {
                            dispatched.set(true);
                            return DONE;
                        });
                    String id = JsonParser.parseString(pending).getAsJsonObject().get("jobId").getAsString(); //$NON-NLS-1$
                    assertEquals(BackgroundJobs.CancellationOutcome.CANCELLED, jobs.cancel(id).getOutcome());
                    release.countDown();
                    JobSnapshot cancelled = jobs.await(id, 10_000L);
                    assertEquals(BackgroundJobs.Status.CANCELLED, cancelled.getStatus());
                    assertFalse(dispatched.get());

                    String recorded = String.valueOf(cancelled.getResult());
                    String polled = BackgroundJobRenderer.render(cancelled);
                    assertTrue(polled, polled.contains(recorded));
                    assertTrue(recorded, recorded.contains("cancel_job stopped the launch job of 'Cfg'")); //$NON-NLS-1$
                    assertRestartMarkers(state, recorded, JsonParser.parseString(recorded).getAsJsonObject());
                    assertEquals(id, JsonParser.parseString(recorded).getAsJsonObject().get("jobId").getAsString()); //$NON-NLS-1$
                }
                finally
                {
                    release.countDown();
                }
            }
        }
    }

    private static void assertRestartMarkers(RestartTermination.State state, String answer, JsonObject json)
    {
        switch (state)
        {
        case CONFIRMED:
            assertTrue(answer, json.get(ToolResult.KEY_MUTATION_COMMITTED).getAsBoolean());
            assertFalse(answer, json.has(ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN));
            assertTrue(answer, answer.contains("restartIfRunning=true already terminated the running session of 'Cfg'")); //$NON-NLS-1$
            break;
        case UNCONFIRMED:
            assertTrue(answer, json.get(ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN).getAsBoolean());
            assertFalse(answer, json.has(ToolResult.KEY_MUTATION_COMMITTED));
            assertTrue(answer, answer.contains("but its end was not confirmed")); //$NON-NLS-1$
            break;
        default:
            assertFalse(answer, json.has(ToolResult.KEY_MUTATION_COMMITTED));
            assertFalse(answer, json.has(ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN));
            assertFalse(answer, answer.contains("restartIfRunning")); //$NON-NLS-1$
            break;
        }
    }

    @Test
    public void waitSecondsIsValidatedLikeEveryJobModeTool()
    {
        String answer = new LaunchTool().execute(Map.of("waitSeconds", "46")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(answer, ToolResult.isErrorPayload(answer));
        assertTrue(answer, answer.contains("waitSeconds must be an integer from 0 to 45")); //$NON-NLS-1$
        String schema = new LaunchTool().getInputSchema();
        assertTrue(schema, schema.contains("\"waitSeconds\"")); //$NON-NLS-1$
        assertTrue(new LaunchTool().getOutputSchema().contains("\"jobId\"")); //$NON-NLS-1$
    }

    private static void await(CountDownLatch latch)
    {
        try
        {
            if (!latch.await(30, TimeUnit.SECONDS))
            {
                throw new IllegalStateException("test latch was never released"); //$NON-NLS-1$
            }
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private String hold(ProjectUse use, CountDownLatch release)
    {
        return new BackgroundJobAdmission(jobs, "git", "accepted").start(null, use, List.of("P"), null, progress -> { //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            await(release);
            return DONE;
        }).job().getId();
    }

    @Test
    public void aLaunchThatUpdatesFirstIsRefusedWhileAGitJobRewritesItsProject()
    {
        CountDownLatch release = new CountDownLatch(1);
        try
        {
            String id = hold(ProjectUse.REWRITE, release);
            LaunchJobs.Registries registries = new LaunchJobs.Registries(jobs, updates);
            for (RestartTermination.State restarted : List.of(RestartTermination.State.NONE, RestartTermination.State.CONFIRMED))
            {
                String answer = registries.run(null, lease("P", "app"), true, restarted, "Cfg", 0, held -> { //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    throw new AssertionError("Launched while the files are being replaced"); //$NON-NLS-1$
                });
                JsonObject json = JsonParser.parseString(answer).getAsJsonObject();
                assertTrue(answer, ToolResult.isErrorPayload(answer));
                assertEquals(id, json.get("blockingJobId").getAsString()); //$NON-NLS-1$
                assertEquals(answer, restarted == RestartTermination.State.NONE, answer.contains("Nothing was launched")); //$NON-NLS-1$
                assertEquals(answer, restarted == RestartTermination.State.CONFIRMED,
                    json.has(ToolResult.KEY_MUTATION_COMMITTED));
            }
            // The preflight refuses before restartIfRunning; a launch that updates nothing passes both.
            assertEquals(id, JsonParser.parseString(ClientPreflight.publicationRefusal(jobs, "P", true)) //$NON-NLS-1$
                .getAsJsonObject().get("blockingJobId").getAsString()); //$NON-NLS-1$
            assertNull(ClientPreflight.publicationRefusal(jobs, "P", false)); //$NON-NLS-1$
            assertNull(ClientPreflight.publicationRefusal(jobs, "Q", true)); //$NON-NLS-1$
            assertEquals(DONE, registries.run(null, lease("P", "app"), false, RestartTermination.State.NONE, "Cfg", 10, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                held -> DONE));
        }
        finally
        {
            release.countDown();
        }
    }

    @Test
    public void aLaunchThatUpdatesFirstKeepsGitOffItsProjectAndAPlainLaunchDoesNot()
    {
        CountDownLatch release = new CountDownLatch(1);
        try
        {
            LaunchJobs.Registries registries = new LaunchJobs.Registries(jobs, updates);
            for (boolean updating : new boolean[] {false, true})
            {
                String running = registries.run(null, lease("P", "app"), updating, RestartTermination.State.NONE, "Cfg", 0, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    held -> {
                        await(release);
                        return DONE;
                    });
                String id = JsonParser.parseString(running).getAsJsonObject().get("jobId").getAsString(); //$NON-NLS-1$
                JobSnapshot holder = BackgroundJobAdmission.activeProjectJob(jobs, ProjectUse.REWRITE, List.of("P")); //$NON-NLS-1$
                assertEquals(updating ? id : null, holder == null ? null : holder.getId());
            }
        }
        finally
        {
            release.countDown();
        }
    }
}
