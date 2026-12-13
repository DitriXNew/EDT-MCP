/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.fileexport;

import java.time.Instant;

import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.utils.ConfigurationFileExportSupport.PublishedFile;
import com.ditrix.edt.mcp.server.utils.ConfigurationFileExportSupport.SyncReading;
import com.ditrix.edt.mcp.server.utils.ConfigurationFileExportSupport.SyncState;
import com.ditrix.edt.mcp.server.utils.FrontMatter;
import com.ditrix.edt.mcp.server.utils.MarkdownUtils;
import com.e1c.g5.dt.applications.IApplication;

import com.ditrix.edt.mcp.server.tools.fileexport.FileExport.Request;

/** Renders the completed binary export and source information. */
final class FileExportReport
{
    private FileExportReport()
    {
    }

    static String renderReport(Request request, String applicationId, IApplication application,
        InfobaseReference infobase, SyncReading sync, PublishedFile published)
    {
        String extensionName = request.target.extensionName;
        FrontMatter fm = FrontMatter.create()
            .put("tool", FileExport.NAME) //$NON-NLS-1$
            .put("status", "success") //$NON-NLS-1$ //$NON-NLS-2$
            .put("source", extensionName == null ? "configuration" : "extension") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            .put(McpKeys.PROJECT, request.target.configurationProject.getName());
        if (extensionName != null)
        {
            fm.put(FileExport.KEY_EXTENSION_NAME, extensionName);
        }
        fm.put(McpKeys.APPLICATION_ID, applicationId)
            .put("application", safe(application.getName())) //$NON-NLS-1$
            .put("infobase", safe(infobase.getName())) //$NON-NLS-1$
            .put(FileExport.KEY_OUTPUT_FILE, published.path().toString())
            .put("sizeBytes", published.sizeBytes()) //$NON-NLS-1$
            .put("infobaseSync", sync.state().wire()); //$NON-NLS-1$

        StringBuilder body = new StringBuilder();
        body.append(extensionName == null ? "# Configuration exported to a .cf file\n\n" //$NON-NLS-1$
            : "# Extension " + MarkdownUtils.inlineCode(extensionName) + " exported to a .cfe file\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
        body.append("- File: ").append(MarkdownUtils.inlineCode(published.path().toString())) //$NON-NLS-1$
            .append(" - ").append(published.sizeBytes()).append(" bytes, written ") //$NON-NLS-1$ //$NON-NLS-2$
            .append(Instant.ofEpochMilli(published.lastModifiedMillis())).append('\n');
        body.append("- Source: the infobase ").append(MarkdownUtils.inlineCode(safe(infobase.getName()))) //$NON-NLS-1$
            .append(" of application ").append(MarkdownUtils.inlineCode(applicationId)) //$NON-NLS-1$
            .append(" (project ").append(MarkdownUtils.inlineCode(request.target.configurationProject.getName())) //$NON-NLS-1$
            .append(")\n"); //$NON-NLS-1$
        body.append("- Infobase vs project: ").append(sync.state().wire()).append(" - ") //$NON-NLS-1$ //$NON-NLS-2$
            .append(MarkdownUtils.escapeMarkdown(sync.detail())).append('\n');
        if (sync.state() == SyncState.OUT_OF_DATE)
        {
            body.append("\n> The infobase does NOT match the project (allowOutOfDate=true): this file ") //$NON-NLS-1$
                .append("holds the infobase's content, not the project's current state.\n"); //$NON-NLS-1$
        }
        else if (sync.state() == SyncState.UNKNOWN)
        {
            body.append("\n> EDT could not tell whether the infobase matches the project, so this ") //$NON-NLS-1$
                .append("file holds whatever the infobase contains. Run update_database first if it ") //$NON-NLS-1$
                .append("must reflect the project.\n"); //$NON-NLS-1$
        }
        return fm.wrapContent(body.toString());
    }

    static String describeSource(Request request)
    {
        return request.target.extensionName == null ? "configuration" //$NON-NLS-1$
            : "extension '" + request.target.extensionName + "'"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static String safe(String value)
    {
        return value == null ? "" : value; //$NON-NLS-1$
    }
}
