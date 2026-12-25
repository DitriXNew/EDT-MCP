// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.infobase;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyZeroInteractions;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import org.eclipse.core.runtime.ICoreRunnable;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.Job;
import org.junit.After;
import org.junit.Test;

import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationManager;
import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseManager;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.base.OperationJob;
import com.ditrix.edt.mcp.server.utils.BackgroundJobPolling;
import com.ditrix.edt.mcp.server.utils.BackgroundJobRenderer;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.BranchContexts;
import com.ditrix.edt.mcp.server.utils.InfobaseAuthDialogSuppressor;
import com.ditrix.edt.mcp.server.utils.InfobaseBindings;
import com.ditrix.edt.mcp.server.utils.InfobaseBindingsTest.State;
import com.ditrix.edt.mcp.server.utils.InfobaseTarget;
import com.ditrix.edt.mcp.server.utils.LocationScrubber;
import com.ditrix.edt.mcp.server.utils.McpJobs;
import com.ditrix.edt.mcp.server.utils.ServerInfobaseTarget;
import com.e1c.g5.dt.applications.IApplicationManager;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** create_infobase's job: where it commits, and that no credential reaches its record (#1080). */
public class CreateInfobaseJobTest
{
    private static final Map<String, String> ARGUMENTS = Map.of("projectName", "Project", "infobaseServer", "host", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        "infobaseRef", "base", "user", "secret-user", "password", "secret-password"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$

    private final BackgroundJobs jobs = new BackgroundJobs(10, 1);
    private final State state = newState();
    private final IInfobaseManager infobases = mock(IInfobaseManager.class);
    private final IInfobaseAssociationManager associations = mock(IInfobaseAssociationManager.class);

    private static State newState()
    {
        try
        {
            return new State();
        }
        catch (Exception e)
        {
            throw new AssertionError(e);
        }
    }

    @After
    public void closeRegistry()
    {
        jobs.close();
    }

    private JsonObject register(BooleanSupplier commit)
    {
        when(infobases.getLoadStatus()).thenReturn(Status.OK_STATUS);
        var setup = new InfobaseSetup()
        {
            @Override
            InfobaseBindings captureBindings(IApplicationManager manager)
            {
                return state.snapshot();
            }
        };
        var context = BranchContexts.toContext("feat/create"); //$NON-NLS-1$
        return JsonParser.parseString(setup.committing(commit).prepareInfobase(
            InfobaseSetupContext.CreateContext.of(state.project, state.manager, infobases, associations), context,
            "project", new InfobaseTarget(null, new ServerInfobaseTarget("host", "base")), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            new InfobaseCreation.CreationOptions("new", null, false, true, //$NON-NLS-1$
                new InfobaseCreation.Credentials(null, null, null)),
            () -> context)).getAsJsonObject();
    }

    @Test
    public void aCancelThatWinsTheCommitRegistersNothing() throws Exception
    {
        JsonObject answer = register(() -> false);
        assertFalse(answer.toString(), answer.get("success").getAsBoolean()); //$NON-NLS-1$
        verify(infobases, never()).add(any(), any());
        verifyZeroInteractions(associations);
    }

    @Test
    public void aDuplicateAddressIsRefusedBeforeTheCommit()
    {
        when(infobases.getAll()).thenReturn(List.of(new ServerInfobaseTarget("host", "base").reference("existing"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        JsonObject answer = register(() -> {
            fail("a refusal must stay before the point of no return"); //$NON-NLS-1$
            return true;
        });
        assertTrue(answer.toString(), answer.get("error").getAsString().contains("already registered")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void theJobsRecordAndPollKeepNoCredential()
    {
        InfobaseJob job = InfobaseCreation.job(ARGUMENTS, jobs, 0, true);
        // Held until the pending answer is there: a job that has already failed answers its error, without a jobId.
        CountDownLatch answered = new CountDownLatch(1);
        String pending;
        try (var caller = LocationScrubber.asCaller(ARGUMENTS.values()))
        {
            pending = job.run(steps -> {
                steps.commit("Creating or registering the infobase."); //$NON-NLS-1$
                held(answered);
                return ToolResult.error("association refused").toJson(); //$NON-NLS-1$
            });
        }
        answered.countDown();
        String id = JsonParser.parseString(pending).getAsJsonObject().get("jobId").getAsString(); //$NON-NLS-1$
        JobSnapshot failed = BackgroundJobPolling.poll(jobs, id, 30);
        assertEquals(BackgroundJobs.Status.FAILED, failed.getStatus());
        assertTrue(failed.getCallerValues().contains("base")); //$NON-NLS-1$
        for (String text : List.of(pending, failed.getCallerValues().toString(), BackgroundJobRenderer.render(failed)))
        {
            assertFalse(text, text.contains("secret-")); //$NON-NLS-1$
        }
    }

    @Test
    public void aCreationIsRefusedWhileTheProjectIsBeingDeletedAndHoldsItItself() throws InterruptedException
    {
        CountDownLatch release = new CountDownLatch(1);
        try
        {
            var deletion = OperationJob.start(jobs, onProject("delete_project"), steps -> held(release)); //$NON-NLS-1$
            assertBlocked(deletion.getId(), InfobaseCreation.execute(ARGUMENTS, jobs));
            release.countDown();
            awaitProjectFree();

            CountDownLatch creating = new CountDownLatch(1);
            String pending = InfobaseCreation.job(ARGUMENTS, jobs, 0, true).run(steps -> held(creating));
            String id = JsonParser.parseString(pending).getAsJsonObject().get("jobId").getAsString(); //$NON-NLS-1$
            // delete_project asks exactly this before its consent and again when it starts its job.
            String refusal = OperationJob.busyRefusal(jobs, onProject("delete_project")); //$NON-NLS-1$
            creating.countDown();
            assertBlocked(id, refusal);
            assertTrue(refusal, refusal.contains("host/base")); //$NON-NLS-1$
        }
        finally
        {
            release.countDown();
        }
    }

    private void awaitProjectFree() throws InterruptedException
    {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (OperationJob.busyRefusal(jobs, onProject("delete_project")) != null) //$NON-NLS-1$
        {
            assertTrue("the project was never released", System.nanoTime() < end); //$NON-NLS-1$
            Thread.sleep(10);
        }
    }

    private static OperationJob.Call onProject(String tool)
    {
        return new OperationJob.Call(tool, "the operation", "Check it.", 60_000L, OperationJob.Hold.project("Project"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            Map.of());
    }

    private static void assertBlocked(String jobId, String refusal)
    {
        assertTrue(refusal, ToolResult.isErrorPayload(refusal));
        assertEquals(jobId, JsonParser.parseString(refusal).getAsJsonObject().get("blockingJobId").getAsString()); //$NON-NLS-1$
    }

    private static String held(CountDownLatch release)
    {
        try
        {
            assertTrue(release.await(30, TimeUnit.SECONDS));
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
        }
        return ToolResult.success().toJson();
    }

    @Test
    public void theJobSuppressesTheAccessDialogUntilItEnds()
    {
        int before = InfobaseAuthDialogSuppressor.inFlightCount();
        var during = new java.util.concurrent.atomic.AtomicInteger();
        InfobaseCreation.job(ARGUMENTS, jobs, 30, true).run(steps -> {
            during.set(InfobaseAuthDialogSuppressor.inFlightCount());
            return ToolResult.success().toJson();
        });
        assertEquals(before + 1, during.get());
        assertEquals(before, InfobaseAuthDialogSuppressor.inFlightCount());
    }

    @Test
    public void aNativeCreationThatOutlivesItsWaitKeepsTheProjectUntilItEnds() throws InterruptedException
    {
        CountDownLatch created = new CountDownLatch(1);
        // Ignores its cancellation, as 1cv8 does.
        Job creation = Job.createSystem("Create infobase: test", (ICoreRunnable)monitor -> { //$NON-NLS-1$
            held(created);
        });
        try
        {
            String answer = InfobaseCreation.job(ARGUMENTS, jobs, 30, true).run(steps -> {
                assertTrue(steps.commit("Creating or registering the infobase.")); //$NON-NLS-1$
                McpJobs.schedule(creation);
                return InfobaseCreationJob.awaitCreationJob(creation, 50, () -> "still creating", () -> "interrupted"); //$NON-NLS-1$ //$NON-NLS-2$
            });
            assertTrue(answer, answer.contains("still creating")); //$NON-NLS-1$
            assertTrue("the call was answered", jobs.running().isEmpty()); //$NON-NLS-1$

            String refusal = OperationJob.busyRefusal(jobs, onProject("delete_project")); //$NON-NLS-1$
            assertTrue(refusal, refusal != null && refusal.contains("still runs and keeps what the job held")); //$NON-NLS-1$
        }
        finally
        {
            created.countDown();
        }
        awaitProjectFree();
    }
}
