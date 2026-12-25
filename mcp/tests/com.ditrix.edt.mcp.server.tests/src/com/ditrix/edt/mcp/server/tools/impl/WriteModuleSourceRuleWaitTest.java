// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.ISchedulingRule;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.core.runtime.jobs.MultiRule;
import org.junit.After;
import org.junit.Test;
import org.mockito.Mockito;

import com.ditrix.edt.mcp.server.execution.ActiveToolCall;
import com.ditrix.edt.mcp.server.execution.ServerAccess;
import com.ditrix.edt.mcp.server.execution.ServerRuntime;
import com.ditrix.edt.mcp.server.execution.ToolCallResponder;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.impl.WriteModuleSourceTool.Landed;
import com.ditrix.edt.mcp.server.tools.impl.WriteModuleSourceTool.WritePlan;
import com.ditrix.edt.mcp.server.utils.BackgroundJobPolling;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.DedicatedJobRegistry;
import com.ditrix.edt.mcp.server.utils.ResourceFakes.DiskFile;
import com.ditrix.edt.mcp.server.utils.ResourceFakes.DiskFolder;
import com.ditrix.edt.mcp.server.utils.ResourceFakes.DiskWorkspace;
import com.ditrix.edt.mcp.server.utils.WriteStartGate;

/**
 * The bounded wait for the module's scheduling rule and the job mode of {@code write_module_source} (#1341). The
 * rule wait is a fake that polls the operation's monitor, as the platform's does, on a fake clock: nothing here
 * depends on the job scheduler's timing.
 */
public class WriteModuleSourceRuleWaitTest
{
    private static final String MODULE = "Module.bsl"; //$NON-NLS-1$
    private static final byte[] BEFORE = "Procedure Old()\nEndProcedure\n".getBytes(StandardCharsets.UTF_8); //$NON-NLS-1$
    private static final List<String> NEW_LINES = Arrays.asList("Procedure New()", "EndProcedure"); //$NON-NLS-1$ //$NON-NLS-2$
    private static final long DEADLINE_MS = 30_000L;
    private static final Pattern JOB_ID = Pattern.compile("jobId: \"?([0-9a-f-]{36})"); //$NON-NLS-1$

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

    /** A clock the test moves; the gate expires at {@link #DEADLINE_MS}. */
    private static final class Clock
    {
        long nowMs;

        WriteStartGate gate()
        {
            return WriteStartGate.of(() -> nowMs >= DEADLINE_MS, () -> true, DEADLINE_MS);
        }
    }

    private static final class Facts
    {
        final AtomicBoolean entered = new AtomicBoolean();
        final AtomicBoolean committed = new AtomicBoolean();
        final AtomicReference<String> hash = new AtomicReference<>();
    }

    private static WritePlan plan()
    {
        return new WritePlan(null, NEW_LINES, false, "\n", 2, null, null); //$NON-NLS-1$
    }

    private static Landed writeExisting(DiskFile module, WriteStartGate gate, Facts facts, Runnable duringPlan)
        throws Exception
    {
        return WriteModuleSourceTool.writeExisting(module.file(), false, () -> {
            duringPlan.run();
            return plan();
        }, () -> { }, gate, new WriteModuleSourceTool.WriteProgress(facts.entered, facts.committed, facts.hash));
    }

    private static void assertNothingRan(String error)
    {
        assertNotNull(error);
        assertTrue(error, ToolResult.isErrorPayload(error));
        assertTrue(error, error.contains(McpConstants.NOTHING_RAN_RETRY_IS_SAFE));
        assertTrue(error, error.contains("\"reason\":\"workspaceBusy\"")); //$NON-NLS-1$
        assertFalse(error, error.contains(ToolResult.KEY_MUTATION_COMMITTED));
    }

    // === the rule held past the deadline ===

    @Test
    public void aRuleHeldPastTheDeadlineWritesNothingEvenAfterItIsReleased() throws Exception
    {
        DiskWorkspace workspace = new DiskWorkspace();
        DiskFile module = new DiskFile(workspace, MODULE, BEFORE.clone());
        Clock clock = new Clock();
        // Another operation holds the rule for 100 s, longer than the 30 s the write waits.
        workspace.heldPolls = 10;
        workspace.onPoll = () -> clock.nowMs += 10_000L;
        Facts facts = new Facts();

        Landed landed = writeExisting(module, clock.gate(), facts, () -> { });

        assertNothingRan(landed.plan.error);
        assertNull(landed.rollback);
        assertFalse(facts.entered.get());
        assertFalse(facts.committed.get());
        // The holder releases the rule; the write that gave up never runs.
        workspace.heldPolls = 0;
        assertEquals(Collections.singletonList("gaveUp"), workspace.journal); //$NON-NLS-1$
        assertArrayEquals(BEFORE, module.disk);
        // The same write with a new gate goes through: the rule was the only obstacle.
        Facts again = new Facts();
        assertNull(writeExisting(module, new Clock().gate(), again, () -> { }).plan.error);
        assertTrue(again.committed.get());
    }

