// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.jobs.Job;

import com.ditrix.edt.mcp.server.host.Log;
import com._1c.g5.v8.dt.core.lifecycle.IDtProjectResourceLifecycleBootstrap;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.core.platform.IDtProject;
import com._1c.g5.v8.dt.core.platform.IDtProjectManager;
import com.ditrix.edt.mcp.server.host.HostKind;
import com.ditrix.edt.mcp.server.protocol.McpConstants;

/**
 * One cheap, read-only snapshot of a project's EDT lifecycle (#1106): whether EDT holds the project, whether its
 * context is started, whether a restart is about to happen or running, and whether its BM model is registered.
 * {@code list_projects} renders it; the metadata writers refuse on it before any settle, consent, SWT work or BM
 * transaction.
 *
 * <p>Every fact is read the way the rest of the plugin already reads it ({@code getDtProject},
 * {@code isStarted}, the restart queue through {@code isDtProjectScheduledToRestart} and the restart jobs through
 * {@link RestartJobFailureSignal#restarts}, {@code getModel}). Nothing waits, nothing opens a transaction, and no
 * derived-data or cached model-sync flag is read (#699). A read that fails or a service that is missing yields
 * {@code null} = unknown, which is never shown or treated as {@code false}. EDT publishes no exact startup phase
 * (only coarse service states), so none is reported.
 */
public final class ProjectLifecycle
{
    private static final String UNKNOWN_2 = "unknown"; //$NON-NLS-1$

    /** The derived lifecycle phase; its {@link #value()} is the wire value. */
    public enum Phase
    {
        /** Missing, closed or not an EDT project: lifecycle does not apply. */
        NOT_APPLICABLE("notApplicable"), //$NON-NLS-1$
        /** A restart request for it (or its base) is queued, or a restart job that reaches it has not ended. */
        RESTARTING("restarting"), //$NON-NLS-1$
        /** An EDT-nature project EDT does not hold (no DtProject) and no restart is known to be pending. */
        NOT_STARTED("notStarted"), //$NON-NLS-1$
        /** EDT holds the project but reports its context as not started. */
        STARTING("starting"), //$NON-NLS-1$
        /** EDT reports the context started. */
        STARTED("started"), //$NON-NLS-1$
        /** The facts needed to tell the phase could not be read. */
        UNKNOWN(UNKNOWN_2);

        private final String value;

        Phase(String value)
        {
            this.value = value;
        }

        public String value()
        {
            return value;
        }
    }

    /** The platform reads, a seam for headless tests. Every method answers {@code null} when it cannot tell. */
    public interface Platform
    {
        boolean existsAndOpen(IProject project);

        /** Whether the persistent description carries an EDT (BM-model) nature. */
        Boolean hasEdtNature(IProject project);

        /** Whether EDT holds a DtProject for it; {@code null} when the project manager is unavailable. */
        Boolean dtProjectRegistered(IProject project);

        Boolean contextStarted(IProject project);

        Boolean restartPending(IProject project);

        /**
         * Whether EDT's restart queue holds a request for this project itself - no base, no job scan. The one
         * restart fact cheap enough for the UI thread (see {@link ProjectLifecycle#readOnUiThread}). FALSE when it
         * cannot be told: the caller treats that like "not queued" and reads the unknown state from
         * {@code anyUnderway}.
         */
        Boolean ownRestartQueued(IProject project);

        /**
         * Whether a restart is underway anywhere in the workspace (#1154): a request for any workspace project in
         * EDT's restart queue, or a project-restart job that has not ended. Made of reads safe on the UI thread only
         * (see {@link ProjectLifecycle#uiThreadCallerRefusalOrNull}); {@code null} when it cannot be told.
         */
        default Boolean anyRestartUnderway()
        {
            return null; // NOSONAR tri-state: null = cannot be told
        }

        Boolean bmModelRegistered(IProject project);
    }

    /** The reads behind {@link Platform#restartPending}, a seam for headless tests of its order and reach. */
    interface RestartReads
    {
        /** Whether EDT's restart queue holds a request for the project. */
        boolean queued(IProject project);

        /** The base of a dependent project, or {@code null}. */
        IProject baseOf(IProject project);

        /** Every job the job manager knows, or {@code null} when it cannot say. */
        Job[] jobs();

