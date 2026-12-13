/**
 * MCP Server for EDT
 * Copyright (C) 2026 Diversus23 (https://github.com/Diversus23)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.swt.widgets.Display;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.LaunchConflictPolicy.ConflictArm;
import com.ditrix.edt.mcp.server.utils.LaunchDialogArms.PortConflictArm;

/**
 * Auto-confirms EDT's blocking <em>"Application update"</em> launch modal, but
 * ONLY while one of the YAXUnit tools is spawning a launch via
 * {@code workingCopy.launch()}.
 *
 * <h2>Why this is needed</h2>
 * When a launch configuration's infobase is not byte-for-byte equal to the
 * project, EDT's runtime launch delegate routes through
 * {@code ApplicationUpdateStatusHandler} (status code {@code 1006}) which calls
 * {@code IApplicationUiSupport.ensureUpdated}. If
 * {@code IApplicationManager.getUpdateState(application)} is anything other than
 * {@code UPDATED}, that method pops an <b>application-modal</b> dialog titled
 * "Application update" with the choices "Update then run" / "Run without update"
 * / "Cancel" and blocks the launch thread until a human answers it.
 *
 * <p>For YAXUnit runs the blocker is structural: the dependent <em>test
 * extension</em> reports {@code INCREMENTAL_UPDATE_REQUIRED}, which
 * {@code InfobaseApplicationProvisionDelegate.getUpdateState} propagates to the
 * whole application. A plain {@code IApplicationManager.update} (the same path
 * as {@code update_database} and the EDT "Update then run" button) publishes the
 * configuration but does <b>not</b> durably bring the extension to {@code EQUAL}
 * — the state reverts to {@code INCREMENTAL_UPDATE_REQUIRED} immediately — so the
 * modal returns on every launch and there is no launch-config attribute or
 * preference to suppress it. The MCP call then hangs until the user clicks
 * through, which defeats unattended runs.
 *
 * <h2>What it does</h2>
 * While armed, a {@link Display} filter watches for the activation of a shell
 * whose title is exactly {@link LaunchDialogTitles#APPLICATION_UPDATE_TITLE} and programmatically
 * presses its <em>default</em> button ("Update then run", the same choice a
 * careful user would pick), letting the launch proceed without human input. The
 * preceding pre-launch DB update (see {@code LaunchLifecycleUtils}) has already
 * published the configuration, so the auto-pressed update is a fast no-op and
 * does not cascade into a second structural-changes dialog.
 *
 * <h2>The three modals</h2>
 * Besides the "Application update" modal above, two more blocking dialogs are raised by the
 * SAME programmatic {@code IApplicationManager.update} and are matched here, each behind its own
 * arm flag:
 * <ul>
 *   <li><b>"Restructure data"</b> ({@code InfobaseUpdateConfirmDialog}) - the DB structure
 *       changes confirmation; completed via its default "Accept" button.</li>
 *   <li><b>"Infobase configuration changes"</b> ({@code InfobaseUpdateConflictDialog}) - raised
 *       when the infobase configuration was written OUTSIDE EDT (Designer, {@code ibcmd}, a CLI
 *       pipeline) since the last EDT interaction. This one has NO safe default: its default
 *       button is "Import", which rewrites the caller's PROJECT sources. It is therefore
 *       completed by the labelled button the call's {@link ExternalInfobaseChangesPolicy}
 *       selects, and a label that cannot be located degrades to cancelling the dialog.</li>
 * </ul>
 *
 * <h2>Scope &amp; safety</h2>
 * <ul>
 *   <li>The filter is installed only between an {@code arm} and its paired
 *       {@code disarm} (use try/finally around the single {@code launch()} call),
 *       so manual EDT launches outside an MCP tool still prompt normally.</li>
 *   <li>An {@code arm} additionally sweeps the shells that are ALREADY open and presses the
 *       ones its matchers claim. The filter only sees {@code Activate}/{@code Show} EVENTS, so
 *       a modal raised before the arm produces nothing for it to react to — and an
 *       application-modal shell left unanswered blocks every later launch, with no way for an
 *       unattended caller to clear it. The sweep uses the same predicate as the filter, so it
 *       widens nothing: a dialog no armed matcher claims is left for a human.</li>
 *   <li>The two matchers — the "Application update" TITLE matcher and the
 *       code-1003 "Debug session already exists" BODY matcher — are armed
 *       <em>independently</em> via {@link #arm(boolean, boolean)}: the debug path
 *       arms the session matcher unconditionally but the update matcher only when
 *       the caller did NOT opt out of the DB update ({@code updateBeforeLaunch}),
 *       so opting out leaves EDT's "Update then run" modal for a human while the
 *       1003 modal is still auto-confirmed. The back-compat {@link #arm()} arms the
 *       update matcher only.</li>
 *   <li>Each matcher is reentrant via its own counter; concurrent launches share
 *       ONE filter, which is installed while EITHER matcher is armed and removed by
 *       the last {@code disarm} of both. Each branch of the listener fires only
 *       while its own matcher is armed.</li>
 *   <li>Only the exact "Application update" title — in either of EDT's two
 *       shipped locales (English / Russian) — is matched, so unrelated dialogs
 *       that happen to appear during the window are left untouched.</li>
 *   <li>Headless (no running workbench, hence no pumped {@link Display}) is a
 *       no-op — no dialog can appear there anyway, and the probe never CREATES
 *       a display (see {@link LaunchDialogFilters#safeDisplay()}).</li>
 * </ul>
 *
 * <h2>Residual risk (documented, accepted)</h2>
 * The armed window is not instantaneous: the launch runs as a background Job, so
 * a matcher can stay armed for the MINUTES a slow launch (e.g. a standalone-server
 * mode-switch restart) takes. If a user MANUALLY starts another launch during that
 * window and it raises the same "Application update" (or code-1003) modal, the
 * filter auto-presses it too — a title-only match carries no information about
 * WHICH launch opened the shell, so the user's dialog is indistinguishable from
 * ours. Title matching is still the best available discriminator: the modal is
 * raised deep inside EDT's launch delegate ({@code IApplicationUiSupport}) with no
 * public hook, the shell carries no launch-identifying data (no custom widget id,
 * no owner-launch reference), and matching any wider (e.g. every modal of the
 * owning plug-in) would auto-press unrelated dialogs. The pressed buttons are the
 * conservative choices ("Update then run" / "Keep existing and start new"), so a
 * mis-attributed press performs a safe action, never a destructive one.
 * <p>
 * The already-open sweep widens that same window in TIME: a dialog raised before the arm is
 * pressed too, so one a human happens to be reading can be answered under them. The trade is
 * taken deliberately, because an application-modal shell left unanswered blocks every launch
 * anyway — nobody can proceed while it is up, and unattended there is no one to press it. The
 * predicate is unchanged (only the same conservative buttons on the same matched titles), and
 * a shell that is not yet visible is skipped so the sweep matches exactly what the filter
 * would have seen.
 *
 * <h2>Locale</h2>
 * The modal title is the localized {@code ApplicationUiSupport_Application_update}
 * string. EDT ships exactly two NL variants of the {@code com.e1c.g5.dt.applications.ui}
 * bundle — English ("Application update") and Russian ("Обновление приложения") —
 * so the filter matches BOTH. An English-only match (the previous behaviour)
 * silently fails on a Russian-locale EDT: the unattended launch then hangs on
 * the un-dismissed modal. The update modal's default button is the
 * same choice in both locales ("Update then run" / "Обновить и запустить", button
 * index 0), so {@link LaunchDialogButtons#pressConfirmButton(Shell)} stays locale-agnostic for it; the
 * code-1003 modal instead presses its localized "Keep existing and start new" /
 * "Сохранить старую и запустить новую" button, matched by label.
 */
