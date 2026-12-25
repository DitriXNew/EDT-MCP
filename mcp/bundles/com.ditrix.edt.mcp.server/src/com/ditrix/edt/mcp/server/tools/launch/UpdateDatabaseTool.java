/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.launch;

import com.ditrix.edt.mcp.server.utils.LaunchPortConflictMessages;
import com.ditrix.edt.mcp.server.utils.LaunchConflictWatches;
import com.ditrix.edt.mcp.server.utils.LaunchSessionLookup;
import com.ditrix.edt.mcp.server.utils.LaunchAttribution;
import com.ditrix.edt.mcp.server.utils.LaunchShells;
import com.ditrix.edt.mcp.server.utils.LaunchSyncStates;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.debug.core.DebugPlugin;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.ILaunchManager;
import org.eclipse.swt.widgets.Shell;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.MutationMarkers;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.tools.base.OperationJob;
import com.ditrix.edt.mcp.server.utils.ApplicationSupport;
import com.ditrix.edt.mcp.server.utils.ApplicationUpdateJobs;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.BackgroundJobPolling;
import com.ditrix.edt.mcp.server.utils.BackgroundJobRenderer;
import com.ditrix.edt.mcp.server.utils.BranchInfobaseBinding;
import com.ditrix.edt.mcp.server.utils.DebugServerTargetSupport;
import com.ditrix.edt.mcp.server.utils.ExternalInfobaseChangesPolicy;
import com.ditrix.edt.mcp.server.utils.InfobaseAuthDialogSuppressor;
import com.ditrix.edt.mcp.server.utils.InfobaseSessionErrorProjection;
import com.ditrix.edt.mcp.server.utils.InfobaseSessionSupport;
import com.ditrix.edt.mcp.server.utils.InfobaseSessionSupport.ReadResult;
import com.ditrix.edt.mcp.server.utils.InfobaseSessionSupport.SessionInfo;
import com.ditrix.edt.mcp.server.utils.LaunchConfigUtils;
import com.ditrix.edt.mcp.server.utils.LaunchLifecycleUtils;
import com.ditrix.edt.mcp.server.utils.LaunchUpdateDialogAutoConfirmer;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker;
import com.ditrix.edt.mcp.server.utils.StandaloneServerPortConflictPolicy;
import com.ditrix.edt.mcp.server.utils.StandaloneServerStateRecovery;
import com.ditrix.edt.mcp.server.utils.StrayModuleFiles;
import com.e1c.g5.dt.applications.ApplicationException;
import com.e1c.g5.dt.applications.ApplicationUpdateState;
import com.e1c.g5.dt.applications.ApplicationUpdateType;
import com.e1c.g5.dt.applications.ExecutionContext;
import com.e1c.g5.dt.applications.IApplication;
import com.e1c.g5.dt.applications.IApplicationManager;

/**
 * Tool to update database (infobase) for an application.
 * Supports full and incremental update modes.
 */
public class UpdateDatabaseTool implements IMcpTool
{
    private static final String CONFIRM = "confirm"; //$NON-NLS-1$
    private static final String WAIT_SECONDS = "waitSeconds"; //$NON-NLS-1$
    private static final String JOB_ID = "jobId"; //$NON-NLS-1$
    private static final String LAUNCH_CONFIGURATION = "Launch configuration '"; //$NON-NLS-1$
    private static final String NOTHING_WAS_UPDATED_RETRY_IN = ". Nothing was updated. Retry in a moment, or pass projectName + applicationId " //$NON-NLS-1$
                + "explicitly (get_applications lists the application ids)."; //$NON-NLS-1$
    private static final String AND_PROJECT = "and project '"; //$NON-NLS-1$
    private static final String DATABASE_UPDATE_FAILED = "Database update failed: "; //$NON-NLS-1$

    public static final String NAME = "update_database"; //$NON-NLS-1$

    static final int DEFAULT_WAIT_SECONDS = 20;
    static final int MAX_WAIT_SECONDS = 45;
    private final BackgroundJobs jobs;
    private final ApplicationUpdateJobs updates;

    public UpdateDatabaseTool()
    {
        this(BackgroundJobs.shared(), ApplicationUpdateJobs.shared());
    }

    UpdateDatabaseTool(BackgroundJobs jobs, ApplicationUpdateJobs updates)
    {
        this.jobs = jobs;
        this.updates = updates;
    }

    /** What every refusal before the update ran says was NOT done. */
    private static final String NOT_UPDATED = "The database was NOT updated"; //$NON-NLS-1$

    /** Appended to a target refusal met before anything was stopped. */
    private static final String NOTHING_TERMINATED =
        " The infobase was not updated and no client was terminated."; //$NON-NLS-1$

    /** Appended to a target refusal met after a client may have been terminated. */
    private static final String NOT_UPDATED_NOTE = " The infobase was not updated."; //$NON-NLS-1$

    /** Output key: whether a running 1C client was terminated to free the infobase. */
    private static final String KEY_TERMINATED_CLIENT = "terminatedClient"; //$NON-NLS-1$

    /** Input param: skip the current-branch binding check of the target infobase. */
    static final String KEY_IGNORE_BRANCH_BINDING = "ignoreBranchBinding"; //$NON-NLS-1$

    /** Output key: display name of the target application. */
    private static final String KEY_APPLICATION_NAME = "applicationName"; //$NON-NLS-1$
    /** Output key: update mode applied (FULL or INCREMENTAL). */
    private static final String KEY_UPDATE_TYPE = "updateType"; //$NON-NLS-1$
    /** Output key: application update state before the update. */
    private static final String KEY_STATE_BEFORE = "stateBefore"; //$NON-NLS-1$
    /** Output key: EDT moved the standalone server to free ports to let the update through. */
    private static final String KEY_PORTS_REASSIGNED = "standaloneServerPortsReassigned"; //$NON-NLS-1$

    /**
     * Cap on how many {@link Throwable#getCause()} hops {@link #describeInternalInfoHint} walks,
     * guarding against a cyclical cause chain.
     */
    private static final int MAX_CAUSE_CHAIN_DEPTH = 10;

    /**
     * Cap on how many applications an ambiguity refusal spells out before it defers to
     * {@code get_applications} for the rest.
     */
    private static final int MAX_LISTED_CANDIDATES = 10;

    @Override
    public String getName()
    {
        return NAME;
    }
    
    @Override
    public String getDescription()
    {
        return "Apply the current EDT configuration to an infobase. Before applying, call " //$NON-NLS-1$
            + "infobase_sessions(action='list'); any non-agent session blocks the update, so " //$NON-NLS-1$
            + "clear it with action='terminate' and confirm=true. DESTRUCTIVE: call once WITHOUT " //$NON-NLS-1$
            + "confirm to preview, then again with confirm=true to apply. " //$NON-NLS-1$
            + "Returns a jobId when not finished within waitSeconds; poll get_job_status. Full parameters and " //$NON-NLS-1$
            + "examples: call get_tool_guide('update_database')."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .stringProperty("launchConfigurationName", //$NON-NLS-1$
                "Exact runtime-client config name from list_configurations (preferred target).") //$NON-NLS-1$
            .stringProperty("projectName", //$NON-NLS-1$
                "EDT project name; required if launchConfigurationName is omitted. An extension " //$NON-NLS-1$
                + "project without applications of its own targets its base project's application " //$NON-NLS-1$
                + "(the whole infobase is updated); an external-objects project is refused.") //$NON-NLS-1$
            .stringProperty(McpKeys.APPLICATION_ID,
                "Application ID from get_applications; required if launchConfigurationName is omitted.") //$NON-NLS-1$
            .booleanProperty("fullUpdate", //$NON-NLS-1$
                "true = full reload, false = incremental (default false).") //$NON-NLS-1$
            .booleanProperty(CONFIRM,
                "true = apply the update; default false = preview only (resolves the target and " //$NON-NLS-1$
                + "reports what would change WITHOUT mutating the infobase).") //$NON-NLS-1$
            .stringProperty("externalInfobaseChanges", //$NON-NLS-1$
                ExternalInfobaseChangesPolicy.PARAMETER_DESCRIPTION)
            .stringProperty("standaloneServerPortConflict", //$NON-NLS-1$
                StandaloneServerPortConflictPolicy.PARAMETER_DESCRIPTION)
            .booleanProperty("terminateRunningClients", //$NON-NLS-1$
                "Default true: first terminates 1C clients THIS EDT launched on the infobase; false keeps " //$NON-NLS-1$
                + "them, and the update fails if one holds the infobase exclusively.") //$NON-NLS-1$
            .booleanProperty("checkInfobaseSessions", //$NON-NLS-1$
                "Default true: refuse while infobase_sessions finds a non-agent standalone-server " //$NON-NLS-1$
                + "session; false skips this check.") //$NON-NLS-1$
            .booleanProperty(KEY_IGNORE_BRANCH_BINDING,
                "true skips the refusal of a target whose infobase is not bound to the project's " //$NON-NLS-1$
                + "current Git branch (default false).") //$NON-NLS-1$
            .integerProperty(WAIT_SECONDS,
                "Seconds to wait before returning a jobId; defaults to " //$NON-NLS-1$
                    + DEFAULT_WAIT_SECONDS + ", accepts 0 to " + MAX_WAIT_SECONDS + ".", 0, MAX_WAIT_SECONDS) //$NON-NLS-1$ //$NON-NLS-2$
            .build();
    }

    @Override
    public String getOutputSchema()
    {
        return JsonSchemaBuilder.object()
            .booleanProperty("success", "Whether the operation succeeded", true) //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("error", "Human-readable failure message when success=false.") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty(JOB_ID, "Background update id; poll get_job_status.") //$NON-NLS-1$
            .stringProperty("status", "Background job state when the update is pending.") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty(McpKeys.ACTION, "Either 'preview' (nothing changed) or 'updated' (applied).") //$NON-NLS-1$
            .booleanProperty("confirmationRequired", //$NON-NLS-1$
                "true on a preview (no infobase change made); absent/false once updated.") //$NON-NLS-1$
            .stringProperty(McpKeys.PROJECT, "Requested EDT project name.") //$NON-NLS-1$
            .stringProperty(ApplicationSupport.KEY_INHERITED_FROM_PROJECT,
                "Base project whose application is updated; present only when the requested " //$NON-NLS-1$
                    + "extension project has no applications of its own.") //$NON-NLS-1$
            .stringProperty(McpKeys.APPLICATION_ID, "Target application ID.") //$NON-NLS-1$
            .stringProperty(KEY_APPLICATION_NAME, "Display name of the target application.") //$NON-NLS-1$
            .stringProperty(KEY_UPDATE_TYPE, "Update mode applied: FULL or INCREMENTAL.") //$NON-NLS-1$
            .stringProperty(KEY_STATE_BEFORE, "Application update state before the update.") //$NON-NLS-1$
            .stringProperty("stateAfter", //$NON-NLS-1$
                "Authoritative state returned by the update operation after this call.") //$NON-NLS-1$
            .stringProperty(McpKeys.MESSAGE, "Human-readable status message for the update.") //$NON-NLS-1$
            .booleanProperty(KEY_TERMINATED_CLIENT,
                "Present and true ONLY when an applied update (confirm=true) terminated a running " //$NON-NLS-1$
                + "client to free the infobase; absent otherwise (preview, opt-out, or no running " //$NON-NLS-1$
                + "client).") //$NON-NLS-1$
            .booleanProperty("willTerminateRunningClients", //$NON-NLS-1$
                "On a preview: whether confirm=true would first terminate a running client " //$NON-NLS-1$
                + "(reflects terminateRunningClients).") //$NON-NLS-1$
            .booleanProperty("willCheckInfobaseSessions", //$NON-NLS-1$
                "On a preview: whether confirm=true checks standalone-server sessions before updating.") //$NON-NLS-1$
            .booleanProperty("reachable", //$NON-NLS-1$
                "On a session-blocking refusal, true because the returned sessions were observed.") //$NON-NLS-1$
            .objectArrayProperty("sessions", //$NON-NLS-1$
                "On a session-blocking refusal, the observed non-agent sessions; sensitive user " //$NON-NLS-1$
                    + "and host fields are omitted.") //$NON-NLS-1$
            .booleanProperty("mutationCommitted", //$NON-NLS-1$
                "Present as true when a failed call definitely changed client/session or " //$NON-NLS-1$
                    + "standalone-server configuration state.") //$NON-NLS-1$
            .booleanProperty("mutationOutcomeUnknown", //$NON-NLS-1$
                "Present as true when the update API was entered but the infobase mutation " //$NON-NLS-1$
                    + "outcome could not be determined.") //$NON-NLS-1$
            .stringProperty("causeMessage", //$NON-NLS-1$
                "Message from an ApplicationException cause, when EDT supplies one.") //$NON-NLS-1$
            .stringProperty("causeType", //$NON-NLS-1$
                "Simple type name of an ApplicationException cause, when EDT supplies one.") //$NON-NLS-1$
            .booleanProperty(KEY_PORTS_REASSIGNED,
                "Present and true ONLY when standaloneServerPortConflict=reassign was applied: " //$NON-NLS-1$
                + "EDT moved the standalone server to free ports and REWROTE its configuration, " //$NON-NLS-1$
                + "so the address its clients connect to has changed.") //$NON-NLS-1$
            .stringProperty(StrayModuleFiles.KEY_WARNING,
                "Present when a project holds .bsl files outside its source folder; never blocks the update.") //$NON-NLS-1$
            .objectArrayProperty(StrayModuleFiles.KEY_STRAY_MODULE_FILES,
                "Per project: total, scanComplete and up to 10 project-relative paths of those files.") //$NON-NLS-1$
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
        // getUpdateState()/update() open a live connection to run the database update
        // (issue #270) — the classic case #194 introduced the auth dialog for.
        return true;
    }

    @Override
    public String execute(Map<String, String> params)
    {
        if (!JsonUtils.extractBooleanArgument(params, CONFIRM, false)
            && com.ditrix.edt.mcp.server.host.HostKind.current() == com.ditrix.edt.mcp.server.host.HostKind.HEADLESS)
        {
            return com.ditrix.edt.mcp.server.utils.HeadlessInfobaseUpdate.runBounded(() -> executeRequest(params));
        }
        return executeRequest(params);
    }

    private String executeRequest(Map<String, String> params)
    {
        Redirect redirect = new Redirect();
        return redirect.annotate(executeRequest(params, redirect));
    }

    /**
     * The base project a request through a dependent project was redirected to. Every result of
     * such a call - preview, applied update, refusal, background-job result - names it, so the
     * caller sees which project and which infobase were acted on.
     */
    static final class Redirect
    {
        private String requestedProject;
        private String baseProject;
        private ApplicationSupport.PinnedTarget target;

