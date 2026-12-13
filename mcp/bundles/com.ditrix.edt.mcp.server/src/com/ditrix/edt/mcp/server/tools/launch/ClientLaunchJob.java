/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.launch;

import com.ditrix.edt.mcp.server.utils.LaunchConflictWatches;
import com.ditrix.edt.mcp.server.utils.LaunchApplications;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.ILaunchManager;

import com.ditrix.edt.mcp.server.host.PluginContext;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.ExternalInfobaseChangesPolicy;
import com.ditrix.edt.mcp.server.utils.InfobaseAuthDialogSuppressor;
import com.ditrix.edt.mcp.server.utils.LaunchAbortReason;
import com.ditrix.edt.mcp.server.utils.LaunchConfigUtils;
import com.ditrix.edt.mcp.server.utils.LaunchLifecycleUtils;
import com.ditrix.edt.mcp.server.utils.LaunchLifecycleUtils.LaunchOperation;
import com.ditrix.edt.mcp.server.utils.LaunchUpdateDialogAutoConfirmer;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker;
import com.ditrix.edt.mcp.server.utils.StandaloneServerPortConflictPolicy;
import com.ditrix.edt.mcp.server.utils.StandaloneServerStateRecovery;
import com.ditrix.edt.mcp.server.tools.launch.SavedAttachBinding.AttachRefusal;

/** Runs a client launch under the application lock. */
final class ClientLaunchJob
{
    private ClientLaunchJob() { }

    /**
     * The body of the background launch {@link Job} — the
     * seam {@link ClientLaunchDispatch#performLaunch} schedules and the headless unit tests exercise
     * directly. Arms the {@link LaunchUpdateDialogAutoConfirmer} (update matcher
     * gated on {@code autoConfirmUpdateDialog}, code-1003 matcher debug-only —
     * the same flags the asyncExec dispatch used), runs the launch, and ALWAYS
     * releases any acquired arm in {@code finally} — both calls are thread-safe from a Job thread.
     *
     * <p>Failures are logged and returned as ERROR; a plain unreasoned delegate cancellation
     * is recorded and returned as CANCEL without an error-log entry.
     *
     * @param config the launch configuration to start
     * @param autoConfirmUpdateDialog arm the "Application update" matcher
     * @param monitor the Job's progress monitor, passed through to
     *        {@code config.launch} so the Progress view shows the delegate's steps
     * @return OK on success, CANCEL on plain unreasoned delegate cancellation, else an error status
     */
    static IStatus runLaunchJobBody(ILaunchConfiguration config, boolean autoConfirmUpdateDialog,
        ExternalInfobaseChangesPolicy policy, IProgressMonitor monitor)
    {
        // Kept so the unit seam (and any caller that does not care) stays four-argument: the
        // port-conflict answer then defaults to CANCEL, which is the behaviour that predates it.
        return runLaunchJobBody(config, autoConfirmUpdateDialog, policy,
            StandaloneServerPortConflictPolicy.DEFAULT, monitor);
    }

    /**
     * Same Job body, additionally choosing how EDT's standalone-server port-conflict modal is
     * answered while this launch starts the server.
     *
     * @param portPolicy the port-conflict answer for this launch (may be {@code null} = default)
     */
    static IStatus runLaunchJobBody(ILaunchConfiguration config, boolean autoConfirmUpdateDialog, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
        ExternalInfobaseChangesPolicy policy, StandaloneServerPortConflictPolicy portPolicy,
        IProgressMonitor monitor)
    {
        return runLaunchJobBody(config, autoConfirmUpdateDialog, policy, portPolicy,
            ILaunchManager.DEBUG_MODE, monitor);
    }

    /**
     * Same Job body, additionally selecting Eclipse's debug or run launch mode.
     *
     * @param launchMode {@link ILaunchManager#DEBUG_MODE} or {@link ILaunchManager#RUN_MODE}
     */
    static IStatus runLaunchJobBody(ILaunchConfiguration config, boolean autoConfirmUpdateDialog, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
        ExternalInfobaseChangesPolicy policy, StandaloneServerPortConflictPolicy portPolicy,
        String launchMode, IProgressMonitor monitor)
    {
        try (LaunchOperation operation = configuredLaunchOperation(config))
        {
            if (operation != null && operation.error() != null)
            {
                ClientLaunchDispatch.recordAsyncFailure(config, operation.error());
                return new Status(IStatus.ERROR, PluginContext.PLUGIN_ID, operation.error());
            }
            return runLaunchJobBodyLocked(config, autoConfirmUpdateDialog, policy, portPolicy,
                launchMode, monitor);
        }
    }