public final class LaunchUpdateDialogAutoConfirmer
{
    /**
     * How long a reconciliation may wait for the SWT UI thread. This hop takes milliseconds when
     * the UI thread is responsive; when it is not, an unattended call cannot wait it out - it
     * would block outside every deadline while holding a start claim and the recovery lock.
     */
    static final long UI_RECONCILE_TIMEOUT_MS = 2_000L;

    /** Hand the reconcile to the UI thread and do not wait for it at all. */
    private static final long QUEUE_ONLY_MS = 0L;

    static final Object LOCK = new Object();

    /**
     * Reentrant arm count for the "Application update" TITLE matcher. While
     * {@code > 0} the listener's update-title branch is allowed to fire. Gated
     * separately from {@link #sessionArmCount} so a caller can opt out of the DB
     * update (and thus the auto-press of its modal) while still suppressing the
     * code-1003 "debug session already exists" modal — see the class header and
     * {@code ClientLaunchDispatch.performLaunch}.
     */
    static int updateArmCount;

    /**
     * Reentrant arm count for the code-1003 "Debug session already exists" BODY
     * matcher. While {@code > 0} the listener's 1003-body branch is allowed to
     * fire. Independent of {@link #updateArmCount}: the debug path arms this even
     * when it opts out of the update modal.
     */
    static int sessionArmCount;

