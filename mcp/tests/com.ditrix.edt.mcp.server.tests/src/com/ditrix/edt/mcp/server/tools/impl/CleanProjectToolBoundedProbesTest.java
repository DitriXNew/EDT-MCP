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
import com.ditrix.edt.mcp.server.utils.LifecycleWaiter.ProjectRestartWaiter;
import com.ditrix.edt.mcp.server.utils.RestartJobFailureSignal;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

public class CleanProjectToolBoundedProbesTest
{
    private static void await(CountDownLatch latch)
    {
        try { assertTrue(latch.await(5, TimeUnit.SECONDS)); }
        catch (InterruptedException e) { throw new AssertionError(e); }
    }

    @Test public void wedgedWorkspaceManagerQueueAndSetupCallsCannotHoldTheCallerOpen() throws Exception
    {
        for (String blocked : List.of("workspace", "manager", "queue", "prepare", "dependents", "parents", "watch",
            "cleanup"))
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
            Runnable wedge = () -> {
                blockedCalls.incrementAndGet();
                entered.countDown();
                await(release); // Ignores caller cancellation as a platform monitor can.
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
                JsonObject result = JsonParser.parseString(CleanProjectTool.runCleanLifecycle(collection, 200, 500,
                    (info, monitor) -> cleans.incrementAndGet(), support)).getAsJsonObject();
                assertTrue(blocked + result, entered.await(1, TimeUnit.SECONDS));
                assertTrue(blocked + ": caller exceeded its allowance",
                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < 1_500);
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
            }
            finally
            {
                release.countDown();
                assertTrue("late setup/read must release its listeners", cleaned.await(2, TimeUnit.SECONDS));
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
        AtomicInteger probes = new AtomicInteger();
        RestartSupport support = new RestartSupport(null, null)
        {
            @Override Collection<String> queuedNames()
            {
                return probes.incrementAndGet() == 2 ? List.of("Target") : List.of();
            }
            @Override long restartQuietMs() { return 30; }
        };
        RestartScope scope = new RestartScope();
        scope.targets.add(new CleanProjectTool.RestartProject(new ProjectCleanInfo(null, null, "Target"), null));
        scope.failure.set(mock(RestartJobFailureSignal.class));
        assertTrue(support.awaitRestarts(scope, 500));
        assertTrue("an idle gap before a second request is not completion", probes.get() >= 5);
        assertFalse("a short budget cannot replace the quiet window",
            support.awaitRestarts(scope, 5));
    }
}
