/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.PredefinedWriter.ItemProps;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;

/** Reads scalar values, including the distinct create and move parent conventions. */
final class PredefinedScalarProperties
{
    private PredefinedScalarProperties()
    {
    }

    /**
     * {@code description} is FREE TEXT (like a synonym), so it takes any JSON string as-is - no
     * name-style yo-normalization, and an explicitly supplied empty string is honored (only an
     * OMITTED description defaults to the item's Name, in {@link PredefinedWriter#create}). It cannot be "cleared"
     * to null - a null/missing value is a type error, not an unset.
     */
    static String applyDescriptionProperty(JsonObject prop, ItemProps out)
    {
        JsonElement v = prop.get(PredefinedProperties.KEY_VALUE);
        if (v == null || !v.isJsonPrimitive() || !v.getAsJsonPrimitive().isString())
        {
            return ToolResult.error("'description' must be a JSON string; got " + PredefinedProperties.jsonLabel(v) + "."). //$NON-NLS-1$ //$NON-NLS-2$
                toJson();
        }
        out.description = v.getAsString();
        out.descriptionSet = true;
        return null;
    }

    /**
     * {@code parent} (create only) must be the non-empty Name of an existing predefined item on the
     * same owner - a FOLDER on a Catalog / ChartOfCharacteristicTypes, the parent ACCOUNT on a
     * ChartOfAccounts (which has no folders). Checked against the owner later, in
     * {@code resolveParent}; here only the shape.
     */
    static String applyParentProperty(JsonObject prop, ItemProps out)
    {
        JsonElement v = prop.get(PredefinedProperties.KEY_VALUE);
        if (v == null || !v.isJsonPrimitive() || !v.getAsJsonPrimitive().isString()
            || v.getAsString().trim().isEmpty())
        {
            return ToolResult.error("'parent' must be a non-empty JSON string (the Name of an " //$NON-NLS-1$
                + "existing predefined item on the same owner - a FOLDER on a Catalog / " //$NON-NLS-1$
                + "ChartOfCharacteristicTypes, the parent ACCOUNT on a ChartOfAccounts); got " //$NON-NLS-1$
                + PredefinedProperties.jsonLabel(v) + ". Omit it entirely for a top-level item.").toJson(); //$NON-NLS-1$
        }
        out.parentName = v.getAsString();
        return null;
    }

    /**
     * {@code parent} on modify is a MOVE: the Name of the new parent, or a missing / null / empty value
     * for the owner's top level (the MCP wire drops a null-valued key). Checked against the owner in
     * {@link PredefinedWriter#modify}.
     */
    static String applyMoveParentProperty(JsonObject prop, ItemProps out)
    {
        JsonElement v = prop.get(PredefinedProperties.KEY_VALUE);
        if (v != null && !v.isJsonNull() && (!v.isJsonPrimitive() || !v.getAsJsonPrimitive().isString()))
        {
            return ToolResult.error("'parent' must be a JSON string (the Name of the new parent item on " //$NON-NLS-1$
                + "the same owner), or omitted / null / empty to move the item to the top level; got " //$NON-NLS-1$
                + PredefinedProperties.jsonLabel(v) + ". Nothing was changed.").toJson(); //$NON-NLS-1$
        }
        String name = v == null || v.isJsonNull() ? null : v.getAsString().trim();
        out.parentName = name == null || name.isEmpty() ? null : name;
        out.parentSet = true;
        return null;
    }

