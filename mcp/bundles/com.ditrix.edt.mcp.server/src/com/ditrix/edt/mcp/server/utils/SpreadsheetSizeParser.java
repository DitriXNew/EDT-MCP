/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.List;

import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.utils.SpreadsheetOptionalMembers.BoolResult;
import com.ditrix.edt.mcp.server.utils.SpreadsheetOptionalMembers.IntResult;
import com.ditrix.edt.mcp.server.utils.SpreadsheetTemplateWriter.ColumnWidthPlan;
import com.ditrix.edt.mcp.server.utils.SpreadsheetTemplateWriter.Plan;
import com.ditrix.edt.mcp.server.utils.SpreadsheetTemplateWriter.RowHeightPlan;
import com.google.gson.JsonObject;

/** Checks row heights and version-dependent column sizing options. */
final class SpreadsheetSizeParser
{
    private static final String A_COLUMN_WIDTH = "A column width ("; //$NON-NLS-1$

    private SpreadsheetSizeParser()
    {
    }

    static String parseColumnWidths(JsonObject spec, Plan plan, Version projectVersion)
    {
        List<JsonObject> entries = SpreadsheetJson.objectArray(spec, SpreadsheetKeys.KEY_COLUMN_WIDTHS);
        if (entries == null)
        {
            return SpreadsheetJson.notAnObjectArray(SpreadsheetKeys.KEY_COLUMN_WIDTHS);
        }
        for (int i = 0; i < entries.size(); i++)
        {
            String error = parseColumnWidth(entries.get(i), i, plan, projectVersion);
            if (error != null)
            {
                return error;
            }
        }
        return null;
    }

    /**
     * Parses one {@code columnWidths} entry: the column index plus at least one of the column's sizing
     * members - an explicit {@code width}, the {@code autoWidthCalculation} flag and the
     * {@code widthWeightFactor}. The weight factor is REFUSED without {@code autoWidthCalculation: true}:
     * the platform consults it only for a column whose width IS auto-calculated, and this call replaces
     * the column's format, so the flag cannot come from a previous write.
     */
    private static String parseColumnWidth(JsonObject entry, int index, Plan plan, Version projectVersion)
    {
        String where = SpreadsheetKeys.KEY_COLUMN_WIDTHS + "[" + index + "]"; //$NON-NLS-1$ //$NON-NLS-2$
        String misplaced = SpreadsheetKeys.misplacedCellKeyError(entry, where);
        if (misplaced == null)
        {
            misplaced = SpreadsheetJson.unknownKeyError(entry, where, SpreadsheetKeys.COLUMN_KEYS);
        }
        if (misplaced != null)
        {
            return misplaced;
        }
        Integer col = SpreadsheetJson.nonNegative(entry, SpreadsheetKeys.KEY_COL);
        if (col == null)
        {
            return SpreadsheetJson.indexError(where, SpreadsheetKeys.KEY_COL);
        }

        return parseSizing(entry, where, col, plan, projectVersion);
    }

    private static String parseSizing(JsonObject entry, String where, Integer col, Plan plan, Version projectVersion)
    {
        Integer width = null;
        if (SpreadsheetJson.has(entry, SpreadsheetKeys.KEY_WIDTH))
        {
            width = SpreadsheetJson.intMember(entry, SpreadsheetKeys.KEY_WIDTH);
            if (width == null || width.intValue() <= 0)
            {
                return A_COLUMN_WIDTH + where + ") needs a positive integer 'width'."; //$NON-NLS-1$
            }
        }
        BoolResult autoWidth = SpreadsheetOptionalMembers.optionalBool(entry, where,
            SpreadsheetKeys.KEY_AUTO_WIDTH_CALCULATION);
        if (autoWidth.error != null)
        {
            return autoWidth.error;
        }
        IntResult weightFactor = SpreadsheetOptionalMembers.boundedInt(entry, where,
            SpreadsheetKeys.KEY_WIDTH_WEIGHT_FACTOR, Integer.MAX_VALUE, null);
        if (weightFactor.error != null)
        {
            return weightFactor.error;
        }
        String error = columnSizingError(where, width, autoWidth.value, weightFactor.value, projectVersion);
        if (error != null)
        {
            return error;
        }
        plan.columnWidths.add(
            new ColumnWidthPlan(col.intValue(), width, autoWidth.value, weightFactor.value));
        return null;
    }

