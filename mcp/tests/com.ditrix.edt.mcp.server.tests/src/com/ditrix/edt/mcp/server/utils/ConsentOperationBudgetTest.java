/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.*;

import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import org.eclipse.core.runtime.OperationCanceledException;
import org.junit.Test;

import com.ditrix.edt.mcp.server.host.HostKind;
import com.ditrix.edt.mcp.server.McpServer;

/** Virtual time exercises the actual phase clock and BoundedJob, without wall-clock sleeps. */
public class ConsentOperationBudgetTest
{
    private static final class Clock
    {
        private final AtomicLong nanos = new AtomicLong();

        void advance(long millis)
        {
            nanos.addAndGet(TimeUnit.MILLISECONDS.toNanos(millis));
        }

        ConsentOperationBudget budget(long operationMs, HostKind host)
        {
            return new ConsentOperationBudget(operationMs, host, nanos::get);
        }
    }

    @Test
    public void immediateConsentExpiresExactlyAtOperationDeadline()
    {
        Clock clock = new Clock();
        var budget = clock.budget(60_000L, HostKind.WINDOWED);
        var result = ConsentOperationBudget.run("immediate consent", 60_000L, budget, monitor -> { //$NON-NLS-1$
            assertTrue(ConsentOperationBudget.consent(() -> true));
            assertEquals(60_000L, budget.deadline().remainingMs());
            clock.advance(59_999L);
            assertEquals(1L, budget.deadline().remainingMs());
            clock.advance(1L);
            assertEquals(0L, budget.deadline().remainingMs());
        }, null);
        assertEquals(BoundedJob.Outcome.TIMED_OUT, result.getOutcome());
    }

    @Test
    public void thirtySecondConsentAnd301SecondOperationFit330Seconds()
    {
        Clock clock = new Clock();
        var budget = clock.budget(330_000L, HostKind.WINDOWED);
        var result = ConsentOperationBudget.run("slow consent", 330_000L, budget, monitor -> { //$NON-NLS-1$
            clock.advance(12_000L);
            assertTrue(ConsentOperationBudget.consent(() -> {
                clock.advance(30_000L);
                return true;
            }));
            assertEquals(318_000L, budget.deadline().remainingMs());
            clock.advance(301_000L);
            assertEquals(17_000L, budget.deadline().remainingMs());
        }, null);
        assertEquals(BoundedJob.Outcome.COMPLETED, result.getOutcome());
        assertNull(result.getFailure());
    }

    @Test
    public void nearLimitConsentLeavesFullOperationAndTransportMargin()
    {
        final long OP_MS = MetadataCascadeBudget.MAX_EXTENSION_TIMEOUT_SECONDS * 1000L;
        Clock clock = new Clock();
        var budget = clock.budget(OP_MS, HostKind.WINDOWED);
        ConsentOperationBudget.bind(budget, () -> {
            clock.advance(ConsentOperationBudget.PREFLIGHT_WAIT_MS - 1L);
            assertTrue(budget.startOperation());
            ConsentOperationBudget.consent(() -> {
                clock.advance(ConsentOperationBudget.CONSENT_WAIT_MS - 1L);
                return true;
            });
            assertEquals(OP_MS, budget.deadline().remainingMs());
            clock.advance(OP_MS - 1L);
            assertEquals(1L, budget.deadline().remainingMs());
        }).run();
        long maximum = MetadataCascadeBudget.RESERVES_MS - McpServer.TOOL_DELIVERY_RESERVE_MS
            + ConsentOperationBudget.PREFLIGHT_WAIT_MS + ConsentOperationBudget.CONSENT_WAIT_MS + OP_MS;
        assertTrue(maximum < McpServer.DEFERRED_RESPONSE_DEADLINE_MS);
        assertTrue(maximum + 30_000L <= McpServer.DEFERRED_RESPONSE_DEADLINE_MS);
    }

    @Test
    public void planningLongerThanPreflightUsesTheOperationTimeoutAndConsentOnlyPausesIt()
    {
        Clock clock = new Clock();
        var budget = clock.budget(330_000L, HostKind.WINDOWED);
        AtomicBoolean asked = new AtomicBoolean();
        var result = ConsentOperationBudget.run("native planning", 330_000L, budget, monitor -> { //$NON-NLS-1$
            clock.advance(75_000L);
            ConsentOperationBudget.consent(() -> {
                asked.set(true);
                clock.advance(30_000L);
                return true;
            });
            assertEquals(255_000L, budget.deadline().remainingMs());
            clock.advance(254_999L);
            assertEquals(1L, budget.deadline().remainingMs());
            clock.advance(1L);
            assertEquals(0L, budget.deadline().remainingMs());
        }, null);
        assertEquals(BoundedJob.Outcome.TIMED_OUT, result.getOutcome());
        assertTrue(asked.get());
    }

