/**
 * MCP Server for EDT
 * Copyright (C) 2026 Diversus23 (https://github.com/Diversus23)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.Set;

import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Shell;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.LaunchDialogButtons.ConfirmAction;
import com.ditrix.edt.mcp.server.utils.LaunchConflictPolicy.ConflictDecision;

/** Resolves externally modified infobase dialogs. */
final class LaunchConflictActions
{
    private LaunchConflictActions() { }

    /** The body of {@link LaunchDialogButtons#pressConflictButton}, called inside its disposal/exception guard. */
    static void pressConflictButtonUnguarded(Shell shell)
    {
        // Attribute the dialog and choose in ONE step: the answer belongs to the arm that named
        // THIS infobase, so two concurrent updates of different infobases keep their own policies.
        // Anything unattributable — a foreign infobase, a manually opened dialog, a body we cannot
        // read — yields null, i.e. cancel rather than a writing press.
        ConflictDecision decision = LaunchConflictPolicy.decideFor(LaunchDialogText.collectDialogText(shell));
        ExternalInfobaseChangesPolicy effective = decision.policy;
        String attributedName = decision.infobaseName;
        if (effective == null)
        {
            // Not attributable: the dialog names another infobase, or its text could not be read.
            // It is CANCELLED rather than left alone - this modal is application-modal, so leaving
            // it open freezes the workbench and hangs every call behind it, including the one this
            // window was opened for. Cancelling writes nothing on either side; the worst case is
            // that an update we do not own has to be retried, which beats a stuck workbench.
            Log.info("Cancelling an infobase-changed-outside-EDT dialog that is not " //$NON-NLS-1$
                + "attributable to an armed update: '" + LaunchDialogText.safeShellText(shell) + "'"); //$NON-NLS-1$ //$NON-NLS-2$
            // Recorded only for windows that could not name an infobase either. A NAMED window
            // must NOT see it: its own update may well be applying normally, and marking it would
            // fail a call over somebody else's dialog. The consequence is accepted: when the
            // unreadable dialog WAS ours, that call falls back to the generic out-of-sync error.
            LaunchConflictWatches.noteCancel(null, LaunchUpdateDialogAutoConfirmer.CANCEL_REASON_NOT_ATTRIBUTED);
            shell.close();
            return;
        }
        Set<String> labels = LaunchConflictPolicy.conflictButtonLabels(effective);
        Button button = labels == null ? null : LaunchDialogButtons.findButtonByLabel(shell, 0, labels);
        if (LaunchConflictPolicy.chooseConflictAction(effective, button != null) == ConfirmAction.PRESS_POLICY_BUTTON)
        {
            Log.info("Auto-resolving infobase-changed-outside-EDT dialog '" //$NON-NLS-1$
                + LaunchDialogText.safeShellText(shell) + "' via button '" + LaunchDialogText.safeText(button) + "' (policy " //$NON-NLS-1$ //$NON-NLS-2$
                + effective.wireValue() + ")"); //$NON-NLS-1$
            LaunchDialogButtons.pressButton(button);
            return;
        }
        // The reason must match what actually happened, because the caller turns it into advice:
        // a cancel that came from an arm which could not name its infobase (attributedName == null)
        // was DEGRADED here, so "re-run with override" would be wrong - re-running would degrade
        // again. Such a cancel is reported as not-attributed.
        String cancelReason;
        if (labels != null && button == null)
        {
            cancelReason = LaunchUpdateDialogAutoConfirmer.CANCEL_REASON_BUTTON_NOT_FOUND;
        }
        else if (attributedName == null)
        {
            cancelReason = LaunchUpdateDialogAutoConfirmer.CANCEL_REASON_NOT_ATTRIBUTED;
        }
        else
        {
            cancelReason = LaunchUpdateDialogAutoConfirmer.CANCEL_REASON_POLICY;
        }
        LaunchConflictWatches.noteCancel(attributedName, cancelReason);
        Log.info("Cancelling infobase-changed-outside-EDT dialog '" //$NON-NLS-1$
            + LaunchDialogText.safeShellText(shell) + "' (policy " //$NON-NLS-1$
            + effective.wireValue() //$NON-NLS-1$
            + (labels != null && button == null ? ", button label not found" : "") + ")"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        shell.close();
    }
}
