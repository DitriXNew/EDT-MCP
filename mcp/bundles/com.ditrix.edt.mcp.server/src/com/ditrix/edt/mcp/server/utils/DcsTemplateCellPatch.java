/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsTemplateBody.KEY_COL;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateBody.KEY_ROW;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateGrid.buildCell;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateJson.index;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import com.ditrix.edt.mcp.server.utils.DcsTemplateBody.Context;
import com._1c.g5.v8.dt.dcs.model.areaTemplate.AreaTemplateItem;
import com._1c.g5.v8.dt.dcs.model.areaTemplate.DataCompositionAreaTemplate;
import com._1c.g5.v8.dt.dcs.model.areaTemplate.DataCompositionAreaTemplateTableRow;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaTemplateDescription;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Applies partial updates by stored row and cell position. */
final class DcsTemplateCellPatch
{
    private DcsTemplateCellPatch() { }

    /**
     * Patches single stored cells by position. Content members replace that cell's fields;
     * {@code appearance} merges key by key into the cell's stored appearance. Nothing else in the
     * cell, its row or the template changes.
     */
    static String patchCells(DataCompositionSchemaTemplateDescription target, JsonElement raw,
        Context context, String path, Set<String> references)
    {
        if (raw == null || !raw.isJsonArray()) return "'" + path + "' must be an array of {row, col, ...} patches."; //$NON-NLS-1$ //$NON-NLS-2$
        DataCompositionAreaTemplate area = target.getTemplate();
        List<DataCompositionAreaTemplateTableRow> rows = new ArrayList<>();
        collectStoredRows(area, rows);
        if (rows.isEmpty())
        {
            return "'" + path + "' patches cells, but template '" + target.getName() //$NON-NLS-1$ //$NON-NLS-2$
                + "' has no rows. Send rows to give it a body first."; //$NON-NLS-1$
        }
        JsonArray patches = raw.getAsJsonArray();
        Set<String> seen = new LinkedHashSet<>();
        for (int i = 0; i < patches.size(); i++)
        {
            String patchPath = path + "[" + i + "]"; //$NON-NLS-1$ //$NON-NLS-2$
            if (!patches.get(i).isJsonObject()) return "'" + patchPath + "' must be a {row, col, ...} object."; //$NON-NLS-1$ //$NON-NLS-2$
            String cellError = patchCell(target, context, references, patchPath, patches.get(i).getAsJsonObject(),
                rows, seen);
            if (cellError != null) return cellError;
        }
        return null;
    }

    private static void collectStoredRows(DataCompositionAreaTemplate area,
        List<DataCompositionAreaTemplateTableRow> rows)
    {
        if (area != null)
        {
            for (AreaTemplateItem item : area.getItems())
            {
                if (item instanceof DataCompositionAreaTemplateTableRow)
                    rows.add((DataCompositionAreaTemplateTableRow)item);
                else rows.add(null);
            }
        }
    }

    private static String patchCell(DataCompositionSchemaTemplateDescription target, Context context,
        Set<String> references, String patchPath, JsonObject submitted,
        List<DataCompositionAreaTemplateTableRow> rows, Set<String> seen)
    {
        JsonObject patch = submitted.deepCopy();
        Integer row = index(patch, KEY_ROW);
        Integer col = index(patch, KEY_COL);
        if (row == null || col == null)
        {
            return "'" + patchPath + "' needs 'row' and 'col', zero-based integers of an existing cell."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (row.intValue() >= rows.size() || rows.get(row.intValue()) == null
            || col.intValue() >= rows.get(row.intValue()).getCells().size())
        {
            return "'" + patchPath + "' addresses cell (row " + row + ", col " + col //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "), outside the stored grid of template '" + target.getName() + "': " //$NON-NLS-1$ //$NON-NLS-2$
                + gridSize(rows) + ". Re-run get and patch an existing cell."; //$NON-NLS-1$
        }
        if (!seen.add(row + ":" + col)) //$NON-NLS-1$
        {
            return "'" + patchPath + "' patches cell (row " + row + ", col " + col //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + ") a second time. Merge both patches into one."; //$NON-NLS-1$
        }
        patch.remove(KEY_ROW);
        patch.remove(KEY_COL);
        String error = buildCell(rows.get(row.intValue()).getCells().get(col.intValue()), patch,
            context, patchPath, true, references);
        if (error != null) return error;
        return null;
    }

    private static String gridSize(List<DataCompositionAreaTemplateTableRow> rows)
    {
        List<String> widths = new ArrayList<>();
        for (DataCompositionAreaTemplateTableRow row : rows)
        {
            widths.add(row == null ? "0" : Integer.toString(row.getCells().size())); //$NON-NLS-1$
        }
        return rows.size() + " row(s) with " + String.join(", ", widths) + " cell(s)"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }
}