        /** Whether the job has not ended (its state is not NONE). */
        boolean notEnded(Job job);

        /** The projects a restart job lists; {@code null} = unreadable. */
        Collection<IDtProject> rootsOf(Job job);

        /** The names of the projects EDT restarts together with {@code root}; {@code null} = unreadable. */
        Collection<String> dependentsOf(IDtProject root);
    }

    /** The production reads. */
    public static final Platform PLATFORM = new EdtPlatform();

    /** An immutable reading. */
    public static final class Snapshot
    {
        private final boolean applicable;
        private final Boolean dtProjectRegistered;
        private final Boolean contextStarted;
        private final Boolean restartPending;
        private final Boolean bmModelRegistered;

        Snapshot(boolean applicable, Boolean dtProjectRegistered, Boolean contextStarted, Boolean restartPending,
            Boolean bmModelRegistered)
        {
            this.applicable = applicable;
            this.dtProjectRegistered = dtProjectRegistered;
            this.contextStarted = contextStarted;
            this.restartPending = restartPending;
            this.bmModelRegistered = bmModelRegistered;
        }

        static Snapshot notApplicable()
        {
            return new Snapshot(false, null, null, null, null);
        }

        public boolean isApplicable()
        {
            return applicable;
        }

        public Boolean dtProjectRegistered()
        {
            return dtProjectRegistered;
        }

        public Boolean contextStarted()
        {
            return contextStarted;
        }

        public Boolean restartPending()
        {
            return restartPending;
        }

        public Boolean bmModelRegistered()
        {
            return bmModelRegistered;
        }

        /** The phase: a definite restart first, then registration, then the context state. */
        public Phase phase()
        {
            if (!applicable)
            {
                return Phase.NOT_APPLICABLE;
            }
            if (Boolean.TRUE.equals(restartPending))
            {
                return Phase.RESTARTING;
            }
            if (Boolean.FALSE.equals(dtProjectRegistered))
            {
                return Phase.NOT_STARTED;
            }
            if (Boolean.TRUE.equals(dtProjectRegistered) && Boolean.FALSE.equals(contextStarted))
            {
                return Phase.STARTING;
            }
            if (Boolean.TRUE.equals(dtProjectRegistered) && Boolean.TRUE.equals(contextStarted))
            {
                return Phase.STARTED;
            }
            return Phase.UNKNOWN;
        }

        /**
         * The machine form for {@code list_projects}: {@code phase} and, for an EDT project, each fact as
         * {@code true}/{@code false} or the string {@code "unknown"}.
         */
        public Map<String, Object> toMap()
        {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("phase", phase().value()); //$NON-NLS-1$
            if (applicable)
            {
                map.put("dtProjectRegistered", fact(dtProjectRegistered)); //$NON-NLS-1$
                map.put("contextStarted", fact(contextStarted)); //$NON-NLS-1$
                map.put("restartPending", fact(restartPending)); //$NON-NLS-1$
                map.put("bmModelRegistered", fact(bmModelRegistered)); //$NON-NLS-1$
            }
            return map;
        }

        /** One sentence with the same facts, for the Markdown reason cell; {@code null} when not applicable. */
        public String describe()
        {
            if (!applicable)
            {
                return null;
            }
            return "Lifecycle: " + phase().value() //$NON-NLS-1$
                + " (context started: " + text(contextStarted) //$NON-NLS-1$
                + ", restart pending: " + text(restartPending) //$NON-NLS-1$
                + ", BM model registered: " + text(bmModelRegistered) + ")"; //$NON-NLS-1$ //$NON-NLS-2$
        }

        /**
         * The writers' refusal, by {@link #phase()}: {@code RESTARTING} (a restart pending) gives the transient
         * refusal that ends with the retry rule, because waiting ends it; {@code STARTING} (a registered context
         * EDT reports as not started, whether or not a restart is pending - it may be stranded) gives the
         * refusal that ends with the bounded {@link ProjectLifecycle#STARTING_ADVICE}. Every other phase
         * ({@code STARTED}, {@code NOT_STARTED}, {@code NOT_APPLICABLE}, {@code UNKNOWN}, i.e. unknown facts or a
         * started context whose model is momentarily missing) returns {@code null}: the existing specific errors
         * and the bounded settle handle them.
         *
         * @param projectName the project named in the call
         * @param operationName the tool that did not run
         * @return the refusal for {@code RESTARTING} or {@code STARTING}, otherwise {@code null}
         */
        public String writeRefusalOrNull(String projectName, String operationName)
        {
            String refusal = phaseRefusalOrNull(projectName, operationName);
            // The gate counters, when a service operation waits: a restart that does not end may be a jammed BM gate.
            return refusal == null ? null : BmActivityReader.withGateHint(refusal);
        }

