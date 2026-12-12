// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import com._1c.g5.v8.dt.metadata.mdclass.CompatibilityMode;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.extension.MdClassExtensionFactory;
import com._1c.g5.v8.dt.metadata.mdclass.extension.type.MdPropertyState;

public class ConfigurationCompatibilityWarningsTest
{
    @Test
    public void checkedCopyAndOwnModeAreIndependentAndNeverRewritten()
    {
        var root = MdClassFactory.eINSTANCE.createConfiguration();
        var block = MdClassExtensionFactory.eINSTANCE.createConfigurationExtension();
        root.setExtension(block);
        block.setCompatibilityMode(MdPropertyState.CHECKED);
        root.setCompatibilityMode(CompatibilityMode.VERSION8_327);
        root.setConfigurationExtensionCompatibilityMode(CompatibilityMode.VERSION8_320);

        var modes = ConfigurationRoot.Modes.of(root);
        var warnings = modes.warnings("Payments", CompatibilityMode.VERSION8_310);
        assertEquals(2, warnings.size());
        assertTrue(warnings.get(0).contains("Payments") && warnings.get(0).contains("Checked compatibilityMode"));
        assertTrue(warnings.get(1).contains("Payments") && warnings.get(1).contains("configurationExtensionCompatibilityMode"));
        assertTrue(modes.warnings("Payments", CompatibilityMode.VERSION8_327).isEmpty());
        assertEquals(1, modes.warnings("Payments", CompatibilityMode.VERSION8_320).size());
        assertEquals(CompatibilityMode.VERSION8_327, root.getCompatibilityMode());
        assertEquals(CompatibilityMode.VERSION8_320, root.getConfigurationExtensionCompatibilityMode());

        block.setCompatibilityMode(MdPropertyState.NONE);
        var unchecked = ConfigurationRoot.Modes.of(root);
        assertTrue(unchecked.warnings("Payments", CompatibilityMode.VERSION8_320).isEmpty());
        assertEquals(1, unchecked.warnings("Payments", CompatibilityMode.VERSION8_310).size());
    }
}
