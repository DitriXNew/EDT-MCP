/**
 * MCP Server for EDT
 * Copyright (C) 2026 Diversus23 (https://github.com/Diversus23)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Shell;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.LaunchDialogArms.PortConflictArm;

/** Selects a response to a standalone server port conflict. */
final class LaunchPortConflict
{
    private LaunchPortConflict() { }

    /**
     * Completes EDT's standalone-server port-conflict modal by CANCELLING it, and records the
     * busy-port detail it carried so the failing call can explain itself.
     *
     * <p>The dialog offers exactly two answers, and only one of them is safe unattended:
     * <ul>
     *   <li><b>"Find free port"</b> (the DEFAULT button) makes EDT choose other ports and
     *       REWRITE the server's {@code config.yaml}. That silently moves the server's address
     *       — every client, published URL and bookmark against it then points at nothing — so
     *       a call that was asked to update a database must not do it behind the caller's
     *       back;</li>
     *   <li><b>"Cancel"</b> writes nothing. EDT then fails the server start with its
     *       "User has cancelled operation." status, which reaches the tool as a bare
     *       cancellation — hence the detail recorded here, without which the caller would be
     *       told only that something was cancelled.</li>
     * </ul>
     * Pressing the Cancel button BY LABEL rather than closing the shell keeps the answer
     * correct if EDT reorders the button bar (the prompter maps a closed shell to whatever
     * sits at index 1); {@link Shell#close()} stays the fallback when no labelled Cancel is
     * found, so the call still cannot hang.
     *
     * <p>Runs on the UI thread; never throws onto it.
     */
    static void answerPortConflictDialog(Shell shell)
    {
        try
        {
            if (shell == null || shell.isDisposed())
            {
                return;
            }
            String detail = LaunchPortIdentity.summarizePortConflictText(LaunchDialogText.collectDialogText(shell));
            // The question and the press are ONE atomic step: asking first and pressing after
            // left a window in which a concurrent arm could add a CANCEL, and the stale
            // "everyone agreed" answer would still re-address the server under it.
            //
            // Holding LaunchUpdateDialogAutoConfirmer.LOCK across an SWT press is safe HERE and only here: this already runs ON
            // the UI thread (no syncExec inside — that is what the arm/disarm paths must avoid),
            // and pressing a JFace button only sets a return code and closes the dialog. A worker
            // thread arming meanwhile waits for the monitor for that instant.
            String refusalReason;
            synchronized (LaunchUpdateDialogAutoConfirmer.LOCK)
            {
                if (LaunchPortReassignment.reassignRequested(detail))
                {
                    if (LaunchPortReassignment.pressReassignButton(shell, detail))
                    {
                        return;
                    }
                    // Only a lookup that ACTUALLY ran and failed may be reported as a button miss.
                    refusalReason = LaunchUpdateDialogAutoConfirmer.PORT_REASON_BUTTON_NOT_FOUND;
                }
                else
                {
                    // Told apart: a caller that asked to move the server but was outvoted by a
                    // concurrent one gets different advice from a caller whose own policy refused.
                    refusalReason = refusalReasonFor(detail);
                }
            }
            LaunchConflictWatches.notePortConflict(detail, refusalReason);
            Button cancel = LaunchDialogButtons.findButtonByLabel(shell, 0, LaunchDialogTitles.PORT_CONFLICT_CANCEL_BUTTONS);
            Log.error("Standalone server port conflict during an unattended MCP call: " //$NON-NLS-1$
                + (detail == null ? "<the dialog carried no readable detail>" : detail) //$NON-NLS-1$
                + " — cancelling EDT's port-conflict dialog (its default 'Find free port' " //$NON-NLS-1$
                + "would rewrite the server configuration; pass " //$NON-NLS-1$
                + "standaloneServerPortConflict='reassign' to allow that)", null); //$NON-NLS-1$
            if (cancel != null)
            {
                LaunchDialogButtons.pressButton(cancel);
                return;
            }
            shell.close();
        }
        catch (RuntimeException e)
        {
            Log.error("Failed to answer the standalone-server port-conflict dialog", e); //$NON-NLS-1$
            // Our own failure must not become the hang this matcher exists to prevent: the modal is
            // application-modal, so leaving it open blocks this call AND every later one. Closing it
            // is the same non-writing answer the normal path gives (JFace maps a close to Cancel).
            LaunchPortReassignment.closeQuietly(shell);
        }
    }

