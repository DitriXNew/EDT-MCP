/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Map;

import org.junit.Test;

/**
 * Tests for {@link GuideRenderer}.
 * <p>
 * The renderer is pure (no EDT/registry dependency): it formats a tool's static
 * contract (name + description + input schema + extended guide) into Markdown.
 * These tests drive it with anonymous {@link IMcpTool}s, so they cover the title,
 * the parameter table (including the enum "one of:" rendering and the required
 * marker), the optional "## Guide" section, the empty-schema fallback and the
 * malformed-schema graceful skip.
 */
public class GuideRendererTest
{
    /**
     * A minimal anonymous tool wired from constructor arguments, so each test can
     * declare exactly the name/description/schema/guide it needs.
     */
    private static IMcpTool tool(final String name, final String description, final String schema, final String guide)
    {
        return new IMcpTool()
        {
            @Override
            public String getName()
            {
                return name;
            }

            @Override
            public String getDescription()
            {
                return description;
            }

            @Override
            public String getInputSchema()
            {
                return schema;
            }

            @Override
            public String execute(Map<String, String> params)
            {
                return ""; //$NON-NLS-1$
            }

            @Override
            public String getGuide()
            {
                return guide;
            }
        };
    }

    @Test
    public void openSchemaListsKnownParametersAndAcceptsAdditionalKeys()
    {
        String schema = """
            {"properties":{"mode":{"type":"string"}},"required":["mode"],"additionalProperties":{}}
            """; //$NON-NLS-1$
        IMcpTool demo = tool("demo", "Example", schema, ""); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        String guide = GuideRenderer.render(demo);
        assertTrue(guide, guide.contains("mode")); //$NON-NLS-1$
        assertTrue(guide, guide.contains("yes")); //$NON-NLS-1$
        assertTrue(UnknownArguments.find(demo.getName(), schema, Map.of("custom", true)).isEmpty()); //$NON-NLS-1$
    }

    @Test
    public void testRendersTitleDescriptionParamsAndGuide()
    {
        // Two properties: "mode" (required, with an enum) and "limit" (optional integer).
        String schema = "{\"type\":\"object\",\"properties\":{" //$NON-NLS-1$
            + "\"mode\":{\"type\":\"string\",\"description\":\"the mode\",\"enum\":[\"fast\",\"safe\"]}," //$NON-NLS-1$
            + "\"limit\":{\"type\":\"integer\",\"description\":\"max rows\"}" //$NON-NLS-1$
            + "},\"required\":[\"mode\"]}"; //$NON-NLS-1$
        String guide = "Worked example: call it twice."; //$NON-NLS-1$

        String md = GuideRenderer.render(tool("demo_tool", "A demo tool.", schema, guide)); //$NON-NLS-1$ //$NON-NLS-2$

        // Title and description.
        assertTrue(md.contains("# demo_tool")); //$NON-NLS-1$
        assertTrue(md.contains("A demo tool.")); //$NON-NLS-1$

        // Parameter table header and both parameter names.
        assertTrue(md.contains("## Parameters")); //$NON-NLS-1$
        assertTrue(md.contains("Parameter")); //$NON-NLS-1$
        assertTrue(md.contains("mode")); //$NON-NLS-1$
        assertTrue(md.contains("limit")); //$NON-NLS-1$

        // Enum is rendered as "one of: fast, safe".
        assertTrue(md.contains("one of: fast, safe")); //$NON-NLS-1$

        // Required marker for the required param, em dash for the optional one.
        assertTrue(md.contains("yes")); //$NON-NLS-1$
        assertTrue(md.contains("—")); //$NON-NLS-1$

        // Extended guide section.
        assertTrue(md.contains("## Guide")); //$NON-NLS-1$
        assertTrue(md.contains("Worked example: call it twice.")); //$NON-NLS-1$
    }

