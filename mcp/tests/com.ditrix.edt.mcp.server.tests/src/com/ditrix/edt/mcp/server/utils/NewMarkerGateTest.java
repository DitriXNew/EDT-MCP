/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import org.junit.Test;

import com._1c.g5.v8.dt.validation.marker.MarkerSeverity;
import com.ditrix.edt.mcp.server.utils.ModuleMarkers.Entry;
import com.ditrix.edt.mcp.server.utils.ModuleMarkers.Report;
import com.ditrix.edt.mcp.server.utils.NewMarkerGate.Decision;
import com.ditrix.edt.mcp.server.utils.NewMarkerGate.Kind;

/**
 * Tests {@code rejectOnNewMarkers} (issue #1067): the level values and what each covers, and the decision table
 * of {@link NewMarkerGate}. The reports are built through the real {@link ModuleMarkers.Observation} over a
 * scripted platform.
 */
public class NewMarkerGateTest
{
    private static Entry entry(MarkerSeverity severity, String checkId, int line)
    {
        return new Entry(severity, checkId, "message of " + checkId, Integer.valueOf(line)); //$NON-NLS-1$
    }

    /** A complete report whose baseline was empty and whose module now has {@code after}. */
    private static Report complete(Entry... after)
    {
        return ModuleMarkersTestEnvironment.report(new ArrayList<Entry>(), Arrays.asList(after));
    }