    /**
     * The arms whose SERVER this dialog quotes verbatim — the attribution the WRITING answer uses.
     * Must be called with {@code LaunchUpdateDialogAutoConfirmer.LOCK} held.
     *
     * <p>By the server's own name, compared exactly, and never by the infobase name inside it: EDT
     * titles the server {@code "<localized prefix> <infobase>"}, so an infobase test accepts a
     * different server whose name merely ends the same way — an arm for {@code Base} would
     * authorise the dialog of {@code My Base}, and the press rewrites whichever server the dialog
     * belongs to (#437).
     *
     * @param detail the dialog text
     * @return the arms demonstrably about this server
     */
    /**
     * WHY the writing answer was refused, told apart so the caller gets advice about its OWN call.
     *
     * <p>Attribution by server name comes first, matching the press itself. When no arm named this
     * server, one that could not resolve a name may still be the caller's own — and if ITS policy
     * declined the re-address, the honest reason is {@code POLICY} with the
     * {@code standaloneServerPortConflict='reassign'} hint, not {@code NOT_ATTRIBUTED}. A nameless
     * arm that DID ask for the re-address gets {@code NOT_ATTRIBUTED}, because "we could not tell
     * whose dialog this is" is exactly why it was refused.
     *
     * @param detail the dialog text
     * @return one of the {@code PORT_REASON_*} constants
     */
    private static String refusalReasonFor(String detail)
    {
        synchronized (LaunchUpdateDialogAutoConfirmer.LOCK)
        {
            if (!portArmsForServer(detail).isEmpty())
            {
                return reassignAskedFor(detail) ? LaunchUpdateDialogAutoConfirmer.PORT_REASON_VETOED : LaunchUpdateDialogAutoConfirmer.PORT_REASON_POLICY;
            }
            for (PortConflictArm arm : LaunchUpdateDialogAutoConfirmer.PORT_CONFLICT_ARMS)
            {
                if (arm.serverName == null && arm.infobaseName != null
                    && arm.policy != StandaloneServerPortConflictPolicy.REASSIGN
                    && LaunchPortIdentity.namesThisServer(detail, arm.infobaseName))
                {
                    return LaunchUpdateDialogAutoConfirmer.PORT_REASON_POLICY;
                }
            }
            return LaunchUpdateDialogAutoConfirmer.PORT_REASON_NOT_ATTRIBUTED;
        }
    }

    static List<PortConflictArm> portArmsForServer(String detail)
    {
        List<PortConflictArm> attributed = new ArrayList<>();
        for (PortConflictArm arm : LaunchUpdateDialogAutoConfirmer.PORT_CONFLICT_ARMS)
        {
            if (LaunchPortIdentity.namesThisServerExactly(detail, arm.serverName))
            {
                attributed.add(arm);
            }
        }
        return attributed;
    }

    /**
     * Whether any arm this dialog is attributable to asked for {@code reassign}. This decides the
     * WORDING of a refusal — "you asked and were outvoted" versus "your own policy declined" — so
     * it stays on the infobase matcher; the press itself is gated by {@link LaunchPortReassignment#reassignRequested},
     * which is stricter.
     *
     * @param detail the dialog text
     * @return {@code true} when some attributable arm asked for the re-address
     */
    private static boolean reassignAskedFor(String detail)
    {
        synchronized (LaunchUpdateDialogAutoConfirmer.LOCK)
        {
            for (PortConflictArm arm : portArmsForServer(detail))
            {
                if (arm.policy == StandaloneServerPortConflictPolicy.REASSIGN)
                {
                    return true;
                }
            }
            return false;
        }
    }
}