    @Test
    public void aNewModuleIsNotCreatedWhileItsFolderStaysLocked() throws Exception
    {
        DiskWorkspace workspace = new DiskWorkspace();
        DiskFolder folder = new DiskFolder(workspace, "src/A", false); //$NON-NLS-1$
        DiskFile module = new DiskFile(workspace, MODULE, null).in(folder);
        Clock clock = new Clock();
        workspace.heldPolls = 10;
        workspace.onPoll = () -> clock.nowMs += 10_000L;
        Facts facts = new Facts();

        Landed landed = WriteModuleSourceTool.writeNew(module.file(), plan(), false, new ArrayList<IFolder>(),
            clock.gate(), new WriteModuleSourceTool.WriteProgress(facts.entered, facts.committed, facts.hash));

        assertNothingRan(landed.plan.error);
        workspace.heldPolls = 0;
        assertEquals(Collections.singletonList("gaveUp"), workspace.journal); //$NON-NLS-1$
        assertFalse(folder.exists);
        assertFalse(module.known);
        assertFalse(facts.entered.get());
    }

    @Test
    public void aNewModuleIsCreatedInsideOneOperationHoldingTheRulesOfItsFolders() throws Exception
    {
        DiskWorkspace workspace = new DiskWorkspace();
        DiskFolder upper = new DiskFolder(workspace, "src/A", false); //$NON-NLS-1$
        DiskFolder lower = new DiskFolder(workspace, "src/A/B", false).in(upper); //$NON-NLS-1$
        DiskFile module = new DiskFile(workspace, MODULE, null).in(lower);

        Landed landed = WriteModuleSourceTool.writeNew(module.file(), plan(), true, new ArrayList<IFolder>(),
            new Clock().gate(),
            new WriteModuleSourceTool.WriteProgress(new Facts().entered, new AtomicBoolean(), new AtomicReference<>()));

        assertNull(landed.plan.error);
        assertEquals(IWorkspace.AVOID_UPDATE, workspace.ranWithFlags);
        assertEquals(Arrays.asList(workspace.rule("create", module.file()), workspace.rule("refresh", module.file()), //$NON-NLS-1$ //$NON-NLS-2$
            workspace.rule("create", lower.folder()), workspace.rule("delete", lower.folder()), //$NON-NLS-1$ //$NON-NLS-2$
            workspace.rule("create", upper.folder()), workspace.rule("delete", upper.folder())), //$NON-NLS-1$ //$NON-NLS-2$
            Arrays.asList(((MultiRule) workspace.ranUnder).getChildren()));
        assertTrue(module.known);
    }

    // === the deadline racing the start of the write ===

    @Test
    public void theDeadlinePassingAfterTheRuleIsGrantedButBeforeTheWriteRefusesIt() throws Exception
    {
        // The rule is granted at once, so the wait sees no cancellation; the deadline passes while the write plans
        // under the rule. The admission right before the mutation is what decides: nothing is written.
        DiskWorkspace workspace = new DiskWorkspace();
        DiskFile module = new DiskFile(workspace, MODULE, BEFORE.clone());
        Clock clock = new Clock();
        Facts facts = new Facts();

        Landed landed = writeExisting(module, clock.gate(), facts, () -> clock.nowMs = DEADLINE_MS);

        assertNothingRan(landed.plan.error);
        assertEquals(Arrays.asList("run", "ran"), workspace.journal); //$NON-NLS-1$ //$NON-NLS-2$
        assertArrayEquals(BEFORE, module.disk);
        assertFalse(facts.entered.get());
    }

    @Test
    public void aWriteAdmittedBeforeTheDeadlineIsNotUndoneByIt() throws Exception
    {
        Clock clock = new Clock();
        WriteStartGate gate = clock.gate();
        IProgressMonitor monitor = gate.monitor();
        assertTrue(gate.enter());
        clock.nowMs = DEADLINE_MS * 2;
        // Entered first: the deadline neither cancels the wait's monitor nor takes the admission back.
        assertFalse(monitor.isCanceled());
        assertTrue(gate.enter());
        assertTrue(gate.entered());
    }

