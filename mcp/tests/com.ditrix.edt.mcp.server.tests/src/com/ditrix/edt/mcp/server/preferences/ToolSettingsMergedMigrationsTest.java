/** Copyright (c) 2026 DitriX */
package com.ditrix.edt.mcp.server.preferences;

import static org.junit.Assert.*;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.eclipse.jface.preference.PreferenceStore;
import org.junit.Test;

import com.ditrix.edt.mcp.server.settings.PreferenceConstants;

/** Independent boundary fixtures for the v16-v30 preset migrations. */
public class ToolSettingsMergedMigrationsTest
{
    @Test
    public void version24And25AddTheirWritersWithoutEnablingTheReadTool()
    {
        for (String preset : List.of("analysis-only", "code-review"))
        {
            PreferenceStore store = stored(23, preset, Set.of("get_profiling_results", "owner_disabled"));
            ToolSettingsService.ensureMigratedForTest(store);
            assertEquals(ToolMigrationTestSupport.withReadOnlyUpdates(preset, Set.of("get_profiling_results", "manage_profiling_results", "manage_tech_log", "template_content", "import_existing_project", "set_extension_base_project", "clone_metadata_set", "set_extension_object_mapping", "apply_metadata_changes", "owner_disabled")), disabled(store));
            assertEquals(32, store.getInt(PreferenceConstants.PREF_TOOL_PREFS_MIGRATION));
            // An owner opting in after migration keeps that choice on subsequent starts.
            store.setValue(PreferenceConstants.PREF_DISABLED_TOOLS, "get_profiling_results,owner_disabled");
            ToolSettingsService.ensureMigratedForTest(store);
            assertEquals(Set.of("get_profiling_results", "owner_disabled"), disabled(store));
        }
        for (String preset : List.of("all-tools", "development", "custom", "future-preset", ""))
        {
            PreferenceStore store = stored(23, preset, Set.of("owner_disabled"));
            ToolSettingsService.ensureMigratedForTest(store);
            assertEquals(Set.of("owner_disabled"), disabled(store));
        }
    }

    @Test
    public void version15ReadOnlyStoresGainExactlyAllLaterTools()
    {
        for (String preset : List.of("analysis-only", "code-review"))
        {
            PreferenceStore store = stored(15, preset, Set.of("owner_disabled", "obsolete_owner_tool"));
            ToolSettingsService.ensureMigratedForTest(store);
            Set<String> expected = new HashSet<>(Set.of("owner_disabled", "obsolete_owner_tool",
                "business_process_route_map", "project_checks", "infobase_extensions", "clone_metadata_object", "sort_metadata", "edt_dialog", "standalone_server", "manage_profiling_results", "manage_tech_log", "template_content", "import_existing_project", "set_extension_base_project", "clone_metadata_set", "set_extension_object_mapping", "apply_metadata_changes"));
            if (preset.equals("analysis-only"))
            {
                expected.add("open_editor");
            }
            assertEquals(preset, ToolMigrationTestSupport.withReadOnlyUpdates(preset, expected), disabled(store));
            assertEquals(preset, store.getString(PreferenceConstants.PREF_TOOL_PRESET_ID));
            assertEquals(32, store.getInt(PreferenceConstants.PREF_TOOL_PREFS_MIGRATION));
        }
    }

    @Test
    public void version16ReadOnlyStoresGainLaterToolsAndKeepRouteMapOptIn()
    {
        for (String preset : List.of("analysis-only", "code-review"))
        {
            PreferenceStore store = stored(16, preset, Set.of("owner_disabled", "obsolete_owner_tool"));
            ToolSettingsService.ensureMigratedForTest(store);
            Set<String> expected = preset.equals("analysis-only")
                ? Set.of("owner_disabled", "obsolete_owner_tool", "project_checks", "infobase_extensions", "clone_metadata_object", "sort_metadata", "open_editor", "edt_dialog", "standalone_server", "manage_profiling_results", "manage_tech_log", "template_content", "import_existing_project", "set_extension_base_project", "clone_metadata_set", "set_extension_object_mapping", "apply_metadata_changes")
                : Set.of("owner_disabled", "obsolete_owner_tool", "project_checks", "infobase_extensions", "clone_metadata_object", "sort_metadata", "edt_dialog", "standalone_server", "manage_profiling_results", "manage_tech_log", "template_content", "import_existing_project", "set_extension_base_project", "clone_metadata_set", "set_extension_object_mapping", "apply_metadata_changes");
            assertEquals(preset, ToolMigrationTestSupport.withReadOnlyUpdates(preset, expected), disabled(store));
            assertEquals(preset, store.getString(PreferenceConstants.PREF_TOOL_PRESET_ID));
            assertEquals(32, store.getInt(PreferenceConstants.PREF_TOOL_PREFS_MIGRATION));
        }
    }

