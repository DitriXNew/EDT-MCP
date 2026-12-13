/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.Objects;

import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.util.EcoreUtil;

import com._1c.g5.v8.dt.mcore.Color;
import com._1c.g5.v8.dt.mcore.ColorRef;
import com._1c.g5.v8.dt.mcore.Font;
import com._1c.g5.v8.dt.mcore.FontRef;
import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.mcore.McorePackage;
import com._1c.g5.v8.dt.mcore.MutableFont;
import com._1c.g5.v8.dt.moxel.Format;
import com._1c.g5.v8.dt.moxel.MoxelFactory;
import com._1c.g5.v8.dt.moxel.SpreadsheetDocument;
import com._1c.g5.v8.dt.moxel.content.CellLine;
import com._1c.g5.v8.dt.moxel.content.ContentFactory;
import com._1c.g5.v8.dt.moxel.content.SpreadsheetLine;
import com.ditrix.edt.mcp.server.utils.SpreadsheetTemplateWriter.BorderPlan;
import com.ditrix.edt.mcp.server.utils.SpreadsheetTemplateWriter.CellPlan;
import com.google.gson.JsonObject;

/**
 * Reuses equivalent spreadsheet styles while preserving unset EMF features.
 *
 * <ul>
 * <li>{@link SpreadsheetDocument#getFonts()} (an {@code EList<mcore.Font>}) and
 * {@link SpreadsheetDocument#getFormats()} (an {@code EList<Format>}) are shared FLYWEIGHT pools; a cell
 * references its formatting only by an {@code int} index ({@link com._1c.g5.v8.dt.moxel.Cell#setFormatIndex(int)}) into the
 * formats pool, and a {@link Format} references its font by an {@code int} index
 * ({@link Format#setFont(int)}) into the fonts pool. This writer INTERNS both: an identical font /
 * format is added to its pool once and reused (dedup), so authoring "bold size-12 centered wrapped" for
 * many cells grows each pool by a single entry.</li>
 * <li>A border is a {@link Format} int ({@code leftBorder} / {@code topBorder} / {@code rightBorder} /
 * {@code bottomBorder}) indexing the {@link SpreadsheetDocument#getLines()} pool of {@link CellLine}
 * ({@code style} + {@code width} + {@code gap}); ONE {@code borderColor} serves all four sides. The back
 * and text colours are {@link Format} ints indexing the {@link SpreadsheetDocument#getColors()} pool of
 * mcore {@link Color} (a {@code ColorDef} RGB, or a {@link ColorRef} to a style / palette / web /
 * windows colour). Both pools are interned like the font and format pools.</li>
 * </ul>
 */
final class SpreadsheetFormatPool
{
    private SpreadsheetFormatPool()
    {
    }

    /**
     * Ensures the formats pool has a neutral entry at index 0 (only on an empty pool). A cell that gets no
     * explicit format keeps the default {@code formatIndex} 0, so index 0 must be a neutral format, never
     * a styled one.
     */
    static void ensureBaseFormat(SpreadsheetDocument document)
    {
        if (document.getFormats().isEmpty())
        {
            document.getFormats().add(MoxelFactory.eINSTANCE.createFormat());
        }
    }

    /**
     * Copies the existing font and applies supplied members through the shared font writer, then interns it.
     */
    static int internFont(SpreadsheetDocument document, Format format, CellPlan plan)
    {
        Font desired = format.isSetFont() ? EcoreUtil.copy(document.getFonts().get(format.getFont()))
            : McoreFactory.eINSTANCE.createFontDef();
        if (!(desired instanceof MutableFont))
        {
            FontRef reference = McoreFactory.eINSTANCE.createFontRef();
            reference.setFont(document.getFonts().get(format.getFont()));
            desired = reference;
        }
        JsonObject members = new JsonObject();
        if (plan.boldPresent)
        {
            members.addProperty(SpreadsheetKeys.KEY_BOLD, plan.bold);
        }
        if (plan.fontSize != null)
        {
            members.addProperty(SpreadsheetKeys.KEY_HEIGHT, plan.fontSize);
        }
        StyleValueBuilder.applyFontMembers(desired, StyleValueBuilder.parseFontMembers(members, false));
        EList<Font> fonts = document.getFonts();
        for (int i = 0; i < fonts.size(); i++)
        {
            if (emfEquals(fonts.get(i), desired))
            {
                return i;
            }
        }
        fonts.add(desired);
        return fonts.size() - 1;
    }

