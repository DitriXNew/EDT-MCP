// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com.ditrix.edt.mcp.server.host.HostKind;
import com.ditrix.edt.mcp.server.utils.BoundedJob;
import com.ditrix.edt.mcp.server.utils.BuildUtils.DiskExportState;
import com.ditrix.edt.mcp.server.utils.WriteExportBarrier;
import com.ditrix.edt.mcp.server.utils.WriteScope;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** The caller-side bounds of action='update': the pre-merge export precondition and the bounded hand-off. */
public class AdoptMetadataObjectToolUpdateTest
{
    private static final Map<String, String> UPDATE = Map.of("projectName", "Base", //$NON-NLS-1$ //$NON-NLS-2$
        "fqn", "Catalog.Goods.Form.ItemForm", "action", "update"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$

    private String previousApplication;

    @Before
    public void headless()
    {
        previousApplication = System.getProperty("eclipse.application"); //$NON-NLS-1$
        System.setProperty("eclipse.application", HostKind.APPLICATION_ID); //$NON-NLS-1$
    }

    @After
    public void restore()
    {
        if (previousApplication == null) System.clearProperty("eclipse.application"); //$NON-NLS-1$
        else System.setProperty("eclipse.application", previousApplication); //$NON-NLS-1$
    }

    @Test
    public void testAnUnobservableExportRefusesTheUpdateBeforeEdtIsCalled()
    {
        ProbedTool tool = new ProbedTool(DiskExportState.UNOBSERVABLE);

        JsonObject answer = json(tool.execute(UPDATE));

        assertTrue(answer.toString(), answer.get("error").getAsString() //$NON-NLS-1$
            .contains("it could not be confirmed that extension 'Base.ext' has written its earlier changes to disk")); //$NON-NLS-1$
        assertEquals("EDT's update is never reached", 0, tool.updates.get()); //$NON-NLS-1$
        assertEquals(List.of("Base.ext"), tool.probed); //$NON-NLS-1$
    }

    @Test
    public void testOnlyADrainedExportLetsTheUpdateRun()
    {
        ProbedTool pending = new ProbedTool(DiskExportState.PENDING);
        assertTrue(json(pending.execute(UPDATE)).get("error").getAsString() //$NON-NLS-1$
            .contains("extension 'Base.ext' is still writing earlier changes to disk")); //$NON-NLS-1$
        assertEquals(0, pending.updates.get());

        ProbedTool drained = new ProbedTool(DiskExportState.DRAINED);
        assertNull(drained.beforeUiThreadOrError(UPDATE));
        drained.execute(UPDATE);
        assertEquals(1, drained.updates.get());
    }

    @Test
    public void testOnlyAnUpdateWaitsForTheExportAndIsBounded()
    {
        ProbedTool tool = new ProbedTool(DiskExportState.UNOBSERVABLE);
        Map<String, String> status = Map.of("projectName", "Base", "fqn", "Catalog.Goods.Form.ItemForm", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "action", "status"); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(tool.beforeUiThreadOrError(status));
        assertEquals(List.of(), tool.probed);
        assertEquals(AdoptMetadataObjectTool.UPDATE_BOUND_MS, new AdoptMetadataObjectTool().uiThreadBoundMs(UPDATE));
        assertEquals(0L, new AdoptMetadataObjectTool().uiThreadBoundMs(status));
        assertEquals(0L, new AdoptMetadataObjectTool().uiThreadBoundMs(Map.of()));
    }

    @Test
    public void testAnUpdateThatEnteredEdtAndOutlivedTheBoundAnswersWithAnUnknownOutcome()
    {
        // Entry is observed first, then the bounded hand-off's TIMED_OUT outcome is fed in: no real-time budget.
        BoundedJob.CallEvidence call = new BoundedJob.CallEvidence();
        assertTrue(call.enter());

        JsonObject answer = json(new ProbedTool(DiskExportState.DRAINED).boundedAnswer(
            BoundedJob.Outcome.TIMED_OUT, call));

        assertTrue(answer.toString(), answer.get("error").getAsString() //$NON-NLS-1$
            .contains("The EDT operation 'adopt_metadata_object update' did not finish within 45 s")); //$NON-NLS-1$
        assertTrue(answer.toString(), answer.get("mutationOutcomeUnknown").getAsBoolean()); //$NON-NLS-1$
    }

    @Test
    public void testAnUpdateTheBoundCaughtBeforeEntryIsANotStartedRefusal()
    {
        BoundedJob.CallEvidence call = new BoundedJob.CallEvidence();

        JsonObject answer = json(new ProbedTool(DiskExportState.DRAINED).boundedAnswer(
            BoundedJob.Outcome.TIMED_OUT_BEFORE_START, call));

        assertTrue(answer.toString(), !answer.has("mutationOutcomeUnknown")); //$NON-NLS-1$
        assertTrue("a call never entered stays out of EDT", call.isRevoked()); //$NON-NLS-1$
    }

    private static JsonObject json(String text)
    {
        return JsonParser.parseString(text).getAsJsonObject();
    }

    /** The tool with its extension and export probe stubbed and EDT's update replaced by a counter. */
    private static class ProbedTool extends AdoptMetadataObjectTool
    {
        final AtomicInteger updates = new AtomicInteger();
        final List<String> probed = new java.util.concurrent.CopyOnWriteArrayList<>();
        private final DiskExportState state;

        ProbedTool(DiskExportState state)
        {
            this.state = state;
        }

        @Override
        String extensionToSettle(Map<String, String> params)
        {
            return "Base.ext"; //$NON-NLS-1$
        }

        @Override
        WriteExportBarrier.Environment exportProbe()
        {
            return (projectName, timeoutMs) -> {
                probed.add(projectName);
                return state;
            };
        }

        /** What the bounded hand-off answers for {@code outcome} of an update. */
        String boundedAnswer(BoundedJob.Outcome outcome, BoundedJob.CallEvidence call)
        {
            return boundedOutcomeError(UPDATE, UPDATE_BOUND_MS, outcome, new WriteScope(), call);
        }

        @Override
        protected List<String> lifecycleGatedProjects(Map<String, String> params)
        {
            return List.of();
        }

        @Override
        protected String executeOnUiThread(Map<String, String> params) throws Exception
        {
            updates.incrementAndGet();
            return "{\"success\":true}"; //$NON-NLS-1$
        }

        @Override
        protected String awaitDiskExport(Map<String, String> params, String result,
            com.ditrix.edt.mcp.server.utils.WriteScope scope)
        {
            return result;
        }
    }
}
