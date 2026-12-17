/** Copyright (c) 2026 DitriX */
package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.SpreadsheetCellText.fillType;
import static com.ditrix.edt.mcp.server.utils.SpreadsheetCellText.notEmpty;
import static com.ditrix.edt.mcp.server.utils.SpreadsheetCellText.putCellText;
import static com.ditrix.edt.mcp.server.utils.SpreadsheetTemplateReader.Page;
import static com.ditrix.edt.mcp.server.utils.SpreadsheetTemplateReader.Range;
import static com.ditrix.edt.mcp.server.utils.SpreadsheetTemplateReader.Selection;
import static com.ditrix.edt.mcp.server.utils.SpreadsheetTemplateReader.Text;

import java.util.List;

import com._1c.g5.v8.dt.moxel.Cell;
import com._1c.g5.v8.dt.moxel.Rect;
import com._1c.g5.v8.dt.moxel.Row;
import com._1c.g5.v8.dt.moxel.SpreadsheetDocument;
import com._1c.g5.v8.dt.moxel.content.FillType;
import com.google.gson.JsonObject;

final class SpreadsheetCellReader
{
    private SpreadsheetCellReader() { }

    static void readCells(SpreadsheetDocument document, Selection selection, Page page)
    {
        List<Rect> merges = document.getMerges().stream().map(merge -> merge.getPosition()).toList();
        if (selection != null && "rectangle".equals(selection.range().type())) //$NON-NLS-1$
        {
            readRectangle(document, selection, page, merges);
            return;
        }
        for (var row : document.getRows())
        {
            int rowIndex = row.getKey();
            if (selection != null && !selection.range().containsRow(rowIndex)) continue;
            readRow(document, selection, page, merges, rowIndex, row.getValue());
            if (page.more) return;
        }
    }

    private static void readRow(SpreadsheetDocument document, Selection selection, Page page, List<Rect> merges,
        int rowIndex, Row row)
    {
        for (var col : row.getCells())
        {
            int colIndex = col.getKey();
            if (selection != null && !selection.range().containsCol(colIndex)) continue;
            Cell cell = col.getValue();
            if (hasCellContent(document, merges, rowIndex, colIndex, cell))
            {
                page.add(() -> projectCell(document, merges, rowIndex, colIndex, cell));
                if (page.more)
                {
                    return;
                }
            }
        }
    }

    private static boolean hasCellContent(SpreadsheetDocument document, List<Rect> merges, int rowIndex,
        int colIndex, Cell cell)
    {
        var address = SpreadsheetCellValues.anchor(merges, rowIndex, colIndex);
        Cell valueCell = cellAt(document, address.row(), address.col());
        FillType fill = fillType(document, cell.getFormatIndex());
        Text text = SpreadsheetCellText.displayText(document, cell, fill);
        return (text != null && notEmpty(text.value())) || notEmpty(cell.getDetailParameter())
            || notEmpty(cell.getPictureParameter())
            || SpreadsheetCellValues.hasValues(SpreadsheetCellValues.effective(document,
                address.row(), address.col(), valueCell));
    }

    private static void readRectangle(SpreadsheetDocument document, Selection selection, Page page, List<Rect> merges)
    {
        Range range = selection.range();
        long width = range.toCol() - range.fromCol() + 1;
        long count = (range.toRow() - range.fromRow() + 1) * width;
        if (range.toRow() > Integer.MAX_VALUE || range.toCol() > Integer.MAX_VALUE
            || count > Integer.MAX_VALUE)
            throw Refusals.argument("Area '" + selection.name() //$NON-NLS-1$
                + "' is too large to page; use a smaller rectangular named area."); //$NON-NLS-1$
        long start = page.skip;
        page.skip = 0;
        for (long index = start; index < count; index++)
        {
            int row = (int)(range.fromRow() + index / width);
            int col = (int)(range.fromCol() + index % width);
            Cell cell = cellAt(document, row, col);
            page.add(() -> projectCell(document, merges, row, col, cell));
            if (page.more) return;
        }
    }

    private static Cell cellAt(SpreadsheetDocument document, int row, int col)
    {
        var band = document.getRows().get(Integer.valueOf(row));
        return band == null ? null : band.getCells().get(Integer.valueOf(col));
    }

    private static JsonObject projectCell(SpreadsheetDocument document, List<Rect> merges, int row, int col, Cell cell)
    {
        JsonObject data = new JsonObject();
        data.addProperty("row", row); //$NON-NLS-1$
        data.addProperty("col", col); //$NON-NLS-1$
        putCellText(document, cell, data);
        var address = SpreadsheetCellValues.anchor(merges, row, col);
        int valueRow = address.row();
        int valueCol = address.col();
        Cell anchor = cellAt(document, valueRow, valueCol);
        if (valueRow != row || valueCol != col)
        {
            JsonObject coordinates = new JsonObject();
            coordinates.addProperty("row", valueRow); //$NON-NLS-1$
            coordinates.addProperty("col", valueCol); //$NON-NLS-1$
            data.add("valueAnchor", coordinates); //$NON-NLS-1$
        }
        SpreadsheetCellValues.project(data,
            SpreadsheetCellValues.effective(document, valueRow, valueCol, anchor),
            anchor == null ? null : SpreadsheetCellValues.at(document, anchor.getFormatIndex()));
        return data;
    }
}