    @Test
    public void version16ReadOnlyStoresKeepAnExistingRouteMapDisable()
    {
        for (String preset : List.of("analysis-only", "code-review"))
        {
            PreferenceStore store = stored(16, preset, Set.of("owner_disabled", "business_process_route_map"));
            ToolSettingsService.ensureMigratedForTest(store);
            Set<String> expected = preset.equals("analysis-only")
                ? Set.of("owner_disabled", "business_process_route_map", "project_checks", "infobase_extensions", "clone_metadata_object", "sort_metadata", "open_editor", "edt_dialog", "standalone_server", "manage_profiling_results", "manage_tech_log", "template_content", "import_existing_project", "set_extension_base_project", "clone_metadata_set", "set_extension_object_mapping", "apply_metadata_changes")
                : Set.of("owner_disabled", "business_process_route_map", "project_checks", "infobase_extensions", "clone_metadata_object", "sort_metadata", "edt_dialog", "standalone_server", "manage_profiling_results", "manage_tech_log", "template_content", "import_existing_project", "set_extension_base_project", "clone_metadata_set", "set_extension_object_mapping", "apply_metadata_changes");
            assertEquals(ToolMigrationTestSupport.withReadOnlyUpdates(preset, expected), disabled(store));
            assertEquals(32, store.getInt(PreferenceConstants.PREF_TOOL_PREFS_MIGRATION));
        }
    }

    @Test
    public void bothRegistriesKeepSeparateLiteralVersion16Through31Obligations()
    {
        assertEquals(32, PreferenceConstants.TOOL_PREFS_MIGRATION_VERSION);
        for (var additions : List.of(ToolSettingsService.ANALYSIS_ONLY_MIGRATION_ADDITIONS_BY_VERSION,
            ToolSettingsService.CODE_REVIEW_MIGRATION_ADDITIONS_BY_VERSION))
        {
            assertEquals(Set.of("get_form_screenshot"), additions.get(15));
            assertEquals(Set.of("business_process_route_map"), additions.get(16));
            assertEquals(Set.of("project_checks"), additions.get(17));
            assertEquals(Set.of("infobase_extensions"), additions.get(18));
            assertEquals(Set.of("clone_metadata_object"), additions.get(20));
            assertEquals(Set.of("sort_metadata"), additions.get(21));
            assertEquals(Set.of("edt_dialog"), additions.get(22));
            assertEquals(Set.of("standalone_server"), additions.get(23));
            assertEquals(Set.of("manage_profiling_results", "manage_tech_log"), additions.get(24));
            assertEquals(Set.of("template_content"), additions.get(25));
            assertEquals(Set.of("import_existing_project"), additions.get(26));
            assertEquals(Set.of("set_extension_base_project"), additions.get(27));
            assertEquals(Set.of("set_extension_object_mapping"), additions.get(28));
            assertEquals(Set.of("clone_metadata_set"), additions.get(29));
            assertEquals(Set.of("apply_metadata_changes"), additions.get(30));
            assertEquals(Set.of("move_methods"), additions.get(32));
        }
        assertEquals(Set.of("open_editor"),
            ToolSettingsService.ANALYSIS_ONLY_MIGRATION_ADDITIONS_BY_VERSION.get(19));
        assertFalse(ToolSettingsService.CODE_REVIEW_MIGRATION_ADDITIONS_BY_VERSION.containsKey(19));
        assertEquals(Set.of("semantic_index", "semantic_search"),
            ToolSettingsService.ANALYSIS_ONLY_MIGRATION_ADDITIONS_BY_VERSION.get(31));
        assertEquals(Set.of("semantic_index"),
            ToolSettingsService.CODE_REVIEW_MIGRATION_ADDITIONS_BY_VERSION.get(31));
    }

