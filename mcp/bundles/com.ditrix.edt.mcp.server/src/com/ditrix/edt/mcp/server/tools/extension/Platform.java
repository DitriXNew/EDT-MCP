// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.extension;

import java.util.Collection;

/** Everything the tool asks EDT. Production: {@link EdtPlatform}. */
interface Platform
{
    BaseProjects projects();

    BaseDependencies dependencies();

    /** The id of a live update_database job on any of the projects, or null. */
    String runningUpdateJob(Collection<String> projects);

    /**
     * Reserves the projects against every publication until the gate is released, atomically with the check
     * that nothing publishes for them now (a snapshot is not enough: an update admitted right after it would
     * publish while the base changes). The default only snapshots; production reserves for real.
     */
    default UpdateGate reserveUpdates(Collection<String> projects, String holder)
    {
        String job = runningUpdateJob(projects);
        return job == null ? UpdateGate.held(null) : UpdateGate.refused(job, null, null);
    }

    /**
     * Starts watching everything that can restart the extension, BEFORE the change; null when EDT cannot
     * provide it.
     *
     * @param bases the projects the extension depends on before and after the change: a restart of a base
     *     restarts the extension with it
     */
    Restart prepareRestart(String extension, Collection<String> bases);

    /**
     * Gives a hold on the reservation back once the restart a {@code setParent} job asked for is over, for
     * a job that ended after its call had returned - nobody is waiting for that restart then. Must not block.
     * The default gives it back at once.
     */
    default void releaseAfterRestart(String extension, Collection<String> bases, Runnable release)
    {
        release.run();
    }

    /**
     * Runs {@code setParent(extension, base)} in a bounded job and stops waiting after {@code timeoutMs}.
     * How far the call got is told by {@code call} alone; the method's own return or exception decides
     * nothing.
     *
     * @param call records the manager call itself: entered right before it, returned right after it; when
     *     the wait ends without the manager having been entered, the call is revoked
     * @param ended run exactly once, when the job can change nothing any more: before this method returns
     *     when the job has ended, was revoked or could not be started at all; otherwise later, when EDT
     *     reports the job done
     */
    void setParent(String extension, String base, long timeoutMs, SetParentCall call, Runnable ended);

    boolean isStarted(String extension);

    /**
     * Waits for the derived data of the extension, for at most {@code timeoutMs} whatever EDT does. Called
     * only with time left.
     *
     * @return true when it was computed in time
     */
    boolean awaitDerivedData(String extension, long timeoutMs);
}
