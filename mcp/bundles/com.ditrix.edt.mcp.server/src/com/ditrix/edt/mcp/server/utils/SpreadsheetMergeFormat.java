/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import org.eclipse.emf.ecore.util.EcoreUtil;

import com._1c.g5.v8.dt.moxel.Cell;
import com._1c.g5.v8.dt.moxel.Format;
import com._1c.g5.v8.dt.moxel.Rect;
import com._1c.g5.v8.dt.moxel.SpreadsheetDocument;
import com._1c.g5.v8.dt.moxel.content.CellLineStyle;
import com.ditrix.edt.mcp.server.utils.SpreadsheetTemplateWriter.BorderPlan;

/** Restores the outer borders and the fill types of cells released from a merge. */
final class SpreadsheetMergeFormat
{
    private SpreadsheetMergeFormat()
    {
    }

    /**
     * Mirrors EDT's {@code MoxelUtil.prepareRectForRemoveMerge}: the merged range showed the format of its
     * top-left cell, so once the merge is gone every cell of the range receives that format, keeping a
     * border only on the side that lies on the range's outer edge (inner sides explicitly bind the empty line).
     *
     * <p>Two deliberate departures, both because a merge this tool writes may cover POPULATED cells (EDT's
     * editor empties the covered cells when it merges, so it never meets content there): a covered cell
     * that holds text or a parameter keeps its own fill type (the top-left cell's parameter fill would make
     * the serializer drop that cell's text, and vice versa), and a range whose top-left cell does not exist
     * keeps its cells as they are (EDT removes them, which would discard their content).</p>
     */
    static void distributeMergedFormat(SpreadsheetDocument document, Rect range)
    {
        int top = range.getY();
        int left = range.getX();
        Cell topLeft = SpreadsheetMerges.topLeftCell(document, range);
        if (topLeft == null)
        {
            return; // anchored at the start of the call; an overlapping earlier unmerge cannot remove a cell
        }
        Format source = document.getFormats().get(topLeft.getFormatIndex());
        int emptyLine = SpreadsheetFormatPool.internLine(document, new BorderPlan(CellLineStyle.NONE, 0));
        // Offsets, not coordinates: a far corner at the top of the int range must not wrap the loop.
        for (int dy = 0; dy <= range.getHeight(); dy++)
        {
            for (int dx = 0; dx <= range.getWidth(); dx++)
            {
                Format format = unmergedFormat(source, range, dx, dy, emptyLine);
                Cell cell = SpreadsheetGrid.getOrCreateCell(SpreadsheetGrid.getOrCreateRow(document, top + dy), left + dx);
                if (cell != topLeft && (cell.getText() != null || cell.getParameter() != null))
                {
                    keepOwnFill(document.getFormats().get(cell.getFormatIndex()), format);
                }
                cell.setFormatIndex(SpreadsheetFormatPool.internFormat(document, format));
            }
        }
    }

    private static Format unmergedFormat(Format source, Rect range, int dx, int dy, int emptyLine)
    {
        Format format = EcoreUtil.copy(source);
        if (dy != 0)
        {
            format.setTopBorder(emptyLine);
        }
        if (dy != range.getHeight())
        {
            format.setBottomBorder(emptyLine);
        }
        if (dx != 0)
        {
            format.setLeftBorder(emptyLine);
        }
        if (dx != range.getWidth())
        {
            format.setRightBorder(emptyLine);
        }
        return format;
    }

    /** Gives {@code target} the fill-type set-state of a populated cell's own {@code current} format. */
    private static void keepOwnFill(Format current, Format target)
    {
        if (current.isSetFillType())
        {
            target.setFillType(current.getFillType());
        }
        else
        {
            target.unsetFillType();
        }
    }
}