    @Test
    public void version15MigrationsPublishOneCombinedDisabledSetThenCurrentVersion()
    {
        PreferenceStore store = stored(15, "analysis-only", Set.of("owner_disabled"));
        List<String> writes = new ArrayList<>();
        List<Set<String>> published = new ArrayList<>();
        store.addPropertyChangeListener(event -> {
            writes.add(event.getProperty());
            if (PreferenceConstants.PREF_DISABLED_TOOLS.equals(event.getProperty()))
            {
                published.add(Set.copyOf(disabled(store)));
            }
        });
        ToolSettingsService.ensureMigratedForTest(store);
        assertEquals(List.of(Set.of("owner_disabled", "business_process_route_map", "project_checks", "infobase_extensions", "clone_metadata_object", "sort_metadata", "open_editor", "edt_dialog", "standalone_server", "manage_profiling_results", "manage_tech_log", "template_content", "import_existing_project", "set_extension_base_project", "clone_metadata_set", "set_extension_object_mapping", "apply_metadata_changes", "move_methods", "semantic_index", "semantic_search")),
            published);
        assertEquals(List.of(PreferenceConstants.PREF_DISABLED_TOOLS,
            PreferenceConstants.PREF_TOOL_PREFS_MIGRATION), writes);
        assertEquals(32, store.getInt(PreferenceConstants.PREF_TOOL_PREFS_MIGRATION));
        writes.clear();
        ToolSettingsService.ensureMigratedForTest(store);
        assertTrue("the combined migration is one-shot", writes.isEmpty());
    }

    @Test
    public void anAlreadyCompleteDisabledSetNeedsOnlyTheVersionStamp()
    {
        PreferenceStore store = stored(15, "analysis-only",
            Set.of("owner_disabled", "business_process_route_map", "project_checks", "infobase_extensions", "clone_metadata_object", "sort_metadata", "open_editor", "edt_dialog", "standalone_server", "manage_profiling_results", "manage_tech_log", "template_content", "import_existing_project", "set_extension_base_project", "clone_metadata_set", "set_extension_object_mapping", "apply_metadata_changes", "move_methods", "semantic_index", "semantic_search"));
        String before = store.getString(PreferenceConstants.PREF_DISABLED_TOOLS);
        List<String> writes = new ArrayList<>();
        store.addPropertyChangeListener(event -> writes.add(event.getProperty()));
        ToolSettingsService.ensureMigratedForTest(store);
        assertEquals(before, store.getString(PreferenceConstants.PREF_DISABLED_TOOLS));
        assertEquals(List.of(PreferenceConstants.PREF_TOOL_PREFS_MIGRATION), writes);
        assertEquals(32, store.getInt(PreferenceConstants.PREF_TOOL_PREFS_MIGRATION));
    }

    @Test
    public void version19PreservesExtensionAndNavigationOptInsAndAddsCloneAndSort()
    {
        for (String preset : List.of("analysis-only", "code-review"))
        {
            PreferenceStore store = stored(19, preset, Set.of("owner_disabled", "obsolete_owner_tool"));
            List<String> writes = new ArrayList<>();
            store.addPropertyChangeListener(event -> writes.add(event.getProperty()));
            ToolSettingsService.ensureMigratedForTest(store);
            assertEquals(ToolMigrationTestSupport.withReadOnlyUpdates(preset, Set.of("owner_disabled", "obsolete_owner_tool", "clone_metadata_object", "sort_metadata", "edt_dialog", "standalone_server", "manage_profiling_results", "manage_tech_log", "template_content", "import_existing_project", "set_extension_base_project", "clone_metadata_set", "set_extension_object_mapping", "apply_metadata_changes")), disabled(store));
            assertEquals(preset, store.getString(PreferenceConstants.PREF_TOOL_PRESET_ID));
            assertEquals(32, store.getInt(PreferenceConstants.PREF_TOOL_PREFS_MIGRATION));
            assertEquals(List.of(PreferenceConstants.PREF_DISABLED_TOOLS,
                PreferenceConstants.PREF_TOOL_PREFS_MIGRATION), writes);
            writes.clear();
            ToolSettingsService.ensureMigratedForTest(store);
            assertTrue(writes.isEmpty());
        }
    }