    static LaunchOperation configuredLaunchOperation(ILaunchConfiguration config)
    {
        String project = LaunchConfigUtils.readAttribute(config, LaunchConfigUtils.ATTR_PROJECT_NAME, "");
        // Target-less low-level launches (including Attach) have no infobase to guard.
        if (project == null || project.isBlank()) { return null; }
        String applicationId = LaunchApplications.resolveDelegateApplicationId(config, project);
        if (applicationId == null && LaunchConfigUtils.isAttachConfig(config)) { return null; }
        return LaunchLifecycleUtils.tryLaunchOperation(project, applicationId);
    }

    private static IStatus runLaunchJobBodyLocked(ILaunchConfiguration config, boolean autoConfirmUpdateDialog,
        ExternalInfobaseChangesPolicy policy, StandaloneServerPortConflictPolicy portPolicy,
        String launchMode, IProgressMonitor monitor)
    {
        // Auto-confirm EDT's blocking launch modals for the duration of this
        // single launch only. The "Application update" modal is pressed
        // only when the caller did NOT opt out of the DB update; the
        // code-1003 "debug session already exists" modal is auto-confirmed only
        // in debug mode (it is independent of the update opt-out). Manual EDT
        // launches outside this window still prompt.
        // Resolved ONCE, both names together, before anything uses them: the window, the arm and
        // its release must all carry the SAME name. Read twice, a rebound configuration (or one
        // best-effort lookup that momentarily fails) would address the window to one server and
        // the arm to another, and the arm would never be released by the value it was taken with.
        LaunchLifecycleUtils.AttributionNames names = LaunchDialogReport.launchAttributionNames(config);
        String launchInfobase = names.infobaseName();
        // The window lasts as long as the launch - minutes for a standalone-server mode switch -
        // so it must never answer a dialog blind. That is handled where the arm is recorded: an arm
        // whose infobase name could not be resolved (a by-name config with no persisted application
        // id) is degraded to 'cancel', which still answers the modal but writes nothing.
        ExternalInfobaseChangesPolicy launchPolicy = autoConfirmUpdateDialog ? policy : null;
        StandaloneServerPortConflictPolicy launchPortPolicy = LaunchRequest.standaloneServerPortPolicy(config,
            portPolicy);
        // This Job is where a STANDALONE-SERVER application's DB update actually happens (it is
        // deferred to EDT's launch delegate), so an external-changes dialog can be cancelled here —
        // long after launch returned "launching". The window records that outcome so
        // debug_status can report it; without it the caller would see a successful dispatch and
        // then simply no session, with the reason only in the workspace log.
        // Only a launch that actually ARMED the conflict matcher opens a window. An Attach
        // performs no DB update and passes no policy; giving it a window would let an unattributed
        // cancel from a concurrent launch be recorded as an Attach failure.
        // Opened for every launch that can START a server, NOT only for one that also performs
        // a DB update (review of #435): with updateBeforeLaunch=false launchPolicy is null, yet the
        // port-conflict matcher is armed and can refuse the launch - without a window that refusal
        // reached nobody. "policy != null" is the non-Attach signal (the caller passes null for an
        // Attach, which attaches to a running server and never starts one).
        String launchServer = names.serverName();
        boolean debugMode = ILaunchManager.DEBUG_MODE.equals(launchMode);
        // The window is told whether the names are null because there are none or because the
        // lookup expired: a cancel caused by the second is worth retrying, one caused by the
        // first is not, and only the window can still tell them apart.
        LaunchUpdateDialogAutoConfirmer.ConflictWatch conflicts = policy == null
            ? null
            : LaunchConflictWatches.beginConflictWatch(launchInfobase, launchServer,
                names.inconclusive());
        LaunchAbortReason abortReason = LaunchAbortReason.open(launchInfobase);
        boolean autoConfirmerArmed = LaunchUpdateDialogAutoConfirmer.arm(autoConfirmUpdateDialog,
            debugMode, autoConfirmUpdateDialog, launchPolicy, launchInfobase, launchPortPolicy,
            launchServer);
        // Keep the infobase auth-dialog suppression active for the WHOLE async launch
        // (#230). This launch is fire-and-forget: tool.execute() has already returned and
        // stamped lastActivityEndMillis, and with updateBeforeLaunch=false there is no
        // synchronous preflight connect — the FIRST (and only) infobase connect happens
        // right here in config.launch, which can run for minutes (e.g. the standalone-
        // server mode-switch restart). The in-flight counter — not the short trailing
        // grace window — must therefore cover it, so a "Configure Infobase access Settings"
        // dialog raised by this connect (missing/wrong stored creds) is still auto-cancelled
        // instead of hanging the unattended call (mirrors the arm/disarm pattern above).
        // The counter is global, so movement proves only that a dialog appeared while this call ran.
        long accessDialogsBefore = InfobaseAuthDialogSuppressor.accessSettingsAutoCancelCount();
        InfobaseAuthDialogSuppressor.markActivityStart();
        LaunchJobResult result = new LaunchJobResult(config, launchPolicy, conflicts, abortReason, accessDialogsBefore);
        // Every launch the delegate returned, kept even when the call then throws.
        java.util.List<org.eclipse.debug.core.ILaunch> started = new java.util.ArrayList<>();
        try
        {
            SavedAttachBinding.dispatchWithAttachBinding(config, ProjectStateChecker::checkoutReloadErrorOrNull,
                SavedAttachBinding::validateSavedAttachBinding,
                () -> StandaloneServerStateRecovery.launchWithRecovery(config, launchMode, monitor,
                    () -> ClientLaunchResult.abandonedLaunchMessage(config.getName(), abortReason.reason()), started::add));
            return result.completed();
        }
        catch (AttachRefusal e)
        {
            ClientLaunchDispatch.recordAsyncFailure(config, e.getMessage());
            Log.info(e.getMessage());
            return e.getStatus();
        }
        catch (Throwable failure)
        {
            // The caller has already been answered. Keep the outcome available to debug_status.
            return result.failed(failure);
        }
        finally
        {
            for (org.eclipse.debug.core.ILaunch launch : started)
            {
                StartingClientLaunch.endOrphanedLaunch(launch, StartingClientLaunch.isRegistered(launch));
                StartingClientLaunch.recordFinishedLaunch(launch);
            }
            InfobaseAuthDialogSuppressor.markActivityEnd();
            if (autoConfirmerArmed)
            {
                LaunchUpdateDialogAutoConfirmer.disarm(autoConfirmUpdateDialog, debugMode,
                    autoConfirmUpdateDialog, launchPolicy, launchInfobase, launchPortPolicy,
                    launchServer);
            }
            if (conflicts != null)
            {
                conflicts.close();
            }
            abortReason.close();
        }
    }

