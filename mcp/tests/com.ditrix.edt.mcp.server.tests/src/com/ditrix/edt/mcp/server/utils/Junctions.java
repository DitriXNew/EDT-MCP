/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import org.junit.Assume;

/** Creates a directory junction (Windows) or a symbolic link (elsewhere) for the containment tests. */
public final class Junctions
{
    private Junctions()
    {
    }

    /**
     * Makes {@code link} lead to the directory {@code target}; the test is skipped when the system refuses.
     *
     * @param link the new entry, which must not exist
     * @param target an existing directory
     */
    public static void link(Path link, Path target) throws IOException, InterruptedException
    {
        if (System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("win")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            Process process = new ProcessBuilder("cmd", "/c", "mklink", "/J", link.toString(), target.toString()) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                .redirectErrorStream(true).start();
            process.getInputStream().readAllBytes();
            boolean done = process.waitFor(30, TimeUnit.SECONDS);
            Assume.assumeTrue("mklink /J did not finish", done && process.exitValue() == 0); //$NON-NLS-1$
        }
        else
        {
            try
            {
                Files.createSymbolicLink(link, target);
            }
            catch (UnsupportedOperationException | IOException e)
            {
                Assume.assumeNoException(e);
            }
        }
        Assume.assumeTrue("the link was not created", Files.isDirectory(link)); //$NON-NLS-1$
    }

    /** Removes the link entry only, never the target's content. */
    public static void unlink(Path link) throws IOException
    {
        if (link != null && Files.exists(link, java.nio.file.LinkOption.NOFOLLOW_LINKS))
        {
            // A junction is removed as an empty directory; deleting it does not touch the target.
            Files.delete(link);
        }
    }
}