    @Test
    public void version20PreservesOlderOptInsAndAddsSortMetadataAndEdtDialog()
    {
        for (String preset : List.of("analysis-only", "code-review"))
        {
            PreferenceStore store = stored(20, preset, Set.of("owner_disabled", "obsolete_owner_tool"));
            List<String> writes = new ArrayList<>();
            List<Set<String>> published = new ArrayList<>();
            store.addPropertyChangeListener(event -> {
                writes.add(event.getProperty());
                if (PreferenceConstants.PREF_DISABLED_TOOLS.equals(event.getProperty()))
                {
                    published.add(Set.copyOf(disabled(store)));
                }
            });
            ToolSettingsService.ensureMigratedForTest(store);
            assertEquals(ToolMigrationTestSupport.withReadOnlyUpdates(preset, Set.of("owner_disabled", "obsolete_owner_tool", "sort_metadata", "edt_dialog", "standalone_server", "manage_profiling_results", "manage_tech_log", "template_content", "import_existing_project", "set_extension_base_project", "clone_metadata_set", "set_extension_object_mapping", "apply_metadata_changes")), disabled(store));
            assertEquals("apply_metadata_changes,clone_metadata_set,edt_dialog,import_existing_project,manage_profiling_results,manage_tech_log,move_methods,obsolete_owner_tool,owner_disabled,semantic_index,"
                + (preset.equals("analysis-only") ? "semantic_search," : "")
                + "set_extension_base_project,set_extension_object_mapping,sort_metadata,standalone_server,template_content",
                store.getString(PreferenceConstants.PREF_DISABLED_TOOLS));
            assertEquals(List.of(ToolMigrationTestSupport.withReadOnlyUpdates(preset, Set.of("owner_disabled", "obsolete_owner_tool", "sort_metadata", "edt_dialog", "standalone_server", "manage_profiling_results", "manage_tech_log", "template_content", "import_existing_project", "set_extension_base_project", "clone_metadata_set", "set_extension_object_mapping", "apply_metadata_changes"))), published);
            assertEquals(preset, store.getString(PreferenceConstants.PREF_TOOL_PRESET_ID));
            assertEquals(32, store.getInt(PreferenceConstants.PREF_TOOL_PREFS_MIGRATION));
            assertEquals(List.of(PreferenceConstants.PREF_DISABLED_TOOLS,
                PreferenceConstants.PREF_TOOL_PREFS_MIGRATION), writes);
            writes.clear();
            ToolSettingsService.ensureMigratedForTest(store);
            assertTrue(writes.isEmpty());
        }
    }

    @Test
    public void version21AddsEdtDialogAndLaterWritersAndRetainsOlderOptIns()
    {
        for (String preset : List.of("analysis-only", "code-review"))
        {
            PreferenceStore store = stored(21, preset, Set.of("owner_disabled", "obsolete_owner_tool"));
            List<String> writes = new ArrayList<>();
            store.addPropertyChangeListener(event -> writes.add(event.getProperty()));
            ToolSettingsService.ensureMigratedForTest(store);
            assertEquals(ToolMigrationTestSupport.withReadOnlyUpdates(preset, Set.of("owner_disabled", "obsolete_owner_tool", "edt_dialog", "standalone_server", "manage_profiling_results", "manage_tech_log", "template_content", "import_existing_project", "set_extension_base_project", "clone_metadata_set", "set_extension_object_mapping", "apply_metadata_changes")), disabled(store));
            assertEquals(32, store.getInt(PreferenceConstants.PREF_TOOL_PREFS_MIGRATION));
            assertEquals(List.of(PreferenceConstants.PREF_DISABLED_TOOLS,
                PreferenceConstants.PREF_TOOL_PREFS_MIGRATION), writes);
            writes.clear();
            ToolSettingsService.ensureMigratedForTest(store);
            assertTrue(writes.isEmpty());
        }
    }

    @Test
    public void version22AddsStandaloneServerAndLaterWritersAndRetainsOlderOptIns()
    {
        for (String preset : List.of("analysis-only", "code-review"))
        {
            PreferenceStore store = stored(22, preset, Set.of("owner_disabled", "obsolete_owner_tool"));
            List<String> writes = new ArrayList<>();
            store.addPropertyChangeListener(event -> writes.add(event.getProperty()));
            ToolSettingsService.ensureMigratedForTest(store);
            assertEquals(ToolMigrationTestSupport.withReadOnlyUpdates(preset, Set.of("owner_disabled", "obsolete_owner_tool", "standalone_server", "manage_profiling_results", "manage_tech_log", "template_content", "import_existing_project", "set_extension_base_project", "clone_metadata_set", "set_extension_object_mapping", "apply_metadata_changes")), disabled(store));
            assertEquals(32, store.getInt(PreferenceConstants.PREF_TOOL_PREFS_MIGRATION));
            assertEquals(List.of(PreferenceConstants.PREF_DISABLED_TOOLS,
                PreferenceConstants.PREF_TOOL_PREFS_MIGRATION), writes);
            writes.clear();
            ToolSettingsService.ensureMigratedForTest(store);
            assertTrue(writes.isEmpty());
        }
    }