        private String phaseRefusalOrNull(String projectName, String operationName)
        {
            switch (phase())
            {
                case RESTARTING:
                    return "EDT is restarting project '" + projectName + "': a restart request for it or its base " //$NON-NLS-1$ //$NON-NLS-2$
                        + "is queued, or a project-restart job that reaches it has not ended (clean_project, a " //$NON-NLS-1$
                        + "base change or EDT itself). " + McpConstants.NOTHING_RAN + " " + operationName //$NON-NLS-1$ //$NON-NLS-2$
                        + " was refused before any change. " + describe() //$NON-NLS-1$
                        + ". Poll list_projects until the project reads 'ready'. Please wait and retry."; //$NON-NLS-1$
                case STARTING:
                    return "EDT holds project '" + projectName //$NON-NLS-1$
                        + "' but reports its context as not in the STARTED state, " //$NON-NLS-1$
                        + startingCause() + " " + McpConstants.NOTHING_RAN + " " + operationName //$NON-NLS-1$ //$NON-NLS-2$
                        + " was refused before any change. " + describe() + ". " + STARTING_ADVICE; //$NON-NLS-1$ //$NON-NLS-2$
                default:
                    return null;
            }
        }

        /**
         * Why a registered context may not be started, for the STARTING phase. RESTARTING wins over STARTING, so
         * here a pending restart is never TRUE: either none is pending (EDT will not start it by itself - it may
         * be stranded after a failed restart) or that could not be read.
         */
        String startingCause()
        {
            return Boolean.FALSE.equals(restartPending)
                ? "and no restart of it is pending: it may still be starting (just after an import or a start), " //$NON-NLS-1$
                    + "or it was left stopped by a failed restart, which EDT does not retry by itself." //$NON-NLS-1$
                : "and whether a restart of it is pending is not known: it may still be starting, or it " //$NON-NLS-1$
                    + "was left stopped by a failed restart."; //$NON-NLS-1$
        }

        private static Object fact(Boolean value)
        {
            return value == null ? UNKNOWN_2 : value;
        }

        private static String text(Boolean value)
        {
            return value == null ? UNKNOWN_2 : value.toString();
        }
    }

    /**
     * The bounded next step for a registered context that is not started (writer refusal and list_projects): a
     * short poll, then the recovery. Deliberately WITHOUT the transient retry rule - waiting does not end a
     * stranded context, and clean_project (not gated by the lifecycle) does.
     */
    public static final String STARTING_ADVICE = "Check list_projects once or twice over the next minute; if the " //$NON-NLS-1$
        + "project still reads 'starting' with no restart pending, waiting will not help: run clean_project on it " //$NON-NLS-1$
        + "(it is the recovery and is not refused for this) or close and reopen the project in EDT."; //$NON-NLS-1$

    private ProjectLifecycle()
    {
        // Utility class
    }

    /** Reads the snapshot of a project through the production platform. */
    public static Snapshot read(IProject project)
    {
        return read(project, PLATFORM);
    }

    /** Reads the snapshot of the named project; a blank name or a missing/closed project is not applicable. */
    public static Snapshot read(String projectName)
    {
        if (projectName == null || projectName.isBlank())
        {
            return Snapshot.notApplicable();
        }
        try
        {
            return read(ProjectContext.of(projectName).project(), PLATFORM);
        }
        catch (RuntimeException e)
        {
            Log.info("Cannot read the lifecycle of project '" + projectName + "': " + e); //$NON-NLS-1$ //$NON-NLS-2$
            return Snapshot.notApplicable();
        }
    }

