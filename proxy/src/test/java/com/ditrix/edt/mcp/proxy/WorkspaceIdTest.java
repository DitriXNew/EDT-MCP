/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
// Mirrors com.ditrix.edt.mcp.server.protocol.WorkspaceIdTest of the EDT plugin, which this module does not compile against.
// Everything but this note and the package line is identical to it; MirroredSourcesTest compares the two files.
package com.ditrix.edt.mcp.proxy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

/** The id a workspace is selected by; the plugin and the proxy derive it alike. */
public class WorkspaceIdTest
{
    /** A workspace location and its id. The same table pins every mirror of {@link WorkspaceId}. */
    static final String[][] VECTORS = {
        // a Windows location is case-folded, segment included, with either separator and without a trailing one
        { "C:\\Users\\someone\\EDT-main", "edt-main~2120" },
        { "c:/users/SOMEONE/edt-main/", "edt-main~2120" },
        { "C:\\Users\\someone\\EDT-main\\", "edt-main~2120" },
        { "D:\\Work\\ERP-task-1", "erp-task-1~6b28" },
        // a POSIX location hashes as spelled
        { "/home/someone/EDT-main", "EDT-main~cf4c" },
        { "/home/someone/EDT-main/", "EDT-main~cf4c" },
        { "/home/someone/edt-main", "edt-main~f296" },
        // a root has no last segment
        { "C:\\", "workspace~826c" },
        { "/", "workspace~8a5e" },
    };

    @Test
    public void everyVectorHasItsId()
    {
        for (String[] vector : VECTORS)
        {
            assertEquals(vector[0], vector[1], WorkspaceId.of(vector[0]));
        }
    }

    @Test
    public void everySpellingOfOneWindowsFolderHasOneCompleteId()
    {
        String id = WorkspaceId.of("C:\\Users\\someone\\EDT-main"); //$NON-NLS-1$
        assertEquals(id, WorkspaceId.of("c:/users/SOMEONE/edt-main/")); //$NON-NLS-1$
        assertEquals(id, WorkspaceId.of("C:/USERS/someone/EDT-MAIN")); //$NON-NLS-1$
    }

    @Test
    public void noLocationHasNoId()
    {
        assertNull(WorkspaceId.of(null));
        assertNull(WorkspaceId.of("  ")); //$NON-NLS-1$
    }
}
