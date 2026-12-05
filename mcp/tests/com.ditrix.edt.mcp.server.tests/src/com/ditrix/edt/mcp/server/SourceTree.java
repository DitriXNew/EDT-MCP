/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server;

import static org.junit.Assert.assertNotNull;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Where a test that reads the sources finds them: the checkout, found by walking up from the working directory to
 * the folder that holds {@code CLAUDE.md}.
 */
public final class SourceTree
{
    private SourceTree()
    {
        // Utility class
    }

    /** @return the root of the checkout */
    public static Path root()
    {
        Path root = Path.of(System.getProperty("user.dir")).toAbsolutePath(); //$NON-NLS-1$
        while (root != null && !Files.isRegularFile(root.resolve("CLAUDE.md"))) //$NON-NLS-1$
        {
            root = root.getParent();
        }
        assertNotNull("cannot locate the source tree", root); //$NON-NLS-1$
        return root;
    }
}
