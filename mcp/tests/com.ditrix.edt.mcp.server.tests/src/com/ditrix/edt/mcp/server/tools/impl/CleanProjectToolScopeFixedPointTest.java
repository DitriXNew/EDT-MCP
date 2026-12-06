/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.eclipse.core.resources.IProject;
import org.junit.Test;

import com._1c.g5.v8.dt.core.platform.IDtProject;
import com._1c.g5.v8.dt.core.platform.IDtProjectManager;
import com._1c.g5.v8.dt.core.platform.IWorkspaceOrchestrator;
import com.ditrix.edt.mcp.server.tools.impl.CleanProjectTool.CleanCollection;
import com.ditrix.edt.mcp.server.tools.impl.CleanProjectTool.DependentReading;
import com.ditrix.edt.mcp.server.tools.impl.CleanProjectTool.RegisteredParent;
import com.ditrix.edt.mcp.server.tools.impl.CleanProjectTool.ProjectCleanInfo;
import com.ditrix.edt.mcp.server.tools.impl.CleanProjectTool.RestartScope;
import com.ditrix.edt.mcp.server.tools.impl.CleanProjectTool.RestartSupport;
import com.ditrix.edt.mcp.server.utils.BuildUtils.DerivedDataState;
import com.ditrix.edt.mcp.server.utils.CleanRestartEpoch;
import com.ditrix.edt.mcp.server.utils.CleanRestartTestJob;
import com.ditrix.edt.mcp.server.utils.ExtensionOriginUtils;
import com.ditrix.edt.mcp.server.utils.ExtensionOriginUtils.DeclaredBase;
import com.ditrix.edt.mcp.server.utils.ExtensionOriginUtils.DeclaredBaseProject;
import com.ditrix.edt.mcp.server.utils.LifecycleWaiter.ProjectRestartWaiter;
import com.ditrix.edt.mcp.server.utils.RestartJobFailureSignal;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Round 15 of PR #1113 (stand/work/1106/MODEL.md, section 10): I9 - an unknown reading never becomes a definite
 * value on its way to the verdict; I10 - success is decided only on a scope reading that a later reading, taken
 * after every read that can widen the scope, repeats unchanged.
 */
public class CleanProjectToolScopeFixedPointTest
{
    private static IDtProject dtProject(String name, IProject resource)
    {
        IDtProject dt = mock(IDtProject.class);
        when(dt.getName()).thenReturn(name);
        when(dt.getWorkspaceProject()).thenReturn(resource);
        return dt;
    }

    private static IProject resource(String name)
    {
        IProject project = mock(IProject.class);
        when(project.getName()).thenReturn(name);
        when(project.exists()).thenReturn(true);
        when(project.isOpen()).thenReturn(true);
        when(project.isAccessible()).thenReturn(true);
        return project;
    }

    // ---- I9: every reading P7 makes about a possible dependent ----------------------------------------------

    /** How the other project "Ext" is related to the cleaned target when every reading succeeds. */
    enum Relation
    {
        /** EDT's graph registers Ext under the target; its manifest already names another base. */
        GRAPH_NAMES_TARGET,
        /** Ext is not registered; its manifest declares the target. */
        MANIFEST_NAMES_TARGET;

        /** Whether P7 has to make this reading to decide about Ext. */
        boolean reads(Unreadable reading)
        {
            return switch (reading)
            {
                case FIND_PARENT, PARENT_NAME -> this == GRAPH_NAMES_TARGET;
                case NATURE, MANIFEST, MANIFEST_THROWS -> this == MANIFEST_NAMES_TARGET;
                default -> true;
            };
        }
    }

    /** One reading on the P7 path that fails (throws, or answers without the value it exists to give). */
    enum Unreadable
    {
        NONE, WORKSPACE, IS_OPEN, GET_DT_PROJECT, FIND_PARENT, PARENT_NAME, NATURE, MANIFEST, MANIFEST_THROWS,
        CONTEXT_STARTED
    }

