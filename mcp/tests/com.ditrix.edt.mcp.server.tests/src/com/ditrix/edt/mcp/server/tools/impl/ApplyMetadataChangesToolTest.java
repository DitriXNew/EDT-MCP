// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import com.ditrix.edt.mcp.server.tools.IMcpTool.ResponseType;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** The mandatory contract of the apply_metadata_changes tool surface (#582). */
public class ApplyMetadataChangesToolTest
{
    private final ApplyMetadataChangesTool tool = new ApplyMetadataChangesTool();

    @Test
    public void nameJsonResponseAndGuidePointer()
    {
        assertEquals("apply_metadata_changes", tool.getName());
        assertEquals(ResponseType.JSON, tool.getResponseType());
        assertTrue(tool.getDescription().contains("get_tool_guide('apply_metadata_changes')"));
        assertTrue(tool.getDescription().contains("retry.remainingOperations"));
        assertFalse("the tool says nothing about an atomic mode", tool.getDescription().toLowerCase().contains("continueonerror"));
        assertNotNull(tool.getGuide());
        assertFalse(tool.getGuide().isEmpty());
    }

    @Test
    public void schemaDeclaresTheBatchLevelPropertiesAndDoesNotCopyTheStepSchemas()
    {
        JsonObject schema = JsonParser.parseString(tool.getInputSchema()).getAsJsonObject();
        JsonObject properties = schema.getAsJsonObject("properties");
        assertEquals(java.util.Set.of("projectName", "operations", "confirm", "expectedHash", "waitForReadySeconds",
            "waitSeconds"), properties.keySet());
        JsonArray required = schema.getAsJsonArray("required");
        assertEquals("[\"projectName\",\"operations\"]", required.toString());
        JsonObject operations = properties.getAsJsonObject("operations");
        assertEquals(1, operations.get("minItems").getAsInt());
        assertEquals(50, operations.get("maxItems").getAsInt());
        JsonObject item = operations.getAsJsonObject("items");
        assertEquals("[\"create\",\"modify\",\"delete\"]",
            item.getAsJsonObject("properties").getAsJsonObject("action").getAsJsonArray("enum").toString());
        assertTrue("other keys are the delegated tool's own", item.get("additionalProperties").getAsBoolean());
        assertFalse("atomic does not exist", properties.has("atomic"));
        assertFalse(properties.has("continueOnError"));
        assertTrue("the schema stays small: it is not a copy of three tools", tool.getInputSchema().length() < 3500);
    }

    @Test
    public void outputSchemaNamesTheStopFacts()
    {
        JsonObject properties = JsonParser.parseString(tool.getOutputSchema()).getAsJsonObject()
            .getAsJsonObject("properties");
        for (String key : new String[] {"success", "jobId", "status", "contentHash", "completedSteps", "failedStep",
            "notExecutedSteps", "outcomeUnknownSteps", "steps", "retry", "persistenceState", "errors"})
        {
            assertTrue(key, properties.has(key));
        }
    }

    @Test
    public void destructiveNotReadOnlyClosedWorld()
    {
        assertEquals(Boolean.TRUE, tool.getAnnotations().getDestructiveHint());
        assertEquals(Boolean.FALSE, tool.getAnnotations().getReadOnlyHint());
        assertEquals(Boolean.FALSE, tool.getAnnotations().getOpenWorldHint());
    }
}
