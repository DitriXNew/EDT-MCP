/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.List;
import java.util.Locale;

import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.PredefinedWriter.ItemProps;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;

/** Decodes the property array for predefined item creation and modification. */
public final class PredefinedProperties
{
    private PredefinedProperties()
    {
    }

    /** Property/JSON key: the name of a {@code properties} entry. */
    private static final String KEY_NAME = "name"; //$NON-NLS-1$

    /** Property/JSON key: the value of a {@code properties} entry. */
    static final String KEY_VALUE = "value"; //$NON-NLS-1$

    /** Supported property: the item's presentation text (default: the item's Name). */
    private static final String PROP_DESCRIPTION = "description"; //$NON-NLS-1$

    /** Supported property: the item's code (String or Number, matched to the owner's code type). */
    private static final String PROP_CODE = "code"; //$NON-NLS-1$

    /** Supported property: whether the item is a FOLDER (case-normalized to lower case for matching). */
    private static final String PROP_IS_FOLDER = "isfolder"; //$NON-NLS-1$

    /** Supported property (create only): the name of an existing predefined FOLDER to nest under. */
    private static final String PROP_PARENT = "parent"; //$NON-NLS-1$

    /**
     * Supported property: a {@code ChartOfCharacteristicTypes} item's VALUE TYPE ({@code getType()}/
     * {@code setType(TypeDescription)}), built via {@link MetadataTypeBuilder} from the SAME payload
     * shape an attribute's {@code type} property uses. Rejected for any other owner (issue #296 P2).
     */
    private static final String PROP_VALUE_TYPE = "valuetype"; //$NON-NLS-1$

    /** Alias of {@link #PROP_VALUE_TYPE} - the same name an mdclass attribute's type property uses. */
    private static final String PROP_TYPE_ALIAS = "type"; //$NON-NLS-1$

    /** Refused property: identity is the FQN leaf, not a renamable property. */
    private static final String PROP_NAME = "name"; //$NON-NLS-1$

    /** Supported property (ChartOfAccounts only): the account type token (Active / Passive / ActivePassive). */
    private static final String PROP_ACCOUNT_TYPE = "accounttype"; //$NON-NLS-1$

    /** Supported property (ChartOfAccounts only): the off-balance flag (JSON boolean). */
    private static final String PROP_OFF_BALANCE = "offbalance"; //$NON-NLS-1$

    /** Supported property (ChartOfAccounts only): the String order value (validated against orderLength). */
    private static final String PROP_ORDER = "order"; //$NON-NLS-1$

    /** Supported property (ChartOfCalculationTypes only): the action-period-is-base flag (JSON boolean). */
    private static final String PROP_ACTION_PERIOD_IS_BASE = "actionperiodisbase"; //$NON-NLS-1$

    /** Supported property (ChartOfCalculationTypes only): base sibling calc-type names (JSON string array). */
    private static final String PROP_BASE = "base"; //$NON-NLS-1$

    /** Supported property (ChartOfCalculationTypes only): displaced sibling calc-type names (JSON string array). */
    private static final String PROP_DISPLACED = "displaced"; //$NON-NLS-1$

    /** Supported property (ChartOfCalculationTypes only): leading sibling calc-type names (JSON string array). */
    private static final String PROP_LEADING = "leading"; //$NON-NLS-1$

    /** Supported property (ChartOfAccounts only): accounting-flag names on the same chart (JSON string array). */
    private static final String PROP_ACCOUNTING_FLAGS = "accountingflags"; //$NON-NLS-1$

    /** Supported property (ChartOfAccounts only): the ext-dimension-type rows (JSON object array). */
    private static final String PROP_EXT_DIMENSION_TYPES = "extdimensiontypes"; //$NON-NLS-1$

