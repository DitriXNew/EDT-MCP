/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import static com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier.KEY_VALUE;
import static com.ditrix.edt.mcp.server.utils.MetadataPropertyValues.asString;

import java.util.List;

import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.FormKindTokens;
import com.ditrix.edt.mcp.server.utils.FormElementWriter;
import com.ditrix.edt.mcp.server.utils.MetadataLanguageUtils;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

/** Parsed property values for a DynamicList query, or a validation error before any edit. */
record DynamicListQueryRequest(String queryText, Boolean customQuery, String mainTable, String error)
{
    /** The dynamic-list query property names. {@code queryText} sets the custom query, {@code customQuery}
     * toggles whether the dynamic list uses it (vs the automatic main-table query). */
    private static final String PROP_QUERY_TEXT = "queryText"; //$NON-NLS-1$
    private static final String PROP_CUSTOM_QUERY = "customQuery"; //$NON-NLS-1$
    // ru TekstZaprosa (= queryText) / ProizvolnyjZapros (= customQuery) - pure-ASCII source (cp codepoints).
    private static final String RU_PROP_QUERY_TEXT = MetadataLanguageUtils.cp(0x0422, 0x0435, 0x043a,
        0x0441, 0x0442, 0x0417, 0x0430, 0x043f, 0x0440, 0x043e, 0x0441, 0x0430);
    private static final String RU_PROP_CUSTOM_QUERY = MetadataLanguageUtils.cp(0x041f, 0x0440, 0x043e,
        0x0438, 0x0437, 0x0432, 0x043e, 0x043b, 0x044c, 0x043d, 0x044b, 0x0439, 0x0417, 0x0430, 0x043f,
        0x0440, 0x043e, 0x0441);
    /** The dynamic-list main-table property: an object FQN whose main table the list reads from. */
    private static final String PROP_MAIN_TABLE = "mainTable"; //$NON-NLS-1$
    // ru OsnovnayaTablica (= mainTable) - pure-ASCII source (cp codepoints).
    private static final String RU_PROP_MAIN_TABLE = MetadataLanguageUtils.cp(0x041e, 0x0441, 0x043d,
        0x043e, 0x0432, 0x043d, 0x0430, 0x044f, 0x0422, 0x0430, 0x0431, 0x043b, 0x0438, 0x0446, 0x0430);

    /** Whether a property name is the {@code queryText} dynamic-list property (English or Russian). */
    static boolean isQueryTextProp(String name)
    {
        return PROP_QUERY_TEXT.equalsIgnoreCase(name) || RU_PROP_QUERY_TEXT.equalsIgnoreCase(name);
    }

    /** Whether a property name is the {@code customQuery} dynamic-list property (English or Russian). */
    static boolean isCustomQueryProp(String name)
    {
        return PROP_CUSTOM_QUERY.equalsIgnoreCase(name) || RU_PROP_CUSTOM_QUERY.equalsIgnoreCase(name);
    }

    /** Whether a property name is the {@code mainTable} dynamic-list property (English or Russian). */
    static boolean isMainTableProp(String name)
    {
        return PROP_MAIN_TABLE.equalsIgnoreCase(name) || RU_PROP_MAIN_TABLE.equalsIgnoreCase(name);
    }

    /**
     * Whether this modify is a DynamicList custom-query request: a form ATTRIBUTE FQN carrying a
     * {@code queryText} and/or {@code customQuery} property. Those properties live on the attribute's
     * {@code DynamicListExtInfo} (not on the attribute itself), so they are routed to their own branch
     * instead of the generic introspector path. Reads only the property list (no model mutation).
     */
    static boolean matches(FormElementWriter.FormMemberRef ref,
        List<JsonObject> properties)
    {
        if (FormKindTokens.kindForToken(ref.kindToken) != FormElementWriter.Kind.ATTRIBUTE)
        {
            return false;
        }
        for (JsonObject prop : properties)
        {
            String name = asString(prop.get("name")); //$NON-NLS-1$
            if (isQueryTextProp(name) || isCustomQueryProp(name) || isMainTableProp(name))
            {
                return true;
            }
        }
        return false;
    }

    private static DynamicListQueryRequest failed(String error)
    {
        return new DynamicListQueryRequest(null, null, null, error);
    }

