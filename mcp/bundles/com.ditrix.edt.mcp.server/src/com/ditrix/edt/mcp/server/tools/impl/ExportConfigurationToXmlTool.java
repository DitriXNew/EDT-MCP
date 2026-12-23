/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import com.ditrix.edt.mcp.server.utils.AllowedRoots;
import com.ditrix.edt.mcp.server.utils.LocationScrubber;
import com.ditrix.edt.mcp.server.tools.exportxml.XmlExport;
import com.ditrix.edt.mcp.server.tools.exportxml.ExportSupport;

import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;
import java.util.function.LongPredicate;

import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.utils.BackgroundJobAdmission;
import com.ditrix.edt.mcp.server.utils.BackgroundJobPolling;
import com.ditrix.edt.mcp.server.utils.BackgroundJobRenderer;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.TimeoutMessages;
import com.ditrix.edt.mcp.server.utils.FrontMatter;
import com.ditrix.edt.mcp.server.utils.InterruptiblePause;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker;

/**
 * Tool that wraps the EDT "Export → Configuration to XML Files" action.
 *
 * <p>Equivalent of the EDT context-menu action <em>Export → Configuration to
 * XML Files</em>. Dumps the configuration of an EDT project to a directory of
 * XML source files (the same format produced by the 1C platform's
 * {@code DumpConfigToFiles} command).
 *
 * <p>Wraps {@code com._1c.g5.v8.dt.cli.api.workspace.IExportConfigurationFilesApi}
 * via reflection so this bundle has no build-time dependency on the API
 * package (the API ships with EDT 2025.x and 2026.1, but reflection keeps the
 * plugin portable).
 */
public class ExportConfigurationToXmlTool implements IMcpTool
{
    private static final String WAIT_SECONDS = "waitSeconds"; //$NON-NLS-1$
    private static final String JOB_ID = "jobId"; //$NON-NLS-1$

    public static final String NAME = XmlExport.NAME;

    /** Input param: filesystem path of the output directory for the XML files. */
    private static final String KEY_OUTPUT_PATH = XmlExport.KEY_OUTPUT_PATH;
    private static final long DEFAULT_TIMEOUT_MS = TimeUnit.MINUTES.toMillis(30);
    private static final int DEFAULT_WAIT_SECONDS = 20;
    private static final int MAX_WAIT_SECONDS = 45;
    private static final String ACCEPTED = McpConstants.EXPORT_ACCEPTED;

    private final BackgroundJobAdmission submissions;
    private final XmlExport export;

    public ExportConfigurationToXmlTool()
    {
        this(null, new ExportSupport(),
            (project, budgetMs) -> ProjectStateChecker.awaitSearchScopeReady(project, budgetMs)
                .getNotReadyProjectNames(), InterruptiblePause::pause);
    }

