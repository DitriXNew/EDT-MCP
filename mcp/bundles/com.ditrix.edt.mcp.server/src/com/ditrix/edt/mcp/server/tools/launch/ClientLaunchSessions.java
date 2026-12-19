/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.launch;

import com.ditrix.edt.mcp.server.utils.LaunchSessionLookup;
import com.ditrix.edt.mcp.server.utils.LaunchApplications;
import com.ditrix.edt.mcp.server.utils.LaunchTermination;
import java.util.function.Function;

import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.ILaunchManager;
import org.eclipse.debug.core.model.IDebugTarget;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.DebugServerTargetSupport;
import com.ditrix.edt.mcp.server.utils.LaunchLifecycleUtils.ExistingClientSession;
import com.ditrix.edt.mcp.server.utils.StartingLaunches;
import com.ditrix.edt.mcp.server.tools.launch.ClientLaunchResult.AlreadyRunningContext;

/** Existing client session handling for named and application launches. */
final class ClientLaunchSessions
{
    private ClientLaunchSessions() { }

    /**
     * Applies client restart policy only to runtime-client configurations. Attach configs may
     * carry the same real application ID, but that ID is only their infobase identity here.
     */
    static String handleExistingNamedClientSession(NamedClientLaunch.NamedTarget target, boolean restartIfRunning,
        RestartTermination terminated, Function<String, ExistingClientSession> lookup)
    {
        if (target.attach())
        {
            return null;
        }
        String applicationId = target.applicationId();
        ExistingClientSession existing = lookup.apply(applicationId);
        if (existing == null)
        {
            return null;
        }
        AlreadyRunningContext ctx = new AlreadyRunningContext(ClientLaunchResult.alreadyRunningMessage(existing.launch));
        ctx.launchConfiguration = target.config().getName();
        ctx.configurationType = target.typeId();
        ctx.attach = Boolean.FALSE;
        ctx.project = target.project();
        return handleExistingClientSession(existing, applicationId, restartIfRunning, terminated, ctx);
    }

    /**
     * Unified existing-session decision for the project+applicationId path — the SAME
     * CLIENT-typed-thread-discriminated detector + restartIfRunning handling the by-name
     * path uses, so both call styles behave identically. A live DEBUG client target OR a
     * debug-target-less RUN-mode launch short-circuits (the legacy already-running guard);
     * a standalone-SERVER session sharing this app id — even a debug-mode one with a live
     * SERVER-typed thread — does NOT (the client proceeds and attaches). To force a fresh
     * launch when restartIfRunning is false, terminate_launch first.
     *
     * @param applicationId the application id to match an existing client session on
     * @param projectName the project name echoed into the already-running payload
     * @param restartIfRunning whether to terminate an existing client and relaunch
     * @param terminated records each stop of an existing client and whether it was confirmed
     * @return the short-circuit / already-running payload, or {@code null} to fall through
     *     and (re)launch (no existing client, or restartIfRunning terminated the old one)
     */
    static String handleExistingByAppSession(String applicationId, String projectName,
        boolean restartIfRunning, RestartTermination terminated)
    {
        ExistingClientSession existingByApp =
            LaunchSessionLookup.resolveExistingClientSession(applicationId);
        if (existingByApp != null)
        {
            ILaunchConfiguration activeConfig = existingByApp.launch != null
                ? existingByApp.launch.getLaunchConfiguration() : null;
            AlreadyRunningContext runningCtx = new AlreadyRunningContext(ClientLaunchResult.alreadyRunningMessage(existingByApp.launch));
            runningCtx.project = projectName;
            runningCtx.attach = Boolean.FALSE;
            if (activeConfig != null)
            {
                runningCtx.launchConfiguration = activeConfig.getName();
            }
            String shortCircuit = handleExistingClientSession(existingByApp, applicationId,
                restartIfRunning, terminated, runningCtx);
            if (shortCircuit != null)
            {
                return shortCircuit;
            }
            // restartIfRunning=true: the old client was terminated — fall through
            // and relaunch.
        }
        return null;
    }

