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
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.function.Function;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeoutException;
import java.util.function.LongSupplier;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IncrementalProjectBuilder;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;

import com._1c.g5.v8.dt.core.lifecycle.IDtProjectResourceLifecycleBootstrap;
import com._1c.g5.v8.dt.core.lifecycle.ProjectStartType;
import com._1c.g5.v8.dt.core.lifecycle.WorkspaceProjectStartRequest;
import com._1c.g5.v8.dt.core.platform.IWorkspaceOrchestrator;
import com._1c.g5.v8.dt.core.platform.IDtProject;
import com._1c.g5.v8.dt.core.platform.IDtProjectManager;
import com.ditrix.edt.mcp.server.Activator;
import com.ditrix.edt.mcp.server.preferences.ToolParameterSettings;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.utils.BoundedJob;
import com.ditrix.edt.mcp.server.utils.BoundedProbe;
import com.ditrix.edt.mcp.server.utils.BuildUtils;
import com.ditrix.edt.mcp.server.utils.BuildUtils.DerivedDataState;
import com.ditrix.edt.mcp.server.utils.LifecycleWaiter;
import com.ditrix.edt.mcp.server.utils.LifecycleWaiter.ProjectRestartWaiter;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker;
import com.ditrix.edt.mcp.server.utils.RestartJobFailureSignal;

/**
 * Tool to clean EDT project and trigger full revalidation.
 * Uses Eclipse Project -> Clean command which triggers EDT full rebuild.
 */
public class CleanProjectTool implements IMcpTool
{
    public static final String NAME = "clean_project"; //$NON-NLS-1$

    /** Shared allowance for restart, recovery and derived data, added to the clean bound (3 minutes). */
    private static final long DEFAULT_LIFECYCLE_TIMEOUT_MS = 3L * 60 * 1000;

    /** EDT 2026.2 bootstrap activityFinishDetectionDelay: 2000 ms outside testMode. */
    static final long RESTART_QUIET_MS = 2_000;

