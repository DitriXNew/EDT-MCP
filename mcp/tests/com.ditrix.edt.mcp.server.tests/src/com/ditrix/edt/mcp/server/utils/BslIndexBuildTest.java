/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import org.eclipse.core.resources.IResourceChangeEvent;
import org.eclipse.core.resources.IResourceChangeListener;
import org.eclipse.core.resources.IResourceDelta;
import org.eclipse.core.resources.IncrementalProjectBuilder;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.ICoreRunnable;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.core.runtime.Path;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.Job;
import org.junit.Test;

import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.BslIndexBuild.ChangeWatch;
import com.ditrix.edt.mcp.server.utils.BslIndexBuild.FollowUpJob;
import com.ditrix.edt.mcp.server.utils.BuildUtils.BuildWait;

/**
 * Tests for {@link BslIndexBuild}: an empty build queue is not proof that the changed modules are indexed, so a
 * cascade builds them itself, and what EDT's own explicit build made Eclipse skip is built afterwards.
 */
public class BslIndexBuildTest
{
    /** A clock the steps move: what they leave of the budget is exact. */
    private final AtomicLong nanos = new AtomicLong();

    private void spend(long ms)
    {
        nanos.addAndGet(TimeUnit.MILLISECONDS.toNanos(ms));
    }

    private BoundedJob.Deadline deadline(long timeoutMs)
    {
        return new BoundedJob.Deadline(timeoutMs, nanos::get);
    }