    /**
     * The single existing-CLIENT-session handler all {@code ILaunchManager}-sourced
     * call sites funnel through, so {@code restartIfRunning} is honored identically
     * everywhere:
     * <ul>
     *   <li>{@code restartIfRunning=false} (default) → returns the
     *       {@code alreadyRunning:true} short-circuit JSON (no launch), carrying the
     *       identity fields the caller supplied.</li>
     *   <li>{@code restartIfRunning=true} → non-interactively terminates the existing
     *       client session (its live DEBUG target, or — for a RUN-mode launch — the
     *       launch) via the shared
     *       {@link LaunchTermination#terminateExistingSessionAndWait} /
     *       {@link LaunchTermination#terminateExistingLaunchAndWait} helpers
     *       (terminate + {@code forgetApplication} + ≤3s wait), then returns
     *       {@code null} so the caller relaunches — exactly what the target-manager
     *       path ({@link #handleDelegateDuplicateSession}) already does.</li>
     * </ul>
     *
     * @param session the resolved live client session (never {@code null})
     * @param applicationId the application id under which the session was found
     * @param restartIfRunning the flag from the request
     * @param terminated records each stop before it is attempted, and whether it was confirmed
     * @param ctx identity fields to echo into the {@code alreadyRunning} payload
     * @return the short-circuit JSON, or {@code null} to proceed with the launch
     */
    static String handleExistingClientSession(ExistingClientSession session, String applicationId,
        boolean restartIfRunning, RestartTermination terminated, AlreadyRunningContext ctx)
    {
        if (!restartIfRunning)
        {
            Log.info("launch short-circuit (alreadyRunning): applicationId=" //$NON-NLS-1$
                + applicationId + ", mode=" + session.mode //$NON-NLS-1$
                + ", config=" + ctx.launchConfiguration); //$NON-NLS-1$
            return ctx.buildAlreadyRunning(session.mode, applicationId).toJson();
        }

        // restartIfRunning: stop the existing client session non-interactively, then
        // proceed. resolveExistingClientSession only ever returns a real client (a
        // DEBUG target with a live CLIENT-typed thread, or a RUN-mode launch), NEVER
        // a server/profiling target — a debug-mode standalone server's live thread is
        // typed SERVER and is filtered out — so this terminate can never kill a debug
        // server.
        if (session.liveTarget != null)
        {
            Log.info("launch restartIfRunning: terminating existing client debug " //$NON-NLS-1$
                + "target: applicationId=" + applicationId); //$NON-NLS-1$
            terminated.attempting();
            terminated.ended(LaunchTermination.terminateExistingSessionAndWait(session.liveTarget, applicationId));
        }
        else if (LaunchSessionLookup.emptyLaunch(session.launch))
        {
            // Cancelling a start interrupts EDT's infobase synchronization and leaves an error dialog.
            if (StartingLaunches.startJobActive(session.launch))
            {
                // Nothing launched; an earlier stop of this call still counts.
                return RestartTermination.notLaunched(ToolResult.error(StartingClientLaunch.stillStartingRefusal(
                    StartingLaunches.phase(session.launch))).toJson(), terminated.state(), target(ctx, applicationId));
            }
            // The start ended without a client (or is foreign): remove what is left of it.
            Log.info("launch restartIfRunning: removing a launch whose start ended without a client: " //$NON-NLS-1$
                + "applicationId=" + applicationId); //$NON-NLS-1$
            terminated.attempting();
            String refusal = StartingClientLaunch.cancelStartingLaunch(session.launch, applicationId, StartingClientLaunch.CANCEL_WAIT_MS);
            if (refusal != null)
            {
                // The cancel may have stopped the old start, never launched a new one: the stop stays unconfirmed.
                return RestartTermination.notLaunched(ToolResult.error(refusal).toJson(), terminated.state(),
                    target(ctx, applicationId));
            }
            terminated.ended(true);
        }
        else
        {
            Log.info("launch restartIfRunning: terminating existing client launch " //$NON-NLS-1$
                + "(mode=" + session.mode + "): applicationId=" + applicationId); //$NON-NLS-1$ //$NON-NLS-2$
            terminated.attempting();
            terminated.ended(LaunchTermination.terminateExistingLaunchAndWait(session.launch, applicationId));
        }
        return null;
    }

