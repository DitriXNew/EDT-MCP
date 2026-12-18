/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.impl;

import java.util.Collection;
import com.ditrix.edt.mcp.server.utils.CleanRestartTestJob;
import com.ditrix.edt.mcp.server.utils.CleanRestartEpoch;
import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.core.resources.IProject;
import org.junit.Test;

import com._1c.g5.v8.dt.core.lifecycle.IDtProjectResourceLifecycleBootstrap;
import com._1c.g5.v8.dt.core.platform.IDtProject;
import com._1c.g5.v8.dt.core.platform.IDtProjectManager;
import com._1c.g5.v8.dt.core.platform.IWorkspaceOrchestrator;
import com.ditrix.edt.mcp.server.tools.impl.CleanProjectTool.CleanCollection;
import com.ditrix.edt.mcp.server.tools.impl.CleanProjectTool.ProjectCleanInfo;
import com.ditrix.edt.mcp.server.tools.impl.CleanProjectTool.RestartScope;
import com.ditrix.edt.mcp.server.tools.impl.CleanProjectTool.RestartSupport;
import com.ditrix.edt.mcp.server.utils.BuildUtils.DerivedDataState;
import com.ditrix.edt.mcp.server.utils.LifecycleWaiter;
import com.ditrix.edt.mcp.server.utils.LifecycleWaiter.ProjectRestartWaiter;
import com.ditrix.edt.mcp.server.utils.RestartJobFailureSignal;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

public class CleanProjectToolBoundedProbesTest
{
    /** How long a wedged platform call holds when nothing releases it: far past any call budget below. */
    private static final long WEDGE_HOLD_MS = 60_000L;

    /** Call budgets (clean, lifecycle) tried in turn until the call reaches the wedged step. */
    private static final long[][] BUDGETS = { { 200, 500 }, { 400, 1_000 }, { 800, 2_000 }, { 1_600, 4_000 } };

    @Test public void wedgedWorkspaceManagerQueueAndSetupCallsCannotHoldTheCallerOpen() throws Exception
    {
        for (String blocked : List.of("workspace", "manager", "queue", "prepare", "dependents", "parents", "watch",
            "cleanup"))
        {
            // The steps before the wedge share the call's real-time budget; a busy machine can spend it before the
            // wedge is reached. That proves nothing either way, so the call is made again with a larger budget.
            boolean reached = false;
            for (int i = 0; i < BUDGETS.length && !reached; i++)
            {
                reached = wedgeOnce(blocked, BUDGETS[i][0], BUDGETS[i][1]);
            }
            assertTrue(blocked + ": no budget reached the wedged call", reached);
        }
    }

    /**
     * One call with {@code blocked} wedged until released.
     *
     * @return {@code false} when the call's budget ran out before the wedged step was reached
     */
    private static boolean wedgeOnce(String blocked, long cleanMs, long lifecycleMs) throws Exception
    {
        IProject resource = mock(IProject.class);
        IDtProject dt = mock(IDtProject.class);
        IDtProjectManager manager = mock(IDtProjectManager.class);
        IWorkspaceOrchestrator workspace = mock(IWorkspaceOrchestrator.class);
        IDtProjectResourceLifecycleBootstrap bootstrap = mock(IDtProjectResourceLifecycleBootstrap.class);
        RestartJobFailureSignal failure = mock(RestartJobFailureSignal.class);
        ProjectRestartWaiter waiter = mock(ProjectRestartWaiter.class);
        when(resource.getName()).thenReturn("Target");
        when(dt.getName()).thenReturn("Target");
        when(dt.getWorkspaceProject()).thenReturn(resource);
        when(manager.getDtProject(resource)).thenReturn(dt);
        when(workspace.isStarted(resource)).thenReturn(true);
        when(waiter.awaitUntil(anyLong(), any(), any())).thenAnswer(call ->
            ((java.util.function.BooleanSupplier)call.getArgument(2)).getAsBoolean());
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        CountDownLatch cleaned = new CountDownLatch(1);
        AtomicInteger blockedCalls = new AtomicInteger();
        AtomicBoolean wedgeReturned = new AtomicBoolean();
        Runnable wedge = () -> {
            blockedCalls.incrementAndGet();
            entered.countDown();
            try
            {
                release.await(WEDGE_HOLD_MS, TimeUnit.MILLISECONDS); // Ignores caller cancellation as a platform monitor can.
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
            }
            wedgeReturned.set(true);
        };
        if (blocked.equals("workspace"))
        {
            when(workspace.isStarted(resource)).thenAnswer(call -> { wedge.run(); return true; });
        }
        if (blocked.equals("manager"))
        {
            when(manager.getDtProject(resource)).thenAnswer(call -> { wedge.run(); return dt; });
        }
        if (blocked.equals("parents"))
        {
            when(manager.findParentProject(dt)).thenAnswer(call -> { wedge.run(); return null; });
        }
        doAnswer(call -> { cleaned.countDown(); return null; }).when(failure).close();
        var receipt = CleanRestartTestJob.receipt("Target", false, List.of(), List.of());
        RestartSupport support = new RestartSupport(manager, workspace, bootstrap)
        {
            @Override CleanRestartEpoch beginClean(ProjectCleanInfo info,
                RestartJobFailureSignal signal)
            {
                return receipt;
            }
            @Override Collection<String> queuedNames()
            {
                if (blocked.equals("queue")) { wedge.run(); }
                return List.of();
            }
            @Override RestartJobFailureSignal watchFailures(CleanProjectTool.RestartScope scope)
            {
                if (blocked.equals("watch")) { wedge.run(); }
                return failure;
            }
            @Override Collection<IDtProject> dependents(IDtProject project)
            {
                if (blocked.equals("dependents")) { wedge.run(); }
                return List.of();
            }
            @Override ProjectRestartWaiter prepare(IDtProject project)
            {
                if (blocked.equals("prepare")) { wedge.run(); }
                return waiter;
            }
            @Override DerivedDataState awaitDerivedData(IProject project, long timeoutMs)
            {
                return DerivedDataState.COMPUTED;
            }
            @Override long restartQuietMs() { return 1; }
        };
        if (blocked.equals("cleanup"))
        {
            doAnswer(call -> { wedge.run(); return null; }).when(waiter).cleanup();
        }
        CleanCollection collection = new CleanCollection();
        collection.projectsToClean.add(new ProjectCleanInfo(resource, dt, "Target"));
        collection.projectNamesList.add("Target");
        AtomicInteger cleans = new AtomicInteger();
        try
        {
            long start = System.nanoTime();
            JsonObject result = JsonParser.parseString(CleanProjectTool.runCleanLifecycle(collection, cleanMs,
                lifecycleMs, (info, monitor) -> cleans.incrementAndGet(), support)).getAsJsonObject();
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            // The cleanup wedge is entered by the cleanup worker after the call; a read the call started is entered
            // at once, also when its worker started late. Not entered = the budget ran out before the wedged step.
            if (!entered.await(blocked.equals("cleanup") ? 30 : 1, TimeUnit.SECONDS))
            {
                return false;
            }
            // The proof: the call is back while the wedged platform call still holds.
            assertFalse(blocked + ": the caller waited for the wedged call", wedgeReturned.get());
            assertTrue(blocked + ": caller exceeded its allowance, " + elapsedMs + " ms", //$NON-NLS-1$
                elapsedMs < cleanMs + lifecycleMs + 10_000L);
            if (!blocked.equals("cleanup"))
            {
                assertFalse(blocked + result, result.get("success").getAsBoolean());
                if (cleans.get() > 0)
                {
                    assertEquals("lifecycleRestart", result.get("phase").getAsString());
                    assertTrue(result.get("mutationOutcomeUnknown").getAsBoolean());
                }
            }
            verify(workspace, never()).startWorkspaceProjects(anyCollection(), any());
            int before = cleans.get();
            JsonObject repeat = JsonParser.parseString(CleanProjectTool.runCleanLifecycle(collection, 10, 10,
                (info, monitor) -> cleans.incrementAndGet(), support)).getAsJsonObject();
            assertFalse(repeat.get("success").getAsBoolean());
            assertEquals("no second platform worker or clean over the outstanding probe", before, cleans.get());
            assertEquals(1, blockedCalls.get());
            assertFalse(blocked + ": the wedge held through both calls", wedgeReturned.get());
            return true;
        }
        finally
        {
            release.countDown();
            if (entered.getCount() == 0)
            {
                assertTrue("late setup/read must release its listeners", cleaned.await(30, TimeUnit.SECONDS));
                if (!blocked.equals("dependents") && !blocked.equals("watch"))
                {
                    verify(waiter, atLeastOnce()).cleanup(); // cleaned.await above already waited for it
                }
            }
        }
    }

