/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.preferences;

import static org.junit.Assert.*;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.eclipse.jface.preference.PreferenceStore;
import org.junit.Test;

/** Version 17 adds project_checks after the independently owned v15/v16 migrations. */
public class ProjectChecksMigrationTest
{
    @Test
    public void testVersion17ReadOnlyStoresGainProjectChecksAndKeepOwnerEdits()
    {
        for (String preset : List.of("analysis-only", "code-review"))
        {
            PreferenceStore store = stored(preset, 16);
            ToolSettingsService.ensureMigratedForTest(store);
            Set<String> expected = preset.equals("analysis-only")
                ? Set.of("owner_disabled_tool", "project_checks", //$NON-NLS-1$ //$NON-NLS-2$
                    "infobase_extensions", "clone_metadata_object", //$NON-NLS-1$ //$NON-NLS-2$
                    "sort_metadata", "open_editor", "edt_dialog", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    "standalone_server", "manage_profiling_results", //$NON-NLS-1$ //$NON-NLS-2$
                    "manage_tech_log", "template_content", //$NON-NLS-1$ //$NON-NLS-2$
                    "import_existing_project", "set_extension_base_project", //$NON-NLS-1$ //$NON-NLS-2$
                    "set_extension_object_mapping") //$NON-NLS-1$
                : Set.of("owner_disabled_tool", "project_checks", //$NON-NLS-1$ //$NON-NLS-2$
                    "infobase_extensions", "clone_metadata_object", //$NON-NLS-1$ //$NON-NLS-2$
                    "sort_metadata", "edt_dialog", "standalone_server", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    "manage_profiling_results", "manage_tech_log", //$NON-NLS-1$ //$NON-NLS-2$
                    "template_content", "import_existing_project", //$NON-NLS-1$ //$NON-NLS-2$
                    "set_extension_base_project", "set_extension_object_mapping"); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals(expected, disabled(store));
            assertEquals(preset, store.getString(PreferenceConstants.PREF_TOOL_PRESET_ID));
            assertEquals(PreferenceConstants.TOOL_PREFS_MIGRATION_VERSION,
                store.getInt(PreferenceConstants.PREF_TOOL_PREFS_MIGRATION));
        }
    }

    @Test
    public void testBothCurrentReadOnlyPresetsExcludeProjectChecksByName()
    {
        assertTrue(ToolPreset.ReadOnlyPolicy.READ_ONLY_EXCLUDED_BY_NAME.contains("project_checks"));
        assertTrue(ToolPreset.ANALYSIS_ONLY.getDisabledTools().contains("project_checks"));
        assertTrue(ToolPreset.CODE_REVIEW.getDisabledTools().contains("project_checks"));
        assertFalse(ToolPreset.DEVELOPMENT.getDisabledTools().contains("project_checks"));
    }

    @Test
    public void testTheStepIsRegisteredInBothHistoricalAdditionMaps()
    {
        for (var additions : List.of(ToolSettingsService.ANALYSIS_ONLY_MIGRATION_ADDITIONS_BY_VERSION,
            ToolSettingsService.CODE_REVIEW_MIGRATION_ADDITIONS_BY_VERSION))
        {
            assertTrue(additions.get(17).contains("project_checks"));
        }
    }

    @Test
    public void testDevelopmentCustomUnknownAndMissingProvenanceAreUnchanged()
    {
        for (String preset : List.of("development", "custom", "future-preset", "all-tools", ""))
        {
            PreferenceStore store = stored(preset, 16);
            ToolSettingsService.ensureMigratedForTest(store);
            assertEquals(Set.of("owner_disabled_tool"), disabled(store));
        }
    }

    @Test
    public void testAnAlreadyMigratedStoreRetainsOwnerReenableAndDoesNotWriteAgain()
    {
        PreferenceStore store = stored("code-review", PreferenceConstants.TOOL_PREFS_MIGRATION_VERSION);
        int[] writes = {0};
        store.addPropertyChangeListener(event -> writes[0]++);
        ToolSettingsService.ensureMigratedForTest(store);
        assertEquals(Set.of("owner_disabled_tool"), disabled(store));
        assertEquals(0, writes[0]);
    }

    @Test
    public void testMigrationWritesTheDisabledSetOnceAndIsIdempotent()
    {
        PreferenceStore store = stored("analysis-only", 16);
        int[] writes = {0};
        store.addPropertyChangeListener(event -> {
            if (PreferenceConstants.PREF_DISABLED_TOOLS.equals(event.getProperty()))
            {
                writes[0]++;
            }
        });
        ToolSettingsService.ensureMigratedForTest(store);
        Set<String> migrated = new HashSet<>(disabled(store));
        ToolSettingsService.ensureMigratedForTest(store);
        assertTrue(migrated.contains("project_checks"));
        assertEquals(migrated, disabled(store));
        assertEquals(1, writes[0]);
    }

    private static PreferenceStore stored(String preset, int version)
    {
        PreferenceStore store = new PreferenceStore();
        store.setDefault(PreferenceConstants.PREF_DISABLED_TOOLS, PreferenceConstants.DEFAULT_DISABLED_TOOLS);
        store.setValue(PreferenceConstants.PREF_DISABLED_TOOLS, "owner_disabled_tool");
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
