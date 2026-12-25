/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.rename;

/**
 * The slice of change-point rows a preview lists; it never affects the plan or its contentHash.
 *
 * @param offset how many rows to skip
 * @param maxResults the most rows to list (0 = as many as the answer size allows)
 */
public record RenamePreviewPage(int offset, int maxResults)
{
    /** The first page. */
    static RenamePreviewPage first(int maxResults)
    {
        return new RenamePreviewPage(0, maxResults);
    }

    int start(int total)
    {
        return Math.min(offset, total);
    }

    /** The end the caller asked for, before the size budget. */
    int end(int total)
    {
        int start = start(total);
        return maxResults > 0 ? start + Math.min(total - start, maxResults) : total;
    }
}
