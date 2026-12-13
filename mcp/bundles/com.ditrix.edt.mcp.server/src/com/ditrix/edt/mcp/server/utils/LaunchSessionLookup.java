/**
 * MCP Server for EDT
 * Copyright (C) 2026 Diversus23 (https://github.com/Diversus23)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import org.eclipse.core.resources.IProject;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.ILaunchManager;
import org.eclipse.debug.core.model.IDebugTarget;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.LaunchLifecycleUtils.ExistingClientSession;

/** Existing client session discovery and reconciliation. */
public final class LaunchSessionLookup
{
    private LaunchSessionLookup() { }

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
     * ({@link LaunchTermination#terminateExistingSessionAndWait} /
     * {@link LaunchTermination#terminateExistingLaunchAndWait}: terminate + {@code forgetApplication}
     * + ≤3s wait). A target owned by a standalone-server launch is NEVER matched
     * or terminated, including when it retains live CLIENT-typed threads.
     * A launch OWNED by another MCP tool ({@link OwnedLaunches#registerOwnedLaunch} — e.g. a
     * concurrent {@code run_yaxunit_tests} RUN launch of the same application) is
     * never terminated by the {@code ILaunchManager}-sourced sweep either: it is
     * skipped and logged, because it is managed by the tool that spawned it (see
     * {@link #sweepLaunchManagerSession}). Best-effort and fully guarded: never
     * throws; a {@code null} project / {@code null}-or-empty app id is a no-op.
     *
     * <p>{@code delegateAppId} MUST be the delegate-resolved application id
     * ({@code ATTR_APPLICATION_ID} else the project default — see
     * {@link LaunchApplications#resolveDelegateApplicationId}); a synthetic {@code launch:<name>} id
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
        // An MCP-OWNED launch (a concurrent run_yaxunit_tests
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
     * ({@link OwnedLaunches#registerOwnedLaunch}). The default {@code updateBeforeLaunch=true}
     * path never reaches an owned launch (it hard-fails on owned launches in
     * {@link LaunchPreparation#prepareForFreshLaunch} first), but with {@code updateBeforeLaunch=false}
     * this sweep is the only line of defence: without the exemption a YAXUnit debug
     * call would silently terminate a concurrent MCP-owned RUN test launch of the
     * same application (the RUN-mode branch below,
     * {@link LaunchTermination#terminateExistingLaunchAndWait}). Owned launches are managed by the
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
        if (OwnedLaunches.isOwnedLaunch(session.launch))
        {
            String name = session.launch.getLaunchConfiguration() != null
                ? session.launch.getLaunchConfiguration().getName() : LaunchLifecycleUtils.UNKNOWN_LABEL;
            Log.info("Fresh-launch sweep: skipping MCP-owned launch '" + name //$NON-NLS-1$
                + "'; it is managed by its own tool: applicationId=" + delegateAppId); //$NON-NLS-1$
            return false;
        }
        if (session.liveTarget != null)
        {
            Log.info("Fresh-launch guard: terminating existing client debug target: " //$NON-NLS-1$
                + "applicationId=" + delegateAppId); //$NON-NLS-1$
            return LaunchTermination.terminateExistingSessionAndWait(session.liveTarget, delegateAppId);
        }
        Log.info("Fresh-launch guard: terminating existing client launch (mode=" //$NON-NLS-1$
            + session.mode + "): applicationId=" + delegateAppId); //$NON-NLS-1$ //$NON-NLS-2$
        return LaunchTermination.terminateExistingLaunchAndWait(session.launch, delegateAppId);
    }

    /**
     * Handles the debug-target-manager half of {@link #ensureNoExistingClientSession}: the
     * {@code IRuntimeDebugClientTargetManager} can surface a UI-started "Debug As" client the
     * {@link ILaunchManager} never sees. Mirrors {@link #sweepLaunchManagerSession} — a target
     * whose owning {@link ILaunch} is MCP-owned ({@link OwnedLaunches#registerOwnedLaunch}) is SKIPPED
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
        if (OwnedLaunches.isOwnedLaunch(existing.getLaunch()))
        {
            Log.info("Fresh-launch guard: skipping MCP-owned debug session from the " //$NON-NLS-1$
                + "debug target manager; it is managed by its own tool: applicationId=" //$NON-NLS-1$
                + delegateAppId);
            return false;
        }
        Log.info("Fresh-launch guard: terminating existing client session from " //$NON-NLS-1$
            + "the debug target manager (e.g. UI-started 'Debug As'): applicationId=" //$NON-NLS-1$
            + delegateAppId);
        return LaunchTermination.terminateExistingSessionAndWait(existing, delegateAppId);
    }
}
