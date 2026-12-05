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

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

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

    /**
     * Gson's lenient reader takes a number literal it gives up on for an unquoted string, which cannot be told from
     * the quoted string of the same characters once it is parsed: one longer than its buffer of 1024 characters, and
     * one whose integer digits wrap a {@code long} around to 0 before the last of them. A string of the form of such a
     * number names no request; any other string is a string as any other.
     */
    @Test
    public void aStringThatMayHaveBeenAnUnreadableNumberNamesNoRequest()
    {
        assertNull(WireIds.key(new JsonPrimitive("1".repeat(1024))));
        assertNull(WireIds.key("1".repeat(1024)));
        assertNull(WireIds.key("-" + "1".repeat(1023)));
        assertNull(WireIds.key("1." + "0".repeat(1022)));
        assertNull(WireIds.key("-1.5E+" + "7".repeat(1018)));
        assertNull("2^64 and one more digit", WireIds.key("184467440737095516160"));
        assertNull(WireIds.key("-184467440737095516165.5e3"));
        assertEquals("2^64 itself is read", "s:18446744073709551616", WireIds.key("18446744073709551616"));
        assertEquals("s:" + "1".repeat(1023), WireIds.key("1".repeat(1023)));
        assertEquals("s:" + "x".repeat(1025), WireIds.key("x".repeat(1025)));
        assertEquals("not a JSON number: a leading zero", "s:0" + "1".repeat(1023), WireIds.key("0" + "1".repeat(1023)));
        assertEquals("not a JSON number: a dot without digits", "s:1." + "e".repeat(1022),
            WireIds.key("1." + "e".repeat(1022)));
    }

    /**
     * Differential: what Gson made of the id of {@code {"id":<literal>}} against its key. A literal is refused
     * exactly when Gson could not read it as a number, so the rule is checked against the parser, not against itself.
     */
    @Test
    public void aNumberIsRefusedExactlyWhenGsonCouldNotReadIt()
    {
        List<String> literals = List.of("1".repeat(1023), "1".repeat(1024), "1".repeat(1025), "1".repeat(4096),
            "-" + "1".repeat(1022), "-" + "1".repeat(1023), "1." + "0".repeat(1021), "1." + "0".repeat(1022),
            "-0." + "5".repeat(1020), "-0." + "5".repeat(1021), "1e" + "1".repeat(1021), "1E+" + "1".repeat(1021),
            "1" + "5".repeat(1019) + "e-5", "1" + "5".repeat(1020) + "e-5", "18446744073709551616",
            "184467440737095516160", "-1844674407370955161600.25", "1" + "0".repeat(64), "1" + "0".repeat(65),
            "1" + "0".repeat(100) + "e5", "36893488147419103232", "368934881474191032321");
        int refused = 0;
        for (String literal : literals)
        {
            JsonElement id = JsonParser.parseString("{\"id\":" + literal + "}").getAsJsonObject().get("id");
            boolean readAsAString = id.getAsJsonPrimitive().isString();
            assertEquals(literal.length() + " characters, read as a " + (readAsAString ? "string" : "number"),
                readAsAString, WireIds.key(id) == null);
            refused += readAsAString ? 1 : 0;
        }
        assertEquals("the literals on both sides of each bound", 13, refused);
    }
}
