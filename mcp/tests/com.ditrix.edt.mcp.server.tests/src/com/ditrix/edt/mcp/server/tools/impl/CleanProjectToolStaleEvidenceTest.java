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
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IProgressMonitor;
import org.junit.Test;

import com._1c.g5.v8.dt.core.platform.IDtProject;
import com._1c.g5.v8.dt.core.platform.IDtProjectManager;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.tools.impl.CleanProjectTool.CleanCollection;
import com.ditrix.edt.mcp.server.tools.impl.CleanProjectTool.ProjectCleanInfo;
import com.ditrix.edt.mcp.server.tools.impl.CleanProjectTool.RestartScope;
import com.ditrix.edt.mcp.server.tools.impl.CleanProjectTool.RestartSupport;
import com.ditrix.edt.mcp.server.utils.BuildUtils.DerivedDataState;
import com.ditrix.edt.mcp.server.utils.LifecycleWaiter.ProjectRestartWaiter;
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

    /** A platform of named projects whose waiters keep a restart until they are rearmed, as the real one does. */
    private static class Platform extends RestartSupport
    {
        final Map<String, ProjectCleanInfo> projects = new LinkedHashMap<>();
        final Map<String, ProjectRestartWaiter> waiters = new HashMap<>();
        final Map<String, AtomicBoolean> restartSeen = new HashMap<>();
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
                AtomicBoolean seen = new AtomicBoolean();
                restartSeen.put(name, seen);
                ProjectRestartWaiter waiter = mock(ProjectRestartWaiter.class);
                when(waiter.restartObserved()).thenAnswer(call -> seen.get());
                doAnswer(call -> { seen.set(false); return null; }).when(waiter).rearm();
                waiters.put(name, waiter);
            }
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
            return cleaned ? dependentsNow.stream().map(projects::get).toList() : List.of();
        }
        @Override ProjectRestartWaiter prepare(IDtProject project)
        {
            return withoutListener.contains(project.getName()) ? null : waiters.get(project.getName());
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
            return started.getOrDefault(project.name, true);
        }
        @Override Boolean restartQueued(ProjectCleanInfo project) { return false; }
        @Override boolean awaitRestarts(RestartScope scope, long timeoutMs) { return true; }
        @Override DerivedDataState awaitDerivedData(IProject project, long timeoutMs)
        {
            derivedAsked.add(project.getName());
            return derived.getOrDefault(project.getName(), DerivedDataState.COMPUTED);
        }
        @Override Collection<IDtProject> recover(List<ProjectCleanInfo> candidates, IProgressMonitor monitor)
        {
            recovery = true;
            return List.of();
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
            platform.restartSeen.get("Base").set(true);
            platform.restartSeen.get("Extension").set(true);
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
        platform.onClean.put("Base", () -> platform.restartSeen.get("Base").set(true));
        platform.onClean.put("Extension", () -> platform.restartSeen.get("Extension").set(true));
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
            platform.restartSeen.get("First").set(true);
            platform.restartSeen.get("Dependent").set(true);
        });
        platform.onClean.put("Second", () -> platform.restartSeen.get("Second").set(true));
        JsonObject result = platform.run();
        assertFalse(result.toString(), result.get("success").getAsBoolean());
        assertEquals("[\"Dependent\"]", result.getAsJsonArray("notRestarted").toString());
    }

    @Test public void theRestartOfAnEarlierTargetIsDrainedBeforeTheNextTargetIsRearmed()
    {
        // CLEAN_BUILD of Base returns with its restart only queued. That restart stops and starts Extension as
        // well; were Extension rearmed and cleaned first, the STOPPED -> STARTED would arrive after the rearm and
        // pass for the restart of Extension's own clean - which fails before STOPPED.
        List<String> order = new ArrayList<>();
        Platform platform = new Platform("Base", "Extension")
        {
            @Override boolean awaitRestarts(RestartScope scope, long timeoutMs)
            {
                order.add("drain");
                if (order.equals(List.of("clean:Base", "drain")))
                {
                    restartSeen.get("Base").set(true);
                    restartSeen.get("Extension").set(true); // The restart of Base runs here, not later.
                }
                return true;
            }
        };
        platform.targets.addAll(List.of("Base", "Extension"));
        when(platform.failure.hasFailed()).thenReturn(true);
        doAnswer(call -> {
            order.add("rearm:Extension");
            platform.restartSeen.get("Extension").set(false);
            return null;
        }).when(platform.waiters.get("Extension")).rearm();
        platform.onClean.put("Base", () -> order.add("clean:Base"));
        platform.onClean.put("Extension", () -> order.add("clean:Extension"));
        JsonObject result = platform.run();
        assertEquals(List.of("clean:Base", "drain", "rearm:Extension", "clean:Extension"), order.subList(0, 4));
        assertFalse(result.toString(), result.get("success").getAsBoolean());
        assertEquals("[\"Extension\"]", result.getAsJsonArray("notRestarted").toString());
    }

    @Test public void aRestartThatDoesNotEndKeepsTheNextTargetFromBeingCleaned()
    {
        Platform platform = new Platform("Base", "Extension")
        {
            @Override boolean awaitRestarts(RestartScope scope, long timeoutMs) { return false; }
            @Override Boolean restartQueued(ProjectCleanInfo project) { return cleaned; }
        };
        platform.targets.addAll(List.of("Base", "Extension"));
        List<String> cleanedProjects = new ArrayList<>();
        platform.onClean.put("Base", () -> cleanedProjects.add("Base"));
        platform.onClean.put("Extension", () -> cleanedProjects.add("Extension"));
        JsonObject result = platform.run();
        assertEquals("no CLEAN_BUILD over a restart still in flight", List.of("Base"), cleanedProjects);
        verify(platform.waiters.get("Extension"), never()).rearm();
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
            platform.restartSeen.get("First").set(true);
            platform.restartSeen.get("Dependent").set(true);
            belongsToSecond.set(true); // The graph changes after registration, between the two clean builds.
        });
        platform.onClean.put("Second", () -> {
            platform.restartSeen.get("Second").set(true);
            if (restartedBySecond)
            {
                platform.restartSeen.get("Dependent").set(true);
            }
        });
        return platform;
    }

    @Test public void anAlreadyWatchedDependentIsRearmedWhenItJoinsTheNextTarget()
    {
        Platform platform = withADependentThatChangesTargets(false);
        JsonObject result = platform.run();
        assertFalse(result.toString(), result.get("success").getAsBoolean());
        assertEquals("lifecycleRestart", result.get("phase").getAsString());
        assertEquals("[\"Dependent\"]", result.getAsJsonArray("notRestarted").toString());
        assertTrue(result.get("mutationOutcomeUnknown").getAsBoolean());
        verify(platform.waiters.get("Dependent"), times(2)).rearm();
        assertFalse(platform.recovery);
    }

    @Test public void aDependentThatChangesTargetsCanConfirmAFreshRestartForTheNextClean()
    {
        Platform platform = withADependentThatChangesTargets(true);
        JsonObject result = platform.run();
        assertTrue(result.toString(), result.get("success").getAsBoolean());
        assertTrue(result.has("restartFailure"));
        verify(platform.waiters.get("Dependent"), times(2)).rearm();
        assertEquals(List.of("First", "Second", "Dependent"), platform.derivedAsked);
    }

    private static Platform withALateDependent()
    {
        Platform platform = new Platform("Target", "Late");
        platform.targets.add("Target");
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

    @Test public void aStoppedLateDependentFailsTheVerdictAndIsNotRecovered()
    {
        Platform platform = withALateDependent();
        platform.started.put("Late", false);
        when(platform.failure.hasFailed()).thenReturn(true);
        when(platform.failure.getFailure()).thenReturn("restart failed");
        platform.onClean.put("Target", () -> platform.restartSeen.get("Target").set(true));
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
