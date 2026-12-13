/**
 * MCP Server for EDT
 * Copyright (C) 2026 Diversus23 (https://github.com/Diversus23)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.List;
import java.util.Objects;

import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Shell;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.LaunchDialogArms.PortConflictArm;

/** Reassignment policy for a standalone server port. */
final class LaunchPortReassignment
{
    private LaunchPortReassignment() { }

    /** Best-effort close of a still-open dialog shell; never throws. */
    static void closeQuietly(Shell shell)
    {
        try
        {
            if (shell != null && !shell.isDisposed())
            {
                shell.close();
            }
        }
        catch (RuntimeException ignored)
        {
            // nothing left to do - the dialog is either gone or unreachable
        }
    }

    /**
     * Releases ONE port-conflict arm for the given policy.
     *
     * <p>Fails CLOSED when the exact policy is not present (a caller that armed through one
     * overload and released through another): a {@code REASSIGN} entry is dropped in preference to
     * a {@code CANCEL} one, because the wrong outcome of an imbalance must be "a caller who asked
     * for a re-address is refused", never "a caller who did not ask gets one". Must be called with
     * {@code LaunchUpdateDialogAutoConfirmer.LOCK} held.
     */
    static void releasePortConflictArm(StandaloneServerPortConflictPolicy portPolicy,
        String infobaseName, String serverName)
    {
        // The exact triple first: the server name is what tells two same-named infobases apart,
        // and releasing by the pair alone would take the OTHER call's arm.
        if (removeFirstPortArm(a -> a.policy == portPolicy
            && Objects.equals(a.infobaseName, infobaseName)
            && Objects.equals(a.serverName, serverName)))
        {
            return;
        }
        if (removeFirstPortArm(a -> a.policy == portPolicy
            && Objects.equals(a.infobaseName, infobaseName)))
        {
            return;
        }
        // Fails CLOSED when the exact pair is absent (a caller that armed through one overload and
        // released through another): a REASSIGN entry goes first, because the wrong outcome of an
        // imbalance must be "a caller who asked for a re-address is refused", never the reverse.
        if (!removeFirstPortArm(a -> a.policy == StandaloneServerPortConflictPolicy.REASSIGN))
        {
            removeFirstPortArm(a -> true);
        }
    }

    /** Removes the first arm matching the predicate; {@code true} when one was removed. */
    private static boolean removeFirstPortArm(java.util.function.Predicate<PortConflictArm> test)
    {
        for (java.util.Iterator<PortConflictArm> it = LaunchUpdateDialogAutoConfirmer.PORT_CONFLICT_ARMS.iterator(); it.hasNext();)
        {
            if (test.test(it.next()))
            {
                it.remove();
                return true;
            }
        }
        return false;
    }

    /**
     * Whether the port conflict may be answered with "Find free port": every outstanding arm
     * asked for {@link StandaloneServerPortConflictPolicy#REASSIGN}. Unanimity, because the
     * press rewrites the SERVER's configuration for every user of that server and the dialog
     * carries nothing that could attribute it to one call.
     *
     * <p>A caller that goes on to PRESS must hold {@code LaunchUpdateDialogAutoConfirmer.LOCK} across both the question and the
     * press — see {@link LaunchPortConflict#answerPortConflictDialog} — or a concurrent {@code arm} can turn the
     * answer stale in between.
     */
    static boolean reassignRequested(String detail)
    {
        synchronized (LaunchUpdateDialogAutoConfirmer.LOCK)
        {
            // An arm that could not name its own infobase VETOES the write. The names are
            // best-effort, so an unresolved arm may be starting this very server; dropping it
            // from the vote would let a caller that declined the re-address be overruled by
            // one that asked for it.
            for (PortConflictArm arm : LaunchUpdateDialogAutoConfirmer.PORT_CONFLICT_ARMS)
            {
                // Only the SERVER name. An arm that could not resolve one may be starting this
                // very server, and dropping it from the vote would let a caller that declined the
                // re-address be overruled by one that asked for it. The infobase name does not
                // enter this: an arm whose server name matches the dialog exactly has already
                // PROVED the dialog is its own, and vetoing it because a second, weaker lookup
                // happened to fail would cancel a re-address the caller explicitly asked for.
                if (arm.serverName == null)
                {
                    return false;
                }
            }
            List<PortConflictArm> attributed = LaunchPortConflict.portArmsForServer(detail);
            if (attributed.isEmpty())
            {
                // Not attributable to any armed call: never perform the WRITING answer on a dialog
                // that may belong to another server entirely.
                return false;
            }
            for (PortConflictArm arm : attributed)
            {
                if (arm.policy != StandaloneServerPortConflictPolicy.REASSIGN)
                {
                    return false;
                }
            }
            return true;
        }
    }

    /**
     * Presses the port-conflict modal's "Find free port" button, located BY LABEL.
     *
     * @param shell the dialog shell
     * @param detail the busy-port summary, recorded so the caller can report the re-address
     * @return {@code true} when the button was found and pressed; {@code false} when it was not,
     *         so the caller falls back to cancelling (the button is the dialog's DEFAULT, and a
     *         configuration rewrite must never happen through a blind default press)
     */
    static boolean pressReassignButton(Shell shell, String detail)
    {
        Button reassign = LaunchDialogButtons.findButtonByLabel(shell, 0, LaunchDialogTitles.PORT_CONFLICT_REASSIGN_BUTTONS);
        if (reassign == null)
        {
            Log.error("Standalone server port conflict: standaloneServerPortConflict=" //$NON-NLS-1$
                + "reassign was requested but the 'Find free port' button was not found by " //$NON-NLS-1$
                + "label (an EDT build or locale this plugin does not know) — cancelling " //$NON-NLS-1$
                + "instead of pressing the dialog's default button blind", null); //$NON-NLS-1$
            return false;
        }
        Log.info("Standalone server port conflict: moving the server to free ports on " //$NON-NLS-1$
            + "the caller's request (standaloneServerPortConflict=reassign) — EDT rewrites the " //$NON-NLS-1$
            + "server configuration. Conflict was: " //$NON-NLS-1$
            + (detail == null ? "<no readable detail>" : detail)); //$NON-NLS-1$
        LaunchDialogButtons.pressButton(reassign);
        // Recorded only AFTER the press actually went through: a listener that throws leaves the
        // caller cancelling instead, and "the server was re-addressed" must never be reported
        // for a rewrite that did not happen.
        LaunchConflictWatches.notePortReassign(detail);
        return true;
    }
}
