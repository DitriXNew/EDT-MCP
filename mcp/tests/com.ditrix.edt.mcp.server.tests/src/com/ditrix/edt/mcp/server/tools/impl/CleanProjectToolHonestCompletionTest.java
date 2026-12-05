/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IProgressMonitor;
import org.junit.Test;

import com._1c.g5.v8.dt.core.lifecycle.IDtProjectResourceLifecycleBootstrap;
import com._1c.g5.v8.dt.core.platform.IDtProject;
import com._1c.g5.v8.dt.core.platform.IDtProjectManager;
import com._1c.g5.v8.dt.core.platform.IWorkspaceOrchestrator;
import com.ditrix.edt.mcp.server.history.StatsAggregator;
import com.ditrix.edt.mcp.server.history.McpCallHistory;
import com.ditrix.edt.mcp.server.tools.impl.CleanProjectTool.CleanCollection;
import com.ditrix.edt.mcp.server.tools.impl.CleanProjectTool.ProjectCleanInfo;
import com.ditrix.edt.mcp.server.tools.impl.CleanProjectTool.RestartSupport;
import com.ditrix.edt.mcp.server.utils.BuildUtils.DerivedDataState;
import com.ditrix.edt.mcp.server.utils.LifecycleWaiter.ProjectRestartWaiter;
import com.ditrix.edt.mcp.server.utils.RestartJobFailureSignal;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Deterministic #1106 matrix: latch outcomes are evidence, never the final completion verdict. */
public class CleanProjectToolHonestCompletionTest
{
    private static ProjectCleanInfo info(String name)
    {
        IProject resource = mock(IProject.class);
        when(resource.getName()).thenReturn(name);
        when(resource.exists()).thenReturn(true);
        when(resource.isOpen()).thenReturn(true);
        IDtProject dt = mock(IDtProject.class);
        when(dt.getName()).thenReturn(name);
        when(dt.getWorkspaceProject()).thenReturn(resource);
        return new ProjectCleanInfo(resource, dt, name);
    }

    private static class Platform extends RestartSupport
    {
        final ProjectCleanInfo target = info("Target");
        final ProjectCleanInfo sibling = info("Sibling");
        final ProjectRestartWaiter targetWaiter = mock(ProjectRestartWaiter.class);
        final ProjectRestartWaiter siblingWaiter = mock(ProjectRestartWaiter.class);
        final RestartJobFailureSignal failure = mock(RestartJobFailureSignal.class);
        final List<Long> allowances = new ArrayList<>();
        Boolean started = true;
        Boolean siblingStarted = true;
        Boolean queued = false;
        Runnable onWait = () -> {};
        Runnable onDerived = () -> {};
        Runnable onStartedRead = () -> {};
        boolean missingWaiter;
        boolean recovery;
        long now;
        long spendPerWait;
        long spentOnClean;

        Platform()
        {
            super(null, null);
            for (ProjectRestartWaiter waiter : List.of(targetWaiter, siblingWaiter))
            {
                when(waiter.awaitUntil(anyLong(), same(failure), any())).thenAnswer(call -> {
                    onWait.run();
                    now += TimeUnit.MILLISECONDS.toNanos(spendPerWait);
                    return false;
                });
            }
        }
        @Override long nanoTime() { return now; }
        @Override Collection<IDtProject> dependents(IDtProject project) { return List.of(sibling.dtProject); }
        @Override ProjectRestartWaiter prepare(IDtProject project)
        {
            return missingWaiter ? null : project == target.dtProject ? targetWaiter : siblingWaiter;
        }
        @Override RestartJobFailureSignal watchFailures(CleanProjectTool.RestartScope scope) { return failure; }
        @Override Boolean contextStarted(ProjectCleanInfo project)
        {
            onStartedRead.run();
            return project.dtProject == target.dtProject ? started : siblingStarted;
        }
        @Override Boolean restartQueued(ProjectCleanInfo project) { return queued; }
        @Override boolean awaitRestarts(CleanProjectTool.RestartScope scope, long timeoutMs)
        {
            allowances.add(timeoutMs);
            return !Boolean.TRUE.equals(queued) && !scope.failure.hasPendingRestartJobs();
        }
        @Override DerivedDataState awaitDerivedData(IProject project, long timeoutMs)
        {
            allowances.add(timeoutMs);
            onDerived.run();
            now += TimeUnit.MILLISECONDS.toNanos(Math.min(timeoutMs, spendPerWait));
            return timeoutMs > 0 ? DerivedDataState.COMPUTED : DerivedDataState.PENDING;
        }
        @Override Collection<IDtProject> recover(List<ProjectCleanInfo> projects, IProgressMonitor monitor)
        {
            recovery = true;
            return List.of();
        }
        JsonObject run()
        {
            CleanCollection collection = new CleanCollection();
            collection.projectsToClean.add(target);
            collection.projectNamesList.add(target.name);
            JsonObject result = JsonParser.parseString(CleanProjectTool.runCleanLifecycle(collection, 100, 200,
                (project, monitor) -> now += TimeUnit.MILLISECONDS.toNanos(spentOnClean), this)).getAsJsonObject();
            boolean interrupted = Thread.interrupted();
            try
            {
                verify(failure, timeout(1_000)).close();
                if (!missingWaiter)
                {
                    verify(targetWaiter, timeout(1_000)).cleanup();
                    verify(siblingWaiter, timeout(1_000)).cleanup();
                }
            }
            finally
            {
                if (interrupted) { Thread.currentThread().interrupt(); }
            }
            return result;
        }
    }

