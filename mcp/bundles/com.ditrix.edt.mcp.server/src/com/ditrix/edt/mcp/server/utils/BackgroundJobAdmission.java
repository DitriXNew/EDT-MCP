// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.NullProgressMonitor;

import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobWork;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.ProgressReporter;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.TimeoutMessages;

/** Atomic resource admission, retained until the owner and its platform jobs have actually ended. */
public final class BackgroundJobAdmission
{
    private static final Map<String, BackgroundJobAdmission> SHARED = new HashMap<>();
    private static final Map<BackgroundJobs, List<Held>> RESOURCES = new WeakHashMap<>();
    private final BackgroundJobs jobs;
    private final String owningTool;
    private final String operation;
    private final String acceptedMessage;
    private final long timeoutMs;
    private final TimeoutMessages messages;
    private final List<Held> running;

    /** What a job does with a project; {@link #excludes} is the one rule for which jobs of a project exclude each other. */
    public enum ProjectUse
    {
        /** Changes or reads the project as a whole; the default of a project job. */
        EXCLUSIVE,
        /** Replaces the project's files: a pull, a merge, a checkout. */
        REWRITE,
        /** Deletes the project. */
        DELETE,
        /** Loads the project into an infobase: a database update, a launch that updates first. */
        PUBLISH,
        /** Works on an application of the project: its installed extensions, its server. */
        APPLICATION,
        /** Deletes an infobase of the project, with its registration, server or files. */
        DELETE_INFOBASE,
        /** Runs git in the repository the project lies in without changing the project's files: a fetch, a push. */
        REPOSITORY;

        /** Whether jobs of these two uses must not run on one project at the same time. */
        public boolean excludes(ProjectUse other)
        {
            return excluded().contains(other);
        }

        /** The one table of exclusions; it is symmetric. */
        private Set<ProjectUse> excluded()
        {
            return switch (this)
            {
                case EXCLUSIVE -> EnumSet.of(EXCLUSIVE, REWRITE, DELETE, DELETE_INFOBASE);
                case REWRITE -> EnumSet.of(EXCLUSIVE, REWRITE, DELETE, DELETE_INFOBASE, PUBLISH);
                case DELETE -> EnumSet.allOf(ProjectUse.class);
                case PUBLISH -> EnumSet.of(REWRITE, DELETE, DELETE_INFOBASE);
                case APPLICATION -> EnumSet.of(DELETE, DELETE_INFOBASE);
                case DELETE_INFOBASE -> EnumSet.of(EXCLUSIVE, REWRITE, DELETE, DELETE_INFOBASE, PUBLISH, APPLICATION);
                case REPOSITORY -> EnumSet.of(DELETE);
            };
        }
    }

    public BackgroundJobAdmission(BackgroundJobs jobs, String owningTool, String acceptedMessage)
    {
        this(jobs, owningTool, acceptedMessage, Long.MAX_VALUE, null);
    }

    /** The owner supplies its total budget and recovery text; queue time counts against this budget. */
    public BackgroundJobAdmission(BackgroundJobs jobs, String owningTool, String acceptedMessage,
        long timeoutMs, TimeoutMessages messages)
    {
        this(jobs, owningTool, owningTool, acceptedMessage, timeoutMs, messages);
    }

    /** @param operation what a job does, without its state: a call this job keeps from running quotes it */
    public BackgroundJobAdmission(BackgroundJobs jobs, String owningTool, String operation, String acceptedMessage,
        long timeoutMs, TimeoutMessages messages)
    {
        this.jobs = jobs;
        synchronized (RESOURCES)
        {
            running = RESOURCES.computeIfAbsent(jobs, key -> new ArrayList<>());
        }
        this.owningTool = owningTool;
        this.operation = operation;
        this.acceptedMessage = acceptedMessage;
        this.timeoutMs = timeoutMs;
        this.messages = messages;
    }

    public static synchronized BackgroundJobAdmission shared(String owningTool, String acceptedMessage,
        long timeoutMs, TimeoutMessages messages)
    {
        BackgroundJobs registry = BackgroundJobs.shared();
        BackgroundJobAdmission admission = SHARED.get(owningTool);
        if (admission == null || admission.jobs != registry)
        {
            admission = new BackgroundJobAdmission(registry, owningTool, acceptedMessage, timeoutMs, messages);
            SHARED.put(owningTool, admission);
        }
        return admission;
    }

