/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileOwnerAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.LongPredicate;

import com.ditrix.edt.mcp.server.Activator;
import com.ditrix.edt.mcp.server.protocol.GsonProvider;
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
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.ProgressReporter;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.TimeoutMessages;
import com.ditrix.edt.mcp.server.utils.BinaryToXmlConverter;
import com.ditrix.edt.mcp.server.utils.BoundedJob;
import com.ditrix.edt.mcp.server.utils.CliReflectionErrors;
import com.ditrix.edt.mcp.server.utils.FrontMatter;
import com.ditrix.edt.mcp.server.utils.InterruptiblePause;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker;
import com.ditrix.edt.mcp.server.utils.WorkspacePaths;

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
    public static final String NAME = "export_configuration_to_xml"; //$NON-NLS-1$

    /** Input param: filesystem path of the output directory for the XML files. */
    private static final String KEY_OUTPUT_PATH = "outputPath"; //$NON-NLS-1$

    /** Bounded wait for the project and its dependents before the single retry. */
    static final long RETRY_SETTLE_TIMEOUT_MS = 20_000L;

    /**
     * Minimum pause before the retry: the settle may return at once when the snapshot already
     * reads ready, while EDT may still be restarting the project context.
     */
    static final long RETRY_PAUSE_MS = 750L;

    /** (projectName, budgetMs) to the names of projects still not ready after the bounded wait. */
    private final BiFunction<String, Long, List<String>> settle;

    private static final long DEFAULT_TIMEOUT_MS = TimeUnit.MINUTES.toMillis(30);
    private static final int DEFAULT_WAIT_SECONDS = 20;
    private static final int MAX_WAIT_SECONDS = 45;
    private static final String ACCEPTED = McpConstants.EXPORT_ACCEPTED;

    /**
     * Top-level names a 1C XML export writes: the root files, the configuration's {@code Ext} folder and one folder
     * per top-level metadata type (the shared type catalogue's plural names, which are the dump's folder names). A
     * populated destination is replaced only when it holds a regular Configuration.xml and every entry is one of these
     * or is written by the new export, so a previous export may lose a type folder while foreign content (.git, README,
     * CI files) is never deleted.
     */
    static final Set<String> EXPORT_ENTRY_NAMES = exportEntryNames();

    /** Standalone XML export folders, ordered for stable diagnostics. */
    private static final List<String> EXTERNAL_ROOT_FOLDERS = Stream.of(MetadataTypeUtils.MetadataTypeInfo.values())
        .filter(MetadataTypeUtils.MetadataTypeInfo::isStandalone)
        .map(MetadataTypeUtils.MetadataTypeInfo::getEnglishPlural)
        .distinct()
        .sorted()
        .toList();

    /** The root file that proves a populated destination is a previous XML export. */
    private static final String ROOT_FILE = "Configuration.xml"; //$NON-NLS-1$

    /**
     * Files the OS file managers drop into any folder they display (macOS Finder, Windows Explorer); replaceable at
     * the top level of a previous export despite the hidden-entry rule.
     */
    static final List<String> OS_METADATA_NAMES = List.of(".DS_Store", "Thumbs.db", "desktop.ini"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

    private static Set<String> exportEntryNames()
    {
        Set<String> names = new LinkedHashSet<>(List.of("Configuration.xml", "ConfigDumpInfo.xml", "Ext")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        for (MetadataTypeUtils.MetadataTypeInfo type : MetadataTypeUtils.MetadataTypeInfo.values())
        {
            if (!type.isStandalone())
            {
                names.add(type.getEnglishPlural());
            }
        }
        return Set.copyOf(names);
    }

    private final BackgroundJobAdmission submissions;
    private final Support support;

    /** Sleeps the given milliseconds; false when the owner thread was interrupted (flag restored). */
    private final LongPredicate pause;

    public ExportConfigurationToXmlTool()
    {
        this(null, new Support(),
            (project, budgetMs) -> ProjectStateChecker.awaitSearchScopeReady(project, budgetMs)
                .getNotReadyProjectNames(), InterruptiblePause::pause);
    }

    /** Test seams keep the real registry, retry, file evidence and result rendering in use. */
    ExportConfigurationToXmlTool(BackgroundJobAdmission submissions, Support support,
        BiFunction<String, Long, List<String>> settle, LongPredicate pause)
    {
        this.submissions = submissions;
        this.support = support;
        this.settle = settle;
        this.pause = pause;
    }

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Export an EDT configuration into 1C XML files. " //$NON-NLS-1$
            + "If a jobId is returned, poll get_job_status until terminal; do not repeat the export while it runs. " //$NON-NLS-1$
            + McpConstants.EXPORT_CANCELLATION_GUIDANCE;
    }

    @Override
    public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .stringProperty(McpKeys.PROJECT_NAME, "EDT project name to export (required)", true) //$NON-NLS-1$
            .stringProperty(KEY_OUTPUT_PATH, "XML directory: new, empty or a previous XML export; " //$NON-NLS-1$
                + "success replaces its entire contents (required)", true) //$NON-NLS-1$
            .integerProperty("waitSeconds", //$NON-NLS-1$
                "Per-call wait, default 20, integer 0..45; expiry does not cancel export") //$NON-NLS-1$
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
        Integer waitSeconds = BackgroundJobPolling.readWaitSeconds(params, "waitSeconds", //$NON-NLS-1$
            DEFAULT_WAIT_SECONDS, MAX_WAIT_SECONDS);
        if (waitSeconds == null)
        {
            return BackgroundJobPolling.waitSecondsError("waitSeconds", params.get("waitSeconds"), //$NON-NLS-1$ //$NON-NLS-2$
                DEFAULT_WAIT_SECONDS, MAX_WAIT_SECONDS);
        }
        String err = JsonUtils.requireArguments(params, McpKeys.PROJECT_NAME, KEY_OUTPUT_PATH);
        if (err != null)
        {
            return err;
        }
        String projectName = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);
        String outputPathStr = JsonUtils.extractStringArgument(params, KEY_OUTPUT_PATH);
        try
        {
            Path outputPath = Paths.get(outputPathStr).toAbsolutePath().normalize();
            String pathProblem = WorkspacePaths.allowedRootProblem(outputPath, KEY_OUTPUT_PATH);
            if (pathProblem != null)
            {
                return ToolResult.error(pathProblem).toJson();
            }
            long configured = Long.getLong("edt.mcp.export.timeoutMs", DEFAULT_TIMEOUT_MS); //$NON-NLS-1$
            long budget = configured > 0 ? configured : DEFAULT_TIMEOUT_MS;
            BackgroundJobAdmission owner = submissions == null
                ? BackgroundJobAdmission.shared(NAME, ACCEPTED, budget, timeoutMessages(budget)) : submissions;
            BackgroundJobAdmission.Submission submission = owner.startProject(projectName, outputPath,
                progress -> runExport(projectName, outputPath, progress));
            if (!submission.admitted())
            {
                return ToolResult.error("Project '" + projectName + "' or outputPath '" //$NON-NLS-1$ //$NON-NLS-2$
                    + outputPath + "' is owned by an active project job. Poll get_job_status with this jobId; " //$NON-NLS-1$
                    + "no second export was started.") //$NON-NLS-1$
                    .put("jobId", submission.job().getId()).toJson(); //$NON-NLS-1$
            }
            JobSnapshot latest = owner.await(submission.job().getId(), waitSeconds);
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
                    .put("jobId", latest.getId()).toJson(); //$NON-NLS-1$
            }
            return FrontMatter.create().put("tool", NAME).put("status", "running") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                .put("jobId", latest.getId()).wrapContent(ACCEPTED + "\n\n" //$NON-NLS-1$ //$NON-NLS-2$
                    + BackgroundJobRenderer.render(latest));
        }
        catch (RejectedExecutionException e)
        {
            return ToolResult.error(String.format(Locale.ROOT, McpConstants.EDT_DID_NOT_START,
                NAME, PlatformFailures.describe(e)) + " " + McpConstants.NOTHING_RAN_RETRY_IS_SAFE //$NON-NLS-1$
                + " Poll existing jobs with get_job_status and retry.").toJson(); //$NON-NLS-1$
        }
        catch (java.nio.file.InvalidPathException e)
        {
            return ToolResult.error("Invalid outputPath '" + outputPathStr //$NON-NLS-1$
                + "'. Pass a valid filesystem directory path.").toJson(); //$NON-NLS-1$
        }
        catch (UncheckedIOException e)
        {
            return ToolResult.error("Cannot resolve outputPath '" + outputPathStr //$NON-NLS-1$
                + "'. Check its existing parent directories and permissions: " + PlatformFailures.describe(e)) //$NON-NLS-1$
                .toJson();
        }
    }

    private static TimeoutMessages timeoutMessages(long budgetMs)
    {
        String budget = budgetMs + " ms (including queue and project resolution)"; //$NON-NLS-1$
        return new TimeoutMessages(noRun("the export owner budget of " + budget + " expired before export"), //$NON-NLS-1$ //$NON-NLS-2$
            "The export owner budget of " + budget //$NON-NLS-1$
                + " expired after commit; poll get_job_status for the owner's observed result."); //$NON-NLS-1$
    }

    /** Resolution, both staged native attempts and atomic publication belong to this owner. */
    private String runExport(String projectName, Path outputPath, ProgressReporter progress)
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
            BasicFileAttributes destination = support.readDestination(outputPath);
            if (destination != null && !destination.isDirectory())
            {
                return ToolResult.error(
                    "outputPath exists but is not a directory: " + outputPath //$NON-NLS-1$
                        + ". Pass a directory. " + McpConstants.NOTHING_RAN_RETRY_IS_SAFE).toJson(); //$NON-NLS-1$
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
                return ToolResult.error(refusal.getMessage() + " " //$NON-NLS-1$
                    + McpConstants.NOTHING_RAN_RETRY_IS_SAFE).toJson();
            }

            // Publication replaces outputPath as a whole directory, so it must never be (or hold) the workspace
            // root, its .metadata, a project or the home directory; refused before EDT handoff while a retry is
            // still safe. A subfolder inside the workspace root or a project remains a valid destination.
            Path guarded = WorkspacePaths.protectedOverlap(outputPath, support.workspaceLocations(),
                support.userHome());
            if (guarded != null)
            {
                return ToolResult.error(String.format(Locale.ROOT, McpConstants.EXPORT_PROTECTED_DESTINATION,
                    outputPath, guarded) + " " + McpConstants.NOTHING_RAN_RETRY_IS_SAFE).toJson(); //$NON-NLS-1$
            }

            if (externalObjects && destination != null && !Support.isEmptyDirectory(outputPath))
            {
                return ToolResult.error("For external-object projects, use a new or empty outputPath: " //$NON-NLS-1$
                    + outputPath + ". " + McpConstants.NOTHING_RAN_RETRY_IS_SAFE).toJson(); //$NON-NLS-1$
            }

            // Keep the outside-workspace notice even for explicitly allowed external paths.
            boolean outsideWorkspace = support.outsideWorkspace(outputPath);
            if (outsideWorkspace)
            {
                Activator.logWarning("export_configuration_to_xml: outputPath is OUTSIDE the EDT workspace: " //$NON-NLS-1$
                    + outputPath + " (trusted-caller-only — see docs/security.md)."); //$NON-NLS-1$
            }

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
            IProgressMonitor monitor = BackgroundJobAdmission.deadlineMonitor(progress);
            try
            {
                checkBudget(monitor);
                Runnable completion = progress.retainSlot();
                BoundedJob.Result bounded = support.runBounded("Export " + projectName, //$NON-NLS-1$
                    progress.remainingMillis(), ignored -> {
                        try
                        {
                            runCommittedExport(projectName, outputPath, destination, externalObjects, outsideWorkspace,
                                method, api, progress, monitor, state);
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
        catch (Exception e)
        {
            if (e instanceof InterruptedException)
            {
                Thread.currentThread().interrupt();
            }
            return state.finish(e);
        }
        catch (Error e)
        {
            // After entry an Error (e.g. a LinkageError from the native call) leaves the outcome unknown like any
            // other failure; before entry it keeps propagating as it always did.
            if (!state.isEntered())
            {
                throw e;
            }
            Activator.logError("export_configuration_to_xml failed after EDT handoff", e); //$NON-NLS-1$
            return state.finish(e);
        }
    }

    private void runCommittedExport(String projectName, Path outputPath, BasicFileAttributes destination,
        boolean externalObjects, boolean outsideWorkspace, Method method, Object api, ProgressReporter progress,
        IProgressMonitor monitor, ExportState state)
    {
        Path staging = null;
        try
        {
            checkBudget(monitor);
            staging = support.prepareStage(outputPath, () -> state.filesystemPrepared = true);
            progress.add("Exporting configuration to XML files."); //$NON-NLS-1$
            checkBudget(monitor);
            if (!state.tryEnter(monitor))
            {
                return;
            }
            invokeExport(method, api, projectName, staging);
            RootState root = stagedRoot(staging, externalObjects);
            boolean retried = false;
            List<String> notReady = List.of();

            if (root == RootState.MISSING && !monitor.isCanceled())
            {
                progress.add("No root XML was written; settling project before the single retry."); //$NON-NLS-1$
                if (pause.test(Math.min(RETRY_PAUSE_MS, progress.remainingMillis())) && !monitor.isCanceled())
                {
                    notReady = settle.apply(projectName, Math.min(RETRY_SETTLE_TIMEOUT_MS, progress.remainingMillis()));
                    root = stagedRoot(staging, externalObjects);
                    if (root == RootState.MISSING && !monitor.isCanceled())
                    {
                        // Never mix the first attempt's subordinate files into the retry.
                        if (!BinaryToXmlConverter.deleteQuietly(staging))
                        {
                            throw new IOException("Cannot clean export staging directory: " + staging); //$NON-NLS-1$
                        }
                        staging = null;
                        checkBudget(monitor);
                        staging = support.prepareStage(outputPath, () -> state.filesystemPrepared = true);
                        retried = true;
                        checkBudget(monitor);
                        if (!state.tryEnter(monitor))
                        {
                            return;
                        }
                        invokeExport(method, api, projectName, staging);
                        root = stagedRoot(staging, externalObjects);
                    }
                }
            }
            checkBudget(monitor);
            if (root != RootState.PROVEN)
            {
                String expected = externalObjects
                    ? "a root .xml file directly in " + String.join(" or ", EXTERNAL_ROOT_FOLDERS) //$NON-NLS-1$ //$NON-NLS-2$
                    : "root file '" + outputPath.resolve("Configuration.xml") + "'"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                state.observeSettled(ToolResult.error(notExportedError(expected, projectName, retried, notReady))
                    .toJson());
                return;
            }
            // Preserve the terminal Markdown byte-for-byte for inline and polled completion.
            FrontMatter fm = FrontMatter.create()
                .put("tool", NAME) //$NON-NLS-1$
                .put("status", "success") //$NON-NLS-1$ //$NON-NLS-2$
                .put(McpKeys.PROJECT, projectName)
                .put(KEY_OUTPUT_PATH, outputPath.toString());
            if (outsideWorkspace)
            {
                fm.put("outsideWorkspace", true); //$NON-NLS-1$
            }

            StringBuilder body = new StringBuilder();
            body.append("# Configuration exported to XML files\n\n"); //$NON-NLS-1$
            body.append("- Project: ").append(projectName).append('\n'); //$NON-NLS-1$
            body.append("- Output path: ").append(outputPath).append('\n'); //$NON-NLS-1$
            if (outsideWorkspace)
            {
                body.append('\n')
                    .append("> Note: outputPath is outside the EDT workspace; ") //$NON-NLS-1$
                    .append("ensure the caller is trusted.\n"); //$NON-NLS-1$
            }

            String completed = fm.wrapContent(body.toString());
            if (!state.allowPublication(monitor))
            {
                return;
            }
            // Rename whole directories so the destination never contains files from both exports.
            Path retired = support.publish(staging, outputPath, destination, externalObjects,
                pending -> state.observeSettled(pending == null ? completed : completed + "\n\n> " //$NON-NLS-1$
                    + String.format(Locale.ROOT, McpConstants.EXPORT_RETIRED_CLEANUP_PENDING, pending)));
            staging = null;
            if (retired != null)
            {
                try
                {
                    state.retirementFinished(completed, retired, support.cleanRetired(retired));
                }
                catch (RuntimeException cleanupFailure)
                {
                    state.retirementFinished(completed, retired, false);
                }
            }
        }
        catch (PublicationRefusedException refused)
        {
            // The filesystem state is fully known (nothing moved, or the previous output restored): a settled error.
            state.observeSettled(ToolResult.error(refused.getMessage() + " " //$NON-NLS-1$
                + McpConstants.EXPORT_NOT_PUBLISHED).toJson());
        }
        catch (Error e)
        {
            state.failure = e;
            throw e;
        }
        catch (Exception e)
        {
            if (e instanceof InterruptedException)
            {
                Thread.currentThread().interrupt();
            }
            state.failure = e;
            if (!(e instanceof OperationCanceledException) && !(e instanceof InterruptedException))
            {
                state.operationError = CliReflectionErrors.toErrorJson(e, "Export", "CLI"); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        finally
        {
            // This is the bounded job's own finally, never the timed-out owner's cleanup.
            if (staging != null && !BinaryToXmlConverter.deleteQuietly(staging))
            {
                Activator.logWarning("Cannot clean export staging directory: " + staging); //$NON-NLS-1$
            }
        }
    }

    private static void checkBudget(IProgressMonitor monitor)
    {
        if (monitor.isCanceled())
        {
            throw new OperationCanceledException();
        }
    }

    private static String noRun(String detail)
    {
        return String.format(Locale.ROOT, McpConstants.EDT_DID_NOT_START, NAME, detail)
            + " " + McpConstants.NOTHING_RAN_RETRY_IS_SAFE //$NON-NLS-1$
            + " Check list_projects and EDT responsiveness before retrying export_configuration_to_xml."; //$NON-NLS-1$
    }

    /** Outcome depends on observed entry/completion, never on the bounded wait's exit reason alone. */
    private static final class ExportState
    {
        private boolean entered;
        private boolean revoked;
        private String settledResult;
        volatile Throwable failure;
        volatile String operationError;
        volatile boolean interrupted;
        volatile boolean filesystemPrepared;

        synchronized boolean tryEnter(IProgressMonitor monitor)
        {
            if (revoked || monitor.isCanceled())
            {
                return false;
            }
            entered = true;
            return true;
        }

        synchronized boolean isEntered()
        {
            return entered;
        }

        synchronized boolean allowPublication(IProgressMonitor monitor)
        {
            return !revoked && !monitor.isCanceled();
        }

        synchronized void revoke(IProgressMonitor monitor)
        {
            revoked = true;
            monitor.setCanceled(true);
        }

        synchronized void observeSettled(String result)
        {
            if (!revoked)
            {
                settledResult = result;
            }
        }

        synchronized void retirementFinished(String completed, Path retired, boolean cleaned)
        {
            if (!revoked && settledResult != null)
            {
                settledResult = cleaned ? completed : completed + "\n\n> " + String.format(Locale.ROOT, //$NON-NLS-1$
                    McpConstants.EXPORT_RETIRED_CLEANUP_WARNING, retired);
            }
        }

        synchronized String finish(Throwable cause)
        {
            revoked = true;
            Throwable observed = cause == null ? failure : cause;
            if (!entered)
            {
                ToolResult result = ToolResult.error(noRun(observed == null
                    ? "the owner deadline or admission ended before export" //$NON-NLS-1$
                    : PlatformFailures.describe(observed)));
                if (filesystemPrepared)
                {
                    result.put("filesystemPrepared", true); //$NON-NLS-1$
                }
                return result.toJson();
            }
            if (settledResult != null)
            {
                return settledResult;
            }
            String detail = observed == null ? "" : ": " + PlatformFailures.describe(observed); //$NON-NLS-1$ //$NON-NLS-2$
            ToolResult result = ToolResult.errorWithUnknownMutationOutcome(
                String.format(Locale.ROOT, McpConstants.EXPORT_COMPLETION_UNOBSERVABLE, detail));
            if (operationError != null)
            {
                result.put("operationError", GsonProvider.fromJson(operationError, Map.class)); //$NON-NLS-1$
            }
            return result.toJson();
        }
    }

    /** Re-resolved in the worker, never carried from a request through the queue. */
    static class Support
    {
        BoundedJob.Result runBounded(String name, long timeoutMs, BoundedJob.IBoundedWork work,
            Runnable beforeCancellation, Runnable completion)
        {
            try
            {
                return BoundedJob.runWithCancellation(name, timeoutMs, work, beforeCancellation, completion);
            }
            catch (RuntimeException | Error failure)
            {
                completion.run();
                throw failure;
            }
        }

        BasicFileAttributes readDestination(Path outputPath) throws IOException
        {
            try
            {
                return Files.readAttributes(outputPath, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            }
            catch (NoSuchFileException absent)
            {
                return null;
            }
        }

        Path prepareStage(Path outputPath, Runnable prepared) throws IOException
        {
            Path parent = outputPath.getParent();
            Files.createDirectories(parent);
            prepared.run();
            while (true)
            {
                try
                {
                    // Normal directory creation applies the same umask/inherited ACL as outputPath would get.
                    return Files.createDirectory(parent.resolve(".edtmcp-export-" + UUID.randomUUID())); //$NON-NLS-1$
                }
                catch (FileAlreadyExistsException collision)
                {
                    // Retry a name collision without touching another attempt's directory.
                }
            }
        }

        Path publish(Path staging, Path outputPath, BasicFileAttributes expected, boolean emptyOnly,
            Consumer<Path> published)
            throws IOException
        {
            BasicFileAttributes current = readDestination(outputPath);
            if (!sameDestination(expected, current))
            {
                throw new PublicationRefusedException("outputPath changed during export: " + outputPath //$NON-NLS-1$
                    + ". Use a fresh outputPath.", null); //$NON-NLS-1$
            }
            if (current == null)
            {
                try
                {
                    moveDirectory(staging, outputPath);
                }
                catch (IOException failure)
                {
                    throw new PublicationRefusedException("Cannot atomically publish outputPath '" + outputPath //$NON-NLS-1$
                        + "'. Use a regular directory on the staging filesystem: " //$NON-NLS-1$
                        + PlatformFailures.describe(failure), failure);
                }
                published.accept(null);
                return null;
            }

            Set<String> staged = stagedNames(staging);
            requireReplaceable(outputPath, outputPath, staged, emptyOnly, ""); //$NON-NLS-1$
            try
            {
                preserveDestinationAccess(outputPath, staging);
            }
            catch (IOException failure)
            {
                throw new PublicationRefusedException("Cannot copy the access settings of outputPath '" + outputPath //$NON-NLS-1$
                    + "' to the staged export: " + PlatformFailures.describe(failure), failure); //$NON-NLS-1$
            }
            // A unique container gives the old directory an absent rename target on the same filesystem.
            Path retired;
            try
            {
                retired = Files.createTempDirectory(outputPath.getParent(), ".edtmcp-export-old-"); //$NON-NLS-1$
            }
            catch (IOException failure)
            {
                throw new PublicationRefusedException("Cannot create a retirement directory beside outputPath '" //$NON-NLS-1$
                    + outputPath + "': " + PlatformFailures.describe(failure), failure); //$NON-NLS-1$
            }
            Path previous = retired.resolve("previous"); //$NON-NLS-1$
            boolean oldRetained = false;
            try
            {
                try
                {
                    moveDirectory(outputPath, previous);
                }
                catch (IOException failure)
                {
                    throw new PublicationRefusedException("Cannot atomically rename existing outputPath '" + outputPath //$NON-NLS-1$
                        + "' (it may be a mount point). Use a regular directory on the staging filesystem: " //$NON-NLS-1$
                        + PlatformFailures.describe(failure), failure);
                }
                oldRetained = true;
                try
                {
                    // Only this code knows the retired path, so this re-check cannot race an external writer.
                    requireReplaceable(previous, outputPath, staged, emptyOnly,
                        McpConstants.EXPORT_DESTINATION_CHANGED_RESTORED);
                    requireAbsent(outputPath);
                    moveDirectory(staging, outputPath);
                }
                catch (IOException | RuntimeException failure)
                {
                    try
                    {
                        requireAbsent(outputPath);
                        moveDirectory(previous, outputPath);
                        oldRetained = false;
                    }
                    catch (IOException | RuntimeException rollbackFailure)
                    {
                        IOException recovery = new IOException("Cannot publish outputPath '" + outputPath //$NON-NLS-1$
                            + "' or restore its previous directory. Previous output is retained at '" + previous //$NON-NLS-1$
                            + "'; inspect both paths and restore it manually before retrying: " //$NON-NLS-1$
                            + PlatformFailures.describe(failure) + "; rollback: " //$NON-NLS-1$
                            + PlatformFailures.describe(rollbackFailure));
                        recovery.addSuppressed(failure);
                        recovery.addSuppressed(rollbackFailure);
                        throw recovery;
                    }
                    if (failure instanceof PublicationRefusedException refused)
                    {
                        throw refused;
                    }
                    throw new PublicationRefusedException("Cannot publish outputPath '" + outputPath //$NON-NLS-1$
                        + "'; previous output was restored. Check permissions and retry: " //$NON-NLS-1$
                        + PlatformFailures.describe(failure), failure);
                }
                // Publication is observed before any auxiliary cleanup, cancellation or deadline check.
                published.accept(retired);
            }
            finally
            {
                // Never delete the old data when rollback failed; the error names its recovery path.
                if (!oldRetained && !BinaryToXmlConverter.deleteQuietly(retired))
                {
                    Activator.logWarning("Cannot clean export retirement directory: " + retired); //$NON-NLS-1$
                }
            }
            return retired;
        }

        boolean cleanRetired(Path retired)
        {
            // Link-safe: links and junctions inside the old export are removed, never descended into.
            return BinaryToXmlConverter.deleteQuietly(retired);
        }

        /** Whether the local file system ignores letter case (OS metadata names are then matched ignoring case). */
        boolean foldsCase()
        {
            return !WorkspacePaths.projectFoldersAreCaseSensitive();
        }

        private static Set<String> stagedNames(Path staging) throws IOException
        {
            Set<String> staged = new LinkedHashSet<>();
            try (Stream<Path> entries = Files.list(staging))
            {
                entries.forEach(entry -> staged.add(entry.getFileName().toString()));
            }
            catch (IOException | UncheckedIOException failure)
            {
                throw new PublicationRefusedException("Cannot list the staged export '" + staging //$NON-NLS-1$
                    + "': " + PlatformFailures.describe(failure), failure); //$NON-NLS-1$
            }
            return staged;
        }

        private boolean osMetadata(String name)
        {
            for (String junk : OS_METADATA_NAMES)
            {
                if (junk.equals(name) || junk.equalsIgnoreCase(name) && foldsCase())
                {
                    return true;
                }
            }
            return false;
        }

        /**
         * Refuses a populated directory that is not provably a previous export: any top-level link or reparse point
         * (junction), a hidden entry or a name that is neither staged now nor an XML export name, or no regular
         * top-level Configuration.xml. OS metadata files (.DS_Store, Thumbs.db, desktop.ini) are replaceable. Runs on
         * outputPath before anything moves and again on the renamed-aside copy; {@code shown} names outputPath.
         */
        private void requireReplaceable(Path listed, Path shown, Set<String> staged, boolean emptyOnly, String prefix)
            throws IOException
        {
            if (emptyOnly)
            {
                if (!isEmptyDirectory(listed))
                {
                    throw new PublicationRefusedException(prefix + "External-object outputPath is no longer empty: " //$NON-NLS-1$
                        + shown + ". Use a fresh outputPath.", null); //$NON-NLS-1$
                }
                return;
            }
            List<String> links = new ArrayList<>();
            List<String> foreign = new ArrayList<>();
            boolean populated = false;
            boolean root = false;
            try
            {
                List<Path> entries;
                try (Stream<Path> listing = Files.list(listed))
                {
                    entries = listing.sorted().toList();
                }
                for (Path entry : entries)
                {
                    String name = entry.getFileName().toString();
                    BasicFileAttributes attributes =
                        Files.readAttributes(entry, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                    if (attributes.isSymbolicLink() || attributes.isOther())
                    {
                        links.add(name);
                    }
                    else if (attributes.isRegularFile() && osMetadata(name))
                    {
                        continue;
                    }
                    else if (name.startsWith(".") || !staged.contains(name) && !EXPORT_ENTRY_NAMES.contains(name)) //$NON-NLS-1$
                    {
                        foreign.add(name);
                    }
                    else if (name.equals(ROOT_FILE) && attributes.isRegularFile())
                    {
                        root = true;
                    }
                    populated = true;
                }
            }
            catch (IOException | UncheckedIOException failure)
            {
                throw new PublicationRefusedException(prefix + "Cannot list outputPath '" + shown //$NON-NLS-1$
                    + "' before replacing it: " + PlatformFailures.describe(failure), failure); //$NON-NLS-1$
            }
            if (!links.isEmpty())
            {
                throw new PublicationRefusedException(prefix + String.format(Locale.ROOT,
                    McpConstants.EXPORT_LINKED_DESTINATION, shown, shownNames(links)), null);
            }
            if (!foreign.isEmpty())
            {
                throw new PublicationRefusedException(prefix + String.format(Locale.ROOT,
                    McpConstants.EXPORT_FOREIGN_DESTINATION, shown, shownNames(foreign)), null);
            }
            if (populated && !root)
            {
                throw new PublicationRefusedException(prefix + String.format(Locale.ROOT,
                    McpConstants.EXPORT_NOT_PREVIOUS_EXPORT, shown), null);
            }
        }

        private static String shownNames(List<String> names)
        {
            List<String> shown = names.size() > 10 ? names.subList(0, 10) : names;
            return String.join(", ", shown) + (names.size() > 10 ? ", ..." : ""); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }

        /** Copies the destination's access to staging; a copy the filesystem does not permit is skipped. */
        private void preserveDestinationAccess(Path outputPath, Path staging) throws IOException
        {
            var owner = Files.getFileAttributeView(outputPath, FileOwnerAttributeView.class);
            var stagedOwner = Files.getFileAttributeView(staging, FileOwnerAttributeView.class);
            if (owner != null && stagedOwner != null)
            {
                bestEffort("owner", () -> { //$NON-NLS-1$
                    if (!owner.getOwner().equals(stagedOwner.getOwner()))
                    {
                        stagedOwner.setOwner(owner.getOwner());
                    }
                }, staging);
            }
            var posix = Files.getFileAttributeView(outputPath, PosixFileAttributeView.class);
            var stagedPosix = Files.getFileAttributeView(staging, PosixFileAttributeView.class);
            if (posix != null && stagedPosix != null)
            {
                var attributes = posix.readAttributes();
                bestEffort("group", () -> { //$NON-NLS-1$
                    if (!attributes.group().equals(stagedPosix.readAttributes().group()))
                    {
                        stagedPosix.setGroup(attributes.group());
                    }
                }, staging);
                bestEffort("permissions", () -> stagedPosix.setPermissions(attributes.permissions()), staging); //$NON-NLS-1$
            }
            var acl = Files.getFileAttributeView(outputPath, AclFileAttributeView.class);
            var stagedAcl = Files.getFileAttributeView(staging, AclFileAttributeView.class);
            if (acl != null && stagedAcl != null)
            {
                bestEffort("acl", () -> stagedAcl.setAcl(acl.getAcl()), staging); //$NON-NLS-1$
            }
        }

        private void bestEffort(String attribute, AccessCopy copy, Path staging) throws IOException
        {
            try
            {
                copyAccess(attribute, copy);
            }
            catch (IOException failure)
            {
                if (!notPermitted(failure))
                {
                    throw failure;
                }
                Activator.logWarning("export_configuration_to_xml: " + attribute //$NON-NLS-1$
                    + " of the previous outputPath is not copied to " + staging + ": " //$NON-NLS-1$ //$NON-NLS-2$
                    + PlatformFailures.describe(failure));
            }
        }

        /** Test seam: applies one access copy to staging. */
        void copyAccess(String attribute, AccessCopy copy) throws IOException
        {
            copy.run();
        }

        /** EACCES maps to AccessDeniedException; EPERM (operation not permitted) to a plain FileSystemException. */
        static boolean notPermitted(IOException failure)
        {
            if (failure instanceof AccessDeniedException)
            {
                return true;
            }
            String reason = failure instanceof FileSystemException fs ? fs.getReason() : null;
            return reason != null && reason.toLowerCase(Locale.ROOT).contains("not permitted"); //$NON-NLS-1$
        }

        List<Path> workspaceLocations()
        {
            return WorkspacePaths.workspaceAndProjectLocations();
        }

        Path userHome()
        {
            String home = System.getProperty("user.home"); //$NON-NLS-1$
            return home == null || home.isBlank() ? null : Paths.get(home);
        }

        private static boolean sameDestination(BasicFileAttributes expected, BasicFileAttributes current)
        {
            if (expected == null || current == null)
            {
                return expected == current;
            }
            return current.isDirectory() && Objects.equals(expected.fileKey(), current.fileKey())
                && expected.creationTime().equals(current.creationTime())
                && expected.lastModifiedTime().equals(current.lastModifiedTime()) && expected.size() == current.size();
        }

        private void requireAbsent(Path outputPath) throws IOException
        {
            if (readDestination(outputPath) != null)
            {
                throw new IOException("outputPath was recreated during publication: " + outputPath //$NON-NLS-1$
                    + ". Preserve that directory and inspect the previous export before retrying."); //$NON-NLS-1$
            }
        }

        void moveDirectory(Path source, Path destination) throws IOException
        {
            Files.move(source, destination, StandardCopyOption.ATOMIC_MOVE);
        }

        static boolean isEmptyDirectory(Path directory) throws IOException
        {
            try (Stream<Path> entries = Files.list(directory))
            {
                return entries.findAny().isEmpty();
            }
        }

        boolean requireProject(String projectName)
        {
            IProject project = resolveProject(projectName);
            if (project == null || !project.exists())
            {
                throw new IllegalArgumentException(ProjectContext.notFoundMessage(projectName));
            }
            return MetadataScope.of(project, null).isExternalObjects();
        }

        IProject resolveProject(String projectName)
        {
            return ProjectContext.of(projectName).project();
        }

        Object exportApi()
        {
            return Activator.getDefault().getExportConfigurationFilesApi();
        }

        boolean outsideWorkspace(Path outputPath)
        {
            return WorkspacePaths.isOutsideWorkspace(outputPath);
        }
    }

    /** One access-copy step of publication. */
    @FunctionalInterface
    interface AccessCopy
    {
        void run() throws IOException;
    }

    /** A publication failure that left a fully known filesystem state: nothing moved, or the old output restored. */
    static final class PublicationRefusedException extends IOException
    {
        private static final long serialVersionUID = 1L;

        PublicationRefusedException(String message, Throwable cause)
        {
            super(message, cause);
        }
    }

    /** One CLI call; EDT reports failures by exception, an interrupt flag is left untouched. */
    private static void invokeExport(Method method, Object api, String projectName, Path outputPath)
        throws Exception
    {
        try
        {
            method.invoke(api, projectName, outputPath);
        }
        catch (InvocationTargetException wrapped)
        {
            Throwable cause = wrapped;
            while (cause instanceof InvocationTargetException invocation && invocation.getCause() != null)
            {
                cause = invocation.getCause();
            }
            if (cause instanceof Exception exception)
            {
                throw exception;
            }
            if (cause instanceof Error error)
            {
                throw error;
            }
            throw wrapped;
        }
    }

    /** The final error when no attempt proved the root. */
    private enum RootState { MISSING, INVALID, PROVEN }

    private static RootState stagedRoot(Path staging, boolean externalObjects) throws IOException
    {
        if (!externalObjects)
        {
            Path path = staging.resolve("Configuration.xml"); //$NON-NLS-1$
            if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
            {
                return RootState.PROVEN;
            }
            return Files.exists(path, LinkOption.NOFOLLOW_LINKS) ? RootState.INVALID : RootState.MISSING;
        }

        RootState result = RootState.MISSING;
        for (String type : EXTERNAL_ROOT_FOLDERS)
        {
            Path folder = staging.resolve(type);
            if (!Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS))
            {
                if (Files.exists(folder, LinkOption.NOFOLLOW_LINKS))
                {
                    return RootState.INVALID;
                }
                continue;
            }
            try (Stream<Path> entries = Files.list(folder))
            {
                for (Path path : (Iterable<Path>)entries::iterator)
                {
                    if (path.getFileName().toString().endsWith(".xml")) //$NON-NLS-1$
                    {
                        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
                        {
                            return RootState.INVALID;
                        }
                        result = RootState.PROVEN;
                    }
                }
            }
        }
        return result;
    }

    static String notExportedError(Path rootXml, String projectName, boolean retried, List<String> notReady)
    {
        return notExportedError("root file '" + rootXml + "'", projectName, retried, notReady); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static String notExportedError(String expected, String projectName, boolean retried, List<String> notReady)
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
