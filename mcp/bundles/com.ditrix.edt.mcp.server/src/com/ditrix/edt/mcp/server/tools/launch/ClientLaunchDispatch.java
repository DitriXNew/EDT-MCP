/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.launch;

import com.ditrix.edt.mcp.server.utils.LaunchShells;
import java.util.Map;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.ILaunchManager;
import org.eclipse.swt.widgets.Display;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.AsyncLaunchOutcomes;
import com.ditrix.edt.mcp.server.utils.ExternalInfobaseChangesPolicy;
import com.ditrix.edt.mcp.server.utils.InfobaseAuthDialogSuppressor;
import com.ditrix.edt.mcp.server.utils.LaunchConfigUtils;
import com.ditrix.edt.mcp.server.utils.LaunchLifecycleUtils;
import com.ditrix.edt.mcp.server.utils.clientwindow.ClientWindowLaunch;
import com.ditrix.edt.mcp.server.utils.LaunchLifecycleUtils.LaunchOperation;
import com.ditrix.edt.mcp.server.utils.LaunchUpdateDialogAutoConfirmer;
import com.ditrix.edt.mcp.server.utils.McpJobs;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker;
import com.ditrix.edt.mcp.server.utils.StandaloneServerPortConflictPolicy;
import com.ditrix.edt.mcp.server.utils.StandaloneServerStateRecovery;
import com.ditrix.edt.mcp.server.tools.launch.SavedAttachBinding.AttachRefusal;

/** Hands a client launch to the Eclipse launch job. */
final class ClientLaunchDispatch
{
    private ClientLaunchDispatch() { }

    /**
     * Stores a failure of the fire-and-forget launch so {@code debug_status} can report it, tagged
     * with the configuration and application it belongs to (a {@code debug_status} filtered by
     * application must not surface someone else's failure).
     *
     * @param config the launch configuration that was started (may be {@code null})
     * @param message the actionable message, never {@code null}
     */
    static void recordAsyncFailure(ILaunchConfiguration config, String message)
    {
        String name = null;
        String applicationId = null;
        if (config != null)
        {
            name = config.getName();
            applicationId = LaunchConfigUtils.getApplicationIdFor(config);
        }
        AsyncLaunchOutcomes.record(name, applicationId, message);
    }

