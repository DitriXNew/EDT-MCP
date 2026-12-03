/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.preferences;

import static org.junit.Assert.*;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.eclipse.jface.preference.PreferenceStore;
import org.junit.Test;

import com.ditrix.edt.mcp.server.SseStreamRegistry;

/**
 * Tests for {@link ToolSettingsService} static utility methods.
 * Tests the parse/serialize logic, the stored-profile migrations and the tools/list_changed push
 * on a supplied store, without requiring an Eclipse runtime.
 */
public class ToolSettingsServiceTest
{
    private static final Set<String> ANALYSIS_ONLY_V4_ADDITIONS = Set.of(
        "adopt_metadata_object", //$NON-NLS-1$
        "build_external_objects", //$NON-NLS-1$
        "set_infobase_credentials", //$NON-NLS-1$
        "stop_profiling", //$NON-NLS-1$
        "get_outgoing_structures"); //$NON-NLS-1$

    private static final Set<String> CODE_REVIEW_V4_ADDITIONS = Set.of(
        "adopt_metadata_object", //$NON-NLS-1$
        "build_external_objects", //$NON-NLS-1$
        "set_infobase_credentials", //$NON-NLS-1$
        "stop_profiling"); //$NON-NLS-1$

    private static final Set<String> DEVELOPMENT_V4_ADDITIONS = Set.of(
        "stop_profiling"); //$NON-NLS-1$

    /* Written out here rather than read off the production constant, which is private. */
    private static final Set<String> READ_ONLY_V7_ADDITIONS = Set.of(
        "merge_rules", //$NON-NLS-1$
        "delete_project"); //$NON-NLS-1$

    private static final Set<String> READ_ONLY_V8_ADDITIONS = Set.of(
        "infobase_sessions"); //$NON-NLS-1$

    private static final Set<String> READ_ONLY_V9_ADDITIONS = Set.of(
        "cancel_job", //$NON-NLS-1$
        "delete_infobase", //$NON-NLS-1$
        "delete_metadata"); //$NON-NLS-1$

    private static final Set<String> READ_ONLY_V11_ADDITIONS = Set.of(
        "import_project_from_file"); //$NON-NLS-1$

    private static final Set<String> READ_ONLY_V12_ADDITIONS = Set.of(
        "export_configuration_to_file"); //$NON-NLS-1$

    private static final int VERSION_8_ANALYSIS_ONLY_DISABLED_COUNT = 58;

    private static final String VERSION_8_ANALYSIS_ONLY_DISABLED_SHA_256 =
        "85db78d4fadb917b224a2fd7347d498d722754a49875ce7783534b2e02ae442d"; //$NON-NLS-1$

    private static final int VERSION_8_CODE_REVIEW_DISABLED_COUNT = 44;

    private static final String VERSION_8_CODE_REVIEW_DISABLED_SHA_256 =
        "c7995178629e5ff1b9d37eb42fbdda04670c9f9cc790096c0386eb8b7d5ec467"; //$NON-NLS-1$

    /* Frozen v8 accounting baseline. Later migrated growth is registered, never added here. */
    private static final Set<String> VERSION_8_ANALYSIS_ONLY_DISABLED_FIXTURE = Set.of(
        "adopt_metadata_object", //$NON-NLS-1$
        "apply_quick_fix", //$NON-NLS-1$
        "ask_workmate", //$NON-NLS-1$
        "build_external_objects", //$NON-NLS-1$
        "create_infobase", //$NON-NLS-1$
        "create_launch_config", //$NON-NLS-1$
        "create_metadata", //$NON-NLS-1$
        "dcs", //$NON-NLS-1$
        "debug_status", //$NON-NLS-1$
        "debug_yaxunit_tests", //$NON-NLS-1$
        "delete_launch_config", //$NON-NLS-1$
        "delete_project", //$NON-NLS-1$
        "evaluate_expression", //$NON-NLS-1$
        "export_configuration_to_xml", //$NON-NLS-1$
        "generate_translation_strings", //$NON-NLS-1$
        "get_applications", //$NON-NLS-1$
        "get_form_layout_snapshot", //$NON-NLS-1$
        "get_form_screenshot", //$NON-NLS-1$
        "get_job_status", //$NON-NLS-1$
        "get_method_call_hierarchy", //$NON-NLS-1$
        "get_module_structure", //$NON-NLS-1$
        "get_outgoing_structures", //$NON-NLS-1$
        "get_profiling_results", //$NON-NLS-1$
        "get_symbol_info", //$NON-NLS-1$
        "get_template_screenshot", //$NON-NLS-1$
        "get_translation_project_info", //$NON-NLS-1$
        "get_variables", //$NON-NLS-1$
        "git", //$NON-NLS-1$
        "go_to_definition", //$NON-NLS-1$
        "import_configuration_from_xml", //$NON-NLS-1$
        "infobase_sessions", //$NON-NLS-1$
        "launch", //$NON-NLS-1$
        "list_breakpoints", //$NON-NLS-1$
        "list_configurations", //$NON-NLS-1$
        "list_modules", //$NON-NLS-1$
        "merge_rules", //$NON-NLS-1$
        "modify_metadata", //$NON-NLS-1$
        "read_method_source", //$NON-NLS-1$
        "read_module_source", //$NON-NLS-1$
        "remove_breakpoint", //$NON-NLS-1$
        "rename_metadata_object", //$NON-NLS-1$
        "resume", //$NON-NLS-1$
        "run_yaxunit_tests", //$NON-NLS-1$
        "search_in_code", //$NON-NLS-1$
        "set_breakpoint", //$NON-NLS-1$
        "set_error_breakpoint", //$NON-NLS-1$
        "set_infobase_credentials", //$NON-NLS-1$
        "set_variable", //$NON-NLS-1$
        "start_profiling", //$NON-NLS-1$
        "step", //$NON-NLS-1$
        "stop_profiling", //$NON-NLS-1$
        "terminate_launch", //$NON-NLS-1$
        "translate_configuration", //$NON-NLS-1$
        "update_database", //$NON-NLS-1$
        "validate_form_model", //$NON-NLS-1$
        "validate_query", //$NON-NLS-1$
        "wait_for_break", //$NON-NLS-1$
        "write_module_source"); //$NON-NLS-1$

    private static final Set<String> VERSION_8_CODE_REVIEW_DISABLED_FIXTURE = Set.of(
        "adopt_metadata_object", //$NON-NLS-1$
        "apply_quick_fix", //$NON-NLS-1$
        "ask_workmate", //$NON-NLS-1$
        "build_external_objects", //$NON-NLS-1$
        "create_infobase", //$NON-NLS-1$
        "create_launch_config", //$NON-NLS-1$
        "create_metadata", //$NON-NLS-1$
        "dcs", //$NON-NLS-1$
        "debug_status", //$NON-NLS-1$
        "debug_yaxunit_tests", //$NON-NLS-1$
        "delete_launch_config", //$NON-NLS-1$
        "delete_project", //$NON-NLS-1$
        "evaluate_expression", //$NON-NLS-1$
        "export_configuration_to_xml", //$NON-NLS-1$
        "generate_translation_strings", //$NON-NLS-1$
        "get_applications", //$NON-NLS-1$
        "get_job_status", //$NON-NLS-1$
        "get_profiling_results", //$NON-NLS-1$
        "get_translation_project_info", //$NON-NLS-1$
        "get_variables", //$NON-NLS-1$
        "git", //$NON-NLS-1$
        "import_configuration_from_xml", //$NON-NLS-1$
        "infobase_sessions", //$NON-NLS-1$
        "launch", //$NON-NLS-1$
        "list_breakpoints", //$NON-NLS-1$
        "list_configurations", //$NON-NLS-1$
        "merge_rules", //$NON-NLS-1$
        "modify_metadata", //$NON-NLS-1$
        "remove_breakpoint", //$NON-NLS-1$
        "rename_metadata_object", //$NON-NLS-1$
        "resume", //$NON-NLS-1$
        "run_yaxunit_tests", //$NON-NLS-1$
        "set_breakpoint", //$NON-NLS-1$
        "set_error_breakpoint", //$NON-NLS-1$
        "set_infobase_credentials", //$NON-NLS-1$
        "set_variable", //$NON-NLS-1$
        "start_profiling", //$NON-NLS-1$
        "step", //$NON-NLS-1$
        "stop_profiling", //$NON-NLS-1$
        "terminate_launch", //$NON-NLS-1$
        "translate_configuration", //$NON-NLS-1$
        "update_database", //$NON-NLS-1$
        "wait_for_break", //$NON-NLS-1$
        "write_module_source"); //$NON-NLS-1$

    /* Independent first-release fixtures: never derive these from the production constants. */
    private static final Set<String> FIRST_RELEASE_ANALYSIS_ONLY_SHAPE = Set.of(
        "debug_launch", //$NON-NLS-1$
        "debug_status", //$NON-NLS-1$
        "debug_yaxunit_tests", //$NON-NLS-1$
        "evaluate_expression", //$NON-NLS-1$
        "get_applications", //$NON-NLS-1$
        "get_form_screenshot", //$NON-NLS-1$
        "get_method_call_hierarchy", //$NON-NLS-1$
        "get_module_structure", //$NON-NLS-1$
        "get_profiling_results", //$NON-NLS-1$
        "get_symbol_info", //$NON-NLS-1$
        "get_variables", //$NON-NLS-1$
        "go_to_definition", //$NON-NLS-1$
        "list_breakpoints", //$NON-NLS-1$
        "list_modules", //$NON-NLS-1$
        "read_method_source", //$NON-NLS-1$
        "read_module_source", //$NON-NLS-1$
        "remove_breakpoint", //$NON-NLS-1$
        "rename_metadata_object", //$NON-NLS-1$
        "resume", //$NON-NLS-1$
        "run_yaxunit_tests", //$NON-NLS-1$
        "search_in_code", //$NON-NLS-1$
        "set_breakpoint", //$NON-NLS-1$
        "start_profiling", //$NON-NLS-1$
        "step", //$NON-NLS-1$
        "update_database", //$NON-NLS-1$
        "validate_query", //$NON-NLS-1$
        "wait_for_break", //$NON-NLS-1$
        "write_module_source"); //$NON-NLS-1$