    /**
     * Reads the snapshot through {@code platform}. A project EDT holds, or one with an EDT nature, is applicable;
     * a plain or unreadable project is not (its own resolver error stays in charge).
     */
    public static Snapshot read(IProject project, Platform platform)
    {
        if (project == null || !platform.existsAndOpen(project))
        {
            return Snapshot.notApplicable();
        }
        Boolean registered = platform.dtProjectRegistered(project);
        if (!Boolean.TRUE.equals(registered) && !Boolean.TRUE.equals(platform.hasEdtNature(project)))
        {
            return Snapshot.notApplicable();
        }
        return new Snapshot(true, registered, platform.contextStarted(project), platform.restartPending(project),
            platform.bmModelRegistered(project));
    }

    /**
     * The writers' pre-gate on the named project (see {@link Snapshot#writeRefusalOrNull}). A caller ON the UI
     * thread (the in-process bridge runs a tool on its caller's thread) gets {@link #uiThreadCallerRefusalOrNull}:
     * the full read must not run there (see {@link #readOnUiThread}).
     *
     * @return the refusal text, or {@code null} to go on
     */
    public static String writeRefusalOrNull(String projectName, String operationName)
    {
        if (projectName == null || projectName.isBlank())
        {
            return null;
        }
        try
        {
            return writeRefusalOrNull(ProjectContext.of(projectName).project(), PLATFORM, onUiThread(), projectName,
                operationName);
        }
        catch (RuntimeException e)
        {
            Log.info("Cannot check the lifecycle of project '" + projectName + "': " + e); //$NON-NLS-1$ //$NON-NLS-2$
            return null;
        }
    }

    /**
     * {@link #writeRefusalOrNull(String, String)} with the platform and the thread decision given: ON the UI thread
     * {@link #uiThreadCallerRefusalOrNull}, elsewhere the full {@link #read}.
     */
    static String writeRefusalOrNull(IProject project, Platform platform, boolean onUiThread, String projectName,
        String operationName)
    {
        if (onUiThread)
        {
            return uiThreadCallerRefusalOrNull(project, platform, projectName, operationName);
        }
        return read(project, platform).writeRefusalOrNull(projectName, operationName);
    }

    /**
     * The writers' gate for a call made ON the UI thread (#1154). The full read cannot run there, and the cheap
     * {@link #readOnUiThread} does not see a restart of the project's BASE nor a running restart job. So, after the
     * cheap per-project refusal, an existing open project is refused while ANY restart is underway in the workspace
     * ({@link Platform#anyRestartUnderway}) - a superset of the full read's pending restart (own queue entry, base
     * queue entry, a restart job reaching the project): conservative, it may refuse a project the restart does not
     * reach, never lets a reached one through, and waits for nothing. Reads made, all checked with javap on EDT
     * 2026.2 (stand/work/1154/NOTES.md): the workspace project list (element tree read, no monitor), the restart
     * queue as in {@link #readOnUiThread}, the job manager's list ({@code find(null)}: its internal lock only, no job
     * code with a null family) and each job's state (a field read). An unknown answer does not refuse (as in the
     * full read); a missing or closed project is left to its specific error.
     *
     * @return the refusal, or {@code null} to go on
     */
    static String uiThreadCallerRefusalOrNull(IProject project, Platform platform, String projectName,
        String operationName)
    {
        // One workspace scan per call, shared by the snapshot (its wording) and the gate below.
        Supplier<Boolean> underway = memoized(platform::anyRestartUnderway);
        String own = readOnUiThread(project, platform, underway).writeRefusalOrNull(projectName, operationName);
        if (own != null || project == null || !platform.existsAndOpen(project))
        {
            return own;
        }
        return Boolean.TRUE.equals(underway.get())
            ? workspaceRestartRefusal(projectName, operationName) : null;
    }

    /** The refusal of a UI-thread call made while some restart is underway in the workspace (#1154). */
    static String workspaceRestartRefusal(String projectName, String operationName)
    {
        return "EDT is restarting a project in this workspace (a restart request is queued, or a project-restart job " //$NON-NLS-1$
            + "has not ended), and " + operationName + " was called on the UI thread, where it cannot tell whether " //$NON-NLS-1$ //$NON-NLS-2$
            + "the restart reaches project '" + projectName + "' (through its base or the restart job). " //$NON-NLS-1$ //$NON-NLS-2$
            + McpConstants.NOTHING_RAN + " " + operationName + " was refused before any change. " //$NON-NLS-1$ //$NON-NLS-2$
            + "Poll list_projects until the project reads 'ready'. Please wait and retry."; //$NON-NLS-1$
    }

