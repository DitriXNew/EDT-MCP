/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.exportxml;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.List;
import java.util.Locale;
import java.util.function.BiFunction;
import java.util.function.LongPredicate;

import org.eclipse.core.runtime.IProgressMonitor;

import com.ditrix.edt.mcp.server.utils.WorkspacePaths;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.BackgroundJobAdmission;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.ProgressReporter;
import com.ditrix.edt.mcp.server.utils.BoundedJob;

/** Validates the target and owns deadline, cancellation and observation of the bounded EDT export. */
public final class XmlExport
{
    public static final String NAME = "export_configuration_to_xml"; //$NON-NLS-1$

    /** Input param: filesystem path of the output directory for the XML files. */
    public static final String KEY_OUTPUT_PATH = "outputPath"; //$NON-NLS-1$
    /** Bounded wait for the project and its dependents before the single retry. */
    public static final long RETRY_SETTLE_TIMEOUT_MS = 20_000L;

    /**
     * Minimum pause before the retry: the settle may return at once when the snapshot already
     * reads ready, while EDT may still be restarting the project context.
     */
    public static final long RETRY_PAUSE_MS = 750L;

    /** (projectName, budgetMs) to the names of projects still not ready after the bounded wait. */
    private final BiFunction<String, Long, List<String>> settle;

    private final ExportSupport support;

    /** Sleeps the given milliseconds; false when the owner thread was interrupted (flag restored). */
    private final LongPredicate pause;

    public XmlExport(ExportSupport support, BiFunction<String, Long, List<String>> settle, LongPredicate pause)
    {
        this.support = support;
        this.settle = settle;
        this.pause = pause;
    }

    /** Resolution, both staged native attempts and atomic publication belong to this owner. */
    public String runExport(String projectName, Path outputPath, ProgressReporter progress)
    {
        ExportState state = new ExportState();
        try
        {
            // Refuse incompatible destinations before invoking EDT or preparing staging files.
            progress.add("Resolving export project and destination."); //$NON-NLS-1$
            String problem = WorkspacePaths.allowedRootProblem(outputPath, KEY_OUTPUT_PATH);
            if (problem != null)
            {
                return ToolResult.error(noRun(problem)).toJson();
            }
            BasicFileAttributes destination = ExportPublication.readDestination(outputPath);
            Validation validation = validate(projectName, outputPath, destination);
            if (validation.refusal() != null)
            {
                return validation.refusal();
            }

            boolean outsideWorkspace = warnIfOutside(outputPath);
            Object api = support.exportApi();
            if (api == null)
            {
                return ToolResult.error(
                    "IExportConfigurationFilesApi is not available. " //$NON-NLS-1$
                  + "Install EDT plugin com._1c.g5.v8.dt.cli.api. " //$NON-NLS-1$
                  + McpConstants.NOTHING_RAN_RETRY_IS_SAFE).toJson();
            }

            // exportProject(String projectName, Path outputPath)
            Method method = api.getClass().getMethod("exportProject", //$NON-NLS-1$
                String.class, Path.class);

            if (!progress.tryCommit())
            {
                return state.finish(null);
            }
            return runBounded(projectName, outputPath, destination, validation.externalObjects(), outsideWorkspace, method, api,
                progress, state);
        }
        catch (Exception e)
        {
            if (e instanceof InterruptedException)
            {
                Thread.currentThread().interrupt();
            }
            return state.finish(e);
        }
        catch (Error e) // NOSONAR after entry an Error leaves the outcome unknown; before entry it is rethrown
        {
            // After entry an Error (e.g. a LinkageError from the native call) leaves the outcome unknown like any
            // other failure; before entry it keeps propagating as it always did.
            if (!state.isEntered())
            {
                throw e;
            }
            Log.error("export_configuration_to_xml failed after EDT handoff", e); //$NON-NLS-1$
            return state.finish(e);
        }
    }

    private record Validation(boolean externalObjects, String refusal) { }