    private static final Set<String> FIRST_RELEASE_CODE_REVIEW_SHAPE = Set.of(
        "debug_launch", //$NON-NLS-1$
        "debug_status", //$NON-NLS-1$
        "debug_yaxunit_tests", //$NON-NLS-1$
        "evaluate_expression", //$NON-NLS-1$
        "get_applications", //$NON-NLS-1$
        "get_profiling_results", //$NON-NLS-1$
        "get_variables", //$NON-NLS-1$
        "list_breakpoints", //$NON-NLS-1$
        "remove_breakpoint", //$NON-NLS-1$
        "rename_metadata_object", //$NON-NLS-1$
        "resume", //$NON-NLS-1$
        "run_yaxunit_tests", //$NON-NLS-1$
        "set_breakpoint", //$NON-NLS-1$
        "start_profiling", //$NON-NLS-1$
        "step", //$NON-NLS-1$
        "update_database", //$NON-NLS-1$
        "wait_for_break", //$NON-NLS-1$
        "write_module_source"); //$NON-NLS-1$

    private static final Set<String> FIRST_RELEASE_DEVELOPMENT_SHAPE = Set.of(
        "debug_status", //$NON-NLS-1$
        "debug_yaxunit_tests", //$NON-NLS-1$
        "evaluate_expression", //$NON-NLS-1$
        "get_profiling_results", //$NON-NLS-1$
        "get_variables", //$NON-NLS-1$
        "list_breakpoints", //$NON-NLS-1$
        "remove_breakpoint", //$NON-NLS-1$
        "resume", //$NON-NLS-1$
        "set_breakpoint", //$NON-NLS-1$
        "start_profiling", //$NON-NLS-1$
        "step", //$NON-NLS-1$
        "wait_for_break"); //$NON-NLS-1$

    // === parseDisabledTools ===

    @Test
    public void testParseEmpty()
    {
        Set<String> result = ToolSettingsService.parseDisabledTools("");
        assertNotNull(result);
        assertTrue(result.isEmpty());
    }

    @Test
    public void testParseNull()
    {
        Set<String> result = ToolSettingsService.parseDisabledTools(null);
        assertNotNull(result);
        assertTrue(result.isEmpty());
    }

    @Test
    public void testParseBlank()
    {
        Set<String> result = ToolSettingsService.parseDisabledTools("   ");
        assertNotNull(result);
        assertTrue(result.isEmpty());
    }

    @Test
    public void testParseSingleTool()
    {
        Set<String> result = ToolSettingsService.parseDisabledTools("get_edt_version");
        assertEquals(1, result.size());
        assertTrue(result.contains("get_edt_version"));
    }

    @Test
    public void testParseMultipleTools()
    {
        Set<String> result = ToolSettingsService.parseDisabledTools(
            "get_edt_version,list_projects,set_breakpoint");
        assertEquals(3, result.size());
        assertTrue(result.contains("get_edt_version"));
        assertTrue(result.contains("list_projects"));
        assertTrue(result.contains("set_breakpoint"));
    }

    @Test
    public void testParseTrimsWhitespace()
    {
        Set<String> result = ToolSettingsService.parseDisabledTools(
            " get_edt_version , list_projects ");
        assertEquals(2, result.size());
        assertTrue(result.contains("get_edt_version"));
        assertTrue(result.contains("list_projects"));
    }

    @Test
    public void testParseSkipsEmptyEntries()
    {
        Set<String> result = ToolSettingsService.parseDisabledTools(
            "get_edt_version,,list_projects,");
        assertEquals(2, result.size());
        assertTrue(result.contains("get_edt_version"));
        assertTrue(result.contains("list_projects"));
    }

    // === serializeDisabledTools ===

    @Test
    public void testSerializeEmpty()
    {
        String result = ToolSettingsService.serializeDisabledTools(Collections.emptySet());
        assertEquals("", result);
    }

    @Test
    public void testSerializeNull()
    {
        String result = ToolSettingsService.serializeDisabledTools(null);
        assertEquals("", result);
    }

    @Test
    public void testSerializeSingleTool()
    {
        String result = ToolSettingsService.serializeDisabledTools(Set.of("get_edt_version"));
        assertEquals("get_edt_version", result);
    }

    @Test
    public void testSerializeMultipleToolsSorted()
    {
        String result = ToolSettingsService.serializeDisabledTools(
            Set.of("set_breakpoint", "get_edt_version", "list_projects"));
        assertEquals("get_edt_version,list_projects,set_breakpoint", result);
    }

    // === Roundtrip ===

    @Test
    public void testRoundtripEmpty()
    {
        Set<String> original = Set.of();
        String serialized = ToolSettingsService.serializeDisabledTools(original);
        Set<String> parsed = ToolSettingsService.parseDisabledTools(serialized);
        assertEquals(original, parsed);
    }

    @Test
    public void testRoundtripMultiple()
    {
        Set<String> original = Set.of("get_edt_version", "list_projects", "set_breakpoint");
        String serialized = ToolSettingsService.serializeDisabledTools(original);
        Set<String> parsed = ToolSettingsService.parseDisabledTools(serialized);
        assertEquals(original, parsed);
    }

    @Test
    public void testRoundtripPresetDisabledTools()
    {
        for (ToolPreset preset : ToolPreset.values())
        {
            Set<String> disabled = preset.getDisabledTools();
            if (disabled == null)
            {
                continue;
            }
            String serialized = ToolSettingsService.serializeDisabledTools(disabled);
            Set<String> parsed = ToolSettingsService.parseDisabledTools(serialized);
            assertEquals("Roundtrip failed for preset " + preset.name(), disabled, parsed);
        }
    }

