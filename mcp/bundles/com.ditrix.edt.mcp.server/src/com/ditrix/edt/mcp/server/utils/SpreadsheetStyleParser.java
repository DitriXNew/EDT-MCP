/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import org.eclipse.emf.common.util.Enumerator;

import com._1c.g5.v8.dt.moxel.content.HorizontalAlignment;
import com._1c.g5.v8.dt.moxel.content.TextPlacement;
import com._1c.g5.v8.dt.moxel.content.VerticalAlignment;
import com.ditrix.edt.mcp.server.utils.SpreadsheetOptionalMembers.BoolResult;
import com.ditrix.edt.mcp.server.utils.SpreadsheetOptionalMembers.IntResult;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

/** Parses cell font, alignment, placement and optional text settings. */
final class SpreadsheetStyleParser
{
    private SpreadsheetStyleParser()
    {
    }

    /**
     * Upper bound of {@link com._1c.g5.v8.dt.moxel.Format#setTextOrientation(int)}. The platform stores the rotation in TENTHS of
     * a degree ({@code MoxelControl} writes the editor's degree value times ten), and EDT's cell-property
     * spinner accepts 0..360 degrees - so the model range is 0..3600.
     */
    private static final int MAX_TEXT_ORIENTATION = 3600;

    /** Upper bound of {@link com._1c.g5.v8.dt.moxel.Format#setAutoIndent(int)} - EDT's cell-property spinner is 0..100. */
    private static final int MAX_AUTO_INDENT = 100;

    /**
     * Parses + validates a cell entry's optional style members: {@code bold}, a positive
     * {@code fontSize}, the {@code hAlign} / {@code vAlign} alignment tokens, the {@code wrap} text
     * placement, the {@code textOrientation} rotation, the {@code autoIndent} and the
     * {@code autoMarkIncomplete} flag. A bad value is a ready error.
     */
    static CellStyleResult parseCellStyle(JsonObject entry, String where)
    {
        BoolResult bold = SpreadsheetOptionalMembers.optionalBool(entry, where, SpreadsheetKeys.KEY_BOLD);
        if (bold.error != null)
        {
            return CellStyleResult.failed(bold.error);
        }
        Integer fontSize = SpreadsheetJson.intMember(entry, SpreadsheetKeys.KEY_FONT_SIZE);
        if (fontSize != null && fontSize.intValue() <= 0)
        {
            return CellStyleResult.failed(
                SpreadsheetKeys.ERR_CELL + where + ") 'fontSize' must be a positive integer, got " + fontSize + "."); //$NON-NLS-1$ //$NON-NLS-2$
        }

        HorizontalAlignment hAlign = null;
        if (SpreadsheetJson.has(entry, SpreadsheetKeys.KEY_H_ALIGN))
        {
            hAlign = resolveEnum(HorizontalAlignment.values(), SpreadsheetJson.stringMember(entry, SpreadsheetKeys.KEY_H_ALIGN));
            if (hAlign == null)
            {
                return CellStyleResult.failed(enumError(where, SpreadsheetKeys.KEY_H_ALIGN,
                    SpreadsheetJson.stringMember(entry, SpreadsheetKeys.KEY_H_ALIGN), HorizontalAlignment.values()));
            }
        }
        VerticalAlignment vAlign = null;
        if (SpreadsheetJson.has(entry, SpreadsheetKeys.KEY_V_ALIGN))
        {
            vAlign = resolveEnum(VerticalAlignment.values(), SpreadsheetJson.stringMember(entry, SpreadsheetKeys.KEY_V_ALIGN));
            if (vAlign == null)
            {
                return CellStyleResult.failed(enumError(where, SpreadsheetKeys.KEY_V_ALIGN,
                    SpreadsheetJson.stringMember(entry, SpreadsheetKeys.KEY_V_ALIGN), VerticalAlignment.values()));
            }
        }
        return parseTextOptions(entry, where, bold, fontSize, hAlign, vAlign);
    }

    private static CellStyleResult parseTextOptions(JsonObject entry, String where, BoolResult bold,
        Integer fontSize, HorizontalAlignment hAlign, VerticalAlignment vAlign)
    {
        WrapResult wrap = parseWrap(entry, where);
        if (wrap.error != null)
        {
            return CellStyleResult.failed(wrap.error);
        }

        // Rotation is the platform's own unit - TENTHS of a degree on Format.textOrientation - so the
        // value is passed through unscaled; 0 is a real value (explicitly horizontal), distinct from an
        // omitted key (inherit).
        IntResult textOrientation = SpreadsheetOptionalMembers.boundedInt(entry, where,
            SpreadsheetKeys.KEY_TEXT_ORIENTATION, MAX_TEXT_ORIENTATION,
            "tenths of a degree, so 90 degrees is 900"); //$NON-NLS-1$
        if (textOrientation.error != null)
        {
            return CellStyleResult.failed(textOrientation.error);
        }
        IntResult autoIndent = SpreadsheetOptionalMembers.boundedInt(entry, where,
            SpreadsheetKeys.KEY_AUTO_INDENT, MAX_AUTO_INDENT, null);
        if (autoIndent.error != null)
        {
            return CellStyleResult.failed(autoIndent.error);
        }
        BoolResult autoMarkIncomplete = SpreadsheetOptionalMembers.optionalBool(entry, where,
            SpreadsheetKeys.KEY_AUTO_MARK_INCOMPLETE);
        if (autoMarkIncomplete.error != null)
        {
            return CellStyleResult.failed(autoMarkIncomplete.error);
        }

        return CellStyleResult.ok(Boolean.TRUE.equals(bold.value), fontSize, hAlign, vAlign, wrap.value, textOrientation.value,
            autoIndent.value, autoMarkIncomplete.value);
    }

