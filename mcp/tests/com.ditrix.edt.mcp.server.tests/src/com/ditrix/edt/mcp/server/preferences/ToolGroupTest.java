/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.preferences;

import static org.junit.Assert.*;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.junit.Test;

/**
 * Tests for {@link ToolGroup} enum.
 * Verifies tool grouping, membership, and lookup.
 */
public class ToolGroupTest
{
    // === Group definitions ===

    @Test
    public void testAllGroupsHaveTools()
    {
        for (ToolGroup group : ToolGroup.values())
        {
            // Workmate is empty until a compatible registry is enabled.
            if (group == ToolGroup.WORKMATE) { continue; }
            assertFalse("Group " + group.getId() + " should have tools",
                group.getToolNames().isEmpty());
        }
    }

    @Test
    public void testAllGroupsHaveDisplayName()
    {
        for (ToolGroup group : ToolGroup.values())
        {
            assertNotNull("Group should have display name", group.getDisplayName());
            assertFalse("Display name should not be empty", group.getDisplayName().isEmpty());
        }
    }

    @Test
    public void testAllGroupsHaveDescription()
    {
        for (ToolGroup group : ToolGroup.values())
        {
            assertNotNull("Group should have description", group.getDescription());
            assertFalse("Description should not be empty", group.getDescription().isEmpty());
        }
    }

    @Test
    public void testAllGroupsHaveUniqueIds()
    {
        Set<String> ids = new HashSet<>();
        for (ToolGroup group : ToolGroup.values())
        {
            assertTrue("Duplicate group ID: " + group.getId(), ids.add(group.getId()));
        }
    }

    @Test
    public void testGroupCount()
    {
        // 9 original groups + GIT (added so the default-disabled 'git' tool is reachable from the
        // Tools tab, which builds its tree from ToolGroup.values()) + COMPARISON (the three-way
        // comparison family, kept together so the single comparison slot is toggled in one place).
        assertEquals("Should have 12 tool groups", 12, ToolGroup.values().length);
    }

    // === Tool membership ===

    @Test
    public void testNoToolInMultipleGroups()
    {
        Set<String> allTools = new HashSet<>();
        for (ToolGroup group : ToolGroup.values())
        {
            for (String toolName : group.getToolNames())
            {
                assertTrue("Tool '" + toolName + "' is in multiple groups", allTools.add(toolName));
            }
        }
    }

    @Test
    public void testTotalToolCount()
    {
        int count = 0;
        for (ToolGroup group : ToolGroup.values())
        {
            count += group.getToolNames().size();
        }
        assertEquals("Total tool count should match getTotalToolCount()",
            count, ToolGroup.getTotalToolCount());
        assertTrue("Total tool count should be greater than zero", count > 0);
    }

    @Test
    public void testToolNamesAreUnmodifiable()
    {
        List<String> names = ToolGroup.CORE.getToolNames();
        try
        {
            names.add("hacked"); //$NON-NLS-1$
            fail("Tool names list should be unmodifiable");
        }
        catch (UnsupportedOperationException e)
        {
            // Expected
        }
    }

    // === Reverse lookup ===

    @Test
    public void testGetGroupForToolFound()
    {
        assertEquals(ToolGroup.CORE, ToolGroup.getGroupForTool("get_edt_version"));
        assertEquals(ToolGroup.PROBLEMS, ToolGroup.getGroupForTool("get_project_errors"));
        assertEquals(ToolGroup.APPLICATIONS, ToolGroup.getGroupForTool("list_configurations"));
        assertEquals(ToolGroup.DEBUG, ToolGroup.getGroupForTool("set_breakpoint"));
        assertEquals(ToolGroup.BSL_CODE, ToolGroup.getGroupForTool("read_module_source"));
        assertEquals(ToolGroup.REFACTORING, ToolGroup.getGroupForTool("rename_metadata_object"));
        assertEquals(ToolGroup.REFACTORING, ToolGroup.getGroupForTool("dcs")); //$NON-NLS-1$
    }

    @Test
    public void testGetGroupForToolNotFound()
    {
        assertNull(ToolGroup.getGroupForTool("nonexistent_tool"));
    }

    @Test
    public void testGetGroupForToolNull()
    {
        assertNull(ToolGroup.getGroupForTool(null));
    }

    @Test
    public void testEveryToolHasReverseLookup()
    {
        for (ToolGroup group : ToolGroup.values())
        {
            for (String toolName : group.getToolNames())
            {
                assertEquals("Tool '" + toolName + "' reverse lookup should return its group",
                    group, ToolGroup.getGroupForTool(toolName));
            }
        }
    }

    // === Specific group content ===

