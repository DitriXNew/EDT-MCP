/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.launch;

import com.ditrix.edt.mcp.server.utils.LaunchTermination;
import com.ditrix.edt.mcp.server.utils.LaunchPreparation;
import com.ditrix.edt.mcp.server.utils.LaunchUpdateScope;
import java.util.concurrent.TimeUnit;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.debug.core.ILaunchManager;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.ExternalInfobaseChangesPolicy;
import com.ditrix.edt.mcp.server.utils.InfobaseAuthDialogSuppressor;
import com.ditrix.edt.mcp.server.utils.LaunchLifecycleUtils;
import com.ditrix.edt.mcp.server.utils.LaunchLifecycleUtils.PrepInFlight;
import com.ditrix.edt.mcp.server.utils.LaunchLifecycleUtils.PreLaunchResult;
import com.ditrix.edt.mcp.server.utils.McpJobs;
import com.e1c.g5.dt.applications.IApplicationManager;
import com.ditrix.edt.mcp.server.tools.launch.YaxunitRun.CallState;

/** Deduplicates and waits for pre-launch database preparation. */
final class YaxunitPreparation
{
    private YaxunitPreparation() { }

    /**
     * Shared in-flight / budget / pending block for both the RUN and DEBUG paths.
     *
     * <p>Acquires (or creates) a {@link PrepInFlight} entry for {@link PrepRequest#prepKey()}
     * via {@link java.util.concurrent.ConcurrentMap#computeIfAbsent}, ensuring only ONE
     * background Job is ever scheduled for a given preparation key
     * regardless of how many concurrent tool threads arrive: the thread that wins the
     * {@link PrepInFlight#started} CAS constructs and schedules the Job; every other
     * thread simply awaits {@link PrepInFlight#latch} on the same entry.
     *
     * <p>A stale (completed-with-error or expired) entry is replaced atomically via
     * {@link java.util.concurrent.ConcurrentMap#remove(Object, Object)} + retry before the
     * {@code computeIfAbsent}:
     * <ol>
     *   <li>If the existing entry is done-with-error, surface the error ONCE,
     *       remove the entry, and return the error string.</li>
     *   <li>If the existing entry is expired, remove it atomically so a fresh
     *       entry will be created.</li>
     *   <li>Use {@code computeIfAbsent} to get-or-create atomically.</li>
     *   <li>If this thread wins the {@code started} CAS, create and schedule the
     *       Job; otherwise just await the latch.</li>
     *   <li>If the budget expires before the Job completes, return the prep-pending
     *       message (caller returns Pending).</li>
     *   <li>On Job completion: remove the entry (if still the same), check for
     *       error; on success, store the {@link PreLaunchResult} in
     *       {@code resultHolder[0]} and return {@code null} so the caller proceeds.</li>
     * </ol>
     *
     * <p>The in-flight key is NOT a parameter: it is derived from the request itself via
     * {@link PrepRequest#prepKey()}, so no caller can guard a preparation with a key that
     * describes a different one. It used to be spelled out at each of the two call sites, which
     * is why the missing {@code updateScope} of #411 had to be found and fixed in BOTH.
     *
     * @param req              the pre-launch preparation pass-throughs (project name,
     *                         launch manager, project, application id, application
     *                         manager and updateScope forwarded to
     *                         {@link LaunchPreparation#prepareForFreshLaunch}, plus
     *                         the background Job display name)
     * @param resultHolder     single-element array; on success the
     *                         {@link PreLaunchResult} is stored in {@code [0]}
     * @param deadlineMs       the call's absolute deadline; the wait takes the SMALLER of the
     *                         preparation budget and what is left of it, so the preparation
     *                         budget can never push the call past the transport limit
     * @param state            receives the preparation's live phase label, so a
     *                         {@code Pending} produced anywhere after this point names what
     *                         the server is actually doing
     * @return a non-{@code null} string (a Pending or error message) when the
     *         caller must return immediately without proceeding to launch;
     *         {@code null} when preparation completed successfully and the caller
     *         may proceed
     */
    static String awaitPreparedOrPending(PrepRequest req, // NOSONAR package-private for the bounded-wait ratchet, which must drive this wait directly
            PreLaunchResult[] resultHolder, long deadlineMs, CallState state)
    {
        String prepKey = req.prepKey();
        // Stale-entry eviction loop: if an expired or done-with-error entry is in
        // the map, remove it atomically so the computeIfAbsent below creates a fresh
        // one. At most two iterations: one to detect + remove, one to proceed.
        String staleError = evictStalePrepEntry(prepKey);
        if (staleError != null)
        {
            return staleError;
        }

        // Atomically get-or-create.  Only the thread that wins
        // entry.started.compareAndSet(false, true) schedules the Job.
        PrepInFlight entry = LaunchLifecycleUtils.PREP_INFLIGHT.computeIfAbsent(
            prepKey, k -> new PrepInFlight(System.currentTimeMillis()));

        if (entry.started.compareAndSet(false, true))
        {
            // This thread won: create and schedule the background Job.
            schedulePrepJob(entry, req, resultHolder);
        }
        // else: another thread is already running the Job — just await the latch.
        // The live phase of THAT job is what any later Pending must report: this call may be a
        // repeat that joined a preparation started minutes ago, and naming the phase it was in
        // when this call arrived would be fiction.
        state.set(prepPhaseLabel(entry));

        boolean done;
        // The SMALLER of the preparation budget and what the call has left. The budget alone
        // is not a bound on the call: it is spent AFTER resolution, so honouring it in full
        // is what pushed a repeat call past the transport limit (#357).
        long waitMs = Math.min(LaunchLifecycleUtils.PRELAUNCH_BUDGET_MS, YaxunitRun.remainingMillis(deadlineMs));
        try
        {
            done = entry.latch.await(waitMs, TimeUnit.MILLISECONDS);
        }
        catch (InterruptedException ie)
        {
            Thread.currentThread().interrupt();
            done = entry.done;
        }
        if (!done)
        {
            // Budget expired — return Pending so the caller retries. The label is the
            // NAMESPACED one, the same string the description and guide enumerate: a caller
            // matching on `prep:recompute` must not have to know that some Pendings drop the
            // prefix and others keep it.
            String label = prepPhaseLabel(entry);
            state.set(label);
            return buildPrepPendingMessage(entry.elapsedSeconds(), label);
        }
        // Job completed within the budget.  Remove our entry (conditional so a
        // concurrent expired-entry replacement is not accidentally dropped).
        LaunchLifecycleUtils.PREP_INFLIGHT.remove(prepKey, entry);
        if (entry.error != null)
        {
            return prepFailedError(entry.error);
        }
        // resultHolder[0] already set by the Job; null for the concurrent-waiter path
        // (the original job-starter holds the result, but launch can proceed either way).
        return null; // success — caller may proceed to launch
    }

