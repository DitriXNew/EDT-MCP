/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.jobs.IJobChangeEvent;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.core.runtime.jobs.JobChangeAdapter;
import org.junit.Test;

import com._1c.g5.v8.dt.core.platform.IDtProject;
import com.ditrix.edt.mcp.server.tools.impl.CleanProjectTool.CleanCollection;
import com.ditrix.edt.mcp.server.tools.impl.CleanProjectTool.ProjectCleanInfo;
import com.ditrix.edt.mcp.server.tools.impl.CleanProjectTool.RestartSupport;
import com.ditrix.edt.mcp.server.utils.BuildUtils.DerivedDataState;
import com.ditrix.edt.mcp.server.utils.LifecycleWaiter.ProjectRestartWaiter;
import com.ditrix.edt.mcp.server.utils.CleanRestartEpoch;
import com.ditrix.edt.mcp.server.utils.CleanRestartTestJob;
import com.ditrix.edt.mcp.server.utils.RestartJobFailureSignal;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** #1106 replaces #349's logged-only settlement with observed completion for the whole scope. */
public class CleanProjectToolDependentSettleTest
{
    // These tests judge DD state, not real Eclipse scheduling or cold Mockito class-loading latency.
    private static final long CLEAN_TIMEOUT_MS = 10_000;
    private static final long LIFECYCLE_TIMEOUT_MS = 20_000;

    private static IDtProject project(String name)
    {
        IProject resource = mock(IProject.class);
        when(resource.getName()).thenReturn(name);
        when(resource.exists()).thenReturn(true);
        when(resource.isOpen()).thenReturn(true);
        IDtProject project = mock(IDtProject.class);
        when(project.getName()).thenReturn(name);
        when(project.getWorkspaceProject()).thenReturn(resource);
        return project;
    }

    private static final class Platform extends RestartSupport
    {
        final IDtProject target = project("Target");
        final IDtProject extension = project("Ext");
        final IDtProject external = project("ExtObj");
        final RestartJobFailureSignal failure = mock(RestartJobFailureSignal.class);
        final Map<IDtProject, Boolean> started = new LinkedHashMap<>();
        final Map<String, DerivedDataState> states = new LinkedHashMap<>();
        final List<String> derived = new ArrayList<>();
        final List<Long> budgets = new ArrayList<>();
        boolean allTargets;
        long now;
        long spentPerWait;

        Platform() { super(null, null); }
        @Override long nanoTime() { return now; }
        @Override Collection<IDtProject> dependents(IDtProject project)
        {
            return project == target ? List.of(extension, external) : List.of();
        }
        @Override ProjectRestartWaiter prepare(IDtProject project) { return mock(ProjectRestartWaiter.class); }
        @Override long restartQuietMs() { return 1; }

        @Override CleanRestartEpoch beginClean(ProjectCleanInfo info, RestartJobFailureSignal signal)
        {
            return CleanRestartTestJob.receipt(info.name, false,
                dependents(info.dtProject).stream().map(IDtProject::getName).toList(), List.of());
        }
        @Override RestartJobFailureSignal watchFailures(CleanProjectTool.RestartScope scope) { return failure; }
        @Override Collection<String> queuedNames() { return List.of(); }
        @Override Boolean contextStarted(ProjectCleanInfo info) { return started.getOrDefault(info.dtProject, true); }
        @Override DerivedDataState awaitDerivedData(IProject project, long timeoutMs)
        {
            derived.add(project.getName());
            budgets.add(timeoutMs);
            now += TimeUnit.MILLISECONDS.toNanos(Math.min(timeoutMs, spentPerWait));
            return states.getOrDefault(project.getName(), DerivedDataState.COMPUTED);
        }

        JsonObject run()
        {
            CleanCollection collection = new CleanCollection();
            for (IDtProject project : allTargets ? List.of(target, extension, external) : List.of(target))
            {
                collection.projectsToClean.add(new ProjectCleanInfo(project.getWorkspaceProject(), project,
                    project.getName()));
                collection.projectNamesList.add(project.getName());
            }
            return JsonParser.parseString(CleanProjectTool.runCleanLifecycle(collection,
                CLEAN_TIMEOUT_MS, LIFECYCLE_TIMEOUT_MS,
                (info, monitor) -> {}, this)).getAsJsonObject();
        }
    }

    @Test public void awaitsTargetsAndBothKindsOfDependents()
    {
        Platform platform = new Platform();
        JsonObject result = platform.run();
        assertTrue(result.get("success").getAsBoolean());
        assertEquals(List.of("Target", "Ext", "ExtObj"), platform.derived);
        assertEquals(0, result.getAsJsonArray("dependentsStillBuilding").size());
        assertEquals("Clean and revalidation completed.", result.get("message").getAsString());
    }

