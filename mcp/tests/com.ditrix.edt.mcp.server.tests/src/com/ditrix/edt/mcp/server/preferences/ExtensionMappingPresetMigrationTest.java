// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.preferences;

import static org.junit.Assert.*;

import java.util.Set;

import org.eclipse.jface.preference.PreferenceStore;
import org.junit.Test;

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
                ToolSettingsService.ensureMigratedForTest(store);
                String disabled = store.getString(PreferenceConstants.PREF_DISABLED_TOOLS);
                assertEquals(preset.isReadOnly() || disabledSibling, disabled
                    .contains("set_extension_object_mapping")); //$NON-NLS-1$
                assertTrue(disabled.contains("owner_disabled")); //$NON-NLS-1$
                assertEquals(preset.getId(), store.getString(PreferenceConstants.PREF_TOOL_PRESET_ID));
                assertEquals(28, store.getInt(PreferenceConstants.PREF_TOOL_PREFS_MIGRATION));
                store.setValue(PreferenceConstants.PREF_DISABLED_TOOLS, "owner_disabled"); //$NON-NLS-1$
                ToolSettingsService.ensureMigratedForTest(store);
                assertEquals("owner_disabled", store.getString(PreferenceConstants.PREF_DISABLED_TOOLS)); //$NON-NLS-1$
            }
        }
    }
}