    @Test
    public void aGateThatGaveUpNeverAdmitsLater() throws Exception
    {
        long[] now = { 0L };
        WriteStartGate gate = WriteStartGate.of(() -> now[0] >= DEADLINE_MS, () -> true, DEADLINE_MS);
        IProgressMonitor monitor = gate.monitor();
        now[0] = DEADLINE_MS;
        assertTrue(monitor.isCanceled());
        // Even a clock that would allow it again cannot revive the refusal.
        now[0] = 0L;
        assertFalse(gate.enter());
        assertFalse(gate.entered());
    }

    @Test
    public void aJobGateAdmitsOnlyThroughTheJobsCommit()
    {
        FakeProgress progress = new FakeProgress();
        progress.commit = false; // the registry's deadline or cancel_job won
        WriteStartGate refused = WriteStartGate.forJob(progress, 120_000L, 5_000L);
        assertFalse(refused.enter());
        assertTrue(refused.monitor().isCanceled());

        FakeProgress live = new FakeProgress();
        WriteStartGate admitted = WriteStartGate.forJob(live, 120_000L, 5_000L);
        assertFalse(admitted.monitor().isCanceled());
        assertTrue(admitted.enter());
        assertTrue(live.committed);

        // The reserve: with 5 s of the budget left the wait gives up, and the commit is not even asked.
        FakeProgress late = new FakeProgress();
        late.remaining = 5_000L;
        WriteStartGate expired = WriteStartGate.forJob(late, 120_000L, 5_000L);
        assertTrue(expired.monitor().isCanceled());
        assertFalse(expired.enter());
        assertFalse(late.committed);

        FakeProgress cancelled = new FakeProgress();
        cancelled.cancellation = true;
        assertFalse(WriteStartGate.forJob(cancelled, 120_000L, 5_000L).enter());
    }

    private static final class FakeProgress implements BackgroundJobs.ProgressReporter
    {
        boolean commit = true;
        boolean committed;
        boolean cancellation;
        long remaining = 60_000L;

        @Override
        public void add(String message)
        {
            // not recorded
        }

        @Override
        public boolean tryCommit()
        {
            committed = commit;
            return commit;
        }

        @Override
        public boolean isCancellationRequested()
        {
            return cancellation;
        }

        @Override
        public long remainingMillis()
        {
            return remaining;
        }
    }

    // === who holds the rule ===

    @Test
    public void theRefusalNamesTheRunningJobThatHoldsAConflictingRule() throws Exception
    {
        ISchedulingRule rule = new ISchedulingRule()
        {
            @Override
            public boolean contains(ISchedulingRule other)
            {
                return other == this;
            }

            @Override
            public boolean isConflicting(ISchedulingRule other)
            {
                return other == this;
            }
        };
        CountDownLatch running = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Job holder = new Job("Building workspace") //$NON-NLS-1$
        {
            @Override
            protected IStatus run(IProgressMonitor monitor)
            {
                running.countDown();
                try
                {
                    release.await(30, TimeUnit.SECONDS);
                }
                catch (InterruptedException e)
                {
                    Thread.currentThread().interrupt();
                }
                return Status.OK_STATUS;
            }
        };
        holder.setRule(rule);
        holder.setSystem(true);
        holder.schedule();
        try
        {
            assertTrue(running.await(30, TimeUnit.SECONDS));
            String refusal = WriteStartGate.of(() -> true, () -> true, DEADLINE_MS)
                .refusal(WriteModuleSourceTool.NAME, "/P/Module.bsl", rule); //$NON-NLS-1$
            assertNothingRan(refusal);
            assertTrue(refusal, refusal.contains("EDT is busy with: Building workspace")); //$NON-NLS-1$
            assertTrue(refusal, refusal.contains("\"busyWith\":[\"Building workspace")); //$NON-NLS-1$
            assertTrue(refusal, refusal.contains("within 30 s")); //$NON-NLS-1$
        }
        finally
        {
            release.countDown();
            holder.join(30_000L, new NullProgressMonitor());
        }
    }

    // === the job mode ===

