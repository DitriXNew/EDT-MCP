/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;

import com._1c.g5.v8.dt.validation.marker.MarkerSeverity;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.impl.WriteModuleSourceTool.GuardedResponses;
import com.ditrix.edt.mcp.server.tools.impl.WriteModuleSourceTool.RejectSetting;
import com.ditrix.edt.mcp.server.utils.AdoptedModuleState;
import com.ditrix.edt.mcp.server.utils.ModuleMarkers;
import com.ditrix.edt.mcp.server.utils.ModuleMarkers.Entry;
import com.ditrix.edt.mcp.server.utils.ModuleMarkersTestEnvironment;
import com.ditrix.edt.mcp.server.utils.ModuleRollback;
import com.ditrix.edt.mcp.server.utils.NewMarkerGate;
import com.ditrix.edt.mcp.server.utils.RejectLevel;

/**
 * Tests {@code rejectOnNewMarkers} of {@code write_module_source} (issue #1067) without a platform: which level a
 * call gets, the order of the write's last steps, what each decision and each rollback outcome answers, and that
 * level {@code none} answers byte for byte as before.
 */
public class WriteModuleSourceRejectTest
{
    private static final String PROJECT = "P"; //$NON-NLS-1$
    private static final String MODULE = "CommonModules/OK/Module.bsl"; //$NON-NLS-1$
    private static final String HASH = "0123456789abcdef"; //$NON-NLS-1$
    private static final String BEFORE_HASH = "fedcba9876543210"; //$NON-NLS-1$

    private static Entry entry(MarkerSeverity severity, String checkId, int line)
    {
        return new Entry(severity, checkId, "message of " + checkId, Integer.valueOf(line)); //$NON-NLS-1$
    }

    private static ModuleMarkers.Report report(Entry... after)
    {
        return ModuleMarkersTestEnvironment.report(new ArrayList<Entry>(), Arrays.asList(after));
    }

