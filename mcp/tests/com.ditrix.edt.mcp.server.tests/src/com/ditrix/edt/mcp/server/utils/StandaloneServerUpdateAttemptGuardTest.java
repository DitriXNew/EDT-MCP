/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.core.resources.IProject;
import org.junit.Test;

import com.ditrix.edt.mcp.server.utils.StandaloneServerStateRecovery.AttemptRefusedException;
import com.ditrix.edt.mcp.server.utils.StandaloneServerStateRecovery.Recovery;
import com.e1c.g5.dt.applications.ApplicationUpdateState;
import com.e1c.g5.dt.applications.IApplication;
import com.e1c.g5.dt.applications.IApplicationManager;

/**
 * The pre-attempt guard of {@code StandaloneServerStateRecovery.updateWithRecovery} (#459): it runs
 * before EVERY update attempt, the stale-server retry included, and a refusal is never retried.
 */
public class StandaloneServerUpdateAttemptGuardTest
{
    private static final String STALE =
        "Can only start server that is stopped but current server state is STARTED"; //$NON-NLS-1$

    @Test
    public void testGuardRefusalBeforeTheFirstAttemptRunsNoUpdate()
    {
        AtomicInteger updates = new AtomicInteger();
        try
        {
            StandaloneServerStateRecovery.attemptUpdates(() -> {
                updates.incrementAndGet();
                return ApplicationUpdateState.UPDATED;
            }, () -> "refused", refusal -> Recovery.stopped(), "app"); //$NON-NLS-1$ //$NON-NLS-2$
            fail("a guard refusal must throw"); //$NON-NLS-1$
        }
        catch (AttemptRefusedException e)
        {
            assertEquals("refused", e.getMessage()); //$NON-NLS-1$
        }
        assertEquals(0, updates.get());
    }

    @Test
    public void testGuardRunsAgainBeforeTheRecoveryRetryAndRefusesIt()
    {
        AtomicInteger updates = new AtomicInteger();
        AtomicInteger checks = new AtomicInteger();
        AtomicInteger recoveries = new AtomicInteger();
        try
        {
            StandaloneServerStateRecovery.attemptUpdates(() -> {
                updates.incrementAndGet();
                throw new IllegalStateException(STALE);
            }, () -> checks.incrementAndGet() == 1 ? null : "branch switched", //$NON-NLS-1$
                refusal -> {
                    recoveries.incrementAndGet();
                    return Recovery.stopped();
                }, "app"); //$NON-NLS-1$
            fail("the retry must be refused"); //$NON-NLS-1$
        }
        catch (AttemptRefusedException e)
        {
            assertEquals("branch switched", e.getMessage()); //$NON-NLS-1$
        }
        assertEquals("the guard runs before both attempts", 2, checks.get()); //$NON-NLS-1$
        assertEquals("the refused retry never reaches the update", 1, updates.get()); //$NON-NLS-1$
        assertEquals(1, recoveries.get());
    }

    @Test
    public void testPassingGuardLetsTheRetrySucceed()
    {
        AtomicInteger updates = new AtomicInteger();
        AtomicInteger checks = new AtomicInteger();
        ApplicationUpdateState state = StandaloneServerStateRecovery.attemptUpdates(() -> {
            if (updates.incrementAndGet() == 1)
            {
                throw new IllegalStateException(STALE);
            }
            return ApplicationUpdateState.UPDATED;
        }, () -> {
            checks.incrementAndGet();
            return null;
        }, refusal -> Recovery.stopped(), "app"); //$NON-NLS-1$
        assertSame(ApplicationUpdateState.UPDATED, state);
        assertEquals(2, checks.get());
        assertEquals(2, updates.get());
    }

    @Test
    public void testNullGuardKeepsTheUnguardedBehaviour()
    {
        ApplicationUpdateState state = StandaloneServerStateRecovery.attemptUpdates(
            () -> ApplicationUpdateState.UPDATED, null, refusal -> Recovery.stopped(), "app"); //$NON-NLS-1$
        assertSame(ApplicationUpdateState.UPDATED, state);
    }

