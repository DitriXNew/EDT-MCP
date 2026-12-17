/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

import com._1c.g5.v8.dt.moxel.Cell;
import com._1c.g5.v8.dt.moxel.Rect;
import com._1c.g5.v8.dt.moxel.Row;
import com._1c.g5.v8.dt.moxel.SpreadsheetDocument;
import com._1c.g5.v8.dt.moxel.content.ContentFactory;
import com._1c.g5.v8.dt.moxel.content.LocalString;
import com.ditrix.edt.mcp.server.utils.SpreadsheetTemplateWriter.CellPlan;
import com.ditrix.edt.mcp.server.utils.SpreadsheetTemplateWriter.Plan;
import com.google.gson.JsonElement;

/**
 * Validates value patches and applies cell content in the document languages.
 *
 * <p>A cell holds literal text as a {@link LocalString} ({@link Cell#setText(LocalString)}, keyed by
 * language code) OR a report parameter name ({@link Cell#setParameter(String)}); a parameter cell is
 * additionally marked by its format's {@link com._1c.g5.v8.dt.moxel.content.FillType#PARAMETER} fill (this is what makes EDT render and
 * substitute the parameter rather than show empty text).</p>
 */
final class SpreadsheetCellWriter
{
    private SpreadsheetCellWriter()
    {
    }

    /**
     * Language key for a cell's text {@link LocalString}. The v1 {@code template} payload carries no
     * per-cell language, so text is stored under the platform's language-neutral key {@code "#"}
     * ({@code SheetFactory.DEFAULT_LANGUAGE}). The moxel text reader ({@code SheetAccessor.getString})
     * resolves a cell string as {@code content.get(currentLanguage)}, then falls back to
     * {@code content.get("#")} and only then to the empty string - so a neutral {@code "#"} entry renders
     * for EVERY viewing language, whereas text stored under the empty key {@code ""} is never read (the
     * cell would flush to the {@code .mxlx} yet show blank in the editor and in a screenshot render).
     */
    private static final String NEUTRAL_LANGUAGE_KEY = "#"; //$NON-NLS-1$

    static String validatePlan(SpreadsheetDocument document, Plan plan, TextLanguages textLanguages,
        Function<JsonElement, MetadataTypeBuilder.Result> types)
    {
        for (CellPlan cell : plan.cells)
        {
            String valueError = cell.values.validateLanguages(textLanguages.codes);
            if (valueError == null) valueError = cell.values.buildType(types);
            if (valueError != null)
                return valueError;
        }
        // The area names are checked against the document before anything changes, so a refused
        // removal / rename leaves the document untouched like every other refusal.
        String areaError = SpreadsheetAreas.areaNamesError(document, plan);
        if (areaError != null) return areaError;
        String sizeError = SpreadsheetMerges.unmergeSizeError(document, plan);
        return sizeError != null ? sizeError : valueCellsError(document, plan);
    }

    /** Validate against the layout after removals and additions, before mutating any part of the plan. */
    private static String valueCellsError(SpreadsheetDocument document, Plan plan)
    {
        List<Rect> ranges = SpreadsheetMerges.plannedMerges(document, plan);
        for (CellPlan cell : plan.cells)
        {
            if (!cell.values.present() && !cell.replace) continue;
            var anchor = SpreadsheetCellValues.anchor(ranges, cell.row, cell.col);
            if (anchor.row() != cell.row || anchor.col() != cell.col)
                return cell.values.where + " at row " + cell.row + ", col " + cell.col //$NON-NLS-1$ //$NON-NLS-2$
                    + " is covered by a merge; use its anchor at row " + anchor.row() + ", col " + anchor.col() //$NON-NLS-1$ //$NON-NLS-2$
                    + " for containsValue, valueType, format, protection or replace:true, or unmerge it first."; //$NON-NLS-1$
        }
        return null;
    }

