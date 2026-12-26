/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.Test;

import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.tools.IMcpTool.ResponseType;
import com.ditrix.edt.mcp.server.utils.DestructiveConsentGate;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

public class MoveMethodsToolTest
{
    private final MoveMethodsTool tool = new MoveMethodsTool();

    private static Map<String, String> arguments()
    {
        return new HashMap<>(Map.of("projectName", "App", "fromFqn", "ОбщийМодуль.Старый",
            "toFqn", "CommonModule.NewModule", "methodNames", "[\"Печать\", \"Send\"]"));
    }

    @Test
    public void wireContractAndDefaults()
    {
        assertEquals("move_methods", tool.getName());
        assertTrue(DestructiveConsentGate.GATED_TOOLS.contains(tool.getName()));
        assertEquals(ResponseType.JSON, tool.getResponseType());
        JsonObject schema = JsonParser.parseString(tool.getInputSchema()).getAsJsonObject();
        assertEquals(Set.of("projectName", "fromFqn", "toFqn", "methodNames", "scope", "callersOnly",
            "confirm", "expectedHash", "disableIndices", "limit", "offset", "waitSeconds"),
            schema.getAsJsonObject("properties").keySet());
        assertEquals(List.of("projectName", "fromFqn", "toFqn", "methodNames"),
            GsonProvider.fromJson(schema.get("required").toString(), List.class));
        assertEquals("string", schema.getAsJsonObject("properties").getAsJsonObject("methodNames")
            .getAsJsonObject("items").get("type").getAsString());
        var output = JsonParser.parseString(tool.getOutputSchema()).getAsJsonObject();
        // An error answer has no status, so only success can be promised.
        assertEquals(List.of("success"), GsonProvider.fromJson(output.get("required").toString(), List.class));
        assertEquals("boolean", output.getAsJsonObject("properties").getAsJsonObject("complete").get("type").getAsString());
        assertEquals("array", output.getAsJsonObject("properties").getAsJsonObject("modules").get("type").getAsString());
        var request = MoveMethodsTool.request(arguments());
        assertEquals(List.of("Печать", "Send"), request.methods());
        assertFalse(request.confirm());
        assertFalse(request.callersOnly());
        assertFalse(request.extensions());
        assertEquals(50, request.limit());
    }

    @Test
    public void refusesAmbiguousInputsBeforeAnyJob()
    {
        invalid("confirm", "true", "expectedHash");
        invalid("confirm", "invalid", "confirm");
        invalid("callersOnly", "invalid", "callersOnly");
        invalid("scope", "workspace", "projectAndExtensions");
        invalid("methodNames", "[]", "methodNames");
        invalid("methodNames", "[\"One\",null]", "array of strings");
        invalid("methodNames", "[\"One\",1]", "array of strings");
        invalid("methodNames", "[\"One\",\"oNe\"]", "twice");
        invalid("methodNames", "[\"Метод\",\"МЕТОД\"]", "twice");
        invalid("methodNames", "[\"bad.name\"]", "identifiers");
        invalid("limit", "0", "limit");
        invalid("offset", "-1", "offset");
        invalid("waitSeconds", "1.5", "waitSeconds");
        invalid("waitSeconds", "-1", "from 0 to 45");
        invalid("disableIndices", "2", "confirm=true");
        invalid("disableIndices", "-1", "move_methods");
        List<String> names = new ArrayList<>();
        for (int i = 0; i < 101; i++) names.add("Name" + i);
        invalid("methodNames", GsonProvider.toJson(names), "at most 100");
    }

    @Test
    public void acceptsTheSameIndexGrammarAsRename()
    {
        var input = arguments();
        input.putAll(Map.of("confirm", "true", "expectedHash", "previewHash", "disableIndices", "0,3",
            "callersOnly", "true", "scope", "projectAndExtensions"));
        var request = MoveMethodsTool.request(input);
        assertEquals(Set.of(0, 3), request.disabled());
        assertEquals("previewHash", request.expected());
        assertTrue(request.confirm());
        assertTrue(request.callersOnly());
        assertTrue(request.extensions());
    }

    private void invalid(String key, String value, String reason)
    {
        var input = arguments();
        input.put(key, value);
        var json = JsonParser.parseString(tool.execute(input)).getAsJsonObject();
        assertFalse(json.toString(), json.get("success").getAsBoolean());
        assertTrue(json.toString(), json.get("error").getAsString().contains(reason));
        assertFalse(json.has("jobId"));
    }
}
