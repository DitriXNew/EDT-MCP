/**
 * MCP Server for EDT
 * Copyright (C) 2026 Diversus23 (https://github.com/Diversus23)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.debug.core.DebugException;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.ILaunchManager;
import org.eclipse.debug.core.model.IDebugTarget;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.PlatformUI;

import com._1c.g5.v8.derived.IDerivedDataManager;
import com._1c.g5.v8.dt.core.platform.IConfigurationProject;
import com._1c.g5.v8.dt.core.platform.IExtensionProject;
import com._1c.g5.v8.dt.core.platform.IV8Project;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com.ditrix.edt.mcp.server.Activator;
import com.ditrix.edt.mcp.server.preferences.ToolParameterSettings;
import com.ditrix.edt.mcp.server.utils.PreLaunchChangeTracker.PrepareSnapshot;
import com.e1c.g5.dt.applications.ApplicationException;
import com.e1c.g5.dt.applications.ApplicationUpdateState;
import com.e1c.g5.dt.applications.ApplicationUpdateType;
import com.e1c.g5.dt.applications.ExecutionContext;
import com.e1c.g5.dt.applications.IApplication;
import com.e1c.g5.dt.applications.IApplicationEvent.ApplicationEventType;
import com.e1c.g5.dt.applications.IApplicationListener;
import com.e1c.g5.dt.applications.IApplicationManager;

/**
 * Shared helpers for the "prepare for a fresh launch" sequence used by tools
 * that spawn 1C clients via {@code workingCopy.launch()} (YAXUnit run/debug
 * tools, etc.).
 *
 * <p>The sequence is needed because EDT's launch delegate brings up its
 * interactive "Update database before launch?" dialog whenever the
 * configuration has unsynced changes, and that dialog blocks the MCP call
 * indefinitely — especially if a 1C client is already holding the infobase in
 * exclusive use, in which case even pressing OK fails on the lock.
 *
 * <p>By terminating any live launch of the target configuration first and
 * then running {@link IApplicationManager#update} programmatically, we leave
 * the IB in {@link ApplicationUpdateState#UPDATED} state — at which point the
 * launch delegate skips the dialog entirely.
 */
public final class LaunchLifecycleUtils
{
    /**
     * Per-{@code project + applicationId} locks that serialise the auto-chain
     * (terminate-and-update) across MCP tools. Without this, two concurrent
     * MCP calls targeting the same IB could race on {@code terminateAndWait}
     * and {@code appManager.update()}. Keys are interned tuples and never
     * removed — the set of (project, applicationId) pairs is finite in
     * practice (one per EDT launch configuration).
     *
     * <p>That is also why nothing evicts them: dropping an entry while another thread waits on it
     * would hand the next caller a different lock and break the exclusion outright.
     */
    private static final ConcurrentMap<String, LaunchLock> KEY_LOCKS = new ConcurrentHashMap<>();

    /** Fallback label for a launch whose configuration name is unavailable. */
    private static final String UNKNOWN_LABEL = "<unknown>"; //$NON-NLS-1$

    /**
     * Wait slice (ms) of one {@link LaunchLock#tryAcquire} attempt made WITH a progress monitor:
     * the acquisition re-checks it between slices, so a cancelled monitor is honoured within this
     * window instead of only at the full deadline. An acquisition without a monitor waits in one
     * timed attempt — slicing a 15-minute bound into 9000 of them buys nothing to re-check.
     */
    private static final long LOCK_WAIT_SLICE_MS = 100L;

    /**
     * Bound (ms) on waiting for {@link #lockFor} at every participant legitimately queued behind
     * another operation on the SAME infobase: {@link #prepareForFreshLaunch}, the YAXUnit
     * spawn/debug phase, {@code update_database} and the two YAXUnit report reads. Waiting there is
     * correct behaviour, not a defect, so the bound only has to be finite — the longest legitimate
     * holder is a FULL configuration publish, which on a large configuration genuinely runs for
     * many minutes. Assumed here: no legitimate publish exceeds 15 minutes, so the bound never
     * converts a correct wait into a refusal, while a holder wedged inside a platform call stops
     * parking every other participant forever.
     *
     * <p>The report reads hold the lock for milliseconds, and take this value as a CEILING rather
     * than as their bound: they wait the smaller of it and what their own caller's deadline still
     * allows. The ceiling matters because a short give-up is not a cheaper answer but a lost one —
     * their guarded work is the only read of a FINISHED run's report — and the caller's deadline
     * matters because a call that asked for 30 seconds must not be held for fifteen minutes.
     */
    public static final long OPERATION_LOCK_TIMEOUT_MS = 15 * 60 * 1000L;

    /**
     * Bound (ms) on waiting for {@link #lockFor} in {@code infobase_sessions}, the one participant
     * that advertises a bounded answer and must refuse rather than queue behind a publish.
     * 30 seconds is above a normal {@code ibcmd} session read — the holder such a call
     * realistically queues behind — and follows the same reasoning as the settle timeout in
     * {@code StandaloneServerStateRecovery}.
     */
    public static final long SESSIONS_LOCK_TIMEOUT_MS = 30_000L;

    /**
     * Bound (ms) on the attribution lookup ({@link #attributionNames}, and the two single-name
     * wrappers over it). Deliberately shorter than {@link ApplicationSupport#LOOKUP_TIMEOUT_MS}:
     * its answer is only a NAME, it already degrades to {@code null}, and the whole cost of a
     * wedged manager here has to stay a small fixed addition to the launch rather than a minute
     * of waiting.
     *
     * <p><b>Not a cosmetic read.</b> The name is what makes an armed conflict dialog
     * ATTRIBUTABLE, and an arm without one is degraded to {@code cancel}
     * ({@code LaunchUpdateDialogAutoConfirmer.attributableAnswer}) — so failing to resolve it
     * silently replaces the caller's {@code externalInfobaseChanges} policy. That is why both
     * names come off ONE read, and why a read that did not answer is reported as such instead of
     * being folded into "this application has no name".
     *
     * <p><b>It is the bound on this read alone, not on a launch's whole attribution.</b> An
     * attribution that first has to resolve the delegate application id pays that step against its
     * own bound ({@link ApplicationSupport#LOOKUP_TIMEOUT_MS}). Sharing one budget across the two
     * was tried and is wrong: a slow first step then leaves the second with milliseconds, the name
     * comes back {@code null}, and the caller's policy is silently downgraded to {@code cancel} —
     * the exact failure this value exists to make rare.
     */
    public static final long ATTRIBUTION_LOOKUP_TIMEOUT_MS = 10_000L;

    // =========================================================================
    // Pre-launch preparation in-flight registry (Fix 2: 25 s budget + pending)
    // =========================================================================

    /**
     * Budget (ms) the tool thread waits for the background pre-launch preparation
     * job to finish before returning a {@code pending} response. 25 seconds is
     * generous enough to cover a typical short recompute without hitting the MCP
     * client's own call timeout.
     */
    public static final long PRELAUNCH_BUDGET_MS = 25_000L;

    /** How long (ms) a completed {@link PrepInFlight} entry stays in the map
     *  before being considered stale and discarded. */
    private static final long INFLIGHT_EXPIRY_MS = 10 * 60 * 1000L; // 10 min

    /**
     * Phase label published while the prep is sweeping live / stale launches of the target
     * application.
     *
     * <p>These five labels are the ONLY values {@link #prepareForFreshLaunch} publishes, and it
     * publishes each one as it ENTERS that stage. That direction matters: a label written after
     * a stage finished names work that is already over, which is exactly what a caller reading
     * "what is it doing right now?" must not be told.
     *
     * <p>The same rule forbids publishing a label BEFORE the work it names is known to run.
     * {@link #PHASE_RECOMPUTE} used to be published before the change gate had decided anything,
     * so the first Pending of every preparation announced a full recompute even when the gate
     * went on to skip it entirely - the reading behind the "run_yaxunit_tests always rebuilds
     * the project" report (#310). A stage that MAY be skipped is therefore published from inside
     * the branch that runs it, never ahead of the decision.
     */
    public static final String PHASE_TERMINATE = "terminate"; //$NON-NLS-1$

    /**
     * Phase label published while the prep is deciding which projects need the forced recompute:
     * resolving the update scope, refreshing each project from disk once per session and
     * fingerprinting its content against the state recorded by the last successful preparation
     * (see {@link PreLaunchChangeTracker}).
     *
     * <p>On a large configuration this stage alone can outlive the Pending budget, and while it
     * runs it is the honest answer to "what is it doing right now?": the recompute may still turn
     * out to be unnecessary.
     */
    public static final String PHASE_CHECK_CHANGES = "check-changes"; //$NON-NLS-1$

    /**
     * Phase label published while the prep is force-recomputing the projects the gate found
     * changed, and waiting for that rebuild to settle.
     *
     * <p>Published ONLY when the gate found at least one changed project, i.e. when this
     * preparation is entering the recompute stage for real; a preparation whose whole scope is
     * unchanged never publishes it. Like every label here it names the stage being ENTERED, not
     * a guarantee about what the platform then does inside it: {@code recomputeAll()} can still
     * be a no-op when an EDT service is missing, and that case is handled by marking the project
     * dirty again, not by withdrawing the label.
     */
    public static final String PHASE_RECOMPUTE = "recompute"; //$NON-NLS-1$

    /**
     * Phase label published while the prep is draining the derived data of the projects the gate
     * found unchanged - the cheap pass that replaces the recompute for them.
     */
    public static final String PHASE_SETTLE = "settle"; //$NON-NLS-1$

    /** Phase label published while the prep is updating the infobase. */
    public static final String PHASE_DB_UPDATE = "db-update"; //$NON-NLS-1$

    /**
     * Live state of a background pre-launch preparation job, keyed by everything that decides
     * what the preparation DOES (see {@link #PREP_INFLIGHT}), of which the project and
     * application part is the same string as {@link #KEY_LOCKS}.
     *
     * <p>A tool thread that starts the prep job sets {@code startedAtMs} and adds
     * this entry to {@link #PREP_INFLIGHT}. The background job updates
     * {@link #phase} as it progresses and sets {@link #done} (or {@link #error})
     * when it finishes. A concurrent tool call picks up the existing entry and
     * waits on {@link #latch} instead of starting a second job.
     *
     * <p>Instances are published safely: the tool thread writes all fields before
     * putting the entry in the map; subsequent readers see a fully initialised
     * object. Volatile fields ({@code phase}, {@code done}, {@code error}) are
     * visible across threads without additional synchronisation.
     */
    public static final class PrepInFlight
    {
        /**
         * Human-readable phase label, published by {@link #prepareForFreshLaunch} as it
         * ENTERS each stage (see {@link #PHASE_TERMINATE} / {@link #PHASE_CHECK_CHANGES} /
         * {@link #PHASE_RECOMPUTE} / {@link #PHASE_SETTLE} / {@link #PHASE_DB_UPDATE}).
         *
         * <p>The initial value is the first stage the prep enters, so a reader that wins
         * the race with the job's own first publish still names a phase the prep is
         * genuinely in — never one it has not reached.
         */
        public volatile String phase = PHASE_TERMINATE;
        /** Wall-clock time the job started (used to compute elapsed seconds). */
        public final long startedAtMs;
        /** Set to {@code true} by the background job when preparation completed. */
        public volatile boolean done = false;
        /** Non-null when preparation ended in a failure; the caller surfaces it. */
        public volatile String error = null;
        /** Latch the background job counts down when done (or on error). */
        public final CountDownLatch latch = new CountDownLatch(1);
        /**
         * Guards single-Job creation. Only the thread that wins
         * {@code started.compareAndSet(false, true)} constructs and schedules
         * the background Job; every other concurrent thread that obtained this
         * same entry via {@code computeIfAbsent} simply awaits {@link #latch}.
         *
         * <p>Public solely for access from the background Job lambda inside
         * {@code RunYaxunitTestsTool} — not part of the general API.
         */
        public final AtomicBoolean started = new AtomicBoolean(false);

        /**
         * The job carrying this preparation, once it has been handed over; {@code null} until
         * then. Read only through {@link #isCarrierAlive()} — its liveness is what tells a
         * waiting entry apart from an abandoned one.
         */
        private volatile Job carrier;

        public PrepInFlight(long startedAtMs)
        {
            this.startedAtMs = startedAtMs;
        }

        /**
         * Hands over the job that carries this preparation, so the entry can observe whether the
         * work is still going to happen.
         *
         * <p>Called from a {@code finally} around {@code schedule()}: a schedule that THREW must
         * still hand the job over, because that entry is exactly the kind nothing will ever
         * complete, and it has to be replaceable.
         *
         * @param scheduledJob the job that was (or was meant to be) scheduled
         */
        public void trackScheduledJob(Job scheduledJob)
        {
            this.carrier = scheduledJob;
        }

        /**
         * Whether this entry has been told which job carries it.
         *
         * <p>Observability for the hand-over itself, which is otherwise invisible: an entry
         * whose job always completes behaves identically with and without it, so only the
         * abandoned case — the one that made entries immortal — depends on it. Something has to
         * be able to assert the hand-over happened at all, or deleting it would go unnoticed.
         *
         * @return {@code true} once {@link #trackScheduledJob(Job)} has been called
         */
        public boolean hasTrackedCarrier()
        {
            return carrier != null;
        }

        /**
         * Whether the work behind this entry is still going to happen.
         *
         * <p>A job that is queued, sleeping or running is alive. A job that has left the
         * scheduler is not — whether it ran to completion, was cancelled before it started, or
         * never got scheduled at all.
         */
        private boolean isCarrierAlive()
        {
            Job job = carrier;
            if (job == null)
            {
                // Not handed over yet: either nobody has scheduled it (the creating thread is
                // about to) or we are inside the window between schedule() and the hand-over.
                // Both mean the work is about to run — unless the body already finished, in
                // which case the entry is a completed one and ages out below.
                //
                // This is the ONE state the carrier cannot report on, so it is the one place a
                // clock is still needed: the hand-over follows the scheduling CAS within
                // microseconds, so an entry that STILL has no carrier a whole expiry window
                // later never got one — the thread that claimed the scheduling died before it
                // could build the job. Without this bound that entry would be immortal exactly
                // like the cancelled-while-queued one, just by a rarer route.
                return !done && System.currentTimeMillis() - startedAtMs <= INFLIGHT_EXPIRY_MS;
            }
            return job.getState() != Job.NONE;
        }

        /** Elapsed whole seconds since the job started. */
        public long elapsedSeconds()
        {
            return (System.currentTimeMillis() - startedAtMs) / 1000L;
        }

        /**
         * {@code true} when this entry may be discarded and replaced by a fresh preparation.
         *
         * <p>ONE rule: an entry is replaceable once <b>nothing more will come of waiting on
         * it</b>. Whether that is so is read off the carrying job, not guessed from the clock:
         * <ul>
         *   <li>the job is queued, sleeping or running — the work is in flight, so waiting is
         *       the correct answer and replacing it would only stack a second preparation
         *       behind the per-infobase monitor the first one holds (#357);</li>
         *   <li>the job has left the scheduler without completing — cancelled while it was
         *       still queued, or never scheduled because {@code schedule()} threw — so the
         *       entry will NEVER complete and is replaceable at once;</li>
         *   <li>the job has left the scheduler having completed — the result is worth keeping
         *       for {@link #INFLIGHT_EXPIRY_MS} so a returning caller can still collect it,
         *       and after that the entry ages out.</li>
         * </ul>
         *
         * <p>Age alone was wrong because it evicted honest long-running preparations. Requiring
         * {@code done} was wrong the other way: a job cancelled before it ran has neither
         * {@code done} nor a live carrier, so it fell between the two and became IMMORTAL —
         * every later call for that project and application saw "already started", scheduled no
         * replacement, and returned Pending forever. The carrier's own state is the single
         * signal that separates all three cases.
         */
        public boolean isExpired()
        {
            if (isCarrierAlive())
            {
                return false;
            }
            return !done || System.currentTimeMillis() - startedAtMs > INFLIGHT_EXPIRY_MS;
        }
    }

    /**
     * In-flight preparation map. Keyed by everything that decides WHAT a preparation does:
     * {@link #prepKeyFor(String, String)} (the same NUL-joined project+application string as
     * {@link #KEY_LOCKS}), the external-changes policy, and the canonical update scope. That key
     * is built by {@code RunYaxunitTestsTool.PrepRequest.prepKey()} FROM the request the
     * preparation consumes, so it cannot describe a preparation other than the one it guards.
     *
     * <p>Entries are created via {@link ConcurrentMap#computeIfAbsent}; the
     * thread that wins the {@link PrepInFlight#started} CAS schedules the
     * background Job while every other concurrent thread awaits
     * {@link PrepInFlight#latch} on the same entry. Entries for completed,
     * error'd, or timed-out preps expire after {@link #INFLIGHT_EXPIRY_MS} and
     * are replaced atomically on the next access for the same key.
     *
     * <p>Public solely for access from the background Job lambda inside
     * {@code RunYaxunitTestsTool} — not part of the general API.
     */
    public static final ConcurrentMap<String, PrepInFlight> PREP_INFLIGHT = new ConcurrentHashMap<>(); // NOSONAR intentional process-wide mutable static (cache/registry)