    /**
     * Reentrant arm count for the DB-restructure TITLE matcher ("Restructure data" /
     * "Реорганизация информации"). While {@code > 0} the listener auto-presses that
     * modal's default "Accept" button. Armed alongside the update matcher by the
     * back-compat {@link #arm(boolean, boolean)} (a restructure is a consequence of an
     * update), and independently by {@code update_database} through the seven-argument
     * {@code arm} overload.
     */
    static int restructureArmCount;

    /**
     * The outstanding arms of the standalone-server port-conflict TITLE matcher
     * ({@link LaunchDialogTitles#PORT_CONFLICT_TITLES}) — one entry per {@code arm}, each carrying the answer that
     * call chose.
     *
     * <p><b>A list, not two counters.</b> Two counters could drift apart: an arm taken through the
     * six-argument overload and released through a shorter one decremented the total but not the
     * reassign tally, leaving a phantom "reassign" that a later, unrelated caller would then have
     * been answered with. One entry per arm cannot drift.
     *
     * <p><b>Armed by EVERY arm, and armed even alone.</b> Every other matcher answers a question
     * about the caller's DATA, so each has an opt-out; this one answers a question about the
     * MACHINE ("port 8429 is taken — shall I move the server?"). Left unarmed it is a guaranteed
     * hang: the modal is application-modal, no MCP call can clear it, and every later call queues
     * behind it.
     *
     * <p><b>"Find free port" needs UNANIMITY</b> ({@link LaunchPortReassignment#reassignRequested}). The dialog names the
     * SERVER, not the infobase, so it cannot be attributed to one caller the way the
     * external-changes modal can — and the answer REWRITES that server's configuration for
     * everyone, so a concurrent call that did not ask for a re-address must not have one performed
     * under it.
     */
    static final List<PortConflictArm> PORT_CONFLICT_ARMS = new ArrayList<>();

    /**
     * Outstanding arms of the external-changes conflict matcher — one entry per {@code arm}
     * call, each pairing the policy with the INFOBASE whose update it covers (the name may be
     * {@code null} when it could not be resolved).
     *
     * <p>The pairing is what lets two concurrent updates of DIFFERENT infobases run with
     * DIFFERENT policies: the dialog is attributed to an infobase first, and only the arms for
     * that infobase decide the button. A global "any two policies differ → cancel" rule would
     * make parallel runs of unrelated projects all degrade to cancelling.
     */
    static final List<ConflictArm> CONFLICT_ARMS = new ArrayList<>();

    /**
     * {@link ConflictWatch#portConflictReason()} value: the call's own policy asked to refuse the
     * port conflict (the default), so retrying with {@code reassign} is a meaningful next step.
     */
    public static final String PORT_REASON_POLICY = "policy"; //$NON-NLS-1$

    /**
     * {@link ConflictWatch#portConflictReason()} value: {@code reassign} WAS asked for, but the
     * "Find free port" button could not be located by label, so the dialog was cancelled rather
     * than pressed blind. Retrying the same call cannot help — the caller must be told that,
     * instead of being pointed back at the parameter it already used.
     */
    public static final String PORT_REASON_BUTTON_NOT_FOUND = "port-button-not-found"; //$NON-NLS-1$

    /**
     * {@link ConflictWatch#portConflictReason()} value: this call asked for {@code reassign}, but a
     * CONCURRENT operation on the same EDT had not, and the re-address needs unanimity. Retrying
     * once that operation finishes is the right advice — unlike a button miss, nothing is broken.
     */
    public static final String PORT_REASON_VETOED = "port-reassign-vetoed"; //$NON-NLS-1$

    /**
     * {@link ConflictWatch#portConflictReason()} value: the dialog could not be attributed to any
     * armed call — it named another server, or the caller could not resolve its own infobase name.
     * Cancelling is then the only answer that writes nothing to a stand nobody proved was theirs.
     */
    public static final String PORT_REASON_NOT_ATTRIBUTED = "port-not-attributed"; //$NON-NLS-1$

    /** {@link #lastConflictCancelReason()} value: the call's own policy asked to cancel. */
    public static final String CANCEL_REASON_POLICY = "policy"; //$NON-NLS-1$

    /** {@link #lastConflictCancelReason()} value: the policy's button was not found in the dialog. */
    public static final String CANCEL_REASON_BUTTON_NOT_FOUND = "button-not-found"; //$NON-NLS-1$