    @Test
    public void aWriteThatEndsInTimeAnswersExactlyAsBefore()
    {
        BackgroundJobs jobs = jobs();
        String answer = WriteModuleSourceTool.runAsJob(jobs, 30, gate -> gate.enter() ? "the answer" : "refused"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("the answer", answer); //$NON-NLS-1$
        // Answered inline: no record is left behind.
        assertTrue(jobs.running().isEmpty());
    }

    @Test
    public void aWriteThatOutlivesTheWaitHandsTheFullResultToGetJobStatus() throws Exception
    {
        BackgroundJobs jobs = jobs();
        CountDownLatch finish = new CountDownLatch(1);
        String full = "---\ntool: write_module_source\nstatus: success\n---\nWrote 2 lines."; //$NON-NLS-1$

        String pending = WriteModuleSourceTool.runAsJob(jobs, 0, gate -> {
            await(finish);
            return gate.enter() ? full : "refused"; //$NON-NLS-1$
        });

        assertFalse(pending, ToolResult.isErrorPayload(pending));
        assertTrue(pending, pending.contains("status: running")); //$NON-NLS-1$
        assertTrue(pending, pending.contains("get_job_status")); //$NON-NLS-1$
        Matcher id = JOB_ID.matcher(pending);
        assertTrue(pending, id.find());
        finish.countDown();
        JobSnapshot done = BackgroundJobPolling.await(jobs, id.group(1), 30);
        assertEquals(BackgroundJobs.Status.DONE, done.getStatus());
        assertEquals(full, done.getResult());
        String polled = new GetJobStatusTool(jobs).execute(Map.of("jobId", id.group(1))); //$NON-NLS-1$
        assertTrue(polled, polled.contains(full));
    }

    @Test
    public void cancelJobBeforeTheWriteKeepsItFromStarting() throws Exception
    {
        BackgroundJobs jobs = jobs();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch proceed = new CountDownLatch(1);
        CountDownLatch ended = new CountDownLatch(1);
        AtomicBoolean wrote = new AtomicBoolean(true);

        String pending = WriteModuleSourceTool.runAsJob(jobs, 0, gate -> {
            try
            {
                started.countDown();
                // The work is still before its write when the cancellation lands; an interrupt does not stop it.
                awaitUninterruptibly(proceed);
                wrote.set(gate.enter());
                return "answer"; //$NON-NLS-1$
            }
            finally
            {
                ended.countDown();
            }
        });
        Matcher id = JOB_ID.matcher(pending);
        assertTrue(pending, id.find());
        assertTrue(started.await(30, TimeUnit.SECONDS));

        assertEquals(BackgroundJobs.CancellationOutcome.CANCELLED, jobs.cancel(id.group(1)).getOutcome());
        proceed.countDown();
        assertTrue(ended.await(30, TimeUnit.SECONDS));
        assertFalse("a cancelled job must not start the write", wrote.get()); //$NON-NLS-1$
    }

    @Test
    public void aClientCancellingTheWaitLeavesTheJobFindable() throws Exception
    {
        // notifications/cancelled interrupts the thread that waits: the call answers with the jobId at once, and
        // the job stays in the registry for get_job_status and cancel_job.
        BackgroundJobs jobs = jobs();
        CountDownLatch finish = new CountDownLatch(1);
        Thread.currentThread().interrupt();
        String pending;
        try
        {
            pending = WriteModuleSourceTool.runAsJob(jobs, 30, gate -> {
                awaitUninterruptibly(finish);
                return "answer"; //$NON-NLS-1$
            });
        }
        finally
        {
            assertTrue("the interrupt is kept for the caller", Thread.interrupted()); //$NON-NLS-1$
        }
        Matcher id = JOB_ID.matcher(pending);
        assertTrue(pending, id.find());
        assertNotNull(jobs.get(id.group(1)));
        finish.countDown();
        assertEquals("answer", BackgroundJobPolling.await(jobs, id.group(1), 30).getResult()); //$NON-NLS-1$
    }

    /** The client gets no answer of a cancelled call: what became of its write stays readable under the job id. */
    @Test
    public void aCancelledCallLeavesTheOutcomeOfItsWriteReadable()
    {
        BackgroundJobs jobs = jobs();
        ActiveToolCall call = new ActiveToolCall(Mockito.mock(ToolCallResponder.class), WriteModuleSourceTool.NAME, 1,
            null);
        ServerRuntime server = Mockito.mock(ServerRuntime.class);
        Mockito.when(server.getExecutingToolCall()).thenReturn(call);
        AtomicReference<String> jobId = new AtomicReference<>();
        Supplier<ServerRuntime> previous = ServerAccess.install(() -> server);
        try
        {
            assertEquals("the answer", WriteModuleSourceTool.runAsJob(jobs, 30, gate -> { //$NON-NLS-1$
                jobId.set(jobs.running().get(0).getId());
                return gate.enter() ? "the answer" : "refused"; //$NON-NLS-1$ //$NON-NLS-2$
            }));
            // The cancellation comes after the wait and before the answer is sent.
            assertTrue(call.select(ActiveToolCall.Outcome.CANCELLED, null));
        }
        finally
        {
            ServerAccess.install(previous);
        }
        String status = new GetJobStatusTool(jobs).execute(Map.of("jobId", jobId.get())); //$NON-NLS-1$
        assertTrue(status, status.contains("the answer")); //$NON-NLS-1$
    }

    // === the write pool is its own (#1341) ===

    /** Occupies every worker of {@code jobs} until {@code release} opens; returns once all are running. */
    private static void fill(BackgroundJobs jobs, int workers, CountDownLatch release) throws Exception
    {
        CountDownLatch running = new CountDownLatch(workers);
        for (int i = 0; i < workers; i++)
        {
            jobs.start("pool_filler", 120_000L, "filler", progress -> { //$NON-NLS-1$ //$NON-NLS-2$
                running.countDown();
                awaitUninterruptibly(release);
                return null;
            });
        }
        assertTrue("every worker is taken", running.await(30, TimeUnit.SECONDS)); //$NON-NLS-1$
    }

    @Test
    public void aWriteStillAnswersInlineWhileTheSharedPoolIsFull() throws Exception
    {
        BackgroundJobs shared = BackgroundJobs.shared();
        CountDownLatch release = new CountDownLatch(1);
        try
        {
            fill(shared, shared.getWorkerThreads(), release);
            // A refused request is answered by the job, so it proves the write ran on a pool of its own.
            String answer = new WriteModuleSourceTool().execute(Map.of("waitSeconds", "10")); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(answer, answer.contains("projectName")); //$NON-NLS-1$
            assertFalse(answer, answer.contains("jobId")); //$NON-NLS-1$
        }
        finally
        {
            release.countDown();
        }
    }

    @Test
    public void aSharedJobStillRunsWhileTheWritePoolIsFull() throws Exception
    {
        BackgroundJobs writes = DedicatedJobRegistry.MODULE_WRITES.shared();
        CountDownLatch release = new CountDownLatch(1);
        try
        {
            fill(writes, writes.getWorkerThreads(), release);
            BackgroundJobs shared = BackgroundJobs.shared();
            JobSnapshot other = shared.start("other_tool", 60_000L, "other", progress -> "ran"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            JobSnapshot done = BackgroundJobPolling.await(shared, other.getId(), 30);
            assertEquals(BackgroundJobs.Status.DONE, done.getStatus());
            assertEquals("ran", done.getResult()); //$NON-NLS-1$
        }
        finally
        {
            release.countDown();
        }
    }

    @Test
    public void getJobStatusAndCancelJobFindAWriteJob() throws Exception
    {
        BackgroundJobs writes = DedicatedJobRegistry.MODULE_WRITES.shared();
        CountDownLatch finish = new CountDownLatch(1);
        try
        {
            String pending = WriteModuleSourceTool.runAsJob(writes, 0, gate -> {
                awaitUninterruptibly(finish);
                return "answer"; //$NON-NLS-1$
            });
            Matcher id = JOB_ID.matcher(pending);
            assertTrue(pending, id.find());
            String status = new GetJobStatusTool().execute(Map.of("jobId", id.group(1), "waitSeconds", "0")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            assertTrue(status, status.contains("write_module_source")); //$NON-NLS-1$
            String preview = new CancelJobTool().execute(Map.of("jobId", id.group(1))); //$NON-NLS-1$
            assertTrue(preview, preview.contains("cancellation: preview")); //$NON-NLS-1$
        }
        finally
        {
            finish.countDown();
        }
    }

    @Test
    public void aClosedRegistryRunsNothing()
    {
        BackgroundJobs jobs = jobs();
        jobs.close();
        AtomicBoolean ran = new AtomicBoolean();
        String answer = WriteModuleSourceTool.runAsJob(jobs, 30, gate -> {
            ran.set(true);
            return "answer"; //$NON-NLS-1$
        });
        assertTrue(answer, ToolResult.isErrorPayload(answer));
        assertTrue(answer, answer.contains(McpConstants.NOTHING_RAN));
        assertFalse(ran.get());
    }

    private static void awaitUninterruptibly(CountDownLatch latch)
    {
        boolean interrupted = false;
        while (true)
        {
            try
            {
                assertTrue(latch.await(30, TimeUnit.SECONDS));
                break;
            }
            catch (InterruptedException e)
            {
                interrupted = true;
            }
        }
        if (interrupted)
        {
            Thread.currentThread().interrupt();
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
            throw new IllegalStateException(e);
        }
    }
}
