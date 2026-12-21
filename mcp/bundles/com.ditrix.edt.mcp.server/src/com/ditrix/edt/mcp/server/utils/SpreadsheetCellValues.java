/** Copyright (c) 2026 DitriX */
package com.ditrix.edt.mcp.server.utils;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import org.eclipse.emf.ecore.util.EcoreUtil;

import com._1c.g5.v8.dt.mcore.TypeDescription;
import com._1c.g5.v8.dt.mcore.util.McoreUtil;
import com._1c.g5.v8.dt.moxel.Cell;
import com._1c.g5.v8.dt.moxel.Format;
import com._1c.g5.v8.dt.moxel.Rect;
import com._1c.g5.v8.dt.moxel.SpreadsheetDocument;
import com._1c.g5.v8.dt.moxel.content.ContentFactory;
import com._1c.g5.v8.dt.moxel.content.LocalString;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Declarative cell values. All model access belongs to the caller's BM boundary. */
public final class SpreadsheetCellValues
{
    private static final String CONTAINS_VALUE = "containsValue"; //$NON-NLS-1$
    private static final String VALUE_TYPE = "valueType"; //$NON-NLS-1$
    private static final String FORMAT = "format"; //$NON-NLS-1$
    private static final String PROTECTION = "protection"; //$NON-NLS-1$
    private static final String TYPES = "types"; //$NON-NLS-1$

    private SpreadsheetCellValues() { }

    static Patch parse(JsonObject entry, String where)
    {
        Boolean contains = bool(entry, CONTAINS_VALUE, where);
        Boolean protection = bool(entry, PROTECTION, where);
        JsonElement type = value(entry, VALUE_TYPE);
        if (type != null && type.isJsonObject() && type.getAsJsonObject().has(TYPES)
            && type.getAsJsonObject().get(TYPES).isJsonArray()
            && type.getAsJsonObject().getAsJsonArray(TYPES).size() > 4)
            throw Refusals.argument(where + ".valueType: use at most four primitive types."); //$NON-NLS-1$
        JsonElement raw = value(entry, FORMAT);
        Map<String, String> formats = null;
        String scalar = null;
        if (raw != null)
        {
            if (raw.isJsonPrimitive() && raw.getAsJsonPrimitive().isString())
                scalar = raw.getAsString();
            else if (raw.isJsonObject() && raw.getAsJsonObject().size() <= 8)
                formats = formatMap(raw.getAsJsonObject(), where);
            else
                throw Refusals.argument(where + ".format: use a string or a language-code map (up to 8 languages)."); //$NON-NLS-1$
            checkFormatLengths(scalar, formats, where);
        }
        return new Patch(where, contains, protection, type, scalar, formats);
    }

    private static Map<String, String> formatMap(JsonObject raw, String where)
    {
        Map<String, String> formats = new LinkedHashMap<>();
        for (var member : raw.entrySet())
        {
            if (member.getKey().isBlank() || member.getKey().length() > 32
                || !member.getValue().isJsonPrimitive()
                || !member.getValue().getAsJsonPrimitive().isString())
                throw Refusals.argument(where + ".format: use a language-code map of strings or a string."); //$NON-NLS-1$
            formats.put(member.getKey(), member.getValue().getAsString());
        }
        return formats;
    }

    private static void checkFormatLengths(String scalar, Map<String, String> formats, String where)
    {
        if (scalar != null && scalar.length() > 2048
            || formats != null && formats.values().stream().anyMatch(text -> text.length() > 2048))
            throw Refusals.argument(where + ".format: each format string must be at most 2048 characters."); //$NON-NLS-1$
    }

    private static JsonElement value(JsonObject entry, String key)
    {
        JsonElement value = entry.get(key);
        return value == null || value.isJsonNull() ? null : value;
    }

    private static Boolean bool(JsonObject entry, String key, String where)
    {
        JsonElement raw = value(entry, key);
        if (raw == null) return null; // NOSONAR tri-state: null = flag not given, leave the cell unchanged
        if (!raw.isJsonPrimitive() || !raw.getAsJsonPrimitive().isBoolean())
            throw Refusals.argument(where + "." + key + " '" + raw + "' must be a boolean; use true or false."); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        return raw.getAsBoolean();
    }