    /** Whether the calling thread is the SWT UI thread; never on a headless host or without a usable SWT. */
    public static boolean onUiThread()
    {
        if (HostKind.current() == HostKind.HEADLESS)
        {
            return false;
        }
        try
        {
            return Swt.onUiThread();
        }
        catch (LinkageError | RuntimeException e)
        {
            return false;
        }
    }

    /**
     * Holds the SWT reference so that a headless host never loads {@code Display}; without a running workbench there
     * is no UI thread to protect, and {@code Display} (with its native library) is not touched.
     */
    private static final class Swt
    {
        static boolean onUiThread()
        {
            return org.eclipse.ui.PlatformUI.isWorkbenchRunning()
                && org.eclipse.swt.widgets.Display.getCurrent() != null;
        }
    }

    /**
     * Whether EDT holds the named project now - only the {@code getDtProject} lookup, cheap and safe on any
     * thread. Read off the UI thread just BEFORE the full late re-check, so that the UI-thread re-check can tell
     * a registration lost while the write waited for the UI thread ({@link #uiThreadWriteRefusalOrNull(String,
     * String, boolean)}).
     *
     * @return {@code TRUE}/{@code FALSE}, or {@code null} when it cannot be told
     */
    public static Boolean dtProjectRegisteredOrNull(String projectName)
    {
        if (projectName == null || projectName.isBlank())
        {
            return null; // NOSONAR tri-state: null = cannot be told
        }
        try
        {
            IProject project = ProjectContext.of(projectName).project();
            return project == null || !PLATFORM.existsAndOpen(project) ? null : PLATFORM.dtProjectRegistered(project);
        }
        catch (RuntimeException e)
        {
            return null; // NOSONAR tri-state: null = cannot be told
        }
    }

    /**
     * The re-check made ON the UI thread right before a write (#1106). EDT's restart jobs need the UI thread, so
     * only reads that cannot wait for anything a restart job holds are made here (checked with javap against EDT
     * 2026.2, see MODEL.md section 13): {@code getDtProject} and {@code isStarted} are {@code ConcurrentHashMap}
     * lookups without a monitor; {@code isDtProjectScheduledToRestart} takes only the restart-queue monitor, whose
     * holders do a map put/clear, {@code Job.schedule} or {@code Object.wait} (which releases it) and never wait
     * for the UI thread. NOT made here: the base lookup (V8 project manager), the job scan with its reflective
     * reads and {@code getDependentProjects}, the nature read and the BM model manager - the full {@link #read}
     * made just before the hand-off covers them. A project EDT does not hold is not applicable here (the full
     * read already judged it). Facts not re-read are {@code null}. A pending restart is {@code TRUE} when the
     * project's own request is queued, else unknown; the listing variant also reads {@code FALSE} when no restart is
     * underway anywhere in the workspace ({@link Platform#anyRestartUnderway}, a superset of every way a restart
     * reaches the project).
     */
    public static Snapshot readOnUiThread(IProject project, Platform platform)
    {
        return readOnUiThread(project, platform, () -> null);
    }

    /**
     * {@link #readOnUiThread(IProject, Platform)} that, for a project whose own request is not queued, asks
     * {@code anyUnderway} (the workspace-wide scan, see {@link Platform#anyRestartUnderway}) for the pending
     * restart: {@code FALSE} gives a definite no, anything else leaves it unknown. Only the UI-thread listing
     * passes the scan, and the UI-thread caller gate; the writers' ordinary re-check never scans here.
     */
    static Snapshot readOnUiThread(IProject project, Platform platform, Supplier<Boolean> anyUnderway) // NOSONAR tri-state: null is unknown
    {
        if (project == null || !platform.existsAndOpen(project)
            || !Boolean.TRUE.equals(platform.dtProjectRegistered(project)))
        {
            return Snapshot.notApplicable();
        }
        Boolean pending;
        if (Boolean.TRUE.equals(platform.ownRestartQueued(project)))
        {
            pending = Boolean.TRUE;
        }
        else
        {
            pending = Boolean.FALSE.equals(anyUnderway.get()) ? Boolean.FALSE : null;
        }
        return new Snapshot(true, Boolean.TRUE, platform.contextStarted(project), pending, null);
    }