    /**
     * Reason value: the dialog could not be attributed to any armed update — it named another
     * infobase, or the caller could not resolve its own. Cancelling is then the only answer that
     * writes nothing, and repeating the same policy would not change that.
     */
    public static final String CANCEL_REASON_NOT_ATTRIBUTED = "not-attributed"; //$NON-NLS-1$

    /**
     * Reason value: the dialog could not be attributed because the caller's own infobase-name
     * lookup did not CONCLUDE (#622) — EDT's application manager did not answer inside the
     * attribution deadline.
     *
     * <p>Separated from {@link #CANCEL_REASON_NOT_ATTRIBUTED} because the advice inverts. That one
     * means the targeted application resolves no infobase, which no retry changes; this one is a
     * ten-second deadline on a read that normally returns in milliseconds, and it is exactly the
     * case where retrying (once EDT answers again) is what helps. A window only reports it when
     * the caller told it its attribution was inconclusive — see
     * {@link LaunchConflictWatches#beginConflictWatch(String, String, boolean)}.
     */
    public static final String CANCEL_REASON_ATTRIBUTION_UNAVAILABLE = "attribution-unavailable"; //$NON-NLS-1$

    /**
     * The conflict-cancel windows currently open — one per update in flight (see
     * {@link LaunchConflictWatches#beginConflictWatch(String)}). A cancelled dialog is recorded INTO the windows it
     * belongs to, so both the fact and its reason stay correlated with the caller that owns
     * them: a concurrent update of another application can neither be mistaken for this one's
     * failure nor overwrite its reason. Bounded by construction — a window is removed when its
     * call ends.
     */
    static final List<ConflictWatch> CONFLICT_WATCHES = new ArrayList<>();

    private LaunchUpdateDialogAutoConfirmer()
    {
        // Utility class
    }

    /**
     * Arms the auto-confirmer, additionally naming the INFOBASE whose update this window
     * covers so the conflict modal can be attributed (see {@link #CONFLICT_INFOBASE_NAMES}).
     * MUST be paired with the five-argument {@code disarm} passing the same values.
     *
     * @param updateDialog arm the "Application update" TITLE matcher
     * @param sessionDialog arm the code-1003 "Debug session already exists" BODY matcher
     * @param restructureDialog arm the DB-restructure TITLE matcher (press "Accept")
     * @param conflictPolicy the button to press on the external-changes conflict modal, or
     *            {@code null} to leave that modal alone
     * @param infobaseName the infobase this update targets, as EDT names it. When it cannot be
     *            resolved ({@code null}/blank), the arm is degraded to
     *            {@link ExternalInfobaseChangesPolicy#CANCEL}: the modal is still answered, so the
     *            call cannot hang, but nothing is written on a dialog whose ownership is unproven
     * @return {@code true} when this call installed its requested arms; {@code false} otherwise
     */
    public static boolean arm(boolean updateDialog, boolean sessionDialog, boolean restructureDialog,
        ExternalInfobaseChangesPolicy conflictPolicy, String infobaseName)
    {
        // The port-conflict matcher stays UNARMED for the legacy overloads: they are also used by
        // operations that never start a standalone server (a build, an out-of-band DB update), and an
        // arm held for the whole of one of those would answer a port dialog raised by an unrelated
        // launch or by a human. Only a caller that can actually meet the modal opts in, by passing a
        // policy to the six-argument overload.
        return arm(updateDialog, sessionDialog, restructureDialog, conflictPolicy, infobaseName, null);
    }

    /**
     * Arms the auto-confirmer, additionally choosing how EDT's standalone-server port-conflict
     * modal is answered. MUST be paired with the six-argument {@code disarm} passing the same
     * values.
     *
     * @param updateDialog arm the "Application update" TITLE matcher
     * @param sessionDialog arm the code-1003 "Debug session already exists" BODY matcher
     * @param restructureDialog arm the DB-restructure TITLE matcher (press "Accept")
     * @param conflictPolicy the button to press on the external-changes conflict modal, or
     *            {@code null} to leave that modal alone
     * @param infobaseName the infobase this update targets, as EDT names it (may be {@code null})
     * @param portPolicy how to answer the port-conflict modal: {@code CANCEL} (default) refuses
     *            and writes nothing; {@code REASSIGN} presses "Find free port", which makes EDT
     *            REWRITE the server configuration. {@code null} is read as the default. The
     *            reassign answer requires UNANIMITY across the outstanding arms — see
     *            {@link #PORT_CONFLICT_ARMS}
     * @return {@code true} when this call installed its requested arms; {@code false} otherwise
     */
    public static boolean arm(boolean updateDialog, boolean sessionDialog, boolean restructureDialog,
        ExternalInfobaseChangesPolicy conflictPolicy, String infobaseName,
        StandaloneServerPortConflictPolicy portPolicy)
    {
        // No server name: a reassign armed this way can answer nothing, by design. Callers that
        // can start a standalone server resolve the name and use the overload below.
        return arm(updateDialog, sessionDialog, restructureDialog, conflictPolicy, infobaseName,
            portPolicy, null);
    }