    /**
     * Launches the given configuration asynchronously.
     *
     * <p>Uses a direct {@code config.launch(launchMode, monitor)} — not
     * {@code DebugUITools.launch} — because the latter may open modal dialogs
     * (save-prompt, perspective-switch, already-running-confirmation) that
     * block the MCP worker thread indefinitely and eventually close the HTTP
     * socket. {@code run_yaxunit_tests(debug=true)} uses the same direct path.
     *
     * <p>The launch runs in a BACKGROUND {@link Job} — never
     * on the SWT UI thread — and this method returns immediately: it does NOT
     * wait for the 1C client to finish starting. The previous {@code asyncExec}
     * dispatch ran the ENTIRE {@code RuntimeClientLaunchDelegate.doLaunch} —
     * including the standalone-server non-debug→debug stop+restart, which takes
     * minutes — ON the UI thread, freezing the whole workbench ("not responding",
     * pale window) for that whole time. A manual EDT launch never freezes because
     * {@code DebugUIPlugin.launchInBackground} runs the launch in a background Job;
     * this Job mirrors that exact shape: {@link Job#INTERACTIVE} priority, no
     * scheduling rule, neither {@code setUser} nor {@code setSystem} — so it shows
     * in the Progress view like EDT's own launches. The delegate's modals
     * self-marshal to the UI thread ({@code syncCall}), so they still appear there
     * and the armed auto-confirmer (whose {@link Display} filter fires on the UI
     * thread regardless of which thread ran {@code launch()}) still presses them.
     * Callers therefore report {@code status: "launching"}; readiness is observed
     * separately via {@code debug_status} / {@code wait_for_break}.
     *
     * <p>Because the launch now runs after this method returns, any failure can no
     * longer be surfaced synchronously to the caller — it is logged from inside the
     * Job body ({@link ClientLaunchJob#runLaunchJobBody}) and reflected in the Job's result
     * {@link IStatus}. Only the synchronous (headless, no workbench) path can
     * still return an error message.
     *
     * <p>The {@code config.launch(...)} call is always wrapped in
     * {@link LaunchUpdateDialogAutoConfirmer#arm(boolean, boolean)}/{@link LaunchUpdateDialogAutoConfirmer#disarm(boolean, boolean)}.
     * Two independently-gated matchers share one {@link Display} filter:
     * <ul>
     *   <li>the "Application update" matcher is armed only when
     *       {@code autoConfirmUpdateDialog} is {@code true}. Even though the
     *       pre-launch update ({@code updateApplicationIfNeeded}) normally leaves the
     *       IB {@code UPDATED} so the EDT launch delegate skips its modal, an IB whose
     *       DB config is genuinely behind (e.g. a restructure the delegate re-detects)
     *       can still pop the "Update then run / Run without update" dialog; while
     *       armed the filter auto-presses its default ("Update then run") button.</li>
     *   <li>the code-1003 "debug session already exists" matcher is armed only
     *       for debug launches (independent of
     *       {@code autoConfirmUpdateDialog}). With {@code restartIfRunning=true} and a
     *       {@code terminate()} that times out, the relaunch can still race a residual
     *       1003 modal; auto-pressing its "Keep existing and start new" button (located
     *       by label — never the destructive default "stop existing and start new")
     *       keeps an unattended call from hanging. Pressing it performs NO DB update,
     *       so it does not undo the {@code updateBeforeLaunch=false} opt-out.</li>
     * </ul>
     * The arm/disarm runs INSIDE the Job body's try/finally — both are thread-safe
     * from any thread (counters under a lock + a {@code syncExec} reconcile), and
     * the dialog shells are always created on the UI thread, so the filter fires
     * there no matter which thread ran the launch. The MCP worker has already
     * returned, so the server is never hung.
     *
     * <p>Callers pass {@code updateBeforeLaunch} for {@code autoConfirmUpdateDialog}:
     * with {@code updateBeforeLaunch=false} the documented contract is that the
     * platform "may then show that modal" — auto-pressing the UPDATE dialog's default
     * button would silently perform the very DB update the caller disabled, so the
     * UPDATE matcher is NOT armed and that dialog is left for a human. The 1003
     * matcher, which performs no update, stays armed regardless.
     *
     * <p>Package-private (not {@code private}) so the headless unit tests can
     * exercise the synchronous fallback directly.
     *
     * @return {@code null} when the launch was scheduled (or, in a headless test
     *         with no UI thread, completed) successfully; otherwise an error message.
     */
    static String performLaunch(ILaunchConfiguration config, boolean autoConfirmUpdateDialog,
        ExternalInfobaseChangesPolicy policy)
    {
        // Kept so the unit seam stays three-argument: the port-conflict answer then defaults
        // to CANCEL, the behaviour that predates the parameter.
        return performLaunch(config, autoConfirmUpdateDialog, policy,
            StandaloneServerPortConflictPolicy.DEFAULT);
    }

    /**
     * Same launch, additionally choosing how EDT's standalone-server port-conflict modal is
     * answered while the launch starts the server.
     *
     * @param portPolicy the port-conflict answer for this launch (may be {@code null} = default)
     */
    static String performLaunch(ILaunchConfiguration config, boolean autoConfirmUpdateDialog,
        ExternalInfobaseChangesPolicy policy, StandaloneServerPortConflictPolicy portPolicy)
    {
        return performLaunch(config, autoConfirmUpdateDialog, policy, portPolicy,
            ILaunchManager.DEBUG_MODE);
    }

    /**
     * Same launch, additionally selecting Eclipse's debug or run launch mode.
     *
     * @param launchMode {@link ILaunchManager#DEBUG_MODE} or {@link ILaunchManager#RUN_MODE}
     */
    static String performLaunch(ILaunchConfiguration config, boolean autoConfirmUpdateDialog,
        ExternalInfobaseChangesPolicy policy, StandaloneServerPortConflictPolicy portPolicy,
        String launchMode)
    {
        return performLaunch(config, autoConfirmUpdateDialog, policy, portPolicy, launchMode, () -> { });
    }

    /**
     * Same launch, telling {@code handingOver} right before EDT gets it: an error answered before that call
     * launched nothing.
     */
    static String performLaunch(ILaunchConfiguration config, boolean autoConfirmUpdateDialog,
        ExternalInfobaseChangesPolicy policy, StandaloneServerPortConflictPolicy portPolicy,
        String launchMode, Runnable handingOver)
    {
        try (LaunchOperation operation = ClientLaunchJob.configuredLaunchOperation(config))
        {
            if (operation != null && operation.error() != null) { return operation.error(); }
            return performLaunchLocked(config, autoConfirmUpdateDialog, policy, portPolicy, launchMode, handingOver);
        }
    }

