// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.protocol;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.Test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** The one conversion of tools/call arguments into the string map a tool reads (#582). */
public class ToolCallArgumentsTest
{
    @Test
    public void nullsAreDroppedAndComplexValuesBecomeJson()
    {
        Map<String, Object> raw = new LinkedHashMap<>();
        raw.put("a", "x");
        raw.put("b", null);
        raw.put("c", List.of(Map.of("k", "v")));
        raw.put("d", Boolean.TRUE);
        Map<String, String> params = ToolCallArguments.toParams(raw);
        assertEquals("x", params.get("a"));
        assertFalse(params.containsKey("b"));
        assertEquals("[{\"k\":\"v\"}]", params.get("c"));
        assertEquals("true", params.get("d"));
        assertEquals(0, ToolCallArguments.toParams((Map<String, Object>)null).size());
    }

    @Test
    public void jsonObjectKeepsANumbersOwnText()
    {
        JsonObject json = JsonParser.parseString("{\"n\":10,\"s\":\"t\",\"o\":{\"z\":1},\"x\":null}").getAsJsonObject();
        Map<String, String> params = ToolCallArguments.toParams(json);
        assertEquals("10", params.get("n"));
        assertEquals("t", params.get("s"));
        assertEquals("{\"z\":1}", params.get("o"));
        assertFalse(params.containsKey("x"));
        assertEquals(Double.valueOf(10), ToolCallArguments.toArgumentMap(json).get("n"));
    }
}