    /** Tool-local keys retain the existing admission contract for other users of this helper. */
    public Submission start(Object target, JobWork work)
    {
        return startResources(List.of(new ToolTarget(owningTool, target)), null, work);
    }

    /**
     * One job over a tool-local target and the projects it uses, e.g. a repository and its projects.
     *
     * @param target the tool-local target, or {@code null} for none
     * @param use what the job does with the projects
     * @param projectNames the projects, held against the jobs of every tool that {@code use} excludes; may be empty
     * @param cancellation the owner's committed-work cancellation capability, or {@code null} for none
     * @param work the work
     * @return the submission
     */
    public Submission start(Object target, ProjectUse use, Collection<String> projectNames,
        BackgroundJobs.CancellationCapability cancellation, JobWork work)
    {
        return startResources(targets(target, use, projectNames), cancellation, work);
    }

    /** The active job that would refuse a job over the same target and projects, or {@code null}; a read-only look. */
    public JobSnapshot activeJob(Object target, ProjectUse use, Collection<String> projectNames)
    {
        synchronized (running)
        {
            return conflicting(jobs, running, targets(target, use, projectNames));
        }
    }

    private List<Object> targets(Object target, ProjectUse use, Collection<String> projectNames)
    {
        List<Object> targets = new ArrayList<>();
        if (target != null)
        {
            targets.add(new ToolTarget(owningTool, target));
        }
        projectNames.forEach(name -> targets.add(new ProjectTarget(name, use)));
        return targets;
    }

    /** Project exclusion is shared across tools; destination exclusion is independent of project. */
    public Submission startProject(String projectName, Path outputPath, JobWork work)
    {
        return startProject(projectName, outputPath, null, work);
    }

    /**
     * {@link #startProject(String, Path, JobWork)} for an owner that declares a committed-work cancellation
     * capability (#582: a metadata batch stops before its next step).
     *
     * @param projectName the project held
     * @param outputPath a destination held too, or {@code null}
     * @param cancellation the owner's capability, or {@code null} for none
     * @param work the work
     * @return the submission
     */
    public Submission startProject(String projectName, Path outputPath, BackgroundJobs.CancellationCapability cancellation,
        JobWork work)
    {
        List<Object> targets = outputPath == null ? List.of(exclusive(projectName))
            : List.of(exclusive(projectName), new Destination(realDestination(outputPath)));
        return startResources(targets, cancellation, work);
    }

    /**
     * One job of this tool at a time, over one project or, when {@code allProjects}, over every project. The
     * all-projects key conflicts with every project key {@link ProjectUse#EXCLUSIVE} excludes, of any tool.
     */
    public Submission startExclusive(String projectName, boolean allProjects, JobWork work)
    {
        return startResources(List.of(new ToolTarget(owningTool, EXCLUSIVE),
            allProjects ? AllProjects.INSTANCE : exclusive(projectName)), null, work);
    }

    /** Resolve aliases in the existing prefix without requiring the export directory to exist. */
    private static Path realDestination(Path destination)
    {
        Path absolute = destination.toAbsolutePath().normalize();
        // An absolute path has at least its root, so the walk up starts with a prefix.
        Path prefix = absolute;
        do
        {
            try
            {
                return prefix.toRealPath().resolve(prefix.relativize(absolute)).normalize();
            }
            catch (NoSuchFileException absent)
            {
                prefix = prefix.getParent();
            }
            catch (IOException failure)
            {
                throw new UncheckedIOException(failure);
            }
        }
        while (prefix != null);
        throw new UncheckedIOException(new NoSuchFileException(absolute.toString()));
    }