    @Test
    public void testMigrationAddsTheDefaultOffToolToAnExistingStoredList()
    {
        PreferenceStore store = storedDisabledToolsWithoutMigrationKey(
            Set.of("launch", "run_yaxunit_tests")); //$NON-NLS-1$ //$NON-NLS-2$

        ToolSettingsService.ensureMigratedForTest(store);

        Set<String> disabled = disabledTools(store);
        assertTrue("the migration must add git: " + disabled, disabled.contains("git")); //$NON-NLS-1$
        assertTrue("it must keep what the user chose: " + disabled,
            disabled.contains("launch") && disabled.contains("run_yaxunit_tests")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(PreferenceConstants.TOOL_PREFS_MIGRATION_VERSION,
            store.getInt(PreferenceConstants.PREF_TOOL_PREFS_MIGRATION));
    }

    @Test
    public void testAskWorkmateIsOffByDefaultAndOnUpgrade()
    {
        assertTrue("the shipped default must disable ask_workmate",
            ToolSettingsService.parseDisabledTools(PreferenceConstants.DEFAULT_DISABLED_TOOLS)
                .contains("ask_workmate")); //$NON-NLS-1$

        PreferenceStore store = storedDisabledTools(Set.of("launch"), 2); //$NON-NLS-1$

        ToolSettingsService.ensureMigratedForTest(store);

        Set<String> disabled = disabledTools(store);
        assertTrue("the upgrade must disable ask_workmate: " + disabled,
            disabled.contains("ask_workmate")); //$NON-NLS-1$
        assertFalse("the earlier git migration must not rerun: " + disabled,
            disabled.contains("git")); //$NON-NLS-1$
    }

    @Test
    public void testMigrationToVersion2DoesNotReAddGitRemovedAfterVersion1()
    {
        PreferenceStore store = storedDisabledTools(Set.of("launch"), 1); //$NON-NLS-1$

        ToolSettingsService.ensureMigratedForTest(store);

        Set<String> disabled = disabledTools(store);
        assertFalse("a git choice made after version 1 must survive: " + disabled,
            disabled.contains("git")); //$NON-NLS-1$
        assertEquals(PreferenceConstants.TOOL_PREFS_MIGRATION_VERSION,
            store.getInt(PreferenceConstants.PREF_TOOL_PREFS_MIGRATION));
    }

    @Test
    public void testMigrationDoesNotTouchAStoreAlreadyAtCurrentVersion()
    {
        Set<String> selection = Set.of("launch"); //$NON-NLS-1$
        PreferenceStore store = storedDisabledTools(selection,
            PreferenceConstants.TOOL_PREFS_MIGRATION_VERSION);

        ToolSettingsService.ensureMigratedForTest(store);

        assertEquals(selection, disabledTools(store));
    }

    @Test
    public void testVersion2MigrationLeavesAnOverlappingCustomSelectionWithoutQuickFix()
    {
        PreferenceStore store = storedDisabledTools(
            Set.of("launch", "run_yaxunit_tests"), 1); //$NON-NLS-1$ //$NON-NLS-2$

        ToolSettingsService.ensureMigratedForTest(store);

        assertFalse("a partial overlap must not gain apply_quick_fix: " + disabledTools(store),
            disabledTools(store).contains("apply_quick_fix")); //$NON-NLS-1$
    }

    @Test
    public void testVersion2RecognizesFirstReleaseCodeReviewAtVersion1()
    {
        Set<String> afterVersion1 = new HashSet<>(FIRST_RELEASE_CODE_REVIEW_SHAPE);
        afterVersion1.add("git"); //$NON-NLS-1$
        PreferenceStore store = storedDisabledTools(afterVersion1, 1);

        ToolSettingsService.ensureMigratedForTest(store);

        Set<String> disabled = disabledTools(store);
        assertTrue("version 2 must add apply_quick_fix: " + disabled,
            disabled.contains("apply_quick_fix")); //$NON-NLS-1$
        assertTrue("version 2 must preserve git from version 1: " + disabled,
            disabled.contains("git")); //$NON-NLS-1$
    }

    @Test
    public void testVersion2RecognizesFirstReleaseAnalysisOnlyAtVersion1()
    {
        Set<String> afterVersion1 = new HashSet<>(FIRST_RELEASE_ANALYSIS_ONLY_SHAPE);
        afterVersion1.add("git"); //$NON-NLS-1$
        PreferenceStore store = storedDisabledTools(afterVersion1, 1);

        ToolSettingsService.ensureMigratedForTest(store);

        assertTrue("version 2 must add apply_quick_fix to Analysis Only: "
            + disabledTools(store), disabledTools(store).contains("apply_quick_fix")); //$NON-NLS-1$
    }

    @Test
    public void testVersion2RecognizesCodeReviewTheUserTightenedFurther()
    {
        Set<String> tightened = new HashSet<>(FIRST_RELEASE_CODE_REVIEW_SHAPE);
        tightened.add("get_form_screenshot"); //$NON-NLS-1$
        PreferenceStore store = storedDisabledTools(tightened, 1);

        ToolSettingsService.ensureMigratedForTest(store);

        Set<String> disabled = disabledTools(store);
        assertTrue("a tightened Code Review profile must gain apply_quick_fix: " + disabled,
            disabled.contains("apply_quick_fix")); //$NON-NLS-1$
        assertTrue("the user's extra disabled tool must survive: " + disabled,
            disabled.contains("get_form_screenshot")); //$NON-NLS-1$
    }

    @Test
    public void testVersion2RecognizesAnalysisOnlyTheUserTightenedFurther()
    {
        Set<String> tightened = new HashSet<>(FIRST_RELEASE_ANALYSIS_ONLY_SHAPE);
        tightened.add("get_markers"); //$NON-NLS-1$
        PreferenceStore store = storedDisabledTools(tightened, 1);

        ToolSettingsService.ensureMigratedForTest(store);

        Set<String> disabled = disabledTools(store);
        assertTrue("a tightened Analysis Only profile must gain apply_quick_fix: " + disabled,
            disabled.contains("apply_quick_fix")); //$NON-NLS-1$
        assertTrue("the user's extra disabled tool must survive: " + disabled,
            disabled.contains("get_markers")); //$NON-NLS-1$
    }

    @Test
    public void testVersion2LeavesASelectionMissingOneRecognitionToolAlone()
    {
        Set<String> almostCodeReview = new HashSet<>(FIRST_RELEASE_CODE_REVIEW_SHAPE);
        almostCodeReview.remove("wait_for_break"); //$NON-NLS-1$
        PreferenceStore store = storedDisabledTools(almostCodeReview, 1);

        ToolSettingsService.ensureMigratedForTest(store);

        assertFalse("a selection short of the frozen shape must not gain apply_quick_fix: "
            + disabledTools(store), disabledTools(store).contains("apply_quick_fix")); //$NON-NLS-1$
    }

    @Test
    public void testVersion4ChecksAnalysisOnlyBeforeCodeReview()
    {
        PreferenceStore store = storedDisabledTools(FIRST_RELEASE_ANALYSIS_ONLY_SHAPE, 3);

        ToolSettingsService.ensureMigratedForTest(store);

        assertTrue("the most-specific match must add the Analysis Only-only addition",
            disabledTools(store).contains("get_outgoing_structures")); //$NON-NLS-1$
    }

    @Test
    public void testMigrationRecognitionIgnoresStaleStoredNames()
    {
        Set<String> withStaleName = new HashSet<>(FIRST_RELEASE_CODE_REVIEW_SHAPE);
        withStaleName.add("removed_historical_tool"); //$NON-NLS-1$
        PreferenceStore store = storedDisabledTools(withStaleName, 1);

        ToolSettingsService.ensureMigratedForTest(store);

        Set<String> disabled = disabledTools(store);
        assertTrue("a stale name must not prevent recognition: " + disabled,
            disabled.contains("apply_quick_fix")); //$NON-NLS-1$
        assertTrue("migration must preserve stale stored names: " + disabled,
            disabled.contains("removed_historical_tool")); //$NON-NLS-1$
    }

    @Test
    public void testFirstReleaseCodeReviewDisablesDangerousToolsAcrossEveryMigration()
    {
        PreferenceStore store = storedDisabledToolsWithoutMigrationKey(
            FIRST_RELEASE_CODE_REVIEW_SHAPE);
        assertFalse(store.contains(PreferenceConstants.PREF_TOOL_PREFS_MIGRATION));

        ToolSettingsService.ensureMigratedForTest(store);

        Set<String> disabled = disabledTools(store);
        assertTrue("version 1 must add git: " + disabled, disabled.contains("git")); //$NON-NLS-1$
        assertTrue("version 2 must add apply_quick_fix: " + disabled,
            disabled.contains("apply_quick_fix")); //$NON-NLS-1$
        assertTrue("version 3 must add ask_workmate: " + disabled,
            disabled.contains("ask_workmate")); //$NON-NLS-1$
        assertTrue("version 4 must add every Code Review addition: " + disabled,
            disabled.containsAll(CODE_REVIEW_V4_ADDITIONS));
        assertTrue("version 6 must add the destructive tools it missed: " + disabled,
            disabled.containsAll(READ_ONLY_V7_ADDITIONS));
        assertTrue("version 8 must add infobase_sessions: " + disabled, //$NON-NLS-1$
            disabled.containsAll(READ_ONLY_V8_ADDITIONS));
        assertTrue("version 9 must add self-declared destructive tools: " + disabled, //$NON-NLS-1$
            disabled.containsAll(READ_ONLY_V9_ADDITIONS));
        // matchPreset is deliberately not asserted: migration is minimal and the live preset has
        // grown, so this safely migrated first-release store is legitimately CUSTOM.
    }

    @Test
    public void testFirstReleaseAnalysisOnlyDisablesDangerousToolsAcrossEveryMigration()
    {
        PreferenceStore store = storedDisabledToolsWithoutMigrationKey(
            FIRST_RELEASE_ANALYSIS_ONLY_SHAPE);
        assertFalse(store.contains(PreferenceConstants.PREF_TOOL_PREFS_MIGRATION));

        ToolSettingsService.ensureMigratedForTest(store);

        Set<String> disabled = disabledTools(store);
        assertTrue("version 1 must add git: " + disabled, disabled.contains("git")); //$NON-NLS-1$
        assertTrue("version 2 must add apply_quick_fix: " + disabled,
            disabled.contains("apply_quick_fix")); //$NON-NLS-1$
        assertTrue("version 3 must add ask_workmate: " + disabled,
            disabled.contains("ask_workmate")); //$NON-NLS-1$
        assertTrue("version 4 must add every Analysis Only addition: " + disabled,
            disabled.containsAll(ANALYSIS_ONLY_V4_ADDITIONS));
        assertTrue("version 6 must add the destructive tools it missed: " + disabled,
            disabled.containsAll(READ_ONLY_V7_ADDITIONS));
        assertTrue("version 8 must add infobase_sessions: " + disabled, //$NON-NLS-1$
            disabled.containsAll(READ_ONLY_V8_ADDITIONS));
        assertTrue("version 9 must add self-declared destructive tools: " + disabled, //$NON-NLS-1$
            disabled.containsAll(READ_ONLY_V9_ADDITIONS));
        // matchPreset is deliberately not asserted: migration is minimal and the live preset has
        // grown, so this safely migrated first-release store is legitimately CUSTOM.
    }

    @Test
    public void testFirstReleaseDevelopmentDisablesDangerousToolsAcrossEveryMigration()
    {
        PreferenceStore store = storedDisabledToolsWithoutMigrationKey(
            FIRST_RELEASE_DEVELOPMENT_SHAPE);
        assertFalse(store.contains(PreferenceConstants.PREF_TOOL_PREFS_MIGRATION));

        ToolSettingsService.ensureMigratedForTest(store);

        Set<String> disabled = disabledTools(store);
        assertTrue("version 1 must add git: " + disabled, disabled.contains("git")); //$NON-NLS-1$
        assertTrue("version 3 must add ask_workmate: " + disabled,
            disabled.contains("ask_workmate")); //$NON-NLS-1$
        assertTrue("version 4 must add every Development addition: " + disabled,
            disabled.containsAll(DEVELOPMENT_V4_ADDITIONS));
        assertFalse("Development is writable, so quick fixes stay enabled: " + disabled,
            disabled.contains("apply_quick_fix")); //$NON-NLS-1$
        assertFalse("Development authors merge rules, so version 6 owes it nothing: " + disabled,
            disabled.contains("merge_rules")); //$NON-NLS-1$
        // matchPreset is deliberately not asserted: migration is minimal and the live preset has
        // grown, so this safely migrated first-release store is legitimately CUSTOM.
    }

    @Test
    public void testVersion4RecognizesCodeReviewStoreFromBeforeSetVariable()
    {
        assertFalse(FIRST_RELEASE_CODE_REVIEW_SHAPE.contains("set_variable")); //$NON-NLS-1$
        PreferenceStore store = storedDisabledTools(FIRST_RELEASE_CODE_REVIEW_SHAPE, 3);

        ToolSettingsService.ensureMigratedForTest(store);

        assertTrue("a pre-set_variable Code Review store must gain every version 4 addition",
            disabledTools(store).containsAll(CODE_REVIEW_V4_ADDITIONS));
    }

    @Test
    public void testVersion4RecognizesCodeReviewWhenUserReEnabledApplyQuickFix()
    {
        Set<String> beforeVersion4 = currentPresetBeforeVersion4(
            ToolPreset.CODE_REVIEW, CODE_REVIEW_V4_ADDITIONS);
        beforeVersion4.remove("apply_quick_fix"); //$NON-NLS-1$
        PreferenceStore store = storedDisabledTools(beforeVersion4, 3);

        ToolSettingsService.ensureMigratedForTest(store);

        Set<String> disabled = disabledTools(store);
        assertTrue("version 4 additions must still be applied: " + disabled,
            disabled.containsAll(CODE_REVIEW_V4_ADDITIONS));
        assertFalse("version 4 must not re-disable apply_quick_fix: " + disabled,
            disabled.contains("apply_quick_fix")); //$NON-NLS-1$
    }

    @Test
    public void testVersion4LeavesOverlappingSelectionWithoutAnyFrozenShapeUntouched()
    {
        Set<String> overlap = new HashSet<>(FIRST_RELEASE_CODE_REVIEW_SHAPE);
        overlap.remove("wait_for_break"); //$NON-NLS-1$
        PreferenceStore store = storedDisabledTools(overlap, 3);

        ToolSettingsService.ensureMigratedForTest(store);

        // The version 5 rename is orthogonal to shape recognition and applies to any stored list,
        // so the expectation is the SAME selection spelled with the current tool name - not a free
        // pass for version 4 to add anything.
        Set<String> expected = new HashSet<>(overlap);
        expected.remove("debug_launch"); //$NON-NLS-1$
        expected.add("launch"); //$NON-NLS-2$
        expected.add("get_form_screenshot"); // The universal v15 opt-in migration.
        assertEquals(expected, disabledTools(store));
    }

    @Test
    public void testVersion4RestoresCurrentAnalysisOnlyPreset()
    {
        assertVersion4RestoresCurrentPreset(
            ToolPreset.ANALYSIS_ONLY, ANALYSIS_ONLY_V4_ADDITIONS);
    }

    @Test
    public void testVersion4RestoresCurrentCodeReviewPreset()
    {
        assertVersion4RestoresCurrentPreset(
            ToolPreset.CODE_REVIEW, CODE_REVIEW_V4_ADDITIONS);
    }

    @Test
    public void testVersion4RestoresCurrentDevelopmentPreset()
    {
        assertVersion4RestoresCurrentPreset(
            ToolPreset.DEVELOPMENT, DEVELOPMENT_V4_ADDITIONS);
    }

    @Test
    public void testVersion4RecognizesCodeReviewWithDefaultDisabledGitEnabled()
    {
        Set<String> beforeVersion4 = currentPresetBeforeVersion4(
            ToolPreset.CODE_REVIEW, CODE_REVIEW_V4_ADDITIONS);
        beforeVersion4.remove("git"); //$NON-NLS-1$
        PreferenceStore store = storedDisabledTools(beforeVersion4, 3);

        ToolSettingsService.ensureMigratedForTest(store);

        Set<String> disabled = disabledTools(store);
        assertTrue(disabled.containsAll(CODE_REVIEW_V4_ADDITIONS));
        assertFalse("the migration must preserve the user's enabled git choice: " + disabled,
            disabled.contains("git")); //$NON-NLS-1$
    }

    @Test
    public void testFrozenRecognitionShapesRemainSubsetsOfCurrentPresets()
    {
        assertRecognitionShapeStillDisabled(ToolPreset.ANALYSIS_ONLY,
            ToolSettingsService.ANALYSIS_ONLY_RECOGNITION_SHAPE);
        assertRecognitionShapeStillDisabled(ToolPreset.CODE_REVIEW,
            ToolSettingsService.CODE_REVIEW_RECOGNITION_SHAPE);
        assertRecognitionShapeStillDisabled(ToolPreset.DEVELOPMENT,
            ToolSettingsService.DEVELOPMENT_RECOGNITION_SHAPE);
    }

    @Test
    public void testReadOnlyPresetGrowthAfterVersion8HasRegisteredMigration()
    {
        assertReadOnlyPresetGrowthAccountedFor(ToolPreset.ANALYSIS_ONLY,
            VERSION_8_ANALYSIS_ONLY_DISABLED_FIXTURE,
            VERSION_8_ANALYSIS_ONLY_DISABLED_COUNT,
            VERSION_8_ANALYSIS_ONLY_DISABLED_SHA_256,
            ToolSettingsService.ANALYSIS_ONLY_MIGRATION_ADDITIONS_BY_VERSION,
            8);
        assertReadOnlyPresetGrowthAccountedFor(ToolPreset.CODE_REVIEW,
            VERSION_8_CODE_REVIEW_DISABLED_FIXTURE,
            VERSION_8_CODE_REVIEW_DISABLED_COUNT,
            VERSION_8_CODE_REVIEW_DISABLED_SHA_256,
            ToolSettingsService.CODE_REVIEW_MIGRATION_ADDITIONS_BY_VERSION,
            8);
    }

    @Test
    public void testVersion19DisablesNavigationForStoredAnalysisOnlyAndPreservesOwnerEdits()
    {
        PreferenceStore store = storedDisabledTools(Set.of("owner_disabled", "write_module_source"), 18);
        store.setValue(PreferenceConstants.PREF_TOOL_PRESET_ID, ToolPreset.ANALYSIS_ONLY.getId());

        ToolSettingsService.ensureMigratedForTest(store);

        assertEquals(Set.of("owner_disabled", "write_module_source", "open_editor", "clone_metadata_object",
            "sort_metadata", "edt_dialog", "standalone_server", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                "manage_profiling_results", "manage_tech_log", //$NON-NLS-1$ //$NON-NLS-2$
                "template_content", "import_existing_project", //$NON-NLS-1$ //$NON-NLS-2$
                "set_extension_base_project", "set_extension_object_mapping"), //$NON-NLS-1$ //$NON-NLS-2$
                disabledTools(store));
        assertEquals(ToolPreset.ANALYSIS_ONLY.getId(), store.getString(PreferenceConstants.PREF_TOOL_PRESET_ID));
        assertEquals(PreferenceConstants.TOOL_PREFS_MIGRATION_VERSION,
            store.getInt(PreferenceConstants.PREF_TOOL_PREFS_MIGRATION));
    }

    @Test
    public void testLaterMigrationsLeaveNavigationOptInsAndOtherProvenanceAlone()
    {
        for (String presetId : new String[] {null, ToolPreset.CUSTOM.getId(), ToolPreset.CODE_REVIEW.getId(),
            ToolPreset.DEVELOPMENT.getId(), ToolPreset.ALL_TOOLS.getId()})
        {
            PreferenceStore store = storedDisabledTools(Set.of("owner_disabled"), 18);
            if (presetId != null)
            {
                store.setValue(PreferenceConstants.PREF_TOOL_PRESET_ID, presetId);
            }

            ToolSettingsService.ensureMigratedForTest(store);

            Set<String> expected = ToolPreset.CODE_REVIEW.getId().equals(presetId)
                ? Set.of("owner_disabled", "clone_metadata_object", //$NON-NLS-1$ //$NON-NLS-2$
                    "sort_metadata", "edt_dialog", "standalone_server", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    "manage_profiling_results", "manage_tech_log", //$NON-NLS-1$ //$NON-NLS-2$
                    "template_content", "import_existing_project", //$NON-NLS-1$ //$NON-NLS-2$
                    "set_extension_base_project", "set_extension_object_mapping") //$NON-NLS-1$ //$NON-NLS-2$
                : Set.of("owner_disabled");
            assertEquals("Profile " + presetId, expected, disabledTools(store));
            assertEquals(PreferenceConstants.TOOL_PREFS_MIGRATION_VERSION,
                store.getInt(PreferenceConstants.PREF_TOOL_PREFS_MIGRATION));
            assertEquals(presetId == null ? "" : presetId,
                store.getString(PreferenceConstants.PREF_TOOL_PRESET_ID));
        }
    }

    @Test
    public void testVersion24DisablesCaptureOnlyForStoredReadOnlyPromiseAndRunsOnce()
    {
        for (String preset : new String[] {"analysis-only", "code-review", "custom", "development", "all-tools"})
        {
            PreferenceStore store = storedDisabledTools(Set.of("owner_disabled"), 23);
            store.setValue(PreferenceConstants.PREF_TOOL_PRESET_ID, preset);
            ToolSettingsService.ensureMigratedForTest(store);
            Set<String> expected = preset.equals("analysis-only") || preset.equals("code-review")
                ? Set.of("owner_disabled", "manage_profiling_results", //$NON-NLS-1$ //$NON-NLS-2$
                    "manage_tech_log", "template_content", //$NON-NLS-1$ //$NON-NLS-2$
                    "import_existing_project", "set_extension_base_project", //$NON-NLS-1$ //$NON-NLS-2$
                    "set_extension_object_mapping") : Set.of("owner_disabled"); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals(preset, expected, disabledTools(store));
            assertEquals(preset, store.getString(PreferenceConstants.PREF_TOOL_PRESET_ID));
            store.setValue(PreferenceConstants.PREF_DISABLED_TOOLS, "owner_disabled");
            ToolSettingsService.ensureMigratedForTest(store);
            assertEquals("A deliberate re-enable after migration must survive", Set.of("owner_disabled"), disabledTools(store));
        }
    }

    @Test
    public void testTemplateContentMigrationHonorsExplicitMetadataWriterDisable()
    {
        PreferenceStore store = storedDisabledTools(Set.of("modify_metadata"), 24);
        store.setValue(PreferenceConstants.PREF_TOOL_PRESET_ID, ToolPreset.CUSTOM.getId());
        ToolSettingsService.ensureMigratedForTest(store);
        assertEquals(Set.of("modify_metadata", "template_content", //$NON-NLS-1$ //$NON-NLS-2$
            "set_extension_object_mapping"), disabledTools(store)); //$NON-NLS-1$
    }

    @Test
    public void testVersion19DoesNotDisableNavigationAgainAfterDeliberateReenable()
    {
        PreferenceStore store = storedDisabledTools(Set.of("owner_disabled"), 18);
        store.setValue(PreferenceConstants.PREF_TOOL_PRESET_ID, ToolPreset.ANALYSIS_ONLY.getId());
        ToolSettingsService.ensureMigratedForTest(store);
        assertTrue(disabledTools(store).contains("open_editor"));
        store.setValue(PreferenceConstants.PREF_DISABLED_TOOLS,
            ToolSettingsService.serializeDisabledTools(Set.of("owner_disabled")));
        int[] writes = {0};
        store.addPropertyChangeListener(event -> writes[0]++);

        ToolSettingsService.ensureMigratedForTest(store);

        assertEquals(Set.of("owner_disabled"), disabledTools(store));
        assertEquals(0, writes[0]);
        assertEquals(PreferenceConstants.TOOL_PREFS_MIGRATION_VERSION,
            store.getInt(PreferenceConstants.PREF_TOOL_PREFS_MIGRATION));
    }

    @Test
    public void testBehavioralRatchetChecksOnlyNamesUniqueToOneMigration()
    {
        Map<Integer, Set<String>> migrations = Map.of(
            8, Set.of("earlier_marker"), //$NON-NLS-1$
            9, Set.of(
                "earlier_marker", //$NON-NLS-1$
                "shared_later", //$NON-NLS-1$
                "unique_to_nine", //$NON-NLS-1$
                "already_frozen"), //$NON-NLS-1$
            10, Set.of("shared_later")); //$NON-NLS-1$

        assertEquals(Set.of("unique_to_nine"), //$NON-NLS-1$
            additionsUniqueToVersion(Set.of("already_frozen"), migrations, 9)); //$NON-NLS-1$
    }

    /**
     * Disabling a tool removes it from {@code tools/list}, and the server advertises
     * {@code tools.listChanged}, so it must say so on the open SSE streams (#576).
     */
    @Test
    public void testDisablingAToolNotifiesClientsThatToolsListChanged()
    {
        PreferenceStore store = storedDisabledTools(Set.of("git"), //$NON-NLS-1$
            PreferenceConstants.TOOL_PREFS_MIGRATION_VERSION);

        assertTrue("a widened disabled set must report the change", //$NON-NLS-1$
            applyAndCapture(store, Set.of("git", "ask_workmate")) //$NON-NLS-1$ //$NON-NLS-2$
                .contains("notifications/tools/list_changed")); //$NON-NLS-1$
        assertEquals("the new set must be the one persisted", //$NON-NLS-1$
            Set.of("git", "ask_workmate"), disabledTools(store)); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * The other edge of the same rule: RE-ENABLING adds a tool to {@code tools/list}, and a client
     * that is not told keeps hiding a tool that is available again.
     */
    @Test
    public void testReEnablingAToolNotifiesClientsToo()
    {
        PreferenceStore store = storedDisabledTools(Set.of("git"), //$NON-NLS-1$
            PreferenceConstants.TOOL_PREFS_MIGRATION_VERSION);

        assertTrue("a narrowed disabled set must report the change", //$NON-NLS-1$
            applyAndCapture(store, Set.of()).contains("notifications/tools/list_changed")); //$NON-NLS-1$
        assertEquals("the emptied set must be the one persisted", //$NON-NLS-1$
            Set.of(), disabledTools(store));
    }

    /**
     * Apply with nothing edited re-writes the same value; waking every connected client for it
     * would make the notification noise, so only a real change notifies.
     */
    @Test
    public void testApplyingAnUnchangedSetNotifiesNobody()
    {
        PreferenceStore store = storedDisabledTools(Set.of("git", "ask_workmate"), //$NON-NLS-1$ //$NON-NLS-2$
            PreferenceConstants.TOOL_PREFS_MIGRATION_VERSION);

        assertEquals("re-applying the same set must stay silent", //$NON-NLS-1$
            "", applyAndCapture(store, Set.of("ask_workmate", "git"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /** Disclosure decides what tools/list shows, so turning it on or off must tell the clients. */
    @Test
    public void testTogglingProgressiveDisclosureNotifiesClientsOnlyOnAChange()
    {
        PreferenceStore store = new PreferenceStore();
        store.setDefault(PreferenceConstants.PREF_PROGRESSIVE_DISCLOSURE,
            PreferenceConstants.DEFAULT_PROGRESSIVE_DISCLOSURE);

        assertTrue(disclosureAndCapture(store, true).contains("notifications/tools/list_changed")); //$NON-NLS-1$
        assertTrue(store.getBoolean(PreferenceConstants.PREF_PROGRESSIVE_DISCLOSURE));
        assertEquals("re-applying the same value must stay silent", "", disclosureAndCapture(store, true)); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(disclosureAndCapture(store, false).contains("notifications/tools/list_changed")); //$NON-NLS-1$
        assertFalse(store.getBoolean(PreferenceConstants.PREF_PROGRESSIVE_DISCLOSURE));
    }

    private static String disclosureAndCapture(PreferenceStore store, boolean enabled)
    {
        ByteArrayOutputStream sink = new ByteArrayOutputStream();
        SseStreamRegistry.SseStream stream = SseStreamRegistry.getInstance().register(sink);
        try
        {
            boolean changed = ToolSettingsService.getInstance().applyProgressiveDisclosure(store, enabled);
            String received = sink.toString(StandardCharsets.UTF_8);
            assertEquals(changed, received.contains("notifications/tools/list_changed")); //$NON-NLS-1$
            return received;
        }
        finally
        {
            SseStreamRegistry.getInstance().unregister(stream);
        }
    }

    @Test
    public void testAStalledClientDoesNotBlockTheApplyingThread() throws Exception
    {
        // A client that stopped draining blocks the socket write; Apply (the UI thread) must not.
        CountDownLatch release = new CountDownLatch(1);
        OutputStream stalled = new OutputStream()
        {
            @Override
            public void write(int b) throws java.io.IOException
            {
                try
                {
                    release.await(30, TimeUnit.SECONDS);
                }
                catch (InterruptedException e)
                {
                    Thread.currentThread().interrupt();
                }
            }
        };
        SseStreamRegistry.SseStream stream = SseStreamRegistry.getInstance().register(stalled);
        try
        {
            PreferenceStore store = storedDisabledTools(Set.of("git"), //$NON-NLS-1$
                PreferenceConstants.TOOL_PREFS_MIGRATION_VERSION);
            long start = System.nanoTime();
            assertTrue(ToolSettingsService.getInstance().applyDisabledTools(store, Set.of()));
            long waitedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            assertTrue("the apply must return after the bounded wait, took " + waitedMs + " ms", //$NON-NLS-1$ //$NON-NLS-2$
                waitedMs < ToolSettingsService.NOTIFY_WAIT_MS + 5_000);
        }
        finally
        {
            release.countDown();
            SseStreamRegistry.getInstance().unregister(stream);
        }
    }

    /**
     * Writes {@code disabled} into {@code store} through the production write path with one SSE
     * stream registered, and returns everything that stream received - empty when nothing was
     * pushed.
     *
     * @param store the store to write
     * @param disabled the disabled set to apply
     * @return the SSE bytes the registered stream received, as text
     */
    private static String applyAndCapture(PreferenceStore store, Set<String> disabled)
    {
        ByteArrayOutputStream sink = new ByteArrayOutputStream();
        SseStreamRegistry.SseStream stream = SseStreamRegistry.getInstance().register(sink);
        try
        {
            boolean changed = ToolSettingsService.getInstance().applyDisabledTools(store, disabled);
            String received = sink.toString(StandardCharsets.UTF_8);
            assertEquals("the reported change and the pushed notification must agree", //$NON-NLS-1$
                changed, received.contains("notifications/tools/list_changed")); //$NON-NLS-1$
            return received;
        }
        finally
        {
            SseStreamRegistry.getInstance().unregister(stream);
        }
    }

    private static void assertVersion4RestoresCurrentPreset(ToolPreset preset,
        Set<String> version4Additions)
    {
        Set<String> beforeVersion4 = currentPresetBeforeVersion4(preset, version4Additions);
        PreferenceStore store = storedDisabledTools(beforeVersion4, 3);

        ToolSettingsService.ensureMigratedForTest(store);

        Set<String> disabled = disabledTools(store);
        assertEquals("version 4 must restore the current disabled set for " + preset,
            preset.getDisabledTools(), disabled);
        assertEquals("the restored set must match " + preset,
            preset, ToolPreset.matchPreset(disabled));
    }

    private static Set<String> currentPresetBeforeVersion4(ToolPreset preset,
        Set<String> version4Additions)
    {
        Set<String> beforeVersion4 = new HashSet<>(preset.getDisabledTools());
        beforeVersion4.removeAll(version4Additions);
        return beforeVersion4;
    }

    private static void assertRecognitionShapeStillDisabled(ToolPreset preset,
        Set<String> recognitionShape)
    {
        Set<String> offending = new TreeSet<>(recognitionShape);
        offending.removeAll(preset.getDisabledTools());
        assertTrue("frozen recognition shape for " + preset
            + " contains tools the current preset no longer disables: " + offending,
            offending.isEmpty());
    }

    private static void assertReadOnlyPresetGrowthAccountedFor(ToolPreset preset,
        Set<String> frozenDisabledTools, int pinnedFixtureSize,
        String pinnedFixtureDigest, Map<Integer, Set<String>> migrations,
        int frozenAtVersion)
    {
        assertEquals("the version-8 fixture must remain frozen for " + preset, //$NON-NLS-1$
            pinnedFixtureSize, frozenDisabledTools.size());
        assertEquals("the version-8 fixture membership must remain frozen for " + preset, //$NON-NLS-1$
            pinnedFixtureDigest, fixtureDigest(frozenDisabledTools));
        Set<String> expectedDisabledTools = new TreeSet<>(frozenDisabledTools);
        migrations.entrySet().stream()
            .filter(entry -> entry.getKey() > frozenAtVersion)
            .map(Map.Entry::getValue)
            .forEach(expectedDisabledTools::addAll);
        assertEquals("read-only preset growth needs a later migration for " + preset, //$NON-NLS-1$
            expectedDisabledTools, preset.getDisabledTools());
        migrations.entrySet().stream()
            .filter(entry -> entry.getKey() > frozenAtVersion)
            .sorted(Map.Entry.comparingByKey())
            .forEach(entry -> assertRegisteredMigrationExecutes(preset, frozenDisabledTools,
                migrations, frozenAtVersion, entry));
    }

    private static void assertRegisteredMigrationExecutes(ToolPreset preset,
        Set<String> frozenDisabledTools, Map<Integer, Set<String>> migrations,
        int frozenAtVersion, Map.Entry<Integer, Set<String>> migration)
    {
        int version = migration.getKey();
        Set<String> uniqueAdditions =
            additionsUniqueToVersion(frozenDisabledTools, migrations, version);
        Set<String> beforeMigration = new HashSet<>(frozenDisabledTools);
        migrations.entrySet().stream()
            .filter(entry -> entry.getKey() > frozenAtVersion && entry.getKey() < version)
            .map(Map.Entry::getValue)
            .forEach(beforeMigration::addAll);
        // The real seam runs through current, so later steps cannot be isolated here.
        // Only version-unique additions are checked; shared names need direct migration tests.
        beforeMigration.removeAll(uniqueAdditions);
        PreferenceStore store = storedDisabledTools(beforeMigration, version - 1);
        if (version - 1 >= 13)
        {
            // Post-v13 stores carry provenance; later migrations must not guess from their shape.
            store.setValue(PreferenceConstants.PREF_TOOL_PRESET_ID, preset.getId());
        }

        ToolSettingsService.ensureMigratedForTest(store);

        int migratedVersion = store.getInt(PreferenceConstants.PREF_TOOL_PREFS_MIGRATION);
        assertTrue("registered migration " + version + " must advance the stored version for " //$NON-NLS-1$ //$NON-NLS-2$
            + preset, migratedVersion >= version);
        Set<String> missing = new TreeSet<>(uniqueAdditions);
        missing.removeAll(disabledTools(store));
        assertTrue("registered migration " + version + " did not execute for " + preset //$NON-NLS-1$ //$NON-NLS-2$
            + ": " + missing, missing.isEmpty()); //$NON-NLS-1$
    }

    private static Set<String> additionsUniqueToVersion(Set<String> frozenDisabledTools,
        Map<Integer, Set<String>> migrations, int version)
    {
        Set<String> uniqueAdditions = new TreeSet<>(migrations.get(version));
        migrations.entrySet().stream()
            .filter(entry -> entry.getKey() != version)
            .map(Map.Entry::getValue)
            .forEach(uniqueAdditions::removeAll);
        uniqueAdditions.removeAll(frozenDisabledTools);
        return uniqueAdditions;
    }

    private static String fixtureDigest(Set<String> disabledTools)
    {
        try
        {
            byte[] value = String.join("\n", new TreeSet<>(disabledTools)) //$NON-NLS-1$
                .getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value)); //$NON-NLS-1$
        }
        catch (NoSuchAlgorithmException e)
        {
            throw new AssertionError(e);
        }
    }

    /*
     * Version 5 - the debug_launch -> launch rename. A deliberate disable is a user decision, so it
     * has to survive a rename of the tool it names; without the migration the stored old name stops
     * matching any lookup and the tool silently comes back ON.
     */

    @Test
    public void testVersion5RenamesADeliberatelyDisabledDebugLaunch()
    {
        PreferenceStore store = storedDisabledTools(
            Set.of("debug_launch", "git", "ask_workmate"), 4); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        ToolSettingsService.ensureMigratedForTest(store);

        Set<String> disabled = disabledTools(store);
        assertTrue("the disable must follow the rename: " + disabled,
            disabled.contains("launch")); //$NON-NLS-1$
        assertFalse("the stale name must not survive: " + disabled,
            disabled.contains("debug_launch")); //$NON-NLS-1$
        assertEquals(PreferenceConstants.TOOL_PREFS_MIGRATION_VERSION,
            store.getInt(PreferenceConstants.PREF_TOOL_PREFS_MIGRATION));
    }

    @Test
    public void testVersion5RenameKeepsAHistoricalCodeReviewStoreRecognized()
    {
        // A first-release store spells the tool the old way, and the frozen recognition shape spells
        // it the new way. This passes only because the rename runs BEFORE the shape check.
        Set<String> historical = new HashSet<>(FIRST_RELEASE_CODE_REVIEW_SHAPE);
        historical.add("git"); //$NON-NLS-1$
        PreferenceStore store = storedDisabledTools(historical, 1);

        ToolSettingsService.ensureMigratedForTest(store);

        Set<String> disabled = disabledTools(store);
        assertTrue("the renamed entry must be present: " + disabled,
            disabled.contains("launch")); //$NON-NLS-1$
        assertFalse("the stale name must not survive: " + disabled,
            disabled.contains("debug_launch")); //$NON-NLS-1$
        assertTrue("the store must still be recognized as Code Review: " + disabled,
            disabled.containsAll(CODE_REVIEW_V4_ADDITIONS));
    }

    @Test
    public void testVersion6AddsTheErrorBreakpointToAStoredNoDebugPreset()
    {
        // A store saved before set_error_breakpoint existed cannot name it, and the stored value is
        // a DENYLIST - so without this migration the upgrade hands a debugging switch to a profile
        // that promised none.
        Set<String> stored = new HashSet<>(ToolSettingsService.DEVELOPMENT_RECOGNITION_SHAPE);
        stored.add("git"); //$NON-NLS-1$
        PreferenceStore store = storedDisabledTools(stored, 5);

        ToolSettingsService.ensureMigratedForTest(store);

        Set<String> disabled = disabledTools(store);
        assertTrue("a no-debug preset must not gain break-on-error: " + disabled,
            disabled.contains("set_error_breakpoint")); //$NON-NLS-1$
        assertTrue("the user's own choices must survive: " + disabled,
            disabled.contains("git") && disabled.contains("set_breakpoint")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(PreferenceConstants.TOOL_PREFS_MIGRATION_VERSION,
            store.getInt(PreferenceConstants.PREF_TOOL_PREFS_MIGRATION));
    }

    @Test
    public void testVersion6LeavesAnAllToolsStoreAlone()
    {
        // The mirror direction: a store that disabled nothing debugging-related asked for every
        // tool, and must not be handed a disable it never chose.
        PreferenceStore store = storedDisabledTools(Set.of("git", "ask_workmate"), 5); //$NON-NLS-1$ //$NON-NLS-2$

        ToolSettingsService.ensureMigratedForTest(store);

        assertFalse("an all-tools store must keep break-on-error enabled: " + disabledTools(store),
            disabledTools(store).contains("set_error_breakpoint")); //$NON-NLS-1$
    }

    @Test
    public void testVersion10AddsDebugPauseToAStoredNoDebugPreset()
    {
        // Stored at 9 by a build that had no debug_pause: the denylist cannot name it, so
        // without this step the upgrade would hand a no-debug profile a way to suspend a session.
        Set<String> stored = new HashSet<>(ToolPreset.DEVELOPMENT.getDisabledTools());
        stored.remove("debug_pause"); //$NON-NLS-1$
        PreferenceStore store = storedDisabledTools(stored, 9);

        ToolSettingsService.ensureMigratedForTest(store);

        Set<String> disabled = disabledTools(store);
        assertEquals("version 10 must restore the current Development preset", //$NON-NLS-1$
            ToolPreset.DEVELOPMENT.getDisabledTools(), disabled);
        assertEquals(ToolPreset.DEVELOPMENT, ToolPreset.matchPreset(disabled));
        assertEquals(PreferenceConstants.TOOL_PREFS_MIGRATION_VERSION,
            store.getInt(PreferenceConstants.PREF_TOOL_PREFS_MIGRATION));
    }

    @Test
    public void testVersion10LeavesAnAllToolsStoreAlone()
    {
        PreferenceStore store = storedDisabledTools(Set.of("git", "ask_workmate"), 9); //$NON-NLS-1$ //$NON-NLS-2$

        ToolSettingsService.ensureMigratedForTest(store);

        assertEquals(Set.of("git", "ask_workmate", "get_form_screenshot"), disabledTools(store)); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testVersion10LeavesAProfileThatReenabledADebugToolAlone()
    {
        // Containment tolerates tightening only: a profile that turned resume back on is its
        // author's own selection and must not gain a disable it never chose.
        Set<String> custom = new HashSet<>(ToolPreset.DEVELOPMENT.getDisabledTools());
        custom.remove("debug_pause"); //$NON-NLS-1$
        custom.remove("resume"); //$NON-NLS-1$
        PreferenceStore store = storedDisabledTools(custom, 9);

        ToolSettingsService.ensureMigratedForTest(store);

        assertEquals(custom, disabledTools(store));
    }

    @Test
    public void testVersion5DoesNotDisableLaunchForAStoreThatNeverDisabledIt()
    {
        PreferenceStore store = storedDisabledTools(Set.of("git", "ask_workmate"), 4); //$NON-NLS-1$ //$NON-NLS-2$

        ToolSettingsService.ensureMigratedForTest(store);

        assertFalse("the rename must not invent a disable: " + disabledTools(store),
            disabledTools(store).contains("launch")); //$NON-NLS-1$
    }


    /*
     * Version 6 - the two destructive tools a stored read-only profile could not have excluded.
     * merge_rules did not exist when such a profile was saved; delete_project did, but it lives in
     * a group no preset disables, so no stored read-only profile carries it either.
     */

    @Test
    public void testVersion6RestoresCurrentAnalysisOnlyPreset()
    {
        assertVersion7RestoresCurrentPreset(ToolPreset.ANALYSIS_ONLY);
    }

    @Test
    public void testVersion6RestoresCurrentCodeReviewPreset()
    {
        assertVersion7RestoresCurrentPreset(ToolPreset.CODE_REVIEW);
    }

    @Test
    public void testVersion6LeavesADevelopmentProfileAlone()
    {
        PreferenceStore store = storedDisabledTools(ToolPreset.DEVELOPMENT.getDisabledTools(), 5);

        ToolSettingsService.ensureMigratedForTest(store);

        Set<String> disabled = disabledTools(store);
        assertEquals("Development is a writing profile: version 6 owes it nothing",
            ToolPreset.DEVELOPMENT.getDisabledTools(), disabled);
        assertFalse("a profile that authors merge rules must keep the tool: " + disabled,
            disabled.contains("merge_rules")); //$NON-NLS-1$
    }

    @Test
    public void testVersion6LeavesACustomProfileThatEnabledAWriteToolAlone()
    {
        // A selection that OVERLAPS the read-only shape without containing it is somebody's own
        // profile, not a preset this migration owes anything to. write_module_source is in the
        // frozen Analysis Only shape, so removing it breaks containment.
        Set<String> custom = new HashSet<>(ToolPreset.ANALYSIS_ONLY.getDisabledTools());
        custom.remove("write_module_source"); //$NON-NLS-1$
        custom.removeAll(READ_ONLY_V7_ADDITIONS);
        PreferenceStore store = storedDisabledTools(custom, 5);

        ToolSettingsService.ensureMigratedForTest(store);

        assertEquals("a custom profile must come back exactly as it was", custom,
            disabledTools(store));
    }

    @Test
    public void testVersion6DoesNotRecognizeAReadOnlyPresetLoosenedByAShapeMember()
    {
        // The recognition shape is the preset's HISTORY - what that preset has disabled throughout
        // its life - not a judgement about which of its members happen to be reads. Containment
        // therefore tolerates TIGHTENING and not loosening, by ANY member: get_applications is only
        // the example here, and the fact that it reads is beside the point. A profile that
        // re-enabled a shape member is its author's own selection, so it keeps both destructive
        // tools exactly as it has them today - and both remain behind the consent gate.
        Set<String> loosened = new HashSet<>(ToolPreset.CODE_REVIEW.getDisabledTools());
        loosened.remove("get_applications"); //$NON-NLS-1$
        loosened.removeAll(READ_ONLY_V7_ADDITIONS);
        PreferenceStore store = storedDisabledTools(loosened, 5);

        ToolSettingsService.ensureMigratedForTest(store);

        assertEquals("a profile that re-enabled a shape member must come back exactly as it was",
            loosened, disabledTools(store));
    }

    @Test
    public void testVersion7StillRecognizesAReadOnlyProfileThatReEnabledApplyQuickFix()
    {
        // apply_quick_fix is in NEITHER frozen shape, precisely so a user who deliberately turned
        // it back on after version 2 is still recognized as read-only here.
        Set<String> beforeVersion7 = new HashSet<>(ToolPreset.CODE_REVIEW.getDisabledTools());
        beforeVersion7.remove("apply_quick_fix"); //$NON-NLS-1$
        beforeVersion7.removeAll(READ_ONLY_V7_ADDITIONS);
        PreferenceStore store = storedDisabledTools(beforeVersion7, 5);

        ToolSettingsService.ensureMigratedForTest(store);

        Set<String> disabled = disabledTools(store);
        assertTrue("version 7 must still add its names: " + disabled,
            disabled.containsAll(READ_ONLY_V7_ADDITIONS));
        assertFalse("version 7 must not re-disable apply_quick_fix: " + disabled,
            disabled.contains("apply_quick_fix")); //$NON-NLS-1$
    }

    @Test
    public void testAStoreAlreadyAtTheErrorBreakpointVersionStillGainsTheDestructiveTools()
    {
        // The step that adds set_error_breakpoint took version 6 on master while this one was in
        // flight, so this one is 7. A store that already ran THAT step records 6, and sharing the
        // number would skip this step on exactly those stores - the upgraded ones. Stored at 6 on
        // purpose: under the old numbering this call migrates nothing and the assertion below is
        // what says so.
        Set<String> alreadyAtSix = new HashSet<>(ToolPreset.CODE_REVIEW.getDisabledTools());
        alreadyAtSix.removeAll(READ_ONLY_V7_ADDITIONS);
        PreferenceStore store = storedDisabledTools(alreadyAtSix, 6);

        ToolSettingsService.ensureMigratedForTest(store);

        Set<String> disabled = disabledTools(store);
        assertTrue("a store at the previous version must still gain the destructive names: "
            + disabled, disabled.containsAll(READ_ONLY_V7_ADDITIONS));
    }

    @Test
    public void testVersion8AddsInfobaseSessionsToAStoredAnalysisOnlyPreset()
    {
        assertVersion8RestoresCurrentPreset(ToolPreset.ANALYSIS_ONLY);
    }

    @Test
    public void testVersion8AddsInfobaseSessionsToAStoredCodeReviewPreset()
    {
        assertVersion8RestoresCurrentPreset(ToolPreset.CODE_REVIEW);
    }

    @Test
    public void testVersion8RecognizesAStoredReadOnlyProfileTightenedFurther()
    {
        Set<String> tightened = new HashSet<>(ToolPreset.CODE_REVIEW.getDisabledTools());
        tightened.removeAll(READ_ONLY_V8_ADDITIONS);
        tightened.add("get_project_errors"); //$NON-NLS-1$
        PreferenceStore store = storedDisabledTools(tightened, 7);

        ToolSettingsService.ensureMigratedForTest(store);

        Set<String> disabled = disabledTools(store);
        assertTrue(disabled.contains("infobase_sessions")); //$NON-NLS-1$
        assertTrue(disabled.contains("get_project_errors")); //$NON-NLS-1$
    }

    @Test
    public void testVersion8RecognizesAStoredProfileThatReenabledApplyQuickFix()
    {
        Set<String> customized = new HashSet<>(ToolPreset.CODE_REVIEW.getDisabledTools());
        customized.removeAll(READ_ONLY_V8_ADDITIONS);
        customized.remove("apply_quick_fix"); //$NON-NLS-1$
        PreferenceStore store = storedDisabledTools(customized, 7);

        ToolSettingsService.ensureMigratedForTest(store);

        Set<String> disabled = disabledTools(store);
        assertTrue(disabled.contains("infobase_sessions")); //$NON-NLS-1$
        assertFalse(disabled.contains("apply_quick_fix")); //$NON-NLS-1$
    }

    @Test
    public void testVersion8LeavesAProfileThatReenabledAVersion7ToolAlone()
    {
        Set<String> alreadyAtSeven = new HashSet<>(ToolPreset.CODE_REVIEW.getDisabledTools());
        alreadyAtSeven.removeAll(READ_ONLY_V8_ADDITIONS);
        alreadyAtSeven.remove("merge_rules"); //$NON-NLS-1$
        PreferenceStore store = storedDisabledTools(alreadyAtSeven, 7);

        ToolSettingsService.ensureMigratedForTest(store);

        Set<String> disabled = disabledTools(store);
        assertEquals(alreadyAtSeven, disabled);
        assertFalse(disabled.contains("infobase_sessions")); //$NON-NLS-1$
        assertFalse(disabled.contains("merge_rules")); //$NON-NLS-1$
    }

    @Test
    public void testVersion8RunsAfterVersion7ForAnOlderReadOnlyProfile()
    {
        Set<String> beforeVersion7 = new HashSet<>(ToolPreset.CODE_REVIEW.getDisabledTools());
        beforeVersion7.removeAll(READ_ONLY_V7_ADDITIONS);
        beforeVersion7.removeAll(READ_ONLY_V8_ADDITIONS);
        PreferenceStore store = storedDisabledTools(beforeVersion7, 6);

        ToolSettingsService.ensureMigratedForTest(store);

        Set<String> disabled = disabledTools(store);
        assertTrue(disabled.containsAll(READ_ONLY_V7_ADDITIONS));
        assertTrue(disabled.containsAll(READ_ONLY_V8_ADDITIONS));
    }

    @Test
    public void testVersion8LeavesAStoredAllToolsProfileAlone()
    {
        PreferenceStore store = storedDisabledTools(Set.of(), 7);

        ToolSettingsService.ensureMigratedForTest(store);

        assertEquals(Set.of("get_form_screenshot"), disabledTools(store));
    }

    @Test
    public void testVersion8LeavesAStoredCustomProfileAlone()
    {
        Set<String> custom = new HashSet<>(ToolPreset.CODE_REVIEW.getDisabledTools());
        custom.removeAll(READ_ONLY_V8_ADDITIONS);
        custom.remove("get_applications"); //$NON-NLS-1$
        PreferenceStore store = storedDisabledTools(custom, 7);

        ToolSettingsService.ensureMigratedForTest(store);

        assertEquals(custom, disabledTools(store));
        assertFalse(disabledTools(store).contains("infobase_sessions")); //$NON-NLS-1$
    }

    @Test
    public void testVersion9AddsSelfDeclaredDestructiveToolsToAStoredAnalysisOnlyPreset()
    {
        assertVersion9RestoresCurrentPreset(ToolPreset.ANALYSIS_ONLY);
    }

    @Test
    public void testVersion9AddsSelfDeclaredDestructiveToolsToAStoredCodeReviewPreset()
    {
        assertVersion9RestoresCurrentPreset(ToolPreset.CODE_REVIEW);
    }

    @Test
    public void testVersion9RecognizesAStoredReadOnlyProfileTightenedFurther()
    {
        Set<String> tightened = new HashSet<>(ToolPreset.CODE_REVIEW.getDisabledTools());
        tightened.removeAll(READ_ONLY_V9_ADDITIONS);
        tightened.add("get_project_errors"); //$NON-NLS-1$
        PreferenceStore store = storedDisabledTools(tightened, 8);

        ToolSettingsService.ensureMigratedForTest(store);

        Set<String> disabled = disabledTools(store);
        assertTrue(disabled.containsAll(READ_ONLY_V9_ADDITIONS));
        assertTrue(disabled.contains("get_project_errors")); //$NON-NLS-1$
    }

    @Test
    public void testVersion9RecognizesAStoredProfileThatReenabledApplyQuickFix()
    {
        Set<String> customized = new HashSet<>(ToolPreset.CODE_REVIEW.getDisabledTools());
        customized.removeAll(READ_ONLY_V9_ADDITIONS);
        customized.remove("apply_quick_fix"); //$NON-NLS-1$
        PreferenceStore store = storedDisabledTools(customized, 8);

        ToolSettingsService.ensureMigratedForTest(store);

        Set<String> disabled = disabledTools(store);
        assertTrue(disabled.containsAll(READ_ONLY_V9_ADDITIONS));
        assertFalse(disabled.contains("apply_quick_fix")); //$NON-NLS-1$
    }

    @Test
    public void testVersion9LeavesAProfileThatReenabledAVersion8ToolAlone()
    {
        assertVersion9LeavesCustomizedProfileAlone("infobase_sessions"); //$NON-NLS-1$
    }

    @Test
    public void testVersion9LeavesAProfileThatReenabledAVersion7ToolAlone()
    {
        assertVersion9LeavesCustomizedProfileAlone("merge_rules"); //$NON-NLS-1$
    }

    @Test
    public void testVersion9RunsAfterVersion8ForAnOlderReadOnlyProfile()
    {
        Set<String> beforeVersion8 = new HashSet<>(ToolPreset.CODE_REVIEW.getDisabledTools());
        beforeVersion8.removeAll(READ_ONLY_V8_ADDITIONS);
        beforeVersion8.removeAll(READ_ONLY_V9_ADDITIONS);
        PreferenceStore store = storedDisabledTools(beforeVersion8, 7);

        ToolSettingsService.ensureMigratedForTest(store);

        Set<String> disabled = disabledTools(store);
        assertTrue(disabled.containsAll(READ_ONLY_V8_ADDITIONS));
        assertTrue(disabled.containsAll(READ_ONLY_V9_ADDITIONS));
    }

    @Test
    public void testVersion9LeavesAStoredAllToolsProfileAlone()
    {
        PreferenceStore store = storedDisabledTools(Set.of(), 8);

        ToolSettingsService.ensureMigratedForTest(store);

        assertEquals(Set.of("get_form_screenshot"), disabledTools(store));
    }

    @Test
    public void testVersion9LeavesAStoredCustomProfileAlone()
    {
        Set<String> custom = new HashSet<>(ToolPreset.CODE_REVIEW.getDisabledTools());
        custom.removeAll(READ_ONLY_V9_ADDITIONS);
        custom.remove("get_applications"); //$NON-NLS-1$
        PreferenceStore store = storedDisabledTools(custom, 8);

        ToolSettingsService.ensureMigratedForTest(store);

        assertEquals(custom, disabledTools(store));
        assertTrue(Collections.disjoint(disabledTools(store), READ_ONLY_V9_ADDITIONS));
    }

    @Test
    public void testVersion12AddsTheConfigurationFileExportToAStoredAnalysisOnlyPreset()
    {
        assertVersion12RestoresCurrentPreset(ToolPreset.ANALYSIS_ONLY);
    }

    @Test
    public void testVersion12AddsTheConfigurationFileExportToAStoredCodeReviewPreset()
    {
        assertVersion12RestoresCurrentPreset(ToolPreset.CODE_REVIEW);
    }

    @Test
    public void testVersion12LeavesAProfileThatReenabledAVersion9ToolAlone()
    {
        Set<String> customized = new HashSet<>(ToolPreset.CODE_REVIEW.getDisabledTools());
        customized.removeAll(READ_ONLY_V12_ADDITIONS);
        customized.remove("cancel_job"); //$NON-NLS-1$
        PreferenceStore store = storedDisabledTools(customized, 9);

        ToolSettingsService.ensureMigratedForTest(store);

        assertEquals(customized, disabledTools(store));
        assertTrue(Collections.disjoint(disabledTools(store), READ_ONLY_V12_ADDITIONS));
    }

    @Test
    public void testVersion11AddsTheProjectImporterToAStoredAnalysisOnlyPreset()
    {
        assertVersion11RestoresCurrentPreset(ToolPreset.ANALYSIS_ONLY);
    }

    @Test
    public void testVersion11AddsTheProjectImporterToAStoredCodeReviewPreset()
    {
        assertVersion11RestoresCurrentPreset(ToolPreset.CODE_REVIEW);
    }

    @Test
    public void testVersion11LeavesAStoredAllToolsProfileAlone()
    {
        PreferenceStore store = storedDisabledTools(Set.of(), 9);

        ToolSettingsService.ensureMigratedForTest(store);

        assertEquals(Set.of("get_form_screenshot"), disabledTools(store));
    }

    @Test
    public void testVersion11LeavesAProfileThatReenabledTheConfigurationImporter()
    {
        Set<String> custom = new HashSet<>(ToolPreset.CODE_REVIEW.getDisabledTools());
        custom.removeAll(READ_ONLY_V11_ADDITIONS);
        custom.remove("import_configuration_from_xml"); //$NON-NLS-1$
        PreferenceStore store = storedDisabledTools(custom, 9);

        ToolSettingsService.ensureMigratedForTest(store);

        assertEquals(custom, disabledTools(store));
    }

    private static void assertVersion11RestoresCurrentPreset(ToolPreset preset)
    {
        Set<String> beforeVersion11 = new HashSet<>(preset.getDisabledTools());
        beforeVersion11.removeAll(READ_ONLY_V11_ADDITIONS);
        PreferenceStore store = storedDisabledTools(beforeVersion11, 10);

        ToolSettingsService.ensureMigratedForTest(store);

        Set<String> disabled = disabledTools(store);
        assertEquals("version 11 must restore the current disabled set for " + preset, //$NON-NLS-1$
            preset.getDisabledTools(), disabled);
        assertEquals(preset, ToolPreset.matchPreset(disabled));
        assertEquals(PreferenceConstants.TOOL_PREFS_MIGRATION_VERSION,
            store.getInt(PreferenceConstants.PREF_TOOL_PREFS_MIGRATION));
    }

    private static void assertVersion12RestoresCurrentPreset(ToolPreset preset)
    {
        Set<String> beforeVersion12 = new HashSet<>(preset.getDisabledTools());
        beforeVersion12.removeAll(READ_ONLY_V12_ADDITIONS);
        PreferenceStore store = storedDisabledTools(beforeVersion12, 11);

        ToolSettingsService.ensureMigratedForTest(store);

        Set<String> disabled = disabledTools(store);
        assertEquals("version 12 must restore the current disabled set for " + preset, //$NON-NLS-1$
            preset.getDisabledTools(), disabled);
        assertEquals(preset, ToolPreset.matchPreset(disabled));
        assertEquals(PreferenceConstants.TOOL_PREFS_MIGRATION_VERSION,
            store.getInt(PreferenceConstants.PREF_TOOL_PREFS_MIGRATION));
    }

    private static void assertVersion9RestoresCurrentPreset(ToolPreset preset)
    {
        Set<String> beforeVersion9 = new HashSet<>(preset.getDisabledTools());
        beforeVersion9.removeAll(READ_ONLY_V9_ADDITIONS);
        PreferenceStore store = storedDisabledTools(beforeVersion9, 8);

        ToolSettingsService.ensureMigratedForTest(store);

        Set<String> disabled = disabledTools(store);
        assertEquals("version 9 must restore the current disabled set for " + preset, //$NON-NLS-1$
            preset.getDisabledTools(), disabled);
        assertEquals("the restored set must match " + preset, //$NON-NLS-1$
            preset, ToolPreset.matchPreset(disabled));
        assertEquals(PreferenceConstants.TOOL_PREFS_MIGRATION_VERSION,
            store.getInt(PreferenceConstants.PREF_TOOL_PREFS_MIGRATION));
    }

    private static void assertVersion9LeavesCustomizedProfileAlone(String enabledPriorTool)
    {
        Set<String> customized = new HashSet<>(ToolPreset.CODE_REVIEW.getDisabledTools());
        customized.removeAll(READ_ONLY_V9_ADDITIONS);
        customized.remove(enabledPriorTool);
        PreferenceStore store = storedDisabledTools(customized, 8);

        ToolSettingsService.ensureMigratedForTest(store);

        assertEquals(customized, disabledTools(store));
        assertTrue(Collections.disjoint(disabledTools(store), READ_ONLY_V9_ADDITIONS));
    }

    private static void assertVersion8RestoresCurrentPreset(ToolPreset preset)
    {
        Set<String> beforeVersion8 = new HashSet<>(preset.getDisabledTools());
        beforeVersion8.removeAll(READ_ONLY_V8_ADDITIONS);
        PreferenceStore store = storedDisabledTools(beforeVersion8, 7);

        ToolSettingsService.ensureMigratedForTest(store);

        Set<String> disabled = disabledTools(store);
        assertEquals("version 8 must restore the current disabled set for " + preset, //$NON-NLS-1$
            preset.getDisabledTools(), disabled);
        assertEquals("the restored set must match " + preset, //$NON-NLS-1$
            preset, ToolPreset.matchPreset(disabled));
        assertEquals(PreferenceConstants.TOOL_PREFS_MIGRATION_VERSION,
            store.getInt(PreferenceConstants.PREF_TOOL_PREFS_MIGRATION));
    }

    private static void assertVersion7RestoresCurrentPreset(ToolPreset preset)
    {
        Set<String> beforeVersion7 = new HashSet<>(preset.getDisabledTools());
        beforeVersion7.removeAll(READ_ONLY_V7_ADDITIONS);
        PreferenceStore store = storedDisabledTools(beforeVersion7, 5);

        ToolSettingsService.ensureMigratedForTest(store);

        Set<String> disabled = disabledTools(store);
        assertEquals("version 7 must restore the current disabled set for " + preset,
            preset.getDisabledTools(), disabled);
        assertEquals("the restored set must match " + preset,
            preset, ToolPreset.matchPreset(disabled));
    }

    private static PreferenceStore storedDisabledTools(Set<String> disabled, int migrationVersion)
    {
        PreferenceStore store = storedDisabledToolsWithoutMigrationKey(disabled);
        store.setValue(PreferenceConstants.PREF_TOOL_PREFS_MIGRATION, migrationVersion);
        return store;
    }

    private static PreferenceStore storedDisabledToolsWithoutMigrationKey(Set<String> disabled)
    {
        PreferenceStore store = new PreferenceStore();
        store.setDefault(PreferenceConstants.PREF_DISABLED_TOOLS,
            PreferenceConstants.DEFAULT_DISABLED_TOOLS);
        store.setValue(PreferenceConstants.PREF_DISABLED_TOOLS,
            ToolSettingsService.serializeDisabledTools(disabled));
        return store;
    }

    private static Set<String> disabledTools(PreferenceStore store)
    {
        return ToolSettingsService.parseDisabledTools(
            store.getString(PreferenceConstants.PREF_DISABLED_TOOLS));
    }
}