    /**
     * Reads the dynamic-list query properties ({@code queryText} / {@code customQuery} / {@code mainTable})
     * from the property list into a {@link DynamicListQueryRequest}. Returns one carrying a ready JSON error
     * when a value is malformed or a query prop is mixed with another property change. Pure (reads only the
     * supplied list).
     */
    static DynamicListQueryRequest parse(List<JsonObject> properties)
    {
        DynListQueryProps acc = new DynListQueryProps();
        for (JsonObject prop : properties)
        {
            String error = readDynListQueryProp(prop, acc);
            if (error != null)
            {
                return DynamicListQueryRequest.failed(error);
            }
        }
        if (acc.queryTextGiven && (acc.queryText == null || acc.queryText.trim().isEmpty()))
        {
            return DynamicListQueryRequest.failed(ToolResult.error("'queryText' must be a non-empty 1C query, e.g. " //$NON-NLS-1$
                + "\"SELECT Ref, Description AS Description FROM Catalog.Products\". To switch the " //$NON-NLS-1$
                + "dynamic list back to its automatic query, pass 'customQuery' = false instead.").toJson()); //$NON-NLS-1$
        }
        return new DynamicListQueryRequest(acc.queryText, acc.customQuery, acc.mainTable, null);
    }

    /** Mutable accumulator for the dynamic-list query properties read by {@link #readDynListQueryProp}. */
    private static final class DynListQueryProps
    {
        String queryText;
        Boolean customQuery;
        String mainTable;
        boolean queryTextGiven;
    }

    /**
     * Reads a single property into {@code acc}, returning a ready JSON error string when the value is
     * malformed or a query prop is mixed with another property change, or {@code null} to continue.
     * Pure apart from updating {@code acc}.
     */
    private static String readDynListQueryProp(JsonObject prop, DynListQueryProps acc)
    {
        String name = asString(prop.get("name")); //$NON-NLS-1$
        if (isQueryTextProp(name))
        {
            acc.queryText = asString(prop.get(KEY_VALUE));
            acc.queryTextGiven = true;
            return null;
        }
        if (isCustomQueryProp(name))
        {
            Boolean parsed = parseBooleanFlag(prop.get(KEY_VALUE));
            if (parsed == null)
            {
                return ToolResult.error("'customQuery' must be a boolean (true / false).").toJson(); //$NON-NLS-1$
            }
            acc.customQuery = parsed;
            return null;
        }
        if (isMainTableProp(name))
        {
            acc.mainTable = asString(prop.get(KEY_VALUE));
            if (acc.mainTable == null || acc.mainTable.trim().isEmpty())
            {
                return ToolResult.error("'mainTable' must be an object FQN, e.g. " //$NON-NLS-1$
                    + "'Catalog.Products' or 'Document.Order'.").toJson(); //$NON-NLS-1$
            }
            return null;
        }
        return ToolResult.error("Setting a dynamic-list query ('queryText' / 'customQuery' / " //$NON-NLS-1$
            + "'mainTable') cannot be combined with other property changes ('" + name //$NON-NLS-1$
            + "') in one call. Configure the query first, then make the other changes " //$NON-NLS-1$
            + "separately.").toJson(); //$NON-NLS-1$
    }

    /**
     * Parses a flag property value (a JSON boolean, or the string {@code "true"} / {@code "false"}),
     * or {@code null} when the value is not a recognizable boolean.
     */
    static Boolean parseBooleanFlag(JsonElement value)
    {
        if (value == null || !value.isJsonPrimitive())
        {
            return null; // NOSONAR tri-state: null means "not a recognizable boolean"; callers check it explicitly
        }
        JsonPrimitive prim = value.getAsJsonPrimitive();
        if (prim.isBoolean())
        {
            return Boolean.valueOf(prim.getAsBoolean());
        }
        String s = prim.getAsString().trim();
        if ("true".equalsIgnoreCase(s)) //$NON-NLS-1$
        {
            return Boolean.TRUE;
        }
        if ("false".equalsIgnoreCase(s)) //$NON-NLS-1$
        {
            return Boolean.FALSE;
        }
        return null; // NOSONAR tri-state: null means "not a recognizable boolean"; callers check it explicitly
    }
}
