/**
 * MCP Server for EDT
 * Copyright (C) 2026 Diversus23 (https://github.com/Diversus23)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

/** Snapshot of active dialog policies under the shared launch lock. */
final class LaunchDialogArms
{
    private LaunchDialogArms() { }

    /**
     * One outstanding port-conflict arm: the answer a call chose, paired with the INFOBASE whose
     * server that call may start.
     *
     * <p>The pairing is what makes the writing answer attributable. Without it a {@code reassign}
     * arm authorised the press for ANY port-conflict dialog the filter saw — including one raised
     * for a different standalone server by a concurrent launch or by a human — and EDT would then
     * rewrite that unrelated server's configuration.
     */
    static final class PortConflictArm
    {
        final StandaloneServerPortConflictPolicy policy;
        final String infobaseName;

        /**
         * The WST server's OWN name, resolved from the application rather than parsed out of
         * the dialog. The writing answer requires this to match exactly - see
         * {@link LaunchPortConflict#reassignAskedFor}. {@code null} when it could
         * not be resolved, which refuses the write rather than guessing.
         */
        final String serverName;

        PortConflictArm(StandaloneServerPortConflictPolicy policy, String infobaseName,
            String serverName)
        {
            this.policy = policy;
            this.infobaseName = infobaseName;
            this.serverName = serverName;
        }
    }

    /**
     * Picks the policy the conflict branch acts on. Concurrent launches share the ONE
     * {@link Display} filter and the modal carries no information about which launch
     * raised it, so the choice must be unambiguous:
     * <ul>
     *   <li>exactly one policy armed → that policy;</li>
     *   <li>two or more DIFFERENT policies armed → {@link ExternalInfobaseChangesPolicy#CANCEL}:
     *       the dialog is closed and nothing is written on either side. Acting on one of the
     *       arms would apply a choice the OTHER caller never asked for — and one of those
     *       choices ({@code import}) rewrites project sources — so an ambiguous window
     *       degrades to the choice that cannot damage anything;</li>
     *   <li>none armed → {@code null} (the modal is left for a human).</li>
     * </ul>
     *
     * @return the policy to act on, or {@code null} when the conflict matcher is not armed
     */
    static boolean conflictMatcherArmed()
    {
        synchronized (LaunchUpdateDialogAutoConfirmer.LOCK)
        {
            return !LaunchUpdateDialogAutoConfirmer.CONFLICT_ARMS.isEmpty();
        }
    }

    /**
     * Which matchers are armed at one instant.
     *
     * <p>A snapshot, not a live read: the counts change between events, and a decision that
     * re-read them mid-way could claim a dialog under one matcher and press it under another.
     */
    static final class ArmState
    {
        final boolean update;
        final boolean session;
        final boolean restructure;
        final boolean conflict;
        final boolean portConflict;

        ArmState(boolean update, boolean session, boolean restructure, boolean conflict)
        {
            this(update, session, restructure, conflict, false);
        }

        ArmState(boolean update, boolean session, boolean restructure, boolean conflict,
            boolean portConflict)
        {
            this.update = update;
            this.session = session;
            this.restructure = restructure;
            this.conflict = conflict;
            this.portConflict = portConflict;
        }
    }

    /**
     * Snapshots the live arm counters.
     *
     * <p>All four are read under ONE hold of {@code LaunchUpdateDialogAutoConfirmer.LOCK} (it is reentrant, so the nested
     * {@link #conflictMatcherArmed()} is free). Reading the conflict arm after releasing the
     * monitor could return a combination that never existed — the update matcher armed and the
     * conflict matcher not, after a disarm that dropped both — and the decision would then judge
     * a dialog against a state no caller ever asked for.
     */
    static ArmState currentArms()
    {
        synchronized (LaunchUpdateDialogAutoConfirmer.LOCK)
        {
            // The conflict matcher is armed per policy; an empty arm list means "not armed".
            return new ArmState(LaunchUpdateDialogAutoConfirmer.updateArmCount > 0, LaunchUpdateDialogAutoConfirmer.sessionArmCount > 0, LaunchUpdateDialogAutoConfirmer.restructureArmCount > 0,
                conflictMatcherArmed(), !LaunchUpdateDialogAutoConfirmer.PORT_CONFLICT_ARMS.isEmpty());
        }
    }
}