    /**
     * Immutable carrier for the pre-launch preparation pass-throughs (everything
     * the background {@link #schedulePrepJob} hands to
     * {@link LaunchPreparation#prepareForFreshLaunch}, plus the project name for
     * logging and the Job display name). Bundling these keeps
     * {@link #awaitPreparedOrPending} and {@link #schedulePrepJob} below the
     * 7-parameter limit without changing any value or order.
     *
     * <p>Package-private (not {@code private}) so the same-package
     * {@code runPrepJobBody} ratchet can construct a request, exactly as
     * {@code LaunchTool.runLaunchJobBody} is a package-private seam.
     */
    static final class PrepRequest
    {
        final String projectName;
        final ILaunchManager launchManager;
        final IProject project;
        final String applicationId;
        final IApplicationManager appManager;
        final String updateScope;
        final ExternalInfobaseChangesPolicy externalChanges;
        final String jobName;

        PrepRequest(String projectName, ILaunchManager launchManager, IProject project, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
                String applicationId, IApplicationManager appManager, String updateScope,
                ExternalInfobaseChangesPolicy externalChanges, String jobName)
        {
            this.projectName = projectName;
            this.launchManager = launchManager;
            this.project = project;
            this.applicationId = applicationId;
            this.appManager = appManager;
            this.updateScope = updateScope;
            this.externalChanges = externalChanges;
            this.jobName = jobName;
        }

