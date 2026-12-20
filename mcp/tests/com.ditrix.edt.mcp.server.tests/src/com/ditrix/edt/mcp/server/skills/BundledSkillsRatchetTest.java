/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.skills;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.osgi.framework.Bundle;
import org.osgi.framework.FrameworkUtil;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import com.ditrix.edt.mcp.server.tools.McpToolRegistry;
import com.ditrix.edt.mcp.server.tools.registry.BuiltInToolRegistrar;
import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * Every skill folder bundled under {@code skills/} is served, has only its {@code SKILL.md}, and that file has the
 * frontmatter the Agent Skills format requires, {@code name} equal to its folder, a body of at most
 * {@value #MAX_BODY_CHARS} characters, and a list of covered tools that are all registered.
 */
public class BundledSkillsRatchetTest
{
    /** Body ceiling; the target is about 1000 characters. */
    static final int MAX_BODY_CHARS = 1500;

    /** The Agent Skills ceiling on a description. */
    private static final int MAX_DESCRIPTION_CHARS = 1024;

    private final McpToolRegistry registry = McpToolRegistry.getInstance();

    @Before
    public void setUp()
    {
        registry.clear();
        BuiltInToolRegistrar.registerAll(registry);
    }

    @After
    public void tearDown()
    {
        registry.clear();
    }

    private static Bundle bundle()
    {
        Bundle bundle = FrameworkUtil.getBundle(SkillCatalogue.class);
        assertNotNull("the server bundle must be resolvable", bundle);
        return bundle;
    }

    private static List<String> entries(String path)
    {
        Enumeration<String> paths = bundle().getEntryPaths(path);
        return paths == null ? List.of() : Collections.list(paths);
    }

    @Test
    public void testEveryBundledFolderIsServedAndEveryServedSkillIsBundled()
    {
        Set<String> folders = new TreeSet<>();
        for (String entry : entries(SkillCatalogue.BUNDLE_DIR))
        {
            assertTrue("only skill folders may sit under skills/: " + entry, entry.endsWith("/"));
            folders.add(entry.substring(SkillCatalogue.BUNDLE_DIR.length(), entry.length() - 1));
        }
        assertEquals(new TreeSet<>(SkillCatalogue.NAMES), folders);
        assertEquals("every bundled skill must load", SkillCatalogue.NAMES.size(),
            SkillCatalogue.bundled().skills().size());
    }

    @Test
    public void testEachSkillFolderHoldsOnlyItsSkillFile()
    {
        // The manifest lists SKILL.md alone, and SEP-2640 requires it to be complete.
        for (String name : SkillCatalogue.NAMES)
        {
            assertEquals(name, List.of(SkillCatalogue.BUNDLE_DIR + name + '/' + SkillCatalogue.SKILL_FILE),
                entries(SkillCatalogue.BUNDLE_DIR + name + '/'));
        }
    }

    @Test
    public void testEachSkillHasValidFrontmatterAndABoundedBody()
    {
        List<String> problems = new ArrayList<>();
        for (SkillCatalogue.Skill skill : SkillCatalogue.bundled().skills())
        {
            Map<String, Object> frontmatter = skill.frontmatter();
            String name = skill.name();
            if (!List.of("name", "description", "metadata").equals(new ArrayList<>(frontmatter.keySet())))
            {
                problems.add(name + ": frontmatter keys must be name, description, metadata: " + frontmatter.keySet());
            }
            if (!(frontmatter.get("metadata") instanceof Map<?, ?> metadata)
                || !Set.of(SkillCatalogue.TOOLS_KEY).equals(metadata.keySet()))
            {
                problems.add(name + ": metadata must hold exactly " + SkillCatalogue.TOOLS_KEY);
            }
            if (!name.equals(frontmatter.get("name")) || name.length() > 64
                || !name.matches("[a-z0-9]+(-[a-z0-9]+)*"))
            {
                problems.add(name + ": name must equal its folder and follow the Agent Skills naming rule");
            }
            String description = skill.description();
            if (description == null || description.isBlank() || description.length() > MAX_DESCRIPTION_CHARS)
            {
                problems.add(name + ": description must be 1.." + MAX_DESCRIPTION_CHARS + " characters");
            }
            String body = skill.body();
            if (body.isBlank() || body.length() > MAX_BODY_CHARS)
            {
                problems.add(name + ": body is " + body.length() + " characters, allowed 1.." + MAX_BODY_CHARS);
            }
            if (!body.startsWith("# "))
            {
                problems.add(name + ": body must open with a '# ' heading");
            }
        }
        assertTrue(String.join("\n", problems), problems.isEmpty());
    }

    @Test
    public void testEveryListedToolIsRegistered()
    {
        List<String> problems = new ArrayList<>();
        for (SkillCatalogue.Skill skill : SkillCatalogue.bundled().skills())
        {
            if (skill.tools().isEmpty())
            {
                problems.add(skill.name() + ": lists no tools");
            }
            for (String tool : skill.tools())
            {
                if (registry.getTool(tool) == null)
                {
                    problems.add(skill.name() + ": " + tool + " is not a registered tool");
                }
            }
        }
        assertTrue(String.join("\n", problems), problems.isEmpty());
    }

    @Test
    public void testServedFrontmatterEqualsWhatAYamlParserReadsFromTheFile()
    {
        // SEP-2640: the host compares the file's frontmatter field by field with the listed one.
        Yaml yaml = new Yaml(new SafeConstructor(new LoaderOptions()));
        Gson gson = new Gson();
        SkillCatalogue catalogue = SkillCatalogue.bundled();
        for (JsonElement entry : catalogue.listResult().getAsJsonArray("skills"))
        {
            JsonObject skill = entry.getAsJsonObject();
            String uri = skill.get("uri").getAsString();
            String text = catalogue.read(uri).getAsJsonArray("contents").get(0).getAsJsonObject().get("text")
                .getAsString();
            Object parsed = yaml.load(text.substring(4, text.indexOf("\n---\n", 3) + 1));
            assertEquals(uri, gson.toJsonTree(parsed), skill.get("frontmatter"));
        }
    }

    @Test
    public void testNoSkillNamesTheReservedName()
    {
        assertFalse(SkillCatalogue.NAMES.contains("anthropic-skills"));
    }
}
