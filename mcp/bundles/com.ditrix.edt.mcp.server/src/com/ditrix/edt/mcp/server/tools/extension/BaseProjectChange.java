// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.extension;

import static com.ditrix.edt.mcp.server.tools.extension.BaseProjectChecks.check;
import static com.ditrix.edt.mcp.server.tools.extension.BaseProjectPreview.previewAnswer;
import static com.ditrix.edt.mcp.server.tools.extension.BaseProjectPreview.unchangedAnswer;
import static com.ditrix.edt.mcp.server.tools.extension.BaseProjectWrite.apply;
import static com.ditrix.edt.mcp.server.tools.impl.SetExtensionBaseProjectTool.NAME;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.MutationMarkers;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.extension.BaseProjectChecks.Checked;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;

/**
 * Changes the base configuration project of an existing extension, as EDT's project editor does: one
 * {@code IDependentProjectManager.setParent} call. EDT rewrites {@code DT-INF/PROJECT.PMF} and restarts the
 * extension; adopted objects, their UUIDs and the applications stay as they are.
 *
 * <p>Two phases: a bare call previews (nothing changes), {@code confirm=true} applies. The change is reversible
 * by the same call with the old base, and EDT rewrites no extension file, so there is no destructive consent
 * gate. A confirmed call runs as a background job ({@link BaseProjectJobs}). The core ({@link #run}) works
 * against the {@link Platform} seam so every refusal and outcome is unit tested without EDT.
 *
 * <p><b>The change and a publication never overlap.</b> A confirmed call reserves the extension, its old base
 * and its new base ({@link UpdateGate}) atomically with the check that nothing publishes for them, and while
 * it holds them nothing is admitted to publish: no {@code update_database} job, no platform update, no launch.
 * The reservation is held through {@code setParent}, a compensating {@code setParent} and the wait for the
 * restart, and beyond the call for as long as a {@code setParent} job it started has not ended - a job that
 * timed out, was interrupted or has not run yet can still change the base, so it keeps its hold until EDT
 * reports it done. There is deliberately no time cap on that: releasing early would let a publication meet a
 * late change, the very thing the reservation exists to prevent, while holding on only refuses publications
 * and base changes of these projects until the job ends (restarting EDT ends a job that never does). A job that
 * ends after its call has returned hands its hold to a background wait for the restart it asked for, so the
 * projects are not given back between the two either.
 *
 * <p><b>Who gives the reservation back.</b> The call itself, when it ends with nothing ahead: the manager was
 * never entered, or the restart was seen over. In every other case a hold outlives the call, and each hold is
 * given back exactly once: by the {@code setParent} job that has not ended (no time cap, see above), and after
 * it - or at once, when a call that changed something ends with a restart still ahead, whatever it answers:
 * success, a failed restart, a compensation, an exception - by the background wait
 * ({@link RestartJobs#releaseAfterRestart}), which is bounded by one more restart budget counted from the hand-over,
 * whether or not EDT ever runs its job. Not covered: a restart that outlasts the call's budget and that one.
 *
 * <p><b>When the restart counts as over</b> ({@code settle}): nothing is about to restart the extension - no
 * request in EDT's restart queue, no restart job, of the extension or of a base that takes it along
 * ({@link com.ditrix.edt.mcp.server.utils.ProjectRestartBarrier}) - for a quiet period, its context is started and its derived data is computed,
 * and all of that was seen without the context stopping or starting in between. Every wait runs under one
 * absolute deadline; none is entered with no time left.
 *
 * <p><b>How a failure is labelled</b> follows from what is known about EDT's own {@code setParent}
 * ({@link SetParentCall}), and from nothing else - not from where an exception was caught, not from how the wait
 * for the job ended. The job records that it is about to call the manager and that the manager returned, right
 * around that one call; a caller that stops waiting revokes a call that has not entered the manager, so that it
 * never will. Hence three cases:
 * <ul>
 * <li>the manager was not entered (the job could not be scheduled, was cancelled or revoked before it got there,
 * or failed while resolving the projects) - a plain error, nothing was changed;</li>
 * <li>entered, not returned - {@code mutationOutcomeUnknown}, the change may still apply;</li>
 * <li>returned - never unknown again: success, or {@code mutationCommitted}; a plain error only when it raised
 * AND the manifest and the runtime base were both read back, and both equal what they were. A reading that
 * failed proves nothing ({@link BaseReading}): it is not "no base".</li>
 * </ul>
 */
