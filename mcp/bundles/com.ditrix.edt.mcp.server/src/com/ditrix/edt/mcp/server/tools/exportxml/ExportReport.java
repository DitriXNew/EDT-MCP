/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.exportxml;

import java.nio.file.Path;
import java.util.List;

import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.utils.AllowedRoots;
import com.ditrix.edt.mcp.server.utils.FrontMatter;

/** Formats observed success or an absent root after the last export attempt. */
final class ExportReport
{
    private ExportReport()
    {
    }

    /** @param externalRoots the proven external roots, or {@code null} for a configuration or extension */
    static String success(String projectName, Path outputPath, List<String> externalRoots, boolean outsideWorkspace)
    {
        String shown = AllowedRoots.displayOr(outputPath, outputPath.toString());
        FrontMatter fm = FrontMatter.create()
            .put("tool", XmlExport.NAME) //$NON-NLS-1$
            .put("status", "success") //$NON-NLS-1$ //$NON-NLS-2$
            .put(McpKeys.PROJECT, projectName)
            .put(XmlExport.KEY_OUTPUT_PATH, shown);
        if (outsideWorkspace)
        {
            fm.put("outsideWorkspace", true); //$NON-NLS-1$
        }

        StringBuilder body = new StringBuilder();
        body.append(externalRoots == null ? "# Configuration exported to XML files\n\n" //$NON-NLS-1$
            : "# External objects exported to XML files\n\n"); //$NON-NLS-1$
        body.append("- Project: ").append(projectName).append('\n'); //$NON-NLS-1$
        body.append("- Output path: ").append(shown).append('\n'); //$NON-NLS-1$
        if (externalRoots != null)
        {
            body.append("- Root files: ").append(ExportRoot.list(externalRoots)).append('\n'); //$NON-NLS-1$
        }
        if (outsideWorkspace)
        {
            body.append('\n')
                .append("> Note: outputPath is outside the EDT workspace; ") //$NON-NLS-1$
                .append("ensure the caller is trusted.\n"); //$NON-NLS-1$
        }

        return fm.wrapContent(body.toString());
    }

    /** Some, not all, of the model's external roots were written: nothing is published. */
    static String partialExportError(String projectName, List<String> missing, int expected)
    {
        return "EDT exported project '" + projectName + "' only partly: " + missing.size() + " of " + expected //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + " root files are missing (" + ExportRoot.list(missing) + "). " + McpConstants.EXPORT_NOT_PUBLISHED //$NON-NLS-1$ //$NON-NLS-2$
            + " Check the EDT Error Log, wait until list_projects shows the project as ready, and retry."; //$NON-NLS-1$
    }

    /** The final error when no attempt proved the root. */
    static String notExportedError(String expected, String projectName, boolean retried, List<String> notReady)
    {
        StringBuilder sb = new StringBuilder();
        sb.append("EDT returned without writing ").append(expected).append(" ("); //$NON-NLS-1$ //$NON-NLS-2$
        sb.append(retried ? "attempted twice" : "attempted once"); //$NON-NLS-1$ //$NON-NLS-2$
        sb.append("; it may have been cancelled while the project was restarting). "); //$NON-NLS-1$
        if (notReady != null && !notReady.isEmpty())
        {
            sb.append("Projects not ready at the last check: ").append(String.join(", ", notReady)).append(". "); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        sb.append("Export preparation may have failed; staged files were not published. "); //$NON-NLS-1$
        sb.append("Check the EDT Error Log, wait until list_projects shows project '").append(projectName) //$NON-NLS-1$
            .append("' as ready, verify permissions, and retry into a fresh outputPath directory."); //$NON-NLS-1$
        return sb.toString();
    }
}
