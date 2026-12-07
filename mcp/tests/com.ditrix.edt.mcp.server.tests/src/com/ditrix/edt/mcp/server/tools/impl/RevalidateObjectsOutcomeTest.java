// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import org.junit.runners.Parameterized.Parameters;

import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.ProgressReporter;
import com.ditrix.edt.mcp.server.utils.BoundedJob;
import com.ditrix.edt.mcp.server.utils.BuildUtils;

/** Ratchet: exit reason never replaces observed entry/settlement as the retry-policy authority. */
@RunWith(Parameterized.class)
public class RevalidateObjectsOutcomeTest
{
    private record Exit(String point, BoundedJob.Outcome outcome, int observed) { }

    @Parameters(name = "{index}: {0}, targeted={1}") //$NON-NLS-1$
    public static List<Object[]> exits()
    {
        List<Exit> exits = new ArrayList<>();
        for (String point : List.of("resolution", "commit-declined", "deadline-after-commit", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "scheduler-exception", "deadline-at-entry", "cancel-at-entry", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            // Opening the watch only observes: a failure or deadline before refresh is still a no-run.
            "watch-open", "deadline-before-refresh", "cancel-before-refresh")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            exits.add(new Exit(point, BoundedJob.Outcome.COMPLETED, 0));
        }
        for (BoundedJob.Outcome outcome : BoundedJob.Outcome.values())
        {
            exits.add(new Exit("no-entry", outcome, 0)); //$NON-NLS-1$
        }
        for (String point : List.of("join", "snapshot", "probe", "queue", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "interrupt", "deadline", "cancel")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            exits.add(new Exit(point, BoundedJob.Outcome.COMPLETED, 1));
        }
        for (BoundedJob.Outcome outcome : List.of(BoundedJob.Outcome.COMPLETED,
            BoundedJob.Outcome.TIMED_OUT, BoundedJob.Outcome.INTERRUPTED))
        {
            exits.add(new Exit("unsettled", outcome, 1)); //$NON-NLS-1$
            exits.add(new Exit("settled", outcome, 2)); //$NON-NLS-1$
            exits.add(new Exit("settled-refusal", outcome, 2)); //$NON-NLS-1$
            exits.add(new Exit("settled-build-failure", outcome, 2)); //$NON-NLS-1$
        }
        for (String point : List.of("close-exception", "close-deadline", "close-interrupt", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "post-settlement-exception", "refresh-failure")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            exits.add(new Exit(point, BoundedJob.Outcome.COMPLETED, 2));
        }
        for (int observed = 0; observed <= 2; observed++)
        {
            exits.add(new Exit("bounded-failure", BoundedJob.Outcome.COMPLETED, observed)); //$NON-NLS-1$
        }
        List<Object[]> cases = new ArrayList<>();
        for (Exit exit : exits)
        {
            cases.add(new Object[] {exit, false});
            cases.add(new Object[] {exit, true});
        }
        return cases;
    }

    private final Exit exit;
    private final boolean targeted;

    public RevalidateObjectsOutcomeTest(Exit exit, boolean targeted)
    {
        this.exit = exit;
        this.targeted = targeted;
    }