    @Test
    public void version30ReadOnlyStoresGainSemanticAndMoveExclusions()
    {
        for (String preset : List.of("analysis-only", "code-review", "custom", "development", "all-tools")) {
            PreferenceStore store = stored(30, preset, Set.of("owner_disabled"));
            ToolSettingsService.ensureMigratedForTest(store);
            assertEquals(ToolMigrationTestSupport.withReadOnlyUpdates(preset, Set.of("owner_disabled")), disabled(store));
            assertEquals(32, store.getInt(PreferenceConstants.PREF_TOOL_PREFS_MIGRATION));
        }
    }

    @Test
    public void version31OnlyReadOnlyProfilesExcludeMoveMethods()
    {
        for (String preset : List.of("analysis-only", "code-review", "custom", "development", "all-tools"))
        {
            PreferenceStore store = stored(31, preset, Set.of("owner_disabled"));
            ToolSettingsService.ensureMigratedForTest(store);
            assertEquals(preset, Set.of("analysis-only", "code-review").contains(preset)
                ? Set.of("owner_disabled", "move_methods") : Set.of("owner_disabled"), disabled(store));
            assertEquals(32, store.getInt(PreferenceConstants.PREF_TOOL_PREFS_MIGRATION));
        }
    }

    @Test
    public void version32RetainsOwnerOptInsWithoutWritingAgain()
    {
        for (String preset : List.of("analysis-only", "code-review"))
        {
            PreferenceStore store = stored(32, preset, Set.of("owner_disabled"));
            List<String> writes = new ArrayList<>();
            store.addPropertyChangeListener(event -> writes.add(event.getProperty()));
            ToolSettingsService.ensureMigratedForTest(store);
            assertEquals(Set.of("owner_disabled"), disabled(store));
            assertTrue(writes.isEmpty());
        }
    }

    @Test
    public void version29ReadOnlyStoresGainOnlyTheBatchWriterAndKeepOptIns()
    {
        for (String preset : List.of("analysis-only", "code-review"))
        {
            PreferenceStore store = stored(29, preset, Set.of("owner_disabled", "clone_metadata_set"));
            List<String> writes = new ArrayList<>();
            List<Set<String>> published = new ArrayList<>();
            store.addPropertyChangeListener(event -> {
                writes.add(event.getProperty());
                if (PreferenceConstants.PREF_DISABLED_TOOLS.equals(event.getProperty()))
                {
                    published.add(Set.copyOf(disabled(store)));
                }
            });
            ToolSettingsService.ensureMigratedForTest(store);
            assertEquals(preset, ToolMigrationTestSupport.withReadOnlyUpdates(preset, Set.of("owner_disabled", "clone_metadata_set", "apply_metadata_changes")), disabled(store));
            assertEquals(List.of(ToolMigrationTestSupport.withReadOnlyUpdates(preset, Set.of("owner_disabled", "clone_metadata_set", "apply_metadata_changes"))), published);
            assertEquals(List.of(PreferenceConstants.PREF_DISABLED_TOOLS,
                PreferenceConstants.PREF_TOOL_PREFS_MIGRATION), writes);
            writes.clear();
            ToolSettingsService.ensureMigratedForTest(store);
            assertTrue(writes.isEmpty());
            // An owner opt-in left out of the disabled set (clone_metadata_set) is not re-disabled.
            PreferenceStore optIn = stored(29, preset, Set.of("owner_disabled"));
            ToolSettingsService.ensureMigratedForTest(optIn);
            assertEquals(preset, ToolMigrationTestSupport.withReadOnlyUpdates(preset, Set.of("owner_disabled", "apply_metadata_changes")), disabled(optIn));
        }
        for (String preset : List.of("development", "all-tools", "custom", "future-preset", ""))
        {
            PreferenceStore store = stored(29, preset, Set.of("owner_disabled"));
            ToolSettingsService.ensureMigratedForTest(store);
            assertEquals(preset, Set.of("owner_disabled"), disabled(store));
        }
    }

