/**
 * MCP Server for EDT
 * Copyright (C) 2026 Diversus23 (https://github.com/Diversus23)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.function.Supplier;

import com.ditrix.edt.mcp.server.utils.LaunchDialogArms.ArmState;

/** Determines whether a shell is covered by an active launch. */
final class LaunchDialogMatcher
{
    private LaunchDialogMatcher() { }

    /**
     * Whether an armed matcher claims a dialog with this title/body.
     *
     * <p>The single decision shared by the {@link Display} filter and the already-open sweep, so
     * the two can never diverge — a sweep that claimed more than the filter would widen the
     * auto-press, and one that claimed less would leave on screen the very dialog it exists for.
     *
     * @param armed the arm snapshot to judge against
     * @param title the dialog shell title (may be {@code null})
     * @param body supplies the message body; invoked ONLY when a body matcher is armed and no
     *            armed TITLE matcher already claimed the dialog (the walk is not free)
     * @return {@code true} when its default (or policy-selected) button should be pressed
     */
    static boolean claims(ArmState armed, String title, Supplier<String> body)
    {
        // The body is only read (a widget-tree walk) when the title did not already
        // match an armed TITLE matcher (update, restructure or conflict) AND the
        // session matcher is armed — otherwise it is needless work.
        boolean titleMatched = (armed.update && LaunchDialogTitles.isTargetTitle(title))
            || (armed.restructure && LaunchDialogTitles.isRestructureTitle(title))
            || (armed.conflict && LaunchDialogTitles.isConflictTitle(title))
            || (armed.portConflict && LaunchDialogTitles.isPortConflictTitle(title));
        boolean needBody = armed.session && !titleMatched;
        return shouldAutoConfirm(armed.update, armed.session, armed.restructure, armed.conflict,
            armed.portConflict, title, needBody ? body.get() : null);
    }

    /**
     * Pure gating decision for the {@link Display} filter (and the test seam for the
     * matcher split): given which matchers are currently armed and the dialog's
     * title/body, should its default button be auto-pressed? The two matchers are
     * gated independently so the update opt-out is honored:
     * <ul>
     *   <li>the update-TITLE branch fires only when {@code updateArmed} — so an
     *       arm with {@code updateDialog=false} never auto-presses the "Application
     *       update" modal (the opt-out is preserved);</li>
     *   <li>the 1003-BODY branch fires only when {@code sessionArmed} — so it
     *       fires on the debug path regardless of {@code updateBeforeLaunch}, and a
     *       session-only arm never reacts to the update modal's title.</li>
     * </ul>
     *
     * @param updateArmed is the update-TITLE matcher armed
     * @param sessionArmed is the 1003-BODY matcher armed
     * @param title the dialog shell title (may be {@code null})
     * @param body the dialog message body (may be {@code null}; only consulted when
     *            {@code sessionArmed})
     * @return {@code true} when an armed matcher claims this dialog
     */
    static boolean shouldAutoConfirm(boolean updateArmed, boolean sessionArmed, String title, String body)
    {
        return shouldAutoConfirm(updateArmed, sessionArmed, false, title, body);
    }

    /**
     * Pure gating decision including the DB-restructure matcher. The restructure-TITLE
     * branch fires only when {@code restructureArmed} (e.g. {@code update_database} or a
     * pre-launch update); it routes through {@link LaunchDialogButtons#pressConfirmButton}'s default-button
     * path (presses "Accept"), like the "Application update" modal. Disjoint from the
     * update title (distinct strings) and from the 1003 body matcher.
     *
     * @param updateArmed is the "Application update" TITLE matcher armed
     * @param sessionArmed is the 1003 "Debug session already exists" BODY matcher armed
     * @param restructureArmed is the DB-restructure TITLE matcher armed
     * @param title the dialog shell title (may be {@code null})
     * @param body the dialog message body (may be {@code null}; only consulted when
     *            {@code sessionArmed})
     * @return {@code true} when an armed matcher claims this dialog
     */
    static boolean shouldAutoConfirm(boolean updateArmed, boolean sessionArmed, boolean restructureArmed,
        String title, String body)
    {
        return shouldAutoConfirm(updateArmed, sessionArmed, restructureArmed, false, title, body);
    }

    /**
     * Pure gating decision including the external-changes conflict matcher. The conflict
     * branch fires only when {@code conflictArmed} (i.e. the caller supplied an
     * {@link ExternalInfobaseChangesPolicy}); its title is disjoint from the other two.
     *
     * @param updateArmed is the "Application update" TITLE matcher armed
     * @param sessionArmed is the 1003 "Debug session already exists" BODY matcher armed
     * @param restructureArmed is the DB-restructure TITLE matcher armed
     * @param conflictArmed is the external-changes conflict TITLE matcher armed
     * @param title the dialog shell title (may be {@code null})
     * @param body the dialog message body (may be {@code null}; only consulted when
     *            {@code sessionArmed})
     * @return {@code true} when an armed matcher claims this dialog
     */
    static boolean shouldAutoConfirm(boolean updateArmed, boolean sessionArmed, boolean restructureArmed,
        boolean conflictArmed, String title, String body)
    {
        return shouldAutoConfirm(updateArmed, sessionArmed, restructureArmed, conflictArmed, false,
            title, body);
    }

    /**
     * Pure gating decision including the standalone-server port-conflict matcher. That branch
     * fires only when {@code portConflictArmed} — which every {@code arm} sets, because the modal
     * blocks the server START both the launch tools and {@code update_database} depend on and its
     * auto-answer (Cancel) writes nothing. Its title is disjoint from the other three.
     *
     * @param updateArmed is the "Application update" TITLE matcher armed
     * @param sessionArmed is the 1003 "Debug session already exists" BODY matcher armed
     * @param restructureArmed is the DB-restructure TITLE matcher armed
     * @param conflictArmed is the external-changes conflict TITLE matcher armed
     * @param portConflictArmed is the standalone-server port-conflict TITLE matcher armed
     * @param title the dialog shell title (may be {@code null})
     * @param body the dialog message body (may be {@code null}; only consulted when
     *            {@code sessionArmed})
     * @return {@code true} when an armed matcher claims this dialog
     */
    static boolean shouldAutoConfirm(boolean updateArmed, boolean sessionArmed, boolean restructureArmed,
        boolean conflictArmed, boolean portConflictArmed, String title, String body)
    {
        if (updateArmed && LaunchDialogTitles.isTargetTitle(title))
        {
            return true;
        }
        if (restructureArmed && LaunchDialogTitles.isRestructureTitle(title))
        {
            return true;
        }
        if (conflictArmed && LaunchDialogTitles.isConflictTitle(title))
        {
            return true;
        }
        if (portConflictArmed && LaunchDialogTitles.isPortConflictTitle(title))
        {
            return true;
        }
        // The generic "Question" title can't be matched (it would dismiss every
        // question dialog), so the 1003 modal is keyed on its message BODY instead.
        return sessionArmed && LaunchDialogTitles.isDebugSessionExistsBody(body);
    }
}