    /**
     * Arms the matchers, naming the standalone server this call may start.
     * Call the matching {@code disarm} only when this method returns {@code true}.
     *
     * @param updateDialog arm the "Update database configuration" TITLE matcher
     * @param sessionDialog arm the code-1003 "Debug session already exists" BODY matcher
     * @param restructureDialog arm the DB-restructure TITLE matcher (press "Accept")
     * @param conflictPolicy the button to press on the external-changes conflict modal, or
     *            {@code null} to leave that modal alone
     * @param infobaseName the infobase this call targets, as EDT names it (may be {@code null})
     * @param portPolicy how to answer the port-conflict modal; {@code null} leaves it alone
     * @param serverName the WST server's own name, resolved from the application. The
     *            {@code REASSIGN} answer is pressed only on a dialog quoting exactly this name;
     *            {@code null} means the write is refused rather than aimed by guesswork
     * @return {@code true} when this call installed its requested arms; {@code false} when it
     *         requested nothing or no workbench display was available. A call that THROWS installed
     *         nothing either: it releases what it had counted before the failure leaves it (see
     *         {@link #armCounted}), so no disarm is owed for it
     */
    public static boolean arm(boolean updateDialog, boolean sessionDialog, boolean restructureDialog, // NOSONAR mirrors the existing arm-flag list; a parameter object would move the arity, not remove it
        ExternalInfobaseChangesPolicy conflictPolicy, String infobaseName,
        StandaloneServerPortConflictPolicy portPolicy, String serverName)
    {
        // The port-conflict matcher counts as "something to arm": with all the other flags off —
        // run_yaxunit_tests(updateBeforeLaunch=false) reaches exactly that — the old condition
        // returned early and left the modal unanswered, i.e. the very hang this matcher exists to
        // remove. Only a caller that explicitly wants NOTHING armed (a null port policy) still
        // short-circuits.
        if (!requested(updateDialog, sessionDialog, restructureDialog, conflictPolicy, portPolicy))
        {
            return false;
        }
        Display display = LaunchDialogFilters.safeDisplay();
        if (display == null)
        {
            return false;
        }
        // A filter another operation already installed protects this arm immediately: the
        // listener reads the live counters under LOCK. What still needs the UI thread is the
        // sweep of shells ALREADY on screen, and nothing in this call depends on when that
        // runs - so an arm that finds a filter present queues the work instead of waiting.
        // A bounded wait that expires is equally safe: it leaves the install QUEUED, SWT runs
        // queued runnables in order so it precedes anything the not-yet-dispatched work can
        // raise, and a UI thread too busy to run it cannot show a modal either.
        return armCounted(updateDialog, sessionDialog, restructureDialog, conflictPolicy, infobaseName,
            portPolicy, serverName, () -> LaunchDialogFilters.reconcileOnUiThread(display,
                LaunchDialogFilters.filterInstalledOn(display) ? QUEUE_ONLY_MS : UI_RECONCILE_TIMEOUT_MS));
    }