    @Test
    public void version28ReadOnlyStoresGainTheSetClonerBatchWriterAndSemanticTools()
    {
        for (String preset : List.of("analysis-only", "code-review"))
        {
            PreferenceStore store = stored(28, preset, Set.of("owner_disabled"));
            List<String> writes = new ArrayList<>();
            List<Set<String>> published = new ArrayList<>();
            store.addPropertyChangeListener(event -> {
                writes.add(event.getProperty());
                if (PreferenceConstants.PREF_DISABLED_TOOLS.equals(event.getProperty()))
                {
                    published.add(Set.copyOf(disabled(store)));
                }
            });
            ToolSettingsService.ensureMigratedForTest(store);
            assertEquals(preset, ToolMigrationTestSupport.withReadOnlyUpdates(preset, Set.of("owner_disabled", "clone_metadata_set", "apply_metadata_changes")), disabled(store));
            assertEquals(List.of(ToolMigrationTestSupport.withReadOnlyUpdates(preset, Set.of("owner_disabled", "clone_metadata_set", "apply_metadata_changes"))), published);
            assertEquals(List.of(PreferenceConstants.PREF_DISABLED_TOOLS,
                PreferenceConstants.PREF_TOOL_PREFS_MIGRATION), writes);
            writes.clear();
            ToolSettingsService.ensureMigratedForTest(store);
            assertTrue(writes.isEmpty());
            assertEquals(32, store.getInt(PreferenceConstants.PREF_TOOL_PREFS_MIGRATION));
        }
        for (String preset : List.of("development", "all-tools", "custom", "future-preset", ""))
        {
            PreferenceStore store = stored(28, preset, Set.of("owner_disabled"));
            ToolSettingsService.ensureMigratedForTest(store);
            assertEquals(preset, Set.of("owner_disabled"), disabled(store));
        }
    }

    @Test
    public void version26ReadOnlyStoresGainTheLaterWriters()
    {
        for (String preset : List.of("analysis-only", "code-review"))
        {
            PreferenceStore store = stored(26, preset, Set.of("owner_disabled"));
            ToolSettingsService.ensureMigratedForTest(store);
            assertEquals(preset, ToolMigrationTestSupport.withReadOnlyUpdates(preset, Set.of("owner_disabled", "set_extension_base_project", "clone_metadata_set", "set_extension_object_mapping", "apply_metadata_changes")), disabled(store));
            assertEquals(32, store.getInt(PreferenceConstants.PREF_TOOL_PREFS_MIGRATION));
        }
        for (String preset : List.of("development", "all-tools", "custom", "future-preset", ""))
        {
            PreferenceStore store = stored(26, preset, Set.of("owner_disabled"));
            ToolSettingsService.ensureMigratedForTest(store);
            assertEquals(preset, Set.of("owner_disabled"), disabled(store));
        }
    }

    @Test
    public void version25ReadOnlyStoresGainTheLaterWriters()
    {
        for (String preset : List.of("analysis-only", "code-review"))
        {
            PreferenceStore store = stored(25, preset, Set.of("owner_disabled"));
            ToolSettingsService.ensureMigratedForTest(store);
            assertEquals(preset, ToolMigrationTestSupport.withReadOnlyUpdates(preset, Set.of("owner_disabled", "import_existing_project", "set_extension_base_project", "clone_metadata_set", "set_extension_object_mapping", "apply_metadata_changes")), disabled(store));
            assertEquals(32, store.getInt(PreferenceConstants.PREF_TOOL_PREFS_MIGRATION));
        }
        for (String preset : List.of("development", "all-tools", "custom", "future-preset", ""))
        {
            PreferenceStore store = stored(25, preset, Set.of("owner_disabled"));
            ToolSettingsService.ensureMigratedForTest(store);
            assertEquals(preset, Set.of("owner_disabled"), disabled(store));
        }
    }

