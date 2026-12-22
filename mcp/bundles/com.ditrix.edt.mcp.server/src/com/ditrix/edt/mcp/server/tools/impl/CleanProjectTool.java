/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.function.Function;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeoutException;
import java.util.function.LongSupplier;
import java.util.function.LongUnaryOperator;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IncrementalProjectBuilder;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;

import com.google.gson.JsonArray;
import com.google.gson.JsonParser;
import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com.ditrix.edt.mcp.server.host.Log;
import com._1c.g5.v8.dt.core.lifecycle.IDtProjectResourceLifecycleBootstrap;
import com._1c.g5.v8.dt.core.lifecycle.ProjectStartType;
import com._1c.g5.v8.dt.core.lifecycle.WorkspaceProjectStartRequest;
import com._1c.g5.v8.dt.core.platform.IWorkspaceOrchestrator;
import com._1c.g5.v8.dt.core.platform.IDtProject;
import com._1c.g5.v8.dt.core.platform.IDtProjectManager;
import com._1c.g5.v8.dt.core.platform.ProjectManifest;
import com.ditrix.edt.mcp.server.utils.ToolParameterSettings;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.MutationMarkers;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.utils.BackgroundJobAdmission;
import com.ditrix.edt.mcp.server.utils.BackgroundJobPolling;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.MarkedFailure;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.ProgressReporter;
import com.ditrix.edt.mcp.server.utils.BmActivityReader;
import com.ditrix.edt.mcp.server.utils.CleanProjectJobs;
import com.ditrix.edt.mcp.server.utils.BoundedJob;
import com.ditrix.edt.mcp.server.utils.BoundedProbe;
import com.ditrix.edt.mcp.server.utils.CleanFamilyPreflight;
import com.ditrix.edt.mcp.server.utils.CleanRestartEpoch;
import com.ditrix.edt.mcp.server.utils.BuildUtils;
import com.ditrix.edt.mcp.server.utils.BuildUtils.DerivedDataState;
import com.ditrix.edt.mcp.server.utils.ExtensionOriginUtils;
import com.ditrix.edt.mcp.server.utils.InterruptiblePause;
import com.ditrix.edt.mcp.server.utils.LifecycleWaiter;
import com.ditrix.edt.mcp.server.utils.LifecycleWaiter.ProjectRestartWaiter;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.utils.ProjectLifecycle;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker;
import com.ditrix.edt.mcp.server.utils.RestartJobFailureSignal;

/**
 * Tool to clean EDT project and trigger full revalidation.
 * Uses Eclipse Project -> Clean command which triggers EDT full rebuild.
 */
public class CleanProjectTool implements IMcpTool
{
    private static final String PROJECTS_CLEANED = "projectsCleaned"; //$NON-NLS-1$
    private static final String PROJECTS = "projects"; //$NON-NLS-1$
    private static final String RECOVERED = "recovered"; //$NON-NLS-1$
    private static final String DEPENDENTS_STILL_BUILDING = "dependentsStillBuilding"; //$NON-NLS-1$
    private static final String RESTART_FAILURE = "restartFailure"; //$NON-NLS-1$
    private static final String ERROR_DURING_PROJECT_CLEAN = "Error during project clean"; //$NON-NLS-1$
    private static final String THE_CLEAN_BUILD = "The clean build"; //$NON-NLS-1$

    public static final String NAME = "clean_project"; //$NON-NLS-1$

    /** Shared allowance for restart, recovery and derived data, added to the clean bound (3 minutes). */
    private static final long DEFAULT_LIFECYCLE_TIMEOUT_MS = 3L * 60 * 1000;

    /** EDT 2026.2 bootstrap activityFinishDetectionDelay: 2000 ms outside testMode. */
    static final long RESTART_QUIET_MS = 2_000;

    /** One platform reader, retained across calls until a stuck read and its cleanup actually end. */
    private static final BoundedProbe PLATFORM = new BoundedProbe("clean_project platform observations"); //$NON-NLS-1$

    /**
     * The real time a platform step may take for a live budget: the budget itself. Only a test whose budget runs on a
     * synthetic clock ({@link RestartSupport#nanoTime}) widens it, so a busy machine cannot spend that budget.
     */
    private static volatile LongUnaryOperator realTimeAllowance = LongUnaryOperator.identity(); // NOSONAR a stateless function, only ever replaced whole, never mutated

    /** Shared by all calls; held by the recovery worker until its platform work actually ends. */
    private static final ReentrantLock RECOVERY_LOCK = new ReentrantLock();

    /** Input key: bound on the clean-build phase, in seconds. */
    static final String KEY_TIMEOUT = "timeout"; //$NON-NLS-1$

    /**
     * Default bound on the clean-build phase (2 minutes). A healthy clean of the whole
     * phase takes seconds; the bound only has to be far above that, because its job is to
     * turn a wedged platform call into an honest error instead of an endless MCP request.
     * Raise it (parameter or preference) for very large configurations.
     */
    static final int DEFAULT_CLEAN_TIMEOUT_SECONDS = 120;

    /**
     * How long to wait for a DT project to (re)appear before refusing a named project as one EDT
     * never started.
     *
     * <p>{@code DtProjectManager} REMOVES its entry while a project context is being disposed, so
     * a project whose context is restarting - the state {@code clean_project} itself leaves a
     * project in, and therefore the state a second call lands on - answers {@code null} for a
     * moment. Refusing on that instant would turn a transient into a hard "not an EDT project".
     */
    private static final long DT_PROJECT_SETTLE_TIMEOUT_MS = 10_000;

    /** How often the settle re-asks {@code IDtProjectManager}. */
    private static final long DT_PROJECT_SETTLE_POLL_MS = 250;

    /** Smallest accepted clean-build bound, in seconds. */
    private static final int MIN_CLEAN_TIMEOUT_SECONDS = 10;

    /** Largest accepted clean-build bound, in seconds. */
    private static final int MAX_CLEAN_TIMEOUT_SECONDS = 3600;

    /** Input key: how long this call waits for the clean before answering with a job id. */
    static final String KEY_WAIT_SECONDS = "waitSeconds"; //$NON-NLS-1$

    static final int DEFAULT_WAIT_SECONDS = 20;

    static final int MAX_WAIT_SECONDS = 45;

    /** Null: the shared registry. */
    private final BackgroundJobs jobs;

    private final CleanRunner runner;

    private final BooleanSupplier onUiThread;

    public CleanProjectTool()
    {
        this(null, CleanProjectTool::cleanProjectImpl, ProjectLifecycle::onUiThread);
    }

    /** Test seam: an isolated registry, the clean replaced by a controllable runner, the caller's thread stated. */
    CleanProjectTool(BackgroundJobs jobs, CleanRunner runner, BooleanSupplier onUiThread)
    {
        this.jobs = jobs;
        this.runner = runner;
        this.onUiThread = onUiThread;
    }

    @Override
    public String getName()
    {
        return NAME;
    }
    
    @Override
    public String getDescription()
    {
        return "Rebuild an EDT project from the on-disk src/ files and revalidate everything. Direction DISK " //$NON-NLS-1$
            + "-> MODEL; slow, and it DISCARDS unsaved in-memory model edits - save first. For one " //$NON-NLS-1$
            + "externally-edited object prefer revalidate_objects; for the opposite direction see " //$NON-NLS-1$
            + "resync_to_disk. Runs in background: an unfinished call returns a jobId - poll get_job_status, " //$NON-NLS-1$
            + "do not call clean_project again while it runs. " //$NON-NLS-1$
            + "Parameters and examples: get_tool_guide('clean_project')."; //$NON-NLS-1$
    }
    
