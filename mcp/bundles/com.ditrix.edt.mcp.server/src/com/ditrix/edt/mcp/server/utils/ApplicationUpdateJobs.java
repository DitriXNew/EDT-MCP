// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;

/** Admission and ownership of database updates, shared with launch preflight. */
public final class ApplicationUpdateJobs
{
    private static ApplicationUpdateJobs shared;
    private final BackgroundJobs jobs;
    private final Map<Target, String> running = new HashMap<>();
    /** Projects whose update admission is held by a base change: project name to the holder's name. */
    private final Map<String, String> reserved = new HashMap<>();

    public ApplicationUpdateJobs(BackgroundJobs jobs)
    {
        this.jobs = jobs;
    }

    public static synchronized ApplicationUpdateJobs shared()
    {
        BackgroundJobs registry = BackgroundJobs.shared();
        if (shared == null || shared.jobs != registry)
        {
            shared = new ApplicationUpdateJobs(registry);
        }
        return shared;
    }

    public synchronized String runningJobId(String project, String applicationId)
    {
        Target target = new Target(project, applicationId);
        String id = running.get(target);
        JobSnapshot snapshot = id == null ? null : jobs.get(id);
        if (snapshot != null && (snapshot.getStatus() == BackgroundJobs.Status.RUNNING
            || snapshot.isClaimed()))
        {
            return id;
        }
        running.remove(target);
        return null;
    }

    /**
     * Returns the id of a live update job whose effective project is any of {@code projects}, or null.
     * Jobs are keyed by the effective project (the base project when an extension inherits its applications).
     */
    public synchronized String runningJobIdForAnyProject(Collection<String> projects)
    {
        if (projects == null || projects.isEmpty())
        {
            return null;
        }
        for (Map.Entry<Target, String> entry : new java.util.ArrayList<>(running.entrySet()))
        {
            if (!projects.contains(entry.getKey().project()))
            {
                continue;
            }
            JobSnapshot snapshot = jobs.get(entry.getValue());
            if (snapshot != null && (snapshot.getStatus() == BackgroundJobs.Status.RUNNING || snapshot.isClaimed()))
            {
                return entry.getValue();
            }
            running.remove(entry.getKey());
        }
        return null;
    }

    /**
     * Atomically reserves the update admission of {@code projects} for {@code holder}: no update job is admitted
     * for any of them until the returned handle is closed. Refused (no reservation made) when a live update job
     * runs for one of them, or another holder already reserves one of them.
     *
     * @param projects the effective projects an update may be keyed by (an extension, its old and new base)
     * @param holder who reserves, named in the refusal an update_database call gets meanwhile
     */
    public synchronized Reservation reserve(Collection<String> projects, String holder)
    {
        Set<String> wanted = projects == null ? Set.of() : new LinkedHashSet<>(projects);
        String job = runningJobIdForAnyProject(wanted);
        if (job != null)
        {
            return new Reservation(this, Set.of(), holder, job, null);
        }
        for (String project : wanted)
        {
            String other = reserved.get(project);
            if (other != null)
            {
                return new Reservation(this, Set.of(), holder, null, other);
            }
        }
        for (String project : wanted)
        {
            reserved.put(project, holder);
        }
        return new Reservation(this, wanted, holder, null, null);
    }

    private synchronized void release(Set<String> projects, String holder)
    {
        for (String project : projects)
        {
            reserved.remove(project, holder);
        }
    }

    /** The holder reserving the admission for any of {@code projects}, or null. */
    public synchronized String reservedBy(Collection<String> projects)
    {
        if (projects != null)
        {
            for (String project : projects)
            {
                String holder = reserved.get(project);
                if (holder != null)
                {
                    return holder;
                }
            }
        }
        return null;
    }

    /** Returns the existing job on refusal, or the newly submitted job on admission. */
    public synchronized Submission start(String project, String applicationId, Supplier<String> work)
    {
        return start(project, applicationId, work, List.of(project));
    }

    /**
     * As {@link #start(String, String, Supplier)}, also refused while any of {@code effectiveProjects} (the
     * project the update really publishes from: the base of an extension that inherits its applications) is
     * reserved by a base change.
     */
    public synchronized Submission start(String project, String applicationId, Supplier<String> work,
        Collection<String> effectiveProjects)
    {
        List<String> keyed = new ArrayList<>(effectiveProjects == null ? List.of() : effectiveProjects);
        keyed.add(project);
        String holder = reservedBy(keyed);
        if (holder != null)
        {
            return new Submission(null, false, holder);
        }
        running.entrySet().removeIf(entry -> {
            JobSnapshot job = jobs.get(entry.getValue());
            return job == null || (job.getStatus() != BackgroundJobs.Status.RUNNING && !job.isClaimed());
        });
        String existing = running.get(new Target(project, applicationId));
        JobSnapshot previous = existing == null ? null : jobs.get(existing);
        if (previous != null)
        {
            return new Submission(previous, false);
        }
        JobSnapshot started = jobs.start("update_database", Long.MAX_VALUE,
            "Accepted the database update. Once started, EDT provides no verified clean cancellation; "
                + "the load is left to finish.", progress -> {
                    if (!progress.tryCommit())
                    {
                        return null;
                    }
                    InfobaseAuthDialogSuppressor.markActivityStart();
                    try
                    {
                        return work.get();
                    }
                    finally
                    {
                        InfobaseAuthDialogSuppressor.markActivityEnd();
                    }
                });
        running.put(new Target(project, applicationId), started.getId());
        return new Submission(started, true);
    }

    /**
     * {@code reservedBy} is set (and {@code job} null) when the admission is held by a base change.
     */
    public record Submission(JobSnapshot job, boolean admitted, String reservedBy)
    {
        public Submission(JobSnapshot job, boolean admitted)
        {
            this(job, admitted, null);
        }
    }

    /**
     * The outcome of {@link #reserve}: held when {@link #acquired()}, else {@link #runningJobId()} or
     * {@link #heldBy()} says why not. Closing a held reservation releases it; closing a refused one does nothing.
     */
    public static final class Reservation implements AutoCloseable
    {
        private final ApplicationUpdateJobs owner;
        private final Set<String> projects;
        private final String holder;
        private final String runningJobId;
        private final String heldBy;

        Reservation(ApplicationUpdateJobs owner, Set<String> projects, String holder, String runningJobId,
            String heldBy)
        {
            this.owner = owner;
            this.projects = projects;
            this.holder = holder;
            this.runningJobId = runningJobId;
            this.heldBy = heldBy;
        }

        public boolean acquired()
        {
            return runningJobId == null && heldBy == null;
        }

        /** The live update job that prevented the reservation, or null. */
        public String runningJobId()
        {
            return runningJobId;
        }

        /** The other holder that prevented the reservation, or null. */
        public String heldBy()
        {
            return heldBy;
        }

        @Override
        public void close()
        {
            owner.release(projects, holder);
        }
    }
    private record Target(String project, String applicationId) { }
}