    private static final class RecordingGuard implements StandaloneServerStateRecovery.AttemptGuard
    {
        final AtomicInteger entered = new AtomicInteger();
        final java.util.function.IntFunction<String> answer;
        final AtomicInteger checks = new AtomicInteger();

        RecordingGuard(java.util.function.IntFunction<String> answer)
        {
            this.answer = answer;
        }

        @Override
        public String refusalOrNull()
        {
            return answer.apply(checks.incrementAndGet());
        }

        @Override
        public void updateEntered()
        {
            entered.incrementAndGet();
        }
    }

    @Test
    public void testUpdateEnteredIsReportedOnlyForAttemptsThatReachTheUpdate()
    {
        RecordingGuard guard = new RecordingGuard(n -> n == 1 ? null : "branch switched"); //$NON-NLS-1$
        AtomicInteger updates = new AtomicInteger();
        try
        {
            StandaloneServerStateRecovery.attemptUpdates(() -> {
                updates.incrementAndGet();
                throw new IllegalStateException(STALE);
            }, guard, refusal -> Recovery.stopped(), "app"); //$NON-NLS-1$
            fail("the retry must be refused"); //$NON-NLS-1$
        }
        catch (AttemptRefusedException expected)
        {
            // refused before the second attempt
        }
        assertEquals(1, updates.get());
        assertEquals("only the attempt that ran is reported as entered", 1, guard.entered.get()); //$NON-NLS-1$
    }

    @Test
    public void testRefusalBeforeTheFirstAttemptReportsNothingEntered()
    {
        RecordingGuard guard = new RecordingGuard(n -> "refused"); //$NON-NLS-1$
        try
        {
            StandaloneServerStateRecovery.attemptUpdates(() -> ApplicationUpdateState.UPDATED, guard,
                refusal -> Recovery.stopped(), "app"); //$NON-NLS-1$
            fail("must refuse"); //$NON-NLS-1$
        }
        catch (AttemptRefusedException expected)
        {
            // refused
        }
        assertEquals(0, guard.entered.get());
    }

    @Test
    public void testAThrowingGuardOnTheRetryIsARefusalNotAnEscapingFailure()
    {
        RecordingGuard guard = new RecordingGuard(n -> {
            if (n == 2)
            {
                throw new IllegalStateException("store closed"); //$NON-NLS-1$
            }
            return null;
        });
        AtomicInteger updates = new AtomicInteger();
        try
        {
            StandaloneServerStateRecovery.attemptUpdates(() -> {
                updates.incrementAndGet();
                throw new IllegalStateException(STALE);
            }, guard, refusal -> Recovery.stopped(), "app"); //$NON-NLS-1$
            fail("a failing check must refuse"); //$NON-NLS-1$
        }
        catch (AttemptRefusedException e)
        {
            assertTrue(e.getMessage(), e.getMessage().contains("store closed")); //$NON-NLS-1$
            assertTrue(e.getMessage(), e.getMessage().contains("Nothing was updated")); //$NON-NLS-1$
        }
        assertEquals(1, updates.get());
    }

    @Test
    public void testGuardRefusalComesBeforeTheServerPreflight()
    {
        IApplicationManager manager = mock(IApplicationManager.class);
        try
        {
            StandaloneServerStateRecovery.updateWithRecovery(manager, mock(IProject.class),
                mock(IApplication.class), "ServerApplication.S", //$NON-NLS-1$
                new StandaloneServerStateRecovery.UpdateRequest(null, null, null), () -> "refused"); //$NON-NLS-1$
            fail("a guard refusal must throw"); //$NON-NLS-1$
        }
        catch (AttemptRefusedException e)
        {
            assertEquals("refused", e.getMessage()); //$NON-NLS-1$
        }
        // No server state read, stop, restart or update for a refused target.
        assertTrue(mockingDetails(manager).getInvocations().isEmpty());
    }