    private Validation validate(String projectName, Path outputPath, BasicFileAttributes destination)
        throws IOException
    {
        if (destination != null && !destination.isDirectory())
        {
            return new Validation(false, ToolResult.error(
                "outputPath exists but is not a directory: " + outputPath //$NON-NLS-1$
                    + ". Pass a directory. " + McpConstants.NOTHING_RAN_RETRY_IS_SAFE).toJson()); //$NON-NLS-1$
        }

        // Resolve the project before the CLI API and before creating outputPath: an
        // unknown name is a caller mistake, so it gets the standard value-naming error
        // instead of a CliApiException that CliReflectionErrors logs at ERROR with a
        // stack (#683), and no empty directory is left behind. This is the same lookup
        // the API does (IWorkspaceRoot.getProject(name).exists()). A closed project is
        // NOT refused: the API opens it itself (IWorkspaceSupport.setUpProject).
        boolean externalObjects;
        try
        {
            externalObjects = support.requireProject(projectName);
        }
        catch (IllegalArgumentException refusal)
        {
            return new Validation(false, ToolResult.error(refusal.getMessage() + " " //$NON-NLS-1$
                + McpConstants.NOTHING_RAN_RETRY_IS_SAFE).toJson());
        }

        // Publication replaces outputPath as a whole directory, so it must never be (or hold) the workspace
        // root, its .metadata, a project or the home directory; refused before EDT handoff while a retry is
        // still safe. A subfolder inside the workspace root or a project remains a valid destination.
        Path guarded = support.protectedOverlap(outputPath);
        if (guarded != null)
        {
            return new Validation(false, ToolResult.error(String.format(Locale.ROOT, McpConstants.EXPORT_PROTECTED_DESTINATION,
                outputPath, guarded) + " " + McpConstants.NOTHING_RAN_RETRY_IS_SAFE).toJson()); //$NON-NLS-1$
        }
        if (externalObjects && destination != null && !ExportDestination.isEmptyDirectory(outputPath))
        {
            return new Validation(false, ToolResult.error("For external-object projects, use a new or empty outputPath: " //$NON-NLS-1$
                + outputPath + ". " + McpConstants.NOTHING_RAN_RETRY_IS_SAFE).toJson()); //$NON-NLS-1$
        }
        return new Validation(externalObjects, null);
    }

    private String runBounded(String projectName, Path outputPath, BasicFileAttributes destination, boolean externalObjects,
        boolean outsideWorkspace, Method method, Object api, ProgressReporter progress, ExportState state)
    {
        IProgressMonitor monitor = BackgroundJobAdmission.deadlineMonitor(progress);
        try
        {
            ExportAttempt.checkBudget(monitor);
            Runnable completion = progress.retainSlot();
            BoundedJob.Result bounded = support.runBounded("Export " + projectName, //$NON-NLS-1$
                progress.remainingMillis(), ignored -> {
                    try
                    {
                        new ExportAttempt(support, pause, settle, projectName, outputPath, progress, monitor, state)
                            .run(destination, externalObjects, outsideWorkspace, method, api);
                    }
                    finally
                    {
                        state.interrupted = Thread.currentThread().isInterrupted();
                    }
                }, () -> state.revoke(monitor), completion);
            if (bounded.getOutcome() == BoundedJob.Outcome.INTERRUPTED || state.interrupted)
            {
                Thread.currentThread().interrupt();
            }
            return state.finish(bounded.getFailure());
        }
        finally
        {
            state.revoke(monitor);
        }
    }

    public static String noRun(String detail)
    {
        return String.format(Locale.ROOT, McpConstants.EDT_DID_NOT_START, NAME, detail)
            + " " + McpConstants.NOTHING_RAN_RETRY_IS_SAFE //$NON-NLS-1$
            + " Check list_projects and EDT responsiveness before retrying export_configuration_to_xml."; //$NON-NLS-1$
    }

    private boolean warnIfOutside(Path outputPath)
    {
        // Keep the outside-workspace notice even for explicitly allowed external paths.
        boolean outsideWorkspace = support.outsideWorkspace(outputPath);
        if (outsideWorkspace)
        {
            Log.warning("export_configuration_to_xml: outputPath is OUTSIDE the EDT workspace: " //$NON-NLS-1$
                + outputPath + " (trusted-caller-only — see docs/security.md)."); //$NON-NLS-1$
        }
        return outsideWorkspace;
    }
}