        /**
         * The {@link LaunchLifecycleUtils#PREP_INFLIGHT} key for THIS preparation.
         *
         * <p>Derived from the request instead of chosen by the caller. That is the whole point:
         * the RUN path and the DEBUG path each spelled this string out themselves, and
         * {@code updateScope} was handed to the preparation without being part of the identity
         * of that preparation — in both copies — so two concurrent calls with different rebuild
         * scopes shared one job and the first to start won. Deriving the key here, from the
         * object the preparation consumes, means a call site can no longer state a DIFFERENT
         * project, application, policy or scope than the one it is about to prepare with. It is
         * not a proof that the whole request is captured: the fields below are excluded
         * deliberately, and their reasons are what carries that part. In particular {@code project}
         * is excluded because BOTH call sites derive it from {@code projectName} — the type does
         * not enforce that, so a future call site that passed an unrelated project would key it
         * under the wrong name.
         *
         * <p>Keyed: {@code projectName} + {@code applicationId} (via
         * {@link LaunchLifecycleUtils#prepKeyFor}, the same string as the per-infobase lock), the
         * external-changes policy — one of its answers rewrites project sources, so a piggybacking
         * call must never inherit a different caller's answer — and the
         * {@linkplain LaunchUpdateScope#canonicalUpdateScope canonical} update scope, which
         * decides which projects are rebuilt.
         *
         * <p>NOT keyed, deliberately:
         * <ul>
         *   <li>{@code jobName} — the ONLY field that differs between the RUN and the DEBUG call
         *       site. Keying it would give the two tools separate entries and run the preparation
         *       twice for one infobase, losing the single-in-flight guarantee this map exists
         *       for;</li>
         *   <li>{@code project} — it IS {@code ProjectContext.of(projectName).project()}, so
         *       {@code projectName} already keys it;</li>
         *   <li>{@code launchManager} / {@code appManager} — platform service handles, not inputs.
         *       {@code appManager} in particular is tracked through an OSGi {@code ServiceTracker}
         *       and may legitimately be a different object between two calls; keying it would
         *       start a duplicate preparation on a service rebind instead of joining the running
         *       one.</li>
         * </ul>
         *
         * <p>The test filter is not keyed either — it does not affect preparation at all.
         *
         * @return the in-flight preparation key; never {@code null}
         */
        String prepKey()
        {
            // NUL-joined exactly like prepKeyFor's own separator: neither a project nor an
            // application name can contain it, so the readable prefix can never be confused
            // with the framed suffix.
            return LaunchLifecycleUtils.prepKeyFor(projectName, applicationId)
                + '\u0000'
                + YaxunitRunKey.framed(externalChanges == null ? null : externalChanges.wireValue(),
                    LaunchUpdateScope.canonicalUpdateScope(updateScope));
        }
    }

    /**
     * Stale-entry eviction loop for {@link #awaitPreparedOrPending}: if an expired
     * or done-with-error {@link PrepInFlight} entry is in {@link LaunchLifecycleUtils#PREP_INFLIGHT},
     * removes it atomically so the caller's {@code computeIfAbsent} creates a fresh
     * one. At most two iterations: one to detect + remove, one to proceed.
     *
     * @return a ready {@link ToolResult#error} JSON payload when a done-with-error
     *         entry was surfaced (caller returns it verbatim), otherwise {@code null}
     *         once no stale entry blocks the path
     */
    private static String evictStalePrepEntry(String prepKey)
    {
        while (true) // NOSONAR intentional multiple loop exits; restructuring with flags would reduce readability
        {
            PrepInFlight existing = LaunchLifecycleUtils.PREP_INFLIGHT.get(prepKey);
            if (existing == null)
            {
                return null; // nothing stale — caller falls through to computeIfAbsent
            }
            if (existing.done && existing.error != null)
            {
                // Surface the error ONCE; clear the entry so the next call retries.
                if (LaunchLifecycleUtils.PREP_INFLIGHT.remove(prepKey, existing))
                {
                    return prepFailedError(existing.error);
                }
                continue; // another thread already replaced it — re-check
            }
            if (existing.isExpired())
            {
                // Atomically replace the expired entry; on failure another thread
                // already replaced it, so re-check.
                LaunchLifecycleUtils.PREP_INFLIGHT.remove(prepKey, existing);
                continue;
            }
            return null; // active (not done, not expired) — caller falls through
        }
    }

