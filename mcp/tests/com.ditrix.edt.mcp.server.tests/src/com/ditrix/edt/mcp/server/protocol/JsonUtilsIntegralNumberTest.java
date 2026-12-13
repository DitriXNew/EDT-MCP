/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.protocol;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

/** Exact integral text parsing, independent of the transport's number rendering. */
public class JsonUtilsIntegralNumberTest
{
    @Test
    public void everyWholeNumberRenderingIsAccepted()
    {
        for (String raw : new String[] {"2", "2.0", "2e0", " 2 ", "+2"})
        {
            assertEquals(raw, Long.valueOf(2), JsonNumbers.parseIntegralLong(raw));
            assertEquals(raw, Integer.valueOf(2), JsonNumbers.parseIntegralInt(raw));
        }
        assertEquals(Long.valueOf(10000000), JsonNumbers.parseIntegralLong("1.0E7"));
        assertEquals(Integer.valueOf(10000000), JsonNumbers.parseIntegralInt("1.0E7"));
        assertEquals(Long.valueOf(0), JsonNumbers.parseIntegralLong("-0.0"));
        assertEquals(Integer.valueOf(0), JsonNumbers.parseIntegralInt("-0.0"));
    }

    @Test
    public void fractionsNonFiniteAndNonNumericValuesAreRefused()
    {
        for (String raw : new String[] {"2.5", "NaN", "Infinity", "-Infinity", "abc", "", " ",
            "1d", "1f", "0x1.0p0", null})
        {
            assertNull(raw, JsonNumbers.parseIntegralLong(raw));
            assertNull(raw, JsonNumbers.parseIntegralInt(raw));
        }
    }

    @Test
    public void longBoundariesAreExact()
    {
        assertEquals(Long.valueOf(Long.MAX_VALUE), JsonNumbers.parseIntegralLong("9223372036854775807.0"));
        assertEquals(Long.valueOf(Long.MIN_VALUE), JsonNumbers.parseIntegralLong("-9223372036854775808.0"));
        assertNull(JsonNumbers.parseIntegralLong("9223372036854775808"));
        assertNull(JsonNumbers.parseIntegralLong("-9223372036854775809.0"));
        assertEquals(Long.valueOf(9007199254740993L), JsonNumbers.parseIntegralLong("9007199254740993.0"));
    }

    @Test
    public void intBoundariesAreExact()
    {
        assertEquals(Integer.valueOf(Integer.MAX_VALUE), JsonNumbers.parseIntegralInt("2147483647.0"));
        assertEquals(Integer.valueOf(Integer.MIN_VALUE), JsonNumbers.parseIntegralInt("-2147483648.0"));
        assertNull(JsonNumbers.parseIntegralInt("2147483648.0"));
        assertNull(JsonNumbers.parseIntegralInt("-2147483649.0"));
    }

    @Test
    public void canonicalTextRewritesOnlyDecimalAndExponentWholeNumbers()
    {
        String[][] cases = {{"65536.0", "65536"}, {"1.0E7", "10000000"}, {"2e0", "2"},
            {"-0.0", "0"}, {" 2.0 ", "2"}, {"+5", "+5"}, {"007", "007"}, {" 5 ", " 5 "},
            {"2.5", "2.5"}, {"abc", "abc"}, {"NaN", "NaN"}, {"Infinity", "Infinity"},
            {"9.3E18", "9.3E18"}, {"9223372036854775808.0", "9223372036854775808.0"},
            {"9223372036854775807.0", "9223372036854775807"}};
        for (String[] pair : cases)
        {
            assertEquals(pair[0], pair[1], JsonNumbers.canonicalIntegerText(pair[0]));
        }
        assertNull(JsonNumbers.canonicalIntegerText(null));
    }

    @Test(timeout = 2000)
    public void overlongTokensAreRefusedPromptlyAndEchoedVerbatim()
    {
        for (String raw : new String[] {"9".repeat(5000), "0." + "0".repeat(4998)})
        {
            assertNull(JsonNumbers.parseIntegralLong(raw));
            assertNull(JsonNumbers.parseIntegralInt(raw));
            assertEquals(raw, JsonNumbers.canonicalIntegerText(raw));
        }
    }