    /**
     * Counts the arms and reconciles the filter as ONE step: when the reconciliation fails, the arms
     * just counted are released again before the failure leaves this method.
     *
     * <p>A caller learns that it owes a disarm only from the returned {@code true}. An arm that
     * counted and then threw would therefore stay counted for good, and a matcher that stays armed
     * answers the dialogs of every later, unrelated operation - the restructure matcher goes by the
     * title alone. The reconciliation can fail: the display is disposed between the check and the
     * hand-off, the UI thread refuses the runnable, or the reconcile itself throws when it runs
     * inline on the UI thread.
     *
     * <p>Package-private for unit tests, which have no display to reconcile on.
     *
     * @param reconcile brings the display filter in line with the counts
     * @return {@code true} - the arms are installed and one matching {@code disarm} is owed
     */
    static boolean armCounted(boolean updateDialog, boolean sessionDialog, boolean restructureDialog, // NOSONAR mirrors arm(...) plus the reconciliation
        ExternalInfobaseChangesPolicy conflictPolicy, String infobaseName,
        StandaloneServerPortConflictPolicy portPolicy, String serverName, Runnable reconcile)
    {
        // Built before anything is counted, so nothing between the first count and the last can throw.
        // Armed by every arm that CAN meet the modal — see PORT_CONFLICT_ARMS. A null policy
        // means the caller cannot raise it at all (an Attach starts no server), and arming it
        // anyway would let that window answer another operation's dialog.
        PortConflictArm portArm = portPolicy == null ? null
            : new PortConflictArm(portPolicy, LaunchConflictPolicy.trimToNull(infobaseName), LaunchConflictPolicy.trimToNull(serverName));
        ConflictArm conflictArm = conflictPolicy == null ? null
            : new ConflictArm(LaunchConflictPolicy.trimToNull(infobaseName), LaunchConflictPolicy.attributableAnswer(infobaseName, conflictPolicy));
        synchronized (LOCK)
        {
            if (updateDialog)
            {
                updateArmCount++;
            }
            if (sessionDialog)
            {
                sessionArmCount++;
            }
            if (restructureDialog)
            {
                restructureArmCount++;
            }
            if (portArm != null)
            {
                PORT_CONFLICT_ARMS.add(portArm);
            }
            if (conflictArm != null)
            {
                CONFLICT_ARMS.add(conflictArm);
            }
        }
        boolean reconciled = false;
        try
        {
            reconcile.run();
            reconciled = true;
        }
        finally
        {
            if (!reconciled)
            {
                // The same release the caller would have made; it never throws, so the failure of the
                // reconciliation is what the caller sees.
                disarm(updateDialog, sessionDialog, restructureDialog, conflictPolicy, infobaseName,
                    portPolicy, serverName);
            }
        }
        return true;
    }

    /**
     * Disarms an arm made with the five-argument
     * {@link #arm(boolean, boolean, boolean, ExternalInfobaseChangesPolicy, String)} — pass the
     * SAME values so both the per-policy counter and the armed infobase name are released.
     *
     * @param updateDialog release one update-matcher arm
     * @param sessionDialog release one session-matcher arm
     * @param restructureDialog release one restructure-matcher arm
     * @param conflictPolicy release one conflict-matcher arm of THIS policy, or {@code null}
     * @param infobaseName the name passed to {@code arm} (may be {@code null})
     */
    public static void disarm(boolean updateDialog, boolean sessionDialog, boolean restructureDialog,
        ExternalInfobaseChangesPolicy conflictPolicy, String infobaseName)
    {
        // Mirrors the legacy arm above: nothing was armed for the port matcher, so nothing is
        // released here.
        disarm(updateDialog, sessionDialog, restructureDialog, conflictPolicy, infobaseName, null);
    }

    /**
     * Disarms an arm made with the six-argument
     * {@link #arm(boolean, boolean, boolean, ExternalInfobaseChangesPolicy, String,
     * StandaloneServerPortConflictPolicy)} — pass the SAME values, so the port-conflict
     * policy counter is released by the arm that took it.
     *
     * @param updateDialog release one update-matcher arm
     * @param sessionDialog release one session-matcher arm
     * @param restructureDialog release one restructure-matcher arm
     * @param conflictPolicy release one conflict-matcher arm of THIS policy, or {@code null}
     * @param infobaseName the name passed to {@code arm} (may be {@code null})
     * @param portPolicy the port-conflict policy passed to {@code arm} (may be {@code null})
     */
    public static void disarm(boolean updateDialog, boolean sessionDialog, boolean restructureDialog,
        ExternalInfobaseChangesPolicy conflictPolicy, String infobaseName,
        StandaloneServerPortConflictPolicy portPolicy)
    {
        disarm(updateDialog, sessionDialog, restructureDialog, conflictPolicy, infobaseName,
            portPolicy, null);
    }

