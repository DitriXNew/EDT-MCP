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
        final List<ProjectCleanInfo> targets = new ArrayList<>(List.of(target));
        Boolean started = true;
        Boolean siblingStarted = true;
        Boolean queued = false;
        /** Whether the queue already answers {@link #queued} before this call's CLEAN_BUILD has run. */
        boolean queuedBeforeClean;
        volatile boolean cleanRan;
        Runnable onWait = () -> {};
        Runnable onDerived = () -> {};
        Runnable onStartedRead = () -> {};
        Runnable onPendingRead = () -> {};
        Runnable onDrain = () -> {};
        int drains;
        int cleans;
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
        @Override Boolean restartQueued(ProjectCleanInfo project)
        {
            return cleanRan || queuedBeforeClean ? queued : Boolean.FALSE;
        }
        @Override Boolean scopePending(CleanProjectTool.RestartScope scope)
        {
            onPendingRead.run();
            return super.scopePending(scope);
        }
        @Override boolean awaitRestarts(CleanProjectTool.RestartScope scope, long timeoutMs)
        {
            drains++;
            onDrain.run();
            if (Thread.currentThread().isInterrupted()) { return false; }
            allowances.add(timeoutMs);
            return !Boolean.TRUE.equals(restartQueued(target)) && !scope.failure.hasPendingRestartJobs();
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
            return run(100, 200);
        }
        JsonObject run(long cleanTimeoutMs, long lifecycleTimeoutMs)
        {
            CleanCollection collection = new CleanCollection();
            collection.projectsToClean.addAll(targets);
            targets.forEach(project -> collection.projectNamesList.add(project.name));
            String response = CleanProjectTool.runCleanLifecycle(collection, cleanTimeoutMs, lifecycleTimeoutMs,
                (project, monitor) -> {
                    cleanRan = true;
                    cleans++;
                    now += TimeUnit.MILLISECONDS.toNanos(spentOnClean);
                }, this);
            // Capture the tool's flag before parsing or Mockito's asynchronous-cleanup verification.
            boolean interrupted = Thread.interrupted();
            try
            {
                verify(failure, timeout(1_000)).close();
                if (!missingWaiter)
                {
                    verify(targetWaiter, timeout(1_000)).cleanup();
                    verify(siblingWaiter, timeout(1_000)).cleanup();
                }
                return JsonParser.parseString(response).getAsJsonObject();
            }
            finally
            {
                if (interrupted) { Thread.currentThread().interrupt(); }
            }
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

    @Test public void aRestartAlreadyPendingThatNeverEndsLeavesTheProjectUncleaned()
    {
        // A restart somebody else asked for is in flight when the call begins: its STOPPED -> STARTED would arrive
        // after the rearm and pass for the restart this clean owes. The clean must not begin over it.
        Platform platform = new Platform();
        platform.queued = true;
        platform.queuedBeforeClean = true;
        JsonObject result = platform.run();
        assertFalse(result.toString(), result.get("success").getAsBoolean());
        assertFalse("no CLEAN_BUILD was issued", platform.cleanRan);
        assertFalse(result.has("mutationOutcomeUnknown"));
        String error = result.get("error").getAsString();
        assertTrue(error, error.startsWith("EDT did not start the clean build: a restart of the project services"));
        assertTrue(error, error.contains(com.ditrix.edt.mcp.server.protocol.McpConstants.NOTHING_RAN_RETRY_IS_SAFE));
        verify(platform.targetWaiter, never()).rearm();
    }

    @Test public void aRestartAlreadyPendingIsWaitedOutBeforeTheCleanBegins()
    {
        Platform platform = new Platform()
        {
            @Override boolean awaitRestarts(CleanProjectTool.RestartScope scope, long timeoutMs)
            {
                if (Boolean.TRUE.equals(queued))
                {
                    assertFalse("the earlier restart is drained before the CLEAN_BUILD", cleanRan);
                    verify(targetWaiter, never()).rearm();
                    queued = false; // The earlier restart ends while the call waits for it.
                }
                return super.awaitRestarts(scope, timeoutMs);
            }
        };
        platform.queued = true;
        platform.queuedBeforeClean = true;
        JsonObject result = platform.run();
        assertTrue(result.toString(), result.get("success").getAsBoolean());
        assertTrue(platform.cleanRan);
    }

    @Test public void anUnreadableQueueBeforeTheFirstCleanDoesNotSpendTheBudgetWaiting()
    {
        // Before the first CLEAN_BUILD nothing of this call is in flight: "unknown" is decided by the verdict after
        // the clean, as before, and is not waited for.
        Platform platform = new Platform();
        platform.queued = null;
        platform.queuedBeforeClean = true;
        JsonObject result = platform.run();
        assertTrue(platform.cleanRan);
        incomplete(result, "Target");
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
        when(platform.failure.hasPendingRestartJobs()).thenAnswer(call -> platform.cleanRan);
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
        when(platform.siblingWaiter.awaitUntil(anyLong(), same(platform.failure), any())).thenAnswer(call -> {
            throw new AssertionError("must stop before waiting for the next project");
        });
        try
        {
            JsonObject result = platform.run(10_000, 20_000);
            assertFalse(result.get("success").getAsBoolean());
            assertTrue(result.get("mutationOutcomeUnknown").getAsBoolean());
            assertTrue(Thread.currentThread().isInterrupted());
            assertTrue(result.get("cleanBuildCompleted").getAsBoolean());
            assertEquals(0, platform.drains);
            assertFalse(platform.recovery);
        }
        finally
        {
            Thread.interrupted();
        }
    }

    @Test public void interruptedInitialQueueReadDoesNotAdmitACleanOrADrain()
    {
        Platform platform = new Platform();
        Thread caller = Thread.currentThread();
        platform.onPendingRead = caller::interrupt;
        assertInterruptedAdmission(platform);
        assertEquals(0, platform.drains);
    }

    @Test public void interruptedDrainBeforeTheFirstCleanLeavesEverythingUnchanged()
    {
        Platform platform = new Platform();
        platform.queued = true;
        platform.queuedBeforeClean = true;
        platform.onDrain = () -> Thread.currentThread().interrupt();
        assertInterruptedAdmission(platform);
        assertEquals(1, platform.drains);
    }

    private static void assertInterruptedAdmission(Platform platform)
    {
        try
        {
            JsonObject result = platform.run(10_000, 20_000);
            assertTrue(result.toString(), Thread.currentThread().isInterrupted());
            assertFalse(result.get("success").getAsBoolean());
            assertFalse(result.has("mutationOutcomeUnknown"));
            assertTrue(result.get("error").getAsString().contains(
                com.ditrix.edt.mcp.server.protocol.McpConstants.NOTHING_RAN_RETRY_IS_SAFE));
            assertEquals(0, platform.cleans);
            assertFalse(platform.recovery);
        }
        finally
        {
            Thread.interrupted();
        }
        verify(platform.targetWaiter, never()).rearm();
        verify(platform.targetWaiter, never()).awaitUntil(anyLong(), any(), any());
        verify(platform.failure, never()).hasFailed();
    }

    @Test public void interruptedDrainBetweenCleansRetainsOnlyTheCompletedClean()
    {
        Platform platform = new Platform();
        platform.targets.add(platform.sibling);
        platform.onDrain = () -> Thread.currentThread().interrupt();
        assertInterruptedDrain(platform, false);
    }

    @Test public void interruptedFinalDrainCannotRecoverOrConfirmSuccess()
    {
        Platform platform = new Platform();
        platform.onDrain = () -> Thread.currentThread().interrupt();
        assertInterruptedDrain(platform, true);
    }

    private static void assertInterruptedDrain(Platform platform, boolean allCleaned)
    {
        try
        {
            JsonObject result = platform.run(10_000, 20_000);
            assertTrue(result.toString(), Thread.currentThread().isInterrupted());
            assertFalse(result.get("success").getAsBoolean());
            assertTrue(result.get("mutationOutcomeUnknown").getAsBoolean());
            assertEquals(allCleaned, result.get("cleanBuildCompleted").getAsBoolean());
            assertEquals("[\"Target\"]", result.getAsJsonArray("projects").toString());
            assertEquals(1, platform.cleans);
            assertEquals(1, platform.drains);
            assertFalse(platform.recovery);
        }
        finally
        {
            Thread.interrupted();
        }
        verify(platform.failure, never()).hasFailed();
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

    private static IDtProject identity(String name)
    {
        IDtProject identity = mock(IDtProject.class);
        when(identity.getName()).thenReturn(name);
        return identity;
    }

    @Test public void everyIdentitySeenDuringTheCallIsAskedForAQueuedRequest()
    {
        // The project is registered again twice during the call. The request was queued while the SECOND
        // instance was the registered one, and is still waiting under it when the third has replaced it.
        ProjectCleanInfo project = info("Target");
        IDtProject second = identity("Target"), third = identity("Target");
        IDtProjectManager manager = mock(IDtProjectManager.class);
        IDtProjectResourceLifecycleBootstrap bootstrap = mock(IDtProjectResourceLifecycleBootstrap.class);
        AtomicBoolean queuedUnderSecond = new AtomicBoolean();
        when(bootstrap.isDtProjectScheduledToRestart(second)).thenAnswer(call -> queuedUnderSecond.get());
        RestartSupport support = new RestartSupport(manager, null, bootstrap)
        {
            @Override Collection<String> queuedNames() { return null; } // No way to read the queue by name.
        };
        when(manager.getDtProject(project.project)).thenReturn(second);
        assertNull("registered again and the queue is unreadable: an instance in between may hold a request",
            support.restartQueued(project));
        when(manager.getDtProject(project.project)).thenReturn(third);
        queuedUnderSecond.set(true);
        assertEquals("neither the first nor the latest identity holds the request", Boolean.TRUE,
            support.restartQueued(project));
        verify(bootstrap, atLeastOnce()).isDtProjectScheduledToRestart(project.dtProject);
        verify(bootstrap, atLeastOnce()).isDtProjectScheduledToRestart(third);
    }

    @Test public void aRequestUnderAnIdentityTheCallNeverSawIsFoundByName()
    {
        ProjectCleanInfo project = info("Target");
        IDtProject latest = identity("Target");
        IDtProjectManager manager = mock(IDtProjectManager.class);
        when(manager.getDtProject(project.project)).thenReturn(latest);
        IDtProjectResourceLifecycleBootstrap bootstrap = mock(IDtProjectResourceLifecycleBootstrap.class);
        List<String> queue = new ArrayList<>();
        RestartSupport support = new RestartSupport(manager, null, bootstrap)
        {
            @Override Collection<String> queuedNames() { return queue; }
        };
        assertEquals("the queue was read whole: nothing waits for the project", Boolean.FALSE,
            support.restartQueued(project));
        queue.add("Target"); // Keyed by an instance registered and replaced between two readings.
        assertEquals(Boolean.TRUE, support.restartQueued(project));
        queue.clear();
        queue.add("Another");
        assertEquals(Boolean.FALSE, support.restartQueued(project));
    }

    @Test public void oneIdentityAndAnUnreadableQueueStillAnswer()
    {
        ProjectCleanInfo project = info("Target");
        IDtProjectManager manager = mock(IDtProjectManager.class);
        IDtProjectResourceLifecycleBootstrap bootstrap = mock(IDtProjectResourceLifecycleBootstrap.class);
        RestartSupport support = new RestartSupport(manager, null, bootstrap);
        when(manager.getDtProject(project.project)).thenReturn(project.dtProject);
        assertEquals(Boolean.FALSE, support.restartQueued(project));
        when(manager.getDtProject(project.project)).thenReturn(null); // Disposed for its restart.
        assertEquals(Boolean.FALSE, support.restartQueued(project));
        when(manager.getDtProject(project.project)).thenReturn(project.dtProject); // EDT reuses the instance.
        assertEquals(Boolean.FALSE, support.restartQueued(project));
    }

    /** The two fields of EDT's bootstrap the queue is read from. */
    private static class QueueShape
    {
        @SuppressWarnings("unused")
        private final java.util.Map<Object, String> projectRestartQueue = new java.util.HashMap<>();
        @SuppressWarnings("unused")
        private final Object projectRestartQueueLock = new Object();
    }

    @Test public void theRestartQueueIsReadByNameFromEdtsOwnFields()
    {
        QueueShape bootstrap = new QueueShape();
        assertEquals(List.of(), RestartSupport.queuedNames(bootstrap));
        bootstrap.projectRestartQueue.put(identity("Target"), "clean");
        assertEquals(List.of("Target"), List.copyOf(RestartSupport.queuedNames(bootstrap)));
        assertEquals("fields of a superclass are found", List.of("Target"),
            List.copyOf(RestartSupport.queuedNames(new QueueShape()
            {
                { ((java.util.Map<Object, String>)fieldMap(this)).put(identity("Target"), "clean"); }
            })));
        bootstrap.projectRestartQueue.put("not a project", "clean");
        assertNull("another shape is unreadable, not empty", RestartSupport.queuedNames(bootstrap));
        assertNull(RestartSupport.queuedNames(mock(IDtProjectResourceLifecycleBootstrap.class)));
        assertNull(RestartSupport.queuedNames(null));
    }

    private static Object fieldMap(QueueShape shape)
    {
        return shape.projectRestartQueue;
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