    @Test
    public void lengthLimitAppliesToTrimmedText()
    {
        String boundary = "2." + "0".repeat(62); // a 64-character JSON number
        assertEquals(Long.valueOf(2), JsonNumbers.parseIntegralLong("  " + boundary + "  "));
        assertEquals(Integer.valueOf(2), JsonNumbers.parseIntegralInt("  " + boundary + "  "));
        assertNull(JsonNumbers.parseIntegralLong(boundary + "0"));
        assertNull(JsonNumbers.parseIntegralInt(boundary + "0"));
        String decimalBoundary = "0." + "0".repeat(62);
        assertEquals("0", JsonNumbers.canonicalIntegerText(decimalBoundary));
        assertEquals(decimalBoundary + "0", JsonNumbers.canonicalIntegerText(decimalBoundary + "0"));
    }

    @Test(timeout = 2000)
    public void plainDecimalDigitsHaveNoLengthCap()
    {
        String padded = "0".repeat(69) + "2";
        for (String raw : new String[] {padded, "+" + padded, " " + padded + " ",
            "0".repeat(4999) + "2"})
        {
            assertEquals(raw, Long.valueOf(2), JsonNumbers.parseIntegralLong(raw));
            assertEquals(raw, Integer.valueOf(2), JsonNumbers.parseIntegralInt(raw));
            assertEquals(raw, JsonNumbers.canonicalIntegerText(raw));
        }
        assertEquals(Long.valueOf(-2), JsonNumbers.parseIntegralLong("-" + padded));
        assertEquals(Integer.valueOf(-2), JsonNumbers.parseIntegralInt("-" + padded));
        assertEquals(Long.valueOf(Long.MAX_VALUE), JsonNumbers.parseIntegralLong(
            "0".repeat(70) + Long.MAX_VALUE));
        assertEquals(Long.valueOf(Long.MIN_VALUE), JsonNumbers.parseIntegralLong(
            "-" + "0".repeat(70) + "9223372036854775808"));
        assertEquals(Integer.valueOf(Integer.MAX_VALUE), JsonNumbers.parseIntegralInt(
            "0".repeat(70) + Integer.MAX_VALUE));
        assertEquals(Integer.valueOf(Integer.MIN_VALUE), JsonNumbers.parseIntegralInt(
            "-" + "0".repeat(70) + "2147483648"));
        assertNull(JsonNumbers.parseIntegralLong("0".repeat(70) + "9223372036854775808"));
        assertNull(JsonNumbers.parseIntegralInt("0".repeat(70) + "2147483648"));
    }

    @Test
    public void overlongTransportRenderingsStayRefusedAndUnchanged()
    {
        for (String raw : new String[] {"0".repeat(67) + "2.0", "0".repeat(67) + "2e0"})
        {
            assertEquals(70, raw.length());
            assertNull(raw, JsonNumbers.parseIntegralLong(raw));
            assertNull(raw, JsonNumbers.parseIntegralInt(raw));
            assertEquals(raw, JsonNumbers.canonicalIntegerText(raw));
        }
    }

    @Test(timeout = 2000)
    public void extremeExponentsAreBounded()
    {
        assertNull(JsonNumbers.parseIntegralLong("1e999999999"));
        assertNull(JsonNumbers.parseIntegralInt("1e999999999"));
        assertEquals("1e999999999", JsonNumbers.canonicalIntegerText("1e999999999"));
        assertNull(JsonNumbers.parseIntegralLong("1e-999999999"));
        assertEquals("1e-999999999", JsonNumbers.canonicalIntegerText("1e-999999999"));
    }

    @Test
    public void aDecimalOrExponentRenderingMustBeAJsonNumber()
    {
        for (String raw : new String[] {"2.", "+2.0", "02.0", ".2e1", "2.e0", "2e", "-.5e1", "+2e0", "00.0"})
        {
            assertNull(raw, JsonNumbers.parseIntegralLong(raw));
            assertNull(raw, JsonNumbers.parseIntegralInt(raw));
            assertEquals(raw, raw, JsonNumbers.canonicalIntegerText(raw));
        }
        for (String raw : new String[] {"2.0", "2e0", "2E+0", "20e-1", "-2.0", "0.0", "1.0E7"})
        {
            Long expected = Long.valueOf(new java.math.BigDecimal(raw).longValueExact());
            assertEquals(raw, expected, JsonNumbers.parseIntegralLong(raw));
        }
    }

    @Test
    public void theLenientExactReaderKeepsTheBigDecimalSpellings()
    {
        for (String raw : new String[] {"2.", "+2.0", "02.0", ".2e1", "2", "2.0", " 2 "})
        {
            assertEquals(raw, Long.valueOf(2), JsonNumbers.parseExactDecimalLong(raw));
        }
        for (String raw : new String[] {"2.5", "abc", "", null, "1e999999999"})
        {
            assertNull(raw, JsonNumbers.parseExactDecimalLong(raw));
        }
    }
}
