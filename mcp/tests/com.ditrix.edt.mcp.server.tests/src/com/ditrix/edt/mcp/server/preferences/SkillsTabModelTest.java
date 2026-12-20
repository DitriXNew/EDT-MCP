/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.preferences;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.List;

import org.junit.Test;

import com.ditrix.edt.mcp.server.skills.SkillCatalogue;
import com.ditrix.edt.mcp.server.skills.SkillFixtures;

/** The Skills tab shows the catalogue's skills in listing order, each with its description, tools and body. */
public class SkillsTabModelTest
{
    @Test
    public void testRowsFollowTheCatalogue()
    {
        SkillsTabModel model = new SkillsTabModel(SkillFixtures.catalogue(true, false));
        assertArrayEquals(SkillCatalogue.NAMES.toArray(String[]::new), model.names());
        String first = SkillCatalogue.NAMES.get(0);
        SkillsTabModel.Row row = model.row(0);
        assertEquals(first, row.name());
        assertEquals("skill://" + first + "/SKILL.md", row.uri());
        assertEquals(SkillFixtures.description(first), row.description());
        assertEquals("tool_a, tool_b", row.tools());
        assertEquals("the body without the frontmatter, LF line ends",
            "# " + first + "\n\nBody. \u0421\u043f\u0440\u0430\u0432\u043e\u0447\u043d\u0438\u043a.", row.body());
        assertEquals("a skill listing no tools shows none", "", model.row(2).tools());
    }

    @Test
    public void testNoSelectionIsNoRow()
    {
        SkillsTabModel model = new SkillsTabModel(SkillFixtures.catalogue(false, false));
        assertNull(model.row(-1));
        assertNull(model.row(SkillCatalogue.NAMES.size()));
    }

    @Test
    public void testTheBundledSkillsAreShownWithTheirTools()
    {
        List<SkillsTabModel.Row> rows = new SkillsTabModel(SkillCatalogue.bundled()).rows();
        assertEquals(SkillCatalogue.NAMES.size(), rows.size());
        for (SkillsTabModel.Row row : rows)
        {
            assertTrue(row.name(), !row.tools().isEmpty() && row.body().startsWith("# "));
        }
    }
}
