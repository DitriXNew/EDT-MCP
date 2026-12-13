/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata;

import java.util.Collection;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.metadata.mdclass.CharacteristicsDescription;

/** Renders characteristics and their metadata references. */
final class MetadataCharacteristics
{
    private MetadataCharacteristics()
    {
    }

    /**
     * Format a collection of characteristics descriptions as a single table.
     * Shows all properties of each CharacteristicsDescription using EMF reflection.
     */
    static void formatCharacteristicsCollection(StringBuilder sb, String name, Collection<?> items)
    {
        MetadataTable.addSectionHeader(sb, name);
        MetadataTable.startTable(sb, "Index", "Characteristic Types", "Key Field", "Types Filter Field", "Types Filter Value", "Characteristic Values", "Object Field", "Type Field", "Value Field"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$ //$NON-NLS-9$

        int index = 0;
        for (Object item : items)
        {
            if (item instanceof CharacteristicsDescription)
            {
                appendCharacteristicRow(sb, (CharacteristicsDescription) item, index++);
            }
        }
    }

    /**
     * Appends one table row for a single {@link CharacteristicsDescription}. Each reference cell is
     * rendered via {@link #refOrDash(EObject)} (a {@code null} reference becomes {@link AbstractMetadataFormatter#DASH}); the
     * column order matches the header in {@link #formatCharacteristicsCollection}. Behaviour-identical
     * to the former inline body.
     *
     * @param sb       output buffer
     * @param charDesc the characteristics description to render
     * @param index    the 0-based row index shown in the first column
     */
    private static void appendCharacteristicRow(StringBuilder sb, CharacteristicsDescription charDesc, int index)
    {
        MetadataTable.addTableRow(sb,
            String.valueOf(index),
            refOrDash(charDesc.getCharacteristicTypes()),
            refOrDash(charDesc.getKeyField()),
            refOrDash(charDesc.getTypesFilterField()),
            refOrDash(charDesc.getTypesFilterValue()),
            refOrDash(charDesc.getCharacteristicValues()),
            refOrDash(charDesc.getObjectField()),
            refOrDash(charDesc.getTypeField()),
            refOrDash(charDesc.getValueField())
        );
    }

    /**
     * Renders an {@link EObject} reference cell: {@link MetadataScalarValues#formatEObjectReference(EObject)} when present,
     * otherwise {@link AbstractMetadataFormatter#DASH}. Mirrors the original per-field {@code x != null ? format(x) : AbstractMetadataFormatter.DASH}
     * guard so empty references keep showing a dash.
     */
    private static String refOrDash(EObject ref)
    {
        return ref != null ? MetadataScalarValues.formatEObjectReference(ref) : AbstractMetadataFormatter.DASH;
    }
}