    /**
     * Both sides for each relation: with every reading readable (or a failing one that its path never makes) a
     * running Ext passes and a stopped Ext is named; any reading on its path that fails names Ext as unknown (or
     * makes the whole scan unknown) - never "not a dependent", which would let a stopped dependent slip through as
     * success.
     */
    @Test
    public void everyUnreadableDependentReadingStaysUnknownUpToTheVerdict()
    {
        List<String> failures = new ArrayList<>();
        int cases = 0;
        for (Relation relation : Relation.values())
        {
            for (Unreadable unreadable : Unreadable.values())
            {
                for (boolean started : new boolean[] {true, false})
                {
                    cases++;
                    String label = relation + "/" + unreadable + "/started=" + started;
                    Map<String, Boolean> result;
                    try
                    {
                        result = p7(relation, unreadable, started);
                    }
                    catch (RuntimeException e)
                    {
                        failures.add(label + ": the scan must answer, not throw: " + e);
                        continue;
                    }
                    if (unreadable == Unreadable.NONE || !relation.reads(unreadable))
                    {
                        // A reading off this relation's path is never made, so its failure changes nothing.
                        Map<String, Boolean> expected = started ? Map.of() : Map.of("Ext", Boolean.FALSE);
                        if (!expected.equals(result))
                        {
                            failures.add(label + ": expected " + expected + ", got " + result);
                        }
                    }
                    else if (result != null && !(result.containsKey("Ext") && result.get("Ext") == null))
                    {
                        failures.add(label + ": an unreadable reading must stay unknown, got " + result);
                    }
                }
            }
        }
        assertEquals(Relation.values().length * Unreadable.values().length * 2, cases);
        assertTrue(String.join("\n", failures), failures.isEmpty());
    }

    /** No false refusal: a definite answer that Ext is NOT a dependent excludes it even while it is stopped. */
    @Test
    public void aDefiniteUnrelatedReadingStillExcludesAStoppedProject()
    {
        // The graph names another parent: the manifest (which would name the target) is not consulted.
        assertEquals(Map.of(), scan(true, "Elsewhere", new DeclaredBase(DeclaredBaseProject.DECLARED, "Target"),
            Unreadable.NONE, false));
        // Not registered and the manifest declares no base.
        assertEquals(Map.of(), scan(false, null, new DeclaredBase(DeclaredBaseProject.NONE, null),
            Unreadable.NONE, false));
        // Registered with no parent (a configuration project): the manifest decides.
        assertEquals(Map.of(), scan(true, null, new DeclaredBase(DeclaredBaseProject.DECLARED, "Elsewhere"),
            Unreadable.NONE, false));
    }

    private static Map<String, Boolean> p7(Relation relation, Unreadable unreadable, boolean started)
    {
        return relation == Relation.GRAPH_NAMES_TARGET
            ? scan(true, "Target", new DeclaredBase(DeclaredBaseProject.DECLARED, "Elsewhere"), unreadable, started)
            : scan(false, null, new DeclaredBase(DeclaredBaseProject.DECLARED, "Target"), unreadable, started);
    }

    private static Map<String, Boolean> scan(boolean registered, String graphParent, DeclaredBase manifest,
        Unreadable unreadable, boolean started)
    {
        IProject targetResource = resource("Target");
        IDtProject target = dtProject("Target", targetResource);
        IProject ext = resource("Ext");
        IDtProject extDt = dtProject("Ext", ext);
        if (unreadable == Unreadable.IS_OPEN)
        {
            when(ext.isOpen()).thenThrow(new IllegalStateException("resource tree locked"));
        }
        IDtProjectManager manager = mock(IDtProjectManager.class);
        if (unreadable == Unreadable.GET_DT_PROJECT)
        {
            when(manager.getDtProject(ext)).thenThrow(new IllegalStateException("graph rebuilding"));
        }
        else
        {
            when(manager.getDtProject(ext)).thenReturn(registered ? extDt : null);
        }
        IDtProject parent = graphParent == null ? null
            : graphParent.equals("Target") ? target : dtProject(graphParent, resource(graphParent));
        if (unreadable == Unreadable.FIND_PARENT)
        {
            when(manager.findParentProject(extDt)).thenThrow(new IllegalStateException("graph rebuilding"));
        }
        else if (unreadable == Unreadable.PARENT_NAME)
        {
            IDtProject unnamed = dtProject(null, null);
            when(manager.findParentProject(extDt)).thenReturn(unnamed);
        }
        else
        {
            when(manager.findParentProject(extDt)).thenReturn(parent);
        }
        IWorkspaceOrchestrator workspace = mock(IWorkspaceOrchestrator.class);
        if (unreadable == Unreadable.CONTEXT_STARTED)
        {
            when(workspace.isStarted(ext)).thenThrow(new IllegalStateException("context disposing"));
        }
        else
        {
            when(workspace.isStarted(ext)).thenReturn(started);
        }
        RestartSupport support = new RestartSupport(manager, workspace)
        {
            @Override IProject[] workspaceProjects()
            {
                if (unreadable == Unreadable.WORKSPACE)
                {
                    throw new IllegalStateException("workspace closing");
                }
                return new IProject[] {targetResource, ext};
            }

            @Override Boolean bmModelProject(IProject project)
            {
                if (unreadable == Unreadable.NATURE)
                {
                    throw new IllegalStateException("natures unreadable");
                }
                return Boolean.TRUE;
            }

            @Override ExtensionOriginUtils.DeclaredBase declaredBase(IProject project)
            {
                if (unreadable == Unreadable.MANIFEST_THROWS)
                {
                    throw new IllegalStateException("manifest locked");
                }
                return unreadable == Unreadable.MANIFEST ? new DeclaredBase(DeclaredBaseProject.UNREADABLE, null)
                    : manifest;
            }
        };
        RestartScope scope = new RestartScope();
        scope.targets.add(scope.watch(new ProjectCleanInfo(targetResource, target, "Target"), null));
        DependentReading reading = support.unstartedDependents(scope);
        return reading == null ? null : reading.unstarted();
    }

