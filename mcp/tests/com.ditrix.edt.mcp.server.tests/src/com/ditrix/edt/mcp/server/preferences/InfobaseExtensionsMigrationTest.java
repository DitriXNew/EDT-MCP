/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.preferences;

import static org.junit.Assert.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.eclipse.jface.preference.PreferenceStore;
import org.junit.Test;

/** Literal v18 boundary fixtures keep the new obligation independent of preset-derived sets. */
public class InfobaseExtensionsMigrationTest
{
    @Test
    public void version18RegistersOnlyTheExtensionToolAndKeepsPriorSteps()
    {
        assertEquals(28, PreferenceConstants.TOOL_PREFS_MIGRATION_VERSION);
        for (var additions : List.of(ToolSettingsService.ANALYSIS_ONLY_MIGRATION_ADDITIONS_BY_VERSION,
            ToolSettingsService.CODE_REVIEW_MIGRATION_ADDITIONS_BY_VERSION))
        {
            assertEquals(Set.of("business_process_route_map"), additions.get(16));
            assertEquals(Set.of("project_checks"), additions.get(17));
            assertEquals(Set.of("infobase_extensions"), additions.get(18));
        }
    }

    @Test
    public void version17ReadOnlyStoresGainLaterToolsAndRetainOwnerEdits()
    {
        for (String id : List.of("analysis-only", "code-review"))
        {
            PreferenceStore store = stored(17, id, Set.of("owner_disabled", "obsolete_owner_tool"));
            ToolSettingsService.ensureMigratedForTest(store);
            Set<String> expected = id.equals("analysis-only")
                ? Set.of("owner_disabled", "obsolete_owner_tool", //$NON-NLS-1$ //$NON-NLS-2$
                    "infobase_extensions", "clone_metadata_object", //$NON-NLS-1$ //$NON-NLS-2$
                    "sort_metadata", "open_editor", "edt_dialog", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    "standalone_server", "manage_profiling_results", //$NON-NLS-1$ //$NON-NLS-2$
                    "manage_tech_log", "template_content", //$NON-NLS-1$ //$NON-NLS-2$
                    "import_existing_project", "set_extension_base_project", //$NON-NLS-1$ //$NON-NLS-2$
                    "set_extension_object_mapping") //$NON-NLS-1$
                : Set.of("owner_disabled", "obsolete_owner_tool", //$NON-NLS-1$ //$NON-NLS-2$
                    "infobase_extensions", "clone_metadata_object", //$NON-NLS-1$ //$NON-NLS-2$
                    "sort_metadata", "edt_dialog", "standalone_server", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    "manage_profiling_results", "manage_tech_log", //$NON-NLS-1$ //$NON-NLS-2$
                    "template_content", "import_existing_project", //$NON-NLS-1$ //$NON-NLS-2$
                    "set_extension_base_project", "set_extension_object_mapping"); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals(expected, disabled(store));
            assertEquals(id, store.getString(PreferenceConstants.PREF_TOOL_PRESET_ID));
            assertEquals(28, store.getInt(PreferenceConstants.PREF_TOOL_PREFS_MIGRATION));
        }
    }

    @Test
    public void version16PublishesTheCombinedVersion17Through28AdditionsOnce()
    {
        PreferenceStore store = stored(16, "code-review", Set.of("owner_disabled"));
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
        assertEquals(List.of(Set.of("owner_disabled", "project_checks", //$NON-NLS-1$ //$NON-NLS-2$
            "infobase_extensions", "clone_metadata_object", "sort_metadata", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "edt_dialog", "standalone_server", "manage_profiling_results", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "manage_tech_log", "template_content", "import_existing_project", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "set_extension_base_project", "set_extension_object_mapping")), published); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(List.of(PreferenceConstants.PREF_DISABLED_TOOLS,
            PreferenceConstants.PREF_TOOL_PREFS_MIGRATION), writes);
        assertEquals(28, store.getInt(PreferenceConstants.PREF_TOOL_PREFS_MIGRATION));
        writes.clear();
        ToolSettingsService.ensureMigratedForTest(store);
        assertTrue(writes.isEmpty());
    }

    @Test
    public void nonReadOnlyAndMissingProvenanceNeverInferAPresetFromItsShape()
    {
        for (String id : List.of("development", "all-tools", "custom", "future-preset", ""))
        {
            PreferenceStore store = stored(17, id, ToolSettingsService.ANALYSIS_ONLY_RECOGNITION_SHAPE);
            String before = store.getString(PreferenceConstants.PREF_DISABLED_TOOLS);
            ToolSettingsService.ensureMigratedForTest(store);
            assertEquals(before, store.getString(PreferenceConstants.PREF_DISABLED_TOOLS));
            assertEquals(!id.isEmpty(), store.contains(PreferenceConstants.PREF_TOOL_PRESET_ID));
            assertEquals(id, store.getString(PreferenceConstants.PREF_TOOL_PRESET_ID));
            assertEquals(28, store.getInt(PreferenceConstants.PREF_TOOL_PREFS_MIGRATION));
        }
    }

