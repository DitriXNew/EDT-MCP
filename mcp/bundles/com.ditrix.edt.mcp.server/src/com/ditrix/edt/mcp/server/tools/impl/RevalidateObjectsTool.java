/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IncrementalProjectBuilder;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;

import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com.ditrix.edt.mcp.server.host.Log;
import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.derived.IDerivedDataManager;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.core.platform.IDerivedDataManagerProvider;
import com._1c.g5.v8.dt.core.platform.IDtProject;
import com._1c.g5.v8.dt.core.platform.IDtProjectManager;
import com.ditrix.edt.mcp.server.utils.BmModelResolver;
import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonArrayArguments;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.utils.BackgroundJobPolling;
import com.ditrix.edt.mcp.server.utils.BackgroundJobRenderer;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.ProgressReporter;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.BoundedJob;
import com.ditrix.edt.mcp.server.utils.BuildUtils;
import com.ditrix.edt.mcp.server.utils.CheckPermits;
import com.ditrix.edt.mcp.server.utils.FrontMatter;
import com.ditrix.edt.mcp.server.utils.MarkdownUtils;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.utils.ProjectRevalidationJobs;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker;
import com.ditrix.edt.mcp.server.utils.SkippedChecks;
import com.e1c.g5.dt.core.api.dependencies.IDependenciesManager;
import com.e1c.g5.v8.dt.check.ICheckScheduler;

/**
 * Tool to revalidate EDT project or specific objects by their FQN.
 * This performs:
 * 1. Refresh project from disk (to detect external changes)
 * 2. Find objects by FQN
 * 3. Schedule validation for those objects
 * 4. Wait for validation to complete
 * <p>
 * Outcome follows observed entry, settlement and current target build state, never the owner's commit flag:
 * <table>
 * <caption>Observed platform state and retry policy</caption>
 * <tr><th>Platform work entered</th><th>Settlement observed</th><th>Outcome</th></tr>
 * <tr><td>No</td><td>No</td><td>Domain refusal or EDT_DID_NOT_START, with NOTHING_RAN_RETRY_IS_SAFE</td></tr>
 * <tr><td>Yes</td><td>No</td><td>Mutation outcome unknown; retain actual observations</td></tr>
 * <tr><td>Yes</td><td>Yes</td><td>Observed success or domain refusal</td></tr>
 * </table>
 * Entry is recorded immediately before the first handoff to EDT ({@code refreshLocal}); opening the build
 * watch only observes. Entry and abandonment share one gate: work cannot enter after a no-run result.
 * Settlement requires the validated DD probe, stable watch snapshots and final empty build queue.
 * Publish it at the stable confirmation, before handling later exit signals. The latest observed target
 * FAILED/SUCCEEDED event determines the project build state, independently of Job identity; foreign or
 * unattributed events do not change it. Once published, settlement survives a later exit or close failure.
 */
public class RevalidateObjectsTool implements IMcpTool
{
    private static final String WAIT_SECONDS = "waitSeconds"; //$NON-NLS-1$
    private static final String JOB_ID = "jobId"; //$NON-NLS-1$
    private static final String STATUS = "status"; //$NON-NLS-1$

    public static final String NAME = "revalidate_objects"; //$NON-NLS-1$

    /** Input param: list of object FQNs to revalidate (empty = full project). */
    private static final String KEY_OBJECTS = "objects"; //$NON-NLS-1$

    /** Result {@code mode} value: a targeted object-list revalidation (vs. full project). */
    private static final String MODE_OBJECTS = "objects"; //$NON-NLS-1$

    /** Result key, present when EDT skips its checks: {@code skipped} or {@code namedObjectsOnly}. */
    private static final String KEY_CHECKS = "checks"; //$NON-NLS-1$

    private static final String CHECKS_SKIPPED = "skipped"; //$NON-NLS-1$

    private static final int DEFAULT_WAIT_SECONDS = 20;
    private static final int MAX_WAIT_SECONDS = 45;
    private final ProjectRevalidationJobs submissions;
    private final Support support;

    public RevalidateObjectsTool()
    {
        this(null, new Support());
    }

    RevalidateObjectsTool(ProjectRevalidationJobs submissions, Support support)
    {
        this.submissions = submissions;
        this.support = support;
    }

    @Override
    public String getName()
    {
        return NAME;
    }
    
    @Override
    public String getDescription()
    {
        return "Revalidate a project or a named list of objects, picking up .mdo edits made outside EDT. " //$NON-NLS-1$
            + "Targeted, lightweight alternative to clean_project - no full rebuild, nothing discarded. " //$NON-NLS-1$
            + "Returns a jobId when not finished within waitSeconds; poll get_job_status."; //$NON-NLS-1$
    }
    