    /**
     * Disarms an arm made with the seven-argument
     * {@link #arm(boolean, boolean, boolean, ExternalInfobaseChangesPolicy, String,
     * StandaloneServerPortConflictPolicy, String)} — pass the SAME values, INCLUDING the server
     * name.
     *
     * <p>The server name is part of the arm's identity, not decoration: two concurrent launches of
     * same-named infobases in different projects differ only by it, and releasing "the first arm
     * with this policy and infobase" would then take the other call's arm and leave its own behind
     * — refusing the re-address the surviving call asked for, and authorising it for a server that
     * has already finished (#437).
     *
     * @param updateDialog release one update-matcher arm
     * @param sessionDialog release one session-matcher arm
     * @param restructureDialog release one restructure-matcher arm
     * @param conflictPolicy release one conflict-matcher arm of THIS policy, or {@code null}
     * @param infobaseName the name passed to {@code arm} (may be {@code null})
     * <p>Never throws. The counts are released first, under {@code LOCK}; a filter reconciliation
     * that fails afterwards is logged, because this runs in the {@code finally} of the operation it
     * guarded and a failure thrown from there would replace that operation's outcome.
     *
     * @param portPolicy the port-conflict policy passed to {@code arm} (may be {@code null})
     * @param serverName the server name passed to {@code arm} (may be {@code null})
     */
    public static void disarm(boolean updateDialog, boolean sessionDialog, boolean restructureDialog, // NOSONAR mirrors arm(...)
        ExternalInfobaseChangesPolicy conflictPolicy, String infobaseName,
        StandaloneServerPortConflictPolicy portPolicy, String serverName)
    {
        // The port-conflict matcher counts as "something to arm": with all the other flags off —
        // run_yaxunit_tests(updateBeforeLaunch=false) reaches exactly that — the old condition
        // returned early and left the modal unanswered, i.e. the very hang this matcher exists to
        // remove. Only a caller that explicitly wants NOTHING armed (a null port policy) still
        // short-circuits.
        if (!requested(updateDialog, sessionDialog, restructureDialog, conflictPolicy, portPolicy))
        {
            return;
        }
        Display display;
        synchronized (LOCK)
        {
            releaseMatchers(updateDialog, sessionDialog, restructureDialog);
            if (portPolicy != null)
            {
                LaunchPortReassignment.releasePortConflictArm(portPolicy, LaunchConflictPolicy.trimToNull(infobaseName),
                    LaunchConflictPolicy.trimToNull(serverName));
            }
            if (conflictPolicy != null)
            {
                CONFLICT_ARMS.remove(new ConflictArm(LaunchConflictPolicy.trimToNull(infobaseName),
                    LaunchConflictPolicy.attributableAnswer(infobaseName, conflictPolicy)));
            }
            display = LaunchDialogFilters.filterDisplay;
        }
        if (display == null)
        {
            // No filter was ever installed (headless no-op arm, or a concurrent
            // arm() whose UI-thread install has not run yet — that install then
            // sees the decremented counters and is skipped).
            return;
        }
        try
        {
            LaunchDialogFilters.reconcileOnUiThread(display);
        }
        catch (RuntimeException e)
        {
            // Nothing is left armed: the counts are released above and the listener acts on the live
            // counts only, so a filter this could not remove answers nothing and goes with the next
            // reconciliation.
            Log.error("Could not reconcile the dialog auto-confirmer filter after a disarm", e); //$NON-NLS-1$
        }
    }

    private static void releaseMatchers(boolean updateDialog, boolean sessionDialog, boolean restructureDialog)
    {
        if (updateDialog && updateArmCount > 0)
        {
            updateArmCount--;
        }
        if (sessionDialog && sessionArmCount > 0)
        {
            sessionArmCount--;
        }
        if (restructureDialog && restructureArmCount > 0)
        {
            restructureArmCount--;
        }
        // Mirrors the add in arm(...): only an arm that took a port policy releases one.
    }

    /**
     * A conflict-cancel window opened around one update: how many conflict modals attributable to
     * ITS infobase were cancelled while it was open, and why the last of them was. Two updates of
     * the same infobase running at once therefore both see the cancel — the divergence neither of
     * them resolved concerns both. Closing the window removes it from the filter's bookkeeping —
     * always close it (try-with-resources).
     */
    public static final class ConflictWatch implements AutoCloseable
    {
        final String infobaseName;

        /** The server this window covers, when the caller could resolve it. */
        final String serverName;

        /** Whether the caller's attribution lookup expired instead of answering (#622). */
        private final boolean attributionInconclusive;
        private int cancels;
        private String reason;
        private boolean portConflict;
        private String portConflictDetail;
        private String portConflictReason;
        private boolean portsReassigned;
        private String portReassignDetail;

        ConflictWatch(String infobaseName)
        {
            this(infobaseName, null, false);
        }

        ConflictWatch(String infobaseName, String serverName)
        {
            this(infobaseName, serverName, false);
        }

