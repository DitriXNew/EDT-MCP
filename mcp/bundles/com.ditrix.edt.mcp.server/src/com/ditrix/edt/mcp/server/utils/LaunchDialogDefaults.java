/**
 * MCP Server for EDT
 * Copyright (C) 2026 Diversus23 (https://github.com/Diversus23)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

/** Arming and releasing dialogs without an infobase-specific policy target. */
public final class LaunchDialogDefaults
{
    private LaunchDialogDefaults() { }

    /**
     * Arms the update-dialog matcher only — the back-compat entry point. Pair it with
     * {@link #disarm()}, called only when this returned {@code true}. Equivalent to
     * {@code arm(true, false)}: the "Application update" modal is auto-confirmed, the
     * code-1003 modal is NOT. Kept for callers that need only the update modal pressed
     * unconditionally; the YAXUnit tools gate both matchers per call site through the
     * seven-argument overload.
     *
     * @return {@code true} when this call armed anything; {@code false} when no workbench
     *         display was available. Call the matching {@code disarm} only on {@code true}: a
     *         release after a no-op arm takes the count of a concurrent caller that did arm
     */
    public static boolean arm()
    {
        return arm(true, false);
    }

    /**
     * Disarms the update-dialog matcher only — the back-compat entry point,
     * mirroring {@link #arm()}. Equivalent to {@code disarm(true, false)}.
     */
    public static void disarm()
    {
        disarm(true, false);
    }

    /**
     * Arms the auto-confirmer with independently-selectable matchers. Pair it with
     * {@link #disarm(boolean, boolean)} (same flags) in a {@code finally} block around the
     * {@code launch()} call, run only when this returned {@code true}. Reentrant per
     * matcher: nested/concurrent launches share one {@link Display} filter, which
     * is installed while EITHER matcher has an outstanding arm.
     *
     * <p>The two matchers are gated separately so a caller can opt out of the DB
     * update — and thus the auto-press of EDT's "Application update" modal —
     * while still suppressing the code-1003 "debug session already exists" modal.
     * The debug path passes {@code sessionDialog=true} unconditionally and
     * {@code updateDialog=updateBeforeLaunch}; the update opt-out is preserved.
     *
     * <p>No-op in a headless environment (no SWT display) and when both flags are
     * {@code false}. Never throws — a display disposed mid-call (workbench
     * shutdown) is swallowed, so a launch {@code finally} chain is never broken by
     * the confirmer itself.
     *
     * <p>Threading: only the arm counters are touched under {@code LOCK}; the
     * filter (un)install is marshalled to the UI thread OUTSIDE the monitor.
     * Blocking on {@link Display#syncExec} while holding {@code LOCK} would
     * deadlock: an MCP worker would wait for the UI thread while the UI thread
     * (running another tool's launch lambda) waits for {@code LOCK}.
     *
     * @param updateDialog arm the "Application update" TITLE matcher
     * @param sessionDialog arm the code-1003 "Debug session already exists" BODY matcher
     * @return {@code true} when this call armed anything; {@code false} when it requested nothing
     *         or no workbench display was available. Call the matching {@code disarm} only on
     *         {@code true}
     */
    public static boolean arm(boolean updateDialog, boolean sessionDialog)
    {
        // A DB restructure is a consequence of the same DB update, so the existing
        // launch callers (which arm the update matcher around their pre-launch update)
        // get the restructure matcher for free, gated on the update flag.
        return arm(updateDialog, sessionDialog, updateDialog);
    }

    /**
     * Arms the auto-confirmer with all three independently-selectable matchers — the
     * "Application update" TITLE, the code-1003 "Debug session already exists" BODY,
     * and the DB-restructure ("Restructure data" / "Реорганизация информации") TITLE.
     * Pair it with {@link #disarm(boolean, boolean, boolean)} (same flags) in a
     * {@code finally} block, run only when this returned {@code true}. Outside this class its only
     * caller is {@code build_external_objects}, which arms all three around its build; the
     * launch, YAXUnit and {@code update_database} paths go through the seven-argument overload
     * because they also arm the conflict and port-conflict matchers.
     * Reentrant per matcher; no-op headless / all-false; never throws.
     *
     * @param updateDialog arm the "Application update" TITLE matcher
     * @param sessionDialog arm the code-1003 "Debug session already exists" BODY matcher
     * @param restructureDialog arm the DB-restructure TITLE matcher (press "Accept")
     * @return {@code true} when this call armed anything; {@code false} when it requested nothing
     *         or no workbench display was available. Call the matching {@code disarm} only on
     *         {@code true}
     */
    public static boolean arm(boolean updateDialog, boolean sessionDialog, boolean restructureDialog)
    {
        return arm(updateDialog, sessionDialog, restructureDialog, null);
    }

