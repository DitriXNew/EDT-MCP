/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;

/**
 * The filesystem questions a path check asks about a caller's path. A seam: tests pass a recording probe to
 * prove that a path refused by its spelling is never asked about.
 */
public interface FileProbe
{
    /** The real filesystem. */
    FileProbe SYSTEM = new FileProbe()
    {
        @Override
        public boolean exists(Path path)
        {
            return Files.exists(path);
        }

        @Override
        public boolean entryExists(Path path) throws IOException
        {
            try
            {
                Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                return true;
            }
            catch (NoSuchFileException e)
            {
                return false;
            }
        }

        @Override
        public boolean isDirectory(Path path)
        {
            return Files.isDirectory(path);
        }

        @Override
        public Path realPath(Path path) throws IOException
        {
            return path.toRealPath();
        }
    };

    /** @see Files#exists(Path, LinkOption...) */
    boolean exists(Path path);

    /** Whether the entry itself exists, links not followed; an error other than absence is thrown. */
    boolean entryExists(Path path) throws IOException;

    /** @see Files#isDirectory(Path, LinkOption...) */
    boolean isDirectory(Path path);

    /** @see Path#toRealPath(LinkOption...) */
    Path realPath(Path path) throws IOException;
}
