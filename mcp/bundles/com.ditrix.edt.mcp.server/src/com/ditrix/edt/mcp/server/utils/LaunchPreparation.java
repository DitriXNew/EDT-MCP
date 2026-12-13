/**
 * MCP Server for EDT
 * Copyright (C) 2026 Diversus23 (https://github.com/Diversus23)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

import org.eclipse.core.resources.IProject;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.ILaunchManager;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.PreLaunchChangeTracker.PrepareSnapshot;
import com.e1c.g5.dt.applications.IApplicationManager;
import com.ditrix.edt.mcp.server.utils.LaunchLifecycleUtils.Acquisition;
import com.ditrix.edt.mcp.server.utils.LaunchLifecycleUtils.LaunchLock;
import com.ditrix.edt.mcp.server.utils.LaunchLifecycleUtils.PreLaunchResult;

/** Pre-launch termination, build and update sequence. */
public final class LaunchPreparation
{
    private LaunchPreparation() { }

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
     *   <li>Run {@link LaunchApplicationUpdate#updateApplicationIfNeeded} to settle the IB in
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
     *            are recomputed (see {@link LaunchUpdateScope#resolveUpdateScope(IProject, String)}); pass
     *            {@code null} or {@code "all"} for the configuration plus its
     *            dependent extensions. Unknown extension names fail fast with
     *            {@code ok=false} BEFORE any live launch is terminated (see
     *            {@link LaunchUpdateScope#validateUpdateScope(IProject, String)})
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
     * @param updateScope the caller's update scope (see {@link LaunchUpdateScope#resolveUpdateScope})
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
     * stage ({@link LaunchLifecycleUtils#PHASE_TERMINATE} → {@link LaunchLifecycleUtils#PHASE_CHECK_CHANGES} →
     * {@link LaunchLifecycleUtils#PHASE_RECOMPUTE} and/or {@link LaunchLifecycleUtils#PHASE_SETTLE} → {@link LaunchLifecycleUtils#PHASE_DB_UPDATE}),
     * never after one completes: a label published on exit describes work that is already
     * finished and would have the reader waiting on the wrong thing.
     *
     * <p>Two of those stages are conditional, and that is why the sequence is not fixed: the
     * change gate publishes {@link LaunchLifecycleUtils#PHASE_RECOMPUTE} only for a scope that really contains a
     * changed project and {@link LaunchLifecycleUtils#PHASE_SETTLE} only for one that really contains an unchanged
     * one. A preparation that finds nothing changed never says "recompute" — saying it
     * anyway is what made callers report a permanent rebuild (#310).
     *
     * @param launchManager the debug-platform launch manager
     * @param project the launch (configuration) project
     * @param applicationId the application the launch targets
     * @param appManager the EDT application manager
     * @param terminateTimeoutSeconds how long to wait for each swept launch to die
     * @param updateScope the caller's update scope (see {@link LaunchUpdateScope#resolveUpdateScope})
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
            terminateTimeoutSeconds, updateScope, policy, phaseSink, LaunchLifecycleUtils.OPERATION_LOCK_TIMEOUT_MS);
    }

    /**
     * Same contract, with the launch-lock deadline supplied instead of taken from
     * {@link LaunchLifecycleUtils#OPERATION_LOCK_TIMEOUT_MS} — the seam a test uses to pin what a contended
     * acquisition does without waiting out the production bound.
     *
     * @param lockTimeoutMs the bound on acquiring {@link LaunchLifecycleUtils#lockFor}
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
        String scopeError = LaunchUpdateScope.validateUpdateScope(project, updateScope);
        if (scopeError != null)
        {
            return new PreLaunchResult(false, 0, scopeError);
        }

        // Per-key lock prevents concurrent run_yaxunit_tests
        // calls targeting the same IB from racing on terminate + update. Other
        // (project, applicationId) pairs are unaffected. The lock is reentrant,
        // so callers may already hold it when wrapping their full spawn+register
        // sequence around the auto-chain; a re-entrant acquisition is never CONTENDED.
        LaunchLock lock = LaunchLifecycleUtils.lockFor(project.getName(), applicationId);
        Acquisition acquisition = lock.tryAcquire(lockTimeoutMs, null);
        if (!acquisition.acquired())
        {
            return new PreLaunchResult(false, 0,
                LaunchLifecycleUtils.lockNotAcquiredMessage(acquisition, project.getName(), applicationId, lockTimeoutMs)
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
            OwnedLaunches.clearTerminatedLaunches();

            phaseSink.accept(LaunchLifecycleUtils.PHASE_TERMINATE);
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
                ? live.getLaunchConfiguration().getName() : LaunchLifecycleUtils.UNKNOWN_LABEL;
            // Identity-equals lookup against the OWNED registry — relies on
            // the invariant that callers pass the exact ILaunch instance
            // returned by workingCopy.launch() to registerOwnedLaunch.
            if (OwnedLaunches.isOwnedLaunch(live))
            {
                outcome.error = "Another test run is already in progress for this IB " //$NON-NLS-1$
                    + "(launch '" + name + "'). Wait for it to finish " //$NON-NLS-1$ //$NON-NLS-2$
                    + "(call this tool again later with the same arguments), " //$NON-NLS-1$
                    + "or call `terminate_launch` to stop it first."; //$NON-NLS-1$
                return;
            }
            boolean done = LaunchTermination.terminateAndWait(live, terminateTimeoutSeconds);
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
                ? live.getLaunchConfiguration().getName() : LaunchLifecycleUtils.UNKNOWN_LABEL;
            // Defensive: today both YAXUnit tools register only runtime
            // launches, so an Attach in OWNED is purely hypothetical. If a
            // future tool starts registering Attach launches as owned, we
            // intentionally fast-fail here rather than skipping — at the
            // attach-pass level we don't know which IB the foreign attach
            // targets, and silent skip would risk a spawn that hangs on a
            // locked IB until the MCP timeout. The error message points the
            // caller at terminate_launch, which is the right escape hatch.
            if (OwnedLaunches.isOwnedLaunch(live))
            {
                outcome.error = "An Attach debug session for this project is owned by another " //$NON-NLS-1$
                    + "MCP tool (launch '" + name + "'). Wait for it to finish, " //$NON-NLS-1$ //$NON-NLS-2$
                    + "or call `terminate_launch` to disconnect it first."; //$NON-NLS-1$
                return;
            }
            boolean done = LaunchTermination.terminateAndWait(live, terminateTimeoutSeconds);
            if (!done)
            {
                // An Attach disconnect that doesn't complete is unusual but
                // not fatal to the test run: Attach launches don't hold the
                // IB lock (the foreign 1C client does), so a stuck disconnect
                // shouldn't block the new spawn. Log and continue.
                Log.error("Could not disconnect stale Attach launch '" //$NON-NLS-1$
                    + name + "' within " + terminateTimeoutSeconds //$NON-NLS-1$
                    + "s, continuing with the auto-chain", null); //$NON-NLS-1$
                continue;
            }
            // Surface attach disconnects in the log because the per-call
            // PreLaunchResult counter slips them into the same total as
            // runtime terminations — without this line, post-mortems can't
            // tell which launches the second pass swept.
            Log.info("Pre-launch auto-chain disconnected stale Attach launch '" //$NON-NLS-1$
                + name + "' on project " + project.getName()); //$NON-NLS-1$
            outcome.terminated++;
        }
    }

    /**
     * Final stage of {@link #prepareForFreshLaunch} after the terminate passes: runs the change
     * gate over the scope and drains incremental derived data (forcing only dirty extensions), then either defers the DB update to the launch
     * delegate (standalone-server applications) or runs {@link LaunchApplicationUpdate#updateApplicationIfNeeded}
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
        phaseSink.accept(LaunchLifecycleUtils.PHASE_CHECK_CHANGES);
        List<IProject> scopeProjects = LaunchUpdateScope.resolveUpdateScope(project, updateScope);
        PrepareSnapshot prepareSnapshot;
        try
        {
            prepareSnapshot = LaunchBuildPreparation.recomputeAndSettleIfDirty(scopeProjects, phaseSink);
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
            Log.info("Pre-launch auto-chain: server application: deferring DB update " //$NON-NLS-1$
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
        phaseSink.accept(LaunchLifecycleUtils.PHASE_DB_UPDATE);
        Optional<String> updateErr =
            LaunchApplicationUpdate.updateApplicationIfNeeded(project, applicationId, appManager, true, policy);
        if (updateErr.isPresent())
        {
            // Error path: do NOT mark prepared — the next call must recompute.
            return new PreLaunchResult(false, terminated, updateErr.get());
        }
        // Success path: record the prepared content state of the scope.
        PreLaunchChangeTracker.markPrepared(scopeProjects, prepareSnapshot);
        return new PreLaunchResult(true, terminated, null);
    }
}