    /** Test seams keep the real registry, retry, file evidence and result rendering in use. */
    ExportConfigurationToXmlTool(BackgroundJobAdmission submissions, ExportSupport support,
        BiFunction<String, Long, List<String>> settle, LongPredicate pause)
    {
        this.submissions = submissions;
        this.export = new XmlExport(support, settle, pause);
    }

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Export an EDT configuration into 1C XML files. If a jobId is returned, poll get_job_status until " //$NON-NLS-1$
            + "terminal; do not repeat the export while it runs. cancel_job stops it only before EDT " //$NON-NLS-1$
            + "starts the export; after that the files may still be published. An external-objects project needs " //$NON-NLS-1$
            + "a new or empty outputPath and gets one " //$NON-NLS-1$
            + "ExternalDataProcessors|ExternalReports/<Name>.xml root per object, no Configuration.xml."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .stringProperty(McpKeys.PROJECT_NAME, "EDT project name to export (required)", true) //$NON-NLS-1$
            .stringProperty(KEY_OUTPUT_PATH, AllowedRoots.describe("XML directory (required): new, empty or a " //$NON-NLS-1$
                + "previous XML export; success replaces its entire contents"), true) //$NON-NLS-1$
            .integerProperty(WAIT_SECONDS,
                "Per-call wait, default 20, integer 0..45; expiry does not cancel export", 0, MAX_WAIT_SECONDS) //$NON-NLS-1$
            .build();
    }

    @Override
    public ResponseType getResponseType()
    {
        return ResponseType.MARKDOWN;
    }

    @Override
    public String execute(Map<String, String> params)
    {
        Integer waitSeconds = BackgroundJobPolling.readWaitSeconds(params, WAIT_SECONDS,
            DEFAULT_WAIT_SECONDS, MAX_WAIT_SECONDS);
        if (waitSeconds == null)
        {
            return BackgroundJobPolling.waitSecondsError(WAIT_SECONDS, params.get(WAIT_SECONDS),
                DEFAULT_WAIT_SECONDS, MAX_WAIT_SECONDS);
        }
        String err = JsonUtils.requireArgument(params, McpKeys.PROJECT_NAME);
        if (err == null)
        {
            err = JsonUtils.requireArgument(params, KEY_OUTPUT_PATH, ". " + AllowedRoots.advice()); //$NON-NLS-1$
        }
        if (err != null)
        {
            return err;
        }
        String projectName = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);
        String outputPathStr = JsonUtils.extractStringArgument(params, KEY_OUTPUT_PATH);
        try
        {
            return startExport(projectName, outputPathStr, waitSeconds);
        }
        catch (RejectedExecutionException e)
        {
            return ToolResult.error(String.format(Locale.ROOT, McpConstants.EDT_DID_NOT_START,
                NAME, PlatformFailures.describe(e)) + " " + McpConstants.NOTHING_RAN_RETRY_IS_SAFE //$NON-NLS-1$
                + " Poll existing jobs with get_job_status and retry.").toJson(); //$NON-NLS-1$
        }
        catch (UncheckedIOException e)
        {
            return ToolResult.error("Cannot resolve outputPath '" + outputPathStr //$NON-NLS-1$
                + "'. Check its existing parent directories and permissions: " + PlatformFailures.describe(e)) //$NON-NLS-1$
                .toJson();
        }
    }

    /** Resolves outputPath inside an Allowed root and runs the export as a project job, waiting up to waitSeconds. */
    private String startExport(String projectName, String outputPathStr, int waitSeconds)
    {
        AllowedRoots.Location location;
        try
        {
            location = AllowedRoots.resolve(outputPathStr, KEY_OUTPUT_PATH);
        }
        catch (IllegalArgumentException refused)
        {
            return ToolResult.error(refused.getMessage()).toJson();
        }
        Path outputPath = location.path();
        long configured = Long.getLong("edt.mcp.export.timeoutMs", DEFAULT_TIMEOUT_MS); //$NON-NLS-1$
        long budget = configured > 0 ? configured : DEFAULT_TIMEOUT_MS;
        BackgroundJobAdmission owner = submissions == null
            ? BackgroundJobAdmission.shared(NAME, ACCEPTED, budget, timeoutMessages(budget)) : submissions;
        BackgroundJobAdmission.Submission submission = owner.startProject(projectName, outputPath,
            progress -> export.runExport(projectName, outputPath, progress));
        if (!submission.admitted())
        {
            return ToolResult.error("Project '" + projectName + "' or outputPath '" //$NON-NLS-1$ //$NON-NLS-2$
                + location.display() + "' is owned by an active project job. Poll get_job_status with this jobId; " //$NON-NLS-1$
                + "no second export was started.") //$NON-NLS-1$
                .put(JOB_ID, submission.job().getId()).toJson();
        }
        JobSnapshot latest = owner.await(submission.job().getId(), waitSeconds);
        return LocationScrubber.scrubAnswer(render(latest));
    }

    private static String render(JobSnapshot latest)
    {
        if (latest == null)
        {
            return ToolResult.error("Export job is no longer available. Inspect outputPath before retrying export.") //$NON-NLS-1$
                .toJson();
        }
        if (latest.getStatus() == BackgroundJobs.Status.DONE)
        {
            return String.valueOf(latest.getResult());
        }
        if (latest.getStatus() == BackgroundJobs.Status.FAILED)
        {
            return ToolResult.error(latest.getErrorMessage()).toJson();
        }
        if (latest.getStatus() == BackgroundJobs.Status.CANCELLED)
        {
            return ToolResult.error("Export was cancelled before EDT handoff. No export was submitted.") //$NON-NLS-1$
                .put(JOB_ID, latest.getId()).toJson();
        }
        return FrontMatter.create().put("tool", NAME).put("status", "running") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            .put(JOB_ID, latest.getId()).wrapContent(ACCEPTED + "\n\n" //$NON-NLS-1$
                + BackgroundJobRenderer.render(latest));
    }

    private static TimeoutMessages timeoutMessages(long budgetMs)
    {
        String budget = budgetMs + " ms (including queue and project resolution)"; //$NON-NLS-1$
        return new TimeoutMessages(XmlExport.noRun("the export owner budget of " + budget + " expired before export"), //$NON-NLS-1$ //$NON-NLS-2$
            "The export owner budget of " + budget //$NON-NLS-1$
                + " expired after commit; poll get_job_status for the owner's observed result."); //$NON-NLS-1$
    }
}