    // ---- I10: the scope a verdict rests on is a fixed point ---------------------------------------------------

    /** Where, after the restart was confirmed, something changes. */
    enum Change
    {
        /** Nothing changes: the healthy call. */
        NONE,
        /** A dependent of the target registers while the call waits for derived data. */
        DEPENDENT_DURING_DERIVED_DATA,
        /** A dependent registers - already running - while the P7 scan runs (round-15 ASyk5). */
        DEPENDENT_DURING_P7_SCAN,
        /** A dependent registers while the scope is read again after the scan. */
        DEPENDENT_DURING_FENCE_READ
    }

    /**
     * A dependent that joins after the restart was confirmed - at any point before the verdict - is read as part
     * of the scope; it carries no restart evidence of this call, so the call is not success and names it. With no
     * change the same call succeeds.
     */
    @Test
    public void aDependentJoiningBeforeTheVerdictIsVerifiedWhereverItAppears()
    {
        List<String> failures = new ArrayList<>();
        for (Change change : Change.values())
        {
            Stand stand = new Stand(change);
            JsonObject result = stand.run();
            boolean success = result.get("success").getAsBoolean();
            if (change == Change.NONE)
            {
                if (!success)
                {
                    failures.add(change + ": a stable scope must succeed: " + result);
                }
                continue;
            }
            if (success)
            {
                failures.add(change + ": a dependent that joined before the verdict was never verified: " + result);
                continue;
            }
            if (!"lifecycleRestart".equals(result.get("phase").getAsString())
                || !result.getAsJsonArray("notRestarted").toString().contains("\"Late\""))
            {
                failures.add(change + ": the late dependent must be named unconfirmed: " + result);
            }
        }
        assertTrue(String.join("\n", failures), failures.isEmpty());
    }

    /**
     * A confirmed context that restarts while the P7 scan runs invalidates the derived-data answer of the earlier
     * generation: derived data is measured again for the new generation, and only its answer decides.
     */
    @Test
    public void aContextThatRestartsDuringTheScanHasItsDerivedDataFencedAgain()
    {
        Stand computed = new Stand(Change.NONE);
        computed.bumpGenerationOnScans = 1;
        JsonObject result = computed.run();
        assertTrue(result.toString(), result.get("success").getAsBoolean());
        assertEquals("derived data is measured once per confirmed generation", 2, computed.derivedDataCalls.get());

        Stand pending = new Stand(Change.NONE);
        pending.bumpGenerationOnScans = 1;
        pending.derivedAnswers = List.of(DerivedDataState.COMPUTED, DerivedDataState.PENDING);
        result = pending.run();
        assertFalse(result.toString(), result.get("success").getAsBoolean());
        assertEquals(result.toString(), "derivedData", result.get("phase").getAsString());
        assertEquals("{\"Target\":\"PENDING\"}", result.getAsJsonObject("derivedData").toString());
    }

    /** A scope that keeps changing never settles within the bounded rounds: unknown, never success. */
    @Test
    public void aScopeThatNeverSettlesIsNotSuccess()
    {
        Stand stand = new Stand(Change.NONE);
        stand.bumpGenerationOnScans = Integer.MAX_VALUE;
        JsonObject result = stand.run();
        assertFalse(result.toString(), result.get("success").getAsBoolean());
        assertEquals("lifecycleRestart", result.get("phase").getAsString());
        assertEquals("[\"Target\"]", result.getAsJsonArray("notRestarted").toString());
    }

