// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.extension;

import static com.ditrix.edt.mcp.server.tools.extension.BaseProjectChange.refuse;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import com.ditrix.edt.mcp.server.tools.extension.BaseProjectChange.Request;

final class BaseProjectChecks
{
    private BaseProjectChecks() { }

    /** The state both phases decide on. */
    record State(String runtimeBase, String declaredBase, boolean unchanged, List<String> warnings)
    {
        /** The base the extension has now: what EDT resolves, else what the manifest declares. */
        String previousBase()
        {
            return runtimeBase != null ? runtimeBase : declaredBase;
        }
    }

    /** Either a refusal (error JSON) or the state. */
    record Checked(String refusal, State state)
    {
    }

    /** Refusals R2-R10: everything that can be decided before a change. */
    static Checked check(Request request, Platform platform)
    {
        String extension = request.projectName();
        String base = request.baseProjectName();
        String refusal = platform.projects().extensionRefusal(extension);
        if (refusal == null)
        {
            refusal = platform.projects().baseRefusal(base);
        }
        if (refusal != null)
        {
            return new Checked(refuse(refusal), null);
        }
        BaseReading runtimeRead = platform.projects().runtimeBase(extension);
        BaseReading declaredRead = platform.projects().declaredBase(extension);
        if (!runtimeRead.known() || !declaredRead.known())
        {
            // Nothing is decided on a base that was not read: the snapshot a failure is later compared with
            // has to be what the project really had, and a failed reading is not "no base".
            return new Checked(refuse(unreadBaseRefusal(extension, declaredRead, runtimeRead)), null);
        }
        return compare(extension, base, platform, runtimeRead.name(), declaredRead.name());
    }

    static Checked compare(String extension, String base, Platform platform,
        String runtime, String declared)
    {
        boolean runtimeIsNew = base.equals(runtime);
        boolean declaredIsNew = base.equals(declared);
        if (runtimeIsNew && declaredIsNew)
        {
            return new Checked(null, new State(runtime, declared, true, List.of()));
        }
        if (diverged(runtime, declared, declaredIsNew, runtimeIsNew))
        {
            return new Checked(refuse("EDT has not applied the base named in DT-INF/PROJECT.PMF ('" //$NON-NLS-1$
                + (declared == null ? "none" : declared) + "'; EDT resolves '" //$NON-NLS-1$ //$NON-NLS-2$
                + (runtime == null ? "none" : runtime) + "'). Wait for list_projects to show '" + extension //$NON-NLS-1$ //$NON-NLS-2$
                + "' ready, or run clean_project on it."), null); //$NON-NLS-1$
        }
        return readiness(extension, base, platform, runtime, declared);
    }

    private static boolean diverged(String runtime, String declared, boolean declaredIsNew, boolean runtimeIsNew)
    {
        return (runtime != null && !runtime.equals(declared)) || (declaredIsNew && !runtimeIsNew);
    }

    static Checked readiness(String extension, String base, Platform platform, String runtime, String declared)
    {
        List<String> warnings = new ArrayList<>();
        if (runtime == null && declared != null)
        {
            warnings.add("The current base project '" + declared + "' (from DT-INF/PROJECT.PMF) is not available in " //$NON-NLS-1$ //$NON-NLS-2$
                + "EDT (missing, closed or not loaded), so the extension was working without a base."); //$NON-NLS-1$
        }
        String refusal = platform.projects().notReadyRefusal(extension, base);
        if (refusal == null)
        {
            String previous = runtime != null ? runtime : declared;
            String job = platform.runningUpdateJob(involvedProjects(extension, base, previous));
            if (job != null)
            {
                refusal = runningJobRefusal(job, extension);
            }
        }
        if (refusal == null)
        {
            refusal = platform.projects().unsavedRefusal(extension);
        }
        if (refusal != null)
        {
            return new Checked(refuse(refusal), null);
        }
        return new Checked(null, new State(runtime, declared, false, warnings));
    }

    private static String unreadBaseRefusal(String extension, BaseReading declared, BaseReading runtime)
    {
        return "The current base project of '" + extension + "' could not be read: DT-INF/PROJECT.PMF declares " //$NON-NLS-1$ //$NON-NLS-2$
            + declared.quoted() + ", EDT resolves " + runtime.quoted() + ". Retry when list_projects shows '" //$NON-NLS-1$ //$NON-NLS-2$
            + extension + "' ready."; //$NON-NLS-1$
    }

    /** A reading for a message: {@code 'Name'}, {@code 'none'}, or that it could not be read and why. */
    private static String runningJobRefusal(String job, String extension)
    {
        return "update_database job '" + job + "' is running for '" + extension + "' or its base " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + "project; a base change restarts the extension under it. Wait for it (get_job_status) and retry."; //$NON-NLS-1$
    }

    /** The projects an update_database call may be keyed by: the extension, the new base and the old base. */
    static Set<String> involvedProjects(String extension, String base, String previous)
    {
        Set<String> involved = new LinkedHashSet<>();
        involved.add(extension);
        involved.add(base);
        if (previous != null)
        {
            involved.add(previous);
        }
        return involved;
    }

    /** Why the reservation was not given, or null when the gate is held. */
    static String gateRefusal(UpdateGate gate, String extension)
    {
        if (gate.runningJob() != null)
        {
            return runningJobRefusal(gate.runningJob(), extension);
        }
        if (gate.publishing() != null)
        {
            return "EDT is publishing for '" + extension + "' or its base project (" + gate.publishing() //$NON-NLS-1$ //$NON-NLS-2$
                + "); a base change restarts the extension under it. Retry after it ends."; //$NON-NLS-1$
        }
        if (gate.heldBy() != null)
        {
            return "Another base change (" + gate.heldBy() + ") is in progress for '" + extension //$NON-NLS-1$ //$NON-NLS-2$
                + "' or its base project; retry after it ends. A change that timed out keeps the projects " //$NON-NLS-1$
                + "until EDT ends it; restart EDT if it never does."; //$NON-NLS-1$
        }
        return null;
    }

    /**
     * The checks read the current base before the reservation, and the reservation was taken for that base. An
     * earlier change of the same extension that timed out can have ended in between and moved it. Under the
     * reservation no other change can run, so one more reading settles it: refused when the base is no longer
     * what the checks saw, because the reservation would then not cover the base the extension really has.
     */
    static String baseMovedRefusal(State state, String extension, Platform platform)
    {
        BaseReading runtimeNow = platform.projects().runtimeBase(extension);
        BaseReading declaredNow = platform.projects().declaredBase(extension);
        if (runtimeNow.is(state.runtimeBase()) && declaredNow.is(state.declaredBase()))
        {
            return null;
        }
        if (!runtimeNow.known() || !declaredNow.known())
        {
            return unreadBaseRefusal(extension, declaredNow, runtimeNow);
        }
        return "The base project of '" + extension + "' changed while this call was being prepared: " //$NON-NLS-1$ //$NON-NLS-2$
            + "DT-INF/PROJECT.PMF declares " + declaredNow.quoted() + ", EDT resolves " + runtimeNow.quoted() //$NON-NLS-1$ //$NON-NLS-2$
            + ". Preview again, then retry."; //$NON-NLS-1$
    }
}