    /** Owns the caller's lease through dispatch, then adjusts windows after releasing it. */
    static ClientWindowLaunch.Execution startClientWindow(LaunchOperation operation,
        java.util.function.Supplier<ClientWindowLaunch.Started> dispatch)
    {
        ClientWindowLaunch.Started started;
        try (operation)
        {
            if (operation != null && operation.error() != null)
            {
                return new ClientWindowLaunch.Execution(operation.error(), Map.of());
            }
            started = dispatch.get();
        }
        return started.finish();
    }

    private static String performLaunchLocked(ILaunchConfiguration config, boolean autoConfirmUpdateDialog,
        ExternalInfobaseChangesPolicy policy, StandaloneServerPortConflictPolicy portPolicy,
        String launchMode, Runnable handingOver)
    {
        // Workbench-aware probe: never creates a display. It
        // decides Job-vs-headless ONLY: with a live workbench the launch is
        // dispatched as a background Job; a truly headless runtime takes the
        // synchronous fallback below instead of scheduling work nothing observes.
        Display display = LaunchShells.workbenchDisplayOrNull();
        if (display != null && !display.isDisposed())
        {
            // Fire-and-forget in a background Job (mirroring EDT's own
            // DebugUIPlugin.launchInBackground): returns control to the MCP worker
            // immediately, keeps the EDT UI thread free — a minutes-long delegate
            // (e.g. the standalone-server mode-switch restart) no longer freezes
            // the workbench. The launch outcome can no longer be returned to the
            // caller, so the Job body logs it and reports it as its result status.
            Job job = new Job("Launching " + config.getName()) //$NON-NLS-1$
            {
                @Override
                protected IStatus run(IProgressMonitor monitor)
                {
                    return ClientLaunchJob.runLaunchJobBody(config, autoConfirmUpdateDialog, policy, portPolicy,
                        launchMode, monitor);
                }

                @Override
                public boolean belongsTo(Object family)
                {
                    // restartIfRunning cancels a still-starting launch of the same configuration.
                    return config.equals(family);
                }
            };
            job.setPriority(Job.INTERACTIVE);
            handingOver.run();
            McpJobs.schedule(job);
            return null;
        }
        // No workbench (headless tests): launch synchronously and surface errors.
        // The infobase auth-dialog suppression is held across the synchronous connect for
        // the same #230 reason as the async Job body above (kept symmetric with the
        // arm/disarm pattern; a no-op headless where no dialog can appear).
        // The conflict matcher follows the same opt-out as the update matcher. It matters
        // most for a STANDALONE-SERVER application: there the pre-launch update is deferred to
        // EDT's launch delegate, so this window is the ONLY one covering that update.
        // Resolved ONCE, both names together, and reused for the disarm: reading again later could
        // return a different server if the configuration was rebound meanwhile, and the arm would
        // then never be released by the value it was taken with.
        LaunchLifecycleUtils.AttributionNames names = LaunchDialogReport.launchAttributionNames(config);
        String launchInfobase = names.infobaseName();
        String launchServer = names.serverName();
        ExternalInfobaseChangesPolicy launchPolicy = autoConfirmUpdateDialog ? policy : null;
        StandaloneServerPortConflictPolicy launchPortPolicy = LaunchRequest.standaloneServerPortPolicy(config,
            portPolicy);
        boolean debugMode = ILaunchManager.DEBUG_MODE.equals(launchMode);
        boolean autoConfirmerArmed = LaunchUpdateDialogAutoConfirmer.arm(autoConfirmUpdateDialog,
            debugMode, autoConfirmUpdateDialog, launchPolicy, launchInfobase, launchPortPolicy,
            launchServer);
        InfobaseAuthDialogSuppressor.markActivityStart();
        try
        {
            SavedAttachBinding.dispatchWithAttachBinding(config, ProjectStateChecker::checkoutReloadErrorOrNull,
                SavedAttachBinding::validateSavedAttachBinding, () -> {
                    handingOver.run();
                    StartingClientLaunch.recordFinishedLaunch(
                        StandaloneServerStateRecovery.launchWithRecovery(config, launchMode, null));
                });
            return null;
        }
        catch (AttachRefusal e)
        {
            Log.info(e.getMessage());
            return e.getMessage();
        }
        catch (CoreException e)
        {
            Log.error("Error launching " + launchMode + " session", e); //$NON-NLS-1$ //$NON-NLS-2$
            return e.getMessage();
        }
        finally
        {
            InfobaseAuthDialogSuppressor.markActivityEnd();
            if (autoConfirmerArmed)
            {
                LaunchUpdateDialogAutoConfirmer.disarm(autoConfirmUpdateDialog, debugMode,
                    autoConfirmUpdateDialog, launchPolicy, launchInfobase, launchPortPolicy,
                    launchServer);
            }
        }
    }
}
