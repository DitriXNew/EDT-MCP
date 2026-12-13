/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com.ditrix.edt.mcp.server.tools.registry.BuiltInToolRegistrar;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.tools.McpToolRegistry;
import com.ditrix.edt.mcp.server.utils.GuideLoader;
import com.ditrix.edt.mcp.server.tools.GuideRenderer;
import com.ditrix.edt.mcp.server.utils.GuideSections;
import com.ditrix.edt.mcp.server.utils.MarkdownUtils;
import com.ditrix.edt.mcp.server.protocol.OutputSizeGuard;

/**
 * A default {@code get_tool_guide} call returns {@link GuideRenderer#renderDefault}, and the protocol
 * handler then applies {@link OutputSizeGuard#cap} to that text with nothing wrapped around it. A guide
 * over {@link OutputSizeGuard#MAX_CONTENT_CHARS} would reach the client cut short with an
 * {@code [OUTPUT TRUNCATED]} tail, so every default answer must stay within {@link #DEFAULT_GUIDE_BUDGET}
 * (the margin lets concurrent guide changes land), and a guide that outgrows it declares a
 * {@code ## Topics on request} heading: the core is served by default, each topic with {@code section=}.
 * The whole guide is read through {@code resources/read}, which is not capped (issues #737, #1166).
 */
public class GuideOutputSizeTest
{
    /** The largest default get_tool_guide answer of any tool, in characters. */
    private static final int DEFAULT_GUIDE_BUDGET = 80_000;

    /** The largest level-two section of a guide that declares the topics heading, in characters. */
    private static final int SECTION_BUDGET = 12_000;

    private static final Pattern ANCHOR_LINK = Pattern.compile("\\]\\(#([^)\\s]+)\\)"); //$NON-NLS-1$

    private final GetToolGuideTool guideTool = new GetToolGuideTool();
    private McpToolRegistry registry;

    @Before
    public void setUp()
    {
        registry = McpToolRegistry.getInstance();
        registry.clear();
        BuiltInToolRegistrar.registerAll(registry);
        GuideLoader.clearCache();
    }

    @After
    public void tearDown()
    {
        registry.clear();
        GuideLoader.clearCache();
    }

    private String fullGuide(String toolName)
    {
        Map<String, String> params = new HashMap<>();
        params.put("toolName", toolName); //$NON-NLS-1$
        return guideTool.execute(params);
    }

