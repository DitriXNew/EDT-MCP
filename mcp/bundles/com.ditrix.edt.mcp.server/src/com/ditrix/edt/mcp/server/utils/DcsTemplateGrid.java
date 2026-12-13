/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsTemplateAppearanceEntries.appearance;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateBody.AREA;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateBody.KEY_APPEARANCE;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateBody.KEY_CELLS;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateBody.KEY_ITEMS;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateBody.KEY_PARAMETER;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateBody.KEY_ROWS;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateBody.KEY_TEXT;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateFields.buildField;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateJson.array;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

import com.ditrix.edt.mcp.server.utils.DcsTemplateAppearanceEntries.ItemsResult;
import com.ditrix.edt.mcp.server.utils.DcsTemplateBody.Context;
import com.ditrix.edt.mcp.server.utils.DcsTemplateFields.FieldResult;
import com._1c.g5.v8.dt.dcs.model.areaTemplate.DataCompositionAreaTemplate;
import com._1c.g5.v8.dt.dcs.model.areaTemplate.DataCompositionAreaTemplateTableCell;
import com._1c.g5.v8.dt.dcs.model.areaTemplate.DataCompositionAreaTemplateTableCellAppearance;
import com._1c.g5.v8.dt.dcs.model.areaTemplate.DataCompositionAreaTemplateTableRow;
import com._1c.g5.v8.dt.dcs.model.areaTemplate.TemplateItem;
import com._1c.g5.v8.dt.dcs.model.core.DataCompositionParameterValue;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaTemplateDescription;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/** Builds and patches the row and cell structure of an area template. */
final class DcsTemplateGrid
{
    private DcsTemplateGrid() { }

    static String applyRows(DataCompositionSchemaTemplateDescription target, JsonObject spec,
        Context context, String path, boolean authoritative, Set<String> references)
    {
        if (spec.has(KEY_ROWS))
        {
            JsonArray rows = array(spec, KEY_ROWS);
            if (rows == null) return "'" + path + ".rows' must be an array of row objects."; //$NON-NLS-1$ //$NON-NLS-2$
            DataCompositionAreaTemplate area = AREA.createDataCompositionAreaTemplate();
            for (int i = 0; i < rows.size(); i++)
            {
                String rowPath = path + ".rows[" + i + "]"; //$NON-NLS-1$ //$NON-NLS-2$
                if (!rows.get(i).isJsonObject()) return "'" + rowPath + "' must be a row object."; //$NON-NLS-1$ //$NON-NLS-2$
                DataCompositionAreaTemplateTableRow row = AREA.createDataCompositionAreaTemplateTableRow();
                String error = buildRow(row, rows.get(i).getAsJsonObject(), context, rowPath, references);
                if (error != null) return error;
                area.getItems().add(row);
            }
            target.setTemplate(area);
        }
        else if (authoritative)
        {
            target.setTemplate(null);
        }
        return null;
    }

    /**
     * One table row. A row has no {@code tableID} member: EDT's Template.dcs serializer does not
     * write it, so a written one would be lost on export.
     */
    private static String buildRow(DataCompositionAreaTemplateTableRow row, JsonObject spec,
        Context context, String path, Set<String> references)
    {
        String members = JsonUtils.unknownMemberError(spec, path, KEY_CELLS);
        if (members != null) return members;
        JsonArray cells = array(spec, KEY_CELLS);
        if (cells == null) return "'" + path + ".cells' must be an array of cell objects."; //$NON-NLS-1$ //$NON-NLS-2$
        for (int i = 0; i < cells.size(); i++)
        {
            String cellPath = path + ".cells[" + i + "]"; //$NON-NLS-1$ //$NON-NLS-2$
            if (!cells.get(i).isJsonObject()) return "'" + cellPath + "' must be a cell object."; //$NON-NLS-1$ //$NON-NLS-2$
            DataCompositionAreaTemplateTableCell cell = AREA.createDataCompositionAreaTemplateTableCell();
            String error = buildCell(cell, cells.get(i).getAsJsonObject(), context, cellPath, false,
                references);
            if (error != null) return error;
            row.getCells().add(cell);
        }
        return null;
    }

