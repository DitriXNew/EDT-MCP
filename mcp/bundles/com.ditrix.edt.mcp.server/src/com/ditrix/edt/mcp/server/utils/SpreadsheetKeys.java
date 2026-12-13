/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import com.google.gson.JsonObject;

/** JSON member names and the keys allowed for each kind of spreadsheet entry. */
final class SpreadsheetKeys
{
    private SpreadsheetKeys()
    {
    }

    // ---- top-level spec keys ------------------------------------------------------------------

    static final String KEY_CELLS = "cells"; //$NON-NLS-1$
    static final String KEY_MERGES = "merges"; //$NON-NLS-1$
    static final String KEY_AREAS = "areas"; //$NON-NLS-1$
    static final String KEY_COLUMN_WIDTHS = "columnWidths"; //$NON-NLS-1$
    static final String KEY_ROW_HEIGHTS = "rowHeights"; //$NON-NLS-1$
    static final String KEY_UNMERGES = "unmerges"; //$NON-NLS-1$
    static final String KEY_REMOVE_AREAS = "removeAreas"; //$NON-NLS-1$
    static final String KEY_RENAME_AREAS = "renameAreas"; //$NON-NLS-1$

    // ---- per-entry keys -----------------------------------------------------------------------

    static final String KEY_ROW = "row"; //$NON-NLS-1$
    static final String KEY_COL = "col"; //$NON-NLS-1$
    static final String KEY_TEXT = "text"; //$NON-NLS-1$
    static final String KEY_PARAMETER = "parameter"; //$NON-NLS-1$
    static final String KEY_REPLACE = "replace"; //$NON-NLS-1$
    static final String KEY_BOLD = "bold"; //$NON-NLS-1$
    static final String KEY_FONT_SIZE = "fontSize"; //$NON-NLS-1$
    static final String KEY_H_ALIGN = "hAlign"; //$NON-NLS-1$
    static final String KEY_V_ALIGN = "vAlign"; //$NON-NLS-1$
    static final String KEY_WRAP = "wrap"; //$NON-NLS-1$
    static final String KEY_FROM_ROW = "fromRow"; //$NON-NLS-1$
    static final String KEY_FROM_COL = "fromCol"; //$NON-NLS-1$
    static final String KEY_TO_ROW = "toRow"; //$NON-NLS-1$
    static final String KEY_TO_COL = "toCol"; //$NON-NLS-1$
    static final String KEY_TYPE = "type"; //$NON-NLS-1$
    static final String KEY_NAME = "name"; //$NON-NLS-1$
    static final String KEY_WIDTH = "width"; //$NON-NLS-1$
    static final String KEY_HEIGHT = "height"; //$NON-NLS-1$
    static final String KEY_TEXT_ORIENTATION = "textOrientation"; //$NON-NLS-1$
    static final String KEY_AUTO_INDENT = "autoIndent"; //$NON-NLS-1$
    static final String KEY_AUTO_MARK_INCOMPLETE = "autoMarkIncomplete"; //$NON-NLS-1$
    static final String KEY_AUTO_WIDTH_CALCULATION = "autoWidthCalculation"; //$NON-NLS-1$
    static final String KEY_WIDTH_WEIGHT_FACTOR = "widthWeightFactor"; //$NON-NLS-1$
    static final String KEY_BORDERS = "borders"; //$NON-NLS-1$
    static final String KEY_BORDER_COLOR = "borderColor"; //$NON-NLS-1$
    static final String KEY_BACK_COLOR = "backColor"; //$NON-NLS-1$
    static final String KEY_TEXT_COLOR = "textColor"; //$NON-NLS-1$
    static final String KEY_STYLE = "style"; //$NON-NLS-1$
    static final String KEY_NEW_NAME = "newName"; //$NON-NLS-1$

    /** The four border sides, in the order a {@link SpreadsheetTemplateWriter.BordersPlan} holds them. */
    static final String[] BORDER_SIDES = { "left", "top", "right", "bottom" }; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$

    /** The three colour keys of a cell, in the order a {@link SpreadsheetTemplateWriter.CellPlan} holds them. */
    static final String[] COLOR_KEYS = { KEY_BORDER_COLOR, KEY_BACK_COLOR, KEY_TEXT_COLOR };

    /** Cell-only format keys (a column / row band entry carries none of them). */
    static final String[] CELL_ONLY_KEYS = { KEY_TEXT_ORIENTATION, KEY_AUTO_INDENT, KEY_AUTO_MARK_INCOMPLETE,
        KEY_BORDERS, KEY_BORDER_COLOR, KEY_BACK_COLOR, KEY_TEXT_COLOR,
        "containsValue", "valueType", "format", "protection" }; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$

    /** Column-only format keys (a cell / row entry carries neither). */
    static final String[] COLUMN_ONLY_KEYS = { KEY_AUTO_WIDTH_CALCULATION, KEY_WIDTH_WEIGHT_FACTOR };

    /** Every key a cells entry may carry. */
    static final String[] CELL_KEYS = { KEY_ROW, KEY_COL, KEY_REPLACE, KEY_TEXT, KEY_PARAMETER, KEY_BOLD,
        KEY_FONT_SIZE, KEY_H_ALIGN, KEY_V_ALIGN, KEY_WRAP, KEY_TEXT_ORIENTATION, KEY_AUTO_INDENT,
        KEY_AUTO_MARK_INCOMPLETE, KEY_BORDERS, KEY_BORDER_COLOR, KEY_BACK_COLOR, KEY_TEXT_COLOR,
        "containsValue", "valueType", "format", "protection" }; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$

    /** Every key a columnWidths entry may carry. */
    static final String[] COLUMN_KEYS = { KEY_COL, KEY_WIDTH, KEY_AUTO_WIDTH_CALCULATION,
        KEY_WIDTH_WEIGHT_FACTOR };

    /** Every key a rowHeights entry may carry. */
    static final String[] ROW_KEYS = { KEY_ROW, KEY_HEIGHT };

    /** Stem of every cell-validation error message (java:S1192). */
    static final String ERR_CELL = "A cell ("; //$NON-NLS-1$

    /**
     * Refuses a CELL-only format key found on a column / row band entry. Such a key is never written by
     * this writer's band path, so accepting it would report success for a value stored nowhere.
     */
    static String misplacedCellKeyError(JsonObject entry, String where)
    {
        for (String key : CELL_ONLY_KEYS)
        {
            if (SpreadsheetJson.has(entry, key))
            {
                return "A '" + where + "' entry sets '" + key + "', which is a CELL format property: " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + "put it on a 'cells' entry, e.g. cells:[{row:0,col:0,text:'Total'," + key //$NON-NLS-1$
                    + ":...}]."; //$NON-NLS-1$
            }
        }
        return null;
    }

    /**
     * Refuses a COLUMN-only sizing key found on a cell / row entry. The platform reads auto width
     * calculation and the width weight factor only from a COLUMN's format, so a cell carrying one would
     * serialize a value nothing ever reads.
     */
    static String misplacedColumnKeyError(JsonObject entry, String where)
    {
        for (String key : COLUMN_ONLY_KEYS)
        {
            if (SpreadsheetJson.has(entry, key))
            {
                return "A '" + where + "' entry sets '" + key + "', which is a COLUMN property the " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + "platform reads only from a column's format: put it on a 'columnWidths' entry, " //$NON-NLS-1$
                    + "e.g. columnWidths:[{col:0," + key + ":...}]."; //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        return null;
    }
}