    /**
     * Arms the auto-confirmer with all three boolean matchers plus the external-changes
     * conflict matcher, whose press is policy-driven. Pair it with
     * {@link #disarm(boolean, boolean, boolean, ExternalInfobaseChangesPolicy)} passing the
     * SAME arguments, in a {@code finally} block, run only when this returned {@code true}.
     *
     * <p>The conflict matcher is armed only when {@code conflictPolicy} is non-{@code null}
     * — a caller that leaves it {@code null} keeps EDT's "Infobase configuration changes"
     * modal for a human, exactly like the update opt-out.
     *
     * <p>No-op in a headless environment and when nothing at all is requested. Never throws.
     *
     * @param updateDialog arm the "Application update" TITLE matcher
     * @param sessionDialog arm the code-1003 "Debug session already exists" BODY matcher
     * @param restructureDialog arm the DB-restructure TITLE matcher (press "Accept")
     * @param conflictPolicy the answer for the external-changes conflict modal, or {@code null}
     *            to leave that matcher unarmed. NOTE: this overload names no infobase, so the arm
     *            is degraded to {@link ExternalInfobaseChangesPolicy#CANCEL} — nothing can be
     *            proven to be this caller's. Use the five-argument overload to allow a writing
     *            answer.
     * @return {@code true} when this call armed anything; {@code false} when it requested nothing
     *         or no workbench display was available. Call the matching {@code disarm} only on
     *         {@code true}
     */
    public static boolean arm(boolean updateDialog, boolean sessionDialog, boolean restructureDialog,
        ExternalInfobaseChangesPolicy conflictPolicy)
    {
        return LaunchUpdateDialogAutoConfirmer.arm(updateDialog, sessionDialog, restructureDialog, conflictPolicy, null);
    }

    /**
     * Disarms the matchers armed by a matching {@link #arm(boolean, boolean)}.
     * The underlying {@link Display} filter is removed only once BOTH matchers
     * have no outstanding arm. Pass the SAME flags that were passed to
     * {@code arm} so each reentrant counter stays balanced.
     *
     * <p>Never throws (see {@link #arm(boolean, boolean)}): callers invoke this
     * from {@code finally} blocks, where an exception would mask the original
     * launch failure.
     *
     * @param updateDialog release one update-matcher arm
     * @param sessionDialog release one session-matcher arm
     */
    public static void disarm(boolean updateDialog, boolean sessionDialog)
    {
        disarm(updateDialog, sessionDialog, updateDialog);
    }

    /**
     * Disarms the matchers armed by a matching {@link #arm(boolean, boolean, boolean)}
     * (same flags). The underlying {@link Display} filter is removed only once ALL
     * three matchers have no outstanding arm. Never throws.
     *
     * @param updateDialog release one update-matcher arm
     * @param sessionDialog release one session-matcher arm
     * @param restructureDialog release one restructure-matcher arm
     */
    public static void disarm(boolean updateDialog, boolean sessionDialog, boolean restructureDialog)
    {
        disarm(updateDialog, sessionDialog, restructureDialog, null);
    }

    /**
     * Disarms the matchers armed by a matching
     * {@link #arm(boolean, boolean, boolean, ExternalInfobaseChangesPolicy)} (same
     * arguments). The underlying {@link Display} filter is removed only once EVERY matcher
     * — including every per-policy conflict arm — has no outstanding arm. Never throws.
     *
     * @param updateDialog release one update-matcher arm
     * @param sessionDialog release one session-matcher arm
     * @param restructureDialog release one restructure-matcher arm
     * @param conflictPolicy release one conflict-matcher arm of THIS policy, or {@code null}
     */
    public static void disarm(boolean updateDialog, boolean sessionDialog, boolean restructureDialog,
        ExternalInfobaseChangesPolicy conflictPolicy)
    {
        LaunchUpdateDialogAutoConfirmer.disarm(updateDialog, sessionDialog, restructureDialog, conflictPolicy, null);
    }
}