    private static void incomplete(JsonObject result, String name)
    {
        assertFalse(result.get("success").getAsBoolean());
        assertTrue(result.get("mutationOutcomeUnknown").getAsBoolean());
        assertFalse(result.has("mutationCommitted"));
        assertTrue(result.get("cleanBuildCompleted").getAsBoolean());
        assertEquals("lifecycleRestart", result.get("phase").getAsString());
        assertEquals(name, result.getAsJsonArray("notRestarted").get(0).getAsString());
        assertTrue(result.get("error").getAsString().contains("Do not repeat clean"));
        assertFalse(result.get("error").getAsString().contains("Nothing was changed"));
        assertTrue(StatsAggregator.isErrorResponse(result.toString()));
    }

    @Test public void falseWaitWithoutFailureForStoppedTargetIsAnError()
    {
        Platform platform = new Platform();
        platform.started = false;
        JsonObject result = platform.run();
        incomplete(result, "Target");
        assertFalse(result.getAsJsonObject("lifecycleWaits").get("Target").getAsBoolean());
        assertFalse(platform.recovery);
    }

    @Test public void falseWaitWithoutFailureForStoppedSiblingIsAnError()
    {
        Platform platform = new Platform();
        platform.siblingStarted = false;
        incomplete(platform.run(), "Sibling");
        assertFalse(platform.recovery);
    }

    @Test public void pendingJobAtDeadlineCannotHideBehindOldStartedState()
    {
        Platform platform = new Platform();
        when(platform.failure.hasPendingRestartJobs()).thenReturn(true);
        when(platform.failure.hasFailed()).thenReturn(true);
        JsonObject result = platform.run();
        incomplete(result, "Target");
        assertTrue(result.getAsJsonArray("restartStates").get(0).getAsJsonObject()
            .get("restartPending").getAsBoolean());
        assertFalse(result.get("restartJobsFinished").getAsBoolean());
        assertFalse(platform.recovery);
    }

    @Test public void queuedRestartWithNoJobCannotReportSuccess()
    {
        Platform platform = new Platform();
        platform.queued = true;
        when(platform.failure.hasFailed()).thenReturn(true);
        incomplete(platform.run(), "Target");
        assertFalse(platform.recovery);
        verify(platform.failure, atLeastOnce()).hasPendingRestartJobs();
    }

    @Test public void missedEventWithFreshCompletedSnapshotSucceeds()
    {
        Platform platform = new Platform();
        assertTrue(platform.run().get("success").getAsBoolean());
        assertFalse(platform.recovery);
    }

    @Test public void lateStartedAfterFalseWaitIsObserved()
    {
        Platform platform = new Platform();
        platform.started = false;
        platform.onWait = () -> platform.started = true;
        assertTrue(platform.run().get("success").getAsBoolean());
    }

    @Test public void lateRestartDuringDerivedDataIsCaughtByFinalSnapshot()
    {
        Platform platform = new Platform();
        platform.onDerived = () -> platform.queued = true;
        incomplete(platform.run(), "Target");
        assertFalse(platform.recovery);
    }

