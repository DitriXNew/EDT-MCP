/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.List;

import com._1c.g5.v8.dt.mcore.DateFractions;
import com._1c.g5.v8.dt.mcore.TypeDescription;
import com._1c.g5.v8.dt.mcore.TypeItem;
import com._1c.g5.v8.dt.mcore.util.McoreUtil;

/** Formats metadata types and their length, precision and date qualifiers. */
public final class MetadataTypeLabels
{
    private MetadataTypeLabels()
    {
    }

    /** Formats the English type alternatives with their stored primitive qualifiers. */
    public static String formatTypeDescription(TypeDescription description)
    {
        if (description == null || description.getTypes() == null || description.getTypes().isEmpty())
        {
            return "-"; //$NON-NLS-1$
        }
        List<String> parts = new ArrayList<>();
        AdoptedPropertyRouter.Qualifiers qualifiers = AdoptedPropertyRouter.Qualifiers.of(description);
        for (TypeItem item : description.getTypes())
        {
            String name = McoreUtil.getTypeName(item);
            if (name == null || name.isEmpty())
            {
                name = McoreUtil.getTypeNameRu(item);
            }
            if (name == null || name.isEmpty())
            {
                name = item.getClass().getSimpleName();
            }
            parts.add(formatQualifiedType(name, qualifiers));
        }
        return String.join(", ", parts); //$NON-NLS-1$
    }

    static String formatQualifiedType(String name, AdoptedPropertyRouter.Qualifiers q)
    {
        return switch (name)
        {
            case "String" -> name + formatLength(q.stringLength == null ? 0 : q.stringLength,
                Boolean.TRUE.equals(q.stringFixed), true);
            case "Number" -> numberType(name, q); //$NON-NLS-1$
            case "Date" -> name + "(" + (q.dateFractions == null ? DateFractions.DATE_TIME : q.dateFractions)
                .getLiteral() + ")";
            case "BinaryData" -> q.binaryLength == null ? name
                : name + formatLength(q.binaryLength, Boolean.TRUE.equals(q.binaryFixed), false);
            default -> name;
        };
    }

    private static String numberType(String name, AdoptedPropertyRouter.Qualifiers q)
    {
        if (q.numberPrecision == null)
        {
            return name;
        }
        return name + "(" + q.numberPrecision + ", " //$NON-NLS-1$ //$NON-NLS-2$
            + q.numberScale + (Boolean.TRUE.equals(q.numberNonNegative) ? ", Nonnegative)" : ", Signed)"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static String formatLength(int length, boolean fixed, boolean omitUnlimitedVariable)
    {
        String kind;
        if (fixed)
        {
            kind = ", Fixed"; //$NON-NLS-1$
        }
        else if (length == 0 && omitUnlimitedVariable)
        {
            kind = ""; //$NON-NLS-1$
        }
        else
        {
            kind = ", Variable"; //$NON-NLS-1$
        }
        return "(" + (length == 0 ? "unlimited" : Integer.toString(length)) + kind + ")"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }
}