    /**
     * Returns (or creates) a preparation lock key identical in format to
     * {@link #lockFor(String, String)} but returned as a {@code String} so it can
     * be used both as a map key and as the argument to
     * {@code lockFor(projectName, applicationId)}.
     */
    public static String prepKeyFor(String projectName, String applicationId)
    {
        return (projectName != null ? projectName : "") //$NON-NLS-1$
            + '\u0000' + (applicationId != null ? applicationId : ""); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** Production default for {@link #syncSettleWindowMs}: 5 seconds. */
    static final long DEFAULT_SYNC_SETTLE_WINDOW_MS = 5000L;

    /** Production default for {@link #syncApplyTimeoutMs}: 120 seconds. */
    static final long DEFAULT_SYNC_APPLY_TIMEOUT_MS = 120_000L;

    /** Production default for {@link #syncPollIntervalMs}: 500 ms. */
    static final long DEFAULT_SYNC_POLL_INTERVAL_MS = 500L;

    /**
     * Bounded window (ms) during which, right after a forced derived-data
     * recompute, we wait for EDT's {@link ApplicationEventType#UPDATE_STATE_CHANGED}
     * event even though {@link IApplicationManager#getUpdateState} currently reads
     * {@link ApplicationUpdateState#UPDATED}, so a lagging {@code …UPDATE_REQUIRED}
     * desync flag pushed by that event has a chance to surface before we decide
     * "no update needed" (the cached {@code getUpdateState} flag lags
     * the just-regenerated extension {@code .cfe}, so an entry short-circuit on a
     * stale {@code UPDATED} skips the update and the run executes a stale IB).
     *
     * <p>Mutable only so unit tests can shrink the timing windows for speed and
     * determinism (see {@link #setSyncTimingsForTest}); production code never
     * reassigns it.
     */
    static volatile long syncSettleWindowMs = DEFAULT_SYNC_SETTLE_WINDOW_MS;

    /**
     * Generous upper bound (ms) for blocking until the infobase has actually
     * applied the configuration/extension changes — i.e. an
     * {@link ApplicationEventType#UPDATE_STATE_CHANGED} event reports (or
     * {@link IApplicationManager#getUpdateState} confirms)
     * {@link ApplicationUpdateState#UPDATED} after we issue
     * {@link IApplicationManager#update}. {@code update(...)} may return before
     * the DB application completes (async / {@code BEING_UPDATED}), so awaiting
     * the event is the real gate that prevents starting a run against a
     * not-yet-applied IB.
     *
     * <p>Mutable only for tests (see {@link #setSyncTimingsForTest}).
     */
    static volatile long syncApplyTimeoutMs = DEFAULT_SYNC_APPLY_TIMEOUT_MS;

    /**
     * Re-check interval (ms) used as a safety net inside the event-driven await:
     * even while blocked on the listener latch, we wake every {@code syncPollIntervalMs}
     * to re-read {@link IApplicationManager#getUpdateState} once, in case an event
     * was missed (e.g. fired between the initial read and listener registration).
     * Half a second balances responsiveness against churn; the primary signal is
     * the {@link ApplicationEventType#UPDATE_STATE_CHANGED} event, not this poll.
     *
     * <p>Mutable only for tests (see {@link #setSyncTimingsForTest}).
     */
    static volatile long syncPollIntervalMs = DEFAULT_SYNC_POLL_INTERVAL_MS;

    /**
     * Test hook: overrides the infobase-sync timing windows so unit tests run
     * fast and deterministically. Not part of the public API.
     */
    static void setSyncTimingsForTest(long settleWindowMs, long applyTimeoutMs, long pollIntervalMs)
    {
        syncSettleWindowMs = settleWindowMs;
        syncApplyTimeoutMs = applyTimeoutMs;
        syncPollIntervalMs = pollIntervalMs;
    }

    /** Test hook: restores the production sync timing windows. */
    static void resetSyncTimingsForTest()
    {
        syncSettleWindowMs = DEFAULT_SYNC_SETTLE_WINDOW_MS;
        syncApplyTimeoutMs = DEFAULT_SYNC_APPLY_TIMEOUT_MS;
        syncPollIntervalMs = DEFAULT_SYNC_POLL_INTERVAL_MS;
    }

    /**
     * Classification of an {@link ApplicationUpdateState} from the perspective
     * of "is the infobase in sync with the (recomputed) project/extension
     * configuration?". This is the same notion that raises EDT's interactive
     * "Update database?" dialog. Kept as a small pure helper so the
     * synced / needs-update / in-progress decision is unit-testable without an
     * EDT runtime.
     */
    enum SyncCategory
    {
        /** Infobase matches the project: {@link ApplicationUpdateState#UPDATED}. */
        SYNCED,
        /**
         * Infobase is out of sync and a (full or incremental) update is
         * required: {@link ApplicationUpdateState#INCREMENTAL_UPDATE_REQUIRED}
         * or {@link ApplicationUpdateState#FULL_UPDATE_REQUIRED}.
         */
        NEEDS_UPDATE,
        /** An update is running right now: {@link ApplicationUpdateState#BEING_UPDATED}. */
        IN_PROGRESS,
        /**
         * State is {@link ApplicationUpdateState#UNKNOWN} (or {@code null}).
         * Treated conservatively as "not yet known to be synced" so the caller
         * keeps waiting / does not claim a stale-green success.
         */
        UNKNOWN
    }

    /**
     * Classifies an {@link ApplicationUpdateState} into a {@link SyncCategory}.
     * Pure and null-safe ({@code null} → {@link SyncCategory#UNKNOWN}).
     */
    static SyncCategory classify(ApplicationUpdateState state)
    {
        if (state == null)
        {
            return SyncCategory.UNKNOWN;
        }
        switch (state)
        {
        case UPDATED:
            return SyncCategory.SYNCED;
        case INCREMENTAL_UPDATE_REQUIRED:
        case FULL_UPDATE_REQUIRED:
            return SyncCategory.NEEDS_UPDATE;
        case BEING_UPDATED:
            return SyncCategory.IN_PROGRESS;
        case UNKNOWN:
        default:
            return SyncCategory.UNKNOWN;
        }
    }

    /** {@code true} iff {@code state} means the IB is in sync (no update needed). */
    static boolean isSynced(ApplicationUpdateState state)
    {
        return classify(state) == SyncCategory.SYNCED;
    }

    /** {@code true} iff {@code state} means the IB requires a (full/incremental) update. */
    static boolean needsUpdate(ApplicationUpdateState state)
    {
        return classify(state) == SyncCategory.NEEDS_UPDATE;
    }

    /** {@code true} iff an update is currently in progress for the IB. */
    static boolean isInProgress(ApplicationUpdateState state)
    {
        return classify(state) == SyncCategory.IN_PROGRESS;
    }

    /**
     * Set of {@link ILaunch} instances that any MCP tool currently owns via
     * the auto-chain. The auto-chain will refuse to terminate any launch in
     * this set — instead it returns an error suggesting the caller wait or
     * call {@code terminate_launch} explicitly. Both {@code run_yaxunit_tests}
     * and {@code debug_yaxunit_tests} register their spawned launches here so
     * concurrent calls to either tool against the same IB protect each other.
     *
     * <p>Identity-equals is intentional: Eclipse {@code Launch} (the default
     * {@link ILaunch} implementation) inherits {@code Object.equals}, and we
     * register exactly the instance returned by {@code workingCopy.launch()}.
     * Terminated entries are pruned lazily inside {@link #prepareForFreshLaunch}.
     */
    private static final Set<ILaunch> OWNED_LAUNCHES = ConcurrentHashMap.newKeySet();

    private LaunchLifecycleUtils()
    {
        // Utility class
    }

    /**
     * Registers a launch as owned by the auto-chain. After this call,
     * {@link #prepareForFreshLaunch} will refuse to terminate it — pass the
     * launch through {@code terminate_launch} explicitly to stop it.
     *
     * <p>Callers must invoke this with the exact {@link ILaunch} reference
     * returned by {@code workingCopy.launch()} so identity-equals lookups
     * inside the auto-chain work.
     */
    public static void registerOwnedLaunch(ILaunch launch)
    {
        if (launch != null)
        {
            OWNED_LAUNCHES.add(launch);
        }
    }

    /**
     * Removes a launch from the owned registry. Optional — terminated launches
     * are pruned automatically on the next {@link #prepareForFreshLaunch} call.
     */
    public static void unregisterOwnedLaunch(ILaunch launch)
    {
        if (launch != null)
        {
            OWNED_LAUNCHES.remove(launch);
        }
    }

    /**
     * @return {@code true} when {@code launch} is currently registered as owned by
     *     an MCP tool (identity-equals lookup — see {@link #registerOwnedLaunch});
     *     {@code false} for {@code null}
     */
    static boolean isOwnedLaunch(ILaunch launch)
    {
        return launch != null && OWNED_LAUNCHES.contains(launch);
    }

    /**
     * One {@code project + applicationId} pair's launch lock: the mutual exclusion that serialises
     * the auto-chain (terminate + update + spawn) across MCP tools.
     *
     * <p>A {@link ReentrantLock}, not a monitor. A thread parked in {@code synchronized} takes no
     * deadline and cannot be interrupted, so a holder wedged inside a platform operation would park
     * every other participant forever. Its monitor is deliberately NOT part of the API:
     * {@code synchronized} on this object would exclude nothing, because every real participant
     * holds {@link #lock} instead.
     *
     * <p>Reentrant on purpose — a caller may already hold this lock around its own spawn sequence
     * when the code below it re-enters through {@link LaunchLifecycleUtils#prepareForFreshLaunch}.
     * Every acquisition therefore needs its own {@code try}/{@code finally} {@link #unlock()}.
     * A re-entrant acquisition cannot be refused as {@link Acquisition#CONTENDED} — the hold count
     * is checked before any waiting — but reentrancy alone does NOT make it infallible: the timed
     * {@code tryLock} raises on a PENDING interrupt before it looks at the hold count, which is
     * why {@link #tryAcquire} takes and restores that flag itself.
     */
    public static final class LaunchLock
    {
        private final ReentrantLock lock = new ReentrantLock();

        LaunchLock()
        {
            // Independent recovery guards reuse the same acquisition protocol.
        }

        /**
         * Acquires this lock, waiting at most {@code timeoutMs}.
         *
         * <p>A caller that arrives ALREADY interrupted still attempts the acquisition, exactly as
         * the {@code synchronized} this replaced did. Measured, not assumed:
         * {@code ReentrantLock.tryLock(long, TimeUnit)} opens with
         * {@code if (Thread.interrupted()) throw new InterruptedException()} — before it looks at
         * the lock at all, and before the hold count that makes a re-entrant acquisition free — so
         * a pending flag would refuse in ~0 ms and the caller would report a contender that does
         * not exist AND skip its guarded work. The flag is therefore taken here and restored in the
         * {@code finally}, the same dance {@code ApplicationSupport.readBounded} does one file over
         * and for the same reason.
         *
         * <p>With a {@code monitor} the wait is sliced into
         * {@link LaunchLifecycleUtils#LOCK_WAIT_SLICE_MS} pieces against a monotonic
         * {@code nanoTime} deadline so cancellation is honoured promptly. Without one there is
         * nothing to re-check between slices, so the wait is a single timed {@code tryLock} — a
         * 15-minute bound would otherwise cost ~9000 timed acquisitions and their queue churn.
         *
         * @param timeoutMs the bound on the wait; a non-positive value means one attempt only
         * @param monitor cancellation source polled between slices (may be {@code null})
         * @return how the acquisition ended; on {@link Acquisition#ACQUIRED} the lock is held by
         *     the calling thread and must be released with {@link #unlock()}
         */
        public Acquisition tryAcquire(long timeoutMs, IProgressMonitor monitor)
        {
            boolean interrupted = Thread.interrupted();
            try
            {
                return acquireWithin(timeoutMs, monitor);
            }
            catch (InterruptedException e)
            {
                interrupted = true;
                return Acquisition.INTERRUPTED;
            }
            finally
            {
                if (interrupted)
                {
                    Thread.currentThread().interrupt();
                }
            }
        }

        /** The acquisition proper, run with the caller's interrupt flag already taken. */
        private Acquisition acquireWithin(long timeoutMs, IProgressMonitor monitor)
            throws InterruptedException
        {
            long remainingNanos = TimeUnit.MILLISECONDS.toNanos(Math.max(0L, timeoutMs));
            if (monitor == null)
            {
                return lock.tryLock(remainingNanos, TimeUnit.NANOSECONDS)
                    ? Acquisition.ACQUIRED : Acquisition.CONTENDED;
            }
            long deadline = System.nanoTime() + remainingNanos;
            do
            {
                if (monitor.isCanceled())
                {
                    return Acquisition.CANCELLED;
                }
                long waitNanos = Math.min(remainingNanos,
                    TimeUnit.MILLISECONDS.toNanos(LOCK_WAIT_SLICE_MS));
                if (lock.tryLock(waitNanos, TimeUnit.NANOSECONDS))
                {
                    return Acquisition.ACQUIRED;
                }
                remainingNanos = deadline - System.nanoTime();
            }
            while (remainingNanos > 0L);
            return Acquisition.CONTENDED;
        }

        /** Releases one acquisition made by {@link #tryAcquire} on the calling thread. */
        public void unlock()
        {
            lock.unlock();
        }

        /** @return whether the calling thread currently holds this lock */
        public boolean isHeldByCurrentThread()
        {
            return lock.isHeldByCurrentThread();
        }
    }

    /** Launch refuses a busy infobase promptly instead of waiting behind a potentially hours-long load. */
    public static final long LAUNCH_LOCK_TIMEOUT_MS = 1_000L;

    /**
     * One calling thread's admission through preparation or the launch delegate, never client lifetime.
     *
     * <p>It holds two things until it is closed: the infobase lock, and a {@link PublicationAdmission} - a
     * launch updates the infobase on the way (the preflight, or EDT's delegate inside the launch Job), so a
     * base project change of the launched project or of its base is refused for as long as the operation
     * lives, and the operation is refused while such a change holds them.
     */
    public static final class LaunchOperation implements AutoCloseable
    {
        private final LaunchLock lock;
        private final PublicationAdmission.Publication publication;
        private final String error;

        private LaunchOperation(LaunchLock lock, String error)
        {
            this(lock, null, error);
        }

        private LaunchOperation(LaunchLock lock, PublicationAdmission.Publication publication, String error)
        {
            this.lock = lock;
            this.publication = publication;
            this.error = error;
        }

        public String error() { return error; }

        @Override
        public void close()
        {
            try
            {
                if (publication != null) { publication.close(); }
            }
            finally
            {
                if (lock != null) { lock.unlock(); }
            }
        }
    }

    /**
     * Acquires the canonical infobase lock and names any background update blocking this launch; then takes
     * the launch's admission against a base project change, refusing while one is in progress.
     */
    public static LaunchOperation tryLaunchOperation(String projectName, String applicationId)
    {
        if (projectName == null || projectName.isBlank() || applicationId == null || applicationId.isBlank())
        {
            return new LaunchOperation(null, "The launch target's project/application could not be resolved. "
                + "Check list_configurations and get_applications before retrying launch.");
        }
        LaunchLock lock = lockFor(projectName, applicationId);
        boolean reentrant = lock.isHeldByCurrentThread();
        Acquisition acquisition = lock.tryAcquire(LAUNCH_LOCK_TIMEOUT_MS, null);
        String jobId = ApplicationUpdateJobs.shared().runningJobId(projectName, applicationId);
        String update = jobId == null ? "" : "update_database job " + jobId
            + " is loading the configuration into this infobase; poll get_job_status and launch after it finishes.";
        if (!acquisition.acquired())
        {
            return new LaunchOperation(null, lockNotAcquiredMessage(acquisition, projectName,
                applicationId, LAUNCH_LOCK_TIMEOUT_MS) + " "
                + (update.isEmpty() ? "Wait for that operation to finish and retry launch." : update));
        }
        if (!reentrant && jobId != null)
        {
            lock.unlock();
            return new LaunchOperation(null, update);
        }
        // Counted, so the re-entrant acquisition of a dispatch nested in its caller's operation is admitted too:
        // no base change can have reserved the project while the outer admission is held.
        PublicationAdmission.Publication publication = PublicationAdmission.shared().admitReading(
            () -> PublicationScope.ofName(projectName), "a launch of application '" + applicationId //$NON-NLS-1$
                + "' in project '" + projectName + "'"); //$NON-NLS-1$ //$NON-NLS-2$
        if (!publication.admitted())
        {
            lock.unlock();
            return new LaunchOperation(null, PublicationAdmission.refusal(publication.reservedBy(), projectName)
                + " Nothing was launched."); //$NON-NLS-1$
        }
        return new LaunchOperation(lock, publication, null);
    }

    /**
     * How one {@link LaunchLock#tryAcquire} ended. Not a boolean: the three failures have nothing
     * in common for the caller's message, and reporting an interruption or a cancellation as
     * contention names a rival operation that was never established to exist.
     */
    public enum Acquisition
    {
        /** The lock is held by the calling thread and must be released with {@code unlock()}. */
        ACQUIRED,
        /** The deadline elapsed with another thread holding the lock. */
        CONTENDED,
        /** The calling thread was interrupted; nothing was acquired and no contender was seen. */
        INTERRUPTED,
        /** The caller's progress monitor was cancelled; nothing was acquired. */
        CANCELLED;

        /** @return whether the lock is now held by the calling thread */
        public boolean acquired()
        {
            return this == ACQUIRED;
        }
    }

    /**
     * Shared, named diagnosis for a {@link #lockFor} acquisition that did NOT succeed. Each site
     * appends what it did NOT do and how to retry.
     *
     * @param outcome the failed acquisition (never {@link Acquisition#ACQUIRED})
     * @param projectName the project whose lock was wanted (may be {@code null})
     * @param applicationId the application whose lock was wanted (may be {@code null})
     * @param timeoutMs the bound that was given to the acquisition
     * @return the sentence naming the reason, never {@code null}
     * @throws IllegalArgumentException for {@link Acquisition#ACQUIRED} — there is no failure to
     *     diagnose, and wording one would invent a rival operation
     */
    public static String lockNotAcquiredMessage(Acquisition outcome, String projectName,
        String applicationId, long timeoutMs)
    {
        switch (outcome)
        {
            case CONTENDED:
                return lockUnavailableMessage(projectName, applicationId, timeoutMs);
            case INTERRUPTED:
                return lockPrefix(projectName, applicationId)
                    + "was not acquired because this call was interrupted (EDT-MCP is stopping, " //$NON-NLS-1$
                    + "or the background job was cancelled). No other operation was found holding " //$NON-NLS-1$
                    + "the infobase."; //$NON-NLS-1$
            case CANCELLED:
                return lockPrefix(projectName, applicationId)
                    + "was not acquired because the operation was cancelled while waiting for it. " //$NON-NLS-1$
                    + "No other operation was found holding the infobase."; //$NON-NLS-1$
            default:
                throw new IllegalArgumentException(
                    "A successful acquisition has no failure to diagnose"); //$NON-NLS-1$
        }
    }

    /** The shared opening naming the lock every {@link #lockNotAcquiredMessage} branch reports on. */
    private static String lockPrefix(String projectName, String applicationId)
    {
        return "The launch lock for application '" //$NON-NLS-1$
            + (applicationId != null ? applicationId : UNKNOWN_LABEL) + "' in project '" //$NON-NLS-1$
            + (projectName != null ? projectName : UNKNOWN_LABEL) + "' "; //$NON-NLS-1$
    }

    /**
     * The {@link Acquisition#CONTENDED} diagnosis: the deadline elapsed with somebody else holding
     * the lock. Reachable through {@link #lockNotAcquiredMessage}, which is what call sites use —
     * this wording must never stand in for an interrupted or cancelled acquisition.
     *
     * @param projectName the project whose lock was contended (may be {@code null})
     * @param applicationId the application whose lock was contended (may be {@code null})
     * @param timeoutMs the bound that elapsed
     * @return the sentence naming the reason, never {@code null}
     */
    public static String lockUnavailableMessage(String projectName, String applicationId,
        long timeoutMs)
    {
        return lockPrefix(projectName, applicationId)
            + "did not become available within " + describeLockTimeout(timeoutMs) //$NON-NLS-1$
            + ": another operation on that infobase (a database update, a launch, a test run or " //$NON-NLS-1$
            + "an infobase_sessions list/terminate) is still holding it."; //$NON-NLS-1$
    }

    /**
     * Renders a lock deadline for {@link #lockUnavailableMessage}: whole minutes, else seconds,
     * else milliseconds. The last case keeps a sub-second bound from reading as "0 seconds".
     */
    static String describeLockTimeout(long timeoutMs)
    {
        long millis = Math.max(0L, timeoutMs);
        long seconds = millis / 1000L;
        if (seconds >= 60L && seconds % 60L == 0L)
        {
            long minutes = seconds / 60L;
            return minutes + (minutes == 1L ? " minute" : " minutes"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (seconds >= 1L)
        {
            return seconds + (seconds == 1L ? " second" : " seconds"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return millis + " ms"; //$NON-NLS-1$
    }

    /**
     * Runs test coordination while holding the PRODUCTION launch lock, so a test can pin what a
     * contended acquisition does. Mirrors {@code holdRecoveryLockForTest} in
     * {@link StandaloneServerStateRecovery}.
     */
    static void holdLockForTest(String projectName, String applicationId, Runnable action)
    {
        LaunchLock lock = lockFor(projectName, applicationId);
        Acquisition acquisition = lock.tryAcquire(5_000L, null);
        if (!acquisition.acquired())
        {
            throw new IllegalStateException(
                "The test launch lock could not be acquired: " + acquisition); //$NON-NLS-1$
        }
        try
        {
            action.run();
        }
        finally
        {
            lock.unlock();
        }
    }

    /**
     * Returns the lock that serialises {@link #prepareForFreshLaunch} for the given
     * {@code project + applicationId} pair. Callers that also need the same lock around their own
     * pre-launch steps (e.g. updating a working copy) acquire it with
     * {@link LaunchLock#tryAcquire} and release it in a {@code finally}.
     *
     * <p>The internal key uses a NUL ({@code \u0000}) separator because
     * Eclipse project names may contain spaces and other printable characters,
     * which would otherwise allow keys to collide (e.g. {@code project="My",
     * appId="Project x"} vs {@code project="My Project", appId="x"}).
     */
    public static LaunchLock lockFor(String projectName, String applicationId)
    {
        String key = (projectName != null ? projectName : "") //$NON-NLS-1$
            + "\u0000" + (applicationId != null ? applicationId : ""); //$NON-NLS-1$ //$NON-NLS-2$
        return KEY_LOCKS.computeIfAbsent(key, k -> new LaunchLock());
    }

    /**
     * Result of {@link #prepareForFreshLaunch}. Either {@code ok=true} (caller
     * may proceed with the launch) or {@code ok=false} with a populated
     * {@link #error} (caller must abort).
     */
    public static final class PreLaunchResult
    {
        private final boolean ok;
        private final int terminatedCount;
        private final String error;

        private PreLaunchResult(boolean ok, int terminatedCount, String error)
        {
            this.ok = ok;
            this.terminatedCount = terminatedCount;
            this.error = error;
        }

        public boolean isOk()
        {
            return ok;
        }

        public int getTerminatedCount()
        {
            return terminatedCount;
        }

        public String getError()
        {
            return error;
        }

        /**
         * Returns a single-line human-readable summary, suitable for inclusion in
         * a Markdown report or a JSON {@code preLaunch} field.
         */
        public String summary()
        {
            if (!ok)
            {
                return "failed: " + error; //$NON-NLS-1$
            }
            if (terminatedCount == 0)
            {
                return "no-op (no live launch held the lock; DB ready)"; //$NON-NLS-1$
            }
            return "terminated " + terminatedCount //$NON-NLS-1$
                + " live launch" + (terminatedCount == 1 ? "" : "es") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "; DB ready"; //$NON-NLS-1$
        }
    }

    /**
     * Polls until {@link ILaunch#isTerminated} or the timeout elapses.
     *
     * @return {@code true} if the launch is terminated after the call
     */
    public static boolean waitForTerminated(ILaunch launch, long maxMillis)
    {
        long deadline = System.currentTimeMillis() + maxMillis;
        while (System.currentTimeMillis() < deadline)
        {
            if (launch.isTerminated())
            {
                return true;
            }
            try
            {
                Thread.sleep(LaunchConfigUtils.LAUNCH_POLL_INTERVAL_MS);
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
                return launch.isTerminated();
            }
        }
        return launch.isTerminated();
    }

    /**
     * Politely terminates the given launch and waits up to {@code timeoutSeconds}
     * for it to complete. Does NOT escalate to {@code IProcess.terminate()};
     * callers that need force-kill semantics should use {@code terminate_launch}
     * directly.
     *
     * @return {@code true} if the launch is terminated after the call
     */
    public static boolean terminateAndWait(ILaunch launch, int timeoutSeconds)
    {
        if (launch == null)
        {
            return true;
        }
        if (launch.isTerminated())
        {
            return true;
        }
        try
        {
            launch.terminate();
        }
        catch (DebugException e)
        {
            Activator.logError("Error initiating launch termination", e); //$NON-NLS-1$
            return false;
        }
        return waitForTerminated(launch, Math.max(1, timeoutSeconds) * 1000L);
    }

    /**
     * Waits for the incremental build and derived-data computations of the
     * launch's project <em>and every extension project that depends on it</em>
     * to settle before the pre-launch DB update runs.
     *
     * <p>This closes a stale-extension race: after a test module inside an
     * <strong>extension</strong> ({@code .cfe}) is edited, EDT schedules an
     * asynchronous incremental rebuild of that extension. The rebuild lives in a
     * <em>separate</em> {@link IProject} from the launch's configuration project,
     * so the application's update state can read "ready" while the extension is
     * still being rebuilt and exported. The pre-launch update then either no-ops
     * or pushes the stale {@code .cfe} into the infobase, so the first test run
     * executes the old extension and a freshly added test is silently missing —
     * only a second run (after the rebuild settled) picks it up.
     *
     * <p>Thin wrapper over {@link #recomputeAndSettle(Collection)} for the full
     * launch-project-plus-extensions scope, preserved so existing callers/tests
     * keep working. Prefer {@link #recomputeAndSettle(Collection)} +
     * {@link #resolveUpdateScope(IProject, String)} for a narrowable scope.
     *
     * @param launchProject the configuration project the launch targets
     */
    public static void waitForLaunchBuildSettled(IProject launchProject)
    {
        if (launchProject == null || !launchProject.exists() || !launchProject.isOpen())
        {
            return;
        }
        recomputeAndSettle(collectLaunchAndExtensionProjects(launchProject));
    }

    /**
     * Forces a derived-data recompute of the given projects and then waits for the
     * workspace build and per-project derived data to settle, so a freshly edited
     * <strong>extension</strong> ({@code .cfe}) is regenerated and exported to disk
     * before the pre-launch DB update reads the application's update state.
     *
     * <p>This is the FORCE lever the stale-extension fix needs. The previous pre-launch chain
     * only <em>waited</em> for derived data, but the wait returns immediately when
     * nothing is scheduled — so a stale extension {@code .cfe} was never
     * regenerated and {@code appManager.update(...)} simply consumed the existing
     * (stale) export artifact. {@link IDerivedDataManager#recomputeAll()} — EDT's
     * forced derived-data recompute — forces the extension's model, and thus its
     * {@code .cfe}, to be rebuilt before the update.
     *
     * <p>Sequence:
     * <ol>
     *   <li>schedule {@code recomputeAll()} for EVERY project first (so all rebuilds
     *       are queued before we start blocking on any of them);</li>
     *   <li>drain the workspace-wide build job families once via
     *       {@link BuildUtils#waitForBuildJobs};</li>
     *   <li>wait on each project's derived data via {@link BuildUtils#waitForDerivedData}.</li>
     * </ol>
     *
     * <p>Null-safe and defensive: a {@code null}/closed project, or unavailable EDT
     * services ({@code IDtProjectManager}, {@code IDerivedDataManagerProvider}, the
     * per-project {@code IDtProject} or {@code IDerivedDataManager}), make the
     * recompute a per-project no-op. Nothing here is allowed to throw into the
     * launch hot path — failures are logged and the loop continues.
     *
     * @param projects projects to force-recompute and settle (may be {@code null} or
     *            contain {@code null}/closed entries — all skipped)
     */
    public static void recomputeAndSettle(Collection<IProject> projects)
    {
        if (projects == null || projects.isEmpty())
        {
            return;
        }

        // Phase 1: schedule a forced recompute for every open project up front,
        // so all extension rebuilds are queued before we start blocking, via the
        // standard IDtProjectManager -> IDerivedDataManagerProvider ->
        // IDerivedDataManager.recomputeAll() chain.
        for (IProject project : projects)
        {
            if (project == null || !project.exists() || !project.isOpen())
            {
                continue;
            }
            if (!forceRecompute(project))
            {
                // The recompute did not run (no EDT service, or it threw and was
                // swallowed above). Keep the project dirty so the preparation
                // cannot certify content that was never regenerated: markPrepared's
                // conditional remove then fails and the marker is erased.
                PreLaunchChangeTracker.markDirty(project.getName());
                Activator.logInfo("Pre-launch: recompute did not run for " //$NON-NLS-1$
                    + project.getName() + " - it stays dirty for the next launch"); //$NON-NLS-1$
            }
        }

        // Phase 2: drain the workspace-wide build job families once. This is not
        // project-scoped, so it covers the extension's incremental rebuild
        // regardless of which project owns it.
        BuildUtils.waitForBuildJobs(new NullProgressMonitor());

        // Phase 3: wait on each project's derived data so the recomputed model
        // (and the regenerated .cfe) is fully exported before the DB update runs.
        for (IProject project : projects)
        {
            if (project == null || !project.exists() || !project.isOpen())
            {
                continue;
            }
            BuildUtils.waitForDerivedData(project);
        }
    }

    /**
     * Forces a derived-data recompute for a single open project via the standard
     * {@code IDtProjectManager -> IDerivedDataManagerProvider -> IDerivedDataManager}
     * chain. Any missing EDT service makes this a no-op for the project, and a
     * {@link RuntimeException} is logged and swallowed — a recompute failure must
     * never abort the launch hot path.
     *
     * <p>It must, however, never be MISTAKEN FOR A DONE recompute: the caller marks
     * a project whose recompute did not run as dirty again, so the preparation
     * cannot record this content state as prepared and the next launch retries.
     * Without that, a swallowed failure plus a lagging {@code UPDATED} would store a
     * "prepared" marker for sources that were never regenerated, and every later
     * launch — in this session and in every future one — would ship the stale
     * {@code .cfe}.
     *
     * @param project an open project (callers guard {@code null}/closed projects)
     * @return {@code true} when {@code recomputeAll()} was actually issued
     */
    private static boolean forceRecompute(IProject project)
    {
        try
        {
            IDerivedDataManager ddManager = BuildUtils.resolveDerivedDataManager(project);
            if (ddManager == null)
            {
                return false;
            }
            Activator.logInfo("Pre-launch: forcing derived-data recompute for project: " //$NON-NLS-1$
                + project.getName());
            ddManager.recomputeAll();
            return true;
        }
        catch (RuntimeException e)
        {
            // A recompute failure must never abort the launch — log and move on.
            Activator.logError("Error forcing derived-data recompute for " //$NON-NLS-1$
                + project.getName(), e);
            return false;
        }
    }

    /**
     * Takes the persistent fingerprint/generation snapshot, then drains EDT's existing
     * incremental contexts. POST_CHANGE registers changed resources directly with the derived-data
     * manager even with auto-build disabled; waiting processes those contexts and their dependent
     * segments without enrolling unrelated forms. No explicit segment ids are needed.
     *
     * <p>Only dirty extensions retain the full recompute required to regenerate their .cfe.
     * Unchanged projects retain the persisted-fingerprint fast path across EDT restarts.
     * The caller marks the snapshot prepared only after the infobase update succeeds.
     *
     * @param projects the resolved update scope
     * @return the snapshot captured before any preparation work
     * @throws IllegalStateException if preparation cannot prove derived-data completion
     */
    public static PrepareSnapshot recomputeAndSettleIfDirty(Collection<IProject> projects)
    {
        return recomputeAndSettleIfDirty(projects, phase -> {
            // No sink: the caller does not report progress.
        });
    }

    /**
     * Same contract as {@link #recomputeAndSettleIfDirty(Collection)}, additionally publishing
     * the stage it is entering to {@code phaseSink}.
     *
     * <p>The sink is fed from HERE, not from the caller, because this is where the gate decides.
     * {@link #PHASE_RECOMPUTE} is published only for dirty extensions and {@link #PHASE_SETTLE}
     * for the incremental drain, so a label can only name work this call is really about to do. A
     * caller publishing "recompute" before handing the scope over would be guessing, and it
     * guessed wrong for every unchanged project — the whole of #310.
     *
     * @param projects scope after {@link #resolveUpdateScope} has been applied
     *            (may be {@code null} or empty — returns empty snapshot, publishes nothing)
     * @param phaseSink receives the label of each stage as it is entered; never {@code null}
     * @return the snapshot taken before the recompute (see the single-argument overload)
     */
    public static PrepareSnapshot recomputeAndSettleIfDirty(Collection<IProject> projects,
            Consumer<String> phaseSink)
    {
        // Take the snapshot BEFORE the recompute so any change arriving during
        // the recompute stores a HIGHER generation in DIRTY; markPrepared's
        // conditional remove will then leave that entry in place.
        PrepareSnapshot snapshot = PreLaunchChangeTracker.snapshot(projects);

        if (projects == null || projects.isEmpty())
        {
            return snapshot;
        }

        List<IProject> open = new ArrayList<>();
        List<IProject> fullRecompute = new ArrayList<>();
        for (IProject project : projects)
        {
            if (project == null || !project.exists() || !project.isOpen())
            {
                continue;
            }
            if (!snapshot.hasSynchronizedSources(project))
            {
                throw preparationIncomplete(project);
            }
            open.add(project);
            if (snapshot.isDirty(project))
            {
                IV8Project v8Project = ExtensionOriginUtils.resolveV8Project(project);
                if (v8Project instanceof IExtensionProject)
                {
                    fullRecompute.add(project);
                }
                else if (!(v8Project instanceof IConfigurationProject))
                {
                    // An unavailable project kind cannot prove an extension's .cfe is fresh.
                    throw preparationIncomplete(project);
                }
            }
        }

        boolean changed = open.stream().anyMatch(snapshot::isDirty);
        if (!changed)
        {
            Activator.logInfo("Pre-launch: all " + open.size() //$NON-NLS-1$
                + " project(s) up-to-date — skipping recompute"); //$NON-NLS-1$
        }
        else
        {
            Activator.logInfo("Pre-launch: draining incremental derived data; forced recompute only for extensions: [" //$NON-NLS-1$
                + fullRecompute.stream().map(IProject::getName).collect(Collectors.joining(", ")) + "]"); //$NON-NLS-1$ //$NON-NLS-2$
        }

        if (!fullRecompute.isEmpty())
        {
            phaseSink.accept(PHASE_RECOMPUTE);
            for (IProject project : fullRecompute)
            {
                if (!forceRecompute(project))
                {
                    throw preparationIncomplete(project);
                }
            }
        }
        if (!open.isEmpty())
        {
            phaseSink.accept(PHASE_SETTLE);
            BuildUtils.waitForBuildJobs(new NullProgressMonitor());
        }
        for (IProject project : open)
        {
            if (!BuildUtils.awaitDerivedData(project))
            {
                throw preparationIncomplete(project);
            }
        }

        return snapshot;
    }

    private static IllegalStateException preparationIncomplete(IProject project)
    {
        PreLaunchChangeTracker.markDirty(project.getName());
        return new IllegalStateException("Pre-launch derived data did not complete for project '" //$NON-NLS-1$
            + project.getName() + "' (source synchronization, project services or computations). " //$NON-NLS-1$
            + "The infobase was not updated. Wait for EDT's project computations to finish and retry; " //$NON-NLS-1$
            + "check the EDT log if the project remains busy."); //$NON-NLS-1$
    }

    /**
     * Canonical form of an {@code updateScope} value: for scopes that pass
     * {@link #validateUpdateScope}, sharing this string means asking {@link #resolveUpdateScope}
     * for the same preparation. The converse does not hold — two scopes can mean the same
     * preparation and still canonicalise apart; the accepted cases are listed below.
     *
     * <p>Exists so a reuse key can carry the scope without splitting requests that mean the same
     * thing. The scope has a real grammar — {@code null}, {@code ""}, {@code "all"} and
     * {@code " ALL "} are one value; {@code "A"} is {@code "extension:A"}; {@code "A,B"} is
     * {@code "B, A"} — so a raw string in a key would be a FALSE MISS: two identical requests
     * would each start their own run. It lives here, next to the resolver and the validator, and
     * is built on the SAME {@link #parseRequestedExtensionNames} grammar, so the key asks the
     * question of the same function the behaviour asks it of instead of re-deriving the answer.
     *
     * <p>The four output spaces are disjoint by construction ({@code "all"},
     * {@code "configuration"}, {@code "extension:<names>"} with a non-empty suffix, and
     * {@code "raw:<value>"}), so no two differently-behaving scopes can canonicalise together:
     * <ul>
     *   <li>{@code null} / blank / {@code all} (case-insensitive) → {@code "all"};</li>
     *   <li>{@code configuration} (case-insensitive) → {@code "configuration"};</li>
     *   <li>a token list that yields at least one requested name → {@code "extension:"} plus the
     *       SORTED, de-duplicated names. Sorted because {@link #resolveUpdateScope} tests
     *       MEMBERSHIP in that set and takes its ordering from the project list, not from the
     *       scope string; names are compared case-SENSITIVELY there, so they are not lowercased
     *       here either;</li>
     *   <li>a token list that yields no name → {@code "raw:"} plus the trimmed input. That branch
     *       always fails {@link #validateUpdateScope}, and the error quotes the caller's own
     *       string, so scopes that are unusable for DIFFERENT reasons ({@code "extension:"} and
     *       {@code ","}) stay apart instead of one caller receiving the other's message. Two
     *       unusable scopes differing only in surrounding whitespace, or two unknown names in a
     *       different order, still share a key and therefore share one failure: the message then
     *       quotes whichever arrived first. That is error TEXT on input that can never launch,
     *       not a run served to the wrong caller.</li>
     * </ul>
     *
     * <p>Deliberately topology-INDEPENDENT: it does not ask the workspace which extension projects
     * exist. That leaves two accepted false misses — {@code "all"} versus {@code "configuration"}
     * for a configuration with no dependent extensions, and {@code "all"} versus a list naming
     * every extension — each costing one extra run and never a wrong report. The alternative,
     * resolving the scope against the live project graph at key time, would make the key change
     * under the caller's feet between a Pending and its retry.
     *
     * @param updateScope the raw {@code updateScope} parameter value (may be {@code null})
     * @return the canonical form; never {@code null}
     */
    public static String canonicalUpdateScope(String updateScope)
    {
        String scope = updateScope != null ? updateScope.trim() : ""; //$NON-NLS-1$
        if (scope.isEmpty() || "all".equalsIgnoreCase(scope)) //$NON-NLS-1$
        {
            return "all"; //$NON-NLS-1$
        }
        if ("configuration".equalsIgnoreCase(scope)) //$NON-NLS-1$
        {
            return "configuration"; //$NON-NLS-1$
        }
        List<String> names = new ArrayList<>(parseRequestedExtensionNames(scope));
        if (names.isEmpty())
        {
            return "raw:" + scope; //$NON-NLS-1$
        }
        Collections.sort(names);
        return "extension:" + String.join(",", names); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Resolves which projects the pre-launch recompute+update should cover, from
     * the optional {@code updateScope} tool parameter.
     * <ul>
     *   <li>{@code null} / empty / {@code "all"} (case-insensitive) → the full list
     *       from {@link #collectLaunchAndExtensionProjects(IProject)} (launch project
     *       first, then its dependent extensions);</li>
     *   <li>{@code "configuration"} (case-insensitive) → just {@code [launchProject]};</li>
     *   <li>{@code "extension:<Name>"} or a comma-separated list of such tokens →
     *       {@code launchProject} PLUS only the dependent extension projects whose
     *       {@link IExtensionProject#getProject()} name equals a requested
     *       {@code <Name>}. The launch (configuration) project is ALWAYS included,
     *       because an extension cannot reach the infobase without its parent
     *       configuration present.</li>
     * </ul>
     *
     * <p>This resolver itself stays lenient about unknown names (the configuration
     * is still returned) so it never empties the recompute scope; the HARD-ERROR
     * contract for typo'd extension names lives in {@link #validateUpdateScope},
     * which {@link #prepareForFreshLaunch} runs FIRST — a silently narrowed scope
     * would skip the recompute of the intended extension and produce the exact
     * stale-green run the {@code updateScope} parameter was built to prevent.
     *
     * <p>Null-safe: a {@code null} {@code launchProject} yields an empty list.
     * The launch (configuration) project is always first in the returned list.
     *
     * @param launchProject the configuration project the launch targets
     * @param updateScope the raw {@code updateScope} parameter value (may be {@code null})
     * @return ordered, de-duplicated project list (configuration first)
     */
    public static List<IProject> resolveUpdateScope(IProject launchProject, String updateScope)
    {
        if (launchProject == null)
        {
            return new ArrayList<>();
        }

        String scope = updateScope != null ? updateScope.trim() : ""; //$NON-NLS-1$
        if (scope.isEmpty() || "all".equalsIgnoreCase(scope)) //$NON-NLS-1$
        {
            return collectLaunchAndExtensionProjects(launchProject);
        }
        if ("configuration".equalsIgnoreCase(scope)) //$NON-NLS-1$
        {
            List<IProject> only = new ArrayList<>();
            only.add(launchProject);
            return only;
        }

        Set<String> requested = parseRequestedExtensionNames(scope);

        Set<IProject> projects = new LinkedHashSet<>();
        projects.add(launchProject);
        if (requested.isEmpty())
        {
            // Scope referenced no parseable extension name — degrade to just the
            // configuration (which is always in scope; whether it is recomputed is still the
            // change gate's decision) rather than the full scope.
            // validateUpdateScope reports this as a hard error to callers that
            // go through prepareForFreshLaunch.
            return new ArrayList<>(projects);
        }
        for (IProject project : collectLaunchAndExtensionProjects(launchProject))
        {
            if (project == null || launchProject.equals(project))
            {
                continue;
            }
            if (requested.contains(project.getName()))
            {
                projects.add(project);
            }
        }
        return new ArrayList<>(projects);
    }

    /**
     * Parses the token list of an {@code updateScope} value (anything other than
     * {@code all}/{@code configuration}) into the set of requested extension
     * project names. Shared grammar for {@link #resolveUpdateScope} and
     * {@link #validateUpdateScope}: tokens are comma-separated; each is either
     * {@code extension:<Name>} (case-insensitive prefix) or a bare {@code <Name>}
     * (tolerated as the same intent). A token with an unrecognised
     * {@code <prefix>:} is kept WHOLE so the validator surfaces it as unknown
     * instead of a typo being silently dropped. Blank tokens and an
     * {@code extension:} with an empty name are skipped. Names are collected
     * case-sensitively (project names are case-sensitive on Linux).
     */
    static Set<String> parseRequestedExtensionNames(String scope)
    {
        Set<String> requested = new LinkedHashSet<>();
        if (scope == null)
        {
            return requested;
        }
        for (String token : scope.split(",")) //$NON-NLS-1$ // NOSONAR intentional multiple loop exits; restructuring with flags would reduce readability
        {
            String trimmed = token.trim();
            if (trimmed.isEmpty())
            {
                continue;
            }
            int colon = trimmed.indexOf(':');
            if (colon >= 0)
            {
                String prefix = trimmed.substring(0, colon).trim();
                String name = trimmed.substring(colon + 1).trim();
                if ("extension".equalsIgnoreCase(prefix)) //$NON-NLS-1$
                {
                    if (!name.isEmpty())
                    {
                        requested.add(name);
                    }
                    continue;
                }
                // Unrecognised "<prefix>:" — keep the whole token so the
                // validator reports it instead of silently dropping a typo.
                requested.add(trimmed);
            }
            else
            {
                requested.add(trimmed);
            }
        }
        return requested;
    }

    /**
     * Validates an {@code updateScope} value against the launch project's actual
     * dependent extension projects. Unknown extension names are a HARD ERROR:
     * silently skipping a typo'd name would narrow the pre-launch recompute and
     * produce the exact stale-green run {@code updateScope} was built to prevent.
     *
     * @param launchProject the configuration project the launch targets
     * @param updateScope the raw {@code updateScope} parameter value (may be {@code null})
     * @return {@code null} when the scope is valid ({@code null}/empty/{@code all}/
     *         {@code configuration} are always valid); otherwise a human-readable
     *         error listing the requested-but-unknown names and the available
     *         extension project names
     */
    public static String validateUpdateScope(IProject launchProject, String updateScope)
    {
        String scope = updateScope != null ? updateScope.trim() : ""; //$NON-NLS-1$
        if (launchProject == null || scope.isEmpty()
            || "all".equalsIgnoreCase(scope) || "configuration".equalsIgnoreCase(scope)) //$NON-NLS-1$ //$NON-NLS-2$
        {
            return null;
        }
        Set<String> requested = parseRequestedExtensionNames(scope);
        if (requested.isEmpty())
        {
            return "updateScope '" + updateScope + "' contains no usable extension name. " //$NON-NLS-1$ //$NON-NLS-2$
                + "Valid values: 'all', 'configuration', or 'extension:<ProjectName>' " //$NON-NLS-1$
                + "(comma-separate several)."; //$NON-NLS-1$
        }
        Set<String> available = new LinkedHashSet<>();
        for (IProject candidate : collectLaunchAndExtensionProjects(launchProject))
        {
            if (candidate != null && !launchProject.equals(candidate))
            {
                available.add(candidate.getName());
            }
        }
        List<String> unknown = new ArrayList<>();
        for (String name : requested)
        {
            if (!available.contains(name))
            {
                unknown.add(name);
            }
        }
        if (unknown.isEmpty())
        {
            return null;
        }
        return unknownExtensionNamesError(unknown, available);
    }

    /**
     * Builds the hard-error message for {@link #validateUpdateScope}: lists the
     * requested-but-unknown extension names AND the available extension project
     * names so the caller can fix the typo without another discovery round-trip.
     */
    static String unknownExtensionNamesError(Collection<String> unknownNames,
            Collection<String> availableNames)
    {
        return "updateScope requests unknown extension project name" //$NON-NLS-1$
            + (unknownNames.size() == 1 ? "" : "s") + ": " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + String.join(", ", unknownNames) //$NON-NLS-1$
            + ". Available extension projects for this configuration: " //$NON-NLS-1$
            + (availableNames.isEmpty() ? "<none>" : String.join(", ", availableNames)) //$NON-NLS-1$ //$NON-NLS-2$
            + ". Names are case-sensitive; fix the 'extension:<Name>' value, or use " //$NON-NLS-1$
            + "'all' / 'configuration'."; //$NON-NLS-1$
    }

    /**
     * Returns the launch's project followed by every open extension project whose
     * parent configuration project is the launch's project. Order is preserved
     * and duplicates removed; the launch project is always first.
     *
     * <p>Extensions are discovered via {@link IV8ProjectManager} —
     * {@link IExtensionProject#getParentProject()} links an extension back to the
     * configuration project it extends. When the project manager is unavailable
     * (headless tests, early startup) the list degrades gracefully to just the
     * launch project, so the build wait is still performed for it.
     */
    static List<IProject> collectLaunchAndExtensionProjects(IProject launchProject)
    {
        Set<IProject> projects = new LinkedHashSet<>();
        projects.add(launchProject);

        IV8ProjectManager projectManager = Activator.getDefault() != null
            ? Activator.getDefault().getV8ProjectManager() : null;
        if (projectManager == null)
        {
            return new ArrayList<>(projects);
        }
        try
        {
            Collection<IExtensionProject> extensions =
                projectManager.getProjects(IExtensionProject.class);
            if (extensions != null)
            {
                for (IExtensionProject extension : extensions)
                {
                    IProject extProject = matchingOpenExtensionProject(extension, launchProject);
                    if (extProject != null)
                    {
                        projects.add(extProject);
                    }
                }
            }
        }
        catch (RuntimeException e)
        {
            // Discovery is best-effort: a failure here must not abort the launch.
            // The workspace-wide build join already drained the extension build; // NOSONAR explanatory comment, not commented-out code
            // we just skip the per-extension derived-data wait.
            Activator.logError("Error collecting extension projects for " //$NON-NLS-1$
                + launchProject.getName(), e);
        }
        return new ArrayList<>(projects);
    }

    /**
     * Returns {@code extension}'s underlying project when it is a non-{@code null}
     * extension whose {@link IExtensionProject#getParentProject() parent} is
     * {@code launchProject} and whose project exists and is open; otherwise
     * {@code null} (the extension is skipped). Pure helper for the discovery loop in
     * {@link #collectLaunchAndExtensionProjects(IProject)} — same skip/keep decision
     * the inline {@code continue}/guard chain made.
     */
    private static IProject matchingOpenExtensionProject(IExtensionProject extension,
            IProject launchProject)
    {
        if (extension == null)
        {
            return null;
        }
        IProject parent = extension.getParentProject();
        if (!launchProject.equals(parent))
        {
            return null;
        }
        IProject extProject = extension.getProject();
        if (extProject != null && extProject.exists() && extProject.isOpen())
        {
            return extProject;
        }
        return null;
    }

    /**
     * Resolves the effective application id for a launch: returns {@code applicationId}
     * unchanged when it is set, otherwise falls back to the project's <b>default</b>
     * application id.
     *
     * <p>Needed because a runtime-client launch configuration can be created WITHOUT
     * an explicit application binding (its {@code applicationId} attribute is empty).
     * In that case {@code updateBeforeLaunch} has no target to update, the programmatic
     * pre-launch update fails "Application not found", and the EDT launch delegate then
     * pops its interactive "Update infobase before launch?" modal — which blocks the MCP
     * call. Falling back to the project default (the same application
     * {@code get_applications} reports as {@code defaultApplicationId}) lets the update
     * run headlessly so no dialog appears.
     *
     * <p>Bounded (#622): the read is the wedge-prone one, and a fallback that never returns would
     * hold the launch open forever. This String-returning form degrades BOTH ways of not answering
     * — an expired deadline and an {@link ApplicationException} — to the id it was GIVEN, and
     * reports neither.
     *
     * <p><b>That degradation is only safe where a missing default is visible downstream.</b> The
     * degraded value is indistinguishable from "this project has no default", so a caller that
     * turns the result into a LOCK KEY, a mutual-exclusion identity or a measured fact must use
     * {@link #resolveDefaultApplication} instead and branch on
     * {@link DefaultApplicationLookup#inconclusive()} — an empty id keys a DIFFERENT
     * {@link #lockFor} mutex from the real application's, which silently removes the exclusion.
     *
     * @param project the resolved project (may be {@code null})
     * @param applicationId the id from the call / launch config (may be {@code null}/empty)
     * @param appManager the application manager (may be {@code null})
     * @return the given id when non-empty; else the project's default application id;
     *         else the original (possibly empty) value when no default exists
     */
    public static String resolveDefaultApplicationId(IProject project, String applicationId,
            IApplicationManager appManager)
    {
        return resolveDefaultApplication(project, applicationId, appManager,
            ApplicationSupport.LOOKUP_TIMEOUT_MS).id();
    }

    /**
     * Same fallback, reporting WHETHER the default-application read answered.
     *
     * <p>Three outcomes, not two: the id resolved, the project genuinely records no default (the
     * given id is handed back), or the read did not ANSWER — in which case the id handed back is
     * the given one purely as a degradation and says nothing about the project.
     *
     * <p>"Did not answer" covers both ways the read can fail to establish anything: the caller's
     * deadline expired, or the manager RAISED. Only the first outcome is a measured absence, so
     * both of the others set {@link DefaultApplicationLookup#inconclusive()}.
     *
     * @param project the resolved project (may be {@code null})
     * @param applicationId the id from the call / launch config (may be {@code null}/empty)
     * @param appManager the application manager (may be {@code null})
     * @param timeoutMs the caller-side deadline for the one bounded default-application read
     * @return the lookup, never {@code null}
     */
    public static DefaultApplicationLookup resolveDefaultApplication(IProject project,
            String applicationId, IApplicationManager appManager, long timeoutMs)
    {
        if (applicationId != null && !applicationId.isEmpty())
        {
            return new DefaultApplicationLookup(applicationId, null);
        }
        if (appManager == null || project == null)
        {
            return new DefaultApplicationLookup(applicationId, null);
        }
        ApplicationSupport.BoundedRead<Optional<IApplication>> read =
            ApplicationSupport.getDefaultApplicationBounded(appManager, project, timeoutMs);
        if (!read.concluded())
        {
            Activator.logWarning("Error resolving default application for project " //$NON-NLS-1$
                + project.getName() + ": " + read.deadlineFailure()); //$NON-NLS-1$
            return new DefaultApplicationLookup(applicationId, read.deadlineFailure());
        }
        try
        {
            // getDefaultApplication may throw ApplicationException; degrade to the
            // original id (the caller then behaves exactly as before the fallback).
            return new DefaultApplicationLookup(read.valueOrRethrow()
                .map(IApplication::getId)
                .orElse(applicationId), null);
        }
        catch (ApplicationException e)
        {
            // A RAISED lookup establishes exactly as little as an expired one, so it is carried as
            // a failure too. The id handed back is still the degradation the caller arrived with,
            // and an IDENTITY taken from it keys a DIFFERENT lockFor mutex than the real
            // application's - the mutual exclusion #621 exists to preserve.
            Activator.logError("Error resolving default application for project " //$NON-NLS-1$
                + project.getName(), e);
            return new DefaultApplicationLookup(applicationId,
                defaultLookupRaisedFailure(project, e));
        }
    }

    /**
     * The diagnosis for a default-application lookup that RAISED, worded alongside
     * {@link ApplicationSupport#lookupDeadlineFailure} so both ways of not answering read the same
     * to a caller: nothing about the project was established.
     *
     * @param project the project whose default was being resolved (never {@code null} here)
     * @param failure what the manager raised
     * @return the diagnosis sentence, never {@code null}
     */
    private static String defaultLookupRaisedFailure(IProject project, Throwable failure)
    {
        return "the EDT default-application lookup for project '" + project.getName() //$NON-NLS-1$
            + "' failed: " + PlatformFailures.describe(failure); //$NON-NLS-1$
    }

    /**
     * What {@link #resolveDefaultApplication} established: the effective application id, plus the
     * reason the default-application read did not answer when it did not.
     *
     * <p>{@link #id()} is ALWAYS safe to launch with — it is what the unbounded code produced —
     * but it is only safe to treat as an IDENTITY (a lock key, an existence check, a cross-check)
     * when {@link #inconclusive()} is {@code false}.
     */
    public static final class DefaultApplicationLookup
    {
        private final String id;
        private final String failure;

        DefaultApplicationLookup(String id, String failure)
        {
            this.id = id;
            this.failure = failure;
        }

        /** @return the effective application id (may be {@code null}/empty) */
        public String id()
        {
            return id;
        }

        /**
         * @return {@code true} when the read did not ANSWER — its deadline expired or it raised —
         *     so the id is a degradation and not a measured fact
         */
        public boolean inconclusive()
        {
            return failure != null;
        }

        /** @return why the read did not answer, or {@code null} when it did */
        public String failure()
        {
            return failure;
        }
    }

    /**
     * Brings the given application's database to {@link ApplicationUpdateState#UPDATED}
     * if needed, using the same programmatic path as {@code update_database}, and
     * <strong>blocks until the infobase has actually applied the change</strong>
     * (the {@code .cfe}/configuration is live in the DB) before returning success.
     *
     * <p>This is the hard stale-IB guarantee: never let a YAXUnit run start
     * while the IB is out of sync with the just-recomputed extension configuration.
     * The previous version trusted the very first {@code getUpdateState} read and
     * short-circuited on {@code UPDATED}; but that read is a <em>cached</em> EDT-side
     * flag that <em>lags</em> the regenerated {@code .cfe} (a manual 1C launch at that
     * instant shows the "update database?" dialog while the poll still reports
     * {@code UPDATED}). We now drive the wait off the same authoritative push-style
     * signal the "Applications" view's {@code ApplicationsDecorator} uses to flip its
     * out-of-sync "*" star: the {@link ApplicationEventType#UPDATE_STATE_CHANGED} event
     * delivered by {@link IApplicationManager}. Two phases:
     * <ol>
     *   <li><strong>Settle before deciding "no update needed".</strong> If the cheap
     *       entry read of {@code getUpdateState} is {@code UPDATED} (suspect of lag),
     *       {@linkplain #awaitUpdateState await} an {@code UPDATE_STATE_CHANGED} event
     *       carrying a {@code …UPDATE_REQUIRED} state for up to {@link #syncSettleWindowMs};
     *       if none arrives in that window the IB is treated as genuinely in sync.</li>
     *   <li><strong>Block until applied.</strong> After issuing
     *       {@link IApplicationManager#update}, {@linkplain #awaitUpdateState await} the
     *       {@code UPDATE_STATE_CHANGED→UPDATED} event (treating {@code BEING_UPDATED}
     *       as "keep waiting") for up to {@link #syncApplyTimeoutMs}. {@code update(...)}
     *       may return before the DB application completes, so the event — not its
     *       return value — is the real gate.</li>
     * </ol>
     *
     * <p>If sync is not observed within {@link #syncApplyTimeoutMs}, returns an
     * explicit, actionable error so the caller ABORTS the run rather than producing a
     * silent stale-green result.
     *
     * <p>Returns {@code Optional.empty()} on success (IB observed {@code UPDATED});
     * on failure, returns a populated error message. Null-safe (headless: a {@code null}
     * {@code appManager}/application is reported, never thrown into the launch path).
     *
     * <p>This 3-arg overload runs WITHOUT the Phase-A settle wait — it is the plain
     * "is the IB out of sync?" path used by {@code launch} (and any caller that
     * did <em>not</em> just force a derived-data recompute). On a genuinely up-to-date
     * IB ({@code getUpdateState()==UPDATED}) it returns immediately, so a synced
     * {@code launch} never pays the settle window. The settle-before-decide wait
     * (warranted only right after a forced recompute, where the cached {@code UPDATED}
     * flag can lag the just-regenerated {@code .cfe}) is opt-in via the 4-arg overload
     * with {@code settleAfterPossibleRecompute=true}.
     */
    public static Optional<String> updateApplicationIfNeeded(IProject project, String applicationId,
            IApplicationManager appManager)
    {
        return updateApplicationIfNeeded(project, applicationId, appManager, false);
    }

    /**
     * Same contract as {@link #updateApplicationIfNeeded(IProject, String, IApplicationManager)},
     * but with an explicit switch for the Phase-A settle-before-decide wait.
     *
     * <p>{@code settleAfterPossibleRecompute} controls the cost/safety trade-off of the
     * entry {@code UPDATED} reading:
     * <ul>
     *   <li>{@code true} — the caller has just run a forced derived-data recompute
     *       ({@code recomputeAndSettle}), so a cached {@code UPDATED} may LAG the
     *       freshly regenerated {@code .cfe}. On an entry {@code UPDATED}
     *       we therefore {@linkplain #awaitUpdateState await} a lagging
     *       {@code …UPDATE_REQUIRED} event for up to {@link #syncSettleWindowMs} before
     *       trusting "no update needed". This is the YAXUnit fresh-launch path.</li>
     *   <li>{@code false} — no recompute happened this call, so a cached {@code UPDATED}
     *       is authoritative: we return immediately (no settle window). This restores the
     *       fast path for a plain {@code launch} against an already-synced IB
     *       (previously the async-launch benefit was undercut by an unconditional ~5s settle).</li>
     * </ul>
     *
     * <p>The {@code BEING_UPDATED} (in-progress) wait and the post-update
     * block-until-{@code UPDATED} gate are unaffected by this flag — both always run, so
     * the stale-IB refusal and the half-applied-IB guard stay intact regardless.
     *
     * @param settleAfterPossibleRecompute {@code true} to wait out a possibly-lagging
     *            {@code UPDATED} on entry (YAXUnit post-recompute path); {@code false} to
     *            trust an entry {@code UPDATED} and return immediately (plain launch)
     */
    public static Optional<String> updateApplicationIfNeeded(IProject project, String applicationId,
            IApplicationManager appManager, boolean settleAfterPossibleRecompute)
    {
        return updateApplicationIfNeeded(project, applicationId, appManager, settleAfterPossibleRecompute,
            ExternalInfobaseChangesPolicy.DEFAULT);
    }

    /**
     * Same contract as
     * {@link #updateApplicationIfNeeded(IProject, String, IApplicationManager, boolean)}, plus the
     * policy that decides how EDT's blocking "Infobase configuration changes" modal is answered
     * when the infobase was changed OUTSIDE EDT (Designer/CLI) since the last EDT interaction.
     *
     * <p>That modal has no safe default button, so it is completed by the labelled button the
     * policy selects: {@code override} keeps the project configuration and overwrites the infobase,
     * {@code import} pulls the external changes into the project sources, {@code cancel} aborts the
     * update. Without it the call blocks on the un-pressed modal until the tool times out.
     *
     * @param project the project whose application is updated
     * @param applicationId the application id
     * @param appManager the EDT application manager
     * @param settleAfterPossibleRecompute wait out the settle window before trusting a cached UPDATED
     * @param policy how to answer the external-changes conflict modal (may be {@code null} to leave
     *            that modal for a human)
     * @return {@link Optional#empty()} on success, otherwise an actionable error message
     */
    public static Optional<String> updateApplicationIfNeeded(IProject project, String applicationId,
            IApplicationManager appManager, boolean settleAfterPossibleRecompute,
            ExternalInfobaseChangesPolicy policy)
    {
        if (appManager == null)
        {
            return Optional.of(ApplicationSupport.MANAGER_UNAVAILABLE); //$NON-NLS-1$
        }
        if (project == null || !project.exists() || !project.isOpen())
        {
            return Optional.of("Project is not available: " //$NON-NLS-1$
                + (project != null ? project.getName() : "<null>")); //$NON-NLS-1$
        }
        // Bounded (#622): an unbounded lookup here would hold the whole pre-launch update open.
        // A deadline is NOT a not-found — it is reported as its own unresolved-target message.
        ApplicationSupport.BoundedRead<Optional<IApplication>> lookup =
            ApplicationSupport.getApplicationBounded(appManager, project, applicationId,
                ApplicationSupport.LOOKUP_TIMEOUT_MS);
        if (!lookup.concluded())
        {
            return Optional.of("Application '" + applicationId + "' could not be resolved: " //$NON-NLS-1$ //$NON-NLS-2$
                + lookup.deadlineFailure() + "."); //$NON-NLS-1$
        }
        try
        {
            Optional<IApplication> appOpt = lookup.valueOrRethrow();
            if (!appOpt.isPresent())
            {
                return Optional.of("Application not found: " + applicationId); //$NON-NLS-1$
            }
            IApplication application = appOpt.get();

            // Phase A — settle before deciding "no update needed". Cheap entry read
            // of getUpdateState; a stale UPDATED right after the recompute is suspect
            // because the cached flag lags the just-regenerated .cfe. Instead of
            // busy-polling that lagging cache, await EDT's UPDATE_STATE_CHANGED event
            // (the star signal): if a …UPDATE_REQUIRED event arrives within the settle
            // window we update; if none does, the IB is genuinely in sync.
            ApplicationUpdateState state = appManager.getUpdateState(application);

            if (isInProgress(state))
            {
                return awaitInProgressUpdate(appManager, application);
            }

            if (isSynced(state))
            {
                if (!settleAfterPossibleRecompute)
                {
                    // No recompute happened this call, so the cached UPDATED is
                    // authoritative — return immediately (no settle window). This is the
                    // plain launch / update_database path: a synced IB must not pay
                    // the ~5s settle wait the YAXUnit recompute path needs.
                    return Optional.empty();
                }
                // Post-recompute and suspect of lag: wait briefly for a lagging
                // …UPDATE_REQUIRED event to arrive. If none does within the settle
                // window, treat as in sync.
                ApplicationUpdateState settled = awaitUpdateState(appManager, application,
                    s -> classify(s) == SyncCategory.NEEDS_UPDATE, syncSettleWindowMs);
                if (!needsUpdate(settled))
                {
                    // Confirmed in sync across the settle window — genuine no-op.
                    return Optional.empty();
                }
                Activator.logInfo("Pre-launch: UPDATE_STATE_CHANGED surfaced " + settled //$NON-NLS-1$
                    + " after an initial stale UPDATED reading — updating"); //$NON-NLS-1$
                state = settled;
            }

            // Phase B — IB needs an update (or state is UNKNOWN). Issue the update,
            // then await the UPDATE_STATE_CHANGED→UPDATED event before returning.
            return performUpdateAndAwaitApplied(appManager, application, applicationId, state, policy);
        }
        catch (ApplicationException e)
        {
            Activator.logError("Error during pre-launch DB update", e); //$NON-NLS-1$
            // PlatformFailures, not getMessage(): EDT wraps IStatus failures, so the exception's
            // own message is routinely empty or generic while the reason sits in the status tree.
            return Optional.of("Database update failed: " + PlatformFailures.describe(e)); //$NON-NLS-1$
        }
    }

    /**
     * The pre-launch check of a launch whose infobase update EDT's launch delegate performs inside
     * the launch Job (its "Application update" dialog is pressed by the armed confirmer), so the call
     * returns "launching" at once and {@code debug_status} reports {@code state: starting} until the
     * client is up. Refuses an unreadable/missing application or an update EDT reports in progress.
     *
     * @return {@link Optional#empty()} to launch, otherwise an actionable refusal
     */
    public static Optional<String> deferredUpdatePreflight(IProject project, String applicationId,
        IApplicationManager appManager)
    {
        if (appManager == null)
        {
            return Optional.of(ApplicationSupport.MANAGER_UNAVAILABLE); //$NON-NLS-1$
        }
        if (project == null || !project.exists() || !project.isOpen())
        {
            return Optional.of("Project is not available: " //$NON-NLS-1$
                + (project != null ? project.getName() : "<null>")); //$NON-NLS-1$
        }
        ApplicationSupport.BoundedRead<Optional<IApplication>> lookup =
            ApplicationSupport.getApplicationBounded(appManager, project, applicationId,
                ApplicationSupport.LOOKUP_TIMEOUT_MS);
        if (!lookup.concluded())
        {
            return Optional.of("Application '" + applicationId + "' could not be resolved: " //$NON-NLS-1$ //$NON-NLS-2$
                + lookup.deadlineFailure() + "."); //$NON-NLS-1$
        }
        try
        {
            Optional<IApplication> application = lookup.valueOrRethrow();
            if (application.isEmpty())
            {
                return Optional.of("Application not found: " + applicationId); //$NON-NLS-1$
            }
            ApplicationUpdateState state = appManager.getUpdateState(application.get());
            if (isInProgress(state))
            {
                return Optional.of("The infobase of application '" + applicationId //$NON-NLS-1$
                    + "' is being updated right now (by update_database or another launch). Wait until " //$NON-NLS-1$
                    + "get_applications shows its updateState as UPDATED, then launch again."); //$NON-NLS-1$
            }
            if (!isSynced(state))
            {
                Activator.logInfo("launch: the infobase needs an update (" + state //$NON-NLS-1$
                    + "); EDT's launch delegate performs it (auto-confirmed): applicationId=" //$NON-NLS-1$
                    + applicationId);
            }
            return Optional.empty();
        }
        catch (ApplicationException e)
        {
            return Optional.of("Application '" + applicationId + "' could not be read: " //$NON-NLS-1$ //$NON-NLS-2$
                + PlatformFailures.describe(e));
        }
    }

    /**
     * Handles the "another caller is already updating this IB" case: waits
     * (event-driven) until the in-progress update actually applies, then reports
     * success or the stale-infobase refusal. Launching while the update is mid-flight
     * would execute a half-updated IB.
     *
     * @param appManager the EDT application manager (event source)
     * @param application the application being updated by another caller
     * @return {@link Optional#empty()} once the IB reaches SYNCED, otherwise the
     *         stale-infobase error message
     */
    private static Optional<String> awaitInProgressUpdate(IApplicationManager appManager,
        IApplication application)
    {
        ApplicationUpdateState state = awaitUpdateState(appManager, application,
            s -> classify(s) == SyncCategory.SYNCED, syncApplyTimeoutMs);
        if (isSynced(state))
        {
            return Optional.empty();
        }
        return Optional.of(staleInfobaseError(state));
    }

    /**
     * Phase B of {@link #updateApplicationIfNeeded}: issues the incremental DB
     * update and gates on the {@code UPDATE_STATE_CHANGED→UPDATED} event before
     * returning, so a launch never runs against a not-yet-applied IB.
     *
     * <p>A terminal {@code …UPDATE_REQUIRED} return from {@code update()} fails fast
     * (no further transition can arrive without user action); a transitional
     * {@code BEING_UPDATED}/{@code UNKNOWN} is awaited up to {@link #syncApplyTimeoutMs}.
     * {@link ApplicationException} is propagated to the caller's existing handler.
     *
     * @param appManager the EDT application manager
     * @param application the application whose IB is updated
     * @param applicationId the application id (for log messages)
     * @param stateBefore the update state observed before issuing the update (logged)
     * @return {@link Optional#empty()} once the IB is UPDATED, otherwise an
     *         actionable out-of-sync error message
     * @throws ApplicationException if the update call itself fails
     */
    private static Optional<String> performUpdateAndAwaitApplied(IApplicationManager appManager,
        IApplication application, String applicationId, ApplicationUpdateState stateBefore,
        ExternalInfobaseChangesPolicy policy)
        throws ApplicationException
    {
        ExecutionContext context = new ExecutionContext();
        if (policy != null) { context.setProperty(HeadlessInfobaseUpdate.EXTERNAL_CHANGES, policy); }
        Shell shell = grabActiveShell();
        if (shell != null)
        {
            context.setProperty(ExecutionContext.ACTIVE_SHELL_NAME, shell);
        }
        Activator.logInfo("Pre-launch DB update: application=" + applicationId //$NON-NLS-1$
            + ", stateBefore=" + stateBefore); //$NON-NLS-1$
        // THE choke point of every pre-launch DB update: the platform update call can raise three
        // different blocking EDT modals on the UI thread - "Application update",
        // "Restructure data" and, when the infobase was changed outside EDT, "Infobase
        // configuration changes". Nothing presses them in an unattended run, so the worker
        // thread waits inside Display.syncCall forever: no launch, no report, no client,
        // until the tool times out. Arming HERE - rather than at each caller - covers every
        // path that reaches the update (launch's preflight and the YAXUnit auto-chain's
        // finalizeFreshLaunchPrep alike). The arm is held for the platform update call ONLY
        // (UpdateArmingGuard): the server pre-flight, a recovery stop and the reads before a
        // retry wait for other things, and the armed matchers answer by title, so they would
        // also answer a dialog some other operation raised meanwhile.
        ApplicationUpdateState after;
        // EDT's conflict modal names the INFOBASE it is about; passing that name makes the
        // auto-press ATTRIBUTABLE (a conflict dialog for some other infobase is cancelled, never
        // answered with a writing choice) and it owns the cancel WINDOW opened around the update,
        // so a concurrent update of ANOTHER application can neither be mistaken for this one's
        // failure nor overwrite the reason reported for it.
        String infobaseName = conflictAttributionName(application);
        try (LaunchUpdateDialogAutoConfirmer.ConflictWatch watch =
            LaunchUpdateDialogAutoConfirmer.beginConflictWatch(infobaseName))
        {
            UpdateArmingGuard armingGuard = new UpdateArmingGuard(
                () -> LaunchUpdateDialogAutoConfirmer.arm(true, false, true, policy, infobaseName),
                () -> LaunchUpdateDialogAutoConfirmer.disarm(true, false, true, policy, infobaseName));
            try
            {
                after = StandaloneServerStateRecovery.updateWithRecovery(appManager,
                    application.getProject(), application, applicationId,
                    ApplicationUpdateType.INCREMENTAL, context, new NullProgressMonitor(),
                    armingGuard);
            }
            catch (ApplicationException ex)
            {
                // A standalone-server target starts its server as part of the publish; when its
                // ports are taken the auto-confirmer cancels EDT's port-conflict modal and the
                // platform reports only a bare cancellation. Report what the dialog said instead.
                if (watch.portConflicted())
                {
                    return Optional.of("Pre-launch database update failed: " //$NON-NLS-1$
                        + LaunchUpdateDialogAutoConfirmer.portConflictError(
                            watch.portConflictDetail(), watch.portConflictReason()));
                }
                // The cancel can ABORT the update instead of letting it return a state. The reason
                // is in the window, and it beats the generic "Database update failed" the outer
                // handler would produce - it names the knob that would have let it through.
                Optional<String> aborted = declinedByCancelledConflict(policy, watch);
                if (aborted.isPresent())
                {
                    return aborted;
                }
                throw ex;
            }
            finally
            {
                // A backstop: every attempt already disarmed when it ended (attemptFinished).
                armingGuard.suspend();
            }
            // Same as the catch above, for the path where the cancelled server start lets update()
            // return a (cached, therefore meaningless) state rather than throwing.
            if (watch.portConflicted())
            {
                return Optional.of("Pre-launch database update failed: " //$NON-NLS-1$
                    + LaunchUpdateDialogAutoConfirmer.portConflictError(watch.portConflictDetail(),
                        watch.portConflictReason()));
            }
            Optional<String> declined = declinedByCancelledConflict(policy, watch);
            if (declined.isPresent())
            {
                return declined;
            }
        }
        Activator.logInfo("Pre-launch DB update returned: stateAfter=" + after //$NON-NLS-1$
            + " (now awaiting the UPDATE_STATE_CHANGED→UPDATED event)"); //$NON-NLS-1$

        // Post-condition gate: the auto-chain promises the IB is actually in
        // UPDATED state (the .cfe applied) before workingCopy.launch() runs.
        // appManager.update() may return UPDATED (done) or a transitional
        // BEING_UPDATED/UNKNOWN on the async path — those are awaited below.
        // A …UPDATE_REQUIRED return, however, is TERMINAL: the update itself
        // decided it cannot proceed without user action (e.g. an interactive
        // restructure), so no further UPDATE_STATE_CHANGED transition can ever
        // arrive. Awaiting SYNCED would stall the MCP call for the full apply
        // timeout and then fail with the very same out-of-sync error — fail
        // fast instead, restoring the old prompt-error behaviour.
        if (needsUpdate(after))
        {
            return Optional.of(terminalOutOfSyncError(after));
        }
        if (!isSynced(after))
        {
            after = awaitUpdateState(appManager, application,
                s -> classify(s) == SyncCategory.SYNCED, syncApplyTimeoutMs);
        }
        if (isSynced(after))
        {
            Activator.logInfo("Pre-launch DB update applied: IB is UPDATED for application=" //$NON-NLS-1$
                + applicationId);
            return Optional.empty();
        }
        return Optional.of(staleInfobaseError(after));
    }

    /**
     * The {@link StandaloneServerStateRecovery.AttemptGuard} of the pre-launch update: it asks nothing
     * of the target and only owns the dialog auto-confirmer, which it arms exactly for one platform
     * update attempt.
     *
     * <ul>
     *   <li>{@link #preflightRefusalOrNull()} arms nothing (the pre-flight waits for a server).</li>
     *   <li>{@link #refusalOrNull()} arms, immediately before the attempt; the retry after a recovery
     *       stop arms again.</li>
     *   <li>{@link #attemptFinished()} disarms as soon as the platform update returned or threw.</li>
     * </ul>
     *
     * <p>Balance: {@code arm} returns {@code true} (one disarm is owed, paid once by {@link #suspend()}),
     * {@code false} (nothing was armed) or throws with nothing armed (it is atomic). The caller's
     * {@code finally} calls {@link #suspend()} as a backstop; it is a no-op once the arm is paid.
     */
    static final class UpdateArmingGuard implements StandaloneServerStateRecovery.AttemptGuard
    {
        private final BooleanSupplier arm;
        private final Runnable disarm;
        private boolean armed;

        /**
         * @param arm arms the auto-confirmer; {@code true} when a matching disarm is owed
         * @param disarm the matching disarm; must not throw
         */
        UpdateArmingGuard(BooleanSupplier arm, Runnable disarm)
        {
            this.arm = arm;
            this.disarm = disarm;
        }

        @Override
        public String preflightRefusalOrNull()
        {
            suspend();
            return null;
        }

        @Override
        public String refusalOrNull()
        {
            suspend();
            // An arm that throws armed nothing (it is atomic), so nothing is owed for it.
            armed = arm.getAsBoolean();
            return null;
        }

        @Override
        public void attemptFinished()
        {
            suspend();
        }

        /** Disarms when an arm is held. Idempotent: the arm is given up before the disarm runs. */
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
     * Resolves BOTH attribution names from ONE bounded application read.
     *
     * <p>The two names come off the same {@link IApplication}, so reading it twice doubled the
     * cost of a wedged manager for no new information: a launch arms both matchers, and the pair
     * is what the launch actually pays. One read, one budget
     * ({@link #ATTRIBUTION_LOOKUP_TIMEOUT_MS}).
     *
     * <p>The result separates "this application has no such name" from "the read did not
     * conclude". That distinction is NOT cosmetic, which is why it is carried out of here: a null
     * infobase name degrades the caller's {@code externalInfobaseChanges} policy to {@code cancel}
     * in {@code LaunchUpdateDialogAutoConfirmer}, and the advice attached to that cancel
     * ("retrying will not help") is true for an application that resolves no infobase and FALSE
     * for a ten-second deadline.
     *
     * @param appManager the EDT application manager (may be {@code null})
     * @param project the project the application belongs to (may be {@code null})
     * @param applicationId the application id (may be {@code null})
     * @return the names, never {@code null}
     */
    public static AttributionNames attributionNames(IApplicationManager appManager,
        IProject project, String applicationId)
    {
        return attributionNames(appManager, project, applicationId,
            ATTRIBUTION_LOOKUP_TIMEOUT_MS);
    }

    /**
     * Attribution names for the application a launch configuration's DELEGATE starts: its persisted
     * {@code ATTR_APPLICATION_ID}, else the project's default. Unlike feeding
     * {@link #resolveDelegateApplicationId} into {@link #attributionNames}, a default lookup that
     * did not answer stays INCONCLUSIVE instead of collapsing into a definitive "no name".
     *
     * @param config the launch configuration (may be {@code null})
     * @param project the resolved project (may be {@code null})
     * @param appManager the application manager (may be {@code null})
     * @return the names, never {@code null}
     */
    public static AttributionNames delegateAttributionNames(ILaunchConfiguration config,
        IProject project, IApplicationManager appManager)
    {
        String realId = null;
        if (config != null)
        {
            try
            {
                realId = config.getAttribute(LaunchConfigUtils.ATTR_APPLICATION_ID, ""); //$NON-NLS-1$
            }
            catch (CoreException e)
            {
                // The persisted id was never read, so a default lookup would answer a different question.
                Activator.logError("Attribution: could not read the launch configuration's application id", e); //$NON-NLS-1$
                return attributionUnanswered();
            }
        }
        if (realId != null && !realId.isEmpty())
        {
            return attributionNames(appManager, project, realId);
        }
        if (project == null || appManager == null)
        {
            return attributionNames(null, null, null);
        }
        DefaultApplicationLookup lookup = resolveDefaultApplication(project, null, appManager,
            ApplicationSupport.LOOKUP_TIMEOUT_MS);
        if (lookup.inconclusive())
        {
            return attributionUnanswered();
        }
        String defaultId = lookup.id();
        return attributionNames(appManager, project,
            defaultId != null && !defaultId.isEmpty() ? defaultId : null);
    }

    /**
     * The names for a lookup that did not ANSWER (deadline or raise): unknown, not absent, so the
     * caller does not attach the permanent "retrying will not help" advice to it.
     *
     * @return inconclusive names, never {@code null}
     */
    public static AttributionNames attributionUnanswered()
    {
        return new AttributionNames(null, null, true);
    }

    /**
     * Same lookup with the deadline explicit, so a test can drive the non-concluded branch without
     * waiting out {@link #ATTRIBUTION_LOOKUP_TIMEOUT_MS}. Production always calls the overload
     * above.
     *
     * @param appManager the EDT application manager (may be {@code null})
     * @param project the project the application belongs to (may be {@code null})
     * @param applicationId the application id (may be {@code null})
     * @param timeoutMs the caller-side deadline for the one bounded application read
     * @return the names, never {@code null}
     */
    public static AttributionNames attributionNames(IApplicationManager appManager,
        IProject project, String applicationId, long timeoutMs)
    {
        if (appManager == null || project == null || applicationId == null || applicationId.isEmpty())
        {
            // Nothing to look up: definitively unattributable, and no read was attempted.
            return new AttributionNames(null, null, false);
        }
        try
        {
            ApplicationSupport.BoundedRead<Optional<IApplication>> read =
                ApplicationSupport.getApplicationBounded(appManager, project, applicationId,
                    timeoutMs);
            if (!read.concluded())
            {
                // Logged, not swallowed: this is the read whose failure silently degrades a
                // writing policy to 'cancel', so it must leave a trace the reader can find.
                Activator.logWarning("Attribution lookup for application '" + applicationId //$NON-NLS-1$
                    + "' did not conclude: " + read.deadlineFailure()); //$NON-NLS-1$
                return new AttributionNames(null, null, true);
            }
            if (read.failure() != null)
            {
                // A RAISED read answered nothing either. Folding it into "this application has no
                // name" would attach the permanent advice ("retrying will not help") to a
                // manager failure that a retry may well get past.
                Activator.logError("Attribution lookup for application '" + applicationId //$NON-NLS-1$
                    + "' failed", read.failure()); //$NON-NLS-1$
                return new AttributionNames(null, null, true);
            }
            // Both failure channels are already handled above, so this cannot rethrow.
            Optional<IApplication> app = read.valueOrRethrow();
            return new AttributionNames(app.map(LaunchLifecycleUtils::conflictAttributionName)
                .orElse(null), app.map(LaunchLifecycleUtils::serverNameOf).orElse(null), false);
        }
        catch (Exception e) // NOSONAR a best-effort hint must never break a launch
        {
            // Only what happens AFTER the read concluded lands here (name extraction is
            // reflective), and that really is "no such name": the application resolved.
            return new AttributionNames(null, null, false);
        }
    }

    /**
     * The two names one launch window arms with, and whether the read that produced them
     * ANSWERED.
     *
     * <p>{@link #inconclusive()} is the difference between "this application names no infobase"
     * (permanent — a different application has to be targeted) and "the manager did not answer",
     * whether its deadline expired or it raised (transient — the same call may well work once EDT
     * is responsive). Both yield a {@code null} name and both degrade a writing policy to
     * {@code cancel}; only the advice differs, and getting it wrong sends the caller away from the
     * one action that helps.
     */
    public static final class AttributionNames
    {
        private final String infobaseName;
        private final String serverName;
        private final boolean inconclusive;

        AttributionNames(String infobaseName, String serverName, boolean inconclusive)
        {
            this.infobaseName = infobaseName;
            this.serverName = serverName;
            this.inconclusive = inconclusive;
        }

        /** @return the infobase display name EDT quotes in its conflict modal, or {@code null} */
        public String infobaseName()
        {
            return infobaseName;
        }

        /** @return the WST server's own name, or {@code null} */
        public String serverName()
        {
            return serverName;
        }

        /** @return {@code true} when the names are UNKNOWN because the read did not conclude */
        public boolean inconclusive()
        {
            return inconclusive;
        }
    }

    /**
     * Resolves the WST server's own name for {@code applicationId} — the string EDT quotes in its
     * standalone-server port-conflict modal.
     *
     * <p>Read from the server, never parsed out of the dialog. EDT builds that title as
     * {@code "<localized prefix> <infobase>"}, so recognising it by the infobase alone accepts a
     * DIFFERENT server whose name merely ends the same way ("Base" matches "… for My Base") - and
     * the answer this name authorises REWRITES the named server's configuration.
     *
     * @param appManager the EDT application manager (may be {@code null})
     * @param project the project the application belongs to (may be {@code null})
     * @param applicationId the application id (may be {@code null})
     * @return the server name, or {@code null} when it cannot be resolved
     */
    public static String attributionServerName(IApplicationManager appManager, IProject project,
        String applicationId)
    {
        return attributionNames(appManager, project, applicationId).serverName();
    }

    /**
     * Reflective {@code IServerApplication.getServer().getName()}. Reflective because the WST
     * server types are not on this bundle's classpath, and best-effort because a name that will
     * not resolve must degrade to "cannot attribute", never to a failed launch.
     *
     * @param application the application (may be {@code null})
     * @return the backing server's name, or {@code null}
     */
    private static String serverNameOf(IApplication application)
    {
        if (application == null)
        {
            return null;
        }
        try
        {
            Object server = application.getClass().getMethod("getServer").invoke(application); //$NON-NLS-1$
            if (server == null)
            {
                return null;
            }
            Object name = server.getClass().getMethod("getName").invoke(server); //$NON-NLS-1$
            return name == null ? null : trimToNullName(name.toString());
        }
        catch (Exception | LinkageError e) // NOSONAR not a server application, or an older API
        {
            return null;
        }
    }

    /** {@code null} for a blank name, the trimmed value otherwise. */
    private static String trimToNullName(String value)
    {
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /**
     * Resolves the name EDT interpolates into its "Infobase \"<name>\" configuration was
     * changed…" conflict modal: the bound {@link com._1c.g5.v8.dt.platform.services.model
     * .InfobaseReference}'s name, since an application's own (localized) name can differ from
     * the infobase registered in EDT. Falls back to the application name when no reference
     * resolves. Both are only attribution HINTS — a {@code null} simply means "cannot attribute".
     *
     * @param application the application being updated (may be {@code null})
     * @return the infobase name, or {@code null}
     */
    public static String conflictAttributionName(IApplication application)
    {
        try
        {
            InfobaseReference ref = InfobaseAccessSupport.resolveInfobaseReference(application);
            if (ref != null)
            {
                String name = ref.getName();
                if (name != null && !name.trim().isEmpty())
                {
                    return name.trim();
                }
            }
        }
        catch (Exception e) // NOSONAR a best-effort hint must never break the update
        {
            Activator.logInfo("Conflict attribution: no infobase reference for the application"); //$NON-NLS-1$
        }
        return safeApplicationName(application);
    }

    /**
     * Returns the application's display name — the string EDT interpolates into its
     * "Infobase \"<name>\" configuration was changed…" conflict modal — or {@code null} when
     * it cannot be read. Fully guarded: a name is only an attribution HINT, never a
     * precondition of the update itself.
     *
     * @param application the application being updated (may be {@code null})
     * @return the name, or {@code null}
     */
    private static String safeApplicationName(IApplication application)
    {
        if (application == null)
        {
            return null;
        }
        try
        {
            return application.getName();
        }
        catch (RuntimeException e) // NOSONAR a hint must never break the update
        {
            return null;
        }
    }

    /**
     * A cancelled external-changes modal is the one failure cause EDT's generic out-of-sync text
     * hides completely - name it, and name the knob that changes it. Consulted BEFORE the
     * terminal/transitional split: the update can also come back {@code UNKNOWN} or
     * {@code BEING_UPDATED} after a cancel, and waiting out the full apply timeout only to report
     * a generic stale infobase would make an immediate, deliberate cancel look like a slow update.
     * The RETURNED state cannot be used to second-guess the cancel either: EDT may hand back a
     * CACHED {@code UPDATED}, because whatever changed the infobase behind its back emitted no
     * state event. The window is per-update, so a cancel recorded in it belongs to this call.
     *
     * @param policy the policy the call ran with
     * @param watch the cancel window opened around this update
     * @return the actionable error, or {@link Optional#empty()} when this update was not stopped
     *         by a cancelled conflict
     */
    private static Optional<String> declinedByCancelledConflict(
        ExternalInfobaseChangesPolicy policy, LaunchUpdateDialogAutoConfirmer.ConflictWatch watch)
    {
        if (!watch.cancelled())
        {
            return Optional.empty();
        }
        return Optional.of(ExternalInfobaseChangesPolicy.declinedUpdateError(policy, watch.reason()));
    }

    /**
     * Builds the explicit, actionable message returned when the IB does not reach
     * {@link ApplicationUpdateState#UPDATED} within {@link #syncApplyTimeoutMs}. The point is
     * to ABORT the run rather than execute it against a not-yet-applied IB (which would yield
     * a stale green result).
     *
     * <p>The two ways of not reaching UPDATED are told apart, because they need different
     * actions from the caller (#433): a {@code …UPDATE_REQUIRED} state IS the out-of-sync
     * claim, while {@code UNKNOWN} claims nothing of the sort — EDT returns it when it has no
     * live connection to the infobase, so what the DB contains is simply not known. Reporting
     * the second as "DB requires update; extension changes not yet applied" states a fact
     * nobody observed and sends the caller after the wrong thing.
     *
     * @param finalState the last state observed (may be {@code null})
     */
    static String staleInfobaseError(ApplicationUpdateState finalState)
    {
        // ONLY the UNKNOWN category is re-worded. A timed-out BEING_UPDATED (IN_PROGRESS) really
        // is an infobase left mid-update — "out of sync" describes it correctly — so it keeps the
        // original text; the unit test that pins that case is the guard against widening this.
        if (classify(finalState) == SyncCategory.UNKNOWN)
        {
            return "Infobase state is still UNKNOWN after " + (syncApplyTimeoutMs / 1000) //$NON-NLS-1$
                + "s (final update state: " + finalState + ") — EDT reports this when it has " //$NON-NLS-1$ //$NON-NLS-2$
                + "no live connection to the infobase, so whether the DB matches the project " //$NON-NLS-1$
                + "cannot be told and the run was refused rather than executed blind. Check " //$NON-NLS-1$
                + "that the infobase is reachable and, for a standalone server, that the " //$NON-NLS-1$
                + "server is running (get_applications reports the state it reads); then " //$NON-NLS-1$
                + "retry."; //$NON-NLS-1$
        }
        return "Infobase is still out of sync (DB requires update; extension changes " //$NON-NLS-1$
            + "not yet applied) after " + (syncApplyTimeoutMs / 1000) //$NON-NLS-1$
            + "s (final update state: " + finalState + ") — results would be stale, " //$NON-NLS-1$ //$NON-NLS-2$
            + "so the run was refused. Retry the run; if it persists, call " //$NON-NLS-1$
            + "`update_database` (optionally with `fullUpdate=true`) and " //$NON-NLS-1$
            + "inspect the EDT problems view."; //$NON-NLS-1$
    }

    /**
     * Builds the "infobase is out of sync and the programmatic update cannot fix
     * it" message returned when {@link IApplicationManager#update} itself comes
     * back with a terminal {@code …UPDATE_REQUIRED} state (e.g. a restructure
     * that needs interactive confirmation). Unlike {@link #staleInfobaseError}
     * there is nothing to wait for — no further state transition can happen
     * without user action — so the caller is told immediately instead of after
     * the full apply timeout.
     */
    private static String terminalOutOfSyncError(ApplicationUpdateState finalState)
    {
        return "Infobase is still out of sync after the programmatic update " //$NON-NLS-1$
            + "(final update state: " + finalState + ") — the update requires user " //$NON-NLS-1$ //$NON-NLS-2$
            + "action (e.g. an interactive restructure), so the run was refused " //$NON-NLS-1$
            + "immediately rather than executed stale. Call `update_database` " //$NON-NLS-1$
            + "(optionally with `fullUpdate=true`) and " //$NON-NLS-1$
            + "inspect the EDT problems view, then retry."; //$NON-NLS-1$
    }

    /**
     * Waits (event-driven) until the given application's infobase is observed to be
     * {@link ApplicationUpdateState#UPDATED} (the DB has actually applied the
     * configuration/extension change), treating {@link ApplicationUpdateState#BEING_UPDATED}
     * as "keep waiting", up to {@link #syncApplyTimeoutMs}. Package-private on
     * purpose: nothing in production calls it today — the auto-chain
     * ({@link #updateApplicationIfNeeded}) applies the same
     * {@link #awaitUpdateState} gate inline — so this is kept only as the
     * canonical "block until the IB applied the update" wrapper (and its unit-test
     * seam), NOT as public API. Wakes on EDT's
     * {@link ApplicationEventType#UPDATE_STATE_CHANGED} event rather than polling
     * the lagging cached state.
     *
     * <p>Null-safe: a {@code null} {@code appManager}/{@code application} returns
     * {@link ApplicationUpdateState#UNKNOWN} without throwing.
     *
     * @return the last observed state; {@link ApplicationUpdateState#UPDATED} on
     *         success, otherwise the terminal/last state on timeout
     */
    static ApplicationUpdateState waitForInfobaseApplied(IApplicationManager appManager,
            IApplication application)
    {
        return awaitUpdateState(appManager, application,
            s -> classify(s) == SyncCategory.SYNCED, syncApplyTimeoutMs);
    }

    /**
     * Event-driven await for an application's {@link ApplicationUpdateState}.
     * Instead of repeatedly reading the <em>cached</em>
     * {@link IApplicationManager#getUpdateState} (which lags the freshly recomputed
     * {@code .cfe}), it registers an {@link IApplicationListener} and blocks on EDT's
     * push-style {@link ApplicationEventType#UPDATE_STATE_CHANGED} event — the very
     * signal the "Applications" view's {@code ApplicationsDecorator} uses to flip its
     * out-of-sync "*" star promptly.
     *
     * <p>Contract:
     * <ul>
     *   <li>BEFORE blocking, reads the current {@code getUpdateState} once (an event
     *       may already have fired) and returns immediately if {@code done} is
     *       already satisfied;</li>
     *   <li>otherwise blocks on a latch up to {@code timeoutMs}, re-evaluating
     *       {@code done} on every {@code UPDATE_STATE_CHANGED} signal for this
     *       application, and also waking every {@link #syncPollIntervalMs} to
     *       re-read {@code getUpdateState} as a safety net against a missed event;</li>
     *   <li>ALWAYS {@code removeAppllicationListener(...)} in a {@code finally};</li>
     *   <li>returns the last observed state once {@code done} holds, or the last
     *       observed state when {@code timeoutMs} elapses.</li>
     * </ul>
     *
     * <p>Null-safe: a {@code null} {@code appManager}/{@code application} (or a
     * {@code null} {@code done}) returns {@link ApplicationUpdateState#UNKNOWN}
     * without throwing. Note the EDT API method name carries a real upstream typo —
     * {@code addAppllicationListener}/{@code removeAppllicationListener} (double "l").
     *
     * @param appManager the EDT application manager (event source)
     * @param application the application whose update state is awaited
     * @param done predicate that, once satisfied by an observed state, ends the wait
     * @param timeoutMs maximum time (ms) to wait for {@code done} to be satisfied
     * @return the last observed {@link ApplicationUpdateState}
     */
    static ApplicationUpdateState awaitUpdateState(IApplicationManager appManager,
            IApplication application, Predicate<ApplicationUpdateState> done, long timeoutMs)
    {
        if (appManager == null || application == null || done == null)
        {
            return ApplicationUpdateState.UNKNOWN;
        }

        AwaitState awaitState = new AwaitState();
        IApplicationListener listener = buildUpdateStateListener(application, awaitState);

        appManager.addAppllicationListener(listener);
        try
        {
            // An event may already have fired before registration — read once now.
            //
            // SEED, do not overwrite: an event can also arrive between the registration above and
            // this read, and it pushes its state and counts the latch down. Storing the cached
            // (lagging) read over it loses that state for good — the latch is already spent, so
            // nothing pushes again and the wait runs to its full timeout reporting a state that
            // was superseded milliseconds after it was read.
            ApplicationUpdateState current = readUpdateState(appManager, application);
            awaitState.observed.compareAndSet(ApplicationUpdateState.UNKNOWN, current);
            ApplicationUpdateState seeded = awaitState.observed.get();
            if (done.test(seeded))
            {
                return seeded;
            }

            long deadline = System.currentTimeMillis() + timeoutMs;
            return pollUpdateStateUntilDone(appManager, application, done, deadline, awaitState);
        }
        finally
        {
            appManager.removeAppllicationListener(listener);
        }
    }

    /**
     * Mutable holder shared between {@link #awaitUpdateState}'s listener and its
     * wait loop: {@link #observed} is the latest state pushed by an
     * {@link ApplicationEventType#UPDATE_STATE_CHANGED} event (or read directly), and
     * {@link #signal} is re-set on every relevant event so the waiter re-evaluates.
     * Bundled into one object so the loop helper takes a single seam rather than two
     * loose references.
     */
    private static final class AwaitState
    {
        final AtomicReference<ApplicationUpdateState> observed =
            new AtomicReference<>(ApplicationUpdateState.UNKNOWN);
        final AtomicReference<CountDownLatch> signal =
            new AtomicReference<>(new CountDownLatch(1));
    }

    /**
     * Builds the {@link IApplicationListener} that {@link #awaitUpdateState} registers:
     * an {@link ApplicationEventType#UPDATE_STATE_CHANGED} event for {@code application}
     * records the pushed state into {@code awaitState.observed} and wakes the waiter by
     * counting down {@code awaitState.signal}; every other event is ignored. Same filter
     * and side effects as the original inline lambda.
     */
    private static IApplicationListener buildUpdateStateListener(IApplication application,
            AwaitState awaitState)
    {
        return event -> {
            if (event == null || event.getEventType() != ApplicationEventType.UPDATE_STATE_CHANGED
                || !isSameApplication(event.getApplication(), application))
            {
                return;
            }
            ApplicationUpdateState pushed = event.getUpdateState();
            if (pushed != null)
            {
                awaitState.observed.set(pushed);
            }
            // Wake the waiter; it re-reads `observed` and re-evaluates `done`.
            awaitState.signal.get().countDown();
        };
    }

    /**
     * The wait loop of {@link #awaitUpdateState}: blocks on the event latch (re-waking
     * every {@link #syncPollIntervalMs} as a missed-event safety net) until {@code done}
     * is satisfied or {@code deadline} passes. Preserves the original control flow
     * exactly — including returning the last observed state on timeout and on an
     * interruption (after re-asserting the interrupt flag).
     *
     * @return the last observed {@link ApplicationUpdateState} once {@code done} holds,
     *         or the last observed state when {@code deadline} elapses / the wait breaks
     */
    private static ApplicationUpdateState pollUpdateStateUntilDone(IApplicationManager appManager,
            IApplication application, Predicate<ApplicationUpdateState> done, long deadline,
            AwaitState awaitState)
    {
        while (true)
        {
            long remaining = deadline - System.currentTimeMillis();
            if (remaining <= 0)
            {
                return awaitState.observed.get();
            }
            CountDownLatch latch = awaitState.signal.get();
            // Wake on the event OR every syncPollIntervalMs (safety net for a
            // missed event), whichever comes first.
            long waitMs = Math.min(remaining, Math.max(1L, syncPollIntervalMs));
            boolean signalled;
            try
            {
                signalled = latch.await(waitMs, TimeUnit.MILLISECONDS);
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
                return awaitState.observed.get();
            }
            ApplicationUpdateState reached =
                evaluateAwaitWake(appManager, application, done, signalled, awaitState);
            if (reached != null)
            {
                return reached;
            }
        }
    }

    /**
     * Evaluates one wake of {@link #pollUpdateStateUntilDone}. On a signalled wake the
     * event latch is reset (so an event arriving during evaluation is not lost) and the
     * pushed {@code observed} state is tested; on a timed wake the cached state is
     * re-read into {@code observed} and tested. Returns the satisfying state when
     * {@code done} now holds, otherwise {@code null} to keep waiting.
     *
     * @param signalled {@code true} when the latch fired (event), {@code false} on a
     *            timed safety-net wake
     * @return the state that satisfied {@code done}, or {@code null} to continue the loop
     */
    private static ApplicationUpdateState evaluateAwaitWake(IApplicationManager appManager,
            IApplication application, Predicate<ApplicationUpdateState> done, boolean signalled,
            AwaitState awaitState)
    {
        if (signalled)
        {
            // Reset the latch for the next event before re-evaluating, so an
            // event arriving during evaluation is not lost.
            awaitState.signal.set(new CountDownLatch(1));
            ApplicationUpdateState observed = awaitState.observed.get();
            return done.test(observed) ? observed : null;
        }
        // Timed wake — re-read the cached state as a fallback.
        // Same reason as the seeding read: replace only the value this loop last saw. A state
        // pushed by an event while we were polling is newer than the cached read, and storing
        // the read over it would drop the event this wait exists to catch.
        ApplicationUpdateState previous = awaitState.observed.get();
        ApplicationUpdateState polled = readUpdateState(appManager, application);
        ApplicationUpdateState current =
            awaitState.observed.compareAndSet(previous, polled) ? polled : awaitState.observed.get();
        return done.test(current) ? current : null;
    }

    /**
     * Value-based application match used to filter {@link IApplicationListener}
     * events. EDT may re-materialize {@link IApplication} instances for the same
     * application (implementations such as {@code InfobaseApplication} carry value
     * semantics with their own {@code equals}/{@code hashCode}), so a
     * reference-identity comparison would silently drop ALL push events for a
     * re-materialized instance and degrade the event-driven wait to polling the
     * lagging cached state — the exact lag this event-driven wait exists to avoid. Prefers
     * {@link IApplication#getId()} equality; falls back to {@code equals(...)}.
     * Null-safe and never throws into the listener.
     */
    static boolean isSameApplication(IApplication left, IApplication right)
    {
        if (left == right)
        {
            return true;
        }
        if (left == null || right == null)
        {
            return false;
        }
        try
        {
            String leftId = left.getId();
            String rightId = right.getId();
            if (leftId != null && rightId != null)
            {
                return leftId.equals(rightId);
            }
        }
        catch (RuntimeException e)
        {
            // Defensive: a flaky getId() implementation must not kill the event
            // listener — fall through to equals().
        }
        return left.equals(right);
    }

    /**
     * Reads {@link IApplicationManager#getUpdateState} defensively: any
     * {@link ApplicationException} is logged and mapped to
     * {@link ApplicationUpdateState#UNKNOWN} so the event-await never throws into
     * the launch hot path.
     */
    private static ApplicationUpdateState readUpdateState(IApplicationManager appManager,
            IApplication application)
    {
        try
        {
            ApplicationUpdateState state = appManager.getUpdateState(application);
            return state != null ? state : ApplicationUpdateState.UNKNOWN;
        }
        catch (ApplicationException e)
        {
            Activator.logError("Error reading application update state", e); //$NON-NLS-1$
            return ApplicationUpdateState.UNKNOWN;
        }
    }

    /**
     * Auto-chain executed before {@code workingCopy.launch()} when the caller
     * wants to bypass EDT's interactive "Update database?" dialog:
     * <ol>
     *   <li>Find every live launch matching {@code project + applicationId};</li>
     *   <li>Politely terminate each and wait — aborts on timeout (the IB would
     *       still be locked, defeating the purpose);</li>
     *   <li>Ask the change gate which of the requested projects differ from the content
     *       state of their last successful preparation, FORCE a derived-data recompute of
     *       those so a freshly edited extension {@code .cfe} is regenerated, then wait for
     *       it to settle; the unchanged ones get only the cheap derived-data drain;</li>
     *   <li>Run {@link #updateApplicationIfNeeded} to settle the IB in
     *       {@code UPDATED} state — the launch delegate then skips its dialog.
     *       EXCEPT for a STANDALONE-SERVER application
     *       ({@link DebugServerTargetSupport#isServerApplicationId}): updating one
     *       out-of-band starts the standalone server in RUN mode and holds a cached
     *       designer-agent connection that wedges the launch delegate's debug
     *       restart — for those the update is deferred to the
     *       delegate's coordinated path, whose dialog the YAXUnit tools'
     *       {@link LaunchUpdateDialogAutoConfirmer} arming auto-presses.</li>
     * </ol>
     *
     * <p>If any step fails, the result has {@code ok=false} and the caller must
     * abort instead of falling through to a launch that would hang on a modal.
     *
     * @param launchManager           Eclipse launch manager
     * @param project                 target project
     * @param applicationId           target {@code ATTR_APPLICATION_ID}
     * @param appManager              EDT application manager
     * @param terminateTimeoutSeconds polite-wait window per live launch
     * @param updateScope             the outer scope the preparation may recompute+update
     *            before the launch — within it the change gate still decides which projects
     *            are recomputed (see {@link #resolveUpdateScope(IProject, String)}); pass
     *            {@code null} or {@code "all"} for the configuration plus its
     *            dependent extensions. Unknown extension names fail fast with
     *            {@code ok=false} BEFORE any live launch is terminated (see
     *            {@link #validateUpdateScope(IProject, String)})
     */
    public static PreLaunchResult prepareForFreshLaunch(ILaunchManager launchManager,
            IProject project, String applicationId, IApplicationManager appManager,
            int terminateTimeoutSeconds, String updateScope)
    {
        return prepareForFreshLaunch(launchManager, project, applicationId, appManager,
            terminateTimeoutSeconds, updateScope, ExternalInfobaseChangesPolicy.DEFAULT);
    }

    /**
     * Same contract as
     * {@link #prepareForFreshLaunch(ILaunchManager, IProject, String, IApplicationManager, int, String)},
     * with the policy that answers EDT's "Infobase configuration changes" modal when the infobase
     * was changed outside EDT since the last EDT interaction (see
     * {@link ExternalInfobaseChangesPolicy}).
     *
     * @param launchManager the debug-platform launch manager
     * @param project the launch (configuration) project
     * @param applicationId the application the launch targets
     * @param appManager the EDT application manager
     * @param terminateTimeoutSeconds how long to wait for each swept launch to die
     * @param updateScope the caller's update scope (see {@link #resolveUpdateScope})
     * @param policy how to answer the external-changes conflict modal (may be {@code null})
     * @return the prep result
     */
    public static PreLaunchResult prepareForFreshLaunch(ILaunchManager launchManager,
            IProject project, String applicationId, IApplicationManager appManager,
            int terminateTimeoutSeconds, String updateScope, ExternalInfobaseChangesPolicy policy)
    {
        return prepareForFreshLaunch(launchManager, project, applicationId, appManager,
            terminateTimeoutSeconds, updateScope, policy, phase -> {
                // No sink: the caller does not report progress.
            });
    }

    /**
     * Same contract as
     * {@link #prepareForFreshLaunch(ILaunchManager, IProject, String, IApplicationManager, int, String, ExternalInfobaseChangesPolicy)},
     * additionally publishing the stage it is entering to {@code phaseSink}.
     *
     * <p>The prep runs for minutes on a real configuration while the caller can only hold the
     * MCP transport open for seconds, so "what is it doing right now?" is the one piece of
     * information a polling caller can act on. The sink is therefore called on ENTRY to each
     * stage ({@link #PHASE_TERMINATE} → {@link #PHASE_CHECK_CHANGES} →
     * {@link #PHASE_RECOMPUTE} and/or {@link #PHASE_SETTLE} → {@link #PHASE_DB_UPDATE}),
     * never after one completes: a label published on exit describes work that is already
     * finished and would have the reader waiting on the wrong thing.
     *
     * <p>Two of those stages are conditional, and that is why the sequence is not fixed: the
     * change gate publishes {@link #PHASE_RECOMPUTE} only for a scope that really contains a
     * changed project and {@link #PHASE_SETTLE} only for one that really contains an unchanged
     * one. A preparation that finds nothing changed never says "recompute" — saying it
     * anyway is what made callers report a permanent rebuild (#310).
     *
     * @param launchManager the debug-platform launch manager
     * @param project the launch (configuration) project
     * @param applicationId the application the launch targets
     * @param appManager the EDT application manager
     * @param terminateTimeoutSeconds how long to wait for each swept launch to die
     * @param updateScope the caller's update scope (see {@link #resolveUpdateScope})
     * @param policy how to answer the external-changes conflict modal (may be {@code null})
     * @param phaseSink receives the label of each stage as it is entered; never {@code null}
     * @return the prep result
     */
    public static PreLaunchResult prepareForFreshLaunch(ILaunchManager launchManager, // NOSONAR pass-through signature; the sink is the 8th value, not a new concern
            IProject project, String applicationId, IApplicationManager appManager,
            int terminateTimeoutSeconds, String updateScope, ExternalInfobaseChangesPolicy policy,
            Consumer<String> phaseSink)
    {
        return prepareForFreshLaunch(launchManager, project, applicationId, appManager,
            terminateTimeoutSeconds, updateScope, policy, phaseSink, OPERATION_LOCK_TIMEOUT_MS);
    }

    /**
     * Same contract, with the launch-lock deadline supplied instead of taken from
     * {@link #OPERATION_LOCK_TIMEOUT_MS} — the seam a test uses to pin what a contended
     * acquisition does without waiting out the production bound.
     *
     * @param lockTimeoutMs the bound on acquiring {@link #lockFor}
     * @return the prep result
     */
    static PreLaunchResult prepareForFreshLaunch(ILaunchManager launchManager, // NOSONAR pass-through signature; the lock bound is a deadline, not a new concern
            IProject project, String applicationId, IApplicationManager appManager,
            int terminateTimeoutSeconds, String updateScope, ExternalInfobaseChangesPolicy policy,
            Consumer<String> phaseSink, long lockTimeoutMs)
    {
        if (launchManager == null)
        {
            return new PreLaunchResult(false, 0, "Launch manager is not available"); //$NON-NLS-1$
        }
        if (project == null)
        {
            return new PreLaunchResult(false, 0, "Project is null"); //$NON-NLS-1$
        }

        // A typo'd or unknown extension name in updateScope is a HARD ERROR and
        // must fail BEFORE anything destructive happens (terminating live
        // launches, recompute, DB update): a silently narrowed scope would skip
        // the recompute of the intended extension and produce the exact
        // stale-green run updateScope was built to prevent.
        String scopeError = validateUpdateScope(project, updateScope);
        if (scopeError != null)
        {
            return new PreLaunchResult(false, 0, scopeError);
        }

        // Per-key lock prevents concurrent run_yaxunit_tests / debug_yaxunit_tests
        // calls targeting the same IB from racing on terminate + update. Other
        // (project, applicationId) pairs are unaffected. The lock is reentrant,
        // so callers may already hold it when wrapping their full spawn+register
        // sequence around the auto-chain; a re-entrant acquisition is never CONTENDED.
        LaunchLock lock = lockFor(project.getName(), applicationId);
        Acquisition acquisition = lock.tryAcquire(lockTimeoutMs, null);
        if (!acquisition.acquired())
        {
            return new PreLaunchResult(false, 0,
                lockNotAcquiredMessage(acquisition, project.getName(), applicationId, lockTimeoutMs)
                    + " Nothing was terminated, recomputed or updated; retry once that operation " //$NON-NLS-1$
                    + "finishes."); //$NON-NLS-1$
        }
        // The chain ends in a database update, so it is admitted against a base project change before its
        // first side effect and stays admitted until it returns; the update itself is admitted once more
        // where the platform call is made.
        PublicationAdmission.Publication publication = null;
        try
        {
            publication = PublicationAdmission.shared().admitReading(() -> PublicationScope.of(project),
                "the pre-launch preparation of application '" + applicationId + "' in project '" //$NON-NLS-1$ //$NON-NLS-2$
                    + project.getName() + "'"); //$NON-NLS-1$
            if (!publication.admitted())
            {
                return new PreLaunchResult(false, 0,
                    PublicationAdmission.refusal(publication.reservedBy(), project.getName())
                        + " Nothing was terminated, recomputed or updated."); //$NON-NLS-1$
            }
            // Prune terminated entries so a stale registration cannot
            // permanently block future auto-chains.
            OWNED_LAUNCHES.removeIf(ILaunch::isTerminated);

            phaseSink.accept(PHASE_TERMINATE);
            TerminationOutcome outcome = new TerminationOutcome();
            terminateMatchingLiveLaunches(launchManager, project, applicationId,
                terminateTimeoutSeconds, outcome);
            if (outcome.error != null)
            {
                return new PreLaunchResult(false, outcome.terminated, outcome.error);
            }

            sweepStaleAttachLaunches(launchManager, project, terminateTimeoutSeconds, outcome);
            if (outcome.error != null)
            {
                return new PreLaunchResult(false, outcome.terminated, outcome.error);
            }

            return finalizeFreshLaunchPrep(project, applicationId, appManager, updateScope, policy,
                outcome.terminated, phaseSink);
        }
        finally
        {
            try
            {
                if (publication != null)
                {
                    publication.close();
                }
            }
            finally
            {
                lock.unlock();
            }
        }
    }

    /**
     * Mutable accumulator threaded through the {@link #prepareForFreshLaunch} sweep
     * helpers: {@link #terminated} is the running count of swept launches, and
     * {@link #error} is set to the first blocking error message (a populated value tells
     * the caller to abort with {@code new PreLaunchResult(false, terminated, error)},
     * exactly the inline early-returns did).
     */
    private static final class TerminationOutcome
    {
        int terminated;
        String error;
    }

    /**
     * First pass of {@link #prepareForFreshLaunch}: politely terminates every live launch
     * whose application id matches {@code applicationId}, incrementing
     * {@code outcome.terminated} per success. Sets {@code outcome.error} (and stops) when a
     * matching launch is MCP-owned (another test run in progress) or fails to terminate in
     * time — the SAME two messages the inline loop returned. Leaves {@code outcome.error}
     * {@code null} when the pass completes cleanly.
     */
    private static void terminateMatchingLiveLaunches(ILaunchManager launchManager,
            IProject project, String applicationId, int terminateTimeoutSeconds,
            TerminationOutcome outcome)
    {
        for (ILaunch live : LaunchConfigUtils.getAllLiveLaunches(launchManager,
            project.getName()))
        {
            if (!applicationId.equals(LaunchConfigUtils.getApplicationIdFor(live)))
            {
                continue;
            }
            String name = live.getLaunchConfiguration() != null
                ? live.getLaunchConfiguration().getName() : UNKNOWN_LABEL;
            // Identity-equals lookup against the OWNED registry — relies on
            // the invariant that callers pass the exact ILaunch instance
            // returned by workingCopy.launch() to registerOwnedLaunch.
            if (OWNED_LAUNCHES.contains(live))
            {
                outcome.error = "Another test run is already in progress for this IB " //$NON-NLS-1$
                    + "(launch '" + name + "'). Wait for it to finish " //$NON-NLS-1$ //$NON-NLS-2$
                    + "(call this tool again later with the same arguments), " //$NON-NLS-1$
                    + "or call `terminate_launch` to stop it first."; //$NON-NLS-1$
                return;
            }
            boolean done = terminateAndWait(live, terminateTimeoutSeconds);
            if (!done)
            {
                outcome.error = "Could not terminate previous launch '" + name //$NON-NLS-1$
                    + "' within " + terminateTimeoutSeconds //$NON-NLS-1$
                    + "s. Call `terminate_launch` with `force=true` to kill " //$NON-NLS-1$
                    + "the stuck process, then retry."; //$NON-NLS-1$
                return;
            }
            outcome.terminated++;
        }
    }

    /**
     * Second pass of {@link #prepareForFreshLaunch}: disconnects stale Attach launches on
     * the project. Attach configs don't carry a real {@code ATTR_APPLICATION_ID}
     * ({@code getApplicationIdFor} synthesises {@code "attach:<name>"}, which never equals a
     * runtime client's UUID, so the first pass never sweeps them); a lingering Attach can
     * mask which 1C client holds the IB. Killing an Attach launch is just a debugger
     * disconnect — the 1C server keeps running. Sets {@code outcome.error} only for an
     * MCP-owned Attach (the same fast-fail message as before); a non-confirming disconnect
     * is logged and skipped (best-effort), and each confirmed disconnect increments
     * {@code outcome.terminated}.
     */
    private static void sweepStaleAttachLaunches(ILaunchManager launchManager, IProject project,
            int terminateTimeoutSeconds, TerminationOutcome outcome)
    {
        for (ILaunch live : LaunchConfigUtils.getAllLiveLaunches(launchManager, // NOSONAR intentional multiple loop exits; restructuring with flags would reduce readability
            project.getName()))
        {
            if (!LaunchConfigUtils.isAttachConfig(live.getLaunchConfiguration()))
            {
                continue;
            }
            String name = live.getLaunchConfiguration() != null
                ? live.getLaunchConfiguration().getName() : UNKNOWN_LABEL;
            // Defensive: today both YAXUnit tools register only runtime
            // launches, so an Attach in OWNED is purely hypothetical. If a
            // future tool starts registering Attach launches as owned, we
            // intentionally fast-fail here rather than skipping — at the
            // attach-pass level we don't know which IB the foreign attach
            // targets, and silent skip would risk a spawn that hangs on a
            // locked IB until the MCP timeout. The error message points the
            // caller at terminate_launch, which is the right escape hatch.
            if (OWNED_LAUNCHES.contains(live))
            {
                outcome.error = "An Attach debug session for this project is owned by another " //$NON-NLS-1$
                    + "MCP tool (launch '" + name + "'). Wait for it to finish, " //$NON-NLS-1$ //$NON-NLS-2$
                    + "or call `terminate_launch` to disconnect it first."; //$NON-NLS-1$
                return;
            }
            boolean done = terminateAndWait(live, terminateTimeoutSeconds);
            if (!done)
            {
                // An Attach disconnect that doesn't complete is unusual but
                // not fatal to the test run: Attach launches don't hold the
                // IB lock (the foreign 1C client does), so a stuck disconnect
                // shouldn't block the new spawn. Log and continue.
                Activator.logError("Could not disconnect stale Attach launch '" //$NON-NLS-1$
                    + name + "' within " + terminateTimeoutSeconds //$NON-NLS-1$
                    + "s, continuing with the auto-chain", null); //$NON-NLS-1$
                continue;
            }
            // Surface attach disconnects in the log because the per-call
            // PreLaunchResult counter slips them into the same total as
            // runtime terminations — without this line, post-mortems can't
            // tell which launches the second pass swept.
            Activator.logInfo("Pre-launch auto-chain disconnected stale Attach launch '" //$NON-NLS-1$
                + name + "' on project " + project.getName()); //$NON-NLS-1$
            outcome.terminated++;
        }
    }

    /**
     * Final stage of {@link #prepareForFreshLaunch} after the terminate passes: runs the change
     * gate over the scope and drains incremental derived data (forcing only dirty extensions), then either defers the DB update to the launch
     * delegate (standalone-server applications) or runs {@link #updateApplicationIfNeeded}
     * and gates on it, marking the scope prepared on the success paths only. Returns the
     * SAME {@link PreLaunchResult} (ok / error, with the supplied {@code terminated} count)
     * the inline tail produced.
     *
     * @param terminated the swept-launch count accumulated by the terminate passes
     * @param phaseSink receives the label of each stage as it is entered
     */
    private static PreLaunchResult finalizeFreshLaunchPrep(IProject project, String applicationId, // NOSONAR pass-through signature; the sink is the 7th value, not a new concern
            IApplicationManager appManager, String updateScope, ExternalInfobaseChangesPolicy policy,
            int terminated, Consumer<String> phaseSink)
    {
        // Snapshot before draining so changes during preparation cannot certify later content.
        phaseSink.accept(PHASE_CHECK_CHANGES);
        List<IProject> scopeProjects = resolveUpdateScope(project, updateScope);
        PrepareSnapshot prepareSnapshot;
        try
        {
            prepareSnapshot = recomputeAndSettleIfDirty(scopeProjects, phaseSink);
        }
        catch (IllegalStateException e)
        {
            return new PreLaunchResult(false, terminated, e.getMessage());
        }

        // A STANDALONE-SERVER application (literal
        // "ServerApplication." id prefix) must NOT be DB-updated out-of-band
        // here. IApplicationManager.update on a ServerApplication routes through
        // ServerApplicationBehaviourDelegate.update →
        // JobBasedServerModulePublisher.publish, which STARTS the standalone
        // server in RUN mode and caches a live designer-agent connection in the
        // global DesignerSessionPool; the launch delegate then needs the server
        // in DEBUG mode, and the restart's teardown of that cached connection
        // wedges the launch. Defer to the delegate's coordinated path instead —
        // EDT's native ApplicationUiSupport.ensureUpdated prepares the server
        // directly in the target mode FIRST and only then updates (no restart).
        // Both YAXUnit tools arm LaunchUpdateDialogAutoConfirmer around
        // workingCopy.launch, so the delegate's "Application update" dialog
        // (shown only when the IB is stale) is auto-pressed; when the IB is in
        // sync there is no dialog at all. The terminate-stale passes and the
        // recompute/settle above still ran — they do not open IB connections.
        if (DebugServerTargetSupport.isServerApplicationId(applicationId))
        {
            Activator.logInfo("Pre-launch auto-chain: server application: deferring DB update " //$NON-NLS-1$
                + "to the launch delegate's coordinated path (auto-confirmed): applicationId=" //$NON-NLS-1$
                + applicationId);
            // Success path: record the prepared content state of all scope projects
            // so the next call skips the recompute when nothing changed (and keeps
            // the dirty flag on a change-during-recompute).
            PreLaunchChangeTracker.markPrepared(scopeProjects, prepareSnapshot);
            return new PreLaunchResult(true, terminated, null);
        }

        // settleAfterPossibleRecompute=true: we may JUST have forced a recompute, so a
        // cached UPDATED may lag the freshly regenerated .cfe — wait out the settle
        // window before trusting "no update needed". The settle is kept
        // UNCONDITIONALLY: the lagging UPDATE_STATE_CHANGED push this window
        // exists for arrives AFTER the recompute drain (it is emitted by the
        // applications-layer infobase-sync checker, which the drained build /
        // derived-data job families do NOT cover), so no during-drain probe can
        // prove it will not come. Note that "this call recomputed nothing" does NOT
        // make the cached flag trustworthy either: the recompute may have been done
        // seconds ago by the preparation of ANOTHER application of the same project
        // (the per-(project, applicationId) lock does not serialise those), and this
        // application's cached UPDATED can still be lagging that regeneration. The
        // window costs ~5s; skipping it can cost a silently green run against a
        // stale infobase. The plain launch path passes false because it never
        // recomputes at all.
        // The blocking-modal arming lives in performUpdateAndAwaitApplied - the single point
        // where the update is actually issued - so every caller of the pre-launch update is
        // covered, not just this one; see the comment there.
        phaseSink.accept(PHASE_DB_UPDATE);
        Optional<String> updateErr =
            updateApplicationIfNeeded(project, applicationId, appManager, true, policy);
        if (updateErr.isPresent())
        {
            // Error path: do NOT mark prepared — the next call must recompute.
            return new PreLaunchResult(false, terminated, updateErr.get());
        }
        // Success path: record the prepared content state of the scope.
        PreLaunchChangeTracker.markPrepared(scopeProjects, prepareSnapshot);
        return new PreLaunchResult(true, terminated, null);
    }

    /**
     * Convenience: returns the configured default terminate timeout (in seconds)
     * shared with the {@code terminate_launch} tool, so the auto-chain honours
     * the same preference.
     */
    public static int getDefaultTerminateTimeoutSeconds()
    {
        return ToolParameterSettings.getInstance()
            .getParameterValue("terminate_launch", "timeoutSeconds", 10); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Returns the workbench {@link Display} WITHOUT creating one, or {@code null}
     * in a headless runtime (no workbench).
     *
     * <p>{@code Display.getDefault()} is the wrong probe for "is there a UI?":
     * per the SWT contract it CREATES a display owned by the calling thread when
     * none exists, so it never returns {@code null}. On a headless MCP worker
     * that stray display is never pumped — an {@code asyncExec} queued on it
     * silently never runs (see {@code LaunchTool.performLaunch}),
     * and a later {@code syncExec} against it from a different thread blocks
     * forever (see {@link LaunchUpdateDialogAutoConfirmer}). The
     * workbench probe hands out only a display that a real UI thread is already
     * dispatching.
     *
     * <p>Shared by {@code LaunchTool} and
     * {@link LaunchUpdateDialogAutoConfirmer} so the probe idiom lives in
     * exactly one place.
     */
    public static Display workbenchDisplayOrNull()
    {
        if (!PlatformUI.isWorkbenchRunning())
        {
            return null;
        }
        try
        {
            return PlatformUI.getWorkbench().getDisplay();
        }
        catch (IllegalStateException e)
        {
            // Workbench shut down between the check and the call (shutdown race).
            return null;
        }
    }

    /**
     * Returns the active SWT {@link Shell} (or the first available one) to seed
     * an {@link ExecutionContext} so EDT can parent its dialogs correctly.
     * Returns {@code null} in headless environments where no shell exists.
     *
     * <p>Probes via {@link #workbenchDisplayOrNull()} — NOT
     * {@code Display.getDefault()}, which would CREATE a display owned by the
     * calling thread in a headless runtime: the stray
     * display is never pumped, so the {@code syncExec} below would block forever
     * when issued from another thread. With the workbench probe, headless
     * callers simply get {@code null} (no dialogs can appear there anyway).
     *
     * <p>Shared by every tool that builds an {@code ExecutionContext} before
     * calling {@link IApplicationManager#update} (update_database, launch,
     * the YAXUnit auto-chain) so the SWT-grab logic lives in exactly one place.
     */
    public static Shell grabActiveShell()
    {
        Display display = workbenchDisplayOrNull();
        if (display == null || display.isDisposed())
        {
            return null;
        }
        final Shell[] holder = new Shell[1];
        display.syncExec(() -> holder[0] = activeOrFirstShell(display));
        return holder[0];
    }

    /**
     * The shell this class hands out: the active one, or the first one there is. Extracted so the
     * unbounded and bounded probes cannot drift apart on WHICH shell they mean.
     * <p>
     * Must run on the UI thread.
     * </p>
     *
     * @param display the live display
     * @return a shell, or {@code null} when the workbench has none
     */
    private static Shell activeOrFirstShell(Display display)
    {
        Shell active = display.getActiveShell();
        if (active != null)
        {
            return active;
        }
        Shell[] shells = display.getShells();
        return shells.length > 0 ? shells[0] : null;
    }

    /**
     * How a bounded shell probe ended, so a caller can tell "there is no window" from "the UI
     * never answered". The two need different words to a human and, before a destructive
     * operation, they are the difference between "nobody is there" and "somebody is stuck".
     */
    public enum ShellProbeOutcome
    {
        /** A shell was obtained. */
        SHELL,
        /** The UI answered, and there is no shell - or there is no display at all. */
        NO_SHELL,
        /** The UI thread did not answer within the budget. */
        TIMED_OUT
    }

    /** The result of {@link #grabActiveShellWithin(long)}: how it ended, and the shell if any. */
    public static final class ShellProbe
    {
        private final ShellProbeOutcome outcome;
        private final Shell shell;

        ShellProbe(ShellProbeOutcome outcome, Shell shell)
        {
            this.outcome = outcome;
            this.shell = shell;
        }

        /**
         * @return how the probe ended
         */
        public ShellProbeOutcome outcome()
        {
            return outcome;
        }

        /**
         * @return the shell, or {@code null} unless {@link #outcome()} is
         *         {@link ShellProbeOutcome#SHELL}
         */
        public Shell shell()
        {
            return shell;
        }
    }

    /**
     * {@link #grabActiveShell()} with a deadline, for callers that must not wait forever.
     * <p>
     * The unbounded form asks the UI thread with {@code syncExec} and waits as long as that thread
     * takes. On a workbench whose UI thread is wedged that is forever - and a caller holding a
     * lock goes on holding it, so every later call for the same resource queues behind a wait that
     * will not end. The destructive-consent gate is exactly such a caller.
     * </p>
     * <p>
     * {@link BoundedUiCall} dispatches the read inline or waits at most {@code timeoutMillis}.
     * A late answer only fills a holder nobody is waiting on any more.
     * </p>
     * <p>
     * A timeout is its OWN outcome and is never reported as "no shell". Collapsing the two would
     * tell a stuck operator they are running headless and send them to the launch bypass, when
     * what they actually need is to free the UI thread - and inside a gate, "there is no UI" has
     * to keep meaning precisely that.
     * </p>
     *
     * @param timeoutMillis how long to wait for the UI thread, in milliseconds
     * @return how the probe ended, and the shell when one was obtained
     */
    public static ShellProbe grabActiveShellWithin(long timeoutMillis)
    {
        return grabActiveShellWithin(BoundedUiCall.workbenchExecutorOrNull(),
            () -> activeOrFirstShell(Display.getCurrent()), timeoutMillis);
    }

    static ShellProbe grabActiveShellWithin(BoundedUiCall.UiExecutor executor,
        Supplier<Shell> readShell, long timeoutMillis)
    {
        final Shell[] holder = new Shell[1];
        BoundedUiCall.Dispatch dispatched = BoundedUiCall.dispatch(executor,
            () -> holder[0] = readShell.get(), timeoutMillis, BoundedUiCall.UiThreadPolicy.RUN_INLINE);
        switch (dispatched.outcome())
        {
            case COMPLETED:
                return inlineShellAnswer(holder[0]);
            case NO_UI, SUBMISSION_FAILED:
                return new ShellProbe(ShellProbeOutcome.NO_SHELL, null);
            case TIMED_OUT:
                return new ShellProbe(ShellProbeOutcome.TIMED_OUT, null);
            default:
                throw new IllegalStateException("Unexpected shell dispatch outcome: " + dispatched.outcome());
        }
    }

    /**
     * Turns a shell read that needed no waiting into an outcome.
     * <p>
     * Package-visible for the test that pins the property this branch must keep: an answer given
     * INLINE is never a timeout. "No shell" and "nobody answered" are different verdicts with
     * different remedies, and the caller on the UI thread has, by definition, an answer.
     * </p>
     *
     * @param shell the shell read on the calling (UI) thread, or {@code null} when there is none
     * @return {@link ShellProbeOutcome#SHELL} with that shell, else {@link ShellProbeOutcome#NO_SHELL}
     */
    static ShellProbe inlineShellAnswer(Shell shell)
    {
        return shell != null ? new ShellProbe(ShellProbeOutcome.SHELL, shell)
            : new ShellProbe(ShellProbeOutcome.NO_SHELL, null);
    }

    /**
     * Waits for a posted shell question to be answered, and turns the wait into an outcome.
     * <p>
     * Package-visible and free of SWT ON PURPOSE: the deadline is the whole point of the bounded
     * probe, and a UI thread that never answers is precisely what cannot be arranged in a
     * headless test runtime. Given the latch, it can - a latch that is never counted down IS a
     * wedged UI thread, as far as this code is concerned.
     * </p>
     *
     * @param answered counted down by the UI thread once it has filled {@code holder}
     * @param holder receives the shell, or keeps {@code null} when there is none
     * @param timeoutMillis how long to wait
     * @return {@link ShellProbeOutcome#TIMED_OUT} when the answer did not arrive in time,
     *         otherwise what the answer was
     */
    static ShellProbe awaitShellAnswer(CountDownLatch answered, Shell[] holder, long timeoutMillis)
    {
        if (!BoundedUiCall.await(answered, timeoutMillis))
        {
            return new ShellProbe(ShellProbeOutcome.TIMED_OUT, null);
        }
        return inlineShellAnswer(holder[0]);
    }

    // ==================================================================================
    // Existing-CLIENT-session layer. Moved here from
    // LaunchTool so EVERY tool that spawns a 1C client (launch, the YAXUnit
    // debug path) shares ONE detect+terminate policy: a session counts as an existing
    // CLIENT session only with ≥1 live CLIENT-typed thread on a target not owned
    // by a standalone-server launch (DebugServerTargetSupport.findFirstLiveClientThread).
    // ==================================================================================

    /** Max wait (ms) for a non-interactive terminate to take effect — mirrors the
     * delegate's {@code terminateOldDebugSessions} ~3s grace. */
    private static final long RESTART_TERMINATE_TIMEOUT_MS = 3000L;

    /**
     * The single existing-session decision: one
     * {@code (project, applicationId)} resolves to AT MOST one
     * {@link ExistingClientSession} via {@link #resolveExistingClientSession}, and
     * every call site funnels that result through one policy point (the
     * {@code restartIfRunning} handler in {@code LaunchTool}, or
     * {@link #ensureNoExistingClientSession} for the always-fresh YAXUnit debug
     * path), so the decision is honored identically in EVERY path — by-name and
     * by-project+application, and BOTH the {@link DebugSessionRegistry}
     * ({@code ILaunchManager}) guards and the {@link DebugServerTargetSupport}
     * (target-manager) detect.
     *
     * <p>A session is a real CLIENT session worth short-circuiting/terminating only
     * when it is either:
     * <ul>
     *   <li>a DEBUG launch/target with ≥1 non-terminated CLIENT-typed thread — a
     *       thin-client debug session
     *       ({@link DebugServerTargetSupport#findFirstLiveClientThread} applies the
     *       canonical {@code DebugTargetTypeUtil} classifier to
     *       {@code IRuntimeDebugTargetThread.getType()}), or</li>
     *   <li>a RUN-mode launch — a genuine running 1C client that carries NO debug
     *       target at all (the already-running guard); the thread-type gate
     *       does not apply because there is no debug target to inspect.</li>
     * </ul>
     * A target owned by a standalone-server launch is excluded even with live client
     * threads. A DEBUG launch/target whose live threads are all server-typed (a debug-mode
     * standalone server carries a live thread typed {@code SERVER}) — or that has no
     * live thread at all (profiling/idle server target) — is NEVER a client session:
     * it must not short-circuit the client (the client proceeds and attaches) and
     * must never be terminated.
     */
    public static final class ExistingClientSession
    {
        /**
         * The owning Eclipse launch. Non-{@code null} for the {@code ILaunchManager}
         * paths (it IS the terminate handle when {@link #liveTarget} is {@code null},
         * the RUN-mode case); may be {@code null} for the target-manager path, where
         * {@link #liveTarget} is always set and is the terminate handle instead.
         */
        public final ILaunch launch;
        /**
         * The matched live DEBUG target with ≥1 live CLIENT-typed thread, or
         * {@code null} when the session is a RUN-mode launch (no debug target).
         * Drives the terminate path: a target is terminated via the target; a
         * RUN-mode launch via the launch.
         */
        public final IDebugTarget liveTarget;
        /** The session's launch mode (e.g. {@code debug}, {@code run}). */
        public final String mode;

        public ExistingClientSession(ILaunch launch, IDebugTarget liveTarget, String mode)
        {
            this.launch = launch;
            this.liveTarget = liveTarget;
            this.mode = mode;
        }
    }

    /**
     * Resolves the ONE live CLIENT session the {@code ILaunchManager} knows for the
     * given applicationId, with the CLIENT-typed-thread discriminator applied so a
     * standalone-SERVER / profiling session never matches — including
     * a debug-mode standalone server whose live thread is typed {@code SERVER}.
     *
     * <p>Order, mirroring the legacy guards it unifies:
     * <ol>
     *   <li>{@link DebugSessionRegistry#findActiveTarget} — a non-terminated DEBUG
     *       target for this app id. It matches ONLY when that target also carries a
     *       live CLIENT-typed thread
     *       ({@link DebugServerTargetSupport#findFirstLiveClientThread}); a
     *       server/profiling target is rejected so the client proceeds.</li>
     *   <li>{@link DebugSessionRegistry#findActiveLaunch} — any non-terminated launch
     *       for this app id, catching a RUN-mode (or otherwise debug-target-less)
     *       client the target scan misses. A RUN-mode launch carries no debug target,
     *       so it is a genuine running client (returned as a session with a
     *       {@code null} target). A DEBUG launch is returned ONLY when one of its
     *       debug targets has a live CLIENT-typed thread — otherwise it is the same
     *       server session and is rejected.</li>
     * </ol>
     *
     * @param applicationId the application id (real or synthetic); {@code null}/empty
     *     never matches
     * @return the live client session, or {@code null} when none exists (so the
     *     caller proceeds to launch, including when only a server session shares
     *     this app id)
     */
    public static ExistingClientSession resolveExistingClientSession(String applicationId)
    {
        if (applicationId == null || applicationId.isEmpty())
        {
            return null;
        }
        // The two ILaunchManager views the legacy guards used, now run through one
        // type-aware decision (decideExistingClientSession). The lookups are the only
        // workbench-bound part; the decision is pure and unit-tested.
        return decideExistingClientSession(
            DebugSessionRegistry.findActiveTarget(applicationId),
            DebugSessionRegistry.findActiveLaunch(applicationId));
    }

    /**
     * The PURE existing-client decision over the two {@code ILaunchManager} views
     * — split out from {@link #resolveExistingClientSession}
     * so the CLIENT-typed-thread discrimination is unit-testable without a live
     * workbench.
     *
     * <ol>
     *   <li>{@code activeTarget} (from {@link DebugSessionRegistry#findActiveTarget}) —
     *       a live DEBUG target. Matches a client ONLY when it carries a live
     *       CLIENT-typed thread
     *       ({@link DebugServerTargetSupport#findFirstLiveClientThread}); a target
     *       whose live threads are all server-typed (debug-mode standalone server) or
     *       absent (profiling/idle server) is rejected here.</li>
     *   <li>{@code activeLaunch} (from {@link DebugSessionRegistry#findActiveLaunch}) —
     *       any non-terminated launch the target scan missed. A live-CLIENT-thread
     *       debug target it owns ⇒ client; ZERO debug targets ⇒ genuine RUN-mode
     *       client (the already-running guard); debug target(s) but none with a live
     *       CLIENT-typed thread ⇒ server session ⇒ NOT a client (returns
     *       {@code null}, so the client proceeds and attaches).</li>
     * </ol>
     *
     * @param activeTarget the live DEBUG target for the app id, or {@code null}
     * @param activeLaunch a non-terminated launch for the app id, or {@code null}
     * @return the live client session, or {@code null} when none is a real client
     */
    public static ExistingClientSession decideExistingClientSession(IDebugTarget activeTarget,
        ILaunch activeLaunch)
    {
        // 1) A live DEBUG target with a live CLIENT-typed thread = a real client
        //    debug session. A live SERVER-typed thread (debug-mode standalone server)
        //    deliberately does NOT match.
        if (activeTarget != null
            && DebugServerTargetSupport.findFirstLiveClientThread(activeTarget) != null)
        {
            ILaunch launch = activeTarget.getLaunch();
            String mode = launch != null ? launch.getLaunchMode() : ILaunchManager.DEBUG_MODE;
            return new ExistingClientSession(launch, activeTarget, mode);
        }

        // 2) A non-terminated launch the target scan missed (e.g. RUN mode, no debug
        //    target). A RUN-mode launch is a genuine running client and short-circuits
        //    as before; a DEBUG launch with debug target(s) but no live CLIENT-typed
        //    thread is the same standalone-server session and must NOT short-circuit
        //    the client.
        if (activeLaunch == null)
        {
            return null;
        }
        IDebugTarget liveTarget = firstLiveClientThreadTarget(activeLaunch);
        if (liveTarget != null)
        {
            // A live CLIENT debug target this launch owns — a client debug session.
            return new ExistingClientSession(activeLaunch, liveTarget, activeLaunch.getLaunchMode());
        }
        if (activeLaunch.getDebugTargets().length == 0)
        {
            // No debug target at all (RUN mode, or a launch that never produced one):
            // a genuine running client — the already-running guard. There is
            // no server debug target to confuse it with.
            return new ExistingClientSession(activeLaunch, null, activeLaunch.getLaunchMode());
        }
        // The launch HAS debug target(s) but none carries a live CLIENT-typed thread —
        // a standalone-server / profiling session. Do NOT short-circuit; the client
        // proceeds and attaches.
        return null;
    }

    /**
     * True when the launch holds neither a process nor a debug target: it is still starting
     * (a database update or an EDT dialog) or was cancelled at a dialog. Eclipse never reports
     * such a launch as terminated.
     */
    public static boolean emptyLaunch(ILaunch launch)
    {
        if (launch == null)
        {
            return false;
        }
        var processes = launch.getProcesses();
        var targets = launch.getDebugTargets();
        // Unknown children (null) are never read as "nothing started".
        return processes != null && targets != null && processes.length == 0 && targets.length == 0;
    }

    /**
     * True when the launch started processes and every one has exited, although the launch
     * itself may still hold a debug target EDT has not finished ending.
     */
    public static boolean clientExited(ILaunch launch)
    {
        var processes = launch == null ? null : launch.getProcesses();
        if (processes == null || processes.length == 0)
        {
            return false;
        }
        for (org.eclipse.debug.core.model.IProcess process : processes)
        {
            if (process != null && !process.isTerminated())
            {
                return false;
            }
        }
        return true;
    }

    /**
     * @return the first debug target of {@code launch} that carries a non-terminated
     *     CLIENT-typed thread
     *     ({@link DebugServerTargetSupport#findFirstLiveClientThread}), or
     *     {@code null} when the launch has no such live-client target (e.g. its only
     *     target is a debug-mode standalone server, whose live thread is typed
     *     SERVER). Best-effort.
     */
    static IDebugTarget firstLiveClientThreadTarget(ILaunch launch)
    {
        if (launch == null)
        {
            return null;
        }
        for (IDebugTarget target : launch.getDebugTargets())
        {
            if (target != null && !target.isTerminated()
                && DebugServerTargetSupport.findFirstLiveClientThread(target) != null)
            {
                return target;
            }
        }
        return null;
    }

    /**
     * Terminates the given live CLIENT debug target non-interactively and waits up
     * to {@link #RESTART_TERMINATE_TIMEOUT_MS} for it to die, then clears the
     * registry for {@code appId} — mirroring the delegate's
     * {@code terminateOldDebugSessions} (terminate → short wait → proceed) and the
     * {@code terminate_launch} cleanup (forget the application so a half-dead client
     * is not raced). Best-effort: a termination failure is logged, not thrown — the
     * caller proceeds to launch regardless, and if a stale client lingers the launch
     * delegate's modal is the armed auto-confirmer's job. Callers must only ever pass
     * a target the type-aware discriminator matched as a CLIENT — never a server
     * target.
     *
     * @return {@code true} when the target was observed terminated within
     *     {@link #RESTART_TERMINATE_TIMEOUT_MS}; {@code false} on a {@code null} target or
     *     when the wait elapsed without confirming death (a warning is logged) — callers
     *     must NOT report "terminated" on a {@code false} return.
     */
    public static boolean terminateExistingSessionAndWait(IDebugTarget target, String appId)
    {
        return terminateExistingSessionAndWait(target, appId, RESTART_TERMINATE_TIMEOUT_MS);
    }

    /**
     * Polls {@code isTerminated} until it reports {@code true} or {@code timeoutMs}
     * elapses, sleeping {@link LaunchConfigUtils#LAUNCH_POLL_INTERVAL_MS} between
     * checks. Shared by {@link #terminateExistingSessionAndWait(IDebugTarget, String, long)}
     * and {@link #terminateExistingLaunchAndWait(ILaunch, String)} — preserves the exact
     * original loop behaviour: a {@link RuntimeException} from the probe or an interruption
     * (after re-asserting the interrupt flag) breaks the wait and returns the
     * confirmation seen so far.
     *
     * @return {@code true} when {@code isTerminated} returned {@code true} within the window;
     *     {@code false} when the deadline elapsed or the wait was broken early.
     */
    private static boolean waitForTerminated(BooleanSupplier isTerminated, long timeoutMs)
    {
        boolean terminated = false;
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) // NOSONAR intentional multiple loop exits; restructuring with flags would reduce readability
        {
            try
            {
                if (isTerminated.getAsBoolean())
                {
                    terminated = true;
                    break;
                }
            }
            catch (RuntimeException e)
            {
                break;
            }
            try
            {
                Thread.sleep(LaunchConfigUtils.LAUNCH_POLL_INTERVAL_MS);
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
                break;
            }
        }
        return terminated;
    }

    /**
     * Timeout-parameterized seam of {@link #terminateExistingSessionAndWait(IDebugTarget, String)}
     * — package-private so the headless test can exercise the timeout-elapsed path without
     * waiting out the full production window. Production callers always go through the public
     * overload ({@link #RESTART_TERMINATE_TIMEOUT_MS}).
     */
    static boolean terminateExistingSessionAndWait(IDebugTarget target, String appId, long timeoutMs)
    {
        if (target == null)
        {
            if (appId != null && !appId.isEmpty())
            {
                DebugSessionRegistry.get().forgetApplication(appId);
            }
            return false;
        }
        try
        {
            if (target.canTerminate())
            {
                target.terminate();
            }
        }
        catch (Exception e)
        {
            Activator.logError("Error terminating existing debug session before restart", e); //$NON-NLS-1$
        }
        boolean terminated = waitForTerminated(target::isTerminated, timeoutMs);
        if (!terminated)
        {
            Activator.logWarning("Existing client debug session did not confirm termination within " //$NON-NLS-1$
                + timeoutMs + "ms (applicationId=" + appId //$NON-NLS-1$
                + ") — the infobase may still be held"); //$NON-NLS-1$
        }
        if (appId != null && !appId.isEmpty())
        {
            DebugSessionRegistry.get().forgetApplication(appId);
        }
        return terminated;
    }

    /**
     * Terminates the given running launch non-interactively (the RUN-mode / no-debug-
     * target client case) and waits up to {@link #RESTART_TERMINATE_TIMEOUT_MS} for it
     * to die, then clears the registry for {@code appId} — the launch analogue of
     * {@link #terminateExistingSessionAndWait}. Best-effort: a failure is logged, not
     * thrown; the caller proceeds to launch regardless.
     *
     * @return {@code true} when the launch was observed terminated within
     *     {@link #RESTART_TERMINATE_TIMEOUT_MS}; {@code false} on a {@code null} launch or
     *     when the wait elapsed without confirming death (a warning is logged) — callers
     *     must NOT report "terminated" on a {@code false} return.
     */
    public static boolean terminateExistingLaunchAndWait(ILaunch launch, String appId)
    {
        if (launch == null)
        {
            if (appId != null && !appId.isEmpty())
            {
                DebugSessionRegistry.get().forgetApplication(appId);
            }
            return false;
        }
        try
        {
            if (launch.canTerminate())
            {
                launch.terminate();
            }
        }
        catch (Exception e)
        {
            Activator.logError("Error terminating existing launch before restart", e); //$NON-NLS-1$
        }
        boolean terminated = waitForTerminated(launch::isTerminated, RESTART_TERMINATE_TIMEOUT_MS);
        if (!terminated)
        {
            Activator.logWarning("Existing client launch did not confirm termination within " //$NON-NLS-1$
                + RESTART_TERMINATE_TIMEOUT_MS + "ms (applicationId=" + appId //$NON-NLS-1$
                + ") — the infobase may still be held"); //$NON-NLS-1$
        }
        if (appId != null && !appId.isEmpty())
        {
            DebugSessionRegistry.get().forgetApplication(appId);
        }
        return terminated;
    }

    /**
     * Resolves the application id EXACTLY the way EDT's launch delegate's
     * {@code findConfiguredApplicationIdentifier} does: the config's persisted
     * {@code ATTR_APPLICATION_ID} when present, else the project's
     * {@code IApplicationManager.getDefaultApplication(project)} id. NOT the
     * synthetic {@code launch:<configName>} our {@code getApplicationIdFor} mints
     * when no real id is persisted — that synthetic id is what once made the duplicate
     * guard miss the delegate's session (and what let the YAXUnit
     * debug path's {@code prepareForFreshLaunch} sweep miss a UI-started session:
     * it never equals the delegate's real/default app id). Returns
     * {@code null} if the id cannot be resolved (no persisted id and no default
     * application).
     *
     * <p>{@code null} now also covers a default-application read that did NOT conclude (#622),
     * and each caller degrades differently: the fresh-run sweep loses its delegate-keyed half, so
     * EDT's code-1003 "Debug session already exists" modal can fire; the standalone pre-flight
     * short-circuits, so the stale-server check it exists for is skipped. Neither is a
     * correctness hole, but both are silent — a caller that needs to SAY so reads the default
     * through {@link #resolveDefaultApplication} instead.
     */
    public static String resolveDelegateApplicationId(ILaunchConfiguration config, String projectName)
    {
        ProjectContext ctx = ProjectContext.of(projectName);
        if (!ctx.isOpen())
        {
            return resolveDelegateApplicationId(config, null, null);
        }
        IApplicationManager appManager = Activator.getDefault().getApplicationManager();
        return resolveDelegateApplicationId(config, ctx.project(), appManager);
    }

    /**
     * Same delegate-id rule with the project and manager already resolved by the caller.
     *
     * <p>The default-application read gets the full {@link ApplicationSupport#LOOKUP_TIMEOUT_MS}
     * from every caller, including the attribution path. Charging it a smaller share so a later
     * step could keep the rest was tried and reverted: this step's answer is what the later step
     * LOOKS UP, so starving it produces the very {@code null} name the attribution exists to
     * avoid.
     *
     * @param config the launch configuration
     * @param project the resolved project (may be {@code null})
     * @param appManager the application manager (may be {@code null})
     * @return the delegate's application id, or {@code null} when it cannot be resolved
     */
    public static String resolveDelegateApplicationId(ILaunchConfiguration config, IProject project,
        IApplicationManager appManager)
    {
        String realId = LaunchConfigUtils.readAttribute(config,
            LaunchConfigUtils.ATTR_APPLICATION_ID, ""); //$NON-NLS-1$
        if (realId != null && !realId.isEmpty())
        {
            return realId;
        }
        if (project == null || appManager == null)
        {
            return null;
        }
        // resolveDefaultApplication returns the original (empty) value when there is
        // no default — normalize that to null so findRuntimeClientDebugTarget's
        // empty-id guard short-circuits instead of matching on "".
        String resolved = resolveDefaultApplication(project, null, appManager,
            ApplicationSupport.LOOKUP_TIMEOUT_MS).id();
        return resolved != null && !resolved.isEmpty() ? resolved : null;
    }

    /**
     * Detects and non-interactively terminates ANY existing live CLIENT session of
     * {@code (project, delegateAppId)} — the fresh-run guarantee of the YAXUnit
     * debug path, equivalent to {@code launch}'s
     * {@code restartIfRunning=true} semantics. Detection runs over BOTH sources,
     * each with the type-aware CLIENT discriminator:
     * <ol>
     *   <li>the {@code ILaunchManager} views ({@link #resolveExistingClientSession} —
     *       the {@link DebugSessionRegistry} guards), and</li>
     *   <li>EDT's debug target manager
     *       ({@link DebugServerTargetSupport#findRuntimeClientDebugTarget}, keyed the
     *       launch delegate's way on {@code (project, delegateAppId)}) — the set the
     *       delegate's code-1003 "Debug session already exists" check scans, which
     *       includes UI-started "Debug As" sessions invisible to the
     *       {@code ILaunchManager} guards and to {@code prepareForFreshLaunch}'s
     *       {@code getApplicationIdFor}-keyed sweep.</li>
     * </ol>
     * Each found CLIENT session is terminated non-interactively
     * ({@link #terminateExistingSessionAndWait} /
     * {@link #terminateExistingLaunchAndWait}: terminate + {@code forgetApplication}
     * + ≤3s wait). A target owned by a standalone-server launch is NEVER matched
     * or terminated, including when it retains live CLIENT-typed threads.
     * A launch OWNED by another MCP tool ({@link #registerOwnedLaunch} — e.g. a
     * concurrent {@code run_yaxunit_tests} RUN launch of the same application) is
     * never terminated by the {@code ILaunchManager}-sourced sweep either: it is
     * skipped and logged, because it is managed by the tool that spawned it (see
     * {@link #sweepLaunchManagerSession}). Best-effort and fully guarded: never
     * throws; a {@code null} project / {@code null}-or-empty app id is a no-op.
     *
     * <p>{@code delegateAppId} MUST be the delegate-resolved application id
     * ({@code ATTR_APPLICATION_ID} else the project default — see
     * {@link #resolveDelegateApplicationId}); a synthetic {@code launch:<name>} id
     * never matches the delegate's session.
     *
     * @param project the launch's target project (may be {@code null} — skips the
     *     target-manager source)
     * @param delegateAppId the delegate-resolved application id (may be
     *     {@code null}/empty — no-op)
     * @return {@code true} when at least one existing client session was found and
     *     terminated
     */
    public static boolean ensureNoExistingClientSession(IProject project, String delegateAppId)
    {
        if (delegateAppId == null || delegateAppId.isEmpty())
        {
            return false;
        }
        // Source 1: the ILaunchManager views (registry guards), type-discriminated.
        // An MCP-OWNED launch (a concurrent run_yaxunit_tests / debug_yaxunit_tests
        // launch of the same application) is exempt — see sweepLaunchManagerSession.
        boolean terminatedAny =
            sweepLaunchManagerSession(resolveExistingClientSession(delegateAppId), delegateAppId);

        // Source 2: EDT's debug target manager — the delegate's own 1003 criterion
        // (catches UI-started "Debug As" sessions the ILaunchManager never sees).
        if (project != null)
        {
            terminatedAny |= sweepTargetManagerSession(
                DebugServerTargetSupport.findRuntimeClientDebugTarget(project.getName(), delegateAppId),
                delegateAppId);
        }
        return terminatedAny;
    }

    /**
     * Handles the {@code ILaunchManager}-sourced half of
     * {@link #ensureNoExistingClientSession}: terminates the resolved client session
     * non-interactively — EXCEPT a launch registered as MCP-owned
     * ({@link #registerOwnedLaunch}). The default {@code updateBeforeLaunch=true}
     * path never reaches an owned launch (it hard-fails on owned launches in
     * {@link #prepareForFreshLaunch} first), but with {@code updateBeforeLaunch=false}
     * this sweep is the only line of defence: without the exemption a YAXUnit debug
     * call would silently terminate a concurrent MCP-owned RUN test launch of the
     * same application (the RUN-mode branch below,
     * {@link #terminateExistingLaunchAndWait}). Owned launches are managed by the
     * tool that spawned them — skip and log instead. The target-manager source in
     * {@link #ensureNoExistingClientSession} is unaffected: the sessions it finds
     * have no owning {@link ILaunch} of ours.
     *
     * <p>Package-visible so the skip-vs-terminate decision is unit-testable without
     * a live {@code ILaunchManager}.
     *
     * @param session the session resolved by {@link #resolveExistingClientSession}
     *     (may be {@code null} — no-op)
     * @param delegateAppId the delegate-resolved application id (used for registry
     *     cleanup and logging)
     * @return {@code true} when the session was terminated; {@code false} when there
     *     was none or it was skipped as MCP-owned
     */
    static boolean sweepLaunchManagerSession(ExistingClientSession session, String delegateAppId)
    {
        if (session == null)
        {
            return false;
        }
        if (isOwnedLaunch(session.launch))
        {
            String name = session.launch.getLaunchConfiguration() != null
                ? session.launch.getLaunchConfiguration().getName() : UNKNOWN_LABEL;
            Activator.logInfo("Fresh-launch sweep: skipping MCP-owned launch '" + name //$NON-NLS-1$
                + "'; it is managed by its own tool: applicationId=" + delegateAppId); //$NON-NLS-1$
            return false;
        }
        if (session.liveTarget != null)
        {
            Activator.logInfo("Fresh-launch guard: terminating existing client debug target: " //$NON-NLS-1$
                + "applicationId=" + delegateAppId); //$NON-NLS-1$
            return terminateExistingSessionAndWait(session.liveTarget, delegateAppId);
        }
        Activator.logInfo("Fresh-launch guard: terminating existing client launch (mode=" //$NON-NLS-1$
            + session.mode + "): applicationId=" + delegateAppId); //$NON-NLS-1$ //$NON-NLS-2$
        return terminateExistingLaunchAndWait(session.launch, delegateAppId);
    }

    /**
     * Handles the debug-target-manager half of {@link #ensureNoExistingClientSession}: the
     * {@code IRuntimeDebugClientTargetManager} can surface a UI-started "Debug As" client the
     * {@link ILaunchManager} never sees. Mirrors {@link #sweepLaunchManagerSession} — a target
     * whose owning {@link ILaunch} is MCP-owned ({@link #registerOwnedLaunch}) is SKIPPED
     * (managed by its own tool), closing the gap where a concurrent MCP DEBUG session on the
     * same infobase was silently terminated; any other (UI-started / foreign) client is
     * terminated after rechecking the shared client discriminator. Returns whether
     * termination was CONFIRMED, not merely attempted.
     *
     * <p>Package-visible so the owned-vs-foreign decision is unit-testable without a live
     * target manager.
     *
     * @param existing the target resolved by {@code findRuntimeClientDebugTarget} (may be
     *     {@code null} — no-op)
     * @param delegateAppId the delegate-resolved application id (registry cleanup + logging)
     * @return {@code true} when a foreign client target was confirmed terminated; {@code false}
     *     when none, skipped as MCP-owned, or termination did not confirm
     */
    static boolean sweepTargetManagerSession(IDebugTarget existing, String delegateAppId)
    {
        if (DebugServerTargetSupport.findFirstLiveClientThread(existing) == null)
        {
            return false;
        }
        if (isOwnedLaunch(existing.getLaunch()))
        {
            Activator.logInfo("Fresh-launch guard: skipping MCP-owned debug session from the " //$NON-NLS-1$
                + "debug target manager; it is managed by its own tool: applicationId=" //$NON-NLS-1$
                + delegateAppId);
            return false;
        }
        Activator.logInfo("Fresh-launch guard: terminating existing client session from " //$NON-NLS-1$
            + "the debug target manager (e.g. UI-started 'Debug As'): applicationId=" //$NON-NLS-1$
            + delegateAppId);
        return terminateExistingSessionAndWait(existing, delegateAppId);
    }
}