    // ---- model mutation (typed moxel API) -----------------------------------------------------

    /**
     * Writes one cell: creates-or-reuses the {@link Cell} at its sparse {@code (row, col)} index, sets
     * its literal text (as a {@link LocalString} keyed by the language code) or its parameter name, and
     * points its {@code formatIndex} at an interned {@link com._1c.g5.v8.dt.moxel.Format} carrying the font / alignment / wrap /
     * fill. A parameter cell is marked with {@link com._1c.g5.v8.dt.moxel.content.FillType#PARAMETER} on its format (what makes EDT
     * substitute the parameter instead of rendering empty text).
     */
    static void applyCell(SpreadsheetDocument document, CellPlan plan, TextLanguages textLanguages)
    {
        Row row = SpreadsheetGrid.getOrCreateRow(document, plan.row);
        boolean mergeExisting = !plan.replace && row.getCells().containsKey(Integer.valueOf(plan.col));
        Cell cell = SpreadsheetGrid.getOrCreateCell(row, plan.col);

        if (plan.replace)
        {
            cell.setText(null);
            cell.setParameter(null);
            cell.setFormatIndex(0);
        }

        applyCellContent(cell, plan, textLanguages);
        SpreadsheetCellFormat.applyCellFormat(document, cell, plan, mergeExisting, textLanguages.active);
    }

    record TextLanguages(Set<String> codes, String active) { }

    static TextLanguages textLanguages(SpreadsheetDocument document, List<String> projectCodes)
    {
        var settings = document.getLanguageSettings();
        Set<String> codes = new LinkedHashSet<>();
        projectCodes.forEach(code -> addTextLanguage(codes, code));
        if (codes.isEmpty() && settings != null)
        {
            addTextLanguage(codes, settings.getDefaultLanguage());
            settings.getLanguages().forEach(language -> addTextLanguage(codes, language.getLanguageId()));
            addTextLanguage(codes, settings.getCurrentLanguage());
        }
        String current = settings == null ? null : settings.getCurrentLanguage();
        String selected;
        if (codes.contains(current))
        {
            selected = current;
        }
        else
        {
            selected = codes.isEmpty() ? null : codes.iterator().next();
        }
        return new TextLanguages(codes, selected);
    }

    private static void addTextLanguage(Set<String> codes, String code)
    {
        if (code != null && !code.isBlank() && !NEUTRAL_LANGUAGE_KEY.equals(code))
        {
            codes.add(code);
        }
    }

    /**
     * Sets the parameter or literal text. Empty strings clear the named content; omitted keys keep it.
     */
    private static void applyCellContent(Cell cell, CellPlan plan, TextLanguages languages)
    {
        if (plan.parameterPresent)
        {
            cell.setParameter(plan.parameter);
            if (plan.parameter != null)
            {
                cell.setText(null);
            }
        }
        if (plan.textPresent)
        {
            LocalString text = null;
            if (plan.text != null)
            {
                text = localizedText(cell.getText(), plan.text, languages);
                cell.setParameter(null);
            }
            cell.setText(text);
        }
    }

    /**
     * EDT can display '#'-only text but 1C needs the session's concrete language key. Fill absent
     * languages and update previous scalar copies (matching the old neutral text). On a patch keep
     * distinct translations outside the active language; replace has already cleared the old text.
     */
    private static LocalString localizedText(LocalString text, String value, TextLanguages languages)
    {
        LocalString result = text == null ? ContentFactory.eINSTANCE.createLocalString() : text;
        var content = result.getContent();
        String previous = content.get(NEUTRAL_LANGUAGE_KEY);
        content.put(NEUTRAL_LANGUAGE_KEY, value);
        for (String code : languages.codes)
        {
            String translation = content.get(code);
            if (code.equals(languages.active) || translation == null || translation.isEmpty()
                || translation.equals(previous))
            {
                content.put(code, value);
            }
        }
        return result;
    }
}
