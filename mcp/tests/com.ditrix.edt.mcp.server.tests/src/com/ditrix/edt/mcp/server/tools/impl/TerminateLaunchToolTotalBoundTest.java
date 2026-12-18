/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;

import org.eclipse.debug.core.DebugException;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.model.IDebugTarget;
import org.eclipse.debug.core.model.IProcess;
import org.junit.Test;

import com.ditrix.edt.mcp.server.utils.ServerTiming;

/** terminate_launch all=true: one total bound over every launch instead of the per-launch wait summed. */
public class TerminateLaunchToolTotalBoundTest
{
    /** A runtime launch with a live client that never confirms termination. */
    private static ILaunch stuckLaunch()
    {
        ILaunch launch = mock(ILaunch.class);
        IProcess process = mock(IProcess.class);
        when(launch.getProcesses()).thenReturn(new IProcess[] {process});
        when(launch.getDebugTargets()).thenReturn(new IDebugTarget[0]);
        return launch;
    }

    private static List<String> codes(List<TerminateLaunchTool.TerminationResult> results)
    {
        return results.stream().map(r -> r.code).toList();
    }

    @Test
    public void allLaunchesShareOneTotalBound() throws DebugException
    {
        ILaunch first = stuckLaunch();
        ILaunch second = stuckLaunch();
        ILaunch third = stuckLaunch();
        long start = System.nanoTime();
        List<TerminateLaunchTool.TerminationResult> results = TerminateLaunchTool.terminateTargets(null,
            List.of(first, second, third), 1_000L, false, 1_500L);
        long elapsedMs = (System.nanoTime() - start) / 1_000_000L;

        assertEquals(List.of("timeout", "timeout", "not_reached"), codes(results)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue("one bound, not 3 x timeout: " + elapsedMs, elapsedMs < 2_500L); //$NON-NLS-1$
        assertTrue(results.get(1).note, results.get(1).note.contains("cut short by the call's total bound")); //$NON-NLS-1$
        assertFalse("a full wait is not marked as cut", results.get(0).note.contains("cut short")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(results.get(2).note, results.get(2).note.startsWith("Still running") //$NON-NLS-1$
            && results.get(2).note.contains("nothing was sent to it")); //$NON-NLS-1$
        verify(first).terminate();
        verify(second).terminate();
        verify(third, never()).terminate();
    }

    @Test
    public void anAlreadyTerminatedLaunchIsStillCleanedAfterTheBound()
    {
        ILaunch stuck = stuckLaunch();
        ILaunch ended = mock(ILaunch.class);
        when(ended.isTerminated()).thenReturn(true);
        List<TerminateLaunchTool.TerminationResult> results = TerminateLaunchTool.terminateTargets(null,
            List.of(stuck, ended), 1_000L, false, 500L);
        assertEquals(List.of("timeout", "already_terminated"), codes(results)); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void theForceGraceIsReservedInsideTheBound() throws DebugException
    {
        ILaunch first = stuckLaunch();
        ILaunch second = stuckLaunch();
        long start = System.nanoTime();
        List<TerminateLaunchTool.TerminationResult> results = TerminateLaunchTool.terminateTargets(null,
            List.of(first, second), 10_000L, true, 3_500L);
        long elapsedMs = (System.nanoTime() - start) / 1_000_000L;
        assertEquals(List.of("timeout", "not_reached"), codes(results)); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("polite wait plus force grace stayed within the bound: " + elapsedMs, elapsedMs < 4_500L); //$NON-NLS-1$
        verify(second, never()).terminate();
    }

    @Test
    public void withoutABoundEveryLaunchGetsItsFullWait()
    {
        long start = System.nanoTime();
        List<TerminateLaunchTool.TerminationResult> results = TerminateLaunchTool.terminateTargets(null,
            List.of(stuckLaunch(), stuckLaunch()), 400L, false, 0L);
        long elapsedMs = (System.nanoTime() - start) / 1_000_000L;
        assertEquals(List.of("timeout", "timeout"), codes(results)); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("single-launch mode is unbounded: " + elapsedMs, elapsedMs >= 800L); //$NON-NLS-1$
        assertFalse(results.get(1).note.contains("cut short")); //$NON-NLS-1$
    }

    @Test
    public void theAnswerListsTheLaunchesLeftAndSaysARepeatIsSafe()
    {
        List<TerminateLaunchTool.TerminationResult> results = TerminateLaunchTool.terminateTargets(null,
            List.of(stuckLaunch(), stuckLaunch()), 300L, false, 300L);
        String answer = TerminateLaunchTool.renderResults(results, null, null, null, true, true);
        assertTrue(answer, answer.contains("not_reached: 1")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("## Not Reached (still running)")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("Repeating the same call is safe")); //$NON-NLS-1$
    }

    @Test
    public void theTotalBoundComesFromTheSharedToolWait()
    {
        assertTrue(TerminateLaunchTool.ALL_TOTAL_BOUND_MS > 0L);
        assertTrue("within the response deadline", //$NON-NLS-1$
            TerminateLaunchTool.ALL_TOTAL_BOUND_MS < ServerTiming.MAX_TOOL_WAIT_SECONDS * 1000L);
    }
}
