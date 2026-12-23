/**
 * MCP Server for EDT
 * Copyright (C) 2026 Diversus23 (https://github.com/Diversus23)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.model.IDebugTarget;
import org.eclipse.swt.widgets.Shell;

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
    static final String UNKNOWN_LABEL = "<unknown>"; //$NON-NLS-1$

    /**
     * Wait slice (ms) of one {@link LaunchLock#tryAcquire} attempt made WITH a progress monitor:
     * the acquisition re-checks it between slices, so a cancelled monitor is honoured within this
     * window instead of only at the full deadline. An acquisition without a monitor waits in one
     * timed attempt — slicing a 15-minute bound into 9000 of them buys nothing to re-check.
     */
    private static final long LOCK_WAIT_SLICE_MS = 100L;

    /**
     * Bound (ms) on waiting for {@link #lockFor} at every participant legitimately queued behind
     * another operation on the SAME infobase: {@link LaunchPreparation#prepareForFreshLaunch}, the YAXUnit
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
     * Bound (ms) on the attribution lookup ({@link LaunchAttribution#attributionNames}, and the two single-name
     * wrappers over it). Deliberately shorter than {@link ApplicationSupport#LOOKUP_TIMEOUT_MS}:
     * its answer is only a NAME, it already degrades to {@code null}, and the whole cost of a
     * wedged manager here has to stay a small fixed addition to the launch rather than a minute
     * of waiting.
     *
     * <p><b>Not a cosmetic read.</b> The name is what makes an armed conflict dialog
     * ATTRIBUTABLE, and an arm without one is degraded to {@code cancel}
     * ({@code LaunchConflictPolicy.attributableAnswer}) — so failing to resolve it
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
     * <p>These five labels are the ONLY values {@link LaunchPreparation#prepareForFreshLaunch} publishes, and it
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
         * Human-readable phase label, published by {@link LaunchPreparation#prepareForFreshLaunch} as it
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
        private final AtomicReference<Job> carrier = new AtomicReference<>();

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
            this.carrier.set(scheduledJob);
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
            return carrier.get() != null;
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
            Job job = carrier.get();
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
     * is built by {@code YaxunitPreparation.PrepRequest.prepKey()} FROM the request the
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

    private LaunchLifecycleUtils()
    {
        // Utility class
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
     * when the code below it re-enters through {@link LaunchPreparation#prepareForFreshLaunch}.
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
         * {@code finally}, together with one that arrives during the wait. A caller whose cancellation
         * may precede the wait passes a {@code monitor} that reports it.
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
        if (missingTarget(projectName) || missingTarget(applicationId))
        {
            return new LaunchOperation(null, "The launch target's project/application could not be resolved. "
                + "Check list_configurations and get_applications before retrying launch.");
        }
        LaunchLock lock = lockFor(projectName, applicationId);
        boolean reentrant = lock.isHeldByCurrentThread();
        Acquisition acquisition = lock.tryAcquire(LAUNCH_LOCK_TIMEOUT_MS, null);
        // A launch that runs as the target's update job holds the target itself.
        String jobId = ApplicationUpdateJobs.isRunningOnCurrentThread(projectName, applicationId) ? null
            : ApplicationUpdateJobs.shared().runningJobId(projectName, applicationId);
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
     * Returns the lock that serialises {@link LaunchPreparation#prepareForFreshLaunch} for the given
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
     * Result of {@link LaunchPreparation#prepareForFreshLaunch}. Either {@code ok=true} (caller
     * may proceed with the launch) or {@code ok=false} with a populated
     * {@link #error} (caller must abort).
     */
    public static final class PreLaunchResult
    {
        private final boolean ok;
        private final int terminatedCount;
        private final String error;

        PreLaunchResult(boolean ok, int terminatedCount, String error)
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
     * What {@link LaunchApplications#resolveDefaultApplication} established: the effective application id, plus the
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

    /** The result of {@link LaunchShells#grabActiveShellWithin(long)}: how it ended, and the shell if any. */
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
     * The single existing-session decision: one
     * {@code (project, applicationId)} resolves to AT MOST one
     * {@link ExistingClientSession} via {@link LaunchSessionLookup#resolveExistingClientSession}, and
     * every call site funnels that result through one policy point (the
     * {@code restartIfRunning} handler in {@code LaunchTool}, or
     * {@link LaunchSessionLookup#ensureNoExistingClientSession} for the always-fresh YAXUnit debug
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

    private static boolean missingTarget(String value)
    {
        return value == null || value.isBlank();
    }
}