public final class BaseProjectChange
{
    private BaseProjectChange() { }

    /** Budget of the restart that follows, shared by every wait of one call (as {@code clean_project}). */
    static final long RESTART_BUDGET_MS = 3L * 60 * 1000;

    /** Discovery suffix of a missing or unknown base project name. */
    public static final String BASE_DISCOVERY_HINT = ". Use list_projects to see the available configuration projects."; //$NON-NLS-1$

    private static final String NOTHING_CHANGED = " Nothing was changed."; //$NON-NLS-1$

    /**
     * The extensions a confirmed call is working on. Adding the name is the whole admission: atomic, one answer
     * per name, nothing to wait on. The name is removed when the call ends, so the set is bounded by the calls
     * in flight whatever names are passed (a name is not checked against the workspace before it is added).
     * After the call the reservation, which always includes the extension, refuses a second change for as
     * long as the first one can still run.
     */
    private static final Set<String> IN_FLIGHT = ConcurrentHashMap.newKeySet();

    /** One call. */
    record Request(String projectName, String baseProjectName, boolean confirm, long restartBudgetMs)
    {
    }

    static String run(Request request, Platform platform)
    {
        return run(request, platform, () -> true);
    }

    /**
     * One whole call.
     *
     * @param commit asked right before EDT is asked for the change; {@code false} changes nothing
     * @return the answer, or {@code null} when {@code commit} declined
     */
    static String run(Request request, Platform platform, BooleanSupplier commit)
    {
        boolean entered = false;
        AtomicBoolean committed = new AtomicBoolean();
        try
        {
            String services = platform.projects().servicesRefusal();
            if (services != null)
            {
                return refuse(services);
            }
            if (request.confirm())
            {
                if (!IN_FLIGHT.add(request.projectName()))
                {
                    return refuse("Another " + NAME + " call is changing '" + request.projectName() //$NON-NLS-1$ //$NON-NLS-2$
                        + "'; retry after it ends."); //$NON-NLS-1$
                }
                entered = true;
            }
            Checked checked = check(request, platform);
            String answer = answerWithoutChange(request, platform, checked);
            return answer != null ? answer : apply(request, checked.state(), platform, () -> {
                committed.set(commit.getAsBoolean());
                return committed.get();
            });
        }
        catch (RuntimeException e)
        {
            // EDT may have been asked already: whatever escaped its own labelling leaves the outcome unknown.
            String answer = failed(request, e);
            return committed.get() ? MutationMarkers.markErrorWithUnknownMutationOutcome(answer) : answer;
        }
        finally
        {
            if (entered)
            {
                IN_FLIGHT.remove(request.projectName());
            }
        }
    }

    /**
     * What a call answers when it has nothing to change - a refusal, "unchanged" or the preview - or {@code null}
     * when the change is to be applied. Changes nothing.
     */
    static String answerWithoutChange(Request request, Platform platform)
    {
        try
        {
            String services = platform.projects().servicesRefusal();
            return services != null ? refuse(services) : answerWithoutChange(request, platform, check(request, platform));
        }
        catch (RuntimeException e)
        {
            return failed(request, e);
        }
    }

    private static String answerWithoutChange(Request request, Platform platform, Checked checked)
    {
        if (checked.refusal() != null)
        {
            return checked.refusal();
        }
        if (checked.state().unchanged())
        {
            return unchangedAnswer(request, checked.state(), platform);
        }
        return request.confirm() ? null : previewAnswer(request, checked.state(), platform);
    }

    private static String failed(Request request, RuntimeException e)
    {
        Log.error("Error in " + NAME, e); //$NON-NLS-1$
        return ToolResult.error("Could not change the base project of '" + request.projectName() + "': " //$NON-NLS-1$ //$NON-NLS-2$
            + PlatformFailures.describe(e)).toJson();
    }

    /** How many extensions have a confirmed call in flight; for tests of the registry's bound. */
    static int inFlightCount()
    {
        return IN_FLIGHT.size();
    }

    static String refuse(String message)
    {
        return ToolResult.error(message.endsWith(NOTHING_CHANGED.trim()) ? message : message + NOTHING_CHANGED)
            .toJson();
    }
}
