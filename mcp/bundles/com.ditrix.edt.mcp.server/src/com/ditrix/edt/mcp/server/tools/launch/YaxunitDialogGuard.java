/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.launch;

import com.ditrix.edt.mcp.server.utils.LaunchPortConflictMessages;
import com.ditrix.edt.mcp.server.utils.LaunchConflictWatches;

import com.ditrix.edt.mcp.server.utils.DebugServerTargetSupport;
import com.ditrix.edt.mcp.server.utils.ExternalInfobaseChangesPolicy;
import com.ditrix.edt.mcp.server.utils.LaunchLifecycleUtils;
import com.ditrix.edt.mcp.server.utils.LaunchUpdateDialogAutoConfirmer;
import com.ditrix.edt.mcp.server.utils.StandaloneServerPortConflictPolicy;
import com.ditrix.edt.mcp.server.tools.launch.YaxunitRun.RunRequest;

/** Arms conflict handling only while EDT starts a YAXUnit client. */
final class YaxunitDialogGuard
{
    /**
     * The actionable message for a launch window in which this plugin auto-answered a blocking
     * modal that stopped the run — a standalone-server port conflict (the server never started) or
     * a cancelled external-changes dialog — or {@code null} when neither happened (or no window
     * was opened because the caller armed no policy).
     *
     * <p>This is the standalone-server case: {@code prepareForFreshLaunch} defers that
     * application's DB update to EDT's launch delegate, so the launch window is the only place the
     * conflict can appear - and without this the run would only fail later, generically.
     *
     * <p>Pure read: the window is CLOSED by the same {@code finally} that disarms the confirmer, so
     * a launch that throws cannot leave it registered.
     *
     * @param conflicts the window opened around the launch (may be {@code null})
     * @param policy the policy the call ran with (may be {@code null})
     * @return the message, or {@code null}
     */
    private static String declinedConflict(LaunchUpdateDialogAutoConfirmer.ConflictWatch conflicts,
        ExternalInfobaseChangesPolicy policy)
    {
        if (conflicts == null)
        {
            return null;
        }
        // The same launch window is where a standalone-server START fails on a busy port: that
        // modal is auto-cancelled (it would hang the run), and EDT then reports only a bare
        // cancellation. Checked first - it is the earlier cause, and nothing about the caller's
        // data was declined.
        if (conflicts.portConflicted())
        {
            return LaunchPortConflictMessages.portConflictError(conflicts.portConflictDetail(),
                conflicts.portConflictReason());
        }
        // The external-changes branch is consulted ONLY when this call armed that matcher: the
        // window is now opened for the port matcher as well, and an unattributed cancel from a
        // concurrent operation must not be reported as this run's declined update.
        if (policy == null || !conflicts.cancelled())
        {
            return null;
        }
        return ExternalInfobaseChangesPolicy.declinedUpdateError(policy, conflicts.reason());
    }

    /** Closes a conflict window when one was opened; never throws. */
    private static void closeQuietly(LaunchUpdateDialogAutoConfirmer.ConflictWatch conflicts)
    {
        if (conflicts != null)
        {
            conflicts.close();
        }
    }

    private final boolean[] armFlags;
    private final String launchInfobase;
    private final String launchServer;
    private final ExternalInfobaseChangesPolicy launchPolicy;
    private final StandaloneServerPortConflictPolicy launchPortPolicy;
    private final LaunchUpdateDialogAutoConfirmer.ConflictWatch conflicts;
    private final boolean autoConfirmerArmed;

    YaxunitDialogGuard(RunRequest req, String applicationId, boolean[] armFlags, LaunchLifecycleUtils.AttributionNames names)
    {
        this.armFlags = armFlags;
        launchInfobase = names.infobaseName();
        launchServer = names.serverName();
        // Armed even without a resolved name: the confirmer degrades such an arm to 'cancel', so
        // the modal is answered (no hang) but nothing is written on an unattributable dialog.
        launchPolicy = armFlags[0] ? req.externalChanges : null;
        // The port matcher is armed only for a STANDALONE-SERVER target: a file or client-server
        // application cannot raise that modal, and an arm held for the whole run would claim a
        // dialog belonging to a concurrent (or manual) server start.
        launchPortPolicy =
            DebugServerTargetSupport.isServerApplicationId(applicationId)
                ? req.portConflict : null;
        // For a STANDALONE-SERVER application this window is where the DB update actually
        // happens, so a conflict cancelled here must be reported with its cause - otherwise the run
        // just fails later with a generic "no junit.xml" and the caller never learns which knob
        // would have let it through.
        // Opened whenever EITHER matcher is armed. Gating it on launchPolicy alone lost the
        // port-conflict reason exactly when updateBeforeLaunch=false: the matcher is armed (it must
        // be, or the run hangs), the conflict is refused, and the run then failed with a generic
        // "no report" instead of the busy ports.
        // The window is told WHY the names may be null: an unresolved name degrades the policy to
        // 'cancel', and the advice for "this application names no infobase" is the opposite of
        // the advice for "the lookup expired".
        conflicts =
            launchPolicy == null && launchPortPolicy == null
                ? null
                : LaunchConflictWatches.beginConflictWatch(launchInfobase,
                    launchServer, names.inconclusive());
        autoConfirmerArmed = LaunchUpdateDialogAutoConfirmer.arm(armFlags[0], armFlags[1],
            armFlags[0], launchPolicy, launchInfobase, launchPortPolicy, launchServer);
    }

    String declined()
    {
        return declinedConflict(conflicts, launchPolicy);
    }

    void close()
    {
        if (autoConfirmerArmed)
        {
            LaunchUpdateDialogAutoConfirmer.disarm(armFlags[0], armFlags[1], armFlags[0],
                launchPolicy, launchInfobase, launchPortPolicy, launchServer);
        }
        // Closed HERE, not after the check below: a launch() that throws must not leave the
        // window registered in the confirmer for the rest of the session.
        closeQuietly(conflicts);
    }
}
