/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.ProgressMonitorWrapper;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.IJobChangeEvent;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.core.runtime.jobs.JobChangeAdapter;
import org.eclipse.emf.ecore.EObject;

import com.ditrix.edt.mcp.server.utils.AllowedRoots;
import com.ditrix.edt.mcp.server.utils.LocationScrubber;
import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com.ditrix.edt.mcp.server.host.Log;
import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.core.platform.IExternalObjectProject;
import com._1c.g5.v8.dt.core.platform.IV8Project;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.platform.services.core.dump.IExternalObjectDumper;
import com.ditrix.edt.mcp.server.utils.BmModelResolver;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.utils.WriteExportBarrier;
import com.ditrix.edt.mcp.server.utils.BackgroundJobAdmission;
import com.ditrix.edt.mcp.server.utils.BackgroundJobPolling;
import com.ditrix.edt.mcp.server.utils.BackgroundJobRenderer;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.ProgressReporter;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.TimeoutMessages;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.BuildUtils;
import com.ditrix.edt.mcp.server.utils.BuildUtils.DiskExportState;
import com.ditrix.edt.mcp.server.utils.ExternalObjectDumpSupport;
import com.ditrix.edt.mcp.server.utils.InfobaseAuthDialogSuppressor;
import com.ditrix.edt.mcp.server.utils.LaunchDialogDefaults;
import com.ditrix.edt.mcp.server.utils.McpJobs;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker;
import com.ditrix.edt.mcp.server.utils.StandaloneServerStateRecovery;
import com.ditrix.edt.mcp.server.utils.WorkspacePaths;

/**
 * Tool that builds the external data processors/reports of an EDT external-object
 * project to {@code .epf}/{@code .erf} files on disk, unattended.
 *
 * <p>Builds ONE external object (when {@code objectName} is supplied) or ALL of them
 * (when {@code objectName} is omitted) of an {@link IExternalObjectProject}, writing
 * each to a caller-chosen {@code outputDir}. This is the headless equivalent of EDT's
 * "save external data processor/report to file" action.
 *
 * <h2>Hard precondition (variant A)</h2>
 * The platform dump pipeline ({@link IExternalObjectDumper#dump}) compiles the object
 * with an associated infobase + a resolvable 1C runtime; that runtime is a HARD
 * precondition, exactly like {@code update_database}. When the dumper service cannot be
 * resolved the tool returns a graceful "not available" sentinel; when the dump fails
 * with an authentication/connection-shaped error it appends an actionable hint pointing
 * at {@code create_infobase} / {@code set_infobase_credentials}.
 *
 * <h2>Background job (#1080, stand/work/1080/MODEL.md section 9)</h2>
 * The call validates its arguments, then hands the whole build to a background-job owner admitted
 * atomically per project and output directory ({@link BackgroundJobAdmission#startProject}). The call
 * waits up to {@code waitSeconds} and returns the terminal result inline, or a {@code jobId} to poll with
 * {@code get_job_status}. Resolution, enumeration and the dumper lookup run in the owner before
 * {@code tryCommit}; the first filesystem change follows it. After commit the owner keeps the auth-dialog
 * activity ({@link InfobaseAuthDialogSuppressor}) and the launch/restructure arm
 * ({@link LaunchUpdateDialogAutoConfirmer}) and waits for the native {@link Job} to END - the owner, and so
 * the job record, never finishes while a dump is still running. Budget expiry or an owner interrupt only
 * requests a stop between objects and keeps waiting; the objects it skipped are reported in
 * {@code notBuilt}. Per-object success/failure, written paths and Comment-stamp facts are always reported,
 * and {@code success} is {@code false} when any object failed or was skipped.
 *
 * <p>The dumper resolution, the per-object output file name and the {@code .epf}/{@code
 * .erf} extension are owned by {@link ExternalObjectDumpSupport}; this tool only
 * orchestrates resolution, the BM read enumeration, the output directory and the Job.
 *
 * <p><b>Golden snapshot:</b> the {@code tools/list} golden ({@code tools_list.golden.json})
 * must be regenerated on the live stand after adding this tool — it cannot be hand-edited.
 */
public class BuildExternalObjectsTool implements IMcpTool
{
    public static final String NAME = "build_external_objects"; //$NON-NLS-1$

    /** Input param: name of a single external object to build (omit = build all). */
    private static final String KEY_OBJECT_NAME = "objectName"; //$NON-NLS-1$

    /** Input/output param: filesystem directory the built .epf/.erf files are written to. */
    private static final String KEY_OUTPUT_DIR = "outputDir"; //$NON-NLS-1$

    /** Input param: whether to stamp the build time into each object's Comment (optional, default true). */
    private static final String KEY_RECORD_BUILD_TIME = "recordBuildTime"; //$NON-NLS-1$

    /** Output key: per-object results (name -> path on success, or an error entry). */
    private static final String KEY_RESULTS = "results"; //$NON-NLS-1$

    /** Output key: count of objects built successfully. */
    private static final String KEY_BUILT = "built"; //$NON-NLS-1$

    /** Output key: count of objects that failed to build. */
    private static final String KEY_FAILED = "failed"; //$NON-NLS-1$

    /** Per-result key: external object name. */
    private static final String RES_NAME = "name"; //$NON-NLS-1$

    /** Per-result key: written file path (present on success). */
    private static final String RES_PATH = "path"; //$NON-NLS-1$

    /** Per-result key: error message (present on failure). */
    private static final String RES_ERROR = "error"; //$NON-NLS-1$

    /** Per-result key: whether this object built successfully. */
    private static final String RES_SUCCESS = "success"; //$NON-NLS-1$

    /** Per-result key: build duration for this object in milliseconds. */
    private static final String RES_DURATION_MS = "durationMs"; //$NON-NLS-1$

    /** Input param: per-call wait before a pending jobId is returned. */
    private static final String KEY_WAIT_SECONDS = "waitSeconds"; //$NON-NLS-1$

    /** Output key: background job id of a pending build. */
    private static final String KEY_JOB_ID = "jobId"; //$NON-NLS-1$

    /** Output key: background job state of a pending build. */
    private static final String KEY_STATUS = "status"; //$NON-NLS-1$

    /** Output key: names of requested objects the build skipped after a stop was requested between objects. */
    private static final String KEY_NOT_BUILT = "notBuilt"; //$NON-NLS-1$

    /** Per-result key: the Comment build stamp was committed to the model for this object. */
    private static final String RES_BUILD_TIME_RECORDED = "buildTimeRecorded"; //$NON-NLS-1$

    /** Per-result key: EDT refused the save task for this object's stamped .mdo (the stamp stays in the model). */
    private static final String RES_STAMP_EXPORT_REFUSED = "stampExportRefused"; //$NON-NLS-1$

    /** Output key: how the bounded wait for the stamped .mdo export ended (DRAINED, PENDING, UNOBSERVABLE). */
    private static final String KEY_STAMP_EXPORT_STATE = "stampExportState"; //$NON-NLS-1$

    /** Per-result key: a previous output file was deleted before this object's dump. */
    private static final String RES_STALE_OUTPUT_DELETED = "staleOutputDeleted"; //$NON-NLS-1$

    /** Per-result key: a file the failed dump left at the target path; it is not a verified build. */
    private static final String RES_UNVERIFIED_OUTPUT = "unverifiedOutput"; //$NON-NLS-1$

    private static final int DEFAULT_WAIT_SECONDS = 20;

    private static final int MAX_WAIT_SECONDS = 45;

    /**
     * Owner budget (queue, resolution and native build). Before commit its expiry fails the job as a no-run;
     * after commit it only requests a stop between objects - the owner still waits for the native end.
     */
    static final long DEFAULT_BUDGET_MS = 1_800_000L;

    /** Slice of one wait on the native build job; between slices the owner checks its budget. */
    static final long OBSERVE_SLICE_MS = 1_000L;

    private static final String ACCEPTED = McpConstants.BUILD_EXTERNAL_OBJECTS_ACCEPTED;

    /**
     * Bound on waiting for the default application's infobase lock inside the build Job - the
     * same bound {@code infobase_sessions} waits, well inside {@link #DEFAULT_BUDGET_MS}.
     */
    private static final long APPLICATION_LOCK_TIMEOUT_MS = 30_000L;

    /**
     * Prefix written into each built object's Comment so the deliverable .epf/.erf records when it was
     * built (the maintainer's "version bump"). The label is real 1C object-comment DATA ("Время сборки: "),
     * written as Unicode escapes (like {@code MetadataTypeUtils} does for its Cyrillic type tokens) for
     * non-UTF-8 Tycho build safety; the runtime string is unchanged.
     */
    private static final String STAMP_PREFIX = "\u0412\u0440\u0435\u043C\u044F \u0441\u0431\u043E\u0440\u043A\u0438: "; //$NON-NLS-1$

