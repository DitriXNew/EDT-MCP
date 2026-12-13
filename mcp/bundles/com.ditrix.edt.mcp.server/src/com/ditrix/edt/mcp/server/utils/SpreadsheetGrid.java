/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import org.eclipse.emf.common.util.EMap;

import com._1c.g5.v8.dt.moxel.Cell;
import com._1c.g5.v8.dt.moxel.Column;
import com._1c.g5.v8.dt.moxel.Columns;
import com._1c.g5.v8.dt.moxel.Format;
import com._1c.g5.v8.dt.moxel.MoxelFactory;
import com._1c.g5.v8.dt.moxel.Rect;
import com._1c.g5.v8.dt.moxel.Row;
import com._1c.g5.v8.dt.moxel.SpreadsheetDocument;
import com.ditrix.edt.mcp.server.utils.SpreadsheetTemplateWriter.AreaPlan;
import com.ditrix.edt.mcp.server.utils.SpreadsheetTemplateWriter.CellPlan;
import com.ditrix.edt.mcp.server.utils.SpreadsheetTemplateWriter.ColumnWidthPlan;
import com.ditrix.edt.mcp.server.utils.SpreadsheetTemplateWriter.MergePlan;
import com.ditrix.edt.mcp.server.utils.SpreadsheetTemplateWriter.Plan;
import com.ditrix.edt.mcp.server.utils.SpreadsheetTemplateWriter.RowHeightPlan;

/**
 * Maintains sparse rows, columns and cells and expands the document to cover the plan.
 *
 * <ul>
 * <li>{@link SpreadsheetDocument#getRows()} is an {@code EMap<Integer,Row>} and
 * {@link Row#getCells()} an {@code EMap<Integer,Cell>} - SPARSE, index-keyed: a cell / row is
 * {@code put(index, ...)}, never {@code add(...)}.</li>
 * <li>A column width / row height lives on a {@link Format} ({@link Format#setWidth(int)} /
 * {@link Format#setHeight(int)}) referenced by the column's / row's {@code formatIndex}.</li>
 * <li>Auto width calculation / width weight factor are COLUMN properties: the platform reads them only
 * from the COLUMN's format ({@code SheetAccessor.isAutoWidthCalculation} /
 * {@code getWidthWeightFactor}), never from a cell's, and the weight factor is consulted only for a
 * column whose width IS auto-calculated.</li>
 * </ul>
 */
final class SpreadsheetGrid
{
    private SpreadsheetGrid()
    {
    }

    /**
     * Sets a column's sizing: the width, the auto-width flag and the width weight factor all live on a
     * {@link Format} referenced by the {@link Column}'s {@code formatIndex}. The column band's declared
     * size is grown to cover the column index so the sized column is part of the sheet. The column's
     * format is REPLACED (not merged), mirroring the cell overwrite semantics.
     */
    static void applyColumnWidth(SpreadsheetDocument document, ColumnWidthPlan plan)
    {
        Columns columns = ensureColumns(document);
        if (columns.getSize() < plan.col + 1)
        {
            columns.setSize(plan.col + 1);
        }
        EMap<Integer, Column> columnMap = columns.getColumns();
        Column column = columnMap.get(Integer.valueOf(plan.col));
        if (column == null)
        {
            column = MoxelFactory.eINSTANCE.createColumn();
            columnMap.put(Integer.valueOf(plan.col), column);
        }
        Format format = MoxelFactory.eINSTANCE.createFormat();
        if (plan.width != null)
        {
            format.setWidth(plan.width.intValue());
        }
        if (plan.autoWidthCalculation != null)
        {
            format.setAutoWidthCalculation(plan.autoWidthCalculation.booleanValue());
        }
        if (plan.widthWeightFactor != null)
        {
            format.setWidthWeightFactor(plan.widthWeightFactor.intValue());
        }
        column.setFormatIndex(SpreadsheetFormatPool.internFormat(document, format));
    }

    /**
     * Sets a row's height: the height lives on a {@link Format} ({@link Format#setHeight(int)}) referenced
     * by the {@link Row}'s {@code formatIndex}.
     */
    static void applyRowHeight(SpreadsheetDocument document, RowHeightPlan plan)
    {
        Row row = getOrCreateRow(document, plan.row);
        Format format = MoxelFactory.eINSTANCE.createFormat();
        format.setHeight(plan.height);
        row.setFormatIndex(SpreadsheetFormatPool.internFormat(document, format));
    }

