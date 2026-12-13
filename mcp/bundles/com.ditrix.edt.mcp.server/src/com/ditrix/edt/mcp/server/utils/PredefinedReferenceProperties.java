/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.PredefinedWriter.ExtDimensionTypeSpec;
import com.ditrix.edt.mcp.server.utils.PredefinedWriter.ItemProps;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Parses full replacements for reference lists and account dimension rows. */
final class PredefinedReferenceProperties
{
    private PredefinedReferenceProperties()
    {
    }

    /** Nested {@code extDimensionTypes} entry key: the linked-CCT predefined item name (the characteristicType). */
    private static final String KEY_CHARACTERISTIC_TYPE = "characteristictype"; //$NON-NLS-1$

    /** Nested {@code extDimensionTypes} entry key: the turnover flag (JSON boolean, default false). */
    private static final String KEY_TURNOVER = "turnover"; //$NON-NLS-1$

    /** Nested {@code extDimensionTypes} entry key: the ext-dimension accounting-flag names (JSON string array). */
    private static final String KEY_EXT_DIMENSION_ACCOUNTING_FLAGS = "extdimensionaccountingflags"; //$NON-NLS-1$

    /**
     * A FULL-REPLACE list-of-names property ({@code base} / {@code displaced} / {@code leading} /
     * {@code accountingFlags}): the {@code value} is a JSON array of non-empty strings (a MISSING or
     * null value means the empty list = clear, symmetric with a {@code valueType} clear). The names are
     * resolved to live in-resource objects later, once the OWNER is known.
     *
     * @param prop the raw property entry
     * @param propName the property's display name (for error messages)
     * @param sink receives the parsed name list
     * @param markSet marks the corresponding {@code *Set} flag
     * @return {@code null} on success, or a ready JSON error
     */
    static String applyNameListProperty(JsonObject prop, String propName,
        Consumer<List<String>> sink, Runnable markSet)
    {
        JsonElement v = prop.get(PredefinedProperties.KEY_VALUE);
        List<String> names = new ArrayList<>();
        if (v != null && !v.isJsonNull())
        {
            if (!v.isJsonArray())
            {
                return ToolResult.error("'" + propName + "' must be a JSON array of names (e.g. " //$NON-NLS-1$ //$NON-NLS-2$
                    + "[\"Main\", \"Extra\"]); got " + PredefinedProperties.jsonLabel(v) //$NON-NLS-1$
                    + ". Pass [] to clear the list.").toJson(); //$NON-NLS-1$
            }
            String err = collectNames(v.getAsJsonArray(), propName, names);
            if (err != null)
            {
                return err;
            }
        }
        sink.accept(names);
        markSet.run();
        return null;
    }

    /** Collects non-empty string elements of {@code arr} into {@code out}; rejects a non-string element. */
    private static String collectNames(JsonArray arr, String propName, List<String> out)
    {
        for (JsonElement el : arr)
        {
            if (el == null || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isString()
                || el.getAsString().trim().isEmpty())
            {
                return ToolResult.error("Each '" + propName + "' entry must be a non-empty JSON string " //$NON-NLS-1$ //$NON-NLS-2$
                    + "(a target Name); got " + PredefinedProperties.jsonLabel(el) + ".").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
            }
            out.add(el.getAsString());
        }
        return null;
    }

    /**
     * {@code extDimensionTypes} (ChartOfAccounts only) - a FULL-REPLACE array of ext-dimension-type rows,
     * each {@code {characteristicType:"<CctItem>", turnover?:bool, extDimensionAccountingFlags?:[...]}}.
     * Shape-validated here; the cross-owner {@code characteristicType} and flag references resolve later,
     * once the OWNER (and its linked CCT) is known. A MISSING / null value means the empty list = clear.
     */
    static String applyExtDimensionTypesProperty(JsonObject prop, ItemProps out)
    {
        JsonElement v = prop.get(PredefinedProperties.KEY_VALUE);
        List<ExtDimensionTypeSpec> rows = new ArrayList<>();
        if (v != null && !v.isJsonNull())
        {
            if (!v.isJsonArray())
            {
                return ToolResult.error("'extDimensionTypes' must be a JSON array of rows like " //$NON-NLS-1$
                    + "[{\"characteristicType\":\"Contractors\",\"turnover\":false}]; got " + PredefinedProperties.jsonLabel(v) //$NON-NLS-1$
                    + ". Pass [] to clear the list.").toJson(); //$NON-NLS-1$
            }
            for (JsonElement el : v.getAsJsonArray())
            {
                String err = parseExtDimensionRow(el, rows);
                if (err != null)
                {
                    return err;
                }
            }
        }
        out.extDimensionTypes = rows;
        out.extDimensionTypesSet = true;
        return null;
    }