        ConflictWatch(String infobaseName, String serverName, boolean attributionInconclusive)
        {
            this.infobaseName = infobaseName;
            this.serverName = serverName;
            this.attributionInconclusive = attributionInconclusive;
        }

        void record(String cancelReason)
        {
            cancels++;
            reason = cancelReason;
        }

        /**
         * Records that a standalone-server port-conflict modal was auto-cancelled while this
         * window was open. The flag is kept separate from an infobase cancellation: that one means "the
         * caller's own data question was declined", this one means "the server never started",
         * and only the second explains a cancellation nobody asked for.
         */
        void recordPortOutcome(String detail, String reason, boolean reassigned)
        {
            if (reassigned)
            {
                portsReassigned = true;
                if (detail != null && portReassignDetail == null)
                {
                    portReassignDetail = detail;
                }
                return;
            }
            portConflict = true;
            if (detail != null && portConflictDetail == null)
            {
                portConflictDetail = detail;
            }
            portConflictReason = reason;
        }

        /**
         * Why the port conflict was refused: {@link #PORT_REASON_POLICY} (the call asked to) or
         * {@link #PORT_REASON_BUTTON_NOT_FOUND} (it asked to move the server, but the button could
         * not be located). Only meaningful when {@link #portConflicted()} is {@code true}.
         *
         * @return the reason token, or {@code null} when nothing was refused
         */
        public String portConflictReason()
        {
            synchronized (LOCK)
            {
                return portConflictReason;
            }
        }

        /**
         * Was EDT's standalone-server port-conflict modal auto-cancelled while this window was
         * open — i.e. did the operation fail because the server could not start?
         *
         * @return {@code true} when at least one port conflict was recorded
         */
        public boolean portConflicted()
        {
            synchronized (LOCK)
            {
                return portConflict;
            }
        }

        /**
         * The busy-port summary read from that modal, for the caller's error message.
         *
         * @return the detail, or {@code null} when none was recorded or it was unreadable
         *         (check {@link #portConflicted()} for the fact itself)
         */
        public String portConflictDetail()
        {
            synchronized (LOCK)
            {
                return portConflictDetail;
            }
        }

        /**
         * Did this operation only get through because EDT moved the standalone server to free
         * ports (the caller passed {@code standaloneServerPortConflict=reassign})? Not a
         * failure — but the stand changed, so the caller must say so.
         *
         * @return {@code true} when a re-address was performed while this window was open
         */
        public boolean portsReassigned()
        {
            synchronized (LOCK)
            {
                return portsReassigned;
            }
        }

        /**
         * The busy-port summary of the conflict that triggered the re-address.
         *
         * @return the detail, or {@code null} when none was readable
         */
        public String portReassignDetail()
        {
            synchronized (LOCK)
            {
                return portReassignDetail;
            }
        }

        /**
         * Was a conflict modal cancelled while this window was open?
         *
         * @return {@code true} when at least one cancel was recorded
         */
        public boolean cancelled()
        {
            synchronized (LOCK)
            {
                return cancels > 0;
            }
        }

        /**
         * Why the last cancel in this window happened — one of the {@code CANCEL_REASON_*}
         * constants; only meaningful when {@link #cancelled()} is {@code true}.
         *
         * <p>A {@link #CANCEL_REASON_NOT_ATTRIBUTED} recorded into a window whose own attribution
         * lookup never concluded is reported as {@link #CANCEL_REASON_ATTRIBUTION_UNAVAILABLE}
         * instead. The press path cannot make that distinction — it only ever sees a {@code null}
         * name — but this window knows WHY its name was null, and the two carry opposite advice.
         *
         * @return the reason token, or {@code null} when nothing was cancelled
         */
        public String reason()
        {
            synchronized (LOCK)
            {
                if (attributionInconclusive && CANCEL_REASON_NOT_ATTRIBUTED.equals(reason))
                {
                    return CANCEL_REASON_ATTRIBUTION_UNAVAILABLE;
                }
                return reason;
            }
        }

        @Override
        public void close()
        {
            synchronized (LOCK)
            {
                CONFLICT_WATCHES.remove(this);
            }
        }
    }

    private static boolean requested(boolean updateDialog, boolean sessionDialog, boolean restructureDialog,
        ExternalInfobaseChangesPolicy conflictPolicy, StandaloneServerPortConflictPolicy portPolicy)
    {
        return updateDialog || sessionDialog || restructureDialog || conflictPolicy != null || portPolicy != null;
    }
}