    @Test
    public void outcomeFollowsObservedPlatformFactsAtEveryExit() throws Exception
    {
        AtomicLong budget = new AtomicLong(1000L);
        try (ScriptedSupport f = new ScriptedSupport(budget))
        {
            String result = RevalidateObjectsJobTest.run(f,
                targeted ? List.of("Catalog.Products") : List.of(), new ProgressReporter() //$NON-NLS-1$
                {
                    @Override public void add(String message) { }
                    @Override public boolean tryCommit()
                    {
                        if (exit.point().equals("deadline-after-commit")) { budget.set(0); } //$NON-NLS-1$
                        return !exit.point().equals("commit-declined"); //$NON-NLS-1$
                    }
                    @Override public boolean isCancellationRequested() { return false; }
                    @Override public long remainingMillis() { return budget.get(); }
                });
            if (exit.observed() == 0)
            {
                assertTrue(result, result.contains(McpConstants.NOTHING_RAN_RETRY_IS_SAFE));
                var error = com.google.gson.JsonParser.parseString(result).getAsJsonObject();
                for (String key : List.of("mutationOutcomeUnknown", "mutationCommitted", "buildWait", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    "validation", "projectBuildFailed", "operationError")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                {
                    assertFalse(result, error.has(key));
                }
                int observedOnly = exit.point().endsWith("-before-refresh") //$NON-NLS-1$
                    || exit.point().equals("watch-open") ? 1 : 0; //$NON-NLS-1$
                assertEquals(observedOnly, f.opened);
                // Exercise the retained job AFTER the caller classified and revoked its entry.
                if (f.retained != null) { f.retained.run(null); }
                assertEquals(observedOnly, f.opened);
                verify(f.project, never()).refreshLocal(anyInt(), any());
                verify(f.project, never()).build(anyInt(), any());
                verify(f.scheduler, never()).scheduleValidation(any(), any(), any(), any());
            }
            else if (exit.observed() == 1)
            {
                assertTrue(result, result.contains("\"mutationOutcomeUnknown\":true")); //$NON-NLS-1$
                assertFalse(result, result.contains(McpConstants.NOTHING_RAN_RETRY_IS_SAFE));
                assertEquals(1, f.opened);
            }
            else
            {
                assertEquals(1, f.opened);
                assertFalse(result, result.contains("mutationOutcomeUnknown")); //$NON-NLS-1$
                assertFalse(result, result.contains(McpConstants.NOTHING_RAN_RETRY_IS_SAFE));
                if (exit.point().equals("settled-build-failure")) //$NON-NLS-1$
                {
                    var error = com.google.gson.JsonParser.parseString(result).getAsJsonObject();
                    assertTrue(result, error.get("projectBuildFailed").getAsBoolean()); //$NON-NLS-1$
                    assertEquals("VALIDATED", error.get("validation").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
                }
                else if (targeted && exit.point().equals("settled-refusal")) //$NON-NLS-1$
                {
                    assertEquals(f.serviceError, result);
                }
                else if (exit.point().equals("refresh-failure")) //$NON-NLS-1$
                {
                    // Entered and settled: the operation error is a refusal, never an unknown outcome.
                    assertTrue(result, result.contains("could not be confirmed: refresh failed")); //$NON-NLS-1$
                    verify(f.project, never()).build(anyInt(), any());
                    verify(f.scheduler, never()).scheduleValidation(any(), any(), any(), any());
                }
                else
                {
                    assertTrue(result, result.contains("status: success")); //$NON-NLS-1$
                }
            }
            if (exit.point().equals("interrupt") || exit.point().equals("close-interrupt") //$NON-NLS-1$ //$NON-NLS-2$
                || exit.outcome() == BoundedJob.Outcome.INTERRUPTED)
            {
                assertTrue(Thread.currentThread().isInterrupted());
            }
        }
        finally
        {
            Thread.interrupted();
        }
    }

    private final class ScriptedSupport extends RevalidateObjectsJobTest.Fixture
    {
        private final AtomicLong budget;
        private BoundedJob.IBoundedWork retained;
        private Runnable cancelEntry;
        private int opened;

        ScriptedSupport(AtomicLong budget) throws Exception
        {
            this.budget = budget;
            if (exit.point().equals("resolution")) { refusal = "Project missing. Use list_projects."; } //$NON-NLS-1$ //$NON-NLS-2$
            if (exit.point().equals("join") || exit.point().equals("unsettled") //$NON-NLS-1$ //$NON-NLS-2$
                || (exit.point().equals("bounded-failure") && exit.observed() == 1)) //$NON-NLS-1$
            {
                buildFailure = new IllegalStateException("join failed"); //$NON-NLS-1$
            }
            if (exit.point().equals("settled-build-failure")) { builds.add(BuildUtils.BuildWait.FAILED); } //$NON-NLS-1$
            if (exit.point().equals("snapshot")) { failSnapshot = 1; } //$NON-NLS-1$
            if (exit.point().equals("probe")) //$NON-NLS-1$
            {
                onProbe = () -> { throw new IllegalStateException("probe failed"); }; //$NON-NLS-1$
            }
            if (exit.point().equals("queue")) //$NON-NLS-1$
            {
                onQueueProbe = () -> { throw new IllegalStateException("queue failed"); }; //$NON-NLS-1$
            }
            if (exit.point().equals("interrupt")) //$NON-NLS-1$
            {
                repeatedBuild = BuildUtils.BuildWait.INTERRUPTED;
            }
            if (exit.point().equals("deadline")) { onProbe = () -> budget.set(0); } //$NON-NLS-1$
            if (exit.point().equals("refresh-failure")) //$NON-NLS-1$
            {
                doThrow(new IllegalStateException("refresh failed")).when(project).refreshLocal(anyInt(), any()); //$NON-NLS-1$
            }
            if (exit.point().equals("settled-refusal")) //$NON-NLS-1$
            {
                serviceError = "{\"success\":false,\"error\":\"Missing scheduler\"}"; //$NON-NLS-1$
            }
        }

        @Override
        BoundedJob.Result runBounded(String name, long timeoutMs, BoundedJob.IBoundedWork work,
            Runnable beforeCancellation, Runnable completion)
        {
            retained = work;
            cancelEntry = beforeCancellation;
            if (exit.point().equals("scheduler-exception")) //$NON-NLS-1$
            {
                throw new IllegalStateException("schedule failed"); //$NON-NLS-1$
            }
            if (exit.point().equals("deadline-at-entry")) { budget.set(0); } //$NON-NLS-1$
            if (exit.point().equals("cancel-at-entry")) { beforeCancellation.run(); } //$NON-NLS-1$
            Throwable failure = null;
            try
            {
                if (!exit.point().equals("no-entry") //$NON-NLS-1$
                    && !(exit.point().equals("bounded-failure") && exit.observed() == 0)) //$NON-NLS-1$
                {
                    work.run(null);
                }
            }
            catch (Exception e)
            {
                failure = e;
            }
            if (exit.point().equals("bounded-failure")) //$NON-NLS-1$
            {
                failure = new IllegalStateException("bounded work failed"); //$NON-NLS-1$
            }
            if (exit.point().equals("post-settlement-exception")) //$NON-NLS-1$
            {
                throw new IllegalStateException("bounded wait failed after work"); //$NON-NLS-1$
            }
            if (exit.outcome() != BoundedJob.Outcome.COMPLETED) { beforeCancellation.run(); }
            if (exit.outcome() == BoundedJob.Outcome.INTERRUPTED) { Thread.currentThread().interrupt(); }
            try
            {
                var constructor = BoundedJob.Result.class.getDeclaredConstructor(
                    BoundedJob.Outcome.class, long.class, Throwable.class);
                constructor.setAccessible(true);
                return constructor.newInstance(exit.outcome(), 0L, failure);
            }
            catch (ReflectiveOperationException e)
            {
                throw new AssertionError(e);
            }
        }

        @Override
        BuildUtils.BuildWatch watchBuild(IProject project)
        {
            opened++;
            if (exit.point().equals("watch-open")) { throw new IllegalStateException("watch failed"); } //$NON-NLS-1$ //$NON-NLS-2$
            BuildUtils.BuildWatch watch = super.watchBuild(project);
            if (exit.point().equals("deadline-before-refresh")) { budget.set(0); } //$NON-NLS-1$
            if (exit.point().equals("cancel-before-refresh")) { cancelEntry.run(); } //$NON-NLS-1$
            return new BuildUtils.BuildWatch()
            {
                @Override public Snapshot snapshot()
                {
                    if (exit.point().equals("cancel")) { throw new OperationCanceledException(); } //$NON-NLS-1$
                    return watch.snapshot();
                }
                @Override public void close()
                {
                    watch.close();
                    if (exit.point().equals("close-exception")) //$NON-NLS-1$
                    {
                        throw new IllegalStateException("watch close failed"); //$NON-NLS-1$
                    }
                    if (exit.point().equals("close-deadline")) { budget.set(0); } //$NON-NLS-1$
                    if (exit.point().equals("close-interrupt")) { Thread.currentThread().interrupt(); } //$NON-NLS-1$
                }
            };
        }
    }
}
