/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.eclipse.debug.core.ILaunch;
import org.junit.Test;

import com.ditrix.edt.mcp.server.utils.ServerTiming;

/**
 * terminate_launch all=true: one total bound over every launch instead of the per-launch wait summed. The clock and
 * the per-launch termination are injected: a live launch uses up exactly the wait it is granted, so every order is
 * fixed by the test, not by the scheduler.
 */
public class TerminateLaunchToolTotalBoundTest
{
    /** A fake clock and terminator: a live launch never ends and consumes its whole granted wait. */
    private static final class Fake implements TerminateLaunchTool.Terminator
    {
        private final boolean force;
        long nowMs = 1_000_000L;
        final List<ILaunch> called = new ArrayList<>();
        final List<Long> granted = new ArrayList<>();

        Fake(boolean force)
        {
            this.force = force;
        }

        @Override
        public TerminateLaunchTool.TerminationResult terminate(ILaunch launch, long waitMs)
        {
            called.add(launch);
            TerminateLaunchTool.TerminationResult result = new TerminateLaunchTool.TerminationResult(launch);
            if (launch.isTerminated())
            {
                result.code = "already_terminated"; //$NON-NLS-1$
                return result;
            }
            granted.add(Long.valueOf(waitMs));
            nowMs += waitMs + (force ? TerminateLaunchTool.FORCE_GRACE_MS : 0L);
            result.code = "timeout"; //$NON-NLS-1$
            return result;
        }

        List<TerminateLaunchTool.TerminationResult> run(List<ILaunch> targets, long timeoutMs, long totalBoundMs)
        {
            return TerminateLaunchTool.terminateTargets(targets, timeoutMs, force, totalBoundMs,
                () -> TimeUnit.MILLISECONDS.toNanos(nowMs), this);
        }
    }

    private static ILaunch live()
    {
        return mock(ILaunch.class);
    }

    private static ILaunch ended()
    {
        ILaunch launch = mock(ILaunch.class);
        when(launch.isTerminated()).thenReturn(true);
        return launch;
    }

    private static List<String> codes(List<TerminateLaunchTool.TerminationResult> results)
    {
        return results.stream().map(r -> r.code).toList();
    }

    private static boolean cut(TerminateLaunchTool.TerminationResult result)
    {
        return result.note != null && result.note.contains("cut short by the call's total bound"); //$NON-NLS-1$
    }

    @Test
    public void allLaunchesShareOneTotalBound()
    {
        ILaunch first = live();
        ILaunch second = live();
        ILaunch third = live();
        Fake fake = new Fake(false);
        List<TerminateLaunchTool.TerminationResult> results = fake.run(List.of(first, second, third), 1_000L, 1_500L);

        assertEquals(List.of("timeout", "timeout", "not_reached"), codes(results)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals("the second wait is what the bound left", List.of(1_000L, 500L), fake.granted); //$NON-NLS-1$
        assertEquals("nothing is sent to a launch the bound left", List.of(first, second), fake.called); //$NON-NLS-1$
        assertTrue(results.get(1).note, cut(results.get(1)));
        assertTrue("a full wait is not marked as cut", !cut(results.get(0))); //$NON-NLS-1$
        assertTrue(results.get(2).note, results.get(2).note.startsWith("Still running") //$NON-NLS-1$
            && results.get(2).note.contains("nothing was sent to it")); //$NON-NLS-1$
    }

    @Test
    public void anAlreadyTerminatedLaunchIsStillCleanedAfterTheBound()
    {
        ILaunch done = ended();
        Fake fake = new Fake(false);
        List<TerminateLaunchTool.TerminationResult> results = fake.run(List.of(live(), done), 1_000L, 500L);
        assertEquals(List.of("timeout", "already_terminated"), codes(results)); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(List.of(500L), fake.granted);
        assertTrue("an ended launch is still handed over for its cleanup", fake.called.contains(done)); //$NON-NLS-1$
    }

    @Test
    public void theForceGraceIsReservedInsideTheBound()
    {
        Fake fake = new Fake(true);
        List<TerminateLaunchTool.TerminationResult> results = fake.run(List.of(live(), live()), 10_000L, 3_500L);
        assertEquals(List.of("timeout", "not_reached"), codes(results)); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("the polite wait leaves the force grace inside the bound", List.of(500L), fake.granted); //$NON-NLS-1$
        assertEquals("polite wait plus force grace end exactly at the bound", 1_003_500L, fake.nowMs); //$NON-NLS-1$
    }

    @Test
    public void withoutABoundEveryLaunchGetsItsFullWait()
    {
        Fake fake = new Fake(false);
        List<TerminateLaunchTool.TerminationResult> results = fake.run(List.of(live(), live()), 400L, 0L);
        assertEquals(List.of("timeout", "timeout"), codes(results)); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("single-launch mode is unbounded", List.of(400L, 400L), fake.granted); //$NON-NLS-1$
        assertTrue(!cut(results.get(1)));
    }

    @Test
    public void theAnswerListsTheLaunchesLeftAndSaysARepeatIsSafe()
    {
        List<TerminateLaunchTool.TerminationResult> results = new Fake(false).run(List.of(live(), live()), 300L,
            300L);
        String answer = TerminateLaunchTool.renderResults(results, null, null, null, true, true);
        assertTrue(answer, answer.contains("not_reached: 1")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("## Not Reached (still running)")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("Repeating the same call is safe")); //$NON-NLS-1$
    }

    @Test
    public void theProductionLoopHandsEndedLaunchesToTheRealTermination()
    {
        List<TerminateLaunchTool.TerminationResult> results = TerminateLaunchTool.terminateTargets(null,
            List.of(ended(), ended()), 1_000L, false, 500L);
        assertEquals(List.of("already_terminated", "already_terminated"), codes(results)); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void theTotalBoundIsTheClientAnswerBudgetOrOneLaunchsOwnTime()
    {
        long floor = TerminateLaunchTool.ALL_MIN_TOTAL_BOUND_MS;
        assertTrue("a default call answers within the client budget", //$NON-NLS-1$
            floor > 0L && floor < ServerTiming.CLIENT_ANSWER_BUDGET_MS);
        assertEquals(floor, TerminateLaunchTool.allTotalBoundMs(10_000L, false));
        assertEquals(floor, TerminateLaunchTool.allTotalBoundMs(10_000L, true));
        long longest = TerminateLaunchTool.allTotalBoundMs(120_000L, true);
        assertEquals("never longer than one launch with the same timeout", 123_000L, longest); //$NON-NLS-1$
        assertTrue("within the response deadline", longest < ServerTiming.MAX_TOOL_WAIT_SECONDS * 1000L); //$NON-NLS-1$

        Fake fake = new Fake(true);
        List<TerminateLaunchTool.TerminationResult> results = fake.run(List.of(live(), live()), 120_000L, longest);
        assertEquals("the first launch keeps its full wait", List.of(120_000L), fake.granted); //$NON-NLS-1$
        assertEquals(List.of("timeout", "not_reached"), codes(results)); //$NON-NLS-1$ //$NON-NLS-2$
    }
}
