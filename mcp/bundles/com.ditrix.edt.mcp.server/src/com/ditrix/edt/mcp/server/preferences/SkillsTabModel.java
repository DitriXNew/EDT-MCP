/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.preferences;

import java.util.List;

import com.ditrix.edt.mcp.server.skills.SkillCatalogue;

/** What the Skills tab shows: one row per served skill, in listing order, read from the {@link SkillCatalogue}. */
public final class SkillsTabModel
{
    /**
     * One skill as the tab shows it.
     *
     * @param tools the covered tools, comma-separated; empty when the skill lists none
     */
    public record Row(String name, String uri, String description, String tools, String body)
    {
    }

    private final List<Row> rows;

    /**
     * @param catalogue the served skills
     */
    public SkillsTabModel(SkillCatalogue catalogue)
    {
        rows = catalogue.skills().stream()
            .map(skill -> new Row(skill.name(), skill.uri(), skill.description(), String.join(", ", skill.tools()), //$NON-NLS-1$
                skill.body().strip()))
            .toList();
    }

    /** @return the rows, in listing order */
    public List<Row> rows()
    {
        return rows;
    }

    /** @return the skill names, in listing order */
    public String[] names()
    {
        return rows.stream().map(Row::name).toArray(String[]::new);
    }

    /**
     * @param index a list selection index, may be out of range ({@code -1} for no selection)
     * @return the row, or {@code null}
     */
    public Row row(int index)
    {
        return index >= 0 && index < rows.size() ? rows.get(index) : null;
    }
}
