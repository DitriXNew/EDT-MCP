/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import org.eclipse.core.resources.IProject;
import org.junit.Test;

import com._1c.g5.v8.dt.core.platform.IDtProject;
import com.ditrix.edt.mcp.server.tools.impl.CleanProjectTool.CleanCollection;
import com.ditrix.edt.mcp.server.tools.impl.CleanProjectTool.ProjectCleanInfo;
import com.ditrix.edt.mcp.server.tools.impl.CleanProjectTool.RestartScope;
import com.ditrix.edt.mcp.server.tools.impl.CleanProjectTool.RestartSupport;
import com.ditrix.edt.mcp.server.utils.BmActivityReader;
import com.ditrix.edt.mcp.server.utils.FakeBmGate;
import com.ditrix.edt.mcp.server.utils.FamilyStand;
import com.ditrix.edt.mcp.server.utils.LifecycleWaiter.ProjectRestartWaiter;
import com.ditrix.edt.mcp.server.utils.RestartJobFailureSignal;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * #1106 PR-B: the family admission is applied before the first mutation - the clean action (refresh + CLEAN_BUILD)
 * is never called while a project of the target's configuration is busy, and the answer is "did not start".
 */
public class CleanProjectToolFamilyPreflightTest
{
    /** A restart platform that is idle and never blocks: what is under test is the admission. */
    private static RestartSupport idle()
    {
        return new RestartSupport(null, null)
        {
            @Override Boolean scopePending(RestartScope scope) { return Boolean.FALSE; }
            @Override ProjectRestartWaiter prepare(IDtProject project) { return mock(ProjectRestartWaiter.class); }
            @Override RestartJobFailureSignal watchFailures(RestartScope scope)
            {
                return mock(RestartJobFailureSignal.class);
            }
            @Override boolean awaitRestarts(RestartScope scope, long timeoutMs) { return true; }
        };
    }

    private static CleanCollection collection(FamilyStand stand, String... names)
    {
        CleanCollection collection = new CleanCollection();
        for (String name : names)
        {
            collection.projectsToClean.add(new ProjectCleanInfo(stand.node(name).project,
                stand.node(name).dtProject, name));
            collection.projectNamesList.add(name);
        }
        return collection;
    }

    private static JsonObject run(CleanCollection collection, AtomicInteger cleans,
        Function<List<ProjectCleanInfo>, String> admission)
    {
        // Generous budgets: the lifecycle (mock creation, class loading inside the OSGi runtime) shares them with the
        // admission, and a cold first test took over 300 ms there. Nothing here waits, so they are never spent.
        return JsonParser.parseString(CleanProjectTool.runCleanLifecycle(collection, 5_000, 60_000,
            (info, monitor) -> cleans.incrementAndGet(), idle(), admission)).getAsJsonObject();
    }

    private static void assertNotStarted(JsonObject result, String busy)
    {
        assertFalse(result.toString(), result.get("success").getAsBoolean());
        String error = result.get("error").getAsString();
        assertTrue(error, error.startsWith("EDT did not start the clean build: "));
        assertTrue(error, error.contains("Nothing ran."));
        assertTrue(error, error.contains("'" + busy + "'"));
        assertEquals("[\"" + busy + "\"]", result.getAsJsonArray("busyProjects").toString());
        assertFalse("a refusal before the clean is never an unknown mutation", result.has("mutationOutcomeUnknown"));
    }

    @Test public void aBusySiblingAtTheStartNeverReachesTheCleanAction()
    {
        FamilyStand stand = FamilyStand.twoConfigurations();
        stand.node("B").building();
        AtomicInteger cleans = new AtomicInteger();
        JsonObject result = run(collection(stand, "A"), cleans,
            targets -> CleanProjectTool.familyAdmission(targets, stand));
        assertNotStarted(result, "B");
        assertEquals("no refresh, no CLEAN_BUILD", 0, cleans.get());
    }

    @Test public void theRefusalCarriesTheGateHintOnlyWhileAServiceOperationWaits()
    {
        FamilyStand stand = FamilyStand.twoConfigurations();
        stand.node("B").building();
        try
        {
            BmActivityReader.overrideHintPlatformForTests(() -> FakeBmGate.platform(1, false, 1));
            String hinted = CleanProjectTool.familyAdmission(collection(stand, "A").projectsToClean, stand);
            assertTrue(hinted, hinted.contains("BM platform: 1 active transaction, 1 service operation waiting"));
            assertTrue(hinted, hinted.contains("get_bm_activity"));
            BmActivityReader.overrideHintPlatformForTests(() -> FakeBmGate.platform(1, false, 0));
            String quiet = CleanProjectTool.familyAdmission(collection(stand, "A").projectsToClean, stand);
            assertFalse(quiet, quiet.contains("BM platform"));
        }
        finally
        {
            BmActivityReader.overrideHintPlatformForTests(null);
        }
    }

