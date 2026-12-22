// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.infobase;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationManager;
import com._1c.g5.v8.dt.platform.services.core.infobases.InfobaseAssociationContext;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.base.OperationJob;
import com.ditrix.edt.mcp.server.utils.BackgroundJobAdmission;
import com.ditrix.edt.mcp.server.utils.BackgroundJobAdmission.ProjectUse;
import com.ditrix.edt.mcp.server.utils.BackgroundJobPolling;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.CancellationOutcome;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.Status;
import com.ditrix.edt.mcp.server.utils.BranchContexts;
import com.ditrix.edt.mcp.server.utils.InfobaseBindings;
import com.ditrix.edt.mcp.server.utils.InfobaseBindingsTest.State;
import com.ditrix.edt.mcp.server.utils.ServerInfobaseTarget;
import com.e1c.g5.dt.applications.IApplicationManager;
import com.e1c.g5.dt.applications.infobases.IInfobaseApplication;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** delete_infobase's job: consent in the call, the removal of exactly the consented target in the job (#1080). */
public class DeleteInfobaseJobTest
{
    private final BackgroundJobs jobs = new BackgroundJobs(10, 1);
    private final AtomicInteger prompts = new AtomicInteger();
    private final AtomicInteger phases = new AtomicInteger();
    private final IInfobaseAssociationManager associations = mock(IInfobaseAssociationManager.class);
    private final InfobaseAssociationContext branch = BranchContexts.toContext("feat/delete"); //$NON-NLS-1$
    private final IInfobaseApplication target = mock(IInfobaseApplication.class);
    private final InfobaseReference reference =
        new ServerInfobaseTarget("host", "base").reference("temporary"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    private State state;
    private String declined;
    /** Runs when the job's own removal is made: after the consent, before it resolves the target. */
    private Runnable betweenPhases = () -> { };

    @Before
    public void bindTarget() throws Exception
    {
        state = new State();
        when(target.getInfobase()).thenReturn(reference);
        when(target.getId()).thenReturn("target"); //$NON-NLS-1$
        when(target.getName()).thenReturn("temporary"); //$NON-NLS-1$
        when(state.manager.getApplication(state.project, "target")).thenReturn(Optional.of(target)); //$NON-NLS-1$
    }

    @After
    public void closeRegistry()
    {
        jobs.close();
    }

    private InfobaseRemoval removal()
    {
        if (phases.getAndIncrement() == 1)
        {
            betweenPhases.run();
        }
        return new InfobaseRemoval()
        {
            @Override
            String checkDestructiveConsent(String name, String subtitle)
            {
                prompts.incrementAndGet();
                return declined;
            }

            @Override
            InfobaseBindings captureBindings(IApplicationManager manager)
            {
                return state.snapshot();
            }
        };
    }

    private JsonObject delete(boolean confirm, int waitSeconds)
    {
        return JsonParser.parseString(InfobaseDeletion.run(jobs, waitSeconds, this::removal,
            InfobaseDeletionTarget.DeleteContext.of(state.project, state.manager, associations, null),
            new InfobaseRemoval.DeleteRequest("project", "target", null, null, false, false, confirm), //$NON-NLS-1$ //$NON-NLS-2$
            () -> branch)).getAsJsonObject();
    }

    /** The project stays held until the cancelled worker has unwound. */
    private void awaitProjectFree() throws InterruptedException
    {
        awaitFree(ProjectUse.EXCLUSIVE);
    }

    private void awaitFree(ProjectUse use) throws InterruptedException
    {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (BackgroundJobAdmission.activeProjectJob(jobs, use, List.of("project")) != null) //$NON-NLS-1$
        {
            assertTrue("the project was never released", System.nanoTime() < end); //$NON-NLS-1$
            Thread.sleep(10);
        }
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
    public void aConfirmedDeletionAsksOnceAndRemovesOnce() throws Exception
    {
        JsonObject answer = delete(true, 30);
        assertTrue(answer.toString(), answer.get("success").getAsBoolean()); //$NON-NLS-1$
        assertEquals("deleted", answer.get("action").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(answer.toString(), answer.has("jobId")); //$NON-NLS-1$
        assertEquals(1, prompts.get());
        verify(associations, times(1)).dissociate(state.project, reference, branch);
    }

    @Test
    public void aRefusedConsentStartsNoJob() throws Exception
    {
        declined = ToolResult.error("declined by the person").toJson(); //$NON-NLS-1$
        JsonObject answer = delete(true, 0);
        assertTrue(answer.toString(), answer.get("error").getAsString().contains("declined by the person")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(answer.toString(), answer.has("jobId")); //$NON-NLS-1$
        assertEquals("only the call's own phase ran", 1, phases.get()); //$NON-NLS-1$
        verify(associations, never()).dissociate(any(), any(), any());
    }

    @Test
    public void aPreviewIsAReadOnlyJobThatAsksNobody() throws Exception
    {
        JsonObject answer = delete(false, 30);
        assertEquals(answer.toString(), "preview", answer.get("action").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(0, prompts.get());
        verify(associations, never()).dissociate(any(), any(), any());
    }

    @Test
    public void aTargetReplacedAfterTheConsentIsNotRemoved() throws Exception
    {
        betweenPhases = () -> when(target.getInfobase())
            .thenReturn(new ServerInfobaseTarget("host", "other").reference("temporary")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        JsonObject answer = delete(true, 30);
        assertFalse(answer.toString(), answer.get("success").getAsBoolean()); //$NON-NLS-1$
        assertTrue(answer.toString(), answer.get("error").getAsString().contains("changed after its deletion")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(answer.toString(), answer.has(ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN));
        assertEquals(1, prompts.get());
        verify(associations, never()).dissociate(any(), any(), any());
    }

    @Test
    public void aCancelBeforeTheRemovalRemovesNothing() throws Exception
    {
        CountDownLatch waiting = new CountDownLatch(1);
        betweenPhases = () -> {
            waiting.countDown();
            await(new CountDownLatch(1)); // Ended by the cancellation's interrupt.
            Thread.interrupted(); // The removal then runs up to its gate.
        };
        String id = delete(true, 0).get("jobId").getAsString(); //$NON-NLS-1$
        await(waiting);
        assertEquals(CancellationOutcome.CANCELLED, jobs.cancel(id).getOutcome());
        JobSnapshot cancelled = BackgroundJobPolling.poll(jobs, id, 30);
        assertEquals(Status.CANCELLED, cancelled.getStatus());
        assertTrue(String.valueOf(cancelled.getResult()).contains("Nothing ran")); //$NON-NLS-1$
        verify(associations, never()).dissociate(any(), any(), any());
        // The bindings lock was given back: the next deletion runs.
        phases.set(0);
        betweenPhases = () -> { };
        awaitProjectFree();
        assertTrue(delete(true, 30).get("success").getAsBoolean()); //$NON-NLS-1$
    }

    @Test
    public void aDeletionUnderWayAnswersItsJobAndCannotBeCancelled() throws Exception
    {
        CountDownLatch removing = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(1);
        doAnswer(call -> {
            removing.countDown();
            await(finish);
            return null;
        }).when(associations).dissociate(state.project, reference, branch);
        JsonObject pending = delete(true, 0);
        assertEquals("running", pending.get("status").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        String id = pending.get("jobId").getAsString(); //$NON-NLS-1$
        await(removing);
        int asked = prompts.get();
        assertEquals("a held project asks nobody", id, delete(true, 0).get("blockingJobId").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(asked, prompts.get());
        assertEquals(CancellationOutcome.ALREADY_COMMITTED, jobs.cancel(id).getOutcome());
        finish.countDown();
        JobSnapshot done = BackgroundJobPolling.poll(jobs, id, 30);
        assertEquals(Status.DONE, done.getStatus());
        assertEquals("deleted", JsonParser.parseString((String)done.getResult()).getAsJsonObject() //$NON-NLS-1$
            .get("action").getAsString()); //$NON-NLS-1$
    }

    /** infobase_extensions and standalone_server hold APPLICATION, update_database and an updating launch PUBLISH. */
    @Test
    public void aDeletionAndAJobOnAnApplicationOfTheProjectRefuseEachOther() throws Exception
    {
        CountDownLatch finish = new CountDownLatch(1);
        CountDownLatch removing = new CountDownLatch(1);
        doAnswer(call -> {
            removing.countDown();
            await(finish);
            return null;
        }).when(associations).dissociate(state.project, reference, branch);
        for (ProjectUse use : List.of(ProjectUse.APPLICATION, ProjectUse.PUBLISH))
        {
            CountDownLatch working = new CountDownLatch(1);
            String id = OperationJob.start(jobs, using(use), steps -> {
                await(working);
                return "{}"; //$NON-NLS-1$
            }).getId();
            assertEquals(use.name(), id, delete(true, 0).get("blockingJobId").getAsString()); //$NON-NLS-1$
            assertEquals("a refused deletion asks nobody", 0, prompts.get()); //$NON-NLS-1$
            working.countDown();
            awaitFree(ProjectUse.DELETE);
        }

        String deleting = delete(true, 0).get("jobId").getAsString(); //$NON-NLS-1$
        await(removing);
        for (ProjectUse use : List.of(ProjectUse.APPLICATION, ProjectUse.PUBLISH))
        {
            assertEquals(use.name(), deleting, JsonParser.parseString(OperationJob.busyRefusal(jobs, using(use)))
                .getAsJsonObject().get("blockingJobId").getAsString()); //$NON-NLS-1$
        }
        finish.countDown();
        assertEquals(Status.DONE, BackgroundJobPolling.poll(jobs, deleting, 30).getStatus());
    }

    private static OperationJob.Call using(ProjectUse use)
    {
        return new OperationJob.Call("other_tool", "other work", "Check it.", 60_000L, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            OperationJob.Hold.project(use, "project"), Map.of()); //$NON-NLS-1$
    }

    @Test
    public void aRemovalThatFailedSaysThatItsOutcomeIsUnknown() throws Exception
    {
        doAnswer(call -> { throw new IllegalStateException("store refused"); }) //$NON-NLS-1$
            .when(associations).dissociate(state.project, reference, branch);
        JsonObject answer = delete(true, 30);
        assertTrue(answer.toString(), answer.get("error").getAsString().contains("store refused")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(answer.toString(), answer.get(ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN).getAsBoolean());
        assertNull(answer.get("jobId")); //$NON-NLS-1$
    }
}