    @Test
    public void fromWireIsExactAndKnowsTheFourLevels()
    {
        assertSame(RejectLevel.NONE, RejectLevel.fromWire("none")); //$NON-NLS-1$
        assertSame(RejectLevel.ERRORS, RejectLevel.fromWire("errors")); //$NON-NLS-1$
        assertSame(RejectLevel.MAJOR, RejectLevel.fromWire("major")); //$NON-NLS-1$
        assertSame(RejectLevel.ALL, RejectLevel.fromWire("all")); //$NON-NLS-1$
        assertNull(RejectLevel.fromWire("Errors")); //$NON-NLS-1$
        assertNull(RejectLevel.fromWire("bogus")); //$NON-NLS-1$
        assertNull(RejectLevel.fromWire("")); //$NON-NLS-1$
        assertNull(RejectLevel.fromWire(null));
        assertEquals(Arrays.asList("none", "errors", "major", "all"), RejectLevel.wires()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    }

    @Test
    public void preferenceIndexRoundTripsAndClamps()
    {
        for (RejectLevel level : RejectLevel.values())
        {
            assertSame(level, RejectLevel.fromPreferenceIndex(level.preferenceIndex()));
        }
        assertEquals(0, RejectLevel.NONE.preferenceIndex());
        assertSame(RejectLevel.NONE, RejectLevel.fromPreferenceIndex(-5));
        assertSame(RejectLevel.ALL, RejectLevel.fromPreferenceIndex(99));
    }

    @Test
    public void coversByLevel()
    {
        for (MarkerSeverity severity : MarkerSeverity.values())
        {
            assertFalse(RejectLevel.NONE.covers(severity));
            boolean errorClass = severity == MarkerSeverity.ERRORS || severity == MarkerSeverity.BLOCKER
                || severity == MarkerSeverity.CRITICAL;
            assertEquals(severity.name(), errorClass, RejectLevel.ERRORS.covers(severity));
            assertEquals(severity.name(), errorClass || severity == MarkerSeverity.MAJOR,
                RejectLevel.MAJOR.covers(severity));
            assertTrue(severity.name(), RejectLevel.ALL.covers(severity));
        }
    }

    @Test
    public void aNullSeverityIsCoveredOnlyByAll()
    {
        assertFalse(RejectLevel.NONE.covers(null));
        assertFalse(RejectLevel.ERRORS.covers(null));
        assertFalse(RejectLevel.MAJOR.covers(null));
        assertTrue(RejectLevel.ALL.covers(null));
    }

    @Test
    public void levelNoneIsOffWhateverTheReport()
    {
        assertEquals(Kind.OFF, NewMarkerGate.decide(RejectLevel.NONE, Report.skipped("m"), true).kind()); //$NON-NLS-1$
        assertEquals(Kind.OFF,
            NewMarkerGate.decide(RejectLevel.NONE, complete(entry(MarkerSeverity.BLOCKER, "a", 1)), true).kind()); //$NON-NLS-1$
    }

    @Test
    public void aSkippedReportIsSkippedBeforeAnythingElse()
    {
        Decision decision = NewMarkerGate.decide(RejectLevel.ERRORS, Report.skipped("m"), false); //$NON-NLS-1$
        assertEquals(Kind.SKIPPED, decision.kind());
        assertNull(decision.reason());
    }

    @Test
    public void anIncompleteReportIsUndecidedWhateverItsReason()
    {
        Decision ui = NewMarkerGate.decide(RejectLevel.ERRORS, Report.uiThread("m"), true); //$NON-NLS-1$
        assertEquals(Kind.UNDECIDED, ui.kind());
        assertEquals(NewMarkerGate.Reason.MARKERS_INCOMPLETE, ui.reason());

        ModuleMarkers.Reason[] reasons = ModuleMarkers.Reason.values();
        for (ModuleMarkers.Reason reason : reasons)
        {
            ModuleMarkersTestEnvironment env = new ModuleMarkersTestEnvironment();
            switch (reason)
            {
            case READ_FAILED:
                env.readFailure = new IllegalStateException("read failed"); //$NON-NLS-1$
                break;
            case AUTO_BUILD_DISABLED:
                env.autoBuilding = false;
                break;
            case VALIDATION_UNOBSERVABLE:
                env.derivedData = BuildUtils.DerivedDataState.UNOBSERVABLE;
                break;
            case VALIDATION_PENDING:
                env.derivedDataDone = false;
                break;
            case CHECKS_DISABLED:
                env.skippedChecks = new SkippedChecks(false, List.of("P")); //$NON-NLS-1$
                break;
            case UI_THREAD:
            default:
                continue;
            }
            Report report = ModuleMarkersTestEnvironment.report(env, new ArrayList<Entry>(),
                Arrays.asList(entry(MarkerSeverity.BLOCKER, "a", 1))); //$NON-NLS-1$
            assertTrue(reason.name(), report.incomplete());
            Decision decision = NewMarkerGate.decide(RejectLevel.ALL, report, true);
            assertEquals(reason.name(), Kind.UNDECIDED, decision.kind());
            assertEquals(reason.name(), NewMarkerGate.Reason.MARKERS_INCOMPLETE, decision.reason());
        }
    }

    @Test
    public void anUnknownBaselineIsUndecided()
    {
        Report report = ModuleMarkersTestEnvironment.report(null, Arrays.asList(entry(MarkerSeverity.BLOCKER, "a", 1))); //$NON-NLS-1$
        assertFalse(report.incomplete());
        assertEquals(-1, report.newMarkerCount());
        Decision decision = NewMarkerGate.decide(RejectLevel.ERRORS, report, true);
        assertEquals(Kind.UNDECIDED, decision.kind());
        assertEquals(NewMarkerGate.Reason.BASELINE_UNKNOWN, decision.reason());
        assertEquals("baselineUnknown", decision.reason().wire()); //$NON-NLS-1$
    }

    @Test
    public void noWayBackIsUndecidedEvenWithABadMarker()
    {
        Decision decision =
            NewMarkerGate.decide(RejectLevel.ERRORS, complete(entry(MarkerSeverity.BLOCKER, "a", 1)), false); //$NON-NLS-1$
        assertEquals(Kind.UNDECIDED, decision.kind());
        assertEquals(NewMarkerGate.Reason.ROLLBACK_UNAVAILABLE, decision.reason());
        assertEquals("rollbackUnavailable", decision.reason().wire()); //$NON-NLS-1$
        assertTrue(decision.rejecting().isEmpty());
    }

    @Test
    public void nothingNewOrOnlyBelowTheLevelPasses()
    {
        assertEquals(Kind.PASSED, NewMarkerGate.decide(RejectLevel.ERRORS, complete(), true).kind());
        Report below = complete(entry(MarkerSeverity.MAJOR, "a", 1), entry(MarkerSeverity.MINOR, "b", 2)); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(Kind.PASSED, NewMarkerGate.decide(RejectLevel.ERRORS, below, true).kind());
        Decision passed = NewMarkerGate.decide(RejectLevel.ERRORS, below, true);
        assertTrue(passed.rejecting().isEmpty());
        assertNull(passed.reason());
    }

    @Test
    public void aMarkerThatWasAlreadyThereIsNotNew()
    {
        Entry debt = entry(MarkerSeverity.BLOCKER, "debt", 4); //$NON-NLS-1$
        Report report = ModuleMarkersTestEnvironment.report(Arrays.asList(debt),
            Arrays.asList(entry(MarkerSeverity.BLOCKER, "debt", 9))); //$NON-NLS-1$
        assertEquals(Kind.PASSED, NewMarkerGate.decide(RejectLevel.ALL, report, true).kind());
    }

    @Test
    public void rejectCarriesOnlyTheMarkersAtOrAboveTheLevelMostSevereFirst()
    {
        Report report = complete(entry(MarkerSeverity.MINOR, "minor", 1), entry(MarkerSeverity.MAJOR, "major", 2), //$NON-NLS-1$ //$NON-NLS-2$
            entry(MarkerSeverity.BLOCKER, "blocker", 3), entry(MarkerSeverity.ERRORS, "errors", 4)); //$NON-NLS-1$ //$NON-NLS-2$
        Decision errors = NewMarkerGate.decide(RejectLevel.ERRORS, report, true);
        assertEquals(Kind.REJECT, errors.kind());
        assertEquals(2, errors.rejecting().size());
        assertEquals("errors", errors.rejecting().get(0).checkId); //$NON-NLS-1$
        assertEquals("blocker", errors.rejecting().get(1).checkId); //$NON-NLS-1$

        assertEquals(3, NewMarkerGate.decide(RejectLevel.MAJOR, report, true).rejecting().size());
        assertEquals(4, NewMarkerGate.decide(RejectLevel.ALL, report, true).rejecting().size());
    }

    @Test
    public void allCoversAMarkerWithoutSeverity()
    {
        Report report = complete(new Entry(null, "none", "m", Integer.valueOf(1))); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(Kind.PASSED, NewMarkerGate.decide(RejectLevel.MAJOR, report, true).kind());
        assertEquals(Kind.REJECT, NewMarkerGate.decide(RejectLevel.ALL, report, true).kind());
    }

    @Test
    public void rowsAreCappedAndKeepTheSeverityOrder()
    {
        List<Entry> many = new ArrayList<>();
        for (int i = 0; i < ModuleMarkers.MAX_ROWS + 5; i++)
        {
            many.add(entry(MarkerSeverity.MINOR, "c" + i, i + 1)); //$NON-NLS-1$
        }
        many.add(entry(MarkerSeverity.BLOCKER, "worst", 100)); //$NON-NLS-1$
        Report report = ModuleMarkersTestEnvironment.report(new ArrayList<Entry>(), many);
        List<Map<String, Object>> rows = NewMarkerGate.rows(report);
        assertEquals(ModuleMarkers.MAX_ROWS, rows.size());
        assertEquals("BLOCKER", rows.get(0).get("severity")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("worst", rows.get(0).get("checkId")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(Integer.valueOf(100), rows.get(0).get("line")); //$NON-NLS-1$
        assertEquals("message of worst", rows.get(0).get("message")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void rowsOfAnUnknownBaselineAreEmpty()
    {
        Report report = ModuleMarkersTestEnvironment.report(null, Collections.singletonList(entry(MarkerSeverity.BLOCKER, "a", 1))); //$NON-NLS-1$
        assertTrue(NewMarkerGate.rows(report).isEmpty());
    }

    @Test
    public void describeNamesTheFirstFewAndMarksTheRest()
    {
        Report report = complete(entry(MarkerSeverity.BLOCKER, "a", 1), entry(MarkerSeverity.BLOCKER, "b", 2), //$NON-NLS-1$ //$NON-NLS-2$
            entry(MarkerSeverity.BLOCKER, "c", 3)); //$NON-NLS-1$
        Decision decision = NewMarkerGate.decide(RejectLevel.ERRORS, report, true);
        assertEquals("a line 1: message of a; b line 2: message of b; ...", NewMarkerGate.describe(decision, 2)); //$NON-NLS-1$
        assertEquals("a line 1: message of a; b line 2: message of b; c line 3: message of c", //$NON-NLS-1$
            NewMarkerGate.describe(decision, 3));
    }
}