        /** Pins what the routing saw; {@link #recheck(UnaryOperator)} confirms it after every wait. */
        void pin(ApplicationSupport.PinnedTarget pinned)
        {
            this.target = pinned;
        }

        /**
         * @param id the application the update targets, checked again by {@link #recheck(UnaryOperator)}
         * @param rule runs the selection of an application the caller did not name again (the only application
         *     of the project behind an unbound launch configuration); {@code null} when the id was named
         */
        void application(String id, Supplier<String> rule)
        {
            if (target != null)
            {
                target.application(id, rule);
            }
        }

        /** @return whether the request names a dependent project whose base is re-checked after every wait */
        boolean guardsDependentProject()
        {
            return target != null && target.dependent();
        }

        /**
         * The shared re-check of the routed target ({@link ApplicationSupport.PinnedTarget#recheck}), run under
         * the lock right before the first side effect and again before every update attempt. A request that was
         * never routed has nothing to confirm and is refused (fail closed).
         *
         * @param state the strict-write readiness check of a project name ({@code null} = ready)
         * @return the refusal sentence, or {@code null} when the target is unchanged and ready
         */
        String recheck(UnaryOperator<String> state)
        {
            return target == null ? "The update target was not routed, so it cannot be confirmed." //$NON-NLS-1$
                : target.recheck(state);
        }

        /**
         * The re-check of {@link #recheck(UnaryOperator)} without its reads ({@link
         * ApplicationSupport.PinnedTarget#recheckWithoutRead}): behind the first owner read at routing, and
         * behind a bounded wait of the confirmation sequence itself (the branch binding probe, arming the
         * update dialog auto-confirmer), where the owner is not read a second time.
         *
         * @param state the strict-write readiness check of a project name ({@code null} = ready)
         * @return the refusal sentence, or {@code null} when the target is unchanged and ready
         */
        String recheckWithoutRead(UnaryOperator<String> state)
        {
            return target == null ? "The update target was not routed, so it cannot be confirmed." //$NON-NLS-1$
                : target.recheckWithoutRead(state);
        }

        /**
         * The projects an update that continues with {@code effective} publishes for, whoever owns the
         * application: that project, the project the caller named, and the base routing pinned. An update of a
         * dependent project goes through its base even when the extension has applications of its own, so the
         * base belongs here in both cases - a base change of another extension of the same base reserves it and
         * has to find this update, and this update has to find that reservation.
         */
        java.util.Set<String> involvedProjects(String effective)
        {
            java.util.Set<String> projects = new java.util.LinkedHashSet<>();
            projects.add(effective);
            addIfNamed(projects, requestedProject);
            addIfNamed(projects, baseProject);
            if (target != null)
            {
                addIfNamed(projects, target.requestedProject());
                addIfNamed(projects, target.routedBase());
                addIfNamed(projects, target.inheritedFromProject());
            }
            return projects;
        }

        private static void addIfNamed(java.util.Set<String> projects, String name)
        {
            if (name != null)
            {
                projects.add(name);
            }
        }

        void set(String requestedProject, String baseProject)
        {
            this.requestedProject = requestedProject;
            this.baseProject = baseProject;
        }

        /** @return the project the caller named when it was redirected, otherwise {@code null} */
        String requestedProject()
        {
            return requestedProject;
        }

        String annotate(String json)
        {
            return ApplicationSupport.markInherited(json, requestedProject, baseProject, note());
        }

        private String note()
        {
            return requestedProject == null ? null : redirectNote(requestedProject, baseProject);
        }
    }

    /**
     * The check that runs before the server pre-flight and before every update attempt - each of them behind
     * a wait (the client termination, the session read, the server-name lookup, the pre-flight, a recovery
     * stop). It confirms the routed target with its owner READ AGAIN, then the branch binding.
     *
     * <h2>The update dialog auto-confirmer: armed for the platform update only</h2>
     * The armed matchers answer dialogs by what they look like - the restructure matcher by the title alone -
     * so while they are armed they also answer a dialog that some other operation raised. This check therefore
     * owns the arming, and the confirmer is armed exactly from the end of a PASSING attempt check to the end
     * of that attempt:
     * <ul>
     *   <li>{@link #preflightRefusalOrNull()} arms nothing: the pre-flight that follows waits for a server and
     *       can raise none of this update's dialogs.</li>
     *   <li>{@link #refusalOrNull()} arms last, behind the owner read and the branch binding (bounded waits
     *       that are not the update), and confirms what needs no read once more behind the arming (a UI-thread
     *       hand-off). When that last confirmation refuses or throws, it disarms before it returns.</li>
     *   <li>{@link #attemptFinished()} disarms as soon as the platform update returned or threw - before a
     *       recovery stop, the retry check, a restoration of the stopped server and the caller's handling.</li>
     * </ul>
     * Balance: {@code arm} either returns {@code true} (one disarm is owed, and {@link #suspend()} pays it
     * exactly once), returns {@code false} (nothing was armed) or throws with nothing armed (it is atomic, see
     * {@code LaunchUpdateDialogAutoConfirmer.armCounted}). The caller's {@code finally} calls
     * {@link #suspend()} once more as a backstop; it is a no-op on every path above.
     */
    static final class AttemptCheck implements StandaloneServerStateRecovery.AttemptGuard
    {
        private final Supplier<String> targetRecheck;
        private final Supplier<String> branchBinding;
        private final Supplier<String> readFreeRecheck;
        private final BooleanSupplier arm;
        private final Runnable disarm;
        private boolean armed;
        private boolean entered;

        /**
         * @param targetRecheck the full re-check of the routed target (it reads the owner); returns the refusal,
         *     or {@code null} when the target holds
         * @param branchBinding returns the branch binding refusal, or {@code null} when bound or not checked
         * @param readFreeRecheck the re-check of the target without its reads; returns the refusal or {@code null}
         * @param arm arms the dialog auto-confirmer; {@code true} when a matching disarm is owed, {@code false}
         *     or an exception when nothing was armed
         * @param disarm the matching disarm; must not throw
         */
        AttemptCheck(Supplier<String> targetRecheck, Supplier<String> branchBinding,
            Supplier<String> readFreeRecheck, BooleanSupplier arm, Runnable disarm)
        {
            this.targetRecheck = targetRecheck;
            this.branchBinding = branchBinding;
            this.readFreeRecheck = readFreeRecheck;
            this.arm = arm;
            this.disarm = disarm;
        }

        @Override
        public String preflightRefusalOrNull()
        {
            suspend();
            return confirmedByReading();
        }

        @Override
        public String refusalOrNull()
        {
            suspend();
            String refused = confirmedByReading();
            if (refused != null)
            {
                return refused;
            }
            boolean passed = false;
            // An arm that throws armed nothing (it is atomic), so nothing is owed for it.
            armed = arm.getAsBoolean();
            try
            {
                String moved = readFreeRecheck.get();
                passed = moved == null;
                return passed ? null : moved + NOT_UPDATED_NOTE;
            }
            finally
            {
                if (!passed)
                {
                    // No attempt follows a refusal or a failed check: nothing may stay armed behind it.
                    suspend();
                }
            }
        }

        /** The confirmations that wait - the owner read, then the branch binding - with nothing armed. */
        private String confirmedByReading()
        {
            String changed = targetRecheck.get();
            if (changed != null)
            {
                return changed + NOT_UPDATED_NOTE;
            }
            return branchBinding.get();
        }

        @Override
        public void updateEntered()
        {
            entered = true;
        }

        @Override
        public void attemptFinished()
        {
            suspend();
        }

        /** @return whether the platform update was entered at least once */
        boolean entered()
        {
            return entered;
        }

        /**
         * Disarms the auto-confirmer when this check holds an arm. Idempotent: the arm is given up before the
         * disarm runs, so it is never paid twice.
         */
        void suspend()
        {
            if (armed)
            {
                armed = false;
                disarm.run();
            }
        }
    }