    /**
     * Creates and schedules the single background preparation Job for the entry the
     * calling thread won (the {@link PrepInFlight#started} CAS). The Job runs
     * {@link LaunchPreparation#prepareForFreshLaunch}, stores the
     * {@link PreLaunchResult} in {@code resultHolder[0]} and always counts down the
     * entry's latch — identical to the inline body it replaces.
     */
    static void schedulePrepJob(PrepInFlight entry, PrepRequest req, // NOSONAR package-private so the hand-over ratchet can drive the real scheduling site
            PreLaunchResult[] resultHolder)
    {
        final PrepInFlight jobEntry = entry;
        Job prepJob = new Job(req.jobName)
        {
            @Override
            protected IStatus run(IProgressMonitor monitor)
            {
                return runPrepJobBody(jobEntry, req, resultHolder);
            }
        };
        prepJob.setPriority(Job.INTERACTIVE);
        try
        {
            McpJobs.schedule(prepJob);
        }
        finally
        {
            // In a finally, and never skipped: the entry needs the job to tell "still queued"
            // from "gone without running". A schedule() that threw produces exactly the second
            // case, and an entry that cannot report it is one nothing will ever replace.
            entry.trackScheduledJob(prepJob);
        }
    }

    /**
     * Body of the background pre-launch preparation {@link Job} that
     * {@link #schedulePrepJob} schedules — extracted as a package-private static seam so
     * the headless ratchet can exercise it directly (scheduling a real Job needs a live
     * workbench). Runs {@link LaunchPreparation#prepareForFreshLaunch}, stores the
     * {@link PreLaunchResult} in {@code resultHolder[0]} and always completes the entry
     * ({@code error}/{@code done}/latch) — identical to the inline body it replaces.
     *
     * <p><b>#230:</b> brackets the whole prep with the {@link InfobaseAuthDialogSuppressor}
     * in-flight counter. This Job is fire-and-forget: {@code execute()} only blocks on it
     * for {@code PRELAUNCH_BUDGET_MS} before returning a "pending" response, so
     * {@code tool.execute()} has already returned and stamped {@code lastActivityEndMillis}.
     * {@code prepareForFreshLaunch}'s db-update phase does the infobase-connecting
     * {@code appManager.update} — the SAME connect that raises the blocking "Configure
     * Infobase access Settings" auth dialog — and the recompute phase before it can
     * legitimately run for minutes on a real config, far past the trailing grace window.
     * The in-flight counter — not the short grace window — must therefore cover the whole
     * recompute+db-update, so a dialog raised by this connect (missing/wrong stored creds)
     * is still auto-cancelled instead of hanging the unattended call (mirrors
     * {@code LaunchTool.runLaunchJobBody}). The counter is ALWAYS released in
     * {@code finally}, so it never leaks even on an {@link Error} escaping the prep.
     *
     * @param jobEntry the in-flight entry to complete (phase / error / done / latch)
     * @param req the immutable prep pass-throughs
     * @param resultHolder receives the {@link PreLaunchResult} in slot {@code [0]}
     * @return {@link Status#OK_STATUS} (the Job outcome is carried on {@code jobEntry},
     *         not on the returned status)
     */
    static IStatus runPrepJobBody(PrepInFlight jobEntry, PrepRequest req,
            PreLaunchResult[] resultHolder)
    {
        InfobaseAuthDialogSuppressor.markActivityStart();
        try
        {
            int terminateTimeout =
                LaunchTermination.getDefaultTerminateTimeoutSeconds();
            // The phase is published BY the preparation as it enters each stage. It used to be
            // stamped here instead — "recompute" before the whole chain and "db-update" after it
            // had already finished — so every Pending said "recompute" no matter what the server
            // was doing, and "db-update" was only ever visible once there was nothing left to
            // wait for - see #357.
            PreLaunchResult result = LaunchPreparation.prepareForFreshLaunch(
                req.launchManager, req.project, req.applicationId,
                req.appManager, terminateTimeout, req.updateScope, req.externalChanges,
                stage -> jobEntry.phase = stage);
            resultHolder[0] = result;
            if (!result.isOk())
            {
                jobEntry.error = result.getError();
            }
        }
        catch (Throwable e) // NOSONAR deliberate catch-all at a reflective/best-effort boundary
        {
            // Throwable, not Exception: an Error escaping the prep must still
            // surface as a prep failure — otherwise the retry call would see
            // done-without-error and proceed as if preparation succeeded.
            jobEntry.error = e.getMessage() != null ? e.getMessage()
                : e.getClass().getSimpleName();
            Log.error("Pre-launch preparation job failed: " + req.projectName, e); //$NON-NLS-1$
        }
        finally
        {
            InfobaseAuthDialogSuppressor.markActivityEnd();
            jobEntry.done = true;
            jobEntry.latch.countDown();
        }
        return Status.OK_STATUS;
    }