    /** The workspace can change before it has a graph entry: P7 must be repeated as part of the fence. */
    @Test
    public void anOpeningOrNewUnregisteredDependentIsCheckedByTheFence()
    {
        for (boolean initiallyPresent : new boolean[] {true, false})
        {
            for (boolean started : new boolean[] {true, false})
            {
                Stand stand = new Stand(Change.NONE);
                stand.candidateMode = true;
                stand.candidatePresent = initiallyPresent;
                stand.candidateStarted = started;
                stand.onFence = () -> {
                    stand.candidatePresent = true;
                    stand.candidateOpen = true;
                };
                JsonObject result = stand.run();
                assertEquals(result.toString(), started, result.get("success").getAsBoolean());
                if (!started)
                {
                    assertEquals("lifecycleRestart", result.get("phase").getAsString());
                    assertEquals("[\"Candidate\"]", result.getAsJsonArray("notRestarted").toString());
                }
                else
                {
                    assertTrue("a changed candidate reading must settle before success", stand.scans >= 4);
                }
            }
        }
    }

    /** Registration is part of the candidate reading even if its effective parent did not change. */
    @Test
    public void registrationAndParentChangesAlsoInvalidateTheCandidateReading()
    {
        for (boolean becomesDependent : new boolean[] {true, false})
        {
            Stand stand = new Stand(Change.NONE);
            stand.candidateMode = true;
            stand.candidateOpen = true;
            stand.candidateRegistered = true;
            stand.candidateParent = becomesDependent ? "Elsewhere" : "Target";
            stand.candidateStarted = !becomesDependent;
            stand.onFence = () -> {
                stand.candidateRegistered = false;
                stand.candidateParent = null;
            };
            JsonObject result = stand.run();
            assertEquals(result.toString(), !becomesDependent, result.get("success").getAsBoolean());
            if (becomesDependent)
            {
                assertEquals("[\"Candidate\"]", result.getAsJsonArray("notRestarted").toString());
            }
            else
            {
                assertTrue("a registration change requires another complete reading", stand.scans >= 4);
            }
        }
    }

    /** Stable closed and definitely unrelated projects remain outside the lifecycle obligation. */
    @Test
    public void aStableClosedOrUnrelatedCandidateDoesNotRefuseAHealthyClean()
    {
        for (boolean open : new boolean[] {true, false})
        {
            Stand stand = new Stand(Change.NONE);
            stand.candidateMode = true;
            stand.candidateOpen = open;
            stand.candidateRegistered = true;
            stand.candidateParent = "Elsewhere";
            JsonObject result = stand.run();
            assertTrue(result.toString(), result.get("success").getAsBoolean());
            assertEquals("two complete candidate readings suffice when stable", 2, stand.scans);
        }
    }

    /** I8: a project that every scan definitely excludes cannot prevent convergence by changing foreign parents. */
    @Test
    public void unrelatedGraphChurnCannotRefuseTheClean()
    {
        Stand stand = new Stand(Change.NONE);
        stand.candidateMode = true;
        stand.candidateOpen = true;
        stand.changingForeignParent = true;
        JsonObject result = stand.run();
        assertTrue(result.toString(), result.get("success").getAsBoolean());
        assertEquals(2, stand.scans);
    }

    /** Persistent changes of an applicable candidate exhaust the bounded rounds, never yield success. */
    @Test
    public void candidateRegistrationThatNeverSettlesIsNotSuccess()
    {
        Stand stand = new Stand(Change.NONE);
        stand.candidateMode = true;
        stand.candidateOpen = true;
        stand.candidateStarted = true;
        stand.changingRegistration = true;
        JsonObject result = stand.run();
        assertFalse(result.toString(), result.get("success").getAsBoolean());
        assertEquals("lifecycleRestart", result.get("phase").getAsString());
        assertTrue(result.get("cleanBuildCompleted").getAsBoolean());
        assertEquals(1, result.get("projectsCleaned").getAsInt());
        assertEquals("[\"Target\"]", result.getAsJsonArray("projects").toString());
        assertEquals("three bounded rounds", 6, stand.scans);
    }

    /** The initial graph read is no more definite than later ones: an unnamed dependent cannot be a scope key. */
    @Test(expected = IllegalStateException.class)
    public void anUnnamedInitialDependentIsNotAConfirmedScopeEntry()
    {
        IProject resource = resource("Target");
        IDtProject target = dtProject("Target", resource);
        CleanProjectTool.registerRestartWaiters(List.of(new ProjectCleanInfo(resource, target, "Target")),
            any -> List.of(dtProject(null, null)), any -> null);
    }

