/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.impl;

import java.util.concurrent.atomic.AtomicReference;
import com._1c.g5.v8.dt.lifecycle.ServiceState;
import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IProgressMonitor;
import org.junit.Test;

import com._1c.g5.v8.dt.core.lifecycle.ProjectContext;
import com._1c.g5.v8.dt.core.lifecycle.WorkspaceProjectStartRequest;
import com._1c.g5.v8.dt.core.platform.IDtProject;
import com._1c.g5.v8.dt.core.platform.IDtProjectManager;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.tools.impl.CleanProjectTool.CleanCollection;
import com.ditrix.edt.mcp.server.tools.impl.CleanProjectTool.ProjectCleanInfo;
import com.ditrix.edt.mcp.server.tools.impl.CleanProjectTool.RestartScope;
import com.ditrix.edt.mcp.server.tools.impl.CleanProjectTool.RestartSupport;
import com.ditrix.edt.mcp.server.utils.BuildUtils.DerivedDataState;
import com.ditrix.edt.mcp.server.utils.LifecycleWaiter.ProjectRestartWaiter;
import com.ditrix.edt.mcp.server.utils.CleanRestartEpoch;
import com.ditrix.edt.mcp.server.utils.CleanRestartTestJob;
import com.ditrix.edt.mcp.server.utils.RestartJobFailureSignal;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Evidence and project sets must not be older than the decision they serve (#1106): a restart seen before a
 * project's own CLEAN_BUILD, and a set of projects captured before a dependent joined it.
 */
public class CleanProjectToolStaleEvidenceTest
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

    /** Delivers lifecycle and done events from a distinct job for each clean. */
    private static class Platform extends RestartSupport
    {
        final Map<String, ProjectCleanInfo> projects = new LinkedHashMap<>();
        final Map<String, ProjectRestartWaiter> waiters = new HashMap<>();
        CleanRestartTestJob active;
        void finishPrevious()
        {
            if (active != null)
            {
                active.finish(failure.hasFailed());
                active = null;
            }
        }
        final Map<String, List<String>> registeredDependents = new HashMap<>();
        final Map<String, Boolean> started = new HashMap<>();
        final Map<String, DerivedDataState> derived = new HashMap<>();
        final List<String> derivedAsked = new ArrayList<>();
        final List<String> withoutListener = new ArrayList<>();
        final List<String> targets = new ArrayList<>();
        /** The dependents the targets have once the clean has run. */
        final List<String> dependentsNow = new ArrayList<>();
        final RestartJobFailureSignal failure = mock(RestartJobFailureSignal.class);
        Map<String, Runnable> onClean = new HashMap<>();
        boolean cleaned;
        boolean recovery;
        boolean watchFails;
        final boolean readCurrentGraph;

        Platform(String... names)
        {
            this(null, names);
        }

        Platform(IDtProjectManager manager, String... names)
        {
            super(manager, null);
            readCurrentGraph = manager != null;
            for (String name : names)
            {
                ProjectCleanInfo info = info(name);
                projects.put(name, info);
                ProjectRestartWaiter waiter = mock(ProjectRestartWaiter.class);
                waiters.put(name, waiter);
            }
        }

        /** The fixture has no workspace project outside the graph it describes. */
        @Override org.eclipse.core.resources.IProject[] workspaceProjects()
        {
            return new org.eclipse.core.resources.IProject[0];
        }
        @Override Collection<IDtProject> dependents(IDtProject project)
        {
            if (readCurrentGraph)
            {
                return super.dependents(project);
            }
            return registeredDependents.getOrDefault(project.getName(), List.of()).stream()
                .map(name -> projects.get(name).dtProject).toList();
        }
        @Override List<ProjectCleanInfo> currentDependents(RestartScope scope)
        {
            if (readCurrentGraph)
            {
                return super.currentDependents(scope);
            }
            if (cleaned && !dependentsNow.isEmpty())
            {
                scope.restartedBy.computeIfAbsent(targets.get(0), key -> new java.util.HashSet<>())
                    .addAll(dependentsNow);
            }
            return cleaned ? dependentsNow.stream().map(projects::get).toList() : List.of();
        }
        @Override ProjectRestartWaiter prepare(IDtProject project)
        {
            return withoutListener.contains(project.getName()) ? null : waiters.get(project.getName());
        }
        @Override CleanRestartEpoch beginClean(ProjectCleanInfo info, RestartJobFailureSignal signal)
        {
            finishPrevious();
            active = new CleanRestartTestJob(info.name);
            return active.epoch;
        }
        @Override RestartJobFailureSignal watchFailures(RestartScope scope)
        {
            if (watchFails)
            {
                throw new IllegalStateException("the job manager is unavailable.");
            }
            return failure;
        }
        @Override Boolean contextStarted(ProjectCleanInfo project)
        {
            finishPrevious();
            return started.getOrDefault(project.name, true);
        }
        @Override Collection<String> queuedNames() { return List.of(); }
        @Override boolean awaitRestarts(RestartScope scope, long timeoutMs) { finishPrevious(); return true; }
        @Override DerivedDataState awaitDerivedData(IProject project, long timeoutMs)
        {
            derivedAsked.add(project.getName());
            return derived.getOrDefault(project.getName(), DerivedDataState.COMPUTED);
        }
        @Override IDtProject recover(ProjectCleanInfo info, WorkspaceProjectStartRequest request,
            IProgressMonitor monitor)
        {
            recovery = true;
            return null;
        }
        JsonObject run()
        {
            CleanCollection collection = new CleanCollection();
            for (String name : targets)
            {
                collection.projectsToClean.add(projects.get(name));
                collection.projectNamesList.add(name);
            }
            return JsonParser.parseString(CleanProjectTool.runCleanLifecycle(collection, 5_000, 5_000,
                (project, monitor) -> {
                    cleaned = true;
                    onClean.getOrDefault(project.name, () -> { }).run();
                }, this)).getAsJsonObject();
        }
    }

    private static Platform twoTargetsWithAFailedRestart()
    {
        Platform platform = new Platform("Base", "Extension");
        platform.targets.addAll(List.of("Base", "Extension"));
        when(platform.failure.hasFailed()).thenReturn(true);
        when(platform.failure.getFailure()).thenReturn("restart failed before STOPPED");
        return platform;
    }

    @Test public void aRestartSeenBeforeAProjectsOwnCleanIsNoEvidenceForIt()
    {
        Platform platform = twoTargetsWithAFailedRestart();
        // The restart of Base stops and starts Extension too - before Extension's own CLEAN_BUILD begins. The
        // restart Extension's clean asks for then fails before STOPPED, so Extension stays in the old context.
        platform.onClean.put("Base", () -> {
            platform.active.restarted("Base");
            platform.active.restarted("Extension");
        });
        JsonObject result = platform.run();
        assertFalse(result.toString(), result.get("success").getAsBoolean());
        assertEquals("lifecycleRestart", result.get("phase").getAsString());
        assertEquals("[\"Extension\"]", result.getAsJsonArray("notRestarted").toString());
        assertTrue(result.get("mutationOutcomeUnknown").getAsBoolean());
        assertFalse(platform.recovery);
    }

    @Test public void aRestartSeenAfterAProjectsOwnCleanBeganStillConfirmsIt()
    {
        Platform platform = twoTargetsWithAFailedRestart();
        platform.onClean.put("Base", () -> platform.active.restarted("Base"));
        platform.onClean.put("Extension", () -> platform.active.restarted("Extension"));
        JsonObject result = platform.run();
        assertTrue(result.toString(), result.get("success").getAsBoolean());
        assertTrue(result.has("restartFailure"));
    }

    @Test public void aDependentsRestartCountsOnlyFromTheCleanOfItsOwnTarget()
    {
        Platform platform = new Platform("First", "Second", "Dependent");
        platform.targets.addAll(List.of("First", "Second"));
        platform.registeredDependents.put("Second", List.of("Dependent"));
        when(platform.failure.hasFailed()).thenReturn(true);
        // Dependent restarts while First is cleaned; the restart Second's clean owes it never happens.
        platform.onClean.put("First", () -> {
            platform.active.restarted("First");
            platform.active.restarted("Dependent");
        });
        platform.onClean.put("Second", () -> platform.active.restarted("Second"));
        JsonObject result = platform.run();
        assertFalse(result.toString(), result.get("success").getAsBoolean());
        assertEquals("[\"Dependent\"]", result.getAsJsonArray("notRestarted").toString());
    }

    @Test public void theRestartOfAnEarlierTargetIsDrainedBeforeTheNextBuild()
    {
        // CLEAN_BUILD of Base returns with its restart only queued. That restart stops and starts Extension as
        // well; were Extension's clean begun first, the STOPPED -> STARTED would arrive after it began and
        // pass for the restart of Extension's own clean - which fails before STOPPED.
        List<String> order = new ArrayList<>();
        Platform platform = new Platform("Base", "Extension")
        {
            @Override boolean awaitRestarts(RestartScope scope, long timeoutMs)
            {
                order.add("drain");
                if (order.equals(List.of("clean:Base", "drain")))
                {
                    active.restarted("Base");
                    active.restarted("Extension"); // The restart of Base runs here, not later.
                }
                finishPrevious();
                return true;
            }
        };
        platform.targets.addAll(List.of("Base", "Extension"));
        when(platform.failure.hasFailed()).thenReturn(true);
        platform.onClean.put("Base", () -> order.add("clean:Base"));
        platform.onClean.put("Extension", () -> order.add("clean:Extension"));
        JsonObject result = platform.run();
        assertEquals(List.of("clean:Base", "drain", "clean:Extension"), order.subList(0, 3));
        assertFalse(result.toString(), result.get("success").getAsBoolean());
        assertEquals("[\"Extension\"]", result.getAsJsonArray("notRestarted").toString());
    }

    @Test public void aRestartThatDoesNotEndKeepsTheNextTargetFromBeingCleaned()
    {
        Platform platform = new Platform("Base", "Extension")
        {
            @Override boolean awaitRestarts(RestartScope scope, long timeoutMs) { return false; }
            @Override Collection<String> queuedNames() { return cleaned ? List.of("Base") : List.of(); }
        };
        platform.targets.addAll(List.of("Base", "Extension"));
        List<String> cleanedProjects = new ArrayList<>();
        platform.onClean.put("Base", () -> cleanedProjects.add("Base"));
        platform.onClean.put("Extension", () -> cleanedProjects.add("Extension"));
        JsonObject result = platform.run();
        assertEquals("no CLEAN_BUILD over a restart still in flight", List.of("Base"), cleanedProjects);
        assertFalse(result.toString(), result.get("success").getAsBoolean());
        assertTrue(result.get("mutationOutcomeUnknown").getAsBoolean());
        assertEquals("lifecycleRestart", result.get("phase").getAsString());
        assertFalse("not every listed project was cleaned", result.get("cleanBuildCompleted").getAsBoolean());
        assertEquals(1, result.get("projectsCleaned").getAsInt());
        assertEquals("[\"Base\"]", result.getAsJsonArray("projects").toString());
        assertFalse(result.get("restartJobsFinished").getAsBoolean());
        String error = result.get("error").getAsString();
        assertTrue(error, error.contains("No CLEAN_BUILD was issued for [Extension]"));
        assertTrue(error, error.contains(McpConstants.OUTCOME_UNKNOWN));
        assertTrue(error, error.contains("Do not repeat clean"));
    }

    @Test public void theFirstTargetIsCleanedWithoutAQuietWindowWhenNothingIsPending()
    {
        List<String> order = new ArrayList<>();
        Platform platform = new Platform("Target")
        {
            @Override boolean awaitRestarts(RestartScope scope, long timeoutMs)
            {
                order.add("drain");
                finishPrevious();
                return true;
            }
        };
        platform.targets.add("Target");
        platform.onClean.put("Target", () -> order.add("clean"));
        JsonObject result = platform.run();
        assertTrue(result.toString(), result.get("success").getAsBoolean());
        assertEquals("only the wait after the clean", List.of("clean", "drain"), order);
    }

    private static Platform withADependentThatChangesTargets(boolean restartedBySecond)
    {
        IDtProjectManager manager = mock(IDtProjectManager.class);
        Platform platform = new Platform(manager, "First", "Second", "Dependent");
        platform.targets.addAll(List.of("First", "Second"));
        for (ProjectCleanInfo project : platform.projects.values())
        {
            when(manager.getDtProject(project.project)).thenReturn(project.dtProject);
        }
        IDtProject dependent = platform.projects.get("Dependent").dtProject;
        AtomicBoolean belongsToSecond = new AtomicBoolean();
        when(manager.getDependentProjects(platform.projects.get("First").dtProject)).thenReturn(List.of(dependent));
        when(manager.getDependentProjects(platform.projects.get("Second").dtProject))
            .thenAnswer(call -> belongsToSecond.get() ? List.of(dependent) : List.of());
        when(platform.failure.hasFailed()).thenReturn(true);
        when(platform.failure.getFailure()).thenReturn("restart failed before STOPPED");
        platform.onClean.put("First", () -> {
            platform.active.restarted("First");
            platform.active.restarted("Dependent");
            belongsToSecond.set(true); // The graph changes after registration, between the two clean builds.
        });
        platform.onClean.put("Second", () -> {
            platform.active.restarted("Second");
            if (restartedBySecond)
            {
                platform.active.restarted("Dependent");
            }
        });
        return platform;
    }

    @Test public void anAlreadyWatchedDependentOwesTheNewOwnersRestart()
    {
        Platform platform = withADependentThatChangesTargets(false);
        JsonObject result = platform.run();
        assertFalse(result.toString(), result.get("success").getAsBoolean());
        assertEquals("lifecycleRestart", result.get("phase").getAsString());
        assertEquals("[\"Dependent\"]", result.getAsJsonArray("notRestarted").toString());
        assertTrue(result.get("mutationOutcomeUnknown").getAsBoolean());
        assertFalse(platform.recovery);
    }

    @Test public void aDependentThatChangesTargetsCanConfirmAFreshRestartForTheNextClean()
    {
        Platform platform = withADependentThatChangesTargets(true);
        JsonObject result = platform.run();
        assertTrue(result.toString(), result.get("success").getAsBoolean());
        assertTrue(result.has("restartFailure"));
        assertEquals(List.of("First", "Second", "Dependent"), platform.derivedAsked);
    }

    @Test public void aDependentFirstSeenBeforeItsOwnersCleanCanBeRecovered()
    {
        IDtProjectManager manager = mock(IDtProjectManager.class);
        var owner = new AtomicReference<CleanRestartEpoch>();
        Platform platform = new Platform(manager, "First", "Second", "Dependent")
        {
            @Override IDtProject recover(ProjectCleanInfo info, WorkspaceProjectStartRequest request,
                IProgressMonitor monitor)
            {
                assertEquals("Dependent", info.name);
                recovery = true;
                started.put("Dependent", true);
                owner.get().recoveryEvent(CleanRestartTestJob.startContext(info.dtProject, request),
                    ServiceState.STARTED);
                return info.dtProject;
            }
        };
        platform.targets.addAll(List.of("First", "Second"));
        platform.projects.values().forEach(info -> when(manager.getDtProject(info.project)).thenReturn(info.dtProject));
        AtomicBoolean joined = new AtomicBoolean();
        when(manager.getDependentProjects(platform.projects.get("Second").dtProject)).thenAnswer(call ->
            joined.get() ? List.of(platform.projects.get("Dependent").dtProject) : List.of());
        when(platform.failure.hasFailed()).thenReturn(true);
        platform.onClean.put("First", () -> {
            platform.active.restarted("First");
            joined.set(true);
        });
        platform.onClean.put("Second", () -> {
            owner.set(platform.active.epoch);
            platform.active.restarted("Second");
            platform.active.stopped("Dependent");
            platform.started.put("Dependent", false);
        });
        JsonObject result = platform.run();
        assertTrue(result.toString(), result.get("success").getAsBoolean());
        assertTrue(platform.recovery);
        assertEquals("[\"Dependent\"]", result.getAsJsonArray("recovered").toString());
    }

    @Test public void recoveryAttributionCoversOnlyItsOwnStartThroughTheWait()
    {
        for (String delivery : List.of("inWait", "noToken", "otherProject", "noEvent", "waitThrows",
            "noRequest", "wrongReturn", "waitFailed"))
        {
            var owner = new AtomicReference<CleanRestartEpoch>();
            var context = new AtomicReference<ProjectContext>();
            var waited = new AtomicBoolean();
            Platform platform = new Platform("Base", "Dependent")
            {
                @Override IDtProject recover(ProjectCleanInfo info, WorkspaceProjectStartRequest request,
                    IProgressMonitor monitor)
                {
                    var sent = delivery.equals("noToken")
                        ? new WorkspaceProjectStartRequest(info.project, request.getStartType()) : request;
                    var dt = delivery.equals("otherProject") ? projects.get("Base").dtProject : info.dtProject;
                    context.set(CleanRestartTestJob.startContext(dt, sent));
                    if (delivery.equals("noRequest") || delivery.equals("wrongReturn"))
                    {
                        owner.get().recoveryEvent(context.get(), ServiceState.STARTED);
                        return delivery.equals("noRequest") ? null : projects.get("Base").dtProject;
                    }
                    return info.dtProject;
                }

                @Override boolean awaitStarted(CleanRestartEpoch.Recovery attempt, long timeoutMs)
                {
                    waited.set(true);
                    if (delivery.equals("waitThrows"))
                    {
                        owner.get().recoveryEvent(context.get(), ServiceState.STARTED);
                        throw new IllegalStateException("wait failed");
                    }
                    started.put("Dependent", true);
                    if (!delivery.equals("noEvent"))
                    {
                        owner.get().recoveryEvent(context.get(), ServiceState.STARTED);
                    }
                    return !delivery.equals("waitFailed");
                }
            };
            platform.targets.add("Base");
            platform.registeredDependents.put("Base", List.of("Dependent"));
            when(platform.failure.hasFailed()).thenReturn(true);
            platform.onClean.put("Base", () -> {
                owner.set(platform.active.epoch);
                platform.active.restarted("Base");
                platform.active.stopped("Dependent");
                platform.started.put("Dependent", false);
            });

            JsonObject result = platform.run();
            assertNotNull(delivery, context.get());
            assertEquals(delivery, !delivery.equals("noRequest") && !delivery.equals("wrongReturn"), waited.get());
            boolean confirmed = delivery.equals("inWait");
            assertEquals(delivery + result, confirmed, result.get("success").getAsBoolean());
            assertEquals(delivery, confirmed ? "[\"Dependent\"]" : "[]", result.getAsJsonArray("recovered").toString());
            // A late event of the retired attempt is still ours, but it can no longer prove anything.
            owner.get().recoveryEvent(context.get(), ServiceState.STARTED);
            assertEquals(delivery, confirmed, owner.get().confirmed("Dependent"));
        }
    }

    @Test public void anUnrecordedFirstRequestPreventsTheNextBuildEvenWithAnIdleQueue()
    {
        Platform platform = new Platform("First", "Second")
        {
            @Override boolean awaitRestarts(RestartScope scope, long timeoutMs) { return true; }
        };
        platform.targets.addAll(List.of("First", "Second"));
        JsonObject result = platform.run();
        assertFalse(result.get("success").getAsBoolean());
        assertFalse(result.get("cleanBuildCompleted").getAsBoolean());
        assertEquals("[\"First\"]", result.getAsJsonArray("projects").toString());
    }

    private static Platform withALateDependent()
    {
        Platform platform = new Platform("Target", "Late");
        platform.targets.add("Target");
        platform.onClean.put("Target", () -> platform.active.restarted("Late"));
        platform.dependentsNow.add("Late"); // EDT registers it as a dependent during CLEAN_BUILD.
        return platform;
    }

    @Test public void aDependentRegisteredDuringTheCleanIsConfirmedLikeAnyOther()
    {
        Platform platform = withALateDependent();
        JsonObject result = platform.run();
        assertTrue(result.toString(), result.get("success").getAsBoolean());
        assertEquals("its derived data is awaited too", List.of("Target", "Late"), platform.derivedAsked);
        verify(platform.waiters.get("Late"), timeout(1_000)).cleanup();
        verify(platform.waiters.get("Target"), timeout(1_000)).cleanup();
    }

    @Test public void aDependentDiscoveredAfterAnOkJobNeedsItsOwnTransition()
    {
        Platform platform = withALateDependent();
        platform.onClean.put("Target", () -> {
            platform.active.restarted("Target");
            platform.finishPrevious(); // No listener or job evidence for Late before done.
        });
        JsonObject result = platform.run();
        assertFalse(result.toString(), result.get("success").getAsBoolean());
        assertEquals("lifecycleRestart", result.get("phase").getAsString());
        assertEquals("[\"Late\"]", result.getAsJsonArray("notRestarted").toString());
        assertTrue(result.get("mutationOutcomeUnknown").getAsBoolean());
        assertFalse(platform.recovery);
    }

    @Test public void anEarlierReceiptCannotCoverAnOwnerDiscoveredAfterItsJobFinished()
    {
        AtomicBoolean joinedSecond = new AtomicBoolean();
        Platform platform = new Platform("First", "Second", "Dependent")
        {
            @Override List<ProjectCleanInfo> currentDependents(RestartScope scope)
            {
                if (joinedSecond.get())
                {
                    scope.restartedBy.put("Second", java.util.Set.of("Dependent"));
                    return List.of(projects.get("Dependent"));
                }
                return List.of();
            }
        };
        platform.targets.addAll(List.of("First", "Second"));
        platform.registeredDependents.put("First", List.of("Dependent"));
        platform.onClean.put("First", () -> platform.active.restarted("Dependent"));
        platform.onClean.put("Second", () -> {
            platform.finishPrevious();
            joinedSecond.set(true);
        });
        JsonObject result = platform.run();
        assertFalse(result.toString(), result.get("success").getAsBoolean());
        assertEquals("[\"Dependent\"]", result.getAsJsonArray("notRestarted").toString());
        assertFalse(platform.recovery);
    }

    @Test public void aStoppedLateDependentFailsTheVerdictAndIsNotRecovered()
    {
        Platform platform = withALateDependent();
        platform.started.put("Late", false);
        when(platform.failure.hasFailed()).thenReturn(true);
        when(platform.failure.getFailure()).thenReturn("restart failed");
        platform.onClean.put("Target", () -> platform.active.restarted("Target"));
        JsonObject result = platform.run();
        assertFalse(result.toString(), result.get("success").getAsBoolean());
        assertEquals("lifecycleRestart", result.get("phase").getAsString());
        assertEquals("[\"Late\"]", result.getAsJsonArray("notRestarted").toString());
        assertFalse("nothing ties its stopped context to this clean", platform.recovery);
    }

    @Test public void pendingDerivedDataOfALateDependentFailsTheVerdict()
    {
        Platform platform = withALateDependent();
        platform.derived.put("Late", DerivedDataState.PENDING);
        JsonObject result = platform.run();
        assertFalse(result.toString(), result.get("success").getAsBoolean());
        assertEquals("derivedData", result.get("phase").getAsString());
        assertEquals("PENDING", result.getAsJsonObject("derivedData").get("Late").getAsString());
        assertEquals("[\"Late (PENDING)\"]", result.getAsJsonArray("dependentsStillBuilding").toString());
    }

    @Test public void aLateDependentWithoutAListenerIsNeverConfirmed()
    {
        Platform platform = withALateDependent();
        platform.withoutListener.add("Late");
        JsonObject result = platform.run();
        assertFalse(result.toString(), result.get("success").getAsBoolean());
        assertEquals("[\"Late\"]", result.getAsJsonArray("notRestarted").toString());
        assertTrue(result.get("error").getAsString().contains("No lifecycle listener could be registered for [Late]"));
    }

    @Test public void aReadingThatOutlivesTheCallRegistersNoListener()
    {
        Platform platform = new Platform("Target", "Late");
        RestartScope scope = new RestartScope();
        scope.cleanup();
        scope.join(List.of(platform.projects.get("Late")), project -> {
            throw new AssertionError("a closed scope must not register a listener");
        });
        assertTrue(scope.all().isEmpty());
    }

    @Test public void aCallThatEndsBeforeAnyCleanBuildSaysNothingRanInTheOwnersWords()
    {
        Platform platform = new Platform("Target");
        platform.targets.add("Target");
        platform.watchFails = true;
        JsonObject result = platform.run();
        assertFalse(platform.cleaned);
        assertFalse(result.get("success").getAsBoolean());
        assertFalse(result.has("mutationOutcomeUnknown"));
        assertEquals(String.format(Locale.ROOT, McpConstants.EDT_DID_NOT_START, "the clean build",
            "the job manager is unavailable") + " " + McpConstants.NOTHING_RAN_RETRY_IS_SAFE
            + " Wait for EDT to finish first, or restart EDT if it stays stuck.", result.get("error").getAsString());
    }

    @Test public void anUnconfirmedRestartSaysTheOutcomeIsUnknownInTheOwnersWordsAndForbidsARepeat()
    {
        Platform platform = new Platform("Target");
        platform.targets.add("Target");
        platform.started.put("Target", false);
        JsonObject result = platform.run();
        String error = result.get("error").getAsString();
        assertTrue(error, error.contains(". " + McpConstants.OUTCOME_UNKNOWN + " "));
        assertTrue(error,
            error.contains("Do not repeat clean; wait for EDT to finish or restart EDT if it stays stuck."));
        assertTrue(result.get("mutationOutcomeUnknown").getAsBoolean());
    }
}