    /**
     * The call-level phase label for a preparation that is still running.
     *
     * <p>Pure (test seam). Namespaced with a {@code prep:} prefix so a reader can tell the
     * background preparation's own stage apart from the stages this call runs itself
     * ({@link RunYaxunitTestsTool#PHASE_RESOLVE} / {@link RunYaxunitTestsTool#PHASE_SPAWN} / {@link RunYaxunitTestsTool#PHASE_RUN}) — they overlap in
     * name ("recompute" happens inside the preparation, never in the call) and confusing the
     * two would point a waiting caller at the wrong thing.
     *
     * <p>With no entry to read, the fallback names the FIRST stage a preparation enters, for the
     * same reason {@code PrepInFlight.phase} is initialised to it: a label we cannot observe must
     * degrade to the stage every preparation begins with, never to one it may never reach. The
     * fallback used to be "recompute" — a stage the change gate skips entirely on an
     * unchanged scope (#310).
     *
     * @param entry the in-flight preparation (may be {@code null})
     * @return the namespaced label
     */
    static String prepPhaseLabel(PrepInFlight entry)
    {
        String inner = entry != null ? entry.phase : null;
        return "prep:" + (inner != null ? inner : LaunchLifecycleUtils.PHASE_TERMINATE); //$NON-NLS-1$
    }

    /** Shared "Pre-launch preparation failed" error payload (identical wording in both surfacing sites). */
    private static String prepFailedError(String error)
    {
        return ToolResult.error("Pre-launch preparation failed: " + error //$NON-NLS-1$
            + "\n\nIf the previous launch is stuck, call `terminate_launch` " //$NON-NLS-1$
            + "with `force=true` and retry. As a last resort, pass " //$NON-NLS-1$
            + "`updateBeforeLaunch=false` — but the EDT launch delegate may " //$NON-NLS-1$
            + "then pop a modal dialog that blocks the MCP call.").toJson(); //$NON-NLS-1$
    }

    /**
     * Builds the bounded internal wait marker for pre-launch preparation. The registry job
     * consumes this marker and keeps waiting; it is not the public addressing contract.
     *
     * <p>The sentence under the phase says what the preparation is FOR, not what it is doing:
     * only the phase names that, and it names it per stage. It used to claim the server was
     * "rebuilding changed projects" in every Pending, which on an unchanged scope described work
     * the change gate had just decided to skip (#310).
     *
     * @param elapsedSeconds elapsed time since the background job started
     * @param phase the current preparation phase label (e.g. {@code "check-changes"} /
     *            {@code "recompute"} / {@code "db-update"})
     * @return a Markdown pending response matching the shape of
     *         {@link YaxunitReportPolling#buildPendingMessage(Path)}
     */
    static String buildPrepPendingMessage(long elapsedSeconds, String phase)
    {
        return "**Pending:** Pre-launch preparation is still running " //$NON-NLS-1$
            + "(phase: `" + (phase != null ? phase : prepPhaseLabel(null)) + "`" //$NON-NLS-1$ //$NON-NLS-2$
            + ", elapsed: " + elapsedSeconds + "s).\n\n" //$NON-NLS-1$ //$NON-NLS-2$
            + "The server is preparing the infobase in the background so the run starts " //$NON-NLS-1$
            + "against a fresh, up-to-date one; the phase above names the stage it had " //$NON-NLS-1$
            + "reached when this reply was built.\n"; //$NON-NLS-1$
    }
}