    @Test
    public void testCoreGroupContents()
    {
        List<String> tools = ToolGroup.CORE.getToolNames();
        assertTrue(tools.contains("get_edt_version"));
        assertTrue(tools.contains("list_projects"));
        assertTrue(tools.contains("get_configuration_properties"));
        assertTrue(tools.contains("export_configuration_to_xml"));
        assertTrue(tools.contains("import_configuration_from_xml"));
        assertTrue(tools.contains("import_project_from_file")); //$NON-NLS-1$
        assertTrue(tools.contains("import_existing_project")); //$NON-NLS-1$
        assertTrue(tools.contains("set_extension_base_project")); //$NON-NLS-1$
        assertTrue(tools.contains("delete_project"));
        assertTrue(tools.contains("resync_to_disk"));
        assertTrue(tools.contains("create_project"));
        assertTrue(tools.contains("get_server_status")); //$NON-NLS-1$
        assertTrue(tools.contains("get_tool_guide")); //$NON-NLS-1$
        assertTrue(tools.contains("list_toolsets")); //$NON-NLS-1$
        assertTrue(tools.contains("enable_toolset")); //$NON-NLS-1$
        assertTrue(tools.contains("get_event_log")); //$NON-NLS-1$
        assertTrue(tools.contains("get_mcp_history")); //$NON-NLS-1$
        assertTrue(tools.contains("get_bm_activity")); //$NON-NLS-1$
        assertEquals(21, tools.size());
    }

    @Test
    public void testDebugGroupContents()
    {
        List<String> tools = ToolGroup.DEBUG.getToolNames();
        assertTrue(tools.contains("set_breakpoint"));
        assertTrue(tools.contains("resume"));
        assertTrue(tools.contains("get_variables"));
        assertTrue(tools.contains("set_variable"));
        assertTrue(tools.contains("stop_profiling")); //$NON-NLS-1$
        // The workspace-wide break-on-error switch sits in the same group as the line
        // breakpoints it complements: whoever may set one may set the other.
        assertTrue(tools.contains("set_error_breakpoint")); //$NON-NLS-1$
        // Pausing a running session is the counterpart of resume, so it rides the same group.
        assertTrue(tools.contains("debug_pause")); //$NON-NLS-1$
        assertTrue(tools.contains("manage_profiling_results")); //$NON-NLS-1$
        assertFalse(tools.contains("debug_yaxunit_tests"));
        assertEquals(16, tools.size());
    }

    @Test
    public void testApplicationsGroupIncludesTerminateLaunch()
    {
        List<String> tools = ToolGroup.APPLICATIONS.getToolNames();
        assertTrue("terminate_launch must be registered in APPLICATIONS group",
            tools.contains("terminate_launch"));
        // Reverse lookup must agree
        assertEquals(ToolGroup.APPLICATIONS, ToolGroup.getGroupForTool("terminate_launch"));
    }

    @Test
    public void testApplicationsGroupIncludesLaunchConfigTools()
    {
        List<String> tools = ToolGroup.APPLICATIONS.getToolNames();
        assertTrue("create_launch_config must be registered in APPLICATIONS group",
            tools.contains("create_launch_config"));
        assertTrue("delete_launch_config must be registered in APPLICATIONS group",
            tools.contains("delete_launch_config"));
        assertEquals(ToolGroup.APPLICATIONS, ToolGroup.getGroupForTool("create_launch_config"));
        assertEquals(ToolGroup.APPLICATIONS, ToolGroup.getGroupForTool("delete_launch_config"));
    }

    @Test
    public void testApplicationsGroupIncludesInfobaseSessions()
    {
        assertTrue(ToolGroup.APPLICATIONS.getToolNames().contains("infobase_sessions")); //$NON-NLS-1$
        assertEquals(ToolGroup.APPLICATIONS,
            ToolGroup.getGroupForTool("infobase_sessions")); //$NON-NLS-1$
    }

    @Test
    public void testRefactoringGroupContents()
    {
        List<String> tools = ToolGroup.REFACTORING.getToolNames();
        assertTrue(tools.contains("rename_metadata_object"));
        assertTrue(tools.contains("delete_metadata"));
        // create_metadata is the unified FQN-addressed create (folded the former
        // create_metadata_object + add_metadata_attribute).
        assertTrue(tools.contains("create_metadata"));
        assertFalse(tools.contains("create_metadata_object"));
        assertFalse(tools.contains("add_metadata_attribute"));
        // The unified property writer belongs here too (it also edits form members by FQN; the former
        // add_form_*/set_form_item_property/delete_form_item tools were folded into
        // create/modify/delete_metadata and removed in F4b).
        assertTrue(tools.contains("modify_metadata"));
        assertTrue(tools.contains("template_content")); //$NON-NLS-1$
        assertTrue(tools.contains("clone_metadata_object")); //$NON-NLS-1$
        assertTrue(tools.contains("clone_metadata_set")); //$NON-NLS-1$
        assertTrue(tools.contains("adopt_metadata_object")); //$NON-NLS-1$
        assertTrue(tools.contains("dcs")); //$NON-NLS-1$
        assertFalse(tools.contains("add_form_attribute"));
        assertFalse(tools.contains("set_form_item_property"));
        assertFalse(tools.contains("add_form_command"));
        assertFalse(tools.contains("delete_form_item"));
        assertFalse(tools.contains("add_form_item"));
        assertTrue(tools.contains("sort_metadata"));
        assertTrue(tools.contains("set_extension_object_mapping")); //$NON-NLS-1$
        assertTrue(tools.contains("move_methods"));
        assertEquals(14, tools.size());
    }
}
