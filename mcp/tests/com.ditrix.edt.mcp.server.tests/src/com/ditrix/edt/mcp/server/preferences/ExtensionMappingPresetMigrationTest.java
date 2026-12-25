// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.preferences;

import static org.junit.Assert.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.eclipse.jface.preference.PreferenceStore;
import org.junit.Test;

import com.ditrix.edt.mcp.server.settings.PreferenceConstants;

public class ExtensionMappingPresetMigrationTest
{
    @Test
    public void version28PreservesReadOnlyPromisesAndOwnerDisablesOnce()
    {
        for (ToolPreset preset : ToolPreset.values())
        {
            for (boolean disabledSibling : new boolean[] {false, true})
            {
                PreferenceStore store = new PreferenceStore();
                store.setValue(PreferenceConstants.PREF_TOOL_PREFS_MIGRATION, 27);
                store.setValue(PreferenceConstants.PREF_TOOL_PRESET_ID, preset.getId());
                store.setValue(PreferenceConstants.PREF_DISABLED_TOOLS,
                    ToolSettingsService.serializeDisabledTools(disabledSibling
                        ? Set.of("owner_disabled", "modify_metadata") : Set //$NON-NLS-1$ //$NON-NLS-2$
                            .of("owner_disabled"))); //$NON-NLS-1$
                List<String> writes = new ArrayList<>();
                store.addPropertyChangeListener(event -> writes.add(event.getProperty()));
                ToolSettingsService.ensureMigratedForTest(store);
                Set<String> expected = preset.isReadOnly()
                    ? disabledSibling
                        ? Set.of("owner_disabled", "modify_metadata", //$NON-NLS-1$ //$NON-NLS-2$
                            "set_extension_object_mapping", "clone_metadata_set", "apply_metadata_changes") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        : Set.of("owner_disabled", "set_extension_object_mapping", "clone_metadata_set", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                            "apply_metadata_changes")
                    : disabledSibling
                        ? Set.of("owner_disabled", "modify_metadata", "set_extension_object_mapping") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        : Set.of("owner_disabled"); //$NON-NLS-1$
                assertEquals(preset.getId(), ToolMigrationTestSupport.withReadOnlyUpdates(preset.getId(), expected), ToolSettingsService.parseDisabledTools(
                    store.getString(PreferenceConstants.PREF_DISABLED_TOOLS)));
                assertEquals(preset.isReadOnly() || disabledSibling
                    ? List.of(PreferenceConstants.PREF_DISABLED_TOOLS, PreferenceConstants.PREF_TOOL_PREFS_MIGRATION)
                    : List.of(PreferenceConstants.PREF_TOOL_PREFS_MIGRATION), writes);
                assertEquals(preset.getId(), store.getString(PreferenceConstants.PREF_TOOL_PRESET_ID));
                assertEquals(32, store.getInt(PreferenceConstants.PREF_TOOL_PREFS_MIGRATION));
                store.setValue(PreferenceConstants.PREF_DISABLED_TOOLS, "owner_disabled"); //$NON-NLS-1$
                writes.clear();
                ToolSettingsService.ensureMigratedForTest(store);
                assertEquals("owner_disabled", store.getString(PreferenceConstants.PREF_DISABLED_TOOLS)); //$NON-NLS-1$
                assertTrue(writes.isEmpty());
            }
        }
    }

    @Test
    public void version29DoesNotReapplyMappingEvenWhenItsSiblingIsDisabled()
    {
        for (ToolPreset preset : ToolPreset.values())
        {
            PreferenceStore store = new PreferenceStore();
            store.setValue(PreferenceConstants.PREF_TOOL_PREFS_MIGRATION, 28);
            store.setValue(PreferenceConstants.PREF_TOOL_PRESET_ID, preset.getId());
            store.setValue(PreferenceConstants.PREF_DISABLED_TOOLS,
                "modify_metadata,owner_disabled"); //$NON-NLS-1$
            List<String> writes = new ArrayList<>();
            store.addPropertyChangeListener(event -> writes.add(event.getProperty()));
            ToolSettingsService.ensureMigratedForTest(store);
            Set<String> expected = preset.isReadOnly()
                ? Set.of("owner_disabled", "modify_metadata", "clone_metadata_set", "apply_metadata_changes") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                : Set.of("owner_disabled", "modify_metadata"); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals(preset.getId(), ToolMigrationTestSupport.withReadOnlyUpdates(preset.getId(), expected), ToolSettingsService.parseDisabledTools(
                store.getString(PreferenceConstants.PREF_DISABLED_TOOLS)));
            assertEquals(preset.isReadOnly()
                ? List.of(PreferenceConstants.PREF_DISABLED_TOOLS, PreferenceConstants.PREF_TOOL_PREFS_MIGRATION)
                : List.of(PreferenceConstants.PREF_TOOL_PREFS_MIGRATION), writes);
            assertEquals(32, store.getInt(PreferenceConstants.PREF_TOOL_PREFS_MIGRATION));
            writes.clear();
            ToolSettingsService.ensureMigratedForTest(store);
            assertTrue(writes.isEmpty());
        }
    }
}
