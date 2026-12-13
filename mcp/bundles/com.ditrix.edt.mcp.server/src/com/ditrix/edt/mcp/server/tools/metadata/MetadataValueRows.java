/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata;

import java.util.Collection;

import org.eclipse.emf.ecore.EObject;

/** Renders map entries and untyped contained objects. */
final class MetadataValueRows
{
    private MetadataValueRows()
    {
    }

    /**
     * Format a collection of Map.Entry items (EMap entries like Synonym, ObjectPresentation).
     * Displays as Language/Value table.
     */
    @SuppressWarnings("rawtypes")
    static void formatMapEntryCollection(StringBuilder sb, String name, Collection<?> items)
    {
        MetadataTable.addSectionHeader(sb, name);
        MetadataTable.startTable(sb, "Language", UniversalMetadataFormatter.VALUE_TOKEN); //$NON-NLS-1$

        for (Object item : items)
        {
            if (item instanceof java.util.Map.Entry)
            {
                java.util.Map.Entry entry = (java.util.Map.Entry) item;
                String key = entry.getKey() != null ? entry.getKey().toString() : AbstractMetadataFormatter.DASH;
                String value = entry.getValue() != null ? entry.getValue().toString() : AbstractMetadataFormatter.DASH;
                MetadataTable.addTableRow(sb, key, value);
            }
        }
    }

    /**
     * Format a collection of EObjects that are not MdObjects.
     */
    static void formatEObjectCollection(StringBuilder sb, String name, Collection<?> items)
    {
        MetadataTable.addSectionHeader(sb, name);

        boolean first = true;
        for (Object item : items)
        {
            if (item instanceof EObject)
            {
                EObject eObj = (EObject) item;

                if (first)
                {
                    // Get available feature names for headers
                    MetadataTable.startTable(sb, "Name", UniversalMetadataFormatter.VALUE_TOKEN); //$NON-NLS-1$
                    first = false;
                }

                String itemName = MetadataScalarValues.formatEObjectReference(eObj);
                MetadataTable.addTableRow(sb, itemName, eObj.eClass().getName());
            }
        }
    }
}
