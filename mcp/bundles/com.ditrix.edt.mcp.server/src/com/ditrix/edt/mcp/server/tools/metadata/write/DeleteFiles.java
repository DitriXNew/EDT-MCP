/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.Path;

import com.ditrix.edt.mcp.server.host.Log;

/** Observes the exported files without requesting a workspace scheduling rule. */
public class DeleteFiles
{
    /**
     * Whether a project-relative file exists on the file system - read directly, so no workspace rule
     * is waited for; {@code null} when it cannot be observed. Package-visible so a test serves its own.
     */
    public Boolean fileOnDisk(String projectName, String path)
    {
        return com.ditrix.edt.mcp.server.utils.ProjectContext.fileOnDisk(projectName, path);
    }

    /**
     * A project-relative file's bytes read directly from the file system (no workspace rule), or
     * {@code null} when it cannot be read. Package-visible so a test serves its own.
     */
    public byte[] formBytes(String projectName, String path)
    {
        if (projectName == null || path == null)
        {
            return null; // NOSONAR null = unreadable, distinct from an empty file
        }
        try
        {
            com.ditrix.edt.mcp.server.utils.ProjectContext context =
                com.ditrix.edt.mcp.server.utils.ProjectContext.of(projectName);
            IPath location = context.exists() ? context.project().getFile(new Path(path)).getLocation() : null;
            return location == null ? null : java.nio.file.Files.readAllBytes(location.toFile().toPath());
        }
        catch (java.io.IOException | RuntimeException e)
        {
            Log.error("delete_metadata: could not read '" + path + "' in '" + projectName + "'", e); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            return null; // NOSONAR null = unreadable, distinct from an empty file
        }
    }
}
