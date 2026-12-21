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
 * @param maxResults cap on the change points listed in the preview (0 = no limit)
 * @param progress the sink the rename publishes its {@link RenameProgress.Phase} to
 */
public record RenameRun(boolean confirm, DisableRequest disableRequest, String expectedHash, int maxResults,
    RenameProgress progress)
{
}