    private static List<String> twoLines()
    {
        return Arrays.asList("A", "B"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    // === resolveRejectSetting ===

    @Test
    public void anExplicitLevelBeatsThePreferences()
    {
        RejectSetting setting = WriteModuleSourceTool.resolveRejectSetting("major", true, false, //$NON-NLS-1$
            () -> RejectLevel.ALL);
        assertNull(setting.error);
        assertEquals(RejectLevel.MAJOR, setting.level);
        assertFalse(setting.fromPreferences);
    }

    @Test
    public void anExplicitNoneOverridesThePreferences()
    {
        RejectSetting setting = WriteModuleSourceTool.resolveRejectSetting("none", true, false, //$NON-NLS-1$
            () -> RejectLevel.ERRORS);
        assertNull(setting.error);
        assertEquals(RejectLevel.NONE, setting.level);
        assertFalse(setting.fromPreferences);
    }

    @Test
    public void withoutAParameterThePreferencesApplyThenNone()
    {
        RejectSetting preferred = WriteModuleSourceTool.resolveRejectSetting(null, true, false, () -> RejectLevel.ERRORS);
        assertEquals(RejectLevel.ERRORS, preferred.level);
        assertTrue(preferred.fromPreferences);

        RejectSetting none = WriteModuleSourceTool.resolveRejectSetting(null, true, false, () -> RejectLevel.NONE);
        assertEquals(RejectLevel.NONE, none.level);
        assertFalse(none.fromPreferences);
        assertEquals(RejectLevel.NONE, WriteModuleSourceTool.resolveRejectSetting(null, true, false, () -> null).level);
    }

    @Test
    public void anExplicitLevelWithoutAwaitMarkersIsRefusedBeforeAnyWrite()
    {
        RejectSetting setting = WriteModuleSourceTool.resolveRejectSetting("errors", false, false, //$NON-NLS-1$
            () -> RejectLevel.NONE);
        assertNotNull(setting.error);
        JsonObject error = JsonParser.parseString(setting.error).getAsJsonObject();
        assertFalse(error.get("success").getAsBoolean()); //$NON-NLS-1$
        assertTrue(error.get("error").getAsString().contains("needs awaitMarkers=true")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(error.has("mutationCommitted")); //$NON-NLS-1$
        assertNull(WriteModuleSourceTool.resolveRejectSetting("none", false, false, () -> RejectLevel.NONE).error); //$NON-NLS-1$
    }

    @Test
    public void aPreferencesLevelWithAwaitMarkersFalseIsKeptForTheSkippedAnswer()
    {
        RejectSetting setting = WriteModuleSourceTool.resolveRejectSetting(null, false, false, () -> RejectLevel.ALL);
        assertNull(setting.error);
        assertEquals(RejectLevel.ALL, setting.level);
        assertTrue(setting.fromPreferences);
    }

    @Test
    public void aWrongValueIsRefusedWithTheListOfValues()
    {
        RejectSetting setting = WriteModuleSourceTool.resolveRejectSetting("bogus", true, false, //$NON-NLS-1$
            () -> RejectLevel.NONE);
        String message = JsonParser.parseString(setting.error).getAsJsonObject().get("error").getAsString(); //$NON-NLS-1$
        assertTrue(message, message.contains("'bogus'")); //$NON-NLS-1$
        assertTrue(message, message.contains("none, errors, major, all")); //$NON-NLS-1$
        assertTrue(message, message.contains("Nothing was written")); //$NON-NLS-1$
        assertNotNull(WriteModuleSourceTool.resolveRejectSetting("ERRORS", true, false, () -> RejectLevel.NONE).error); //$NON-NLS-1$
    }

    @Test
    public void deleteModuleIgnoresTheParameterAndThePreferences()
    {
        RejectSetting setting = WriteModuleSourceTool.resolveRejectSetting("bogus", false, true, //$NON-NLS-1$
            () -> RejectLevel.ALL);
        assertNull(setting.error);
        assertEquals(RejectLevel.NONE, setting.level);
    }

    @Test
    public void theSchemaDeclaresTheParameterWithTheFourValues()
    {
        String schema = new WriteModuleSourceTool().getInputSchema();
        JsonObject property = JsonParser.parseString(schema).getAsJsonObject().getAsJsonObject("properties") //$NON-NLS-1$
            .getAsJsonObject("rejectOnNewMarkers"); //$NON-NLS-1$
        JsonArray values = property.getAsJsonArray("enum"); //$NON-NLS-1$
        assertEquals(4, values.size());
        assertEquals("none", values.get(0).getAsString()); //$NON-NLS-1$
        assertEquals("all", values.get(3).getAsString()); //$NON-NLS-1$
    }

    // === finishGuardedWrite ===

    @Test
    public void aMajorDefaultFlowsFromResolutionToTheKeptResponse()
    {
        RejectSetting setting = WriteModuleSourceTool.resolveRejectSetting(null, true, false, () -> RejectLevel.MAJOR);
        assertNull(setting.error);
        assertEquals(RejectLevel.MAJOR, setting.level);
        assertTrue(setting.fromPreferences);
        Steps steps = new Steps();
        steps.report = report(entry(MarkerSeverity.MINOR, "doc-comment-type", 3)); //$NON-NLS-1$
        String answer = steps.finish(setting.level, true, setting.fromPreferences);
        assertTrue(answer, answer.contains("\nrejectOnNewMarkers: major\n")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("\nrejectOnNewMarkersSource: preferences\n")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("\nnewMarkerCheck: passed\n")); //$NON-NLS-1$
        assertEquals(0, steps.rollbacks.get());
    }

    @Test
    public void anExplicitNoneOverAnAllDefaultKeepsEvenAnErrorWithoutRollback()
    {
        RejectSetting setting = WriteModuleSourceTool.resolveRejectSetting("none", true, false, //$NON-NLS-1$
            () -> RejectLevel.ALL);
        assertNull(setting.error);
        assertFalse(setting.fromPreferences);
        Steps steps = new Steps();
        steps.report = report(entry(MarkerSeverity.ERRORS, "parse-error", 3)); //$NON-NLS-1$
        String answer = steps.finish(setting.level, true, setting.fromPreferences);
        assertTrue(answer, answer.contains("\nstatus: success\n")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("\nnewMarkerCount: 1\n")); //$NON-NLS-1$
        assertEquals(0, steps.rollbacks.get());
    }

    @Test
    public void anExplicitMajorWithoutWaitingIsRefusedBeforeProjectResolution()
    {
        RejectSetting setting = WriteModuleSourceTool.resolveRejectSetting("major", false, false, //$NON-NLS-1$
            () -> RejectLevel.ALL);
        JsonObject error = JsonParser.parseString(setting.error).getAsJsonObject();
        String message = error.get("error").getAsString(); //$NON-NLS-1$
        assertTrue(message, message.contains("rejectOnNewMarkers=major")); //$NON-NLS-1$
        assertTrue(message, message.contains("awaitMarkers=true")); //$NON-NLS-1$
        assertFalse(error.has("mutationCommitted")); //$NON-NLS-1$
    }

    /** The recorder of what the last steps of a write did, in order. */
    private static final class Steps
    {
        final List<String> log = new ArrayList<>();
        final AtomicInteger rollbacks = new AtomicInteger();
        ModuleRollback.Outcome outcome = ModuleRollback.Outcome.done(Collections.<String> emptyList());
        ModuleMarkers.Report report;

        String finish(RejectLevel level, boolean rollbackAvailable, boolean fromPreferences)
        {
            RejectSetting setting = new RejectSetting(level, fromPreferences, null);
            return WriteModuleSourceTool.finishGuardedWrite(level, rollbackAvailable, () -> {
                log.add("report"); //$NON-NLS-1$
                return report;
            }, () -> {
                log.add("rollback"); //$NON-NLS-1$
                rollbacks.incrementAndGet();
                return outcome;
            }, () -> {
                log.add("step"); //$NON-NLS-1$
                return AdoptedModuleState.Result.notApplicable();
            }, HASH, new GuardedResponses()
            {
                @Override
                public String success(AdoptedModuleState.Result moduleState, ModuleMarkers.Report markerReport,
                    NewMarkerGate.Decision decision)
                {
                    log.add("success"); //$NON-NLS-1$
                    return WriteModuleSourceTool.buildSuccessResponse(PROJECT, MODULE, "append", false, twoLines(), //$NON-NLS-1$
                        true, 1, HASH, null, moduleState, null, markerReport,
                        level == RejectLevel.NONE ? null
                            : new WriteModuleSourceTool.Guard(setting, decision, MODULE));
                }

                @Override
                public String rejected(ModuleMarkers.Report markerReport, NewMarkerGate.Decision decision,
                    ModuleRollback.Outcome rolledBack)
                {
                    log.add("rejected"); //$NON-NLS-1$
                    return WriteModuleSourceTool.rejectedResponse(PROJECT, MODULE, "append", false, setting, //$NON-NLS-1$
                        markerReport, decision, rolledBack, BEFORE_HASH);
                }
            });
        }
    }

    @Test
    public void levelNoneKeepsTheOrderAndTheAnswerByteForByte()
    {
        Steps steps = new Steps();
        steps.report = report(entry(MarkerSeverity.BLOCKER, "bad", 3)); //$NON-NLS-1$
        String answer = steps.finish(RejectLevel.NONE, true, false);
        // The adopted-module step first, then the report, as finishWrite always did; never a rollback.
        assertEquals(Arrays.asList("step", "report", "success"), steps.log); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals(0, steps.rollbacks.get());
        String before = WriteModuleSourceTool.finishWrite(HASH, AdoptedModuleState.Result::notApplicable,
            moduleState -> WriteModuleSourceTool.buildSuccessResponse(PROJECT, MODULE, "append", false, twoLines(), //$NON-NLS-1$
                true, 1, HASH, null, moduleState, null, steps.report));
        assertEquals(before, answer);
        for (String key : new String[] { "rejectOnNewMarkers", "newMarkerCheck", "rejectOnNewMarkersSource" }) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            assertFalse(key, answer.contains(key));
        }
    }

    @Test
    public void aRejectionReportsFirstThenRollsBackAndNeverRunsTheAdoptedStep()
    {
        Steps steps = new Steps();
        steps.report = report(entry(MarkerSeverity.BLOCKER, "bad", 3), entry(MarkerSeverity.MINOR, "low", 5)); //$NON-NLS-1$ //$NON-NLS-2$
        JsonObject json = JsonParser.parseString(steps.finish(RejectLevel.ERRORS, true, false)).getAsJsonObject();
        assertEquals(Arrays.asList("report", "rollback", "rejected"), steps.log); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertFalse(json.get("success").getAsBoolean()); //$NON-NLS-1$
        assertEquals("rejected", json.get("status").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("done", json.get("rollback").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(json.has("mutationCommitted")); //$NON-NLS-1$
        assertEquals(BEFORE_HASH, json.get("contentHash").getAsString()); //$NON-NLS-1$
        assertEquals(2, json.get("newMarkerCount").getAsInt()); //$NON-NLS-1$
        assertEquals(1, json.get("rejectingMarkerCount").getAsInt()); //$NON-NLS-1$
        assertEquals("errors", json.get("rejectOnNewMarkers").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("parameter", json.get("rejectOnNewMarkersSource").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(PROJECT, json.get("projectName").getAsString()); //$NON-NLS-1$
        assertEquals("CommonModule.OK", json.get("fqn").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Module", json.get("moduleType").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse("the answer names no file", json.has("modulePath")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("append", json.get("mode").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        JsonArray rows = json.getAsJsonArray("newMarkers"); //$NON-NLS-1$
        assertEquals(2, rows.size());
        assertEquals("BLOCKER", rows.get(0).getAsJsonObject().get("severity").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        String message = json.get("error").getAsString(); //$NON-NLS-1$
        assertTrue(message, message.startsWith("Rejected: the write added 1 new marker(s) at rejectOnNewMarkers=errors")); //$NON-NLS-1$
        assertTrue(message, message.contains("bad line 3: message of bad")); //$NON-NLS-1$
        assertTrue(message, message.contains("contentHash " + BEFORE_HASH)); //$NON-NLS-1$
        assertFalse(message, message.contains("message of low")); //$NON-NLS-1$
    }

    @Test
    public void aPreferencesLevelIsNamedAsTheSourceOfARejection()
    {
        Steps steps = new Steps();
        steps.report = report(entry(MarkerSeverity.BLOCKER, "bad", 3)); //$NON-NLS-1$
        JsonObject json = JsonParser.parseString(steps.finish(RejectLevel.ALL, true, true)).getAsJsonObject();
        assertEquals("preferences", json.get("rejectOnNewMarkersSource").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void aRefusedRollbackIsACommittedWriteWithItsReason()
    {
        Steps steps = new Steps();
        steps.report = report(entry(MarkerSeverity.BLOCKER, "bad", 3)); //$NON-NLS-1$
        steps.outcome = ModuleRollback.Outcome.refused(ModuleRollback.Reason.MODULE_CHANGED);
        JsonObject json = JsonParser.parseString(steps.finish(RejectLevel.ERRORS, true, false)).getAsJsonObject();
        assertTrue(json.get("mutationCommitted").getAsBoolean()); //$NON-NLS-1$
        assertEquals("refused", json.get("rollback").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("moduleChanged", json.get("rollbackReason").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(json.has("contentHash")); //$NON-NLS-1$
        assertFalse(json.has("status")); //$NON-NLS-1$
        assertTrue(json.get("error").getAsString().contains("NOT rolled back")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void aFailedRollbackIsACommittedWriteWithUnknownContent()
    {
        Steps steps = new Steps();
        steps.report = report(entry(MarkerSeverity.BLOCKER, "bad", 3)); //$NON-NLS-1$
        steps.outcome = ModuleRollback.Outcome.failed("disk full"); //$NON-NLS-1$
        JsonObject json = JsonParser.parseString(steps.finish(RejectLevel.ERRORS, true, false)).getAsJsonObject();
        assertTrue(json.get("mutationCommitted").getAsBoolean()); //$NON-NLS-1$
        assertEquals("failed", json.get("rollback").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("failed", json.get("rollbackReason").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(json.has("contentHash")); //$NON-NLS-1$
        String message = json.get("error").getAsString(); //$NON-NLS-1$
        assertTrue(message, message.contains("disk full")); //$NON-NLS-1$
        assertTrue(message, message.contains("read_module_source")); //$NON-NLS-1$
    }

    @Test
    public void aRollbackThatNeverGotItsRuleSaysItWasNotAttemptedAndKeepsTheMutationMarker()
    {
        ModuleMarkers.Report markers = report(entry(MarkerSeverity.BLOCKER, "bad", 3)); //$NON-NLS-1$
        NewMarkerGate.Decision decision = NewMarkerGate.decide(RejectLevel.ERRORS, markers, true);
        String busy = "the workspace lock on /P/Module.bsl was not free within 30 s; EDT is busy with: Build"; //$NON-NLS-1$
        JsonObject json = JsonParser.parseString(WriteModuleSourceTool.rejectedResponse(PROJECT, MODULE, "append", //$NON-NLS-1$
            false, new RejectSetting(RejectLevel.ERRORS, false, null), markers, decision,
            ModuleRollback.Outcome.busy(busy), BEFORE_HASH)).getAsJsonObject();
        assertTrue(json.get(ToolResult.KEY_MUTATION_COMMITTED).getAsBoolean());
        assertEquals("refused", json.get("rollback").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("workspaceBusy", json.get("rollbackReason").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        String message = json.get("error").getAsString(); //$NON-NLS-1$
        assertTrue(message, message.contains("NOT rolled back: " + busy + ". The rollback was not attempted and " //$NON-NLS-1$ //$NON-NLS-2$
            + "will not run later. The module holds the rejected text")); //$NON-NLS-1$
        assertTrue(message, message.contains("read_module_source")); //$NON-NLS-1$
        assertFalse(message, message.contains("saved again")); //$NON-NLS-1$
    }

    @Test
    public void aRejectedNewModuleSaysItWasRemovedAndCarriesNoHash()
    {
        ModuleMarkers.Report markers = report(entry(MarkerSeverity.BLOCKER, "bad", 3)); //$NON-NLS-1$
        NewMarkerGate.Decision decision = NewMarkerGate.decide(RejectLevel.ERRORS, markers, true);
        JsonObject json = JsonParser.parseString(WriteModuleSourceTool.rejectedResponse(PROJECT, MODULE, "replace", //$NON-NLS-1$
            false, new RejectSetting(RejectLevel.ERRORS, false, null), markers, decision,
            ModuleRollback.Outcome.done(Arrays.asList("src/CommonModules/OK")), null)).getAsJsonObject(); //$NON-NLS-1$
        assertTrue(json.get("newFile").getAsBoolean()); //$NON-NLS-1$
        assertFalse(json.has("contentHash")); //$NON-NLS-1$
        assertTrue(json.get("error").getAsString().contains("The new module was removed again")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(json.get("warning").getAsString().contains("src/CommonModules/OK")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void aRejectedCopyDoesNotOfferToFinishTheMove()
    {
        ModuleMarkers.Report markers = report(entry(MarkerSeverity.BLOCKER, "bad", 3)); //$NON-NLS-1$
        NewMarkerGate.Decision decision = NewMarkerGate.decide(RejectLevel.ERRORS, markers, true);
        String json = WriteModuleSourceTool.rejectedResponse(PROJECT, MODULE, "append", true, //$NON-NLS-1$
            new RejectSetting(RejectLevel.ERRORS, false, null), markers, decision,
            ModuleRollback.Outcome.done(Collections.<String> emptyList()), BEFORE_HASH);
        assertTrue(json, json.contains("the source module was not touched")); //$NON-NLS-1$
        assertFalse(json, json.contains("deleteMethods")); //$NON-NLS-1$
    }

    @Test
    public void aPassedCheckKeepsTheWriteAndSaysSo()
    {
        Steps steps = new Steps();
        steps.report = report(entry(MarkerSeverity.MINOR, "low", 5)); //$NON-NLS-1$
        String answer = steps.finish(RejectLevel.ERRORS, true, false);
        // With a level the report comes first, then the adopted-module step.
        assertEquals(Arrays.asList("report", "step", "success"), steps.log); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals(0, steps.rollbacks.get());
        assertTrue(answer, answer.contains("\nrejectOnNewMarkers: errors\n")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("\nrejectOnNewMarkersSource: parameter\n")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("\nnewMarkerCheck: passed\n")); //$NON-NLS-1$
        assertFalse(answer, answer.contains("newMarkerCheckReason")); //$NON-NLS-1$
        assertFalse(answer, answer.contains("warning")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("\nstatus: success\n")); //$NON-NLS-1$
    }

    @Test
    public void anUndecidedCheckKeepsTheWriteWithTheReasonAndTheInstruction()
    {
        Steps steps = new Steps();
        steps.report = ModuleMarkersTestEnvironment.report(null, Arrays.asList(entry(MarkerSeverity.BLOCKER, "bad", 3))); //$NON-NLS-1$
        String baseline = steps.finish(RejectLevel.ERRORS, true, false);
        assertEquals(0, steps.rollbacks.get());
        assertTrue(baseline, baseline.contains("\nnewMarkerCheck: undecided\n")); //$NON-NLS-1$
        assertTrue(baseline, baseline.contains("\nnewMarkerCheckReason: baselineUnknown\n")); //$NON-NLS-1$
        assertTrue(baseline, baseline.contains("The write was KEPT")); //$NON-NLS-1$
        // The warning is a quoted frontmatter value, so its own quotes are escaped there.
        assertTrue(baseline, baseline.contains("get_project_errors modules=[{\\\"fqn\\\":\\\"CommonModule.OK\\\"," //$NON-NLS-1$
            + "\\\"moduleType\\\":\\\"Module\\\"}]")); //$NON-NLS-1$

        Steps incomplete = new Steps();
        incomplete.report = ModuleMarkers.Report.uiThread(MODULE);
        String ui = incomplete.finish(RejectLevel.ERRORS, true, false);
        assertEquals(0, incomplete.rollbacks.get());
        assertTrue(ui, ui.contains("\nnewMarkerCheckReason: markersIncomplete\n")); //$NON-NLS-1$

        Steps noWayBack = new Steps();
        noWayBack.report = report(entry(MarkerSeverity.BLOCKER, "bad", 3)); //$NON-NLS-1$
        String unavailable = noWayBack.finish(RejectLevel.ERRORS, false, false);
        assertEquals(0, noWayBack.rollbacks.get());
        assertTrue(unavailable, unavailable.contains("\nnewMarkerCheckReason: rollbackUnavailable\n")); //$NON-NLS-1$
    }

    @Test
    public void aPreferencesLevelWithSkippedMarkersIsReportedAsSkipped()
    {
        Steps steps = new Steps();
        steps.report = ModuleMarkers.Report.skipped(MODULE);
        String answer = steps.finish(RejectLevel.ERRORS, true, true);
        assertEquals(0, steps.rollbacks.get());
        assertTrue(answer, answer.contains("\nnewMarkerCheck: skipped\n")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("\nrejectOnNewMarkersSource: preferences\n")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("Preferences default rejectOnNewMarkers=errors was not applied")); //$NON-NLS-1$
    }

    @Test
    public void theWarningOfAnUndecidedCheckJoinsTheOthers()
    {
        ModuleMarkers.Report markers = ModuleMarkers.Report.uiThread(MODULE);
        NewMarkerGate.Decision decision = NewMarkerGate.decide(RejectLevel.ALL, markers, true);
        String answer = WriteModuleSourceTool.buildSuccessResponse(PROJECT, MODULE, "append", false, twoLines(), //$NON-NLS-1$
            true, 1, HASH, null, AdoptedModuleState.Result.notApplicable(), null, markers,
            new WriteModuleSourceTool.Guard(new RejectSetting(RejectLevel.ALL, false, null), decision, MODULE));
        assertEquals(1, answer.split("\nwarning: ", -1).length - 1); //$NON-NLS-1$
    }
}
