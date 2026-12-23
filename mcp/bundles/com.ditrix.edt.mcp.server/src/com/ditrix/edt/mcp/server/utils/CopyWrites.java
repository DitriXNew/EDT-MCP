/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.util.List;

/** What one native copy put on disk, as project-relative paths. */
public interface CopyWrites
{
    /** The files the copy created. */
    List<String> writtenFiles();

    /** The folders the copy created, outermost first. */
    List<String> createdFolders();

    /** The writes the copy could not list. */
    List<String> uncertainWrites();
}
