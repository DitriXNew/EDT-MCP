/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
// Mirrors com.ditrix.edt.mcp.server.protocol.WireIdsTest of the EDT plugin, which this module does not compile against.
// Everything but this note and the package line is identical to it; MirroredSourcesTest compares the two files.
package com.ditrix.edt.mcp.proxy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.util.List;
import java.util.Map;

import org.junit.Test;

import com.google.gson.JsonParser;

/** The one rule that says which request a JSON-RPC id names. */
public class WireIdsTest
{
    /**
     * An id as a client writes it in a message, and its key ({@code null}: it names no request). The same table
     * pins every mirror of {@link WireIds}; keep the rows identical there.
     */
    static final String[][] VECTORS = {
        // a string is keyed as that string, and never meets a number
        { "\"abc\"", "s:abc" },
        { "\"\"", "s:" },
        { "\"1\"", "s:1" },
        { "\"n:1\"", "s:n:1" },
        // an integral value that fits in a long is keyed by that long, however it is spelled
        { "1", "n:1" },
        { "-7", "n:-7" },
        { "0", "n:0" },
        { "-0", "n:0" },
        { "0.0", "n:0" },
        { "0e5", "n:0" },
        { "100", "n:100" },
        { "100.0", "n:100" },
        { "1e2", "n:100" },
        { "1.00E2", "n:100" },
        { "1e18", "n:1000000000000000000" },
        // 2^53 and 2^53 + 1 are one double and two ids
        { "9007199254740992", "n:9007199254740992" },
        { "9007199254740993", "n:9007199254740993" },
        { "9223372036854775807", "n:9223372036854775807" },
        { "-9223372036854775808", "n:-9223372036854775808" },
        // every other number is keyed by its text: equal values spelled differently are different ids
        { "9223372036854775808", "r:9223372036854775808" },
        { "1e19", "r:1e19" },
        { "1.25", "r:1.25" },
        { "1.250", "r:1.250" },
        { "1e-2", "r:1e-2" },
        { "1.0000000000000000000000000000001", "r:1.0000000000000000000000000000001" },
        { "1e2147483649", "r:1e2147483649" },
        { "100e2147483647", "r:100e2147483647" },
        { "0e99999999999", "r:0e99999999999" },
        // anything else names no request
        { "null", null },
        { "true", null },
        { "false", null },
        { "[]", null },
        { "[1]", null },
        { "{}", null },
        { "{\"id\":1}", null },
    };

    @Test
    public void anIdIsKeyedAsItsClientWroteIt()
    {
        for (String[] vector : VECTORS)
        {
            assertEquals("key of " + vector[0], vector[1], WireIds.key(JsonParser.parseString(vector[0])));
        }
    }

    @Test
    public void anIdBuiltInCodeMeetsTheIdReadFromAMessage()
    {
        assertEquals("s:abc", WireIds.key("abc"));
        assertEquals("n:7", WireIds.key(7));
        assertEquals("n:7", WireIds.key(7L));
        assertEquals("n:7", WireIds.key((short)7));
        assertEquals("n:7", WireIds.key(7.0));
        assertEquals("r:1.25", WireIds.key(1.25));
        assertEquals("r:NaN", WireIds.key(Double.NaN));
        assertEquals("n:9007199254740993", WireIds.key(JsonParser.parseString("9007199254740993").getAsNumber()));
        assertNull(WireIds.key(null));
        assertNull(WireIds.key(Boolean.TRUE));
        assertNull(WireIds.key(List.of("abc")));
        assertNull(WireIds.key(Map.of("id", 1)));
    }

    @Test(timeout = 2000)
    public void aHugeNumberIsKeyedWithoutReadingItsValue()
    {
        // Reading a million digits for their value takes seconds; the key of such a literal is its text.
        String digits = "1".repeat(1_000_000);
        assertEquals("r:" + digits, WireIds.numberKey(digits));
        assertEquals("r:" + digits + ".5e7", WireIds.numberKey(digits + ".5e7"));
    }

    @Test
    public void aLiteralIsReadForItsValueOnlyUpToAFixedLength()
    {
        String sixtyFour = "100." + "0".repeat(60);
        assertEquals("the longest literal still read for its value", "n:100", WireIds.numberKey(sixtyFour));
        assertEquals("one character more is keyed by its text", "r:" + sixtyFour + "0",
            WireIds.numberKey(sixtyFour + "0"));
    }

    @Test
    public void theMarkBoundIsMeasuredOnTheIdItself()
    {
        String longest = "x".repeat(WireIds.MAX_MARK_ID_CHARS);
        assertEquals(WireIds.MAX_MARK_KEY_CHARS, WireIds.key(longest).length());
        assertEquals(WireIds.MAX_MARK_KEY_CHARS, WireIds.numberKey("1." + "0".repeat(WireIds.MAX_MARK_ID_CHARS - 2)).length());
    }
}