    /** A guard that records the order of its calls. */
    private static final class OrderedGuard implements StandaloneServerStateRecovery.AttemptGuard
    {
        final List<String> events;
        final String preflightAnswer;

        OrderedGuard(List<String> events, String preflightAnswer)
        {
            this.events = events;
            this.preflightAnswer = preflightAnswer;
        }

        @Override
        public String preflightRefusalOrNull()
        {
            events.add("preflight-check"); //$NON-NLS-1$
            return preflightAnswer;
        }

        @Override
        public String refusalOrNull()
        {
            events.add("check"); //$NON-NLS-1$
            return null;
        }

        @Override
        public void updateEntered()
        {
            events.add("entered"); //$NON-NLS-1$
        }

        @Override
        public void attemptFinished()
        {
            events.add("finished"); //$NON-NLS-1$
        }
    }

    /**
     * #1074: what a guard holds for an attempt is given back when THAT attempt ends - before the recovery
     * stop and the retry check, which wait without being an attempt.
     */
    @Test
    public void testEveryAttemptIsFinishedBeforeTheRecoveryStopAndTheRetryCheck()
    {
        List<String> events = new ArrayList<>();
        AtomicInteger updates = new AtomicInteger();

        ApplicationUpdateState state = StandaloneServerStateRecovery.attemptUpdates(() -> {
            events.add("update"); //$NON-NLS-1$
            if (updates.incrementAndGet() == 1)
            {
                throw new IllegalStateException(STALE);
            }
            return ApplicationUpdateState.UPDATED;
        }, new OrderedGuard(events, null), refusal -> {
            events.add("recovery"); //$NON-NLS-1$
            return Recovery.stopped();
        }, "app"); //$NON-NLS-1$

        assertSame(ApplicationUpdateState.UPDATED, state);
        assertEquals(Arrays.asList("check", "entered", "update", "finished", "recovery", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            "check", "entered", "update", "finished"), events); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    }

    /** #1074: an attempt that fails for good is finished too, before its failure reaches the caller. */
    @Test
    public void testAnAttemptThatFailsForGoodIsFinished()
    {
        List<String> events = new ArrayList<>();
        try
        {
            StandaloneServerStateRecovery.attemptUpdates(() -> {
                events.add("update"); //$NON-NLS-1$
                throw new IllegalStateException("no licence"); //$NON-NLS-1$
            }, new OrderedGuard(events, null), refusal -> Recovery.stopped(), "app"); //$NON-NLS-1$
            fail("the failure must propagate"); //$NON-NLS-1$
        }
        catch (IllegalStateException expected)
        {
            assertEquals("no licence", expected.getMessage()); //$NON-NLS-1$
        }
        assertEquals(Arrays.asList("check", "entered", "update", "finished"), events); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    }

    /** #1074: the pre-flight has a check of its own, so a guard can hold something for attempts only. */
    @Test
    public void testThePreflightRunsItsOwnCheckNotTheAttemptCheck()
    {
        List<String> events = new ArrayList<>();
        IApplicationManager manager = mock(IApplicationManager.class);
        try
        {
            StandaloneServerStateRecovery.updateWithRecovery(manager, mock(IProject.class),
                mock(IApplication.class), "ServerApplication.S", //$NON-NLS-1$
                new StandaloneServerStateRecovery.UpdateRequest(null, null, null),
                new OrderedGuard(events, "refused before the pre-flight")); //$NON-NLS-1$
            fail("a pre-flight refusal must throw"); //$NON-NLS-1$
        }
        catch (AttemptRefusedException e)
        {
            assertEquals("refused before the pre-flight", e.getMessage()); //$NON-NLS-1$
        }
        assertEquals("the attempt check is not what runs before the pre-flight", //$NON-NLS-1$
            Arrays.asList("preflight-check"), events); //$NON-NLS-1$
        assertTrue(mockingDetails(manager).getInvocations().isEmpty());
    }
}