    static final class Patch
    {
        final String where;
        final Boolean contains;
        final Boolean protection;
        final JsonElement typeSpec;
        final String scalar;
        final Map<String, String> formats;
        TypeDescription type;

        Patch(String where, Boolean contains, Boolean protection, JsonElement typeSpec,
            String scalar, Map<String, String> formats)
        {
            this.where = where;
            this.contains = contains;
            this.protection = protection;
            this.typeSpec = typeSpec;
            this.scalar = scalar;
            this.formats = formats;
        }

        boolean present()
        {
            return contains != null || protection != null || typeSpec != null || scalar != null || formats != null;
        }

        String buildType(Function<JsonElement, MetadataTypeBuilder.Result> builder)
        {
            if (typeSpec == null) return null;
            MetadataTypeBuilder.Result built = builder.apply(typeSpec);
            if (built.error != null) return where + ".valueType: " + built.error; //$NON-NLS-1$
            type = built.typeDescription;
            return null;
        }

        String validateLanguages(Set<String> codes)
        {
            if (formats != null)
            {
                for (String language : formats.keySet())
                    if (!"#".equals(language) && !codes.contains(language)) //$NON-NLS-1$
                        return where + ".format: unknown language code '" + language //$NON-NLS-1$
                            + "'; use a configured language code or '#'."; //$NON-NLS-1$
            }
            return null;
        }

        void apply(Format format, String language, Format inherited)
        {
            if (contains != null) format.setContainsValue(contains);
            if (protection != null) format.setProtection(protection);
            if (type != null) format.setValueType(EcoreUtil.copy(type));
            if (scalar != null || formats != null) applyDataFormat(format, language, inherited);
        }

        private void applyDataFormat(Format format, String language, Format inherited)
        {
            LocalString text = format.getDataFormat();
            if (text == null && inherited != null && inherited.getDataFormat() != null)
                text = EcoreUtil.copy(inherited.getDataFormat());
            if (text == null) text = ContentFactory.eINSTANCE.createLocalString();
            if (formats != null) text.getContent().putAll(formats);
            else
            {
                text.getContent().put(language == null || language.isBlank() ? "#" : language, scalar); //$NON-NLS-1$
            }
            format.setDataFormat(text);
        }
    }

    record Address(int row, int col) { }

    /** Normalized rectangle and first-merge ownership, shared by the reader and write guard. */
    static Address anchor(Iterable<Rect> ranges, int row, int col)
    {
        for (Rect range : ranges)
        {
            if (range == null) continue;
            long top = Math.min(range.getY(), (long)range.getY() + range.getHeight());
            long left = Math.min(range.getX(), (long)range.getX() + range.getWidth());
            long bottom = Math.max(range.getY(), (long)range.getY() + range.getHeight());
            long right = Math.max(range.getX(), (long)range.getX() + range.getWidth());
            if (top >= 0 && left >= 0 && top <= row && row <= bottom && left <= col && col <= right)
                return new Address((int)top, (int)left);
        }
        return new Address(row, col);
    }

    /** Native precedence: document, column, row, cell. No cells or formats are materialized. */
    static Format effective(SpreadsheetDocument document, int rowIndex, int colIndex, Cell cell)
    {
        Format result = com._1c.g5.v8.dt.moxel.MoxelFactory.eINSTANCE.createFormat();
        overlay(result, at(document, document.getDefaultFormatIndex()));
        var row = document.getRows().get(Integer.valueOf(rowIndex));
        var columns = row != null && row.getColumns() != null ? row.getColumns() : document.getColumns();
        var column = columns == null ? null : columns.getColumns().get(Integer.valueOf(colIndex));
        if (column != null) overlay(result, at(document, column.getFormatIndex()));
        if (row != null) overlay(result, at(document, row.getFormatIndex()));
        if (cell != null) overlay(result, at(document, cell.getFormatIndex()));
        return result;
    }

    static Format at(SpreadsheetDocument document, int index)
    {
        return index < 0 || index >= document.getFormats().size() ? null : document.getFormats().get(index);
    }

