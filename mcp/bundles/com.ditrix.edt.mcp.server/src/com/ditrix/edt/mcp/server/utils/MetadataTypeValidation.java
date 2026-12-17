/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.MetadataTypeBuilder.MAX_NUMBER_PRECISION;

import com.google.gson.JsonObject;

/** Checks item qualifiers against the limits of the 1C type system. */
final class MetadataTypeValidation
{
    private static final String LENGTH = "length"; //$NON-NLS-1$
    private static final String FIXED = "fixed"; //$NON-NLS-1$
    private static final String PRECISION = "precision"; //$NON-NLS-1$
    private static final String SCALE = "scale"; //$NON-NLS-1$
    private static final String NON_NEGATIVE = "nonNegative"; //$NON-NLS-1$
    private static final String FRACTIONS = "fractions"; //$NON-NLS-1$

    private MetadataTypeValidation()
    {
    }

    static String validateStringItem(JsonObject item, int index)
    {
        Integer length = null;
        if (item.has(LENGTH))
        {
            length = MetadataTypeJson.strictInt(item.get(LENGTH));
            if (length == null || length.intValue() < 0 || length.intValue() > MetadataTypeShape.MAX_STRING_LENGTH)
            {
                return invalidMember(LENGTH, index,
                    "an integer from 0 to " + MetadataTypeShape.MAX_STRING_LENGTH + " (0 means unlimited)"); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        return validateFixed(item, index, length);
    }

    private static String validateFixed(JsonObject item, int index, Integer length)
    {
        if (item.has(FIXED))
        {
            if (!MetadataTypeJson.isBoolean(item.get(FIXED)))
            {
                return invalidMember(FIXED, index, "true or false"); //$NON-NLS-1$
            }
            if (!item.has(LENGTH))
            {
                return invalidMember(FIXED, index,
                    "true or false together with a 'length' member"); //$NON-NLS-1$
            }
            if (item.get(FIXED).getAsBoolean() && length.intValue() == 0)
            {
                return invalidMember(FIXED, index,
                    "false when 'length' is 0 (unlimited), or true only with a positive 'length'"); //$NON-NLS-1$
            }
        }
        return null;
    }

    static String validateNumberItem(JsonObject item, int index)
    {
        Integer precision = null;
        if (item.has(PRECISION))
        {
            precision = MetadataTypeJson.strictInt(item.get(PRECISION));
            if (precision == null || precision.intValue() < 1
                || precision.intValue() > MAX_NUMBER_PRECISION)
            {
                return invalidMember(PRECISION, index,
                    "an integer from 1 to " + MAX_NUMBER_PRECISION); //$NON-NLS-1$
            }
        }
        String error = validateScale(item, index, precision);
        if (error != null)
        {
            return error;
        }
        return validateSign(item, index, precision);
    }

    private static String validateScale(JsonObject item, int index, Integer precision)
    {
        if (item.has(SCALE))
        {
            Integer scale = MetadataTypeJson.strictInt(item.get(SCALE));
            if (scale == null)
            {
                return invalidMember(SCALE, index, "an integer from 0 to precision"); //$NON-NLS-1$
            }
            if (precision == null)
            {
                return invalidMember(SCALE, index,
                    "an integer from 0 to precision together with a 'precision' member"); //$NON-NLS-1$
            }
            if (scale.intValue() < 0 || scale.intValue() > precision.intValue())
            {
                return invalidMember(SCALE, index,
                    "an integer from 0 to the requested precision (" + precision + ")"); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        return null;
    }

    private static String validateSign(JsonObject item, int index, Integer precision)
    {
        if (item.has(NON_NEGATIVE))
        {
            if (!MetadataTypeJson.isBoolean(item.get(NON_NEGATIVE)))
            {
                return invalidMember(NON_NEGATIVE, index, "true or false"); //$NON-NLS-1$
            }
            if (precision == null)
            {
                return invalidMember(NON_NEGATIVE, index,
                    "true or false together with a 'precision' member"); //$NON-NLS-1$
            }
        }
        return null;
    }

    static String validateDateItem(JsonObject item, int index)
    {
        if (!item.has(FRACTIONS))
        {
            return null;
        }
        String fractions = MetadataTypeJson.jsonString(item.get(FRACTIONS));
        if (fractions == null || !("date".equalsIgnoreCase(fractions.trim()) //$NON-NLS-1$
            || "time".equalsIgnoreCase(fractions.trim()) //$NON-NLS-1$
            || "datetime".equalsIgnoreCase(fractions.trim()))) //$NON-NLS-1$
        {
            return invalidMember(FRACTIONS, index,
                "one of the strings DateTime, Date, or Time"); //$NON-NLS-1$
        }
        return null;
    }

    static String validateRefItem(JsonObject item, int index)
    {
        String ref = MetadataTypeJson.jsonString(item.get("ref")); //$NON-NLS-1$
        if (ref == null || ref.trim().isEmpty())
        {
            return invalidMember("ref", index, //$NON-NLS-1$
                "a non-empty reference target string such as 'Catalog.Products' or 'MoneyAmount' " //$NON-NLS-1$
                    + "for kind 'DefinedType' or 'Characteristic'"); //$NON-NLS-1$
        }
        return null;
    }

    private static String invalidMember(String member, int index, String expected)
    {
        return "Invalid member '" + member + "' in type.types[" + index + "]. Expected " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + expected + "."; //$NON-NLS-1$
    }
}
