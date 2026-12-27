/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.preferences;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.HashSet;
import java.util.List;
import java.util.Map;

import org.junit.Test;

/** The tool tree shows the groups, or a sorted flat list of the matching tools while there is search text. */
public class ToolsTabModelTest
{
    private static final Map<ToolGroup, List<String>> TOOLS = Map.of(
        ToolGroup.APPLICATIONS, List.of("get_infobase", "create_infobase", "launch"),
        ToolGroup.GIT, List.of("set_branch_infobase", "git"),
        ToolGroup.WORKMATE, List.of("workmate_Grep", "workmate_Infobase"));

    private final ToolsTabModel model = new ToolsTabModel(group -> TOOLS.getOrDefault(group, List.of()));

    @Test
    public void testMatchingToolsAreOneSortedListWhateverTheCase()
    {
        List<Object> expected = List.of("create_infobase", "get_infobase", "set_branch_infobase", "workmate_Infobase");
        for (String text : List.of("infobase", "INFOBASE", "  InfoBase "))
        {
            assertFalse(model.flat());
            assertTrue(model.search(text));
            assertTrue(model.flat());
            assertEquals(text, expected, model.roots());
            assertNull("a listed tool is a root", model.parentOf("set_branch_infobase"));
            assertTrue(model.search(""));
        }
    }

    @Test
    public void testBlankTextShowsTheNonEmptyGroups()
    {
        List<Object> groups = List.of(ToolGroup.APPLICATIONS, ToolGroup.WORKMATE, ToolGroup.GIT);
        assertEquals(groups, model.roots());
        for (String text : List.of("", "   "))
        {
            assertTrue(model.search("infobase"));
            assertTrue(model.search(text));
            assertFalse(model.flat());
            assertEquals(groups, model.roots());
            assertEquals(ToolGroup.GIT, model.parentOf("set_branch_infobase"));
        }
    }

    @Test
    public void testNoMatchIsAnEmptyList()
    {
        assertTrue(model.search("no_such_tool"));
        assertTrue(model.flat());
        assertEquals(List.of(), model.roots());
    }

    @Test
    public void testUnchangedSearchIsReported()
    {
        assertFalse(model.search(" "));
        assertTrue(model.search("git"));
        assertFalse(model.search("GIT "));
    }

    @Test
    public void testAToolOfTwoGroupsIsListedOnce()
    {
        ToolsTabModel shared = new ToolsTabModel(group -> List.of("git"));
        shared.search("git");
        assertEquals(List.of("git"), shared.roots());
    }

    @Test
    public void testEveryToolOfTheRealGroupsIsFoundOnce()
    {
        ToolsTabModel real = new ToolsTabModel(ToolGroup::getToolNames);
        real.search("_");
        List<Object> found = real.roots();
        assertEquals(found.size(), new HashSet<>(found).size());
        for (ToolGroup group : ToolGroup.values())
        {
            for (String name : group.getToolNames())
            {
                assertEquals(name, name.contains("_"), found.contains(name));
            }
        }
    }
}