    @Test
    public void testNoPropertiesEmitsNoParameters()
    {
        String schema = "{\"type\":\"object\",\"properties\":{},\"required\":[]}"; //$NON-NLS-1$

        String md = GuideRenderer.render(tool("empty_tool", "Takes nothing.", schema, "")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        assertTrue(md.contains("# empty_tool")); //$NON-NLS-1$
        assertTrue(md.contains("## Parameters")); //$NON-NLS-1$
        assertTrue(md.contains("No parameters.")); //$NON-NLS-1$
        // No table header row when there are no parameters.
        assertFalse(md.contains("| Parameter |")); //$NON-NLS-1$
    }

    @Test
    public void testEmptyGuideOmitsGuideSection()
    {
        String schema = "{\"type\":\"object\",\"properties\":{},\"required\":[]}"; //$NON-NLS-1$

        String md = GuideRenderer.render(tool("no_guide_tool", "desc", schema, "")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        assertFalse(md.contains("## Guide")); //$NON-NLS-1$
    }

    @Test
    public void testMalformedSchemaIsSkippedGracefully()
    {
        // A malformed schema must not throw: the table is skipped, the rest renders.
        String md = GuideRenderer.render(tool("bad_tool", "desc", "{not valid json", "")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$

        assertTrue(md.contains("# bad_tool")); //$NON-NLS-1$
        assertTrue(md.contains("## Parameters")); //$NON-NLS-1$
        assertTrue(md.contains("No parameters.")); //$NON-NLS-1$
    }

    @Test
    public void testTableCellWithPipeIsEscaped()
    {
        // A description containing a pipe must be escaped so it cannot break the table.
        String schema = "{\"type\":\"object\",\"properties\":{" //$NON-NLS-1$
            + "\"q\":{\"type\":\"string\",\"description\":\"a|b\"}" //$NON-NLS-1$
            + "},\"required\":[]}"; //$NON-NLS-1$

        String md = GuideRenderer.render(tool("esc_tool", "desc", schema, "")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        assertTrue(md.contains("a\\|b")); //$NON-NLS-1$
    }

    @Test
    public void testRedundantSelfH1InGuideIsNotDuplicated()
    {
        // A guide that opens with its own "# <name>" must not render a duplicated
        // top-level H1 (the renderer already emits one).
        String guide = "# dup_tool\n\nThe real guide body."; //$NON-NLS-1$
        String md = GuideRenderer.render(tool("dup_tool", "desc", "{}", guide)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        assertEquals("the tool-name H1 must appear exactly once", //$NON-NLS-1$
            1, countOccurrences(md, "# dup_tool")); //$NON-NLS-1$
        assertTrue("the guide body must survive", md.contains("The real guide body.")); //$NON-NLS-1$
    }

    @Test
    public void testGuideWithoutSelfH1IsUnchanged()
    {
        // A guide opening with prose or a subheading is appended as-is.
        assertEquals("prose body", GuideRenderer.stripRedundantH1("prose body", "t")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals("## When to use\nx", //$NON-NLS-1$
            GuideRenderer.stripRedundantH1("## When to use\nx", "t")); //$NON-NLS-1$ //$NON-NLS-2$
        // Only an EXACT "# <name>" first line is stripped, not "# <name> extra".
        assertEquals("# t extra\nx", GuideRenderer.stripRedundantH1("# t extra\nx", "t")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    private static int countOccurrences(String haystack, String needle)
    {
        int count = 0;
        int idx = 0;
        while ((idx = haystack.indexOf(needle, idx)) >= 0)
        {
            count++;
            idx += needle.length();
        }
        return count;
    }

    private static final String SCHEMA = "{\"type\":\"object\",\"properties\":{}}"; //$NON-NLS-1$

    @Test
    public void testRenderDefaultOfAGuideWithoutTopicsHeadingIsTheFullRender()
    {
        IMcpTool plain = tool("plain", "d", SCHEMA, "Intro.\n\n## One\nbody\n\n## Two\nbody\n"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertEquals(GuideRenderer.render(plain), GuideRenderer.renderDefault(plain));
        IMcpTool fenced = tool("fenced", "d", SCHEMA, //$NON-NLS-1$ //$NON-NLS-2$
            "Intro.\n\n```\n## Topics on request\n```\n\n### Topics on request\ntext\n"); //$NON-NLS-1$
        assertEquals("a heading in a fence or at level three is not the boundary", //$NON-NLS-1$
            GuideRenderer.render(fenced), GuideRenderer.renderDefault(fenced));
        IMcpTool empty = tool("empty", "d", SCHEMA, ""); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals(GuideRenderer.render(empty), GuideRenderer.renderDefault(empty));
    }

    @Test
    public void testRenderDefaultCutsAfterTheBoundaryAndListsEveryTopic()
    {
        IMcpTool split = tool("split", "d", SCHEMA, "Intro.\n\n## Core\ncore body\n\n## Topics on request\n" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + "Fetch with section=.\n\n## Role | rights\nrole body\n### Nested\nnested body\n\n" //$NON-NLS-1$
            + "```\n## Not a heading\n```\n## Last topic\nlast body\n"); //$NON-NLS-1$
        String view = GuideRenderer.renderDefault(split);
        assertTrue(view, view.contains("## Core\ncore body")); //$NON-NLS-1$
        assertTrue(view, view.contains("## Topics on request\nFetch with section=.")); //$NON-NLS-1$
        assertFalse(view, view.contains("role body")); //$NON-NLS-1$
        assertFalse(view, view.contains("last body")); //$NON-NLS-1$
        assertTrue(view, view.contains("| Topic | Fetch with |")); //$NON-NLS-1$
        assertTrue(view, view.contains("| Role \\| rights | section=#role--rights |")); //$NON-NLS-1$
        assertTrue(view, view.contains("| Last topic | section=#last-topic |")); //$NON-NLS-1$
        assertFalse("level-three headings are not topics", view.contains("| Nested |")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("the full render stays whole", GuideRenderer.render(split).contains("last body")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testRenderDefaultWithTheBoundaryLastHasNoTable()
    {
        IMcpTool split = tool("split", "d", SCHEMA, "Intro.\n\n## Topics on request\nNothing below.\n"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        String view = GuideRenderer.renderDefault(split);
        assertTrue(view, view.endsWith("Nothing below.\n\n")); //$NON-NLS-1$
        assertFalse(view, view.contains("| Topic |")); //$NON-NLS-1$
    }

    @Test
    public void testACoveredToolsGuideNamesItsSkillsAboveTheFirstSection()
    {
        String schema = "{\"type\":\"object\",\"properties\":{}}"; //$NON-NLS-1$
        String covered = GuideRenderer.render(tool("list_modules", "Lists modules.", schema, //$NON-NLS-1$ //$NON-NLS-2$
            "## Topics on request\n\n## Last\nText.\n")); //$NON-NLS-1$
        assertTrue(covered, covered.startsWith("# list_modules\n\nLists modules.\n\nSkill: `edt-module-address`: " //$NON-NLS-1$
            + "load it by name, or resources/read `skill://edt-module-address/SKILL.md`.\n\n## Parameters\n")); //$NON-NLS-1$
        String shared = GuideRenderer.render(tool("read_module_source", "Reads.", schema, "")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(shared, shared.contains("\nSkills: `edt-bsl-code`, `edt-module-address`: load one by name, " //$NON-NLS-1$
            + "or resources/read `skill://<name>/SKILL.md`.\n\n## Parameters\n")); //$NON-NLS-1$
        String uncovered = GuideRenderer.render(tool("get_edt_version", "Version.", schema, "")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals("# get_edt_version\n\nVersion.\n\n## Parameters\nNo parameters.\n", uncovered); //$NON-NLS-1$
        assertTrue("the default view of a guide with topics keeps the pointer", //$NON-NLS-1$
            GuideRenderer.renderDefault(tool("list_modules", "Lists modules.", schema, //$NON-NLS-1$ //$NON-NLS-2$
                "## Topics on request\n\n## Last\nText.\n")).contains("Skill: `edt-module-address`")); //$NON-NLS-1$ //$NON-NLS-2$
    }
}
