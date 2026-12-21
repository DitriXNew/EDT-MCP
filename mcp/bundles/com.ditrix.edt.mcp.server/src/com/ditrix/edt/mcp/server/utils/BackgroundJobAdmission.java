// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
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
    private static final Map<BackgroundJobs, Map<Object, String>> RESOURCES = new WeakHashMap<>();
    private final BackgroundJobs jobs;
    private final String owningTool;
    private final String acceptedMessage;
    private final long timeoutMs;
    private final TimeoutMessages messages;
    private final Map<Object, String> running;

    public BackgroundJobAdmission(BackgroundJobs jobs, String owningTool, String acceptedMessage)
    {
        this(jobs, owningTool, acceptedMessage, Long.MAX_VALUE, null);
    }

    /** The owner supplies its total budget and recovery text; queue time counts against this budget. */
    public BackgroundJobAdmission(BackgroundJobs jobs, String owningTool, String acceptedMessage,
        long timeoutMs, TimeoutMessages messages)
    {
        this.jobs = jobs;
        synchronized (RESOURCES)
        {
            running = RESOURCES.computeIfAbsent(jobs, key -> new HashMap<>());
        }
        this.owningTool = owningTool;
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
     * One job over a tool-local target and every project its work rewrites, e.g. a repository and its projects.
     *
     * @param target the tool-local target, or {@code null} for none
     * @param projectNames the projects held too, against every tool; may be empty
     * @param cancellation the owner's committed-work cancellation capability, or {@code null} for none
     * @param work the work
     * @return the submission
     */
    public Submission start(Object target, Collection<String> projectNames,
        BackgroundJobs.CancellationCapability cancellation, JobWork work)
    {
        return startResources(targets(target, projectNames), cancellation, work);
    }

    /** The active job that would refuse a job over the same target and projects, or {@code null}; a read-only look. */
    public JobSnapshot activeJob(Object target, Collection<String> projectNames)
    {
        synchronized (running)
        {
            return conflicting(jobs, running, targets(target, projectNames));
        }
    }

    private List<Object> targets(Object target, Collection<String> projectNames)
    {
        List<Object> targets = new ArrayList<>();
        if (target != null)
        {
            targets.add(new ToolTarget(owningTool, target));
        }
        projectNames.forEach(name -> targets.add(new ProjectTarget(name)));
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
        List<Object> targets = outputPath == null ? List.of(new ProjectTarget(projectName))
            : List.of(new ProjectTarget(projectName), new Destination(realDestination(outputPath)));
        return startResources(targets, cancellation, work);
    }

    /**
     * One job of this tool at a time, over one project or, when {@code allProjects}, over every project. The
     * all-projects key conflicts with every project key (of any tool), so it is refused while they run and it refuses them while it runs.
     */
    public Submission startExclusive(String projectName, boolean allProjects, JobWork work)
    {
        return startResources(List.of(new ToolTarget(owningTool, EXCLUSIVE),
            allProjects ? AllProjects.INSTANCE : new ProjectTarget(projectName)), null, work);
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
        if (requested instanceof AllProjects && (held instanceof ProjectTarget || held instanceof AllProjects)
            || held instanceof AllProjects && requested instanceof ProjectTarget)
        {
            return true;
        }
        return requested.equals(held);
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
        Map<Object, String> held;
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
            return conflicting(jobs, held, List.of(new ProjectTarget(projectName)));
        }
    }

    /** The active job holding one of {@code targets}; prunes ended entries. Called under the map's monitor. */
    private static JobSnapshot conflicting(BackgroundJobs jobs, Map<Object, String> running, List<Object> targets)
    {
        JobSnapshot existing = null;
        for (Iterator<Map.Entry<Object, String>> entries = running.entrySet().iterator(); entries.hasNext();)
        {
            Map.Entry<Object, String> entry = entries.next();
            JobSnapshot job = jobs.get(entry.getValue());
            if (job == null || (!job.isClaimed() && !job.isSlotHeld()))
            {
                entries.remove();
            }
            else if (targets.stream().anyMatch(target -> conflicts(target, entry.getKey())))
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
            for (Object target : targets)
            {
                running.put(target, started.getId());
            }
            return new Submission(started, true);
        }
    }

    private record ToolTarget(String tool, Object target) { }
    private record ProjectTarget(String projectName) { }
    private record Destination(Path outputPath) { }
    private enum AllProjects { INSTANCE }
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
