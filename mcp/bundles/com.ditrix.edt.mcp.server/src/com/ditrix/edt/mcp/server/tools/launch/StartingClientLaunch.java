/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.launch;

import com.ditrix.edt.mcp.server.utils.LaunchTermination;

import org.eclipse.debug.core.DebugPlugin;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.StartingLaunches;

/** Starting launch cancellation and orphan cleanup. */
final class StartingClientLaunch
{
    private StartingClientLaunch() { }

    /** How long restartIfRunning waits for a cancelled launch job to stop. */
    static final long CANCEL_WAIT_MS = 30_000;

    static final String STARTING_NOT_STOPPED_MESSAGE =
        "The previous launch of this configuration is still starting and did not stop within " //$NON-NLS-1$
            + CANCEL_WAIT_MS / 1000 + " s of being cancelled (a database update, or an EDT dialog - check " //$NON-NLS-1$
            + "edt_dialog action=list). It stays cancelled, and a client it still starts is terminated when " //$NON-NLS-1$
            + "it ends; retry restartIfRunning=true then."; //$NON-NLS-1$

    static final String CLIENT_NOT_STOPPED_MESSAGE =
        "The previous launch started a 1C client while being cancelled, and that client did not confirm " //$NON-NLS-1$
            + "termination. No new client was started; retry terminate_launch, then launch."; //$NON-NLS-1$

    static final String FOREIGN_STARTING_MESSAGE =
        "The existing launch of this configuration has no 1C client yet and was not started by this tool " //$NON-NLS-1$
            + "(EDT's UI), so it may still be starting and cannot be cancelled safely. Wait for its client " //$NON-NLS-1$
            + "(or answer its dialog - edt_dialog action=list) and retry restartIfRunning=true, or remove the " //$NON-NLS-1$
            + "launch in EDT's Debug view."; //$NON-NLS-1$

    /**
     * Eclipse removes a cancelled launch even after its delegate started the client, and an abandoned launch
     * then throws; a client of a launch no longer registered is undiscoverable, so this tool's launch job
     * terminates it whatever way the call ended and whoever is still waiting.
     */
    static void endOrphanedLaunch(org.eclipse.debug.core.ILaunch launch, boolean registered)
    {
        endOrphanedLaunch(launch, registered, l -> {
            DebugPlugin debug = DebugPlugin.getDefault();
            if (debug != null)
            {
                debug.getLaunchManager().addLaunch(l);
            }
        });
    }

    static void endOrphanedLaunch(org.eclipse.debug.core.ILaunch launch, boolean registered,
        java.util.function.Consumer<org.eclipse.debug.core.ILaunch> reRegister)
    {
        if (launch != null && !registered && launch.hasChildren())
        {
            Log.info("launch: terminating a client its removed launch left behind: " //$NON-NLS-1$
                + launch.getLaunchConfiguration());
            if (!LaunchTermination.terminateExistingLaunchAndWait(launch, null))
            {
                // Unconfirmed: register it again so terminate_launch and the launch guard can still find it.
                Log.warning("launch: the client of a removed launch did not confirm termination; " //$NON-NLS-1$
                    + "re-registered it so it stays discoverable: " + launch.getLaunchConfiguration()); //$NON-NLS-1$
                if (!launch.isTerminated())
                {
                    reRegister.accept(launch);
                }
            }
        }
    }

    /** Whether the launch manager still lists the launch. */
    static boolean isRegistered(org.eclipse.debug.core.ILaunch launch)
    {
        DebugPlugin debug = DebugPlugin.getDefault();
        if (debug == null || launch == null)
        {
            return false;
        }
        for (org.eclipse.debug.core.ILaunch registered : debug.getLaunchManager().getLaunches())
        {
            if (registered == launch)
            {
                return true;
            }
        }
        return false;
    }

    /** Records a launch whose delegate has returned inside this tool's launch job. */
    static void recordFinishedLaunch(org.eclipse.debug.core.ILaunch launch)
    {
        StartingLaunches.markDelegateReturned(launch);
    }

    /**
     * Ends a launch that has no client yet. This tool's launch job for the configuration is cancelled and
     * awaited (the delegate checks the monitor before starting the client, and Eclipse removes a cancelled
     * launch even when a client did start), so a client started past that check is terminated, not
     * orphaned. An empty launch whose delegate has not returned in this tool's job may still be starting
     * elsewhere and is left alone.
     *
     * @return {@code null} once the old launch is gone, else the refusal text
     */
    static String cancelStartingLaunch(org.eclipse.debug.core.ILaunch launch, String applicationId, long waitMs)
    {
        switch (StartingLaunches.cancel(launch, applicationId, waitMs))
        {
            case JOB_STILL_RUNNING:
                return STARTING_NOT_STOPPED_MESSAGE;
            case FOREIGN:
                return FOREIGN_STARTING_MESSAGE;
            case CLIENT_NOT_STOPPED:
                return CLIENT_NOT_STOPPED_MESSAGE;
            default:
                return null;
        }
    }

    /** Refusal for restartIfRunning over a launch EDT is still starting: cancelling it breaks the start. */
    static String stillStartingRefusal(StartingLaunches.Phase phase)
    {
        return "The previous launch of this configuration is still starting (state: " + phase.token() //$NON-NLS-1$
            + "), so it was not restarted. " + StartingLaunches.note(phase) //$NON-NLS-1$
            + " To abort the start anyway, call terminate_launch with force=true."; //$NON-NLS-1$
    }
}