    @Override
    public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .stringProperty("projectName", "Project to clean; omit to clean ALL EDT projects.") //$NON-NLS-1$ //$NON-NLS-2$
            .integerProperty(KEY_TIMEOUT, "Seconds allowed for the clean build of one project (default " //$NON-NLS-1$
                + DEFAULT_CLEAN_TIMEOUT_SECONDS + ", clamped to " + MIN_CLEAN_TIMEOUT_SECONDS + ".." //$NON-NLS-1$ //$NON-NLS-2$
                + MAX_CLEAN_TIMEOUT_SECONDS + "). On expiry the job reports a timeout error while the clean may " //$NON-NLS-1$
                + "still run in EDT. The revalidation wait is separate; the whole job gets this timeout plus 180 " //$NON-NLS-1$
                + "seconds.") //$NON-NLS-1$
            .integerProperty(KEY_WAIT_SECONDS, "Per-call wait, default " + DEFAULT_WAIT_SECONDS //$NON-NLS-1$
                + ", integer 0.." + MAX_WAIT_SECONDS + "; expiry does not cancel the clean", 0, MAX_WAIT_SECONDS) //$NON-NLS-1$ //$NON-NLS-2$
            .build();
    }

    @Override
    public String getOutputSchema()
    {
        return JsonSchemaBuilder.object()
            .booleanProperty("success", "Whether the operation succeeded. On a pending answer (status running, " //$NON-NLS-1$ //$NON-NLS-2$
                + "jobId) true means only that the clean was accepted.", true) //$NON-NLS-1$
            .stringProperty(CleanProjectJobs.KEY_JOB_ID, "Background clean job id when the clean is pending, or the " //$NON-NLS-1$
                + "running clean of the same scope on a duplicate; poll get_job_status.") //$NON-NLS-1$
            .stringProperty(CleanProjectJobs.KEY_STATUS, "running on a pending answer") //$NON-NLS-1$
            .stringProperty(CleanProjectJobs.KEY_BLOCKING_JOB_ID, "On a refusal: the job that holds the project or " //$NON-NLS-1$
                + "the clean slot; its result is not this call's answer.") //$NON-NLS-1$
            .integerProperty(PROJECTS_CLEANED, "Number of projects that were cleaned") //$NON-NLS-1$
            .stringArrayProperty(PROJECTS, "Names of the projects that were cleaned") //$NON-NLS-1$
            .stringArrayProperty("notRestarted", //$NON-NLS-1$
                "Projects whose final context start or restart completion is unconfirmed.") //$NON-NLS-1$
            .stringArrayProperty(RECOVERED, "Dependent projects started after this call's recovery attempt following an incomplete EDT restart.") //$NON-NLS-1$
            .stringArrayProperty(DEPENDENTS_STILL_BUILDING, "Dependent projects restarted by this clean whose derived data had not settled when the wait ended.") //$NON-NLS-1$
            .stringArrayProperty(KEY_BUSY_PROJECTS,
                "On a refusal before the clean began: projects of the cleaned configuration that were still " //$NON-NLS-1$
                + "building, or whose state or configuration could not be read.") //$NON-NLS-1$
            .stringProperty(RESTART_FAILURE, "Platform restart status and exception messages.") //$NON-NLS-1$
            .stringProperty("phase", //$NON-NLS-1$
                "The phase whose completion could not be confirmed: lifecycleRestart or derivedData.") //$NON-NLS-1$
            .booleanProperty("cleanBuildCompleted", //$NON-NLS-1$
                "Whether CLEAN_BUILD returned for all listed projects.") //$NON-NLS-1$
            .booleanProperty("mutationOutcomeUnknown", //$NON-NLS-1$
                "Clean ran, but the resulting model state is unconfirmed.") //$NON-NLS-1$
            .objectProperty("derivedData", //$NON-NLS-1$ // NOSONAR result key, not the PHASE_DERIVED_DATA phase value
                "Per-project COMPUTED, PENDING or UNOBSERVABLE wait outcome.") //$NON-NLS-1$
            .objectProperty("lifecycleWaits", //$NON-NLS-1$
                "Per-project restart wait result, or unavailable when no waiter existed.") //$NON-NLS-1$
            .booleanProperty("restartJobsFinished", //$NON-NLS-1$
                "Whether the restart request/job wait completed.") //$NON-NLS-1$
            .property("restartStates", //$NON-NLS-1$
                "Unconfirmed projects with observed contextStarted/restartPending or unknown.", //$NON-NLS-1$
                Map.of("type", "array", //$NON-NLS-1$ //$NON-NLS-2$
                    "items", Map.of("type", "object"))) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            .stringProperty("message", "Human-readable completion message") //$NON-NLS-1$ //$NON-NLS-2$
            .build();
    }

    @Override
    public ResponseType getResponseType()
    {
        return ResponseType.JSON;
    }

    @Override
    public String execute(Map<String, String> params)
    {
        Integer waitSeconds = BackgroundJobPolling.readWaitSeconds(params, KEY_WAIT_SECONDS, DEFAULT_WAIT_SECONDS,
            MAX_WAIT_SECONDS);
        if (waitSeconds == null)
        {
            return BackgroundJobPolling.waitSecondsError(KEY_WAIT_SECONDS, params.get(KEY_WAIT_SECONDS),
                DEFAULT_WAIT_SECONDS, MAX_WAIT_SECONDS);
        }
        String projectName = JsonUtils.extractStringArgument(params, "projectName"); //$NON-NLS-1$
        if (onUiThread.getAsBoolean())
        {
            // The SWT thread never waits for a clean: the job is started and the pending answer returned at once.
            waitSeconds = 0;
        }
        return submit(jobs == null ? BackgroundJobs.shared() : jobs, runner, projectName, resolveCleanTimeoutMs(params),
            waitSeconds * 1000L);
    }

    /**
     * Admits one clean (a project, or all projects) into the registry, waits up to {@code waitMs} and answers: the
     * clean's own JSON when it ended in time, the pending branch, or the refusal of a second clean.
     */
    private static String submit(BackgroundJobs registry, CleanRunner runner, String projectName, long cleanTimeoutMs,
        long waitMs)
    {
        long budgetMs = cleanTimeoutMs + DEFAULT_LIFECYCLE_TIMEOUT_MS;
        BackgroundJobAdmission admission = CleanProjectJobs.admission(registry, projectName, budgetMs);
        try
        {
            BackgroundJobAdmission.Submission submission = admission.startExclusive(projectName,
                CleanProjectJobs.isAll(projectName),
                progress -> runJob(runner, projectName, cleanTimeoutMs, progress));
            if (!submission.admitted())
            {
                return CleanProjectJobs.refusal(submission, projectName);
            }
            String id = submission.job().getId();
            return CleanProjectJobs.answer(waitMs == 0 ? registry.get(id) : registry.await(id, waitMs), id);
        }
        catch (RejectedExecutionException e)
        {
            return ToolResult.error(CleanProjectJobs.noRun("the clean build", PlatformFailures.describe(e)) //$NON-NLS-1$
                + " Poll existing jobs with get_job_status and retry.").toJson(); //$NON-NLS-1$
        }
    }

    /**
     * The background owner. Whatever escapes {@link CleanRunner#run} is published as a failure whose marker tells what
     * is known: before the commit point nothing was cleaned, after it the outcome is unknown.
     */
    private static Object runJob(CleanRunner runner, String projectName, long cleanTimeoutMs,
        ProgressReporter progress) throws MarkedFailure
    {
        AtomicBoolean committed = new AtomicBoolean();
        long remainingMs = Math.min(progress.remainingMillis(), cleanTimeoutMs + DEFAULT_LIFECYCLE_TIMEOUT_MS);
        CleanJobHooks hooks = new CleanJobHooks(() -> {
            boolean won = progress.tryCommit();
            if (won)
            {
                committed.set(true);
            }
            return won;
        }, progress::retainSlot, progress::add,
            System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(0L, remainingMs)));
        try
        {
            return runner.run(projectName, cleanTimeoutMs, hooks);
        }
        catch (VirtualMachineError e)
        {
            throw e;
        }
        catch (Exception | Error e) // NOSONAR any failure, Errors included, must become a reported clean-build outcome
        {
            Log.error(ERROR_DURING_PROJECT_CLEAN, e);
            if (!committed.get())
            {
                throw new MarkedFailure(cleanBuildNotStarted(PlatformFailures.describe(e)).toJson(), null);
            }
            throw CleanProjectJobs.failedAfterCommit(PlatformFailures.describe(e));
        }
    }

    /**
     * Resolves the clean-build bound for this call: the explicit {@code timeout} argument
     * when given, else the configured per-tool default, clamped to the accepted range.
     *
     * @param params the raw tool arguments
     * @return the bound in milliseconds
     */
    static long resolveCleanTimeoutMs(Map<String, String> params)
    {
        int configuredDefault = ToolParameterSettings.getInstance()
            .getParameterValue(NAME, KEY_TIMEOUT, DEFAULT_CLEAN_TIMEOUT_SECONDS);
        int seconds = JsonUtils.extractIntArgument(params, KEY_TIMEOUT, configuredDefault);
        return clampTimeoutSeconds(seconds) * 1000L;
    }

    /**
     * Clamps a clean-build bound to the accepted range.
     *
     * @param seconds the requested bound in seconds
     * @return the accepted bound in seconds
     */
    static int clampTimeoutSeconds(int seconds)
    {
        if (seconds < MIN_CLEAN_TIMEOUT_SECONDS)
        {
            return MIN_CLEAN_TIMEOUT_SECONDS;
        }
        return Math.min(seconds, MAX_CLEAN_TIMEOUT_SECONDS);
    }

    /**
     * The revalidation clean of {@code resync_to_disk}: a clean job of this tool, bounded by the configured clean
     * timeout, waited for up to {@code waitMs}. It takes the same reservation as the tool, so it cannot run on top of
     * a clean job (or the other way round).
     *
     * @param projectName the project to clean
     * @param waitMs how long the caller waits for the job
     * @return this tool's own answer: the clean's JSON, a refusal, or the pending answer naming the job
     */
    public static String revalidationClean(String projectName, long waitMs)
    {
        int configured = ToolParameterSettings.getInstance()
            .getParameterValue(NAME, KEY_TIMEOUT, DEFAULT_CLEAN_TIMEOUT_SECONDS);
        return revalidationClean(BackgroundJobs.shared(), CleanProjectTool::cleanProjectImpl, projectName,
            clampTimeoutSeconds(configured) * 1000L, waitMs);
    }

    /** {@link #revalidationClean(String, long)} over a given registry and runner; package-visible for tests. */
    static String revalidationClean(BackgroundJobs registry, CleanRunner runner, String projectName,
        long cleanTimeoutMs, long waitMs)
    {
        return submit(registry, (name, timeoutMs, hooks) -> cleanOnceBuildEnded(runner, name, timeoutMs, hooks),
            projectName, cleanTimeoutMs, waitMs);
    }

    /** How long a revalidation waits for a build that is under way: the export before it usually starts one. */
    private static final long EXPORT_BUILD_WAIT_SECONDS = 60;
    private static final long EXPORT_BUILD_POLL_MS = 500;

    /** Runs the clean, and runs it again while it is refused, with nothing done, because a project is building. */
    private static String cleanOnceBuildEnded(CleanRunner runner, String projectName, long cleanTimeoutMs,
        CleanJobHooks hooks) throws Exception // NOSONAR as the runner's
    {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(EXPORT_BUILD_WAIT_SECONDS);
        AtomicBoolean committed = new AtomicBoolean();
        Set<String> reported = new HashSet<>();
        CleanJobHooks repeated = new CleanJobHooks(() -> {
            committed.set(true);
            return hooks.commit().getAsBoolean();
        }, hooks.retainSlot(), line -> {
            if (reported.add(line))
            {
                hooks.progress().accept(line);
            }
        }, hooks.deadlineNanos());
        while (true)
        {
            String answer = runner.run(projectName, cleanTimeoutMs, repeated);
            long now = System.nanoTime();
            if (committed.get() || !refusedAsBuilding(answer) || until - now <= 0 || hooks.deadlineNanos() - now <= 0)
            {
                return answer;
            }
            repeated.progress().accept("Waiting for EDT to finish its build"); //$NON-NLS-1$
            if (!InterruptiblePause.pause(EXPORT_BUILD_POLL_MS))
            {
                return answer;
            }
        }
    }

    /** Whether {@link #familyAdmission} refused the clean and named a building project. */
    private static boolean refusedAsBuilding(String answer)
    {
        return JsonParser.parseString(answer).getAsJsonObject().get(KEY_BUSY_PROJECTS) instanceof JsonArray busy
            && !busy.isEmpty();
    }

    /** Runs the whole clean for one request; production is {@link #cleanProjectImpl}, tests substitute a latch. */
    @FunctionalInterface
    interface CleanRunner
    {
        String run(String projectName, long cleanTimeoutMs, CleanJobHooks hooks) throws Exception; // NOSONAR test seam
    }

    /**
     * What a background job gives the clean: the commit point right before the first CLEAN_BUILD, the retention of
     * the admission slot by platform jobs that can outlive their bounded wait, a progress line per phase, and the
     * job's remaining budget as an absolute {@link System#nanoTime()} deadline.
     */
    record CleanJobHooks(BooleanSupplier commit, Supplier<Runnable> retainSlot, Consumer<String> progress,
        long deadlineNanos)
    {
        /** The synchronous call: nothing to commit to, retain or report; the budget runs from now. */
        static CleanJobHooks sync(long cleanTimeoutMs)
        {
            return new CleanJobHooks(() -> true, () -> () -> { }, line -> { },
                System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(cleanTimeoutMs + DEFAULT_LIFECYCLE_TIMEOUT_MS));
        }
    }

    private record CleanRequest(CleanCollection collection, RestartSupport support,
        CleanFamilyPreflight.Platform family)
    {
    }

    private static final String KEY_BUSY_PROJECTS = "busyProjects"; //$NON-NLS-1$

    /**
     * #1106: the refusal of a clean while a project of the configuration of one of {@code targets} - the target, its
     * base, a sibling extension - is still building, or while that cannot be read; {@code null} when it may begin.
     * The answer is the "did not start" result with the busy projects named ({@code busyProjects}).
     */
    static String familyAdmission(List<ProjectCleanInfo> targets, CleanFamilyPreflight.Platform platform)
    {
        List<CleanFamilyPreflight.Target> family = new ArrayList<>();
        for (ProjectCleanInfo info : targets)
        {
            family.add(new CleanFamilyPreflight.Target(info.name, info.project, info.lifecycleApplicable));
        }
        CleanFamilyPreflight.Refusal refusal;
        try
        {
            refusal = CleanFamilyPreflight.check(family, platform);
        }
        catch (RuntimeException e)
        {
            Log.warning("Could not read the configuration family of the projects to clean: " + e); //$NON-NLS-1$
            return cleanBuildNotStarted("the state of the projects of the same configuration could not be read (" //$NON-NLS-1$
                + PlatformFailures.describe(e) + ")").toJson(); //$NON-NLS-1$
        }
        return refusal == null ? null
            : cleanBuildNotStarted(refusal.why(), true).put(KEY_BUSY_PROJECTS, refusal.busyProjects()).toJson();
    }

    /** The production readings of {@link CleanFamilyPreflight}. */
    static final class FamilyPlatform implements CleanFamilyPreflight.Platform
    {
        private final IDtProjectManager manager;
        private final IWorkspaceOrchestrator workspace;

        FamilyPlatform(IDtProjectManager manager, IWorkspaceOrchestrator workspace)
        {
            this.manager = manager;
            this.workspace = workspace;
        }

        @Override
        public IProject[] workspaceProjects()
        {
            return ProjectContext.allProjects();
        }

        @Override
        public IDtProject registered(IProject project)
        {
            if (manager == null)
            {
                throw new IllegalStateException("EDT's project registry is unavailable"); //$NON-NLS-1$
            }
            return manager.getDtProject(project);
        }

        @Override
        public IDtProject parent(IDtProject project)
        {
            return manager.findParentProject(project);
        }

        @Override
        public Boolean bmNature(IProject project)
        {
            return ProjectStateChecker.hasBmModelProjectNature(project);
        }

        @Override
        public ExtensionOriginUtils.DeclaredBase declaredBase(IProject project)
        {
            return ExtensionOriginUtils.readDeclaredBaseAsEdt(project);
        }

        @Override
        public Boolean started(IProject project)
        {
            try
            {
                return workspace == null ? null : workspace.isStarted(project);
            }
            catch (RuntimeException e)
            {
                return null; // NOSONAR tri-state: null = unknown (unreadable), distinct from TRUE/FALSE
            }
        }

        @Override
        public String activeComputation(IDtProject project)
        {
            return ProjectStateChecker.activeComputationOrNull(project);
        }
    }

    private static String cleanProjectImpl(String projectName, long cleanTimeoutMs, CleanJobHooks hooks)
    {
        long deadline = hooks.deadlineNanos();
        try
        {
            hooks.progress().accept("Resolving the projects to clean"); //$NON-NLS-1$
            CleanRequest request = PLATFORM.call(realRemainingMs(deadline), () -> {
                IDtProjectManager manager = EdtAccess.projects().getDtProjectManager();
                // #1106: no separate named-target "is building" gate - the family gate below covers the target itself,
                // and the old one refused a stranded context (reason CONTEXT_STARTING) that clean_project recovers.
                CleanCollection collection = collectProjectsToClean(projectName, manager);
                IWorkspaceOrchestrator orchestrator = EdtAccess.projects().getWorkspaceOrchestrator();
                CleanFamilyPreflight.Platform family = new FamilyPlatform(manager, orchestrator);
                if (collection.error == null)
                {
                    // #1106: every target - the named one, or all of a clean-all - before anything is touched. This
                    // first check only spares registering listeners; the binding one is right before CLEAN_BUILD.
                    collection.error = familyAdmission(collection.projectsToClean, family);
                }
                return new CleanRequest(collection, new RestartSupport(manager, orchestrator,
                    EdtAccess.projects().getDtProjectLifecycleBootstrap()), family);
            });
            if (request.collection.error != null)
            {
                return request.collection.error;
            }
            return runCleanLifecycle(request.collection, cleanTimeoutMs,
                (info, monitor) -> cleanSingleProject(info.project, monitor), request.support, deadline,
                targets -> familyAdmission(targets, request.family), hooks);
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            return collectionUnavailable().toJson();
        }
        catch (TimeoutException e)
        {
            return collectionUnavailable().toJson();
        }
        catch (Exception e)
        {
            Log.error(ERROR_DURING_PROJECT_CLEAN, e);
            return ToolResult.error(e.getMessage()).toJson();
        }
    }

    /** The admission's answer when the family could not be read within the call budget. */
    private static final String FAMILY_UNREAD = cleanBuildNotStarted("the state of the projects of the same " //$NON-NLS-1$
        + "configuration could not be read within the call budget").toJson(); //$NON-NLS-1$

    private static ToolResult collectionUnavailable()
    {
        return cleanBuildNotStarted("the project could not be observed within the call budget"); //$NON-NLS-1$
    }

    /**
     * The answer of a call that ended before any CLEAN_BUILD was issued: nothing was cleaned, in the words every
     * call that did not begin is told in, and what to do about an EDT that could not be read.
     *
     * @param why why not: a clause without its capital and its final period
     */
    private static ToolResult cleanBuildNotStarted(String why)
    {
        return cleanBuildNotStarted(why, false);
    }

    /**
     * {@link #cleanBuildNotStarted(String)}; {@code gateHint} adds the BM gate counters while a service operation
     * waits.
     */
    private static ToolResult cleanBuildNotStarted(String why, boolean gateHint)
    {
        String reason = why.endsWith(".") ? why.substring(0, why.length() - 1) : why; //$NON-NLS-1$
        String notStarted = String.format(Locale.ROOT, McpConstants.EDT_DID_NOT_START,
            "the clean build", reason); //$NON-NLS-1$
        String answer = notStarted + " " + McpConstants.NOTHING_RAN_RETRY_IS_SAFE //$NON-NLS-1$
            + " Wait for EDT to finish first, or restart EDT if it stays stuck."; //$NON-NLS-1$
        return ToolResult.error(gateHint ? BmActivityReader.withGateHint(answer) : answer);
    }

    private static long realRemainingMs(long deadline)
    {
        return Math.max(0L, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()));
    }

    /** Runs all phases under one deadline, retaining wait outcomes separately from live state. */
    static String runCleanLifecycle(CleanCollection collection, long cleanTimeoutMs, long lifecycleTimeoutMs,
        ICleanAction action, RestartSupport support)
    {
        // The lifecycle tests' subject is the restart evidence; the family admission has its own overload and tests.
        return runCleanLifecycle(collection, cleanTimeoutMs, lifecycleTimeoutMs, action, support, targets -> null);
    }

    /** {@link #runCleanLifecycle(CleanCollection, long, long, ICleanAction, RestartSupport)} as a job's owner runs it. */
    static String runCleanLifecycle(CleanCollection collection, long cleanTimeoutMs, long lifecycleTimeoutMs,
        ICleanAction action, RestartSupport support, Function<List<ProjectCleanInfo>, String> familyAdmission,
        CleanJobHooks hooks)
    {
        long deadline = support.nanoTime() + TimeUnit.MILLISECONDS.toNanos(cleanTimeoutMs + lifecycleTimeoutMs);
        return runCleanLifecycle(collection, cleanTimeoutMs, action, support, deadline, familyAdmission, hooks);
    }

    /** {@link #runCleanLifecycle(CleanCollection, long, long, ICleanAction, RestartSupport)} with the admission. */
    static String runCleanLifecycle(CleanCollection collection, long cleanTimeoutMs, long lifecycleTimeoutMs,
        ICleanAction action, RestartSupport support, Function<List<ProjectCleanInfo>, String> familyAdmission)
    {
        long deadline = support.nanoTime() + TimeUnit.MILLISECONDS.toNanos(cleanTimeoutMs + lifecycleTimeoutMs);
        return runCleanLifecycle(collection, cleanTimeoutMs, action, support, deadline, familyAdmission,
            CleanJobHooks.sync(cleanTimeoutMs));
    }

    /**
     * Each target issues a separate request. Every member retains the {@link CleanRestartEpoch}s that owe
     * it a restart. A clean can succeed only after each request has a recorded outcome and the whole live
     * scope is idle. Failed jobs require source-specific lifecycle or recovery evidence. The final snapshot
     * fences derived data by context generation. {@link CleanReport} preserves established facts on error.
     */
    private static String runCleanLifecycle(CleanCollection collection, long cleanTimeoutMs,
        ICleanAction action, RestartSupport support, long deadline,
        Function<List<ProjectCleanInfo>, String> familyAdmission, CleanJobHooks hooks)
    {
        RestartScope scope = new RestartScope();
        CleanReport report = new CleanReport(collection, scope);
        LongSupplier remaining = () -> remainingMs(deadline, support);
        // The synthetic clock seam can only shorten the real caller deadline, never extend it.
        long realDeadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(realTimeMs(remaining.getAsLong()));
        LongSupplier budget = () -> Math.min(remaining.getAsLong(), realRemainingMs(realDeadline));
        try
        {
            PLATFORM.call(realTimeMs(budget.getAsLong()), () -> {
                // The job evidence is filtered by the scope's names: name the targets before it listens.
                scope.admit(collection.projectsToClean);
                scope.failure.set(support.watchFailures(scope));
                registerRestartWaiters(scope, collection.projectsToClean, support::dependents, support::prepare);
                return scope;
            });
            checkInterrupted();
            CleanLifecycle lifecycle = new CleanLifecycle(report, support, budget, hooks);
            String cleanError = runCleanPhase(collection.projectsToClean, cleanTimeoutMs,
                (info, monitor) -> lifecycle.clean(info, monitor, action), budget, hooks,
                info -> lifecycle.admit(info, familyAdmission));
            if (cleanError != null)
            {
                return cleanError;
            }
            report.cleanCompleted = !collection.projectsToClean.isEmpty();
            checkInterrupted();
            lifecycle.awaitRestarts();
            lifecycle.recoverDependents(cleanTimeoutMs);
            // A plain expiry has no failed-job evidence authorising recovery (#1106 replaces #349).
            // Never issue another CLEAN_IMPORT over a queued or still running restart.
            if (report.incomplete() && report.recoveryAttempted.isEmpty())
            {
                return report.lifecycleError();
            }
            return lifecycle.verifyCompletion();
        }
        catch (Exception e)
        {
            if (e instanceof InterruptedException || Thread.currentThread().isInterrupted())
            {
                return report.interrupted();
            }
            Log.error(ERROR_DURING_PROJECT_CLEAN, e);
            if (!report.committed)
            {
                return cleanBuildNotStarted(PlatformFailures.describe(e)).toJson();
            }
            return report.cleanCompleted ? report.unverified(e) : report.cleanPhaseFailed(e);
        }
        finally
        {
            cleanupScope(scope, budget);
        }
    }

    private static void cleanupScope(RestartScope scope, LongSupplier budget)
    {
        boolean interrupted = Thread.currentThread().isInterrupted();
        try
        {
            CountDownLatch cleaned = PLATFORM.cleanup(scope::cleanup);
            if (!interrupted && !cleaned.await(budget.getAsLong(), TimeUnit.MILLISECONDS))
            {
                Log.debug("Project clean: scope cleanup outlived the call budget and finishes in the background"); //$NON-NLS-1$
            }
        }
        catch (InterruptedException e)
        {
            interrupted = true;
        }
        finally
        {
            if (interrupted)
            {
                Thread.currentThread().interrupt();
            }
        }
    }

    /** One invocation owns its restart evidence, report and shared deadline across every target. */
    private static final class CleanLifecycle
    {
        private final CleanReport report;
        private final RestartScope scope;
        private final RestartJobFailureSignal failure;
        private final RestartSupport support;
        private final LongSupplier budget;
        private final CleanJobHooks hooks;

        CleanLifecycle(CleanReport report, RestartSupport support, LongSupplier budget, CleanJobHooks hooks)
        {
            this.report = report;
            this.scope = report.scope;
            this.failure = scope.failure.get();
            this.support = support;
            this.budget = budget;
            this.hooks = hooks;
        }

        private void clean(ProjectCleanInfo info, IProgressMonitor monitor, ICleanAction action) throws CoreException
        {
            // A restart of an earlier target can stop and start a later one before its own CLEAN_BUILD: evidence
            // of a restart counts for a project only from the moment the clean that owes it begins.
            // A dependent already watched for an earlier target may now belong to this one too.
            scope.join(support.currentDependents(scope), support::prepare);
            CleanRestartEpoch epoch = info.lifecycleApplicable ? support.beginClean(info, failure) : null;
            try
            {
                scope.cleanBegins(info, epoch);
                action.clean(info, monitor);
                if (epoch != null)
                {
                    epoch.buildReturned(info.dtProject, monitor);
                }
            }
            finally
            {
                if (epoch != null)
                {
                    epoch.endBuild();
                }
            }
            report.cleaned.add(info.name);
            hooks.progress().accept("CLEAN_BUILD of '" + info.name + "' returned"); //$NON-NLS-1$ //$NON-NLS-2$
        }

        private String admit(ProjectCleanInfo info, Function<List<ProjectCleanInfo>, String> familyAdmission)
        {
            if (!report.committed)
            {
                hooks.progress().accept("Waiting for a pending restart of " + scope.names() //$NON-NLS-1$
                    + " before the first CLEAN_BUILD"); //$NON-NLS-1$
            }
            boolean drained = restartsDrained(scope, support, budget, report.committed);
            if (Thread.currentThread().isInterrupted())
            {
                return report.interrupted(!report.committed);
            }
            if (drained)
            {
                // The drain alone governs later targets of a clean-all.
                return report.committed ? null : commitFirstBuild(info, familyAdmission);
            }
            if (!report.committed)
            {
                return cleanBuildNotStarted("a restart of the project services of " + scope.names() //$NON-NLS-1$
                    + " is pending or its state could not be established") //$NON-NLS-1$
                        .toJson();
            }
            report.restartJobsFinished = Boolean.FALSE;
            report.observe(snapshotsWithin(scope, support, budget.getAsLong()));
            return report.restartsNotDrained(info);
        }

        private String commitFirstBuild(ProjectCleanInfo info, Function<List<ProjectCleanInfo>, String> familyAdmission)
        {
            // #1106: re-read the family right before the first CLEAN_BUILD. After it, the family is busy by
            // this call's own restart.
            String refused = probe(budget.getAsLong(),
                () -> familyAdmission.apply(report.collection.projectsToClean), FAMILY_UNREAD);
            if (refused != null)
            {
                return refused;
            }
            // The commit point: from here a CLEAN_BUILD is handed to EDT and cannot be taken back.
            if (!hooks.commit().getAsBoolean())
            {
                return cleanBuildNotStarted("the job was cancelled or its budget expired before the first " //$NON-NLS-1$
                    + "CLEAN_BUILD").toJson(); //$NON-NLS-1$
            }
            report.committed = true;
            hooks.progress().accept("Committed: the CLEAN_BUILD of '" + info.name //$NON-NLS-1$
                + "' is handed to EDT; unsaved model edits are discarded. cancel_job can no longer stop " //$NON-NLS-1$
                + "the clean."); //$NON-NLS-1$
            return null;
        }

        private void awaitRestarts() throws InterruptedException
        {
            hooks.progress().accept("Waiting for the restart of " + scope.names()); //$NON-NLS-1$
            for (RestartProject project : scope.all())
            {
                if (project.waiter != null)
                {
                    project.waitCompleted = project.waiter.awaitUntil(
                        System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(budget.getAsLong()), failure,
                        () -> !snapshotWithin(project, scope, support, budget.getAsLong()).incomplete());
                    checkInterrupted();
                }
            }
            observeRestarts();
        }

        private void observeRestarts() throws InterruptedException
        {
            report.restartJobsFinished = awaitRecordedRestarts(scope, support, budget);
            checkInterrupted();
            report.observe(snapshotsWithin(scope, support, budget.getAsLong()));
            checkInterrupted();
        }

        private void recoverDependents(long cleanTimeoutMs) throws InterruptedException
        {
            if (!Boolean.TRUE.equals(report.restartJobsFinished) || !failure.hasFailed()
                || report.snapshots.stream().anyMatch(RestartSnapshot::pendingOrUnknown)
                || Thread.currentThread().isInterrupted() || budget.getAsLong() <= 0)
            {
                return;
            }
            for (RestartSnapshot snapshot : report.snapshots)
            {
                if (recoverable(snapshot))
                {
                    report.recoveryAttempted.add(snapshot.project.info);
                }
                checkInterrupted();
            }
            hooks.progress().accept("Recovery start of " + report.recoveryAttempted.stream() //$NON-NLS-1$
                .map(info -> info.name).toList());
            report.recoveryNote = recover(report,
                Math.min(cleanTimeoutMs, budget.getAsLong()), support, scope, hooks);
            checkInterrupted();
            observeRestarts();
        }

        private boolean recoverable(RestartSnapshot snapshot)
        {
            IProject resource = snapshot.project.info.project;
            // Only a STOPPED from its own failed job can authorize this dependent's recovery.
            return scope.siblings.contains(snapshot.project) && Boolean.FALSE.equals(snapshot.started)
                && probe(budget.getAsLong(), () -> snapshot.project.canRecover()
                    && !failure.hasForeignCompletion() && resource != null
                    && resource.exists() && resource.isOpen(), false);
        }

        private String verifyCompletion() throws InterruptedException
        {
            // I10: success is decided only on a reading of the scope that a later reading, taken after every read
            // that can widen the scope or block (derived data, the P7 scan), repeats unchanged. A dependent that
            // joined or a context that restarted meanwhile is read - and its derived data fenced - again.
            Map<RestartProject, RestartSnapshot> derivedFor = new LinkedHashMap<>();
            Map<RestartProject, DerivedDataState> derived = new LinkedHashMap<>();
            for (int round = 1;; round++)
            {
                hooks.progress().accept("Waiting for derived data of " + scope.names() + " (round " + round + ")"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                measureDerivedData(scope, support, budget, derivedFor, derived, report);
                List<RestartSnapshot> decided = snapshotsWithin(scope, support, budget.getAsLong());
                report.observe(decided);
                checkInterrupted();
                judgeDerivedData(report, scope, derivedFor, derived);
                if (report.incomplete() || Thread.currentThread().isInterrupted())
                {
                    return report.lifecycleError();
                }
                DependentReading candidates = readDependents();
                if (candidates == null || !candidates.unstarted.isEmpty())
                {
                    return report.dependentsNotStarted(candidates == null ? null : candidates.unstarted);
                }
                if (report.derivedData.values().stream()
                    .anyMatch(state -> !DerivedDataState.COMPUTED.name().equals(state)))
                {
                    return report.derivedDataError();
                }
                String result = verifyFence(decided, candidates, round);
                if (result != null)
                {
                    return result;
                }
            }
        }

        private DependentReading readDependents() throws InterruptedException
        {
            DependentReading reading = probe(budget.getAsLong(), () -> support.unstartedDependents(scope), null);
            checkInterrupted();
            return reading;
        }

        /** A null result requests another full measurement after a change to the scope or its generation. */
        private String verifyFence(List<RestartSnapshot> decided, DependentReading candidates, int round)
            throws InterruptedException
        {
            hooks.progress().accept("Verifying the final scope"); //$NON-NLS-1$
            List<RestartSnapshot> fence = snapshotsWithin(scope, support, budget.getAsLong());
            checkInterrupted();
            // The graph alone misses a project that opened but has no IDtProject yet. P7's workspace
            // candidates are part of the reading too, including closed and unregistered projects.
            DependentReading candidateFence = readDependents();
            if (candidateFence == null || !candidateFence.unstarted.isEmpty())
            {
                return report.dependentsNotStarted(candidateFence == null ? null : candidateFence.unstarted);
            }
            // The repeated P7 scan can block or register a dependent itself: close its graph/generation fence.
            List<RestartSnapshot> finalFence = snapshotsWithin(scope, support, budget.getAsLong());
            checkInterrupted();
            boolean candidatesStable = candidates.candidates.equals(candidateFence.candidates);
            if (sameReading(decided, fence) && sameReading(fence, finalFence) && candidatesStable)
            {
                return report.success();
            }
            report.observe(unsettled(decided, finalFence));
            if (round >= SCOPE_READ_ROUNDS)
            {
                return candidatesStable ? report.lifecycleError() : report.dependentsNotStarted(null);
            }
            return null;
        }

        /**
         * Waits for the derived data of every project of the scope whose context is confirmed now and was not yet
         * measured in that same context generation; the generation fence ({@link #judgeDerivedData}) decides later
         * whether the answer still belongs to the confirmed context.
         */
        private static void measureDerivedData(RestartScope scope, RestartSupport support, LongSupplier budget,
            Map<RestartProject, RestartSnapshot> derivedFor, Map<RestartProject, DerivedDataState> derived,
            CleanReport report) throws InterruptedException
        {
            for (RestartProject project : scope.all())
            {
                RestartSnapshot snapshot = snapshotWithin(project, scope, support, budget.getAsLong());
                checkInterrupted();
                if (snapshot.incomplete() || snapshot.sameConfirmedContext(derivedFor.get(project)))
                {
                    continue;
                }
                DerivedDataState state = project.info.lifecycleApplicable
                    ? probe(budget.getAsLong(), () -> support.awaitDerivedData(project.info.project,
                        budget.getAsLong()), DerivedDataState.UNOBSERVABLE)
                    : DerivedDataState.COMPUTED;
                checkInterrupted();
                derivedFor.put(project, snapshot);
                derived.put(project, state);
                report.derivedData.put(project.info.name, state.name());
            }
        }

        /**
         * A derived-data answer counts only for the context generation that is confirmed NOW: a project that only came
         * back at the final probe, joined since, or restarted since, still needs its derived data verified.
         */
        private static void judgeDerivedData(CleanReport report, RestartScope scope,
            Map<RestartProject, RestartSnapshot> derivedFor, Map<RestartProject, DerivedDataState> derived)
        {
            report.dependentsStillBuilding.clear();
            for (RestartSnapshot snapshot : report.snapshots)
            {
                RestartProject project = snapshot.project;
                DerivedDataState state = snapshot.sameConfirmedContext(derivedFor.get(project))
                    ? derived.get(project) : DerivedDataState.UNOBSERVABLE;
                report.derivedData.put(project.info.name, state.name());
                if (scope.siblings.contains(project) && state != DerivedDataState.COMPUTED)
                {
                    report.dependentsStillBuilding.add(
                        project.info.name + " (" + state.name() + ")"); //$NON-NLS-1$ //$NON-NLS-2$
                }
            }
        }

        /**
         * Whether {@code fence} repeats {@code decided}: the same projects, in the same order, each confirmed in the same
         * context generation. Anything else means the scope grew or changed after the reading a verdict would rest on.
         */
        private static boolean sameReading(List<RestartSnapshot> decided, List<RestartSnapshot> fence)
        {
            if (decided.size() != fence.size())
            {
                return false;
            }
            for (int i = 0; i < decided.size(); i++)
            {
                if (decided.get(i).project != fence.get(i).project || !fence.get(i).sameConfirmedContext(decided.get(i)))
                {
                    return false;
                }
            }
            return true;
        }

        /** The later reading, with every project that it does not repeat from {@code decided} marked unknown. */
        private static List<RestartSnapshot> unsettled(List<RestartSnapshot> decided, List<RestartSnapshot> fence)
        {
            List<RestartSnapshot> result = new ArrayList<>();
            for (RestartSnapshot later : fence)
            {
                RestartSnapshot earlier = decided.stream().filter(snapshot -> snapshot.project == later.project)
                    .findFirst().orElse(null);
                boolean unknown = !later.sameConfirmedContext(earlier) && later.project.info.lifecycleApplicable;
                result.add(unknown ? RestartSnapshot.unknown(later.project) : later);
            }
            return result;
        }

        /**
         * Before the first build, refuse an unreadable scope immediately and drain a known prior restart.
         * Between builds, wait for the quiet interval and an outcome for every request already issued.
         */
        private static boolean restartsDrained(RestartScope scope, RestartSupport support, LongSupplier budget,
            boolean afterOwnClean)
        {
            if (!afterOwnClean)
            {
                Boolean pending = probe(budget.getAsLong(), () -> support.scopePending(scope), null);
                if (Thread.currentThread().isInterrupted())
                {
                    return false;
                }
                if (!Boolean.TRUE.equals(pending))
                {
                    return Boolean.FALSE.equals(pending);
                }
            }
            return awaitRecordedRestarts(scope, support, budget);
        }

        /**
         * Reads every project the call confirms. Reading the scope can widen it (a dependent EDT registered during
         * CLEAN_BUILD joins it): a project that joined was not read in that round, so the round is taken again, and
         * a project still unread after the last round is unknown - never left out of the verdict.
         */
        private static List<RestartSnapshot> snapshotsWithin(RestartScope scope, RestartSupport support,
            long timeoutMs)
        {
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(realTimeMs(timeoutMs));
            List<RestartSnapshot> read = List.of();
            for (int round = 0; round < SCOPE_READ_ROUNDS; round++)
            {
                List<RestartProject> projects = scope.all();
                List<RestartSnapshot> unknown = projects.stream().map(project -> project.info.lifecycleApplicable
                    ? RestartSnapshot.unknown(project) : RestartSnapshot.notApplicable(project)).toList();
                read = probe(round == 0 ? timeoutMs : realRemainingMs(deadline),
                    () -> snapshots(projects, scope, support), unknown);
                if (Thread.currentThread().isInterrupted() || scope.all().size() == projects.size())
                {
                    return read;
                }
            }
            List<RestartSnapshot> all = new ArrayList<>(read);
            for (RestartProject project : scope.all())
            {
                if (read.stream().noneMatch(snapshot -> snapshot.project == project))
                {
                    all.add(RestartSnapshot.unknown(project));
                }
            }
            return all;
        }

        /** ONE bounded recovery pass; a broken sibling must not prevent the others being started. */
        private static String recover(CleanReport report, long timeoutMs, RestartSupport support,
            RestartScope scope, CleanJobHooks hooks)
        {
            List<ProjectCleanInfo> projects = report.recoveryAttempted;
            if (projects.isEmpty())
            {
                return ""; //$NON-NLS-1$
            }
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(realTimeMs(timeoutMs));
            AtomicReference<String> admissionNote = new AtomicReference<>(""); //$NON-NLS-1$
            BoundedJob.Result result = BoundedJob.run(NAME + ": recover dependent projects", realTimeMs(timeoutMs), //$NON-NLS-1$
                monitor -> admissionNote.set(recoverWithAdmission(projects, deadline, monitor, support, scope)),
                hooks.retainSlot().get());
            if (result.getOutcome() == BoundedJob.Outcome.COMPLETED && result.getFailure() == null)
            {
                if (!admissionNote.get().isEmpty())
                {
                    Log.warning(admissionNote.get());
                }
                return admissionNote.get();
            }
            boolean mayStillRun = result.getOutcome() == BoundedJob.Outcome.TIMED_OUT
                || result.getOutcome() == BoundedJob.Outcome.INTERRUPTED;
            report.recoveryFinished = !mayStillRun;
            String note = " Recovery attempt ended with " + result.getOutcome() //$NON-NLS-1$
                + (result.getFailure() == null ? "" : ": " + result.getFailure().getMessage()) //$NON-NLS-1$ //$NON-NLS-2$
                + (mayStillRun ? "; it may still be running in EDT." : ".") //$NON-NLS-1$ //$NON-NLS-2$
                + " Check list_projects before retrying."; //$NON-NLS-1$
            Log.warning(note);
            return note;
        }

        private static boolean awaitRecordedRestarts(RestartScope scope, RestartSupport support, LongSupplier budget)
        {
            return support.awaitRestarts(scope, budget.getAsLong()) && !Thread.currentThread().isInterrupted()
                && probe(budget.getAsLong(),
                    () -> scope.receiptsRecorded() && !scope.failure.get().hasForeignCompletion(), false);
        }

        private static RestartSnapshot snapshotWithin(RestartProject project, RestartScope scope,
            RestartSupport support, long timeoutMs)
        {
            if (!project.info.lifecycleApplicable)
            {
                return RestartSnapshot.notApplicable(project);
            }
            return probe(timeoutMs, () -> snapshots(List.of(project), scope, support).get(0),
                RestartSnapshot.unknown(project));
        }

        /**
         * Admit each single-project start using live state under our process-wide recovery lock.
         * EDT's restart jobs have no scheduling rule to share with recovery, so a platform restart
         * can still be scheduled after the final pending-job check.
         *
         * <p>The admission reads the project graph again for every start ({@link RestartSupport#scopePending}):
         * a base that changed during CLEAN_BUILD joins the scope here, and its queued request or restart job
         * refuses the start the same way one for a target does.
         */
        private static String recoverWithAdmission(List<ProjectCleanInfo> projects, long deadline,
            IProgressMonitor monitor, RestartSupport support, RestartScope scope) throws InterruptedException
        {
            if (!RECOVERY_LOCK.tryLock(Math.max(0L, deadline - System.nanoTime()), TimeUnit.NANOSECONDS))
            {
                return " Recovery was not attempted because another clean_project recovery is still running. " //$NON-NLS-1$
                    + "Check list_projects before retrying."; //$NON-NLS-1$
            }
            try
            {
                for (ProjectCleanInfo info : projects)
                {
                    if (recoveryExpired(monitor, deadline))
                    {
                        return ""; //$NON-NLS-1$
                    }
                    // Both the candidate snapshot and the earlier restart-job drain can be stale.
                    if (!stillStopped(info, support))
                    {
                        continue;
                    }
                    if (!Boolean.FALSE.equals(support.scopePending(scope)) || !scope.receiptsRecorded()
                        || scope.failure.get().hasForeignCompletion())
                    {
                        return " Recovery was not attempted for remaining dependent projects because EDT restart " //$NON-NLS-1$
                            + "jobs became pending or unobservable before a recovery start. " //$NON-NLS-1$
                            + "Check list_projects before retrying."; //$NON-NLS-1$
                    }
                    if (recoveryExpired(monitor, deadline))
                    {
                        return ""; //$NON-NLS-1$
                    }
                    startRecovery(info, scope, support, monitor, deadline);
                }
                return ""; //$NON-NLS-1$
            }
            finally
            {
                // A timed-out caller cannot release a lock owned by work still running in EDT.
                RECOVERY_LOCK.unlock();
            }
        }

        /**
         * Reads {@code projects} between two readings of the scope's pending restarts and of each project's context
         * generation: reading a later project can race with a restart of an earlier one, so the whole round is
         * fenced, not each project.
         */
        private static List<RestartSnapshot> snapshots(List<RestartProject> projects, RestartScope scope,
            RestartSupport support)
        {
            if (projects.stream().noneMatch(project -> project.info.lifecycleApplicable))
            {
                return projects.stream().map(RestartSnapshot::notApplicable).toList();
            }
            Map<RestartProject, Long> generations = new LinkedHashMap<>();
            for (RestartProject project : projects)
            {
                if (project.waiter != null)
                {
                    generations.put(project, project.waiter.lifecycleEvents());
                }
            }
            Boolean before = support.scopePending(scope);
            Map<RestartProject, Boolean> started = new LinkedHashMap<>();
            for (RestartProject project : projects)
            {
                if (project.info.lifecycleApplicable)
                {
                    started.put(project, support.contextStarted(project.info));
                }
            }
            Boolean after = support.scopePending(scope);
            Boolean pending = pendingAcrossRead(before, after);
            boolean unproven = !scope.receiptsRecorded() || scope.failure.get().hasForeignCompletion();
            List<RestartSnapshot> snapshots = new ArrayList<>();
            for (RestartProject project : projects)
            {
                snapshots.add(project.info.lifecycleApplicable
                    ? judge(project, generations.get(project), started.get(project), pending, unproven)
                    : RestartSnapshot.notApplicable(project));
            }
            return snapshots;
        }

        private static boolean recoveryExpired(IProgressMonitor monitor, long deadline)
        {
            return monitor.isCanceled() || System.nanoTime() >= deadline;
        }

        private static boolean stillStopped(ProjectCleanInfo info, RestartSupport support)
        {
            IProject project = info.project;
            return info.dtProject != null && project != null && project.exists() && project.isOpen()
                && Boolean.FALSE.equals(support.contextStarted(info));
        }

        private static void startRecovery(ProjectCleanInfo info, RestartScope scope, RestartSupport support,
            IProgressMonitor monitor, long deadline) throws InterruptedException
        {
            RestartProject candidate = scope.siblings.stream().filter(member -> member.info == info)
                .findFirst().orElseThrow();
            if (!candidate.canRecover())
            {
                return;
            }
            CleanRestartEpoch owner = candidate.recoveryOwner;
            var request = new WorkspaceProjectStartRequest(info.project, ProjectStartType.CLEAN_IMPORT);
            var attempt = owner.beginRecovery(info.name, request);
            if (attempt == null)
            {
                return;
            }
            boolean completed = false;
            try
            {
                if (support.recover(info, request, monitor) == info.dtProject)
                {
                    long remaining = Math.max(0L, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()));
                    completed = support.awaitStarted(attempt, remaining);
                }
            }
            finally
            {
                owner.endRecovery(attempt, completed);
            }
        }

        private static Boolean pendingAcrossRead(Boolean before, Boolean after)
        {
            if (Boolean.TRUE.equals(before) || Boolean.TRUE.equals(after))
            {
                return Boolean.TRUE;
            }
            return before == null || after == null ? null : Boolean.FALSE;
        }

        /** What one reading of a project's context proves, given the generation it was read in. */
        private static RestartSnapshot judge(RestartProject project, Long generation, Boolean observed,
            Boolean pending, boolean unproven)
        {
            Boolean started = observed;
            if (generation == null)
            {
                if (Boolean.TRUE.equals(started))
                {
                    // No lifecycle listener: this STARTED cannot be tied to a context generation, so it can be the
                    // context from before the clean, or one that a later restart has already replaced.
                    started = null;
                }
            }
            else if (generation.longValue() != project.waiter.lifecycleEvents())
            {
                started = null; // The readings belong to different lifecycle generations.
            }
            if (Boolean.TRUE.equals(started) && (unproven || !project.confirmed()))
            {
                started = null;
            }
            return new RestartSnapshot(project, started, pending, generation);
        }
    }

    /** Do not probe, wait or admit recovery after the caller abandoned the operation. */
    private static void checkInterrupted() throws InterruptedException
    {
        if (Thread.currentThread().isInterrupted())
        {
            throw new InterruptedException("Project clean verification interrupted"); //$NON-NLS-1$
        }
    }

    private static long remainingMs(long deadline, RestartSupport support)
    {
        return Math.max(0L, TimeUnit.NANOSECONDS.toMillis(deadline - support.nanoTime()));
    }

    /** The real time a platform step may take for {@code budgetMs} ({@link #realTimeAllowance}); none when spent. */
    private static long realTimeMs(long budgetMs)
    {
        return budgetMs <= 0 ? budgetMs : realTimeAllowance.applyAsLong(budgetMs);
    }

    /**
     * Widens {@link #realTimeAllowance} and answers the one it replaces - for a test on a synthetic clock, which puts
     * the original back afterwards.
     */
    static LongUnaryOperator useRealTimeAllowance(LongUnaryOperator allowance)
    {
        LongUnaryOperator previous = realTimeAllowance;
        realTimeAllowance = allowance;
        return previous;
    }

    private static <T> T probe(long timeoutMs, Supplier<T> read, T unknown)
    {
        try
        {
            return PLATFORM.call(realTimeMs(timeoutMs), read);
        }
        catch (TimeoutException e)
        {
            return unknown;
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            return unknown;
        }
    }

    /** How many times one reading of the scope is taken again because the scope grew while it was read. */
    private static final int SCOPE_READ_ROUNDS = 3;

    /** Every fact this call has established so far, and the only builder of a result after CLEAN_BUILD. */
    private static final class CleanReport
    {
        private static final String PHASE_LIFECYCLE = "lifecycleRestart"; //$NON-NLS-1$
        private static final String PHASE_DERIVED_DATA = "derivedData"; //$NON-NLS-1$

        final CleanCollection collection;
        final RestartScope scope;
        /** Set at the commit point right before the first CLEAN_BUILD: until then the call has provably changed nothing. */
        boolean committed;
        boolean cleanCompleted;
        /** The targets whose CLEAN_BUILD returned, in order; written by the clean job, read by the caller. */
        final List<String> cleaned = new java.util.concurrent.CopyOnWriteArrayList<>();
        /** Null until the restart request/job wait has run. */
        Boolean restartJobsFinished;
        /** The latest reading of every project of the scope; empty until one was taken. */
        List<RestartSnapshot> snapshots = List.of();
        /** The stopped dependents this call tried to start again. */
        final List<ProjectCleanInfo> recoveryAttempted = new ArrayList<>();
        boolean recoveryFinished = true;
        String recoveryNote = ""; //$NON-NLS-1$
        final Map<String, String> derivedData = new LinkedHashMap<>();
        final List<String> dependentsStillBuilding = new ArrayList<>();

        CleanReport(CleanCollection collection, RestartScope scope)
        {
            this.collection = collection;
            this.scope = scope;
        }

        /** Records a reading; an idle reading cannot replace a quiet window that did not complete. */
        void observe(List<RestartSnapshot> latest)
        {
            snapshots = latest.stream().map(snapshot -> {
                boolean recoveryPending = !recoveryFinished && recoveryAttempted.contains(snapshot.project.info);
                return Boolean.TRUE.equals(restartJobsFinished) && !recoveryPending
                    ? snapshot : snapshot.withUnconfirmedQuiescence();
            }).toList();
        }

        boolean incomplete()
        {
            return snapshots.stream().anyMatch(RestartSnapshot::incomplete);
        }

        private List<String> recovered()
        {
            List<String> recovered = new ArrayList<>();
            for (RestartSnapshot snapshot : snapshots)
            {
                if (recoveryAttempted.contains(snapshot.project.info) && !snapshot.incomplete())
                {
                    recovered.add(snapshot.project.info.name);
                }
            }
            return recovered;
        }

        /** The failure of a restart job that concerns the scope as it is now, or null. */
        private String restartFailure()
        {
            if (Thread.currentThread().isInterrupted())
            {
                return null;
            }
            RestartJobFailureSignal failure = scope.failure.get();
            if (failure == null || !failure.hasFailed())
            {
                return null;
            }
            String text = failure.getFailure();
            return text == null ? "unknown restart job failure" : text; //$NON-NLS-1$
        }

        String lifecycleError()
        {
            List<String> incomplete = new ArrayList<>();
            List<String> unobserved = new ArrayList<>();
            for (RestartSnapshot snapshot : snapshots)
            {
                if (snapshot.incomplete())
                {
                    incomplete.add(snapshot.project.info.name);
                    if (snapshot.project.waiter == null)
                    {
                        unobserved.add(snapshot.project.info.name);
                    }
                }
            }
            return error(PHASE_LIFECYCLE,
                "CLEAN_BUILD completed, but lifecycleRestart is not confirmed for " //$NON-NLS-1$
                + incomplete + ": " + restartStates() + ". " //$NON-NLS-1$ //$NON-NLS-2$
                + McpConstants.OUTCOME_UNKNOWN + " " //$NON-NLS-1$
                + (unobserved.isEmpty() ? "" //$NON-NLS-1$
                    : "No lifecycle listener could be registered for " + unobserved //$NON-NLS-1$
                    + ", so a started context cannot be told from the one before the clean. ") //$NON-NLS-1$
                + "Recovery was not attempted for pending or unobservable restarts. " //$NON-NLS-1$
                + "Do not repeat clean; wait for EDT to finish or restart EDT if it stays stuck. " //$NON-NLS-1$
                + BmActivityReader.withGateHint("Use list_projects for available state; it does not expose the " //$NON-NLS-1$
                    + "context phase.")); //$NON-NLS-1$
        }

        /**
         * Every project of the scope is confirmed, but an open project that declares a target as its base is not
         * started (or whether it is could not be read): it is named with the unconfirmed projects.
         */
        String dependentsNotStarted(Map<String, Boolean> unstarted)
        {
            if (unstarted != null)
            {
                List<RestartSnapshot> all = new ArrayList<>(snapshots);
                unstarted.forEach((name, started) -> all.add(new RestartSnapshot(new RestartProject(
                    new ProjectCleanInfo(null, null, name), null), started, Boolean.FALSE, null)));
                snapshots = all;
            }
            return error(PHASE_LIFECYCLE, "CLEAN_BUILD completed and the restart of " //$NON-NLS-1$
                + scope.all().stream().map(project -> project.info.name).toList() + " was confirmed, but " //$NON-NLS-1$
                + (unstarted == null
                    ? "the contexts of the projects based on the cleaned ones could not be read" //$NON-NLS-1$
                    : "projects based on the cleaned ones have no running context: " + restartStates()) //$NON-NLS-1$
                + ". EDT had no context of theirs to restart, so this clean cannot bring them back. " //$NON-NLS-1$
                + "Wait for list_projects to report them 'ready', or close and reopen them in EDT; " //$NON-NLS-1$
                + "clean again only if they still need it."); //$NON-NLS-1$
        }

        /** Retain only facts already established; interruption must not trigger another platform read. */
        String interrupted()
        {
            return interrupted(!committed);
        }

        private String interrupted(boolean nothingIssued)
        {
            Thread.currentThread().interrupt();
            try
            {
                if (nothingIssued)
                {
                    return cleanBuildNotStarted("the waiting thread was interrupted").toJson(); //$NON-NLS-1$
                }
                return error(PHASE_LIFECYCLE,
                    "Project clean verification was interrupted. " + McpConstants.OUTCOME_UNKNOWN //$NON-NLS-1$
                    + " Do not repeat clean; check list_projects and wait for EDT to finish.", //$NON-NLS-1$
                    cleanCompleted, cleaned);
            }
            finally
            {
                Thread.currentThread().interrupt();
            }
        }

        /**
         * The restart an earlier CLEAN_BUILD of this call caused did not end within the budget, so the CLEAN_BUILD
         * of {@code next} and of every target behind it was not issued.
         */
        String restartsNotDrained(ProjectCleanInfo next)
        {
            List<String> notCleaned = new ArrayList<>(collection.projectNamesList);
            notCleaned.removeAll(cleaned);
            return error(PHASE_LIFECYCLE, "CLEAN_BUILD completed for " + cleaned //$NON-NLS-1$
                + ", but the restart it caused was not confirmed finished within the call budget: " //$NON-NLS-1$
                + restartStates() + ". No CLEAN_BUILD was issued for " + notCleaned //$NON-NLS-1$
                + " (the call ended ahead of '" + next.name //$NON-NLS-1$
                + "'): a restart still in flight could be taken for theirs. " //$NON-NLS-1$
                + McpConstants.OUTCOME_UNKNOWN
                + " Do not repeat clean; wait for EDT to finish or restart EDT if it stays stuck, " //$NON-NLS-1$
                + "then clean the projects that were left out if they still need it.", false, cleaned); //$NON-NLS-1$
        }

        String derivedDataError()
        {
            return error(PHASE_DERIVED_DATA,
                "CLEAN_BUILD completed and contexts restarted; revalidation is unconfirmed: " //$NON-NLS-1$
                + derivedData + ". Do not repeat clean; wait for EDT to finish " //$NON-NLS-1$
                + "or restart EDT if it stays stuck."); //$NON-NLS-1$
        }

        /** The clean phase itself threw after it began: whether a CLEAN_BUILD ran is not known. */
        String cleanPhaseFailed(Exception e)
        {
            return ToolResult.errorWithUnknownMutationOutcome("The clean build phase failed: " //$NON-NLS-1$
                + PlatformFailures.describe(e) + ". " + McpConstants.OUTCOME_UNKNOWN //$NON-NLS-1$
                + " Do not repeat clean; wait for EDT or restart EDT.").toJson(); //$NON-NLS-1$
        }

        String unverified(Exception e)
        {
            return error(null, "CLEAN_BUILD completed, but completion could not be verified: " //$NON-NLS-1$
                + e.getMessage() + ". Do not repeat clean; wait for EDT or restart EDT."); //$NON-NLS-1$
        }

        private List<Map<String, Object>> restartStates()
        {
            List<Map<String, Object>> states = new ArrayList<>();
            for (RestartSnapshot snapshot : snapshots)
            {
                if (snapshot.incomplete())
                {
                    states.add(snapshot.state());
                }
            }
            return states;
        }

        /** An error after CLEAN_BUILD: the same facts whichever phase could not be confirmed. */
        private String error(String phase, String text)
        {
            return error(phase, text, true, collection.projectNamesList);
        }

        private String error(String phase, String text, boolean allCleaned, List<String> cleanedProjects)
        {
            String message = text + recoveryNote;
            if (Thread.currentThread().isInterrupted())
            {
                message += " The waiting thread was interrupted; EDT work may continue."; //$NON-NLS-1$
            }
            ToolResult result = ToolResult.errorWithUnknownMutationOutcome(message)
                .put("cleanBuildCompleted", allCleaned) //$NON-NLS-1$
                .put(PROJECTS_CLEANED, cleanedProjects.size())
                .put(PROJECTS, new ArrayList<>(cleanedProjects));
            if (phase != null)
            {
                result.put("phase", phase); //$NON-NLS-1$
            }
            appendRestartStates(result);
            if (restartJobsFinished != null)
            {
                result.put("restartJobsFinished", restartJobsFinished); //$NON-NLS-1$
            }
            if (PHASE_LIFECYCLE.equals(phase) || !recoveryAttempted.isEmpty())
            {
                result.put(RECOVERED, recovered());
            }
            String restartFailure = restartFailure();
            if (restartFailure != null)
            {
                result.put(RESTART_FAILURE, restartFailure);
            }
            if (!derivedData.isEmpty())
            {
                result.put("derivedData", derivedData) //$NON-NLS-1$ // NOSONAR result key, not the PHASE_DERIVED_DATA phase value
                    .put(DEPENDENTS_STILL_BUILDING, dependentsStillBuilding);
            }
            return result.toJson();
        }

        private void appendRestartStates(ToolResult result)
        {
            if (snapshots.isEmpty())
            {
                return;
            }
            List<String> notRestarted = new ArrayList<>();
            Map<String, Object> waits = new LinkedHashMap<>();
            for (RestartSnapshot snapshot : snapshots)
            {
                RestartProject project = snapshot.project;
                waits.put(project.info.name,
                    project.waitCompleted == null ? "unavailable" : project.waitCompleted); //$NON-NLS-1$
                if (snapshot.incomplete())
                {
                    notRestarted.add(project.info.name);
                }
            }
            result.put("notRestarted", notRestarted) //$NON-NLS-1$
                .put("restartStates", restartStates()) //$NON-NLS-1$
                .put("lifecycleWaits", waits); //$NON-NLS-1$
        }

        String success()
        {
            return cleanCompletedResult(collection.projectNamesList, collection.skippedUnstarted,
                dependentsStillBuilding, recovered(), restartFailure(), !recoveryAttempted.isEmpty(),
                scope.all().stream().anyMatch(project -> project.info.lifecycleApplicable));
        }
    }

    /**
     * One reading of a project: whether its context is started, whether anything in the call's scope is about
     * to restart, and the lifecycle generation both were read in ({@code null} when the project has no
     * lifecycle listener, which is why such a project is never read as started).
     */
    private static final class RestartSnapshot
    {
        final RestartProject project;
        final Boolean started;
        final Boolean pending;
        final Long generation;

        RestartSnapshot(RestartProject project, Boolean started, Boolean pending, Long generation)
        {
            this.project = project;
            this.started = started;
            this.pending = pending;
            this.generation = generation;
        }

        /** A plain Eclipse project has no EDT context to restart. */
        static RestartSnapshot notApplicable(RestartProject project)
        {
            return new RestartSnapshot(project, true, false, null);
        }

        static RestartSnapshot unknown(RestartProject project)
        {
            return new RestartSnapshot(project, null, null, null);
        }

        RestartSnapshot withUnconfirmedQuiescence()
        {
            if (!project.info.lifecycleApplicable)
            {
                return this;
            }
            return new RestartSnapshot(project, started, Boolean.TRUE.equals(pending) ? Boolean.TRUE : null, generation);
        }

        Map<String, Object> state()
        {
            Map<String, Object> state = new LinkedHashMap<>();
            state.put("project", project.info.name); //$NON-NLS-1$
            state.put("contextStarted", //$NON-NLS-1$
                started == null ? "unknown" : started); //$NON-NLS-1$
            state.put("restartPending", //$NON-NLS-1$
                pending == null ? "unknown" : pending); //$NON-NLS-1$
            return state;
        }

        boolean pendingOrUnknown()
        {
            return !Boolean.FALSE.equals(pending);
        }

        boolean incomplete()
        {
            return !Boolean.TRUE.equals(started) || pendingOrUnknown();
        }

        /** Whether this and {@code earlier} both confirm the project in one and the same context generation. */
        boolean sameConfirmedContext(RestartSnapshot earlier)
        {
            if (earlier == null || earlier.incomplete() || incomplete())
            {
                return false;
            }
            return !project.info.lifecycleApplicable
                || generation != null && generation.equals(earlier.generation);
        }
    }

    private static String dependentSettleNote(List<String> dependentsStillBuilding)
    {
        if (dependentsStillBuilding.isEmpty())
        {
            return ""; //$NON-NLS-1$
        }
        return " Dependent project(s) restarted by this clean had not settled when the wait ended: " //$NON-NLS-1$
            + String.join(", ", dependentsStillBuilding) //$NON-NLS-1$
            + ". Wait for list_projects to report them 'ready' before relying on their model."; //$NON-NLS-1$
    }

    /**
     * Resolves the projects to clean (read-only): for a named project it validates
     * existence/open state, otherwise it collects every open EDT project. Builds the
     * parallel work lists used by the clean phases. Performs no clean build.
     *
     * @param projectName name of the project to clean (null/empty for all projects)
     * @param dtProjectManager the DT project manager (may be null)
     * @return a {@link CleanCollection} holding the work lists, or one whose
     *     {@code error} is a {@link ToolResult#error} JSON payload when the named
     *     project does not exist or is closed
     */
    private static CleanCollection collectProjectsToClean(String projectName,
        IDtProjectManager dtProjectManager)
    {
        CleanCollection collection = new CleanCollection();

        if (projectName != null && !projectName.isEmpty())
        {
            collectNamedProject(projectName, dtProjectManager, collection);
        }
        else
        {
            collectAllEdtProjects(dtProjectManager, collection);
        }

        return collection;
    }

    /**
     * Resolves a single named project into {@code collection}: validates that it exists and is open,
     * then records it with its DT project (or {@code null} when the manager is unavailable). On a
     * missing/closed project it sets {@code collection.error} to the same JSON payload as the original
     * inline block and leaves the work lists empty.
     *
     * @param projectName       the requested project name (non-empty)
     * @param dtProjectManager  the DT project manager (may be {@code null})
     * @param collection        the accumulator to populate (mutated)
     */
    private static void collectNamedProject(String projectName, IDtProjectManager dtProjectManager,
        CleanCollection collection)
    {
        ProjectContext ctx = ProjectContext.of(projectName);
        collectResolvedNamedProject(projectName, ctx.project(), ctx.exists(), ctx.isOpen(),
            dtProjectManager, platformSettle(dtProjectManager), collection);
    }

    /**
     * Validates and records one RESOLVED named project, or refuses it.
     *
     * <p>Split from {@link ProjectContext#of} above so every verdict below it - closed, missing,
     * un-started, cleanable - is exercisable headless. Only the three lines that turn a NAME into
     * a handle are outside this seam.
     *
     * @param projectName      the requested project name (non-empty)
     * @param project          the resolved project handle (may be {@code null})
     * @param exists           whether the workspace holds it
     * @param isOpen           whether it is open
     * @param dtProjectManager the DT project manager (may be {@code null})
     * @param settle           waits out a context that is restarting before a refusal
     * @param collection       the accumulator to populate (mutated)
     */
    static void collectResolvedNamedProject(String projectName, IProject project, boolean exists,
        boolean isOpen, IDtProjectManager dtProjectManager, IDtProjectSettle settle,
        CleanCollection collection)
    {
        if (!exists)
        {
            collection.error = ToolResult.error(ProjectContext.notFoundMessage(projectName)).toJson();
            return;
        }

        if (!isOpen)
        {
            collection.error = ToolResult.error("Project is closed: " + projectName).toJson(); //$NON-NLS-1$
            return;
        }

        IDtProject dtProject = dtProjectManager != null ?
            dtProjectManager.getDtProject(project) : null;

        collectNamedObservation(projectName, project, dtProject, dtProjectManager != null,
            ProjectStateChecker.hasBmModelProjectNature(project), settle, collection);
    }

    /**
     * Records one RESOLVED named project into {@code collection}, or refuses it because EDT never
     * started it.
     *
     * @param projectName      the requested project name (non-empty)
     * @param project          the resolved project handle
     * @param dtProject        the DT project EDT reports for it, or {@code null}
     * @param managerAvailable whether {@code IDtProjectManager} answered at all
     * @param hasV8Nature      whether the project carries a BM-model nature ({@code null} when the
     *                         natures could not be read)
     * @param settle           waits out a context that is restarting before a refusal
     * @param collection       the accumulator to populate (mutated)
     */
    static void collectNamedObservation(String projectName, IProject project, IDtProject dtProject,
        boolean managerAvailable, Boolean hasV8Nature, IDtProjectSettle settle,
        CleanCollection collection)
    {
        IDtProject resolved = dtProject;
        if (resolved == null && managerAvailable && Boolean.TRUE.equals(hasV8Nature))
        {
            // Asked again over a short window before refusing: a context being disposed and
            // restarted has no DT project for a moment, and that transient is not the permanent
            // "EDT never started this project" the refusal below describes. The settle is paid
            // ONLY on the path that would otherwise refuse - so gated on the same three facts as
            // the refusal itself: a plain Eclipse project, or one whose natures could not be
            // read, is never refused and must not pay ten seconds for a verdict it cannot get.
            resolved = settle.awaitDtProject(project);
        }

        String refusal = unstartedProjectRefusalOrNull(projectName, managerAvailable,
            resolved != null, hasV8Nature);
        if (refusal != null)
        {
            collection.error = ToolResult.error(refusal).toJson();
            return;
        }

        collection.projectsToClean.add(new ProjectCleanInfo(project, resolved, projectName,
            resolved != null || !Boolean.FALSE.equals(hasV8Nature)));
        collection.projectNamesList.add(projectName);
    }

    /**
     * The production settle: re-asks {@code IDtProjectManager} until it answers or the bound
     * elapses.
     *
     * @param dtProjectManager the DT project manager (may be {@code null})
     * @return the settle to use
     */
    private static IDtProjectSettle platformSettle(IDtProjectManager dtProjectManager)
    {
        return project -> {
            if (dtProjectManager == null || project == null)
            {
                return null;
            }
            long deadline = System.currentTimeMillis() + DT_PROJECT_SETTLE_TIMEOUT_MS;
            while (System.currentTimeMillis() < deadline)
            {
                try
                {
                    Thread.sleep(DT_PROJECT_SETTLE_POLL_MS);
                }
                catch (InterruptedException e)
                {
                    Thread.currentThread().interrupt();
                    return null;
                }
                IDtProject dtProject = dtProjectManager.getDtProject(project);
                if (dtProject != null)
                {
                    return dtProject;
                }
            }
            return null;
        };
    }

    /**
     * The refusal for a project EDT never started, or {@code null} when the clean may proceed.
     *
     * <p>A clean of such a project does refresh its files and schedule an Eclipse CLEAN_BUILD, but
     * both the lifecycle-restart wait and the derived-data wait are SKIPPED - not exhausted,
     * skipped, because the object they wait on does not exist - so "Clean and revalidation
     * completed" would describe work that never happened (issue #647). The sibling tools already
     * refuse on exactly this predicate ({@code revalidate_objects},
     * {@code translate_configuration}).
     *
     * <p>Refused only when all three hold: the manager ANSWERED (a manager we could not ask is not
     * evidence of anything), it reported no DT project, and the project carries a BM-model nature
     * (a plain Eclipse project never had a DT project and stays out of scope exactly as before).
     *
     * @param projectName      the project the caller named
     * @param managerAvailable whether {@code IDtProjectManager} answered at all
     * @param dtProjectPresent whether it reported a DT project
     * @param hasV8Nature      whether the project carries a BM-model nature ({@code null} when the
     *                         natures could not be read)
     * @return the refusal text, or {@code null} when the clean may proceed
     */
    static String unstartedProjectRefusalOrNull(String projectName, boolean managerAvailable,
        boolean dtProjectPresent, Boolean hasV8Nature)
    {
        if (!ProjectStateChecker.isUnstartedEdtProject(managerAvailable, dtProjectPresent, hasV8Nature))
        {
            return null;
        }
        return "Not an EDT project: " + projectName //$NON-NLS-1$
            + ". EDT has not started this project right now (no DtProject), so there is nothing " //$NON-NLS-1$
            + "to rebuild " //$NON-NLS-1$
            + "and a clean would report success over work that never happened. If it was just " //$NON-NLS-1$
            + "imported, wait for list_projects to report it 'ready'; otherwise close and reopen " //$NON-NLS-1$
            + "the project in EDT, or import it again."; //$NON-NLS-1$
    }

    /**
     * Collects every open EDT project into {@code collection} (the "clean all" path). Refuses when the
     * DT project manager is unavailable; otherwise each DT project whose workspace project exists and
     * is open is recorded. An unreadable workspace collection refuses before any clean is issued.
     *
     * @param dtProjectManager  the DT project manager (may be {@code null})
     * @param collection        the accumulator to populate (mutated)
     */
    private static void collectAllEdtProjects(IDtProjectManager dtProjectManager, CleanCollection collection)
    {
        collectAllEdtProjects(dtProjectManager, collection, ProjectContext::allProjects);
    }

    /**
     * The "clean all" collection with the workspace enumeration supplied rather than read, so the
     * skipped-project scan is exercisable headless.
     *
     * @param dtProjectManager   the DT project manager (may be {@code null})
     * @param collection         the accumulator to populate (mutated)
     * @param workspaceProjects  every project in the workspace, open or closed
     */
    static void collectAllEdtProjects(IDtProjectManager dtProjectManager, CleanCollection collection,
        Supplier<IProject[]> workspaceProjects)
    {
        if (dtProjectManager == null)
        {
            collection.error = collectionUnavailable().toJson();
            return;
        }
        for (IDtProject dtProject : dtProjectManager.getDtProjects())
        {
            IProject project = dtProject == null ? null : dtProject.getWorkspaceProject();
            if (project == null || project.getName() == null)
            {
                collection.error = collectionUnavailable().toJson();
                return;
            }
            if (project.isOpen())
            {
                collection.projectsToClean.add(new ProjectCleanInfo(project, dtProject, project.getName()));
                collection.projectNamesList.add(project.getName());
            }
        }
        collectSkippedProjects(collection, workspaceProjects);
    }

    private static void collectSkippedProjects(CleanCollection collection, Supplier<IProject[]> workspaceProjects)
    {
        // The enumeration above is over DT projects, so an EDT project EDT never started is not in
        // it at all - and 'clean all' used to answer "completed" without ever mentioning it. Name
        // the ones it skipped instead of leaving them out of the account (issue #647).
        List<String> openV8Projects = new ArrayList<>();
        for (IProject project : workspaceProjects.get())
        {
            if (project == null || project.getName() == null)
            {
                collection.error = collectionUnavailable().toJson();
                return;
            }
            if (project.isOpen() && !collection.projectNamesList.contains(project.getName()))
            {
                Boolean nature = ProjectStateChecker.hasBmModelProjectNature(project);
                if (nature == null)
                {
                    collection.error = cleanBuildNotStarted("the nature of project " + project.getName() //$NON-NLS-1$
                        + " could not be read while collecting all EDT projects").toJson(); //$NON-NLS-1$
                    return;
                }
                if (nature)
                {
                    openV8Projects.add(project.getName());
                }
            }
        }
        collection.skippedUnstarted.addAll(
            unstartedProjectNames(collection.projectNamesList, openV8Projects));
    }

    /**
     * The open BM-model projects EDT has NOT started: present in the workspace, absent from the
     * DT-project enumeration the clean-all path works from.
     *
     * <p>Clean-all does not settle the way the named path does, so a project whose context is
     * mid-restart at the instant of the scan is listed as skipped although it would have answered
     * a moment later; that is accepted, because the listing is a report and not a refusal, and
     * the project can be cleaned by name once it has settled.
     *
     * @param startedProjectNames the names EDT reports a DT project for (the clean work list)
     * @param openV8ProjectNames  the names of every OPEN workspace project with a BM-model nature
     * @return the names to report as skipped, in workspace order (never {@code null})
     */
    static List<String> unstartedProjectNames(Collection<String> startedProjectNames,
        Collection<String> openV8ProjectNames)
    {
        List<String> skipped = new ArrayList<>();
        for (String name : openV8ProjectNames)
        {
            if (!startedProjectNames.contains(name))
            {
                skipped.add(name);
            }
        }
        return skipped;
    }

    /**
     * Convenience overload of {@link #cleanCompletedResult(List, List, List)} for a clean whose
     * restarted dependents all settled (an empty {@code dependentsStillBuilding}).
     *
     * @param cleanedProjects  the projects the clean phases ran for
     * @param skippedUnstarted the open BM-model projects skipped because EDT never started them
     * @return the success JSON
     */
    static String cleanCompletedResult(List<String> cleanedProjects, List<String> skippedUnstarted)
    {
        return cleanCompletedResult(cleanedProjects, skippedUnstarted, Collections.emptyList());
    }

    /**
     * Builds the completion payload.
     *
     * <p>{@code projectsCleaned} counts the projects that were actually cleaned, and nothing else:
     * a project EDT never started is named in the {@code message} as skipped rather than counted,
     * because counting it would restate the very claim issue #647 is about.
     *
     * <p>{@code dependentsStillBuilding} is always present: an empty list says every restarted
     * dependent settled, a non-empty one names each unsettled dependent with its state and adds the
     * matching sentence to the {@code message}. Production succeeds only with an empty list (#1106).
     *
     * @param cleanedProjects         the projects the clean phases ran for
     * @param skippedUnstarted        the open BM-model projects skipped because EDT never started them
     * @param dependentsStillBuilding the restarted dependents that had not settled, as
     *     {@code "Name (state)"}
     * @return the success JSON
     */
    static String cleanCompletedResult(List<String> cleanedProjects, List<String> skippedUnstarted,
        List<String> dependentsStillBuilding)
    {
        return cleanCompletedResult(cleanedProjects, skippedUnstarted, dependentsStillBuilding, List.of(), null,
            false, true);
    }

    private static String cleanCompletedResult(List<String> cleanedProjects, List<String> skippedUnstarted,
        List<String> dependentsStillBuilding, List<String> recovered, String restartFailure,
        boolean recoveryAttempted, boolean lifecycleApplicable)
    {
        String completion;
        if (cleanedProjects.isEmpty())
        {
            // A clean-all that found nothing to clean must not read as a completed clean or revalidation.
            completion = "Nothing was cleaned: no project in scope has a started EDT context."; //$NON-NLS-1$
        }
        else
        {
            completion = lifecycleApplicable ? "Clean and revalidation completed." //$NON-NLS-1$
                : "Clean completed; EDT lifecycle and derived data are not applicable " //$NON-NLS-1$
                    + "to this Eclipse project."; //$NON-NLS-1$
        }
        StringBuilder message = new StringBuilder(completion);
        if (!skippedUnstarted.isEmpty())
        {
            message.append(" Skipped ").append(skippedUnstarted.size()) //$NON-NLS-1$
                .append(skippedUnstarted.size() == 1 ? " project that EDT has not started " //$NON-NLS-1$
                    : " projects that EDT has not started ") //$NON-NLS-1$
                .append("(no DtProject), so nothing was rebuilt for them: ") //$NON-NLS-1$
                .append(String.join(", ", skippedUnstarted)) //$NON-NLS-1$
                .append(". Wait for list_projects to report them 'ready', or close and reopen " //$NON-NLS-1$
                    + "them in EDT."); //$NON-NLS-1$
        }
        message.append(dependentSettleNote(dependentsStillBuilding));
        if (restartFailure != null)
        {
            message.append(" Project services restart reported: ").append(restartFailure) //$NON-NLS-1$
                .append(recoveryAttempted ? ". Back after this call's recovery attempt: " //$NON-NLS-1$
                    + String.join(", ", recovered) //$NON-NLS-1$
                    : ". Every context was confirmed restarted afterwards."); //$NON-NLS-1$
        }
        ToolResult result = ToolResult.success();
        if (restartFailure != null)
        {
            result.put(RESTART_FAILURE, restartFailure);
        }
        if (recoveryAttempted)
        {
            result.put(RECOVERED, recovered);
        }
        return result
            .put(PROJECTS_CLEANED, cleanedProjects.size())
            .put(PROJECTS, cleanedProjects)
            .put(DEPENDENTS_STILL_BUILDING, dependentsStillBuilding)
            .put("message", message.toString()) //$NON-NLS-1$
            .toJson();
    }

    /** Captures the same direct-dependent scope EDT will stop, before any clean build runs. */
    static RestartScope registerRestartWaiters(List<ProjectCleanInfo> projects,
        Function<IDtProject, Collection<IDtProject>> restartScope,
        Function<IDtProject, ProjectRestartWaiter> prepare)
    {
        return registerRestartWaiters(new RestartScope(), projects, restartScope, prepare);
    }

    private static RestartScope registerRestartWaiters(RestartScope scope, List<ProjectCleanInfo> projects,
        Function<IDtProject, Collection<IDtProject>> restartScope,
        Function<IDtProject, ProjectRestartWaiter> prepare)
    {
        Map<String, ProjectCleanInfo> targets = new LinkedHashMap<>();
        Map<String, ProjectCleanInfo> siblings = new LinkedHashMap<>();
        for (ProjectCleanInfo info : projects)
        {
            targets.putIfAbsent(info.name, info);
        }
        discoverSiblings(scope, targets, siblings, restartScope);
        try
        {
            for (ProjectCleanInfo info : targets.values())
            {
                scope.targets.add(scope.watch(info, info.dtProject == null ? null : prepare.apply(info.dtProject)));
            }
            for (ProjectCleanInfo info : siblings.values())
            {
                scope.siblings.add(scope.watch(info, prepare.apply(info.dtProject)));
            }
            return scope;
        }
        catch (RuntimeException e)
        {
            scope.cleanup();
            throw e;
        }
    }

    private static void discoverSiblings(RestartScope scope, Map<String, ProjectCleanInfo> targets,
        Map<String, ProjectCleanInfo> siblings, Function<IDtProject, Collection<IDtProject>> restartScope)
    {
        for (ProjectCleanInfo info : targets.values())
        {
            if (info.dtProject == null)
            {
                continue;
            }
            for (IDtProject dependent : restartScope.apply(info.dtProject))
            {
                String name = RestartSupport.graphName(dependent);
                scope.restartedBy.computeIfAbsent(info.name,
                    target -> new java.util.concurrent.CopyOnWriteArraySet<>()).add(name);
                if (!targets.containsKey(name))
                {
                    siblings.putIfAbsent(name, new ProjectCleanInfo(
                        dependent.getWorkspaceProject(), dependent, name));
                }
            }
        }
    }

    static final class RestartProject
    {
        final ProjectCleanInfo info;
        /**
         * The lifecycle listener registered before the clean, or {@code null} when none could be: without it the
         * generation of the project's context is unknowable, and the project is never confirmed as restarted.
         */
        final ProjectRestartWaiter waiter;
        Boolean waitCompleted;
        /** Earlier obligations survive a later target's CLEAN_BUILD. */
        private final List<CleanRestartEpoch> epochs = new java.util.concurrent.CopyOnWriteArrayList<>();
        private CleanRestartEpoch recoveryOwner;

        RestartProject(ProjectCleanInfo info, ProjectRestartWaiter waiter)
        {
            this.info = info;
            this.waiter = waiter;
        }

        boolean confirmed()
        {
            return !epochs.isEmpty() && epochs.stream().allMatch(epoch -> epoch.confirmed(info.name));
        }

        boolean canRecover()
        {
            return recoveryOwner != null && recoveryOwner.stranded(info.name)
                && epochs.stream().allMatch(epoch -> epoch == recoveryOwner || epoch.confirmed(info.name));
        }

        void follow(CleanRestartEpoch epoch, boolean beforeBuild)
        {
            if (epoch != null && !epochs.contains(epoch))
            {
                epochs.add(epoch);
                recoveryOwner = beforeBuild ? epoch : null;
            }
        }
    }

    /**
     * The one scope of a call. {@link #targets} and {@link #siblings} (the dependents of the targets - the
     * contexts EDT stops for the clean) are the projects whose restart and derived data the call must confirm.
     * A dependent EDT registers only after the clean began joins the siblings when a decision first reads it
     * ({@link #join}), with a listener from that moment. The related projects are a superset: additionally the
     * bases of all of them. Every restart request, restart job and job failure is judged by the related projects
     * ({@link RestartSupport#scopePending}); both sets are read again at every decision and only ever grow,
     * because a project moving between two bases can be restarted by either of them.
     *
     * <p>Read from the caller, the platform-probe worker, the recovery job and job listeners at once.
     */
    static final class RestartScope
    {
        final List<RestartProject> targets = new java.util.concurrent.CopyOnWriteArrayList<>();
        final List<RestartProject> siblings = new java.util.concurrent.CopyOnWriteArrayList<>();
        private final Map<String, ProjectCleanInfo> related = new LinkedHashMap<>();
        private final java.util.Set<String> names = new java.util.concurrent.CopyOnWriteArraySet<>();
        /** Per target, the names of the dependents EDT restarts with it, as registered or joined. */
        final Map<String, java.util.Set<String>> restartedBy = new java.util.concurrent.ConcurrentHashMap<>();
        /** Set by {@link #cleanup()}: a reading that outlived the call must not register another listener. */
        private boolean closed;
        /** The restart-job evidence of this call, filtered by {@link #names()}. */
        final AtomicReference<RestartJobFailureSignal> failure = new AtomicReference<>();

        List<RestartProject> all()
        {
            List<RestartProject> all = new ArrayList<>(targets);
            all.addAll(siblings);
            return all;
        }

        RestartProject watch(ProjectCleanInfo info, ProjectRestartWaiter waiter)
        {
            names.add(info.name);
            RestartJobFailureSignal signal = failure.get();
            if (waiter != null && signal != null)
            {
                waiter.observeClean(signal::lifecycleEvent);
            }
            return new RestartProject(info, waiter);
        }

        private final Map<String, CleanRestartEpoch> builds = new LinkedHashMap<>();

        synchronized boolean receiptsRecorded()
        {
            return builds.values().stream().allMatch(epoch -> epoch == null || epoch.recorded());
        }

        synchronized void cleanBegins(ProjectCleanInfo target, CleanRestartEpoch epoch)
        {
            builds.put(target.name, epoch);
            java.util.Set<String> dependents = restartedBy.getOrDefault(target.name, java.util.Set.of());
            for (RestartProject project : all())
            {
                if (project.info.name.equals(target.name) || dependents.contains(project.info.name))
                {
                    project.follow(epoch, true);
                }
            }
        }

        /**
         * Adds the dependents the targets have NOW and the call does not confirm yet to the projects whose restart
         * and derived data it confirms, each with a lifecycle listener registered here. One whose listener cannot
         * be registered joins without it and is therefore never confirmed.
         */
        synchronized void join(Collection<ProjectCleanInfo> dependents,
            Function<IDtProject, ProjectRestartWaiter> prepare)
        {
            if (closed)
            {
                return;
            }
            for (ProjectCleanInfo info : dependents)
            {
                RestartProject existing = all().stream().filter(project -> project.info.name.equals(info.name))
                    .findFirst().orElse(null);
                if (existing != null)
                {
                    attachOwners(existing);
                    continue;
                }
                ProjectRestartWaiter waiter = null;
                try
                {
                    waiter = info.dtProject == null ? null : prepare.apply(info.dtProject);
                }
                catch (RuntimeException e)
                {
                    Log.warning("Could not watch the restart of '" + info.name //$NON-NLS-1$
                        + "': " + e.getMessage()); //$NON-NLS-1$
                }
                RestartProject project = watch(info, waiter);
                attachOwners(project);
                siblings.add(project);
            }
        }

        private void attachOwners(RestartProject project)
        {
            for (var entry : builds.entrySet())
            {
                if (restartedBy.getOrDefault(entry.getKey(), java.util.Set.of()).contains(project.info.name))
                {
                    // Record what this owner owes. Its OK status alone cannot discharge a dependent.
                    project.follow(entry.getValue(), false);
                }
            }
        }

        /** Adds projects to the scope; the first registration of a name is kept. */
        synchronized void admit(Collection<ProjectCleanInfo> projects)
        {
            for (ProjectCleanInfo info : projects)
            {
                related.putIfAbsent(info.name, info);
                names.add(info.name);
            }
        }

        /** Every project of the scope: the targets and their dependents first, then what was admitted since. */
        synchronized List<ProjectCleanInfo> related()
        {
            Map<String, ProjectCleanInfo> union = new LinkedHashMap<>();
            for (RestartProject project : all())
            {
                union.putIfAbsent(project.info.name, project.info);
            }
            for (ProjectCleanInfo info : related.values())
            {
                union.putIfAbsent(info.name, info);
            }
            return new ArrayList<>(union.values());
        }

        /** The names every piece of restart evidence is filtered by. */
        Collection<String> names()
        {
            return List.copyOf(names);
        }

        void cleanup()
        {
            List<RestartProject> registered;
            synchronized (this)
            {
                closed = true;
                registered = all();
            }
            try
            {
                for (RestartProject project : registered)
                {
                    if (project.waiter != null)
                    {
                        project.waiter.cleanup();
                    }
                }
            }
            finally
            {
                RestartJobFailureSignal signal = failure.get();
                if (signal != null)
                {
                    signal.close();
                }
            }
        }
    }

    /** A definite graph answer: registration and parent are distinct (a configuration has no parent). */
    record RegisteredParent(boolean registered, String name)
    {
    }

    /** P7's candidate state; closed projects need no graph, dependency or context reading. */
    record DependentCandidate(boolean open, RegisteredParent parent, Boolean started)
    {
    }

    /** Both the refusals and the complete candidate reading on which their absence rests. */
    record DependentReading(Map<String, Boolean> unstarted, Map<String, DependentCandidate> candidates)
    {
    }

    /** Platform adapter: the same operations are substituted by the lifecycle integration tests. */
    static class RestartSupport
    {
        private final IDtProjectManager manager;
        private final IWorkspaceOrchestrator workspace;
        private final IDtProjectResourceLifecycleBootstrap bootstrap;
        RestartSupport(IDtProjectManager manager, IWorkspaceOrchestrator workspace)
        {
            this(manager, workspace, null);
        }

        RestartSupport(IDtProjectManager manager, IWorkspaceOrchestrator workspace,
            IDtProjectResourceLifecycleBootstrap bootstrap)
        {
            this.manager = manager;
            this.workspace = workspace;
            this.bootstrap = bootstrap;
        }

        Collection<IDtProject> dependents(IDtProject project)
        {
            return manager == null ? Collections.emptyList() : manager.getDependentProjects(project);
        }

        /**
         * The projects whose restart requests and restart jobs concern this call, read from EDT's project graph as
         * it is NOW: everything already in the scope, the dependents the targets have at this moment, and the
         * bases of all of them, transitively. A registered project is asked for its base the way EDT restarts by
         * it ({@code findParentProject}); a project that is not registered - its context is stopped, which is
         * exactly the state of a recovery candidate - is asked through its manifest, the only place a base that
         * changed during CLEAN_BUILD can be read from then.
         *
         * <p>A missing manifest strands the project (#789). An existing manifest that cannot be read
         * could declare a new base and makes the scope unknown.
         */
        List<ProjectCleanInfo> relatedProjects(RestartScope scope)
        {
            scope.join(currentDependents(scope), this::prepare);
            Map<String, ProjectCleanInfo> related = new LinkedHashMap<>();
            for (ProjectCleanInfo info : scope.related())
            {
                related.put(info.name, info);
            }
            if (manager == null)
            {
                return new ArrayList<>(related.values()); // Queue and job evidence is checked separately.
            }
            java.util.Deque<ProjectCleanInfo> unvisited = new java.util.ArrayDeque<>(related.values());
            while (!unvisited.isEmpty())
            {
                ProjectCleanInfo base = baseOf(unvisited.poll(), related);
                if (base != null && related.putIfAbsent(base.name, base) == null)
                {
                    unvisited.add(base);
                }
            }
            return new ArrayList<>(related.values());
        }

        /**
         * The dependents the targets have right now, by EDT's project graph - the projects a restart of a target
         * stops and starts with it. Also records them per target ({@link RestartScope#restartedBy}).
         */
        List<ProjectCleanInfo> currentDependents(RestartScope scope)
        {
            Map<String, ProjectCleanInfo> dependents = new LinkedHashMap<>();
            if (manager == null)
            {
                return new ArrayList<>();
            }
            for (RestartProject target : scope.targets)
            {
                IDtProject current = target.info.lifecycleApplicable ? registered(target.info) : null;
                if (current != null)
                {
                    java.util.Set<String> currentNames = new java.util.LinkedHashSet<>();
                    for (IDtProject dependent : manager.getDependentProjects(current))
                    {
                        String name = graphName(dependent);
                        currentNames.add(name);
                        dependents.putIfAbsent(name, new ProjectCleanInfo(
                            dependent.getWorkspaceProject(), dependent, name));
                    }
                    scope.restartedBy.put(target.info.name, currentNames);
                }
            }
            return new ArrayList<>(dependents.values());
        }

        /** The name of a project EDT's graph returned; a graph entry without one is an unknown reading (I9). */
        private static String graphName(IDtProject project)
        {
            String name = project == null ? null : project.getName();
            if (name == null)
            {
                throw new IllegalStateException("EDT's project graph returned a project without a name"); //$NON-NLS-1$
            }
            return name;
        }

        private IDtProject registered(ProjectCleanInfo info)
        {
            return info.project == null ? null : manager.getDtProject(info.project);
        }

        /** The base of {@code info} right now, or null when it has none or the base is already in the scope. */
        private ProjectCleanInfo baseOf(ProjectCleanInfo info, Map<String, ProjectCleanInfo> known)
        {
            if (!info.lifecycleApplicable)
            {
                return null;
            }
            IDtProject current = registered(info);
            if (current != null)
            {
                IDtProject parent = manager.findParentProject(current);
                if (parent == null)
                {
                    return null;
                }
                String name = graphName(parent);
                return known.containsKey(name) ? null
                    : new ProjectCleanInfo(parent.getWorkspaceProject(), parent, name);
            }
            return declaredBaseOf(info, known);
        }

        private static boolean manifestAbsent(IProject project)
        {
            var manifest = project.getFile(ProjectManifest.DT_PROJECT_MANIFEST);
            return manifest != null && !manifest.exists();
        }

        private ProjectCleanInfo declaredBaseOf(ProjectCleanInfo info, Map<String, ProjectCleanInfo> known)
        {
            if (info.project == null || !info.project.isAccessible())
            {
                return null; // A closed or deleted project is restarted by nobody.
            }
            ExtensionOriginUtils.DeclaredBase declared = declaredBase(info.project);
            if (declared.state() == ExtensionOriginUtils.DeclaredBaseProject.UNREADABLE)
            {
                if (!manifestAbsent(info.project))
                {
                    throw new IllegalStateException("Cannot read the base of " + info.name); //$NON-NLS-1$
                }
            }
            if (declared.state() != ExtensionOriginUtils.DeclaredBaseProject.DECLARED
                || known.containsKey(declared.name()))
            {
                return null;
            }
            IProject base = projectNamed(declared.name());
            return new ProjectCleanInfo(base, base == null ? null : manager.getDtProject(base),
                declared.name());
        }

        /**
         * P7: the open EDT projects that can depend on a lifecycle-applicable target and are not part of the
         * scope, with their {@link #contextStarted} reading (FALSE, or null when it could not be read); a started
         * one is left out of the refusal map. The candidate reading also retains closed and running projects,
         * registration and the effective dependency, so the fence can detect candidates changing. Definite
         * nondependents are excluded from the candidate set (I8); unrelated graph churn cannot refuse a clean. Only
         * lifecycle-applicable targets can have EDT dependents: with none (a plain Eclipse
         * project) nothing is checked. A project's base is read the way EDT restarts by it, as everywhere in the
         * scope: from the project graph when EDT names a parent for it (a parent that is not a target proves it
         * unrelated without reading its manifest), otherwise from its manifest. An unknown nature still requires
         * that read; an unreadable manifest or project cannot exclude a dependent and is reported as unknown.
         * {@code null} when the workspace cannot be enumerated. Without the DT project manager there is no
         * dependent graph to complete, so nothing is reported.
         */
        DependentReading unstartedDependents(RestartScope scope)
        {
            java.util.Set<String> targets = new java.util.HashSet<>();
            scope.targets.stream().filter(project -> project.info.lifecycleApplicable)
                .forEach(project -> targets.add(project.info.name));
            if (targets.isEmpty() || !graphAvailable())
            {
                return new DependentReading(Map.of(), Map.of());
            }
            try
            {
                java.util.Set<String> judged = new java.util.HashSet<>();
                scope.all().forEach(project -> judged.add(project.info.name));
                Map<String, Boolean> unstarted = new LinkedHashMap<>();
                Map<String, DependentCandidate> candidates = new LinkedHashMap<>();
                for (IProject project : workspaceProjects())
                {
                    String name = project == null ? null : project.getName();
                    if (name == null)
                    {
                        throw new IllegalStateException(
                            "The workspace returned a project without a name"); //$NON-NLS-1$
                    }
                    if (judged.contains(name))
                    {
                        continue;
                    }
                    readCandidate(project, name, targets, candidates, unstarted);
                }
                return new DependentReading(unstarted, candidates);
            }
            catch (RuntimeException e)
            {
                Log.warning("Could not read the dependents of the cleaned projects: " //$NON-NLS-1$
                    + e.getMessage());
                return null;
            }
        }

        private void readCandidate(IProject project, String name, java.util.Set<String> targets,
            Map<String, DependentCandidate> candidates, Map<String, Boolean> unstarted)
        {
            try
            {
                if (!project.isOpen())
                {
                    candidates.put(name, new DependentCandidate(false, null, null));
                    return;
                }
                RegisteredParent parent = registeredParent(project);
                if (!dependsOnTarget(project, targets, parent.name))
                {
                    return;
                }
                Boolean started = contextStarted(new ProjectCleanInfo(project, null, name));
                candidates.put(name, new DependentCandidate(true, parent, started));
                if (!Boolean.TRUE.equals(started))
                {
                    unstarted.put(name, started);
                }
            }
            catch (RuntimeException e)
            {
                unstarted.put(name, null); // Unreadable: it may be a dependent.
            }
        }

        /** Whether the project depends on one of the targets; throws when that cannot be decided. */
        private boolean dependsOnTarget(IProject project, java.util.Set<String> targets, String parent)
        {
            if (parent != null)
            {
                return targets.contains(parent);
            }
            if (Boolean.FALSE.equals(bmModelProject(project)))
            {
                return false;
            }
            ExtensionOriginUtils.DeclaredBase declared = declaredBase(project);
            if (declared.state() == ExtensionOriginUtils.DeclaredBaseProject.UNREADABLE)
            {
                throw new IllegalStateException("Cannot read the base of " + project.getName()); //$NON-NLS-1$
            }
            return declared.state() == ExtensionOriginUtils.DeclaredBaseProject.DECLARED
                && targets.contains(declared.name());
        }

        /**
         * Registration and the parent EDT's project graph names; a null parent only when the graph DEFINITELY
         * answers that it is not registered or has no parent - then only its manifest can decide. A graph that
         * cannot be read throws (I9): "unknown parent" is not "no parent", and falling back to the manifest then
         * could trust a base the graph has not adopted yet. A seam for the headless tests.
         */
        RegisteredParent registeredParent(IProject project)
        {
            if (manager == null)
            {
                return new RegisteredParent(false, null);
            }
            IDtProject current = manager.getDtProject(project);
            IDtProject parent = current == null ? null : manager.findParentProject(current);
            if (parent == null)
            {
                return new RegisteredParent(current != null, null);
            }
            return new RegisteredParent(true, graphName(parent));
        }

        /** Whether EDT's project graph is available (the DT project manager); a seam for the headless tests. */
        boolean graphAvailable()
        {
            return manager != null;
        }

        /** Every project of the workspace, open or closed; a seam for the headless tests. */
        IProject[] workspaceProjects()
        {
            return ProjectContext.allProjects();
        }

        /** Whether the project carries a BM-model nature (null = unreadable); a seam for the headless tests. */
        Boolean bmModelProject(IProject project)
        {
            return ProjectStateChecker.hasBmModelProjectNature(project);
        }

        /** The workspace handle of a project named in a manifest; a seam for the headless tests. */
        IProject projectNamed(String name)
        {
            return ProjectContext.of(name).project();
        }

        /** The base a project declares in its manifest, by EDT's own rules; a seam for the headless tests. */
        ExtensionOriginUtils.DeclaredBase declaredBase(IProject project)
        {
            return ExtensionOriginUtils.readDeclaredBaseAsEdt(project);
        }

        /**
         * Whether anything is about to restart a project of the call's scope: the ONE answer every decision of
         * the call uses - quiescence, each snapshot and each recovery admission. It first reads the project graph
         * again and widens the scope - a dependent a target has only now joins the projects the call confirms
         * ({@link RestartScope#join}) - then asks the restart queue for every related project and the restart jobs
         * filtered by the same scope. {@code null} when the graph, the queue or the jobs cannot be read: unknown
         * is neither idle nor a reason to recover.
         */
        Boolean scopePending(RestartScope scope)
        {
            try
            {
                scope.admit(relatedProjects(scope));
                var projects = scope.related().stream().filter(info -> info.lifecycleApplicable)
                    .map(info -> info.name).toList();
                return projects.isEmpty() ? Boolean.FALSE : restartPending(projects, scope.failure.get());
            }
            catch (RuntimeException e)
            {
                Log.warning("Could not read the restart scope: " + e.getMessage()); //$NON-NLS-1$
                return null; // NOSONAR tri-state: null = unknown (unreadable), distinct from TRUE/FALSE; a test seam overridden in tests
            }
        }

        CleanRestartEpoch beginClean(ProjectCleanInfo target, RestartJobFailureSignal failure)
        {
            Object lock = null;
            Object queue = null;
            try
            {
                queue = fieldOf(bootstrap, "projectRestartQueue"); //$NON-NLS-1$
                lock = fieldOf(bootstrap, "projectRestartQueueLock"); //$NON-NLS-1$
            }
            catch (ReflectiveOperationException | RuntimeException e)
            {
                // Without the enqueue monitor no callback can claim this request.
            }
            return failure.beginClean(target.name, lock, queue instanceof Map<?, ?> entries ? entries : null,
                (project, reason) -> bootstrap.scheduleDtProjectRestart(project, reason));
        }

        ProjectRestartWaiter prepare(IDtProject project)
        {
            return LifecycleWaiter.prepareForRestart(project);
        }

        /** Job evidence for this call only: restart jobs that reach none of the scope's projects never count. */
        RestartJobFailureSignal watchFailures(RestartScope scope)
        {
            return RestartJobFailureSignal.forScope(scope::names);
        }

        IDtProject recover(ProjectCleanInfo info, WorkspaceProjectStartRequest request, IProgressMonitor monitor)
        {
            if (workspace == null || monitor.isCanceled())
            {
                return null;
            }
            try
            {
                workspace.startWorkspaceProjects(Collections.singletonList(request), monitor);
                return info.dtProject;
            }
            catch (RuntimeException e)
            {
                Log.warning("Could not recover dependent project '" + info.name //$NON-NLS-1$
                    + "': " + e.getMessage()); //$NON-NLS-1$
                return null;
            }
        }

        boolean awaitStarted(CleanRestartEpoch.Recovery attempt, long timeoutMs)
        {
            return LifecycleWaiter.waitForProjectStarted(timeoutMs, attempt);
        }

        long nanoTime()
        {
            return System.nanoTime();
        }

        Boolean contextStarted(ProjectCleanInfo info)
        {
            try
            {
                return workspace == null || info.project == null ? null : workspace.isStarted(info.project);
            }
            catch (RuntimeException e)
            {
                return null; // NOSONAR tri-state: null = unknown (unreadable), distinct from TRUE/FALSE; a test seam overridden in tests
            }
        }

        /**
         * The names of the projects that have a restart request waiting in EDT's queue, or {@code null} when the
         * queue cannot be read; a seam for the headless tests.
         */
        Collection<String> queuedNames()
        {
            return manager == null ? null : queuedNames(bootstrap);
        }

        /**
         * Reads the keys of {@code DtProjectResourceLifecycleBootstrap.projectRestartQueue} under its own lock
         * ({@code projectRestartQueueLock}, the monitor {@code isDtProjectScheduledToRestart} takes; verified in
         * EDT 2026.2). Reflective because EDT offers no accessor; any other shape answers {@code null}.
         */
        static Collection<String> queuedNames(Object bootstrap)
        {
            try
            {
                Object queue = fieldOf(bootstrap, "projectRestartQueue"); //$NON-NLS-1$
                Object lock = fieldOf(bootstrap, "projectRestartQueueLock"); //$NON-NLS-1$
                if (!(queue instanceof Map) || lock == null)
                {
                    return null; // NOSONAR null = queue unreadable, distinct from an empty queue (nothing waiting)
                }
                List<String> names = new ArrayList<>();
                synchronized (lock)
                {
                    for (Object key : ((Map<?, ?>)queue).keySet())
                    {
                        if (!(key instanceof IDtProject))
                        {
                            return null; // NOSONAR null = queue unreadable, distinct from an empty queue (nothing waiting)
                        }
                        String name = ((IDtProject)key).getName();
                        if (name == null)
                        {
                            return null; // NOSONAR null = queue unreadable, distinct from an empty queue (nothing waiting)
                        }
                        names.add(name);
                    }
                }
                return names;
            }
            catch (ReflectiveOperationException | RuntimeException e)
            {
                return null; // NOSONAR null = queue unreadable, distinct from an empty queue (nothing waiting)
            }
        }

        private static Object fieldOf(Object owner, String name) throws ReflectiveOperationException
        {
            for (Class<?> type = owner == null ? null : owner.getClass(); type != null; type = type.getSuperclass())
            {
                try
                {
                    java.lang.reflect.Field field = type.getDeclaredField(name);
                    field.setAccessible(true); // NOSONAR EDT exposes no public API for its restart queue
                    return field.get(owner);
                }
                catch (NoSuchFieldException e)
                {
                    // Look in the superclass.
                }
            }
            return null;
        }

        Boolean restartPending(Collection<String> projects, RestartJobFailureSignal failure)
        {
            try
            {
                // The bootstrap transfers requests to the job manager: query the queue FIRST.
                Collection<String> queued = queuedNames();
                if (failure.hasPendingRestartJobs())
                {
                    return true;
                }
                return queued == null ? null : !Collections.disjoint(projects, queued);
            }
            catch (RuntimeException e)
            {
                return null; // NOSONAR tri-state: null = unknown (unreadable), distinct from TRUE/FALSE; a test seam overridden in tests
            }
        }

        boolean awaitRestarts(RestartScope scope, long timeoutMs)
        {
            if (scope.all().stream().noneMatch(project -> project.info.lifecycleApplicable))
            {
                return true;
            }
            LifecycleWaiter.QuietClock clock = quietClock();
            long deadline = clock.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
            return LifecycleWaiter.waitForQuiescence(
                () -> probe(Math.max(0L, TimeUnit.NANOSECONDS.toMillis(deadline - clock.nanoTime())),
                    () -> !Boolean.FALSE.equals(scopePending(scope)), true),
                timeoutMs, restartQuietMs(), () -> false, clock);
        }

        long restartQuietMs()
        {
            return RESTART_QUIET_MS;
        }

        /** The clock the restart quiet window is measured and paced on; a seam for the headless tests. */
        LifecycleWaiter.QuietClock quietClock()
        {
            return LifecycleWaiter.QuietClock.SYSTEM;
        }

        DerivedDataState awaitDerivedData(IProject project, long timeoutMs)
        {
            // The platform wait itself can ignore its timeout; this shared helper owns its worker.
            return BuildUtils.awaitDerivedDataWithin(project, timeoutMs);
        }
    }

    /**
     * Phase 2: runs the clean build for every project under a single hard deadline shared by
     * the whole phase, and translates a missed deadline into an actionable error.
     *
     * <p>The work runs in a {@link BoundedJob}, so the platform calls receive a monitor that is
     * cancelled on expiry AND the caller stops waiting regardless — cancellation alone cannot
     * preempt a platform call that never polls its monitor.
     *
     * @param projectsToClean the projects to clean
     * @param timeoutMs       the bound for the whole phase, in milliseconds
     * @param action          the per-project clean action (test seam; production cleans for real)
     * @return {@code null} when the phase completed, otherwise the error JSON to return as-is
     */
    static String runCleanPhase(List<ProjectCleanInfo> projectsToClean, long timeoutMs, ICleanAction action)
    {
        return runCleanPhase(projectsToClean, timeoutMs, action, () -> timeoutMs, CleanJobHooks.sync(timeoutMs),
            info -> null);
    }

    /**
     * @param admit asked before each project's clean is queued; a non-null answer is the error JSON that ends the
     *     phase with that project and the ones behind it not started
     */
    private static String runCleanPhase(List<ProjectCleanInfo> projectsToClean, long timeoutMs, ICleanAction action,
        java.util.function.LongSupplier remaining, CleanJobHooks hooks, Function<ProjectCleanInfo, String> admit)
    {
        // Each build has its own bound, capped by the call's remaining budget. A timed-out build
        // ends the phase immediately; projects behind it must never be started.
        boolean completedAny = false;
        for (ProjectCleanInfo info : projectsToClean)
        {
            String refused = admit.apply(info);
            if (refused != null)
            {
                return refused;
            }
            String error = cleanOneBounded(info, Math.min(timeoutMs, remaining.getAsLong()), action, hooks);
            if (error != null)
            {
                return completedAny ? MutationMarkers.markErrorWithUnknownMutationOutcome(error) : error;
            }
            completedAny = true;
        }
        return null;
    }

    /**
     * Cleans one project under its own deadline and turns anything but a clean completion into the
     * error JSON to return.
     *
     * @param info      the project to clean
     * @param timeoutMs the bound for THIS project, in milliseconds
     * @param action    the per-project clean action
     * @return {@code null} when the project was cleaned, otherwise the error JSON
     */
    private static String cleanOneBounded(ProjectCleanInfo info, long timeoutMs, ICleanAction action,
        CleanJobHooks hooks)
    {
        if (timeoutMs <= 0)
        {
            return notStartedError(info.name, timeoutMs);
        }
        BoundedJob.Result result = BoundedJob.run(NAME + ": clean build " + info.name, realTimeMs(timeoutMs), //$NON-NLS-1$
            monitor -> action.clean(info, monitor), hooks.retainSlot().get());

        switch (result.getOutcome())
        {
        case TIMED_OUT:
            return timeoutError(info.name, timeoutMs);
        case TIMED_OUT_BEFORE_START:
            return notStartedError(info.name, timeoutMs);
        case INTERRUPTED:
            return ToolResult.errorWithUnknownMutationOutcome(
                "Project clean was interrupted while waiting for the clean build" //$NON-NLS-1$
                + onProject(info.name) + ". The clean may still be running in EDT — check the " //$NON-NLS-1$
                + "project state with list_projects before retrying.").toJson(); //$NON-NLS-1$
        case NOT_RUN:
            return ToolResult.error(THE_CLEAN_BUILD + onProject(info.name) + " was cancelled before " //$NON-NLS-1$
                + "it started, so nothing was cleaned. Retry; if it keeps happening, EDT is shutting " //$NON-NLS-1$
                + "down or another operation is cancelling background jobs.").toJson(); //$NON-NLS-1$
        case COMPLETED:
            break;
        default:
            // Fail CLOSED on an outcome added to BoundedJob later. The old 'default: break' fell
            // through to the no-error path below, which would report a clean that never happened
            // as a success — the exact failure mode this switch exists to prevent.
            return ToolResult.errorWithUnknownMutationOutcome(
                THE_CLEAN_BUILD + onProject(info.name)
                + " ended in an " //$NON-NLS-1$
                + "unrecognised state (" + result.getOutcome() + "), so whether it ran is unknown. " //$NON-NLS-1$ //$NON-NLS-2$
                + "Check the project with list_projects before relying on the model.").toJson(); //$NON-NLS-1$
        }

        Throwable failure = result.getFailure();
        if (failure != null)
        {
            // Same shape as the surrounding catch: the clean build failed for a real reason.
            Log.error(ERROR_DURING_PROJECT_CLEAN, failure);
            return ToolResult.errorWithUnknownMutationOutcome(failure.getMessage()).toJson();
        }
        return null;
    }

    /**
     * Builds the error for a clean the deadline caught while it was still QUEUED.
     *
     * <p>Deliberately NOT the {@link #timeoutError} text: that one warns the model may be
     * mid-rebuild, which is exactly wrong here — cancelling a queued clean stops it from ever
     * starting, so the project is untouched and there is nothing to poll for.
     *
     * @param projectName the project whose clean never started (may be {@code null})
     * @param timeoutMs   the bound that elapsed, in milliseconds
     * @return the error JSON
     */
    private static String notStartedError(String projectName, long timeoutMs)
    {
        long seconds = Math.max(1, Math.round(timeoutMs / 1000.0));
        return ToolResult.error(THE_CLEAN_BUILD + onProject(projectName) + " did not START " //$NON-NLS-1$
            + "within " + seconds + (seconds == 1 ? " second" : " seconds") + ": the deadline " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            + "elapsed while it was still queued, and cancelling it kept it from starting. " //$NON-NLS-1$
            + "NOTHING was cleaned and the project is untouched. EDT's job scheduler is " //$NON-NLS-1$
            + "saturated — retry when it is less busy, or pass a larger '" + KEY_TIMEOUT //$NON-NLS-1$
            + "' (seconds).").toJson(); //$NON-NLS-1$
    }

    /**
     * Builds the timeout error: what did not finish, how long we waited, and the levers.
     *
     * @param projectName the project the clean was on when time ran out (may be {@code null})
     * @param timeoutMs   the bound that elapsed, in milliseconds
     * @return the error JSON
     */
    private static String timeoutError(String projectName, long timeoutMs)
    {
        long seconds = Math.max(1, Math.round(timeoutMs / 1000.0));
        // At the ceiling there is no larger value to suggest — advising one would be an
        // instruction the tool itself would reject.
        String lever = seconds >= MAX_CLEAN_TIMEOUT_SECONDS
            ? "This is already the largest accepted '" + KEY_TIMEOUT + "', so the clean is not merely " //$NON-NLS-1$ //$NON-NLS-2$
                + "slow — look for a stuck build or an EDT operation holding the workspace." //$NON-NLS-1$
            : "If this configuration legitimately needs longer, pass a larger '" + KEY_TIMEOUT //$NON-NLS-1$
                + "' (seconds, up to " + MAX_CLEAN_TIMEOUT_SECONDS + ") or raise the default in " //$NON-NLS-1$ //$NON-NLS-2$
                + "Preferences > MCP Server > Tools > " + NAME + "."; //$NON-NLS-1$ //$NON-NLS-2$

        return ToolResult.errorWithUnknownMutationOutcome(
            "Clean build did not finish within " + seconds //$NON-NLS-1$
            + (seconds == 1 ? " second" : " seconds") + onProject(projectName) //$NON-NLS-1$ //$NON-NLS-2$
            + ". Cancellation was requested, but EDT may still be working on it, so the model can be " //$NON-NLS-1$
            + "mid-rebuild: check list_projects until the project reports 'ready' before relying on " //$NON-NLS-1$
            + "the model. " + BmActivityReader.withGateHint(lever)).toJson(); //$NON-NLS-1$
    }

    /**
     * Renders the optional " on project 'X'" clause used by the phase-2 error messages.
     *
     * @param projectName the project name (may be {@code null} when the phase never started one)
     * @return the clause, or an empty string when there is no project to name
     */
    private static String onProject(String projectName)
    {
        return projectName == null || projectName.isEmpty() ? "" : " on project '" + projectName + "'"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /**
     * Waits out a project context that is being restarted before the caller concludes EDT never
     * started the project. Production polls {@code IDtProjectManager}; tests substitute an
     * immediate answer so no test ever sleeps.
     */
    @FunctionalInterface
    interface IDtProjectSettle
    {
        /**
         * Re-asks for the project's DT project over a short window.
         *
         * @param project the workspace project
         * @return the DT project once EDT registers one, or {@code null} when it never did
         */
        IDtProject awaitDtProject(IProject project);
    }

    /**
     * The per-project clean action. Production passes {@link #cleanSingleProject}; tests
     * substitute a controllable action to exercise the deadline without a live workspace.
     */
    @FunctionalInterface
    interface ICleanAction
    {
        /**
         * Cleans one project.
         *
         * @param info    the project to clean
         * @param monitor the bounded job's monitor, cancelled when the deadline elapses
         * @throws CoreException when the platform refuses the refresh or the build
         */
        void clean(ProjectCleanInfo info, IProgressMonitor monitor) throws CoreException;
    }

    /**
     * Cleans a single project using Eclipse CLEAN_BUILD.
     * This triggers EDT's full project rebuild including:
     * - CLEAN phase (stops project context)
     * - CLEAN_IMPORT phase (imports and rebuilds)
     * - LINKING, INITIALIZATION, CHECKING, etc.
     * 
     * @param project the project to clean
     * @param monitor progress monitor
     * @throws CoreException if build fails
     */
    private static void cleanSingleProject(IProject project, IProgressMonitor monitor) throws CoreException
    {
        Log.info("Cleaning project (CLEAN_BUILD): " + project.getName()); //$NON-NLS-1$
        
        // Step 1: Refresh from disk to detect external changes
        project.refreshLocal(IResource.DEPTH_INFINITE, monitor);
        
        // Step 2: Trigger Eclipse Clean Build - this invokes EDT's clean handler
        // which stops project context, clears all data, and reimports
        project.build(IncrementalProjectBuilder.CLEAN_BUILD, monitor);
        
        Log.info("Clean build scheduled for: " + project.getName()); //$NON-NLS-1$
    }
    
    /**
     * Holder for the result of {@link #collectProjectsToClean}: the parallel work lists,
     * or an {@code error} JSON payload that the caller should return as-is.
     */
    static class CleanCollection
    {
        final List<ProjectCleanInfo> projectsToClean = new ArrayList<>();
        final List<String> projectNamesList = new ArrayList<>();
        /** Open BM-model projects skipped because EDT never started them (clean-all only). */
        final List<String> skippedUnstarted = new ArrayList<>();
        String error;
    }

    /**
     * Helper class to store project info for cleaning.
     */
    static class ProjectCleanInfo
    {
        final IProject project;
        final IDtProject dtProject;
        final boolean lifecycleApplicable;
        /**
         * Project name captured up front, so a timeout message can name the project without
         * touching a project the wedged clean may have left mid-lifecycle.
         */
        final String name;

        ProjectCleanInfo(IProject project, IDtProject dtProject, String name)
        {
            this(project, dtProject, name, true);
        }

        ProjectCleanInfo(IProject project, IDtProject dtProject, String name, boolean lifecycleApplicable)
        {
            this.project = project;
            this.dtProject = dtProject;
            this.name = name;
            this.lifecycleApplicable = lifecycleApplicable;
        }
    }
}
