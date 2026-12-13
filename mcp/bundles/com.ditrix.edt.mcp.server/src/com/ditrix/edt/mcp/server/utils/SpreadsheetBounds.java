/** Copyright (c) 2026 DitriX */
package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.SpreadsheetTemplateReader.Range;

import com._1c.g5.v8.dt.moxel.ColumnsArea;
import com._1c.g5.v8.dt.moxel.Rect;
import com._1c.g5.v8.dt.moxel.RectArea;
import com._1c.g5.v8.dt.moxel.RowsArea;
import com._1c.g5.v8.dt.moxel.content.Area;

final class SpreadsheetBounds
{
    private SpreadsheetBounds() { }

    static Range rectangle(Rect rect)
    {
        return rect == null ? null : bounds(rect.getY(), rect.getX(),
            (long)rect.getY() + rect.getHeight(), (long)rect.getX() + rect.getWidth());
    }

    static Range bounds(long y1, long x1, long y2, long x2)
    {
        return Math.min(y1, y2) < 0 || Math.min(x1, x2) < 0 ? null
            : new Range("rectangle", Math.min(y1, y2), Math.min(x1, x2), Math.max(y1, y2), Math.max(x1, x2));
    }

    static Range rows(int begin, int end)
    {
        return Math.min(begin, end) < 0 ? null : new Range("rows", Math.min(begin, end), -1, Math.max(begin, end), -1);
    }

    static Range columns(int begin, int end)
    {
        return Math.min(begin, end) < 0 ? null : new Range("columns", -1, Math.min(begin, end), -1, Math.max(begin, end));
    }

    static Range areaRange(Area area)
    {
        if (area instanceof RectArea rect)
        {
            return rectangle(rect.getPosition());
        }
        if (area instanceof RowsArea rowsArea)
        {
            return rows(rowsArea.getBegin(), rowsArea.getEnd());
        }
        if (area instanceof ColumnsArea columnsArea)
        {
            return columns(columnsArea.getBegin(), columnsArea.getEnd());
        }
        return null;
    }
}