    private static void overlay(Format result, Format source)
    {
        if (source == null) return;
        if (source.isSetContainsValue()) result.setContainsValue(source.isContainsValue());
        if (source.isSetProtection()) result.setProtection(source.isProtection());
        if (source.isSetValueType()) result.setValueType(EcoreUtil.copy(source.getValueType()));
        if (source.getDataFormat() != null) result.setDataFormat(EcoreUtil.copy(source.getDataFormat()));
    }

    static boolean hasValues(Format format)
    {
        return format != null && (format.isSetContainsValue() || format.isSetProtection()
            || format.isSetValueType() || format.getDataFormat() != null);
    }

    static void project(JsonObject data, Format effective, Format own)
    {
        data.addProperty(CONTAINS_VALUE, effective.isContainsValue());
        data.addProperty(PROTECTION, effective.isProtection());
        data.add(VALUE_TYPE, typeJson(effective.getValueType()));
        JsonObject formats = new JsonObject();
        int budget = 4096;
        LocalString text = effective.getDataFormat();
        if (text != null)
        {
            for (var entry : text.getContent())
            {
                String key = entry.getKey();
                String value = entry.getValue();
                if (key == null || value == null) continue;
                // Bound serialized cost as well as UTF-16 length, including adversarial translations.
                JsonObject candidate = new JsonObject();
                candidate.addProperty(key, value);
                int cost = candidate.toString().length();
                if (cost > budget)
                {
                    data.addProperty("formatTruncated", true); //$NON-NLS-1$
                }
                else
                {
                    budget -= cost;
                    formats.addProperty(key, value);
                }
            }
        }
        data.add(FORMAT, formats);
        JsonObject overrides = new JsonObject();
        overrides.addProperty(CONTAINS_VALUE, own != null && own.isSetContainsValue());
        overrides.addProperty(PROTECTION, own != null && own.isSetProtection());
        overrides.addProperty(VALUE_TYPE, own != null && own.isSetValueType());
        overrides.addProperty(FORMAT, own != null && own.getDataFormat() != null);
        data.add("valueOverrides", overrides); //$NON-NLS-1$
    }

    static JsonObject typeJson(TypeDescription type)
    {
        JsonObject result = new JsonObject();
        JsonArray items = new JsonArray();
        if (type != null)
        {
            for (var item : type.getTypes())
            {
                // A bounded page must progress even for an existing foreign/composite type.
                if (items.size() == 4)
                {
                    result.addProperty("truncated", true); //$NON-NLS-1$
                    break;
                }
                items.add(typeItemJson(type, McoreUtil.getTypeName(item), result));
            }
        }
        result.add(TYPES, items);
        return result;
    }

    /** One item of {@link #typeJson}; a kind cut to 256 characters marks {@code result} truncated. */
    private static JsonObject typeItemJson(TypeDescription type, String typeName, JsonObject result)
    {
        String kind = typeName;
        if (kind == null) kind = "unknown"; //$NON-NLS-1$
        if (kind.length() > 256)
        {
            kind = kind.substring(0, 256);
            result.addProperty("truncated", true); //$NON-NLS-1$
        }
        JsonObject value = new JsonObject();
        value.addProperty("kind", kind); //$NON-NLS-1$
        if ("Number".equals(kind) && type.getNumberQualifiers() != null) //$NON-NLS-1$
        {
            var q = type.getNumberQualifiers();
            value.addProperty("precision", q.getPrecision()); //$NON-NLS-1$
            value.addProperty("scale", q.getScale()); //$NON-NLS-1$
            value.addProperty("nonNegative", q.isNonNegative()); //$NON-NLS-1$
        }
        if ("String".equals(kind) && type.getStringQualifiers() != null) //$NON-NLS-1$
        {
            var q = type.getStringQualifiers();
            value.addProperty("length", q.getLength()); //$NON-NLS-1$
            value.addProperty("fixed", q.isFixed()); //$NON-NLS-1$
        }
        if ("Date".equals(kind) && type.getDateQualifiers() != null) //$NON-NLS-1$
            value.addProperty("fractions", type.getDateQualifiers().getDateFractions().getName()); //$NON-NLS-1$
        return value;
    }
}
