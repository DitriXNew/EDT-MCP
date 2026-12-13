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
    private MetadataTypeValidation()
    {
    }

    static String validateStringItem(JsonObject item, int index)
    {
        Integer length = null;
        if (item.has("length")) //$NON-NLS-1$
        {
            length = MetadataTypeJson.strictInt(item.get("length")); //$NON-NLS-1$
            if (length == null || length.intValue() < 0 || length.intValue() > MetadataTypeShape.MAX_STRING_LENGTH)
            {
                return invalidMember("length", index, //$NON-NLS-1$
                    "an integer from 0 to " + MetadataTypeShape.MAX_STRING_LENGTH + " (0 means unlimited)"); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        return validateFixed(item, index, length);
    }

    private static String validateFixed(JsonObject item, int index, Integer length)
    {
        if (item.has("fixed")) //$NON-NLS-1$
        {
            if (!MetadataTypeJson.isBoolean(item.get("fixed"))) //$NON-NLS-1$
            {
                return invalidMember("fixed", index, "true or false"); //$NON-NLS-1$ //$NON-NLS-2$
            }
            if (!item.has("length")) //$NON-NLS-1$
            {
                return invalidMember("fixed", index, //$NON-NLS-1$
                    "true or false together with a 'length' member"); //$NON-NLS-1$
            }
            if (item.get("fixed").getAsBoolean() && length.intValue() == 0) //$NON-NLS-1$
            {
                return invalidMember("fixed", index, //$NON-NLS-1$
                    "false when 'length' is 0 (unlimited), or true only with a positive 'length'"); //$NON-NLS-1$
            }
        }
        return null;
    }

    static String validateNumberItem(JsonObject item, int index)
    {
        Integer precision = null;
        if (item.has("precision")) //$NON-NLS-1$
        {
            precision = MetadataTypeJson.strictInt(item.get("precision")); //$NON-NLS-1$
            if (precision == null || precision.intValue() < 1
                || precision.intValue() > MAX_NUMBER_PRECISION)
            {
                return invalidMember("precision", index, //$NON-NLS-1$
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
        if (item.has("scale")) //$NON-NLS-1$
        {
            Integer scale = MetadataTypeJson.strictInt(item.get("scale")); //$NON-NLS-1$
            if (scale == null)
            {
                return invalidMember("scale", index, "an integer from 0 to precision"); //$NON-NLS-1$ //$NON-NLS-2$
            }
            if (precision == null)
            {
                return invalidMember("scale", index, //$NON-NLS-1$
                    "an integer from 0 to precision together with a 'precision' member"); //$NON-NLS-1$
            }
            if (scale.intValue() < 0 || scale.intValue() > precision.intValue())
            {
                return invalidMember("scale", index, //$NON-NLS-1$
                    "an integer from 0 to the requested precision (" + precision + ")"); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        return null;
    }

    private static String validateSign(JsonObject item, int index, Integer precision)
    {
        if (item.has("nonNegative")) //$NON-NLS-1$
        {
            if (!MetadataTypeJson.isBoolean(item.get("nonNegative"))) //$NON-NLS-1$
            {
                return invalidMember("nonNegative", index, "true or false"); //$NON-NLS-1$ //$NON-NLS-2$
            }
            if (precision == null)
            {
                return invalidMember("nonNegative", index, //$NON-NLS-1$
                    "true or false together with a 'precision' member"); //$NON-NLS-1$
            }
        }
        return null;
    }

    static String validateDateItem(JsonObject item, int index)
    {
        if (!item.has("fractions")) //$NON-NLS-1$
        {
            return null;
        }
        String fractions = MetadataTypeJson.jsonString(item.get("fractions")); //$NON-NLS-1$
        if (fractions == null || !("date".equalsIgnoreCase(fractions.trim()) //$NON-NLS-1$
            || "time".equalsIgnoreCase(fractions.trim()) //$NON-NLS-1$
            || "datetime".equalsIgnoreCase(fractions.trim()))) //$NON-NLS-1$
        {
            return invalidMember("fractions", index, //$NON-NLS-1$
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
