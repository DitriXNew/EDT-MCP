/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * {@link SearchHit#ofPath}: a template body, a module, and a missing path.
 */
public class SearchHitTest
{
    @Test
    public void templateBodyIsNamedByItsTemplate()
    {
        SearchHit hit = SearchHit.ofPath("src/CommonTemplates/Layout/Template.txt"); //$NON-NLS-1$
        assertTrue(hit.isTemplate());
    }

    @Test
    public void missingPathIsRefusedByName()
    {
        for (String path : new String[] { null, "" }) //$NON-NLS-1$
        {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> SearchHit.ofPath(path));
            assertEquals("projectRelativePath is required", e.getMessage()); //$NON-NLS-1$
        }
    }
}