    @Test public void productionQuietIntervalCoversTheVerifiedBootstrapDebounce()
    {
        assertTrue(new RestartSupport(null, null).restartQuietMs() >= 2_000);
    }

    @Test public void interruptionOfTheRealRestartProbeStopsTheQuietWait()
    {
        Thread caller = Thread.currentThread();
        AtomicInteger probes = new AtomicInteger();
        RestartSupport support = new RestartSupport(null, null)
        {
            @Override Boolean scopePending(RestartScope scope)
            {
                probes.incrementAndGet();
                caller.interrupt();
                return false;
            }
            @Override long restartQuietMs() { return 0; }
        };
        RestartScope scope = new RestartScope();
        scope.targets.add(new CleanProjectTool.RestartProject(new ProjectCleanInfo(null, null, "Target"), null));
        try
        {
            assertFalse("interruption cannot count as a quiet restart scope", support.awaitRestarts(scope, 5_000));
            assertTrue(Thread.currentThread().isInterrupted());
            assertEquals(1, probes.get());
        }
        finally
        {
            Thread.interrupted();
        }
    }

    @Test public void successiveRequestWavesResetTheQuietWindow()
    {
        // Time is stepped by the wait's own sleeps: 30 ms quiet window, polled every 10 ms.
        long[] now = { 0L };
        LifecycleWaiter.QuietClock clock = new LifecycleWaiter.QuietClock()
        {
            @Override public long nanoTime() { return now[0]; }
            @Override public void sleep(long ms) { now[0] += TimeUnit.MILLISECONDS.toNanos(ms); }
        };
        AtomicInteger probes = new AtomicInteger();
        RestartSupport support = new RestartSupport(null, null)
        {
            @Override Collection<String> queuedNames()
            {
                return probes.incrementAndGet() == 2 ? List.of("Target") : List.of();
            }
            @Override long restartQuietMs() { return 30; }
            @Override LifecycleWaiter.QuietClock quietClock() { return clock; }
        };
        RestartScope scope = new RestartScope();
        scope.targets.add(new CleanProjectTool.RestartProject(new ProjectCleanInfo(null, null, "Target"), null));
        scope.failure.set(mock(RestartJobFailureSignal.class));
        assertTrue(support.awaitRestarts(scope, 60_000));
        // Quiet at 0 ms, a request at 10 ms, quiet again from 20 ms: done at 50 ms, the sixth probe. Had the
        // request not restarted the window, the fourth probe (30 ms after the first) would have ended it.
        assertEquals("an idle gap before a second request is not completion", 6, probes.get());
        assertEquals(TimeUnit.MILLISECONDS.toNanos(50), now[0]);
        assertFalse("a short budget cannot replace the quiet window",
            support.awaitRestarts(scope, 5));
    }
}
