/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.dispatch;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com.ditrix.edt.mcp.server.TestFrames;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.JsonRpcRequest;
import com.ditrix.edt.mcp.server.skills.SkillCatalogue;
import com.ditrix.edt.mcp.server.skills.SkillFixtures;
import com.ditrix.edt.mcp.server.tools.McpToolRegistry;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** The skill files as MCP resources: resources/list and resources/read, and the legacy session's methods. */
public class SkillResourcesTest
{
    private static final String FIRST = SkillCatalogue.NAMES.get(0);

    private final McpToolRegistry registry = McpToolRegistry.getInstance();

    @Before
    public void setUp()
    {
        registry.clear();
    }

    @After
    public void tearDown()
    {
        registry.clear();
    }

    private static JsonObject parse(String response)
    {
        return JsonParser.parseString(response).getAsJsonObject();
    }

    private static String read(McpCatalog catalog, String uri)
    {
        JsonObject params = new JsonObject();
        params.addProperty("uri", uri);
        return catalog.handleResourcesRead(
            JsonRpcRequest.readValid(TestFrames.request("7", "resources/read", params.toString())), 7);
    }

    @Test
    public void testResourcesListAddsTheSkillsAfterTheGuides()
    {
        McpCatalog catalog = new McpCatalog(registry, SkillFixtures.catalogue(false, false));
        JsonArray resources = parse(catalog.buildResourcesListResponse(1)).getAsJsonObject("result")
            .getAsJsonArray("resources");
        assertEquals(SkillCatalogue.NAMES.size(), resources.size());
        for (int i = 0; i < resources.size(); i++)
        {
            JsonObject resource = resources.get(i).getAsJsonObject();
            String name = SkillCatalogue.NAMES.get(i);
            assertEquals(SkillCatalogue.uriOf(name), resource.get("uri").getAsString());
            assertEquals(name, resource.get("name").getAsString());
            assertEquals(SkillFixtures.description(name), resource.get("description").getAsString());
            assertEquals("text/markdown", resource.get("mimeType").getAsString());
            assertTrue(resource.get("size").getAsInt() > 0);
        }
    }

    @Test
    public void testResourcesReadServesASkillAndRefusesAnUnknownSkillUri()
    {
        McpCatalog catalog = new McpCatalog(registry, SkillFixtures.catalogue(false, false));
        String uri = SkillCatalogue.uriOf(FIRST);
        JsonObject content = parse(read(catalog, uri)).getAsJsonObject("result").getAsJsonArray("contents").get(0)
            .getAsJsonObject();
        assertEquals(uri, content.get("uri").getAsString());
        assertEquals("text/markdown", content.get("mimeType").getAsString());
        assertTrue(content.get("text").getAsString().startsWith("---\nname: " + FIRST + "\n"));

        for (String unknown : List.of("skill://no-such-skill/SKILL.md", "skill://" + FIRST + "/../../etc/passwd"))
        {
            JsonObject error = parse(read(catalog, unknown)).getAsJsonObject("error");
            assertNotNull(unknown, error);
            assertEquals("SEP-2640: an unknown skill is -32602", McpConstants.ERROR_INVALID_PARAMS,
                error.get("code").getAsInt());
            assertTrue(error.get("message").getAsString().contains(unknown));
        }
    }

    @Test
    public void testOtherResourceErrorsAreUnchanged()
    {
        McpCatalog catalog = new McpCatalog(registry, SkillFixtures.catalogue(false, false));
        JsonObject wrongScheme = parse(read(catalog, "file:///etc/passwd")).getAsJsonObject("error");
        assertEquals(McpConstants.ERROR_INVALID_PARAMS, wrongScheme.get("code").getAsInt());
        assertEquals("Unsupported resource uri: file:///etc/passwd. Expected a guide://<toolName> uri (see resources/list).",
            wrongScheme.get("message").getAsString());
        JsonObject unknownGuide = parse(read(catalog, "guide://no_such_tool")).getAsJsonObject("error");
        assertEquals("Unknown guide resource: guide://no_such_tool. Call resources/list (or tools/list) for valid names.",
            unknownGuide.get("message").getAsString());
    }

    @Test
    public void testAMissingRequestIsAnsweredAsAnUnsupportedUri()
    {
        McpCatalog catalog = new McpCatalog(registry, SkillFixtures.catalogue(false, false));
        JsonObject error = parse(catalog.handleResourcesRead(null, 7)).getAsJsonObject("error");
        assertEquals(McpConstants.ERROR_INVALID_PARAMS, error.get("code").getAsInt());
        assertEquals("Unsupported resource uri: null. Expected a guide://<toolName> uri (see resources/list).",
            error.get("message").getAsString());
    }

    @Test
    public void testBundledSkillsAreServedThroughTheDefaultCatalogue()
    {
        McpCatalog catalog = new McpCatalog(registry);
        List<String> uris = new ArrayList<>();
        for (JsonElement resource : parse(catalog.buildResourcesListResponse(1)).getAsJsonObject("result")
            .getAsJsonArray("resources"))
        {
            uris.add(resource.getAsJsonObject().get("uri").getAsString());
        }
        for (String name : SkillCatalogue.NAMES)
        {
            assertTrue(name, uris.contains(SkillCatalogue.uriOf(name)));
            assertNotNull(parse(read(catalog, SkillCatalogue.uriOf(name))).get("result"));
        }
    }

    @Test
    public void testSkillsListIsNotRoutedOnTheLegacySession()
    {
        // The extension is not declared at 2025-11-25, so its methods stay unknown there.
        McpProtocolHandler handler = new McpProtocolHandler();
        for (String method : List.of("skills/list", "skills/get"))
        {
            JsonObject error = parse(handler.processRequest(TestFrames.request("1", method, "{}")))
                .getAsJsonObject("error");
            assertNotNull(method, error);
            assertEquals(method, McpConstants.ERROR_METHOD_NOT_FOUND, error.get("code").getAsInt());
        }
    }

    @Test
    public void testInstructionsPointAtTheSkillResources()
    {
        assertTrue(McpConstants.SERVER_INSTRUCTIONS.contains("skill://"));
        assertTrue(McpConstants.SERVER_INSTRUCTIONS.contains("resources/list"));
    }
}
