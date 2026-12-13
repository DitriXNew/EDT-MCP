/**
 * MCP Server for EDT
 * Copyright (C) 2026 Diversus23 (https://github.com/Diversus23)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.List;

import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Shell;

/** Bounded text extraction for EDT launch questions. */
final class LaunchDialogText
{
    private LaunchDialogText() { }

    /** Cap on how much dialog text {@link #collectDialogText} accumulates for attribution. */
    private static final int MAX_DIALOG_TEXT_CHARS = 8192;

    /** Cap on how many controls {@link #collectDialogText} visits, bounding the UI-thread cost. */
    private static final int MAX_DIALOG_CONTROLS = 500;

    /** Cap on the widget-tree walk depth when reading a dialog's message body. */
    static final int MAX_BODY_SCAN_DEPTH = 6;

    /**
     * Concatenates the label-like texts of a dialog, depth- and size-bounded. Attribution needs
     * the WHOLE message, not the first label: EDT's conflict dialog opens with its own header
     * ("Infobase configuration changes") and states the infobase only in the paragraph below it,
     * so a first-label read ({@link #readDialogBody}) never sees the name. Fully guarded — never
     * throws onto the UI thread.
     *
     * @param shell the dialog shell (may be {@code null}/disposed)
     * @return the collected text, or {@code null}
     */
    static String collectDialogText(Shell shell)
    {
        if (shell == null || shell.isDisposed())
        {
            return null;
        }
        try
        {
            StringBuilder sb = new StringBuilder();
            com.ditrix.edt.mcp.server.utils.ui.ShellSnapshot.appendLabelTexts(
                shell, 0, sb, new int[] {MAX_DIALOG_CONTROLS}, MAX_BODY_SCAN_DEPTH, MAX_DIALOG_TEXT_CHARS);
            return sb.length() == 0 ? null : sb.toString();
        }
        catch (RuntimeException e)
        {
            return null;
        }
    }

    /**
     * Depth-bounded pre-order walk appending every label-like text. Bounded three ways so the
     * UI thread can never pay for a pathological widget tree: by depth, by accumulated text
     * (each label is truncated to what is left of the budget) and by the number of controls
     * visited ({@code budget[0]}, decremented per node).
     */
    /**
     * Pure decision (and test seam): does the dialog body name any of {@code names}, quoted the
     * way EDT renders it? A blank body or an empty name list yields {@code false} — an
     * unattributable dialog is never pressed.
     *
     * @param body the dialog message text (may be {@code null})
     * @param names the armed infobase names (may be {@code null}/empty)
     * @return {@code true} when the body mentions one of the names
     */
    static boolean bodyMentionsAny(String body, List<String> names)
    {
        if (body == null || body.isEmpty() || names == null)
        {
            return false;
        }
        for (String name : names)
        {
            if (name != null && !name.isEmpty() && mentionsQuoted(body, name))
            {
                return true;
            }
        }
        return false;
    }

    /**
     * Does {@code body} name {@code name} the way EDT renders it in the conflict modal — in
     * quotes ({@code Infobase "agent-base" configuration was changed…})? A bare substring test
     * would let an armed {@code base} claim a dialog about {@code prod-base} and then answer it
     * with a WRITING choice, so the quotes are part of the match. All quote styles EDT's two
     * locales use are accepted.
     *
     * @param body the collected dialog text, never {@code null}
     * @param name the armed infobase name, never {@code null}/empty
     * @return {@code true} when the body contains the quoted name
     */
    static boolean mentionsQuoted(String body, String name)
    {
        return body.contains('"' + name + '"')
            || body.contains('\'' + name + '\'')
            || body.contains("\u00AB" + name + "\u00BB")
            || body.contains("\u201C" + name + "\u201D");
    }

    /**
     * Reads the message-body text of a JFace dialog shell by walking its widget
     * tree and returning the first non-blank {@link Label}/{@link CLabel}/
     * {@link Text}/{@link Link} text that matches a known 1003 body prefix — or, if
     * none matches, the first non-blank label-like text found. JFace
     * {@code MessageDialog} renders its message in such a control inside the dialog
     * area; the shell title alone is too generic to key on. Bounded depth and fully
     * guarded — never throws onto the UI thread.
     *
     * @param shell the dialog shell (may be {@code null}/disposed)
     * @return a candidate message-body string, or {@code null} if none was found
     */
    static String readDialogBody(Shell shell)
    {
        if (shell == null || shell.isDisposed())
        {
            return null;
        }
        try
        {
            return findBodyText(shell, 0);
        }
        catch (RuntimeException e)
        {
            return null;
        }
    }

    /**
     * Depth-bounded pre-order walk of a control tree collecting label-like text.
     * Returns the first text that already matches a 1003 prefix (so the caller's
     * decision is unambiguous); failing that, the first non-blank label-like text it
     * sees (a best-effort fallback that the prefix check then rejects for unrelated
     * dialogs).
     */
    private static String findBodyText(Control control, int depth)
    {
        return com.ditrix.edt.mcp.server.utils.ui.ShellSnapshot.findBodyText(control, depth,
            MAX_BODY_SCAN_DEPTH, LaunchDialogTitles::isDebugSessionExistsBody);
    }

    static String safeText(Button button)
    {
        try
        {
            return button.getText();
        }
        catch (RuntimeException e)
        {
            return "<unknown>"; //$NON-NLS-1$
        }
    }

    static String safeShellText(Shell shell)
    {
        try
        {
            return shell.getText();
        }
        catch (RuntimeException e)
        {
            return "<unknown>"; //$NON-NLS-1$
        }
    }
}
