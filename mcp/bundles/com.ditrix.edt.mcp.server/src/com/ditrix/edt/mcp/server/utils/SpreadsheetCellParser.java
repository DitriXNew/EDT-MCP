/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.List;

import com._1c.g5.v8.dt.mcore.Color;
import com.ditrix.edt.mcp.server.utils.SpreadsheetBorderParser.BordersResult;
import com.ditrix.edt.mcp.server.utils.SpreadsheetStyleParser.CellStyleResult;
import com.ditrix.edt.mcp.server.utils.SpreadsheetTemplateWriter.CellPlan;
import com.ditrix.edt.mcp.server.utils.SpreadsheetTemplateWriter.ColorBuilder;
import com.ditrix.edt.mcp.server.utils.SpreadsheetTemplateWriter.ColorPlan;
import com.ditrix.edt.mcp.server.utils.SpreadsheetTemplateWriter.Plan;
import com.google.gson.JsonObject;

/** Validates cell content and collects style, colour and value changes in a cell plan. */
final class SpreadsheetCellParser
{
    private SpreadsheetCellParser()
    {
    }

    static String parseCells(JsonObject spec, Plan plan, ColorBuilder colors)
    {
        List<JsonObject> entries = SpreadsheetJson.objectArray(spec, SpreadsheetKeys.KEY_CELLS);
        if (entries == null)
        {
            return SpreadsheetJson.notAnObjectArray(SpreadsheetKeys.KEY_CELLS);
        }
        for (int i = 0; i < entries.size(); i++)
        {
            String error = parseCell(entries.get(i), i, plan, colors);
            if (error != null)
            {
                return error;
            }
        }
        return null;
    }