    @Test public void aSiblingThatStartsBuildingAfterTheSnapshotIsCaughtRightBeforeTheClean()
    {
        FamilyStand stand = FamilyStand.twoConfigurations();
        CleanCollection collection = collection(stand, "A");
        assertNull("snapshot: the family is idle", CleanProjectTool.familyAdmission(collection.projectsToClean, stand));
        stand.node("B").building();
        AtomicInteger cleans = new AtomicInteger();
        assertNotStarted(run(collection, cleans, targets -> CleanProjectTool.familyAdmission(targets, stand)), "B");
        assertEquals(0, cleans.get());
    }

    @Test public void aDependencyThatChangesBetweenSnapshotAndStartIsReadAgain()
    {
        FamilyStand stand = FamilyStand.twoConfigurations();
        stand.node("C").building();
        CleanCollection collection = collection(stand, "A");
        assertNull("snapshot: busy C belongs to Other", CleanProjectTool.familyAdmission(collection.projectsToClean,
            stand));
        stand.node("C").extensionOf("Base");
        AtomicInteger cleans = new AtomicInteger();
        assertNotStarted(run(collection, cleans, targets -> CleanProjectTool.familyAdmission(targets, stand)), "C");
        assertEquals(0, cleans.get());
    }

    @Test public void cleanAllIsCheckedWholeBeforeItsFirstMutation()
    {
        FamilyStand stand = FamilyStand.twoConfigurations();
        stand.node("C").building();
        List<List<String>> asked = new ArrayList<>();
        AtomicInteger cleans = new AtomicInteger();
        JsonObject result = run(collection(stand, "Base", "A", "B", "Other", "C"), cleans, targets -> {
            asked.add(targets.stream().map(info -> info.name).toList());
            return CleanProjectTool.familyAdmission(targets, stand);
        });
        assertNotStarted(result, "C");
        assertEquals("nothing of the clean-all was cleaned", 0, cleans.get());
        assertEquals(List.of(List.of("Base", "A", "B", "Other", "C")), asked);
    }

    @Test public void anIdleFamilyOrABusyUnrelatedProjectLetsTheCleanRun()
    {
        FamilyStand stand = FamilyStand.twoConfigurations();
        stand.node("C").building();
        AtomicInteger asked = new AtomicInteger();
        AtomicInteger cleans = new AtomicInteger();
        run(collection(stand, "A"), cleans, targets -> {
            asked.incrementAndGet();
            return CleanProjectTool.familyAdmission(targets, stand);
        });
        assertEquals(1, cleans.get());
        assertEquals("checked right before the first CLEAN_BUILD only", 1, asked.get());
    }

    @Test public void aStrandedTargetIsCleanedThroughTheLifecycleNotRefused()
    {
        FamilyStand stand = FamilyStand.twoConfigurations();
        stand.node("A").building().started = Boolean.FALSE; // derived data not ready, context reported stopped
        AtomicInteger cleans = new AtomicInteger();
        JsonObject result = run(collection(stand, "A"), cleans,
            targets -> CleanProjectTool.familyAdmission(targets, stand));
        assertEquals(result.toString(), 1, cleans.get());
    }

    @Test public void anAdmissionThatCannotBeReadIsARefusal()
    {
        FamilyStand stand = FamilyStand.twoConfigurations();
        CleanCollection collection = collection(stand, "A");
        FamilyStand broken = breaker();
        String refusal = CleanProjectTool.familyAdmission(collection.projectsToClean, broken);
        assertNotNull(refusal);
        JsonObject result = JsonParser.parseString(refusal).getAsJsonObject();
        assertFalse(result.get("success").getAsBoolean());
        assertTrue(refusal, result.get("error").getAsString().startsWith("EDT did not start the clean build: "));

        AtomicInteger cleans = new AtomicInteger();
        run(collection, cleans, targets -> CleanProjectTool.familyAdmission(targets, broken));
        assertEquals(0, cleans.get());
    }

    /** A workspace whose project list holds an entry that throws when asked for its name. */
    private static FamilyStand breaker()
    {
        return new FamilyStand()
        {
            @Override
            public IProject[] workspaceProjects()
            {
                IProject broken = mock(IProject.class);
                when(broken.getName()).thenThrow(new IllegalStateException("workspace closing"));
                return new IProject[] { broken };
            }
        };
    }
}
