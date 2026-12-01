/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

// Mirrors com.ditrix.edt.mcp.server.protocol.WireIds of the EDT plugin, which this module does not compile against.
// Everything but this note and the package line is identical to it; MirroredSourcesTest compares the two files.
package com.ditrix.edt.mcp.proxy;

import java.math.BigDecimal;

import com.google.gson.JsonElement;
import com.google.gson.JsonPrimitive;

/**
 * The key of a JSON-RPC request id: what a cancellation, a duplicate check and a call registry compare to decide
 * which request an id names. Every transport keys through here, so one id names one request on all of them.
 *
 * <p>The key is built from the id as the client wrote it. A {@code double} cannot stand in for it:
 * {@code 9007199254740992} and {@code 9007199254740993} are one double and two ids.
 *
 * <ul>
 * <li>A string is keyed as that string.</li>
 * <li>A number whose value is integral and fits in a {@code long} is keyed by that {@code long}, so {@code 100},
 * {@code 100.0} and {@code 1e2} share a key.</li>
 * <li>Every other number is keyed by its text. A client names a request by repeating its own id, so the spelling
 * matches; equal exotic spellings such as {@code 1e2147483649} and {@code 100e2147483647} deliberately do not
 * share a key.</li>
 * <li>{@code null}, a boolean, an array and an object name no request and have no key.</li>
 * </ul>
 *
 * <p>Total: nothing is expanded and nothing throws, whatever the id.
 */
public final class WireIds
{
    /** The longest id an early-cancellation mark keeps, in characters of the id itself. */
    public static final int MAX_MARK_ID_CHARS = 1024;

    private static final String STRING = "s:"; //$NON-NLS-1$

    private static final String LONG = "n:"; //$NON-NLS-1$

    private static final String TEXT = "r:"; //$NON-NLS-1$

    /** {@link #MAX_MARK_ID_CHARS} as a bound on a key: a key is its id behind a type prefix of this fixed length. */
    public static final int MAX_MARK_KEY_CHARS = MAX_MARK_ID_CHARS + STRING.length();

    /**
     * The longest number literal read for its value. A {@code long} needs 20 characters and spellings such as
     * {@code 100.0} a few more; reading a longer one costs time that grows with the square of its digits.
     */
    private static final int MAX_NUMBER_CHARS = 64;

    private WireIds()
    {
        // Utility class
    }

    /**
     * Keys a request id.
     *
     * @param id the id: a {@link JsonElement} of a parsed message, or a {@link String} or {@link Number} taken
     *        from one. A number must print the literal it was read from; a {@code Double} that Gson made of the
     *        literal has already lost it
     * @return the key, or {@code null} when the value is not a string or a number
     */
    public static String key(Object id)
    {
        if (id instanceof JsonPrimitive primitive)
        {
            if (primitive.isNumber())
            {
                return numberKey(primitive.getAsString());
            }
            return primitive.isString() ? STRING + primitive.getAsString() : null;
        }
        if (id instanceof String text)
        {
            return STRING + text;
        }
        return id instanceof Number number ? numberKey(number.toString()) : null;
    }

    /**
     * Keys a number by its literal.
     *
     * @param literal the number as written
     * @return its key
     */
    static String numberKey(String literal)
    {
        if (literal.length() <= MAX_NUMBER_CHARS)
        {
            try
            {
                BigDecimal value = new BigDecimal(literal);
                if (value.signum() == 0)
                {
                    return LONG + 0;
                }
                // At most 19 integer digits: anything longer cannot be a long, and is never expanded to find out.
                if ((long)value.precision() - value.scale() <= 19)
                {
                    return LONG + value.longValueExact();
                }
            }
            catch (ArithmeticException | NumberFormatException e)
            {
                // a fraction, a long overflow or an exponent beyond BigDecimal: keyed by its text below
            }
        }
        return TEXT + literal;
    }
}
