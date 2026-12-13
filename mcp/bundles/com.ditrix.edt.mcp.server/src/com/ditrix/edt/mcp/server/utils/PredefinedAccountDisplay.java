/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.List;

import com._1c.g5.v8.dt.metadata.common.AccountType;
import com._1c.g5.v8.dt.metadata.mdclass.AccountingFlag;
import com._1c.g5.v8.dt.metadata.mdclass.ChartOfAccountsPredefinedItem;
import com._1c.g5.v8.dt.metadata.mdclass.ExtDimensionAccountingFlag;
import com._1c.g5.v8.dt.metadata.mdclass.ExtDimensionType;
import com._1c.g5.v8.dt.metadata.mdclass.PredefinedItem;

/** Renders account fields, accounting flags and dimension rows. */
public final class PredefinedAccountDisplay
{
    private PredefinedAccountDisplay()
    {
    }

    /** The ChartOfAccounts account type as its enum literal name, or {@code null} for other kinds. */
    public static String displayAccountType(PredefinedItem item)
    {
        if (item instanceof ChartOfAccountsPredefinedItem account)
        {
            AccountType type = account.getAccountType();
            return type != null ? type.getName() : null;
        }
        return null;
    }

    /** The ChartOfAccounts off-balance flag, or {@code null} for other kinds. */
    public static Boolean displayOffBalance(PredefinedItem item)
    {
        return (item instanceof ChartOfAccountsPredefinedItem account)
            ? Boolean.valueOf(account.isOffBalance()) : null;
    }

    /** The ChartOfAccounts order String, or {@code null} when unset / other kinds. */
    public static String displayOrder(PredefinedItem item)
    {
        return (item instanceof ChartOfAccountsPredefinedItem account) ? account.getOrder() : null;
    }

    /** The ChartOfAccounts {@code accountingFlags} Names, comma-joined, or {@code null} when empty. */
    public static String displayAccountingFlags(PredefinedItem item)
    {
        if (item instanceof ChartOfAccountsPredefinedItem account)
        {
            List<String> names = new ArrayList<>();
            for (AccountingFlag flag : account.getAccountingFlags())
            {
                names.add(PredefinedDisplay.safeName(flag));
            }
            return names.isEmpty() ? null : String.join(", ", names); //$NON-NLS-1$
        }
        return null;
    }

    /**
     * The ChartOfAccounts {@code extDimensionTypes} rows rendered as text (e.g.
     * {@code "Contractors [turnover] {Sum}; Products"}), or {@code null} when empty / other kinds.
     */
    public static String displayExtDimensionTypes(PredefinedItem item)
    {
        if (!(item instanceof ChartOfAccountsPredefinedItem account))
        {
            return null;
        }
        List<String> rows = new ArrayList<>();
        for (ExtDimensionType ext : account.getExtDimensionTypes())
        {
            rows.add(renderExtDimensionType(ext));
        }
        return rows.isEmpty() ? null : String.join("; ", rows); //$NON-NLS-1$
    }

    /** Renders one {@link ExtDimensionType} row as {@code "<charType> [turnover] {flag, ...}"}. */
    private static String renderExtDimensionType(ExtDimensionType ext)
    {
        StringBuilder sb = new StringBuilder(PredefinedDisplay.safeName(ext.getCharacteristicType()));
        if (ext.isTurnover())
        {
            sb.append(" [turnover]"); //$NON-NLS-1$
        }
        List<String> flags = new ArrayList<>();
        for (ExtDimensionAccountingFlag flag : ext.getExtDimensionAccountingFlags())
        {
            flags.add(PredefinedDisplay.safeName(flag));
        }
        if (!flags.isEmpty())
        {
            sb.append(" {").append(String.join(", ", flags)).append("}"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        return sb.toString();
    }
}
