// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicReference;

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
    /** The reservation of the job whose work runs on this thread; set only while an admitted job's work runs. */
    private static final ThreadLocal<Held> HELD = new ThreadLocal<>();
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
        return startResources(List.of(new ToolTarget(owningTool, target)), work);
    }

    /** Project exclusion is shared across tools; destination exclusion is independent of project. */
    public Submission startProject(String projectName, Path outputPath, JobWork work)
    {
        List<Object> targets = outputPath == null ? List.of(new ProjectTarget(projectName))
            : List.of(new ProjectTarget(projectName), new Destination(realDestination(outputPath)));
        return startResources(targets, work);
    }

    /**
     * One job of this tool at a time, over one project or, when {@code allProjects}, over every project. The
     * all-projects key conflicts with every project key (of any tool), so it is refused while they run and it refuses them while it runs.
     */
    public Submission startExclusive(String projectName, boolean allProjects, JobWork work)
    {
        return startResources(exclusiveTargets(projectName, allProjects), work);
    }

    /**
     * {@link #startExclusive} for work that runs INSIDE an admitted job, on that job's worker ({@code held}): the
     * same keys are added to the holder's own reservation and released with it - its own keys (the project it
     * already holds) never refuse it, any other job's still does. Nothing is started: the caller runs the work itself
     * on its thread, so a pool worker never waits for another pool worker. Admitted: the holder's snapshot;
     * refused: the job that holds a conflicting key.
     */
    public Submission reserveExclusiveUnder(Held held, String projectName, boolean allProjects)
    {
        List<Object> targets = exclusiveTargets(projectName, allProjects);
        synchronized (running)
        {
            JobSnapshot existing = conflicting(targets, held.jobId());
            if (existing != null)
            {
                return new Submission(existing, false);
            }
            for (Object target : targets)
            {
                running.putIfAbsent(target, held.jobId());
            }
            return new Submission(jobs.get(held.jobId()), true);
        }
    }

    /**
     * @param registry the registry the caller's work would be admitted to
     * @return the reservation of the admitted job whose work runs on the calling thread in {@code registry}, or
     *     {@code null} (not a job's worker, or a job of another registry)
     */
    public static Held heldByCurrentThread(BackgroundJobs registry)
    {
        Held held = HELD.get();
        return held != null && held.jobs() == registry && held.jobId() != null ? held : null;
    }

    private List<Object> exclusiveTargets(String projectName, boolean allProjects)
    {
        return List.of(new ToolTarget(owningTool, EXCLUSIVE),
            allProjects ? AllProjects.INSTANCE : new ProjectTarget(projectName));
    }

    /** Resolve aliases in the existing prefix without requiring the export directory to exist. */
    private static Path realDestination(Path destination)
    {
        Path absolute = destination.toAbsolutePath().normalize();
        Path prefix = absolute;
        while (prefix != null)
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

    private Submission startResources(List<Object> targets, JobWork work)
    {
        synchronized (running)
        {
            JobSnapshot existing = conflicting(targets, null);
            if (existing != null)
            {
                return new Submission(existing, false);
            }
            // The work learns its own job id under this lock, which is held until the id is recorded below.
            AtomicReference<String> id = new AtomicReference<>();
            JobSnapshot started = jobs.startWithTimeoutMessages(owningTool, timeoutMs, acceptedMessage, messages,
                holding(id, work));
            id.set(started.getId());
            for (Object target : targets)
            {
                running.put(target, started.getId());
            }
            return new Submission(started, true);
        }
    }

    /** The job that holds a key conflicting with {@code targets}, other than {@code ownJobId}; drops ended holders. */
    private JobSnapshot conflicting(List<Object> targets, String ownJobId)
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
            else if (!entry.getValue().equals(ownJobId)
                && targets.stream().anyMatch(target -> conflicts(target, entry.getKey())))
            {
                existing = job;
            }
        }
        return existing;
    }

    /** The admitted work, run with its reservation recorded for the thread (see {@link #heldByCurrentThread}). */
    private JobWork holding(AtomicReference<String> id, JobWork work)
    {
        return progress -> {
            String jobId;
            synchronized (running)
            {
                jobId = id.get();
            }
            Held previous = HELD.get();
            HELD.set(new Held(jobs, jobId, progress));
            try
            {
                return work.run(progress);
            }
            finally
            {
                if (previous == null)
                {
                    HELD.remove();
                }
                else
                {
                    HELD.set(previous);
                }
            }
        };
    }

    /** The reservation an admitted job holds while its work runs: its registry, id and progress reporter. */
    public record Held(BackgroundJobs jobs, String jobId, ProgressReporter progress) { }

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
