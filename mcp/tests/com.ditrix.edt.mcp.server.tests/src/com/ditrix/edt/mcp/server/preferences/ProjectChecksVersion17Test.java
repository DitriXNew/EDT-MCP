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

/** Master owns v15, #449 owns v16, and project_checks owns only v17. */
public class ProjectChecksVersion17Test
{
    @Test
    public void version17IsRegisteredWithoutTakingTheVersion16Step()
    {
        assertEquals(28, PreferenceConstants.TOOL_PREFS_MIGRATION_VERSION);
        for (var additions : List.of(ToolSettingsService.ANALYSIS_ONLY_MIGRATION_ADDITIONS_BY_VERSION,
            ToolSettingsService.CODE_REVIEW_MIGRATION_ADDITIONS_BY_VERSION))
        {
            assertEquals(Set.of("get_form_screenshot"), additions.get(15));
            assertEquals(Set.of("business_process_route_map"), additions.get(16));
            assertEquals(Set.of("project_checks"), additions.get(17));
        }
    }

    @Test
    public void version16ReadOnlyStoresReceiveProjectChecksAndRetainOwnerEdits()
    {
        migrateReadOnly(16);
    }

    @Test
    public void version15ReadOnlyStoresAlsoReceiveProjectChecks()
    {
        migrateReadOnly(15);
    }

    @Test
    public void version14StoresRetainMastersUniversalScreenshotAddition()
    {
        for (String id : List.of("analysis-only", "development", "custom"))
        {
            PreferenceStore store = stored(id, 14);
            ToolSettingsService.ensureMigratedForTest(store);
            Set<String> expected = id.equals("analysis-only")
                ? Set.of("owner_disabled", "get_form_screenshot", //$NON-NLS-1$ //$NON-NLS-2$
                    "business_process_route_map", "project_checks", //$NON-NLS-1$ //$NON-NLS-2$
                    "infobase_extensions", "clone_metadata_object", //$NON-NLS-1$ //$NON-NLS-2$
                    "sort_metadata", "open_editor", "edt_dialog", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    "standalone_server", "manage_profiling_results", //$NON-NLS-1$ //$NON-NLS-2$
                    "manage_tech_log", "template_content", //$NON-NLS-1$ //$NON-NLS-2$
                    "import_existing_project", "set_extension_base_project", //$NON-NLS-1$ //$NON-NLS-2$
                    "set_extension_object_mapping") //$NON-NLS-1$
                : Set.of("owner_disabled", "get_form_screenshot");
            assertEquals(expected, disabled(store));
            assertEquals(PreferenceConstants.TOOL_PREFS_MIGRATION_VERSION,
                store.getInt(PreferenceConstants.PREF_TOOL_PREFS_MIGRATION));
        }
    }

    private static void migrateReadOnly(int version)
    {
        for (String id : List.of("analysis-only", "code-review"))
        {
            PreferenceStore store = stored(id, version);
            ToolSettingsService.ensureMigratedForTest(store);
            Set<String> expected = new HashSet<>(version < 16
                ? Set.of("owner_disabled", "business_process_route_map", //$NON-NLS-1$ //$NON-NLS-2$
                    "project_checks", "infobase_extensions", //$NON-NLS-1$ //$NON-NLS-2$
                    "clone_metadata_object", "sort_metadata", "edt_dialog", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    "standalone_server", "manage_profiling_results", //$NON-NLS-1$ //$NON-NLS-2$
                    "manage_tech_log", "template_content", //$NON-NLS-1$ //$NON-NLS-2$
                    "import_existing_project", "set_extension_base_project", //$NON-NLS-1$ //$NON-NLS-2$
                    "set_extension_object_mapping") //$NON-NLS-1$
                : Set.of("owner_disabled", "project_checks", //$NON-NLS-1$ //$NON-NLS-2$
                    "infobase_extensions", "clone_metadata_object", //$NON-NLS-1$ //$NON-NLS-2$
                    "sort_metadata", "edt_dialog", "standalone_server", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    "manage_profiling_results", "manage_tech_log", //$NON-NLS-1$ //$NON-NLS-2$
                    "template_content", "import_existing_project", //$NON-NLS-1$ //$NON-NLS-2$
                    "set_extension_base_project", "set_extension_object_mapping")); //$NON-NLS-1$ //$NON-NLS-2$
            if (id.equals("analysis-only"))
            {
                expected.add("open_editor");
            }
            assertEquals(expected, disabled(store));
            assertEquals(id, store.getString(PreferenceConstants.PREF_TOOL_PRESET_ID));
            assertEquals(PreferenceConstants.TOOL_PREFS_MIGRATION_VERSION,
                store.getInt(PreferenceConstants.PREF_TOOL_PREFS_MIGRATION));
        }
    }

    private static PreferenceStore stored(String id, int version)
    {
        PreferenceStore store = new PreferenceStore();
        store.setValue(PreferenceConstants.PREF_DISABLED_TOOLS, "owner_disabled");
        store.setValue(PreferenceConstants.PREF_TOOL_PRESET_ID, id);
        store.setValue(PreferenceConstants.PREF_TOOL_PREFS_MIGRATION, version);
        return store;
    }

    private static Set<String> disabled(PreferenceStore store)
    {
        return ToolSettingsService.parseDisabledTools(store.getString(PreferenceConstants.PREF_DISABLED_TOOLS));
    }
}