    @Test public void aCompletedRestartDuringDerivedDataInvalidatesTheOldGeneration()
    {
        Platform platform = new Platform();
        AtomicLong generation = new AtomicLong();
        when(platform.targetWaiter.lifecycleEvents()).thenAnswer(call -> generation.get());
        platform.onDerived = generation::incrementAndGet;
        JsonObject result = platform.run();
        assertFalse(result.get("success").getAsBoolean());
        assertEquals("derivedData", result.get("phase").getAsString());
        assertEquals("UNOBSERVABLE", result.getAsJsonObject("derivedData").get("Target").getAsString());
    }

    @Test public void aStartedContextWithoutALifecycleListenerIsNeverConfirmed()
    {
        // No listener = no context generation: STARTED + idle + COMPUTED may all belong to the context from
        // before the clean, or straddle a restart nobody saw. That is unknown, not success.
        Platform platform = new Platform();
        platform.missingWaiter = true;
        JsonObject result = platform.run();
        incomplete(result, "Target");
        assertEquals("unknown", result.getAsJsonArray("restartStates").get(0).getAsJsonObject()
            .get("contextStarted").getAsString());
        assertEquals("unavailable", result.getAsJsonObject("lifecycleWaits").get("Target").getAsString());
        assertFalse("derived data is not consulted for an unconfirmed context", result.has("derivedData"));
        assertFalse(platform.recovery);
    }

    @Test public void aStoppedContextWithoutALifecycleListenerIsStillReportedAsStopped()
    {
        Platform platform = new Platform();
        platform.missingWaiter = true;
        platform.started = false;
        JsonObject result = platform.run();
        incomplete(result, "Target");
        assertFalse(result.getAsJsonArray("restartStates").get(0).getAsJsonObject()
            .get("contextStarted").getAsBoolean());
    }

    @Test public void derivedDataCountsOnlyForTheGenerationTheFinalSnapshotConfirmed()
    {
        // The restart completes between the pre-DD snapshot and the DD wait: every later reading is stable and
        // started, yet COMPUTED was read for a generation the pre-DD snapshot did not confirm.
        Platform platform = new Platform();
        AtomicLong generation = new AtomicLong();
        when(platform.siblingWaiter.lifecycleEvents()).thenAnswer(call -> generation.get());
        AtomicLong waits = new AtomicLong();
        platform.onDerived = () -> generation.set(waits.incrementAndGet() == 2 ? 2 : generation.get());
        JsonObject result = platform.run();
        assertFalse(result.get("success").getAsBoolean());
        assertEquals("derivedData", result.get("phase").getAsString());
        assertEquals("UNOBSERVABLE", result.getAsJsonObject("derivedData").get("Sibling").getAsString());
        assertEquals("Sibling (UNOBSERVABLE)",
            result.getAsJsonArray("dependentsStillBuilding").get(0).getAsString());
        assertEquals("[]", result.getAsJsonArray("notRestarted").toString());
        assertTrue(result.get("restartJobsFinished").getAsBoolean());
    }

    @Test public void unavailableStartedServiceIsUnknown()
    {
        Platform platform = new Platform();
        platform.missingWaiter = true;
        platform.started = null;
        JsonObject result = platform.run();
        incomplete(result, "Target");
        assertEquals("unknown", result.getAsJsonArray("restartStates").get(0).getAsJsonObject()
            .get("contextStarted").getAsString());
    }

    @Test public void unavailableQueueIsUnknownAndPreventsRecovery()
    {
        Platform platform = new Platform();
        platform.queued = null;
        when(platform.failure.hasFailed()).thenReturn(true);
        JsonObject result = platform.run();
        incomplete(result, "Target");
        assertEquals("unknown", result.getAsJsonArray("restartStates").get(0).getAsJsonObject()
            .get("restartPending").getAsString());
        assertFalse(platform.recovery);
    }

    @Test public void lifecycleGenerationChangingInsideSnapshotIsUnknown()
    {
        Platform platform = new Platform();
        AtomicLong generation = new AtomicLong();
        when(platform.targetWaiter.lifecycleEvents()).thenAnswer(call -> generation.get());
        platform.onStartedRead = generation::incrementAndGet;
        JsonObject result = platform.run();
        incomplete(result, "Target");
        assertEquals("unknown", result.getAsJsonArray("restartStates").get(0).getAsJsonObject()
            .get("contextStarted").getAsString());
    }

