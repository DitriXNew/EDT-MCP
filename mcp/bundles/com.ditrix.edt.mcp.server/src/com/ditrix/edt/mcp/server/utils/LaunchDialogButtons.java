/**
 * MCP Server for EDT
 * Copyright (C) 2026 Diversus23 (https://github.com/Diversus23)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.Set;

import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Shell;

import com.ditrix.edt.mcp.server.host.Log;

/** Safe button selection for update and debug-session questions. */
final class LaunchDialogButtons
{
    private LaunchDialogButtons() { }

    /**
     * How a matched dialog is auto-completed — the pure outcome of
     * {@link LaunchConflictPolicy#chooseConfirmAction} (and the unit-test seam pinning the 1003
     * fallback policy).
     */
    enum ConfirmAction
    {
        /**
         * 1003 modal, labelled keep-button present: press "Keep existing and
         * start new" (LAUNCH_ANYWAY).
         */
        PRESS_KEEP_BUTTON,
        /**
         * 1003 modal whose keep-button could not be located by label: CANCEL the
         * dialog — never press the default button, which on this modal is the
         * destructive "Stop existing and start new" (RESTART_APPLICATION) and
         * would terminate the very session the keep-press exists to protect.
         */
        CANCEL_DIALOG,
        /** The "Application update" modal: press its default button ("Update then run"). */
        PRESS_DEFAULT_BUTTON,
        /**
         * The external-changes conflict modal: press the LABELLED button the call's
         * {@link ExternalInfobaseChangesPolicy} selects ("Override" / "Import"). Its
         * default button is "Import", which rewrites the project sources, so it is never
         * pressed blind: a policy whose label is not found falls back to
         * {@link #CANCEL_DIALOG}.
         */
        PRESS_POLICY_BUTTON;
    }

    /**
     * Auto-completes a matched dialog, the action chosen PER DIALOG by
     * {@link LaunchConflictPolicy#chooseConfirmAction}:
     * <ul>
     *   <li><b>code-1003 "Debug session already exists"</b> (body matches
     *       {@link LaunchDialogTitles#isDebugSessionExistsBody}) → press the <b>"Keep existing and
     *       start new" / "Сохранить старую и запустить новую"</b> button
     *       (LAUNCH_ANYWAY, index 1), located by its label among the shell's buttons
     *       ({@link #findKeepExistingButton}). This keeps the already-running session
     *       (a standalone-server debug target, or another client in a race) ALIVE and
     *       starts the new client alongside it — pressing the DEFAULT button here
     *       (index 0, "Stop existing and start new" / RESTART_APPLICATION) would
     *       wrongly TERMINATE it. If the keep-button label is not found, the dialog
     *       is CANCELLED ({@link Shell#close()} — JFace maps the close to the
     *       dialog's Cancel) and the miss is logged: the existing session survives
     *       and the new launch aborts cleanly instead of stopping it
     *       ({@link ConfirmAction#CANCEL_DIALOG}).</li>
     *   <li><b>"Application update" modal</b> (everything else this filter matched)
     *       → press the <b>default</b> button ("Update then run", index 0), unchanged.</li>
     * </ul>
     * Guarded against disposal and never throws onto the UI thread.
     */
    static void pressConfirmButton(Shell shell)
    {
        try
        {
            if (shell == null || shell.isDisposed())
            {
                return;
            }
            // The external-changes conflict modal is keyed on its own TITLE and completed
            // by a policy-selected LABELLED button (its default button rewrites the
            // project) — decided before the generic body walk below.
            if (LaunchDialogTitles.isConflictTitle(LaunchDialogText.safeShellText(shell)))
            {
                // Deferred like every other press: the attribution reads the dialog BODY, and at
                // SWT.Show time the message area may not be populated yet — inside the asyncExec
                // the dialog is fully built and pumping its own event loop.
                shell.getDisplay().asyncExec(() -> pressConflictButton(shell));
                return;
            }
            // The standalone-server port-conflict modal is keyed on its own TITLE and completed
            // by its LABELLED Cancel button — its DEFAULT button rewrites the server's port
            // configuration, so it is never pressed blind. Deferred for the same reason as the
            // conflict modal: the busy-port list is read from the dialog BODY.
            if (LaunchDialogTitles.isPortConflictTitle(LaunchDialogText.safeShellText(shell)))
            {
                shell.getDisplay().asyncExec(() -> LaunchPortConflict.answerPortConflictDialog(shell));
                return;
            }
            answerLaunchQuestion(shell);
        }
        catch (RuntimeException e)
        {
            Log.error("Failed to auto-confirm the launch update dialog", e); //$NON-NLS-1$
        }
    }