    @Test
    public void expiredPlanningCannotAskForConsentAndGainAnotherTimeout()
    {
        Clock clock = new Clock();
        var budget = clock.budget(60_000L, HostKind.WINDOWED);
        AtomicBoolean asked = new AtomicBoolean();
        assertTrue(budget.startOperation());
        clock.advance(60_000L);
        assertThrows(OperationCanceledException.class, () -> ConsentOperationBudget.bind(budget, () ->
            ConsentOperationBudget.consent(() -> asked.compareAndSet(false, true))).run());
        assertFalse(asked.get());
    }

    @Test
    public void subMillisecondPlanningIsNotGivenBackOnEveryConsentReturn()
    {
        AtomicLong nanos = new AtomicLong();
        var budget = new ConsentOperationBudget(1_000L, HostKind.WINDOWED, nanos::get);
        assertTrue(budget.startOperation());
        nanos.addAndGet(123L);
        ConsentOperationBudget.bind(budget, () -> ConsentOperationBudget.consent(() -> {
            nanos.addAndGet(TimeUnit.SECONDS.toNanos(20));
            return true;
        })).run();
        nanos.addAndGet(TimeUnit.MILLISECONDS.toNanos(1_000L) - 124L);
        assertEquals(1L, budget.deadline().remainingMs());
        nanos.incrementAndGet();
        assertEquals(0L, budget.deadline().remainingMs());
    }

    /**
     * AO1fv: the consent phase keeps its slack whatever the probe spent - the prompt shrinks to the live
     * remainder - and a maximal probe + maximal prompt still close the phase before its deadline.
     */
    @Test
    public void promptTakesOnlyTheLiveConsentRemainderMinusSlack()
    {
        assertEquals(DestructiveConsentGate.SHELL_PROBE_TIMEOUT_MS
            + ConsentOperationBudget.MAX_PROMPT_WAIT_SECONDS * 1000L + ToolWaitBudget.PHASE_SLACK_MS,
            ConsentOperationBudget.CONSENT_WAIT_MS);
        for (long probeMs : new long[] {0L, 4_999L, 5_000L, 20_000L, 59_000L})
        {
            Clock clock = new Clock();
            var budget = clock.budget(330_000L, HostKind.WINDOWED);
            ConsentOperationBudget.bind(budget, () -> ConsentOperationBudget.consent(() -> {
                clock.advance(probeMs);
                int prompt = ConsentOperationBudget.promptWaitSeconds("delete_metadata", 600); //$NON-NLS-1$
                long live = (ConsentOperationBudget.CONSENT_WAIT_MS - probeMs - ToolWaitBudget.PHASE_SLACK_MS) / 1000L;
                assertEquals("probe " + probeMs, Math.max(1L, Math.min(55L, live)), prompt); //$NON-NLS-1$
                clock.advance(prompt * 1000L);
                if (live >= 1L)
                    assertTrue(budget.deadline().remainingMs() >= ToolWaitBudget.PHASE_SLACK_MS);
                return false;
            })).run();
        }
        // Outside a consent phase only the static cap applies.
        assertEquals(55, ConsentOperationBudget.promptWaitSeconds("delete_metadata", 600)); //$NON-NLS-1$
    }

    @Test
    public void headlessConsentUsesNoAdditionalAllowance()
    {
        Clock clock = new Clock();
        var budget = clock.budget(330_000L, HostKind.HEADLESS);
        ConsentOperationBudget.bind(budget, () -> {
            clock.advance(59_999L);
            ConsentOperationBudget.consent(() -> true);
            assertEquals(330_000L, budget.deadline().remainingMs());
        }).run();
    }

    @Test
    public void expiredPreparationCannotAskOrMutateLater()
    {
        Clock clock = new Clock();
        var budget = clock.budget(330_000L, HostKind.WINDOWED);
        AtomicBoolean asked = new AtomicBoolean();
        Runnable queuedUi = ConsentOperationBudget.bind(budget, () ->
            ConsentOperationBudget.consent(() -> asked.compareAndSet(false, true)));
        clock.advance(ConsentOperationBudget.PREFLIGHT_WAIT_MS);
        assertThrows(OperationCanceledException.class, queuedUi::run);
        assertFalse(asked.get());
        assertFalse(budget.deadline().startPhase(330_000L));
    }

