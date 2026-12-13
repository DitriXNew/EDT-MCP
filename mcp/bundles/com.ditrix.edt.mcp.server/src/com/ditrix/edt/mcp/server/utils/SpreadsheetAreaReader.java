/** Copyright (c) 2026 DitriX */
package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.SpreadsheetBounds.areaRange;
import static com.ditrix.edt.mcp.server.utils.SpreadsheetCellText.putString;
import static com.ditrix.edt.mcp.server.utils.SpreadsheetTemplateReader.Page;
import static com.ditrix.edt.mcp.server.utils.SpreadsheetTemplateReader.Range;
import static com.ditrix.edt.mcp.server.utils.SpreadsheetTemplateReader.Selection;

import com._1c.g5.v8.dt.moxel.NamedItemCells;
import com._1c.g5.v8.dt.moxel.SpreadsheetDocument;
import com.google.gson.JsonObject;

final class SpreadsheetAreaReader
{
    private SpreadsheetAreaReader() { }

    static Selection findArea(SpreadsheetDocument document, String name)
    {
        if (document != null)
        {
            var direct = document.getNamedItems().get(name);
            if (direct instanceof NamedItemCells named)
            {
                return selectedArea(name, named);
            }
            // An exact name that belongs to a drawing is not a folded alias for an area.
            if (direct == null)
            {
                Selection match = caseInsensitiveArea(document, name);
                if (match != null) return match;
            }
        }
        throw Refusals.argument("No named cell area '" + name + "'. Omit areaName to list available areas.");
    }

    private static Selection caseInsensitiveArea(SpreadsheetDocument document, String name)
    {
        String selectedName = null;
        NamedItemCells selected = null;
        for (var item : document.getNamedItems())
        {
            if (!(item.getValue() instanceof NamedItemCells named) || !name.equalsIgnoreCase(item.getKey()))
            {
                continue;
            }
            if (selected != null)
            {
                throw Refusals.argument("Area name '" + name
                    + "' is ambiguous (case-insensitive match). Use the exact name.");
            }
            selectedName = item.getKey();
            selected = named;
        }
        if (selected != null)
        {
            return selectedArea(selectedName, selected);
        }
        return null;
    }

    private static Selection selectedArea(String name, NamedItemCells named)
    {
        Range range = areaRange(named.getArea());
        if (range == null)
        {
            throw Refusals.argument("Area '" + name + "' does not have a supported row, column or rectangle range.");
        }
        return new Selection(name, range);
    }

    static void readAreas(SpreadsheetDocument document, Selection selection, Page page)
    {
        for (var item : document.getNamedItems())
        {
            if (item.getValue() instanceof NamedItemCells named
                && (selection == null || selection.name().equals(item.getKey())))
            {
                page.add(() -> describeArea(item.getKey(), named));
                if (page.more)
                {
                    return;
                }
            }
        }
    }

    private static JsonObject describeArea(String name, NamedItemCells named)
    {
        Range range = areaRange(named.getArea());
        JsonObject data = range == null ? new JsonObject() : range.toJson();
        if (range == null)
        {
            data.addProperty("type", "unsupported");
        }
        putString(data, "name", name);
        return data;
    }
}