    /** Parses one {@code extDimensionTypes} row into {@code out}; returns a ready JSON error on a bad shape. */
    private static String parseExtDimensionRow(JsonElement el, List<ExtDimensionTypeSpec> out)
    {
        if (el == null || !el.isJsonObject())
        {
            return ToolResult.error("Each 'extDimensionTypes' entry must be a JSON object " //$NON-NLS-1$
                + "{characteristicType, turnover?, extDimensionAccountingFlags?}; got " + PredefinedProperties.jsonLabel(el) //$NON-NLS-1$
                + ".").toJson(); //$NON-NLS-1$
        }
        JsonObject row = el.getAsJsonObject();
        // The nested row keys are matched case-INSENSITIVELY, exactly like the top-level property
        // names (the name.toLowerCase(Locale.ROOT) switch in applyProperty): the documented keys are
        // camelCase (characteristicType / extDimensionAccountingFlags) but JsonObject.get() is
        // case-sensitive, so read them through a lower-cased view of the row's members (issue #296 P3).
        Map<String, JsonElement> members = lowerCaseKeyed(row);
        ExtDimensionTypeSpec spec = new ExtDimensionTypeSpec();
        JsonElement ct = members.get(KEY_CHARACTERISTIC_TYPE);
        if (ct == null || !ct.isJsonPrimitive() || !ct.getAsJsonPrimitive().isString()
            || ct.getAsString().trim().isEmpty())
        {
            return ToolResult.error("Each 'extDimensionTypes' entry needs a non-empty " //$NON-NLS-1$
                + "'characteristicType' (a predefined item Name of the chart's linked " //$NON-NLS-1$
                + "ChartOfCharacteristicTypes); got " + PredefinedProperties.jsonLabel(ct) + ".").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
        }
        spec.characteristicType = ct.getAsString();
        String error = parseDimensionOptions(members, spec);
        if (error == null)
        {
            out.add(spec);
        }
        return error;
    }

    private static String parseDimensionOptions(Map<String, JsonElement> members, ExtDimensionTypeSpec spec)
    {
        JsonElement turnover = members.get(KEY_TURNOVER);
        if (turnover != null && !turnover.isJsonNull())
        {
            if (!turnover.isJsonPrimitive() || !turnover.getAsJsonPrimitive().isBoolean())
            {
                return ToolResult.error("'turnover' in an 'extDimensionTypes' entry must be a JSON " //$NON-NLS-1$
                    + "boolean; got " + PredefinedProperties.jsonLabel(turnover) + ".").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
            }
            spec.turnover = turnover.getAsBoolean();
        }
        JsonElement flags = members.get(KEY_EXT_DIMENSION_ACCOUNTING_FLAGS);
        if (flags != null && !flags.isJsonNull())
        {
            if (!flags.isJsonArray())
            {
                return ToolResult.error("'extDimensionAccountingFlags' in an 'extDimensionTypes' entry " //$NON-NLS-1$
                    + "must be a JSON array of names; got " + PredefinedProperties.jsonLabel(flags) + ".").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
            }
            return collectNames(flags.getAsJsonArray(), KEY_EXT_DIMENSION_ACCOUNTING_FLAGS,
                spec.extDimensionAccountingFlags);
        }
        return null;
    }

    /**
     * A lower-cased-key view of a JSON object's members (last spelling wins on a case collision), so
     * the documented camelCase nested keys resolve the same way the top-level property names do (which
     * go through a {@code name.toLowerCase(Locale.ROOT)} switch). {@link JsonObject#get} is
     * case-sensitive, so without this a documented {@code {"characteristicType": ...}} row would be
     * reported as missing its {@code characteristicType} (issue #296 P3).
     */
    private static Map<String, JsonElement> lowerCaseKeyed(JsonObject obj)
    {
        Map<String, JsonElement> m = new LinkedHashMap<>();
        for (Map.Entry<String, JsonElement> e : obj.entrySet())
        {
            m.put(e.getKey().toLowerCase(Locale.ROOT), e.getValue());
        }
        return m;
    }
}
