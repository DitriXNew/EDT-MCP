/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.Arrays;

import com._1c.g5.v8.dt.moxel.content.CellLineStyle;
import com.ditrix.edt.mcp.server.protocol.JsonNumbers;
import com.ditrix.edt.mcp.server.utils.SpreadsheetTemplateWriter.BorderPlan;
import com.ditrix.edt.mcp.server.utils.SpreadsheetTemplateWriter.BordersPlan;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Validates shorthand and per-side border lines before changing the document. */
final class SpreadsheetBorderParser
{
    private SpreadsheetBorderParser()
    {
    }

    /**
     * Width bounds of a drawn border line - the spinner range of EDT's line dialog
     * ({@code LineSelectionDialog(shell, line)} delegates with {@code minWidth=1, maxWidth=3}).
     */
    private static final int MIN_LINE_WIDTH = 1;
    private static final int MAX_LINE_WIDTH = 3;

    /**
     * Parses a cell's {@code borders}: ONE line for all four sides, or {@code {left?, top?, right?,
     * bottom?}} with a line per side. A line is a {@link CellLineStyle} name ({@code 'Solid'}) or
     * {@code {style, width?}}; {@code width} is 1..3 (EDT's line dialog range, default 1) and {@code None}
     * - EDT's empty line - takes no width.
     */
    static BordersResult parseBorders(JsonObject entry, String where)
    {
        if (!SpreadsheetJson.has(entry, SpreadsheetKeys.KEY_BORDERS))
        {
            return BordersResult.ok(null);
        }
        JsonElement element = entry.get(SpreadsheetKeys.KEY_BORDERS);
        String prefix = "A '" + where + "' entry's 'borders'"; //$NON-NLS-1$ //$NON-NLS-2$
        if (element.isJsonObject() && !SpreadsheetJson.has(element.getAsJsonObject(), SpreadsheetKeys.KEY_STYLE))
        {
            return parseBorderSides(element.getAsJsonObject(), where, prefix);
        }
        LineResult line = parseLine(element, prefix);
        if (line.error != null)
        {
            return BordersResult.failed(line.error);
        }
        BordersPlan plan = new BordersPlan();
        Arrays.fill(plan.sides, line.value);
        return BordersResult.ok(plan);
    }

    private static BordersResult parseBorderSides(JsonObject sides, String where, String prefix)
    {
        BordersPlan plan = new BordersPlan();
        String unknown = SpreadsheetJson.unknownKeyError(sides, where + "." + SpreadsheetKeys.KEY_BORDERS, //$NON-NLS-1$
            SpreadsheetKeys.BORDER_SIDES);
        if (unknown != null)
        {
            return BordersResult.failed(unknown + " A line for all four sides is a style name or " //$NON-NLS-1$
                + "{style, width?}."); //$NON-NLS-1$
        }
        boolean any = false;
        for (int i = 0; i < SpreadsheetKeys.BORDER_SIDES.length; i++)
        {
            if (SpreadsheetJson.has(sides, SpreadsheetKeys.BORDER_SIDES[i]))
            {
                LineResult line = parseLine(sides.get(SpreadsheetKeys.BORDER_SIDES[i]), prefix + " side '" //$NON-NLS-1$
                    + SpreadsheetKeys.BORDER_SIDES[i] + "'"); //$NON-NLS-1$
                if (line.error != null)
                {
                    return BordersResult.failed(line.error);
                }
                plan.sides[i] = line.value;
                any = true;
            }
        }
        if (!any)
        {
            return BordersResult.failed(prefix + " names no side: give one line for all four sides " //$NON-NLS-1$
                + "('Solid' or {style:'Solid', width:2}) or {left?, top?, right?, bottom?}."); //$NON-NLS-1$
        }
        return BordersResult.ok(plan);
    }