    /**
     * Parses the {@code properties} array into {@code out}. Supported names: {@code description}
     * and {@code code} on every owner; {@code isFolder} on a {@code Catalog} /
     * {@code ChartOfCharacteristicTypes}; {@code valueType} (alias {@code type}) on a
     * {@code ChartOfCharacteristicTypes}; {@code accountType} / {@code offBalance} / {@code order} /
     * {@code accountingFlags} / {@code extDimensionTypes} on a {@code ChartOfAccounts};
     * {@code base} / {@code displaced} / {@code leading} / {@code actionPeriodIsBase} on a
     * {@code ChartOfCalculationTypes}; and {@code parent} (on modify, a move). The owner gate itself
     * lives in {@code rejectCrossOwnerProps} - this only parses the shapes. {@code name} is always
     * refused with a redirect to rename_metadata_object - the identity is the FQN leaf.
     *
     * @param properties the raw {@code properties} array (may be {@code null}, treated as empty)
     * @param isModify {@code true} when parsing for {@code modify_metadata} ({@code parent} is a move)
     * @param out the props holder to fill
     * @return a ready JSON error string on the first malformed/unsupported entry, or {@code null} on success
     */
    public static String parseProperties(List<JsonObject> properties, boolean isModify, ItemProps out)
    {
        if (properties == null)
        {
            return null;
        }
        for (JsonObject prop : properties)
        {
            String name = asString(prop.get(KEY_NAME));
            if (name == null || name.isEmpty())
            {
                return ToolResult.error("Each entry in 'properties' needs a non-empty 'name'.").toJson(); //$NON-NLS-1$
            }
            String err = applyOneProperty(name, prop, isModify, out);
            if (err != null)
            {
                return err;
            }
        }
        return null;
    }

    /**
     * Applies one {@code properties} entry (already name-validated) to {@code out}. Extracted from
     * {@link #parseProperties} to stay within the per-method complexity budget; same contract (a
     * ready JSON error, or {@code null} on success).
     */
    private static String applyOneProperty(String name, JsonObject prop, boolean isModify, ItemProps out)
    {
        // Locale.ROOT: under a Turkish default locale 'I'.toLowerCase() is a dotless 'ı', which
        // would silently stop matching ISFOLDER/DESCRIPTION/the Predefined token.
        String key = name.toLowerCase(Locale.ROOT);
        switch (key)
        {
            case "id":
                return ToolResult.error("Property 'id' is a read-only predefined item identifier. " //$NON-NLS-1$
                    + "Remove it from properties.").toJson(); //$NON-NLS-1$
            case PROP_NAME:
                return ToolResult.error("A predefined item's Name is its FQN leaf ('...Predefined.<Item>') " //$NON-NLS-1$
                    + "and is not a property. Rename it with rename_metadata_object (objectFqn = this FQN, " //$NON-NLS-1$
                    + "newName = the new Name): it keeps the item's UUID and updates the references EDT " //$NON-NLS-1$
                    + "resolves. Nothing was changed.").toJson(); //$NON-NLS-1$
            case PROP_DESCRIPTION:
                return PredefinedScalarProperties.applyDescriptionProperty(prop, out);
            case PROP_CODE:
                return applyCodeProperty(prop, out, isModify);
            case PROP_IS_FOLDER:
                return PredefinedScalarProperties.applyIsFolderProperty(prop, out);
            case PROP_PARENT:
                return isModify ? PredefinedScalarProperties.applyMoveParentProperty(prop, out)
                    : PredefinedScalarProperties.applyParentProperty(prop, out);
            default:
                return applyChartProperty(key, name, prop, out, isModify);
        }
    }

    private static String applyCodeProperty(JsonObject prop, ItemProps out, boolean isModify)
    {
        // CLEAR on modify: a JSON null value clears an existing code. The MCP wire drops a
        // null-valued key on the way in, so a MISSING value on MODIFY is treated as that same
        // clear. On CREATE there is nothing to clear, so a missing/null value is malformed.
        boolean codeCleared = !prop.has(KEY_VALUE) || prop.get(KEY_VALUE).isJsonNull();
        if (codeCleared && !isModify)
        {
            return ToolResult.error("The 'code' entry needs a 'value' (a JSON string or " //$NON-NLS-1$
                + "number matched to the owner's code type; on modify_metadata, omit the value " //$NON-NLS-1$
                + "or pass null to clear an existing code).").toJson(); //$NON-NLS-1$
        }
        out.code = codeCleared ? JsonNull.INSTANCE : prop.get(KEY_VALUE);
        out.codeSet = true;
        return null;
    }

