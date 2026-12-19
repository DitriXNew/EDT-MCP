/** Copyright (c) 2026 DitriX. Licensed under AGPL-3.0-or-later. */
package com.ditrix.edt.mcp.proxy;

import static org.junit.Assert.*;

import java.util.List;

import org.junit.Test;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

/** Compatibility of workspace identity across the supported MCP content channels. */
public class WorkspaceRoutingTest
{
    @Test
    public void plainTextMachinePayloadRetainsWorkspaceIdentity()
    {
        String id = "Workspace | branch~3fa1";
        JsonObject payload = Json.parseObject("{\"success\":true,\"projects\":[{\"name\":\"ERP\"}]}");
        payload.addProperty(WorkspaceRouting.WORKSPACE, id);
        JsonObject result = new JsonObject();
        result.add("content", JsonRpc.textContent(payload.toString()));
        assertEquals(id, ProjectListing.ofResult(result).workspace());
        JsonObject envelope = new JsonObject();
        envelope.add("result", result);
        JsonObject merged = Json.parseObject(FanOutTest.merge(List.of(envelope.toString()), 1, true));
        JsonObject textPayload = Json.parseObject(merged.getAsJsonObject("result").getAsJsonArray("content")
            .get(0).getAsJsonObject().get("text").getAsString());
        assertEquals(id, textPayload.getAsJsonArray("projects").get(0).getAsJsonObject()
            .get(WorkspaceRouting.WORKSPACE).getAsString());
    }

    @Test
    public void legacyPayloadNeverInheritsIdentityFromAnotherBackend()
    {
        JsonObject modern = Json.parseObject("{\"result\":{\"structuredContent\":{\"success\":true,"
            + "\"workspace\":\"first~0001\",\"projects\":[{\"name\":\"ERP\"}]}}}");
        JsonObject legacy = Json.parseObject("{\"result\":{\"structuredContent\":{\"success\":true,"
            + "\"projects\":[{\"name\":\"ERP\",\"workspace\":\"stale~0002\",\"workspacePath\":\"/stale\"}]}}}");
        JsonObject merged = Json.parseObject(FanOutTest.merge(
            List.of(modern.toString(), legacy.toString()), 1, true));
        JsonObject payload = merged.getAsJsonObject("result").getAsJsonObject("structuredContent");
        assertFalse(payload.has(WorkspaceRouting.WORKSPACE));
        JsonArray projects = payload.getAsJsonArray("projects");
        assertEquals("first~0001", projects.get(0).getAsJsonObject().get(WorkspaceRouting.WORKSPACE).getAsString());
        assertFalse(projects.get(1).getAsJsonObject().has(WorkspaceRouting.WORKSPACE));
        assertFalse(merged.toString(), merged.toString().contains("/stale"));
    }

    @Test
    public void anOlderPluginsWorkspaceFolderBecomesItsIdAndIsNeverShown()
    {
        String folder = "C:\\\\Users\\\\someone\\\\EDT-main";
        String older = "{\"result\":{\"structuredContent\":{\"success\":true,\"workspacePath\":\"" + folder
            + "\",\"projects\":[{\"name\":\"ERP\",\"path\":\"" + folder + "\\\\ERP\"}]}}}";
        // The id the current plugin reports for the same folder, pinned by WorkspaceIdTest.
        assertEquals("EDT-main~4347e319",
            ProjectListing.ofResult(Json.parseObject(older).getAsJsonObject("result")).workspace());
        String merged = FanOutTest.merge(List.of(older), 1, true);
        JsonObject payload = Json.parseObject(merged).getAsJsonObject("result").getAsJsonObject("structuredContent");
        assertFalse(payload.has(WorkspaceRouting.LEGACY_WORKSPACE_PATH));
        JsonObject row = payload.getAsJsonArray("projects").get(0).getAsJsonObject();
        assertEquals("EDT-main~4347e319", row.get(WorkspaceRouting.WORKSPACE).getAsString());
        assertFalse(row.has(WorkspaceRouting.LEGACY_WORKSPACE_PATH));
        assertFalse(merged, merged.contains("someone"));
    }

    @Test
    public void absentSelectorPreservesRawRequestAndSelectedCallPreservesOtherArguments()
    {
        String raw = " {\"params\":{\"arguments\":{\"projectName\":\"ERP\",\"options\":{\"x\":7}}}} ";
        JsonObject request = Json.parseObject(raw);
        assertSame(raw, WorkspaceRouting.backendRequest(raw, request));
        WorkspaceRouting.arguments(request).addProperty(WorkspaceRouting.WORKSPACE, "selected~0001");
        JsonObject stripped = Json.parseObject(WorkspaceRouting.backendRequest(request.toString(), request));
        assertEquals(Json.parseObject(raw), stripped);
        assertTrue("the caller's request stays intact", WorkspaceRouting.arguments(request).has(WorkspaceRouting.WORKSPACE));
    }

    @Test
    public void workspaceIdentityRequiresAStringAndPreservesItsExactValue()
    {
        JsonObject object = new JsonObject();
        for (var invalid : List.of(new JsonPrimitive(12), new JsonPrimitive(true), new JsonPrimitive(" "),
            new JsonObject()))
        {
            object.add(WorkspaceRouting.WORKSPACE, invalid);
            assertNull(WorkspaceRouting.workspace(object));
        }
        object.addProperty(WorkspaceRouting.WORKSPACE, " Exact-Case~00ff ");
        assertEquals(" Exact-Case~00ff ", WorkspaceRouting.workspace(object));
    }

    @Test
    public void aSelectorIsReadUnderItsNewNameOnly()
    {
        JsonObject arguments = new JsonObject();
        arguments.addProperty(WorkspaceRouting.LEGACY_WORKSPACE_PATH, "C:\\Work\\ERP");
        assertNull("no alias for the old selector name", WorkspaceRouting.workspace(arguments));
    }

    @Test
    public void descriptorDecorationPreservesBackendConstraints()
    {
        JsonObject tool = Json.parseObject("{\"inputSchema\":{\"type\":\"object\",\"additionalProperties\":false,"
            + "\"required\":[\"projectName\"],\"properties\":{\"projectName\":{\"type\":\"string\"}}}}");
        WorkspaceRouting.decorateTool(tool);
        JsonObject schema = tool.getAsJsonObject("inputSchema");
        assertFalse(schema.get("additionalProperties").getAsBoolean());
        assertEquals("projectName", schema.getAsJsonArray("required").get(0).getAsString());
        assertEquals(2, schema.getAsJsonObject("properties").size());
        assertEquals("string", schema.getAsJsonObject("properties").getAsJsonObject("projectName")
            .get("type").getAsString());
    }
}
