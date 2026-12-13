/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import org.eclipse.emf.common.util.EList;

import com._1c.g5.v8.dt.mcore.BinaryQualifiers;
import com._1c.g5.v8.dt.mcore.DateFractions;
import com._1c.g5.v8.dt.mcore.DateQualifiers;
import com._1c.g5.v8.dt.mcore.NumberQualifiers;
import com._1c.g5.v8.dt.mcore.StringQualifiers;
import com._1c.g5.v8.dt.mcore.TypeDescription;
import com._1c.g5.v8.dt.mcore.TypeItem;
import com._1c.g5.v8.dt.mcore.util.McoreUtil;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyRead.Rendered;

/** Keeps the displayed type alternatives distinct from their exact comparison identity. */
final class MetadataTypeIdentity
{
    private MetadataTypeIdentity()
    {
    }

    /** Keeps the comparison identity stable while displaying qualified type alternatives. */
    static Rendered renderTypeDescription(TypeDescription typeDesc)
    {
        EList<TypeItem> types = typeDesc.getTypes();
        if (types == null || types.isEmpty())
        {
            return Rendered.ABSENT;
        }
        StringBuilder sb = new StringBuilder();
        for (TypeItem item : types)
        {
            if (sb.length() > 0)
            {
                sb.append(", "); //$NON-NLS-1$
            }
            String name = McoreUtil.getTypeName(item);
            sb.append(name != null ? name : String.valueOf(item));
        }
        String text = sb.toString();
        String qualifiers = renderQualifiers(typeDesc);
        // The separator is one no 1C type name can carry, so a type list and a qualifier list
        // cannot be read as each other however either of them is spelled.
        return Rendered.of(MetadataTypeLabels.formatTypeDescription(typeDesc),
            qualifiers.isEmpty() ? text : text + " | " + qualifiers); //$NON-NLS-1$
    }

    /**
     * The qualifier half of {@link #renderTypeDescription}: every qualifier group the description
     * holds that says anything, in the order {@code TypeDescription} declares them.
     *
     * @param typeDesc the description to read
     * @return the qualifiers, or an empty string when none of them departs from the default
     */
    private static String renderQualifiers(TypeDescription typeDesc)
    {
        StringBuilder sb = new StringBuilder();
        NumberQualifiers number = typeDesc.getNumberQualifiers();
        if (number != null
            && (number.getPrecision() != 0 || number.getScale() != 0 || number.isNonNegative()))
        {
            appendQualifier(sb, "numberQualifiers(precision=" + number.getPrecision() //$NON-NLS-1$
                + ", scale=" + number.getScale() //$NON-NLS-1$
                + ", nonNegative=" + number.isNonNegative() + ")"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        StringQualifiers string = typeDesc.getStringQualifiers();
        if (string != null && (string.getLength() != 0 || string.isFixed()))
        {
            appendQualifier(sb, "stringQualifiers(length=" + string.getLength() //$NON-NLS-1$
                + ", fixed=" + string.isFixed() + ")"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return appendDateQualifiers(typeDesc, sb);
    }

    private static String appendDateQualifiers(TypeDescription typeDesc, StringBuilder sb)
    {
        DateQualifiers date = typeDesc.getDateQualifiers();
        DateFractions fractions = date == null ? null : date.getDateFractions();
        if (fractions != null && fractions != DateFractions.DATE_TIME)
        {
            appendQualifier(sb, "dateQualifiers(dateFractions=" + fractions.getName() + ")"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        BinaryQualifiers binary = typeDesc.getBinaryQualifiers();
        if (binary != null && (binary.getLength() != 0 || binary.isFixed()))
        {
            appendQualifier(sb, "binaryQualifiers(length=" + binary.getLength() //$NON-NLS-1$
                + ", fixed=" + binary.isFixed() + ")"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return sb.toString();
    }

    private static void appendQualifier(StringBuilder sb, String qualifier)
    {
        if (sb.length() > 0)
        {
            sb.append(", "); //$NON-NLS-1$
        }
        sb.append(qualifier);
    }
}
