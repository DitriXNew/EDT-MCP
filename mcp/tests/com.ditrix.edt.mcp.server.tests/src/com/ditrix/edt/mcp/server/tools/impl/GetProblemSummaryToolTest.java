/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import com.ditrix.edt.mcp.server.ActivatorSwap;
import com.ditrix.edt.mcp.server.tools.problems.ProblemFields;
import com.ditrix.edt.mcp.server.protocol.ToolResult;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.junit.Test;

import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.bm.integration.IBmTask;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.validation.marker.Marker;
import com._1c.g5.v8.dt.validation.marker.MarkerSeverity;
import com.ditrix.edt.mcp.server.tools.IMcpTool.ResponseType;
import com.ditrix.edt.mcp.server.tools.impl.GetProblemSummaryTool.GroupBy;
import com.ditrix.edt.mcp.server.tools.impl.GetProblemSummaryTool.SummaryRow;
import com.ditrix.edt.mcp.server.utils.MarkerIndexFixture;
import com.ditrix.edt.mcp.server.utils.MarkerRows;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Tests for {@link GetProblemSummaryTool}.
 * <p>
 * {@code projectName} is optional (absent = all projects) and {@code execute()}
 * goes straight to {@code Activator.getDefault().getMarkerManager()} (the EDT
 * boundary), so there is no argument-validation branch reachable before live
 * access — {@code execute()} is intentionally NOT called here. The headless
 * surface is the static contract (note: the tool uses the {@code IMcpTool}
 * default MARKDOWN response type) plus the pure {@code sumDisplayedSeverities}
 * grouping helper; the rendered summary is covered by the E2E suite.
 */
public class GetProblemSummaryToolTest
{
    @Test
    public void testName()
    {
        assertEquals("get_problem_summary", new GetProblemSummaryTool().getName()); //$NON-NLS-1$
    }

    @Test
    public void testNameConstant()
    {
        assertEquals(GetProblemSummaryTool.NAME, new GetProblemSummaryTool().getName());
    }

    @Test
    public void testResponseTypeMarkdown()
    {
        assertEquals(ResponseType.MARKDOWN, new GetProblemSummaryTool().getResponseType());
    }

    @Test
    public void testDescriptionNotEmpty()
    {
        String desc = new GetProblemSummaryTool().getDescription();
        assertNotNull(desc);
        assertTrue(desc.length() > 0);
    }

