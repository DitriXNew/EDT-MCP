/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.List;

import com._1c.g5.v8.dt.metadata.mdclass.ChartOfCalculationTypesPredefinedItem;
import com._1c.g5.v8.dt.metadata.mdclass.PredefinedItem;

/** Renders calculation type flags and sibling references. */
public final class PredefinedCalculationDisplay
{
    private PredefinedCalculationDisplay()
    {
    }

    /** The ChartOfCalculationTypes action-period-is-base flag, or {@code null} for other kinds. */
    public static Boolean displayActionPeriodIsBase(PredefinedItem item)
    {
        return (item instanceof ChartOfCalculationTypesPredefinedItem calc)
            ? Boolean.valueOf(calc.isActionPeriodIsBase()) : null;
    }

    /** The calc-type {@code base} sibling Names, comma-joined, or {@code null} when empty / other kinds. */
    public static String displayBase(PredefinedItem item)
    {
        return (item instanceof ChartOfCalculationTypesPredefinedItem calc)
            ? joinItemNames(calc.getBase()) : null;
    }

    /** The calc-type {@code displaced} sibling Names, comma-joined, or {@code null}. */
    public static String displayDisplaced(PredefinedItem item)
    {
        return (item instanceof ChartOfCalculationTypesPredefinedItem calc)
            ? joinItemNames(calc.getDisplaced()) : null;
    }

    /** The calc-type {@code leading} sibling Names, comma-joined, or {@code null}. */
    public static String displayLeading(PredefinedItem item)
    {
        return (item instanceof ChartOfCalculationTypesPredefinedItem calc)
            ? joinItemNames(calc.getLeading()) : null;
    }

    /** Comma-joins the Names of a predefined-item reference list, or {@code null} when empty. */
    private static String joinItemNames(List<? extends PredefinedItem> items)
    {
        if (items == null || items.isEmpty())
        {
            return null;
        }
        List<String> names = new ArrayList<>();
        for (PredefinedItem it : items)
        {
            names.add(PredefinedDisplay.safeName(it));
        }
        return String.join(", ", names); //$NON-NLS-1$
    }
}