    /** One platform reader, retained across calls until a stuck read and its cleanup actually end. */
    private static final BoundedProbe PLATFORM = new BoundedProbe("clean_project platform observations"); //$NON-NLS-1$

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
            + "resync_to_disk. Parameters and examples: get_tool_guide('clean_project')."; //$NON-NLS-1$
    }
    
    @Override
    public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .stringProperty("projectName", "Name of the project to clean (optional, cleans all EDT projects if not specified)") //$NON-NLS-1$ //$NON-NLS-2$
            .integerProperty(KEY_TIMEOUT, "How long to wait for the clean build itself, per project, " //$NON-NLS-1$
                + "in seconds (default " //$NON-NLS-1$
                + DEFAULT_CLEAN_TIMEOUT_SECONDS + ", clamped to " + MIN_CLEAN_TIMEOUT_SECONDS + ".." //$NON-NLS-1$ //$NON-NLS-2$
                + MAX_CLEAN_TIMEOUT_SECONDS + "). On expiry the call fails with a timeout error instead of " //$NON-NLS-1$
                + "waiting forever; the clean may still be running in EDT afterwards. Does not cover the " //$NON-NLS-1$
                + "subsequent revalidation wait. All phases share a call budget of this timeout " //$NON-NLS-1$
                + "plus 180 seconds.") //$NON-NLS-1$
            .build();
    }

    @Override
    public String getOutputSchema()
    {
        return JsonSchemaBuilder.object()
            .booleanProperty("success", "Whether the operation succeeded", true) //$NON-NLS-1$ //$NON-NLS-2$
            .integerProperty("projectsCleaned", "Number of projects that were cleaned") //$NON-NLS-1$ //$NON-NLS-2$
            .stringArrayProperty("projects", "Names of the projects that were cleaned") //$NON-NLS-1$ //$NON-NLS-2$
            .stringArrayProperty("notRestarted", //$NON-NLS-1$
                "Projects whose final context start or restart completion is unconfirmed.") //$NON-NLS-1$
            .stringArrayProperty("recovered", "Dependent projects started after this call's recovery attempt following an incomplete EDT restart.") //$NON-NLS-1$ //$NON-NLS-2$
            .stringArrayProperty("dependentsStillBuilding", "Dependent projects restarted by this clean whose derived data had not settled when the wait ended.") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("restartFailure", "Platform restart status and exception messages.") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("phase", //$NON-NLS-1$
                "The phase whose completion could not be confirmed: lifecycleRestart or derivedData.") //$NON-NLS-1$
            .booleanProperty("cleanBuildCompleted", //$NON-NLS-1$
                "Whether CLEAN_BUILD returned for all listed projects.") //$NON-NLS-1$
            .booleanProperty("mutationOutcomeUnknown", //$NON-NLS-1$
                "Clean ran, but the resulting model state is unconfirmed.") //$NON-NLS-1$
            .objectProperty("derivedData", //$NON-NLS-1$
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
        String projectName = JsonUtils.extractStringArgument(params, "projectName"); //$NON-NLS-1$
        
        return cleanProject(projectName, resolveCleanTimeoutMs(params), true);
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
     * Cleans project and triggers revalidation, bounding the clean build with the
     * configured per-tool default.
     *
     * @param projectName name of the project to clean (null for all projects)
     * @return JSON string with result
     */
    public static String cleanProject(String projectName)
    {
        int configured = ToolParameterSettings.getInstance()
            .getParameterValue(NAME, KEY_TIMEOUT, DEFAULT_CLEAN_TIMEOUT_SECONDS);
        return cleanProject(projectName, clampTimeoutSeconds(configured) * 1000L);
    }

    /**
     * Cleans project and triggers revalidation.
     *
     * <p>To avoid race conditions, lifecycle listeners are registered BEFORE
     * triggering the clean build operation.
     *
     * @param projectName name of the project to clean (null for all projects)
     * @param cleanTimeoutMs bound on the clean-build phase, in milliseconds
     * @return JSON string with result
     */
    public static String cleanProject(String projectName, long cleanTimeoutMs)
    {
        return cleanProject(projectName, cleanTimeoutMs, false);
    }

    private record CleanRequest(CleanCollection collection, RestartSupport support)
    {
    }

    private static String cleanProject(String projectName, long cleanTimeoutMs, boolean checkBuilding)
    {
        long deadline = System.nanoTime()
            + TimeUnit.MILLISECONDS.toNanos(cleanTimeoutMs + DEFAULT_LIFECYCLE_TIMEOUT_MS);
        try
        {
            CleanRequest request = PLATFORM.call(realRemainingMs(deadline), () -> {
                IDtProjectManager manager = Activator.getDefault().getDtProjectManager();
                CleanCollection collection = new CleanCollection();
                if (checkBuilding && projectName != null && !projectName.isEmpty())
                {
                    String building = ProjectStateChecker.buildingErrorOrNull(projectName);
                    if (building != null)
                    {
                        collection.error = ToolResult.error(building).toJson();
                    }
                }
                if (collection.error == null)
                {
                    collection = collectProjectsToClean(projectName, manager);
                }
                return new CleanRequest(collection, new RestartSupport(manager,
                    Activator.getDefault().getWorkspaceOrchestrator(),
                    Activator.getDefault().getDtProjectLifecycleBootstrap()));
            });
            if (request.collection.error != null)
            {
                return request.collection.error;
            }
            return runCleanLifecycle(request.collection, cleanTimeoutMs,
                (info, monitor) -> cleanSingleProject(info.project, monitor), request.support, deadline);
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
            Activator.logError("Error during project clean", e); //$NON-NLS-1$
            return ToolResult.error(e.getMessage()).toJson();
        }
    }

    private static ToolResult collectionUnavailable()
    {
        return ToolResult.error("Could not observe the project before clean within the call budget. " //$NON-NLS-1$
            + "CLEAN_BUILD was not started. Wait for EDT to finish, or restart EDT if it stays stuck."); //$NON-NLS-1$
    }

    private static long realRemainingMs(long deadline)
    {
        return Math.max(0L, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()));
    }

    /** Runs all phases under one deadline, retaining wait outcomes separately from live state. */
    static String runCleanLifecycle(CleanCollection collection, long cleanTimeoutMs, long lifecycleTimeoutMs,
        ICleanAction action, RestartSupport support)
    {
        long deadline = support.nanoTime() + TimeUnit.MILLISECONDS.toNanos(cleanTimeoutMs + lifecycleTimeoutMs);
        return runCleanLifecycle(collection, cleanTimeoutMs, action, support, deadline);
    }

    private static String runCleanLifecycle(CleanCollection collection, long cleanTimeoutMs,
        ICleanAction action, RestartSupport support, long deadline)
    {
        boolean cleanCompleted = false;
        AtomicReference<RestartJobFailureSignal> failureOwner = new AtomicReference<>();
        AtomicReference<RestartScope> scopeOwner = new AtomicReference<>();
        LongSupplier remaining = () -> remainingMs(deadline, support);
        // The synthetic clock seam can only shorten the real caller deadline, never extend it.
        long realDeadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(remaining.getAsLong());
        LongSupplier budget = () -> Math.min(remaining.getAsLong(), realRemainingMs(realDeadline));
        try
        {
            PLATFORM.call(budget.getAsLong(), () -> {
                failureOwner.set(support.watchFailures());
                RestartScope registered = registerRestartWaiters(collection.projectsToClean,
                    support::dependents, support::prepare);
                scopeOwner.set(registered);
                registered.admissionProjects.addAll(support.recoveryScope(registered));
                return registered;
            });
            RestartJobFailureSignal failure = failureOwner.get();
            RestartScope scope = scopeOwner.get();
            String cleanError = runCleanPhase(collection.projectsToClean, cleanTimeoutMs, action,
                () -> budget.getAsLong());
            if (cleanError != null)
            {
                return cleanError;
            }
            cleanCompleted = !collection.projectsToClean.isEmpty();
            for (RestartProject project : scope.all())
            {
                if (project.waiter != null)
                {
                    project.waitCompleted = project.waiter.awaitUntil(
                        System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(budget.getAsLong()), failure,
                        () -> !snapshotWithin(project, support, failure, budget.getAsLong()).incomplete());
                }
            }
            boolean restartJobsFinished = support.awaitRestarts(scope, failure, budget.getAsLong());
            List<RestartSnapshot> snapshots = snapshotsWithin(scope, support, failure, budget.getAsLong());
            if (!restartJobsFinished)
            {
                snapshots = unconfirmedQuiescence(snapshots);
            }
            List<ProjectCleanInfo> recoverable = new ArrayList<>();
            String recoveryNote = ""; //$NON-NLS-1$
            if (restartJobsFinished && failure.hasFailed()
                && snapshots.stream().noneMatch(RestartSnapshot::pendingOrUnknown)
                && !Thread.currentThread().isInterrupted() && budget.getAsLong() > 0)
            {
                for (RestartSnapshot snapshot : snapshots)
                {
                    IProject resource = snapshot.project.info.project;
                    if (scope.siblings.contains(snapshot.project) && Boolean.FALSE.equals(snapshot.started)
                        && probe(budget.getAsLong(),
                            () -> resource != null && resource.exists() && resource.isOpen(), false))
                    {
                        recoverable.add(snapshot.project.info);
                    }
                }
                recoveryNote = recover(recoverable, Math.min(cleanTimeoutMs, budget.getAsLong()),
                    support, failure, scope.admissionProjects);
                restartJobsFinished = support.awaitRestarts(scope, failure, budget.getAsLong());
                snapshots = snapshotsWithin(scope, support, failure, budget.getAsLong());
                if (!restartJobsFinished)
                {
                    snapshots = unconfirmedQuiescence(snapshots);
                }
            }
            // A plain expiry has no failed-job evidence authorising recovery (#1106 replaces #349).
            // Never issue another CLEAN_IMPORT over a queued or still running restart.
            if (snapshots.stream().anyMatch(RestartSnapshot::incomplete) && recoverable.isEmpty())
            {
                return incompleteRestart(collection, snapshots, failure, restartJobsFinished,
                    List.of(), recoveryNote);
            }

            Map<String, String> derivedData = new LinkedHashMap<>();
            Map<String, Long> derivedGenerations = new LinkedHashMap<>();
            List<String> dependentsStillBuilding = new ArrayList<>();
            for (RestartProject project : scope.all())
            {
                RestartSnapshot snapshot = snapshotWithin(project, support, failure, budget.getAsLong());
                if (snapshot.incomplete())
                {
                    continue;
                }
                if (project.waiter != null)
                {
                    derivedGenerations.put(project.info.name, project.waiter.lifecycleEvents());
                }
                DerivedDataState state = project.info.lifecycleApplicable
                    ? probe(budget.getAsLong(), () -> support.awaitDerivedData(project.info.project,
                        budget.getAsLong()), DerivedDataState.UNOBSERVABLE)
                    : DerivedDataState.COMPUTED;
                derivedData.put(project.info.name, state.name());
            }
            snapshots = snapshotsWithin(scope, support, failure, budget.getAsLong());
            if (!restartJobsFinished)
            {
                snapshots = unconfirmedQuiescence(snapshots);
            }
            List<String> recovered = new ArrayList<>();
            for (RestartSnapshot snapshot : snapshots)
            {
                if (recoverable.contains(snapshot.project.info) && !snapshot.incomplete())
                {
                    recovered.add(snapshot.project.info.name);
                }
            }
            if (snapshots.stream().anyMatch(RestartSnapshot::incomplete)
                || Thread.currentThread().isInterrupted())
            {
                return incompleteRestart(collection, snapshots, failure, restartJobsFinished,
                    recovered, recoveryNote);
            }
            // A project that only came back at the final probe still needs its DD verified.
            for (RestartProject project : scope.all())
            {
                derivedData.putIfAbsent(project.info.name, DerivedDataState.UNOBSERVABLE.name());
                Long generation = derivedGenerations.get(project.info.name);
                if (generation != null && generation.longValue() != project.waiter.lifecycleEvents())
                {
                    derivedData.put(project.info.name, DerivedDataState.UNOBSERVABLE.name());
                }
                String state = derivedData.get(project.info.name);
                if (scope.siblings.contains(project) && !DerivedDataState.COMPUTED.name().equals(state))
                {
                    dependentsStillBuilding.add(
                        project.info.name + " (" + state + ")"); //$NON-NLS-1$ //$NON-NLS-2$
                }
            }
            if (derivedData.values().stream().anyMatch(state -> !DerivedDataState.COMPUTED.name().equals(state)))
            {
                return withCleanFacts(ToolResult.errorWithUnknownMutationOutcome(
                    "CLEAN_BUILD completed and contexts restarted; revalidation is unconfirmed: " //$NON-NLS-1$
                    + derivedData + ". Do not repeat clean; wait for EDT to finish " //$NON-NLS-1$
                    + "or restart EDT if it stays stuck."), //$NON-NLS-1$
                    collection).put("phase", "derivedData") //$NON-NLS-1$ //$NON-NLS-2$
                    .put("derivedData", derivedData) //$NON-NLS-1$
                    .put("dependentsStillBuilding", dependentsStillBuilding).toJson(); //$NON-NLS-1$
            }
            return cleanCompletedResult(collection.projectNamesList, collection.skippedUnstarted,
                dependentsStillBuilding, recovered, recoverable.isEmpty() ? null : failure.getFailure(),
                scope.all().stream().anyMatch(project -> project.info.lifecycleApplicable));
        }
        catch (Exception e)
        {
            Activator.logError("Error during project clean", e); //$NON-NLS-1$
            if (e instanceof InterruptedException)
            {
                Thread.currentThread().interrupt();
            }
            return (cleanCompleted ? withCleanFacts(ToolResult.errorWithUnknownMutationOutcome(
                "CLEAN_BUILD completed, but completion could not be verified: " + e.getMessage() //$NON-NLS-1$
                + ". Do not repeat clean; wait for EDT or restart EDT."), collection) //$NON-NLS-1$
                : ToolResult.error("CLEAN_BUILD was not started: " + PlatformFailures.describe(e) //$NON-NLS-1$
                    + ". Wait for EDT or restart EDT before retrying.")).toJson(); //$NON-NLS-1$
        }
        finally
        {
            CountDownLatch cleaned = PLATFORM.cleanup(() -> {
                try
                {
                    RestartScope scope = scopeOwner.get();
                    if (scope != null)
                    {
                        scope.cleanup();
                    }
                }
                finally
                {
                    RestartJobFailureSignal failure = failureOwner.get();
                    if (failure != null)
                    {
                        failure.close();
                    }
                }
            });
            try
            {
                cleaned.await(budget.getAsLong(), TimeUnit.MILLISECONDS);
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static long remainingMs(long deadline, RestartSupport support)
    {
        return Math.max(0L, TimeUnit.NANOSECONDS.toMillis(deadline - support.nanoTime()));
    }

    private static <T> T probe(long timeoutMs, Supplier<T> read, T unknown)
    {
        try
        {
            return PLATFORM.call(timeoutMs, read);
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

    private static RestartSnapshot snapshotWithin(RestartProject project, RestartSupport support,
        RestartJobFailureSignal failure, long timeoutMs)
    {
        if (!project.info.lifecycleApplicable)
        {
            return new RestartSnapshot(project, true, false);
        }
        return probe(timeoutMs, () -> snapshot(project, support, failure), new RestartSnapshot(project, null, null));
    }

    private static List<RestartSnapshot> snapshotsWithin(RestartScope scope, RestartSupport support,
        RestartJobFailureSignal failure, long timeoutMs)
    {
        List<RestartSnapshot> unknown = scope.all().stream().map(project ->
            new RestartSnapshot(project, project.info.lifecycleApplicable ? null : true,
                project.info.lifecycleApplicable ? null : false)).toList();
        return probe(timeoutMs, () -> snapshots(scope, support, failure), unknown);
    }

    private static List<RestartSnapshot> unconfirmedQuiescence(List<RestartSnapshot> snapshots)
    {
        return snapshots.stream().map(snapshot -> snapshot.project.info.lifecycleApplicable
            ? new RestartSnapshot(snapshot.project, snapshot.started,
                Boolean.TRUE.equals(snapshot.pending) ? true : null) : snapshot).toList();
    }

    private static List<RestartSnapshot> snapshots(RestartScope scope, RestartSupport support,
        RestartJobFailureSignal failure)
    {
        List<RestartProject> projects = scope.all();
        Map<RestartProject, Long> generations = new LinkedHashMap<>();
        for (RestartProject project : projects)
        {
            if (project.waiter != null)
            {
                generations.put(project, project.waiter.lifecycleEvents());
            }
        }
        List<RestartSnapshot> snapshots = new ArrayList<>();
        for (RestartProject project : projects)
        {
            snapshots.add(snapshot(project, support, failure));
        }
        // Fence the whole scope too: reading a later dependent can race with an earlier target.
        for (int i = 0; i < snapshots.size(); i++)
        {
            RestartSnapshot snapshot = snapshots.get(i);
            Long generation = generations.get(snapshot.project);
            if (generation != null && generation.longValue() != snapshot.project.waiter.lifecycleEvents())
            {
                snapshots.set(i, new RestartSnapshot(snapshot.project, null, snapshot.pending));
            }
        }
        return snapshots;
    }

    private static RestartSnapshot snapshot(RestartProject project, RestartSupport support,
        RestartJobFailureSignal failure)
    {
        if (!project.info.lifecycleApplicable)
        {
            return new RestartSnapshot(project, true, false);
        }
        long events = project.waiter == null ? 0 : project.waiter.lifecycleEvents();
        Boolean before = support.restartPending(project.info, failure);
        Boolean started = support.contextStarted(project.info);
        Boolean after = support.restartPending(project.info, failure);
        Boolean pending = Boolean.TRUE.equals(before) || Boolean.TRUE.equals(after) ? Boolean.TRUE
            : before == null || after == null ? null : Boolean.FALSE;
        if (project.waiter != null && events != project.waiter.lifecycleEvents())
        {
            started = null; // The readings belong to different lifecycle generations.
        }
        if (Boolean.FALSE.equals(started))
        {
            project.observedStopped = true;
        }
        boolean restartConfirmed = project.observedStopped && Boolean.TRUE.equals(started)
            || project.waiter != null && project.waiter.restartObserved();
        if (failure.hasFailed() && !restartConfirmed && Boolean.TRUE.equals(started))
        {
            started = null; // An old STARTED context is no proof that the failed restart ran.
        }
        return new RestartSnapshot(project, started, pending);
    }

    private static ToolResult withCleanFacts(ToolResult result, CleanCollection collection)
    {
        return result.put("cleanBuildCompleted", true) //$NON-NLS-1$
            .put("projectsCleaned", collection.projectNamesList.size()) //$NON-NLS-1$
            .put("projects", collection.projectNamesList); //$NON-NLS-1$
    }

    private static String incompleteRestart(CleanCollection collection,
        List<RestartSnapshot> snapshots, RestartJobFailureSignal failure, boolean restartJobsFinished,
        List<String> recovered, String recoveryNote)
    {
        List<String> incomplete = new ArrayList<>();
        List<Map<String, Object>> states = new ArrayList<>();
        Map<String, Object> waits = new LinkedHashMap<>();
        for (RestartSnapshot snapshot : snapshots)
        {
            RestartProject project = snapshot.project;
            waits.put(project.info.name,
                project.waitCompleted == null ? "unavailable" : project.waitCompleted); //$NON-NLS-1$
            if (snapshot.incomplete())
            {
                incomplete.add(project.info.name);
                Map<String, Object> state = new LinkedHashMap<>();
                state.put("project", project.info.name); //$NON-NLS-1$
                state.put("contextStarted", //$NON-NLS-1$
                    snapshot.started == null ? "unknown" : snapshot.started); //$NON-NLS-1$
                state.put("restartPending", //$NON-NLS-1$
                    snapshot.pending == null ? "unknown" : snapshot.pending); //$NON-NLS-1$
                states.add(state);
            }
        }
        String message = "CLEAN_BUILD completed, but lifecycleRestart is not confirmed for " //$NON-NLS-1$
            + incomplete + ": " + states + ". Mutation outcome unknown. " //$NON-NLS-1$ //$NON-NLS-2$
            + "Recovery was not attempted for pending or unobservable restarts. " //$NON-NLS-1$
            + "Do not repeat clean; wait for EDT to finish or restart EDT if it stays stuck. " //$NON-NLS-1$
            + "Use list_projects for available state; it does not expose the context phase." //$NON-NLS-1$
            + recoveryNote;
        if (Thread.currentThread().isInterrupted())
        {
            message += " The waiting thread was interrupted; EDT work may continue."; //$NON-NLS-1$
        }
        ToolResult result = withCleanFacts(ToolResult.errorWithUnknownMutationOutcome(message), collection)
            .put("phase", "lifecycleRestart") //$NON-NLS-1$ //$NON-NLS-2$
            .put("notRestarted", incomplete) //$NON-NLS-1$
            .put("restartStates", states) //$NON-NLS-1$
            .put("lifecycleWaits", waits) //$NON-NLS-1$
            .put("restartJobsFinished", restartJobsFinished) //$NON-NLS-1$
            .put("recovered", recovered); //$NON-NLS-1$
        if (failure.hasFailed())
        {
            result.put("restartFailure", failure.getFailure()); //$NON-NLS-1$
        }
        return result.toJson();
    }

    private static final class RestartSnapshot
    {
        final RestartProject project;
        final Boolean started;
        final Boolean pending;

        RestartSnapshot(RestartProject project, Boolean started, Boolean pending)
        {
            this.project = project;
            this.started = started;
            this.pending = pending;
        }

        boolean pendingOrUnknown()
        {
            return !Boolean.FALSE.equals(pending);
        }

        boolean incomplete()
        {
            return !Boolean.TRUE.equals(started) || pendingOrUnknown();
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

    /** ONE bounded recovery pass; a broken sibling must not prevent the others being started. */
    private static String recover(List<ProjectCleanInfo> projects, long timeoutMs, RestartSupport support,
        RestartJobFailureSignal failure, List<ProjectCleanInfo> admissionProjects)
    {
        if (projects.isEmpty())
        {
            return ""; //$NON-NLS-1$
        }
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        AtomicReference<String> admissionNote = new AtomicReference<>(""); //$NON-NLS-1$
        BoundedJob.Result result = BoundedJob.run(NAME + ": recover dependent projects", timeoutMs, //$NON-NLS-1$
            monitor -> admissionNote.set(
                recoverWithAdmission(projects, deadline, monitor, support, failure, admissionProjects)));
        if (result.getOutcome() == BoundedJob.Outcome.COMPLETED && result.getFailure() == null)
        {
            if (!admissionNote.get().isEmpty())
            {
                Activator.logWarning(admissionNote.get());
            }
            return admissionNote.get();
        }
        boolean mayStillRun = result.getOutcome() == BoundedJob.Outcome.TIMED_OUT
            || result.getOutcome() == BoundedJob.Outcome.INTERRUPTED;
        String note = " Recovery attempt ended with " + result.getOutcome() //$NON-NLS-1$
            + (result.getFailure() == null ? "" : ": " + result.getFailure().getMessage()) //$NON-NLS-1$ //$NON-NLS-2$
            + (mayStillRun ? "; it may still be running in EDT." : ".") //$NON-NLS-1$ //$NON-NLS-2$
            + " Check list_projects before retrying."; //$NON-NLS-1$
        Activator.logWarning(note);
        return note;
    }

    /**
     * Admit each single-project start using live state under our process-wide recovery lock.
     * EDT's restart jobs have no scheduling rule to share with recovery, so a platform restart
     * can still be scheduled after the final pending-job check.
     */
    private static String recoverWithAdmission(List<ProjectCleanInfo> projects, long deadline,
        IProgressMonitor monitor, RestartSupport support, RestartJobFailureSignal failure,
        List<ProjectCleanInfo> admissionProjects) throws InterruptedException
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
                if (monitor.isCanceled() || System.nanoTime() >= deadline)
                {
                    break;
                }
                IProject project = info.project;
                // Both the candidate snapshot and the earlier restart-job drain can be stale.
                if (project == null || !project.exists() || !project.isOpen() || support.isStarted(info.dtProject))
                {
                    continue;
                }
                if (admissionProjects.stream().anyMatch(candidate -> candidate.lifecycleApplicable
                    && !Boolean.FALSE.equals(support.restartPending(candidate, failure))))
                {
                    return " Recovery was not attempted for remaining dependent projects because EDT restart " //$NON-NLS-1$
                        + "jobs became pending or unobservable before a recovery start. " //$NON-NLS-1$
                        + "Check list_projects before retrying."; //$NON-NLS-1$
                }
                if (monitor.isCanceled() || System.nanoTime() >= deadline)
                {
                    break;
                }
                for (IDtProject issued : support.recover(Collections.singletonList(info), monitor))
                {
                    long remaining = Math.max(0L, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()));
                    if (!support.isStarted(issued))
                    {
                        support.awaitStarted(issued, remaining);
                    }
                }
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
     * Collects every open EDT project into {@code collection} (the "clean all" path). No-op when the
     * DT project manager is unavailable; otherwise each DT project whose workspace project exists and
     * is open is recorded. Behaviour-identical to the original inline {@code else} block.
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
            return;
        }
        for (IDtProject dtProject : dtProjectManager.getDtProjects())
        {
            IProject project = dtProject.getWorkspaceProject();
            if (project != null && project.isOpen())
            {
                collection.projectsToClean.add(new ProjectCleanInfo(project, dtProject, project.getName()));
                collection.projectNamesList.add(project.getName());
            }
        }

        // The enumeration above is over DT projects, so an EDT project EDT never started is not in
        // it at all - and 'clean all' used to answer "completed" without ever mentioning it. Name
        // the ones it skipped instead of leaving them out of the account (issue #647).
        List<String> openV8Projects = new ArrayList<>();
        for (IProject project : workspaceProjects.get())
        {
            if (project != null && project.isOpen()
                && Boolean.TRUE.equals(ProjectStateChecker.hasBmModelProjectNature(project)))
            {
                openV8Projects.add(project.getName());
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
        return cleanCompletedResult(cleanedProjects, skippedUnstarted, dependentsStillBuilding, List.of(), null);
    }

    private static String cleanCompletedResult(List<String> cleanedProjects, List<String> skippedUnstarted,
        List<String> dependentsStillBuilding, List<String> recovered, String restartFailure)
    {
        return cleanCompletedResult(cleanedProjects, skippedUnstarted, dependentsStillBuilding,
            recovered, restartFailure, true);
    }

    private static String cleanCompletedResult(List<String> cleanedProjects, List<String> skippedUnstarted,
        List<String> dependentsStillBuilding, List<String> recovered, String restartFailure,
        boolean lifecycleApplicable)
    {
        String completion = lifecycleApplicable ? "Clean and revalidation completed." //$NON-NLS-1$
            : "Clean completed; EDT lifecycle and derived data are not applicable " //$NON-NLS-1$
                + "to this Eclipse project."; //$NON-NLS-1$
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
                .append(". Back after this call's recovery attempt: ") //$NON-NLS-1$
                .append(String.join(", ", recovered)); //$NON-NLS-1$
        }
        ToolResult result = ToolResult.success();
        if (restartFailure != null)
        {
            result.put("restartFailure", restartFailure).put("recovered", recovered); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return result
            .put("projectsCleaned", cleanedProjects.size()) //$NON-NLS-1$
            .put("projects", cleanedProjects) //$NON-NLS-1$
            .put("dependentsStillBuilding", dependentsStillBuilding) //$NON-NLS-1$
            .put("message", message.toString()) //$NON-NLS-1$
            .toJson();
    }

    /** Captures the same direct-dependent scope EDT will stop, before any clean build runs. */
    static RestartScope registerRestartWaiters(List<ProjectCleanInfo> projects,
        Function<IDtProject, Collection<IDtProject>> restartScope,
        Function<IDtProject, ProjectRestartWaiter> prepare)
    {
        RestartScope scope = new RestartScope();
        Map<String, ProjectCleanInfo> targets = new LinkedHashMap<>();
        Map<String, ProjectCleanInfo> siblings = new LinkedHashMap<>();
        for (ProjectCleanInfo info : projects)
        {
            targets.putIfAbsent(info.name, info);
        }
        for (ProjectCleanInfo info : targets.values())
        {
            if (info.dtProject != null)
            {
                for (IDtProject dependent : restartScope.apply(info.dtProject))
                {
                    if (!targets.containsKey(dependent.getName()))
                    {
                        siblings.putIfAbsent(dependent.getName(), new ProjectCleanInfo(
                            dependent.getWorkspaceProject(), dependent, dependent.getName()));
                    }
                }
            }
        }
        try
        {
            for (ProjectCleanInfo info : targets.values())
            {
                scope.targets.add(new RestartProject(info, info.dtProject == null ? null : prepare.apply(info.dtProject)));
            }
            for (ProjectCleanInfo info : siblings.values())
            {
                scope.siblings.add(new RestartProject(info, prepare.apply(info.dtProject)));
            }
            return scope;
        }
        catch (RuntimeException e)
        {
            scope.cleanup();
            throw e;
        }
    }

    static final class RestartProject
    {
        final ProjectCleanInfo info;
        final ProjectRestartWaiter waiter;
        Boolean waitCompleted;
        boolean observedStopped;

        RestartProject(ProjectCleanInfo info, ProjectRestartWaiter waiter)
        {
            this.info = info;
            this.waiter = waiter;
        }
    }

    static final class RestartScope
    {
        final List<RestartProject> targets = new ArrayList<>();
        final List<RestartProject> siblings = new ArrayList<>();
        final List<ProjectCleanInfo> admissionProjects = new ArrayList<>();

        List<RestartProject> all()
        {
            List<RestartProject> all = new ArrayList<>(targets);
            all.addAll(siblings);
            return all;
        }

        void cleanup()
        {
            for (RestartProject project : all())
            {
                if (project.waiter != null)
                {
                    project.waiter.cleanup();
                }
            }
        }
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

        List<ProjectCleanInfo> recoveryScope(RestartScope scope)
        {
            Map<String, ProjectCleanInfo> projects = new LinkedHashMap<>();
            for (RestartProject project : scope.all())
            {
                projects.putIfAbsent(project.info.name, project.info);
            }
            if (manager != null)
            {
                for (RestartProject project : scope.all())
                {
                    IDtProject parent = project.info.dtProject == null ? null
                        : manager.findParentProject(project.info.dtProject);
                    while (parent != null && !projects.containsKey(parent.getName()))
                    {
                        projects.put(parent.getName(), new ProjectCleanInfo(
                            parent.getWorkspaceProject(), parent, parent.getName()));
                        parent = manager.findParentProject(parent);
                    }
                }
            }
            return new ArrayList<>(projects.values());
        }

        ProjectRestartWaiter prepare(IDtProject project)
        {
            return LifecycleWaiter.prepareForRestart(project);
        }

        RestartJobFailureSignal watchFailures()
        {
            return new RestartJobFailureSignal();
        }

        boolean isStarted(IDtProject project)
        {
            try
            {
                return workspace != null && workspace.isStarted(project);
            }
            catch (RuntimeException e)
            {
                Activator.logWarning("Could not verify restart of '" + project.getName() + "': " + e.getMessage()); //$NON-NLS-1$ //$NON-NLS-2$
                return false;
            }
        }

        Collection<IDtProject> recover(List<ProjectCleanInfo> projects, IProgressMonitor monitor)
        {
            List<IDtProject> issued = new ArrayList<>();
            if (workspace == null)
            {
                return issued;
            }
            for (ProjectCleanInfo info : projects)
            {
                if (monitor.isCanceled())
                {
                    break;
                }
                try
                {
                    workspace.startWorkspaceProjects(Collections.singletonList(
                        new WorkspaceProjectStartRequest(info.project, ProjectStartType.CLEAN_IMPORT)), monitor);
                    issued.add(info.dtProject);
                }
                catch (RuntimeException e)
                {
                    Activator.logWarning("Could not recover dependent project '" + info.name + "': " //$NON-NLS-1$ //$NON-NLS-2$
                        + e.getMessage());
                }
            }
            return issued;
        }

        boolean awaitStarted(IDtProject project, long timeoutMs)
        {
            return LifecycleWaiter.waitForProjectStarted(project, timeoutMs);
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
                return null;
            }
        }

        Boolean restartQueued(ProjectCleanInfo info)
        {
            if (bootstrap == null || manager == null || info.dtProject == null)
            {
                return null;
            }
            // Keep the original identity too: EDT removes its registration during disposal.
            if (bootstrap.isDtProjectScheduledToRestart(info.dtProject))
            {
                return true;
            }
            IDtProject current = manager.getDtProject(info.project);
            return current != null && current != info.dtProject
                && bootstrap.isDtProjectScheduledToRestart(current);
        }

        Boolean restartPending(ProjectCleanInfo info, RestartJobFailureSignal failure)
        {
            try
            {
                // The bootstrap transfers requests to the job manager: query the queue FIRST.
                Boolean queued = restartQueued(info);
                return failure.hasPendingRestartJobs() || Boolean.TRUE.equals(queued) ? Boolean.TRUE : queued;
            }
            catch (RuntimeException e)
            {
                return null;
            }
        }

        boolean awaitRestarts(RestartScope scope, RestartJobFailureSignal failure, long timeoutMs)
        {
            if (scope.all().stream().noneMatch(project -> project.info.lifecycleApplicable))
            {
                return true;
            }
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
            return LifecycleWaiter.waitForQuiescence(
                () -> probe(realRemainingMs(deadline), () -> scope.all().stream().anyMatch(project ->
                    project.info.lifecycleApplicable && !Boolean.FALSE.equals(restartPending(project.info, failure))),
                    true), timeoutMs, restartQuietMs());
        }

        long restartQuietMs()
        {
            return RESTART_QUIET_MS;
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
        return runCleanPhase(projectsToClean, timeoutMs, action, () -> timeoutMs);
    }

    private static String runCleanPhase(List<ProjectCleanInfo> projectsToClean, long timeoutMs, ICleanAction action,
        java.util.function.LongSupplier remaining)
    {
        // Each build has its own bound, capped by the call's remaining budget. A timed-out build
        // ends the phase immediately; projects behind it must never be started.
        boolean completedAny = false;
        for (ProjectCleanInfo info : projectsToClean)
        {
            String error = cleanOneBounded(info, Math.min(timeoutMs, remaining.getAsLong()), action);
            if (error != null)
            {
                return completedAny ? ToolResult.markErrorWithUnknownMutationOutcome(error) : error;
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
    private static String cleanOneBounded(ProjectCleanInfo info, long timeoutMs, ICleanAction action)
    {
        if (timeoutMs <= 0)
        {
            return notStartedError(info.name, timeoutMs);
        }
        BoundedJob.Result result = BoundedJob.run(NAME + ": clean build " + info.name, timeoutMs, //$NON-NLS-1$
            monitor -> action.clean(info, monitor));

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
            return ToolResult.error("The clean build" + onProject(info.name) + " was cancelled before " //$NON-NLS-1$ //$NON-NLS-2$
                + "it started, so nothing was cleaned. Retry; if it keeps happening, EDT is shutting " //$NON-NLS-1$
                + "down or another operation is cancelling background jobs.").toJson(); //$NON-NLS-1$
        case COMPLETED:
            break;
        default:
            // Fail CLOSED on an outcome added to BoundedJob later. The old 'default: break' fell
            // through to the no-error path below, which would report a clean that never happened
            // as a success — the exact failure mode this switch exists to prevent.
            return ToolResult.errorWithUnknownMutationOutcome(
                "The clean build" + onProject(info.name) //$NON-NLS-1$
                + " ended in an " //$NON-NLS-1$
                + "unrecognised state (" + result.getOutcome() + "), so whether it ran is unknown. " //$NON-NLS-1$ //$NON-NLS-2$
                + "Check the project with list_projects before relying on the model.").toJson(); //$NON-NLS-1$
        }

        Throwable failure = result.getFailure();
        if (failure != null)
        {
            // Same shape as the surrounding catch: the clean build failed for a real reason.
            Activator.logError("Error during project clean", failure); //$NON-NLS-1$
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
        return ToolResult.error("The clean build" + onProject(projectName) + " did not START " //$NON-NLS-1$ //$NON-NLS-2$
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
            + "the model. " + lever).toJson(); //$NON-NLS-1$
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
        Activator.logInfo("Cleaning project (CLEAN_BUILD): " + project.getName()); //$NON-NLS-1$
        
        // Step 1: Refresh from disk to detect external changes
        project.refreshLocal(IResource.DEPTH_INFINITE, monitor);
        
        // Step 2: Trigger Eclipse Clean Build - this invokes EDT's clean handler
        // which stops project context, clears all data, and reimports
        project.build(IncrementalProjectBuilder.CLEAN_BUILD, monitor);
        
        Activator.logInfo("Clean build scheduled for: " + project.getName()); //$NON-NLS-1$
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
