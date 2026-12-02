// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.impl;

import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Path;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.IJobChangeEvent;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.core.runtime.jobs.JobChangeAdapter;

import com._1c.g5.v8.dt.core.platform.IConfigurationProject;
import com._1c.g5.v8.dt.core.platform.IDependentProject;
import com._1c.g5.v8.dt.core.platform.IExtensionProject;
import com._1c.g5.v8.dt.core.platform.IExtensionProjectManager;
import com._1c.g5.v8.dt.core.platform.IV8Project;
import com.ditrix.edt.mcp.server.Activator;
import com.ditrix.edt.mcp.server.HostKind;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.utils.AdoptedBasePairs;
import com.ditrix.edt.mcp.server.utils.ApplicationSupport;
import com.ditrix.edt.mcp.server.utils.ApplicationUpdateJobs;
import com.ditrix.edt.mcp.server.utils.BmModelResolver;
import com.ditrix.edt.mcp.server.utils.BoundedJob;
import com.ditrix.edt.mcp.server.utils.BuildUtils;
import com.ditrix.edt.mcp.server.utils.ExtensionOriginUtils;
import com.ditrix.edt.mcp.server.utils.McpJobs;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.utils.ProjectImportValidation;
import com.ditrix.edt.mcp.server.utils.ProjectRestartBarrier;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker;
import com.ditrix.edt.mcp.server.utils.UnsavedModelContexts;
import com.ditrix.edt.mcp.server.utils.WorkspacePaths;
import com.e1c.g5.dt.applications.IApplication;

/**
 * Changes the base configuration project of an existing extension, as EDT's project editor does: one
 * {@code IDependentProjectManager.setParent} call. EDT rewrites {@code DT-INF/PROJECT.PMF} and restarts the
 * extension; adopted objects, their UUIDs and the applications stay as they are.
 *
 * <p>Two phases: a bare call previews (nothing changes), {@code confirm=true} applies. The change is reversible
 * by the same call with the old base, and EDT rewrites no extension file, so there is no destructive consent
 * gate. The core ({@link #run}) works against the {@link Platform} seam so every refusal and outcome is unit
 * tested without EDT.
 *
 * <p><b>The change and a publication never overlap.</b> A confirmed call reserves the extension, its old base
 * and its new base ({@link UpdateGate}) atomically with the check that nothing publishes for them, and while
 * it holds them nothing is admitted to publish: no {@code update_database} job, no platform update, no launch.
 * The reservation is held through {@code setParent}, a compensating {@code setParent} and the wait for the
 * restart, and beyond the call for as long as a {@code setParent} job it started has not ended - a job that
 * timed out, was interrupted or has not run yet can still change the base, so it keeps its hold until EDT
 * reports it done. There is deliberately no time cap on that: releasing early would let a publication meet a
 * late change, the very thing the reservation exists to prevent, while holding on only refuses publications
 * and base changes of these projects until the job ends (restarting EDT ends a job that never does). A job that
 * ends after its call has returned hands its hold to a background wait for the restart it asked for, so the
 * projects are not given back between the two either.
 *
 * <p><b>Who gives the reservation back.</b> The call itself, when it ends with nothing ahead: the manager was
 * never entered, or the restart was seen over. In every other case a hold outlives the call, and each hold is
 * given back exactly once: by the {@code setParent} job that has not ended (no time cap, see above), and after
 * it - or at once, when a call that changed something ends with a restart still ahead, whatever it answers:
 * success, a failed restart, a compensation, an exception - by the background wait
 * ({@link #releaseAfterRestart}), which is bounded by one more restart budget counted from the hand-over,
 * whether or not EDT ever runs its job. Not covered: a restart that outlasts the call's budget and that one.
 *
 * <p><b>When the restart counts as over</b> ({@code settle}): nothing is about to restart the extension - no
 * request in EDT's restart queue, no restart job, of the extension or of a base that takes it along
 * ({@link ProjectRestartBarrier}) - for a quiet period, its context is started and its derived data is computed,
 * and all of that was seen without the context stopping or starting in between. Every wait runs under one
 * absolute deadline; none is entered with no time left.
 *
 * <p><b>How a failure is labelled</b> follows from what is known about EDT's own {@code setParent}
 * ({@link SetParentCall}), and from nothing else - not from where an exception was caught, not from how the wait
 * for the job ended. The job records that it is about to call the manager and that the manager returned, right
 * around that one call; a caller that stops waiting revokes a call that has not entered the manager, so that it
 * never will. Hence three cases:
 * <ul>
 * <li>the manager was not entered (the job could not be scheduled, was cancelled or revoked before it got there,
 * or failed while resolving the projects) - a plain error, nothing was changed;</li>
 * <li>entered, not returned - {@code mutationOutcomeUnknown}, the change may still apply;</li>
 * <li>returned - never unknown again: success, or {@code mutationCommitted}; a plain error only when it raised
 * AND the manifest and the runtime base were both read back, and both equal what they were. A reading that
 * failed proves nothing ({@link BaseReading}): it is not "no base".</li>
 * </ul>
 */
public class SetExtensionBaseProjectTool implements IMcpTool
{
    public static final String NAME = "set_extension_base_project"; //$NON-NLS-1$

    static final String KEY_BASE_PROJECT_NAME = "baseProjectName"; //$NON-NLS-1$
    static final String KEY_CONFIRM = "confirm"; //$NON-NLS-1$

    /** Budget of the {@code setParent} call itself (it returns once the manifest is saved). */
    static final long SET_PARENT_TIMEOUT_MS = 60_000L;

    /** Budget of the restart that follows, shared by every wait of one call (as {@code clean_project}). */
    static final long RESTART_BUDGET_MS = 3L * 60 * 1000;

    /**
     * How long nothing may be about to restart the extension before its restart counts as over.
     *
     * <p>What EDT is known to be doing needs no such allowance: a restart request waiting in EDT's queue (for its
     * two-second watchdog, or because restarts are blocked) and a restart job are both observed for as long as
     * they exist ({@link ProjectRestartBarrier}). The quiet period covers only what cannot be observed - a request
     * that an event of the restart that has just ended is still about to make (EDT asks for a second restart when
     * the manifest delta is processed). Nothing in EDT tells that such an event is in flight, so this is a settle
     * time and not a proof: a request that comes later than this is still caught while the call waits for the
     * derived data (the stability pass of {@code settle}), but not after the answer was given.
     */
    static final long RESTART_QUIET_MS = 1_500L;

    /** Deadline of one application listing. */
    static final long APPLICATIONS_TIMEOUT_MS = 10_000L;

    /** Discovery suffix of a missing or unknown base project name. */
    static final String BASE_DISCOVERY_HINT = ". Use list_projects to see the available configuration projects."; //$NON-NLS-1$

    private static final Path MANIFEST_PATH = new Path("DT-INF/PROJECT.PMF"); //$NON-NLS-1$
    private static final String PENDING = "pending"; //$NON-NLS-1$
    private static final String NOTHING_CHANGED = " Nothing was changed."; //$NON-NLS-1$