    @Override
    public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .stringProperty(McpKeys.PROJECT_NAME, "EDT project name (required)", true) //$NON-NLS-1$
            .stringArrayProperty(KEY_OBJECTS, "FQNs to revalidate (e.g. ['Document.SalesOrder']). Russian type names supported (e.g. 'Документ.ПродажаТоваров'). Empty array = full project revalidation") //$NON-NLS-1$
            .integerProperty(WAIT_SECONDS,
                "Per-call wait, default 20, integer 0..45; expiry does not cancel revalidation", 0, MAX_WAIT_SECONDS) //$NON-NLS-1$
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
        String projectName = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);
        if (projectName == null || projectName.isBlank())
        {
            return ToolResult.error("projectName is required. Use list_projects to select a project.").toJson(); //$NON-NLS-1$
        }
        List<String> objects = JsonArrayArguments.extractArrayArgument(params, KEY_OBJECTS);
        List<String> requested = objects == null ? List.of() : List.copyOf(objects);
        ProjectRevalidationJobs owner = submissions == null ? ProjectRevalidationJobs.shared() : submissions;
        try
        {
            ProjectRevalidationJobs.Submission submission = owner.start(projectName,
                progress -> runRevalidation(projectName, requested, progress));
            if (!submission.admitted())
            {
                return ToolResult.error("Project '" + projectName + "' already has an active project job. " //$NON-NLS-1$ //$NON-NLS-2$
                    + "Poll get_job_status with this jobId; no second revalidation was started.") //$NON-NLS-1$
                    .put(JOB_ID, submission.job().getId()).toJson();
            }
            JobSnapshot latest = owner.await(submission.job().getId(), waitSeconds);
            if (latest == null)
            {
                return ToolResult.error("Revalidation job is no longer available. Check get_project_errors " //$NON-NLS-1$
                    + "before retrying revalidate_objects.").toJson(); //$NON-NLS-1$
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
                return ToolResult.error("Revalidation was cancelled before EDT handoff. " //$NON-NLS-1$
                    + "No validation was submitted; retry revalidate_objects if needed.") //$NON-NLS-1$
                    .put(JOB_ID, latest.getId()).toJson();
            }
            // Keep both successful branches Markdown; the job identity is round-trippable front matter.
            return FrontMatter.create().put("tool", NAME).put(STATUS, "running") //$NON-NLS-1$ //$NON-NLS-2$
                .put(JOB_ID, latest.getId()).wrapContent(
                    "Poll get_job_status with this jobId. Revalidation continues independently of this call.\n\n" //$NON-NLS-1$
                        + BackgroundJobRenderer.render(latest));
        }
        catch (RejectedExecutionException e)
        {
            return ToolResult.error(String.format(Locale.ROOT, McpConstants.EDT_DID_NOT_START,
                NAME, PlatformFailures.describe(e)) + " " + McpConstants.NOTHING_RAN_RETRY_IS_SAFE //$NON-NLS-1$
                + " Poll existing jobs with get_job_status and retry.").toJson(); //$NON-NLS-1$
        }
    }

    /**
     * Revalidates specific objects in a project or full project.
     * 
     * @param projectName name of the project
     * @param objectFqns list of object FQNs to revalidate (empty for full project)
     * @return MARKDOWN summary on success, or a {@link ToolResult#error} JSON payload
     *     on failure (the server delivers the latter as a structured tool error)
     */
    public static String revalidateObjects(String projectName, List<String> objectFqns)
    {
        Map<String, String> params = new java.util.HashMap<>();
        params.put(McpKeys.PROJECT_NAME, projectName);
        if (objectFqns != null)
        {
            params.put(KEY_OBJECTS, GsonProvider.toJson(objectFqns));
        }
        return new RevalidateObjectsTool().execute(params);
    }

    private String runRevalidation(String projectName, List<String> objectFqns, ProgressReporter progress)
    {
        PlatformState state = new PlatformState();
        try
        {
            progress.add("Resolving project '" + projectName + "'."); //$NON-NLS-1$ //$NON-NLS-2$
            ProjectResolution resolution = projectOrRefusal(projectName);
            if (resolution.refusal() != null)
            {
                return resolution.refusal();
            }
            IProject project = resolution.project();
            if (!progress.tryCommit())
            {
                return state.finish(projectName, null, progress.remainingMillis() <= 0);
            }
            IProgressMonitor monitor = ProjectRevalidationJobs.deadlineMonitor(progress);
            try
            {
                checkBudget(monitor);
                // Even service acquisition, BM read entry, job-manager locks and watch close can block
                // without polling a monitor. The platform job retains admission after a bounded timeout.
                Runnable completion = progress.retainSlot();
                BoundedJob.Result bounded = support.runBounded("Revalidate " + projectName, //$NON-NLS-1$
                    progress.remainingMillis(), ignored -> {
                        try
                        {
                            if (!monitor.isCanceled())
                            {
                                runCommitted(projectName, project, objectFqns, progress, monitor, state);
                            }
                        }
                        finally
                        {
                            state.interrupted = Thread.currentThread().isInterrupted();
                        }
                    }, () -> state.revoke(monitor), completion);
                if (bounded.getOutcome() == BoundedJob.Outcome.COMPLETED && state.interrupted)
                {
                    Thread.currentThread().interrupt();
                }
                // Every bounded outcome uses the same observed state, including NOT_RUN and interruption.
                return state.finish(projectName, bounded.getFailure(),
                    bounded.getOutcome() == BoundedJob.Outcome.TIMED_OUT || progress.remainingMillis() <= 0);
            }
            finally
            {
                // Atomically close entry before a retained NOT_RUN job can start after the owner returns.
                state.revoke(monitor);
            }
        }
        catch (Exception e)
        {
            PlatformFailures.restoreInterrupt(e);
            return state.finish(projectName, e, progress.remainingMillis() <= 0);
        }
    }

    /** The resolved project, or the domain refusal as an error result. */
    private record ProjectResolution(IProject project, String refusal) { }

    /** Resolves the project; a domain refusal becomes a retry-safe error result. */
    private ProjectResolution projectOrRefusal(String projectName)
    {
        try
        {
            return new ProjectResolution(support.resolveProject(projectName), null);
        }
        catch (IllegalArgumentException refusal)
        {
            // A domain refusal names its own recovery; nothing reached EDT.
            return new ProjectResolution(null,
                ToolResult.error(refusal.getMessage() + " " + McpConstants.NOTHING_RAN_RETRY_IS_SAFE) //$NON-NLS-1$
                    .toJson());
        }
    }

    private void runCommitted(String projectName, IProject project, List<String> objectFqns,
        ProgressReporter progress, IProgressMonitor monitor, PlatformState state)
    {
        try
        {
            // Open inside the bounded job, before refresh: neither watch acquisition nor close can
            // hold the owner forever, and builds finishing during the operation leave evidence.
            try (BuildUtils.BuildWatch watch = support.watchBuild(project))
            {
                progress.add("Refreshing project from disk."); //$NON-NLS-1$
                if (!state.tryEnter(monitor))
                {
                    // Only observation happened: the owner has already reported a retry-safe no-run.
                    return;
                }
                // A refusal after refresh still needs settlement; never discard either error.
                state.operation = refreshAndRevalidate(projectName, project, objectFqns, progress, monitor, state);
                awaitValidation(projectName, project, progress, monitor, watch, state);
            }
        }
        catch (Exception e)
        {
            PlatformFailures.restoreInterrupt(e);
            // A close failure cannot erase settlement already observed inside the watch.
            state.failure.set(e);
        }
    }

    /** Refreshes the project, then builds it or validates the objects; the summary or the failure result. */
    private String refreshAndRevalidate(String projectName, IProject project, List<String> objectFqns,
        ProgressReporter progress, IProgressMonitor monitor, PlatformState state)
    {
        try
        {
            project.refreshLocal(IResource.DEPTH_INFINITE, monitor);
            checkBudget(monitor);
            if (objectFqns.isEmpty())
            {
                progress.add("Running the incremental project build."); //$NON-NLS-1$
                project.build(IncrementalProjectBuilder.INCREMENTAL_BUILD, monitor);
                checkBudget(monitor);
                FrontMatter fm = FrontMatter.create()
                    .put("tool", NAME) //$NON-NLS-1$
                    .put(STATUS, "success") //$NON-NLS-1$
                    .put("project", projectName) //$NON-NLS-1$
                    .put("mode", "full"); //$NON-NLS-1$ //$NON-NLS-2$
                String projectLine = "- Project: " + projectName + "\n"; //$NON-NLS-1$ //$NON-NLS-2$
                SkippedChecks skipped = support.skippedChecks(project);
                // Checking a whole project in spite of the setting is the massive run the user switched off.
                return skipped.any()
                    ? fm.put(KEY_CHECKS, CHECKS_SKIPPED).wrapContent("# Project refreshed and built, not re-checked\n\n" //$NON-NLS-1$
                        + projectLine + "\n" + skipped.nothingCheckedNote() + "\n") //$NON-NLS-1$ //$NON-NLS-2$
                    : fm.wrapContent("# Full project revalidation completed\n\n" + projectLine); //$NON-NLS-1$
            }
            SkippedChecks skipped = support.skippedChecks(project);
            if (skipped.any())
            {
                // The skipped check of a file this refresh found would cancel a permitted one that ran before it.
                progress.add("Waiting for EDT to load the refreshed files."); //$NON-NLS-1$
                awaitLoadedFiles(project, progress, monitor);
            }
            progress.add("Resolving and scheduling targeted validation."); //$NON-NLS-1$
            return revalidateSpecificObjects(project, objectFqns, skipped, monitor, state);
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            return revalidationFailure(projectName, e);
        }
        catch (Exception e)
        {
            PlatformFailures.restoreInterrupt(e);
            return revalidationFailure(projectName, e);
        }
    }

    /** Waits until EDT has processed the refresh; what stops it early is judged by {@link #awaitValidation}. */
    private void awaitLoadedFiles(IProject project, ProgressReporter progress, IProgressMonitor monitor)
        throws InterruptedException
    {
        while (progress.remainingMillis() > 0)
        {
            checkBudget(monitor);
            BuildUtils.BuildWait build = support.awaitBuild(project, Math.min(1000L, progress.remainingMillis()));
            BuildUtils.Validation validation = support.validation(project);
            if (build == BuildUtils.BuildWait.DRAINED && validation == BuildUtils.Validation.VALIDATED
                || build == BuildUtils.BuildWait.INTERRUPTED || validation == BuildUtils.Validation.UNKNOWN)
            {
                return;
            }
            support.pause();
        }
    }

    /** Immutable observations cross the bounded-wait boundary; never read a live lookup collection. */
    private record SettlementObservation(BuildUtils.BuildWait build, BuildUtils.Validation validation,
        boolean buildFailed) { }

    private static final class PlatformState
    {
        private boolean enteredPlatformWork;
        private boolean settled;
        private boolean revoked;
        private String settledResult;
        final AtomicReference<Throwable> failure = new AtomicReference<>();
        final AtomicReference<SettlementObservation> observation =
            new AtomicReference<>(new SettlementObservation(null, null, false));
        volatile String operation;
        /** Composes the answer from what EDT did, once settled; {@code null} when {@link #operation} is the answer. */
        final AtomicReference<Supplier<String>> settledAnswer = new AtomicReference<>();
        boolean interrupted;

        synchronized boolean tryEnter(IProgressMonitor monitor)
        {
            if (revoked || monitor.isCanceled())
            {
                return false;
            }
            enteredPlatformWork = true;
            return true;
        }

        synchronized void revoke(IProgressMonitor monitor)
        {
            revoked = true;
            monitor.setCanceled(true);
        }

        String answer()
        {
            Supplier<String> composed = settledAnswer.get();
            return composed == null ? operation : composed.get();
        }

        synchronized void observeSettled(String result)
        {
            if (!revoked)
            {
                settledResult = result;
                settled = true;
            }
        }

        synchronized String finish(String projectName, Throwable cause, boolean expired)
        {
            revoked = true;
            Throwable reported = cause == null ? failure.get() : cause;
            if (!enteredPlatformWork)
            {
                String detail = reported == null
                    ? "the owner deadline or admission ended before platform handoff" //$NON-NLS-1$
                    : PlatformFailures.describe(reported);
                return ToolResult.error(String.format(Locale.ROOT, McpConstants.EDT_DID_NOT_START, NAME, detail)
                    + " " + McpConstants.NOTHING_RAN_RETRY_IS_SAFE //$NON-NLS-1$
                    + " Check EDT services and retry revalidate_objects.").toJson(); //$NON-NLS-1$
            }
            if (settled)
            {
                return settledResult;
            }
            SettlementObservation observed = observation.get();
            String unsettled = expired ? withSettlementObservations(ToolResult.errorWithUnknownMutationOutcome(
                "Revalidation settlement deadline expired for '" + projectName //$NON-NLS-1$
                    + "'. A platform call may still be running in EDT; no shared jobs were cancelled. " //$NON-NLS-1$
                    + "Check get_project_errors and wait for EDT to settle before retrying revalidate_objects."), //$NON-NLS-1$
                observed.build(), observed.validation(), observed.buildFailed()).toJson()
                : unobservableSettlement(projectName, reported, observed.build(), observed.validation(),
                    observed.buildFailed());
            return combineSettlementError(unsettled, operation);
        }

        private static String unobservableSettlement(String projectName, Throwable failure, BuildUtils.BuildWait build,
            BuildUtils.Validation validation, boolean buildFailed)
        {
            String detail = failure == null ? "" : ": " + PlatformFailures.describe(failure); //$NON-NLS-1$ //$NON-NLS-2$
            return withSettlementObservations(ToolResult.errorWithUnknownMutationOutcome(
                "Revalidation completion is unobservable for '" + projectName + "'" + detail //$NON-NLS-1$ //$NON-NLS-2$
                    + ". Check get_project_errors and wait for EDT to settle before retrying revalidate_objects."), //$NON-NLS-1$
                build, validation, buildFailed).toJson();
        }
    }

    private static void checkBudget(IProgressMonitor monitor)
    {
        if (monitor.isCanceled())
        {
            throw new OperationCanceledException();
        }
    }

    private static String combineSettlementError(String unsettled, String operation)
    {
        if (unsettled == null)
        {
            return operation;
        }
        return ToolResult.isErrorPayload(operation) ? ToolResult.parse(unsettled)
            .put("operationError", GsonProvider.fromJson(operation, Map.class)).toJson() : unsettled; //$NON-NLS-1$
    }

    private static String revalidationFailure(String projectName, Exception failure)
    {
        return ToolResult.error("Revalidation of '" + projectName + "' could not be confirmed: " //$NON-NLS-1$ //$NON-NLS-2$
            + PlatformFailures.describe(failure) + ". Check get_project_errors and retry after EDT settles.").toJson(); //$NON-NLS-1$
    }

    /**
     * Revalidates specific objects using ICheckScheduler.
     * 
     * @param project the IProject to work with
     * @param objectFqns list of object FQNs to revalidate
     * @param skipped where EDT skips its checks
     * @param monitor progress monitor
     * @param state gets the answer to compose after the validation settled, when EDT skips its checks
     * @return MARKDOWN summary on success, or a {@link ToolResult#error} JSON payload
     *     on failure
     * @throws Exception on platform or interruption failure
     */
    private String revalidateSpecificObjects(IProject project, List<String> objectFqns, SkippedChecks skipped,
            IProgressMonitor monitor, PlatformState state) throws Exception
    {
        checkBudget(monitor);
        String projectName = project.getName();

        // Resolve the required services / BM model (read-only: returns an error payload
        // when a service or the model is unavailable). No validation is scheduled here.
        RevalidateServices services = support.resolveServices(project, projectName);
        checkBudget(monitor);
        if (services.error != null)
        {
            return services.error;
        }
        ICheckScheduler checkScheduler = services.checkScheduler;
        IBmModel bmModel = services.bmModel;
        // The JVM flag lets no check through; the project setting lets the named objects through.
        IDependenciesManager permitScope = skipped.any() && !skipped.everywhere() ? services.dependencies : null;

        // Find objects by FQN (read-only lookup): classifies each requested FQN into
        // found / not-found / skipped buckets and collects the bmIds to validate.
        ObjectLookupResult lookup = lookupObjectsToValidate(bmModel, objectFqns, permitScope, monitor);
        scheduleFound(project, checkScheduler, lookup, permitScope != null, monitor);

        if (!skipped.any())
        {
            return targetedAnswer(projectName, objectFqns.size(), lookup, lookup.found, null);
        }
        state.settledAnswer.set(() -> {
            List<String> checked = permitScope == null ? List.of() : lookup.checked(services.derivedData);
            return targetedAnswer(projectName, objectFqns.size(), lookup, checked, skipped);
        });
        return null; // NOSONAR the answer is composed once EDT has settled
    }

    /**
     * Schedules the validation of the objects the lookup found, if any.
     *
     * @param permitted whether only the named objects are let through EDT's skipped checks
     */
    private static void scheduleFound(IProject project, ICheckScheduler checkScheduler, ObjectLookupResult lookup,
            boolean permitted, IProgressMonitor monitor)
    {
        // Filter out any null values (shouldn't happen but defensive coding)
        Collection<Object> validObjects = new ArrayList<>();
        for (Object obj : lookup.objectsToValidate)
        {
            if (obj != null)
            {
                validObjects.add(obj);
            }
        }
        if (validObjects.isEmpty())
        {
            return;
        }
        // Use 4-parameter version without IBmTransaction
        // Use empty set for checkIds = validate with all checks
        checkBudget(monitor);
        if (!permitted)
        {
            checkScheduler.scheduleValidation(project, Collections.emptySet(), validObjects, monitor);
        }
        else
        {
            CheckPermits.schedule(checkScheduler, project, validObjects, lookup.permits(), monitor);
        }
        checkBudget(monitor);
    }

    /**
     * @param checked the found objects EDT checked
     * @param skipped where EDT skips its checks, or {@code null} when it skips none
     */
    private static String targetedAnswer(String projectName, int requested, ObjectLookupResult lookup,
        List<String> checked, SkippedChecks skipped)
    {
        // Action result: counts + per-object outcome lists. No round-trip ID or
        // machine-structured payload, so MARKDOWN is the right format (see the
        // "Response format policy" in docs/output-formats.md / edt-mcp-tool-conventions). FQNs are
        // user-supplied and may contain '|', so they go through the shared
        // MarkdownUtils table builder, which escapes every cell.
        FrontMatter fm = FrontMatter.create()
            .put("tool", NAME) //$NON-NLS-1$
            .put(STATUS, "success") //$NON-NLS-1$
            .put("project", projectName) //$NON-NLS-1$
            .put("mode", MODE_OBJECTS) //$NON-NLS-1$
            .put("objectsRequested", requested) //$NON-NLS-1$
            .put("objectsFound", lookup.found.size()); //$NON-NLS-1$
        if (skipped != null)
        {
            fm.put(KEY_CHECKS, checked.isEmpty() ? CHECKS_SKIPPED : "namedObjectsOnly"); //$NON-NLS-1$
        }

        StringBuilder body = new StringBuilder();
        body.append(skipped != null && checked.isEmpty() ? "# Nothing was re-checked\n\n" //$NON-NLS-1$
            : "# Revalidation completed\n\n"); //$NON-NLS-1$
        body.append("- Project: ").append(projectName).append('\n'); //$NON-NLS-1$
        body.append("- Objects requested: ").append(requested).append('\n'); //$NON-NLS-1$
        body.append("- Objects found: ").append(lookup.found.size()).append('\n'); //$NON-NLS-1$

        if (skipped != null)
        {
            body.append('\n').append(checked.isEmpty() ? "EDT skipped the checks: " //$NON-NLS-1$
                : "Only the validated objects, their own forms and modules were checked: ") //$NON-NLS-1$
                .append(skipped.cause()).append(".\n"); //$NON-NLS-1$
        }

        appendFqnSection(body, "Validated", checked); //$NON-NLS-1$
        List<String> unchecked = new ArrayList<>(lookup.found);
        unchecked.removeAll(checked);
        appendFqnSection(body, "Not checked", unchecked); //$NON-NLS-1$
        appendFqnSection(body, "Not found", lookup.notFound); //$NON-NLS-1$
        appendFqnSection(body, "Skipped (no persistent id)", lookup.skippedNullUri); //$NON-NLS-1$

        return fm.wrapContent(body.toString());
    }

    /** Runs inside the bounded platform job; one budget covers joins and final observations. */
    private void awaitValidation(String projectName, IProject project, ProgressReporter progress,
        IProgressMonitor monitor, BuildUtils.BuildWatch watch, PlatformState state)
    {
        boolean buildFailed = false;
        BuildUtils.BuildWait build = null;
        BuildUtils.Validation validation = null;
        try
        {
            progress.add("Waiting for workspace builds and derived data; no shared jobs are cancelled."); //$NON-NLS-1$
            while (progress.remainingMillis() > 0)
            {
                checkBudget(monitor);
                if (Thread.currentThread().isInterrupted())
                {
                    throw new InterruptedException();
                }
                build = support.awaitBuild(project, Math.min(1000L, progress.remainingMillis()));
                if (build == BuildUtils.BuildWait.INTERRUPTED)
                {
                    throw new InterruptedException();
                }
                state.observation.set(new SettlementObservation(build, validation, buildFailed));
                BuildUtils.BuildWatch.Snapshot before = watch.snapshot();
                buildFailed = before.failed();
                state.observation.set(new SettlementObservation(build, validation, buildFailed));
                if (build != BuildUtils.BuildWait.DRAINED)
                {
                    support.pause();
                    continue;
                }
                if (progress.remainingMillis() <= 0)
                {
                    return;
                }
                checkBudget(monitor);
                validation = support.validation(project);
                state.observation.set(new SettlementObservation(build, validation, buildFailed));
                BuildUtils.BuildWatch.Snapshot after = watch.snapshot();
                buildFailed = after.failed();
                state.observation.set(new SettlementObservation(build, validation, buildFailed));
                checkBudget(monitor);
                // Linearize the settled observation at this final queue pass, AFTER the DD snapshot.
                // A build queued before this pass is either still found (even with scheduled delivery
                // delayed), or has started/ended and changed the watch. Confirm after the pass too:
                // events during it, or a removed job whose done notification is delayed, force a retry.
                // Builds scheduled after this observation are concurrent external work, not a promise
                // that the workspace will stay idle until the response reaches the client.
                boolean pending = support.buildPending();
                checkBudget(monitor);
                BuildUtils.BuildWatch.Snapshot confirmed = watch.snapshot();
                buildFailed = confirmed.failed();
                state.observation.set(new SettlementObservation(build, validation, buildFailed));
                boolean stable = !pending && before.events() == after.events()
                    && after.events() == confirmed.events() && !after.unfinished() && !confirmed.unfinished();
                if (stable && stopAfterStableObservation(projectName, progress, state, build, validation,
                    buildFailed))
                {
                    return;
                }
                support.pause();
            }
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            state.failure.set(e);
        }
        catch (Exception e)
        {
            state.failure.set(e);
        }
    }

    /**
     * Decides what a stable confirmation means: a validated project settles the call, an unknown
     * validation or a spent budget ends the wait, anything else polls again.
     *
     * @return {@code true} when the wait is over
     */
    private static boolean stopAfterStableObservation(String projectName, ProgressReporter progress,
        PlatformState state, BuildUtils.BuildWait build, BuildUtils.Validation validation, boolean buildFailed)
        throws InterruptedException
    {
        if (validation == BuildUtils.Validation.VALIDATED)
        {
            // Settlement is proven at the stable confirmation, before any later exit can replace it.
            String refusal = buildFailed ? withSettlementObservations(ToolResult.error(
                "A project build failed for '" + projectName //$NON-NLS-1$
                    + "'. Check get_project_errors and EDT services before retrying."), //$NON-NLS-1$
                build, validation, true).toJson() : null;
            state.observeSettled(combineSettlementError(refusal, state.answer()));
            return true;
        }
        if (Thread.currentThread().isInterrupted())
        {
            throw new InterruptedException();
        }
        return progress.remainingMillis() <= 0 || validation == BuildUtils.Validation.UNKNOWN;
    }

    /** Last observations, not inferred current states: the validation probe also checks the build queue. */
    private static ToolResult withSettlementObservations(ToolResult result, BuildUtils.BuildWait build,
        BuildUtils.Validation validation, boolean buildFailed)
    {
        if (build != null)
        {
            result.put("buildWait", build.name()); //$NON-NLS-1$
        }
        if (validation != null)
        {
            result.put("validation", validation.name()); //$NON-NLS-1$
        }
        if (buildFailed)
        {
            result.put("projectBuildFailed", true); //$NON-NLS-1$
        }
        return result;
    }

    /** Narrow platform boundary; tests use manual subclasses rather than mocking bundle-local classes. */
    static class Support
    {
        BoundedJob.Result runBounded(String name, long timeoutMs, BoundedJob.IBoundedWork work,
            Runnable beforeCancellation, Runnable completion)
        {
            try
            {
                return BoundedJob.runWithCancellation(name, timeoutMs, work, beforeCancellation, completion);
            }
            catch (RuntimeException | Error failure) // NOSONAR release what was taken, then rethrow the same failure
            {
                completion.run();
                throw failure;
            }
        }

        IProject resolveProject(String projectName)
        {
            String building = ProjectStateChecker.buildingErrorOrNull(projectName);
            if (building != null)
            {
                throw new IllegalArgumentException(building);
            }
            ProjectContext ctx = ProjectContext.of(projectName);
            if (!ctx.exists())
            {
                throw new IllegalArgumentException(ProjectContext.notFoundMessage(projectName));
            }
            if (!ctx.isOpen())
            {
                throw new IllegalArgumentException("Project is closed: " + projectName); //$NON-NLS-1$
            }
            return ctx.project();
        }

        SkippedChecks skippedChecks(IProject project)
        {
            return SkippedChecks.in(List.of(project));
        }

        RevalidateServices resolveServices(IProject project, String projectName)
        {
            return RevalidateObjectsTool.resolveServices(project, projectName);
        }

        BuildUtils.BuildWatch watchBuild(IProject project)
        {
            return BuildUtils.watchWorkspaceBuild(project);
        }

        BuildUtils.BuildWait awaitBuild(IProject project, long timeoutMs)
        {
            return BuildUtils.awaitWorkspaceBuild(project, timeoutMs);
        }

        BuildUtils.Validation validation(IProject project)
        {
            return BuildUtils.probeValidationOfRequestedChecks(project, 1000L);
        }

        boolean buildPending()
        {
            return BuildUtils.isWorkspaceBuildPending();
        }

        void pause() throws InterruptedException
        {
            Thread.sleep(100);
        }
    }

    /**
     * Resolves the services and BM model needed to schedule validation (read-only). On
     * any unavailable service / model the returned holder carries an {@code error} JSON
     * payload that the caller should return as-is; no validation is scheduled here.
     *
     * @param project the project to work with
     * @param projectName the project name (used only for error messages)
     * @return a {@link RevalidateServices} holder with the model + scheduler, or an error
     */
    private static RevalidateServices resolveServices(IProject project, String projectName)
    {
        RevalidateServices services = new RevalidateServices();

        // Get services from PluginContext
        IBmModelManager bmModelManager = EdtAccess.projects().getBmModelManager();
        ICheckScheduler checkScheduler = EdtAccess.validation().getCheckScheduler();

        if (bmModelManager == null)
        {
            services.error = ToolResult.error("IBmModelManager service is not available").toJson(); //$NON-NLS-1$
            return services;
        }

        if (checkScheduler == null)
        {
            services.error = ToolResult.error("ICheckScheduler service is not available").toJson(); //$NON-NLS-1$
            return services;
        }

        // Get DtProject
        IDtProjectManager dtProjectManager = EdtAccess.projects().getDtProjectManager();
        IDtProject dtProject = dtProjectManager != null ? dtProjectManager.getDtProject(project) : null;

        if (dtProject == null)
        {
            services.error = ToolResult.error(ProjectStateChecker.withUnstartedContextReason(project,
                    "Not an EDT project: " + projectName)).toJson(); //$NON-NLS-1$
            return services;
        }

        // Get BM model
        IBmModel bmModel = BmModelResolver.resolve(project, bmModelManager).getModel();
        if (bmModel == null)
        {
            services.error = ToolResult.error("BM model not available for project: " + projectName).toJson(); //$NON-NLS-1$
            return services;
        }

        services.checkScheduler = checkScheduler;
        services.bmModel = bmModel;
        services.dependencies = EdtAccess.validation().getDependenciesManager();
        IDerivedDataManagerProvider derivedData = EdtAccess.projects().getDerivedDataManagerProvider();
        services.derivedData = derivedData == null ? null : derivedData.get(dtProject);
        return services;
    }

    /**
     * Finds the requested objects by FQN inside a read-only BM transaction and classifies
     * each into found / not-found / skipped (transient id) buckets, collecting the bmIds to
     * validate. Read-only: looks objects up and logs, but schedules nothing.
     *
     * @param bmModel the BM model to query
     * @param objectFqns the user-supplied FQNs (normalized to English singular for lookup,
     *     reported back in their original form)
     * @param permitScope names what each found object owns; {@code null} when no permits are needed
     * @return an {@link ObjectLookupResult} with the per-bucket FQN lists and the bmIds
     */
    private static ObjectLookupResult lookupObjectsToValidate(IBmModel bmModel, List<String> objectFqns,
        IDependenciesManager permitScope, IProgressMonitor monitor)
    {
        ObjectLookupResult result = new ObjectLookupResult();

        // Normalize FQNs to English singular form (supports Russian type names),
        // but keep the original user input for result reporting
        List<String> originalFqns = new ArrayList<>(objectFqns);
        List<String> normalizedFqns = new ArrayList<>(); // NOSONAR false positive: the collection is consumed by appendFqnSection
        for (String fqn : objectFqns)
        {
            normalizedFqns.add(MetadataTypeUtils.normalizeFqn(fqn));
        }

        checkBudget(monitor);
        BmTransactions.<Void>read(bmModel, "RevalidateObjectsLookup", (tx, pm) -> //$NON-NLS-1$
        {
            for (int i = 0; i < normalizedFqns.size(); i++)
            {
                checkBudget(monitor);
                classify(tx, result, normalizedFqns.get(i), originalFqns.get(i), permitScope);
            }
            return null;
        });

        checkBudget(monitor);
        return result;
    }

    /** Puts one requested FQN into its bucket of {@code result}: found (with its bmId), transient or not found. */
    private static void classify(IBmTransaction tx, ObjectLookupResult result, String normalizedFqn, String originalFqn,
        IDependenciesManager permitScope)
    {
        IBmObject obj = tx.getTopObjectByFqn(normalizedFqn);
        if (obj == null)
        {
            Log.info("Object not found: " + originalFqn + " (normalized: " + normalizedFqn + ")"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            result.notFound.add(originalFqn);
            return;
        }
        // Use bmGetId() - returns Long which is accepted by scheduleValidation
        long bmId = obj.bmGetId();
        if (bmId <= 0)
        {
            // Object found but has invalid ID (transient object)
            Log.info("Object has invalid bmId: " + originalFqn + " -> " + bmId); //$NON-NLS-1$ //$NON-NLS-2$
            result.skippedNullUri.add(originalFqn);
            return;
        }
        Log.info("Found object: " + originalFqn + " -> bmId: " + bmId); //$NON-NLS-1$ //$NON-NLS-2$
        result.objectsToValidate.add(Long.valueOf(bmId));
        result.found.add(originalFqn);
        if (permitScope != null)
        {
            result.owned.put(originalFqn, CheckPermits.ownedBy(obj, permitScope, tx));
        }
    }

    /**
     * Holder for {@link #resolveServices}: the resolved scheduler + BM model, or an
     * {@code error} JSON payload the caller returns as-is.
     */
    static class RevalidateServices
    {
        ICheckScheduler checkScheduler;
        IBmModel bmModel;
        /** {@code null} when EDT does not offer it: then no skipped check is let through. */
        IDependenciesManager dependencies;
        IDerivedDataManager derivedData;
        String error;
    }

    /**
     * Holder for {@link #lookupObjectsToValidate}: the per-bucket FQN lists and the bmIds
     * collected for scheduling.
     */
    private static class ObjectLookupResult
    {
        final List<String> found = new ArrayList<>();
        final List<String> notFound = new ArrayList<>();
        final List<String> skippedNullUri = new ArrayList<>();
        final Collection<Object> objectsToValidate = new ArrayList<>();
        /** What each found object owns, when EDT checks only what is permitted. */
        final Map<String, Set<Object>> owned = new LinkedHashMap<>();

        Set<Object> permits()
        {
            Set<Object> all = new LinkedHashSet<>();
            owned.values().forEach(all::addAll);
            return all;
        }

        List<String> checked(IDerivedDataManager derivedData)
        {
            return found.stream().filter(fqn -> CheckPermits.ran(derivedData, owned.get(fqn))).toList();
        }
    }

    /**
     * Appends a "## {@code title}" section listing the given FQNs as a single-column
     * Markdown table. Cells are escaped through {@link MarkdownUtils} so a user-supplied
     * FQN containing {@code |} cannot break the table. An empty list emits no section.
     *
     * @param body the buffer to append to
     * @param title the section heading
     * @param fqns the FQNs to list (may be empty)
     */
    private static void appendFqnSection(StringBuilder body, String title, List<String> fqns)
    {
        if (fqns == null || fqns.isEmpty())
        {
            return;
        }
        body.append("\n## ").append(title).append(" (").append(fqns.size()).append(")\n\n"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        body.append(MarkdownUtils.tableHeader("FQN")); //$NON-NLS-1$
        for (String fqn : fqns)
        {
            body.append(MarkdownUtils.tableRow(fqn));
        }
    }
}
