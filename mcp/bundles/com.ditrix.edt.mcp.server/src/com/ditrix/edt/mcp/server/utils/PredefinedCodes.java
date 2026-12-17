/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.metadata.mdclass.Catalog;
import com._1c.g5.v8.dt.metadata.mdclass.CatalogCodeType;
import com._1c.g5.v8.dt.metadata.mdclass.CatalogPredefinedItem;
import com._1c.g5.v8.dt.metadata.mdclass.ChartOfAccounts;
import com._1c.g5.v8.dt.metadata.mdclass.ChartOfAccountsPredefinedItem;
import com._1c.g5.v8.dt.metadata.mdclass.ChartOfCalculationTypes;
import com._1c.g5.v8.dt.metadata.mdclass.ChartOfCalculationTypesCodeType;
import com._1c.g5.v8.dt.metadata.mdclass.ChartOfCalculationTypesPredefinedItem;
import com._1c.g5.v8.dt.metadata.mdclass.ChartOfCharacteristicTypes;
import com._1c.g5.v8.dt.metadata.mdclass.ChartOfCharacteristicTypesPredefinedItem;
import com._1c.g5.v8.dt.metadata.mdclass.PredefinedItem;
import com.google.gson.JsonElement;

/** Validates and assigns owner-specific codes and account ordering. */
final class PredefinedCodes
{
    private static final String GOT = "'; got '"; //$NON-NLS-1$

    private PredefinedCodes()
    {
    }

    /**
     * Builds/validates the {@code code} value on {@code item}, matched to {@code owner}'s code type:
     * a {@link Catalog} / {@link ChartOfCalculationTypes} needs an {@code mcore.Value} (a
     * {@code StringValue} or {@code NumberValue}, chosen by the owner's {@code getCodeType()}); a
     * {@link ChartOfCharacteristicTypes} / {@link ChartOfAccounts} takes a plain {@code String}. A JSON
     * {@code null} value CLEARS the code (used by modify to unset a wrongly-set code;
     * {@code parseProperties} maps a MISSING value on MODIFY to this same clear, since the MCP wire
     * strips a null-valued key - on CREATE a missing value is rejected there instead, nothing to clear).
     * Validates the JSON value's STRICT type (a string code must be a JSON string, a number code a JSON
     * number - #291 lesson) and the owner's {@code codeLength} (0 = unlimited, matching the rest of this
     * plugin's convention), rejecting an over-long code.
     *
     * @return {@code null} on success, or a ready, actionable error message
     */
    static String applyCode(EObject owner, PredefinedItem item, JsonElement code)
    {
        if (owner instanceof Catalog catalog)
        {
            return PredefinedValueCode.apply(catalog.getCodeType() == CatalogCodeType.NUMBER, catalog.getCodeLength(),
                "Catalog", catalog.getName(), code, ((CatalogPredefinedItem)item)::setCode); //$NON-NLS-1$
        }
        if (owner instanceof ChartOfCharacteristicTypes)
        {
            return applyCharacteristicTypesCode((ChartOfCharacteristicTypes)owner,
                (ChartOfCharacteristicTypesPredefinedItem)item, code);
        }
        if (owner instanceof ChartOfCalculationTypes calc)
        {
            return PredefinedValueCode.apply(calc.getCodeType() == ChartOfCalculationTypesCodeType.NUMBER,
                calc.getCodeLength(), "ChartOfCalculationTypes", calc.getName(), code, //$NON-NLS-1$
                ((ChartOfCalculationTypesPredefinedItem)item)::setCode);
        }
        if (owner instanceof ChartOfAccounts accounts)
        {
            return applyAccountsCode(accounts, (ChartOfAccountsPredefinedItem)item, code);
        }
        return "Owner does not support a predefined-item code."; //$NON-NLS-1$
    }

    /**
     * A {@link ChartOfAccounts} predefined item takes a plain {@code String} code, validated against the
     * chart's {@code codeLength} (0 = unlimited). A JSON {@code null} clears it. Never truncated.
     */
    private static String applyAccountsCode(ChartOfAccounts chart, ChartOfAccountsPredefinedItem item,
        JsonElement code)
    {
        if (code == null || code.isJsonNull())
        {
            item.setCode(null);
            return null;
        }
        if (!(code.isJsonPrimitive() && code.getAsJsonPrimitive().isString()))
        {
            return "'code' must be a JSON string for ChartOfAccounts '" + chart.getName() //$NON-NLS-1$
                + GOT + code + "'."; //$NON-NLS-1$
        }
        String s = code.getAsString();
        int codeLength = chart.getCodeLength();
        if (codeLength > 0 && s.length() > codeLength)
        {
            return "'code' \"" + s + "\" (" + s.length() + " char(s)) exceeds ChartOfAccounts '" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + chart.getName() + "'s codeLength (" + codeLength + ")."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        item.setCode(s);
        return null;
    }

    /**
     * A {@link ChartOfAccounts} predefined item's {@code order} is a plain {@code String}, validated
     * against the chart's {@code orderLength} (0 = unlimited). A JSON {@code null} clears it. Never
     * truncated.
     */
    static String applyOrder(ChartOfAccounts chart, ChartOfAccountsPredefinedItem item,
        JsonElement order)
    {
        if (order == null || order.isJsonNull())
        {
            item.setOrder(null);
            return null;
        }
        if (!(order.isJsonPrimitive() && order.getAsJsonPrimitive().isString()))
        {
            return "'order' must be a JSON string for ChartOfAccounts '" + chart.getName() //$NON-NLS-1$
                + GOT + order + "'."; //$NON-NLS-1$
        }
        String s = order.getAsString();
        int orderLength = chart.getOrderLength();
        if (orderLength > 0 && s.length() > orderLength)
        {
            return "'order' \"" + s + "\" (" + s.length() + " char(s)) exceeds ChartOfAccounts '" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + chart.getName() + "'s orderLength (" + orderLength + ")."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        item.setOrder(s);
        return null;
    }

    private static String applyCharacteristicTypesCode(ChartOfCharacteristicTypes types,
        ChartOfCharacteristicTypesPredefinedItem item, JsonElement code)
    {
        if (code == null || code.isJsonNull())
        {
            item.setCode(null);
            return null;
        }
        if (!(code.isJsonPrimitive() && code.getAsJsonPrimitive().isString()))
        {
            return "'code' must be a JSON string for ChartOfCharacteristicTypes '" + types.getName() //$NON-NLS-1$
                + GOT + code + "'."; //$NON-NLS-1$
        }
        String s = code.getAsString();
        int codeLength = types.getCodeLength();
        if (codeLength > 0 && s.length() > codeLength)
        {
            return "'code' \"" + s + "\" (" + s.length() + " char(s)) exceeds '" + types.getName() //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "'s codeLength (" + codeLength + ")."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        item.setCode(s);
        return null;
    }
}
