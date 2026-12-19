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
        { "C:\\Users\\someone\\EDT-main", "EDT-main~4347e319" },
        // other spellings of that folder get other ids, on purpose: a split is refused, a merge could misroute
        { "c:/users/SOMEONE/edt-main/", "edt-main~7ab82b43" },
        { "C:\\Users\\someone\\EDT-main\\", "EDT-main~b478bfb3" },
        { "D:\\Work\\ERP-task-1", "ERP-task-1~209d8c69" },
        { "/home/someone/EDT-main", "EDT-main~cf4c876d" },
        { "/home/someone/EDT-main/", "EDT-main~cb367b53" },
        // on POSIX a backslash is a filename character
        { "/tmp/Alpha\\ws", "Alpha\\ws~ce7fdb85" },
        { "/tmp/alpha\\ws", "alpha\\ws~4cb57978" },
        // whitespace is part of a folder name
        { "/tmp/ws", "ws~b011ea26" },
        { "/tmp/ws ", "ws ~28426818" },
        // folders a case-folding filesystem rule would merge stay apart
        { "C:\\\u0130\\ws", "ws~beff859e" },
        { "C:\\i\u0307\\ws", "ws~78c2ab96" },
        // a Windows root splits on either separator: a UNC share, a \\?\ prefix
        { "\\\\host\\share\\WS", "WS~dd365da0" },
        { "\\\\?\\C:\\WS", "WS~d497f7c0" },
        // a root has no last segment; a rootless string is kept as written
        { "C:", "workspace~82179da1" },
        { "C:\\", "workspace~28f709d7" },
        { "/", "workspace~8a5edab2" },
        { "ws", "ws~50a66195" },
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
    public void differentStringsHaveDifferentIdsEvenForOneFolder()
    {
        // The id never guesses that two spellings name one folder: a guess that merged two folders could route a
        // call to the wrong workspace, while a split only refuses a stale selector.
        assertNotEquals(WorkspaceId.of("C:\\\u0130\\ws"), WorkspaceId.of("C:\\i\u0307\\ws")); //$NON-NLS-1$ //$NON-NLS-2$
        assertNotEquals(WorkspaceId.of("C:\\Users\\someone\\EDT-main"), //$NON-NLS-1$
            WorkspaceId.of("c:/users/someone/edt-main")); //$NON-NLS-1$
        assertNotEquals(WorkspaceId.of("/tmp/ws"), WorkspaceId.of("/tmp/ws/")); //$NON-NLS-1$ //$NON-NLS-2$
        assertNotEquals(WorkspaceId.of("/tmp/ws"), WorkspaceId.of(" /tmp/ws")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(WorkspaceId.of("/tmp/ws"), WorkspaceId.of("/tmp/ws")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void onlyAWindowsRootMakesAWindowsLocation()
    {
        for (String windows : new String[] { "C:\\ws", "c:/ws", "C:", "\\\\host\\share", "\\\\?\\C:\\ws", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            "\\\\.\\C:\\ws" }) //$NON-NLS-1$
        {
            assertTrue(windows, WorkspaceId.isWindowsLocation(windows));
        }
        for (String other : new String[] { "/tmp/Alpha\\ws", "/", "ws", "C:ws", "\\ws", " C:\\ws", null }) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
        {
            assertFalse(String.valueOf(other), WorkspaceId.isWindowsLocation(other));
        }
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