    private static String parseCell(JsonObject entry, int index, Plan plan, ColorBuilder colors)
    {
        String where = SpreadsheetKeys.KEY_CELLS + "[" + index + "]"; //$NON-NLS-1$ //$NON-NLS-2$
        String misplaced = SpreadsheetKeys.misplacedColumnKeyError(entry, where);
        if (misplaced == null)
        {
            misplaced = SpreadsheetJson.unknownKeyError(entry, where, SpreadsheetKeys.CELL_KEYS);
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
        Integer col = SpreadsheetJson.nonNegative(entry, SpreadsheetKeys.KEY_COL);
        if (col == null)
        {
            return SpreadsheetJson.indexError(where, SpreadsheetKeys.KEY_COL);
        }

        String contentError = cellContentError(entry, where);
        if (contentError != null)
        {
            return contentError;
        }
        return parseCellBody(entry, where, plan, row, col, colors);
    }

    private static String parseCellBody(JsonObject entry, String where, Plan plan, Integer row,
        Integer col, ColorBuilder colors)
    {
        String text = SpreadsheetJson.nonEmptyString(entry, SpreadsheetKeys.KEY_TEXT);
        String parameter = SpreadsheetJson.nonEmptyString(entry, SpreadsheetKeys.KEY_PARAMETER);
        if (text != null && parameter != null)
        {
            return SpreadsheetKeys.ERR_CELL + where + ") cannot set both 'text' and 'parameter'; a cell holds EITHER " //$NON-NLS-1$
                + "literal text OR a report parameter name."; //$NON-NLS-1$
        }

        CellStyleResult style = SpreadsheetStyleParser.parseCellStyle(entry, where);
        if (style.error != null)
        {
            return style.error;
        }
        BordersResult borders = SpreadsheetBorderParser.parseBorders(entry, where);
        if (borders.error != null)
        {
            return borders.error;
        }
        CellPlan cell = new CellPlan(row.intValue(), col.intValue(), text, parameter, style, entry);
        cell.borders = borders.value;
        String colorError = parseCellColors(entry, where, colors, cell);
        if (colorError != null)
        {
            return colorError;
        }
        SpreadsheetCellValues.Patch values;
        try
        {
            values = SpreadsheetCellValues.parse(entry, where);
        }
        catch (IllegalArgumentException error)
        {
            return error.getMessage();
        }
        cell.values = values;
        if (!cell.hasChanges(style))
        {
            return SpreadsheetKeys.ERR_CELL + where + ") needs at least one of 'text', 'parameter', 'bold', " //$NON-NLS-1$
                + "'fontSize', 'hAlign', 'vAlign', 'wrap', 'textOrientation', 'autoIndent', " //$NON-NLS-1$
                + "'autoMarkIncomplete', 'borders', colours, 'containsValue', 'valueType', 'format' or 'protection'."; //$NON-NLS-1$
        }

        plan.cells.add(cell);
        return null;
    }

    private static String cellContentError(JsonObject entry, String where)
    {
        if (SpreadsheetJson.has(entry, SpreadsheetKeys.KEY_REPLACE) && (!entry.get(SpreadsheetKeys.KEY_REPLACE).isJsonPrimitive()
            || !entry.getAsJsonPrimitive(SpreadsheetKeys.KEY_REPLACE).isBoolean()))
        {
            return SpreadsheetKeys.ERR_CELL + where + ") 'replace' must be a boolean, got " + entry.get(SpreadsheetKeys.KEY_REPLACE) //$NON-NLS-1$
                + "; use replace:true for full replacement."; //$NON-NLS-1$
        }

        for (String key : new String[] { SpreadsheetKeys.KEY_TEXT, SpreadsheetKeys.KEY_PARAMETER })
        {
            if (SpreadsheetJson.has(entry, key) && (!entry.get(key).isJsonPrimitive()
                || !entry.getAsJsonPrimitive(key).isString()))
            {
                return SpreadsheetKeys.ERR_CELL + where + ") '" + key + "' must be a string, got " + entry.get(key) //$NON-NLS-1$ //$NON-NLS-2$
                    + "; use an empty string to clear it."; //$NON-NLS-1$
            }
        }
        return null;
    }

    private static String parseCellColors(JsonObject entry, String where, ColorBuilder colors, CellPlan cell)
    {
        for (int i = 0; i < SpreadsheetKeys.COLOR_KEYS.length; i++)
        {
            if (SpreadsheetJson.has(entry, SpreadsheetKeys.COLOR_KEYS[i]))
            {
                ColorResult color = parseColor(entry, where, SpreadsheetKeys.COLOR_KEYS[i], colors);
                if (color.error != null)
                {
                    return color.error;
                }
                cell.colors[i] = color.value;
            }
        }
        return null;
    }

    /**
     * Parses a cell colour with the injected builder; {@code 'auto'} becomes a clear (the feature is
     * unset and inherits again).
     */
    private static ColorResult parseColor(JsonObject entry, String where, String key, ColorBuilder colors)
    {
        JsonObject wrapped = new JsonObject();
        wrapped.add(AppearanceValueBuilder.COLOR, entry.get(key));
        AppearanceValueBuilder.Result built = colors.build(wrapped);
        if (built.error != null)
        {
            return ColorResult.failed("A '" + where + "' entry's '" + key + "' is not a colour: " + built.error //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + " Here the value is the inner part, e.g. " + key + ":{red:255,green:0,blue:0} or " + key //$NON-NLS-1$ //$NON-NLS-2$
                + ":'Web.Red'."); //$NON-NLS-1$
        }
        if (built.clear)
        {
            return ColorResult.ok(new ColorPlan(null));
        }
        if (!(built.value instanceof Color))
        {
            return ColorResult.failed("A '" + where + "' entry's '" + key + "' did not build a colour."); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        if (built.configurationItem != null)
        {
            // A configuration style / palette colour: the builder found the item in the caller's write
            // transaction, so the reference is bound to it here.
            AppearanceValueBuilder.bind(built.value, built.configurationItem);
        }
        return ColorResult.ok(new ColorPlan((Color)built.value));
    }

    /** One parsed cell colour or a ready error. */
    private static final class ColorResult
    {
        final ColorPlan value;
        final String error;

        private ColorResult(ColorPlan value, String error)
        {
            this.value = value;
            this.error = error;
        }

        static ColorResult ok(ColorPlan value)
        {
            return new ColorResult(value, null);
        }

        static ColorResult failed(String error)
        {
            return new ColorResult(null, error);
        }
    }
}