    private static void answerLaunchQuestion(Shell shell)
    {
        // Distinguish the two modals (the body walk is cheap and also drives the
        // per-dialog button choice + the log trail an unattended run leaves).
        boolean debugSessionDialog = LaunchDialogTitles.isDebugSessionExistsBody(LaunchDialogText.readDialogBody(shell));
        Button keepButton = debugSessionDialog ? findKeepExistingButton(shell) : null;
        switch (LaunchConflictPolicy.chooseConfirmAction(debugSessionDialog, keepButton != null))
        {
        case PRESS_KEEP_BUTTON:
            // The 1003 modal: keep the existing session, start the new one
            // ALONGSIDE it (LAUNCH_ANYWAY) — never the default "stop existing".
            Log.info("Auto-confirming debug-session dialog '" //$NON-NLS-1$
                + LaunchDialogText.safeShellText(shell) + "' via button '" + LaunchDialogText.safeText(keepButton) //$NON-NLS-1$
                + "' (keep existing and start new)"); //$NON-NLS-1$
            pressButton(keepButton);
            return;
        case CANCEL_DIALOG:
            // No labelled keep-button found. The default button here is the
            // DESTRUCTIVE "Stop existing and start new" — never press it blind.
            // Cancel the dialog instead (Shell.close() = the dialog's Cancel):
            // the existing session survives and the new launch aborts cleanly
            // rather than hanging on the modal.
            Log.error("Auto-confirm: keep-button not found by label in " //$NON-NLS-1$
                + "debug-session dialog '" + LaunchDialogText.safeShellText(shell) //$NON-NLS-1$
                + "' — cancelling the dialog instead of pressing its destructive " //$NON-NLS-1$
                + "default button", null); //$NON-NLS-1$
            shell.close();
            return;
        case PRESS_DEFAULT_BUTTON:
        default:
            // The update modal: press its default button ("Update then run").
            Button button = shell.getDefaultButton();
            if (button == null || button.isDisposed())
            {
                return;
            }
            Log.info("Auto-confirming launch dialog '" + LaunchDialogText.safeShellText(shell) //$NON-NLS-1$
                + "' via button '" + LaunchDialogText.safeText(button) + "'"); //$NON-NLS-1$ //$NON-NLS-2$
            pressButton(button);
            return;
        }
    }

    /**
     * Locates the code-1003 modal's "Keep existing and start new" (LAUNCH_ANYWAY)
     * button by its label — in either EDT locale ({@link LaunchDialogTitles#DEBUG_SESSION_KEEP_BUTTONS})
     * — among all {@link Button}s in the shell's widget tree. Matching by label,
     * rather than a fixed index, stays correct if EDT reorders the button bar. Returns
     * the first non-disposed match, or {@code null} when no labelled keep-button is
     * present (the caller then CANCELS the dialog — see {@link LaunchConflictPolicy#chooseConfirmAction};
     * the default button here is the destructive "stop existing" choice).
     * Bounded-depth, fully guarded — never throws onto the UI thread.
     *
     * @param shell the 1003 dialog shell (may be {@code null}/disposed)
     * @return the keep-existing button, or {@code null}
     */
    static Button findKeepExistingButton(Shell shell)
    {
        if (shell == null || shell.isDisposed())
        {
            return null;
        }
        try
        {
            return findButtonByLabel(shell, 0);
        }
        catch (RuntimeException e)
        {
            return null;
        }
    }