    /**
     * The lifecycle for a {@code list_projects} row. A caller ON the UI thread (the in-process bridge runs a tool on
     * its caller's thread) gets only the cheap UI-thread snapshot ({@link #readOnUiThread}); the facts it does not
     * read stay unknown and are reported as such, never as confirming. Any other caller gets the full {@link #read}.
     */
    public static Snapshot readForListing(IProject project)
    {
        return readForListing(project, PLATFORM, onUiThread());
    }

    /** {@link #readForListing(IProject)} with the platform and the thread decision given. */
    static Snapshot readForListing(IProject project, Platform platform, boolean onUiThread)
    {
        return listingReader(platform, onUiThread).apply(project);
    }

    /**
     * The per-row reader of one whole listing: on the UI thread the workspace-wide restart scan is made at most once
     * for the listing (not per row), and only when a row needs it.
     */
    public static Function<IProject, Snapshot> listingReader()
    {
        return listingReader(PLATFORM, onUiThread());
    }

    /** {@link #listingReader()} with the platform and the thread decision given. */
    static Function<IProject, Snapshot> listingReader(Platform platform, boolean onUiThread)
    {
        if (!onUiThread)
        {
            return project -> read(project, platform);
        }
        Supplier<Boolean> once = memoized(platform::anyRestartUnderway);
        return project -> readOnUiThread(project, platform, once);
    }

    /** A supplier that reads its source on the first call only (a {@code null} answer is kept too). */
    private static Supplier<Boolean> memoized(Supplier<Boolean> source) // NOSONAR tri-state: a null answer is kept too
    {
        Boolean[] value = new Boolean[1];
        boolean[] done = new boolean[1];
        return () -> {
            if (!done[0])
            {
                value[0] = source.get();
                done[0] = true;
            }
            return value[0];
        };
    }

    /** The UI-thread writer re-check on the named project without an earlier fact (see {@link #readOnUiThread}). */
    public static String uiThreadWriteRefusalOrNull(String projectName, String operationName)
    {
        return uiThreadWriteRefusalOrNull(projectName, operationName, false);
    }

    /**
     * The UI-thread writer re-check on the named project (see {@link #uiThreadRefusalOrNull}).
     *
     * @param registeredBefore whether EDT held the project when it was read off the UI thread before the hand-off
     */
    public static String uiThreadWriteRefusalOrNull(String projectName, String operationName, boolean registeredBefore)
    {
        if (projectName == null || projectName.isBlank())
        {
            return null;
        }
        try
        {
            return uiThreadRefusalOrNull(ProjectContext.of(projectName).project(), PLATFORM, registeredBefore,
                projectName, operationName);
        }
        catch (RuntimeException e)
        {
            Log.info("Cannot re-check the lifecycle of project '" + projectName + "': " + e); //$NON-NLS-1$ //$NON-NLS-2$
            return null;
        }
    }

    /**
     * The UI-thread re-check: {@link #readOnUiThread}, except that a project EDT held off the UI thread before the
     * hand-off ({@code registeredBefore}) and no longer holds (or cannot say) is refused - EDT drops the DtProject
     * of an open project when it restarts it, so the write would run into the restart. A project EDT did not hold
     * before is not applicable here, as in {@link #readOnUiThread}.
     *
     * @return the refusal, or {@code null} to go on
     */
    static String uiThreadRefusalOrNull(IProject project, Platform platform, boolean registeredBefore,
        String projectName, String operationName)
    {
        if (registeredBefore && project != null && platform.existsAndOpen(project)
            && !Boolean.TRUE.equals(platform.dtProjectRegistered(project)))
        {
            return registrationLostRefusal(projectName, operationName);
        }
        return readOnUiThread(project, platform).writeRefusalOrNull(projectName, operationName);
    }

    /** The refusal for a project EDT stopped holding while the write waited for the UI thread. */
    static String registrationLostRefusal(String projectName, String operationName)
    {
        return "EDT stopped holding project '" + projectName + "' while " + operationName //$NON-NLS-1$ //$NON-NLS-2$
            + " waited for the UI thread (it held it just before): EDT is restarting or closing it. " //$NON-NLS-1$
            + McpConstants.NOTHING_RAN + " " + operationName + " was refused before any change. " //$NON-NLS-1$ //$NON-NLS-2$
            + "Poll list_projects until the project reads 'ready'. Please wait and retry."; //$NON-NLS-1$
    }