    @Test
    public void testTheModifyMetadataDefaultAnswerIsTheCoreAndATopicTable()
    {
        String guide = fullGuide("modify_metadata"); //$NON-NLS-1$
        System.out.println("get_tool_guide('modify_metadata'): " + guide.length() + " of " //$NON-NLS-1$ //$NON-NLS-2$
            + DEFAULT_GUIDE_BUDGET + " characters"); //$NON-NLS-1$
        assertTrue("the default answer must name its topics heading", //$NON-NLS-1$
            guide.contains("\n## " + GuideSections.TOPICS_HEADING + "\n")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(guide.contains("| Topic | Fetch with |")); //$NON-NLS-1$
        assertTrue(guide.contains("| Additional columns | section=#additional-columns |")); //$NON-NLS-1$
        assertFalse("topic bodies stay out of the default answer", //$NON-NLS-1$
            guide.contains("An additional column is")); //$NON-NLS-1$
        assertTrue("the core stays in the default answer", guide.contains("## Reverting (no undo)")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("modify_metadata default answer " + guide.length() + " over " + DEFAULT_GUIDE_BUDGET, //$NON-NLS-1$ //$NON-NLS-2$
            guide.length() <= DEFAULT_GUIDE_BUDGET);
        assertSame("the cap must leave the default answer untouched", guide, OutputSizeGuard.cap(guide));
    }

    @Test
    public void testNoRegisteredGuideExceedsTheDefaultBudget()
    {
        List<String> over = new ArrayList<>();
        for (IMcpTool tool : registry.getAllTools())
        {
            String guide = fullGuide(tool.getName());
            if (guide.length() > DEFAULT_GUIDE_BUDGET)
            {
                over.add(tool.getName() + '=' + guide.length());
            }
        }
        assertTrue("default get_tool_guide answers over " + DEFAULT_GUIDE_BUDGET //$NON-NLS-1$
            + " characters (declare '## Topics on request' in the guide): " + over, over.isEmpty()); //$NON-NLS-1$
    }

    @Test
    public void testEverySectionOfAGuideWithTopicsIsSmall()
    {
        List<String> over = new ArrayList<>();
        int guides = 0;
        for (IMcpTool tool : registry.getAllTools())
        {
            GuideSections sections = GuideSections.parse(GuideRenderer.render(tool));
            GuideSections.Topics split = sections.topics();
            if (split == null)
            {
                continue;
            }
            guides++;
            for (GuideSections.Section section : split.topics())
            {
                if (section.text().length() > SECTION_BUDGET)
                {
                    over.add(tool.getName() + ": " + section.heading() + '=' + section.text().length()); //$NON-NLS-1$
                }
            }
        }
        assertTrue("at least modify_metadata declares topics", guides > 0); //$NON-NLS-1$
        assertTrue("sections over " + SECTION_BUDGET + " characters in a guide with topics: " + over, //$NON-NLS-1$ //$NON-NLS-2$
            over.isEmpty());
    }

    @Test
    public void testEverySectionOfTheModifyMetadataCoreIsSmall()
    {
        GuideSections sections = GuideSections.parse(GuideRenderer.render(registry.getTool("modify_metadata"))); //$NON-NLS-1$
        List<String> over = new ArrayList<>();
        for (String line : GuideRenderer.renderDefault(registry.getTool("modify_metadata")).split("\n")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            if (line.startsWith("## ")) //$NON-NLS-1$
            {
                GuideSections.Section section = sections.find(line);
                if (section != null && section.text().length() > SECTION_BUDGET)
                {
                    over.add(section.heading() + '=' + section.text().length());
                }
            }
        }
        assertTrue("core sections over " + SECTION_BUDGET + ": " + over, over.isEmpty()); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testEveryTopicIsReachableWithSectionAndItsSelectorIsListed()
    {
        int topics = 0;
        for (IMcpTool tool : registry.getAllTools())
        {
            String full = GuideRenderer.render(tool);
            GuideSections.Topics split = GuideSections.parse(full).topics();
            if (split == null)
            {
                continue;
            }
            String defaultView = GuideRenderer.renderDefault(tool);
            for (GuideSections.Section topic : split.topics())
            {
                topics++;
                String row = "| " + MarkdownUtils.escapeForTable(topic.heading()) + " | section=#" //$NON-NLS-1$ //$NON-NLS-2$
                    + topic.anchor() + " |"; //$NON-NLS-1$
                assertTrue(tool.getName() + " default view must list " + row, defaultView.contains(row)); //$NON-NLS-1$
                Map<String, String> params = new HashMap<>();
                params.put("toolName", tool.getName()); //$NON-NLS-1$
                params.put("section", "#" + topic.anchor()); //$NON-NLS-1$ //$NON-NLS-2$
                assertEquals(tool.getName() + " section=#" + topic.anchor(), topic.text(), guideTool.execute(params)); //$NON-NLS-1$
            }
        }
        assertTrue("modify_metadata must have topics", topics > 0); //$NON-NLS-1$
    }

    @Test
    public void testTheDefaultAnswerOfAGuideWithoutTopicsIsTheWholeGuide()
    {
        int checked = 0;
        for (IMcpTool tool : registry.getAllTools())
        {
            String full = GuideRenderer.render(tool);
            if (GuideSections.parse(full).topics() != null)
            {
                continue;
            }
            checked++;
            assertEquals(tool.getName() + " default answer must equal the whole guide", full, //$NON-NLS-1$
                GuideRenderer.renderDefault(tool));
        }
        assertTrue("most tools declare no topics", checked > 0); //$NON-NLS-1$
    }

    @Test
    public void testNoGuideLinksToAnAnchorThatDoesNotResolve()
    {
        List<String> broken = new ArrayList<>();
        for (IMcpTool tool : registry.getAllTools())
        {
            String full = GuideRenderer.render(tool);
            GuideSections sections = GuideSections.parse(full);
            Matcher link = ANCHOR_LINK.matcher(tool.getGuide());
            while (link.find())
            {
                if (sections.find("#" + link.group(1)) == null) //$NON-NLS-1$
                {
                    broken.add(tool.getName() + " -> #" + link.group(1)); //$NON-NLS-1$
                }
            }
        }
        assertTrue("guide links to anchors that no heading has: " + broken, broken.isEmpty()); //$NON-NLS-1$
    }

    @Test
    public void testEveryGuideListsItsAdditionalColumnsSectionInTheSummary()
    {
        for (String toolName : List.of("create_metadata", "modify_metadata", "delete_metadata", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "get_metadata_details", "rename_metadata_object")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            Map<String, String> params = new HashMap<>();
            params.put("toolName", toolName); //$NON-NLS-1$
            params.put("mode", "summary"); //$NON-NLS-1$ //$NON-NLS-2$
            String summary = guideTool.execute(params);
            assertTrue(toolName + " summary must list the level-2 section: " + summary, //$NON-NLS-1$
                summary.contains("Additional columns")); //$NON-NLS-1$
            params.remove("mode"); //$NON-NLS-1$
            params.put("section", "Additional columns"); //$NON-NLS-1$ //$NON-NLS-2$
            String section = guideTool.execute(params);
            assertFalse(toolName + ": " + section, section.startsWith("{")); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(toolName + ": " + section, section.contains("Column.<TabularSection>.<Name>")); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }
}
