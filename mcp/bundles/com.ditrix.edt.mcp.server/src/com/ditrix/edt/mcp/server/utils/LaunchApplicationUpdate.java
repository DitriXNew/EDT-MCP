/**
 * MCP Server for EDT
 * Copyright (C) 2026 Diversus23 (https://github.com/Diversus23)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.Optional;
import java.util.function.BooleanSupplier;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.swt.widgets.Shell;

import com.ditrix.edt.mcp.server.host.Log;
import com.e1c.g5.dt.applications.ApplicationException;
import com.e1c.g5.dt.applications.ApplicationUpdateState;
import com.e1c.g5.dt.applications.ApplicationUpdateType;
import com.e1c.g5.dt.applications.ExecutionContext;
import com.e1c.g5.dt.applications.IApplication;
import com.e1c.g5.dt.applications.IApplicationManager;
import com.ditrix.edt.mcp.server.utils.LaunchSyncStates.SyncCategory;

/** Preflight and application database updates before launch. */
public final class LaunchApplicationUpdate
{
    private static final String APPLICATION = "Application '"; //$NON-NLS-1$

    private LaunchApplicationUpdate() { }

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
     *       {@linkplain LaunchUpdateWait#awaitUpdateState await} an {@code UPDATE_STATE_CHANGED} event
     *       carrying a {@code …UPDATE_REQUIRED} state for up to {@link LaunchSyncStates#syncSettleWindowMs};
     *       if none arrives in that window the IB is treated as genuinely in sync.</li>
     *   <li><strong>Block until applied.</strong> After issuing
     *       {@link IApplicationManager#update}, {@linkplain LaunchUpdateWait#awaitUpdateState await} the
     *       {@code UPDATE_STATE_CHANGED→UPDATED} event (treating {@code BEING_UPDATED}
     *       as "keep waiting") for up to {@link LaunchSyncStates#syncApplyTimeoutMs}. {@code update(...)}
     *       may return before the DB application completes, so the event — not its
     *       return value — is the real gate.</li>
     * </ol>
     *
     * <p>If sync is not observed within {@link LaunchSyncStates#syncApplyTimeoutMs}, returns an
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
     *       we therefore {@linkplain LaunchUpdateWait#awaitUpdateState await} a lagging
     *       {@code …UPDATE_REQUIRED} event for up to {@link LaunchSyncStates#syncSettleWindowMs} before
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
        Optional<String> unavailable = checkTarget(project, appManager);
        if (unavailable.isPresent())
        {
            return unavailable;
        }
        // Bounded (#622): an unbounded lookup here would hold the whole pre-launch update open.
        // A deadline is NOT a not-found — it is reported as its own unresolved-target message.
        ApplicationSupport.BoundedRead<Optional<IApplication>> lookup =
            ApplicationSupport.getApplicationBounded(appManager, project, applicationId,
                ApplicationSupport.LOOKUP_TIMEOUT_MS);
        if (!lookup.concluded())
        {
            return Optional.of(APPLICATION + applicationId + "' could not be resolved: " //$NON-NLS-1$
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
            return updateResolvedApplication(appManager, application, applicationId, settleAfterPossibleRecompute, policy);
        }
        catch (ApplicationException e)
        {
            Log.error("Error during pre-launch DB update", e); //$NON-NLS-1$
            // PlatformFailures, not getMessage(): EDT wraps IStatus failures, so the exception's
            // own message is routinely empty or generic while the reason sits in the status tree.
            return Optional.of("Database update failed: " + PlatformFailures.describe(e)); //$NON-NLS-1$
        }
    }

    private static Optional<String> checkTarget(IProject project, IApplicationManager appManager)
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
        return Optional.empty();
    }

    private static Optional<String> updateResolvedApplication(IApplicationManager appManager, IApplication application,
        String applicationId, boolean settleAfterPossibleRecompute, ExternalInfobaseChangesPolicy policy)
        throws ApplicationException
    {
        // Phase A — settle before deciding "no update needed". Cheap entry read
        // of getUpdateState; a stale UPDATED right after the recompute is suspect
        // because the cached flag lags the just-regenerated .cfe. Instead of
        // busy-polling that lagging cache, await EDT's UPDATE_STATE_CHANGED event
        // (the star signal): if a …UPDATE_REQUIRED event arrives within the settle
        // window we update; if none does, the IB is genuinely in sync.
        ApplicationUpdateState state = appManager.getUpdateState(application);

        if (LaunchSyncStates.isInProgress(state))
        {
            return awaitInProgressUpdate(appManager, application);
        }

        if (LaunchSyncStates.isSynced(state))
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
            ApplicationUpdateState settled = LaunchUpdateWait.awaitUpdateState(appManager, application,
                s -> LaunchSyncStates.classify(s) == SyncCategory.NEEDS_UPDATE, LaunchSyncStates.syncSettleWindowMs);
            if (!LaunchSyncStates.needsUpdate(settled))
            {
                // Confirmed in sync across the settle window — genuine no-op.
                return Optional.empty();
            }
            Log.info("Pre-launch: UPDATE_STATE_CHANGED surfaced " + settled //$NON-NLS-1$
                + " after an initial stale UPDATED reading — updating"); //$NON-NLS-1$
            state = settled;
        }

        // Phase B — IB needs an update (or state is UNKNOWN). Issue the update,
        // then await the UPDATE_STATE_CHANGED→UPDATED event before returning.
        return performUpdateAndAwaitApplied(appManager, application, applicationId, state, policy);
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
        Optional<String> unavailable = checkTarget(project, appManager);
        if (unavailable.isPresent())
        {
            return unavailable;
        }
        ApplicationSupport.BoundedRead<Optional<IApplication>> lookup =
            ApplicationSupport.getApplicationBounded(appManager, project, applicationId,
                ApplicationSupport.LOOKUP_TIMEOUT_MS);
        if (!lookup.concluded())
        {
            return Optional.of(APPLICATION + applicationId + "' could not be resolved: " //$NON-NLS-1$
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
            if (LaunchSyncStates.isInProgress(state))
            {
                return Optional.of("The infobase of application '" + applicationId //$NON-NLS-1$
                    + "' is being updated right now (by update_database or another launch). Wait until " //$NON-NLS-1$
                    + "get_applications shows its updateState as UPDATED, then launch again."); //$NON-NLS-1$
            }
            if (!LaunchSyncStates.isSynced(state))
            {
                Log.info("launch: the infobase needs an update (" + state //$NON-NLS-1$
                    + "); EDT's launch delegate performs it (auto-confirmed): applicationId=" //$NON-NLS-1$
                    + applicationId);
            }
            return Optional.empty();
        }
        catch (ApplicationException e)
        {
            return Optional.of(APPLICATION + applicationId + "' could not be read: " //$NON-NLS-1$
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
        ApplicationUpdateState state = LaunchUpdateWait.awaitUpdateState(appManager, application,
            s -> LaunchSyncStates.classify(s) == SyncCategory.SYNCED, LaunchSyncStates.syncApplyTimeoutMs);
        if (LaunchSyncStates.isSynced(state))
        {
            return Optional.empty();
        }
        return Optional.of(LaunchUpdateWait.staleInfobaseError(state));
    }

    /**
     * Phase B of {@link #updateApplicationIfNeeded}: issues the incremental DB
     * update and gates on the {@code UPDATE_STATE_CHANGED→UPDATED} event before
     * returning, so a launch never runs against a not-yet-applied IB.
     *
     * <p>A terminal {@code …UPDATE_REQUIRED} return from {@code update()} fails fast
     * (no further transition can arrive without user action); a transitional
     * {@code BEING_UPDATED}/{@code UNKNOWN} is awaited up to {@link LaunchSyncStates#syncApplyTimeoutMs}.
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
        Shell shell = LaunchShells.grabActiveShell();
        if (shell != null)
        {
            context.setProperty(ExecutionContext.ACTIVE_SHELL_NAME, shell);
        }
        Log.info("Pre-launch DB update: application=" + applicationId //$NON-NLS-1$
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
        String infobaseName = LaunchAttribution.conflictAttributionName(application);
        try (LaunchUpdateDialogAutoConfirmer.ConflictWatch watch =
            LaunchConflictWatches.beginConflictWatch(infobaseName))
        {
            UpdateArmingGuard armingGuard = new UpdateArmingGuard(
                () -> LaunchUpdateDialogAutoConfirmer.arm(true, false, true, policy, infobaseName),
                () -> LaunchUpdateDialogAutoConfirmer.disarm(true, false, true, policy, infobaseName));
            try
            {
                after = StandaloneServerStateRecovery.updateWithRecovery(appManager,
                    application.getProject(), application, applicationId,
                    new StandaloneServerStateRecovery.UpdateRequest(ApplicationUpdateType.INCREMENTAL, context,
                        new NullProgressMonitor()),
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
                        + LaunchPortConflictMessages.portConflictError(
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
                    + LaunchPortConflictMessages.portConflictError(watch.portConflictDetail(),
                        watch.portConflictReason()));
            }
            Optional<String> declined = declinedByCancelledConflict(policy, watch);
            if (declined.isPresent())
            {
                return declined;
            }
        }
        return awaitApplied(appManager, application, applicationId, after);
    }

    private static Optional<String> awaitApplied(IApplicationManager appManager, IApplication application,
        String applicationId, ApplicationUpdateState after) throws ApplicationException
    {
        Log.info("Pre-launch DB update returned: stateAfter=" + after //$NON-NLS-1$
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
        if (LaunchSyncStates.needsUpdate(after))
        {
            return Optional.of(LaunchUpdateWait.terminalOutOfSyncError(after));
        }
        if (!LaunchSyncStates.isSynced(after))
        {
            after = LaunchUpdateWait.awaitUpdateState(appManager, application,
                s -> LaunchSyncStates.classify(s) == SyncCategory.SYNCED, LaunchSyncStates.syncApplyTimeoutMs);
        }
        if (LaunchSyncStates.isSynced(after))
        {
            Log.info("Pre-launch DB update applied: IB is UPDATED for application=" //$NON-NLS-1$
                + applicationId);
            return Optional.empty();
        }
        return Optional.of(LaunchUpdateWait.staleInfobaseError(after));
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
}
