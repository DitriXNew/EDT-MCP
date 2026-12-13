/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;

import com._1c.g5.v8.dt.mcore.Color;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.moxel.SpreadsheetDocument;
import com._1c.g5.v8.dt.moxel.content.CellLineStyle;
import com._1c.g5.v8.dt.moxel.content.HorizontalAlignment;
import com._1c.g5.v8.dt.moxel.content.TextPlacement;
import com._1c.g5.v8.dt.moxel.content.VerticalAlignment;
import com._1c.g5.v8.dt.platform.IEObjectProvider;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.SpreadsheetCellWriter.TextLanguages;
import com.ditrix.edt.mcp.server.utils.SpreadsheetStyleParser.CellStyleResult;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * Authors the CONTENT of a 1C SpreadsheetDocument ("moxel") print-form template - the model behind a
 * {@code .mxlx} resource - from the structured {@code template} JSON a client passes to
 * {@code modify_metadata}. The writer is a pure, typed EMF transformation: it takes an already-resolved
 * {@link SpreadsheetDocument} (reached by the caller inside a BM boundary from
 * {@code BasicTemplate.getTemplate()}) and applies a parsed spec of cells / merges / named areas /
 * column widths / row heights with the TYPED moxel API ({@link com._1c.g5.v8.dt.moxel.MoxelFactory} / {@link com._1c.g5.v8.dt.moxel.content.ContentFactory} /
 * {@link com._1c.g5.v8.dt.mcore.McoreFactory}) - never reflective {@code eSet}, never opening a transaction or force-exporting
 * (the caller owns both).
 *
 * <p>Removal mirrors EDT's template editor. Unmerge ({@code MergeAndUnmergeOperation}) drops every
 * {@code merges} entry touching the range and hands each freed cell the merged cell's format with only the
 * outer borders ({@code MoxelUtil.prepareRectForRemoveMerge}). Deleting a named area removes its
 * {@link SpreadsheetDocument#getNamedItems()} key ({@code SheetAccessor.removeName}); renaming re-keys the
 * same area, the name checked by EDT's own {@link com._1c.g5.v8.dt.moxel.validation.NameValidationHelper#isCorrectName}.</p>
 *
 * <p>The whole spec is PARSED + VALIDATED up front ({@link #parse(JsonObject)}) - required indices,
 * mutually-exclusive text/parameter, and every alignment / wrap enum resolved by literal name
 * (case-insensitive, with an actionable error naming the valid tokens) - so a malformed spec fails
 * before ANY model mutation. Parsing is pure (no EMF factory, no model) and separately unit-testable;
 * only {@link #apply(SpreadsheetDocument, JsonObject)} touches the model. A rejected spec leaves the
 * document untouched and reports a ready {@link ToolResult#error} JSON string (which the calling tool
 * returns verbatim, rolling its write transaction back).</p>
 */
public final class SpreadsheetTemplateWriter
{
    private SpreadsheetTemplateWriter()
    {
        // Utility class
    }

    // ---- result -------------------------------------------------------------------------------

    /**
     * The outcome of applying a {@code template} spec: either an actionable {@link ToolResult#error} JSON
     * string in {@link #error} (an up-front validation failure - nothing was mutated) or the counts of what
     * was applied.
     * Exactly one of {@code error} / the counts is meaningful; check {@link #hasError()} first.
     */
    public static final class Result
    {
        /** Non-null when the spec was rejected up front (nothing mutated): a ready ToolResult.error JSON. */
        public final String error;
        /** Number of cells written (created, merged or replaced). */
        public final int cells;
        /** Number of merges added. */
        public final int merges;
        /** Number of named areas added. */
        public final int areas;
        /** Number of column widths applied. */
        public final int columnWidths;
        /** Number of row heights applied. */
        public final int rowHeights;
        /** Number of existing merges the {@code unmerges} ranges removed. */
        public final int unmerges;
        /** Number of named areas removed. */
        public final int removedAreas;
        /** Number of named areas renamed. */
        public final int renamedAreas;

        private Result(String error, Plan plan, int unmerges)
        {
            this.error = error;
            this.cells = plan == null ? 0 : plan.cells.size();
            this.merges = plan == null ? 0 : plan.merges.size();
            this.areas = plan == null ? 0 : plan.areas.size();
            this.columnWidths = plan == null ? 0 : plan.columnWidths.size();
            this.rowHeights = plan == null ? 0 : plan.rowHeights.size();
            this.unmerges = unmerges;
            this.removedAreas = plan == null ? 0 : plan.removeAreas.size();
            this.renamedAreas = plan == null ? 0 : plan.renameAreas.size();
        }

        static Result failed(String error)
        {
            return new Result(error, null, 0);
        }

        static Result ok(Plan plan, int unmerges)
        {
            return new Result(null, plan, unmerges);
        }

        public boolean hasError()
        {
            return error != null;
        }
    }

    // ---- entry point --------------------------------------------------------------------------

    /**
     * Applies a parsed {@code template} spec to the given SpreadsheetDocument. Validates the whole spec
     * up front (so a malformed entry mutates nothing), then writes cells / merges / named areas / column
     * widths / row heights with the typed moxel API, interning fonts and formats into the document's
     * shared pools. Does NOT open a transaction and does NOT force-export - the caller
     * ({@code ModifyMetadataTool}) reaches the document inside its own BM write boundary and drains it to
     * the {@code .mxlx} after this returns.
     *
     * @param document the template's SpreadsheetDocument content (must not be {@code null})
     * @param spec the {@code template} payload (see the class javadoc for the shape)
     * @return a {@link Result} - check {@link Result#hasError()} first; {@link Result#error} is a ready
     *         {@link ToolResult#error} JSON string the caller returns verbatim
     */
    public static Result apply(SpreadsheetDocument document, JsonObject spec)
    {
        return apply(document, spec, null);
    }

    /**
     * Applies a {@code template} spec, refusing the members the project's 1C runtime version cannot
     * persist. The moxel serializer writes {@code autoWidthCalculation} / {@code widthWeightFactor} only
     * for a project on 8.3.10 or later, so on an older one they would be accepted, mutated into the model
     * and then silently dropped on export.
     *
     * @param document the template's SpreadsheetDocument content (must not be {@code null})
     * @param spec the {@code template} payload (see the class javadoc for the shape)
     * @param projectVersion the project's 1C runtime version ({@code IV8Project.getVersion()}), or
     *            {@code null} to skip the version check
     * @return a {@link Result} - check {@link Result#hasError()} first
     */
    public static Result apply(SpreadsheetDocument document, JsonObject spec, Version projectVersion)
    {
        // The catalogue is looked up only when a colour is given: a payload without one never touches it.
        return apply(document, spec, projectVersion,
            raw -> AppearanceValueBuilder.buildColor(raw, null, AppearanceValueBuilder.colorCatalogue(projectVersion)));
    }

    /**
     * Builds a cell colour ({@code borderColor} / {@code backColor} / {@code textColor}) from its
     * {@code {color: ...}}-wrapped JSON, in the grammar of a form item's colour. The caller owning the
     * write transaction supplies one that also resolves (and binds) the configuration's style / palette
     * items; {@link SpreadsheetTemplateWriter#apply(SpreadsheetDocument, JsonObject, Version)} resolves
     * platform colours only.
     */
    @FunctionalInterface
    public interface ColorBuilder
    {
        /**
         * @param wrapped the colour as {@code {color: <value>}}
         * @return the built colour, a clear ({@code 'auto'}) or an actionable error
         */
        AppearanceValueBuilder.Result build(JsonElement wrapped);
    }

    /**
     * The colour builder for a template of a project. EDT's spreadsheet reader resolves a stored
     * {@code Style.<Name>} / {@code Palette.<Name>} to the PLATFORM colour first and only then to the
     * configuration's item ({@code MoxelUtil.getRegistryColor}), the reverse of the form designer. The
     * reference is built in that same order, so the colour a cell shows does not change when the template
     * is read back.
     *
     * @param configuration supplies the configuration read in the caller's write transaction, or
     *            {@code null} for one that offers platform colours only (an external-objects project)
     * @param projectVersion the project's 1C runtime version (selects the platform colour catalogue)
     * @return the builder
     */
    public static ColorBuilder projectColors(Supplier<Configuration> configuration, Version projectVersion)
    {
        return wrapped -> {
            IEObjectProvider catalogue = AppearanceValueBuilder.colorCatalogue(projectVersion);
            AppearanceValueBuilder.Result platform = AppearanceValueBuilder.buildColor(wrapped, null, catalogue);
            Configuration own = platform.lookupStatus != PlatformCatalogue.Status.NOT_FOUND || configuration == null
                ? null : configuration.get();
            return own == null ? platform : AppearanceValueBuilder.buildColor(wrapped, own, catalogue);
        };
    }

    /**
     * Applies a {@code template} spec with the given colour builder (see {@link ColorBuilder}).
     *
     * @param document the template's SpreadsheetDocument content (must not be {@code null})
     * @param spec the {@code template} payload (see the class javadoc for the shape)
     * @param projectVersion the project's 1C runtime version, or {@code null} to skip the version check
     * @param colors builds a cell colour; must not be {@code null}
     * @return a {@link Result} - check {@link Result#hasError()} first
     */
    public static Result apply(SpreadsheetDocument document, JsonObject spec, Version projectVersion,
        ColorBuilder colors)
    {
        return apply(document, spec, projectVersion, colors, List.of());
    }

    /**
     * Applies the spec with the project's effective language codes (default first). If not available,
     * use the spreadsheet's own recorded language settings and retain the neutral fallback.
     *
     * @param document spreadsheet to edit inside the caller's write boundary
     * @param spec template payload
     * @param projectVersion project's runtime version
     * @param colors cell colour resolver
     * @param languageCodes project language codes (may be empty)
     * @return changes applied, or the validation error
     */
    public static Result apply(SpreadsheetDocument document, JsonObject spec, Version projectVersion,
        ColorBuilder colors, List<String> languageCodes)
    {
        return apply(document, spec, projectVersion, colors, languageCodes,
            value -> MetadataTypeBuilder.build(value, null, null, projectVersion, false,
                MetadataTypeBuilder.TypeTarget.SPREADSHEET_CELL));
    }

    /** The type builder is supplied by tests or by the caller's platform version. */
    public static Result apply(SpreadsheetDocument document, JsonObject spec, Version projectVersion,
        ColorBuilder colors, List<String> languageCodes, Function<JsonElement, MetadataTypeBuilder.Result> types)
    {
        if (document == null)
        {
            return Result.failed(ToolResult.error(
                "The template has no SpreadsheetDocument content to write to.").toJson()); //$NON-NLS-1$
        }
        ParseResult parsed = parse(spec, projectVersion, colors);
        if (parsed.error != null)
        {
            return Result.failed(ToolResult.error(parsed.error).toJson());
        }
        Plan plan = parsed.plan;
        TextLanguages textLanguages = SpreadsheetCellWriter.textLanguages(document, languageCodes);
        String error = SpreadsheetCellWriter.validatePlan(document, plan, textLanguages, types);
        if (error != null)
        {
            return Result.failed(ToolResult.error(error).toJson());
        }

        // Reserve a neutral format at index 0 on an empty pool: a cell's formatIndex defaults to 0, so a
        // styled format must never be interned at index 0 (it would silently style every un-formatted
        // cell). Only acts on an empty pool, so it never shifts existing formatIndex references.
        SpreadsheetFormatPool.ensureBaseFormat(document);
        int unmerged = SpreadsheetMerges.removeMerges(document, plan);
        SpreadsheetAreas.removeAndRename(document, plan);

        for (CellPlan cell : plan.cells)
        {
            SpreadsheetCellWriter.applyCell(document, cell, textLanguages);
        }
        for (MergePlan merge : plan.merges)
        {
            SpreadsheetMerges.applyMerge(document, merge);
        }
        for (AreaPlan area : plan.areas)
        {
            SpreadsheetAreas.applyArea(document, area);
        }
        for (ColumnWidthPlan columnWidth : plan.columnWidths)
        {
            SpreadsheetGrid.applyColumnWidth(document, columnWidth);
        }
        for (RowHeightPlan rowHeight : plan.rowHeights)
        {
            SpreadsheetGrid.applyRowHeight(document, rowHeight);
        }
        SpreadsheetGrid.applyGridExtent(document, plan);

        return Result.ok(plan, unmerged);
    }

    // ---- parsing / validation (pure, no model) ------------------------------------------------

    /**
     * Parses + validates a {@code template} spec into a {@link Plan} of resolved entries, or a ready
     * error message. Pure: touches no EMF factory and no model, so it is independently unit-testable. Every
     * alignment / wrap token is resolved to its enum literal here (a bad token fails the parse); required
     * indices and mutually-exclusive text/parameter are enforced here too.
     *
     * @param spec the {@code template} payload
     * @return a {@link ParseResult} - its {@link ParseResult#error} is non-null on invalid input
     */
    static ParseResult parse(JsonObject spec)
    {
        return parse(spec, null);
    }

    /**
     * Parses + validates a {@code template} spec, additionally refusing the column-sizing members a
     * project older than 8.3.10 cannot persist.
     *
     * @param spec the {@code template} payload
     * @param projectVersion the project's 1C runtime version, or {@code null} to skip the version check
     * @return a {@link ParseResult} - its {@link ParseResult#error} is non-null on invalid input
     */
    static ParseResult parse(JsonObject spec, Version projectVersion)
    {
        return parse(spec, projectVersion, raw -> AppearanceValueBuilder.buildColor(raw, null, null));
    }

    /**
     * Parses + validates a {@code template} spec, building each cell colour with {@code colors}. Touches
     * no model: a colour is built detached (a named one is only looked up).
     *
     * @param spec the {@code template} payload
     * @param projectVersion the project's 1C runtime version, or {@code null} to skip the version check
     * @param colors builds a cell colour
     * @return a {@link ParseResult} - its {@link ParseResult#error} is non-null on invalid input
     */
    static ParseResult parse(JsonObject spec, Version projectVersion, ColorBuilder colors)
    {
        if (spec == null)
        {
            return ParseResult.failed("A 'template' payload is required, e.g. {cells:[{row:0,col:0," //$NON-NLS-1$
                + "text:'Total'}]}."); //$NON-NLS-1$
        }
        Plan plan = new Plan();

        String error = SpreadsheetRegionParser.parseRemovals(spec, plan);
        if (error == null)
        {
            error = SpreadsheetCellParser.parseCells(spec, plan, colors);
        }
        if (error == null)
        {
            error = SpreadsheetRegionParser.parseMerges(spec, plan);
        }
        if (error == null)
        {
            error = SpreadsheetAreaParser.parseAreas(spec, plan);
        }
        if (error == null)
        {
            error = SpreadsheetSizeParser.parseColumnWidths(spec, plan, projectVersion);
        }
        if (error == null)
        {
            error = SpreadsheetSizeParser.parseRowHeights(spec, plan);
        }
        if (error != null)
        {
            return ParseResult.failed(error);
        }
        if (plan.isEmpty())
        {
            return ParseResult.failed("The 'template' payload is empty: provide at least one of 'cells', " //$NON-NLS-1$
                + "'merges', 'areas', 'columnWidths', 'rowHeights', 'unmerges', 'removeAreas' or " //$NON-NLS-1$
                + "'renameAreas', e.g. {cells:[{row:0,col:0,text:'Total'}]}."); //$NON-NLS-1$
        }
        return ParseResult.ok(plan);
    }

    // ---- parsed spec (pure data) --------------------------------------------------------------

    /** A parsed {@link Plan} OR a ready error message from up-front validation. */
    static final class ParseResult
    {
        final Plan plan;
        final String error;

        private ParseResult(Plan plan, String error)
        {
            this.plan = plan;
            this.error = error;
        }

        static ParseResult ok(Plan plan)
        {
            return new ParseResult(plan, null);
        }

        static ParseResult failed(String error)
        {
            return new ParseResult(null, error);
        }
    }

    /** The validated, resolved spec ready to apply to a SpreadsheetDocument. */
    static final class Plan
    {
        final List<CellPlan> cells = new ArrayList<>();
        final List<MergePlan> merges = new ArrayList<>();
        final List<AreaPlan> areas = new ArrayList<>();
        final List<ColumnWidthPlan> columnWidths = new ArrayList<>();
        final List<RowHeightPlan> rowHeights = new ArrayList<>();
        /** Ranges whose touching merges are removed (inclusive corners). */
        final List<MergePlan> unmerges = new ArrayList<>();
        /** Area names to remove. */
        final List<String> removeAreas = new ArrayList<>();
        /** Area renames as {@code {name, newName}}. */
        final List<String[]> renameAreas = new ArrayList<>();

        boolean isEmpty()
        {
            return cells.isEmpty() && merges.isEmpty() && areas.isEmpty() && columnWidths.isEmpty()
                && rowHeights.isEmpty() && unmerges.isEmpty() && removeAreas.isEmpty() && renameAreas.isEmpty();
        }
    }

    /** One validated border line: a {@link CellLineStyle} and its width (0 only for {@code None}). */
    static final class BorderPlan
    {
        final CellLineStyle style;
        final int width;

        BorderPlan(CellLineStyle style, int width)
        {
            this.style = style;
            this.width = width;
        }
    }

    /** A cell's validated border lines, left / top / right / bottom; a {@code null} side is untouched. */
    static final class BordersPlan
    {
        final BorderPlan[] sides = new BorderPlan[SpreadsheetKeys.BORDER_SIDES.length];
    }

    /** A validated cell colour: the detached {@link Color} to pool, or {@code null} to unset ('auto'). */
    static final class ColorPlan
    {
        final Color color;

        ColorPlan(Color color)
        {
            this.color = color;
        }
    }

    /**
     * A validated cell patch. Presence distinguishes explicit empty/false values from omitted members.
     */
    static final class CellPlan
    {
        final int row;
        final int col;
        final boolean replace;
        final boolean textPresent;
        final boolean parameterPresent;
        final boolean boldPresent;
        final boolean wrapPresent;
        final String text;
        final String parameter;
        final boolean bold;
        final Integer fontSize;
        final HorizontalAlignment hAlign;
        final VerticalAlignment vAlign;
        final TextPlacement textPlacement;
        /** Rotation in TENTHS of a degree ({@link com._1c.g5.v8.dt.moxel.Format#setTextOrientation(int)}), or {@code null}. */
        final Integer textOrientation;
        final Integer autoIndent;
        final Boolean autoMarkIncomplete;
        /** The border lines to set, or {@code null} when {@code borders} was omitted. */
        BordersPlan borders;
        SpreadsheetCellValues.Patch values;
        /** {@code borderColor}, {@code backColor}, {@code textColor} - {@code null} when omitted. */
        final ColorPlan[] colors = new ColorPlan[SpreadsheetKeys.COLOR_KEYS.length];

        boolean hasChanges(CellStyleResult style)
        {
            if (replace || textPresent || parameterPresent || boldPresent || wrapPresent || style.hasAnyStyle())
            {
                return true;
            }
            return values.present() || borders != null || Arrays.stream(colors).anyMatch(java.util.Objects::nonNull);
        }

        CellPlan(int row, int col, String text, String parameter, CellStyleResult style, JsonObject entry)
        {
            this.row = row;
            this.col = col;
            this.replace = Boolean.TRUE.equals(SpreadsheetOptionalMembers.boolMember(entry, SpreadsheetKeys.KEY_REPLACE));
            this.textPresent = SpreadsheetJson.has(entry, SpreadsheetKeys.KEY_TEXT);
            this.parameterPresent = SpreadsheetJson.has(entry, SpreadsheetKeys.KEY_PARAMETER);
            this.boldPresent = SpreadsheetJson.has(entry, SpreadsheetKeys.KEY_BOLD);
            this.wrapPresent = SpreadsheetJson.has(entry, SpreadsheetKeys.KEY_WRAP);
            this.text = text;
            this.parameter = parameter;
            this.bold = style.bold;
            this.fontSize = style.fontSize;
            this.hAlign = style.hAlign;
            this.vAlign = style.vAlign;
            this.textPlacement = style.wrap;
            this.textOrientation = style.textOrientation;
            this.autoIndent = style.autoIndent;
            this.autoMarkIncomplete = style.autoMarkIncomplete;
        }
    }

    /** A validated merged region (inclusive corners). */
    static final class MergePlan
    {
        final int fromRow;
        final int fromCol;
        final int toRow;
        final int toCol;

        MergePlan(int fromRow, int fromCol, int toRow, int toCol)
        {
            this.fromRow = fromRow;
            this.fromCol = fromCol;
            this.toRow = toRow;
            this.toCol = toCol;
        }
    }

    /** A validated named area (a name + inclusive corners). */
    enum AreaType
    {
        ROWS("Rows"), COLUMNS("Columns"), RECTANGLE("Rectangle"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        final String token;

        AreaType(String token)
        {
            this.token = token;
        }

        static AreaType fromToken(String token)
        {
            for (AreaType type : values())
            {
                if (type.token.equalsIgnoreCase(token))
                {
                    return type;
                }
            }
            return null;
        }
    }

    static final class AreaPlan
    {
        final String name;
        final AreaType type;
        final int fromRow;
        final int fromCol;
        final int toRow;
        final int toCol;

        AreaPlan(String name, AreaType type, int fromRow, int fromCol, int toRow, int toCol)
        {
            this.name = name;
            this.type = type;
            this.fromRow = fromRow;
            this.fromCol = fromCol;
            this.toRow = toRow;
            this.toCol = toCol;
        }
    }

    /** A validated column sizing entry; each member is {@code null} when its key was omitted. */
    static final class ColumnWidthPlan
    {
        final int col;
        final Integer width;
        final Boolean autoWidthCalculation;
        final Integer widthWeightFactor;

        ColumnWidthPlan(int col, Integer width, Boolean autoWidthCalculation, Integer widthWeightFactor)
        {
            this.col = col;
            this.width = width;
            this.autoWidthCalculation = autoWidthCalculation;
            this.widthWeightFactor = widthWeightFactor;
        }
    }

    /** A validated row height. */
    static final class RowHeightPlan
    {
        final int row;
        final int height;

        RowHeightPlan(int row, int height)
        {
            this.row = row;
            this.height = height;
        }
    }

}