    /**
     * The extensions a confirmed call is working on. Adding the name is the whole admission: atomic, one answer
     * per name, nothing to wait on. The name is removed when the call ends, so the set is bounded by the calls
     * in flight whatever names are passed (a name is not checked against the workspace before it is added).
     * After the call the reservation, which always includes the extension, refuses a second change for as
     * long as the first one can still run.
     */
    private static final Set<String> IN_FLIGHT = ConcurrentHashMap.newKeySet();

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Change the base configuration project of an existing extension project, as EDT's project editor " //$NON-NLS-1$
            + "does: EDT rewrites DT-INF/PROJECT.PMF and restarts the extension. Call once WITHOUT confirm to " //$NON-NLS-1$
            + "preview (adopted objects with no counterpart in the new base, which applications update_database " //$NON-NLS-1$
            + "would then target), then again with confirm=true to apply. Nothing is adopted, removed or " //$NON-NLS-1$
            + "re-linked. Full parameters and examples: call get_tool_guide('set_extension_base_project')."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .stringProperty(McpKeys.PROJECT_NAME, "Extension project whose base project changes.", true) //$NON-NLS-1$
            .stringProperty(KEY_BASE_PROJECT_NAME, "Open configuration project that becomes the base.", true) //$NON-NLS-1$
            .booleanProperty(KEY_CONFIRM, "true = apply; default false = preview only (no change).") //$NON-NLS-1$
            .build();
    }

    @Override
    public String getOutputSchema()
    {
        return JsonSchemaBuilder.object()
            .booleanProperty("success", "Whether the operation succeeded", true) //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty(McpKeys.ACTION, "'preview' (nothing changed), 'changed' or 'unchanged'.") //$NON-NLS-1$
            .booleanProperty("confirmationRequired", "true on a preview; absent otherwise.") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty(McpKeys.PROJECT, "The extension project.") //$NON-NLS-1$
            .stringProperty("previousBase", "The base project before the change (from the manifest when EDT cannot resolve it).") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("baseProject", "The requested (preview) or new base project.") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("manifestBase", "Base-Project read from DT-INF/PROJECT.PMF after the call.") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("restart", "'completed' or 'pending' (still restarting; do not call again); only when changed.") //$NON-NLS-1$ //$NON-NLS-2$
            .booleanProperty("keepMappingByIds", "The extension root's keepMappingToExtendedConfigurationObjectsByIDs.") //$NON-NLS-1$ //$NON-NLS-2$
            .objectProperty("adopted", //$NON-NLS-1$
                "Adopted objects against the base: total, linked, matchedByName, uuidDiffers, missing, rows[{fqn,pair}], " //$NON-NLS-1$
                + "truncated; or unavailable (reason) instead of the counts.") //$NON-NLS-1$
            .objectProperty("applications", //$NON-NLS-1$
                "before/after: {owner, ids[]} of the applications update_database would target, or unavailable (reason).") //$NON-NLS-1$
            .stringArrayProperty("warnings", "Consequences to check; only the applicable ones.") //$NON-NLS-1$ //$NON-NLS-2$
            .stringArrayProperty("next", "Suggested follow-up calls.") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty(McpKeys.MESSAGE, "Human-readable status message.") //$NON-NLS-1$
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
        String missing = JsonUtils.requireArgument(params, McpKeys.PROJECT_NAME);
        if (missing == null)
        {
            missing = JsonUtils.requireArgument(params, KEY_BASE_PROJECT_NAME, BASE_DISCOVERY_HINT);
        }
        if (missing != null)
        {
            return missing;
        }
        Request request = new Request(JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME).trim(),
            JsonUtils.extractStringArgument(params, KEY_BASE_PROJECT_NAME).trim(),
            JsonUtils.extractBooleanArgument(params, KEY_CONFIRM, false), RESTART_BUDGET_MS);
        return run(request, new EdtPlatform());
    }

    // ------------------------------------------------------------------ seam

    /** One call. */
    record Request(String projectName, String baseProjectName, boolean confirm, long restartBudgetMs)
    {
    }

    /** What an application listing found. {@code unavailable} (a reason) replaces the ids when it did not conclude. */
    record AppsView(String owner, List<String> ids, String unavailable)
    {
        static AppsView unavailable(String reason)
        {
            return new AppsView(null, List.of(), reason);
        }
    }

    /**
     * The reservation that keeps publications away from the projects of one base change.
     *
     * <p>Refused when {@code runningJob}, {@code publishing} or {@code heldBy} is set; otherwise held. A held gate
     * is released when its last hold is given back: the caller's own ({@link #close()}) and one for every
     * {@code setParent} job started under it ({@link #retain()}), which the job gives back only when it has
     * ended. So closing the gate does not end the reservation while such a job can still change the base.
     */
    static final class UpdateGate implements AutoCloseable
    {
        private final String runningJob;
        private final String publishing;
        private final String heldBy;
        private final Runnable release;
        private final AtomicInteger holds = new AtomicInteger(1);
        private final AtomicBoolean closed = new AtomicBoolean();

        private UpdateGate(String runningJob, String publishing, String heldBy, Runnable release)
        {
            this.runningJob = runningJob;
            this.publishing = publishing;
            this.heldBy = heldBy;
            this.release = release;
        }

        /** A held gate; {@code release} (may be null) runs once, when the last hold is given back. */
        static UpdateGate held(Runnable release)
        {
            return new UpdateGate(null, null, null, release);
        }

        /** A refused gate: exactly one of the reasons is expected to be set. Nothing is held. */
        static UpdateGate refused(String runningJob, String publishing, String heldBy)
        {
            return new UpdateGate(runningJob, publishing, heldBy, null);
        }

        /** The live update_database job that prevented the reservation, or null. */
        String runningJob()
        {
            return runningJob;
        }

        /** What is publishing (a platform update, a launch) and so prevented the reservation, or null. */
        String publishing()
        {
            return publishing;
        }

        /** The other base change that prevented the reservation, or null. */
        String heldBy()
        {
            return heldBy;
        }

        /**
         * Takes one more hold for a {@code setParent} job about to start.
         *
         * @return what gives that hold back; running it more than once gives it back once
         */
        Runnable retain()
        {
            holds.incrementAndGet();
            AtomicBoolean given = new AtomicBoolean();
            return () -> {
                if (given.compareAndSet(false, true))
                {
                    drop();
                }
            };
        }

        /** Gives the caller's own hold back, once. */
        @Override
        public void close()
        {
            if (closed.compareAndSet(false, true))
            {
                drop();
            }
        }

        private void drop()
        {
            if (holds.decrementAndGet() == 0 && release != null)
            {
                release.run();
            }
        }
    }

    /**
     * One reading of a base project: the name (null when the manifest declares none, or EDT resolves none), or
     * why it could not be read. A reading that failed is not "none": it equals nothing, so it can neither show
     * that the base is unchanged nor that it is the requested one.
     */
    record BaseReading(String name, String unavailable)
    {
        static BaseReading of(String name)
        {
            return new BaseReading(name, null);
        }

        static BaseReading unavailable(String reason)
        {
            return new BaseReading(null, reason == null || reason.isBlank() ? "no reason given" : reason); //$NON-NLS-1$
        }

        boolean known()
        {
            return unavailable == null;
        }

        /** Whether the base was read and is {@code expected} (null = none). */
        boolean is(String expected)
        {
            return known() && Objects.equals(name, expected);
        }
    }

    /**
     * What is known about one call of EDT's {@code setParent}: the only evidence a failure is labelled by.
     *
     * <p>Written by the job right around the manager call ({@link #enter()} before it, {@link #returned} after
     * it), read by the caller. {@link #revoke()} and {@link #enter()} exclude each other: once a caller that
     * stopped waiting has revoked the call, the job cannot enter the manager any more, however late it runs.
     * So "not entered" is a fact about the past AND the future, and it does not depend on when EDT reports the
     * job done.
     */
    static final class SetParentCall
    {
        private enum Stage
        {
            /** The manager has not been called; it still can be. */
            NOT_ENTERED,
            /** The manager was not called and never will be. */
            REVOKED,
            /** The manager was called and has not returned. */
            ENTERED,
            /** The manager returned or raised. */
            RETURNED
        }

        private final AtomicReference<Stage> stage = new AtomicReference<>(Stage.NOT_ENTERED);
        private volatile boolean failed;
        private volatile String failure;
        private volatile BoundedJob.Outcome wait;

        /**
         * The job, immediately before it calls the manager.
         *
         * @return false when the call was revoked: the manager must not be called
         */
        boolean enter()
        {
            return stage.compareAndSet(Stage.NOT_ENTERED, Stage.ENTERED);
        }

        /** The job, immediately after the manager returned ({@code raised} null) or raised. */
        void returned(Throwable raised)
        {
            if (raised != null)
            {
                failure = PlatformFailures.describe(raised);
                failed = true;
            }
            stage.set(Stage.RETURNED);
        }

        /** Why the manager was not reached (the job was not scheduled, or failed before the call). */
        void notReached(Throwable why)
        {
            failure = PlatformFailures.describe(why);
        }

        /**
         * The caller, when it stops waiting: a call that has not entered the manager must not enter it later.
         *
         * @return true when the manager was not entered and now never will be
         */
        boolean revoke()
        {
            stage.compareAndSet(Stage.NOT_ENTERED, Stage.REVOKED);
            return stage.get() == Stage.REVOKED;
        }

        /** Whether the call was given up before the manager was entered. */
        boolean isRevoked()
        {
            return stage.get() == Stage.REVOKED;
        }

        /** Whether the manager call has ended (returned or raised). */
        boolean hasReturned()
        {
            return stage.get() == Stage.RETURNED;
        }

        /** Whether the manager call ended by raising; meaningful once {@link #hasReturned()}. */
        boolean failed()
        {
            return failed;
        }

        /** What the manager raised, or why it was not reached; null when neither. */
        String failure()
        {
            return failure;
        }

        /** How the bounded wait for the job ended; null when the job was never handed to the scheduler. */
        BoundedJob.Outcome waitOutcome()
        {
            return wait;
        }

        void waited(BoundedJob.Outcome outcome)
        {
            wait = outcome;
        }
    }

    /** The manager call of one {@code setParent}, as {@link SetParentPreparation} resolved it. */
    @FunctionalInterface
    interface ManagerCall
    {
        void invoke(IProgressMonitor monitor) throws Exception; // NOSONAR platform code
    }

    /** What a {@code setParent} job does before it may call the manager; a failure here changed nothing. */
    @FunctionalInterface
    interface SetParentPreparation
    {
        ManagerCall prepare() throws Exception; // NOSONAR platform code
    }

    /** The waits of one restart; prepared BEFORE the change so no event is missed. */
    interface Restart extends AutoCloseable
    {
        /** Waits for STOPPED then STARTED of the extension's context within the time left. */
        boolean awaitRestart(long timeoutMs);

        /**
         * Waits until nothing has been about to restart the extension for a quiet period: no restart request in
         * EDT's queue and no restart job, of the extension or of a base that restarts it with its dependents (a
         * second restart caused by the manifest delta is asked for shortly after the first one ends).
         */
        boolean awaitRestartJobs(long timeoutMs);

        /** Whether something is about to restart the extension right now (a queued request or a restart job). */
        boolean restartPending();

        /**
         * How many lifecycle events of the extension's context were seen so far. Two equal readings mean it
         * neither stopped nor started in between.
         */
        long lifecycleEvents();

        boolean hasFailed();

        String failure();

        @Override
        void close();
    }

    /** Everything the tool asks EDT. Production: {@link EdtPlatform}. */
    interface Platform
    {
        /** Refusal when EDT's project services are not available, else null. */
        String servicesRefusal();

        /** Refusal when the project is missing, closed or not an extension, else null. */
        String extensionRefusal(String project);

        /** Refusal when the base is missing, closed, not loaded or not a configuration, else null. */
        String baseRefusal(String base);

        /** The base EDT resolves for the extension; unavailable when EDT could not be asked. */
        BaseReading runtimeBase(String extension);

        /** The Base-Project declared in DT-INF/PROJECT.PMF; unavailable when the manifest could not be read. */
        BaseReading declaredBase(String extension);

        /**
         * The bytes of DT-INF/PROJECT.PMF as they are on disk now, or null when the file cannot be read (the
         * manifest is then reported as possibly changed).
         */
        byte[] manifestBytes(String extension);

        /** Refusal when the extension or the new base is not ready, else null. */
        String notReadyRefusal(String extension, String base);

        /** The id of a live update_database job on any of the projects, or null. */
        String runningUpdateJob(Collection<String> projects);

        /**
         * Reserves the projects against every publication until the gate is released, atomically with the check
         * that nothing publishes for them now (a snapshot is not enough: an update admitted right after it would
         * publish while the base changes). The default only snapshots; production reserves for real.
         */
        default UpdateGate reserveUpdates(Collection<String> projects, String holder)
        {
            String job = runningUpdateJob(projects);
            return job == null ? UpdateGate.held(null) : UpdateGate.refused(job, null, null);
        }

        /** Refusal when the extension has unsaved editor changes (or this could not be checked), else null. */
        String unsavedRefusal(String extension);

        /** The adopted objects of the extension against the base; throws when they cannot be read. */
        AdoptedBasePairs.Report adoptedReport(String extension, String base) throws Exception; // NOSONAR

        /** The applications of the project; with {@code inheriting}, those of its base when it has none. */
        AppsView applications(String project, boolean inheriting);

        /**
         * Starts watching everything that can restart the extension, BEFORE the change; null when EDT cannot
         * provide it.
         *
         * @param bases the projects the extension depends on before and after the change: a restart of a base
         *     restarts the extension with it
         */
        Restart prepareRestart(String extension, Collection<String> bases);

        /**
         * Gives a hold on the reservation back once the restart a {@code setParent} job asked for is over, for
         * a job that ended after its call had returned - nobody is waiting for that restart then. Must not block.
         * The default gives it back at once.
         */
        default void releaseAfterRestart(String extension, Collection<String> bases, Runnable release)
        {
            release.run();
        }

        /**
         * Runs {@code setParent(extension, base)} in a bounded job and stops waiting after {@code timeoutMs}.
         * How far the call got is told by {@code call} alone; the method's own return or exception decides
         * nothing.
         *
         * @param call records the manager call itself: entered right before it, returned right after it; when
         *     the wait ends without the manager having been entered, the call is revoked
         * @param ended run exactly once, when the job can change nothing any more: before this method returns
         *     when the job has ended, was revoked or could not be started at all; otherwise later, when EDT
         *     reports the job done
         */
        void setParent(String extension, String base, long timeoutMs, SetParentCall call, Runnable ended);

        boolean isStarted(String extension);

        /**
         * Waits for the derived data of the extension, for at most {@code timeoutMs} whatever EDT does. Called
         * only with time left.
         *
         * @return true when it was computed in time
         */
        boolean awaitDerivedData(String extension, long timeoutMs);
    }

    // ------------------------------------------------------------------ core

    /** The state both phases decide on. */
    private record State(String runtimeBase, String declaredBase, boolean unchanged, List<String> warnings)
    {
        /** The base the extension has now: what EDT resolves, else what the manifest declares. */
        String previousBase()
        {
            return runtimeBase != null ? runtimeBase : declaredBase;
        }
    }

    /** Either a refusal (error JSON) or the state. */
    private record Checked(String refusal, State state)
    {
    }

    static String run(Request request, Platform platform)
    {
        boolean entered = false;
        try
        {
            String services = platform.servicesRefusal();
            if (services != null)
            {
                return refuse(services);
            }
            if (request.confirm())
            {
                if (!IN_FLIGHT.add(request.projectName()))
                {
                    return refuse("Another " + NAME + " call is changing '" + request.projectName() //$NON-NLS-1$ //$NON-NLS-2$
                        + "'; retry after it ends."); //$NON-NLS-1$
                }
                entered = true;
            }
            Checked checked = check(request, platform);
            if (checked.refusal() != null)
            {
                return checked.refusal();
            }
            State state = checked.state();
            if (state.unchanged())
            {
                return unchangedAnswer(request, state, platform);
            }
            if (!request.confirm())
            {
                return previewAnswer(request, state, platform);
            }
            return apply(request, state, platform);
        }
        catch (RuntimeException e)
        {
            Activator.logError("Error in " + NAME, e); //$NON-NLS-1$
            return ToolResult.error("Could not change the base project of '" + request.projectName() + "': " //$NON-NLS-1$ //$NON-NLS-2$
                + PlatformFailures.describe(e)).toJson();
        }
        finally
        {
            if (entered)
            {
                IN_FLIGHT.remove(request.projectName());
            }
        }
    }

    /** How many extensions have a confirmed call in flight; for tests of the registry's bound. */
    static int inFlightCount()
    {
        return IN_FLIGHT.size();
    }

    /** The refusal for a base project that does not exist (the generic "Project not found" does not say which). */
    static String baseNotFoundMessage(String base)
    {
        return "Base project '" + base + "' not found" + BASE_DISCOVERY_HINT; //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static String refuse(String message)
    {
        return ToolResult.error(message.endsWith(NOTHING_CHANGED.trim()) ? message : message + NOTHING_CHANGED)
            .toJson();
    }

    /** Refusals R2-R10: everything that can be decided before a change. */
    private static Checked check(Request request, Platform platform)
    {
        String extension = request.projectName();
        String base = request.baseProjectName();
        String refusal = platform.extensionRefusal(extension);
        if (refusal == null)
        {
            refusal = platform.baseRefusal(base);
        }
        if (refusal != null)
        {
            return new Checked(refuse(refusal), null);
        }
        BaseReading runtimeRead = platform.runtimeBase(extension);
        BaseReading declaredRead = platform.declaredBase(extension);
        if (!runtimeRead.known() || !declaredRead.known())
        {
            // Nothing is decided on a base that was not read: the snapshot a failure is later compared with
            // has to be what the project really had, and a failed reading is not "no base".
            return new Checked(refuse(unreadBaseRefusal(extension, declaredRead, runtimeRead)), null);
        }
        String runtime = runtimeRead.name();
        String declared = declaredRead.name();
        boolean runtimeIsNew = base.equals(runtime);
        boolean declaredIsNew = base.equals(declared);
        if (runtimeIsNew && declaredIsNew)
        {
            return new Checked(null, new State(runtime, declared, true, List.of()));
        }
        if ((runtime != null && !runtime.equals(declared)) || (declaredIsNew && !runtimeIsNew))
        {
            return new Checked(refuse("EDT has not applied the base named in DT-INF/PROJECT.PMF ('" //$NON-NLS-1$
                + (declared == null ? "none" : declared) + "'; EDT resolves '" //$NON-NLS-1$ //$NON-NLS-2$
                + (runtime == null ? "none" : runtime) + "'). Wait for list_projects to show '" + extension //$NON-NLS-1$ //$NON-NLS-2$
                + "' ready, or run clean_project on it."), null); //$NON-NLS-1$
        }
        List<String> warnings = new ArrayList<>();
        if (runtime == null && declared != null)
        {
            warnings.add("The current base project '" + declared + "' (from DT-INF/PROJECT.PMF) is not available in " //$NON-NLS-1$ //$NON-NLS-2$
                + "EDT (missing, closed or not loaded), so the extension was working without a base."); //$NON-NLS-1$
        }
        refusal = platform.notReadyRefusal(extension, base);
        if (refusal == null)
        {
            String previous = runtime != null ? runtime : declared;
            String job = platform.runningUpdateJob(involvedProjects(extension, base, previous));
            if (job != null)
            {
                refusal = runningJobRefusal(job, extension);
            }
        }
        if (refusal == null)
        {
            refusal = platform.unsavedRefusal(extension);
        }
        if (refusal != null)
        {
            return new Checked(refuse(refusal), null);
        }
        return new Checked(null, new State(runtime, declared, false, warnings));
    }

    private static String unreadBaseRefusal(String extension, BaseReading declared, BaseReading runtime)
    {
        return "The current base project of '" + extension + "' could not be read: DT-INF/PROJECT.PMF declares " //$NON-NLS-1$ //$NON-NLS-2$
            + quoted(declared) + ", EDT resolves " + quoted(runtime) + ". Retry when list_projects shows '" //$NON-NLS-1$ //$NON-NLS-2$
            + extension + "' ready."; //$NON-NLS-1$
    }

    /** A reading for a message: {@code 'Name'}, {@code 'none'}, or that it could not be read and why. */
    private static String quoted(BaseReading reading)
    {
        return reading.known() ? "'" + noneIfNull(reading.name()) + "'" //$NON-NLS-1$ //$NON-NLS-2$
            : "unreadable (" + reading.unavailable() + ")"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static String runningJobRefusal(String job, String extension)
    {
        return "update_database job '" + job + "' is running for '" + extension + "' or its base " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + "project; a base change restarts the extension under it. Wait for it (get_job_status) and retry."; //$NON-NLS-1$
    }

    /** The projects an update_database call may be keyed by: the extension, the new base and the old base. */
    private static Set<String> involvedProjects(String extension, String base, String previous)
    {
        Set<String> involved = new LinkedHashSet<>();
        involved.add(extension);
        involved.add(base);
        if (previous != null)
        {
            involved.add(previous);
        }
        return involved;
    }

    // -------------------------------------------------------------- answers

    private static String unchangedAnswer(Request request, State state, Platform platform)
    {
        ToolResult result = ToolResult.success().put(McpKeys.ACTION, "unchanged") //$NON-NLS-1$
            .put(McpKeys.PROJECT, request.projectName())
            .put("previousBase", request.baseProjectName()) //$NON-NLS-1$
            .put("baseProject", request.baseProjectName()) //$NON-NLS-1$
            .put("manifestBase", state.declaredBase()); //$NON-NLS-1$
        AdoptedView adopted = readAdopted(request, platform);
        putAdopted(result, adopted);
        AppsView apps = platform.applications(request.projectName(), true);
        Map<String, Object> applications = new LinkedHashMap<>();
        applications.put("before", appsJson(apps)); //$NON-NLS-1$
        applications.put("after", appsJson(apps)); //$NON-NLS-1$
        result.put("applications", applications); //$NON-NLS-1$
        List<String> warnings = adoptedWarnings(adopted, request, true);
        result.put("warnings", warnings); //$NON-NLS-1$
        result.put("next", nextSteps(request, adopted)); //$NON-NLS-1$
        result.put(McpKeys.MESSAGE, "'" + request.projectName() + "' already has '" + request.baseProjectName() //$NON-NLS-1$ //$NON-NLS-2$
            + "' as its base project (EDT and DT-INF/PROJECT.PMF agree); nothing was changed."); //$NON-NLS-1$
        return result.toJson();
    }

    private static String previewAnswer(Request request, State state, Platform platform)
    {
        String extension = request.projectName();
        String previous = state.previousBase();
        AdoptedView adopted = readAdopted(request, platform);
        AppsView before = platform.applications(extension, true);
        AppsView after = forecastApplications(extension, before, platform, request.baseProjectName());
        ToolResult result = ToolResult.success().put(McpKeys.ACTION, "preview") //$NON-NLS-1$
            .put("confirmationRequired", true) //$NON-NLS-1$
            .put(McpKeys.PROJECT, extension)
            .put("previousBase", previous) //$NON-NLS-1$
            .put("baseProject", request.baseProjectName()); //$NON-NLS-1$
        putAdopted(result, adopted);
        Map<String, Object> applications = new LinkedHashMap<>();
        applications.put("before", appsJson(before)); //$NON-NLS-1$
        applications.put("after", appsJson(after)); //$NON-NLS-1$
        result.put("applications", applications); //$NON-NLS-1$
        List<String> warnings = new ArrayList<>(state.warnings());
        warnings.addAll(adoptedWarnings(adopted, request, false));
        warnings.addAll(applicationWarnings(extension, before, after, false));
        result.put("warnings", warnings); //$NON-NLS-1$
        result.put("next", List.of("Call " + NAME + " again with the same arguments and confirm=true to apply.")); //$NON-NLS-1$ //$NON-NLS-2$
        result.put(McpKeys.MESSAGE, "PREVIEW: '" + extension + "' would change its base project from '" //$NON-NLS-1$ //$NON-NLS-2$
            + (previous == null ? "none" : previous) + "' to '" + request.baseProjectName() //$NON-NLS-1$ //$NON-NLS-2$
            + "'. EDT would rewrite DT-INF/PROJECT.PMF and restart the extension. Re-call with confirm=true to apply."); //$NON-NLS-1$
        return result.toJson();
    }

    /** The adopted-object report, or why it is not available; a failed report never fails the call. */
    private record AdoptedView(AdoptedBasePairs.Report report, String unavailable)
    {
    }

    private static AdoptedView readAdopted(Request request, Platform platform)
    {
        try
        {
            return new AdoptedView(platform.adoptedReport(request.projectName(), request.baseProjectName()), null);
        }
        catch (Exception e) // NOSONAR the report is best effort
        {
            Activator.logWarning(NAME + ": could not read the adopted objects of '" + request.projectName() //$NON-NLS-1$
                + "': " + e); //$NON-NLS-1$
            String reason = PlatformFailures.describe(e);
            return new AdoptedView(null, reason == null || reason.isBlank() ? e.getClass().getSimpleName() : reason);
        }
    }

    private static void putAdopted(ToolResult result, AdoptedView adopted)
    {
        Map<String, Object> json = new LinkedHashMap<>();
        if (adopted.report() == null)
        {
            json.put("unavailable", adopted.unavailable()); //$NON-NLS-1$
        }
        else
        {
            AdoptedBasePairs.Report report = adopted.report();
            json.put("total", report.total()); //$NON-NLS-1$
            json.put("linked", report.linked()); //$NON-NLS-1$
            json.put("matchedByName", report.matchedByName()); //$NON-NLS-1$
            json.put("uuidDiffers", report.uuidDiffers()); //$NON-NLS-1$
            json.put("missing", report.missing()); //$NON-NLS-1$
            List<Map<String, Object>> rows = new ArrayList<>();
            for (AdoptedBasePairs.Row row : report.rows())
            {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("fqn", row.fqn()); //$NON-NLS-1$
                item.put("pair", row.pair().label()); //$NON-NLS-1$
                rows.add(item);
            }
            json.put("rows", rows); //$NON-NLS-1$
            json.put("truncated", report.truncated()); //$NON-NLS-1$
            result.put("keepMappingByIds", report.keepMappingByIds()); //$NON-NLS-1$
        }
        result.put("adopted", json); //$NON-NLS-1$
    }

    private static Map<String, Object> appsJson(AppsView apps)
    {
        Map<String, Object> json = new LinkedHashMap<>();
        if (apps.unavailable() != null)
        {
            json.put("unavailable", apps.unavailable()); //$NON-NLS-1$
        }
        else
        {
            json.put("owner", apps.owner()); //$NON-NLS-1$
            json.put("ids", apps.ids()); //$NON-NLS-1$
        }
        return json;
    }

    /** A forecast: the extension's own applications when it has any, else those of the new base. */
    private static AppsView forecastApplications(String extension, AppsView before, Platform platform, String base)
    {
        if (before.unavailable() != null)
        {
            return before;
        }
        if (extension.equals(before.owner()) && !before.ids().isEmpty())
        {
            return before;
        }
        AppsView ofBase = platform.applications(base, false);
        if (ofBase.unavailable() != null)
        {
            return ofBase;
        }
        return ofBase.ids().isEmpty() ? new AppsView(extension, List.of(), null) : ofBase;
    }

    private static List<String> adoptedWarnings(AdoptedView adopted, Request request, boolean unchanged)
    {
        List<String> warnings = new ArrayList<>();
        if (adopted.report() == null)
        {
            return warnings;
        }
        AdoptedBasePairs.Report report = adopted.report();
        String base = request.baseProjectName();
        String extension = request.projectName();
        if (report.missing() > 0)
        {
            warnings.add(report.missing() + " adopted object(s) have no same-named object in '" + base //$NON-NLS-1$
                + "'. EDT keeps them as they are and reports md-ext-legacy-* errors for them (get_project_errors on '" //$NON-NLS-1$
                + extension + "'); delete them with delete_metadata, or add the counterpart to the base."); //$NON-NLS-1$
        }
        if (report.uuidDiffers() > 0)
        {
            String tail = report.keepMappingByIds()
                ? " The extension keeps the mapping by IDs, so the platform refuses to apply it while they differ: " //$NON-NLS-1$
                    + "modify_metadata {name:\"extendedConfigurationObject\", state:\"Checked\"} re-links an object " //$NON-NLS-1$
                    + "to the base object, state:\"None\" turns the link off, or set " //$NON-NLS-1$
                    + "keepMappingToExtendedConfigurationObjectsByIDs=false on the root." //$NON-NLS-1$
                : " Their link points at another UUID; modify_metadata {name:\"extendedConfigurationObject\", " //$NON-NLS-1$
                    + "state:\"Checked\"} re-links an object to the base object."; //$NON-NLS-1$
            warnings.add(report.uuidDiffers() + " adopted object(s) are linked to a UUID that differs from the " //$NON-NLS-1$
                + "same-named object of '" + base + "' (get_project_errors on '" + extension + "' shows " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "md-ext-legacy-check-extended-configuration-object)." + tail); //$NON-NLS-1$
        }
        return warnings;
    }

    private static List<String> applicationWarnings(String extension, AppsView before, AppsView after,
        boolean applied)
    {
        List<String> warnings = new ArrayList<>();
        if (before.unavailable() != null || after.unavailable() != null)
        {
            String reason = before.unavailable() != null ? before.unavailable() : after.unavailable();
            warnings.add("The applications could not be read (" + reason + "); call get_applications for '" //$NON-NLS-1$ //$NON-NLS-2$
                + extension + "' before update_database."); //$NON-NLS-1$
            return warnings;
        }
        String verb = applied ? "now targets" : "would target"; //$NON-NLS-1$ //$NON-NLS-2$
        if (!Objects.equals(before.owner(), after.owner()))
        {
            warnings.add("update_database for '" + extension + "' " + verb + " the applications of '" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + after.owner() + "' " + after.ids() + " (was '" + before.owner() + "': " + before.ids() //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "). Check get_applications before updating a database."); //$NON-NLS-1$
        }
        else if (extension.equals(after.owner()) && !after.ids().isEmpty())
        {
            warnings.add("'" + extension + "' keeps its own applications " + after.ids() //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "; this tool does not change them. Check which infobase they are bound to before " //$NON-NLS-1$
                + "update_database."); //$NON-NLS-1$
        }
        return warnings;
    }

    private static List<String> nextSteps(Request request, AdoptedView adopted)
    {
        List<String> next = new ArrayList<>();
        next.add("get_project_errors with projectName='" + request.projectName() //$NON-NLS-1$
            + "' to see how EDT validates the extension against the new base."); //$NON-NLS-1$
        AdoptedBasePairs.Report report = adopted.report();
        if (report != null && report.linked() + report.matchedByName() > 0)
        {
            next.add("get_metadata_details with controlledMismatches=true for the paired objects (linked or " //$NON-NLS-1$
                + "matched by name) to compare their properties with the new base."); //$NON-NLS-1$
        }
        return next;
    }

    // --------------------------------------------------------------- apply

    /** How one {@code setParent} call ended, by its evidence ({@link SetParentCall}). */
    private enum CallEnd
    {
        /** The manager was not called and never will be: nothing was changed. */
        NOT_ENTERED,
        /** The manager was called and has not returned: the change may still apply. */
        RUNNING,
        /** The manager raised: the base is unchanged only if a read-back proves it. */
        FAILED,
        /** The manager returned: the base was changed. */
        DONE
    }

    private static String apply(Request request, State state, Platform platform)
    {
        String extension = request.projectName();
        String base = request.baseProjectName();
        String previous = state.previousBase();
        AppsView before = platform.applications(extension, true);
        long deadline = System.nanoTime() + request.restartBudgetMs() * 1_000_000L;
        SetParentCall call = new SetParentCall();
        Set<String> bases = involvedProjects(extension, base, previous);
        bases.remove(extension);
        try (Restart restart = platform.prepareRestart(extension, bases))
        {
            if (restart == null)
            {
                return refuse("EDT project services are unavailable; retry once EDT has started."); //$NON-NLS-1$
            }
            // The reservation spans the check that nothing publishes, setParent, a compensation and the wait for
            // the restart: a publication admitted in between would run while the base changes.
            try (UpdateGate gate = platform.reserveUpdates(involvedProjects(extension, base, previous),
                NAME + " for '" + extension + "'")) //$NON-NLS-1$ //$NON-NLS-2$
            {
                String refusal = gateRefusal(gate, extension);
                if (refusal == null)
                {
                    refusal = baseMovedRefusal(state, extension, platform);
                }
                if (refusal != null)
                {
                    return refuse(refusal);
                }
                byte[] manifestBefore = platform.manifestBytes(extension);
                RestartWait wait = new RestartWait(restart, deadline, bases, gate,
                    new AtomicReference<>(Custody.WITH_THE_CALL));
                try
                {
                    switch (callSetParent(platform, extension, base, bases, gate, call))
                    {
                    case NOT_ENTERED:
                        return ToolResult.error("EDT did not start changing the base project of '" + extension //$NON-NLS-1$
                            + "': " + whyNotEntered(call) + ". Nothing was changed; retry.").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
                    case RUNNING:
                        wait.leftWithTheJob();
                        return unknownOutcome(extension, "EDT has not finished changing the base project of '" //$NON-NLS-1$
                            + extension + "' (" + call.waitOutcome() + ")"); //$NON-NLS-1$ //$NON-NLS-2$
                    case FAILED:
                        return compensate(call, extension, base, state, platform, wait);
                    case DONE:
                    default:
                        return afterChange(request, state, before, previous, wait, platform, manifestBefore);
                    }
                }
                finally
                {
                    // Driven by what is known, not by how the call ends: whatever is leaving here - an answer, an
                    // exception or an Error (EDT's manager can raise a LinkageError after it queued the restart)
                    // - a manager call that has ended and a restart nobody has answered for yet mean that EDT
                    // was asked for the change and this call will not wait for the restart any more. The projects
                    // are then given back only when that restart is over.
                    if (call.hasReturned() && wait.undecided())
                    {
                        keepUntilRestartIsOver(platform, extension, wait);
                    }
                }
            }
        }
        catch (RuntimeException e)
        {
            Activator.logError("Error in " + NAME, e); //$NON-NLS-1$
            String reason = PlatformFailures.describe(e);
            // Labelled by what is known about the call, not by where the exception came from. Revoking first
            // makes "not entered" final: a job that is still queued can no longer call the manager.
            if (call.revoke())
            {
                return refuse("Could not start the base project change of '" + extension + "': " + reason + "."); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            }
            if (!call.hasReturned())
            {
                return unknownOutcome(extension, "The base project change of '" + extension //$NON-NLS-1$
                    + "' failed unexpectedly while EDT was applying it: " + reason); //$NON-NLS-1$
            }
            if (call.failed())
            {
                return ToolResult.errorAfterMutation("EDT failed while changing the base project of '" + extension //$NON-NLS-1$
                    + "' to '" + base + "' (" + call.failure() + "), and reading the result back or restoring " //$NON-NLS-1$ //$NON-NLS-2$
                    + "the old base failed unexpectedly: " + reason + ". Treat the base project as changed: check " //$NON-NLS-1$ //$NON-NLS-2$
                    + "list_projects and DT-INF/PROJECT.PMF of '" + extension + "' before calling again.").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
            }
            return ToolResult.errorAfterMutation("The base project of '" + extension + "' was changed to '" //$NON-NLS-1$ //$NON-NLS-2$
                + base + "', but a later step failed unexpectedly: " + reason //$NON-NLS-1$
                + ". Check list_projects and get_project_errors for '" + extension //$NON-NLS-1$
                + "'; do not call " + NAME + " again until it is ready.").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    /**
     * Runs one {@code setParent} under one more hold of the gate and reads how far it got from {@code call}.
     *
     * <p>The job gives the hold back when it can change nothing any more. A call that was revoked before the
     * manager was entered never can, so its hold is given back here whatever the platform did. A job that ends
     * after this call has stopped waiting for it has, by then, asked EDT for a restart that nobody is waiting
     * for: its hold goes to {@link Platform#releaseAfterRestart} instead of being given back at once.
     */
    private static CallEnd callSetParent(Platform platform, String extension, String base, Collection<String> bases,
        UpdateGate gate, SetParentCall call)
    {
        Runnable release = gate.retain();
        AtomicBoolean detached = new AtomicBoolean();
        Runnable ended = () -> {
            if (detached.get())
            {
                handOver(platform, extension, bases, release);
            }
            else
            {
                release.run();
            }
        };
        boolean waited = false;
        try
        {
            platform.setParent(extension, base, SET_PARENT_TIMEOUT_MS, call, ended);
            waited = true;
        }
        finally
        {
            // Whatever was raised, an Error included (BoundedJob rethrows the Error of a job on this thread): the
            // hold of a job that never can enter the manager is given back, and one whose manager call is still
            // running goes to the restart wait when that job ends.
            if (!waited)
            {
                if (call.revoke())
                {
                    release.run();
                }
                else
                {
                    detached.set(!call.hasReturned());
                }
            }
        }
        if (call.revoke())
        {
            release.run();
            return CallEnd.NOT_ENTERED;
        }
        if (!call.hasReturned())
        {
            // The job keeps its hold until it ends, so nothing publishes under a late change. The flag is set
            // BEFORE the manager call is looked at once more: the job gives its hold back only after the manager
            // has returned, so a job that has not returned here will find the flag set when it does.
            detached.set(true);
            if (!call.hasReturned())
            {
                return CallEnd.RUNNING;
            }
        }
        return call.failed() ? CallEnd.FAILED : CallEnd.DONE;
    }

    /**
     * Hands a hold on the reservation to the wait for a restart nobody else waits for. A hold that cannot be
     * handed over is given back at once: it must not be lost, which would keep the projects until EDT restarts.
     */
    private static void handOver(Platform platform, String extension, Collection<String> bases, Runnable release)
    {
        boolean handed = false;
        try
        {
            platform.releaseAfterRestart(extension, bases, release);
            handed = true;
        }
        catch (RuntimeException e)
        {
            Activator.logWarning(NAME + ": could not wait for the restart of '" + extension + "': " + e); //$NON-NLS-1$ //$NON-NLS-2$
        }
        finally
        {
            // also for an Error, which goes on to the caller: the hold comes back first
            if (!handed)
            {
                release.run();
            }
        }
    }

    /** Why the manager was never called, for a message. */
    private static String whyNotEntered(SetParentCall call)
    {
        if (call.failure() != null)
        {
            return call.failure();
        }
        BoundedJob.Outcome wait = call.waitOutcome();
        if (wait == BoundedJob.Outcome.TIMED_OUT || wait == BoundedJob.Outcome.TIMED_OUT_BEFORE_START)
        {
            return "it did not start within " + SET_PARENT_TIMEOUT_MS / 1000 + " seconds (EDT is busy)"; //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (wait == BoundedJob.Outcome.INTERRUPTED)
        {
            return "the call was interrupted before it started"; //$NON-NLS-1$
        }
        return "EDT's job manager did not run it (it is suspended, or the job was cancelled)"; //$NON-NLS-1$
    }

    private static String unknownOutcome(String extension, String what)
    {
        return ToolResult.errorWithUnknownMutationOutcome(what + ". The change may still apply. Until EDT ends " //$NON-NLS-1$
            + "it, update_database, launches and other base changes of these projects are refused. Check " //$NON-NLS-1$
            + "list_projects and DT-INF/PROJECT.PMF of '" + extension + "' before calling again.").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** Why the reservation was not given, or null when the gate is held. */
    private static String gateRefusal(UpdateGate gate, String extension)
    {
        if (gate.runningJob() != null)
        {
            return runningJobRefusal(gate.runningJob(), extension);
        }
        if (gate.publishing() != null)
        {
            return "EDT is publishing for '" + extension + "' or its base project (" + gate.publishing() //$NON-NLS-1$ //$NON-NLS-2$
                + "); a base change restarts the extension under it. Retry after it ends."; //$NON-NLS-1$
        }
        if (gate.heldBy() != null)
        {
            return "Another base change (" + gate.heldBy() + ") is in progress for '" + extension //$NON-NLS-1$ //$NON-NLS-2$
                + "' or its base project; retry after it ends. A change that timed out keeps the projects " //$NON-NLS-1$
                + "until EDT ends it; restart EDT if it never does."; //$NON-NLS-1$
        }
        return null;
    }

    /**
     * The checks read the current base before the reservation, and the reservation was taken for that base. An
     * earlier change of the same extension that timed out can have ended in between and moved it. Under the
     * reservation no other change can run, so one more reading settles it: refused when the base is no longer
     * what the checks saw, because the reservation would then not cover the base the extension really has.
     */
    private static String baseMovedRefusal(State state, String extension, Platform platform)
    {
        BaseReading runtimeNow = platform.runtimeBase(extension);
        BaseReading declaredNow = platform.declaredBase(extension);
        if (runtimeNow.is(state.runtimeBase()) && declaredNow.is(state.declaredBase()))
        {
            return null;
        }
        if (!runtimeNow.known() || !declaredNow.known())
        {
            return unreadBaseRefusal(extension, declaredNow, runtimeNow);
        }
        return "The base project of '" + extension + "' changed while this call was being prepared: " //$NON-NLS-1$ //$NON-NLS-2$
            + "DT-INF/PROJECT.PMF declares " + quoted(declaredNow) + ", EDT resolves " + quoted(runtimeNow) //$NON-NLS-1$ //$NON-NLS-2$
            + ". Preview again, then retry."; //$NON-NLS-1$
    }

    /**
     * The manager raised: a plain error when the manifest and the runtime base were both read back and both are
     * what they were; otherwise the old base is restored and every answer is a committed one.
     *
     * <p>A committed answer is given only after the restart the two calls may have asked for is over (or the
     * restart budget is spent): the reservation ends with this call, and a publication admitted in the two
     * seconds before EDT starts that restart would run under it. The one exception is a restoring call whose
     * manager has not returned - its job keeps the reservation, and gives it back after its own restart.
     */
    private static String compensate(SetParentCall call, String extension, String base, State state,
        Platform platform, RestartWait wait)
    {
        BaseReading runtimeNow = platform.runtimeBase(extension);
        BaseReading declaredNow = platform.declaredBase(extension);
        // A reading that failed is not "none": it cannot show that the base is what it was.
        if (runtimeNow.is(state.runtimeBase()) && declaredNow.is(state.declaredBase()))
        {
            if (wait.restart().restartPending())
            {
                // The manager was entered: a restart seen ahead now is waited out before a publication is let in.
                keepUntilRestartIsOver(platform, extension, wait);
            }
            else
            {
                wait.nothingAhead();
            }
            return ToolResult.error("EDT could not change the base project of '" + extension + "' to '" + base //$NON-NLS-1$ //$NON-NLS-2$
                + "': " + call.failure() + ". The base project is unchanged.").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
        }
        String old = state.previousBase();
        String failed = "EDT failed while changing the base project of '" + extension + "' to '" + base + "' (" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + call.failure() + ")"; //$NON-NLS-1$
        String left = runtimeNow.known() && declaredNow.known() ? " and left it half-changed" //$NON-NLS-1$
            : " and what it left could not be read back"; //$NON-NLS-1$
        String advice = " Close and reopen '" + extension + "' in EDT, then check DT-INF/PROJECT.PMF."; //$NON-NLS-1$ //$NON-NLS-2$
        if (old == null || platform.baseRefusal(old) != null)
        {
            return committedAfterRestart(failed + left + ": DT-INF/PROJECT.PMF declares " //$NON-NLS-1$
                + quoted(declaredNow) + ", EDT resolves " + quoted(runtimeNow) //$NON-NLS-1$
                + "; the old base is not available to restore." + advice, extension, platform, wait); //$NON-NLS-1$
        }
        SetParentCall back = new SetParentCall();
        switch (callSetParent(platform, extension, old, wait.bases(), wait.gate(), back))
        {
        case DONE:
            // A returned call is not proof: it can be a no-op on one representation. Read both back.
            BaseReading runtimeBack = platform.runtimeBase(extension);
            BaseReading declaredBack = platform.declaredBase(extension);
            if (!runtimeBack.is(old) || !declaredBack.is(old))
            {
                return committedAfterRestart(failed + " and restoring '" + old //$NON-NLS-1$
                    + "' could not be verified: DT-INF/PROJECT.PMF declares " + quoted(declaredBack) //$NON-NLS-1$
                    + ", EDT resolves " + quoted(runtimeBack) + "." + advice, extension, platform, wait); //$NON-NLS-1$ //$NON-NLS-2$
            }
            return committedAfterRestart(failed + "; the base was restored to '" + old //$NON-NLS-1$
                + "'. Check '" + extension + "' with list_projects and get_project_errors.", extension, //$NON-NLS-1$ //$NON-NLS-2$
                platform, wait);
        case FAILED:
            return committedAfterRestart(failed + " and restoring '" + old + "' failed as well (" //$NON-NLS-1$ //$NON-NLS-2$
                + back.failure() + ")." + advice, extension, platform, wait); //$NON-NLS-1$
        case NOT_ENTERED:
            return committedAfterRestart(failed + left + "; restoring '" + old //$NON-NLS-1$
                + "' did not start (" + whyNotEntered(back) + ")." + advice, extension, platform, wait); //$NON-NLS-1$ //$NON-NLS-2$
        case RUNNING:
        default:
            // The restoring job keeps its hold on the reservation until it ends, like the change itself would.
            wait.leftWithTheJob();
            return ToolResult.errorAfterMutation(failed + left + "; restoring '" + old //$NON-NLS-1$
                + "' has not ended (" + back.waitOutcome() + ") and may still apply. Do not call " //$NON-NLS-1$
                + NAME + " again until list_projects shows '" + extension + "' ready; then check " //$NON-NLS-1$ //$NON-NLS-2$
                + "DT-INF/PROJECT.PMF.").toJson(); //$NON-NLS-1$
        }
    }

    /**
     * A committed answer of the compensation, given once nothing is about to restart the extension any more and
     * its context is started - under the reservation, within what is left of the restart budget.
     */
    private static String committedAfterRestart(String message, String extension, Platform platform,
        RestartWait wait)
    {
        Settled settled = settle(wait.restart(), extension, wait.deadline(), platform, false, true);
        // A restart still ahead - out of time, or one more request behind a restart that failed - keeps the
        // projects until it is over, whatever is answered.
        keepUnlessOver(settled, platform, extension, wait);
        String restart;
        if (wait.restart().hasFailed())
        {
            restart = " EDT's restart of the project failed as well (" + wait.restart().failure() //$NON-NLS-1$
                + "); run clean_project on '" + extension + "'."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        else if (settled.quiet() && settled.started())
        {
            restart = ""; //$NON-NLS-1$
        }
        else
        {
            restart = " EDT is still restarting '" + extension + "': wait until list_projects shows it ready."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        return ToolResult.errorAfterMutation(message + restart).toJson();
    }

    /** Who answers for the restart a {@code setParent} may have asked EDT for, once the manager call has ended. */
    private enum Custody
    {
        /** Nobody yet: the call has not seen the restart over and has not handed its reservation over. */
        WITH_THE_CALL,
        /** A {@code setParent} job that has not ended: it keeps its own hold and hands it over when it ends. */
        WITH_THE_JOB,
        /** The background wait: one hold of the reservation was handed to it. */
        HANDED_OVER,
        /** Nobody needs to: the restart was seen over, or none was seen ahead of a call that changed nothing. */
        OVER
    }

    /**
     * What the waits after a {@code setParent} share: the watch, one deadline, the reservation they run under and
     * who answers for the restart. A call that leaves while it is still {@link #undecided()} after its manager
     * call ended hands the reservation over - {@code apply} does that in a {@code finally}, so no way out of the
     * call (an answer, an exception, an Error) can skip it.
     */
    private record RestartWait(Restart restart, long deadline, Collection<String> bases, UpdateGate gate,
        AtomicReference<Custody> custody)
    {
        boolean undecided()
        {
            return custody.get() == Custody.WITH_THE_CALL;
        }

        /** A job that has not ended keeps the projects; a hand-over that already happened stays one. */
        void leftWithTheJob()
        {
            custody.compareAndSet(Custody.WITH_THE_CALL, Custody.WITH_THE_JOB);
        }

        void nothingAhead()
        {
            custody.compareAndSet(Custody.WITH_THE_CALL, Custody.OVER);
        }

        /** @return true for the one caller that has to hand the reservation over */
        boolean handOverOnce()
        {
            return custody.getAndSet(Custody.HANDED_OVER) != Custody.HANDED_OVER;
        }
    }

    /**
     * Keeps the projects reserved beyond this call, until the restart that is still ahead is over: one more hold
     * of the gate goes to the background wait. The only way a call's reservation outlives it without a running
     * {@code setParent} job, used by every exit - the answer the call gives does not matter - and at most once
     * per call.
     */
    private static void keepUntilRestartIsOver(Platform platform, String extension, RestartWait wait)
    {
        if (wait.handOverOnce())
        {
            handOver(platform, extension, wait.bases(), wait.gate().retain());
        }
    }

    /**
     * {@link #keepUntilRestartIsOver} unless the restart was seen over: nothing about to restart the extension
     * for the quiet period and its context started. A restart job that failed does not make it over - EDT can
     * hold another request for the same projects in its queue.
     */
    private static void keepUnlessOver(Settled settled, Platform platform, String extension, RestartWait wait)
    {
        if (settled.quiet() && settled.started())
        {
            wait.nothingAhead();
        }
        else
        {
            keepUntilRestartIsOver(platform, extension, wait);
        }
    }

    /** What {@link #settle} saw, all of it in one generation of the extension's context. */
    private record Settled(boolean quiet, boolean started, boolean derived)
    {
    }

    /**
     * Waits, under one deadline, until nothing is about to restart the extension, its context is started and
     * (when asked for) its derived data is computed - and until all of that was seen in ONE generation of the
     * context.
     *
     * <p>The three are looked at one after another, and the last can take minutes: a restart that begins while
     * the derived data is awaited makes "nothing pending" and "started" stale, and EDT answers a derived-data
     * wait "done" for a context that is going away. So each pass notes the count of lifecycle events first and
     * is believed only if, at its end, the count is the same and nothing is pending again; otherwise the pass is
     * repeated while time is left. A pass that saw the context move reports nothing as seen. A pass is repeated
     * only after a quiet wait that succeeded - one that ran out of time, or was interrupted, ends the waiting -
     * so the loop cannot spin.
     *
     * <p>No wait is entered without time left. EDT in particular reads a derived-data timeout that is not
     * positive as "no limit".
     *
     * @param endAtFailure whether a restart job that failed ends the waiting when something is pending again: a
     *     call does (it answers the failure, and keeps the projects for what is pending); the background wait
     *     does not - it has nothing to answer, only the restarts to wait out
     */
    private static Settled settle(Restart restart, String extension, long deadline, Platform platform,
        boolean withDerivedData, boolean endAtFailure)
    {
        while (true)
        {
            long generation = restart.lifecycleEvents();
            boolean quiet = restart.awaitRestartJobs(remainingMs(deadline));
            boolean started = platform.isStarted(extension);
            boolean derived = false;
            if (quiet && started && withDerivedData)
            {
                long left = remainingMs(deadline);
                derived = left > 0 && platform.awaitDerivedData(extension, left);
            }
            boolean sameGeneration = restart.lifecycleEvents() == generation && !restart.restartPending();
            if (sameGeneration)
            {
                return new Settled(quiet, started, derived);
            }
            if (!quiet || endAtFailure && restart.hasFailed() || remainingMs(deadline) <= 0)
            {
                return new Settled(false, false, false);
            }
        }
    }

    private static String noneIfNull(String name)
    {
        return name == null ? "none" : name; //$NON-NLS-1$
    }

    private static long remainingMs(long deadlineNanos)
    {
        return Math.max(0L, (deadlineNanos - System.nanoTime()) / 1_000_000L);
    }

    private static String afterChange(Request request, State state, AppsView before, String previous,
        RestartWait wait, Platform platform, byte[] manifestBefore)
    {
        String extension = request.projectName();
        String base = request.baseProjectName();
        Restart restart = wait.restart();
        boolean restarted = restart.awaitRestart(remainingMs(wait.deadline()));
        // A manifest delta can ask for one more restart; everything that follows is waited for within the same
        // allowance and has to hold for one generation of the context.
        Settled seen = settle(restart, extension, wait.deadline(), platform, true, true);
        boolean jobsDone = seen.quiet();
        boolean started = seen.started();
        boolean derived = seen.derived();
        // A restart still ahead - out of time, or one more request behind a restart that failed - keeps the
        // projects until it is over, whatever is answered below.
        keepUnlessOver(seen, platform, extension, wait);
        if (restart.hasFailed())
        {
            return ToolResult.errorAfterMutation("The base project of '" + extension + "' was changed to '" + base //$NON-NLS-1$ //$NON-NLS-2$
                + "', but EDT's restart of the project failed: " + restart.failure() + ". Run clean_project on '" //$NON-NLS-1$ //$NON-NLS-2$
                + extension + "' and check list_projects.").toJson(); //$NON-NLS-1$
        }
        BaseReading declared = platform.declaredBase(extension);
        boolean settled = restarted && jobsDone && started && derived;
        if (!declared.is(base))
        {
            return readBackError(extension, base, declared, platform.runtimeBase(extension));
        }
        BaseReading runtime = platform.runtimeBase(extension);
        // Nothing is restarting any more (no restart job, context started) yet EDT still resolves another base:
        // no restart is left to apply the manifest, so this is a disagreement, not a pending restart.
        boolean idle = jobsDone && started;
        if ((settled || idle) && !runtime.is(base))
        {
            return readBackError(extension, base, declared, runtime);
        }
        ToolResult result = ToolResult.success().put(McpKeys.ACTION, "changed") //$NON-NLS-1$
            .put(McpKeys.PROJECT, extension)
            .put("previousBase", previous) //$NON-NLS-1$
            .put("baseProject", base) //$NON-NLS-1$
            .put("manifestBase", declared.name()) //$NON-NLS-1$
            .put("restart", settled ? "completed" : PENDING); //$NON-NLS-1$ //$NON-NLS-2$
        List<String> warnings = new ArrayList<>(state.warnings());
        if (settled)
        {
            AdoptedView adopted = readAdopted(request, platform);
            putAdopted(result, adopted);
            AppsView after = platform.applications(extension, true);
            Map<String, Object> applications = new LinkedHashMap<>();
            applications.put("before", appsJson(before)); //$NON-NLS-1$
            applications.put("after", appsJson(after)); //$NON-NLS-1$
            result.put("applications", applications); //$NON-NLS-1$
            warnings.addAll(adoptedWarnings(adopted, request, false));
            warnings.addAll(applicationWarnings(extension, before, after, true));
            result.put("next", nextSteps(request, adopted)); //$NON-NLS-1$
            result.put(McpKeys.MESSAGE, "The base project of '" + extension + "' is now '" + base + "'."); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        else
        {
            result.put("adopted", Map.of("unavailable", "the extension is still restarting")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            result.put("applications", Map.of("before", appsJson(before))); //$NON-NLS-1$ //$NON-NLS-2$
            result.put("next", List.of("list_projects until '" + extension + "' is ready, then get_project_errors " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "for it. Do not call " + NAME + " again.")); //$NON-NLS-1$ //$NON-NLS-2$
            result.put(McpKeys.MESSAGE, "The base project of '" + extension + "' is changed to '" + base //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "' but EDT is still restarting it: do not call again; wait until list_projects shows '" //$NON-NLS-1$
                + extension + "' ready."); //$NON-NLS-1$
        }
        byte[] manifestAfter = platform.manifestBytes(extension);
        // Only a real difference is worth a warning: moving back to the original base leaves the file as it was.
        if (manifestBefore == null || manifestAfter == null)
        {
            warnings.add("Could not verify whether DT-INF/PROJECT.PMF of '" + extension + "' changed on disk (it " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "could not be read); check the extension's version-control status."); //$NON-NLS-1$
        }
        else if (!Arrays.equals(manifestBefore, manifestAfter))
        {
            warnings.add("DT-INF/PROJECT.PMF of '" + extension + "' changed on disk; commit or revert it with the " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "extension."); //$NON-NLS-1$
        }
        result.put("warnings", warnings); //$NON-NLS-1$
        return result.toJson();
    }

    private static String readBackError(String extension, String base, BaseReading declared, BaseReading runtime)
    {
        return ToolResult.errorAfterMutation("EDT did not settle on the requested base project for '" + extension //$NON-NLS-1$
            + "': requested '" + base + "', DT-INF/PROJECT.PMF declares " + quoted(declared) //$NON-NLS-1$ //$NON-NLS-2$
            + ", EDT resolves " + quoted(runtime) + ". Check list_projects and " //$NON-NLS-1$ //$NON-NLS-2$
            + "get_project_errors; call " + NAME + " again to retry or to restore the old base.").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Runs one {@code setParent} in a bounded job: records in {@code call} how far it got, and gives
     * {@code ended} back only when the job can change nothing any more.
     *
     * <p>The job first prepares (resolves the projects and the manager) and only then enters the manager, with
     * {@link SetParentCall#enter()} immediately before the call and {@link SetParentCall#returned} immediately
     * after it. A failure of the preparation, of the scheduling, or a wait that ends before the manager was
     * entered therefore leaves the call "not entered" - and {@link SetParentCall#revoke()} makes that final, so
     * a job a suspended job manager still holds does nothing when it runs at last.
     *
     * <p>{@code ended} runs before this method returns when the job has ended
     * ({@link BoundedJob.Outcome#COMPLETED}, or an exception out of the bounded run, raised only for a job that
     * ended or was never scheduled) or was revoked. Otherwise the manager is running: {@code ended} waits for
     * the job's terminal notification, with no time cap (see the class comment for why).
     *
     * @param scheduler what hands the job to the job manager; a test holds the job back with it
     */
    static void runSetParentJob(String jobName, long timeoutMs, SetParentPreparation preparation, SetParentCall call,
        Runnable ended, BoundedJob.IJobScheduler scheduler)
    {
        BoundedJob.DeferredCleanup hold = BoundedJob.DeferredCleanup.untilJobFinished(ended);
        BoundedJob.Result result = null;
        try
        {
            result = BoundedJob.run(jobName, timeoutMs, monitor -> enterManager(preparation, call, monitor),
                hold::jobFinished, scheduler);
            call.waited(result.getOutcome());
        }
        catch (RuntimeException e)
        {
            // The job was not handed to the scheduler: it has not run and it will not.
            call.notReached(e);
        }
        finally
        {
            // Over when the job has ended, or when the manager can no longer be entered. An exception out of the
            // bounded run proves neither by itself, so it is the evidence that decides here too.
            hold.afterBoundedWait(result != null && BoundedJob.provablyEnded(result) || call.revoke());
        }
    }

    /** The body of the job: the preparation, then the manager call with its evidence right around it. */
    private static void enterManager(SetParentPreparation preparation, SetParentCall call,
        IProgressMonitor monitor)
    {
        if (call.isRevoked())
        {
            // Given up before the job ran (it was held back, or caught by the deadline in the queue).
            return;
        }
        ManagerCall manager;
        try
        {
            manager = preparation.prepare();
        }
        catch (Exception e) // NOSONAR whatever the preparation raises, the manager was not called
        {
            call.notReached(e);
            return;
        }
        if (!call.enter())
        {
            return;
        }
        try
        {
            manager.invoke(monitor);
            call.returned(null);
        }
        catch (Exception e) // NOSONAR the failure of the manager call is the outcome of the call
        {
            call.returned(e);
        }
        catch (Error e)
        {
            // Not a reportable outcome (BoundedJob rethrows it on the calling thread), but the call has ended.
            call.returned(e);
            throw e;
        }
    }

    /**
     * Gives {@code release} back once nothing is about to restart the extension any more and its context is
     * started, or {@code budgetMs} has passed - in a background job, because the caller must not block (it is
     * the notification that a {@code setParent} job has ended, or a call that is out of time).
     *
     * <p>The watch is a new one: the restart request is already in EDT's queue when a {@code setParent} has
     * returned, and the queue is what the watch asks first. A restart job that fails does not end the waiting:
     * EDT can hold one more request for the same projects.
     *
     * <p>The budget is counted from this call, not from the start of the job, and it is enforced by a timer of
     * its own ({@link BoundedJob.DeferredCleanup}): a job that EDT's job manager accepts and does not run (it is
     * suspended) would otherwise keep the projects for good. The job, its terminal notification, a scheduler
     * that refuses it and the timer all end in the same release, which runs exactly once.
     *
     * @param scheduler what hands the job to the job manager
     */
    static void releaseAfterRestart(Platform platform, String extension, Collection<String> bases, long budgetMs,
        Runnable release, BoundedJob.IJobScheduler scheduler)
    {
        long deadline = System.nanoTime() + budgetMs * 1_000_000L;
        BoundedJob.DeferredCleanup hold =
            new BoundedJob.DeferredCleanup(release, budgetMs, NAME + ": restart wait deadline"); //$NON-NLS-1$
        // Starts the timer before the job is handed over: from here on the hold comes back at the deadline at
        // the latest, whatever happens to the job.
        hold.afterBoundedWait(false);
        boolean scheduled = false;
        try
        {
            scheduleRestartWait(platform, extension, bases, deadline, hold, scheduler);
            scheduled = true;
        }
        catch (RuntimeException e)
        {
            Activator.logWarning(NAME + ": could not schedule the wait for the restart of '" + extension //$NON-NLS-1$
                + "': " + e); //$NON-NLS-1$
        }
        finally
        {
            // Whatever kept the job from the scheduler, an Error included: nothing waits, the hold comes back.
            if (!scheduled)
            {
                hold.jobFinished();
            }
        }
    }

    /** The job of {@link #releaseAfterRestart}: waits the restart out and ends in {@code hold}. */
    private static void scheduleRestartWait(Platform platform, String extension, Collection<String> bases,
        long deadline, BoundedJob.DeferredCleanup hold, BoundedJob.IJobScheduler scheduler)
    {
        Job drain = new Job(NAME + ": wait for the restart of " + extension) //$NON-NLS-1$
        {
            private final Object ending = new Object();
            private boolean over;

            @Override
            protected IStatus run(IProgressMonitor monitor)
            {
                try
                {
                    // A job that ran only after its deadline has nothing left to wait for.
                    if (remainingMs(deadline) > 0)
                    {
                        awaitRestartIsOver(platform, extension, bases, deadline);
                    }
                }
                catch (RuntimeException e)
                {
                    Activator.logWarning(NAME + ": could not wait for the restart of '" + extension + "': " + e); //$NON-NLS-1$ //$NON-NLS-2$
                }
                finally
                {
                    hold.jobFinished();
                    synchronized (ending)
                    {
                        // an interrupt of canceling() must not stay with the worker for its next job, and none
                        // may come after this
                        over = true;
                        Thread.interrupted();
                    }
                }
                return Status.OK_STATUS;
            }

            @Override
            protected void canceling()
            {
                // The waits poll with sleeps and end on an interrupt: a cancelled job (EDT is shutting down)
                // gives the hold back at once instead of sitting out the budget.
                synchronized (ending)
                {
                    Thread worker = getThread();
                    if (worker != null && !over)
                    {
                        worker.interrupt();
                    }
                }
            }
        };
        drain.setSystem(true);
        drain.addJobChangeListener(new JobChangeAdapter()
        {
            @Override
            public void done(IJobChangeEvent event)
            {
                hold.jobFinished();
            }
        });
        scheduler.schedule(drain);
    }

    private static void awaitRestartIsOver(Platform platform, String extension, Collection<String> bases,
        long deadline)
    {
        try (Restart restart = platform.prepareRestart(extension, bases))
        {
            if (restart != null)
            {
                settle(restart, extension, deadline, platform, false, false);
            }
        }
    }

    /** The gate of a reservation: a hold that releases it, or the reasons it was refused with. */
    static UpdateGate gateOf(ApplicationUpdateJobs.Reservation reservation)
    {
        return reservation.acquired() ? UpdateGate.held(reservation::close)
            : UpdateGate.refused(reservation.runningJobId(), reservation.publishing(), reservation.heldBy());
    }

    // ----------------------------------------------------------- production

    /** The EDT-backed platform. */
    static final class EdtPlatform implements Platform
    {
        @Override
        public String servicesRefusal()
        {
            Activator activator = Activator.getDefault();
            if (activator == null || activator.getExtensionProjectManager() == null
                || activator.getV8ProjectManager() == null || activator.getDtProjectManager() == null
                || activator.getWorkspaceOrchestrator() == null || activator.getServicesOrchestrator() == null
                || activator.getDtProjectLifecycleBootstrap() == null)
            {
                return "EDT project services are unavailable; retry once EDT has started."; //$NON-NLS-1$
            }
            return null;
        }

        @Override
        public String extensionRefusal(String project)
        {
            ProjectContext context = ProjectContext.of(project);
            if (!context.exists())
            {
                return ProjectContext.notFoundMessage(project);
            }
            if (!context.isOpen())
            {
                return "Project '" + project + "' is closed. Open it in EDT first."; //$NON-NLS-1$ //$NON-NLS-2$
            }
            IProject handle = context.project();
            if (ExtensionOriginUtils.isClassificationUnknown(handle))
            {
                return "Cannot classify '" + project + "' (EDT may still be loading it). Retry when list_projects " //$NON-NLS-1$ //$NON-NLS-2$
                    + "shows it ready."; //$NON-NLS-1$
            }
            if (ExtensionOriginUtils.isExternalObjectsProject(handle))
            {
                return "'" + project + "' is an external-objects project; this tool changes the base of extension " //$NON-NLS-1$ //$NON-NLS-2$
                    + "projects only."; //$NON-NLS-1$
            }
            IV8Project v8 = ExtensionOriginUtils.resolveV8Project(handle);
            if (v8 instanceof IExtensionProject)
            {
                return null;
            }
            if (v8 == null)
            {
                return "EDT has not loaded '" + project + "' yet; retry when list_projects shows it ready."; //$NON-NLS-1$ //$NON-NLS-2$
            }
            return "'" + project + "' is a configuration project; only an extension has a base project. Pass the " //$NON-NLS-1$ //$NON-NLS-2$
                + "extension (list_projects)."; //$NON-NLS-1$
        }

        @Override
        public String baseRefusal(String base)
        {
            if (WorkspacePaths.projectNameProblem(base) != null || !ProjectContext.of(base).exists())
            {
                return baseNotFoundMessage(base);
            }
            AtomicReference<IProject> resolved = new AtomicReference<>();
            String refusal = ProjectImportValidation.validateConfigurationBase(base, "extension", resolved); //$NON-NLS-1$
            if (refusal != null)
            {
                return refusal;
            }
            if (!(ExtensionOriginUtils.resolveV8Project(resolved.get()) instanceof IConfigurationProject))
            {
                return "Base project '" + base + "' is not loaded yet; retry when list_projects shows it ready."; //$NON-NLS-1$ //$NON-NLS-2$
            }
            return null;
        }

        @Override
        public BaseReading runtimeBase(String extension)
        {
            try
            {
                IV8Project v8 = ExtensionOriginUtils.resolveV8Project(ProjectContext.of(extension).project());
                if (!(v8 instanceof IDependentProject))
                {
                    // Not loaded (it is restarting), or not what was checked: EDT was not asked about a base.
                    return BaseReading.unavailable(v8 == null ? "EDT has not loaded the project" //$NON-NLS-1$
                        : "EDT does not see the project as an extension"); //$NON-NLS-1$
                }
                IProject parent = ((IDependentProject)v8).getParentProject();
                return BaseReading.of(parent == null ? null : parent.getName());
            }
            catch (RuntimeException e)
            {
                return BaseReading.unavailable(PlatformFailures.describe(e));
            }
        }

        @Override
        public BaseReading declaredBase(String extension)
        {
            ExtensionOriginUtils.DeclaredBase read;
            try
            {
                // By EDT's own rules of a valid manifest: what EDT loaded must not be "unreadable" here.
                read = ExtensionOriginUtils.readDeclaredBaseAsEdt(ProjectContext.of(extension).project());
            }
            catch (RuntimeException e)
            {
                return BaseReading.unavailable(PlatformFailures.describe(e));
            }
            switch (read.state())
            {
            case DECLARED:
                return BaseReading.of(read.name());
            case NONE:
                return BaseReading.of(null);
            case UNREADABLE:
            default:
                return BaseReading.unavailable("the manifest is missing, malformed or being rewritten"); //$NON-NLS-1$
            }
        }

        @Override
        public byte[] manifestBytes(String extension)
        {
            try
            {
                IFile file = ProjectContext.of(extension).project().getFile(MANIFEST_PATH);
                java.nio.file.Path location = file.getLocation() == null ? null : file.getLocation().toFile().toPath();
                return location == null || !Files.isRegularFile(location) ? null : Files.readAllBytes(location);
            }
            catch (IOException | RuntimeException e)
            {
                return null;
            }
        }

        @Override
        public String notReadyRefusal(String extension, String base)
        {
            return ApplicationSupport.notReadyRefusal(extension, base, ProjectStateChecker::strictWriteErrorOrNull);
        }

        @Override
        public String runningUpdateJob(Collection<String> projects)
        {
            return ApplicationUpdateJobs.shared().runningJobIdForAnyProject(projects);
        }

        @Override
        public UpdateGate reserveUpdates(Collection<String> projects, String holder)
        {
            return gateOf(ApplicationUpdateJobs.shared().reserve(projects, holder));
        }

        @Override
        public String unsavedRefusal(String extension)
        {
            if (HostKind.current() != HostKind.WINDOWED)
            {
                return null;
            }
            String unverified = "Could not verify unsaved editor changes in '" + extension //$NON-NLS-1$
                + "'. Retry once the project finishes loading; if it keeps failing, check get_server_status."; //$NON-NLS-1$
            try
            {
                UnsavedModelContexts.Result inspected = UnsavedModelContexts.inspect(
                    List.of(ProjectContext.of(extension).project()), project -> {
                        BmModelResolver.Resolution resolution = BmModelResolver.resolve(project);
                        return resolution.isAvailable() ? resolution.getModel() : null;
                    });
                if (!inspected.isVerified())
                {
                    return unverified;
                }
                if (!inspected.dirtyProjects().isEmpty())
                {
                    return "Open EDT editors have unsaved changes in '" + extension + "'; the restart after a base " //$NON-NLS-1$ //$NON-NLS-2$
                        + "change would discard them. Save or discard them, then retry."; //$NON-NLS-1$
                }
                return null;
            }
            catch (RuntimeException e)
            {
                return unverified;
            }
        }

        @Override
        public AdoptedBasePairs.Report adoptedReport(String extension, String base)
        {
            BmModelResolver.Resolution extensionModel = BmModelResolver.resolve(ProjectContext.of(extension).project());
            if (!extensionModel.isAvailable())
            {
                throw new IllegalStateException("the model of '" + extension + "' is not available"); //$NON-NLS-1$ //$NON-NLS-2$
            }
            BmModelResolver.Resolution baseModel = BmModelResolver.resolve(ProjectContext.of(base).project());
            if (!baseModel.isAvailable())
            {
                throw new IllegalStateException("the model of '" + base + "' is not available"); //$NON-NLS-1$ //$NON-NLS-2$
            }
            return AdoptedBasePairs.report(extensionModel.getModel(), baseModel.getModel());
        }

        @Override
        public AppsView applications(String project, boolean inheriting)
        {
            try
            {
                var manager = Activator.getDefault().getApplicationManager();
                if (manager == null)
                {
                    return AppsView.unavailable("the application service is not available"); //$NON-NLS-1$
                }
                IProject handle = ProjectContext.of(project).project();
                if (inheriting)
                {
                    ApplicationSupport.InheritedApplications found = ApplicationSupport.listApplicationsInheriting(
                        manager, handle, APPLICATIONS_TIMEOUT_MS, ApplicationSupport.EDT_DEPENDENT_PROJECTS);
                    if (!found.concluded())
                    {
                        return AppsView.unavailable(found.deadlineFailure());
                    }
                    String owner = found.inheritedFromProject() != null ? found.inheritedFromProject() : project;
                    return new AppsView(owner, ids(found.applications()), null);
                }
                var own = ApplicationSupport.getApplicationsBounded(manager, handle, APPLICATIONS_TIMEOUT_MS);
                if (!own.concluded())
                {
                    return AppsView.unavailable(own.deadlineFailure());
                }
                return new AppsView(project, ids(own.valueOrRethrow()), null);
            }
            catch (RuntimeException e)
            {
                return AppsView.unavailable(PlatformFailures.describe(e));
            }
        }

        private static List<String> ids(List<IApplication> applications)
        {
            List<String> ids = new ArrayList<>();
            if (applications != null)
            {
                for (IApplication application : applications)
                {
                    ids.add(application.getId());
                }
            }
            return ids;
        }

        @Override
        public Restart prepareRestart(String extension, Collection<String> bases)
        {
            ProjectRestartBarrier barrier =
                ProjectRestartBarrier.prepare(ProjectContext.of(extension).project(), bases);
            if (barrier == null)
            {
                return null;
            }
            return new Restart()
            {
                @Override
                public boolean awaitRestart(long timeoutMs)
                {
                    return barrier.awaitRestart(timeoutMs);
                }

                @Override
                public boolean awaitRestartJobs(long timeoutMs)
                {
                    return barrier.awaitQuiet(timeoutMs, RESTART_QUIET_MS);
                }

                @Override
                public boolean restartPending()
                {
                    return barrier.restartPending();
                }

                @Override
                public long lifecycleEvents()
                {
                    return barrier.lifecycleEvents();
                }

                @Override
                public boolean hasFailed()
                {
                    return barrier.hasFailed();
                }

                @Override
                public String failure()
                {
                    return barrier.failure();
                }

                @Override
                public void close()
                {
                    barrier.close();
                }
            };
        }

        @Override
        public void releaseAfterRestart(String extension, Collection<String> bases, Runnable release)
        {
            SetExtensionBaseProjectTool.releaseAfterRestart(this, extension, bases, RESTART_BUDGET_MS, release,
                McpJobs::schedule);
        }

        @Override
        public void setParent(String extension, String base, long timeoutMs, SetParentCall call, Runnable ended)
        {
            runSetParentJob(NAME + ": change the base project of " + extension, timeoutMs, //$NON-NLS-1$
                () -> {
                    // Everything the manager call needs is resolved here, before it: a failure up to this
                    // point is one of a call that did not enter the manager.
                    IV8Project ext = ExtensionOriginUtils.resolveV8Project(ProjectContext.of(extension).project());
                    IV8Project parent = ExtensionOriginUtils.resolveV8Project(ProjectContext.of(base).project());
                    if (!(ext instanceof IExtensionProject) || !(parent instanceof IConfigurationProject))
                    {
                        throw new IllegalStateException("EDT has not loaded '" + extension + "' or '" + base //$NON-NLS-1$ //$NON-NLS-2$
                            + "' as an extension and a configuration project"); //$NON-NLS-1$
                    }
                    IExtensionProjectManager manager = Activator.getDefault().getExtensionProjectManager();
                    if (manager == null)
                    {
                        throw new IllegalStateException("EDT's extension project manager is not available"); //$NON-NLS-1$
                    }
                    return monitor -> manager.setParent((IExtensionProject)ext, (IConfigurationProject)parent,
                        monitor);
                }, call, ended, McpJobs::schedule);
        }

        @Override
        public boolean isStarted(String extension)
        {
            try
            {
                IV8Project v8 = ExtensionOriginUtils.resolveV8Project(ProjectContext.of(extension).project());
                return v8 != null && v8.getDtProject() != null
                    && Activator.getDefault().getWorkspaceOrchestrator().isStarted(v8.getDtProject());
            }
            catch (RuntimeException e)
            {
                Activator.logWarning("Could not verify the restart of '" + extension + "': " + e.getMessage()); //$NON-NLS-1$ //$NON-NLS-2$
                return false;
            }
        }

        @Override
        public boolean awaitDerivedData(String extension, long timeoutMs)
        {
            // Bounded on this side: EDT's own timeout is not a limit (and one that is not positive is none).
            return BuildUtils.awaitDerivedDataWithin(ProjectContext.of(extension).project(),
                timeoutMs) == BuildUtils.DerivedDataState.COMPUTED;
        }
    }
}
