/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.skills;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import org.junit.Test;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/** The skill catalogue: entries, digests of the served bytes, exact-URI lookup, frontmatter and tool pointers. */
public class SkillCatalogueTest
{
    private static final String FIRST = SkillCatalogue.NAMES.get(0);
    private static final String SECOND = SkillCatalogue.NAMES.get(1);

    private static String sha256(String text) throws Exception
    {
        return "sha256:" + HexFormat.of().formatHex(
            MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    public void testListEntryHasTheSpecShapeAndDigestOfTheServedBytes() throws Exception
    {
        SkillCatalogue skills = SkillFixtures.catalogue(false, false);
        JsonArray entries = skills.listResult().getAsJsonArray("skills");
        assertEquals(SkillCatalogue.NAMES.size(), entries.size());
        for (int i = 0; i < entries.size(); i++)
        {
            String name = SkillCatalogue.NAMES.get(i);
            JsonObject entry = entries.get(i).getAsJsonObject();
            String uri = "skill://" + name + "/SKILL.md";
            assertEquals(uri, entry.get("uri").getAsString());
            JsonObject frontmatter = entry.getAsJsonObject("frontmatter");
            assertEquals(name, frontmatter.get("name").getAsString());
            assertEquals(SkillFixtures.description(name), frontmatter.get("description").getAsString());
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
    public void testTheMetadataMapIsServedAsANestedObject()
    {
        JsonObject frontmatter = SkillFixtures.catalogue(false, false).listResult().getAsJsonArray("skills").get(0)
            .getAsJsonObject().getAsJsonObject("frontmatter");
        assertEquals(3, frontmatter.size());
        JsonObject metadata = frontmatter.getAsJsonObject("metadata");
        assertEquals(1, metadata.size());
        assertEquals("tool_a tool_b", metadata.get("edt-mcp-tools").getAsString());
        assertEquals("a skill without metadata serves name and description only", 2,
            SkillFixtures.catalogue(false, false).listResult().getAsJsonArray("skills").get(2).getAsJsonObject()
                .getAsJsonObject("frontmatter").size());
    }

    @Test
    public void testCrlfAndBomAreNormalizedBeforeTheDigest() throws Exception
    {
        SkillCatalogue plain = SkillFixtures.catalogue(false, false);
        SkillCatalogue windows = SkillFixtures.catalogue(true, true);
        String uri = SkillCatalogue.uriOf(FIRST);
        String text = windows.read(uri).getAsJsonArray("contents").get(0).getAsJsonObject().get("text").getAsString();
        assertFalse("served text has LF line ends only", text.contains("\r"));
        assertFalse("served text has no BOM", text.startsWith("\uFEFF"));
        assertEquals(plain.getResult(uri), windows.getResult(uri));
        assertEquals(sha256(text), windows.getResult(uri).getAsJsonObject("skill")
            .getAsJsonArray("resources").get(0).getAsJsonObject().get("digest").getAsString());
        assertEquals(List.of("tool_a", "tool_b"), windows.skillsFor("tool_a").get(0).tools());
    }

    @Test
    public void testGetReturnsTheListEntryForAServedUriOnly()
    {
        SkillCatalogue skills = SkillFixtures.catalogue(false, false);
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
        SkillCatalogue skills = SkillFixtures.catalogue(
            Map.of(FIRST, SkillFixtures.skillFile("another-name", "Text.", "# x\n"),
                SECOND, "---\nname: " + SECOND + "\ndescription: x\nmetadata:\n  edt-mcp-tools: a a\n---\n# x\n"),
            false, false);
        assertEquals(0, skills.listResult().getAsJsonArray("skills").size());
        assertEquals(0, skills.resourceEntries().size());
        assertTrue("a skill left out points no tool at itself", skills.skillsFor("a").isEmpty());
    }

    @Test
    public void testFrontmatterParserAcceptsOnlyThePlainSubset()
    {
        assertEquals(Map.of("name", "a", "description", "Use when x; also y."),
            SkillCatalogue.frontmatter("---\nname: a\ndescription: Use when x; also y.\n---\nbody"));
        assertEquals("quoted value", SkillCatalogue.frontmatter(
            "---\nname: a\ndescription: \"quoted value\"\n---\n").get("description"));
        assertEquals(Map.of("name", "a", "metadata", Map.of("edt-mcp-tools", "x y", "other", "z")),
            SkillCatalogue.frontmatter("---\nname: a\nmetadata:\n  edt-mcp-tools: x y\n  other: z\n---\n"));
        List<String> refused = new ArrayList<>(List.of(
            "name: a\n---\n", // no opening fence
            "---\nname: a\n", // no closing fence
            "---\nname: a\ndescription: x: y\n---\n", // a nested mapping
            "---\nname: a\ndescription: x #comment\n---\n", // a comment
            "---\nname: a\ndescription: [x]\n---\n", // a flow sequence
            "---\nname: a\ndescription: \"x\\\"y\"\n---\n", // an escape
            "---\nname: a\n\ndescription: x\n---\n", // a blank line
            "---\nname: a\nname: b\n---\n", // a repeated key
            "---\n  name: a\n---\n", // an indented key
            "---\nmetadata:\n---\n", // an empty map
            "---\nmetadata:\nname: a\n---\n", // an empty map before a key
            "---\nmetadata:\n    edt-mcp-tools: x\n---\n", // a deeper indent
            "---\nmetadata:\n\tedt-mcp-tools: x\n---\n", // a tab indent
            "---\nmetadata:\n  edt-mcp-tools: x\n  edt-mcp-tools: y\n---\n", // a repeated nested key
            "---\nmetadata:\n  edt-mcp-tools:\n    deeper: x\n---\n", // a map in the map
            "---\nmetadata:\n  edt-mcp-tools: [x, y]\n---\n", // a flow sequence in the map
            "---\nmetadata:\n  edt-mcp-tools:\n  - x\n---\n", // a block sequence
            "---\nmetadata: x\nmetadata:\n  a: b\n---\n")); // a repeated key, scalar then map
        for (String text : refused)
        {
            assertThrows(text, IllegalArgumentException.class, () -> SkillCatalogue.frontmatter(text));
        }
    }

    @Test
    public void testAcceptedFrontmatterIsWhatAYamlParserReads()
    {
        Yaml yaml = new Yaml(new SafeConstructor(new LoaderOptions()));
        Gson gson = new Gson();
        for (String fields : List.of("name: a\ndescription: Use when x; also y.\n",
            "name: a\ndescription: \"quoted: value #1\"\n",
            "name: a\ndescription: x\nmetadata:\n  edt-mcp-tools: list_modules read_module_source\n",
            "name: a\nmetadata:\n  edt-mcp-tools: x\n  other: \"y z\"\ndescription: last\n"))
        {
            assertEquals(fields, gson.toJsonTree(yaml.load(fields)),
                SkillCatalogue.frontmatterJson(SkillCatalogue.frontmatter("---\n" + fields + "---\n")));
        }
    }

    /** A value or key YAML types as something other than a string is refused; what is accepted reads the same. */
    @Test
    public void testImplicitlyTypedScalarsAreRefusedOrReadAsYamlDoes()
    {
        Yaml yaml = new Yaml(new SafeConstructor(new LoaderOptions()));
        Gson gson = new Gson();
        for (String typed : List.of("true", "False", "yes", "No", "on", "OFF", "null", "Null", "~", "123", "-7", "+1",
            "0x1F", "0o17", "017", "1_000", "1.5", "-.5", "1e3", ".inf", "-.INF", ".nan", "2026-01-02",
            "2026-01-02T03:04:05Z", "2026-01-02 03:04:05", "190:20:30", "=", "<<"))
        {
            String nested = "---\nname: a\nmetadata:\n  other: " + typed + "\n---\n"; //$NON-NLS-1$ //$NON-NLS-2$
            assertThrows(nested, IllegalArgumentException.class, () -> SkillCatalogue.frontmatter(nested));
            String top = "---\nname: a\ndescription: " + typed + "\n---\n"; //$NON-NLS-1$ //$NON-NLS-2$
            assertThrows(top, IllegalArgumentException.class, () -> SkillCatalogue.frontmatter(top));
        }
        for (String key : List.of("true", "false", "null", "yes", "no", "on", "off", "y", "n"))
        {
            String nested = "---\nname: a\nmetadata:\n  " + key + ": x\n---\n"; //$NON-NLS-1$ //$NON-NLS-2$
            assertThrows(nested, IllegalArgumentException.class, () -> SkillCatalogue.frontmatter(nested));
            String top = "---\nname: a\n" + key + ": x\n---\n"; //$NON-NLS-1$ //$NON-NLS-2$
            assertThrows(top, IllegalArgumentException.class, () -> SkillCatalogue.frontmatter(top));
            String map = "---\nname: a\n" + key + ":\n  other: x\n---\n"; //$NON-NLS-1$ //$NON-NLS-2$
            assertThrows(map, IllegalArgumentException.class, () -> SkillCatalogue.frontmatter(map));
        }
        for (String text : List.of("3 ways to read a module", "truely", "nothing", "one", "x 123", "v1.2", "\"true\"",
            "\"123\"", "none", "0 or more tools"))
        {
            String fields = "name: a\ndescription: " + text + "\nmetadata:\n  other: " + text + "\n"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            assertEquals(fields, gson.toJsonTree(yaml.load(fields)),
                SkillCatalogue.frontmatterJson(SkillCatalogue.frontmatter("---\n" + fields + "---\n"))); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    @Test
    public void testToolsAreTheSpaceSeparatedMetadataEntry()
    {
        assertEquals(List.of("a", "b", "c"), SkillCatalogue.tools(Map.of("metadata", Map.of("edt-mcp-tools", " a  b c "))));
        assertEquals(List.of(), SkillCatalogue.tools(Map.of("name", "x")));
        assertEquals(List.of(), SkillCatalogue.tools(Map.of("metadata", Map.of("other", "a"))));
        assertThrows(IllegalArgumentException.class,
            () -> SkillCatalogue.tools(Map.of("metadata", Map.of("edt-mcp-tools", "a b a"))));
        assertThrows(IllegalArgumentException.class, () -> SkillCatalogue.tools(Map.of("metadata", "a b")));
    }

    @Test
    public void testSkillsForAToolAreInListingOrder()
    {
        SkillCatalogue skills = SkillFixtures.catalogue(false, false);
        assertEquals(List.of(FIRST), names(skills.skillsFor("tool_a")));
        assertEquals(List.of(FIRST, SECOND), names(skills.skillsFor("tool_b")));
        assertTrue(skills.skillsFor("tool_c").isEmpty());
        assertTrue(skills.skillsFor(null).isEmpty());
    }

    @Test
    public void testGuidePointerNamesEverySkillOfTheTool()
    {
        SkillCatalogue skills = SkillFixtures.catalogue(false, false);
        assertEquals("Skill: `" + FIRST + "`: load it by name, or resources/read `skill://" + FIRST + "/SKILL.md`.",
            skills.guidePointer("tool_a"));
        assertEquals("Skills: `" + FIRST + "`, `" + SECOND
            + "`: load one by name, or resources/read `skill://<name>/SKILL.md`.", skills.guidePointer("tool_b"));
        assertNull(skills.guidePointer("tool_c"));
    }

    @Test
    public void testErrorPointerNamesEverySkillUri()
    {
        SkillCatalogue skills = SkillFixtures.catalogue(false, false);
        assertEquals(" Skill: skill://" + FIRST + "/SKILL.md.", skills.errorPointer("tool_a"));
        assertEquals(" Skills: skill://" + FIRST + "/SKILL.md, skill://" + SECOND + "/SKILL.md.",
            skills.errorPointer("tool_b"));
        assertEquals("", skills.errorPointer("tool_c"));
        assertEquals("", skills.errorPointer(null));
    }

    @Test
    public void testBodyIsTheTextAfterTheClosingFence()
    {
        SkillCatalogue.Skill skill = SkillFixtures.catalogue(false, false).skillsFor("tool_a").get(0);
        assertTrue(skill.body(), skill.body().startsWith("# " + FIRST + "\n"));
        assertEquals(SkillFixtures.description(FIRST), skill.description());
    }

    private static List<String> names(List<SkillCatalogue.Skill> skills)
    {
        return skills.stream().map(SkillCatalogue.Skill::name).toList();
    }
}
