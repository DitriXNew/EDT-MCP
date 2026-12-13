/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import com._1c.g5.v8.dt.mcore.BinaryQualifiers;
import com._1c.g5.v8.dt.mcore.DateQualifiers;
import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.mcore.NumberQualifiers;
import com._1c.g5.v8.dt.mcore.StringQualifiers;
import com._1c.g5.v8.dt.mcore.TypeDescription;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.Qualifiers;

/** Converts between detached qualifier values and the typed EMF model. */
final class AdoptedQualifierValues
{
    private AdoptedQualifierValues()
    {
    }

    static void applyTo(TypeDescription description, Qualifiers values)
    {
        if (values.stringLength != null)
        {
            StringQualifiers q = McoreFactory.eINSTANCE.createStringQualifiers();
            q.setLength(values.stringLength);
            q.setFixed(values.stringFixed);
            description.setStringQualifiers(q);
        }
        if (values.numberPrecision != null)
        {
            NumberQualifiers q = McoreFactory.eINSTANCE.createNumberQualifiers();
            q.setPrecision(values.numberPrecision);
            q.setScale(values.numberScale);
            q.setNonNegative(values.numberNonNegative);
            description.setNumberQualifiers(q);
        }
        if (values.dateFractions != null)
        {
            DateQualifiers q = McoreFactory.eINSTANCE.createDateQualifiers();
            q.setDateFractions(values.dateFractions);
            description.setDateQualifiers(q);
        }
        if (values.binaryLength != null)
        {
            BinaryQualifiers q = McoreFactory.eINSTANCE.createBinaryQualifiers();
            q.setLength(values.binaryLength);
            q.setFixed(values.binaryFixed);
            description.setBinaryQualifiers(q);
        }
    }

    static Qualifiers of(StringQualifiers string, NumberQualifiers number, DateQualifiers date,
        BinaryQualifiers binary)
    {
        return new Qualifiers(string == null ? null : Integer.valueOf(string.getLength()),
            string == null ? null : Boolean.valueOf(string.isFixed()),
            number == null ? null : Integer.valueOf(number.getPrecision()),
            number == null ? null : Integer.valueOf(number.getScale()),
            number == null ? null : Boolean.valueOf(number.isNonNegative()),
            date == null ? null : date.getDateFractions(),
            binary == null ? null : Integer.valueOf(binary.getLength()),
            binary == null ? null : Boolean.valueOf(binary.isFixed()));
    }
}
