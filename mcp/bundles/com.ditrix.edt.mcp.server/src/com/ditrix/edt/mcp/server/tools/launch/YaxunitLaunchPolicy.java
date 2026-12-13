/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.launch;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.debug.core.DebugException;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.ILaunchConfiguration;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.LaunchConfigUtils;

/** YAXUnit launch gating and best-effort client cleanup. */
final class YaxunitLaunchPolicy
{
    private YaxunitLaunchPolicy() { }

    /**
     * Pure gating decision (test seam) for the DEBUG path's fresh-run sweep: the
     * existing-client-session sweep
     * ({@code LaunchSessionLookup.ensureNoExistingClientSession}) runs ONLY as
     * part of the documented {@code updateBeforeLaunch=true} auto-chain (the
     * "fresh run" guarantee). {@code updateBeforeLaunch=false} keeps the legacy
     * delegate behaviour: NO sweep — an existing session is left alone and the
     * delegate's own code-1003 handling decides (the always-armed race-net
     * matcher presses the non-destructive keep-button if that modal appears).
     */
    static boolean shouldSweepExistingClientSession(boolean updateBeforeLaunch)
    {
        return updateBeforeLaunch;
    }

    /**
     * Terminates a launch this tool refuses to keep, best-effort: the caller is already reporting
     * the real failure, and a client left running against a not-updated infobase is worse than a
     * logged termination error.
     *
     * @param launch the launch to stop (may be {@code null})
     */
    static void terminateQuietly(ILaunch launch)
    {
        if (launch == null)
        {
            return;
        }
        try
        {
            if (launch.canTerminate())
            {
                launch.terminate();
            }
        }
        catch (DebugException e)
        {
            Log.error("Failed to terminate a YAXUnit launch refused after a cancelled " //$NON-NLS-1$
                + "external-changes dialog", e); //$NON-NLS-1$
        }
    }

    /**
     * Reads the target project name straight off a launch configuration — the source that is
     * populated however the caller addressed the run (by name, or by project + application).
     *
     * @param config the launch configuration (may be {@code null})
     * @return the project name, or {@code null} when it cannot be read
     */
    static String configProjectName(ILaunchConfiguration config)
    {
        if (config == null)
        {
            return null;
        }
        try
        {
            return config.getAttribute(LaunchConfigUtils.ATTR_PROJECT_NAME, (String)null);
        }
        catch (CoreException e) // NOSONAR a best-effort hint must never break the launch
        {
            return null;
        }
    }

    /**
     * Arm flags for {@code LaunchUpdateDialogAutoConfirmer.arm} around the
     * RUN-mode spawn, as {@code [updateDialog, sessionDialog]} (test seam): the
     * "Application update" matcher follows {@code updateBeforeLaunch} —
     * auto-pressing that modal after the caller opted out of the DB update would
     * silently perform the very update they disabled (the same gating
     * {@code LaunchTool.performLaunch} applies) — and the RUN path never
     * arms the code-1003 session matcher (that modal is raised only by the
     * debug-session check).
     */
    static boolean[] runPathArmFlags(boolean updateBeforeLaunch)
    {
        return new boolean[] {updateBeforeLaunch, false};
    }

    /**
     * Arm flags around the DEBUG-mode spawn, as
     * {@code [updateDialog, sessionDialog]} (test seam): the update matcher
     * follows {@code updateBeforeLaunch} (same opt-out contract as the RUN
     * path); the code-1003 session matcher is ALWAYS armed as the race net
     * behind the fresh-run sweep — its auto-press is the non-destructive
     * "Keep existing and start new", so it never undoes the opt-out.
     */
    static boolean[] debugPathArmFlags(boolean updateBeforeLaunch)
    {
        return new boolean[] {updateBeforeLaunch, true};
    }
}