    /**
     * Depth-bounded pre-order walk returning the first {@link Button} whose text is a
     * known "keep existing and start new" label ({@link #isKeepExistingLabel}).
     */
    static Button findButtonByLabel(Control control, int depth)
    {
        return findButtonByLabel(control, depth, LaunchDialogTitles.DEBUG_SESSION_KEEP_BUTTONS);
    }

    /**
     * Depth-bounded pre-order walk returning the first {@link Button} whose text is one of
     * {@code labels} (exact, whole-label compare after trimming SWT's mnemonic markers).
     * Shared by the 1003 keep-button lookup and the conflict modal's policy button.
     *
     * @param control the widget subtree root (may be {@code null}/disposed)
     * @param depth current recursion depth
     * @param labels the accepted localized labels, never {@code null}
     * @return the first matching button, or {@code null}
     */
    static Button findButtonByLabel(Control control, int depth, Set<String> labels)
    {
        return com.ditrix.edt.mcp.server.utils.ui.ShellSnapshot.findButton(control, depth,
            LaunchDialogText.MAX_BODY_SCAN_DEPTH, label -> matchesButtonLabel(label, labels));
    }

    /**
     * Pure decision (and test seam): is the given button label the 1003 modal's
     * "Keep existing and start new" / "Сохранить старую и запустить новую"
     * (LAUNCH_ANYWAY) button, in either EDT locale? JFace strips no mnemonic here, so
     * a leading {@code &} mnemonic marker (if any) is removed before the exact compare.
     *
     * @param label a button label (may be {@code null})
     * @return {@code true} when {@code label} is a known keep-existing label
     */
    static boolean isKeepExistingLabel(String label)
    {
        return matchesButtonLabel(label, LaunchDialogTitles.DEBUG_SESSION_KEEP_BUTTONS);
    }

    /**
     * Pure decision (and test seam): is the given button label one of {@code labels}, in
     * any EDT locale? JFace strips no mnemonic here, so {@code &} mnemonic markers (if
     * any) are removed before the exact, whole-label compare.
     *
     * @param label a button label (may be {@code null})
     * @param labels the accepted localized labels (may be {@code null})
     * @return {@code true} when {@code label} matches one of {@code labels}
     */
    static boolean matchesButtonLabel(String label, Set<String> labels)
    {
        if (label == null || labels == null)
        {
            return false;
        }
        String normalized = label.replace("&", "").trim(); //$NON-NLS-1$ //$NON-NLS-2$
        return labels.contains(normalized);
    }

    /**
     * Completes EDT's external-changes conflict modal ("Infobase configuration changes")
     * according to {@code policy}: presses the labelled "Override"/"Import" button, or —
     * for {@link ExternalInfobaseChangesPolicy#CANCEL}, a {@code null} policy, or a label
     * that could not be located — CANCELS the dialog ({@link Shell#close()}, which JFace
     * maps to the dialog's Cancel). The modal's DEFAULT button is "Import", which rewrites
     * the caller's PROJECT sources, so it is never pressed blind. The update call then
     * returns EDT's own "not resolved" failure, which the tool reports as an actionable
     * error — an unattended run never hangs on this modal either way.
     *
     * <p>Runs on the UI thread; fully guarded — never throws.
     *
     * @param shell the conflict dialog shell
     */
    private static void pressConflictButton(Shell shell)
    {
        if (shell == null || shell.isDisposed())
        {
            return;
        }
        try
        {
            LaunchConflictActions.pressConflictButtonUnguarded(shell);
        }
        catch (RuntimeException e)
        {
            Log.error("Failed to complete the infobase-changed-outside-EDT dialog", e); //$NON-NLS-1$
        }
    }

    /** Fires {@code SWT.Selection} on the button — mirrors a user click. */
    static void pressButton(Button button)
    {
        Event event = new Event();
        event.widget = button;
        // Mirrors a user click: JFace dialog buttons fire buttonPressed() on
        // SWT.Selection, which sets the return code and closes the dialog.
        button.notifyListeners(SWT.Selection, event);
    }
}
