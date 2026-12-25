/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.rename;

/**
 * How one rename call runs, as every rename branch receives it.
 *
 * @param confirm {@code false} previews, {@code true} applies
 * @param disableRequest what the caller asked to skip: the preview '#' indices of optional change points
 * @param expectedHash the preview's optimistic-lock token; required when applying disableIndices
 * @param page the change points the preview lists
 * @param progress the sink the rename publishes its {@link RenameProgress.Phase} to
 */
public record RenameRun(boolean confirm, DisableRequest disableRequest, String expectedHash, RenamePreviewPage page,
    RenameProgress progress)
{
    /** A run whose preview starts at the first change point. */
    RenameRun(boolean confirm, DisableRequest disableRequest, String expectedHash, int maxResults,
        RenameProgress progress)
    {
        this(confirm, disableRequest, expectedHash, RenamePreviewPage.first(maxResults), progress);
    }
}
