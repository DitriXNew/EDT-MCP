/**
 * MCP Server for EDT
 * Copyright (C) 2026 Diversus23 (https://github.com/Diversus23)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import com.ditrix.edt.mcp.server.utils.LaunchDialogArms.PortConflictArm;

/** Dialog state setup and observations used by integration tests. */
public final class LaunchDialogFixtures
{
    private LaunchDialogFixtures() { }

    /**
     * Test seam: records an auto-cancelled port conflict exactly as the UI-thread press path
     * does, so the resulting contract can be asserted headlessly (no SWT shell required).
     *
     * @param detail the busy-port summary (may be {@code null})
     */
    static void recordPortConflictForTest(String detail)
    {
        LaunchConflictWatches.notePortConflict(detail, LaunchUpdateDialogAutoConfirmer.PORT_REASON_POLICY);
    }

    /** Test seam: records a port conflict cancelled because the reassign button was not found. */
    static void recordPortButtonMissForTest(String detail)
    {
        LaunchConflictWatches.notePortConflict(detail, LaunchUpdateDialogAutoConfirmer.PORT_REASON_BUTTON_NOT_FOUND);
    }

    /**
     * Test seam: records an auto-answered "Find free port" exactly as the UI-thread press path
     * does, so the resulting contract can be asserted headlessly.
     *
     * @param detail the busy-port summary (may be {@code null})
     */
    static void recordPortReassignForTest(String detail)
    {
        LaunchConflictWatches.notePortReassign(detail);
    }

    /**
     * Test seam: takes one port-conflict arm exactly as {@code arm} does.
     *
     * <p>Needed because {@code arm}/{@code disarm} return early in a headless runtime (no SWT
     * display), so the bookkeeping they perform — the part a mismatched overload pair once
     * corrupted — is otherwise unreachable from a unit test.
     *
     * @param policy the answer this arm chose (may be {@code null} = default)
     */
    static void armPortConflictForTest(StandaloneServerPortConflictPolicy policy,
        String infobaseName)
    {
        armPortConflictForTest(policy, infobaseName, null);
    }

    /**
     * Test seam: takes one port-conflict arm that also names its server.
     *
     * @param policy the answer this arm chose (may be {@code null} = default)
     * @param infobaseName the infobase the arm covers
     * @param serverName the WST server name the writing answer must match exactly
     */
    static void armPortConflictForTest(StandaloneServerPortConflictPolicy policy,
        String infobaseName, String serverName)
    {
        synchronized (LaunchUpdateDialogAutoConfirmer.LOCK)
        {
            LaunchUpdateDialogAutoConfirmer.PORT_CONFLICT_ARMS.add(new PortConflictArm(
                policy == null ? StandaloneServerPortConflictPolicy.DEFAULT : policy, infobaseName,
                serverName));
        }
    }

    /**
     * Test seam: releases one port-conflict arm exactly as {@code disarm} does.
     *
     * @param policy the policy the matching {@code arm} was taken with (may be {@code null})
     */
    static void disarmPortConflictForTest(StandaloneServerPortConflictPolicy policy,
        String infobaseName)
    {
        disarmPortConflictForTest(policy, infobaseName, null);
    }

    /**
     * Test seam: releases one port-conflict arm by its full identity, exactly as {@code disarm}
     * does.
     *
     * @param policy the policy the matching {@code arm} was taken with (may be {@code null})
     * @param infobaseName the infobase the matching {@code arm} named
     * @param serverName the server the matching {@code arm} named
     */
    static void disarmPortConflictForTest(StandaloneServerPortConflictPolicy policy,
        String infobaseName, String serverName)
    {
        synchronized (LaunchUpdateDialogAutoConfirmer.LOCK)
        {
            LaunchPortReassignment.releasePortConflictArm(policy, infobaseName, serverName);
        }
    }

    /**
     * Test seam: routes one port-conflict event exactly as the dialog handler does.
     *
     * <p>Needed because the handler itself runs off an SWT dialog, which a headless test cannot
     * raise — and the ROUTING is the part that decides whose operation reports a failure.
     *
     * @param detail the dialog text
     * @param reason why the dialog was refused
     */
    static void notePortConflictForTest(String detail, String reason)
    {
        LaunchConflictWatches.notePortConflict(detail, reason);
    }

    /** Test seam: how many external-changes conflict arms are outstanding. */
    static int conflictArmsForTest()
    {
        synchronized (LaunchUpdateDialogAutoConfirmer.LOCK)
        {
            return LaunchUpdateDialogAutoConfirmer.CONFLICT_ARMS.size();
        }
    }

    /** Test seam: how many port-conflict arms are outstanding. */
    static int portConflictArmsForTest()
    {
        synchronized (LaunchUpdateDialogAutoConfirmer.LOCK)
        {
            return LaunchUpdateDialogAutoConfirmer.PORT_CONFLICT_ARMS.size();
        }
    }

    /**
     * Test seam: takes one arm of each selected matcher exactly as a successful {@code arm} does —
     * the arm of a concurrent launch, which a headless {@code arm} cannot make. Release it with
     * {@code disarm} passing the same flags.
     */
    static void armMatchersForTest(boolean updateDialog, boolean sessionDialog,
        boolean restructureDialog)
    {
        synchronized (LaunchUpdateDialogAutoConfirmer.LOCK)
        {
            if (updateDialog)
            {
                LaunchUpdateDialogAutoConfirmer.updateArmCount++;
            }
            if (sessionDialog)
            {
                LaunchUpdateDialogAutoConfirmer.sessionArmCount++;
            }
            if (restructureDialog)
            {
                LaunchUpdateDialogAutoConfirmer.restructureArmCount++;
            }
        }
    }

    /**
     * Test seam: the outstanding arms of the update, session and restructure matchers, in that
     * order.
     */
    static int[] armCountsForTest()
    {
        synchronized (LaunchUpdateDialogAutoConfirmer.LOCK)
        {
            return new int[] { LaunchUpdateDialogAutoConfirmer.updateArmCount, LaunchUpdateDialogAutoConfirmer.sessionArmCount, LaunchUpdateDialogAutoConfirmer.restructureArmCount };
        }
    }

    /** Test seam: the unanimity decision {@link LaunchPortConflict#answerPortConflictDialog} presses on. */
    static boolean reassignAllowedForTest(String detail)
    {
        return LaunchPortReassignment.reassignRequested(detail);
    }

    /**
     * Test seam: records a cancel exactly as the UI-thread press path does, so the resulting
     * contract can be asserted headlessly (no SWT shell required).
     *
     * @param reason one of the {@code CANCEL_REASON_*} constants
     * @param infobaseName the infobase the cancelled dialog was attributed to (may be {@code null})
     */
    static void recordConflictCancelForTest(String reason, String infobaseName)
    {
        LaunchConflictWatches.noteCancel(LaunchConflictPolicy.trimToNull(infobaseName), reason);
    }
}