    /**
     * Interns a format into the shared formats pool, returning its index. An identical format already in
     * the pool is reused (dedup); otherwise the given {@link Format} is appended.
     */
    static int internFormat(SpreadsheetDocument document, Format desired)
    {
        EList<Format> formats = document.getFormats();
        for (int i = 0; i < formats.size(); i++)
        {
            if (emfEquals(formats.get(i), desired))
            {
                return i;
            }
        }
        formats.add(desired);
        return formats.size() - 1;
    }

    /**
     * Interns a border line into the document's lines pool. An equal line already pooled is reused -
     * {@link EcoreUtil#equals} is the comparison EDT's own {@code SheetAccessor.getCellLineIndex} makes.
     */
    static int internLine(SpreadsheetDocument document, BorderPlan plan)
    {
        CellLine line = ContentFactory.eINSTANCE.createCellLine();
        line.setStyle(plan.style);
        line.setWidth(plan.width);
        line.setGap(false);
        EList<SpreadsheetLine> lines = document.getLines();
        for (int i = 0; i < lines.size(); i++)
        {
            if (lines.get(i) instanceof CellLine && EcoreUtil.equals(lines.get(i), line))
            {
                return i;
            }
        }
        lines.add(line);
        return lines.size() - 1;
    }

    /** Interns a colour into the document's colours pool (see {@link #sameColor}). */
    static int internColor(SpreadsheetDocument document, Color color)
    {
        EList<Color> colors = document.getColors();
        for (int i = 0; i < colors.size(); i++)
        {
            if (sameColor(colors.get(i), color))
            {
                return i;
            }
        }
        colors.add(color);
        return colors.size() - 1;
    }

    /**
     * Whether two pooled colours are the same colour. A {@link ColorRef} is the same only when it names
     * the same target (the same object, or a proxy of the same URI): a structural compare would follow the
     * reference into the target's RGB and wrongly reuse another style item that happens to hold the same
     * value. Any other colour (an RGB {@code ColorDef}) compares structurally.
     */
    private static boolean sameColor(Color a, Color b)
    {
        if (a.eClass() != b.eClass())
        {
            return false;
        }
        if (a instanceof ColorRef)
        {
            Object targetA = a.eGet(McorePackage.Literals.COLOR_REF__COLOR, false);
            Object targetB = b.eGet(McorePackage.Literals.COLOR_REF__COLOR, false);
            if (targetA == targetB)
            {
                return targetA != null;
            }
            if (targetA instanceof EObject && targetB instanceof EObject
                && (((EObject)targetA).eIsProxy() || ((EObject)targetB).eIsProxy()))
            {
                return Objects.equals(EcoreUtil.getURI((EObject)targetA), EcoreUtil.getURI((EObject)targetB));
            }
            return false;
        }
        return EcoreUtil.equals(a, b);
    }

    /**
     * Structural, {@code eIsSet}-aware equality of two flat EMF objects (a font or a format) used for
     * pool dedup: same {@link EObject#eClass() eClass}, and for every persisted feature the same
     * set-state and, when set, the same value. {@code eIsSet} (not a value compare) is deliberate - a
     * {@link Format#setFont(int) font index} of {@code 0} is a real reference that must NOT be conflated
     * with an unset font (whose default is also {@code 0}), and an extra feature set on a pre-existing
     * (designer-authored) pool entry makes it correctly UNequal to a freshly-built one.
     */
    private static boolean emfEquals(EObject a, EObject b)
    {
        if (a == b)
        {
            return true;
        }
        if (a == null || b == null || a.eClass() != b.eClass())
        {
            return false;
        }
        for (EStructuralFeature feature : a.eClass().getEAllStructuralFeatures())
        {
            if (feature.isDerived() || feature.isTransient())
            {
                continue;
            }
            if (!sameFeature(a, b, feature))
            {
                return false;
            }
        }
        return true;
    }

    private static boolean sameFeature(EObject a, EObject b, EStructuralFeature feature)
    {
        boolean set = a.eIsSet(feature);
        return set == b.eIsSet(feature) && (!set || Objects.equals(a.eGet(feature), b.eGet(feature)));
    }
}