    /**
     * What a redirected call acts on. Confirmed in EDT's own {@code IInfobaseSynchronizationManager}:
     * {@code updateInfobase}/{@code reloadInfobase} of a project also process the extension projects
     * that depend on it, so the update covers the whole infobase - not the requested project alone.
     */
    static String redirectNote(String requestedProject, String baseProject)
    {
        return "NOTE: project '" + requestedProject + "' has no applications of its own, so this " //$NON-NLS-1$ //$NON-NLS-2$
            + "targets the application of its base project '" + baseProject + "'. EDT updates that " //$NON-NLS-1$ //$NON-NLS-2$
            + "infobase as a whole through '" + baseProject + "' - the base configuration and the " //$NON-NLS-1$ //$NON-NLS-2$
            + "extension projects it synchronizes - exactly as update_database on '" + baseProject //$NON-NLS-1$
            + "' would, not '" + requestedProject + "' alone."; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Where an update request goes after the dependent-project rules: the project that the state check, the
     * update job key, the per-infobase lock and the branch binding are keyed by, or the refusal to return.
     */
    static final class Route
    {
        final String projectName;
        final String errorJson;

        private Route(String projectName, String errorJson)
        {
            this.projectName = projectName;
            this.errorJson = errorJson;
        }

        static Route of(String projectName)
        {
            return new Route(projectName, null);
        }

        static Route error(String errorJson)
        {
            return new Route(null, errorJson);
        }
    }

    /**
     * Routes a request through the dependent-project rules, in an order that never reads an application list
     * of a project that is not ready: an external-objects project is refused (it is not deployed to the
     * infobase); the requested project AND its base project are checked for building / reloading BEFORE any
     * application is read; only then is the owner of the application resolved, and an extension without
     * applications of its own continues as its base project. A configuration project, or a project that is
     * not open (named by the checks that follow), is only state-checked.
     *
     * @param projectName the project the call names
     * @param project the open project, or {@code null} when it is missing or closed
     * @param dependents how dependent projects and their base are found
     * @param state the strict-write state check of a project name ({@code null} = ready)
     * @param ownerReader reads the applications and resolves the owner; called only after the state check
     * @param redirect receives the requested/base pair when the request is redirected
     * @return the project to continue with, or the refusal
     */
    static Route route(String projectName, IProject project, ApplicationSupport.DependentProjects dependents,
        UnaryOperator<String> state, Function<IProject, ApplicationSupport.ApplicationOwner> ownerReader,
        Redirect redirect)
    {
        if (project != null && dependents.isClassificationUnknown(project))
        {
            // Neither the runtime project nor the natures could be read: not a configuration project to
            // update as is, not an extension to redirect - nothing is assumed.
            return Route.error(ToolResult.error("Cannot classify project '" + projectName + "' (EDT may still be " //$NON-NLS-1$ //$NON-NLS-2$
                + "loading it); the database was NOT updated. Retry once the project has settled.") //$NON-NLS-1$
                .toJson());
        }
        // Pinned BEFORE anything is read: the re-check after every wait compares against what routing saw. An
        // update goes through the base, so a dependent project needs a resolved base even with own applications.
        ApplicationSupport.PinnedTarget target = ApplicationSupport.PinnedTarget.capture(projectName, project,
            dependents, true);
        if (target.dependent() && target.externalObjects())
        {
            return Route.error(externalObjectsRefusal(projectName, project, dependents));
        }
        redirect.pin(target);
        // Only a runtime-resolved, open base is a base: a name from the manifest proves nothing.
        String notReady = ApplicationSupport.notReadyRefusal(projectName, target.routedBase(), state);
        if (notReady != null)
        {
            return Route.error(ToolResult.error(notReady).toJson());
        }
        if (!target.dependent())
        {
            return Route.of(projectName);
        }
        ApplicationSupport.ApplicationOwner owner = ownerReader.apply(project);
        if (!owner.ok())
        {
            return Route.error(owner.errorJson());
        }
        target.owner(owner, () -> ownerReader.apply(project));
        if (owner.inheritedFromProject() == null && target.routedBase() == null)
        {
            // An extension with applications of its own, whose base did not resolve: the confirmed update goes
            // through the base and would be refused after the preview, so the preview must not promise it.
            return Route.error(ToolResult.error("The base project of '" + projectName + "' could not be " //$NON-NLS-1$ //$NON-NLS-2$
                + "resolved (EDT may still be loading it, or the base project is closed), so the target " //$NON-NLS-1$
                + "cannot be confirmed. " + NOT_UPDATED + ". Retry once the base project is open.").toJson()); //$NON-NLS-1$
        }
        // The owner read is a wait: the base, the kind and the readiness pinned before it are confirmed against
        // what it listed, so neither the preview nor the job starts from a link that changed during the listing.
        String moved = target.recheckWithoutRead(state);
        if (moved != null)
        {
            return Route.error(ToolResult.error(moved + " " + NOT_UPDATED + ".").toJson()); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return Route.of(effectiveProject(projectName, owner, redirect));
    }

    /**
     * The project the rest of the call is keyed by: the base project when the owner of the application is
     * the base of the requested project (recorded in {@code redirect}), otherwise the requested project.
     */
    static String effectiveProject(String projectName, ApplicationSupport.ApplicationOwner owner,
        Redirect redirect)
    {
        if (owner.inheritedFromProject() == null)
        {
            return projectName;
        }
        // The call is routed to the base now: the re-check under the lock refuses when the base changed.
        redirect.set(projectName, owner.inheritedFromProject());
        return owner.inheritedFromProject();
    }

    /** The base project's name for a message: the resolved one, else the one the manifest declares. */
    private static String baseProjectName(IProject project, ApplicationSupport.DependentProjects dependents)
    {
        IProject base = dependents.baseOf(project);
        return base != null ? base.getName() : dependents.declaredBaseName(project);
    }

    /**
     * An external-objects project is not deployed to the infobase: it is not redirected to its base. A
     * project whose kind cannot be read (neither the runtime project nor its natures) is refused the same
     * way, because redirecting it could update the infobase of a project that is not an extension.
     */
    static String externalObjectsRefusal(String projectName, IProject project,
        ApplicationSupport.DependentProjects dependents)
    {
        String base = baseProjectName(project, dependents);
        return ToolResult.error("Project '" + projectName + "' is an external-objects project (or its kind " //$NON-NLS-1$ //$NON-NLS-2$
            + "could not be determined): it is not deployed to the infobase, so there is nothing to " //$NON-NLS-1$
            + "update through it. " //$NON-NLS-1$
            + (base == null ? "Update its base configuration project explicitly if you mean to update " //$NON-NLS-1$
                + "the infobase. " //$NON-NLS-1$
                : "Update the base project '" + base + "' explicitly if you mean to update the infobase. ") //$NON-NLS-1$ //$NON-NLS-2$
            + NOT_UPDATED + ".").toJson(); //$NON-NLS-1$
    }

    /**
     * Resolves the owner of the application an extension is updated through. Runs only after the state
     * gate of {@link #route}: it reads the application lists.
     */
    private static ApplicationSupport.ApplicationOwner resolveUpdateOwner(IProject project,
        ApplicationSupport.DependentProjects dependents)
    {
        String projectName = project.getName();
        try
        {
            ApplicationSupport.ManagerResult mr = ApplicationSupport.resolveManager(projectName);
            if (!mr.ok())
            {
                return new ApplicationSupport.ApplicationOwner(null, null, mr.errorJson());
            }
            return ApplicationSupport.resolveApplicationOwner(mr.manager(), mr.project(),
                ApplicationSupport.LOOKUP_TIMEOUT_MS, NOT_UPDATED, dependents);
        }
        catch (Exception e)
        {
            Log.error("Error resolving the update target of project " + projectName, e); //$NON-NLS-1$
            return new ApplicationSupport.ApplicationOwner(null, null, ToolResult.error(
                "Could not resolve the applications of project '" + projectName + "': " //$NON-NLS-1$ //$NON-NLS-2$
                + PlatformFailures.describe(e) + ". " + NOT_UPDATED + ". Retry, or pass the base " //$NON-NLS-1$ //$NON-NLS-2$
                + "configuration project name (get_applications lists the applications).").toJson()); //$NON-NLS-1$
        }
    }

    /**
     * The open project of that name, or {@code null} when it is missing or closed (named by later checks).
     * A failing lookup is NOT absence: it propagates, so the caller refuses instead of skipping the
     * classification of an extension / external-objects project.
     */
    private static IProject openProjectOrNull(String projectName)
    {
        ProjectContext ctx = ProjectContext.of(projectName);
        return ctx.isOpen() ? ctx.project() : null;
    }

    /** The refusal for a project lookup that failed (as opposed to a missing or closed project). */
    static String lookupFailureRefusal(String projectName, Exception e)
    {
        Log.error("Error looking up project " + projectName, e); //$NON-NLS-1$
        return ToolResult.error("Cannot look up project '" + projectName + "' (EDT may still be loading the " //$NON-NLS-1$ //$NON-NLS-2$
            + "workspace): " + PlatformFailures.describe(e) + ". The database was NOT updated. Retry once " //$NON-NLS-1$ //$NON-NLS-2$
            + "the project has settled.").toJson(); //$NON-NLS-1$
    }

    private String executeRequest(Map<String, String> params, Redirect redirect)
    {
        Integer waitSeconds = BackgroundJobPolling.readWaitSeconds(params, WAIT_SECONDS,
            DEFAULT_WAIT_SECONDS, MAX_WAIT_SECONDS);
        if (waitSeconds == null)
        {
            return BackgroundJobPolling.waitSecondsError(WAIT_SECONDS, params.get(WAIT_SECONDS),
                DEFAULT_WAIT_SECONDS, MAX_WAIT_SECONDS);
        }
        String configName = JsonUtils.extractStringArgument(params, "launchConfigurationName"); //$NON-NLS-1$
        String projectName = JsonUtils.extractStringArgument(params, "projectName"); //$NON-NLS-1$
        String applicationId = JsonUtils.extractStringArgument(params, McpKeys.APPLICATION_ID);
        boolean fullUpdate = JsonUtils.extractBooleanArgument(params, "fullUpdate", false); //$NON-NLS-1$
        boolean confirm = JsonUtils.extractBooleanArgument(params, CONFIRM, false);
        boolean terminateRunningClients =
            JsonUtils.extractBooleanArgument(params, "terminateRunningClients", true); //$NON-NLS-1$
        boolean checkInfobaseSessions =
            JsonUtils.extractBooleanArgument(params, "checkInfobaseSessions", true); //$NON-NLS-1$
        boolean ignoreBranchBinding =
            JsonUtils.extractBooleanArgument(params, KEY_IGNORE_BRANCH_BINDING, false);
        String rawPolicy = JsonUtils.extractStringArgument(params, "externalInfobaseChanges"); //$NON-NLS-1$
        ExternalInfobaseChangesPolicy externalChanges = ExternalInfobaseChangesPolicy.parse(rawPolicy);
        if (externalChanges == null)
        {
            return ToolResult.error("Unknown externalInfobaseChanges value: '" + rawPolicy //$NON-NLS-1$
                + "'. Accepted values: " + ExternalInfobaseChangesPolicy.acceptedValues()).toJson(); //$NON-NLS-1$
        }
        String rawPortPolicy =
            JsonUtils.extractStringArgument(params, "standaloneServerPortConflict"); //$NON-NLS-1$
        StandaloneServerPortConflictPolicy portPolicy =
            StandaloneServerPortConflictPolicy.parse(rawPortPolicy);
        if (portPolicy == null)
        {
            return ToolResult.error("Unknown standaloneServerPortConflict value: '" + rawPortPolicy //$NON-NLS-1$
                + "'. Accepted values: " //$NON-NLS-1$
                + StandaloneServerPortConflictPolicy.acceptedValues()).toJson();
        }

        boolean hasName = configName != null && !configName.isEmpty();
        String argError = validateDirectArguments(hasName, projectName, applicationId);
        if (argError != null)
        {
            return argError;
        }

        // Resolve via launch config if name is given — it fixes the project, and the
        // applicationId too when the configuration is actually bound to an application
        // (see effectiveApplicationId for the unbound case).
        if (hasName)
        {
            LaunchTarget target = namedLaunchConfigTarget(configName, applicationId);
            if (target.errorJson != null)
            {
                return target.errorJson;
            }
            projectName = target.projectName;
            applicationId = target.applicationId;
        }

        // An extension project has no applications of its own: its update goes through its base
        // project's application. From here on projectName is the project that OWNS the application,
        // so the state check, the per-infobase lock and the branch binding are all keyed by it - a
        // call named after the base and one named after the extension exclude each other.
        // Refuse only the transient BUILDING state; a missing/closed project falls through
        // to the value-naming "Project not found" below. A project this server just switched still
        // holds the previous branch's model; an update now would load that model into the infobase
        // (#922). For an extension both it and its base are checked BEFORE any application is read.
        ApplicationSupport.DependentProjects dependents = ApplicationSupport.EDT_DEPENDENT_PROJECTS;
        IProject requestedProject;
        try
        {
            requestedProject = openProjectOrNull(projectName);
        }
        catch (Exception e)
        {
            return lookupFailureRefusal(projectName, e);
        }
        Route route = route(projectName, requestedProject, dependents,
            name -> ProjectStateChecker.strictWriteErrorOrNull(name),
            p -> resolveUpdateOwner(p, dependents), redirect);
        if (route.errorJson != null)
        {
            return route.errorJson;
        }
        projectName = route.projectName;

        Supplier<String> derivedSelection = null;
        if (applicationId == null || applicationId.isEmpty())
        {
            // Only reachable through the launch-configuration branch: validateDirectArguments
            // makes applicationId mandatory in the projectName+applicationId mode. Runs AFTER
            // the BUILDING gate on purpose — enumerating the applications of a project that is
            // mid-build can observe an incomplete list, and the "exactly one" decision below
            // is only as trustworthy as that list. Guarded like updateDatabase's own body: an
            // unchecked failure from the platform must come back as this tool's JSON error, not
            // escape execute() (the protocol handler treats that as a contract violation).
            ApplicationFallback fallback = deriveSoleApplication(projectName, configName);
            if (fallback.errorJson != null)
            {
                return fallback.errorJson;
            }
            applicationId = fallback.applicationId;
            // Derived, not named: the same "exactly one application" rule runs again after every wait.
            String owningProject = projectName;
            derivedSelection = () -> soleApplicationIdOrNull(owningProject, configName);
        }

        redirect.application(applicationId, derivedSelection);
        java.util.Set<String> involved = redirect.involvedProjects(projectName);
        if (confirm)
        {
            String targetProject = projectName;
            String targetApplication = applicationId;
            // The job stores its own result, so the redirect and the stray-file warning are stated inside it too;
            // the scan runs after the update, so it never delays it.
            return startUpdateJob(projectName, applicationId, waitSeconds,
                () -> StrayModuleFiles.annotate(redirect.annotate(updateDatabase(targetProject, targetApplication,
                    fullUpdate, true, terminateRunningClients, checkInfobaseSessions, ignoreBranchBinding,
                    externalChanges, portPolicy, redirect)), involved), involved);
        }
        return StrayModuleFiles.annotate(updateDatabase(projectName, applicationId, fullUpdate, false,
            terminateRunningClients, checkInfobaseSessions, ignoreBranchBinding, externalChanges,
            portPolicy, redirect), involved);
    }

    /** Resolves the target a named launch configuration fixes; the target carries the error JSON when it cannot. */
    private static LaunchTarget namedLaunchConfigTarget(String configName, String applicationId)
    {
        ILaunchManager launchManager = DebugPlugin.getDefault().getLaunchManager();
        if (launchManager == null)
        {
            return LaunchTarget.error("Launch manager is not available"); //$NON-NLS-1$
        }
        ILaunchConfiguration cfg = LaunchConfigUtils.findLaunchConfigByName(launchManager, configName);
        if (cfg == null)
        {
            return LaunchTarget.error("Launch configuration not found: '" + configName //$NON-NLS-1$
                + "'. Use list_configurations to see what's available."); //$NON-NLS-1$
        }
        return resolveLaunchConfigTarget(cfg, applicationId);
    }

    /**
     * Derives the sole application of the project a launch configuration resolved to; the fallback carries the
     * error JSON when the project has no application manager, not exactly one application, or the lookup threw.
     */
    private static ApplicationFallback deriveSoleApplication(String projectName, String configName)
    {
        try
        {
            ApplicationSupport.ManagerResult mr = ApplicationSupport.resolveManager(projectName);
            if (!mr.ok())
            {
                return new ApplicationFallback(null, mr.errorJson());
            }
            return resolveSoleApplicationId(mr.project(), mr.manager(), projectName, configName);
        }
        catch (Exception e)
        {
            Log.error("Error deriving the update target for launch configuration " //$NON-NLS-1$
                + configName, e);
            return ApplicationFallback.error("Could not derive the update target of launch " //$NON-NLS-1$
                + "configuration '" + configName + "': " + e //$NON-NLS-1$ //$NON-NLS-2$
                + ". Pass projectName + applicationId explicitly (get_applications lists the " //$NON-NLS-1$
                + "application ids)."); //$NON-NLS-1$
        }
    }

    String startUpdateJob(String projectName, String applicationId, int waitSeconds,
        java.util.function.Supplier<String> work)
    {
        return startUpdateJob(projectName, applicationId, waitSeconds, work, java.util.List.of(projectName));
    }

    String startUpdateJob(String projectName, String applicationId, int waitSeconds,
        java.util.function.Supplier<String> work, java.util.Collection<String> effectiveProjects)
    {
        try
        {
            ApplicationUpdateJobs.Submission submission =
                updates.start(projectName, applicationId, work, effectiveProjects);
            if (submission.blockedBy() != null)
            {
                return OperationJob.busy(NAME, ClientPreflight.publishedProject(projectName), submission.blockedBy())
                    .toJson();
            }
            if (submission.reservedBy() != null)
            {
                return ToolResult.error("A base project change is in progress (" + submission.reservedBy() //$NON-NLS-1$
                    + ") for '" + projectName + "' or its base project; no update was started. Retry " //$NON-NLS-1$ //$NON-NLS-2$
                    + "update_database after it ends (list_projects shows the extension ready).").toJson(); //$NON-NLS-1$
            }
            if (!submission.admitted())
            {
                // The running update may be a launch that loads the configuration first: name its own tool.
                return ToolResult.error("Application '" + applicationId + "' already has a running " //$NON-NLS-1$ //$NON-NLS-2$
                    + submission.job().getOwningTool() + " job '" + submission.job().getId() //$NON-NLS-1$
                    + "' that loads the configuration into the infobase. Poll get_job_status with that jobId; " //$NON-NLS-1$
                    + "no second update was started.") //$NON-NLS-1$
                    .put(JOB_ID, submission.job().getId()).toJson();
            }
            JobSnapshot latest = BackgroundJobPolling.await(jobs, submission.job().getId(), waitSeconds);
            if (latest == null)
            {
                return ToolResult.error("The update job expired before it could be polled. Inspect " //$NON-NLS-1$
                    + "the infobase before retrying update_database.").toJson(); //$NON-NLS-1$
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
                return ToolResult.error("The database update job was cancelled before it started. " //$NON-NLS-1$
                    + "No update ran. Submit a new confirmed request if still needed.") //$NON-NLS-1$
                    .put(JOB_ID, latest.getId()).toJson();
            }
            return ToolResult.success().put(JOB_ID, latest.getId())
                .put("status", latest.getStatus().value()) //$NON-NLS-1$
                .put(McpKeys.MESSAGE, "Poll get_job_status with this jobId. The update continues " //$NON-NLS-1$
                    + "independently of this call.\n\n" + BackgroundJobRenderer.render(latest)).toJson(); //$NON-NLS-1$
        }
        catch (RejectedExecutionException e)
        {
            return ToolResult.error("Could not start update_database because the background-job " //$NON-NLS-1$
                + "registry is full or stopping: " + PlatformFailures.describe(e) //$NON-NLS-1$
                + ". Poll existing jobs with get_job_status and retry.").toJson(); //$NON-NLS-1$
        }
    }

    /**
     * Resolves the project + application pair a named runtime-client launch configuration
     * addresses, or the actionable refusal that replaces it.
     *
     * <p>Split out of {@code execute} so the whole named-configuration decision — the type gate,
     * the attribute read, the missing-project refusal and the
     * {@link #effectiveApplicationId} merge — is reachable from a unit test with a mocked
     * {@link ILaunchConfiguration}; only the launch-manager lookup that produced {@code cfg}
     * stays behind the live platform.
     *
     * <p>The two attributes are read DIRECTLY rather than through
     * {@link LaunchConfigUtils#readAttribute}: that helper maps a read failure onto the default
     * value, and an empty applicationId no longer means "refuse" — it now unlocks the
     * project-derived fallback. An attribute this tool FAILED to read must not be mistaken for
     * one the configuration does not have, or an unreadable binding would silently become a
     * write to whatever the project resolves to.
     *
     * @param cfg the resolved launch configuration (never {@code null})
     * @param requestedApplicationId the caller's {@code applicationId} argument (may be
     *            {@code null}/empty)
     * @return the target pair, or an error JSON; the application id is empty when it must still
     *         be derived from the project
     */
    static LaunchTarget resolveLaunchConfigTarget(ILaunchConfiguration cfg,
            String requestedApplicationId)
    {
        if (!LaunchConfigUtils.LAUNCH_CONFIG_TYPE_ID.equals(LaunchConfigUtils.getConfigTypeId(cfg)))
        {
            return LaunchTarget.error(LAUNCH_CONFIGURATION + cfg.getName()
                + "' is not a runtime-client config — update_database requires one."); //$NON-NLS-1$
        }
        String cfgProject;
        String cfgAppId;
        try
        {
            cfgProject = cfg.getAttribute(LaunchConfigUtils.ATTR_PROJECT_NAME, ""); //$NON-NLS-1$
            cfgAppId = cfg.getAttribute(LaunchConfigUtils.ATTR_APPLICATION_ID, ""); //$NON-NLS-1$
        }
        catch (CoreException e)
        {
            Log.error("Error reading attributes of launch configuration " //$NON-NLS-1$
                + cfg.getName(), e);
            return LaunchTarget.error(LAUNCH_CONFIGURATION + cfg.getName()
                + "' could not be read: " + e.getMessage() //$NON-NLS-1$
                + ". Fix or recreate it in EDT, or target the update directly with projectName " //$NON-NLS-1$
                + "+ applicationId (get_applications lists the application ids)."); //$NON-NLS-1$
        }
        if (cfgProject.isEmpty())
        {
            return LaunchTarget.error(LAUNCH_CONFIGURATION + cfg.getName()
                + "' has no project attribute — cannot derive update target. Bind it to a " //$NON-NLS-1$
                + "project in EDT, or target the update directly with projectName + " //$NON-NLS-1$
                + "applicationId (get_applications lists the application ids)."); //$NON-NLS-1$
        }
        return LaunchTarget.of(cfgProject, effectiveApplicationId(cfgAppId, requestedApplicationId));
    }

    /**
     * Outcome of {@link #resolveLaunchConfigTarget}: either the {@link #projectName} +
     * {@link #applicationId} pair (the id may be empty — the project still has to supply it) or
     * an {@link #errorJson} to return verbatim. Never both.
     */
    static final class LaunchTarget
    {
        final String projectName;
        final String applicationId;
        final String errorJson;

        private LaunchTarget(String projectName, String applicationId, String errorJson)
        {
            this.projectName = projectName;
            this.applicationId = applicationId;
            this.errorJson = errorJson;
        }

        static LaunchTarget of(String projectName, String applicationId)
        {
            return new LaunchTarget(projectName, applicationId, null);
        }

        static LaunchTarget error(String message)
        {
            return new LaunchTarget(null, null, ToolResult.error(message).toJson());
        }
    }

    /**
     * Chooses the application id to update with when the target came from a launch configuration.
     *
     * <p>A configuration WITH a binding fixes the pair, as it always did: its own id wins over
     * anything the caller passed. A configuration WITHOUT one used to be an outright refusal;
     * now an explicitly supplied id is used instead (the caller named the target themselves —
     * there is nothing to guess), and only a genuinely unspecified target falls through to
     * {@link #resolveSoleApplicationId}. Mirrors {@code YaxunitLaunchContext.deriveLaunchContext},
     * which likewise substitutes the configuration's attribute only into an EMPTY value.
     *
     * @param configApplicationId the configuration's own attribute, empty when it is unbound
     * @param requestedApplicationId the caller's {@code applicationId} argument (may be
     *            {@code null}/empty)
     * @return the id to update with, or an empty string when it must be derived from the project
     */
    static String effectiveApplicationId(String configApplicationId, String requestedApplicationId)
    {
        if (configApplicationId != null && !configApplicationId.isEmpty())
        {
            return configApplicationId;
        }
        return requestedApplicationId == null ? "" : requestedApplicationId; //$NON-NLS-1$
    }

    /**
     * Derives the update target for a runtime-client launch configuration that carries no
     * {@code ATTR_APPLICATION_ID} binding — the case {@code run_yaxunit_tests} and
     * {@code launch} already survive (they fall back to the project's default
     * application through {@link LaunchApplications#resolveDefaultApplicationId}) and this
     * tool used to refuse outright.
     *
     * <p><b>The fallback is deliberately narrower than the launch tools'.</b> A launch that
     * guesses the wrong application starts the wrong client — annoying, visible, undone by
     * closing it; the alternative there is EDT's blocking "Update infobase before launch?"
     * modal, which hangs an unattended call. This call WRITES to an infobase and cannot be
     * undone, so it only substitutes when the answer is unambiguous: the project must have
     * <b>exactly one</b> application. Anything else is refused with the candidates named, so
     * the caller (not this code) chooses which database gets updated.
     *
     * <p>The target is the one enumerated application — the list the "exactly one" decision was
     * actually made on — and {@link LaunchApplications#resolveDefaultApplicationId} is then run
     * as a CROSS-CHECK, so an app-less configuration provably resolves to the same infobase here
     * as under the launch tools. When the project has exactly one application EDT's own
     * {@code getDefaultApplication} returns that application (it clears a stale stored default
     * and then falls through to "one application → that one"), so the two agree and the check is
     * silent; that also makes a disagreement mean the enumeration and the resolver disagree about
     * the project — the one situation in which picking either could update a database nobody
     * named, so it is refused instead. Absence of a recorded default is NOT a disagreement: the
     * single enumerated application is then the answer. The check is kept even though a stable
     * EDT cannot produce it: this bundle is compiled against one EDT version and runs on later
     * ones, and failing closed is the cheap side of that bet.
     *
     * <p>Failing closed means the cross-check must actually RUN. A default-application read that
     * expires on its deadline or raises is refused too: it establishes nothing, and treating "not
     * measured" as "no disagreement" would let the guard pass on an unanswered question and write
     * a database — the very outcome it exists to prevent.
     *
     * <p>Side-effect-free with respect to the infobase and the project sources: it reads the
     * application list and asks for the default application (which can make EDT drop a stale
     * default-application preference, exactly as {@code get_applications} already does).
     *
     * @param project the resolved project (never {@code null})
     * @param appManager the resolved application manager (never {@code null})
     * @param projectName the project name to name in error messages
     * @param configName the launch configuration name to name in error messages
     * @return the resolved application id, or an actionable error JSON
     */
    static ApplicationFallback resolveSoleApplicationId(IProject project,
            IApplicationManager appManager, String projectName, String configName)
    {
        return resolveSoleApplicationId(project, appManager, projectName, configName,
            ApplicationSupport.LOOKUP_TIMEOUT_MS);
    }

    /**
     * {@link #resolveSoleApplicationId} run again for the re-check after a wait: the id the rule picks now,
     * or {@code null} when it no longer picks one (no project, several applications, a read that failed).
     */
    private static String soleApplicationIdOrNull(String projectName, String configName)
    {
        ApplicationSupport.ManagerResult mr = ApplicationSupport.resolveManager(projectName);
        return mr.ok() ? resolveSoleApplicationId(mr.project(), mr.manager(), projectName, configName).applicationId
            : null;
    }

    /** Same fallback with an explicit deadline for the bounded application listing. */
    static ApplicationFallback resolveSoleApplicationId(IProject project,
            IApplicationManager appManager, String projectName, String configName, long timeoutMs)
    {
        // Bounded (#622): an empty or unread list decides which database gets written, so a read
        // that never concluded must refuse, never fall into the "no applications" branch below.
        ApplicationSupport.BoundedRead<List<IApplication>> listRead =
            ApplicationSupport.getApplicationsBounded(appManager, project, timeoutMs);
        if (!listRead.concluded())
        {
            return ApplicationFallback.error(noBindingPrefix(configName)
                + "and the applications of project '" + projectName + "' could not be listed: " //$NON-NLS-1$ //$NON-NLS-2$
                + listRead.deadlineFailure()
                + NOTHING_WAS_UPDATED_RETRY_IN);
        }
        List<IApplication> applications;
        try
        {
            applications = listRead.valueOrRethrow();
        }
        catch (ApplicationException e)
        {
            Log.error("Error listing applications of project " + projectName, e); //$NON-NLS-1$
            return ApplicationFallback.error(noBindingPrefix(configName)
                + "and the applications of project '" + projectName + "' could not be listed: " //$NON-NLS-1$ //$NON-NLS-2$
                + e.getMessage() + ". The project may still be indexing — retry in a moment, or " //$NON-NLS-1$
                + "pass projectName + applicationId explicitly (get_applications lists the " //$NON-NLS-1$
                + "application ids)."); //$NON-NLS-1$
        }
        if (applications == null || applications.isEmpty())
        {
            return ApplicationFallback.error(noBindingPrefix(configName)
                + AND_PROJECT + projectName + "' has no applications of its own — nothing to " //$NON-NLS-1$
                + "update. Bind the configuration to an application in EDT, or create an infobase " //$NON-NLS-1$
                + "for the project. Use get_applications to see the project's applications."); //$NON-NLS-1$
        }
        if (applications.size() > 1)
        {
            return ApplicationFallback.error(noBindingPrefix(configName)
                + AND_PROJECT + projectName + "' has " + applications.size() //$NON-NLS-1$
                + " applications, so the target is ambiguous — refusing to guess which database " //$NON-NLS-1$
                + "to update: " + describeCandidates(applications) //$NON-NLS-1$
                + ". Re-call with projectName='" + projectName //$NON-NLS-1$
                + "' and one of those applicationId values (get_applications lists them)."); //$NON-NLS-1$
        }
        IApplication only = applications.get(0);
        String onlyId = only == null ? null : only.getId();
        if (onlyId == null || onlyId.trim().isEmpty())
        {
            // A target is only a target if it can be named: forwarding a blank id would reach
            // the application lookup as if the caller had asked for nothing.
            return ApplicationFallback.error(noBindingPrefix(configName)
                + "and the single application of project '" + projectName //$NON-NLS-1$
                + "' reports no id — nothing to target. Pass projectName + applicationId " //$NON-NLS-1$
                + "explicitly (get_applications lists the application ids)."); //$NON-NLS-1$
        }
        // Read the default DIRECTLY, not through LaunchApplications.resolveDefaultApplicationId:
        // that helper degrades an unconcluded read to the id it was given (here ""), which this
        // guard's own emptiness test would then wave through - a cross-check that never ran would
        // pass silently and this irreversible tool would write a database. The helper's degradation
        // is right for the LAUNCH fallback, where a missing default is visible downstream; here the
        // value is read as a measured fact, so an unknown must refuse, exactly like the sibling
        // list read above.
        ApplicationSupport.BoundedRead<Optional<IApplication>> defaultRead =
            ApplicationSupport.getDefaultApplicationBounded(appManager, project, timeoutMs);
        return fallbackApplicationId(projectName, configName, onlyId, defaultRead);
    }

    private static ApplicationFallback fallbackApplicationId(String projectName, String configName,
        String onlyId, ApplicationSupport.BoundedRead<Optional<IApplication>> defaultRead)
    {
        if (!defaultRead.concluded())
        {
            return ApplicationFallback.error(crossCheckUnavailable(configName, projectName, onlyId)
                + defaultRead.deadlineFailure()
                + NOTHING_WAS_UPDATED_RETRY_IN);
        }
        String resolved;
        try
        {
            resolved = defaultRead.valueOrRethrow().map(IApplication::getId).orElse(null);
        }
        catch (ApplicationException e)
        {
            Log.error("Error resolving the default application of project " //$NON-NLS-1$
                + projectName, e);
            return ApplicationFallback.error(crossCheckUnavailable(configName, projectName, onlyId)
                + e.getMessage()
                + NOTHING_WAS_UPDATED_RETRY_IN);
        }
        if (resolved != null && !resolved.isEmpty() && !resolved.equals(onlyId))
        {
            return ApplicationFallback.error(noBindingPrefix(configName)
                + AND_PROJECT + projectName + "' reports a single application '" //$NON-NLS-1$
                + onlyId + "' but a different default application '" + resolved //$NON-NLS-1$
                + "' — refusing to guess which database to update. Re-call with projectName='" //$NON-NLS-1$
                + projectName + "' and an explicit applicationId (get_applications lists them)."); //$NON-NLS-1$
        }
        return ApplicationFallback.of(onlyId);
    }

    /**
     * The opening of both refusals for a cross-check that could not be PERFORMED (deadline or
     * platform failure), as opposed to one that ran and disagreed. Named separately so the two are
     * never confused: this one says nothing about whether the ids agree.
     */
    private static String crossCheckUnavailable(String configName, String projectName, String onlyId)
    {
        return noBindingPrefix(configName)
            + AND_PROJECT + projectName + "' reports a single application '" + onlyId //$NON-NLS-1$
            + "', but that could not be cross-checked against the project's default application: "; //$NON-NLS-1$
    }

    /**
     * The shared opening of every "the configuration carries no application binding" refusal
     * (unlistable, none, several, unnameable, disagreeing), so all five state the same fact in
     * the same words.
     */
    private static String noBindingPrefix(String configName)
    {
        return LAUNCH_CONFIGURATION + configName
            + "' has no applicationId attribute "; //$NON-NLS-1$
    }

    /**
     * Renders the ambiguous applications as {@code id ('name')}, capped at
     * {@link #MAX_LISTED_CANDIDATES} so a project with many infobases cannot turn one refusal
     * into an unreadable wall; the tail names {@code get_applications} for the full list.
     */
    private static String describeCandidates(List<IApplication> applications)
    {
        StringBuilder sb = new StringBuilder();
        int shown = Math.min(applications.size(), MAX_LISTED_CANDIDATES);
        for (int i = 0; i < shown; i++)
        {
            if (i > 0)
            {
                sb.append(", "); //$NON-NLS-1$
            }
            IApplication app = applications.get(i);
            sb.append(app.getId()).append(" ('").append(app.getName()).append("')"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (applications.size() > shown)
        {
            sb.append(" and ").append(applications.size() - shown) //$NON-NLS-1$
                .append(" more (get_applications lists them all)"); //$NON-NLS-1$
        }
        return sb.toString();
    }

    /**
     * Outcome of {@link #resolveSoleApplicationId}: exactly one of {@link #applicationId} (the
     * derived target) and {@link #errorJson} (a ready {@code ToolResult.error} payload to
     * return verbatim) is non-{@code null}.
     */
    static final class ApplicationFallback
    {
        final String applicationId;
        final String errorJson;

        private ApplicationFallback(String applicationId, String errorJson)
        {
            this.applicationId = applicationId;
            this.errorJson = errorJson;
        }

        static ApplicationFallback of(String applicationId)
        {
            return new ApplicationFallback(applicationId, null);
        }

        static ApplicationFallback error(String message)
        {
            return new ApplicationFallback(null, ToolResult.error(message).toJson());
        }
    }

    /**
     * The extra sentence the consent preview needs when the infobase turns out to have been changed
     * OUTSIDE EDT: the configured {@code externalInfobaseChanges} policy decides what happens then,
     * and one of the answers writes the PROJECT sources rather than the infobase. Approving "an
     * irreversible infobase update" must not silently cover that.
     *
     * @param policy the policy this call runs with (may be {@code null})
     * @return a sentence to append, or an empty string when there is nothing extra to warn about
     */
    private static String externalChangesConsentNote(ExternalInfobaseChangesPolicy policy)
    {
        if (policy == ExternalInfobaseChangesPolicy.IMPORT)
        {
            return " If the infobase was changed outside EDT since the last EDT interaction, " //$NON-NLS-1$
                + "externalInfobaseChanges=import will pull those changes into the PROJECT SOURCES " //$NON-NLS-1$
                + "as well - this run can therefore modify your working tree, not only the infobase."; //$NON-NLS-1$
        }
        if (policy == ExternalInfobaseChangesPolicy.OVERRIDE)
        {
            return " If the infobase was changed outside EDT since the last EDT interaction, " //$NON-NLS-1$
                + "externalInfobaseChanges=override will DISCARD those external changes and " //$NON-NLS-1$
                + "overwrite the infobase with the project configuration."; //$NON-NLS-1$
        }
        return ""; //$NON-NLS-1$
    }

    /**
     * The extra sentence a preview and a consent prompt need when the call may ALSO re-address the
     * standalone server. Approving "an irreversible infobase update" must not silently cover a
     * rewrite of the server configuration: that outlives this call and changes the address every
     * client of that server uses.
     *
     * @param portPolicy the policy this call runs with (may be {@code null})
     * @return a sentence to append, or an empty string when nothing extra can happen
     */
    private static String portConflictConsentNote(StandaloneServerPortConflictPolicy portPolicy)
    {
        if (portPolicy != StandaloneServerPortConflictPolicy.REASSIGN)
        {
            return ""; //$NON-NLS-1$
        }
        return " If this is a standalone-server application and its ports are busy, " //$NON-NLS-1$
            + "standaloneServerPortConflict=reassign additionally lets EDT move the server to free " //$NON-NLS-1$
            + "ports and REWRITE its configuration - the address its clients connect to then changes."; //$NON-NLS-1$
    }

    /**
     * Validates the directly supplied target arguments used when no launch
     * configuration name is given. Returns a ready {@link ToolResult#error} JSON
     * payload describing the first missing argument, or {@code null} when the
     * arguments are acceptable. When {@code hasName} is {@code true} the target is
     * derived from the launch configuration instead, so no direct argument is
     * required and {@code null} is returned.
     *
     * @param hasName whether a launch configuration name was supplied
     * @param projectName the directly supplied project name (may be {@code null})
     * @param applicationId the directly supplied application ID (may be {@code null})
     * @return error JSON when a required direct argument is missing, otherwise {@code null}
     */
    private static String validateDirectArguments(boolean hasName, String projectName,
            String applicationId)
    {
        if (!hasName)
        {
            if (projectName == null || projectName.isEmpty())
            {
                return ToolResult.error("projectName is required (or pass launchConfigurationName)").toJson(); //$NON-NLS-1$
            }
            if (applicationId == null || applicationId.isEmpty())
            {
                return ToolResult.error("applicationId is required (or pass launchConfigurationName). " //$NON-NLS-1$
                    + "Use get_applications or list_configurations.").toJson(); //$NON-NLS-1$
            }
        }
        return null;
    }

    /**
     * Updates the database for the specified application.
     *
     * @param projectName name of the project
     * @param applicationId ID of the application
     * @param fullUpdate true for full update, false for incremental
     * @param confirm false previews without mutating; true applies the update
     * @param terminateRunningClients true (default) frees the infobase by terminating a 1C client
     *            this EDT launched on it before the update; false leaves a running client in place
     * @param checkInfobaseSessions true (default) refuses a readable non-agent standalone-server
     *            session before entering the update API
     * @param ignoreBranchBinding true skips the current-branch binding check of the target infobase
     * @param externalChanges how to answer EDT's "Infobase configuration changes" modal when the
     *            infobase was changed outside EDT since the last EDT interaction
     * @param redirect the requested/base pair of a dependent project (redirect note, under-lock re-check)
     * @return JSON string with result
     */
    private String updateDatabase(String projectName, String applicationId, // NOSONAR one resolved plan, not a bag of concerns
            boolean fullUpdate, boolean confirm,
            boolean terminateRunningClients, boolean checkInfobaseSessions, boolean ignoreBranchBinding,
            ExternalInfobaseChangesPolicy externalChanges,
            StandaloneServerPortConflictPolicy portPolicy, Redirect redirect)
    {
        boolean terminatedClient = false;
        boolean portsReassigned = false;
        boolean updateApiEntered = false;
        boolean updateApiReturned = false;
        // Application resolution and state reads can both open the access-settings dialog.
        long accessDialogsBefore = InfobaseAuthDialogSuppressor.accessSettingsAutoCancelCount();
        String sessionCheckUnreachableReason = null;
        List<SessionInfo> designerSessionsSeen = List.of();
        try
        {
            ApplicationSupport.ManagerResult mr = ApplicationSupport.resolveManager(projectName);
            if (!mr.ok())
            {
                return mr.errorJson();
            }
            IProject project = mr.project();
            IApplicationManager appManager = mr.manager();
            
            ApplicationSupport.ApplicationResolution resolved = ApplicationSupport.resolveApplication(
                appManager, project, applicationId, ApplicationSupport.LOOKUP_TIMEOUT_MS,
                failure -> ToolResult.error("Could not resolve application '" + applicationId + "': "
                    + failure + ". The database was NOT updated. Retry once EDT is responsive.").toJson(),
                ToolResult.error("Application not found: " + applicationId + "."
                    + describeLaunchIdentifierHint(applicationId)
                    + " Use get_applications to get valid application IDs.").toJson());
            if (resolved.errorJson() != null) { return resolved.errorJson(); }
            IApplication application = resolved.application();

            // A standalone-server application stays listed after a branch switch; refuse a target
            // the current branch does not bind (checked again right before the update).
            if (!ignoreBranchBinding)
            {
                String bindingRefusal =
                    BranchInfobaseBinding.refusalOrNull(project, application, applicationId);
                if (bindingRefusal != null)
                {
                    return ToolResult.error(bindingRefusal).toJson();
                }
            }
            
            // Check current update state before proceeding
            ApplicationUpdateState stateBefore = appManager.getUpdateState(application);
            if (stateBefore == ApplicationUpdateState.BEING_UPDATED)
            {
                return ToolResult.error("Application is currently being updated. Please wait.").toJson(); //$NON-NLS-1$
            }
            
            // Determine update type
            ApplicationUpdateType updateType = fullUpdate
                    ? ApplicationUpdateType.FULL
                    : ApplicationUpdateType.INCREMENTAL;

            // Confirm-preview gate (mirrors delete_metadata): a bare call
            // resolves the target and reports the exact IRREVERSIBLE action WITHOUT touching the
            // infobase; only confirm=true actually applies it. All validation above (project open,
            // application exists, not already being updated) has run, so the preview is trustworthy.
            if (!confirm)
            {
                return buildPreviewResult(projectName, applicationId, application, updateType,
                    stateBefore, terminateRunningClients, checkInfobaseSessions, externalChanges,
                    portPolicy);
            }

            // Create execution context with the active Shell so EDT can parent
            // its dialogs. Shared SWT-grab lives in LaunchLifecycleUtils.
            ExecutionContext context = new ExecutionContext();
            context.setProperty(com.ditrix.edt.mcp.server.utils.HeadlessInfobaseUpdate.EXTERNAL_CHANGES,
                externalChanges);
            Shell shell = LaunchShells.grabActiveShell();
            if (shell != null)
            {
                context.setProperty(ExecutionContext.ACTIVE_SHELL_NAME, shell);
            }

            Log.info("Update database: project=" + projectName +  //$NON-NLS-1$
                    ", application=" + applicationId +  //$NON-NLS-1$
                    ", type=" + updateType); //$NON-NLS-1$

            IProgressMonitor monitor = new NullProgressMonitor();

            // Free the infobase and apply the update under the SAME per-IB lock the launch path
            // uses (LaunchLifecycleUtils.lockFor), so a concurrent run_yaxunit_tests / launch
            // on this infobase cannot interleave its own terminate+update (two updates racing, or a
            // freshly-freed IB grabbed by a new client between the sweep and update()). A 1C client
            // THIS EDT launched holds the IB in exclusive use (the update fails) and caches the old
            // module version (stale code even after a successful publish); the reused sweep is
            // client-typed-thread discriminated (never a debug-server session) and exempts MCP-owned
            // launches. Runs only on confirm=true, never in preview.
            // Bounded: queueing behind another operation on this infobase is correct, but a holder
            // wedged in a platform call must not park this call forever.
            ApplicationUpdateState stateAfter;
            UnaryOperator<String> readiness = ProjectStateChecker::strictWriteErrorOrNull;
            LaunchLifecycleUtils.LaunchLock updateLock =
                LaunchLifecycleUtils.lockFor(projectName, applicationId);
            LaunchLifecycleUtils.Acquisition acquisition =
                updateLock.tryAcquire(LaunchLifecycleUtils.OPERATION_LOCK_TIMEOUT_MS, null);
            if (!acquisition.acquired())
            {
                return ToolResult.error(LaunchLifecycleUtils.lockNotAcquiredMessage(acquisition,
                    projectName, applicationId, LaunchLifecycleUtils.OPERATION_LOCK_TIMEOUT_MS)
                    + " The infobase was not updated and no client was terminated. Wait for that " //$NON-NLS-1$
                    + "operation to finish and call update_database again.").toJson(); //$NON-NLS-1$
            }
            try
            {
                // The job queue and the lock can wait long: the one shared re-check of the routed
                // target (owner, base, kind, application, readiness of the project and of its base) runs
                // after the last of them and immediately before the first side effect. It reads the owner (a
                // wait), so the branch binding is checked after it, not before; the binding may probe a
                // directory (a bounded wait too), so what needs no read is confirmed once more behind it.
                String stale = redirect.recheck(readiness);
                if (stale != null)
                {
                    return ToolResult.error(stale + NOTHING_TERMINATED).toJson();
                }
                String bindingRefusal = ignoreBranchBinding ? null
                    : BranchInfobaseBinding.refusalOrNull(project, application, applicationId);
                if (bindingRefusal != null)
                {
                    return bindingRefusalResult(bindingRefusal, false);
                }
                String moved = ignoreBranchBinding ? null : redirect.recheckWithoutRead(readiness);
                if (moved != null)
                {
                    return ToolResult.error(moved + NOTHING_TERMINATED).toJson();
                }
                if (terminateRunningClients)
                {
                    terminatedClient =
                        LaunchSessionLookup.ensureNoExistingClientSession(project, applicationId);
                    if (terminatedClient)
                    {
                        Log.info("Update database: terminated a running client to free the " //$NON-NLS-1$
                            + "infobase: project=" + projectName + ", application=" + applicationId); //$NON-NLS-1$ //$NON-NLS-2$
                    }
                }
                if (checkInfobaseSessions && InfobaseSessionSupport.appliesTo(application))
                {
                    // The client termination waits: the sessions are read only from a target that is confirmed
                    // again behind it, owner included.
                    String gone = terminateRunningClients ? redirect.recheck(readiness) : null;
                    if (gone != null)
                    {
                        return bindingRefusalResult(gone + NOT_UPDATED_NOTE, terminatedClient);
                    }
                    ReadResult sessions = InfobaseSessionSupport.listSessions(application);
                    if (sessions.isReadable())
                    {
                        designerSessionsSeen = sessions.sessions().stream()
                            .filter(InfobaseSessionSupport::isDesignerSession)
                            .toList();
                        List<SessionInfo> blockers = sessions.sessions().stream()
                            .filter(session -> !InfobaseSessionSupport.isDesignerSession(session))
                            .toList();
                        if (!blockers.isEmpty())
                        {
                            return blockingSessionsError(projectName, applicationId, blockers,
                                terminatedClient);
                        }
                    }
                    else
                    {
                        // Unreadable is not an empty list. The update may still work through EDT,
                        // so retain the reason and qualify any later failure instead of blocking.
                        sessionCheckUnreachableReason = sessions.unreachableReason();
                    }
                }
                // EDT pops a blocking "Restructure data" / «Реорганизация информации» modal
                // (InfobaseUpdateConfirmDialog) whenever the config changes the DB structure; it
                // hangs this unattended call. Arm the restructure matcher to auto-press its default
                // "Accept" button around the update only — the confirm=true gate already approved the
                // (irreversible) update, so accepting the platform's re-prompt is the correct completion.
                // The same update can also raise EDT's "Infobase configuration changes" modal when
                // the infobase was changed outside EDT since the last EDT interaction; it is answered
                // by the caller's externalInfobaseChanges policy (default: override the infobase with
                // the project configuration, i.e. exactly what this tool was asked to do).
                // Reference-first: EDT's dialog names the REGISTERED infobase, which can differ
                // from the application's display name — resolving the wrong one would leave every
                // dialog unattributable and silently degrade override/import to cancel.
                String infobaseName = LaunchAttribution.conflictAttributionName(application);
                // Resolved once, for the window AND the arm below: a port-conflict event is routed
                // by this name, so the window must know it or it records a concurrent server's
                // failure as its own. A bounded lookup - one more wait the attempt check below follows.
                String armedServerName = LaunchAttribution.attributionServerName(appManager,
                    project, applicationId);
                try (LaunchUpdateDialogAutoConfirmer.ConflictWatch watch =
                    LaunchConflictWatches.beginConflictWatch(infobaseName, armedServerName))
                {
                    // The port matcher is armed ONLY for a standalone-server target: a file or
                    // client-server application cannot raise that modal, and an arm held for the
                    // whole of such an update would answer a dialog belonging to a concurrent (or
                    // manual) server start.
                    StandaloneServerPortConflictPolicy armedPortPolicy =
                        DebugServerTargetSupport.isServerApplicationId(applicationId)
                            ? portPolicy : null;
                    // The client termination, the session read, the server-name lookup, the pre-flight and a
                    // recovery stop all wait: the target (owner included) and the branch binding are confirmed
                    // before the pre-flight and before EVERY update attempt. The check owns the dialog
                    // auto-confirmer: armed behind its own reads, for the platform update only, and disarmed
                    // when that attempt is over - never across the pre-flight or a recovery stop.
                    AttemptCheck attemptCheck = new AttemptCheck(() -> redirect.recheck(readiness),
                        () -> ignoreBranchBinding ? null
                            : BranchInfobaseBinding.refusalOrNull(project, application, applicationId),
                        () -> redirect.recheckWithoutRead(readiness),
                        () -> LaunchUpdateDialogAutoConfirmer.arm(false, false, true, externalChanges,
                            infobaseName, armedPortPolicy, armedServerName),
                        () -> LaunchUpdateDialogAutoConfirmer.disarm(false, false, true, externalChanges,
                            infobaseName, armedPortPolicy, armedServerName));
                    try // NOSONAR the failure branches read over a dozen locals and set stateAfter/updateApiReturned; a helper would exceed 7 parameters
                    {
                        stateAfter = StandaloneServerStateRecovery.updateWithRecovery(appManager,
                            project, application, applicationId,
                            new StandaloneServerStateRecovery.UpdateRequest(updateType, context, monitor),
                            attemptCheck);
                        updateApiReturned = true;
                    }
                    catch (ApplicationException ex)
                    {
                        // The attempt guard (target re-check, branch binding) refused: nothing was published.
                        if (findInChain(ex, StandaloneServerStateRecovery.AttemptRefusedException.class::isInstance) != null)
                        {
                            return bindingRefusalResult(ex.getMessage(), terminatedClient);
                        }
                        // A standalone-server target publishes THROUGH its server, so the update
                        // starts it first; when its ports are busy EDT raises the port-conflict
                        // modal, the auto-confirmer cancels it (see LaunchUpdateDialogAutoConfirmer)
                        // and the platform reports only "User has cancelled operation." - a
                        // cancellation the caller never asked for and cannot act on. The window
                        // carries what the dialog actually said, so report THAT instead.
                        if (watch.portConflicted())
                        {
                            return appendAccessSettingsDialogFailure(
                                portConflictError(watch, projectName, applicationId, terminatedClient,
                                    sessionCheckUnreachableReason, designerSessionsSeen),
                                accessDialogsBefore,
                                InfobaseAuthDialogSuppressor.accessSettingsAutoCancelCount());
                        }
                        // The cancel can ABORT the update instead of letting it return a state: the
                        // reason is still in the window, and it explains the failure far better than
                        // EDT's own message - it names the knob that would have let it through.
                        if (watch.cancelled())
                        {
                            return appendAccessSettingsDialogFailure(
                                declinedUpdateResult(watch, externalChanges, sessionCheckUnreachableReason,
                                    designerSessionsSeen),
                                accessDialogsBefore,
                                InfobaseAuthDialogSuppressor.accessSettingsAutoCancelCount());
                        }
                        throw ex;
                    }
                    finally
                    {
                        // EVERY exit of the watched update, not just the declared platform
                        // exception: once "Find free port" is pressed the server configuration is
                        // rewritten, and a RuntimeException on the way out must not swallow that.
                        portsReassigned = watch.portsReassigned();
                        updateApiEntered = attemptCheck.entered();
                        // A backstop: every attempt already disarmed when it ended (attemptFinished).
                        attemptCheck.suspend();
                    }
                    // Same reasoning as the catch above, for the path where the cancelled server
                    // start lets update() return a (cached, therefore meaningless) state instead
                    // of throwing: nothing was published, so this is a failure whatever it says.
                    if (watch.portConflicted())
                    {
                        return appendAccessSettingsDialogFailure(
                            portConflictError(watch, projectName, applicationId, terminatedClient,
                                sessionCheckUnreachableReason, designerSessionsSeen),
                            accessDialogsBefore,
                            InfobaseAuthDialogSuppressor.accessSettingsAutoCancelCount());
                    }
                    // A cancelled external-changes modal means the update wrote NOTHING. Reporting
                    // "updated" here would be a false success — and the returned state cannot be
                    // used to tell the two apart: EDT may hand back a CACHED UPDATED, because the
                    // process that changed the infobase behind its back emitted no state event. The
                    // window is per-update, so a cancel recorded in it is this call's by
                    // construction and is a failure whatever the state says.
                    if (watch.cancelled())
                    {
                        return appendAccessSettingsDialogFailure(
                            declinedUpdateResult(watch, externalChanges, sessionCheckUnreachableReason,
                                designerSessionsSeen),
                            accessDialogsBefore,
                            InfobaseAuthDialogSuppressor.accessSettingsAutoCancelCount());
                    }
                }
            }
            finally
            {
                updateLock.unlock();
            }

            return buildUpdatedResult(projectName, applicationId, application, updateType,
                stateBefore, stateAfter, terminatedClient, portsReassigned);
        }
        catch (ApplicationException e)
        {
            Log.error("Error updating database for application: " + applicationId, e); //$NON-NLS-1$
            String error = buildApplicationErrorResult(e, projectName, applicationId,
                terminatedClient, portsReassigned, sessionCheckUnreachableReason,
                designerSessionsSeen);
            if (updateApiReturned || portsReassigned)
            {
                return appendAccessSettingsDialogFailure(MutationMarkers.markErrorAfterMutation(error),
                    accessDialogsBefore, InfobaseAuthDialogSuppressor.accessSettingsAutoCancelCount());
            }
            String marked = updateApiEntered ? MutationMarkers.markErrorWithUnknownMutationOutcome(error) : error;
            return appendAccessSettingsDialogFailure(marked, accessDialogsBefore,
                InfobaseAuthDialogSuppressor.accessSettingsAutoCancelCount());
        }
        catch (Exception e)
        {
            Log.error("Unexpected error during database update", e); //$NON-NLS-1$
            String error = buildUnexpectedErrorResult(e, terminatedClient, portsReassigned,
                sessionCheckUnreachableReason, designerSessionsSeen);
            if (updateApiReturned || portsReassigned)
            {
                return appendAccessSettingsDialogFailure(MutationMarkers.markErrorAfterMutation(error),
                    accessDialogsBefore, InfobaseAuthDialogSuppressor.accessSettingsAutoCancelCount());
            }
            String marked = updateApiEntered ? MutationMarkers.markErrorWithUnknownMutationOutcome(error) : error;
            return appendAccessSettingsDialogFailure(marked, accessDialogsBefore,
                InfobaseAuthDialogSuppressor.accessSettingsAutoCancelCount());
        }
    }

    /**
     * The refusal of a pre-update check (the branch binding): nothing was published. A terminated
     * client is still a committed side effect, so that refusal carries the mutation marker too.
     */
    static String bindingRefusalResult(String message, boolean terminatedClient)
    {
        if (!terminatedClient)
        {
            return ToolResult.error(message).toJson();
        }
        ToolResult result = ToolResult.errorAfterMutation(message);
        result.put(KEY_TERMINATED_CLIENT, true);
        return result.toJson();
    }

    static String appendAccessSettingsDialogFailure(String result, long before, long after)
    {
        return ToolResult.appendErrorNote(result,
            InfobaseAuthDialogSuppressor.appendFailureNote("", before, after));
    }

    /**
     * The sentence appended to "Application not found" when the rejected value is one of the two
     * {@code :}-prefixed identifiers {@code list_configurations} publishes under its
     * {@code applicationId} key for a configuration whose application binding is absent or
     * unreadable
     * ({@code launch:<configName>} / {@code attach:<configName>}, minted by
     * {@link LaunchConfigUtils#getApplicationIdFor}). Carrying that value straight into this tool
     * is the natural mistake the key invites, and the bare "not found" hides it: the value is not
     * an application id at all, so no amount of re-reading {@code get_applications} explains it.
     *
     * <p>The two forms get DIFFERENT advice because only one of them has a usable route:
     * {@code launch:} names a configuration that may be the runtime-client config this tool
     * accepts, so it points at {@code launchConfigurationName}; {@code attach:} names an Attach
     * (debug-server) configuration, which {@code update_database} rejects by type, so pointing
     * there would send the caller into a second refusal.
     *
     * <p>The classification is made from the STRING alone — no configuration is looked up — so
     * the wording claims only that the value has the FORM of such an identifier. A value that
     * merely looks like one (a stale id, a hand-typed string) must not be described as something
     * {@code list_configurations} actually reported.
     *
     * <p>Deliberately tests the two prefixes rather than calling
     * {@link LaunchConfigUtils#isSyntheticApplicationId}: that predicate also matches
     * {@code ServerApplication.}, which is the prefix REAL 1C standalone-server applications carry
     * in their own id — using it would tell a caller whose server application is merely missing or
     * stale that they had not passed an application id at all. Exposed (package-private) so the
     * classification can be unit-tested directly.
     *
     * @param applicationId the id that failed to resolve (may be {@code null})
     * @return the leading-space diagnosis, or an empty string when the value is not one of the
     *         two prefixed forms (or carries no configuration name after the prefix)
     */
    static String describeLaunchIdentifierHint(String applicationId)
    {
        if (applicationId == null)
        {
            return ""; //$NON-NLS-1$
        }
        if (applicationId.startsWith(LaunchConfigUtils.LAUNCH_APP_ID_PREFIX))
        {
            String configName =
                applicationId.substring(LaunchConfigUtils.LAUNCH_APP_ID_PREFIX.length());
            if (configName.isEmpty())
            {
                return ""; //$NON-NLS-1$
            }
            return " That value has the form of the identifier list_configurations reports for a " //$NON-NLS-1$
                + "launch configuration whose application binding is absent or unreadable, so it " //$NON-NLS-1$
                + "is not an application id. If '" + configName + "' is a runtime-client " //$NON-NLS-1$ //$NON-NLS-2$
                + "configuration, pass it as launchConfigurationName instead."; //$NON-NLS-1$
        }
        if (applicationId.startsWith(LaunchConfigUtils.ATTACH_APP_ID_PREFIX))
        {
            String configName =
                applicationId.substring(LaunchConfigUtils.ATTACH_APP_ID_PREFIX.length());
            if (configName.isEmpty())
            {
                return ""; //$NON-NLS-1$
            }
            return " That value has the form of the identifier list_configurations reports for an " //$NON-NLS-1$
                + "Attach (debug-server) configuration ('" + configName + "'), so it is not an " //$NON-NLS-1$ //$NON-NLS-2$
                + "application id — and update_database requires a runtime-client configuration, " //$NON-NLS-1$
                + "which an Attach configuration is not."; //$NON-NLS-1$
        }
        return ""; //$NON-NLS-1$
    }

    /**
     * Builds the failure JSON for an update whose standalone server could not start because its
     * network ports were taken (EDT's port-conflict modal, auto-cancelled by
     * {@link LaunchUpdateDialogAutoConfirmer}). Nothing was published, so this is an error, not a
     * partial success — and it names the real condition instead of the platform's bare
     * "User has cancelled operation.".
     *
     * @param watch the window that recorded the cancelled dialog
     * @param projectName the target project (echoed for the caller's context)
     * @param applicationId the target application (echoed for the caller's context)
     * @return the error payload
     */
    /**
     * The {@code Caused by} clause, or nothing when the failure carries no distinct deeper reason.
     *
     * <p>Platform messages end in a period only sometimes, and the hint that follows this clause is
     * a sentence of its own - so without a terminator the three run together into
     * {@code "... session open error Caused by: ... Auth fail If the infobase requires ..."}, which
     * is the reading the caller has to do at the exact moment it is already confused. The clause
     * therefore closes itself, and opens with one only when the selected message did not.
     *
     * <p>When there is no deeper reason this returns the empty string, so the message stays
     * character-for-character what it was before the cause chain was surfaced.
     *
     * @param described the message {@code PlatformFailures.describe} selected
     * @param rootCause the deeper diagnosis, possibly empty
     * @return the clause to append, possibly empty
     */
    private static String causedBySegment(String described, String rootCause)
    {
        if (rootCause.isEmpty())
        {
            return ""; //$NON-NLS-1$
        }
        return (endsSentence(described) ? " Caused by: " : ". Caused by: ") + rootCause //$NON-NLS-1$ //$NON-NLS-2$
            + (endsSentence(rootCause) ? "" : "."); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** Whether this text already closes its own sentence. */
    private static boolean endsSentence(String text)
    {
        if (text == null || text.isEmpty())
        {
            return true;
        }
        char last = text.charAt(text.length() - 1);
        return last == '.' || last == '!' || last == '?' || last == ':';
    }

    /** Refuses an update when a real list still contains non-agent sessions. */
    static String blockingSessionsError(String projectName, String applicationId,
        List<SessionInfo> blockers, boolean terminatedClient)
    {
        List<String> details = blockers.stream()
            .map(InfobaseSessionErrorProjection::details)
            .flatMap(Optional::stream)
            .toList();
        String message = "Database update refused because " + blockers.size() //$NON-NLS-1$
            + " non-agent infobase session(s) remain" //$NON-NLS-1$
            + (details.isEmpty() ? "" : ": " + String.join("; ", details)) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + ". Run infobase_sessions(action='list', projectName='" + projectName //$NON-NLS-1$
            + "', applicationId='" + applicationId + "') to see who holds them. " //$NON-NLS-1$ //$NON-NLS-2$
            + "Clear them first with infobase_sessions(action='terminate', projectName='" //$NON-NLS-1$
            + projectName + "', applicationId='" + applicationId //$NON-NLS-1$
            + "', all=true, confirm=true), then retry update_database. Designer sessions are not " //$NON-NLS-1$
            + "blockers and are always excluded from all=true." //$NON-NLS-1$
            + (terminatedClient
                ? " This call already terminated a client it had launched; a session listed above " //$NON-NLS-1$
                    + "may be that client still closing, in which case retrying is enough." //$NON-NLS-1$
                : ""); //$NON-NLS-1$
        ToolResult result = terminatedClient ? ToolResult.errorAfterMutation(message)
            : ToolResult.error(message);
        result.put(McpKeys.PROJECT, projectName)
            .put(McpKeys.APPLICATION_ID, applicationId)
            .put("reachable", true) //$NON-NLS-1$
            .put("sessions", InfobaseSessionErrorProjection.fields(blockers)); //$NON-NLS-1$
        if (terminatedClient)
        {
            result.put(KEY_TERMINATED_CLIENT, true);
        }
        return result.toJson();
    }

    /** Qualifies a failure with only the session findings that could explain it. */
    private static String sessionCheckFailureNote(String reason, List<SessionInfo> designerSessions,
        boolean exclusiveLockPossible)
    {
        StringBuilder note = new StringBuilder();
        if (reason != null && !reason.isBlank())
        {
            note.append(" Pre-update infobase session inspection was unreachable: ").append(reason) //$NON-NLS-1$
                .append(endsSentence(reason) ? "" : ".") //$NON-NLS-1$ //$NON-NLS-2$
                .append(" This was not treated as proof that no foreign sessions existed."); //$NON-NLS-1$
        }
        if (exclusiveLockPossible && designerSessions != null && !designerSessions.isEmpty())
        {
            List<String> details = designerSessions.stream()
                .map(InfobaseSessionErrorProjection::details)
                .flatMap(Optional::stream)
                .toList();
            note.append(" Pre-update session inspection saw app-id: Designer session(s)") //$NON-NLS-1$
                .append(details.isEmpty() ? "" : ": " + String.join("; ", details)) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                .append(". EDT cannot tell whether each is its update agent or a human " //$NON-NLS-1$
                    + "Configurator; after this update failure, they are the most likely holders " //$NON-NLS-1$
                    + "of the exclusive lock. Run infobase_sessions(action='list', ...) to see " //$NON-NLS-1$
                    + "who holds them."); //$NON-NLS-1$
        }
        return note.toString();
    }

    private static String portConflictError(LaunchUpdateDialogAutoConfirmer.ConflictWatch watch,
        String projectName, String applicationId, boolean terminatedClient,
        String sessionCheckUnreachableReason, List<SessionInfo> designerSessionsSeen)
    {
        ToolResult result = watch.portsReassigned()
            ? ToolResult.errorAfterMutation(DATABASE_UPDATE_FAILED
                + LaunchPortConflictMessages.portConflictError(watch.portConflictDetail(),
                    watch.portConflictReason())
                + " The infobase was NOT changed, but the standalone-server configuration was." //$NON-NLS-1$
                + sessionCheckFailureNote(sessionCheckUnreachableReason, designerSessionsSeen,
                    false))
            : ToolResult.error(DATABASE_UPDATE_FAILED
                + LaunchPortConflictMessages.portConflictError(watch.portConflictDetail(),
                    watch.portConflictReason())
                + " The infobase was NOT changed." //$NON-NLS-1$
                + sessionCheckFailureNote(sessionCheckUnreachableReason, designerSessionsSeen,
                    false));
        result.put(McpKeys.PROJECT, projectName)
            .put(McpKeys.APPLICATION_ID, applicationId);
        if (watch.portsReassigned())
        {
            result.put(KEY_PORTS_REASSIGNED, true);
        }
        if (terminatedClient)
        {
            // The sweep runs BEFORE the server start, so a client can already be gone when the
            // ports turn out to be busy. Silence here would leave the caller believing its session
            // survived a failed update (review of #435).
            result.put(KEY_TERMINATED_CLIENT, true);
        }
        return result.toJson();
    }

    /**
     * Builds the failure JSON for an update the external-changes dialog declined.
     *
     * <p>Reads {@code watch.portsReassigned()} HERE, at construction time: an early
     * {@code return ToolResult.error(...)} is evaluated before the enclosing {@code finally} runs,
     * so a flag captured there could never reach this payload — and the server may already have
     * been re-addressed before the dialog was declined.
     *
     * @param watch the window opened around the update
     * @param externalChanges the policy this call ran with
     * @return the error payload
     */
    private static String declinedUpdateResult(LaunchUpdateDialogAutoConfirmer.ConflictWatch watch,
        ExternalInfobaseChangesPolicy externalChanges, String sessionCheckUnreachableReason,
        List<SessionInfo> designerSessionsSeen)
    {
        boolean reassigned = watch.portsReassigned();
        String message = ExternalInfobaseChangesPolicy.declinedUpdateError(externalChanges, watch.reason())
                + (reassigned
                    ? " NOTE: EDT had already moved the standalone server to free ports and " //$NON-NLS-1$
                        + "rewritten its configuration " //$NON-NLS-1$
                        + "(standaloneServerPortConflict=reassign) — that change stands." //$NON-NLS-1$
                    : "") //$NON-NLS-1$
                + sessionCheckFailureNote(sessionCheckUnreachableReason, designerSessionsSeen,
                    false);
        ToolResult result = reassigned ? ToolResult.errorAfterMutation(message) : ToolResult.error(message);
        if (reassigned)
        {
            result.put(KEY_PORTS_REASSIGNED, true);
        }
        return result.toJson();
    }

    /**
     * Builds the confirm-preview JSON (no infobase change): resolves and reports the exact
     * IRREVERSIBLE action that confirm=true would apply. Side-effect-free.
     */
    static String buildPreviewResult(String projectName, String applicationId, // NOSONAR every value is already resolved by the caller; a parameter object would only move the list
            IApplication application, ApplicationUpdateType updateType,
            ApplicationUpdateState stateBefore, boolean terminateRunningClients,
            boolean checkInfobaseSessions,
            ExternalInfobaseChangesPolicy externalChanges,
            StandaloneServerPortConflictPolicy portPolicy)
    {
        // The confirmed path runs the session preflight only where it applies, so the preview
        // must promise the same thing rather than echo the raw parameter.
        boolean willCheckSessions = checkInfobaseSessions
            && InfobaseSessionSupport.appliesTo(application);
        String sessionNote;
        if (willCheckSessions)
        {
            sessionNote = " It will then list standalone-server sessions and refuse while any " //$NON-NLS-1$
                + "non-agent session remains; clear those with infobase_sessions " //$NON-NLS-1$
                + "action='terminate' and confirm=true."; //$NON-NLS-1$
        }
        else if (checkInfobaseSessions)
        {
            sessionNote = " The standalone-server session check does not apply to this " //$NON-NLS-1$
                + "application type, so it will be skipped; infobase_sessions cannot inspect " //$NON-NLS-1$
                + "this application either."; //$NON-NLS-1$
        }
        else
        {
            sessionNote = " It will skip the standalone-server session safety check."; //$NON-NLS-1$
        }
        return ToolResult.success()
            .put(McpKeys.ACTION, "preview") //$NON-NLS-1$
            .put("confirmationRequired", true) //$NON-NLS-1$
            .put(McpKeys.PROJECT, projectName)
            .put(McpKeys.APPLICATION_ID, applicationId)
            .put(KEY_APPLICATION_NAME, application.getName())
            .put(KEY_UPDATE_TYPE, updateType.name())
            .put(KEY_STATE_BEFORE, stateBefore.name())
            .put("willTerminateRunningClients", terminateRunningClients) //$NON-NLS-1$
            .put("willCheckInfobaseSessions", willCheckSessions) //$NON-NLS-1$
            .put(McpKeys.MESSAGE, "PREVIEW: this would apply a " + updateType.name() //$NON-NLS-1$
                + " configuration update to the database of application '" + application.getName() //$NON-NLS-1$
                + "' (project " + projectName + "). This mutates the infobase and is " //$NON-NLS-1$ //$NON-NLS-2$
                + "IRREVERSIBLE." //$NON-NLS-1$
                + (terminateRunningClients
                    ? " It will first terminate any 1C client this EDT launched on the infobase." //$NON-NLS-1$
                    : "") //$NON-NLS-1$
                + sessionNote
                + externalChangesConsentNote(externalChanges)
                + portConflictConsentNote(portPolicy)
                + " Re-call with confirm=true to apply it.") //$NON-NLS-1$
            .toJson();
    }

    /**
     * Builds the answer after the update API returned. Only {@code stateAfter = UPDATED} is a success
     * with {@code action: "updated"}: any other state means the call ran but the infobase is not
     * confirmed as updated, so the answer is an error with the next step, marked
     * {@code mutationOutcomeUnknown} - or {@code mutationCommitted} when a client was terminated or the
     * standalone server's ports were reassigned, since a confirmed change outranks the unknown outcome. terminatedClient is emitted ONLY when a client was actually terminated (truthful;
     * "swept but none / not confirmed" and opt-out are indistinguishable by absence — the
     * confirmationRequired idiom). Side-effect-free.
     */
    static String buildUpdatedResult(String projectName, String applicationId, // NOSONAR every value is already resolved by the caller
            IApplication application, ApplicationUpdateType updateType,
            ApplicationUpdateState stateBefore, ApplicationUpdateState stateAfter,
            boolean terminatedClient, boolean portsReassigned)
    {
        // The re-address is stated in every message it applies to: it outlives this call and
        // changes the address clients use, so it must not be a flag the caller has to notice.
        String reassignNote = portsReassigned
            ? " NOTE: the standalone server's ports were busy, so EDT moved it to free ports and " //$NON-NLS-1$
                + "rewrote its configuration (standaloneServerPortConflict=reassign) — clients " //$NON-NLS-1$
                + "must use the new address." //$NON-NLS-1$
            : ""; //$NON-NLS-1$

        boolean updated = stateAfter == ApplicationUpdateState.UPDATED;
        ToolResult result = updated
            ? ToolResult.success().put(McpKeys.ACTION, "updated") //$NON-NLS-1$
                .put(McpKeys.MESSAGE, "Database updated successfully" + reassignNote) //$NON-NLS-1$
            : ToolResult.error(unconfirmedUpdateMessage(stateAfter) + reassignNote);
        result.put(McpKeys.PROJECT, projectName)
            .put(McpKeys.APPLICATION_ID, applicationId)
            .put(KEY_APPLICATION_NAME, application.getName())
            .put(KEY_UPDATE_TYPE, updateType.name())
            .put(KEY_STATE_BEFORE, stateBefore.name())
            // A delegate can hand back NO state at all (EDT's standalone-server delegate returns
            // whatever its server operation produced), and reading .name() off that turned a
            // platform outcome into a raw NullPointerException from this tool. Report the absence
            // as UNKNOWN — the same token the platform uses for "cannot tell".
            .put("stateAfter", stateAfter == null //$NON-NLS-1$
                ? ApplicationUpdateState.UNKNOWN.name() : stateAfter.name());
        if (terminatedClient)
        {
            result.put(KEY_TERMINATED_CLIENT, true);
        }
        if (portsReassigned)
        {
            result.put(KEY_PORTS_REASSIGNED, true);
        }
        if (updated)
        {
            return result.toJson();
        }
        // The update API ran, so a state other than UPDATED leaves the infobase's outcome unknown - unless
        // the call already terminated a client or rewrote the server configuration, which did change state.
        return terminatedClient || portsReassigned
            ? MutationMarkers.markErrorAfterMutation(result.toJson())
            : MutationMarkers.markErrorWithUnknownMutationOutcome(result.toJson());
    }

    /**
     * Why a returned state other than UPDATED does not confirm the update, with the next step. The
     * update API already ran, so a blind re-call is never the advice.
     */
    static String unconfirmedUpdateMessage(ApplicationUpdateState stateAfter)
    {
        if (LaunchSyncStates.needsUpdate(stateAfter))
        {
            return "The update call returned, but EDT reports stateAfter " + stateAfter.name() //$NON-NLS-1$
                + ": the infobase still needs an update, so this call is not confirmed as applied. " //$NON-NLS-1$
                + "Dependent extensions can keep the base in this state after an incremental update; " //$NON-NLS-1$
                + "preview again with fullUpdate=true, or check the extensions of the infobase first."; //$NON-NLS-1$
        }
        if (LaunchSyncStates.isInProgress(stateAfter))
        {
            return "The update call returned while EDT still reports stateAfter BEING_UPDATED, so the update " //$NON-NLS-1$
                + "is not confirmed yet. Do not call update_database again: poll get_applications until " //$NON-NLS-1$
                + "updateState leaves BEING_UPDATED."; //$NON-NLS-1$
        }
        // No state, or UNKNOWN: EDT could not tell, which says nothing about whether an update is needed.
        // The state returned by the update API is authoritative for this completed call.
        return "The update call returned without an error but EDT " //$NON-NLS-1$
            + (stateAfter == null ? "reported no resulting state" : "could not tell the resulting state") //$NON-NLS-1$ //$NON-NLS-2$
            + "; stateAfter is UNKNOWN, which is the authoritative post-update answer, so the update " //$NON-NLS-1$
            + "is not confirmed. get_applications updateState is cached and may briefly show its " //$NON-NLS-1$
            + "pre-update value; check the EDT Error Log for a failed update before calling update_database again."; //$NON-NLS-1$
    }

    /**
     * Builds the JSON for an {@link ApplicationException} failure. The common failure is the
     * exclusive lock: name a 1C client that still holds the infobase (an MCP-owned sibling launch
     * is exempt from the sweep, or a client outlived the terminate window) so the agent can act
     * instead of seeing a bare failure. When the failure matches the known EDT-platform
     * {@code InternalInfo} pipeline limitation (#258), {@link #describeInternalInfoHint} takes
     * priority and {@link #describeAuthHint} is suppressed — that failure has nothing to do with
     * credentials, and appending the auth hint too would mislead the caller. Side-effect-free (the
     * error is already logged by the caller). Exposed (package-private) so the #258
     * InternalInfo-vs-auth-hint precedence can be unit-tested directly.
     */
    static String buildApplicationErrorResult(ApplicationException e, String projectName,
            String applicationId, boolean terminatedClient)
    {
        return buildApplicationErrorResult(e, projectName, applicationId, terminatedClient, false);
    }

    /**
     * Same failure payload, additionally stating that EDT had ALREADY moved the standalone server
     * to free ports before the update failed for another reason. That re-address outlives this
     * call, so it is reported on the failure path too — not only when everything worked.
     *
     * @param portsReassigned whether the server was re-addressed during this call
     */
    static String buildApplicationErrorResult(ApplicationException e, String projectName,
            String applicationId, boolean terminatedClient, boolean portsReassigned)
    {
        return buildApplicationErrorResult(e, projectName, applicationId, terminatedClient,
            portsReassigned, null);
    }

    /** Same application failure payload, qualified when the session pre-flight was unreachable. */
    static String buildApplicationErrorResult(ApplicationException e, String projectName,
            String applicationId, boolean terminatedClient, boolean portsReassigned,
            String sessionCheckUnreachableReason)
    {
        return buildApplicationErrorResult(e, projectName, applicationId, terminatedClient,
            portsReassigned, sessionCheckUnreachableReason, List.of());
    }

    /** Same application failure payload, with Designer findings only for a diagnosed lock failure. */
    static String buildApplicationErrorResult(ApplicationException e, String projectName,
            String applicationId, boolean terminatedClient, boolean portsReassigned,
            String sessionCheckUnreachableReason, List<SessionInfo> designerSessionsSeen)
    {
        String internalInfoHint = describeInternalInfoHint(e);
        String authHint = internalInfoHint.isEmpty() ? describeAuthHint(e) : ""; //$NON-NLS-1$
        String hint = internalInfoHint.isEmpty() ? authHint : internalInfoHint;
        boolean exclusiveLockFailure = internalInfoHint.isEmpty() && authHint.isEmpty()
            && isExclusiveLockFailure(e);
        String described = PlatformFailures.describe(e);
        String rootCause = PlatformFailures.rootCause(e);
        // PlatformFailures, not getMessage(): EDT reports failures as IStatus and only wraps them,
        // so the exception's own message is routinely empty (a cancelled server operation) or
        // generic while the reason sits in the status tree - and "Database update failed: " with
        // nothing after it tells the caller nothing at all. The distinct terminal diagnosis is
        // composed here rather than changing describe's widely used selection rule.
        ToolResult errorResult = ToolResult.error(DATABASE_UPDATE_FAILED
            + described + causedBySegment(described, rootCause)
            + describeInfobaseHolder(applicationId) + hint
            + (portsReassigned
                ? " NOTE: before this failure EDT had already moved the standalone server to free " //$NON-NLS-1$
                    + "ports and rewritten its configuration " //$NON-NLS-1$
                    + "(standaloneServerPortConflict=reassign) — that change stands." //$NON-NLS-1$
                : "") //$NON-NLS-1$
            + sessionCheckFailureNote(sessionCheckUnreachableReason, designerSessionsSeen,
                exclusiveLockFailure));
        errorResult.put(McpKeys.APPLICATION_ID, applicationId);
        errorResult.put(McpKeys.PROJECT, projectName);
        if (terminatedClient)
        {
            errorResult.put(KEY_TERMINATED_CLIENT, true);
        }
        if (portsReassigned)
        {
            errorResult.put(KEY_PORTS_REASSIGNED, true);
        }

        // Try to get additional error details
        if (e.getCause() != null)
        {
            errorResult.put("causeMessage", e.getCause().getMessage()); //$NON-NLS-1$
            errorResult.put("causeType", e.getCause().getClass().getSimpleName()); //$NON-NLS-1$
        }

        return errorResult.toJson();
    }

    /**
     * Builds the JSON for a failure that is NOT an {@link ApplicationException} — anything the
     * update path throws unexpectedly, including a {@link CoreException} whose reason lives in an
     * {@code IStatus} tree rather than in the exception itself.
     *
     * <p>{@link PlatformFailures#describe} rather than {@code getMessage()}, for the same reason
     * {@link #buildApplicationErrorResult} uses it: a platform exception routinely carries no
     * message of its own, so the concatenation emitted the literal "Unexpected error: null" —
     * from a tool that had just changed an infobase irreversibly. The helper walks the cause chain
     * and the status tree instead, and when the failure genuinely carries no text anywhere it
     * names the exception type and the status severity, which is itself the diagnosis.
     *
     * <p>The message ends with a NEXT STEP rather than the diagnosis alone. This tool changes an
     * infobase irreversibly and the failure can land after a partial restructuring, so the one
     * reaction the wording must not invite is an immediate blind re-call: this failure has no
     * authoritative {@code stateAfter}, the cached {@code get_applications} state may lag, and the
     * omitted platform reason is in the EDT Error Log. The sentence comes AFTER the port-reassignment note, which keeps its
     * place directly behind the failure description — that note is a claim about a change that
     * already outlived this call, and nothing may push it away from the failure it qualifies.
     *
     * <p>Side-effect-free (the failure is already logged by the caller) and static, so the message
     * can be pinned without a live EDT.
     *
     * @param e the failure to report (may be {@code null})
     * @param terminatedClient whether this call terminated a running 1C client before failing
     * @param portsReassigned whether EDT had already moved the standalone server to free ports
     * @return the error JSON
     */
    static String buildUnexpectedErrorResult(Exception e, boolean terminatedClient,
            boolean portsReassigned)
    {
        return buildUnexpectedErrorResult(e, terminatedClient, portsReassigned, null);
    }

    /** Same unexpected failure payload, qualified when the session pre-flight was unreachable. */
    static String buildUnexpectedErrorResult(Exception e, boolean terminatedClient,
            boolean portsReassigned, String sessionCheckUnreachableReason)
    {
        return buildUnexpectedErrorResult(e, terminatedClient, portsReassigned,
            sessionCheckUnreachableReason, List.of());
    }

    /** Same unexpected failure payload, with Designer findings only for a diagnosed lock failure. */
    static String buildUnexpectedErrorResult(Exception e, boolean terminatedClient,
            boolean portsReassigned, String sessionCheckUnreachableReason,
            List<SessionInfo> designerSessionsSeen)
    {
        ToolResult errorResult = ToolResult.error("Unexpected error: " //$NON-NLS-1$
            + PlatformFailures.describe(e)
            + (portsReassigned
                ? " NOTE: before this failure EDT had already moved the standalone server to " //$NON-NLS-1$
                    + "free ports and rewritten its configuration " //$NON-NLS-1$
                    + "(standaloneServerPortConflict=reassign) — that change stands." //$NON-NLS-1$
                : "") //$NON-NLS-1$
            + sessionCheckFailureNote(sessionCheckUnreachableReason, designerSessionsSeen,
                isExclusiveLockFailure(e))
            + " The update may have applied partially, so do not retry blindly. EDT returned no " //$NON-NLS-1$
            + "authoritative stateAfter for this failed call; get_applications updateState is " //$NON-NLS-1$
            + "cached and may lag, so inspect the EDT Error Log first."); //$NON-NLS-1$
        if (terminatedClient)
        {
            errorResult.put(KEY_TERMINATED_CLIENT, true);
        }
        if (portsReassigned)
        {
            errorResult.put(KEY_PORTS_REASSIGNED, true);
        }
        return errorResult.toJson();
    }

    /** Whether the failure itself positively identifies an infobase exclusive-lock problem. */
    private static boolean isExclusiveLockFailure(Throwable failure)
    {
        return PlatformFailures.firstMessageMatching(failure, message ->
        {
            String normalized = message.toLowerCase(Locale.ROOT);
            boolean infobaseContext = normalized.contains("infobase") //$NON-NLS-1$
                || normalized.contains("database") //$NON-NLS-1$
                || normalized.contains("\u0438\u043d\u0444\u043e\u0440\u043c\u0430\u0446\u0438\u043e\u043d\u043d") //$NON-NLS-1$
                || normalized.contains("\u0431\u0430\u0437\u044b \u0434\u0430\u043d\u043d\u044b\u0445") //$NON-NLS-1$
                || normalized.contains("\u0431\u0430\u0437\u0443 \u0434\u0430\u043d\u043d\u044b\u0445") //$NON-NLS-1$
                || normalized.contains("\u0431\u0430\u0437\u0435 \u0434\u0430\u043d\u043d\u044b\u0445"); //$NON-NLS-1$
            boolean lockEvidence = normalized.contains("exclusive lock") //$NON-NLS-1$
                || normalized.contains("exclusive access") //$NON-NLS-1$
                || normalized.contains("locked") //$NON-NLS-1$
                || normalized.contains("\u043c\u043e\u043d\u043e\u043f\u043e\u043b\u044c\u043d"); //$NON-NLS-1$
            return infobaseContext && lockEvidence;
        }) != null;
    }

    /**
     * Best-effort hint naming a 1C client that still holds the infobase, appended to the
     * exclusive-lock failure message: an MCP-owned sibling launch (exempt from the auto-sweep)
     * or a client that outlived the terminate window. Empty string when none is resolvable, so
     * the base error message is unchanged.
     */
    private static String describeInfobaseHolder(String applicationId)
    {
        try
        {
            LaunchLifecycleUtils.ExistingClientSession holder =
                LaunchSessionLookup.resolveExistingClientSession(applicationId);
            if (holder != null && holder.launch != null)
            {
                String name = holder.launch.getLaunchConfiguration() != null
                    ? holder.launch.getLaunchConfiguration().getName() : "<unknown>"; //$NON-NLS-1$
                return " A 1C client still holds the infobase (launch '" + name //$NON-NLS-1$
                    + "'); if it is an MCP-owned session, stop it with terminate_launch " //$NON-NLS-1$
                    + "(force=true) and retry."; //$NON-NLS-1$
            }
        }
        catch (Exception ignore)
        {
            // best-effort hint only — never let it mask the real error
        }
        return ""; //$NON-NLS-1$
    }

    /**
     * Hint appended to the update-failure message when the failure looks like an infobase
     * connection / authentication problem (#194): the cause is a synchronization / connection /
     * authentication exception, or the message mentions a connection/auth failure. Names the
     * {@code set_infobase_credentials} tool so the caller can fix it. Detection keys off the cause
     * TYPE name (language-independent) plus English message keywords. Empty when the failure is
     * unrelated (e.g. an exclusive lock, already covered by {@link #describeInfobaseHolder}).
     *
     * @param e the application exception
     * @return the credentials hint, or an empty string
     */
    private static String describeAuthHint(ApplicationException e)
    {
        Throwable cause = e.getCause();
        String causeType = cause != null ? cause.getClass().getSimpleName() : ""; //$NON-NLS-1$
        String message = String.valueOf(e.getMessage()).toLowerCase(Locale.ROOT);
        boolean likelyAuth = causeType.contains("Synchronization") //$NON-NLS-1$
            || causeType.contains("Authentication") //$NON-NLS-1$
            || causeType.contains("Connection") //$NON-NLS-1$
            || message.contains("authenticat") //$NON-NLS-1$
            || message.contains("connect"); //$NON-NLS-1$
        if (!likelyAuth)
        {
            return ""; //$NON-NLS-1$
        }
        return " If the infobase requires user authentication, set the connection credentials with " //$NON-NLS-1$
            + "set_infobase_credentials (user/password) and retry."; //$NON-NLS-1$
    }

    /**
     * Hint appended to the update-failure message when the failure is the known EDT-platform
     * pipeline limitation (#258): the configuration XML that EDT itself generated for the load is
     * rejected because the {@code InternalInfo} node is missing (Russian EDT message:
     * "Отсутствует внутренняя информация (узел InternalInfo) для объекта Configuration"). This is
     * an EDT-side failure, not something the MCP call causes — the EDT GUI's "Update database
     * configuration" fails the same way on the same project.
     * <p>
     * A server-reported load cancellation is diagnosed before validation hints. Otherwise the
     * whole chain is searched for the {@code InternalInfo} marker, and a chain without it reports a
     * {@code ConfigurationLoadException} GENERICALLY — surfacing the platform's own message and
     * asserting no cause. The previous single pass treated the exception TYPE as proof of the
     * InternalInfo limitation, so every unrelated load failure (a malformed form attribute, for one)
     * was answered with a cause that was not there and a workaround that could not help.
     * <p>
     * Each pass walks the WHOLE cause chain (this exception plus every {@link Throwable#getCause()}
     * below it, depth-capped at {@link #MAX_CAUSE_CHAIN_DEPTH} to guard against a cycle). Empty when
     * the failure is neither; when either matches, the caller suppresses {@link #describeAuthHint}
     * (see {@link #buildApplicationErrorResult}) because a configuration-load failure has nothing to
     * do with credentials either way. Exposed (package-private) so the matching can be unit-tested
     * directly.
     *
     * @param e the application exception
     * @return a cancellation, InternalInfo or generic configuration-load hint, or an empty string
     */
    static String describeInternalInfoHint(ApplicationException e)
    {
        Throwable loadFailure = findInChain(e,
            current -> current.getClass().getSimpleName().contains("ConfigurationLoadException")); //$NON-NLS-1$
        if (loadFailure != null && findInChain(loadFailure,
            current -> String.valueOf(current.getMessage()).contains("Command execution cancelled")) != null) //$NON-NLS-1$
        {
            return " The platform server reported that the configuration load was cancelled; " //$NON-NLS-1$
                + "the cancellation initiator is unknown. This does not establish an XML validation " //$NON-NLS-1$
                + "error or whether the infobase was partially changed. Do not retry blindly. " //$NON-NLS-1$
                + "Check the infobase state in EDT and get_mcp_history (includeBodies=true) for " //$NON-NLS-1$
                + "the completed call, and inspect the EDT and platform server logs before " //$NON-NLS-1$
                + "retrying or launching a client on the same infobase."; //$NON-NLS-1$
        }
        // After cancellation, the InternalInfo limitation is identified by its
        // MARKER, never by the exception type alone: a configuration load can fail for entirely
        // different reasons (a malformed form attribute, say - issue #382), and answering every
        // ConfigurationLoadException with "the InternalInfo node is missing" states a cause that is not
        // there and sends the caller to a workaround that cannot help. Searching the whole chain for
        // the marker before falling back also stops a generic outer load exception from masking a real
        // InternalInfo failure deeper down.
        Throwable marked = findInChain(e, current -> String.valueOf(current.getMessage())
            .contains("InternalInfo")); //$NON-NLS-1$
        if (marked != null)
        {
            return " The platform rejected the configuration XML EDT generated for the load " //$NON-NLS-1$
                + "(the InternalInfo node is missing). This is an EDT-side pipeline limitation " //$NON-NLS-1$
                + "for this project - the EDT GUI 'Update database configuration' fails the same " //$NON-NLS-1$
                + "way; it is not caused by the MCP call. Workarounds: update via the platform " //$NON-NLS-1$
                + "CLI (export_configuration_to_xml, then 1cv8 DESIGNER /LoadConfigFromFiles " //$NON-NLS-1$
                + "<dir> /UpdateDBCfg), or try a newer EDT release."; //$NON-NLS-1$
        }
        if (loadFailure != null)
        {
            String reported = loadFailure.getMessage();
            // Nothing is asserted about WHAT failed - only what the platform itself reported, and
            // where to look next. The platform's message may name an object, only a property, or
            // nothing at all, so promising that it "names the offending object" would be another
            // invented certainty of exactly the kind this method was fixed to stop making (#382).
            boolean hasMessage = reported != null && !reported.isEmpty();
            return " The platform's configuration load failed" //$NON-NLS-1$
                + (hasMessage ? ": " + reported : ".") //$NON-NLS-1$ //$NON-NLS-2$
                // Only point at the platform's message when there IS one - the exception can carry
                // none, and telling the caller to inspect "whatever the message names" would then
                // send them after nothing.
                + (hasMessage ? " Use get_project_errors for validation markers, and" //$NON-NLS-1$
                    + " get_metadata_details on whatever the message above points at." //$NON-NLS-1$
                    : " The platform reported no detail; use get_project_errors for validation" //$NON-NLS-1$
                        + " markers on the project."); //$NON-NLS-1$
        }
        return ""; //$NON-NLS-1$
    }

    /**
     * The first throwable in {@code e}'s cause chain matching {@code test}, or {@code null}. Walks at
     * most {@link #MAX_CAUSE_CHAIN_DEPTH} hops, guarding against a cyclical chain.
     *
     * @param e the exception to walk from (inclusive)
     * @param test the predicate
     * @return the matching throwable, or {@code null} when none matches
     */
    private static Throwable findInChain(Throwable e, java.util.function.Predicate<Throwable> test)
    {
        Throwable current = e;
        int depth = 0;
        while (current != null && depth < MAX_CAUSE_CHAIN_DEPTH)
        {
            if (test.test(current))
            {
                return current;
            }
            current = current.getCause();
            depth++;
        }
        return null;
    }
}