    /**
     * Whether a restart is pending for the project: its own queue entry, then its base's, then a restart job that
     * has not ended and reaches it ({@link RestartJobFailureSignal#restarts}). The queue is asked first: the
     * watchdog moves a request from the queue into a job under the lock the queue query takes (see
     * {@link ProjectRestartBarrier}), so this order cannot miss the hand-over. A request for the base restarts the
     * project as its dependent; a job whose project list cannot be read counts as reaching it.
     *
     * @return {@code TRUE}/{@code FALSE}, or {@code null} when the jobs or a read failed
     */
    static Boolean restartPending(IProject project, RestartReads reads)
    {
        try
        {
            if (reads.queued(project))
            {
                return Boolean.TRUE;
            }
            IProject base = reads.baseOf(project);
            if (base != null && reads.queued(base))
            {
                return Boolean.TRUE;
            }
            Collection<String> bases = base == null ? List.of() : List.of(base.getName());
            Job[] jobs = reads.jobs();
            if (jobs == null)
            {
                return null; // NOSONAR tri-state: null = cannot be told
            }
            Function<Job, Collection<IDtProject>> rootsOf = reads::rootsOf;
            Function<IDtProject, Collection<String>> dependentsOf = reads::dependentsOf;
            for (Job job : jobs)
            {
                if (reads.notEnded(job)
                    && RestartJobFailureSignal.restarts(job, project.getName(), bases, rootsOf, dependentsOf))
                {
                    return Boolean.TRUE;
                }
            }
            return Boolean.FALSE;
        }
        catch (RuntimeException e)
        {
            Log.info("Cannot read pending restarts of project '" + project.getName() + "': " + e); //$NON-NLS-1$ //$NON-NLS-2$
            return null; // NOSONAR tri-state: null = cannot be told
        }
    }

    /**
     * Whether a restart is underway anywhere in the workspace: a project of {@code projects} whose request is
     * {@code queued}, else a {@link RestartJobFailureSignal#isRestartJob restart job} that has not ended. The queue
     * is asked first, for the reason given in {@link #restartPending(IProject, RestartReads)}.
     *
     * @return {@code TRUE}/{@code FALSE}, or {@code null} when the projects or the jobs cannot be read
     */
    static Boolean anyRestartUnderway(IProject[] projects, Predicate<IProject> queued, Supplier<Job[]> jobs)
    {
        try
        {
            if (projects == null)
            {
                return null; // NOSONAR tri-state: null = cannot be told
            }
            boolean unreadable = false;
            for (IProject project : projects)
            {
                QueueRead read = readQueue(project, queued);
                if (read == QueueRead.QUEUED)
                {
                    return Boolean.TRUE;
                }
                unreadable = unreadable || read == QueueRead.UNREADABLE;
            }
            Job[] all = jobs.get();
            if (all == null)
            {
                return null; // NOSONAR tri-state: null = cannot be told
            }
            for (Job job : all)
            {
                if (RestartJobFailureSignal.isRestartJob(job) && job.getState() != Job.NONE)
                {
                    return Boolean.TRUE;
                }
            }
            return unreadable ? null : Boolean.FALSE;
        }
        catch (RuntimeException e)
        {
            Log.info("Cannot read the restarts underway in the workspace: " + e); //$NON-NLS-1$
            return null; // NOSONAR tri-state: null = cannot be told
        }
    }

    /** One project's answer to "is a restart queued". */
    private enum QueueRead
    {
        QUEUED, NOT_QUEUED, UNREADABLE
    }

    /** Asks one project's restart queue; a failing query reads as unreadable. */
    private static QueueRead readQueue(IProject project, Predicate<IProject> queued)
    {
        try
        {
            return project != null && queued.test(project) ? QueueRead.QUEUED : QueueRead.NOT_QUEUED;
        }
        catch (RuntimeException e)
        {
            // One project's queue query failing must not hide a restart another one definitely has.
            return QueueRead.UNREADABLE;
        }
    }

    private static final class EdtPlatform implements Platform
    {
        @Override
        public boolean existsAndOpen(IProject project)
        {
            return project.exists() && project.isOpen();
        }

        @Override
        public Boolean hasEdtNature(IProject project)
        {
            return ProjectStateChecker.hasBmModelProjectNature(project);
        }

