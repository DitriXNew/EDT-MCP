/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.*;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.Test;

import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool.ResponseType;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

public class CloneMetadataSetToolTest
{
    private static Map<String, String> params(String... keyValues)
    {
        Map<String, String> result = new HashMap<>();
        result.put("projectName", "Source");
        result.put("targetProjectName", "Target");
        result.put("fqns", "[\"Catalog.Old_Items\",\"CommonModule.Old_Utils\"]");
        for (int i = 0; i < keyValues.length; i += 2)
        {
            result.put(keyValues[i], keyValues[i + 1]);
        }
        return result;
    }

    private static String refusal(Map<String, String> params)
    {
        String result = new CloneMetadataSetTool().execute(params);
        assertTrue(result, ToolResult.isErrorPayload(result));
        return result;
    }

    @Test
    public void declaresContract()
    {
        CloneMetadataSetTool tool = new CloneMetadataSetTool();
        assertEquals("clone_metadata_set", tool.getName());
        assertEquals(CloneMetadataSetTool.NAME, tool.getName());
        assertEquals(ResponseType.JSON, tool.getResponseType());
        assertTrue(tool.getDescription().contains("without confirm"));
        assertTrue(tool.getDescription().contains("get_tool_guide('clone_metadata_set')"));
        JsonObject schema = JsonParser.parseString(tool.getInputSchema()).getAsJsonObject();
        List<String> required = new ArrayList<>();
        schema.getAsJsonArray("required").forEach(element -> required.add(element.getAsString()));
        assertEquals(List.of("projectName", "targetProjectName", "fqns"), required);
        JsonObject properties = schema.getAsJsonObject("properties");
        assertEquals(7, properties.size());
        assertEquals("array", properties.getAsJsonObject("fqns").get("type").getAsString());
        for (String name : List.of("fromPrefix", "toPrefix", "confirm", "expectedHash"))
        {
            assertTrue(name, properties.has(name));
        }
        String output = tool.getOutputSchema();
        for (String member : List.of("unmatchedPrefixedNames", "moduleRewrites", "renames", "addToSet",
            "missingReferences", "contentHash", "persisted"))
        {
            assertTrue(member, output.contains(member));
        }
    }

    @Test
    public void missingArgumentsRefusedWithoutWorkbench()
    {
        String result = new CloneMetadataSetTool().execute(Map.of());
        assertTrue(ToolResult.isErrorPayload(result));
        assertTrue(result.contains("projectName"));
        Map<String, String> noFqns = params();
        noFqns.remove("fqns");
        assertTrue(refusal(noFqns).contains("fqns"));
        Map<String, String> noTarget = params();
        noTarget.remove("targetProjectName");
        assertTrue(refusal(noTarget).contains("targetProjectName"));
    }

    @Test
    public void refusesSameProjectAndBlankTarget()
    {
        assertTrue(refusal(params("targetProjectName", "Source")).contains("clone_metadata_object"));
        assertTrue(refusal(params("targetProjectName", " ")).contains("targetProjectName"));
    }

    @Test
    public void refusesBadObjectLists()
    {
        assertTrue(refusal(params("fqns", "[]")).contains("fqns"));
        assertTrue(refusal(params("fqns", "[\"AccumulationRegister.X\"]")).contains("Catalog.Name"));
        assertTrue(refusal(params("fqns", "[\"Catalog.A\",\"Справочник.a\"]"))
            .contains("more than once"));
        StringBuilder many = new StringBuilder("[");
        for (int i = 0; i <= CloneMetadataSetTool.MAX_OBJECTS; i++)
        {
            many.append(i == 0 ? "" : ",").append("\"Catalog.C").append(i).append('"');
        }
        String result = refusal(params("fqns", many.append(']').toString()));
        assertTrue(result, result.contains(String.valueOf(CloneMetadataSetTool.MAX_OBJECTS)));
    }

    @Test
    public void refusesBadPrefixes()
    {
        assertTrue(refusal(params("fromPrefix", "Old_")).contains("together"));
        assertTrue(refusal(params("toPrefix", "New_")).contains("together"));
        assertTrue(refusal(params("fromPrefix", "Old_", "toPrefix", "OLD_")).contains("same"));
        assertTrue(refusal(params("fromPrefix", "Old_", "toPrefix", "1New")).contains("Invalid prefix"));
        assertTrue(refusal(params("fromPrefix", "", "toPrefix", "New_")).contains("Invalid prefix"));
        assertTrue(refusal(params("fromPrefix", "Old-", "toPrefix", "New_")).contains("Invalid prefix"));
    }

    @Test
    public void confirmRequiresHashBeforeProjectAccess()
    {
        String result = refusal(params("fromPrefix", "Old_", "toPrefix", "New_", "confirm", "true"));
        assertTrue(result.contains("expectedHash"));
    }

    @Test
    public void acceptsCyrillicPrefixesAndRussianTypeTokens()
    {
        assertNull(CloneMetadataSetTool.requestError("Source", "Target",
            List.of("Справочник.Доп_Вид", "CommonModule.X"),
            true, "Доп_", true, "ИИ_", false, null));
        assertNull(CloneMetadataSetTool.requestError("Source", "Target", List.of("Catalog.A"),
            false, null, false, null, true, "abc"));
    }

    @Test
    public void partialSetNamesEveryObjectAndTheRecoveryFlag()
    {
        JsonObject committed = JsonParser.parseString(CloneMetadataObjectTool.partialSet(
            List.of("Catalog.New_A", "Role.New_B"), "export failed.", "warn", true).toJson()).getAsJsonObject();
        assertTrue(committed.get("mutationCommitted").getAsBoolean());
        assertFalse(committed.has("mutationOutcomeUnknown"));
        assertEquals(2, committed.getAsJsonArray("fqns").size());
        assertTrue(committed.get("error").getAsString().contains("resync_to_disk"));
        assertFalse(committed.get("error").getAsString().contains(".."));
        JsonObject unknown = JsonParser.parseString(CloneMetadataObjectTool.partialSet(
            List.of(), "boom", null, false).toJson()).getAsJsonObject();
        assertTrue(unknown.get("mutationOutcomeUnknown").getAsBoolean());
        assertTrue(unknown.get("error").getAsString().contains("Do not repeat confirm"));
    }
}
