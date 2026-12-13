/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.protocol;

import java.math.BigDecimal;
import java.util.Map;

/** Exact JSON number parsing and integer range checks for MCP arguments. */
public final class JsonNumbers
{
    private JsonNumbers()
    {
    }

    /**
     * Reads an exact whole number from text, including a decimal or exponent rendering such as
     * {@code "2.0"} or {@code "1.0E7"}. Null, blank, fractional, non-finite, non-numeric and
     * out-of-range values return {@code null}. Plain decimal digits with an optional sign have no
     * length cap; a decimal/exponent rendering must be a JSON number (so {@code "2."}, {@code "+2.0"},
     * {@code "02.0"} and {@code ".2e1"} are refused) of at most 64 trimmed characters.
     * <p>
     * The received digits are read exactly. A JSON number at or above 2^53 may already have been
     * rounded by its transport Double; callers handing out such ids keep their own precision gate.
     *
     * @param raw the number text, may be {@code null}
     * @return the whole number within {@code long}, or {@code null}
     */
    public static Long parseIntegralLong(String raw)
    {
        if (raw == null)
        {
            return null;
        }
        String text = raw.trim();
        try
        {
            if (text.indexOf('.') < 0 && text.indexOf('e') < 0 && text.indexOf('E') < 0)
            {
                return Long.valueOf(Long.parseLong(text));
            }
            if (!isJsonDecimalRendering(text))
            {
                return null;
            }
            return Long.valueOf(new BigDecimal(text).longValueExact());
        }
        catch (NumberFormatException | ArithmeticException e)
        {
            return null;
        }
    }

    /**
     * Reads a whole number with the same exact rules as {@link #parseIntegralLong(String)},
     * restricted to {@code int}.
     *
     * @param raw the number text, may be {@code null}
     * @return the whole number within {@code int}, or {@code null}
     */
    public static Integer parseIntegralInt(String raw)
    {
        if (raw == null)
        {
            return null;
        }
        String text = raw.trim();
        try
        {
            if (text.indexOf('.') < 0 && text.indexOf('e') < 0 && text.indexOf('E') < 0)
            {
                return Integer.valueOf(Integer.parseInt(text));
            }
            if (!isJsonDecimalRendering(text))
            {
                return null;
            }
            return Integer.valueOf(new BigDecimal(text).intValueExact());
        }
        catch (NumberFormatException | ArithmeticException e)
        {
            return null;
        }
    }

    /** A JSON number (RFC 8259), the only shape a transport renders, short enough to construct a decimal of. */
    private static boolean isJsonDecimalRendering(String text)
    {
        return WireIds.isReadableJsonNumber(text);
    }

    /**
     * Reads any exact whole decimal within {@code long} the way {@link BigDecimal} spells it (for
     * example {@code "+2"}, {@code "2."}, {@code "2.50e1"}); {@code null} for null, empty, fractional,
     * non-numeric or out-of-range text. This is the lenient reader of the tools that always parsed
     * through BigDecimal; a reader that used to accept only integers uses {@link #parseIntegralLong}.
     *
     * @param raw the number text, may be {@code null}
     * @return the whole number within {@code long}, or {@code null}
     */
    public static Long parseExactDecimalLong(String raw)
    {
        if (raw == null || raw.isEmpty())
        {
            return null;
        }
        try
        {
            return Long.valueOf(new BigDecimal(raw.trim()).longValueExact());
        }
        catch (NumberFormatException | ArithmeticException e)
        {
            return null;
        }
    }

    /**
     * Renders a whole number within {@code long} as digits only when the input contains a decimal
     * point or exponent marker. Thus {@code "2.0"}, {@code "1.0E7"} and {@code "-0.0"} become
     * {@code "2"}, {@code "10000000"} and {@code "0"}, while {@code "+5"} and {@code "007"}
     * stay verbatim. Other text, including integral values beyond {@code long} or decimal/exponent
     * text beyond the parsing length limit, stays unchanged.
     * Conversion is bounded: exact long parsing refuses huge exponents before expanding digits.
     *
     * @param raw the original text, may be {@code null}
     * @return the text for an echo or selector
     */
    public static String canonicalIntegerText(String raw)
    {
        if (raw == null || raw.indexOf('.') < 0 && raw.indexOf('e') < 0 && raw.indexOf('E') < 0)
        {
            return raw;
        }
        Long value = parseIntegralLong(raw);
        return value == null ? raw : value.toString();
    }

    /**
     * Extracts a long argument from params map.
     * Handles JSON number strings like "42.0" by parsing via double first.
     *
     * @param params the params map
     * @param argumentName the argument name to extract
     * @param defaultValue the default value if not found or invalid
     * @return long value or default
     */
    public static long extractLongArgument(Map<String, String> params, String argumentName, long defaultValue)
    {
        if (params == null || argumentName == null)
        {
            return defaultValue;
        }

        String value = params.get(argumentName);
        if (value == null || value.isEmpty())
        {
            return defaultValue;
        }

        try
        {
            double d = Double.parseDouble(value.trim());
            if (d != Math.floor(d) || d < Long.MIN_VALUE || d > Long.MAX_VALUE)
            {
                return defaultValue;
            }
            return (long) d;
        }
        catch (NumberFormatException e)
        {
            return defaultValue;
        }
    }

    /** Reads an optional exact integer; invalid supplied values never use the default. */
    public static int extractStrictInt(Map<String, String> params, String name,
        int defaultValue, int min, int max)
    {
        if (params == null || !params.containsKey(name))
        {
            return defaultValue;
        }
        String raw = params.get(name);
        Integer value = parseIntegralInt(raw);
        if (value == null || value < min || value > max)
        {
            throw new IllegalArgumentException(name + "='" + (value == null ? raw : value) + "' must be an integer in "
                + min + ".." + max + "; retry with a valid value.");
        }
        return value;
    }
}