    @Test
    public void testDescriptionNamesSeveritiesAndSteersToDetailTool()
    {
        // The description advertises the severity vocabulary it groups by, and steers callers
        // wanting per-marker detail to get_project_errors (this tool is totals-only).
        assertTrue("description must mention ERRORS", new GetProblemSummaryTool().getGuide().contains("ERRORS")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("description must mention BLOCKER", new GetProblemSummaryTool().getGuide().contains("BLOCKER")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("description must mention TRIVIAL", new GetProblemSummaryTool().getGuide().contains("TRIVIAL")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("description must steer to get_project_errors for detail", //$NON-NLS-1$
            new GetProblemSummaryTool().getGuide().contains("get_project_errors")); //$NON-NLS-1$
    }

    @Test
    public void testSchemaDeclaresParameters()
    {
        String schema = new GetProblemSummaryTool().getInputSchema();
        assertNotNull(schema);
        assertTrue(schema.contains("\"projectName\"")); //$NON-NLS-1$
    }

    @Test
    public void testProjectNameIsOptionalNotRequired()
    {
        // projectName is optional (absent = all projects); it must NOT appear in the required array.
        String schema = new GetProblemSummaryTool().getInputSchema();
        int requiredIdx = schema.indexOf("\"required\""); //$NON-NLS-1$
        if (requiredIdx >= 0)
        {
            int open = schema.indexOf('[', requiredIdx);
            int close = schema.indexOf(']', open);
            if (open >= 0 && close > open)
            {
                String requiredBlock = schema.substring(open, close + 1);
                assertTrue("projectName must NOT be required", //$NON-NLS-1$
                    !requiredBlock.contains("\"projectName\"")); //$NON-NLS-1$
            }
        }
    }

    // ========== sumDisplayedSeverities (pure) ==========

    @Test
    public void testSumDisplayedSeveritiesSumsSixColumns()
    {
        Map<MarkerSeverity, Integer> counts = new EnumMap<>(MarkerSeverity.class);
        counts.put(MarkerSeverity.ERRORS, 1);
        counts.put(MarkerSeverity.BLOCKER, 2);
        counts.put(MarkerSeverity.CRITICAL, 3);
        counts.put(MarkerSeverity.MAJOR, 4);
        counts.put(MarkerSeverity.MINOR, 5);
        counts.put(MarkerSeverity.TRIVIAL, 6);
        assertEquals(21, GetProblemSummaryTool.sumDisplayedSeverities(counts));
    }

    @Test
    public void testSumDisplayedSeveritiesExcludesNone()
    {
        // The per-project Total must equal the sum of the six displayed columns; NONE markers
        // (which have no column) must not inflate it. This is the A18 regression guard.
        Map<MarkerSeverity, Integer> counts = new EnumMap<>(MarkerSeverity.class);
        counts.put(MarkerSeverity.ERRORS, 2);
        counts.put(MarkerSeverity.MINOR, 3);
        counts.put(MarkerSeverity.NONE, 100);
        assertEquals(5, GetProblemSummaryTool.sumDisplayedSeverities(counts));
    }

    @Test
    public void testSumDisplayedSeveritiesMissingKeysAndNull()
    {
        assertEquals(0, GetProblemSummaryTool.sumDisplayedSeverities(new EnumMap<>(MarkerSeverity.class)));
        assertEquals(0, GetProblemSummaryTool.sumDisplayedSeverities(null));
    }

    @Test
    public void testSumDisplayedSeveritiesEachColumnContributesIndependently()
    {
        // Each of the six displayed severities must be counted; a per-column probe guards
        // against a future edit dropping one column from the sum.
        MarkerSeverity[] displayed = {
            MarkerSeverity.ERRORS, MarkerSeverity.BLOCKER, MarkerSeverity.CRITICAL,
            MarkerSeverity.MAJOR, MarkerSeverity.MINOR, MarkerSeverity.TRIVIAL };
        for (MarkerSeverity sev : displayed)
        {
            Map<MarkerSeverity, Integer> counts = new EnumMap<>(MarkerSeverity.class);
            counts.put(sev, 7);
            assertEquals("column " + sev.name() + " must contribute to the total", //$NON-NLS-1$ //$NON-NLS-2$
                7, GetProblemSummaryTool.sumDisplayedSeverities(counts));
        }
    }

    @Test
    public void testSumDisplayedSeveritiesIgnoresOnlyNoneEntry()
    {
        // A map carrying ONLY a NONE count (no displayed column) sums to zero: NONE has no column.
        Map<MarkerSeverity, Integer> counts = new EnumMap<>(MarkerSeverity.class);
        counts.put(MarkerSeverity.NONE, 42);
        assertEquals(0, GetProblemSummaryTool.sumDisplayedSeverities(counts));
    }

    // ========== groupBy / top / severity / checkId / modules ==========

    @Test
    public void testSchemaDeclaresGroupByTopSeverityCheckIdAndModules()
    {
        JsonObject props = JsonParser.parseString(new GetProblemSummaryTool().getInputSchema())
            .getAsJsonObject().getAsJsonObject("properties"); //$NON-NLS-1$
        JsonArray groupBy = props.getAsJsonObject("groupBy").getAsJsonArray("enum"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("[\"check\",\"module\",\"object\"]", groupBy.toString()); //$NON-NLS-1$
        assertEquals("integer", props.getAsJsonObject("top").get("type").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        JsonArray severity = props.getAsJsonObject("severity").getAsJsonArray("enum"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(ProblemFields.SEVERITY_VALUES.size(), severity.size());
        assertEquals("string", props.getAsJsonObject("checkId").get("type").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals("array", props.getAsJsonObject("modules").get("type").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertFalse(props.has("modulePaths")); //$NON-NLS-1$
    }

    @Test
    public void testDescriptionSaysItGroupsByCheckModuleOrObject()
    {
        String desc = new GetProblemSummaryTool().getDescription();
        assertTrue(desc, desc.contains("check, module or object")); //$NON-NLS-1$
    }

    @Test
    public void testOnlyTheNewArgumentsSwitchToTheAggregatingPath()
    {
        // With none of them the legacy path (byte-identical output) must stay in charge.
        assertFalse(GetProblemSummaryTool.hasAggregationArguments(params()));
        assertFalse(GetProblemSummaryTool.hasAggregationArguments(params("projectName", "P"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(GetProblemSummaryTool.hasAggregationArguments(params("severity", " ", "modules", "[]"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertTrue(GetProblemSummaryTool.hasAggregationArguments(params("groupBy", "check"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(GetProblemSummaryTool.hasAggregationArguments(params("severity", "MAJOR"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(GetProblemSummaryTool.hasAggregationArguments(params("checkId", "ql-"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(GetProblemSummaryTool.hasAggregationArguments(
            params("modules", "[{\"fqn\":\"CommonModule.A\"}]"))); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testTopWithoutGroupByIsRefused()
    {
        String result = new GetProblemSummaryTool().execute(params("top", "5")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(result, result.contains("\"success\":false")); //$NON-NLS-1$
        assertTrue("the refusal names the missing parameter: " + result, result.contains("groupBy")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testOutOfSetSeverityIsRefusedNotWidened()
    {
        String result = new GetProblemSummaryTool().execute(params("severity", "HUGE")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(result, result.contains("\"success\":false")); //$NON-NLS-1$
        assertTrue(result, result.contains("HUGE")); //$NON-NLS-1$
        assertTrue(result, result.contains("ERRORS, BLOCKER, CRITICAL, MAJOR, MINOR, TRIVIAL, NONE")); //$NON-NLS-1$
    }

    @Test
    public void testUnknownGroupByIsRefusedNamingTheValues()
    {
        String result = new GetProblemSummaryTool().execute(params("groupBy", "severity")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(result, result.contains("\"success\":false")); //$NON-NLS-1$
        assertTrue(result, result.contains("check, module, object")); //$NON-NLS-1$
    }

    @Test
    public void testGroupByCheckCountsDescThenKeyAsc()
    {
        List<SummaryRow> rows = new ArrayList<>();
        rows.addAll(rows(2, "b-check", MarkerSeverity.MINOR, "CommonModules/A/Module.bsl", "CommonModule.A.Module")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        rows.addAll(rows(2, "a-check", MarkerSeverity.MINOR, null, "Catalog.X")); //$NON-NLS-1$ //$NON-NLS-2$
        rows.addAll(rows(3, "c-check", MarkerSeverity.MAJOR, "CommonModules/B/Module.bsl", "CommonModule.B.Module")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        String md = GetProblemSummaryTool.renderGroups(rows, GroupBy.CHECK, 25, ""); //$NON-NLS-1$
        assertTrue(md, md.startsWith("## Problem Summary (by check)\n\n**Total:** 7 problems in 3 groups\n\n")); //$NON-NLS-1$
        assertTrue(md, md.contains("| Check code | Severity | Count | Fix registered | Modules |")); //$NON-NLS-1$
        int c = md.indexOf("| `c-check` | MAJOR | 3 |  | 1 |"); //$NON-NLS-1$
        int a = md.indexOf("| `a-check` | MINOR | 2 |  | 0 |"); //$NON-NLS-1$
        int b = md.indexOf("| `b-check` | MINOR | 2 |  | 1 |"); //$NON-NLS-1$
        assertTrue(md, c > 0 && a > c && b > a);
        assertFalse("nothing was folded, so no other row: " + md, md.contains("other group")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testTopFoldsTheRestIntoOneOtherRowAndTotalsStillAddUp()
    {
        List<SummaryRow> rows = new ArrayList<>();
        rows.addAll(rows(5, "x", MarkerSeverity.MAJOR, "CommonModules/A/Module.bsl", "CommonModule.A.Module")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        rows.addAll(rows(3, "x", MarkerSeverity.MAJOR, "CommonModules/B/Module.bsl", "CommonModule.B.Module")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        rows.addAll(rows(2, "x", MarkerSeverity.MAJOR, "CommonModules/C/Module.bsl", "CommonModule.C.Module")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        rows.addAll(rows(1, "x", MarkerSeverity.MAJOR, "CommonModules/D/Module.bsl", "CommonModule.D.Module")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        String md = GetProblemSummaryTool.renderGroups(rows, GroupBy.MODULE, 2, ""); //$NON-NLS-1$
        assertTrue(md, md.contains("**Total:** 11 problems in 4 groups (showing top 2)")); //$NON-NLS-1$
        assertTrue(md, md.contains("| fqn | moduleType | Count | Checks |")); //$NON-NLS-1$
        assertTrue(md, md.contains("| CommonModule.A | Module | 5 | x |")); //$NON-NLS-1$
        assertTrue(md, md.contains("| CommonModule.B | Module | 3 | x |")); //$NON-NLS-1$
        assertFalse(md, md.contains("CommonModule.C")); //$NON-NLS-1$
        assertFalse(md, md.contains(".bsl")); //$NON-NLS-1$
        // 2 + 1 folded: shown rows + other row add up to the total.
        assertTrue(md, md.contains("| *(2 other groups)* |  | 3 |  |")); //$NON-NLS-1$

        String all = GetProblemSummaryTool.renderGroups(rows, GroupBy.MODULE, 4, ""); //$NON-NLS-1$
        assertFalse(all, all.contains("other group")); //$NON-NLS-1$
        assertFalse(all, all.contains("showing top")); //$NON-NLS-1$
    }

    @Test
    public void testObjectKeyIsTheCanonicalEnglishTopObject()
    {
        String catalogRu = "Справочник"; //$NON-NLS-1$
        String formRu = "Форма"; //$NON-NLS-1$
        List<SummaryRow> rows = new ArrayList<>();
        rows.addAll(rows(1, "x", MarkerSeverity.MAJOR, null, catalogRu + ".X." + formRu + ".Y." + formRu)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        rows.addAll(rows(1, "y", MarkerSeverity.MAJOR, null, "Catalog.X.Form.Y.Form")); //$NON-NLS-1$ //$NON-NLS-2$
        rows.addAll(rows(1, "x", MarkerSeverity.MAJOR, null, "Catalog.X")); //$NON-NLS-1$ //$NON-NLS-2$
        rows.addAll(rows(1, "x", MarkerSeverity.MAJOR, null, "Configuration")); //$NON-NLS-1$ //$NON-NLS-2$
        SummaryRow unresolved = rows(1, "x", MarkerSeverity.MAJOR, null, "<unresolved: P>").get(0); //$NON-NLS-1$ //$NON-NLS-2$
        unresolved.presentationUnresolved = true;
        rows.add(unresolved);
        String md = GetProblemSummaryTool.renderGroups(rows, GroupBy.OBJECT, 25, ""); //$NON-NLS-1$
        assertTrue(md, md.contains("| Object | Count | Checks |")); //$NON-NLS-1$
        assertTrue(md, md.contains("| Catalog.X | 3 | x, y |")); //$NON-NLS-1$
        assertTrue(md, md.contains("| Configuration | 1 | x |")); //$NON-NLS-1$
        assertTrue(md, md.contains("| <unresolved> | 1 | x |")); //$NON-NLS-1$
        assertTrue(md, md.contains("**Total:** 5 problems in 3 groups")); //$NON-NLS-1$
    }

    @Test
    public void testModuleGroupingPutsMetadataOnlyMarkersInOneDashRow()
    {
        List<SummaryRow> rows = new ArrayList<>();
        rows.addAll(rows(2, "md-check", MarkerSeverity.MAJOR, null, "Catalog.X")); //$NON-NLS-1$ //$NON-NLS-2$
        rows.addAll(rows(1, "md-check", MarkerSeverity.MAJOR, null, "Catalog.Y")); //$NON-NLS-1$ //$NON-NLS-2$
        rows.addAll(rows(1, "bsl", MarkerSeverity.MAJOR, "CommonModules/A/Module.bsl", "CommonModule.A.Module")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        String md = GetProblemSummaryTool.renderGroups(rows, GroupBy.MODULE, 25, ""); //$NON-NLS-1$
        assertTrue(md, md.contains("| - |  | 3 | md-check |")); //$NON-NLS-1$
        assertTrue(md, md.contains("| CommonModule.A | Module | 1 | bsl |")); //$NON-NLS-1$
        assertTrue(md, md.contains("**Total:** 4 problems in 2 groups")); //$NON-NLS-1$
    }

    @Test
    public void testChecksCellListsTheTopThreeByCount()
    {
        List<SummaryRow> rows = new ArrayList<>();
        rows.addAll(rows(1, "d", MarkerSeverity.MAJOR, "CommonModules/A/Module.bsl", "x")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        rows.addAll(rows(3, "c", MarkerSeverity.MAJOR, "CommonModules/A/Module.bsl", "x")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        rows.addAll(rows(2, "b", MarkerSeverity.MAJOR, "CommonModules/A/Module.bsl", "x")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        rows.addAll(rows(2, "a", MarkerSeverity.MAJOR, "CommonModules/A/Module.bsl", "x")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        String md = GetProblemSummaryTool.renderGroups(rows, GroupBy.MODULE, 25, ""); //$NON-NLS-1$
        assertTrue(md, md.contains("| CommonModule.A | Module | 8 | c, a, b, ... (1 more) |")); //$NON-NLS-1$
    }

    @Test
    public void testCheckSeverityIsTheMostSevereSeen()
    {
        List<SummaryRow> rows = new ArrayList<>();
        rows.addAll(rows(1, "k", MarkerSeverity.MINOR, null, "Catalog.X")); //$NON-NLS-1$ //$NON-NLS-2$
        rows.addAll(rows(1, "k", MarkerSeverity.CRITICAL, null, "Catalog.X")); //$NON-NLS-1$ //$NON-NLS-2$
        rows.addAll(rows(1, "k", MarkerSeverity.MAJOR, null, "Catalog.X")); //$NON-NLS-1$ //$NON-NLS-2$
        String md = GetProblemSummaryTool.renderGroups(rows, GroupBy.CHECK, 25, ""); //$NON-NLS-1$
        assertTrue(md, md.contains("| `k` | CRITICAL | 3 |")); //$NON-NLS-1$
    }

    @Test
    public void testFixRegisteredIsYesWhenTheCheckHasAFix()
    {
        List<SummaryRow> rows = rows(2, "fixable", MarkerSeverity.MINOR, null, "Catalog.X"); //$NON-NLS-1$ //$NON-NLS-2$
        rows.get(0).fix = com.ditrix.edt.mcp.server.utils.QuickFixRegistration.INTERACTIVE;
        String interactive = GetProblemSummaryTool.renderGroups(rows, GroupBy.CHECK, 25, "");
        assertTrue(interactive, interactive.contains("| `fixable` | MINOR | 2 | interactive | 0 |"));
        assertFalse(interactive.contains("| yes |"));
        rows.get(1).fix = com.ditrix.edt.mcp.server.utils.QuickFixRegistration.AUTOMATED;
        String md = GetProblemSummaryTool.renderGroups(rows, GroupBy.CHECK, 25, ""); //$NON-NLS-1$
        assertTrue(md, md.contains("| `fixable` | MINOR | 2 | yes | 0 |")); //$NON-NLS-1$
    }

    @Test
    public void testEmptyGroupingSaysNoProblemsFound()
    {
        String md = GetProblemSummaryTool.renderGroups(new ArrayList<>(), GroupBy.CHECK, 25, "Project: P"); //$NON-NLS-1$
        assertEquals("## Problem Summary (by check)\n\nProject: P\n\n**Total:** 0 problems in 0 groups\n\n" //$NON-NLS-1$
            + "*No problems found.*\n", md); //$NON-NLS-1$
    }

    @Test
    public void testSeverityFilterNarrowsTotalsWithoutGroupBy()
    {
        IProject project = project("P"); //$NON-NLS-1$
        Map<IProject, List<Marker>> markers = new LinkedHashMap<>();
        markers.put(project, Arrays.asList(marker(project, MarkerSeverity.MAJOR, "SU1"), //$NON-NLS-1$
            marker(project, MarkerSeverity.MINOR, "SU2"), marker(project, MarkerSeverity.MAJOR, "SU3"))); //$NON-NLS-1$ //$NON-NLS-2$
        List<SummaryRow> rows = GetProblemSummaryTool.collectRows(markers, null,
            new MarkerRows.RowFilter(MarkerSeverity.MAJOR, null, Collections.<String> emptySet(), Collections.<String> emptySet(), false), null, null, false);
        assertEquals(2, rows.size());
        String md = GetProblemSummaryTool.renderTotals(rows, "Severity filter: MAJOR"); //$NON-NLS-1$
        assertTrue(md, md.startsWith("## Problem Summary\n\nSeverity filter: MAJOR\n\n### Overall Totals")); //$NON-NLS-1$
        assertTrue(md, md.contains("| MAJOR | 2 |")); //$NON-NLS-1$
        assertTrue(md, md.contains("| MINOR | 0 |")); //$NON-NLS-1$
        assertTrue(md, md.contains("| **TOTAL** | **2** |")); //$NON-NLS-1$
        assertTrue(md, md.contains("| P | 0 | 0 | 0 | 2 | 0 | 0 | 2 |")); //$NON-NLS-1$
    }

    @Test
    public void testTheIndexedWalkKeepsTheSummaryRowsAndTheOtherSeverities()
    {
        IProject project = project("P"); //$NON-NLS-1$
        when(project.isOpen()).thenReturn(true);
        MarkerIndexFixture index = new MarkerIndexFixture(marker(project, MarkerSeverity.MAJOR, "SU1"), //$NON-NLS-1$
            marker(project, MarkerSeverity.MINOR, "SU2"), marker(project, MarkerSeverity.MAJOR, "SU3")); //$NON-NLS-1$ //$NON-NLS-2$
        Map<IProject, List<Marker>> full = MarkerRows.groupMarkersByProject(index.manager(), "P", null, null); //$NON-NLS-1$
        for (MarkerSeverity severity : MarkerSeverity.values())
        {
            Map<IProject, List<Marker>> narrowed =
                MarkerRows.groupMarkersByProject(index.manager(), "P", project, severity); //$NON-NLS-1$
            assertEquals(severity.name(),
                checkCodes(GetProblemSummaryTool.collectRows(full, null,
                    new MarkerRows.RowFilter(severity, null, Collections.<String> emptySet(), Collections.<String> emptySet(), false), null, null, false)),
                checkCodes(GetProblemSummaryTool.collectRows(narrowed, null,
                    new MarkerRows.RowFilter(severity, null, Collections.<String> emptySet(), Collections.<String> emptySet(), false), null, null, false)));
        }

        // CRITICAL leaves nothing: the note counts the other levels of the whole walk, not of the narrowed one.
        Map<IProject, List<Marker>> critical =
            MarkerRows.groupMarkersByProject(index.manager(), "P", project, MarkerSeverity.CRITICAL); //$NON-NLS-1$
        assertTrue(critical.isEmpty());
        List<SummaryRow> unfiltered = GetProblemSummaryTool.collectRows(
            MarkerRows.otherSeveritiesScope(index.manager(), "P", project, MarkerSeverity.CRITICAL, critical), //$NON-NLS-1$
            null, new MarkerRows.RowFilter(null, null, Collections.<String> emptySet(), Collections.<String> emptySet(), false), null, null, false);
        Map<MarkerSeverity, Integer> expected = new EnumMap<>(MarkerSeverity.class);
        expected.put(MarkerSeverity.MAJOR, 2);
        expected.put(MarkerSeverity.MINOR, 1);
        assertEquals(expected, GetProblemSummaryTool.severityCounts(unfiltered, MarkerSeverity.CRITICAL));
    }

    @Test
    public void testCollectRowsKeepsTheSeverityAndFlagsAnUnresolvedPresentation()
    {
        IProject project = project("P"); //$NON-NLS-1$
        boolean[] inReadTransaction = {false};
        IBmModelManager manager = managerWithReadModel(project, inReadTransaction);
        Marker resolved = marker(project, MarkerSeverity.BLOCKER, "SU1"); //$NON-NLS-1$
        when(resolved.getObjectPresentation()).thenAnswer(inv -> {
            assertTrue("the presentation is read inside the BM read transaction", inReadTransaction[0]); //$NON-NLS-1$
            return "Catalog.X"; //$NON-NLS-1$
        });
        Marker broken = marker(project, null, "SU9"); //$NON-NLS-1$
        when(broken.getObjectPresentation()).thenThrow(new RuntimeException("stale")); //$NON-NLS-1$
        Map<IProject, List<Marker>> markers = new LinkedHashMap<>();
        markers.put(project, Arrays.asList(resolved, broken));
        List<SummaryRow> rows = GetProblemSummaryTool.collectRows(markers, manager,
            new MarkerRows.RowFilter(null, null, Collections.<String> emptySet(), Collections.<String> emptySet(), false), null, null, true);
        assertEquals(MarkerSeverity.BLOCKER, rows.get(0).severity);
        assertFalse(rows.get(0).presentationUnresolved);
        assertEquals("Catalog.X", rows.get(0).objectPresentation); //$NON-NLS-1$
        assertEquals("a missing severity counts as NONE, as on the legacy path", //$NON-NLS-1$
            MarkerSeverity.NONE, rows.get(1).severity);
        assertTrue(rows.get(1).presentationUnresolved);
        verify(resolved).getObjectPresentation();
    }

    @Test
    public void testCheckModuleAndTotalsNeverReadTheObjectPresentation()
    {
        // Only the object grouping shows the location; the check/module tables and the filtered totals must
        // not read it - with a BM model or without one (no model means no read boundary at all).
        IProject project = project("P"); //$NON-NLS-1$
        Marker marker = marker(project, MarkerSeverity.MAJOR, "SU1"); //$NON-NLS-1$
        Map<IProject, List<Marker>> markers = new LinkedHashMap<>();
        markers.put(project, Collections.singletonList(marker));
        IBmModelManager withModel = managerWithReadModel(project, new boolean[1]);
        for (IBmModelManager manager : Arrays.asList(withModel, null))
        {
            List<SummaryRow> rows = GetProblemSummaryTool.collectRows(markers, manager,
                new MarkerRows.RowFilter(null, null, Collections.<String> emptySet(), Collections.<String> emptySet(), false), null, null, false);
            assertEquals(1, rows.size());
            assertNull(rows.get(0).objectPresentation);
            assertFalse("not asked for, so not unresolved", rows.get(0).presentationUnresolved); //$NON-NLS-1$
        }
        verify(marker, never()).getObjectPresentation();
    }

    @Test
    public void testObjectGroupingWithoutABmModelIsUnresolvedWithoutReadingThePresentation()
    {
        IProject project = project("P"); //$NON-NLS-1$
        Marker first = marker(project, MarkerSeverity.MAJOR, "SU1"); //$NON-NLS-1$
        Marker second = marker(project, MarkerSeverity.MINOR, "SU2"); //$NON-NLS-1$
        Map<IProject, List<Marker>> markers = new LinkedHashMap<>();
        markers.put(project, Arrays.asList(first, second));
        IBmModelManager noModel = mock(IBmModelManager.class);
        for (IBmModelManager manager : Arrays.asList(noModel, null))
        {
            List<SummaryRow> rows = GetProblemSummaryTool.collectRows(markers, manager,
                new MarkerRows.RowFilter(null, null, Collections.<String> emptySet(), Collections.<String> emptySet(), false), null, null, true);
            assertEquals(2, rows.size());
            for (SummaryRow row : rows)
            {
                assertTrue(row.presentationUnresolved);
                assertEquals("<unresolved: P>", row.objectPresentation); //$NON-NLS-1$
            }
            String md = GetProblemSummaryTool.renderGroups(rows, GroupBy.OBJECT, 25, ""); //$NON-NLS-1$
            assertTrue(md, md.contains("| <unresolved> | 2 |")); //$NON-NLS-1$
        }
        verify(first, never()).getObjectPresentation();
        verify(second, never()).getObjectPresentation();
    }

    @Test
    public void testRussianAndEnglishConfigurationRootFormOneGroup()
    {
        String rootRu = "Конфигурация"; //$NON-NLS-1$
        List<SummaryRow> rows = new ArrayList<>();
        rows.addAll(rows(2, "x", MarkerSeverity.MAJOR, null, rootRu)); //$NON-NLS-1$
        rows.addAll(rows(1, "y", MarkerSeverity.MAJOR, null, "Configuration")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Configuration", GetProblemSummaryTool.objectKey(rows.get(0))); //$NON-NLS-1$
        String md = GetProblemSummaryTool.renderGroups(rows, GroupBy.OBJECT, 25, ""); //$NON-NLS-1$
        assertTrue(md, md.contains("| Configuration | 3 | x, y |")); //$NON-NLS-1$
        assertTrue(md, md.contains("**Total:** 3 problems in 1 groups")); //$NON-NLS-1$
        assertFalse(md, md.contains(rootRu));
    }

    @Test
    public void testModuleGroupingNamesARussianModuleAndAFileOutsideTheTree()
    {
        List<SummaryRow> rows = new ArrayList<>();
        rows.addAll(rows(2, "x", MarkerSeverity.MAJOR, "Catalogs/\u0422\u043e\u0432\u0430\u0440\u044b/ObjectModule.bsl", "c")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        SummaryRow outside = rows(1, "y", MarkerSeverity.MAJOR, null, "P").get(0); //$NON-NLS-1$ //$NON-NLS-2$
        com.ditrix.edt.mcp.server.utils.MarkerRows.nameResource(".project", outside); //$NON-NLS-1$
        rows.add(outside);
        String md = GetProblemSummaryTool.renderGroups(rows, GroupBy.MODULE, 25, ""); //$NON-NLS-1$
        assertTrue(md, md.contains("| Catalog.\u0422\u043e\u0432\u0430\u0440\u044b | ObjectModule | 2 | x |")); //$NON-NLS-1$
        assertTrue(md, md.contains("| .project | outsideMetadata | 1 | y |")); //$NON-NLS-1$
    }

    private static IBmModelManager managerWithReadModel(IProject project, boolean[] inReadTransaction)
    {
        IBmModel model = mock(IBmModel.class);
        when(model.executeReadonlyTask(any())).thenAnswer(inv -> {
            IBmTask<?> task = inv.getArgument(0);
            inReadTransaction[0] = true;
            try
            {
                return task.execute(mock(IBmTransaction.class), null);
            }
            finally
            {
                inReadTransaction[0] = false;
            }
        });
        IBmModelManager manager = mock(IBmModelManager.class);
        when(manager.getModel(project)).thenReturn(model);
        return manager;
    }

    @Test
    public void testFilterLineEchoesEveryActiveFilter()
    {
        String line = GetProblemSummaryTool.filterLine("P", "major", "ql-", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            Arrays.asList("CommonModule.A Module")); //$NON-NLS-1$
        assertEquals("Project: P · Severity filter: MAJOR · checkId filter: ql- · " //$NON-NLS-1$
            + "modules filter: CommonModule.A Module", line); //$NON-NLS-1$
        assertEquals("", GetProblemSummaryTool.filterLine(null, null, null, Collections.<String> emptyList())); //$NON-NLS-1$
    }

    @Test
    public void testAnEmptySeverityAnswerCountsTheOtherLevelsOfTheUnnarrowedScope() throws Exception
    {
        IProject p = project("P"); //$NON-NLS-1$
        when(p.isOpen()).thenReturn(true);
        MarkerIndexFixture index = new MarkerIndexFixture(marker(p, MarkerSeverity.MAJOR, "SU1"), //$NON-NLS-1$
            marker(p, MarkerSeverity.MINOR, "SU2")); //$NON-NLS-1$
        try (ActivatorSwap swap = ActivatorSwap.install(a -> when(a.getMarkerManager()).thenReturn(index.manager())))
        {
            // The rows are read narrowed to CRITICAL by the index; the note must count the other levels anyway.
            String md = new GetProblemSummaryTool().execute(params("severity", "CRITICAL")); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(md, md.contains("Nothing has severity CRITICAL, but 2 problem(s)")); //$NON-NLS-1$
        }
    }

    @Test
    public void testAnExplicitClosedProjectIsRefusedRatherThanReportedClean() throws Exception
    {
        // A closed project has no indexed markers, so both reports came back as a clean TOTAL 0.
        IProject closed = ResourcesPlugin.getWorkspace().getRoot().getProject("ClosedSummary" + UUID.randomUUID()); //$NON-NLS-1$
        closed.create(new NullProgressMonitor()); // created and never opened: it exists, closed
        MarkerIndexFixture index = new MarkerIndexFixture();
        try (ActivatorSwap swap = ActivatorSwap.install(a -> when(a.getMarkerManager()).thenReturn(index.manager())))
        {
            String refusal = ToolResult.error("Project is closed: " + closed.getName() + ". Open it in EDT and retry.").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals(refusal, new GetProblemSummaryTool().execute(params("projectName", closed.getName()))); //$NON-NLS-1$
            assertEquals(refusal, new GetProblemSummaryTool().execute(
                params("projectName", closed.getName(), "groupBy", "check"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        finally
        {
            closed.delete(true, true, new NullProgressMonitor());
        }
    }

    private static List<SummaryRow> rows(int count, String checkId, MarkerSeverity severity, String modulePath,
        String presentation)
    {
        List<SummaryRow> rows = new ArrayList<>();
        for (int i = 0; i < count; i++)
        {
            SummaryRow row = new SummaryRow();
            row.project = "P"; //$NON-NLS-1$
            row.checkId = checkId;
            row.checkCode = "SU0"; //$NON-NLS-1$
            row.severity = severity;
            row.modulePath = modulePath;
            if (modulePath != null)
            {
                com.ditrix.edt.mcp.server.utils.MarkerRows.nameResource("src/" + modulePath, row); //$NON-NLS-1$
            }
            row.objectPresentation = presentation;
            rows.add(row);
        }
        return rows;
    }

    private static Marker marker(IProject project, MarkerSeverity severity, String checkCode)
    {
        Marker marker = mock(Marker.class);
        when(marker.getSeverity()).thenReturn(severity);
        when(marker.getCheckId()).thenReturn(checkCode);
        when(marker.getMessage()).thenReturn("msg"); //$NON-NLS-1$
        when(marker.getProject()).thenReturn(project);
        when(marker.getObjectPresentation()).thenReturn("Catalog.X"); //$NON-NLS-1$
        return marker;
    }

    private static IProject project(String name)
    {
        IProject project = mock(IProject.class);
        when(project.getName()).thenReturn(name);
        when(project.exists()).thenReturn(true);
        return project;
    }

    private static List<String> checkCodes(List<SummaryRow> rows)
    {
        List<String> codes = new ArrayList<>();
        for (SummaryRow row : rows)
        {
            codes.add(row.checkCode);
        }
        return codes;
    }

    private static Map<String, String> params(String... keyValues)
    {
        Map<String, String> params = new HashMap<>();
        for (int i = 0; i + 1 < keyValues.length; i += 2)
        {
            params.put(keyValues[i], keyValues[i + 1]);
        }
        return params;
    }

    @Test
    public void testSumDisplayedSeveritiesIsAdditiveOverDisplayedColumns()
    {
        // Mixed: some displayed columns present, some absent (default 0), plus a NONE that
        // must be excluded. Total = 10 + 20 + 30 = 60 (NONE's 99 is ignored).
        Map<MarkerSeverity, Integer> counts = new EnumMap<>(MarkerSeverity.class);
        counts.put(MarkerSeverity.ERRORS, 10);
        counts.put(MarkerSeverity.CRITICAL, 20);
        counts.put(MarkerSeverity.TRIVIAL, 30);
        counts.put(MarkerSeverity.NONE, 99);
        assertEquals(60, GetProblemSummaryTool.sumDisplayedSeverities(counts));
    }

    @Test
    public void testTheSummaryCountsTheOtherSeveritiesLeavingOutTheFilteredOne()
    {
        List<GetProblemSummaryTool.SummaryRow> rows = new ArrayList<>();
        for (MarkerSeverity severity : new MarkerSeverity[] {MarkerSeverity.MINOR, MarkerSeverity.MINOR,
            MarkerSeverity.TRIVIAL, MarkerSeverity.NONE})
        {
            GetProblemSummaryTool.SummaryRow row = new GetProblemSummaryTool.SummaryRow();
            row.severity = severity;
            rows.add(row);
        }
        Map<MarkerSeverity, Integer> expected = new EnumMap<>(MarkerSeverity.class);
        expected.put(MarkerSeverity.MINOR, 2);
        expected.put(MarkerSeverity.TRIVIAL, 1);
        assertEquals(expected, GetProblemSummaryTool.severityCounts(rows, MarkerSeverity.NONE));
    }
}
