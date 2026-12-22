// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IProgressMonitor;
import org.junit.After;
import org.junit.Test;
import org.mockito.Mockito;

import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.base.OperationJob;
import com.ditrix.edt.mcp.server.utils.BackgroundJobAdmission;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.CancellationOutcome;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.ConsentPreview;
import com.ditrix.edt.mcp.server.utils.DesignerExtensionBackend;
import com.ditrix.edt.mcp.server.utils.DestructiveConsentGate.ConsentDecision;
import com.ditrix.edt.mcp.server.utils.InfobaseExtensionLifecycle.Backend;
import com.ditrix.edt.mcp.server.utils.InfobaseExtensionLifecycle.Extension;
import com.ditrix.edt.mcp.server.utils.LaunchLifecycleUtils;
import com.e1c.g5.dt.applications.IApplication;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** The job mode of infobase_extensions (#1080). */
public class InfobaseExtensionsJobTest
{
    private static final Extension RUNTIME = new Extension("Runtime", "1", true, true, true, "hash"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

    private final BackgroundJobs jobs = new BackgroundJobs(10, 2);
    private final FakePlatform platform = new FakePlatform();
    private final InfobaseExtensionsTool tool = new InfobaseExtensionsTool(jobs, platform);
    // The application lock is process-wide: every test locks its own application.
    private final String applicationId = "app-" + UUID.randomUUID(); //$NON-NLS-1$

    @After
    public void tearDown()
    {
        platform.connect.countDown();
        platform.delete.countDown();
        jobs.close();
    }

    @Test
    public void aFinishedOperationAnswersWithoutAJobId()
    {
        JsonObject answer = json(tool.execute(params("list", 45))); //$NON-NLS-1$

        assertTrue(answer.toString(), answer.get("success").getAsBoolean()); //$NON-NLS-1$
        assertEquals(1, answer.get("count").getAsInt()); //$NON-NLS-1$
        assertEquals("list", answer.get("action").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(answer.has("jobId")); //$NON-NLS-1$
        assertFalse(answer.has("status")); //$NON-NLS-1$
    }

    @Test
    public void anUnfinishedOperationAnswersItsJobIdAndGetJobStatusDeliversTheAnswer() throws Exception
    {
        platform.holdConnection();
        String running = tool.execute(params("list", 0)); //$NON-NLS-1$

        JsonObject pending = json(running);
        assertTrue(running, pending.get("success").getAsBoolean()); //$NON-NLS-1$
        assertEquals("running", pending.get("status").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(applicationId, pending.get("applicationId").getAsString()); //$NON-NLS-1$
        assertFalse("an unfinished list is not an empty inventory", pending.has("extensions")); //$NON-NLS-1$ //$NON-NLS-2$
        String jobId = pending.get("jobId").getAsString(); //$NON-NLS-1$

        await(platform.connecting);
        platform.connect.countDown();
        JobSnapshot done = jobs.await(jobId, 30_000L);
        assertEquals(BackgroundJobs.Status.DONE, done.getStatus());
        assertEquals(1, json((String)done.getResult()).get("count").getAsInt()); //$NON-NLS-1$
        String polled = new GetJobStatusTool(jobs).execute(Map.of("jobId", jobId)); //$NON-NLS-1$
        assertTrue(polled, polled.contains((String)done.getResult()));
    }

    @Test
    public void aRefusedConsentStartsNoJobAndOpensNoConnection()
    {
        Map<String, String> confirm = confirmedUninstall(45);
        platform.decision = ConsentDecision.REJECT;
        int connections = platform.connections.get();

        String answer = tool.execute(confirm);

        assertTrue(answer, ToolResult.isErrorPayload(answer));
        assertFalse(answer, json(answer).has("jobId")); //$NON-NLS-1$
        assertFalse(answer, json(answer).has("mutationOutcomeUnknown")); //$NON-NLS-1$
        assertEquals(1, platform.consents.get());
        assertEquals(connections, platform.connections.get());
        assertEquals(List.of(RUNTIME), platform.states);
    }

    @Test
    public void consentIsAskedOnceBeforeTheJobAndTheWriteSucceeds()
    {
        Map<String, String> confirm = confirmedUninstall(45);
        int connections = platform.connections.get();
        platform.onConsent = () -> assertEquals("asked before the infobase is opened", connections, //$NON-NLS-1$
            platform.connections.get());

        JsonObject answer = json(tool.execute(confirm));

        assertTrue(answer.toString(), answer.get("success").getAsBoolean()); //$NON-NLS-1$
        assertEquals("verified", answer.get("verification").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(answer.has("jobId")); //$NON-NLS-1$
        assertEquals(1, platform.consents.get());
        assertEquals(List.of(), platform.states);
    }

    @Test
    public void aCancelBeforeTheWriteWritesNothingAndReleasesTheApplication() throws Exception
    {
        Map<String, String> confirm = confirmedUninstall(0);
        platform.holdConnection();
        String jobId = json(tool.execute(confirm)).get("jobId").getAsString(); //$NON-NLS-1$
        await(platform.connecting);

        assertEquals(CancellationOutcome.CANCELLED, jobs.cancel(jobId).getOutcome());
        assertEquals(BackgroundJobs.Status.CANCELLED, jobs.await(jobId, 30_000L).getStatus());
        // The Designer connection still hangs, so the application is not free yet.
        String busy = tool.execute(confirm);
        assertEquals(jobId, json(busy).get("blockingJobId").getAsString()); //$NON-NLS-1$
        assertTrue(busy, ToolResult.isErrorPayload(busy));
        assertEquals("a busy application asks nobody", 1, platform.consents.get()); //$NON-NLS-1$

        platform.connect.countDown();
        assertLockReleased();
        assertEquals("a cancelled write must not happen later", 0, platform.deletes.get()); //$NON-NLS-1$
        assertEquals(List.of(RUNTIME), platform.states);
    }

    @Test
    public void aCancelAfterTheWriteStartedIsRefusedAndTheJobFinishes() throws Exception
    {
        Map<String, String> confirm = confirmedUninstall(0);
        platform.holdDelete();
        String jobId = json(tool.execute(confirm)).get("jobId").getAsString(); //$NON-NLS-1$
        await(platform.deleting);

        assertEquals(CancellationOutcome.ALREADY_COMMITTED, jobs.cancel(jobId).getOutcome());

        platform.delete.countDown();
        JobSnapshot done = jobs.await(jobId, 30_000L);
        assertEquals(BackgroundJobs.Status.DONE, done.getStatus());
        assertTrue(json((String)done.getResult()).get("success").getAsBoolean()); //$NON-NLS-1$
        assertEquals(List.of(), platform.states);
        assertLockReleased();
    }

    @Test
    public void aFailedWriteKeepsItsUnknownMarkerInTheJob()
    {
        Map<String, String> confirm = confirmedUninstall(0);
        platform.holdDelete();
        platform.deleteFailure = new IllegalStateException("Infobase exclusive lock denied"); //$NON-NLS-1$
        String jobId = json(tool.execute(confirm)).get("jobId").getAsString(); //$NON-NLS-1$

        platform.delete.countDown();
        JobSnapshot failed = jobs.await(jobId, 30_000L);
        assertEquals(BackgroundJobs.Status.FAILED, failed.getStatus());
        assertEquals("mutationOutcomeUnknown", failed.getErrorMarker()); //$NON-NLS-1$
        JsonObject error = json(failed.getErrorMessage());
        assertTrue(error.get("mutationOutcomeUnknown").getAsBoolean()); //$NON-NLS-1$
        assertTrue(error.get("error").getAsString().contains("Infobase exclusive lock denied")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void aWriteAndADeletionOfTheProjectRefuseEachOtherAndAListRunsBesideBoth() throws Exception
    {
        Map<String, String> confirm = confirmedUninstall(0);
        CountDownLatch deletion = new CountDownLatch(1);
        try
        {
            JobSnapshot deleting = OperationJob.start(jobs, DeleteProjectTool.call("P", false), steps -> { //$NON-NLS-1$
                await(deletion);
                return "{}"; //$NON-NLS-1$
            });
            assertEquals(deleting.getId(), json(tool.execute(confirm)).get("blockingJobId").getAsString()); //$NON-NLS-1$
            assertEquals("a refused write asks nobody", 0, platform.consents.get()); //$NON-NLS-1$
            assertTrue(json(tool.execute(params("list", 45))).get("success").getAsBoolean()); //$NON-NLS-1$ //$NON-NLS-2$
        }
        finally
        {
            deletion.countDown();
        }
        awaitDeletable();

        platform.holdDelete();
        String writing = json(tool.execute(confirm)).get("jobId").getAsString(); //$NON-NLS-1$
        String refusal = OperationJob.busyRefusal(jobs, DeleteProjectTool.call("P", false)); //$NON-NLS-1$
        assertEquals(writing, json(refusal).get("blockingJobId").getAsString()); //$NON-NLS-1$
        assertEquals("a deletion of its infobase too", writing, BackgroundJobAdmission.activeProjectJob(jobs, //$NON-NLS-1$
            BackgroundJobAdmission.ProjectUse.DELETE_INFOBASE, List.of("P")).getId()); //$NON-NLS-1$
        platform.delete.countDown();
        awaitDeletable();
    }

    private void awaitDeletable() throws InterruptedException
    {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (OperationJob.busyRefusal(jobs, DeleteProjectTool.call("P", false)) != null) //$NON-NLS-1$
        {
            assertTrue("the project was never released", System.nanoTime() < end); //$NON-NLS-1$
            Thread.sleep(10);
        }
    }

    private void assertLockReleased()
    {
        var lock = LaunchLifecycleUtils.lockFor("P", applicationId); //$NON-NLS-1$
        assertTrue(lock.tryAcquire(30_000L, null).acquired());
        lock.unlock();
    }

    private Map<String, String> confirmedUninstall(int waitSeconds)
    {
        Map<String, String> params = params("uninstall", 45); //$NON-NLS-1$
        params.put("extensionName", "Runtime"); //$NON-NLS-1$ //$NON-NLS-2$
        JsonObject preview = json(tool.execute(params));
        assertTrue(preview.toString(), preview.get("requiresConfirmation").getAsBoolean()); //$NON-NLS-1$
        assertEquals("a preview asks nobody", 0, platform.consents.get()); //$NON-NLS-1$
        params.put("confirm", "true"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("expectedHash", preview.get("contentHash").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("waitSeconds", Integer.toString(waitSeconds)); //$NON-NLS-1$
        return params;
    }

    private Map<String, String> params(String action, int waitSeconds)
    {
        return new HashMap<>(Map.of("projectName", "P", "applicationId", applicationId, "action", action, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "waitSeconds", Integer.toString(waitSeconds))); //$NON-NLS-1$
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

    /** One installed extension behind a Designer connection whose steps a test can hold. */
    private static final class FakePlatform implements InfobaseExtensionsTool.Environment
    {
        final AtomicInteger connections = new AtomicInteger();
        final AtomicInteger consents = new AtomicInteger();
        final AtomicInteger deletes = new AtomicInteger();
        volatile List<Extension> states = List.of(RUNTIME);
        volatile ConsentDecision decision = ConsentDecision.ALLOW;
        volatile Runnable onConsent = () -> { };
        volatile RuntimeException deleteFailure;
        volatile CountDownLatch connecting = new CountDownLatch(1);
        volatile CountDownLatch connect = new CountDownLatch(0);
        volatile CountDownLatch deleting = new CountDownLatch(1);
        volatile CountDownLatch delete = new CountDownLatch(0);

        void holdConnection()
        {
            connecting = new CountDownLatch(1);
            connect = new CountDownLatch(1);
        }

        void holdDelete()
        {
            delete = new CountDownLatch(1);
        }

        @Override
        public InfobaseExtensionsTool.Resolved resolve(String projectName, String applicationId)
        {
            return new InfobaseExtensionsTool.Resolved(null, Mockito.mock(IProject.class),
                Mockito.mock(IApplication.class));
        }

        @Override
        public ConsentDecision consent(ConsentPreview preview)
        {
            consents.incrementAndGet();
            onConsent.run();
            return decision;
        }

        @Override
        public ToolResult withConnection(InfobaseExtensionsTool.Resolved target, IProgressMonitor monitor,
            DesignerExtensionBackend.Work work) throws Exception
        {
            connections.incrementAndGet();
            connecting.countDown();
            InfobaseExtensionsJobTest.await(connect);
            return work.run(new FakeBackend());
        }

        @Override
        public void checkWritable(InfobaseExtensionsTool.Resolved target, String applicationId, boolean sessions)
        {
            assertNull(target.errorJson());
        }

        private final class FakeBackend implements Backend
        {
            @Override
            public List<Extension> read()
            {
                return states;
            }

            @Override
            public void delete(String name)
            {
                deletes.incrementAndGet();
                deleting.countDown();
                InfobaseExtensionsJobTest.await(delete);
                if (deleteFailure != null)
                {
                    throw deleteFailure;
                }
                states = List.of();
            }

            @Override
            public void load(Path file, String name)
            {
                throw new AssertionError("only uninstall is exercised"); //$NON-NLS-1$
            }

            @Override
            public void update(String name)
            {
                throw new AssertionError("only uninstall is exercised"); //$NON-NLS-1$
            }

            @Override
            public void flags(String name, boolean safe, boolean protectedActions, Boolean active)
            {
                throw new AssertionError("only uninstall is exercised"); //$NON-NLS-1$
            }
        }
    }
}
