// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.metadata.write;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.List;

import org.junit.Test;

import com._1c.g5.v8.dt.metadata.mdclass.Catalog;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com.ditrix.edt.mcp.server.tools.metadata.write.PredefinedDeleteReferences.PredefinedRefScan;
import com.ditrix.edt.mcp.server.utils.PredefinedWriter;
import com.ditrix.edt.mcp.server.utils.SkippedChecks;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** What a predefined-item delete says when EDT skips the checks that index BSL references. */
public class PredefinedItemDeleteSkippedChecksTest
{
    private static final String FQN = "Catalog.Products.Predefined.Blue"; //$NON-NLS-1$

    private static final PredefinedWriter.PredefinedRef REF = PredefinedWriter.parseRef(FQN);

    private final PredefinedWriter.DeletePreview item = blueItem();

    private static PredefinedWriter.DeletePreview blueItem()
    {
        Catalog catalog = MdClassFactory.eINSTANCE.createCatalog();
        var predefined = MdClassFactory.eINSTANCE.createCatalogPredefined();
        var blue = MdClassFactory.eINSTANCE.createCatalogPredefinedItem();
        blue.setName("Blue"); //$NON-NLS-1$
        predefined.getItems().add(blue);
        catalog.setPredefined(predefined);
        return PredefinedWriter.preview(catalog, "Blue"); //$NON-NLS-1$
    }

    private static PredefinedRefScan scan(boolean jvmFlag, String... projects)
    {
        return new PredefinedRefScan(List.of(), true, new SkippedChecks(jvmFlag, List.of(projects)));
    }

    private static JsonObject json(String answer)
    {
        return JsonParser.parseString(answer).getAsJsonObject();
    }

    private static void assertDisclosed(JsonObject answer, String cause)
    {
        String message = answer.get("message").getAsString(); //$NON-NLS-1$
        assertTrue(message, message.contains("BSL references may be missing: " + cause)); //$NON-NLS-1$
        assertTrue(message, message.contains("search_in_code")); //$NON-NLS-1$
        assertFalse(answer.get("bslReferenceScanComplete").getAsBoolean()); //$NON-NLS-1$
    }

    @Test
    public void thePreviewTheConsentAndTheAnswerDiscloseEitherSwitchWithoutBlocking()
    {
        for (PredefinedRefScan scan : List.of(scan(false, "Demo"), scan(true))) //$NON-NLS-1$
        {
            String cause = scan.skippedChecks.cause();
            JsonObject preview =
                json(PredefinedItemDelete.buildPredefinedItemDeletePreview(FQN, REF, item, scan));
            assertDisclosed(preview, cause);
            assertFalse(preview.get("blocking").getAsBoolean()); //$NON-NLS-1$
            assertFalse(PredefinedDeleteReferences.predefinedDeleteWouldBlock(scan, false));
            String subtitle = PredefinedItemDelete.predefinedConsent(FQN, REF, item, scan).getSubtitle();
            assertTrue(subtitle, subtitle.contains(cause));
            assertDisclosed(json(PredefinedItemDelete.executedAnswer(FQN, REF, item, scan, false, true)), cause);
        }
    }

    @Test
    public void nothingIsAddedWhenTheChecksRun()
    {
        JsonObject preview =
            json(PredefinedItemDelete.buildPredefinedItemDeletePreview(FQN, REF, item, scan(false)));
        assertEquals("Preview: deleting predefined item 'Blue' from Catalog.Products would remove the item itself." //$NON-NLS-1$
            + " Call confirm=true to apply.", preview.get("message").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(preview.has("bslReferenceScanComplete")); //$NON-NLS-1$
        JsonObject executed =
            json(PredefinedItemDelete.executedAnswer(FQN, REF, item, scan(false), false, true));
        assertEquals("Deleted predefined item 'Blue' from Catalog.Products and persisted to disk.", //$NON-NLS-1$
            executed.get("message").getAsString()); //$NON-NLS-1$
        assertFalse(executed.has("bslReferenceScanComplete")); //$NON-NLS-1$
    }
}