    @Test public void pendingTargetAndDependentsFailWithTheActualState()
    {
        for (String name : List.of("Target", "Ext", "ExtObj"))
        {
            Platform platform = new Platform();
            platform.states.put(name, DerivedDataState.PENDING);
            JsonObject result = platform.run();
            assertFalse(result.toString(), result.get("success").getAsBoolean());
            assertTrue(result.toString(), result.has("mutationOutcomeUnknown"));
            assertTrue(result.get("mutationOutcomeUnknown").getAsBoolean());
            assertEquals("derivedData", result.get("phase").getAsString());
            assertEquals("PENDING", result.getAsJsonObject("derivedData").get(name).getAsString());
            assertTrue(result.get("error").getAsString().contains("Do not repeat clean"));
            verify(platform.failure).close();
        }
    }

    @Test public void delayedCleanAdmissionStillReachesTheDerivedDataVerdict()
    {
        Platform platform = new Platform();
        String targetName = "DelayedTarget" + System.nanoTime();
        when(platform.target.getName()).thenReturn(targetName);
        when(platform.target.getWorkspaceProject().getName()).thenReturn(targetName);
        platform.states.put(targetName, DerivedDataState.PENDING);
        String jobName = CleanProjectTool.NAME + ": clean build " + targetName;
        AtomicBoolean delayed = new AtomicBoolean();
        AtomicBoolean held = new AtomicBoolean();
        JobChangeAdapter delay = new JobChangeAdapter()
        {
            @Override public void aboutToRun(IJobChangeEvent event)
            {
                if (jobName.equals(event.getJob().getName()) && delayed.compareAndSet(false, true))
                {
                    held.set(event.getJob().sleep());
                    event.getJob().wakeUp(350);
                }
            }
        };
        Job.getJobManager().addJobChangeListener(delay);
        JsonObject result;
        try
        {
            result = platform.run();
        }
        finally
        {
            Job.getJobManager().removeJobChangeListener(delay);
        }
        assertTrue("the test must delay this clean job before it starts", held.get());
        assertTrue(result.toString(), result.has("phase"));
        assertEquals(result.toString(), "derivedData", result.get("phase").getAsString());
        assertFalse(result.toString(), result.get("success").getAsBoolean());
        assertTrue(result.toString(), result.get("cleanBuildCompleted").getAsBoolean());
        assertTrue(result.toString(), result.get("mutationOutcomeUnknown").getAsBoolean());
        assertEquals("PENDING", result.getAsJsonObject("derivedData").get(targetName).getAsString());
        assertEquals(List.of(targetName, "Ext", "ExtObj"), platform.derived);
        verify(platform.failure).close();
    }

    @Test public void unobservableDoesNotMeanComputed()
    {
        Platform platform = new Platform();
        platform.states.put("ExtObj", DerivedDataState.UNOBSERVABLE);
        JsonObject result = platform.run();
        assertFalse(result.get("success").getAsBoolean());
        assertEquals("UNOBSERVABLE", result.getAsJsonObject("derivedData").get("ExtObj").getAsString());
        assertEquals("ExtObj (UNOBSERVABLE)", result.getAsJsonArray("dependentsStillBuilding").get(0).getAsString());
    }

    @Test public void aSiblingThatNeverStartedFailsBeforeDerivedData()
    {
        Platform platform = new Platform();
        platform.started.put(platform.external, false);
        JsonObject result = platform.run();
        assertFalse(result.get("success").getAsBoolean());
        assertEquals("lifecycleRestart", result.get("phase").getAsString());
        assertEquals("ExtObj", result.getAsJsonArray("notRestarted").get(0).getAsString());
        assertTrue(platform.derived.isEmpty());
    }

    @Test public void cleanAllDoesNotDoubleWaitAndAlsoChecksTargetDerivedData()
    {
        Platform platform = new Platform();
        platform.allTargets = true;
        platform.states.put("ExtObj", DerivedDataState.PENDING);
        assertFalse(platform.run().get("success").getAsBoolean());
        assertEquals(List.of("Target", "Ext", "ExtObj"), platform.derived);
    }

    @Test public void oneRemainingBudgetIsSharedAcrossAllProjects()
    {
        Platform platform = new Platform();
        long totalBudget = CLEAN_TIMEOUT_MS + LIFECYCLE_TIMEOUT_MS;
        platform.spentPerWait = totalBudget * 2 / 5;
        JsonObject result = platform.run();
        assertFalse("no budget remains for a fresh final lifecycle probe", result.get("success").getAsBoolean());
        assertEquals("lifecycleRestart", result.get("phase").getAsString());
        assertEquals(3, platform.budgets.size());
        for (int i = 0; i < 3; i++)
        {
            assertTrue(platform.budgets.get(i) <= totalBudget - i * platform.spentPerWait);
        }
        assertEquals(TimeUnit.MILLISECONDS.toNanos(totalBudget), platform.now);
    }

    @Test public void schemaAndGuideDeclareSettlementAndUnknownOutcomes()
    {
        CleanProjectTool tool = new CleanProjectTool();
        JsonObject properties = JsonParser.parseString(tool.getOutputSchema()).getAsJsonObject()
            .getAsJsonObject("properties");
        assertEquals("array", properties.getAsJsonObject("dependentsStillBuilding").get("type").getAsString());
        assertTrue(tool.getGuide().contains("UNOBSERVABLE"));
        assertTrue(tool.getGuide().contains("mutationOutcomeUnknown"));
        assertTrue(tool.getGuide().contains("started dependents"));
    }
}
