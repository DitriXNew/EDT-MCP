/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.dispatch;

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

import org.junit.Test;
import org.osgi.framework.Bundle;
import org.osgi.framework.FrameworkUtil;

/**
 * Every skill folder bundled under {@code skills/} is served, has only its {@code SKILL.md}, and that file has the
 * frontmatter the Agent Skills format requires, {@code name} equal to its folder, and a body of at most
 * {@value #MAX_BODY_CHARS} characters.
 */
public class BundledSkillsRatchetTest
{
    /** Body ceiling; the target is about 1000 characters. */
    static final int MAX_BODY_CHARS = 1500;

    /** The Agent Skills ceiling on a description. */
    private static final int MAX_DESCRIPTION_CHARS = 1024;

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
            Map<String, String> frontmatter = skill.frontmatter();
            String name = skill.name();
            if (!Set.of("name", "description").equals(frontmatter.keySet()))
            {
                problems.add(name + ": frontmatter keys must be exactly name and description: " + frontmatter.keySet());
            }
            if (!name.equals(frontmatter.get("name")) || name.length() > 64
                || !name.matches("[a-z0-9]+(-[a-z0-9]+)*"))
            {
                problems.add(name + ": name must equal its folder and follow the Agent Skills naming rule");
            }
            String description = frontmatter.get("description");
            if (description == null || description.isBlank() || description.length() > MAX_DESCRIPTION_CHARS)
            {
                problems.add(name + ": description must be 1.." + MAX_DESCRIPTION_CHARS + " characters");
            }
            String body = skill.text().substring(skill.text().indexOf("\n---\n") + 5);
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
    public void testNoSkillNamesTheReservedName()
    {
        assertFalse(SkillCatalogue.NAMES.contains("anthropic-skills"));
    }
}
