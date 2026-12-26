/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.List;

import com.ditrix.edt.mcp.server.utils.SpreadsheetRegionParser.RegionResult;
import com.ditrix.edt.mcp.server.utils.SpreadsheetTemplateWriter.AreaPlan;
import com.ditrix.edt.mcp.server.utils.SpreadsheetTemplateWriter.AreaType;
import com.ditrix.edt.mcp.server.utils.SpreadsheetTemplateWriter.Plan;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Validates named rectangles and complete row or column bands. */
final class SpreadsheetAreaParser
{
    private static final String A_NAMED_AREA = "A named area ("; //$NON-NLS-1$

    private SpreadsheetAreaParser()
    {
    }

    static String parseAreas(JsonObject spec, Plan plan)
    {
        List<JsonObject> entries = SpreadsheetJson.objectArray(spec, SpreadsheetKeys.KEY_AREAS);
        if (entries == null)
        {
            return SpreadsheetJson.notAnObjectArray(SpreadsheetKeys.KEY_AREAS);
        }
        for (int i = 0; i < entries.size(); i++)
        {
            String error = parseArea(entries.get(i), i, plan);
            if (error != null)
            {
                return error;
            }
        }
        return null;
    }

    private static String parseArea(JsonObject entry, int i, Plan plan)
    {
        String where = SpreadsheetKeys.KEY_AREAS + "[" + i + "]"; //$NON-NLS-1$ //$NON-NLS-2$
        String name = SpreadsheetJson.nonEmptyString(entry, SpreadsheetKeys.KEY_NAME);
        if (name == null)
        {
            return A_NAMED_AREA + where + ") needs a non-empty 'name'."; //$NON-NLS-1$
        }
        String error = SpreadsheetRegionParser.areaNameError(where, SpreadsheetKeys.KEY_NAME, name);
        if (error != null)
        {
            return error;
        }
        AreaType type = areaType(entry.get(SpreadsheetKeys.KEY_TYPE));
        if (type == null)
        {
            return A_NAMED_AREA + where + ") needs type Rows, Columns, or Rectangle."; //$NON-NLS-1$
        }
        return type == AreaType.RECTANGLE
            ? parseRectangle(entry, where, name, plan)
            : parseBand(entry, where, name, type, plan);
    }

    private static AreaType areaType(JsonElement typeToken)
    {
        if (typeToken == null || typeToken.isJsonNull())
        {
            return AreaType.RECTANGLE;
        }
        return typeToken.isJsonPrimitive() && typeToken.getAsJsonPrimitive().isString()
            ? AreaType.fromToken(typeToken.getAsString()) : null;
    }

    private static String parseRectangle(JsonObject entry, String where, String name, Plan plan)
    {
        RegionResult region = SpreadsheetRegionParser.parseRegion(entry, where);
        if (region.error != null)
        {
            return region.error;
        }
        if (region.toRow == Integer.MAX_VALUE || region.toCol == Integer.MAX_VALUE)
        {
            return areaExtentError(where);
        }
        plan.areas.add(new AreaPlan(name, AreaType.RECTANGLE, region.fromRow, region.fromCol, region.toRow, region.toCol));
        return null;
    }

    private static String parseBand(JsonObject entry, String where, String name, AreaType type, Plan plan)
    {
        boolean rows = type == AreaType.ROWS;
        String fromKey = rows ? SpreadsheetKeys.KEY_FROM_ROW : SpreadsheetKeys.KEY_FROM_COL;
        String toKey = rows ? SpreadsheetKeys.KEY_TO_ROW : SpreadsheetKeys.KEY_TO_COL;
        String unused = unusedAxisError(entry, where, type);
        if (unused != null)
        {
            return unused;
        }
        Integer from = SpreadsheetJson.nonNegative(entry, fromKey);
        Integer to = SpreadsheetJson.nonNegative(entry, toKey);
        if (from == null)
        {
            return SpreadsheetJson.indexError(where, fromKey);
        }
        if (to == null)
        {
            return SpreadsheetJson.indexError(where, toKey);
        }
        if (to.intValue() < from.intValue())
        {
            return A_NAMED_AREA + where + ") must have " + toKey + " >= " + fromKey + "."; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        if (to.intValue() == Integer.MAX_VALUE)
        {
            return areaExtentError(where);
        }
        // An unused axis does not grow the spreadsheet's extent.
        plan.areas.add(rows ? new AreaPlan(name, type, from, -1, to, -1)
            : new AreaPlan(name, type, -1, from, -1, to));
        return null;
    }

    private static String unusedAxisError(JsonObject entry, String where, AreaType type)
    {
        boolean rows = type == AreaType.ROWS;
        String unusedFrom = rows ? SpreadsheetKeys.KEY_FROM_COL : SpreadsheetKeys.KEY_FROM_ROW;
        String unusedTo = rows ? SpreadsheetKeys.KEY_TO_COL : SpreadsheetKeys.KEY_TO_ROW;
        if (SpreadsheetJson.has(entry, unusedFrom) || SpreadsheetJson.has(entry, unusedTo))
        {
            return A_NAMED_AREA + where + ") of type " + type.token + " must omit '" //$NON-NLS-1$ //$NON-NLS-2$
                + unusedFrom + "' and '" + unusedTo + "'."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        return null;
    }

    private static String areaExtentError(String where)
    {
        return A_NAMED_AREA + where + ") has an index too large for the spreadsheet extent."; //$NON-NLS-1$
    }
}
