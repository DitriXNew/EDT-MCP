/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.preferences;

import java.util.List;
import java.util.Set;

import com.ditrix.edt.mcp.server.tools.WorkmateTools;

/** Edits the Tools page's pending exclusions and group opt-in. The bulk checkbox has no stored state. */
final class WorkmateSelection
{
    /** Every built-in tool whose job a Workmate function does; tools it covers only in part are not here. */
    static final Set<String> DUPLICATES = Set.of(
        // 1C_EditMetadata
        "create_metadata", "modify_metadata", "delete_metadata", "apply_metadata_changes", "rename_metadata_object",
        "adopt_metadata_object", "clone_metadata_object",
        // 1c_debug: sessions, breakpoints, variables
        "launch", "debug_status", "debug_pause", "step", "resume", "wait_for_break", "terminate_launch",
        "get_variables", "set_variable", "evaluate_expression", "set_breakpoint", "set_error_breakpoint",
        "list_breakpoints", "remove_breakpoint",
        // 1c_debug: infobases and launch configurations
        "update_database", "create_infobase", "get_applications", "list_configurations",
        // Read, Write, Edit, SearchText, Glob, GetCallHierarchy
        "read_module_source", "read_method_source", "write_module_source", "search_in_code", "list_modules",
        "get_method_call_hierarchy",
        // 1C_Find, 1C_GetObject
        "get_metadata_objects", "get_metadata_details",
        // GetProjects, ImportProjects
        "list_projects", "import_existing_project", "delete_project",
        // GetMarkers, GetProfilingHistory
        "get_project_errors", "get_markers", "get_profiling_results");

    enum Position { ON, OFF, MIXED, UNAVAILABLE }

    private final Set<String> disabled;
    private final List<String> names;
    private boolean enabled;

    WorkmateSelection(WorkmateTools snapshot, Set<String> disabled, boolean enabled)
    {
        this.names = snapshot.names();
        this.disabled = disabled;
        this.enabled = enabled;
    }

    List<String> names()
    {
        return names;
    }

    boolean enabled()
    {
        return enabled;
    }

    void optOut()
    {
        enabled = false;
    }

    boolean checked(String name)
    {
        return enabled && !disabled.contains(name);
    }

    void select(String name, boolean checked)
    {
        if (checked)
        {
            if (!enabled)
            {
                // Starting with one checked row must not opt in its previously hidden siblings.
                disabled.addAll(names);
            }
            enabled = true;
            disabled.remove(name);
        }
        else
        {
            disabled.add(name);
            enabled = !disabled.containsAll(names);
        }
    }

    void selectGroup(boolean checked)
    {
        if (names.isEmpty()) { return; }
        enabled = checked;
        if (checked) { disabled.removeAll(names); }
        else { disabled.addAll(names); }
    }

    void useWorkmate(boolean checked)
    {
        if (names.isEmpty()) { return; }
        selectGroup(checked);
        if (checked) { disabled.addAll(DUPLICATES); }
        else { disabled.removeAll(DUPLICATES); }
    }

    Position position()
    {
        if (names.isEmpty()) { return Position.UNAVAILABLE; }
        if (names.stream().allMatch(this::checked) && disabled.containsAll(DUPLICATES))
        {
            return Position.ON;
        }
        if (names.stream().noneMatch(this::checked) && DUPLICATES.stream().noneMatch(disabled::contains))
        {
            return Position.OFF;
        }
        return Position.MIXED;
    }
}
