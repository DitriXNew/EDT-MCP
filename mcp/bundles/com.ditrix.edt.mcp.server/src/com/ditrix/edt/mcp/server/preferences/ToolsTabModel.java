/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.preferences;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;

/** What the tool tree shows: the groups or, while there is search text, a flat list of the matching tools. */
final class ToolsTabModel
{
    private final Function<ToolGroup, List<String>> namesOf;
    private String search = ""; //$NON-NLS-1$

    /**
     * @param namesOf the tools of a group, read on every call because the Workmate group is filled later
     */
    ToolsTabModel(Function<ToolGroup, List<String>> namesOf)
    {
        this.namesOf = namesOf;
    }

    /**
     * @param text the search field's text; blank text shows the groups
     * @return whether the shown content may have changed
     */
    boolean search(String text)
    {
        String wanted = text.strip().toLowerCase(Locale.ROOT);
        if (wanted.equals(search)) { return false; }
        search = wanted;
        return true;
    }

    /** @return whether the tools are shown without their groups */
    boolean flat()
    {
        return !search.isEmpty();
    }

    /** @return whether the search text is a part of the tool's name, ignoring case */
    boolean matches(String toolName)
    {
        return toolName.toLowerCase(Locale.ROOT).contains(search);
    }

    /** @return the non-empty {@link ToolGroup groups}, or only the matching tool names when {@link #flat()} */
    List<Object> roots()
    {
        var groups = Arrays.stream(ToolGroup.values()).filter(group -> !namesOf.apply(group).isEmpty());
        if (!flat())
        {
            return groups.<Object>map(group -> group).toList();
        }
        return groups.flatMap(group -> namesOf.apply(group).stream()).filter(this::matches).distinct()
            .sorted(String.CASE_INSENSITIVE_ORDER).<Object>map(name -> name).toList();
    }

    /** @return the group the tool is shown under, or {@code null} when it is a root of the flat list */
    ToolGroup parentOf(String toolName)
    {
        return flat() ? null : ToolGroup.getGroupForTool(toolName);
    }
}
