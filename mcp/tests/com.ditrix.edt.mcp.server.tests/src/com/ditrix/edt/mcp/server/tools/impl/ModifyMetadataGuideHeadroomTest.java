/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com.ditrix.edt.mcp.server.tools.McpToolRegistry;
import com.ditrix.edt.mcp.server.utils.GuideLoader;
import com.ditrix.edt.mcp.server.utils.GuideRenderer;
import com.ditrix.edt.mcp.server.utils.GuideSections;

/** Keeps the default answer within budget without losing the instructions reached through a shorter introduction. */
public class ModifyMetadataGuideHeadroomTest
{
    @Before
    public void setUp()
    {
        McpToolRegistry.getInstance().clear();
        GuideLoader.clearCache();
        McpToolRegistry.getInstance().register(new ModifyMetadataTool());
    }

    @After
    public void tearDown()
    {
        McpToolRegistry.getInstance().clear();
        GuideLoader.clearCache();
    }

    @Test
    public void defaultGuideLeavesRoomForConcurrentGuideChanges()
    {
        String guide = defaultGuide();
        System.out.println("MODIFY_METADATA_HEADROOM_GUIDE_CHARS=" + guide.length());
        assertTrue("the default answer must offer the trailing topic",
            guide.contains("| Additional columns | section=#additional-columns |"));
        assertTrue("default modify_metadata answer must stay within 80000 characters: " + guide.length(),
            guide.length() <= 80_000);
    }

    @Test
    public void introductionLinksToTheCompleteMembershipInstructions()
    {
        String guide = fullGuide();
        String introduction = GuideLoader.load("modify_metadata").lines().findFirst().orElseThrow();
        Matcher pointer = Pattern.compile("\\[Editing a membership list \\(content\\)\\]\\((#[^)]+)\\)")
            .matcher(introduction);
        assertTrue("the introduction must link to the membership instructions", pointer.find());
        GuideSections.Section section = GuideSections.parse(guide).find(pointer.group(1));
        assertNotNull("the membership link must resolve: " + pointer.group(1), section);
        assertEquals("Editing a membership list (content)", section.heading());
        assertTrue("the membership topic must be a row of the default answer's table",
            defaultGuide().contains("| Editing a membership list (content) | section=" + pointer.group(1) + " |"));
        String membership = section.text();
        for (String kind : List.of("CommonAttribute", "ExchangePlan", "Catalog", "Document", "Subsystem"))
        {
            assertTrue("the linked section must document " + kind,
                membership.contains("**" + kind + "** (`" + kind + ".<Name>`"));
        }
        assertTrue("nested subsystem FQNs must remain documented",
            membership.contains("`Subsystem.<Parent>.Subsystem.<Child>`"));
        assertTrue("membership edits must retain their dedicated payload constraint",
            membership.contains("`content` payload instead of `properties`"));
    }

    private static String defaultGuide()
    {
        return new GetToolGuideTool().execute(Map.of("toolName", "modify_metadata"));
    }

    private static String fullGuide()
    {
        return GuideRenderer.render(McpToolRegistry.getInstance().getTool("modify_metadata"));
    }
}