    private static String columnSizingError(String where, Integer width, Boolean autoWidth, Integer weightFactor,
        Version projectVersion)
    {
        if (width == null && autoWidth == null && weightFactor == null)
        {
            return A_COLUMN_WIDTH + where + ") needs a positive integer 'width', an " //$NON-NLS-1$
                + "'autoWidthCalculation' flag or a 'widthWeightFactor'."; //$NON-NLS-1$
        }
        String unsupported =
            autoWidthUnsupportedError(where, autoWidth, weightFactor, projectVersion);
        if (unsupported != null)
        {
            return unsupported;
        }
        if (weightFactor != null && !Boolean.TRUE.equals(autoWidth))
        {
            return A_COLUMN_WIDTH + where + ") sets 'widthWeightFactor' to " + weightFactor //$NON-NLS-1$
                + " without 'autoWidthCalculation': the platform shares the free width out by this " //$NON-NLS-1$
                + "factor ONLY across columns whose width is auto-calculated, and this call replaces " //$NON-NLS-1$
                + "the column's format - add \"autoWidthCalculation\": true to the same entry, or drop " //$NON-NLS-1$
                + "'widthWeightFactor' and set a fixed 'width'."; //$NON-NLS-1$
        }
        return null;
    }

    /**
     * Refuses the two column-sizing members on a project older than 8.3.10. The moxel serializer writes
     * {@code autoWidthCalculation} / {@code widthWeightFactor} only from that runtime version on (and its
     * reader drops them again below it), so accepting them there would report success for a value the
     * export silently discards.
     */
    private static String autoWidthUnsupportedError(String where, Boolean autoWidth, Integer weightFactor,
        Version projectVersion)
    {
        if (projectVersion == null || !projectVersion.isLessThan(Version.V8_3_10)
            || (autoWidth == null && weightFactor == null))
        {
            return null;
        }
        String key = autoWidth != null ? SpreadsheetKeys.KEY_AUTO_WIDTH_CALCULATION : SpreadsheetKeys.KEY_WIDTH_WEIGHT_FACTOR;
        return A_COLUMN_WIDTH + where + ") sets '" + key + "', which 1C:Enterprise only stores " //$NON-NLS-1$ //$NON-NLS-2$
            + "from version 8.3.10; this project targets " + projectVersion //$NON-NLS-1$
            + ", where the export would silently drop it. Use a fixed 'width' instead, or raise the " //$NON-NLS-1$
            + "project's 1C:Enterprise version."; //$NON-NLS-1$
    }

    static String parseRowHeights(JsonObject spec, Plan plan)
    {
        List<JsonObject> entries = SpreadsheetJson.objectArray(spec, SpreadsheetKeys.KEY_ROW_HEIGHTS);
        if (entries == null)
        {
            return SpreadsheetJson.notAnObjectArray(SpreadsheetKeys.KEY_ROW_HEIGHTS);
        }
        for (int i = 0; i < entries.size(); i++)
        {
            JsonObject entry = entries.get(i);
            String where = SpreadsheetKeys.KEY_ROW_HEIGHTS + "[" + i + "]"; //$NON-NLS-1$ //$NON-NLS-2$
            String misplaced = SpreadsheetKeys.misplacedCellKeyError(entry, where);
            if (misplaced == null)
            {
                misplaced = SpreadsheetKeys.misplacedColumnKeyError(entry, where);
            }
            if (misplaced == null)
            {
                misplaced = SpreadsheetJson.unknownKeyError(entry, where, SpreadsheetKeys.ROW_KEYS);
            }
            if (misplaced != null)
            {
                return misplaced;
            }
            Integer row = SpreadsheetJson.nonNegative(entry, SpreadsheetKeys.KEY_ROW);
            if (row == null)
            {
                return SpreadsheetJson.indexError(where, SpreadsheetKeys.KEY_ROW);
            }
            Integer height = SpreadsheetJson.intMember(entry, SpreadsheetKeys.KEY_HEIGHT);
            if (height == null || height.intValue() <= 0)
            {
                return "A row height (" + where + ") needs a positive integer 'height'."; //$NON-NLS-1$ //$NON-NLS-2$
            }
            plan.rowHeights.add(new RowHeightPlan(row.intValue(), height.intValue()));
        }
        return null;
    }
}