    /**
     * Grows the document's declared grid extent to cover every authored coordinate, maintaining BOTH grid
     * bounds symmetrically - not just the single-column case {@link #applyColumnWidth} already handles. A
     * SpreadsheetDocument carries an explicit grid extent that is always serialized: the row count
     * ({@link SpreadsheetDocument#getHeight() height}) and the column-band size ({@link Columns#getSize()});
     * both real fixture templates write these equal to {@code maxUsedRow + 1} / {@code maxUsedCol + 1}. The
     * platform clamps the sheet to that declared extent on reopen, so a cell / merge / named area authored
     * outside it (e.g. a fresh empty template starts at {@code height == 0} with no column band, yet
     * {@code create_metadata} authoring cells at rows 0, 1, 4 leaves {@code height} at 0) would render blank
     * after a refresh - silent content loss. This maintains the extent from the far corner of every authored
     * cell, row height, column width, merge and named area. It only ever grows (a {@code max}), so it never
     * shrinks a designer-authored extent already wider than the newly authored content.
     */
    static void applyGridExtent(SpreadsheetDocument document, Plan plan)
    {
        int maxRow = -1;
        int maxCol = -1;
        for (CellPlan cell : plan.cells)
        {
            maxRow = Math.max(maxRow, cell.row);
            maxCol = Math.max(maxCol, cell.col);
        }
        for (RowHeightPlan rowHeight : plan.rowHeights)
        {
            maxRow = Math.max(maxRow, rowHeight.row);
        }
        for (ColumnWidthPlan columnWidth : plan.columnWidths)
        {
            maxCol = Math.max(maxCol, columnWidth.col);
        }
        for (MergePlan merge : plan.merges)
        {
            maxRow = Math.max(maxRow, merge.toRow);
            maxCol = Math.max(maxCol, merge.toCol);
        }
        for (AreaPlan area : plan.areas)
        {
            maxRow = Math.max(maxRow, area.toRow);
            maxCol = Math.max(maxCol, area.toCol);
        }
        expandGrid(document, maxRow, maxCol);
    }

    private static void expandGrid(SpreadsheetDocument document, int maxRow, int maxCol)
    {
        if (maxRow >= 0 && document.getHeight() < maxRow + 1)
        {
            document.setHeight(maxRow + 1);
        }
        if (maxCol >= 0)
        {
            Columns columns = ensureColumns(document);
            if (columns.getSize() < maxCol + 1)
            {
                columns.setSize(maxCol + 1);
            }
        }
    }

    // ---- sparse get-or-create -----------------------------------------------------------------

    static Row getOrCreateRow(SpreadsheetDocument document, int rowIndex)
    {
        EMap<Integer, Row> rows = document.getRows();
        Row row = rows.get(Integer.valueOf(rowIndex));
        if (row == null)
        {
            row = MoxelFactory.eINSTANCE.createRow();
            rows.put(Integer.valueOf(rowIndex), row);
        }
        return row;
    }

    static Cell getOrCreateCell(Row row, int colIndex)
    {
        EMap<Integer, Cell> cells = row.getCells();
        Cell cell = cells.get(Integer.valueOf(colIndex));
        if (cell == null)
        {
            cell = MoxelFactory.eINSTANCE.createCell();
            cells.put(Integer.valueOf(colIndex), cell);
        }
        return cell;
    }

    static Columns ensureColumns(SpreadsheetDocument document)
    {
        Columns columns = document.getColumns();
        if (columns == null)
        {
            columns = MoxelFactory.eINSTANCE.createColumns();
            document.setColumns(columns);
        }
        return columns;
    }

    /**
     * Builds a moxel {@link Rect} for a cell region, in the platform's delta encoding: {@code x} = left
     * column, {@code y} = top row, {@code width} = right minus left, {@code height} = bottom minus top
     * (so {@code x + width} / {@code y + height} address the inclusive far corner). This mirrors EDT's own
     * {@code SheetFactory.createRect}.
     */
    static Rect rect(int topRow, int leftCol, int bottomRow, int rightCol)
    {
        Rect rect = MoxelFactory.eINSTANCE.createRect();
        rect.setX(leftCol);
        rect.setY(topRow);
        rect.setWidth(rightCol - leftCol);
        rect.setHeight(bottomRow - topRow);
        return rect;
    }
}
