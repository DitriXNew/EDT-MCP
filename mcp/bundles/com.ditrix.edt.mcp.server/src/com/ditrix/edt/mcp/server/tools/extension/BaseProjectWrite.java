// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.extension;

import static com.ditrix.edt.mcp.server.tools.extension.BaseProjectChange.refuse;
import static com.ditrix.edt.mcp.server.tools.extension.BaseProjectChecks.baseMovedRefusal;
import static com.ditrix.edt.mcp.server.tools.extension.BaseProjectChecks.gateRefusal;
import static com.ditrix.edt.mcp.server.tools.extension.BaseProjectChecks.involvedProjects;
import static com.ditrix.edt.mcp.server.tools.extension.BaseRecovery.compensate;
import static com.ditrix.edt.mcp.server.tools.extension.ChangedBaseReport.afterChange;
import static com.ditrix.edt.mcp.server.tools.extension.ParentChange.callSetParent;
import static com.ditrix.edt.mcp.server.tools.extension.ParentChange.whyNotEntered;
import static com.ditrix.edt.mcp.server.tools.extension.RestartChecks.keepUntilRestartIsOver;
import static com.ditrix.edt.mcp.server.tools.impl.SetExtensionBaseProjectTool.NAME;

import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.extension.BaseProjectChange.Request;
import com.ditrix.edt.mcp.server.tools.extension.BaseProjectChecks.State;
import com.ditrix.edt.mcp.server.tools.extension.RestartChecks.Custody;
import com.ditrix.edt.mcp.server.tools.extension.RestartChecks.RestartWait;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;

final class BaseProjectWrite
{
    private BaseProjectWrite() { }

    /**
     * Applies the change; {@code commit} is asked right before EDT is.
     *
     * @return the answer, or {@code null} when {@code commit} declined: nothing was changed
     */
    static String apply(Request request, State state, Platform platform, BooleanSupplier commit)
    {
        String extension = request.projectName();
        String base = request.baseProjectName();
        String previous = state.previousBase();
        AppsView before = platform.dependencies().applications(extension, true);
        long deadline = System.nanoTime() + request.restartBudgetMs() * 1_000_000L;
        SetParentCall call = new SetParentCall();
        Set<String> bases = involvedProjects(extension, base, previous);
        bases.remove(extension);
        try (Restart restart = platform.prepareRestart(extension, bases))
        {
            if (restart == null)
            {
                return refuse("EDT project services are unavailable; retry once EDT has started."); //$NON-NLS-1$
            }
            // The reservation spans the check that nothing publishes, setParent, a compensation and the wait for
            // the restart: a publication admitted in between would run while the base changes.
            try (UpdateGate gate = platform.reserveUpdates(involvedProjects(extension, base, previous),
                NAME + " for '" + extension + "'")) //$NON-NLS-1$ //$NON-NLS-2$
            {
                RestartWait wait = new RestartWait(restart, deadline, bases, gate,
                    new AtomicReference<>(Custody.WITH_THE_CALL));
                return changeUnderGate(request, state, platform, before, call, wait, commit);
            }
        }
        catch (RuntimeException e)
        {
            return failure(call, extension, base, e);
        }
    }

    private static String changeUnderGate(Request request, State state, Platform platform, AppsView before,
        SetParentCall call, RestartWait wait, BooleanSupplier commit)
    {
        String extension = request.projectName();
        String base = request.baseProjectName();
        UpdateGate gate = wait.gate();
        String refusal = gateRefusal(gate, extension);
        if (refusal == null)
        {
            refusal = baseMovedRefusal(state, extension, platform);
        }
        if (refusal != null)
        {
            return refuse(refusal);
        }
        byte[] manifestBefore = platform.projects().manifestBytes(extension);
        if (!commit.getAsBoolean())
        {
            return null;
        }
        try
        {
            switch (callSetParent(platform, extension, base, wait.bases(), gate, call))
            {
            case NOT_ENTERED:
                return ToolResult.error("EDT did not start changing the base project of '" + extension //$NON-NLS-1$
                    + "': " + whyNotEntered(call) + ". Nothing was changed; retry.").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
            case RUNNING:
                wait.leftWithTheJob();
                return unknownOutcome(extension, "EDT has not finished changing the base project of '" //$NON-NLS-1$
                    + extension + "' (" + call.waitOutcome() + ")"); //$NON-NLS-1$ //$NON-NLS-2$
            case FAILED:
                return compensate(call, extension, base, state, platform, wait);
            case DONE:
            default:
                return afterChange(request, state, before, wait, platform, manifestBefore);
            }
        }
        finally
        {
            // Driven by what is known, not by how the call ends: whatever is leaving here - an answer, an
            // exception or an Error (EDT's manager can raise a LinkageError after it queued the restart)
            // - a manager call that has ended and a restart nobody has answered for yet mean that EDT
            // was asked for the change and this call will not wait for the restart any more. The projects
            // are then given back only when that restart is over.
            if (call.hasReturned() && wait.undecided())
            {
                keepUntilRestartIsOver(platform, extension, wait);
            }
        }
    }

    private static String failure(SetParentCall call, String extension, String base, RuntimeException e)
    {
        Log.error("Error in " + NAME, e); //$NON-NLS-1$
        String reason = PlatformFailures.describe(e);
        // Labelled by what is known about the call, not by where the exception came from. Revoking first
        // makes "not entered" final: a job that is still queued can no longer call the manager.
        if (call.revoke())
        {
            return refuse("Could not start the base project change of '" + extension + "': " + reason + "."); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        if (!call.hasReturned())
        {
            return unknownOutcome(extension, "The base project change of '" + extension //$NON-NLS-1$
                + "' failed unexpectedly while EDT was applying it: " + reason); //$NON-NLS-1$
        }
        if (call.failed())
        {
            return ToolResult.errorAfterMutation("EDT failed while changing the base project of '" + extension //$NON-NLS-1$
                + "' to '" + base + "' (" + call.failure() + "), and reading the result back or restoring " //$NON-NLS-1$ //$NON-NLS-2$
                + "the old base failed unexpectedly: " + reason + ". Treat the base project as changed: check " //$NON-NLS-1$ //$NON-NLS-2$
                + "list_projects and DT-INF/PROJECT.PMF of '" + extension + "' before calling again.").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return ToolResult.errorAfterMutation("The base project of '" + extension + "' was changed to '" //$NON-NLS-1$ //$NON-NLS-2$
            + base + "', but a later step failed unexpectedly: " + reason //$NON-NLS-1$
            + ". Check list_projects and get_project_errors for '" + extension //$NON-NLS-1$
            + "'; do not call " + NAME + " again until it is ready.").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static String unknownOutcome(String extension, String what)
    {
        return ToolResult.errorWithUnknownMutationOutcome(what + ". The change may still apply. Until EDT ends " //$NON-NLS-1$
            + "it, update_database, launches and other base changes of these projects are refused. Check " //$NON-NLS-1$
            + "list_projects and DT-INF/PROJECT.PMF of '" + extension + "' before calling again.").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
    }
}