    private static String target(AlreadyRunningContext ctx, String applicationId)
    {
        return ctx.launchConfiguration != null ? ctx.launchConfiguration : applicationId;
    }

    /**
     * Detects a live runtime-client DEBUG session for {@code config}'s
     * {@code (project, delegate-app-id)} the EXACT way EDT's
     * {@code RuntimeClientLaunchDelegate.checkExistingDebugSessions} does — via
     * {@link DebugServerTargetSupport#findRuntimeClientDebugTarget} over the target
     * manager's {@code listDebugTargets()} set, keyed on the delegate's app id
     * ({@code ATTR_APPLICATION_ID} else {@code getDefaultApplication(project)}, see
     * {@link LaunchApplications#resolveDelegateApplicationId}). This is the primary
     * duplicate-session guard: it fires BEFORE {@code config.launch} can raise the human
     * "Debug session already exists" code-1003 modal that hangs an unattended call.
     *
     * <ul>
     *   <li>No live duplicate → returns {@code null}; the caller proceeds to launch.</li>
     *   <li>Duplicate found, {@code restartIfRunning=false} (default) → returns the
     *       {@code alreadyRunning:true} short-circuit JSON (no dialog, no launch),
     *       consistent with the documented contract.</li>
     *   <li>Duplicate found, {@code restartIfRunning=true} → terminates the existing
     *       session NON-interactively, {@code forgetApplication}s it, waits up to
     *       ~3s for process death, then returns {@code null} so the caller relaunches.</li>
     * </ul>
     *
     * @return the short-circuit JSON, or {@code null} to proceed with the launch
     */
    static String handleDelegateDuplicateSession(ILaunchConfiguration config, String projectName,
        boolean isAttach, String typeId, boolean restartIfRunning, RestartTermination terminated)
    {
        String delegateAppId = LaunchApplications.resolveDelegateApplicationId(config, projectName);
        IDebugTarget existing =
            DebugServerTargetSupport.findRuntimeClientDebugTarget(projectName, delegateAppId);
        if (existing == null)
        {
            return null;
        }

        // Defensive re-assert: findRuntimeClientDebugTarget already
        // required a live CLIENT-typed thread, but if the matched target lost its last
        // live client thread between detection and now it is no longer a client — do
        // NOT short-circuit or terminate; just proceed to launch.
        if (DebugServerTargetSupport.findFirstLiveClientThread(existing) == null)
        {
            Log.info("launch: target-manager match has no live CLIENT-typed thread " //$NON-NLS-1$
                + "(server/profiling target) — not short-circuiting; proceeding: project=" //$NON-NLS-1$
                + projectName + ", applicationId=" + delegateAppId); //$NON-NLS-1$
            return null;
        }

        // Funnel through the SAME restartIfRunning-aware handler the ILaunchManager
        // guards use, so the flag is honored identically across every path. The
        // matched target carries a live CLIENT-typed thread, so the handler's terminate
        // path stops a real client, never a debug server.
        ExistingClientSession session = new ExistingClientSession(existing.getLaunch(), existing,
            ILaunchManager.DEBUG_MODE);
        AlreadyRunningContext ctx = new AlreadyRunningContext(LaunchSessionLookup.clientExited(existing.getLaunch())
            ? ClientLaunchResult.CLIENT_EXITED_MESSAGE
            : "Debug session is already running (detected via EDT's debug target manager — e.g. a " //$NON-NLS-1$
                + "UI-started 'Debug As' session) — skipped re-launch to avoid the 'Debug session " //$NON-NLS-1$
                + "already exists' modal. Call terminate_launch first, or pass " //$NON-NLS-1$
                + "restartIfRunning=true, to start a fresh session."); //$NON-NLS-1$
        ctx.launchConfiguration = config.getName();
        ctx.configurationType = typeId;
        ctx.attach = Boolean.valueOf(isAttach);
        ctx.project = projectName;
        // Force mode "debug" in the short-circuit payload (this path is the runtime-
        // client DEBUG delegate) regardless of the synthetic launch's reported mode.
        return handleExistingClientSession(session, delegateAppId, restartIfRunning, terminated, ctx);
    }
}