    private static boolean conflicts(Object requested, Object held)
    {
        if (requested instanceof Destination a && held instanceof Destination b)
        {
            return a.outputPath().startsWith(b.outputPath()) || b.outputPath().startsWith(a.outputPath());
        }
        if (requested instanceof ProjectTarget a && held instanceof ProjectTarget b)
        {
            return a.projectName().equals(b.projectName()) && a.use().excludes(b.use());
        }
        if (requested instanceof AllProjects && held instanceof ProjectTarget project)
        {
            return project.use().excludes(ProjectUse.EXCLUSIVE);
        }
        if (held instanceof AllProjects && requested instanceof ProjectTarget project)
        {
            return project.use().excludes(ProjectUse.EXCLUSIVE);
        }
        return requested.equals(held);
    }

    private static ProjectTarget exclusive(String projectName)
    {
        return new ProjectTarget(projectName, ProjectUse.EXCLUSIVE);
    }

    /**
     * The active job that holds {@code projectName} in {@code jobs}, or {@code null}: a read-only look at the
     * exclusion {@link #startProject} applies, for a caller whose pre-checks would read what that job is changing.
     *
     * @param jobs the registry
     * @param projectName the project
     * @return the job holding the project, or {@code null}
     */
    public static JobSnapshot activeProjectJob(BackgroundJobs jobs, String projectName)
    {
        return activeProjectJob(jobs, ProjectUse.EXCLUSIVE, List.of(projectName));
    }

    /**
     * The active job that keeps a job of {@code use} off one of {@code projectNames}, or {@code null}.
     *
     * @param jobs the registry
     * @param use what the caller is about to do with the projects
     * @param projectNames the projects
     * @return the job
     */
    public static JobSnapshot activeProjectJob(BackgroundJobs jobs, ProjectUse use, Collection<String> projectNames)
    {
        List<Held> held;
        synchronized (RESOURCES)
        {
            held = RESOURCES.get(jobs);
        }
        if (held == null)
        {
            return null;
        }
        synchronized (held)
        {
            return conflicting(jobs, held, projectNames.stream().map(name -> (Object)new ProjectTarget(name, use)).toList());
        }
    }

    /** The active job holding one of {@code targets}; prunes ended entries. Called under the list's monitor. */
    private static JobSnapshot conflicting(BackgroundJobs jobs, List<Held> running, List<Object> targets)
    {
        JobSnapshot existing = null;
        for (Iterator<Held> entries = running.iterator(); entries.hasNext();)
        {
            Held entry = entries.next();
            JobSnapshot job = jobs.get(entry.jobId());
            if (job == null || (!job.isClaimed() && !job.isSlotHeld()))
            {
                entries.remove();
            }
            else if (targets.stream().anyMatch(target -> conflicts(target, entry.target())))
            {
                existing = job;
            }
        }
        return existing;
    }

    private Submission startResources(List<Object> targets, BackgroundJobs.CancellationCapability cancellation,
        JobWork work)
    {
        synchronized (running)
        {
            JobSnapshot existing = conflicting(jobs, running, targets);
            if (existing != null)
            {
                return new Submission(existing, false);
            }
            JobSnapshot started = jobs.startWithTimeoutMessages(owningTool, timeoutMs, acceptedMessage, cancellation,
                messages, work);
            jobs.describe(started.getId(), operation);
            for (Object target : targets)
            {
                running.add(new Held(target, started.getId()));
            }
            return new Submission(started, true);
        }
    }

    private record ToolTarget(String tool, Object target) { }
    private record ProjectTarget(String projectName, ProjectUse use) { }
    private record Destination(Path outputPath) { }
    private enum AllProjects { INSTANCE }
    /** One target of an active job; jobs that do not exclude each other may hold the same project. */
    private record Held(Object target, String jobId) { }
    private static final Object EXCLUSIVE = new Object();

    public JobSnapshot await(String jobId, int waitSeconds)
    {
        return BackgroundJobPolling.await(jobs, jobId, waitSeconds);
    }

    /** Cooperative cancellation follows the total owner budget, including time spent queued. */
    public static IProgressMonitor deadlineMonitor(ProgressReporter progress)
    {
        return new NullProgressMonitor()
        {
            @Override
            public boolean isCanceled()
            {
                if (progress.remainingMillis() <= 0 || Thread.currentThread().isInterrupted())
                {
                    setCanceled(true);
                }
                return super.isCanceled();
            }
        };
    }

    public record Submission(JobSnapshot job, boolean admitted) { }
}
