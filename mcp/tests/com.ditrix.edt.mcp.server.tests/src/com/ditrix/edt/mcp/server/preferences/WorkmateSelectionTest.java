/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.preferences;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import org.junit.Test;

import com.ditrix.edt.mcp.server.preferences.WorkmateSelection.Position;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.settings.ToolPolicy;
import com.ditrix.edt.mcp.server.tools.McpToolRegistry;
import com.ditrix.edt.mcp.server.tools.WorkmateTools;
import com.ditrix.edt.mcp.server.tools.registry.BuiltInToolRegistrar;

public class WorkmateSelectionTest
{
    private final Set<String> disabled = new HashSet<>(Set.of("git", "workmate_OtherVersion"));
    private final WorkmateTools snapshot = new WorkmateTools(Map.of(
        "workmate_Read", mock(IMcpTool.class), "workmate_Write", mock(IMcpTool.class)), "Available");
    private final WorkmateSelection selection = new WorkmateSelection(snapshot, disabled, false);

    @Test public void everyDuplicateIsARegisteredToolThatShipsEnabled()
    {
        assertEquals(39, WorkmateSelection.DUPLICATES.size());
        // Turning the switch off checks every duplicate, so a tool that ships unchecked must not be one.
        assertTrue(java.util.Collections.disjoint(ToolPolicy.DEFAULT_DISABLED, WorkmateSelection.DUPLICATES));
        McpToolRegistry registry = mock(McpToolRegistry.class);
        BuiltInToolRegistrar.registerAll(registry);
        verify(registry).replaceAll(argThat(tools -> tools.stream().map(IMcpTool::getName).toList()
            .containsAll(WorkmateSelection.DUPLICATES)), any());
    }

    @Test public void bothDirectionsOnlyChangeTheTwoSetsAndManualEditsRecomputePosition()
    {
        assertEquals(Position.OFF, selection.position());
        selection.select("workmate_Write", true);
        assertFalse(selection.checked("workmate_Read"));
        assertTrue(selection.checked("workmate_Write"));
        assertEquals(Position.MIXED, selection.position());

        selection.useWorkmate(true);
        assertTrue(selection.enabled());
        assertEquals(Position.ON, selection.position());
        Set<String> expected = new HashSet<>(Set.of("git", "workmate_OtherVersion"));
        expected.addAll(WorkmateSelection.DUPLICATES);
        assertEquals(expected, disabled);
        disabled.remove("delete_metadata");
        assertEquals(Position.MIXED, selection.position());
        disabled.add("delete_metadata");
        assertEquals(Position.ON, selection.position());
        selection.select("workmate_Read", false);
        assertEquals(Position.MIXED, selection.position());

        selection.useWorkmate(false);
        assertFalse(selection.enabled());
        assertEquals(Position.OFF, selection.position());
        assertEquals(Set.of("git", "workmate_OtherVersion", "workmate_Read", "workmate_Write"), disabled);
        selection.selectGroup(true);
        assertEquals(Position.MIXED, selection.position());
        assertEquals(Set.of("git", "workmate_OtherVersion"), disabled);
    }

    @Test public void noRegistryLeavesSavedOptInAndDuplicatesUntouched()
    {
        disabled.add("delete_metadata");
        var absent = new WorkmateSelection(WorkmateTools.empty("Not installed"), disabled, true);
        assertEquals(Position.UNAVAILABLE, absent.position());
        absent.useWorkmate(true);
        absent.useWorkmate(false);
        absent.selectGroup(false);
        assertTrue(absent.enabled());
        assertEquals(Set.of("git", "workmate_OtherVersion", "delete_metadata"), disabled);
    }
}