    /** Parses one border line: a style name, or {@code {style, width?}}. */
    private static LineResult parseLine(JsonElement element, String what)
    {
        if (element != null && element.isJsonPrimitive() && element.getAsJsonPrimitive().isString())
        {
            return resolveLine(element.getAsString(), null, what);
        }
        if (element == null || !element.isJsonObject())
        {
            return LineResult.failed(what + " must be a line style name or {style, width?}, got " + element //$NON-NLS-1$
                + ". Styles: " + lineStyles() + "."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return parseLineObject(element.getAsJsonObject(), what);
    }

    private static LineResult parseLineObject(JsonObject line, String what)
    {
        Integer width = null;
        String unknown = SpreadsheetJson.unknownKeyError(line, what, SpreadsheetKeys.KEY_STYLE, SpreadsheetKeys.KEY_WIDTH);
        if (unknown != null)
        {
            return LineResult.failed(unknown);
        }
        String token = SpreadsheetJson.stringMember(line, SpreadsheetKeys.KEY_STYLE);
        if (SpreadsheetJson.has(line, SpreadsheetKeys.KEY_WIDTH))
        {
            JsonElement raw = line.get(SpreadsheetKeys.KEY_WIDTH);
            width = raw.isJsonPrimitive() && raw.getAsJsonPrimitive().isNumber()
                ? JsonNumbers.parseIntegralInt(raw.getAsString()) : null;
            if (width == null)
            {
                return LineResult.failed(what + " has width " + line.get(SpreadsheetKeys.KEY_WIDTH) //$NON-NLS-1$
                    + "; a border line width is an integer " + MIN_LINE_WIDTH + ".." + MAX_LINE_WIDTH + "."); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            }
        }
        return resolveLine(token, width, what);
    }

    private static LineResult resolveLine(String token, Integer width, String what)
    {
        if (token == null)
        {
            return LineResult.failed(what + " needs a 'style'. Styles: " + lineStyles() + "."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        CellLineStyle style = SpreadsheetStyleParser.resolveEnum(CellLineStyle.values(), token);
        if (style == null)
        {
            return LineResult.failed(what + " has the unknown line style '" + token + "'. Styles: " //$NON-NLS-1$ //$NON-NLS-2$
                + lineStyles() + "."); //$NON-NLS-1$
        }
        if (style == CellLineStyle.NONE)
        {
            if (width != null)
            {
                return LineResult.failed(what + " is 'None', which draws no line and takes no width; drop " //$NON-NLS-1$
                    + "'width'."); //$NON-NLS-1$
            }
            // EDT's empty line (SheetAccessor.createEmptyCellLine): style None, width 0.
            return LineResult.ok(new BorderPlan(style, 0));
        }
        int resolvedWidth = width == null ? MIN_LINE_WIDTH : width.intValue();
        if (resolvedWidth < MIN_LINE_WIDTH || resolvedWidth > MAX_LINE_WIDTH)
        {
            return LineResult.failed(what + " has width " + resolvedWidth + "; a border line is " //$NON-NLS-1$ //$NON-NLS-2$
                + MIN_LINE_WIDTH + ".." + MAX_LINE_WIDTH + " wide, as in EDT's line dialog."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return LineResult.ok(new BorderPlan(style, resolvedWidth));
    }

    /** The {@link CellLineStyle} tokens in the platform's own spelling, for a refusal. */
    private static String lineStyles()
    {
        StringBuilder sb = new StringBuilder();
        for (CellLineStyle style : CellLineStyle.values())
        {
            if (sb.length() > 0)
            {
                sb.append(", "); //$NON-NLS-1$
            }
            sb.append(style.getLiteral());
        }
        return sb.toString();
    }

    /** A cell's parsed {@code borders} ({@code null} = absent) or a ready error. */
    static final class BordersResult
    {
        final BordersPlan value;
        final String error;

        private BordersResult(BordersPlan value, String error)
        {
            this.value = value;
            this.error = error;
        }

        static BordersResult ok(BordersPlan value)
        {
            return new BordersResult(value, null);
        }

        static BordersResult failed(String error)
        {
            return new BordersResult(null, error);
        }
    }

    /** One parsed border line or a ready error. */
    private static final class LineResult
    {
        final BorderPlan value;
        final String error;

        private LineResult(BorderPlan value, String error)
        {
            this.value = value;
            this.error = error;
        }

        static LineResult ok(BorderPlan value)
        {
            return new LineResult(value, null);
        }

        static LineResult failed(String error)
        {
            return new LineResult(null, error);
        }
    }
}
