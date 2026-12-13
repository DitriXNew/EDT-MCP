/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import org.eclipse.emf.ecore.util.EcoreUtil;

import com._1c.g5.v8.dt.moxel.Cell;
import com._1c.g5.v8.dt.moxel.Column;
import com._1c.g5.v8.dt.moxel.Columns;
import com._1c.g5.v8.dt.moxel.Format;
import com._1c.g5.v8.dt.moxel.MoxelFactory;
import com._1c.g5.v8.dt.moxel.Row;
import com._1c.g5.v8.dt.moxel.SpreadsheetDocument;
import com._1c.g5.v8.dt.moxel.content.FillType;
import com.ditrix.edt.mcp.server.utils.SpreadsheetTemplateWriter.BorderPlan;
import com.ditrix.edt.mcp.server.utils.SpreadsheetTemplateWriter.CellPlan;
import com.ditrix.edt.mcp.server.utils.SpreadsheetTemplateWriter.ColorPlan;

/**
 * Applies font, placement, fill, borders and colours to a copy of the cell format.
 *
 * <ul>
 * <li>Every {@link Format} attribute is UNSETTABLE, so "absent" and "set to the default value" are
 * distinct: an unset feature inherits from the row / column / document format, while an explicit
 * {@code 0} / {@code false} is a real value that overrides that
 * inheritance. The serializer writes each attribute only when {@code isSetXxx()}.</li>
 * </ul>
 */
final class SpreadsheetCellFormat
{
    private SpreadsheetCellFormat()
    {
    }

    /**
     * Points the cell's {@code formatIndex} at an interned {@link Format} carrying the plan's font /
     * alignment / wrap / fill, preserving omitted features and never mutating a pooled entry in place.
     */
    static void applyCellFormat(SpreadsheetDocument document, Cell cell, CellPlan plan,
        boolean mergeExisting, String language)
    {
        Format format = plan.replace ? MoxelFactory.eINSTANCE.createFormat()
            : EcoreUtil.copy(document.getFormats().get(cell.getFormatIndex()));
        Integer fontIndex = null;
        if (plan.boldPresent || plan.fontSize != null)
        {
            Format fontFormat = mergeExisting && !format.isSetFont() ? inheritedFontFormat(document, plan) : format;
            fontIndex = SpreadsheetFormatPool.internFont(document, fontFormat, plan);
        }
        FillType fillType = cellFillType(plan, format);
        applyCellFormatMembers(format, fontIndex, plan, fillType);
        Format inherited = inheritedDataFormat(document, cell, plan, format);
        plan.values.apply(format, language, inherited);
        applyCellBordersAndColors(document, format, plan);
        cell.setFormatIndex(SpreadsheetFormatPool.internFormat(document, format));
    }

    private static Format inheritedDataFormat(SpreadsheetDocument document, Cell cell, CellPlan plan,
        Format format)
    {
        return !plan.replace && format.getDataFormat() == null
            && (plan.values.scalar != null || plan.values.formats != null)
            ? SpreadsheetCellValues.effective(document, plan.row, plan.col, cell) : null;
    }

    private static FillType cellFillType(CellPlan plan, Format format)
    {
        FillType fillType = null;
        if (plan.parameter != null)
        {
            fillType = FillType.PARAMETER;
        }
        else if (plan.text != null && format.getFillType() != FillType.TEMPLATE
            || (plan.parameterPresent && format.getFillType() == FillType.PARAMETER))
        {
            fillType = FillType.TEXT;
        }
        return fillType;
    }

    /**
     * Sets the supplied border sides (interned {@link com._1c.g5.v8.dt.moxel.content.CellLine}s) and colours (interned {@link com._1c.g5.v8.dt.mcore.Color}s)
     * on a private format copy; an omitted side / colour keeps its set-state, a cleared colour
     * ({@code 'auto'}) is unset so it inherits again.
     */
    private static void applyCellBordersAndColors(SpreadsheetDocument document, Format format, CellPlan plan)
    {
        if (plan.borders != null)
        {
            BorderPlan[] sides = plan.borders.sides;
            if (sides[0] != null)
            {
                format.setLeftBorder(SpreadsheetFormatPool.internLine(document, sides[0]));
            }
            if (sides[1] != null)
            {
                format.setTopBorder(SpreadsheetFormatPool.internLine(document, sides[1]));
            }
            if (sides[2] != null)
            {
                format.setRightBorder(SpreadsheetFormatPool.internLine(document, sides[2]));
            }
            if (sides[3] != null)
            {
                format.setBottomBorder(SpreadsheetFormatPool.internLine(document, sides[3]));
            }
        }
        applyColor(document, plan.colors[0], format::unsetBorderColor, format::setBorderColor);
        applyColor(document, plan.colors[1], format::unsetBackColor, format::setBackColor);
        applyColor(document, plan.colors[2], format::unsetTextColor, format::setTextColor);
    }

    private static void applyColor(SpreadsheetDocument document, ColorPlan plan, Runnable clear,
        java.util.function.IntConsumer set)
    {
        if (plan == null)
        {
            return;
        }
        if (plan.color == null)
        {
            clear.run();
        }
        else
        {
            set.accept(SpreadsheetFormatPool.internColor(document, plan.color));
        }
    }

    /**
     * Applies only supplied members to a private format copy; omitted features retain their set-state.
     */
    private static void applyCellFormatMembers(Format format, Integer fontIndex, CellPlan plan, FillType fillType)
    {
        if (fontIndex != null)
        {
            format.setFont(fontIndex.intValue());
        }
        if (plan.hAlign != null)
        {
            format.setHorizontalAlignment(plan.hAlign);
        }
        if (plan.vAlign != null)
        {
            format.setVerticalAlignment(plan.vAlign);
        }
        if (plan.textPlacement != null)
        {
            format.setTextPlacement(plan.textPlacement);
        }
        else if (plan.wrapPresent)
        {
            format.unsetTextPlacement();
        }
        if (plan.textOrientation != null)
        {
            format.setTextOrientation(plan.textOrientation.intValue());
        }
        if (plan.autoIndent != null)
        {
            format.setAutoIndent(plan.autoIndent.intValue());
        }
        if (plan.autoMarkIncomplete != null)
        {
            format.setAutoMarkIncomplete(plan.autoMarkIncomplete.booleanValue());
        }
        applyFillType(format, fillType);
    }

    private static void applyFillType(Format format, FillType fillType)
    {
        if (fillType != null)
        {
            if (fillType == FillType.TEXT)
            {
                format.unsetFillType();
            }
            else
            {
                format.setFillType(fillType);
            }
        }
    }

    /**
     * Resolves an existing cell's inherited font in EDT's order (SheetAccessor.getCellFullFormat and
     * ReadOnlyCellFullFormat.getFont): row, row-specific or document column, then document default.
     * The column band's own format is not a cell-font source.
     */
    private static Format inheritedFontFormat(SpreadsheetDocument document, CellPlan plan)
    {
        Row row = document.getRows().get(Integer.valueOf(plan.row));
        Format rowFormat = document.getFormats().get(row.getFormatIndex());
        if (rowFormat.isSetFont())
        {
            return rowFormat;
        }
        Columns columns = row.getColumns() != null ? row.getColumns() : document.getColumns();
        Column column = columns == null ? null : columns.getColumns().get(Integer.valueOf(plan.col));
        if (column != null)
        {
            Format columnFormat = document.getFormats().get(column.getFormatIndex());
            if (columnFormat.isSetFont())
            {
                return columnFormat;
            }
        }
        return document.getFormats().get(document.getDefaultFormatIndex());
    }
}
