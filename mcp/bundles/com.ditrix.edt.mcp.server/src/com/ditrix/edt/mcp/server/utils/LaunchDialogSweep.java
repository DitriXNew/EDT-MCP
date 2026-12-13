/**
 * MCP Server for EDT
 * Copyright (C) 2026 Diversus23 (https://github.com/Diversus23)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.swt.SWTException;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Listener;
import org.eclipse.swt.widgets.Shell;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.LaunchDialogArms.ArmState;

/** Existing and newly displayed launch dialogs. */
final class LaunchDialogSweep
{
    private LaunchDialogSweep() { }

    /**
     * Presses the dialogs an armed matcher LaunchDialogMatcher.claims that are ALREADY on screen.
     *
     * <p>The filter this class installs reacts to {@link SWT#Activate} / {@link SWT#Show} —
     * both are EVENTS, so a modal that was raised and activated BEFORE the arm produces no
     * event for it to see and is never pressed. That gap is not theoretical: a launch's own
     * dialog can outlive the window armed around it, and once an application-modal shell is up
     * unattended, nothing on the wire can clear it — every later call blocks behind it and the
     * run never recovers, which is exactly the hang reported in #357.
     *
     * <p>Deliberately NOT a wider match: it applies the SAME predicate the filter applies
     * ({@link #claimsDialog}), so it can only press a dialog the filter would have pressed had
     * it seen the event. A dialog no armed matcher LaunchDialogMatcher.claims — one that genuinely needs a human —
     * is left exactly as it was.
     *
     * <p>Runs on the UI thread ({@link LaunchDialogFilters#reconcileFilter} is called through
     * {@link LaunchDialogFilters#reconcileOnUiThread}); the press itself is deferred like the filter's, so it
     * executes inside the modal's own event loop.
     *
     * @param display the workbench display (never {@code null} here)
     */
    static void sweepAlreadyOpenShells(Display display)
    {
        Shell[] shells;
        try
        {
            shells = display.getShells();
        }
        catch (SWTException e)
        {
            return; // display died in the shutdown race — nothing to press
        }
        List<IOpenDialog> open = new ArrayList<>();
        for (Shell shell : shells)
        {
            if (shell == null || shell.isDisposed() || !shell.isVisible())
            {
                // Visibility keeps the sweep no wider than the filter it stands in for: the
                // filter reacts to Show/Activate, so a shell that JFace has constructed but not
                // yet opened is one the filter would not have touched either.
                continue;
            }
            open.add(new IOpenDialog()
            {
                @Override
                public String title()
                {
                    return LaunchDialogText.safeShellText(shell);
                }

                @Override
                public String body()
                {
                    return LaunchDialogText.readDialogBody(shell);
                }

                @Override
                public void press()
                {
                    Log.info("Auto-confirmer sweep found an already-open dialog '" //$NON-NLS-1$
                        + LaunchDialogText.safeShellText(shell) + "' claimed by an armed matcher"); //$NON-NLS-1$
                    // Deferred like the filter's press, so it runs inside the modal's own loop.
                    display.asyncExec(() -> LaunchDialogButtons.pressConfirmButton(shell));
                }
            });
        }
        sweepOpenDialogs(LaunchDialogArms.currentArms(), open);
    }

    /**
     * A dialog that is already on screen, reduced to what the sweep decision needs.
     *
     * <p>Exists so the sweep is provable without an SWT {@link Shell}: the decision it encodes —
     * which already-open dialogs get pressed and which are left for a human — is the whole point
     * of the sweep, and it must not be verifiable only by watching a live workbench.
     */
    interface IOpenDialog
    {
        /** The dialog's shell title. */
        String title();

        /** The dialog's message body; consulted only when a body matcher is armed. */
        String body();

        /** Presses the button an armed matcher selects for this dialog. */
        void press();
    }

    /**
     * Presses every already-open dialog {@code armed} LaunchDialogMatcher.claims, and only those.
     *
     * <p>Package-private and pure over {@link IOpenDialog} (test seam). The claim predicate is
     * literally the one the {@link Display} filter uses, so the sweep can never press something
     * the filter would have left alone — a widening here would auto-answer a dialog that
     * genuinely needs a human, which is worse than the hang it is meant to clear.
     *
     * @param armed which matchers are armed
     * @param open the dialogs currently on screen
     * @return how many were pressed
     */
    static int sweepOpenDialogs(ArmState armed, List<IOpenDialog> open)
    {
        int pressed = 0;
        for (IOpenDialog dialog : open)
        {
            if (!LaunchDialogMatcher.claims(armed, dialog.title(), dialog::body))
            {
                continue;
            }
            dialog.press();
            pressed++;
        }
        return pressed;
    }

    /**
     * Creates the single {@link Display} filter that watches for the modals we
     * auto-confirm and schedules the per-dialog auto-press. Two matchers share
     * this ONE global filter (reconciled under {@code LOCK} — no second filter, no
     * deadlock), but each acts only while its OWN matcher is armed:
     * <ul>
     *   <li>the "Application update" modal — matched on the exact shell TITLE
     *       ({@link LaunchDialogTitles#isTargetTitle}), acted on only while {@code updateArmCount > 0};</li>
     *   <li>the code-1003 "Debug session already exists" modal — matched on the
     *       message BODY prefix ({@link LaunchDialogTitles#isDebugSessionExistsBody}), because its
     *       shell title is the generic "Question"/"Вопрос", acted on
     *       only while {@code sessionArmCount > 0}.</li>
     * </ul>
     * Gating per-matcher preserves the update opt-out: an arm with
     * {@code updateDialog=false} leaves the update branch inert (its modal is left
     * for a human) while the session branch still fires. The auto-press is chosen
     * PER DIALOG by {@link LaunchDialogButtons#pressConfirmButton}: the update modal completes via its
     * DEFAULT button ("Update then run"); the 1003 modal completes via its <b>"Keep
     * existing and start new"</b> (LAUNCH_ANYWAY) button so an already-running session
     * — a standalone-server debug target, or another client in a race — survives and
     * the new client comes up alongside it, instead of the default button's "Stop
     * existing and start new" terminating it.
     */
    static Listener createFilterListener()
    {
        return event -> {
            if (!(event.widget instanceof Shell))
            {
                return;
            }
            Shell shell = (Shell)event.widget;
            String title;
            try
            {
                title = shell.getText();
            }
            catch (RuntimeException e)
            {
                return;
            }
            // The SAME decision the already-open sweep applies — see LaunchDialogMatcher.claims / sweepOpenDialogs.
            if (!LaunchDialogMatcher.claims(LaunchDialogArms.currentArms(), title, () -> LaunchDialogText.readDialogBody(shell)))
            {
                return;
            }
            // Defer so the modal finishes building its button bar and enters
            // its event loop; the press then runs inside that loop.
            shell.getDisplay().asyncExec(() -> LaunchDialogButtons.pressConfirmButton(shell));
        };
    }
}