    /** One target whose own restart is proven; the change under test happens at a chosen point afterwards. */
    private static final class Stand extends RestartSupport
    {
        final RestartJobFailureSignal failure = mock(RestartJobFailureSignal.class);
        final IProject targetResource = resource("Target");
        final IDtProject target = dtProject("Target", targetResource);
        final IDtProject late = dtProject("Late", resource("Late"));
        final AtomicLong targetGeneration = new AtomicLong();
        final AtomicInteger derivedDataCalls = new AtomicInteger();
        final Change change;
        boolean candidateMode;
        final IProject candidate = resource("Candidate");
        boolean candidatePresent = true;
        boolean candidateOpen;
        boolean candidateRegistered;
        boolean changingForeignParent;
        boolean changingRegistration;
        String candidateParent;
        boolean candidateStarted;
        Runnable onFence = () -> {};
        boolean fenceChanged;
        volatile boolean lateRegistered;
        volatile boolean scanned;
        int scans;
        int bumpGenerationOnScans;
        List<DerivedDataState> derivedAnswers = List.of(DerivedDataState.COMPUTED);

        Stand(Change change)
        {
            super(null, null);
            this.change = change;
            when(failure.hasFailed()).thenReturn(false);
            when(candidate.isOpen()).thenAnswer(call -> candidateOpen);
        }

        @Override RestartJobFailureSignal watchFailures(RestartScope scope)
        {
            return failure;
        }

        @Override CleanRestartEpoch beginClean(ProjectCleanInfo info, RestartJobFailureSignal signal)
        {
            return CleanRestartTestJob.receipt(info.name, false, List.of(info.name), List.of());
        }

        @Override ProjectRestartWaiter prepare(IDtProject project)
        {
            ProjectRestartWaiter waiter = mock(ProjectRestartWaiter.class);
            when(waiter.awaitUntil(anyLong(), any(), any())).thenReturn(true);
            when(waiter.lifecycleEvents()).thenAnswer(call -> project == target ? targetGeneration.get() : 0L);
            return waiter;
        }

        @Override long restartQuietMs()
        {
            return 10;
        }

        @Override Collection<String> queuedNames()
        {
            return List.of();
        }

        @Override Boolean contextStarted(ProjectCleanInfo info)
        {
            return info.project == candidate ? candidateStarted : Boolean.TRUE;
        }

        @Override boolean graphAvailable() { return candidateMode; }

        @Override IProject[] workspaceProjects()
        {
            return candidatePresent ? new IProject[] {targetResource, candidate} : new IProject[] {targetResource};
        }

        @Override RegisteredParent registeredParent(IProject project)
        {
            if (changingRegistration)
            {
                return new RegisteredParent(scans % 2 == 0, scans % 2 == 0 ? "Target" : null);
            }
            return changingForeignParent ? new RegisteredParent(true, "Elsewhere" + scans)
                : new RegisteredParent(candidateRegistered, candidateParent);
        }

        @Override Boolean bmModelProject(IProject project) { return Boolean.TRUE; }

        @Override DeclaredBase declaredBase(IProject project)
        {
            return new DeclaredBase(DeclaredBaseProject.DECLARED, "Target");
        }

        @Override List<ProjectCleanInfo> currentDependents(RestartScope scope)
        {
            if (scanned && !fenceChanged)
            {
                fenceChanged = true;
                onFence.run();
            }
            if (change == Change.DEPENDENT_DURING_FENCE_READ && scanned)
            {
                lateRegistered = true;
            }
            if (!lateRegistered)
            {
                return List.of();
            }
            scope.restartedBy.put("Target", Set.of("Late"));
            return List.of(new ProjectCleanInfo(late.getWorkspaceProject(), late, "Late"));
        }

        @Override DerivedDataState awaitDerivedData(IProject project, long timeoutMs)
        {
            int call = derivedDataCalls.getAndIncrement();
            if (change == Change.DEPENDENT_DURING_DERIVED_DATA)
            {
                lateRegistered = true;
            }
            return derivedAnswers.get(Math.min(call, derivedAnswers.size() - 1));
        }

        @Override DependentReading unstartedDependents(RestartScope scope)
        {
            DependentReading result = super.unstartedDependents(scope);
            if (change == Change.DEPENDENT_DURING_P7_SCAN)
            {
                lateRegistered = true; // registered after the scan enumerated it as running and unrelated
            }
            if (scans++ < bumpGenerationOnScans)
            {
                targetGeneration.incrementAndGet(); // the target's context restarted meanwhile
            }
            scanned = true;
            return result;
        }

        JsonObject run()
        {
            CleanCollection collection = new CleanCollection();
            collection.projectsToClean.add(new ProjectCleanInfo(targetResource, target, "Target"));
            collection.projectNamesList.add("Target");
            return JsonParser.parseString(CleanProjectTool.runCleanLifecycle(collection, 5_000, 0,
                (info, monitor) -> {}, this)).getAsJsonObject();
        }
    }
}
