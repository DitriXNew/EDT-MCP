/** Copyright (c) 2026 DitriX */
package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.SpreadsheetBounds.bounds;
import static com.ditrix.edt.mcp.server.utils.SpreadsheetBounds.columns;
import static com.ditrix.edt.mcp.server.utils.SpreadsheetBounds.rectangle;
import static com.ditrix.edt.mcp.server.utils.SpreadsheetBounds.rows;
import static com.ditrix.edt.mcp.server.utils.SpreadsheetCellText.fillType;
import static com.ditrix.edt.mcp.server.utils.SpreadsheetCellText.putParameter;
import static com.ditrix.edt.mcp.server.utils.SpreadsheetCellText.putString;
import static com.ditrix.edt.mcp.server.utils.SpreadsheetTemplateReader.Page;
import static com.ditrix.edt.mcp.server.utils.SpreadsheetTemplateReader.Range;
import static com.ditrix.edt.mcp.server.utils.SpreadsheetTemplateReader.Selection;

import java.util.HashMap;
import java.util.Map;

import com._1c.g5.v8.dt.moxel.Drawing;
import com._1c.g5.v8.dt.moxel.NamedItemDrawing;
import com._1c.g5.v8.dt.moxel.SpreadsheetDocument;
import com._1c.g5.v8.dt.moxel.SpreadsheetPoint;
import com._1c.g5.v8.dt.moxel.TextDrawing;
import com._1c.g5.v8.dt.moxel.content.FillType;
import com.google.gson.JsonObject;

final class SpreadsheetDrawingReader
{
    private SpreadsheetDrawingReader() { }

    static void readMerges(SpreadsheetDocument document, Selection selection, Page page)
    {
        for (var merge : document.getMerges())
        {
            addRange(page, rectangle(merge.getPosition()), selection);
            if (page.more)
            {
                return;
            }
        }
        for (var merge : document.getRowMerges())
        {
            addRange(page, rows(merge.getBegin(), merge.getEnd()), selection);
            if (page.more)
            {
                return;
            }
        }
        for (var merge : document.getColumnMerges())
        {
            addRange(page, columns(merge.getBegin(), merge.getEnd()), selection);
            if (page.more)
            {
                return;
            }
        }
    }

    private static void addRange(Page page, Range range, Selection selection)
    {
        if (range != null && (selection == null || selection.range().intersects(range)))
        {
            page.add(range::toJson);
        }
    }

    static void readDrawings(SpreadsheetDocument document, Selection selection, Page page)
    {
        if (document.getDrawings().isEmpty())
        {
            return;
        }
        Map<Integer, String> names = new HashMap<>();
        for (var item : document.getNamedItems())
        {
            if (item.getValue() instanceof NamedItemDrawing named)
            {
                names.putIfAbsent(named.getDrawingId(), item.getKey());
            }
        }
        for (var drawing : document.getDrawings())
        {
            Range anchors = drawingAnchors(drawing);
            if (selection == null || anchors != null && selection.range().intersects(anchors))
            {
                page.add(() -> describeDrawing(document, drawing, names.get(drawing.getDrawingId()), anchors));
                if (page.more)
                {
                    return;
                }
            }
        }
    }

    private static Range drawingAnchors(Drawing drawing)
    {
        var pos = drawing.getPosition();
        var begin = pos == null ? null : cellPoint(pos.getBegin());
        var end = pos == null ? null : cellPoint(pos.getEnd());
        return begin == null || end == null ? null
            : bounds(begin.getY(), begin.getX(), end.getY(), end.getX());
    }

    private static JsonObject describeDrawing(SpreadsheetDocument document, Drawing drawing, String name, Range anchors)
    {
        JsonObject data = new JsonObject();
        data.addProperty("id", drawing.getDrawingId());
        data.addProperty("type", drawing.eClass().getName());
        if (name != null)
        {
            putString(data, "name", name);
        }
        if (anchors != null)
        {
            data.add("anchor", anchors.toJson());
        }
        putParameter(data, "detailParameter", drawing.getDetailParameter());
        if (drawing instanceof TextDrawing textDrawing
            && fillType(document, drawing.getFormatIndex()) == FillType.PARAMETER)
        {
            putParameter(data, "parameter", textDrawing.getParameter());
        }
        return data;
    }

    private static com._1c.g5.v8.dt.mcore.Point cellPoint(SpreadsheetPoint point)
    {
        return point == null ? null : point.getCell();
    }
}
