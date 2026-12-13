// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.extension;

import static com.ditrix.edt.mcp.server.tools.extension.ParentChange.callSetParent;
import static com.ditrix.edt.mcp.server.tools.extension.ParentChange.whyNotEntered;
import static com.ditrix.edt.mcp.server.tools.extension.RestartChecks.keepUnlessOver;
import static com.ditrix.edt.mcp.server.tools.extension.RestartChecks.keepUntilRestartIsOver;
import static com.ditrix.edt.mcp.server.tools.extension.RestartChecks.settle;
import static com.ditrix.edt.mcp.server.tools.impl.SetExtensionBaseProjectTool.NAME;

import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.extension.BaseProjectChecks.State;
import com.ditrix.edt.mcp.server.tools.extension.RestartChecks.RestartWait;
import com.ditrix.edt.mcp.server.tools.extension.RestartChecks.Settled;

final class BaseRecovery
{
    private BaseRecovery() { }

    /**
     * The manager raised: a plain error when the manifest and the runtime base were both read back and both are
     * what they were; otherwise the old base is restored and every answer is a committed one.
     *
     * <p>A committed answer is given only after the restart the two calls may have asked for is over (or the
     * restart budget is spent): the reservation ends with this call, and a publication admitted in the two
     * seconds before EDT starts that restart would run under it. The one exception is a restoring call whose
     * manager has not returned - its job keeps the reservation, and gives it back after its own restart.
     */
    static String compensate(SetParentCall call, String extension, String base, State state,
        Platform platform, RestartWait wait)
    {
        BaseReading runtimeNow = platform.projects().runtimeBase(extension);
        BaseReading declaredNow = platform.projects().declaredBase(extension);
        // A reading that failed is not "none": it cannot show that the base is what it was.
        if (runtimeNow.is(state.runtimeBase()) && declaredNow.is(state.declaredBase()))
        {
            if (wait.restart().restartPending())
            {
                // The manager was entered: a restart seen ahead now is waited out before a publication is let in.
                keepUntilRestartIsOver(platform, extension, wait);
            }
            else
            {
                wait.nothingAhead();
            }
            return ToolResult.error("EDT could not change the base project of '" + extension + "' to '" + base //$NON-NLS-1$ //$NON-NLS-2$
                + "': " + call.failure() + ". The base project is unchanged.").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
        }
        String old = state.previousBase();
        String failed = "EDT failed while changing the base project of '" + extension + "' to '" + base + "' (" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + call.failure() + ")"; //$NON-NLS-1$
        String left = runtimeNow.known() && declaredNow.known() ? " and left it half-changed" //$NON-NLS-1$
            : " and what it left could not be read back"; //$NON-NLS-1$
        String advice = " Close and reopen '" + extension + "' in EDT, then check DT-INF/PROJECT.PMF."; //$NON-NLS-1$ //$NON-NLS-2$
        if (old == null || platform.projects().baseRefusal(old) != null)
        {
            return committedAfterRestart(failed + left + ": DT-INF/PROJECT.PMF declares " //$NON-NLS-1$
                + declaredNow.quoted() + ", EDT resolves " + runtimeNow.quoted() //$NON-NLS-1$
                + "; the old base is not available to restore." + advice, extension, platform, wait); //$NON-NLS-1$
        }
        return restore(extension, platform, wait, old, failed, left, advice);
    }

    private static String restore(String extension, Platform platform, RestartWait wait, String old,
        String failed, String left, String advice)
    {
        SetParentCall back = new SetParentCall();
        switch (callSetParent(platform, extension, old, wait.bases(), wait.gate(), back))
        {
        case DONE:
            // A returned call is not proof: it can be a no-op on one representation. Read both back.
            BaseReading runtimeBack = platform.projects().runtimeBase(extension);
            BaseReading declaredBack = platform.projects().declaredBase(extension);
            if (!runtimeBack.is(old) || !declaredBack.is(old))
            {
                return committedAfterRestart(failed + " and restoring '" + old //$NON-NLS-1$
                    + "' could not be verified: DT-INF/PROJECT.PMF declares " + declaredBack.quoted() //$NON-NLS-1$
                    + ", EDT resolves " + runtimeBack.quoted() + "." + advice, extension, platform, wait); //$NON-NLS-1$ //$NON-NLS-2$
            }
            return committedAfterRestart(failed + "; the base was restored to '" + old //$NON-NLS-1$
                + "'. Check '" + extension + "' with list_projects and get_project_errors.", extension, //$NON-NLS-1$ //$NON-NLS-2$
                platform, wait);
        case FAILED:
            return committedAfterRestart(failed + " and restoring '" + old + "' failed as well (" //$NON-NLS-1$ //$NON-NLS-2$
                + back.failure() + ")." + advice, extension, platform, wait); //$NON-NLS-1$
        case NOT_ENTERED:
            return committedAfterRestart(failed + left + "; restoring '" + old //$NON-NLS-1$
                + "' did not start (" + whyNotEntered(back) + ")." + advice, extension, platform, wait); //$NON-NLS-1$ //$NON-NLS-2$
        case RUNNING:
        default:
            // The restoring job keeps its hold on the reservation until it ends, like the change itself would.
            wait.leftWithTheJob();
            return ToolResult.errorAfterMutation(failed + left + "; restoring '" + old //$NON-NLS-1$
                + "' has not ended (" + back.waitOutcome() + ") and may still apply. Do not call " //$NON-NLS-1$
                + NAME + " again until list_projects shows '" + extension + "' ready; then check " //$NON-NLS-1$ //$NON-NLS-2$
                + "DT-INF/PROJECT.PMF.").toJson(); //$NON-NLS-1$
        }
    }

    /**
     * A committed answer of the compensation, given once nothing is about to restart the extension any more and
     * its context is started - under the reservation, within what is left of the restart budget.
     */
    private static String committedAfterRestart(String message, String extension, Platform platform,
        RestartWait wait)
    {
        Settled settled = settle(wait.restart(), extension, wait.deadline(), platform, false, true);
        // A restart still ahead - out of time, or one more request behind a restart that failed - keeps the
        // projects until it is over, whatever is answered.
        keepUnlessOver(settled, platform, extension, wait);
        String restart;
        if (wait.restart().hasFailed())
        {
            restart = " EDT's restart of the project failed as well (" + wait.restart().failure() //$NON-NLS-1$
                + "); run clean_project on '" + extension + "'."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        else if (settled.quiet() && settled.started())
        {
            restart = ""; //$NON-NLS-1$
        }
        else
        {
            restart = " EDT is still restarting '" + extension + "': wait until list_projects shows it ready."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        return ToolResult.errorAfterMutation(message + restart).toJson();
    }
}