    /** Build-stamp timestamp format (local, human-readable — to see which build was the latest). */
    private static final DateTimeFormatter STAMP_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"); //$NON-NLS-1$

    private final BackgroundJobAdmission submissions;
    private final Support support;
    private final long budgetMs;

    public BuildExternalObjectsTool()
    {
        this(null, new Support(), DEFAULT_BUDGET_MS);
    }

    /** Test seams: the real registry, admission and result rendering stay in use. */
    BuildExternalObjectsTool(BackgroundJobAdmission submissions, Support support, long budgetMs)
    {
        this.submissions = submissions;
        this.support = support;
        this.budgetMs = budgetMs;
    }

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Compile external 1C data processors and reports into deployable files. NOT self-contained: " //$NON-NLS-1$
            + "the project needs an associated infobase AND a resolvable 1C runtime - without either the " //$NON-NLS-1$
            + "call fails with a setup error, not a compile error (see create_infobase / " //$NON-NLS-1$
            + "set_infobase_credentials). If a jobId is returned, poll get_job_status until terminal; " //$NON-NLS-1$
            + "do not repeat the build while it runs. Parameters and examples: " //$NON-NLS-1$
            + "get_tool_guide('build_external_objects')."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .stringProperty(McpKeys.PROJECT_NAME,
                "EDT external-object project name to build (required). Must be a project created with " //$NON-NLS-1$
                    + "create_project projectKind=externalObjects.", true) //$NON-NLS-1$
            .stringProperty(KEY_OBJECT_NAME,
                "Name of a single external data processor/report to build. Omit to build ALL external " //$NON-NLS-1$
                    + "objects of the project.") //$NON-NLS-1$
            .stringProperty(KEY_OUTPUT_DIR,
                AllowedRoots.describe("Directory for the built .epf/.erf files (required); created if missing"), //$NON-NLS-1$
                true)
            .booleanProperty(KEY_RECORD_BUILD_TIME,
                "Optional, default true. When true, the build time is written into each built object's " //$NON-NLS-1$
                    + "Comment property (\"" + STAMP_PREFIX + "<yyyy-MM-dd HH:mm:ss>\") and the .mdo is " //$NON-NLS-1$ //$NON-NLS-2$
                    + "flushed to disk, so the object records when it was last built. Set false to build " //$NON-NLS-1$
                    + "without modifying the object (no Comment change, no .mdo diff); the build time is " //$NON-NLS-1$
                    + "still reported in the response message either way.") //$NON-NLS-1$
            .integerProperty(KEY_WAIT_SECONDS,
                "Per-call wait, default 20, integer 0..45; expiry does not cancel the build", 0, MAX_WAIT_SECONDS) //$NON-NLS-1$
            .build();
    }

    @Override
    public String getOutputSchema()
    {
        return JsonSchemaBuilder.object()
            .booleanProperty(RES_SUCCESS,
                "true only when every requested object was built; false when any object failed or was skipped. " //$NON-NLS-1$
                    + "On a pending answer (status running, jobId) true means only that the build was accepted.", //$NON-NLS-1$
                true)
            .stringProperty(KEY_JOB_ID, "Background build id when the build is pending; poll get_job_status.") //$NON-NLS-1$
            .stringProperty(KEY_STATUS, "Background job state when the build is pending.") //$NON-NLS-1$
            .stringProperty(McpKeys.PROJECT, "Target EDT external-object project name.") //$NON-NLS-1$
            .stringProperty(KEY_OUTPUT_DIR, "Output directory the files were written to, as '<root>/<path>'.") //$NON-NLS-1$
            .integerProperty(KEY_BUILT, "Count of objects built successfully.") //$NON-NLS-1$
            .integerProperty(KEY_FAILED, "Count of objects that failed to build.") //$NON-NLS-1$
            .objectArrayProperty(KEY_RESULTS,
                "Per-object results: {name, success, path (on success), error (on failure), durationMs, " //$NON-NLS-1$
                    + "buildTimeRecorded (Comment stamp committed), stampExportRefused (EDT refused the save " //$NON-NLS-1$
                    + "task of the stamped .mdo), staleOutputDeleted, unverifiedOutput " //$NON-NLS-1$
                    + "(file a failed dump left behind)}.") //$NON-NLS-1$
            .stringArrayProperty(KEY_NOT_BUILT,
                "Requested objects not attempted: skipped after a stop was requested between objects " //$NON-NLS-1$
                    + "(budget expiry), or left unattempted by a fatal failure (see message).") //$NON-NLS-1$
            .enumProperty(KEY_STAMP_EXPORT_STATE,
                "Present when any Comment stamp was committed: how the bounded wait for the stamped .mdo " //$NON-NLS-1$
                    + "export ended. DRAINED - nothing is queued; PENDING or UNOBSERVABLE - the stamp is in the " //$NON-NLS-1$
                    + "model but its write to disk is not confirmed (the message carries a warning).", //$NON-NLS-1$
                "DRAINED", "PENDING", "UNOBSERVABLE") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            .booleanProperty("outsideWorkspace", //$NON-NLS-1$
                "Present and true when outputDir is outside the EDT workspace (a warning, not a failure).") //$NON-NLS-1$
            .stringProperty(McpKeys.MESSAGE, "Human-readable status message.") //$NON-NLS-1$
            .build();
    }

    @Override
    public ResponseType getResponseType()
    {
        return ResponseType.JSON;
    }

    @Override
    public boolean connectsToInfobase()
    {
        // The background dump Job connects to the infobase to read external objects back
        // (issue #270 — see the class javadoc's Unattended-safety section).
        return true;
    }

    @Override
    public String execute(Map<String, String> params)
    {
        // 1. Cheap argument validation only: nothing is scheduled or touched before it passes.
        Integer waitSeconds = BackgroundJobPolling.readWaitSeconds(params, KEY_WAIT_SECONDS,
            DEFAULT_WAIT_SECONDS, MAX_WAIT_SECONDS);
        if (waitSeconds == null)
        {
            return BackgroundJobPolling.waitSecondsError(KEY_WAIT_SECONDS, params.get(KEY_WAIT_SECONDS),
                DEFAULT_WAIT_SECONDS, MAX_WAIT_SECONDS);
        }
        String argErr = JsonUtils.requireArgument(params, McpKeys.PROJECT_NAME);
        if (argErr == null)
        {
            argErr = JsonUtils.requireArgument(params, KEY_OUTPUT_DIR, ". " + AllowedRoots.advice()); //$NON-NLS-1$
        }
        if (argErr != null)
        {
            return argErr;
        }

        String projectName = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);
        String objectName = normalizeObjectName(JsonUtils.extractStringArgument(params, KEY_OBJECT_NAME));
        String outputDirStr = JsonUtils.extractStringArgument(params, KEY_OUTPUT_DIR);
        boolean recordBuildTime =
            parseRecordBuildTime(JsonUtils.extractStringArgument(params, KEY_RECORD_BUILD_TIME));

        // 2. Normalize the output directory and refuse a path that is a file (read-only checks, pure
        //    java.nio). The directory itself is created by the owner only after it commits.
        OutputDirResolution outputDirResolution = checkOutputDir(outputDirStr);
        if (outputDirResolution.errorJson != null)
        {
            return outputDirResolution.errorJson;
        }
        Path outputDir = outputDirResolution.outputDir;

        // 3. Admission: one owner per project and per (overlapping) output directory, shared with the other
        //    project jobs. A duplicate gets the running owner's identity and starts nothing.
        BackgroundJobAdmission owner = submissions == null
            ? BackgroundJobAdmission.shared(NAME, ACCEPTED, budgetMs, timeoutMessages(budgetMs)) : submissions;
        try
        {
            BackgroundJobAdmission.Submission submission = owner.startProject(projectName, outputDir,
                progress -> runBuild(projectName, objectName, outputDir, recordBuildTime, progress));
            if (!submission.admitted())
            {
                return ToolResult.error("Project '" + projectName + "' or outputDir '" + outputDirStr //$NON-NLS-1$ //$NON-NLS-2$
                    + "' is owned by an active project job. Poll get_job_status with this jobId; " //$NON-NLS-1$
                    + "no second build was started.") //$NON-NLS-1$
                    .put(KEY_JOB_ID, submission.job().getId()).toJson();
            }
            JobSnapshot latest = owner.await(submission.job().getId(), waitSeconds);
            if (latest == null)
            {
                return ToolResult.error("External object build job is no longer available. Inspect outputDir " //$NON-NLS-1$
                    + "and the objects' Comment before building again.").toJson(); //$NON-NLS-1$
            }
            if (latest.getStatus() == BackgroundJobs.Status.DONE)
            {
                return LocationScrubber.scrubAnswer(String.valueOf(latest.getResult()));
            }
            if (latest.getStatus() == BackgroundJobs.Status.FAILED)
            {
                return ToolResult.error(latest.getErrorMessage()).toJson();
            }
            if (latest.getStatus() == BackgroundJobs.Status.CANCELLED)
            {
                return ToolResult.error("External object build was cancelled before EDT handoff. " //$NON-NLS-1$
                    + "Nothing was built, deleted or stamped.") //$NON-NLS-1$
                    .put(KEY_JOB_ID, latest.getId()).toJson();
            }
            // JSON pending branch (update_database precedent): success means accepted, never built.
            return ToolResult.success().put(KEY_JOB_ID, latest.getId())
                .put(KEY_STATUS, latest.getStatus().value())
                .put(McpKeys.MESSAGE, LocationScrubber.scrubAnswer(ACCEPTED + "\n\n" + BackgroundJobRenderer.render(latest))).toJson(); //$NON-NLS-1$
        }
        catch (RejectedExecutionException e)
        {
            return ToolResult.error(String.format(Locale.ROOT, McpConstants.EDT_DID_NOT_START,
                NAME, PlatformFailures.describe(e)) + " " + McpConstants.NOTHING_RAN_RETRY_IS_SAFE //$NON-NLS-1$
                + " Poll existing jobs with get_job_status and retry.").toJson(); //$NON-NLS-1$
        }
        catch (UncheckedIOException e)
        {
            return ToolResult.error("Cannot resolve outputDir '" + outputDirStr //$NON-NLS-1$
                + "'. Check its existing parent directories and permissions: " + PlatformFailures.describe(e)) //$NON-NLS-1$
                .toJson();
        }
    }

    private static TimeoutMessages timeoutMessages(long budgetMs)
    {
        String budget = budgetMs + " ms (including queue and project resolution)"; //$NON-NLS-1$
        return new TimeoutMessages(noRun("the build owner budget of " + budget + " expired before the build"), //$NON-NLS-1$ //$NON-NLS-2$
            "The build owner budget of " + budget //$NON-NLS-1$
                + " expired after commit; a stop between objects is requested and the job reports after the " //$NON-NLS-1$
                + "native build has ended."); //$NON-NLS-1$
    }

    private static String noRun(String detail)
    {
        return String.format(Locale.ROOT, McpConstants.EDT_DID_NOT_START, NAME, detail)
            + " " + McpConstants.NOTHING_RAN_RETRY_IS_SAFE; //$NON-NLS-1$
    }

    /**
     * The background owner: re-resolves everything in the worker, commits immediately before the first
     * filesystem change, then runs the native build and waits for its real end (MODEL section 9).
     */
    private String runBuild(String projectName, String objectName, Path outputDir, boolean recordBuildTime,
        ProgressReporter progress)
    {
        progress.add("Resolving the external-object project, the dumper and the objects to build."); //$NON-NLS-1$
        Preparation prepared;
        try
        {
            prepared = support.prepare(projectName, objectName);
        }
        catch (RuntimeException e)
        {
            // Resolution only read state: nothing was handed to EDT yet.
            Log.error(NAME + ": resolution failed for project " + projectName, e); //$NON-NLS-1$
            return ToolResult.error(noRun(PlatformFailures.describe(e))).toJson();
        }
        if (prepared.errorJson != null)
        {
            return prepared.errorJson;
        }
        if (!AllowedRoots.contains(outputDir))
        {
            return ToolResult.error(noRun(KEY_OUTPUT_DIR + " is no longer inside its Allowed root. " //$NON-NLS-1$
                + AllowedRoots.advice())).toJson();
        }
        if (!progress.tryCommit())
        {
            // The registry already published the cancellation or the pre-commit deadline; this text is unused.
            return ToolResult.error(noRun("the job ended before commit")).toJson(); //$NON-NLS-1$
        }
        try
        {
            Files.createDirectories(outputDir);
        }
        catch (Exception e) // NOSONAR any filesystem failure must surface as an actionable tool error
        {
            return ToolResult.error("Could not prepare outputDir '" + outputDir + "': " //$NON-NLS-1$ //$NON-NLS-2$
                + PlatformFailures.describe(e) + ". Nothing was built.").toJson(); //$NON-NLS-1$
        }
        boolean outsideWorkspace = support.outsideWorkspace(outputDir);
        if (outsideWorkspace)
        {
            Log.warning(NAME + ": outputDir is OUTSIDE the EDT workspace: " + outputDir //$NON-NLS-1$
                + " (trusted-caller-only — see docs/security.md)."); //$NON-NLS-1$
        }
        BuildContext bc = new BuildContext(prepared.project, prepared.bmModel, prepared.dumper, prepared.targets,
            outputDir, outsideWorkspace, recordBuildTime);
        long buildStartMs = System.currentTimeMillis();
        // Build ALL over an empty project: nothing to compile — a clear success with built=0/failed=0
        // (no native job, no infobase needed). A specific objectName that matched nothing already errored.
        if (bc.targets.isEmpty())
        {
            return buildResponse(bc, System.currentTimeMillis() - buildStartMs);
        }
        progress.add("Building " + bc.targets.size() + " external object(s) to " + outputDir + "."); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        return runCommitted(bc, progress, buildStartMs);
    }

    /**
     * Parses the optional {@code recordBuildTime} argument, which defaults to {@code true}: an absent or
     * blank value, or {@code "true"} (case-insensitive), enables build-time Comment stamping; any other
     * value disables it. Keeping the default {@code true} preserves the behaviour shipped in #202 while
     * letting a caller opt out of mutating the object (issue #202 follow-up).
     *
     * @param raw the raw argument value (may be {@code null})
     * @return {@code true} to stamp the build time into each object's Comment, {@code false} to skip it
     */
    static boolean parseRecordBuildTime(String raw)
    {
        return raw == null || raw.trim().isEmpty()
            || JsonUtils.extractBooleanArgument(java.util.Map.of("v", raw), "v", false); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Trims the optional {@code objectName} and collapses a now-empty value to {@code null} so the
     * enumeration falls back to "build all".
     *
     * @param objectName the raw object name (may be {@code null})
     * @return the trimmed name, or {@code null} when absent or blank
     */
    private static String normalizeObjectName(String objectName)
    {
        if (objectName == null)
        {
            return null;
        }
        String trimmed = objectName.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /**
     * Normalizes the output directory string to an absolute path and rejects a path that exists but is a
     * file. Read-only: the directory is created by the owner after it commits, and the outside-workspace
     * warning is logged there too.
     *
     * @param outputDirStr the raw output directory argument
     * @return the resolved directory, or a ready-to-return JSON error
     */
    private static OutputDirResolution checkOutputDir(String outputDirStr)
    {
        try
        {
            Path outputDir = AllowedRoots.resolve(outputDirStr, KEY_OUTPUT_DIR).path();
            if (Files.exists(outputDir) && !Files.isDirectory(outputDir))
            {
                return OutputDirResolution.failure(ToolResult.error("outputDir exists but is not a directory: " //$NON-NLS-1$
                    + outputDirStr).toJson());
            }
            return OutputDirResolution.ok(outputDir);
        }
        catch (Exception e) // NOSONAR any path failure must surface as an actionable tool error
        {
            return OutputDirResolution.failure(ToolResult.error(e.getMessage()).toJson());
        }
    }

    /**
     * Runs the committed build: the auth-dialog activity is marked, the launch update/restructure
     * auto-confirmer armed and the admission slot retained; the native job is scheduled and the owner waits
     * for that job's real END (MODEL section 9, B2). Budget expiry or an owner interrupt only requests a stop
     * between objects. The response is built from what the native job observed, after it ended. When the
     * owner loses track of a native job that already entered, it hands the release to that job's own end, so
     * neither the arm, the activity nor the project/outputDir admission is given up while a dump may run.
     *
     * @param bc the resolved build context
     * @param progress the owner's progress reporter (budget and progress lines)
     * @param buildStartMs when the build started, for the reported duration
     * @return the JSON response
     */
    private String runCommitted(BuildContext bc, ProgressReporter progress, long buildStartMs)
    {
        // Auth-dialog auto-cancel is activity-scoped (#230): the activity is held for the native build, not
        // by the HTTP call, so it covers the build even after the call returned a jobId.
        support.ensureAuthDialogSuppressorInstalled();
        bc.remainingBudget.set(progress::remainingMillis);
        NativeHold hold = new NativeHold(support::disarmLaunchDialogs, support::markActivityEnd,
            progress.retainSlot());
        try
        {
            support.markActivityStart();
            hold.armed(support.armLaunchDialogs());
            try
            {
                NativeRun run = support.start(NAME + ": " + bc.project.getName(), //$NON-NLS-1$
                    monitor -> runNative(bc, monitor), hold::nativeEnded);
                awaitNativeEnd(run, bc, progress);
            }
            catch (InterruptedException e)
            {
                // Rethrown only after the native end (I9): restore the flag, report what was observed.
                Thread.currentThread().interrupt();
            }
            catch (Throwable t) // NOSONAR an Error while observing must still keep the typed facts
            {
                if (bc.revoke())
                {
                    // Entered: the native job may still be dumping; only its own end may release the hold.
                    hold.handOff();
                }
                return unobserved(bc, t);
            }
            return buildResponse(bc, System.currentTimeMillis() - buildStartMs);
        }
        finally
        {
            hold.releaseByOwner();
        }
    }

    private static String budgetExpired(long budgetMs)
    {
        return "the build owner budget of " + (budgetMs / 1000) + " s expired"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Waits for the native build job to END. Neither budget expiry nor an interrupt ends this wait: each
     * only requests a stop between objects once, and the wait goes on. An observed interrupt is restored and
     * rethrown after the native end (I9).
     */
    private void awaitNativeEnd(NativeRun run, BuildContext bc, ProgressReporter progress) throws InterruptedException
    {
        boolean interrupted = false;
        try
        {
            while (true)
            {
                try
                {
                    if (run.awaitEnd(OBSERVE_SLICE_MS))
                    {
                        break;
                    }
                }
                catch (InterruptedException e)
                {
                    interrupted = true;
                }
                if ((interrupted || progress.remainingMillis() <= 0) && bc.markStop(interrupted
                    ? "the build owner was interrupted" : budgetExpired(budgetMs))) //$NON-NLS-1$
                {
                    progress.add("Requested a stop between objects (" + bc.stopReason //$NON-NLS-1$
                        + "); waiting for the object in progress to end."); //$NON-NLS-1$
                    run.requestStop();
                }
            }
        }
        finally
        {
            if (interrupted)
            {
                Thread.currentThread().interrupt();
            }
        }
        if (interrupted)
        {
            throw new InterruptedException("external object build owner interrupted"); //$NON-NLS-1$
        }
    }

    /**
     * The native job's body: the entry gate, then the per-object loop under the application lock. The job
     * monitor carries the owner's stop and is checked only between objects; each dump gets a monitor that
     * stop cannot reach, because EDT's dumper treats a cancelled monitor as "return without writing".
     */
    private void runNative(BuildContext bc, IProgressMonitor monitor)
    {
        if (!bc.enter())
        {
            return;
        }
        IProgressMonitor dumpMonitor = uncancellable(monitor);
        try
        {
            // The dump PREPARES the project's default application, and preparing a server-backed one starts
            // its standalone server. A server another operation has just launched is still STARTING, and EDT
            // starts only a STOPPED one — the start then fails the whole dump with its "can only start server
            // that is stopped" refusal. Settling the state first turns that race into a short wait. The
            // pre-flight and every dump run under the default application's infobase lock, so an explicit
            // standalone_server stop cannot land between them.
            support.underApplicationLock(bc.project, monitor, () -> {
                for (Target target : bc.targets)
                {
                    // A stop requested by the owner (budget expiry or interrupt) is honoured between
                    // objects only; the object in progress always runs to its own end. The budget is read
                    // here too: the owner observes it only once per slice, and a dump started in between
                    // could not be stopped any more.
                    if (monitor.isCanceled() || bc.budgetExpiredAtBoundary(budgetMs))
                    {
                        break;
                    }
                    bc.results.add(dumpOne(bc, target, dumpMonitor));
                }
            });
        }
        catch (Throwable t) // NOSONAR a dump failure must be captured, never crash the Job
        {
            bc.fatal.set(t);
        }
        finally
        {
            awaitStampExport(bc);
        }
    }

    /**
     * After the loop, still inside the native job (so the project/outputDir admission is held): when any
     * stamp was committed, a bounded wait for the project's .mdo export queue, so the job does not report
     * done while its own save is still queued. The outcome is reported as a fact, never retried.
     */
    private void awaitStampExport(BuildContext bc)
    {
        if (!bc.mutationCommitted.get())
        {
            return;
        }
        try
        {
            bc.stampExportState = support.awaitStampExport(bc);
        }
        catch (RuntimeException e)
        {
            Log.warning(NAME + ": could not observe the stamped .mdo export of project " //$NON-NLS-1$
                + bc.project.getName() + ": " + PlatformFailures.describe(e)); //$NON-NLS-1$
            bc.stampExportState = DiskExportState.UNOBSERVABLE;
        }
    }

    /**
     * A view of the job monitor for one dump: progress and task names pass through, cancellation never does.
     * EDT 2026.2 {@code ExternalObjectDumper.dump} checks {@code isCanceled()} at entry and after resolving the
     * infobase and, when cancelled, deletes its temp folder and returns normally without writing the file.
     */
    static IProgressMonitor uncancellable(IProgressMonitor monitor)
    {
        return new ProgressMonitorWrapper(monitor)
        {
            @Override
            public boolean isCanceled()
            {
                return false;
            }

            @Override
            public void setCanceled(boolean value)
            {
                // The owner's stop applies between objects only; it must not reach the object in progress.
            }
        };
    }

    /**
     * Scheduling or observing the native job failed. The caller closed the entry gate first: a body that has
     * not entered never will, so that case is a no-run; an entered body leaves the outcome unknown.
     */
    private static String unobserved(BuildContext bc, Throwable failure)
    {
        if (!bc.isEntered())
        {
            return ToolResult.error(noRun(PlatformFailures.describe(failure))).toJson();
        }
        Log.error(NAME + ": lost track of the native build for project " + bc.project.getName(), failure); //$NON-NLS-1$
        ToolResult result = ToolResult.errorWithUnknownMutationOutcome("Lost track of the external object build: " //$NON-NLS-1$
            + PlatformFailures.describe(failure) + ". Outputs and Comments may still change; the project and " //$NON-NLS-1$
            + "outputDir stay reserved until the native build ends. Inspect outputDir and the objects before " //$NON-NLS-1$
            + "building again."); //$NON-NLS-1$
        return putFacts(result, bc, snapshot(bc), false).toJson();
    }

    /**
     * What the committed build holds until the native job really ends: the launch/restructure arm (released
     * only when the arm reported that it armed something - a headless arm is a no-op, and releasing after it
     * would take one count from a concurrent launch that did arm, #618), the auth-dialog activity and the
     * owner's admission slot (project + outputDir). Released exactly once, in that order, by the owner after it
     * observed the native end or saw that the body never entered, or - once handed off - by the native job's
     * own end.
     */
    static final class NativeHold
    {
        private final Runnable disarm;
        private final Runnable activityEnd;
        private final Runnable slot;
        private final AtomicBoolean released = new AtomicBoolean();
        private volatile boolean armed;
        private volatile boolean handedOff;

        NativeHold(Runnable disarm, Runnable activityEnd, Runnable slot)
        {
            this.disarm = disarm;
            this.activityEnd = activityEnd;
            this.slot = slot;
        }

        /** Records what the arm reported; only an arm that took effect is released. */
        void armed(boolean tookEffect)
        {
            armed = tookEffect;
        }

        /** The owner lost track of an entered native job: from now on only that job's end releases. */
        void handOff()
        {
            handedOff = true;
        }

        /** The owner's release: a no-op once handed off to the native end. */
        void releaseByOwner()
        {
            if (!handedOff)
            {
                release();
            }
        }

        /** The native job ended: nothing it started can still raise a modal or write output. */
        void nativeEnded()
        {
            release();
        }

        private void release()
        {
            if (!released.compareAndSet(false, true))
            {
                return;
            }
            try
            {
                if (armed)
                {
                    disarm.run();
                }
            }
            finally
            {
                try
                {
                    activityEnd.run();
                }
                finally
                {
                    slot.run();
                }
            }
        }
    }

    /**
     * Arms the update, session and restructure matchers for the build.
     *
     * @return what the auto-confirmer reported: {@code true} only when it armed anything
     */
    static boolean armLaunchDialogs()
    {
        return LaunchDialogDefaults.arm(true, true, true);
    }

    /** Releases the arm {@link #armLaunchDialogs()} took: the same three matchers. */
    static void disarmLaunchDialogs()
    {
        LaunchDialogDefaults.disarm(true, true, true);
    }

    /**
     * Dumps a single external object to {@code outputDir}, capturing success or failure as a result map
     * (never throwing - a per-object failure is recorded, not propagated, so a build of ALL objects continues
     * past one bad object). Runs on the native job thread. The facts of what this object changed (stale
     * output deleted, Comment stamp committed, a file a failed dump left behind) are recorded with it.
     *
     * @param bc the build context
     * @param target the external object to dump (BM id + pre-computed file name)
     * @param monitor the dump's progress monitor (never cancelled by the owner's stop)
     * @return a result map for this object
     */
    private Map<String, Object> dumpOne(BuildContext bc, Target target, IProgressMonitor monitor)
    {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put(RES_NAME, target.name);
        long startMs = System.currentTimeMillis();
        Path targetPath = bc.outputDir.resolve(target.fileName);
        try
        {
            // Delete any stale output FIRST: EDT can cache the compiled artifact, so an old .epf/.erf
            // left in place may shadow the fresh build (its old version "hangs there"). Removing it forces
            // a clean write; a deletion failure surfaces as an honest per-object error, not a silent stale
            // file.
            if (Files.deleteIfExists(targetPath))
            {
                result.put(RES_STALE_OUTPUT_DELETED, true);
            }
            // Stamp the build time into the object's Comment (overwrite), then flush the .mdo to disk so
            // the compiled .epf/.erf records when it was built (the maintainer's "version bump"). The
            // mutation runs in a WRITE boundary; the export persists the .mdo OUTSIDE it. Skipped
            // when recordBuildTime=false, so the build leaves the object (and its .mdo) untouched.
            if (bc.recordBuildTime)
            {
                stampAndExport(bc, target, result);
            }
            // Re-resolve the object handle inside a SHORT read transaction, then dump OUTSIDE it (see
            // Support#resolveObject). null = the object was deleted between enumeration and the dump.
            EObject object = support.resolveObject(bc, target);
            if (object == null)
            {
                throw new IllegalStateException("External object '" + target.name //$NON-NLS-1$
                    + "' could not be re-resolved (it may have been deleted)."); //$NON-NLS-1$
            }
            support.dump(bc, object, targetPath, monitor);
            if (!isWrittenOutput(targetPath))
            {
                // EDT's dumper returns normally when it decides not to write (a cancelled monitor, an
                // internal early exit): never report such an object as built.
                throw new IllegalStateException("The dump returned without writing output '" + targetPath //$NON-NLS-1$
                    + "'; the object was not built."); //$NON-NLS-1$
            }
            result.put(RES_SUCCESS, true);
            result.put(RES_PATH, AllowedRoots.displayOr(targetPath, target.fileName));
        }
        catch (Throwable t) // NOSONAR capture per-object failure honestly; never abort the whole build
        {
            if (isNoInfobasePrecondition(t))
            {
                // An environment precondition (no developing infobase application), not a server fault: the
                // answer below already carries the platform's text, so the log gets a warning, not an error.
                Log.warning(NAME + ": cannot build external object '" + target.name //$NON-NLS-1$
                    + "': " + t.getMessage()); //$NON-NLS-1$
            }
            else
            {
                Log.error(NAME + ": failed to build external object '" + target.name + "'", t); //$NON-NLS-1$ //$NON-NLS-2$
            }
            result.put(RES_SUCCESS, false);
            result.put(RES_ERROR,
                (t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName()) + authHint(t));
            if (Files.exists(targetPath))
            {
                // The stale file was deleted first, so this one comes from the failed dump: name it, never as built.
                result.put(RES_UNVERIFIED_OUTPUT, targetPath.toString());
            }
        }
        result.put(RES_DURATION_MS, System.currentTimeMillis() - startMs);
        return result;
    }

    /** Stamps the build time into the object's Comment and exports the .mdo, recording both facts in {@code result}. */
    private void stampAndExport(BuildContext bc, Target target, Map<String, Object> result)
    {
        if (!support.stampBuildTime(bc, target))
        {
            // The object left the model between enumeration and this transaction: nothing was
            // stamped, so no stamp fact is recorded and the object is not dumped.
            throw new IllegalStateException("External object '" + target.name //$NON-NLS-1$
                + "' is no longer in the model (it may have been deleted); it was not stamped or built."); //$NON-NLS-1$
        }
        // The BM transaction found the object and returned successfully. Everything below (export,
        // re-resolve and runtime dump) can fail after this committed model change.
        bc.mutationCommitted.set(true);
        result.put(RES_BUILD_TIME_RECORDED, true);
        if (!support.exportStamp(bc, target))
        {
            // The stamp stays in the model; only its .mdo save was not accepted. Reported, not fatal.
            result.put(RES_STAMP_EXPORT_REFUSED, true);
        }
    }

    /**
     * Whether the failure is EDT's refusal to dump because the project has no developing infobase application:
     * a {@link CoreException} thrown directly by {@code AbstractExternalObjectOperator.getInfobase}. Checked by
     * the top stack frame (class and method name), so it is language-independent and does not match wrappers
     * or other failures.
     *
     * @param t the per-object failure (may be {@code null})
     * @return {@code true} for the no-infobase precondition
     */
    static boolean isNoInfobasePrecondition(Throwable t)
    {
        if (!(t instanceof CoreException))
        {
            return false;
        }
        StackTraceElement[] frames = t.getStackTrace();
        return frames.length > 0
            && "getInfobase".equals(frames[0].getMethodName()) //$NON-NLS-1$
            && frames[0].getClassName().endsWith(".AbstractExternalObjectOperator"); //$NON-NLS-1$
    }

    /** Whether the dump left a regular, non-empty file at the target (a link or an empty file is not output). */
    private static boolean isWrittenOutput(Path targetPath)
    {
        try
        {
            return Files.isRegularFile(targetPath, LinkOption.NOFOLLOW_LINKS) && Files.size(targetPath) > 0;
        }
        catch (IOException e)
        {
            return false;
        }
    }

    /**
     * Builds the JSON response from the per-object results: {@code success} is true only when every
     * object built, with built/failed counts, the results list, the output directory and an honest
     * status message.
     *
     * @param bc the build context
     * @param results the per-object result maps
     * @return the JSON response
     */
    /** Text-channel clients see only this message, not {@code results}, so it carries the first failure's reason. */
    static String failureMessage(List<Map<String, Object>> results, int built, int failed, long elapsedMs)
    {
        String first = results.stream().filter(r -> !Boolean.TRUE.equals(r.get(RES_SUCCESS))).findFirst()
            .map(r -> ". First failure - " + r.get(RES_NAME) + ": " + r.get(RES_ERROR)).orElse("."); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        return "Built " + built + " of " + (built + failed) + " external object(s) in " + elapsedMs //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + " ms; " + failed + " failed" + first; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Builds the terminal JSON response after the native job ended: {@code success} is true only when every
     * requested object built, nothing was skipped and the loop raised nothing. Partial results, written
     * paths and stamp facts are kept on every branch; an error after a committed stamp says so.
     *
     * @param bc the build context
     * @param elapsedMs the build duration
     * @return the JSON response
     */
    private static String buildResponse(BuildContext bc, long elapsedMs)
    {
        List<Map<String, Object>> results = snapshot(bc);
        int built = countBuilt(results);
        int failed = results.size() - built;
        List<String> notBuilt = notBuilt(bc, results);
        Throwable fatal = bc.fatal.get();
        boolean allOk = failed == 0 && notBuilt.isEmpty() && fatal == null;
        if (allOk)
        {
            String message = results.isEmpty()
                ? "The external-object project has no external data processors/reports to build; nothing to build." //$NON-NLS-1$
                : "Built " + built + " external object(s) to " + bc.outputDir + " in " + elapsedMs //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + " ms (built at " + Instant.now() + ")." + stampExportNote(bc, results); //$NON-NLS-1$ //$NON-NLS-2$
            return putFacts(ToolResult.success(), bc, results, true).put(McpKeys.MESSAGE, message).toJson();
        }
        String message;
        if (fatal != null)
        {
            Log.error(NAME + " failed for project " + bc.project.getName(), fatal); //$NON-NLS-1$
            message = "External object build failed: " + fatal.getMessage() + authHint(fatal); //$NON-NLS-1$
            if (!results.isEmpty())
            {
                message += " " + failureMessage(results, built, failed, elapsedMs); //$NON-NLS-1$
            }
        }
        else
        {
            message = failureMessage(results, built, failed, elapsedMs);
        }
        return appendBuildFailures(bc, results, notBuilt, message);
    }

    private static String appendBuildFailures(BuildContext bc, List<Map<String, Object>> results,
        List<String> notBuilt, String message)
    {
        if (!notBuilt.isEmpty())
        {
            if (bc.fatal.get() != null)
            {
                message += " Not attempted after the failure: " + notBuilt + "."; //$NON-NLS-1$ //$NON-NLS-2$
            }
            else
            {
                message += " A stop was requested between objects (" //$NON-NLS-1$
                    + (bc.stopReason != null ? bc.stopReason : "the build was stopped") //$NON-NLS-1$
                    + "); skipped: " + notBuilt + "."; //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        message += stampExportNote(bc, results);
        ToolResult tr = bc.mutationCommitted.get() ? ToolResult.errorAfterMutation(message)
            : ToolResult.error(message);
        return putFacts(tr, bc, results, true).toJson();
    }

    /**
     * A warning when a committed stamp's .mdo is not known to be on disk: EDT refused a save task, or the
     * export queue did not drain (or could not be observed) within the bounded wait. Empty otherwise.
     */
    private static String stampExportNote(BuildContext bc, List<Map<String, Object>> results)
    {
        List<Object> refused = new ArrayList<>();
        for (Map<String, Object> r : results)
        {
            if (Boolean.TRUE.equals(r.get(RES_STAMP_EXPORT_REFUSED)))
            {
                refused.add(r.get(RES_NAME));
            }
        }
        DiskExportState state = bc.stampExportState;
        if (refused.isEmpty() && (state == null || state == DiskExportState.DRAINED))
        {
            return ""; //$NON-NLS-1$
        }
        String why;
        if (!refused.isEmpty())
        {
            why = "EDT refused the .mdo save of " + refused; //$NON-NLS-1$
        }
        else if (state == DiskExportState.PENDING)
        {
            why = "the .mdo export queue did not drain within " + (WriteExportBarrier.DEADLINE_MS / 1000) + " s"; //$NON-NLS-1$ //$NON-NLS-2$
        }
        else
        {
            why = "the .mdo export queue could not be observed"; //$NON-NLS-1$
        }
        return " Warning: the build-time Comment stamp is committed in the model, but its write to disk is not " //$NON-NLS-1$
            + "confirmed (" + why + "). Check the project with list_projects and use resync_to_disk before " //$NON-NLS-1$ //$NON-NLS-2$
            + "committing the working tree."; //$NON-NLS-1$
    }

    /** The per-object results recorded so far, copied under the list's own lock. */
    private static List<Map<String, Object>> snapshot(BuildContext bc)
    {
        synchronized (bc.results)
        {
            return new ArrayList<>(bc.results);
        }
    }

    private static int countBuilt(List<Map<String, Object>> results)
    {
        return (int)results.stream().filter(r -> Boolean.TRUE.equals(r.get(RES_SUCCESS))).count();
    }

    /** The requested objects after the last attempted one: the loop records one result per target, in order. */
    private static List<String> notBuilt(BuildContext bc, List<Map<String, Object>> results)
    {
        List<String> names = new ArrayList<>();
        for (Target target : bc.targets.subList(Math.min(results.size(), bc.targets.size()), bc.targets.size()))
        {
            names.add(target.name);
        }
        return names;
    }

    /**
     * Adds the build facts to a result. {@code notBuilt} is added only when the native job is known to have
     * ended - before that, a skipped-looking object may still be built.
     */
    private static ToolResult putFacts(ToolResult tr, BuildContext bc, List<Map<String, Object>> results,
        boolean nativeEnded)
    {
        int built = countBuilt(results);
        tr.put(McpKeys.PROJECT, bc.project.getName())
            .put(KEY_OUTPUT_DIR, AllowedRoots.displayOr(bc.outputDir, bc.outputDir.getFileName().toString()))
            .put(KEY_BUILT, built)
            .put(KEY_FAILED, results.size() - built)
            .put(KEY_RESULTS, results);
        List<String> skipped = notBuilt(bc, results);
        if (nativeEnded && !skipped.isEmpty())
        {
            tr.put(KEY_NOT_BUILT, skipped);
        }
        if (bc.outsideWorkspace)
        {
            tr.put("outsideWorkspace", true); //$NON-NLS-1$
        }
        DiskExportState exportState = bc.stampExportState;
        if (nativeEnded && exportState != null)
        {
            tr.put(KEY_STAMP_EXPORT_STATE, exportState.name());
        }
        return tr;
    }

    /**
     * Best-effort hint appended to a build-failure message when the failure looks like an infobase
     * connection/authentication problem (the dump compiles against an associated infobase, so a
     * missing/wrong credential surfaces here). Names {@code create_infobase} /
     * {@code set_infobase_credentials} so the caller can fix it. Detection keys off the cause TYPE
     * name (language-independent) plus English message keywords. Empty when unrelated.
     *
     * @param t the failure (may be {@code null})
     * @return the credentials hint, or an empty string
     */
    private static String authHint(Throwable t)
    {
        if (t == null)
        {
            return ""; //$NON-NLS-1$
        }
        String typeName = t.getClass().getSimpleName();
        Throwable cause = t.getCause();
        String causeType = cause != null ? cause.getClass().getSimpleName() : ""; //$NON-NLS-1$
        String message = String.valueOf(t.getMessage()).toLowerCase(Locale.ROOT);
        boolean likelyAuth = typeName.contains("Authentication") //$NON-NLS-1$
            || typeName.contains("Connection") //$NON-NLS-1$
            || causeType.contains("Synchronization") //$NON-NLS-1$
            || causeType.contains("Authentication") //$NON-NLS-1$
            || causeType.contains("Connection") //$NON-NLS-1$
            || message.contains("authenticat") //$NON-NLS-1$
            || message.contains("infobase") //$NON-NLS-1$
            || message.contains("connect"); //$NON-NLS-1$
        if (!likelyAuth)
        {
            return ""; //$NON-NLS-1$
        }
        return " The build needs an associated infobase + a resolvable 1C runtime; set one up with " //$NON-NLS-1$
            + "create_infobase and, if the infobase requires user authentication, " //$NON-NLS-1$
            + "set_infobase_credentials (user/password), then retry."; //$NON-NLS-1$
    }

    /** Outcome of {@link Support#resolveExternalObjectProject}: the resolved project or a JSON error. */
    private static final class ResolvedProject
    {
        final IProject project;
        final IExternalObjectProject externalObjectProject;
        final String errorJson;

        private ResolvedProject(IProject project, IExternalObjectProject externalObjectProject, String errorJson)
        {
            this.project = project;
            this.externalObjectProject = externalObjectProject;
            this.errorJson = errorJson;
        }

        static ResolvedProject ok(IProject project, IExternalObjectProject externalObjectProject)
        {
            return new ResolvedProject(project, externalObjectProject, null);
        }

        static ResolvedProject failure(String errorJson)
        {
            return new ResolvedProject(null, null, errorJson);
        }
    }

    /** Outcome of {@link #checkOutputDir}: the absolute directory, or a JSON error. */
    private static final class OutputDirResolution
    {
        final Path outputDir;
        final String errorJson;

        private OutputDirResolution(Path outputDir, String errorJson)
        {
            this.outputDir = outputDir;
            this.errorJson = errorJson;
        }

        static OutputDirResolution ok(Path outputDir)
        {
            return new OutputDirResolution(outputDir, null);
        }

        static OutputDirResolution failure(String errorJson)
        {
            return new OutputDirResolution(null, errorJson);
        }
    }

    /**
     * A single resolved build target: the BM top-object id (captured inside the BM read boundary so a
     * fresh object handle can be RE-RESOLVED inside a short read transaction on the Job thread) plus its
     * name and {@code .epf}/{@code .erf} file name (both read inside the read boundary).
     *
     * <p>The object is carried as a {@code bmGetId()} rather than a bare {@link MdObject} handle on
     * purpose: a BM-model lookup ({@code tx.getObjectById}) must run inside a transaction, so the Job
     * re-resolves the handle in a short read transaction and then passes it to
     * {@link IExternalObjectDumper#dump} OUTSIDE that transaction (see {@link #dumpOne}). Holding the id
     * and re-resolving it is the codebase canon (see {@code CreateMetadataTool}/{@code
     * ModifyMetadataTool}/{@code TemplateScreenshotHelper}).
     */
    static final class Target
    {
        final long bmId;
        final String fqn;
        final String name;
        final String fileName;

        Target(long bmId, String fqn, String name, String fileName)
        {
            this.bmId = bmId;
            this.fqn = fqn;
            this.name = name;
            this.fileName = fileName;
        }
    }

    /**
     * Outcome of {@link Support#enumerateTargets}: either the targets to build (with the resolved
     * {@link IBmModel}, so the Job can open its own read transaction to re-resolve each object) or a
     * ready-to-return error.
     */
    private static final class EnumerationResult
    {
        final List<Target> targets;
        final IBmModel bmModel;
        final String errorJson;

        private EnumerationResult(List<Target> targets, IBmModel bmModel, String errorJson)
        {
            this.targets = targets;
            this.bmModel = bmModel;
            this.errorJson = errorJson;
        }

        static EnumerationResult ok(List<Target> targets, IBmModel bmModel)
        {
            return new EnumerationResult(targets, bmModel, null);
        }

        static EnumerationResult failure(String errorJson)
        {
            return new EnumerationResult(null, null, errorJson);
        }
    }

    /** Outcome of {@link Support#prepare}: what the owner resolved before commit, or a JSON error. */
    static final class Preparation
    {
        final IProject project;
        final IBmModel bmModel;
        final IExternalObjectDumper dumper;
        final List<Target> targets;
        final String errorJson;

        private Preparation(IProject project, IBmModel bmModel, IExternalObjectDumper dumper, List<Target> targets,
            String errorJson)
        {
            this.project = project;
            this.bmModel = bmModel;
            this.dumper = dumper;
            this.targets = targets;
            this.errorJson = errorJson;
        }

        static Preparation ok(IProject project, IBmModel bmModel, IExternalObjectDumper dumper, List<Target> targets)
        {
            return new Preparation(project, bmModel, dumper, List.copyOf(targets), null);
        }

        static Preparation failure(String errorJson)
        {
            return new Preparation(null, null, null, null, errorJson);
        }
    }

    /**
     * The resolved inputs threaded through the build loop, plus the owner state the native job writes and the
     * owner reads after the native end (MODEL section 9). The project name is derived from {@link #project}:
     * for a resolved workspace project handle {@code IWorkspaceRoot.getProject(name).getName()} equals the
     * passed name.
     */
    static final class BuildContext
    {
        final IProject project;
        final IBmModel bmModel;
        final IExternalObjectDumper dumper;
        final List<Target> targets;
        final Path outputDir;
        final boolean outsideWorkspace;
        final boolean recordBuildTime;
        /** One timestamp per build run: every object stamped in this build shares it. */
        final String buildStamp = STAMP_PREFIX + LocalDateTime.now().format(STAMP_FMT);
        /** Written by the dump Job after a stamp transaction returns; read by every error exit. */
        final AtomicBoolean mutationCommitted = new AtomicBoolean();
        /** One result per attempted object, in target order. */
        final List<Map<String, Object>> results = Collections.synchronizedList(new ArrayList<>());
        /** A failure of the loop itself (application lock, server pre-flight), not of one object. */
        final AtomicReference<Throwable> fatal = new AtomicReference<>();
        /** Why a stop between objects was requested (by the owner or at an object boundary), or {@code null}. */
        volatile String stopReason;
        /** The owner's remaining budget, read by the native loop at each object boundary. */
        final AtomicReference<LongSupplier> remainingBudget = new AtomicReference<>(() -> Long.MAX_VALUE);
        /** How the wait for the stamped .mdo export ended; {@code null} when nothing was stamped. */
        volatile DiskExportState stampExportState;
        private boolean entered;
        private boolean revoked;

        BuildContext(IProject project, IBmModel bmModel, IExternalObjectDumper dumper, List<Target> targets,
            Path outputDir, boolean outsideWorkspace, boolean recordBuildTime)
        {
            this.project = project;
            this.bmModel = bmModel;
            this.dumper = dumper;
            this.targets = targets;
            this.outputDir = outputDir;
            this.outsideWorkspace = outsideWorkspace;
            this.recordBuildTime = recordBuildTime;
        }

        /** Records the first stop reason; {@code true} only for the call that recorded it. */
        synchronized boolean markStop(String reason)
        {
            if (stopReason != null)
            {
                return false;
            }
            stopReason = reason;
            return true;
        }

        /** At an object boundary: whether the owner budget has run out (then the stop reason is recorded). */
        boolean budgetExpiredAtBoundary(long budgetMs)
        {
            if (remainingBudget.get().getAsLong() > 0)
            {
                return false;
            }
            markStop(budgetExpired(budgetMs));
            return true;
        }

        /** The native body's gate: false once the owner revoked, so a late body changes nothing. */
        synchronized boolean enter()
        {
            if (revoked)
            {
                return false;
            }
            entered = true;
            return true;
        }

        /** Whether the native body passed its gate. */
        synchronized boolean isEntered()
        {
            return entered;
        }

        /** Closes the gate and reports whether the native body had already entered. */
        synchronized boolean revoke()
        {
            revoked = true;
            return entered;
        }
    }

    /** A scheduled native build: a bounded wait for its end, and a cooperative stop between objects. */
    interface NativeRun
    {
        /**
         * Waits up to {@code timeoutMs} for the native job to end.
         *
         * @return whether it has ended
         * @throws InterruptedException when the waiting thread is interrupted
         */
        boolean awaitEnd(long timeoutMs) throws InterruptedException;

        /**
         * Asks the native job to stop before its next object; the object in progress runs to its end (its
         * dump gets a monitor this stop cannot reach).
         */
        void requestStop();
    }

    /** The EDT/platform boundary of the owner. Re-resolved in the worker, never carried from the request. */
    static class Support
    {
        /** Resolution before commit: building state, project kind, dumper and the BM enumeration. */
        Preparation prepare(String projectName, String objectName)
        {
            // Refuse only the transient BUILDING state; a missing/closed project falls through to the
            // value-naming "Project not found" below (same idiom as update_database). A project this server
            // just switched still holds the previous branch's model (#922).
            String building = ProjectStateChecker.strictWriteErrorOrNull(projectName);
            if (building != null)
            {
                return Preparation.failure(ToolResult.error(building).toJson());
            }
            ResolvedProject resolved = resolveExternalObjectProject(projectName);
            if (resolved.errorJson != null)
            {
                return Preparation.failure(resolved.errorJson);
            }
            // The dumper (1C runtime gate): a null sentinel means the dump service/runtime is not resolvable.
            IExternalObjectDumper dumper = ExternalObjectDumpSupport.resolveDumper();
            if (dumper == null)
            {
                return Preparation.failure(ToolResult.error("External object dumper is not available: the EDT " //$NON-NLS-1$
                    + "platform-services plugin or a 1C runtime is not registered. Ensure a 1C runtime is " //$NON-NLS-1$
                    + "installed and an infobase is associated (create_infobase), then retry.").toJson()); //$NON-NLS-1$
            }
            EnumerationResult enumeration = enumerateTargets(resolved, objectName);
            if (enumeration.errorJson != null)
            {
                return Preparation.failure(enumeration.errorJson);
            }
            return Preparation.ok(resolved.project, enumeration.bmModel, dumper, enumeration.targets);
        }

        boolean outsideWorkspace(Path outputDir)
        {
            return WorkspacePaths.isOutsideWorkspace(outputDir);
        }

        void ensureAuthDialogSuppressorInstalled()
        {
            InfobaseAuthDialogSuppressor.ensureInstalled();
        }

        void markActivityStart()
        {
            InfobaseAuthDialogSuppressor.markActivityStart();
        }

        void markActivityEnd()
        {
            InfobaseAuthDialogSuppressor.markActivityEnd();
        }

        boolean armLaunchDialogs()
        {
            return BuildExternalObjectsTool.armLaunchDialogs();
        }

        void disarmLaunchDialogs()
        {
            BuildExternalObjectsTool.disarmLaunchDialogs();
        }

        /**
         * Schedules the native build as a non-user Eclipse {@link Job}; {@code onEnd} runs from the job's
         * done-listener, so it fires on the job's real end even when the owner no longer observes it.
         */
        NativeRun start(String name, Consumer<IProgressMonitor> body, Runnable onEnd)
        {
            Job job = new Job(name)
            {
                @Override
                protected IStatus run(IProgressMonitor monitor)
                {
                    body.accept(monitor);
                    return Status.OK_STATUS;
                }
            };
            job.setUser(false);
            job.addJobChangeListener(new JobChangeAdapter()
            {
                @Override
                public void done(IJobChangeEvent event)
                {
                    onEnd.run();
                }
            });
            McpJobs.schedule(job);
            return new NativeRun()
            {
                @Override
                public boolean awaitEnd(long timeoutMs) throws InterruptedException
                {
                    job.join(timeoutMs, new NullProgressMonitor());
                    return job.getState() == Job.NONE;
                }

                @Override
                public void requestStop()
                {
                    job.cancel();
                }
            };
        }

        void underApplicationLock(IProject project, IProgressMonitor monitor, Runnable loop)
        {
            StandaloneServerStateRecovery.ensureDefaultApplicationStartableThen(
                ExternalObjectDumpSupport.infobaseProject(project), APPLICATION_LOCK_TIMEOUT_MS, monitor,
                "Nothing was built.", loop); //$NON-NLS-1$
        }

        /**
         * Overwrites the object's Comment with the run's build stamp inside a BM write boundary.
         *
         * @return {@code true} only when the transaction found the object and set its Comment
         */
        boolean stampBuildTime(BuildContext bc, Target target)
        {
            return Boolean.TRUE.equals(BmTransactions.write(bc.bmModel, "BuildExternalObjects.stampBuildTime", //$NON-NLS-1$
                (tx, pm) -> {
                    Object mo = tx.getObjectById(target.bmId);
                    if (!(mo instanceof MdObject))
                    {
                        return Boolean.FALSE;
                    }
                    ((MdObject)mo).setComment(bc.buildStamp);
                    return Boolean.TRUE;
                }));
        }

        /**
         * Submits the stamped .mdo to EDT's asynchronous save, outside the write boundary.
         *
         * @return whether EDT accepted the save task
         */
        boolean exportStamp(BuildContext bc, Target target)
        {
            return BmTransactions.forceExportToDisk(bc.project, target.fqn);
        }

        /** The bounded wait for the project's .mdo export queue after the stamps were submitted. */
        DiskExportState awaitStampExport(BuildContext bc)
        {
            return BuildUtils.waitForDiskExport(bc.project, WriteExportBarrier.DEADLINE_MS);
        }

        /**
         * Re-resolves the object handle from its captured BM id inside a SHORT read transaction that does
         * nothing else; the caller hands it to the dumper OUTSIDE that transaction. The dump is NOT a passive
         * model read: the platform impl resolves the infobase, runs {@code IApplicationManager.prepare(...)}
         * and launches a thick client - a long external operation that can itself open transactions on this
         * model, so holding a read lock across it would block writers and risk self-deadlock. EDT's own
         * {@code ExternalObjectDumpSupport$DumpJob.run()} calls {@code dumper.dump(...)} with no surrounding
         * BM transaction, as {@code update_database} runs {@code appManager.update(...)}.
         */
        EObject resolveObject(BuildContext bc, Target target)
        {
            return BmTransactions.read(bc.bmModel, "BuildExternalObjects.resolve", //$NON-NLS-1$
                (tx, pm) -> (EObject)tx.getObjectById(target.bmId));
        }

        void dump(BuildContext bc, EObject object, Path targetPath, IProgressMonitor monitor) throws Exception
        {
            bc.dumper.dump(bc.project, object, targetPath, monitor);
        }

        /**
         * Resolves {@code projectName} to an open {@link IExternalObjectProject}: not-found / closed /
         * service-unavailable / wrong-kind each yield a ready-to-return JSON error naming the bad value
         * and the fix.
         *
         * @param projectName the project name argument
         * @return the resolved project, or a ready-to-return JSON error
         */
        private static ResolvedProject resolveExternalObjectProject(String projectName)
        {
            ProjectContext ctx = ProjectContext.of(projectName);
            if (!ctx.exists())
            {
                return ResolvedProject.failure(ToolResult.error(ProjectContext.notFoundMessage(projectName)).toJson());
            }
            if (!ctx.isOpen())
            {
                return ResolvedProject.failure(ToolResult.error("Project is closed: " + projectName //$NON-NLS-1$
                    + ". Open it in EDT before building its external objects.").toJson()); //$NON-NLS-1$
            }
            IProject project = ctx.project();

            IV8ProjectManager v8ProjectManager = EdtAccess.projects().getV8ProjectManager();
            if (v8ProjectManager == null)
            {
                return ResolvedProject.failure(ToolResult.error(
                    "IV8ProjectManager service not available. The EDT platform may not be ready.").toJson()); //$NON-NLS-1$
            }
            IV8Project v8project = v8ProjectManager.getProject(project);
            if (!(v8project instanceof IExternalObjectProject))
            {
                return ResolvedProject.failure(ToolResult.error("Project '" + projectName //$NON-NLS-1$
                    + "' is not an external-object project (external data processors/reports). " //$NON-NLS-1$
                    + "build_external_objects requires a project created with create_project " //$NON-NLS-1$
                    + "projectKind=externalObjects.").toJson()); //$NON-NLS-1$
            }
            return ResolvedProject.ok(project, (IExternalObjectProject)v8project);
        }

        /**
         * Enumerates the external objects to build inside a BM read boundary (the model is read only
         * there). When {@code objectName} is given, exactly that object is selected (a not-found error
         * naming the value otherwise, including when the project is empty). When {@code objectName} is
         * {@code null} (build ALL), every external object is selected; an empty project is NOT an error
         * here — it yields an empty target list so the build reports a clear "nothing to build" success
         * (built=0/failed=0) rather than failing, matching the headless build-all contract.
         *
         * @param resolved the resolved external-object project
         * @param objectName the single object name to build, or {@code null} for all
         * @return the resolved targets (possibly empty for build-all), or a ready-to-return JSON error
         */
        private static EnumerationResult enumerateTargets(ResolvedProject resolved, String objectName)
        {
            IBmModelManager bmModelManager = EdtAccess.projects().getBmModelManager();
            if (bmModelManager == null)
            {
                return EnumerationResult.failure(ToolResult.error("IBmModelManager not available").toJson()); //$NON-NLS-1$
            }
            IBmModel bmModel = BmModelResolver.resolve(resolved.project, bmModelManager).getModel();
            if (bmModel == null)
            {
                return EnumerationResult.failure(ToolResult.error(
                    "BM model not available for project: " + resolved.project.getName()).toJson()); //$NON-NLS-1$
            }

            // Read EVERY model property (name, .epf/.erf extension -> file name) INSIDE the read boundary
            // and carry it on a detached Target record. Each external object's BM id (bmGetId()) is also
            // captured here so the Job can RE-RESOLVE a fresh object handle inside a short read transaction
            // (a BM-model lookup must run in a transaction) before handing it to dump() — see dumpOne.
            return BmTransactions.read(bmModel, "BuildExternalObjects.enumerate", (tx, pm) -> //$NON-NLS-1$
            {
                Collection<MdObject> all = resolved.externalObjectProject.getExternalObjects();
                if (all == null || all.isEmpty())
                {
                    return enumerateEmpty(objectName, bmModel);
                }
                return matchTargets(all, objectName, bmModel);
            });
        }

        /**
         * Handles the empty-project branch of {@link Support#enumerateTargets}: build-all over a project with no
         * external objects is not an error (an empty target list yields a clear "nothing to build" success),
         * but a SPECIFIC requested object that the empty project cannot contain is a value-naming not-found.
         *
         * @param objectName the single object name requested, or {@code null} for build-all
         * @param bmModel the resolved BM model (carried on the success result)
         * @return an empty-targets success for build-all, or a ready-to-return not-found error
         */
        private static EnumerationResult enumerateEmpty(String objectName, IBmModel bmModel)
        {
            if (objectName == null)
            {
                // Build ALL of an empty project: not an error — an empty target list yields a
                // clear "nothing to build" success (built=0/failed=0) in runBuild.
                return EnumerationResult.ok(new ArrayList<>(), bmModel);
            }
            // A SPECIFIC object was requested but the project has none: a value-naming not-found.
            return EnumerationResult.failure(ToolResult.error("External object not found: '" //$NON-NLS-1$
                + objectName + "'. The external-object project has no external data " //$NON-NLS-1$
                + "processors/reports.").toJson()); //$NON-NLS-1$
        }

        /**
         * Walks the project's external objects (inside the BM read boundary opened by
         * {@link Support#enumerateTargets}) and selects the build targets: when {@code objectName} is {@code null}
         * every object is selected, otherwise only the one whose name matches. Each selected object's name,
         * BM id, FQN and {@code .epf}/{@code .erf} file name are captured on a detached {@link Target}. When a
         * specific {@code objectName} matched nothing, a value-naming not-found error (listing the available
         * names) is returned instead.
         *
         * @param all the project's external objects (non-empty)
         * @param objectName the single object name to match, or {@code null} for all
         * @param bmModel the resolved BM model (carried on the success result)
         * @return the matched targets, or a ready-to-return not-found error
         */
        private static EnumerationResult matchTargets(Collection<MdObject> all, String objectName, IBmModel bmModel)
        {
            List<Target> matched = new ArrayList<>();
            List<String> available = new ArrayList<>();
            for (MdObject object : all)
            {
                String name = object.getName();
                available.add(name);
                if (objectName == null || objectName.equals(name))
                {
                    // Resolve name + extension (.epf for a data processor, .erf for a report) here, in
                    // the read boundary, so the file name is fully decided before the Job runs. Capture
                    // the BM id so the Job can re-resolve the object inside its own read transaction.
                    String fileName = ExternalObjectDumpSupport.outputFileName(name,
                        ExternalObjectDumpSupport.extensionForObject(object));
                    matched.add(new Target(((IBmObject)object).bmGetId(),
                        ((IBmObject)object).bmGetFqn(), name, fileName));
                }
            }
            if (matched.isEmpty())
            {
                // Reachable only with a specific objectName that matched nothing (build-all over a
                // non-empty project always matches >=1).
                return EnumerationResult.failure(ToolResult.error("External object not found: '" //$NON-NLS-1$
                    + objectName + "'. Available external objects: " + available + ".").toJson()); //$NON-NLS-1$ //$NON-NLS-2$
            }
            return EnumerationResult.ok(matched, bmModel);
        }
    }
}