    @Test
    public void lateAllowCannotStartMutationOrResetExpiredConsent()
    {
        Clock clock = new Clock();
        var budget = clock.budget(330_000L, HostKind.WINDOWED);
        AtomicBoolean mutated = new AtomicBoolean();
        assertThrows(OperationCanceledException.class, () -> ConsentOperationBudget.bind(budget, () -> {
            ConsentOperationBudget.consent(() -> {
                clock.advance(ConsentOperationBudget.CONSENT_WAIT_MS);
                return true;
            });
            mutated.set(true);
        }).run());
        assertFalse(mutated.get());
        assertEquals(0L, budget.deadline().remainingMs());
    }

    @Test
    public void nestedAdaptersDoNotRestartTheOperationClockAndBindingsAreRestored()
    {
        Clock clock = new Clock();
        var budget = clock.budget(60_000L, HostKind.WINDOWED);
        ConsentOperationBudget.bind(budget, () -> {
            ConsentOperationBudget.consent(() -> ConsentOperationBudget.consent(() -> {
                clock.advance(30_000L);
                return false;
            }));
            assertEquals(60_000L, budget.deadline().remainingMs());
            assertThrows(OperationCanceledException.class, () -> ConsentOperationBudget.consent(() -> true));
        }).run();
        // No budget leaks onto this thread after the invocation, even for denial.
        assertTrue(ConsentOperationBudget.consent(() -> true));
    }

    @Test
    public void expiredOperationReleasesCallerWhileNativeWorkIsStillRunning() throws Exception
    {
        Clock clock = new Clock();
        var budget = clock.budget(10_000L, HostKind.WINDOWED);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch ended = new CountDownLatch(1);
        var caller = CompletableFuture.supplyAsync(() -> ConsentOperationBudget.run("phase wakeup", //$NON-NLS-1$
            10_000L, budget, monitor -> {
                ConsentOperationBudget.consent(() -> true);
                entered.countDown();
                assertTrue(release.await(5, TimeUnit.SECONDS));
            }, ended::countDown));
        try
        {
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            clock.advance(10_000L);
            assertEquals(0L, budget.deadline().remainingMs());
            assertEquals(BoundedJob.Outcome.TIMED_OUT, caller.get(5, TimeUnit.SECONDS).getOutcome());
            assertEquals(1L, ended.getCount());
            assertFalse(budget.deadline().startPhase(10_000L));
        }
        finally
        {
            release.countDown();
            assertTrue(ended.await(5, TimeUnit.SECONDS));
            caller.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    public void interruptedCallerRevokesLateConsentAndPreservesItsInterruptFlag() throws Exception
    {
        Clock clock = new Clock();
        var budget = clock.budget(60_000L, HostKind.WINDOWED);
        CountDownLatch asking = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch ended = new CountDownLatch(1);
        AtomicBoolean mutated = new AtomicBoolean();
        var answer = new CompletableFuture<BoundedJob.Result>();
        AtomicBoolean interrupted = new AtomicBoolean();
        Thread caller = new Thread(() -> {
            answer.complete(ConsentOperationBudget.run("interrupted consent", 60_000L, budget, monitor -> { //$NON-NLS-1$
                ConsentOperationBudget.consent(() -> {
                    asking.countDown();
                    try
                    {
                        assertTrue(release.await(5, TimeUnit.SECONDS));
                    }
                    catch (InterruptedException e)
                    {
                        throw new AssertionError(e);
                    }
                    return true;
                });
                mutated.set(true);
            }, ended::countDown));
            interrupted.set(Thread.currentThread().isInterrupted());
        });
        caller.start();
        try
        {
            assertTrue(asking.await(5, TimeUnit.SECONDS));
            // Eclipse swallows an interrupt that arrives while the caller is still scheduling the job.
            while (!isWaitingForTheJob(caller))
            {
                assertTrue("the caller must get to its wait", caller.isAlive()); //$NON-NLS-1$
                Thread.sleep(5);
            }
            caller.interrupt();
            assertEquals(BoundedJob.Outcome.INTERRUPTED, answer.get(5, TimeUnit.SECONDS).getOutcome());
            caller.join(5_000L);
            assertFalse(caller.isAlive());
            assertTrue(interrupted.get());
            assertEquals(0L, budget.deadline().remainingMs());
        }
        finally
        {
            release.countDown();
            assertTrue(ended.await(5, TimeUnit.SECONDS));
            caller.join(5_000L);
        }
        assertFalse(mutated.get());
    }

    private static boolean isWaitingForTheJob(Thread caller)
    {
        return Arrays.stream(caller.getStackTrace()).anyMatch(
            frame -> BoundedJob.Deadline.class.getName().equals(frame.getClassName()) && "await".equals(frame.getMethodName())); //$NON-NLS-1$
    }
}
