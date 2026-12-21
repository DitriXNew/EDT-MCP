/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import com.ditrix.edt.mcp.server.utils.AllowedRoots;
import com.ditrix.edt.mcp.server.utils.LocationScrubber;
import com.ditrix.edt.mcp.server.tools.fileexport.FileExport;
import com.ditrix.edt.mcp.server.tools.fileexport.FileExportApplications;

import java.util.Map;

import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.utils.BackgroundJobPolling;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.ConfigurationFileExportSupport;
import com.ditrix.edt.mcp.server.utils.ConfigurationFileExportSupport.OutputFile;

/**
 * Dumps the configuration ({@code .cf}) or one extension ({@code .cfe}) from an application's
 * infobase to a file, through EDT's {@code IExportConfigurationFileService} (issue #458).
 *
 * <p>The source is the INFOBASE, so the tool reads EDT's infobase-vs-project equality first and
 * refuses a known-stale dump unless the caller opts in. The file is written beside the destination
 * under a temporary name and renamed into place only after it was seen non-empty and fresh, so
 * the destination is either the verified dump or untouched.
 */
public class ExportConfigurationToFileTool implements IMcpTool
{
    public static final String NAME = FileExport.NAME;

    static final String KEY_OUTPUT_FILE = FileExport.KEY_OUTPUT_FILE;
    static final String KEY_EXTENSION_NAME = FileExport.KEY_EXTENSION_NAME;
    static final String KEY_ALLOW_OUT_OF_DATE = FileExport.KEY_ALLOW_OUT_OF_DATE;
    static final String KEY_WAIT_SECONDS = "waitSeconds"; //$NON-NLS-1$

    static final int DEFAULT_WAIT_SECONDS = 20;
    static final int MAX_WAIT_SECONDS = 45;

    private final BackgroundJobs jobs;

    public ExportConfigurationToFileTool()
    {
        this(BackgroundJobs.shared());
    }

    ExportConfigurationToFileTool(BackgroundJobs jobs)
    {
        this.jobs = jobs;
    }

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Export the configuration (.cf) or an extension (.cfe) FROM an application's " //$NON-NLS-1$
            + "infobase to a file via the 1C thick client - the infobase's content, not the " //$NON-NLS-1$
            + "project's (for project sources use export_configuration_to_xml). An extension " //$NON-NLS-1$
            + "project in projectName exports that extension. Refused while EDT reports the " //$NON-NLS-1$
            + "infobase out of date with the project: run update_database first, or pass " //$NON-NLS-1$
            + "allowOutOfDate=true. outputFile must not exist - it is never overwritten. " //$NON-NLS-1$
            + "Returns a jobId when not finished within waitSeconds; poll get_job_status. " //$NON-NLS-1$
            + "Full parameters and examples: call get_tool_guide('" + NAME + "')."; //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Override
    public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .stringProperty(McpKeys.PROJECT_NAME,
                "Configuration project, or an extension project to export that extension.", true) //$NON-NLS-1$
            .stringProperty(KEY_OUTPUT_FILE,
                AllowedRoots.describe("File to create: .cf for a configuration, .cfe for an " //$NON-NLS-1$
                    + "extension; its folder must exist"), true) //$NON-NLS-1$
            .stringProperty(McpKeys.APPLICATION_ID,
                "Application from get_applications (default: the project's default application).") //$NON-NLS-1$
            .stringProperty(KEY_EXTENSION_NAME,
                "Export this extension of the configuration instead: its name in the infobase " //$NON-NLS-1$
                    + "(or its EDT project name).") //$NON-NLS-1$
            .booleanProperty(KEY_ALLOW_OUT_OF_DATE,
                "true = export even when EDT reports the infobase out of date (default false).") //$NON-NLS-1$
            .integerProperty(KEY_WAIT_SECONDS,
                "How long this call waits for the result before returning a jobId; defaults to " //$NON-NLS-1$
                    + DEFAULT_WAIT_SECONDS + ", accepts 0 to " + MAX_WAIT_SECONDS + ".", 0, MAX_WAIT_SECONDS) //$NON-NLS-1$ //$NON-NLS-2$
            .build();
    }

    @Override
    public ResponseType getResponseType()
    {
        return ResponseType.MARKDOWN;
    }

    @Override
    public boolean connectsToInfobase()
    {
        // The dump starts the Designer against the infobase: the credentials dialog can appear.
        return true;
    }

    @Override
    public String execute(Map<String, String> params)
    {
        String required = JsonUtils.requireArguments(params, McpKeys.PROJECT_NAME, KEY_OUTPUT_FILE);
        if (required != null)
        {
            return required;
        }
        Integer waitSeconds = BackgroundJobPolling.readWaitSeconds(params, KEY_WAIT_SECONDS,
            DEFAULT_WAIT_SECONDS, MAX_WAIT_SECONDS);
        if (waitSeconds == null)
        {
            return BackgroundJobPolling.waitSecondsError(KEY_WAIT_SECONDS,
                params.get(KEY_WAIT_SECONDS), DEFAULT_WAIT_SECONDS, MAX_WAIT_SECONDS);
        }
        String projectName = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME).trim();
        String applicationId = FileExportApplications.trimToNull(JsonUtils.extractStringArgument(params, McpKeys.APPLICATION_ID));
        String extensionName = FileExportApplications.trimToNull(JsonUtils.extractStringArgument(params, KEY_EXTENSION_NAME));
        boolean allowOutOfDate = JsonUtils.extractBooleanArgument(params, KEY_ALLOW_OUT_OF_DATE, false);

        OutputFile output = ConfigurationFileExportSupport.validateOutputFile(KEY_OUTPUT_FILE,
            JsonUtils.extractStringArgument(params, KEY_OUTPUT_FILE));
        if (!output.ok())
        {
            return ToolResult.error(output.error()).toJson();
        }

        return LocationScrubber.scrubAnswer(FileExport.start(jobs, projectName, extensionName, applicationId, allowOutOfDate,
            output, waitSeconds));
    }
}