    /** Interprets the delegate outcome while the launch-specific dialog watches are still armed. */
    private record LaunchJobResult(ILaunchConfiguration config, ExternalInfobaseChangesPolicy policy,
        LaunchUpdateDialogAutoConfirmer.ConflictWatch conflicts, LaunchAbortReason abortReason, long accessDialogsBefore)
    {
        private IStatus completed()
        {
            String declined = ClientLaunchResult.declinedConflictMessage(policy, conflicts);
            if (declined == null) { return Status.OK_STATUS; }
            // The delegate returned normally, but the update inside it wrote nothing.
            String message = withAccessNote(declined);
            ClientLaunchDispatch.recordAsyncFailure(config, message);
            Log.error(LaunchTool.ERR_ASYNC_PREFIX + message, null);
            return new Status(IStatus.ERROR, PluginContext.PLUGIN_ID, message);
        }

        private IStatus failed(Throwable failure)
        {
            // A cancelled conflict explains the failure more precisely than the delegate does.
            String declined = ClientLaunchResult.declinedConflictMessage(policy, conflicts);
            if (declined == null && failure instanceof CoreException core
                && StandaloneServerStateRecovery.isAbandonedLaunch(core))
            {
                return abandoned(core);
            }
            String message = withAccessNote(declined != null ? declined : LaunchTool.ERR_ASYNC_PREFIX + failure.getMessage());
            ClientLaunchDispatch.recordAsyncFailure(config, message);
            Log.error(LaunchTool.ERR_ASYNC_PREFIX + failure.getMessage(), failure);
            if (declined == null && failure instanceof CoreException core)
            {
                return LaunchDialogReport.appendAccessSettingsDialogFailure(core.getStatus(), accessDialogsBefore,
                    InfobaseAuthDialogSuppressor.accessSettingsAutoCancelCount());
            }
            return new Status(IStatus.ERROR, PluginContext.PLUGIN_ID, message, failure);
        }

        private IStatus abandoned(CoreException failure)
        {
            long accessDialogsAfter = InfobaseAuthDialogSuppressor.accessSettingsAutoCancelCount();
            String message = LaunchDialogReport.appendAccessSettingsDialogFailure(failure.getMessage(),
                accessDialogsBefore, accessDialogsAfter);
            ClientLaunchDispatch.recordAsyncFailure(config, message);
            if (StandaloneServerStateRecovery.isPlainAbandonedLaunch(failure)
                && abortReason.reason() == null && accessDialogsAfter == accessDialogsBefore)
            {
                Log.info("launch cancelled asynchronously: " + message); //$NON-NLS-1$
                return new Status(IStatus.CANCEL, PluginContext.PLUGIN_ID, message);
            }
            Log.error(LaunchTool.ERR_ASYNC_PREFIX + message, failure);
            return new Status(IStatus.ERROR, PluginContext.PLUGIN_ID, message, failure);
        }

        private String withAccessNote(String message)
        {
            return LaunchDialogReport.appendAccessSettingsDialogFailure(message, accessDialogsBefore,
                InfobaseAuthDialogSuppressor.accessSettingsAutoCancelCount());
        }
    }
}