    @Test
    public void testThePendingBuildIsDrainedBeforeTheChangesAreBuiltFromTheSameBudget()
    {
        List<String> order = new ArrayList<>();
        BuildWait outcome = BslIndexBuild.bringUpToDate(deadline(10_000), budget -> {
            order.add("drain:" + budget); //$NON-NLS-1$
            spend(300);
            return BuildWait.DRAINED;
        }, budget -> {
            order.add("build:" + budget); //$NON-NLS-1$
            return BuildWait.DRAINED;
        });

        assertEquals(BuildWait.DRAINED, outcome);
        assertEquals(List.of("drain:10000", "build:9700"), order); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testTheSettleGetsExactlyWhatTheUpdateLeftAndNothingOfASpentBudget()
    {
        for (long[] spentAndLeft : new long[][] {{0, 10_000}, {4_000, 6_000}, {10_000, 0}, {12_000, 0}})
        {
            List<String> order = new ArrayList<>();
            assertNull(BslIndexBuild.beforeCascade(10_000, deadline(10_000), budget -> {
                order.add("update:" + budget); //$NON-NLS-1$
                spend(spentAndLeft[0]);
                return BuildWait.DRAINED;
            }, budget -> {
                order.add("settle:" + budget); //$NON-NLS-1$
                return null;
            }, "x", "y")); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals(List.of("update:10000", "settle:" + spentAndLeft[1]), order); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    @Test
    public void testAnUndrainedQueueIsReportedWithoutBuilding()
    {
        for (BuildWait drained : BuildWait.values())
        {
            if (drained != BuildWait.DRAINED)
            {
                assertEquals(drained, BslIndexBuild.bringUpToDate(deadline(1_000), budget -> drained, budget -> {
                    fail("built after " + drained); //$NON-NLS-1$
                    return null;
                }));
            }
        }
    }

    @Test
    public void testAFailedBuildIsTheOutcome()
    {
        assertEquals(BuildWait.FAILED,
            BslIndexBuild.bringUpToDate(deadline(1_000), budget -> BuildWait.DRAINED, budget -> BuildWait.FAILED));
    }

    @Test
    public void testEveryOutcomeOfTheBoundedBuildIsMapped()
    {
        assertEquals(BuildWait.DRAINED, map(BoundedJob.Outcome.COMPLETED, null));
        assertEquals(BuildWait.FAILED, map(BoundedJob.Outcome.COMPLETED, new CoreException(Status.CANCEL_STATUS)));
        assertEquals(BuildWait.FAILED, map(BoundedJob.Outcome.COMPLETED, new OperationCanceledException()));
        assertEquals(BuildWait.TIMED_OUT, map(BoundedJob.Outcome.TIMED_OUT, null));
        assertEquals(BuildWait.TIMED_OUT, map(BoundedJob.Outcome.TIMED_OUT_BEFORE_START, null));
        assertEquals(BuildWait.INTERRUPTED, map(BoundedJob.Outcome.INTERRUPTED, null));
        assertEquals(BuildWait.SUSPENDED, map(BoundedJob.Outcome.NOT_RUN, null));
    }

    private static BuildWait map(BoundedJob.Outcome outcome, Throwable failure)
    {
        return BslIndexBuild.outcomeOf(new BoundedJob.Result(outcome, 1, failure));
    }

    @Test
    public void testProductionRunsAnIncrementalBuildEvenWhenNoBuildIsPending()
    {
        AtomicBoolean built = new AtomicBoolean();
        IResourceChangeListener listener = event -> built.compareAndSet(false,
            event.getBuildKind() == IncrementalProjectBuilder.INCREMENTAL_BUILD);
        ResourcesPlugin.getWorkspace().addResourceChangeListener(listener, IResourceChangeEvent.PRE_BUILD);
        try
        {
            assertEquals(BuildWait.DRAINED, BslIndexBuild.bringUpToDate(30_000));
        }
        finally
        {
            ResourcesPlugin.getWorkspace().removeResourceChangeListener(listener);
        }
        assertTrue("the changes no build job is scheduled for were not built", built.get()); //$NON-NLS-1$
    }

    /** Files changed outside EDT reach the build only through the refresh; its own failure is not a stale index. */
    @Test
    public void testAPendingRefreshIsWaitedForAndItsFailureIsNotABuildFailure()
    {
        Job refresh = new Job("test #1617 refresh stand-in") //$NON-NLS-1$
        {
            @Override
            protected IStatus run(IProgressMonitor monitor)
            {
                return new Status(IStatus.ERROR, "test", "folder gone"); //$NON-NLS-1$ //$NON-NLS-2$
            }

            @Override
            public boolean belongsTo(Object family)
            {
                return family == ResourcesPlugin.FAMILY_AUTO_REFRESH;
            }
        };
        refresh.setSystem(true);
        refresh.schedule(60_000);
        try
        {
            assertEquals(BuildWait.TIMED_OUT, BslIndexBuild.awaitPending(100));
            refresh.wakeUp();
            assertEquals(BuildWait.DRAINED, BslIndexBuild.awaitPending(30_000));
            assertTrue("the refresh had not run", refresh.getResult() != null); //$NON-NLS-1$
        }
        finally
        {
            refresh.cancel();
        }
    }

    @Test
    public void testACascadeIsRefusedInItsOwnWordsAndNeverSettled()
    {
        String refusal = BslIndexBuild.beforeCascade(60_000, budget -> BuildWait.TIMED_OUT, budget -> {
            fail("settled on a stale index"); //$NON-NLS-1$
            return null;
        }, "the check for BSL callers", "Nothing was deleted."); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals("Project is building: the workspace build that indexes the BSL modules did not finish within " //$NON-NLS-1$
            + "60s, so references written since the last build (for example by write_module_source) would be missed " //$NON-NLS-1$
            + "by the check for BSL callers. Nothing was deleted. Please wait and retry.", refusal); //$NON-NLS-1$
    }

    @Test
    public void testASettledCascadeMayStartAndASettleRefusalIsPassedThrough()
    {
        assertNull(BslIndexBuild.beforeCascade(1_000, budget -> BuildWait.DRAINED, budget -> null, "x", "y")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("busy", BslIndexBuild.beforeCascade(1_000, budget -> BuildWait.DRAINED, budget -> "busy", //$NON-NLS-1$ //$NON-NLS-2$
            "x", "y")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** The caller's exit schedules the follow-up; an explicit build after it would be followed by nothing. */
    @Test
    public void testAPreflightNobodyWaitsForAnyMoreDoesNotBuild() throws Exception
    {
        BoundedJob.Deadline phase = deadline(10_000);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch abandoned = new CountDownLatch(1);
        CountDownLatch ended = new CountDownLatch(1);
        AtomicBoolean drained = new AtomicBoolean();
        AtomicBoolean built = new AtomicBoolean();
        CompletableFuture<String> caller = CompletableFuture.supplyAsync(
            () -> ToolWaitBudget.call("test #1617 preflight", 10_000, () -> { //$NON-NLS-1$
                BslIndexBuild.bringUpToDate(new BoundedJob.Deadline(60_000, () -> 0L), budget -> {
                    entered.countDown();
                    drained.set(reached(abandoned));
                    return BuildWait.DRAINED;
                }, budget -> {
                    built.set(true);
                    return BuildWait.DRAINED;
                });
                return null;
            }, false, phase, ended::countDown));
        try
        {
            assertTrue("the pre-flight never ran", reached(entered)); //$NON-NLS-1$
            spend(10_000);
            assertEquals("observing the expiry wakes the caller", 0L, phase.remainingMs()); //$NON-NLS-1$
            String answer = caller.get(30, TimeUnit.SECONDS);
            assertTrue(answer, ToolResult.isErrorPayload(answer));
            assertEquals("the abandoned pre-flight still runs", 1L, ended.getCount()); //$NON-NLS-1$
        }
        finally
        {
            abandoned.countDown();
        }
        assertTrue(reached(ended));
        assertTrue("the pre-flight did not get as far as its build", drained.get()); //$NON-NLS-1$
        assertFalse("an abandoned pre-flight built after its caller had left", built.get()); //$NON-NLS-1$
    }

    /** The bound only ends a broken run; no result depends on it. */
    private static boolean reached(CountDownLatch latch)
    {
        try
        {
            return latch.await(30, TimeUnit.SECONDS);
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    // ==================== the follow-up build ====================

    private static final class Changes implements ChangeWatch
    {
        boolean changed;
        boolean closed;

        @Override
        public boolean changed()
        {
            return changed;
        }

        @Override
        public void close()
        {
            closed = true;
        }
    }

    private static IStatus run(boolean autoBuilding, Changes changes, ICoreRunnable build, Runnable await)
    {
        return new FollowUpJob(() -> autoBuilding, () -> changes, build, await).run(new NullProgressMonitor());
    }

    @Test
    public void testTheFollowUpBuildsAtOnceAndOnlyOnceWhenNoModuleChangesMeanwhile()
    {
        List<String> order = new ArrayList<>();
        Changes changes = new Changes();
        assertTrue(run(true, changes, monitor -> order.add("build"), () -> order.add("await")).isOK()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(List.of("build", "await"), order); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(changes.closed);
    }

    /** The window the job exists for: a module written before the automatic build Eclipse skips. */
    @Test
    public void testAModuleWrittenBeforeTheSkippedAutomaticBuildIsBuiltToo()
    {
        List<String> order = new ArrayList<>();
        Changes changes = new Changes();
        run(true, changes, monitor -> order.add("build"), () -> { //$NON-NLS-1$
            order.add("await"); //$NON-NLS-1$
            changes.changed = true;
        });
        assertEquals(List.of("build", "await", "build"), order); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    public void testNothingIsBuiltForAUserWhoBuildsByHand()
    {
        assertTrue(run(false, new Changes(), monitor -> fail("built"), () -> fail("waited")).isOK()); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testAFailedOrCanceledFollowUpIsVisibleToWhoeverWaitsForIt()
    {
        IStatus broken = new Status(IStatus.ERROR, "test", "broken"); //$NON-NLS-1$ //$NON-NLS-2$
        Changes changes = new Changes();
        assertSame(broken, run(true, changes, monitor -> {
            throw new CoreException(broken);
        }, () -> fail("waited"))); //$NON-NLS-1$
        assertTrue(changes.closed);
        assertEquals(IStatus.CANCEL, run(true, new Changes(), monitor -> {
            throw new OperationCanceledException();
        }, () -> fail("waited")).getSeverity()); //$NON-NLS-1$
    }

    /** {@link BuildUtils#awaitWorkspaceBuild} joins the manual family, so no reader overtakes the follow-up. */
    @Test
    public void testTheFollowUpIsCoveredByEveryWaitForTheWorkspaceBuild()
    {
        FollowUpJob job = new FollowUpJob(() -> true, Changes::new, monitor -> { }, () -> { });
        assertTrue(job.belongsTo(ResourcesPlugin.FAMILY_MANUAL_BUILD));
        assertFalse("it waits for the automatic family itself", job.belongsTo(ResourcesPlugin.FAMILY_AUTO_BUILD)); //$NON-NLS-1$
        assertTrue(BuildUtils.WORKSPACE_BUILD_FAMILIES.stream().anyMatch(job::belongsTo));
    }

    // ==================== what counts as a module change ====================

    private static IResourceDelta delta(String path, int kind, int flags, IResourceDelta... children)
    {
        IResourceDelta delta = mock(IResourceDelta.class);
        when(delta.getFullPath()).thenReturn(new Path(path));
        when(delta.getKind()).thenReturn(kind);
        when(delta.getFlags()).thenReturn(flags);
        when(delta.getAffectedChildren()).thenReturn(children);
        return delta;
    }

    private static boolean changesModule(IResourceDelta file)
    {
        return BslIndexBuild.changesModule(delta("/P", IResourceDelta.CHANGED, 0, //$NON-NLS-1$
            delta("/P/src", IResourceDelta.CHANGED, 0, file))); //$NON-NLS-1$
    }

    @Test
    public void testOnlyAWrittenAddedOrRemovedModuleIsAModuleChange()
    {
        String module = "/P/src/CommonModules/\u0426\u0435\u043d\u044b/Module.bsl"; //$NON-NLS-1$
        assertTrue(changesModule(delta(module, IResourceDelta.CHANGED, IResourceDelta.CONTENT)));
        assertTrue(changesModule(delta(module, IResourceDelta.ADDED, 0)));
        assertTrue(changesModule(delta("/P/src/A/Module.BSL", IResourceDelta.REMOVED, 0))); //$NON-NLS-1$
        assertFalse(changesModule(delta(module, IResourceDelta.CHANGED, IResourceDelta.MARKERS)));
        assertFalse(changesModule(delta("/P/src/A/A.mdo", IResourceDelta.CHANGED, IResourceDelta.CONTENT))); //$NON-NLS-1$
        assertFalse(changesModule(delta("/P/src/bsl", IResourceDelta.ADDED, 0))); //$NON-NLS-1$
        assertFalse(BslIndexBuild.changesModule(null));
    }
}