    @Test public void interruptedWaitIsAnErrorAndPreservesInterruption()
    {
        Platform platform = new Platform();
        platform.onWait = () -> Thread.currentThread().interrupt();
        try
        {
            JsonObject result = platform.run();
            assertFalse(result.get("success").getAsBoolean());
            assertTrue(result.get("mutationOutcomeUnknown").getAsBoolean());
            assertTrue(Thread.currentThread().isInterrupted());
            assertFalse(platform.recovery);
        }
        finally
        {
            Thread.interrupted();
        }
    }

    @Test public void anUnexpectedPostCleanExceptionKeepsTheUnknownMarkerAndCleansListeners()
    {
        Platform platform = new Platform();
        platform.onDerived = () -> { throw new IllegalStateException("DD service failed"); };
        JsonObject result = platform.run();
        assertFalse(result.get("success").getAsBoolean());
        assertTrue(result.get("mutationOutcomeUnknown").getAsBoolean());
        assertTrue(result.get("error").getAsString().contains("CLEAN_BUILD completed"));
        assertTrue(result.get("cleanBuildCompleted").getAsBoolean());
        assertEquals(1, result.get("projectsCleaned").getAsInt());
        assertEquals("[\"Target\"]", result.getAsJsonArray("projects").toString());
        assertFalse(platform.recovery);
        // Everything established before the exception is still reported.
        assertTrue(result.get("restartJobsFinished").getAsBoolean());
        assertTrue(result.has("lifecycleWaits"));
        assertEquals("[]", result.getAsJsonArray("notRestarted").toString());
        assertFalse(result.has("phase"));
    }

    @Test public void lifecycleJobsAndDerivedDataShareOneBudget()
    {
        Platform platform = new Platform();
        platform.spendPerWait = 100;
        JsonObject result = platform.run();
        assertFalse(result.get("success").getAsBoolean());
        assertEquals("lifecycleRestart", result.get("phase").getAsString());
        assertTrue(platform.allowances.stream().allMatch(ms -> ms <= 100L));
    }

    @Test public void cleanBuildConsumesTheSamePhaseBudget()
    {
        Platform platform = new Platform();
        platform.spentOnClean = 50;
        platform.spendPerWait = 100;
        assertFalse(platform.run().get("success").getAsBoolean());
        assertTrue(platform.allowances.stream().allMatch(ms -> ms <= 50L));
    }

    @Test public void incompleteRestartIsRecordedAsAnErrorInHistory() throws Exception
    {
        Platform platform = new Platform();
        platform.started = false;
        JsonObject result = platform.run();
        var constructor = McpCallHistory.class.getDeclaredConstructor();
        constructor.setAccessible(true);
        McpCallHistory history = constructor.newInstance();
        history.setRecordingEnabled(true);
        history.record("tools/call", "clean_project", "{}", result.toString(), 1);
        assertEquals(1, history.snapshot().size());
        assertTrue(history.snapshot().get(0).isError());
        assertFalse(history.snapshot().get(0).isInterrupted());
    }

    @Test public void queueToJobHandoverIsReadInTheSafeOrder()
    {
        ProjectCleanInfo project = info("Target");
        IDtProjectManager manager = mock(IDtProjectManager.class);
        IDtProjectResourceLifecycleBootstrap bootstrap = mock(IDtProjectResourceLifecycleBootstrap.class);
        RestartJobFailureSignal signal = mock(RestartJobFailureSignal.class);
        AtomicBoolean jobPending = new AtomicBoolean();
        when(bootstrap.isDtProjectScheduledToRestart(project.dtProject)).thenAnswer(call -> {
            jobPending.set(true); // The watchdog has just transferred the request into its job.
            return false;
        });
        when(signal.hasPendingRestartJobs()).thenAnswer(call -> jobPending.get());
        RestartSupport support = new RestartSupport(manager, null, bootstrap);
        assertEquals(Boolean.TRUE, support.restartPending(project, signal));
        var order = inOrder(bootstrap, signal);
        order.verify(bootstrap).isDtProjectScheduledToRestart(project.dtProject);
        order.verify(signal).hasPendingRestartJobs();
    }

