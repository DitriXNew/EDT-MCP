/**
 * MCP Server for EDT
 * Copyright (C) 2026 Diversus23 (https://github.com/Diversus23)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.function.BooleanSupplier;

import org.eclipse.debug.core.DebugException;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.model.IDebugTarget;

import com.ditrix.edt.mcp.server.host.Log;

/** Termination and bounded waits for launches and sessions. */
public final class LaunchTermination
{
    private LaunchTermination() { }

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
            Log.error("Error initiating launch termination", e); //$NON-NLS-1$
            return false;
        }
        return waitForTerminated(launch, Math.max(1, timeoutSeconds) * 1000L);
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
            Log.error("Error terminating existing debug session before restart", e); //$NON-NLS-1$
        }
        boolean terminated = waitForTerminated(target::isTerminated, timeoutMs);
        if (!terminated)
        {
            Log.warning("Existing client debug session did not confirm termination within " //$NON-NLS-1$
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
            Log.error("Error terminating existing launch before restart", e); //$NON-NLS-1$
        }
        boolean terminated = waitForTerminated(launch::isTerminated, RESTART_TERMINATE_TIMEOUT_MS);
        if (!terminated)
        {
            Log.warning("Existing client launch did not confirm termination within " //$NON-NLS-1$
                + RESTART_TERMINATE_TIMEOUT_MS + "ms (applicationId=" + appId //$NON-NLS-1$
                + ") — the infobase may still be held"); //$NON-NLS-1$
        }
        if (appId != null && !appId.isEmpty())
        {
            DebugSessionRegistry.get().forgetApplication(appId);
        }
        return terminated;
    }
}
