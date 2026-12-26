/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.List;

import com._1c.g5.v8.dt.moxel.validation.NameValidationHelper;
import com.ditrix.edt.mcp.server.utils.SpreadsheetTemplateWriter.MergePlan;
import com.ditrix.edt.mcp.server.utils.SpreadsheetTemplateWriter.Plan;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Parses merge ranges, unmerges and named-area removals and renames. */
final class SpreadsheetRegionParser
{
    private SpreadsheetRegionParser()
    {
    }

    /**
     * Parses the removals: {@code unmerges} ranges (a single cell is a valid range), {@code removeAreas}
     * names and {@code renameAreas} {@code {name, newName}} pairs. Whether a name exists is checked later
     * against the document ({@link SpreadsheetAreas#areaNamesError}); here only the shape and the new name's validity.
     */
    static String parseRemovals(JsonObject spec, Plan plan)
    {
        List<JsonObject> unmerges = SpreadsheetJson.objectArray(spec, SpreadsheetKeys.KEY_UNMERGES);
        if (unmerges == null)
        {
            return SpreadsheetJson.notAnObjectArray(SpreadsheetKeys.KEY_UNMERGES);
        }
        for (int i = 0; i < unmerges.size(); i++)
        {
            String where = SpreadsheetKeys.KEY_UNMERGES + "[" + i + "]"; //$NON-NLS-1$ //$NON-NLS-2$
            String unknown = SpreadsheetJson.unknownKeyError(unmerges.get(i), where,
                SpreadsheetKeys.KEY_FROM_ROW, SpreadsheetKeys.KEY_FROM_COL,
                SpreadsheetKeys.KEY_TO_ROW, SpreadsheetKeys.KEY_TO_COL);
            if (unknown != null)
            {
                return unknown;
            }
            RegionResult region = parseRegion(unmerges.get(i), where);
            if (region.error != null)
            {
                return region.error;
            }
            plan.unmerges.add(new MergePlan(region.fromRow, region.fromCol, region.toRow, region.toCol));
        }
        String error = parseRemoveAreas(spec, plan);
        return error != null ? error : parseRenameAreas(spec, plan);
    }

    private static String parseRemoveAreas(JsonObject spec, Plan plan)
    {
        if (!SpreadsheetJson.has(spec, SpreadsheetKeys.KEY_REMOVE_AREAS))
        {
            return null;
        }
        JsonElement element = spec.get(SpreadsheetKeys.KEY_REMOVE_AREAS);
        String shape = "'" + SpreadsheetKeys.KEY_REMOVE_AREAS + "' must be an array of area names, e.g. " //$NON-NLS-1$ //$NON-NLS-2$
            + "removeAreas:['Header']."; //$NON-NLS-1$
        if (!element.isJsonArray())
        {
            return shape;
        }
        for (JsonElement name : element.getAsJsonArray())
        {
            if (name == null || !name.isJsonPrimitive() || !name.getAsJsonPrimitive().isString()
                || name.getAsString().isEmpty())
            {
                return shape + " Got " + name + "."; //$NON-NLS-1$ //$NON-NLS-2$
            }
            plan.removeAreas.add(name.getAsString());
        }
        return null;
    }

    private static String parseRenameAreas(JsonObject spec, Plan plan)
    {
        List<JsonObject> entries = SpreadsheetJson.objectArray(spec, SpreadsheetKeys.KEY_RENAME_AREAS);
        if (entries == null)
        {
            return SpreadsheetJson.notAnObjectArray(SpreadsheetKeys.KEY_RENAME_AREAS);
        }
        for (int i = 0; i < entries.size(); i++)
        {
            JsonObject entry = entries.get(i);
            String where = SpreadsheetKeys.KEY_RENAME_AREAS + "[" + i + "]"; //$NON-NLS-1$ //$NON-NLS-2$
            String unknown = SpreadsheetJson.unknownKeyError(entry, where, SpreadsheetKeys.KEY_NAME, SpreadsheetKeys.KEY_NEW_NAME);
            if (unknown != null)
            {
                return unknown;
            }
            String name = SpreadsheetJson.nonEmptyString(entry, SpreadsheetKeys.KEY_NAME);
            String newName = SpreadsheetJson.nonEmptyString(entry, SpreadsheetKeys.KEY_NEW_NAME);
            if (name == null || newName == null)
            {
                return "A '" + where + "' entry needs a non-empty 'name' (the existing area) and 'newName'."; //$NON-NLS-1$ //$NON-NLS-2$
            }
            String error = areaNameError(where, SpreadsheetKeys.KEY_NEW_NAME, newName);
            if (error != null)
            {
                return error;
            }
            plan.renameAreas.add(new String[] { name, newName });
        }
        return null;
    }

