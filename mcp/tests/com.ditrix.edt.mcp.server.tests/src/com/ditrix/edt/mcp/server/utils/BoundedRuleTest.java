// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.ISchedulingRule;
import org.eclipse.core.runtime.jobs.Job;
import org.junit.Test;

import com.ditrix.edt.mcp.server.utils.ResourceFakes.DiskFile;
import com.ditrix.edt.mcp.server.utils.ResourceFakes.DiskWorkspace;

/**
 * The bounded rule wait of {@link BoundedRule} (#1352). The waits end by the gate only: another holder keeps the rule
 * until the test lets it go, so no outcome depends on the scheduler's timing.
 */
public class BoundedRuleTest
{
    private static final byte[] OLD = "old".getBytes(StandardCharsets.UTF_8); //$NON-NLS-1$

    private static ISchedulingRule selfConflictingRule()
    {
        return new ISchedulingRule()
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
    }

    /** A job that holds {@code rule} until {@link #release()}. */
    private static final class Holder implements AutoCloseable
    {
        private final CountDownLatch holding = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);
        private final Job job;

        Holder(ISchedulingRule rule) throws InterruptedException
        {
            job = Job.create("Test rule holder", monitor -> { //$NON-NLS-1$
                holding.countDown();
                try
                {
                    release.await(30, TimeUnit.SECONDS);
                }
                catch (InterruptedException e)
                {
                    Thread.currentThread().interrupt();
                }
                return Status.OK_STATUS;
            });
            job.setRule(rule);
            job.setSystem(true);
            job.schedule();
            assertTrue(holding.await(30, TimeUnit.SECONDS));
        }

        void release() throws InterruptedException
        {
            release.countDown();
            job.join(30_000L, new NullProgressMonitor());
        }

        @Override
        public void close() throws InterruptedException
        {
            release();
        }
    }

    // === handOff: the rule held across the work ===

    @Test
    public void workWhoseRuleStaysHeldPastTheBoundNeverRunsEvenAfterTheRuleIsReleased() throws Exception
    {
        ISchedulingRule rule = selfConflictingRule();
        AtomicBoolean ran = new AtomicBoolean();
        // The bound has passed; the holder keeps the rule until after the answer.
        WriteStartGate gate = WriteStartGate.of(() -> true, () -> true, 30_000L);
        try (Holder holder = new Holder(rule))
        {
            assertFalse(BoundedRule.handOff("test", rule, gate, () -> ran.set(true))); //$NON-NLS-1$
            assertTrue(gate.expiredBeforeEntry());
            holder.release();
        }
        assertFalse(ran.get());
        assertFalse(gate.enter());
        assertNull("the failed wait leaves no rule behind", Job.getJobManager().currentRule()); //$NON-NLS-1$
    }

    @Test
    public void workRunsHoldingTheRuleAndReleasesItAfterwards()
    {
        ISchedulingRule rule = selfConflictingRule();
        AtomicReference<ISchedulingRule> during = new AtomicReference<>();
        WriteStartGate gate = WriteStartGate.within(30_000L);

        assertTrue(BoundedRule.handOff("test", rule, gate, //$NON-NLS-1$
            () -> during.set(Job.getJobManager().currentRule())));

        assertSame(rule, during.get());
        assertTrue(gate.entered());
        assertNull(Job.getJobManager().currentRule());
    }

    @Test
    public void aFailureOfTheWorkReachesTheCallerAfterTheRuleIsReleased()
    {
        ISchedulingRule rule = selfConflictingRule();
        IllegalStateException failure = new IllegalStateException("work failed"); //$NON-NLS-1$

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
            () -> BoundedRule.handOff("test", rule, WriteStartGate.within(30_000L), () -> { //$NON-NLS-1$
                throw failure;
            }));

        assertSame(failure, thrown);
        assertNull(Job.getJobManager().currentRule());
    }

    @Test
    public void workQueuedPastTheBoundDoesNotStartWhenItsHolderRunsItLate()
    {
        // A UIJob got the rule, but SWT runs it only after the caller was answered: the gate refuses it then.
        AtomicBoolean expired = new AtomicBoolean();
        WriteStartGate gate = WriteStartGate.of(expired::get, () -> true, 30_000L);
        AtomicReference<Runnable> queued = new AtomicReference<>();
        AtomicBoolean ran = new AtomicBoolean();
        BoundedRule.Holder late = (rule, g, body) -> {
            queued.set(body);
            expired.set(true);
            g.monitor().isCanceled();
        };

        assertFalse(BoundedRule.handOff(late, selfConflictingRule(), gate, () -> ran.set(true)));
        queued.get().run();

        assertFalse(ran.get());
        assertTrue(gate.expiredBeforeEntry());
    }

    // === run: one workspace operation ===

    @Test
    public void anOperationThatGaveUpWaitingNeverRuns() throws Exception
    {
        DiskWorkspace workspace = new DiskWorkspace();
        DiskFile file = new DiskFile(workspace, "Template.txt", OLD.clone()); //$NON-NLS-1$
        long[] now = new long[1];
        WriteStartGate gate = WriteStartGate.of(() -> now[0] >= 30_000L, () -> true, 30_000L);
        workspace.heldPolls = 10;
        workspace.onPoll = () -> now[0] += 10_000L;
        AtomicBoolean ran = new AtomicBoolean();

        assertFalse(BoundedRule.run(workspace.workspace(), workspace.rule("modify", file.file()), gate, //$NON-NLS-1$
            monitor -> ran.set(gate.enter())));

        assertFalse(ran.get());
        assertEquals(Collections.singletonList("gaveUp"), workspace.journal); //$NON-NLS-1$
        assertFalse(gate.enter());
    }

    @Test
    public void anOperationWhoseRuleIsFreeRunsOnce() throws Exception
    {
        DiskWorkspace workspace = new DiskWorkspace();
        DiskFile file = new DiskFile(workspace, "Template.txt", OLD.clone()); //$NON-NLS-1$
        WriteStartGate gate = WriteStartGate.within(30_000L);
        AtomicBoolean ran = new AtomicBoolean();

        assertTrue(BoundedRule.run(workspace.workspace(), workspace.rule("modify", file.file()), gate, //$NON-NLS-1$
            monitor -> ran.set(gate.enter())));

        assertTrue(ran.get());
        assertEquals(java.util.Arrays.asList("run", "ran"), workspace.journal); //$NON-NLS-1$ //$NON-NLS-2$
    }
}
