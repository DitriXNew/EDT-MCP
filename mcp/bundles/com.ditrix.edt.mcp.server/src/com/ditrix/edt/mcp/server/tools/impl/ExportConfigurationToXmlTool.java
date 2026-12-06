/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import java.util.function.BiFunction;
import java.util.function.LongPredicate;

import com.ditrix.edt.mcp.server.Activator;
import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.utils.CliReflectionErrors;
import com.ditrix.edt.mcp.server.utils.BackgroundJobAdmission;
import com.ditrix.edt.mcp.server.utils.BackgroundJobPolling;
import com.ditrix.edt.mcp.server.utils.BackgroundJobRenderer;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.ProgressReporter;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.TimeoutMessages;
import com.ditrix.edt.mcp.server.utils.BoundedJob;
import com.ditrix.edt.mcp.server.utils.FrontMatter;
import com.ditrix.edt.mcp.server.utils.InterruptiblePause;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker;
import com.ditrix.edt.mcp.server.utils.WorkspacePaths;
import com.ditrix.edt.mcp.server.utils.compare.MergeRulesCodec;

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
    private static final String ACCEPTED =
        "Accepted export. Cancellation can prevent export handoff; after handoff, stop waiting or poll " //$NON-NLS-1$
            + "get_job_status. Export and its retry continue; output files are not rolled back."; //$NON-NLS-1$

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
            + "After export starts, cancellation only ends waiting; output files are not rolled back."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .stringProperty(McpKeys.PROJECT_NAME, "EDT project name to export (required)", true) //$NON-NLS-1$
            .stringProperty(KEY_OUTPUT_PATH,
                "Filesystem path of the output directory for the XML files (required)", true) //$NON-NLS-1$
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
            long configured = Long.getLong("edt.mcp.export.timeoutMs", DEFAULT_TIMEOUT_MS); //$NON-NLS-1$
            long budget = configured > 0 ? configured : DEFAULT_TIMEOUT_MS;
            BackgroundJobAdmission owner = submissions == null
                ? BackgroundJobAdmission.shared(NAME, ACCEPTED, budget, timeoutMessages(budget)) : submissions;
            BackgroundJobAdmission.Submission submission = owner.start(new Target(projectName, outputPath),
                progress -> runExport(projectName, outputPath, progress));
            if (!submission.admitted())
            {
                return ToolResult.error("Project '" + projectName + "' already has an export job for outputPath '" //$NON-NLS-1$ //$NON-NLS-2$
                    + outputPath + "'. Poll get_job_status with this jobId; no second export was started.") //$NON-NLS-1$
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
    }

    private static TimeoutMessages timeoutMessages(long budgetMs)
    {
        String budget = budgetMs + " ms (including queue and project resolution)"; //$NON-NLS-1$
        return new TimeoutMessages(noRun("the export owner budget of " + budget + " expired before export"), //$NON-NLS-1$ //$NON-NLS-2$
            "The export owner budget of " + budget //$NON-NLS-1$
                + " expired after commit; poll get_job_status for the owner's observed result."); //$NON-NLS-1$
    }

    /** Resolution, baseline hashing, both native attempts and read-back belong to this owner. */
    private String runExport(String projectName, Path outputPath, ProgressReporter progress)
    {
        ExportState state = new ExportState();
        try
        {
            // Normalize to an absolute path so the underlying CLI API isn't
            // surprised by relative paths resolved against an unexpected
            // working directory. Reject early if the path exists but is a
            // file (not a directory); create the directory if it does not
            // exist yet so the export has a deterministic destination.
            progress.add("Resolving export project and destination."); //$NON-NLS-1$
            if (Files.exists(outputPath) && !Files.isDirectory(outputPath))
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
            try
            {
                support.requireProject(projectName);
            }
            catch (IllegalArgumentException refusal)
            {
                return ToolResult.error(refusal.getMessage() + " " //$NON-NLS-1$
                    + McpConstants.NOTHING_RAN_RETRY_IS_SAFE).toJson();
            }

            // Defense-in-depth: export can write to ANY absolute path. With the
            // server bound to loopback + optional token this is trusted-caller-only; // NOSONAR explanatory comment, not commented-out code
            // still flag writes outside the workspace so an injected/erroneous call
            // is visible. Non-breaking: warn, do not reject (local export to an
            // external dir is a legitimate action).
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
            Path rootXml = outputPath.resolve("Configuration.xml"); //$NON-NLS-1$

            RootBaseline before = RootBaseline.read(rootXml);
            if (!progress.tryCommit())
            {
                return state.finish(null);
            }
            IProgressMonitor monitor = BackgroundJobAdmission.deadlineMonitor(progress);
            try
            {
                checkBudget(monitor);
                BoundedJob.Result bounded = support.runBounded("Export " + projectName, //$NON-NLS-1$
                    progress.remainingMillis(), ignored -> {
                        try
                        {
                            runCommittedExport(projectName, outputPath, rootXml, before, outsideWorkspace,
                                method, api, progress, monitor, state);
                        }
                        finally
                        {
                            state.interrupted = Thread.currentThread().isInterrupted();
                        }
                    }, () -> state.revoke(monitor));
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
    }

    private void runCommittedExport(String projectName, Path outputPath, Path rootXml, RootBaseline before,
        boolean outsideWorkspace, Method method, Object api, ProgressReporter progress,
        IProgressMonitor monitor, ExportState state)
    {
        try
        {
            // Export starts at its first filesystem mutation, immediately before directory creation.
            // Revocation and entry share a lock; a retained queued job cannot write after a no-run answer.
            if (!state.tryEnter(monitor))
            {
                return;
            }
            Files.createDirectories(outputPath);
            progress.add("Exporting configuration to XML files."); //$NON-NLS-1$
            checkBudget(monitor);
            invokeExport(method, api, projectName, outputPath);
            boolean proven = rootProven(rootXml, before);
            boolean retried = false;
            List<String> notReady = List.of();

            // EDT can return normally without writing anything while the project context restarts
            // (right after clean_project). Retry exactly once, and only when the root was truly
            // absent before and is still absent: an existing root whose rewrite is merely
            // unprovable, or a non-file at its path, is not retried. The request may already
            // have returned a jobId; that does not abandon this owner or its retry.
            if (!proven && before.isAbsent() && !monitor.isCanceled())
            {
                Activator.logInfo("export_configuration_to_xml: EDT returned without writing '" //$NON-NLS-1$
                    + rootXml + "' for project '" + projectName + "'; retrying once."); //$NON-NLS-1$ //$NON-NLS-2$
                progress.add("No root XML was written; settling project before the single retry."); //$NON-NLS-1$
                // Minimum pause first (the settle can return at once), then the bounded settle.
                if (pause.test(Math.min(RETRY_PAUSE_MS, progress.remainingMillis())) && !monitor.isCanceled())
                {
                    notReady = settle.apply(projectName, Math.min(RETRY_SETTLE_TIMEOUT_MS, progress.remainingMillis()));
                    // The wait took time: re-read the root before exporting a second time.
                    RootBaseline now = RootBaseline.read(rootXml);
                    if (now.isRegular())
                    {
                        // The first attempt finished during the wait: that is its completion,
                        // not a baseline for a second export.
                        proven = true;
                    }
                    else if (now.isAbsent() && !monitor.isCanceled())
                    {
                        retried = true;
                        before = now;
                        invokeExport(method, api, projectName, outputPath);
                        proven = rootProven(rootXml, before);
                    }
                }
            }
            if (!proven)
            {
                checkBudget(monitor);
                state.observeSettled(ToolResult.error(notExportedError(rootXml, projectName, retried, notReady))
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

            state.observeSettled(fm.wrapContent(body.toString()));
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

        synchronized boolean tryEnter(IProgressMonitor monitor)
        {
            if (revoked || monitor.isCanceled())
            {
                return false;
            }
            entered = true;
            return true;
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

        synchronized String finish(Throwable cause)
        {
            revoked = true;
            Throwable observed = cause == null ? failure : cause;
            if (!entered)
            {
                return ToolResult.error(noRun(observed == null
                    ? "the owner deadline or admission ended before export" //$NON-NLS-1$
                    : PlatformFailures.describe(observed))).toJson();
            }
            if (settledResult != null)
            {
                return settledResult;
            }
            String detail = observed == null ? "" : ": " + PlatformFailures.describe(observed); //$NON-NLS-1$ //$NON-NLS-2$
            ToolResult result = ToolResult.errorWithUnknownMutationOutcome(
                "Export completion is unobservable" + detail //$NON-NLS-1$
                    + ". An export or filesystem call may still be running; output files are not rolled back. " //$NON-NLS-1$
                    + "Wait for EDT to settle, inspect outputPath and the EDT Error Log before retrying " //$NON-NLS-1$
                    + "export_configuration_to_xml into a fresh directory."); //$NON-NLS-1$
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
            Runnable beforeCancellation)
        {
            return BoundedJob.runWithCancellation(name, timeoutMs, work, beforeCancellation);
        }

        void requireProject(String projectName)
        {
            if (!ProjectContext.of(projectName).exists())
            {
                throw new IllegalArgumentException(ProjectContext.notFoundMessage(projectName));
            }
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

    private record Target(String projectName, Path outputPath) { }

    /**
     * Root state before an attempt. The path is classified without following links: absent
     * ({@link NoSuchFileException}), a regular file (with mtime, size and digest), or something
     * else that exists (a directory, FIFO, symbolic link, even a dangling one). Only a truly
     * absent root may be retried.
     */
    private static final class RootBaseline
    {
        private static final RootBaseline ABSENT = new RootBaseline(0, null, 0L, null);
        private static final RootBaseline OTHER = new RootBaseline(1, null, 0L, null);

        /** 0 absent, 1 exists but is not a regular file, 2 regular file. */
        final int kind;
        final FileTime mtime;
        final long size;
        final String digest;

        private RootBaseline(int kind, FileTime mtime, long size, String digest)
        {
            this.kind = kind;
            this.mtime = mtime;
            this.size = size;
            this.digest = digest;
        }

        boolean isAbsent()
        {
            return kind == 0;
        }

        boolean isRegular()
        {
            return kind == 2;
        }

        static RootBaseline read(Path root) throws IOException
        {
            try
            {
                BasicFileAttributes attrs = Files.readAttributes(root, BasicFileAttributes.class,
                    LinkOption.NOFOLLOW_LINKS);
                if (!attrs.isRegularFile())
                {
                    return OTHER;
                }
                return new RootBaseline(2, attrs.lastModifiedTime(), attrs.size(),
                    MergeRulesCodec.fileDigest(root));
            }
            catch (NoSuchFileException missing)
            {
                return ABSENT; // An absent root is a valid initial state.
            }
        }
    }

    /** Whether the attempt created the root or provably rewrote it against the baseline. */
    private static boolean rootProven(Path rootXml, RootBaseline before) throws IOException
    {
        if (before.kind == 1 || !Files.isRegularFile(rootXml))
        {
            return false; // A pre-existing non-file root is never proof of an export.
        }
        if (before.isAbsent())
        {
            return true;
        }
        BasicFileAttributes written = Files.readAttributes(rootXml, BasicFileAttributes.class);
        // Equal/coarse timestamps prove nothing; changed bytes can still prove a rewrite.
        return written.lastModifiedTime().compareTo(before.mtime) > 0
            || written.size() != before.size
            || !before.digest.equals(MergeRulesCodec.fileDigest(rootXml));
    }

    /** One CLI call; EDT reports failures by exception, an interrupt flag is left untouched. */
    private static void invokeExport(Method method, Object api, String projectName, Path outputPath)
        throws Exception
    {
        method.invoke(api, projectName, outputPath);
    }

    /** The final error when no attempt proved the root. */
    static String notExportedError(Path rootXml, String projectName, boolean retried, List<String> notReady)
    {
        StringBuilder sb = new StringBuilder();
        sb.append("EDT returned without writing root file '").append(rootXml).append("' ("); //$NON-NLS-1$ //$NON-NLS-2$
        sb.append(retried ? "attempted twice" : "attempted once"); //$NON-NLS-1$ //$NON-NLS-2$
        sb.append("; it may have been cancelled while the project was restarting). "); //$NON-NLS-1$
        if (notReady != null && !notReady.isEmpty())
        {
            sb.append("Projects not ready at the last check: ").append(String.join(", ", notReady)).append(". "); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        sb.append("Export preparation may have failed, or an existing root was not proven rewritten "); //$NON-NLS-1$
        sb.append("(timestamps may be too coarse). "); //$NON-NLS-1$
        if (retried)
        {
            sb.append("Files from the first attempt may remain in outputPath. "); //$NON-NLS-1$
        }
        sb.append("Check the EDT Error Log, wait until list_projects shows project '").append(projectName) //$NON-NLS-1$
            .append("' as ready, verify permissions, and retry into a fresh outputPath directory."); //$NON-NLS-1$
        return sb.toString();
    }
}
