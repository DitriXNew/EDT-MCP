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
    /**
     * The metadata writes 1C_EditMetadata covers in full; two write paths over one model get in each
     * other's way. Reads, debugging and DCS stay: other tools here refer the agent to them.
     */
    static final Set<String> DUPLICATES = Set.of("create_metadata", "modify_metadata", "delete_metadata",
        "apply_metadata_changes", "rename_metadata_object", "adopt_metadata_object", "clone_metadata_object");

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
