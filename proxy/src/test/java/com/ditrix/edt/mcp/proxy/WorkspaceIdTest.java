/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
// Mirrors com.ditrix.edt.mcp.server.protocol.WorkspaceIdTest of the EDT plugin, which this module does not compile against.
// Everything but this note and the package line is identical to it; MirroredSourcesTest compares the two files.
package com.ditrix.edt.mcp.proxy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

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
        // on POSIX a backslash is a filename character: two folders, two ids, case kept
        { "/tmp/Alpha\\ws", "Alpha\\ws~ce7f" },
        { "/tmp/alpha\\ws", "alpha\\ws~4cb5" },
        // a Windows location is known by its root: a drive, a UNC share, a \\?\ prefix
        { "\\\\host\\share\\WS", "ws~e7be" },
        { "\\\\?\\C:\\WS", "ws~953a" },
        { "C:", "workspace~826c" },
        // whitespace is part of a folder name, never trimmed; only a trailing separator is
        { "/tmp/ws", "ws~b011" },
        { "/tmp/ws ", "ws ~2842" },
        { "/tmp/ws /", "ws ~2842" },
        // a rootless string is never a Windows location: kept as spelled
        { "ws", "ws~50a6" },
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
    public void onlyAWindowsRootMakesAWindowsLocation()
    {
        for (String windows : new String[] { "C:\\ws", "c:/ws", "C:", "\\\\host\\share", "\\\\?\\C:\\ws", "\\\\.\\C:\\ws" }) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
        {
            assertTrue(windows, WorkspaceId.isWindowsLocation(windows));
        }
        for (String other : new String[] { "/tmp/Alpha\\ws", "/", "ws", "C:ws", "\\ws", null }) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        {
            assertFalse(String.valueOf(other), WorkspaceId.isWindowsLocation(other));
        }
    }

    @Test
    public void foldersThatDifferOnlyInWhitespaceHaveDifferentIds()
    {
        assertNotEquals(WorkspaceId.of("/tmp/ws"), WorkspaceId.of("/tmp/ws ")); //$NON-NLS-1$ //$NON-NLS-2$
        assertNotEquals(WorkspaceId.of("/tmp/ws"), WorkspaceId.of(" /tmp/ws")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(WorkspaceId.of("/tmp/ws "), WorkspaceId.of("/tmp/ws /")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void noLocationHasNoId()
    {
        assertNull(WorkspaceId.of(null));
        // a blank string is no folder location
        assertNull(WorkspaceId.of("")); //$NON-NLS-1$
        assertNull(WorkspaceId.of("  ")); //$NON-NLS-1$
    }
}