    /**
     * Writes one cell. A fresh cell is built entirely from {@code spec}; a patched cell keeps what
     * the spec does not name: its content when no {@code items}/{@code text}/{@code parameter} is
     * sent, and every appearance key the spec's {@code appearance} does not name.
     */
    static String buildCell(DataCompositionAreaTemplateTableCell cell, JsonObject spec,
        Context context, String path, boolean patch, Set<String> references)
    {
        String members = JsonUtils.unknownMemberError(spec, path, KEY_ITEMS, KEY_TEXT, KEY_PARAMETER,
            KEY_APPEARANCE);
        if (members != null) return members;
        int contents = (spec.has(KEY_ITEMS) ? 1 : 0) + (spec.has(KEY_TEXT) ? 1 : 0)
            + (spec.has(KEY_PARAMETER) ? 1 : 0);
        if (contents > 1)
        {
            return "'" + path + "' carries more than one of items, text and parameter. Send one: " //$NON-NLS-1$ //$NON-NLS-2$
                + "text or parameter for a single field, items for several."; //$NON-NLS-1$
        }
        if (contents == 1)
        {
            String fieldsError = applyCellContents(cell, spec, context, path, references);
            if (fieldsError != null) return fieldsError;
        }
        return applyCellAppearance(cell, spec, context, path, patch, references);
    }

    private static String appendCellFields(JsonObject spec, Context context, String path,
        Set<String> references, List<TemplateItem> fields)
    {
        JsonArray items = array(spec, KEY_ITEMS);
        if (items == null) return "'" + path + ".items' must be an array of field objects."; //$NON-NLS-1$ //$NON-NLS-2$
        for (int i = 0; i < items.size(); i++)
        {
            String fieldPath = path + ".items[" + i + "]"; //$NON-NLS-1$ //$NON-NLS-2$
            if (!items.get(i).isJsonObject()) return "'" + fieldPath + "' must be a field object."; //$NON-NLS-1$ //$NON-NLS-2$
            FieldResult field = buildField(items.get(i).getAsJsonObject(), context, fieldPath,
                references);
            if (field.error != null) return field.error;
            fields.add(field.value);
        }
        return null;
    }

    private static String applyCellContents(DataCompositionAreaTemplateTableCell cell, JsonObject spec,
        Context context, String path, Set<String> references)
    {
        List<TemplateItem> fields = new ArrayList<>();
        if (spec.has(KEY_ITEMS))
        {
            String fieldError = appendCellFields(spec, context, path, references, fields);
            if (fieldError != null) return fieldError;
        }
        else
        {
            JsonObject shorthand = new JsonObject();
            String member = spec.has(KEY_TEXT) ? KEY_TEXT : KEY_PARAMETER;
            shorthand.add(member, spec.get(member));
            FieldResult field = buildField(shorthand, context, path, references);
            if (field.error != null) return field.error;
            fields.add(field.value);
        }
        cell.getItem().clear();
        cell.getItem().addAll(fields);
        return null;
    }

    private static String applyCellAppearance(DataCompositionAreaTemplateTableCell cell, JsonObject spec,
        Context context, String path, boolean patch, Set<String> references)
    {
        if (spec.has(KEY_APPEARANCE))
        {
            List<DataCompositionParameterValue> current = patch && cell.getAppearance() != null
                ? cell.getAppearance().getItems() : Collections.emptyList();
            ItemsResult appearance = appearance(spec.get(KEY_APPEARANCE), current, context,
                path + ".appearance", references); //$NON-NLS-1$
            if (appearance.error != null) return appearance.error;
            DataCompositionAreaTemplateTableCellAppearance holder =
                AREA.createDataCompositionAreaTemplateTableCellAppearance();
            holder.getItems().addAll(appearance.items);
            cell.setAppearance(holder);
        }
        return null;
    }
}
