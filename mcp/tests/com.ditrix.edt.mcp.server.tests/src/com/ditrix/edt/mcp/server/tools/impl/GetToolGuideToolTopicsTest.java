/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Map;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.tools.McpToolRegistry;
import com.ditrix.edt.mcp.server.tools.GuideRenderer;
import com.ditrix.edt.mcp.server.protocol.OutputSizeGuard;

/** A guide larger than the cap: default answer is the core plus topics, mode=full is cut with advice. */
public class GetToolGuideToolTopicsTest
{
    private static final String TOOL = "big_guide_tool"; //$NON-NLS-1$

    private final GetToolGuideTool guideTool = new GetToolGuideTool();

    @Before
    public void setUp()
    {
        McpToolRegistry.getInstance().clear();
        McpToolRegistry.getInstance().register(new IMcpTool()
        {
            @Override
            public String getName()
            {
                return TOOL;
            }

            @Override
            public String getDescription()
            {
                return "Stub."; //$NON-NLS-1$
            }

            @Override
            public String getInputSchema()
            {
                return "{\"type\":\"object\",\"properties\":{}}"; //$NON-NLS-1$
            }

            @Override
            public String execute(Map<String, String> params)
            {
                return ""; //$NON-NLS-1$
            }

            @Override
            public String getGuide()
            {
                return "Intro.\n\n## Core\ncore text\n\n## Topics on request\nUse section=.\n\n## First topic\n" //$NON-NLS-1$
                    + "first text\n\n## Last topic\n" + "x".repeat(OutputSizeGuard.MAX_CONTENT_CHARS) //$NON-NLS-1$ //$NON-NLS-2$
                    + "\nneedle-in-the-last-topic\n"; //$NON-NLS-1$
            }
        });
    }

    @After
    public void tearDown()
    {
        McpToolRegistry.getInstance().clear();
    }

    private String call(String key, String value)
    {
        return key == null ? guideTool.execute(Map.of("toolName", TOOL)) //$NON-NLS-1$
            : guideTool.execute(Map.of("toolName", TOOL, key, value)); //$NON-NLS-1$
    }

    @Test
    public void testDefaultIsSmallAndListsTheTopics()
    {
        String answer = call(null, null);
        assertTrue(answer.length() < 2_000);
        assertFalse(answer.contains("OUTPUT TRUNCATED")); //$NON-NLS-1$
        assertTrue(answer.contains("| Last topic | section=#last-topic |")); //$NON-NLS-1$
        assertEquals(GuideRenderer.renderDefault(McpToolRegistry.getInstance().getTool(TOOL)), answer);
    }

    @Test
    public void testExplicitFullIsCutWithTheSelectorAdvice()
    {
        String answer = call("mode", "full"); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(answer.length() <= OutputSizeGuard.MAX_CONTENT_CHARS);
        assertTrue(answer.contains("[OUTPUT TRUNCATED]")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("section=<heading|#anchor>")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("query=<text>")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("guide://" + TOOL)); //$NON-NLS-1$
    }

    @Test
    public void testTheLastTopicIsReachableBySectionAndQuery()
    {
        String section = call("section", "#last-topic"); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(section.startsWith("## Last topic\n")); //$NON-NLS-1$
        assertTrue(section.contains("needle-in-the-last-topic")); //$NON-NLS-1$
        String query = call("query", "needle-in-the-last"); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(query, query.contains("Last topic (#last-topic)")); //$NON-NLS-1$
    }

    @Test
    public void testExplicitFullOfASmallGuideIsTheFullRender()
    {
        McpToolRegistry.getInstance().clear();
        McpToolRegistry.getInstance().register(new GetToolGuideTool());
        String full = guideTool.execute(Map.of("toolName", GetToolGuideTool.NAME, "mode", "full")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals(GuideRenderer.render(McpToolRegistry.getInstance().getTool(GetToolGuideTool.NAME)), full);
    }
}