    private static String applyChartProperty(String key, String name, JsonObject prop, ItemProps out,
        boolean isModify)
    {
        switch (key)
        {
            case PROP_VALUE_TYPE:
            case PROP_TYPE_ALIAS:
                return PredefinedScalarProperties.applyValueTypeProperty(prop, out, isModify);
            case PROP_ACCOUNT_TYPE:
                return PredefinedScalarProperties.applyAccountTypeProperty(prop, out);
            case PROP_OFF_BALANCE:
                return PredefinedScalarProperties.applyOffBalanceProperty(prop, out);
            case PROP_ORDER:
                return applyOrderProperty(prop, out, isModify);
            case PROP_ACCOUNTING_FLAGS:
                return PredefinedReferenceProperties.applyNameListProperty(prop, PROP_ACCOUNTING_FLAGS, l -> out.accountingFlags = l,
                    () -> out.accountingFlagsSet = true);
            case PROP_EXT_DIMENSION_TYPES:
                return PredefinedReferenceProperties.applyExtDimensionTypesProperty(prop, out);
            default:
                return applyCalculationProperty(key, name, prop, out);
        }
    }

    private static String applyOrderProperty(JsonObject prop, ItemProps out, boolean isModify)
    {
        boolean orderCleared = !prop.has(KEY_VALUE) || prop.get(KEY_VALUE).isJsonNull();
        if (orderCleared && !isModify)
        {
            return ToolResult.error("The 'order' entry needs a 'value' (a JSON string, " //$NON-NLS-1$
                + "validated against the ChartOfAccounts orderLength; on modify_metadata, omit " //$NON-NLS-1$
                + "the value or pass null to clear an existing order).").toJson(); //$NON-NLS-1$
        }
        out.order = orderCleared ? JsonNull.INSTANCE : prop.get(KEY_VALUE);
        out.orderSet = true;
        return null;
    }

    private static String applyCalculationProperty(String key, String name, JsonObject prop, ItemProps out)
    {
        switch (key)
        {
            case PROP_ACTION_PERIOD_IS_BASE:
                return PredefinedScalarProperties.applyActionPeriodIsBaseProperty(prop, out);
            case PROP_BASE:
                return PredefinedReferenceProperties.applyNameListProperty(prop, PROP_BASE, l -> out.base = l, () -> out.baseSet = true);
            case PROP_DISPLACED:
                return PredefinedReferenceProperties.applyNameListProperty(prop, PROP_DISPLACED, l -> out.displaced = l,
                    () -> out.displacedSet = true);
            case PROP_LEADING:
                return PredefinedReferenceProperties.applyNameListProperty(prop, PROP_LEADING, l -> out.leading = l,
                    () -> out.leadingSet = true);
            default:
                return ToolResult.error("Property '" + name + "' is not supported for a predefined item. " //$NON-NLS-1$ //$NON-NLS-2$
                    + "Supported: description, code (every owner), isFolder (Catalog / " //$NON-NLS-1$
                    + "ChartOfCharacteristicTypes only), valueType (alias 'type'; " //$NON-NLS-1$
                    + "ChartOfCharacteristicTypes only), accountType / offBalance / order / " //$NON-NLS-1$
                    + "accountingFlags / extDimensionTypes (ChartOfAccounts only), base / displaced / " //$NON-NLS-1$
                    + "leading / actionPeriodIsBase (ChartOfCalculationTypes only)" //$NON-NLS-1$
                    + ", parent (not on a ChartOfCalculationTypes)" //$NON-NLS-1$
                    + ".").toJson(); //$NON-NLS-1$
        }
    }

    /** A short, safe wire label for a bad JSON value ({@code missing} / {@code null} / the value). */
    static String jsonLabel(JsonElement v)
    {
        if (v == null)
        {
            return "no value"; //$NON-NLS-1$
        }
        if (v.isJsonNull())
        {
            return "null"; //$NON-NLS-1$
        }
        String s = v.toString();
        return s.length() > 60 ? "'" + s.substring(0, 60) + "..." + "'" : "'" + s + "'"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
    }

    private static String asString(JsonElement el)
    {
        return (el != null && el.isJsonPrimitive()) ? el.getAsString() : null;
    }
}