    static String areaNameError(String where, String field, String name)
    {
        return NameValidationHelper.isCorrectName(name) ? null
            : where + "." + field + " '" + name + "' is not a valid area name. " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "Use only Latin letters, Russian letters (except ё and Ё), digits and '_'."; //$NON-NLS-1$
    }

    static String parseMerges(JsonObject spec, Plan plan)
    {
        List<JsonObject> entries = SpreadsheetJson.objectArray(spec, SpreadsheetKeys.KEY_MERGES);
        if (entries == null)
        {
            return SpreadsheetJson.notAnObjectArray(SpreadsheetKeys.KEY_MERGES);
        }
        for (int i = 0; i < entries.size(); i++)
        {
            JsonObject entry = entries.get(i);
            String where = SpreadsheetKeys.KEY_MERGES + "[" + i + "]"; //$NON-NLS-1$ //$NON-NLS-2$
            RegionResult region = parseRegion(entry, where);
            if (region.error != null)
            {
                return region.error;
            }
            if (region.fromRow == region.toRow && region.fromCol == region.toCol)
            {
                return "A merge (" + where + ") must span at least two cells (fromRow/fromCol must " //$NON-NLS-1$ //$NON-NLS-2$
                    + "differ from toRow/toCol)."; //$NON-NLS-1$
            }
            plan.merges.add(new MergePlan(region.fromRow, region.fromCol, region.toRow, region.toCol));
        }
        return null;
    }

    /**
     * Parses a rectangular region {@code {fromRow, fromCol, toRow, toCol}} shared by a merge and a named
     * area, validating that each index is a non-negative integer and that the first corner is not past
     * the last ({@code fromRow <= toRow}, {@code fromCol <= toCol}).
     */
    static RegionResult parseRegion(JsonObject entry, String where)
    {
        Integer fromRow = SpreadsheetJson.nonNegative(entry, SpreadsheetKeys.KEY_FROM_ROW);
        if (fromRow == null)
        {
            return RegionResult.failed(SpreadsheetJson.indexError(where, SpreadsheetKeys.KEY_FROM_ROW));
        }
        Integer fromCol = SpreadsheetJson.nonNegative(entry, SpreadsheetKeys.KEY_FROM_COL);
        if (fromCol == null)
        {
            return RegionResult.failed(SpreadsheetJson.indexError(where, SpreadsheetKeys.KEY_FROM_COL));
        }
        Integer toRow = SpreadsheetJson.nonNegative(entry, SpreadsheetKeys.KEY_TO_ROW);
        if (toRow == null)
        {
            return RegionResult.failed(SpreadsheetJson.indexError(where, SpreadsheetKeys.KEY_TO_ROW));
        }
        Integer toCol = SpreadsheetJson.nonNegative(entry, SpreadsheetKeys.KEY_TO_COL);
        if (toCol == null)
        {
            return RegionResult.failed(SpreadsheetJson.indexError(where, SpreadsheetKeys.KEY_TO_COL));
        }
        if (toRow.intValue() < fromRow.intValue() || toCol.intValue() < fromCol.intValue())
        {
            return RegionResult.failed("A region (" + where + ") must have toRow >= fromRow and " //$NON-NLS-1$ //$NON-NLS-2$
                + "toCol >= fromCol; got fromRow=" + fromRow + ", fromCol=" + fromCol + ", toRow=" + toRow //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + ", toCol=" + toCol + "."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return RegionResult.ok(fromRow.intValue(), fromCol.intValue(), toRow.intValue(), toCol.intValue());
    }

    /** The outcome of parsing a rectangular region (inclusive corners) or a ready error. */
    static final class RegionResult
    {
        final int fromRow;
        final int fromCol;
        final int toRow;
        final int toCol;
        final String error;

        private RegionResult(int fromRow, int fromCol, int toRow, int toCol, String error)
        {
            this.fromRow = fromRow;
            this.fromCol = fromCol;
            this.toRow = toRow;
            this.toCol = toCol;
            this.error = error;
        }

        static RegionResult ok(int fromRow, int fromCol, int toRow, int toCol)
        {
            return new RegionResult(fromRow, fromCol, toRow, toCol, null);
        }

        static RegionResult failed(String error)
        {
            return new RegionResult(0, 0, 0, 0, error);
        }
    }
}
