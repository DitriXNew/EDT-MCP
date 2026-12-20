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
import org.yaml.snakeyaml.error.YAMLException;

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
    public void testFrontmatterIsAMapOfStringsAndMapsOfStringsOnly()
    {
        assertEquals(Map.of("name", "a", "description", "Use when x; also y."),
            SkillCatalogue.frontmatter("---\nname: a\ndescription: Use when x; also y.\n---\nbody"));
        assertEquals(Map.of("name", "a", "metadata", Map.of("edt-mcp-tools", "x y", "other", "z")),
            SkillCatalogue.frontmatter("---\nname: a\nmetadata:\n  edt-mcp-tools: x y\n  other: z\n---\n"));
        for (String text : List.of(
            "name: a\n---\n", // no opening fence
            "---\nname: a\n", // no closing fence
            "---\njust text\n---\n", // not a map
            "---\n- a\n---\n", // a sequence
            "---\nname: a\ndescription: [x]\n---\n", // a sequence value
            "---\nname: a\nname: b\n---\n", // a repeated key
            "---\nname: a\nmetadata:\n---\n", // an empty value
            "---\nname: a\nmetadata: {}\n---\n", // an empty map
            "---\nmetadata:\n\tedt-mcp-tools: x\n---\n", // a tab indent
            "---\nmetadata:\n  edt-mcp-tools: x\n  edt-mcp-tools: y\n---\n", // a repeated nested key
            "---\nmetadata:\n  edt-mcp-tools:\n    deeper: x\n---\n", // a map in the map
            "---\nmetadata:\n  edt-mcp-tools: [x, y]\n---\n", // a sequence in the map
            "---\nname: a\ndescription: text:\n---\n", // not valid YAML
            "---\nname: a\ndescription: true\n---\n", // a boolean
            "---\nname: a\n1: x\n---\n")) // a number key
        {
            assertThrows(text, IllegalArgumentException.class, () -> SkillCatalogue.frontmatter(text));
        }
    }

    /**
     * The YAML parser decides. For every form: when it reads a map of strings and maps of strings, the served JSON is
     * exactly its reading; otherwise the frontmatter is refused.
     */
    @Test
    public void testAcceptedFrontmatterIsWhatAYamlParserReads()
    {
        Gson gson = new Gson();
        int accepted = 0;
        int refused = 0;
        List<String> forms = new ArrayList<>(List.of("name: a\ndescription: Use when x; also y.\n",
            "name: a\ndescription: \"quoted: value #1\"\n",
            "name: a\ndescription: x\nmetadata:\n  edt-mcp-tools: list_modules read_module_source\n",
            "name: a\nmetadata:\n  edt-mcp-tools: x\n  other: \"y z\"\ndescription: last\n",
            "name: a\ndescription: >\n  folded\n  text\n", "name: a\n\ndescription: x\n", "  name: a\n"));
        for (String value : List.of("true", "False", "yes", "No", "on", "OFF", "null", "Null", "~", "123", "+1", "0x1F",
            "0o17", "017", "1_000", "1.5", "1e3", "1.5e3", ".inf", ".nan", "2026-01-02", "2026-01-02T03:04:05Z",
            "2026-01-02 03:04:05", "2001-12-14\t21:59:43.10Z", "190:20:30", "=", "y", "n", "1 TB of data",
            "3 ways to read a module", "truely", "x 123", "v1.2", "\"true\"", "\"123\"", "2026 edition",
            "text\t#comment", "text #comment", "text:", "x: y", "\u2003text\u2003", "\"text\"\u2003",
            "\"text\u0085more\"", "\"x\\\"y\"", "'single'", "[x]", "{x: y}", "&a x", "!!str 5", "- x", "text  "))
        {
            forms.add("name: a\ndescription: " + value + "\n"); //$NON-NLS-1$ //$NON-NLS-2$
            forms.add("name: a\nmetadata:\n  other: " + value + "\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        for (String key : List.of("true", "null", "yes", "on", "1", "y", "\"quoted\"", "? x"))
        {
            forms.add("name: a\n" + key + ": x\n"); //$NON-NLS-1$ //$NON-NLS-2$
            forms.add("name: a\nmetadata:\n  " + key + ": x\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        for (String fields : forms)
        {
            Object yaml = yamlReading(fields);
            if (isMapOfStrings(yaml, true))
            {
                accepted++;
                assertEquals(fields, gson.toJsonTree(yaml),
                    SkillCatalogue.frontmatterJson(SkillCatalogue.frontmatter("---\n" + fields + "---\n"))); //$NON-NLS-1$ //$NON-NLS-2$
            }
            else
            {
                refused++;
                assertThrows(fields, IllegalArgumentException.class,
                    () -> SkillCatalogue.frontmatter("---\n" + fields + "---\n")); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        assertTrue("accepted " + accepted, accepted >= 30); //$NON-NLS-1$
        assertTrue("refused " + refused, refused >= 40); //$NON-NLS-1$
    }

    /** What the YAML parser reads, or null when it cannot read the text. */
    private static Object yamlReading(String fields)
    {
        LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        try
        {
            return new Yaml(new SafeConstructor(options)).load(fields);
        }
        catch (YAMLException e)
        {
            return null;
        }
    }

    private static boolean isMapOfStrings(Object value, boolean nestedAllowed)
    {
        return value instanceof Map<?, ?> map && !map.isEmpty() && map.entrySet().stream()
            .allMatch(entry -> entry.getKey() instanceof String && (entry.getValue() instanceof String
                || nestedAllowed && isMapOfStrings(entry.getValue(), false)));
    }

    @Test
    public void testToolsAreTheSpaceSeparatedMetadataEntry()
    {
        assertEquals(List.of("a", "b", "c"), SkillCatalogue.tools(Map.of("metadata", Map.of("edt-mcp-tools", " a  b c "))));
        assertEquals(List.of(), SkillCatalogue.tools(Map.of("name", "x")));
        assertEquals(List.of(), SkillCatalogue.tools(Map.of("metadata", Map.of("edt-mcp-tools", " \n"))));
        // A literal scalar, and a folded one with a blank line, keep their newlines.
        for (String scalar : List.of("|\n    a\n    b\n", ">\n    a\n\n    b\n", "a\tb")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            var skill = SkillCatalogue.load("s", ("---\nname: s\ndescription: d\nmetadata:\n  edt-mcp-tools: " //$NON-NLS-1$ //$NON-NLS-2$
                + scalar + "\n---\n").getBytes(java.nio.charset.StandardCharsets.UTF_8)); //$NON-NLS-1$
            assertEquals(scalar, List.of("a", "b"), skill.tools());
        }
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
