/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.navigator;

/**
 * Marks filters that handle virtual folders themselves. Their presence must
 * leave folder grouping enabled even when their name resembles a text search.
 */
public interface FolderAwareFilter {
}
