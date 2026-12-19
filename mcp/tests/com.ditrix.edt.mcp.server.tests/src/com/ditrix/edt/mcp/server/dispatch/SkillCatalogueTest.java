/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.dispatch;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com.ditrix.edt.mcp.server.TestFrames;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.JsonRpcRequest;
import com.ditrix.edt.mcp.server.tools.McpToolRegistry;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** The skill catalogue: entries, digests of the served bytes, exact-URI lookup, and resources/list + read. */
public class SkillCatalogueTest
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

    private static String skillFile(String name, String description, String body)
    {
        return "---\nname: " + name + "\ndescription: " + description + "\n---\n" + body;
    }

    /** A catalogue whose every bundled name reads the given text (CRLF where asked). */
    private static SkillCatalogue catalogue(boolean crlf, boolean bom)
    {
        Map<String, byte[]> files = new HashMap<>();
        for (String name : SkillCatalogue.NAMES)
        {
            String text = skillFile(name, "Load for " + name + ".", "# " + name + "\n\nBody. \u0421\u043f\u0440\u0430\u0432\u043e\u0447\u043d\u0438\u043a.\n");
            if (crlf)
            {
                text = text.replace("\n", "\r\n");
            }
            byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
            if (bom)
            {
                byte[] withBom = new byte[bytes.length + 3];
                withBom[0] = (byte) 0xEF;
                withBom[1] = (byte) 0xBB;
                withBom[2] = (byte) 0xBF;
                System.arraycopy(bytes, 0, withBom, 3, bytes.length);
                bytes = withBom;
            }
            files.put(SkillCatalogue.BUNDLE_DIR + name + '/' + SkillCatalogue.SKILL_FILE, bytes);
        }
        return new SkillCatalogue(files::get);
    }

    private static String sha256(String text) throws Exception
    {
        return "sha256:" + HexFormat.of().formatHex(
            MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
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
    public void testListEntryHasTheSpecShapeAndDigestOfTheServedBytes() throws Exception
    {
        SkillCatalogue skills = catalogue(false, false);
        JsonArray entries = skills.listResult().getAsJsonArray("skills");
        assertEquals(SkillCatalogue.NAMES.size(), entries.size());
        for (int i = 0; i < entries.size(); i++)
        {
            String name = SkillCatalogue.NAMES.get(i);
            JsonObject entry = entries.get(i).getAsJsonObject();
            String uri = "skill://" + name + "/SKILL.md";
            assertEquals(uri, entry.get("uri").getAsString());
            JsonObject frontmatter = entry.getAsJsonObject("frontmatter");
            assertEquals(2, frontmatter.size());
            assertEquals(name, frontmatter.get("name").getAsString());
            assertEquals("Load for " + name + ".", frontmatter.get("description").getAsString());
            JsonArray resources = entry.getAsJsonArray("resources");
            assertEquals("the manifest lists SKILL.md, the skill's only file", 1, resources.size());
            JsonObject file = resources.get(0).getAsJsonObject();
            assertEquals(uri, file.get("uri").getAsString());
            JsonObject served = skills.read(uri).getAsJsonArray("contents").get(0).getAsJsonObject();
            String text = served.get("text").getAsString();
            assertEquals(sha256(text), file.get("digest").getAsString());
            assertEquals(text.getBytes(StandardCharsets.UTF_8).length, file.get("size").getAsInt());
            assertTrue("size counts bytes, not characters", file.get("size").getAsInt() > text.length());
            assertTrue(file.get("digest").getAsString().matches("sha256:[0-9a-f]{64}"));
        }
    }

    @Test
    public void testCrlfAndBomAreNormalizedBeforeTheDigest() throws Exception
    {
        SkillCatalogue plain = catalogue(false, false);
        SkillCatalogue windows = catalogue(true, true);
        String uri = SkillCatalogue.uriOf(FIRST);
        String text = windows.read(uri).getAsJsonArray("contents").get(0).getAsJsonObject().get("text").getAsString();
        assertFalse("served text has LF line ends only", text.contains("\r"));
        assertFalse("served text has no BOM", text.startsWith("\uFEFF"));
        assertEquals(plain.getResult(uri), windows.getResult(uri));
        assertEquals(sha256(text), windows.getResult(uri).getAsJsonObject("skill")
            .getAsJsonArray("resources").get(0).getAsJsonObject().get("digest").getAsString());
    }

    @Test
    public void testGetReturnsTheListEntryForAServedUriOnly()
    {
        SkillCatalogue skills = catalogue(false, false);
        String uri = SkillCatalogue.uriOf(FIRST);
        assertEquals(skills.listResult().getAsJsonArray("skills").get(0), skills.getResult(uri).get("skill"));
        for (String unknown : List.of("skill://no-such-skill/SKILL.md", "skill://" + FIRST,
            "skill://" + FIRST + "/", "skill://" + FIRST + "/other.md", "skill://" + FIRST + "/../" + FIRST + "/SKILL.md",
            "skill://" + FIRST + "/SKILL.md/../SKILL.md", "SKILL://" + FIRST + "/SKILL.md", "skill://./" + FIRST + "/SKILL.md",
            "skill://" + FIRST + "/skill.md", "skill://" + FIRST + "%2FSKILL.md", "guide://" + FIRST, ""))
        {
            assertNull(unknown, skills.getResult(unknown));
            assertNull(unknown, skills.read(unknown));
        }
        assertNull(skills.getResult(null));
    }

    @Test
    public void testAMissingOrMalformedSkillIsLeftOutNotServed()
    {
        Map<String, byte[]> files = new HashMap<>();
        files.put(SkillCatalogue.BUNDLE_DIR + FIRST + "/SKILL.md",
            skillFile("another-name", "Text.", "# x\n").getBytes(StandardCharsets.UTF_8));
        SkillCatalogue skills = new SkillCatalogue(files::get);
        assertEquals(0, skills.listResult().getAsJsonArray("skills").size());
        assertEquals(0, skills.resourceEntries().size());
    }

    @Test
    public void testFrontmatterParserAcceptsOnlyThePlainSubset()
    {
        assertEquals(Map.of("name", "a", "description", "Use when x; also y."),
            SkillCatalogue.frontmatter("---\nname: a\ndescription: Use when x; also y.\n---\nbody"));
        assertEquals("quoted value", SkillCatalogue.frontmatter(
            "---\nname: a\ndescription: \"quoted value\"\n---\n").get("description"));
        List<String> refused = new ArrayList<>(List.of(
            "name: a\n---\n", // no opening fence
            "---\nname: a\n", // no closing fence
            "---\nname: a\ndescription: x: y\n---\n", // a nested mapping
            "---\nname: a\ndescription: x #comment\n---\n", // a comment
            "---\nname: a\ndescription: [x]\n---\n", // a flow sequence
            "---\nname: a\ndescription: \"x\\\"y\"\n---\n", // an escape
            "---\nname: a\n\ndescription: x\n---\n", // a blank line
            "---\nname: a\nname: b\n---\n", // a repeated key
            "---\n  name: a\n---\n")); // an indented key
        for (String text : refused)
        {
            assertThrows(text, IllegalArgumentException.class, () -> SkillCatalogue.frontmatter(text));
        }
    }

    @Test
    public void testResourcesListAddsTheSkillsAfterTheGuides()
    {
        McpCatalog catalog = new McpCatalog(registry, catalogue(false, false));
        JsonArray resources = parse(catalog.buildResourcesListResponse(1)).getAsJsonObject("result")
            .getAsJsonArray("resources");
        assertEquals(SkillCatalogue.NAMES.size(), resources.size());
        for (int i = 0; i < resources.size(); i++)
        {
            JsonObject resource = resources.get(i).getAsJsonObject();
            String name = SkillCatalogue.NAMES.get(i);
            assertEquals(SkillCatalogue.uriOf(name), resource.get("uri").getAsString());
            assertEquals(name, resource.get("name").getAsString());
            assertEquals("Load for " + name + ".", resource.get("description").getAsString());
            assertEquals("text/markdown", resource.get("mimeType").getAsString());
            assertTrue(resource.get("size").getAsInt() > 0);
        }
    }

    @Test
    public void testResourcesReadServesASkillAndRefusesAnUnknownSkillUri()
    {
        McpCatalog catalog = new McpCatalog(registry, catalogue(false, false));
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
        McpCatalog catalog = new McpCatalog(registry, catalogue(false, false));
        JsonObject wrongScheme = parse(read(catalog, "file:///etc/passwd")).getAsJsonObject("error");
        assertEquals(McpConstants.ERROR_INVALID_PARAMS, wrongScheme.get("code").getAsInt());
        assertEquals("Unsupported resource uri: file:///etc/passwd. Expected a guide://<toolName> uri (see resources/list).",
            wrongScheme.get("message").getAsString());
        JsonObject unknownGuide = parse(read(catalog, "guide://no_such_tool")).getAsJsonObject("error");
        assertEquals("Unknown guide resource: guide://no_such_tool. Call resources/list (or tools/list) for valid names.",
            unknownGuide.get("message").getAsString());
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
