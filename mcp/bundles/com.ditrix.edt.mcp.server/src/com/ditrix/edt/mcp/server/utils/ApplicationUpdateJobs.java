// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

import com.ditrix.edt.mcp.server.utils.BackgroundJobAdmission.ProjectUse;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;

/**
 * Admission and ownership of database updates, shared with launch preflight.
 *
 * <p>A change of an extension's base project and an update are kept apart in two layers. This class owns the
 * jobs: a base change is refused while a live update job is keyed by one of its projects, and an update job is
 * not admitted while a base change reserves one of its projects - both decided under this object's monitor,
 * so neither can slip between the other's check and its record. {@link PublicationAdmission} owns everything
 * else that publishes (the platform update itself, a launch): {@link #reserve} takes its reservation there, and
 * every such path takes its admission there.
 */
public final class ApplicationUpdateJobs
{
    private static ApplicationUpdateJobs shared;
    /** The target whose job the calling thread runs: that job's own launch must not be refused as "updating". */
    private static final ThreadLocal<Target> RUNNING_HERE = new ThreadLocal<>();
    private static final String UPDATE_ACCEPTED = "Accepted the database update. Once started, EDT provides no "
        + "verified clean cancellation; the load is left to finish.";
    private final BackgroundJobs jobs;
    private final PublicationAdmission admission;
    private final Map<Target, Running> running = new HashMap<>();

    /** A registry with an admission of its own: for a test, which must not see another test's reservations. */
    public ApplicationUpdateJobs(BackgroundJobs jobs)
    {
        this(jobs, new PublicationAdmission());
    }

    public ApplicationUpdateJobs(BackgroundJobs jobs, PublicationAdmission admission)
    {
        this.jobs = jobs;
        this.admission = admission;
    }

    public static synchronized ApplicationUpdateJobs shared()
    {
        BackgroundJobs registry = BackgroundJobs.shared();
        if (shared == null || shared.jobs != registry)
        {
            // The job registry is replaced with the MCP server; the admission is not, so a reservation or a
            // publication taken before the restart still counts.
            shared = new ApplicationUpdateJobs(registry, PublicationAdmission.shared());
        }
        return shared;
    }

    public synchronized String runningJobId(String project, String applicationId)
    {
        Target target = new Target(project, applicationId);
        Running job = running.get(target);
        if (job != null && isLive(job))
        {
            return job.id();
        }
        running.remove(target);
        return null;
    }

    /** Whether the calling thread runs the job of this target, which then holds the target itself. */
    public static boolean isRunningOnCurrentThread(String project, String applicationId)
    {
        return new Target(project, applicationId).equals(RUNNING_HERE.get());
    }

    private boolean isLive(Running job)
    {
        JobSnapshot snapshot = jobs.get(job.id());
        return snapshot != null && (snapshot.getStatus() == BackgroundJobs.Status.RUNNING || snapshot.isClaimed());
    }

    /**
     * Returns the id of a live update job that involves any of {@code projects}, or null. A job involves the
     * project it was asked for and every effective project given at its admission (the base project when an
     * extension inherits its applications).
     */
    public synchronized String runningJobIdForAnyProject(Collection<String> projects)
    {
        if (projects == null || projects.isEmpty())
        {
            return null;
        }
        for (Map.Entry<Target, Running> entry : new ArrayList<>(running.entrySet()))
        {
            if (Collections.disjoint(entry.getValue().projects(), projects))
            {
                continue;
            }
            if (isLive(entry.getValue()))
            {
                return entry.getValue().id();
            }
            running.remove(entry.getKey());
        }
        return null;
    }

    /**
     * Atomically reserves {@code projects} for a base change by {@code holder}: until the returned handle is
     * closed no update job is admitted for any of them and nothing else publishes for them. Refused (nothing is
     * held) when a live update job involves one of them, when something is publishing for one of them, or when
     * another holder already reserves one of them.
     *
     * @param projects the projects an update may be keyed by (an extension, its old and new base)
     * @param holder who reserves, named in the refusal an update or a launch gets meanwhile
     */
    public synchronized Reservation reserve(Collection<String> projects, String holder)
    {
        Set<String> wanted = projects == null ? Set.of() : new LinkedHashSet<>(projects);
        String job = runningJobIdForAnyProject(wanted);
        if (job != null)
        {
            return new Reservation(job, null);
        }
        return new Reservation(null, admission.reserve(wanted, holder));
    }