        @Override
        public Boolean dtProjectRegistered(IProject project)
        {
            IDtProjectManager manager = dtProjectManager();
            if (manager == null)
            {
                return null; // NOSONAR tri-state: null = cannot be told
            }
            try
            {
                return manager.getDtProject(project) != null;
            }
            catch (RuntimeException e)
            {
                return null; // NOSONAR tri-state: null = cannot be told
            }
        }

        @Override
        public Boolean contextStarted(IProject project)
        {
            return ProjectStateChecker.readStarted(EdtAccess.projects(), project);
        }

        /** See {@link ProjectLifecycle#restartPending(IProject, RestartReads)}. */
        @Override
        public Boolean restartPending(IProject project)
        {
            EdtAccess.Projects activator = EdtAccess.projects();
            IDtProjectManager manager = activator == null ? null : activator.getDtProjectManager();
            IDtProjectResourceLifecycleBootstrap bootstrap =
                activator == null ? null : activator.getDtProjectLifecycleBootstrap();
            if (manager == null || bootstrap == null)
            {
                return null; // NOSONAR tri-state: null = cannot be told
            }
            return ProjectLifecycle.restartPending(project, new RestartReads()
            {
                @Override
                public boolean queued(IProject candidate)
                {
                    return EdtPlatform.queued(manager, bootstrap, candidate);
                }

                @Override
                public IProject baseOf(IProject candidate)
                {
                    return ExtensionOriginUtils.resolveBaseProject(candidate);
                }

                @Override
                public Job[] jobs()
                {
                    return Job.getJobManager().find(null);
                }

                @Override
                public boolean notEnded(Job job)
                {
                    return job.getState() != Job.NONE;
                }

                @Override
                public Collection<IDtProject> rootsOf(Job job)
                {
                    return RestartJobFailureSignal.restartJobRoots(job);
                }

                @Override
                public Collection<String> dependentsOf(IDtProject root)
                {
                    return RestartJobFailureSignal.dependentsOf(root);
                }
            });
        }

        @Override
        public Boolean ownRestartQueued(IProject project)
        {
            EdtAccess.Projects activator = EdtAccess.projects();
            IDtProjectManager manager = activator == null ? null : activator.getDtProjectManager();
            IDtProjectResourceLifecycleBootstrap bootstrap =
                activator == null ? null : activator.getDtProjectLifecycleBootstrap();
            if (manager == null || bootstrap == null)
            {
                return Boolean.FALSE;
            }
            try
            {
                return queued(manager, bootstrap, project);
            }
            catch (RuntimeException e)
            {
                return Boolean.FALSE;
            }
        }

        /** See {@link ProjectLifecycle#anyRestartUnderway(IProject[], Predicate, Supplier)}. */
        @Override
        public Boolean anyRestartUnderway()
        {
            EdtAccess.Projects activator = EdtAccess.projects();
            IDtProjectManager manager = activator == null ? null : activator.getDtProjectManager();
            IDtProjectResourceLifecycleBootstrap bootstrap =
                activator == null ? null : activator.getDtProjectLifecycleBootstrap();
            if (manager == null || bootstrap == null)
            {
                return null; // NOSONAR tri-state: null = cannot be told
            }
            return ProjectLifecycle.anyRestartUnderway(ProjectContext.allProjects(),
                candidate -> queued(manager, bootstrap, candidate), () -> Job.getJobManager().find(null));
        }

        private static boolean queued(IDtProjectManager manager, IDtProjectResourceLifecycleBootstrap bootstrap,
            IProject project)
        {
            IDtProject dtProject = manager.getDtProject(project);
            return dtProject != null && bootstrap.isDtProjectScheduledToRestart(dtProject);
        }

        @Override
        public Boolean bmModelRegistered(IProject project)
        {
            EdtAccess.Projects activator = EdtAccess.projects();
            IBmModelManager manager = activator == null ? null : activator.getBmModelManager();
            if (manager == null)
            {
                return null; // NOSONAR tri-state: null = cannot be told
            }
            try
            {
                return BmModelResolver.resolve(project, manager).isAvailable();
            }
            catch (RuntimeException e)
            {
                return null; // NOSONAR tri-state: null = cannot be told
            }
        }

        private static IDtProjectManager dtProjectManager()
        {
            EdtAccess.Projects activator = EdtAccess.projects();
            return activator == null ? null : activator.getDtProjectManager();
        }
    }
}