    /**
     * {@code valueType} (alias {@code type}) - a {@code ChartOfCharacteristicTypes} item's VALUE TYPE,
     * built from the SAME payload shape an attribute's {@code type} property uses (e.g.
     * {@code {types:[{kind:'String', length:50}]}}). A MISSING or explicit-null {@code value} CLEARS
     * the value type on MODIFY (the MCP wire drops a null-valued key, so a client's explicit null
     * arrives as a missing value - both mean clear); on CREATE it is malformed (nothing to clear).
     * The clear is carried as {@code JsonNull} to {@link PredefinedWriter#modify} / {@link PredefinedCharacteristicType#applyValueType}. The
     * owner-type gate (CCT only) and the actual TypeDescription build
     * run later, in {@link PredefinedCharacteristicType#applyValueType}, once the item's OWNER is known.
     */
    static String applyValueTypeProperty(JsonObject prop, ItemProps out, boolean isModify)
    {
        // CLEAR on modify: a JSON null clears an existing value type. The MCP wire drops a null-valued
        // key, so a MISSING value on MODIFY is treated as that same clear. On CREATE there is nothing
        // to clear, so a missing/null value is malformed.
        boolean cleared = !prop.has(PredefinedProperties.KEY_VALUE) || prop.get(PredefinedProperties.KEY_VALUE).isJsonNull();
        if (cleared && !isModify)
        {
            return ToolResult.error("The 'valueType' entry needs a 'value' (a type spec object like " //$NON-NLS-1$
                + "{types:[{kind:'String', length:50}]}, the SAME shape an attribute's 'type' " //$NON-NLS-1$
                + "property uses; on modify_metadata, omit the value or pass null to clear an existing " //$NON-NLS-1$
                + "value type). Applies only to a ChartOfCharacteristicTypes predefined item.") //$NON-NLS-1$
                .toJson();
        }
        out.valueType = cleared ? JsonNull.INSTANCE : prop.get(PredefinedProperties.KEY_VALUE);
        out.valueTypeSet = true;
        return null;
    }

    static String applyIsFolderProperty(JsonObject prop, ItemProps out)
    {
        JsonElement v = prop.get(PredefinedProperties.KEY_VALUE);
        if (v == null || !v.isJsonPrimitive() || !v.getAsJsonPrimitive().isBoolean())
        {
            return ToolResult.error("'isFolder' must be a JSON boolean (true/false).").toJson(); //$NON-NLS-1$
        }
        out.isFolder = v.getAsBoolean();
        out.isFolderSet = true;
        return null;
    }

    /**
     * {@code accountType} (ChartOfAccounts only) - a non-empty account-type token. Shape-validated here
     * (a non-empty string); the token→{@link AccountType} resolution and the owner gate run later, once
     * the item's OWNER is known (mirrors {@link #applyValueTypeProperty}).
     */
    static String applyAccountTypeProperty(JsonObject prop, ItemProps out)
    {
        JsonElement v = prop.get(PredefinedProperties.KEY_VALUE);
        if (v == null || !v.isJsonPrimitive() || !v.getAsJsonPrimitive().isString()
            || v.getAsString().trim().isEmpty())
        {
            return ToolResult.error("'accountType' must be a non-empty JSON string (Active / Passive / " //$NON-NLS-1$
                + "ActivePassive, or their Russian equivalents); got " + PredefinedProperties.jsonLabel(v) //$NON-NLS-1$
                + ". Applies only to a ChartOfAccounts predefined item.").toJson(); //$NON-NLS-1$
        }
        out.accountType = v.getAsString();
        out.accountTypeSet = true;
        return null;
    }

    static String applyOffBalanceProperty(JsonObject prop, ItemProps out)
    {
        JsonElement v = prop.get(PredefinedProperties.KEY_VALUE);
        if (v == null || !v.isJsonPrimitive() || !v.getAsJsonPrimitive().isBoolean())
        {
            return ToolResult.error("'offBalance' must be a JSON boolean (true/false). Applies only to a " //$NON-NLS-1$
                + "ChartOfAccounts predefined item.").toJson(); //$NON-NLS-1$
        }
        out.offBalance = v.getAsBoolean();
        out.offBalanceSet = true;
        return null;
    }

    static String applyActionPeriodIsBaseProperty(JsonObject prop, ItemProps out)
    {
        JsonElement v = prop.get(PredefinedProperties.KEY_VALUE);
        if (v == null || !v.isJsonPrimitive() || !v.getAsJsonPrimitive().isBoolean())
        {
            return ToolResult.error("'actionPeriodIsBase' must be a JSON boolean (true/false). Applies " //$NON-NLS-1$
                + "only to a ChartOfCalculationTypes predefined item.").toJson(); //$NON-NLS-1$
        }
        out.actionPeriodIsBase = v.getAsBoolean();
        out.actionPeriodIsBaseSet = true;
        return null;
    }
}