    @Test
    public void ownerReenableAfterMigrationSurvivesWithoutAnyFurtherWrites()
    {
        for (String id : List.of("analysis-only", "code-review"))
        {
            PreferenceStore store = stored(17, id, Set.of("owner_disabled"));
            ToolSettingsService.ensureMigratedForTest(store);
            assertTrue(disabled(store).contains("infobase_extensions"));
            assertTrue(disabled(store).contains("clone_metadata_object"));
            assertTrue(disabled(store).contains("sort_metadata"));
            store.setValue(PreferenceConstants.PREF_DISABLED_TOOLS, "obsolete_owner_tool, owner_disabled");
            List<String> writes = new ArrayList<>();
            store.addPropertyChangeListener(event -> writes.add(event.getProperty()));
            ToolSettingsService.ensureMigratedForTest(store);
            assertEquals("obsolete_owner_tool, owner_disabled", store.getString(PreferenceConstants.PREF_DISABLED_TOOLS));
            assertTrue(writes.isEmpty());
            assertEquals(id, store.getString(PreferenceConstants.PREF_TOOL_PRESET_ID));
        }
    }

    @Test
    public void alreadyDisabledLaterToolsNeedOnlyTheVersionStamp()
    {
        PreferenceStore store = stored(17, "analysis-only", Set.of("owner_disabled", //$NON-NLS-1$ //$NON-NLS-2$
            "infobase_extensions", "clone_metadata_object", "sort_metadata", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "open_editor", "edt_dialog", "standalone_server", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "manage_profiling_results", "manage_tech_log", "template_content", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "import_existing_project", "set_extension_base_project", //$NON-NLS-1$ //$NON-NLS-2$
            "set_extension_object_mapping")); //$NON-NLS-1$
        String before = store.getString(PreferenceConstants.PREF_DISABLED_TOOLS);
        List<String> writes = new ArrayList<>();
        store.addPropertyChangeListener(event -> writes.add(event.getProperty()));
        ToolSettingsService.ensureMigratedForTest(store);
        assertEquals(before, store.getString(PreferenceConstants.PREF_DISABLED_TOOLS));
        assertEquals(List.of(PreferenceConstants.PREF_TOOL_PREFS_MIGRATION), writes);
        assertEquals(28, store.getInt(PreferenceConstants.PREF_TOOL_PREFS_MIGRATION));
    }

    @Test
    public void defaultValuedStoreDoesNotMaterializeAnExplicitDisabledList()
    {
        PreferenceStore store = new PreferenceStore();
        store.setDefault(PreferenceConstants.PREF_DISABLED_TOOLS, PreferenceConstants.DEFAULT_DISABLED_TOOLS);
        store.setValue(PreferenceConstants.PREF_TOOL_PRESET_ID, "analysis-only");
        store.setValue(PreferenceConstants.PREF_TOOL_PREFS_MIGRATION, 17);
        List<String> writes = new ArrayList<>();
        store.addPropertyChangeListener(event -> writes.add(event.getProperty()));
        ToolSettingsService.ensureMigratedForTest(store);
        assertTrue(store.isDefault(PreferenceConstants.PREF_DISABLED_TOOLS));
        assertEquals(PreferenceConstants.DEFAULT_DISABLED_TOOLS, store.getString(PreferenceConstants.PREF_DISABLED_TOOLS));
        assertEquals(List.of(PreferenceConstants.PREF_TOOL_PREFS_MIGRATION), writes);
    }

    private static PreferenceStore stored(int version, String id, Set<String> disabled)
    {
        PreferenceStore store = new PreferenceStore();
        store.setDefault(PreferenceConstants.PREF_DISABLED_TOOLS, PreferenceConstants.DEFAULT_DISABLED_TOOLS);
        store.setValue(PreferenceConstants.PREF_DISABLED_TOOLS, ToolSettingsService.serializeDisabledTools(disabled));
        store.setValue(PreferenceConstants.PREF_TOOL_PREFS_MIGRATION, version);
        if (!id.isEmpty())
        {
            store.setValue(PreferenceConstants.PREF_TOOL_PRESET_ID, id);
        }
        return store;
    }

    private static Set<String> disabled(PreferenceStore store)
    {
        return ToolSettingsService.parseDisabledTools(store.getString(PreferenceConstants.PREF_DISABLED_TOOLS));
    }
}
