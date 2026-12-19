// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.*;

import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

import com._1c.g5.v8.dt.metadata.mdclass.CompatibilityMode;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.ObjectBelonging;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.tools.metadata.details.AssignableProperties;
import com.ditrix.edt.mcp.server.utils.ConfigurationRoot;
import com.ditrix.edt.mcp.server.utils.MdNameNormalizer;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier.PreparedChange;
import com.google.gson.JsonObject;

public class ConfigurationCompatibilityModeTest
{
    private final Configuration config = MdClassFactory.eINSTANCE.createConfiguration();
    private final List<PreparedChange> changes = new ArrayList<>();

    private String prepare(Version runtime, String value)
    {
        JsonObject property = new JsonObject();
        property.addProperty("name", "compatibilityMode");
        property.addProperty("value", value);
        return MetadataPropertyApplier.validateAndPrepare(
            new MetadataPropertyApplier.BatchContext(null, null, config, runtime), config, List.of(property), changes,
            new MdNameNormalizer.Report(false), false);
    }

    @Test public void detailsAndRefusalsOfferTheSameVersionedChoices()
    {
        config.setCompatibilityMode(CompatibilityMode.VERSION8_39);
        String expected = "8.3.10, 8.3.9, 8.3.8, 8.3.7, 8.3.6";
        String table = AssignableProperties.formatConfigurationRootAssignable(config, false, Version.V8_3_10);
        assertTrue(table, table.contains("| compatibilityMode | ENUM | Version8_3_9 | " + expected + " |"));
        for (String invalid : List.of("8.3.11", "Version8_3_11", "8.3.5", "invalid"))
        {
            String error = prepare(Version.V8_3_10, invalid);
            assertTrue(error, error.contains("Runtime-Version") && error.contains("Allowed: " + expected + "."));
            assertTrue(changes.isEmpty());
            assertSame(CompatibilityMode.VERSION8_39, config.getCompatibilityMode());
        }
    }

    @Test public void supportedModeChangesOnlyWhenThePreparedChangeIsApplied()
    {
        config.setCompatibilityMode(CompatibilityMode.VERSION8_327);
        assertNull(prepare(Version.V8_5_1, "8.3.10"));
        assertSame(CompatibilityMode.VERSION8_327, config.getCompatibilityMode());
        changes.get(0).applyTo(config, null);
        assertSame(CompatibilityMode.VERSION8_310, config.getCompatibilityMode());
    }

    @Test public void legacyModeRemainsListedAndMissingRuntimeCannotAuthorizeAChange()
    {
        config.setCompatibilityMode(CompatibilityMode.VERSION8_35);
        assertEquals(List.of("8.3.6", "8.3.5"), ConfigurationRoot.compatibilityModes(config, Version.V8_3_6));
        assertTrue(prepare(null, "8.3.6").contains("Runtime-Version"));
        assertTrue(changes.isEmpty());
    }

    @Test public void adoptedModeCannotBeChangedEvenWhenTheProjectIsNotAvailable()
    {
        config.setObjectBelonging(ObjectBelonging.ADOPTED);
        String refusal = prepare(Version.V8_5_1, "8.3.10");
        assertTrue(refusal, refusal.contains("compatibilityMode") && refusal.contains("state: None|Checked"));
        assertTrue(changes.isEmpty());
    }

    @Test public void defaultSearchFormBlocksDowngradesThrough8314()
    {
        config.setCompatibilityMode(CompatibilityMode.VERSION8_327);
        config.setDefaultSearchForm(MdClassFactory.eINSTANCE.createCommonForm());
        assertTrue(prepare(Version.V8_3_27, "8.3.14").contains("defaultSearchForm"));
        assertTrue(changes.isEmpty());
        assertNull(prepare(Version.V8_3_27, "Version8_3_15"));
        assertEquals(CompatibilityMode.VERSION8_315, changes.get(0).value());
    }
}