    @Test
    public void version18PreservesExtensionOptInsAndAddsOnlyLaterObligations()
    {
        for (String preset : List.of("analysis-only", "code-review"))
        {
            PreferenceStore store = stored(18, preset, Set.of("owner_disabled", "obsolete_owner_tool"));
            List<String> writes = new ArrayList<>();
            store.addPropertyChangeListener(event -> writes.add(event.getProperty()));
            ToolSettingsService.ensureMigratedForTest(store);
            Set<String> expected = preset.equals("analysis-only")
                ? Set.of("owner_disabled", "obsolete_owner_tool", "open_editor", "clone_metadata_object", "sort_metadata", "edt_dialog", "standalone_server", "manage_profiling_results", "manage_tech_log", "template_content", "import_existing_project", "set_extension_base_project", "clone_metadata_set", "set_extension_object_mapping", "apply_metadata_changes")
                : Set.of("owner_disabled", "obsolete_owner_tool", "clone_metadata_object", "sort_metadata", "edt_dialog", "standalone_server", "manage_profiling_results", "manage_tech_log", "template_content", "import_existing_project", "set_extension_base_project", "clone_metadata_set", "set_extension_object_mapping", "apply_metadata_changes");
            assertEquals(preset, ToolMigrationTestSupport.withReadOnlyUpdates(preset, expected), disabled(store));
            assertEquals(preset, store.getString(PreferenceConstants.PREF_TOOL_PRESET_ID));
            assertEquals(32, store.getInt(PreferenceConstants.PREF_TOOL_PREFS_MIGRATION));
            assertEquals(List.of(PreferenceConstants.PREF_DISABLED_TOOLS,
                PreferenceConstants.PREF_TOOL_PREFS_MIGRATION), writes);
            writes.clear();
            ToolSettingsService.ensureMigratedForTest(store);
            assertTrue(writes.isEmpty());
        }
    }

    @Test
    public void version17ReadOnlyStoresKeepExtensionNavigationCloneAndSortDisabled()
    {
        for (String preset : List.of("analysis-only", "code-review"))
        {
            PreferenceStore store = stored(17, preset, Set.of("owner_disabled", "open_editor"));
            ToolSettingsService.ensureMigratedForTest(store);
            assertEquals(preset, ToolMigrationTestSupport.withReadOnlyUpdates(preset, Set.of("owner_disabled", "open_editor", "infobase_extensions", "clone_metadata_object", "sort_metadata", "edt_dialog", "standalone_server", "manage_profiling_results", "manage_tech_log", "template_content", "import_existing_project", "set_extension_base_project", "clone_metadata_set", "set_extension_object_mapping", "apply_metadata_changes")), disabled(store));
            assertEquals(preset, store.getString(PreferenceConstants.PREF_TOOL_PRESET_ID));
            assertEquals(32, store.getInt(PreferenceConstants.PREF_TOOL_PREFS_MIGRATION));
        }
    }

    @Test
    public void newerStepsLeaveOtherOrMissingPresetPromisesUnchanged()
    {
        for (int version : List.of(15, 16, 17, 18, 19, 20, 21, 22, 23, 24, 25, 26, 27, 28, 29))
        {
            for (String preset : List.of("development", "all-tools", "custom", "future-preset", ""))
            {
                PreferenceStore store = stored(version, preset, Set.of("owner_disabled"));
                ToolSettingsService.ensureMigratedForTest(store);
                assertEquals(preset, Set.of("owner_disabled"), disabled(store));
                assertEquals(!preset.isEmpty(), store.contains(PreferenceConstants.PREF_TOOL_PRESET_ID));
                assertEquals(preset, store.getString(PreferenceConstants.PREF_TOOL_PRESET_ID));
                assertEquals(32, store.getInt(PreferenceConstants.PREF_TOOL_PREFS_MIGRATION));
            }
        }
    }

    private static PreferenceStore stored(int version, String preset, Set<String> disabled)
    {
        PreferenceStore store = new PreferenceStore();
        store.setDefault(PreferenceConstants.PREF_DISABLED_TOOLS, PreferenceConstants.DEFAULT_DISABLED_TOOLS);
        store.setValue(PreferenceConstants.PREF_DISABLED_TOOLS, ToolSettingsService.serializeDisabledTools(disabled));
        store.setValue(PreferenceConstants.PREF_TOOL_PREFS_MIGRATION, version);
        if (!preset.isEmpty())
        {
            store.setValue(PreferenceConstants.PREF_TOOL_PRESET_ID, preset);
        }
        return store;
    }

    private static Set<String> disabled(PreferenceStore store)
    {
        return ToolSettingsService.parseDisabledTools(store.getString(PreferenceConstants.PREF_DISABLED_TOOLS));
    }
}