    /** The holder reserving any of {@code projects} for a base change, or null. */
    public synchronized String reservedBy(Collection<String> projects)
    {
        return admission.reservedBy(projects);
    }

    /** Returns the existing job on refusal, a submission blocked by a job that changes a project underneath, or the newly submitted job on admission. */
    public synchronized Submission start(String project, String applicationId, Supplier<String> work)
    {
        return start(project, applicationId, work, List.of(project));
    }

    /**
     * As {@link #start(String, String, Supplier)}, also refused while any of {@code effectiveProjects} (the
     * project the update really publishes from: the base of an extension that inherits its applications) is
     * reserved by a base change. While the job lives, a base change of any of those projects is refused in turn.
     */
    public synchronized Submission start(String project, String applicationId, Supplier<String> work,
        Collection<String> effectiveProjects)
    {
        return start("update_database", UPDATE_ACCEPTED, project, applicationId, work, effectiveProjects); //$NON-NLS-1$
    }

    /**
     * As {@link #start(String, String, Supplier, Collection)} for another tool whose work loads the configuration
     * into the infobase (a launch that updates first): the same admission, named after that tool.
     */
    public synchronized Submission start(String owningTool, String accepted, String project, String applicationId,
        Supplier<String> work, Collection<String> effectiveProjects)
    {
        Set<String> keyed = new LinkedHashSet<>(effectiveProjects == null ? List.of() : effectiveProjects);
        keyed.add(project);
        keyed.remove(null);
        String holder = reservedBy(keyed);
        if (holder != null)
        {
            return new Submission(null, false, holder, null);
        }
        running.values().removeIf(job -> !isLive(job));
        Running existing = running.get(new Target(project, applicationId));
        JobSnapshot previous = existing == null ? null : jobs.get(existing.id());
        if (previous != null)
        {
            return new Submission(previous, false);
        }
        Target target = new Target(project, applicationId);
        BackgroundJobAdmission.Submission submission = new BackgroundJobAdmission(jobs, owningTool, accepted)
            .start(null, ProjectUse.PUBLISH, keyed, null, progress -> {
            if (!progress.tryCommit())
            {
                return null;
            }
            InfobaseAuthDialogSuppressor.markActivityStart();
            RUNNING_HERE.set(target);
            try
            {
                return work.get();
            }
            finally
            {
                RUNNING_HERE.remove();
                InfobaseAuthDialogSuppressor.markActivityEnd();
            }
        });
        JobSnapshot started = submission.job();
        if (!submission.admitted())
        {
            return new Submission(null, false, null, started);
        }
        // The job is recorded with every project it involves: a base change asks by those, not by the key.
        running.put(target, new Running(started.getId(), Set.copyOf(keyed)));
        return new Submission(started, true);
    }

    /**
     * On a refusal with a null {@code job}, {@code reservedBy} names the base change or {@code blockedBy} the job that
     * rewrites or deletes one of the projects ({@link ProjectUse#PUBLISH}).
     */
    public record Submission(JobSnapshot job, boolean admitted, String reservedBy, JobSnapshot blockedBy)
    {
        public Submission(JobSnapshot job, boolean admitted)
        {
            this(job, admitted, null, null);
        }
    }

    /**
     * The outcome of {@link #reserve}: held when {@link #acquired()}, else {@link #runningJobId()},
     * {@link #publishing()} or {@link #heldBy()} says why not. Closing a held reservation releases it, once;
     * closing a refused one does nothing.
     */
    public static final class Reservation implements AutoCloseable
    {
        private final String runningJobId;
        private final PublicationAdmission.Reservation held;

        Reservation(String runningJobId, PublicationAdmission.Reservation held)
        {
            this.runningJobId = runningJobId;
            this.held = held;
        }

        public boolean acquired()
        {
            return runningJobId == null && held != null && held.acquired();
        }

        /** The live update job that prevented the reservation, or null. */
        public String runningJobId()
        {
            return runningJobId;
        }

        /** What is publishing (a platform update, a launch) and so prevented the reservation, or null. */
        public String publishing()
        {
            return held == null ? null : held.publishing();
        }

        /** The other holder that prevented the reservation, or null. */
        public String heldBy()
        {
            return held == null ? null : held.heldBy();
        }

        @Override
        public void close()
        {
            if (held != null)
            {
                held.close();
            }
        }
    }

    /** A live job and every project it involves. */
    private record Running(String id, Set<String> projects) { }

    private record Target(String project, String applicationId) { }
}