    @Test public void currentIdentityAndWorkspaceHandleAreUsedAfterReregistration()
    {
        ProjectCleanInfo project = info("Target");
        IDtProject current = mock(IDtProject.class);
        IDtProjectManager manager = mock(IDtProjectManager.class);
        IWorkspaceOrchestrator workspace = mock(IWorkspaceOrchestrator.class);
        IDtProjectResourceLifecycleBootstrap bootstrap = mock(IDtProjectResourceLifecycleBootstrap.class);
        when(manager.getDtProject(project.project)).thenReturn(current);
        when(bootstrap.isDtProjectScheduledToRestart(current)).thenReturn(true);
        when(workspace.isStarted(project.project)).thenReturn(true);
        RestartSupport support = new RestartSupport(manager, workspace, bootstrap);
        assertEquals(Boolean.TRUE, support.restartQueued(project));
        assertEquals(Boolean.TRUE, support.contextStarted(project));
        verify(bootstrap).isDtProjectScheduledToRestart(project.dtProject);
        verify(bootstrap).isDtProjectScheduledToRestart(current);
    }

    @Test public void platformProbeExceptionsStayUnknown()
    {
        ProjectCleanInfo project = info("Target");
        IWorkspaceOrchestrator workspace = mock(IWorkspaceOrchestrator.class);
        when(workspace.isStarted(project.project)).thenThrow(new IllegalStateException("unavailable"));
        RestartSupport support = new RestartSupport(null, workspace);
        assertNull(support.contextStarted(project));
        assertNull(support.restartPending(project, mock(RestartJobFailureSignal.class)));
    }

    @Test public void failedRestartBeforeStoppedCannotReuseOldStartedAndComputedState()
    {
        Platform platform = new Platform();
        when(platform.failure.hasFailed()).thenReturn(true);
        when(platform.failure.getFailure()).thenReturn("restart failed before STOPPED");
        JsonObject result = platform.run();
        incomplete(result, "Target");
        assertTrue(result.has("restartFailure"));
        assertFalse(platform.recovery);
    }

    @Test public void failedRestartWithObservedStoppedThenStartedCanSucceed()
    {
        Platform platform = new Platform();
        when(platform.failure.hasFailed()).thenReturn(true);
        when(platform.targetWaiter.restartObserved()).thenReturn(true);
        when(platform.siblingWaiter.restartObserved()).thenReturn(true);
        assertTrue(platform.run().get("success").getAsBoolean());
    }

    @Test public void idleFinalSnapshotCannotReplaceAnUnfinishedQuietWindow()
    {
        Platform platform = new Platform()
        {
            @Override boolean awaitRestarts(CleanProjectTool.RestartScope scope, long timeoutMs)
            {
                return false;
            }
        };
        JsonObject result = platform.run();
        incomplete(result, "Target");
        assertFalse(result.get("restartJobsFinished").getAsBoolean());
    }

    @Test public void namedPlainProjectCleansWithoutEdtLifecycleOrDerivedData()
    {
        CleanCollection collection = new CleanCollection();
        IProject plain = mock(IProject.class);
        CleanProjectTool.collectNamedObservation("Plain", plain, null, true, false,
            project -> { fail("plain projects never settle a DtProject"); return null; }, collection);
        AtomicBoolean edtStateAccessed = new AtomicBoolean();
        RestartSupport support = new RestartSupport(null, null)
        {
            @Override Boolean contextStarted(ProjectCleanInfo project)
            {
                edtStateAccessed.set(true);
                return null;
            }
            @Override Boolean restartQueued(ProjectCleanInfo project)
            {
                edtStateAccessed.set(true);
                return null;
            }
            @Override DerivedDataState awaitDerivedData(IProject project, long timeoutMs)
            {
                edtStateAccessed.set(true);
                return DerivedDataState.UNOBSERVABLE;
            }
        };
        AtomicBoolean cleaned = new AtomicBoolean();
        JsonObject result = JsonParser.parseString(CleanProjectTool.runCleanLifecycle(collection, 100, 200,
            (project, monitor) -> cleaned.set(true), support)).getAsJsonObject();
        assertTrue(result.toString(), result.get("success").getAsBoolean());
        assertTrue(cleaned.get());
        assertEquals("[\"Plain\"]", result.getAsJsonArray("projects").toString());
        assertTrue(result.get("message").getAsString().contains("not applicable"));
        assertFalse("plain projects must not access EDT lifecycle or derived data", edtStateAccessed.get());
    }
}