    /**
     * Parses the optional {@code wrap} of a cell: a boolean ({@code true} -> {@link TextPlacement#WRAP},
     * {@code false} -> unset) or a {@link TextPlacement} literal name (case-insensitive). A bad token is a
     * ready error.
     */
    private static WrapResult parseWrap(JsonObject entry, String where)
    {
        if (!SpreadsheetJson.has(entry, SpreadsheetKeys.KEY_WRAP))
        {
            return WrapResult.ok(null);
        }
        JsonElement element = entry.get(SpreadsheetKeys.KEY_WRAP);
        if (element == null || element.isJsonNull() || !element.isJsonPrimitive())
        {
            return WrapResult.failed(wrapError(where, String.valueOf(element)));
        }
        JsonPrimitive primitive = element.getAsJsonPrimitive();
        if (primitive.isBoolean())
        {
            return WrapResult.ok(primitive.getAsBoolean() ? TextPlacement.WRAP : null);
        }
        String token = primitive.getAsString();
        TextPlacement placement = resolveEnum(TextPlacement.values(), token);
        if (placement == null)
        {
            return WrapResult.failed(wrapError(where, token));
        }
        return WrapResult.ok(placement);
    }

    // ---- enum resolution ----------------------------------------------------------------------

    /**
     * Resolves an EMF enum literal by name, case-insensitively, matching the Java constant name, the EMF
     * literal, or the EMF name. Returns {@code null} for a blank or unknown token (the caller builds the
     * actionable error).
     */
    static <E extends Enum<E> & Enumerator> E resolveEnum(E[] values, String token)
    {
        if (token == null)
        {
            return null;
        }
        String trimmed = token.trim();
        if (trimmed.isEmpty())
        {
            return null;
        }
        for (E value : values)
        {
            if (trimmed.equalsIgnoreCase(value.name()) || trimmed.equalsIgnoreCase(value.getLiteral())
                || trimmed.equalsIgnoreCase(value.getName()))
            {
                return value;
            }
        }
        return null;
    }

    private static <E extends Enum<E> & Enumerator> String enumError(String where, String field,
        String token, E[] values)
    {
        return SpreadsheetKeys.ERR_CELL + where + ") '" + field + "' must be one of " + enumTokens(values) + "; got '" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + token + "'."; //$NON-NLS-1$
    }

    private static String wrapError(String where, String token)
    {
        return SpreadsheetKeys.ERR_CELL + where + ") 'wrap' must be a boolean or one of " //$NON-NLS-1$
            + enumTokens(TextPlacement.values()) + "; got '" + token + "'."; //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static <E extends Enum<E>> String enumTokens(E[] values)
    {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < values.length; i++)
        {
            if (i > 0)
            {
                sb.append(", "); //$NON-NLS-1$
            }
            sb.append(values[i].name());
        }
        return sb.toString();
    }

    /** The outcome of parsing a cell's {@code wrap} (a resolved {@link TextPlacement} or a ready error). */
    private static final class WrapResult
    {
        final TextPlacement value;
        final String error;

        private WrapResult(TextPlacement value, String error)
        {
            this.value = value;
            this.error = error;
        }

        static WrapResult ok(TextPlacement value)
        {
            return new WrapResult(value, null);
        }

        static WrapResult failed(String error)
        {
            return new WrapResult(null, error);
        }
    }

    /**
     * The outcome of parsing a cell entry's optional style members ({@code bold} / {@code fontSize} /
     * {@code hAlign} / {@code vAlign} / {@code wrap} / {@code textOrientation} / {@code autoIndent} /
     * {@code autoMarkIncomplete}): the resolved values or a ready error.
     */
    static final class CellStyleResult
    {
        final boolean bold;
        final Integer fontSize;
        final HorizontalAlignment hAlign;
        final VerticalAlignment vAlign;
        final TextPlacement wrap;
        final Integer textOrientation;
        final Integer autoIndent;
        final Boolean autoMarkIncomplete;
        final String error;

        private CellStyleResult(boolean bold, Integer fontSize, HorizontalAlignment hAlign, // NOSONAR S107: this IS the parameter object - an internal immutable holder mirroring the parsed JSON cell style 1:1
            VerticalAlignment vAlign, TextPlacement wrap, Integer textOrientation, Integer autoIndent,
            Boolean autoMarkIncomplete, String error)
        {
            this.bold = bold;
            this.fontSize = fontSize;
            this.hAlign = hAlign;
            this.vAlign = vAlign;
            this.wrap = wrap;
            this.textOrientation = textOrientation;
            this.autoIndent = autoIndent;
            this.autoMarkIncomplete = autoMarkIncomplete;
            this.error = error;
        }

        static CellStyleResult ok(boolean bold, Integer fontSize, HorizontalAlignment hAlign, // NOSONAR S107: mirrors the parsed JSON cell style 1:1
            VerticalAlignment vAlign, TextPlacement wrap, Integer textOrientation, Integer autoIndent,
            Boolean autoMarkIncomplete)
        {
            return new CellStyleResult(bold, fontSize, hAlign, vAlign, wrap, textOrientation, autoIndent,
                autoMarkIncomplete, null);
        }

        static CellStyleResult failed(String error)
        {
            return new CellStyleResult(false, null, null, null, null, null, null, null, error);
        }

        /** Whether any style member was set (what makes a content-less cell entry still meaningful). */
        boolean hasAnyStyle()
        {
            return bold || fontSize != null || hAlign != null || vAlign != null || wrap != null
                || textOrientation != null || autoIndent != null || autoMarkIncomplete != null;
        }
    }
}
