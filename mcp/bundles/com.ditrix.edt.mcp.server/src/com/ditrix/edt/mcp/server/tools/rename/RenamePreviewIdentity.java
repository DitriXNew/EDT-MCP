/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.rename;

import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;

/** Identifies attachable preview requests and competing rename targets. */
final class RenamePreviewIdentity
{
    private RenamePreviewIdentity()
    {
    }

    /**
     * The attachment key: project, the target exactly as the preview echoes it, the new name and
     * the effective cascade bound.
     * <p>
     * The target is only {@link MetadataTypeUtils#normalizeFqn normalized} - the one normalization
     * the service applies before it echoes {@code objectFqn} - so an attached caller receives
     * exactly the answer its own call would have produced. Spellings the service echoes
     * differently (a form element written with Russian form or kind tokens) are different keys
     * and run their own previews. The bound is part of the key because an attached call would
     * otherwise run under another caller's {@code timeout}; it is NOT part of the
     * {@link #previewTarget target} the still-building refusal is keyed by.
     */
    static String previewKey(String projectName, String objectFqn, String newName, long timeoutMs)
    {
        return previewTarget(projectName, objectFqn, newName) + "|" + timeoutMs; //$NON-NLS-1$
    }

    /**
     * The rename a preview computes, whatever its bound: project, the target as the preview echoes
     * it and the new name. A preview whose job ended while EDT still builds it refuses every new
     * preview of the same target.
     */
    static String previewTarget(String projectName, String objectFqn, String newName)
    {
        return projectName + "|" + MetadataTypeUtils.normalizeFqn(objectFqn) + "|" + newName; //$NON-NLS-1$ //$NON-NLS-2$
    }
}
