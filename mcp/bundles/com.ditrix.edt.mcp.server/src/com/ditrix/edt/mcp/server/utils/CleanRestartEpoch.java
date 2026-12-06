/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.function.BiConsumer;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.jobs.IJobChangeEvent;
import org.eclipse.core.runtime.jobs.Job;

import com._1c.g5.v8.dt.core.lifecycle.ProjectContext;
import com._1c.g5.v8.dt.core.lifecycle.WorkspaceProjectStartRequest;
import com._1c.g5.v8.dt.core.platform.IDtProject;
import com._1c.g5.v8.dt.lifecycle.ServiceState;

/** One CLEAN_BUILD's request, the watchdog that transfers it, and its restart job's receipt. */
public class CleanRestartEpoch
{
    private static final String BOOTSTRAP =
        "com._1c.g5.v8.dt.internal.core.lifecycle.DtProjectResourceLifecycleBootstrap"; //$NON-NLS-1$
    private static final String WATCHDOG = BOOTSTRAP + "$ProjectCleanRestartWatchdogJob"; //$NON-NLS-1$
    private static final String BUILDER = "com._1c.g5.v8.dt.bm.xtext.CustomXtextBuilder"; //$NON-NLS-1$

    private static final String SERVICE_PROXY =
        "com._1c.g5.v8.dt.core.lifecycle.IDtProjectResourceLifecycleBootstrap$pbryglu"; //$NON-NLS-1$

    private static final String CLEAN_REASON = "UserStartedProjectCleanup"; //$NON-NLS-1$

    private final String target;
    private final Object queueLock;
    private final Map<?, ?> queue;
    private IDtProject root;
    private Thread builder;
    private final Set<Job> witnessedWatchdogs = new HashSet<>();
    private Job directWatchdog;
    private boolean deferredReceipt;
    private final BiConsumer<IDtProject, String> enqueue;
    // EDT shallow-copies this map. Preserve the monitoring reason's text while giving this request an identity.
    private final String token = new String(CLEAN_REASON);
    private Job restart;
    private IStatus result;
    private IJobChangeEvent completion;
    private boolean ambiguous;
    private final Map<String, ServiceState> states = new HashMap<>();

    static final String RECOVERY_REQUEST = "com.ditrix.edt.mcp.cleanRecovery"; //$NON-NLS-1$

    private Recovery recovery;
    /** Every attempt this epoch issued: each of their events is ours, whatever it reports. */
    private final Set<Recovery> issued = new HashSet<>();
    private final Set<String> recovered = new HashSet<>();

    CleanRestartEpoch(String target, Object queueLock, Map<?, ?> queue, BiConsumer<IDtProject, String> enqueue)
    {
        this.target = target;
        this.queueLock = queueLock;
        this.queue = queue;
        this.enqueue = enqueue;
        builder = Thread.currentThread();
    }

    static boolean isWatchdog(Job job)
    {
        return job != null && WATCHDOG.equals(job.getClass().getName());
    }

    /** Called inside EDT's enqueue. Replacing the same key in a nonempty queue schedules no second watchdog. */
    synchronized void scheduled(Job job)
    {
        if (builder == null || queueLock == null)
        {
            return;
        }
        if (Thread.currentThread() == builder && Thread.holdsLock(queueLock) && builderWatchdog(job))
        {
            if (job != directWatchdog && claimRequest(null))
            {
                ambiguous |= directWatchdog != null;
                directWatchdog = job;
            }
        }
        else if (Thread.currentThread() != builder && root == null)
        {
            // Take this snapshot BEFORE sampling the native enqueue. A later batch gets a fresh watchdog.
            // Do not acquire EDT's queue monitor here: the scheduling builder still owns it.
            Set<Job> active = activeWatchdogs();
            if (active != null && active.contains(job) && schedulingClean(builderStack(builder)))
            {
                witnessedWatchdogs.addAll(active);
            }
        }
    }

    Set<Job> activeWatchdogs()
    {
        try
        {
            Set<Job> active = new HashSet<>();
            for (Job job : Job.getJobManager().find(null))
            {
                if (isWatchdog(job))
                {
                    Object owner = ReflectionUtils.getFieldValue(job, "this$0"); //$NON-NLS-1$
                    Object lock = ReflectionUtils.getFieldValue(owner, "projectRestartQueueLock"); //$NON-NLS-1$
                    if (lock == null)
                    {
                        return null;
                    }
                    if (lock == queueLock)
                    {
                        active.add(job);
                    }
                }
            }
            return active;
        }
        catch (Exception e)
        {
            return null;
        }
    }

    StackTraceElement[] builderStack(Thread issuingThread)
    {
        return issuingThread.getStackTrace();
    }

    static boolean schedulingClean(StackTraceElement[] stack)
    {
        for (int i = 0; i < stack.length; i++)
        {
            if (frameIs(stack, i, Job.class.getName(), "schedule")) //$NON-NLS-1$
            {
                // A listener can itself schedule work. Only the innermost schedule identifies its caller.
                if (!frameIs(stack, i + 1, BOOTSTRAP, "scheduleDtProjectRestart")) //$NON-NLS-1$
                {
                    return false;
                }
                // EDT normally injects a Peaberry forwarding proxy between the builder and its bootstrap.
                int caller = i + 2;
                if (frameIs(stack, caller, SERVICE_PROXY, "scheduleDtProjectRestart")) //$NON-NLS-1$
                {
                    caller++;
                }
                return frameIs(stack, caller, BUILDER, "clean"); //$NON-NLS-1$
            }
        }
        return false;
    }

    private static boolean frameIs(StackTraceElement[] stack, int index, String type, String method)
    {
        return index < stack.length && type.equals(stack[index].getClassName())
            && method.equals(stack[index].getMethodName());
    }

    boolean claimRequest(IDtProject expected)
    {
        IDtProject project = queue == null ? null : uniqueTargetRequest(queue, CLEAN_REASON);
        if (project == null || expected != null && expected != project)
        {
            return false;
        }
        deferredReceipt = expected != null;
        root = project;
        enqueue.accept(project, token);
        return true;
    }

    /** Match one registration for the target name. Other projects may enqueue the same native reason. */
    private IDtProject uniqueTargetRequest(Map<?, ?> requests, String reason)
    {
        IDtProject match = null;
        for (var entry : requests.entrySet())
        {
            if (!(entry.getKey() instanceof IDtProject project))
            {
                return null;
            }
            String name;
            try
            {
                name = project.getName();
            }
            catch (RuntimeException e)
            {
                return null; // An unreadable registration could be a second identity for the target.
            }
            if (name == null)
            {
                return null;
            }
            if (target.equals(name))
            {
                if (match != null || entry.getValue() != reason)
                {
                    return null;
                }
                match = project;
            }
            else if (entry.getValue() == token)
            {
                return null; // This epoch's private token cannot also identify a different root.
            }
        }
        return match;
    }

    /** On assisted delivery submit our identified request only into the native build's still-open batch. */
    public void buildReturned(IDtProject expected, IProgressMonitor monitor)
    {
        synchronized (this)
        {
            if (witnessedWatchdogs.isEmpty() || root != null || expected == null || Thread.currentThread() != builder)
            {
                return;
            }
        }
        synchronized (queueLock)
        {
            synchronized (this)
            {
                // EDT opens each empty queue with a new one-shot watchdog under this same monitor.
                // Even if every notification of a replacement batch is delayed, its job is already registered.
                Set<Job> active = activeWatchdogs();
                if (builder == Thread.currentThread() && root == null && active != null && !active.isEmpty()
                    && witnessedWatchdogs.containsAll(active) && !monitor.isCanceled()
                    && !Thread.currentThread().isInterrupted())
                {
                    claimRequest(expected);
                }
            }
        }
    }

    /** EDT copies the token to the job before clearing the queue. Delivery thread and timing are immaterial. */
    synchronized IDtProject transferred(Job job, Map<?, ?> requests)
    {
        if (root != null && requests != null && requests.entrySet().stream()
            .anyMatch(entry -> entry.getKey() == root && entry.getValue() == token))
        {
            ambiguous |= (restart != null && restart != job) || uniqueTargetRequest(requests, token) != root;
            restart = job;
            return root;
        }
        return null;
    }

    boolean builderWatchdog(Job job)
    {
        return isWatchdog(job) && schedulingClean(builderStack(Thread.currentThread()));
    }

    public synchronized void endBuild()
    {
        builder = null;
        witnessedWatchdogs.clear();
    }

    synchronized void finished(IJobChangeEvent event)
    {
        Job job = event.getJob();
        IStatus status = event.getResult();
        if (restart == null || job != restart)
        {
            return;
        }
        ambiguous |= status == null || completion != null && (completion != event || result != status);
        completion = event;
        result = status;
    }

    /** A delayed or foreign callback cannot supply either half of a failed job's transition. */
    public synchronized boolean observed(String project, Job producer, ServiceState state)
    {
        if (producer != null && producer == restart && result == null)
        {
            if (state == ServiceState.STOPPED || state == ServiceState.STARTED
                && states.get(project) == ServiceState.STOPPED)
            {
                states.put(project, state);
            }
        }
        return producer != null && producer == restart;
    }

    /** One start request. EDT copies its custom properties into the ProjectContext delivered to listeners. */
    public static final class Recovery
    {
        final String project;
        final CountDownLatch started = new CountDownLatch(1);

        private Recovery(String project)
        {
            this.project = project;
        }
    }

    public synchronized Recovery beginRecovery(String project, WorkspaceProjectStartRequest request)
    {
        if (recovery != null || !stranded(project))
        {
            return null;
        }
        recovery = new Recovery(project);
        issued.add(recovery);
        request.putCustomProperty(RECOVERY_REQUEST, recovery);
        return recovery;
    }

    static Object recoveryRequest(ProjectContext context)
    {
        synchronized (context)
        {
            return context.getCustomServiceContext(RECOVERY_REQUEST);
        }
    }

    /**
     * Whether the event belongs to a start this epoch issued. Every such event is ours - a STOPPED of a start
     * that failed included - and so is never foreign evidence; only STARTED of the open attempt's own project
     * proves that attempt.
     */
    public synchronized boolean recoveryEvent(ProjectContext context, ServiceState state)
    {
        Object request = recoveryRequest(context);
        if (!(request instanceof Recovery attempt) || !issued.contains(attempt))
        {
            return false;
        }
        if (attempt == recovery && state == ServiceState.STARTED
            && attempt.project.equals(context.getProject().getName()))
        {
            attempt.started.countDown();
        }
        return true;
    }

    public synchronized void endRecovery(Recovery attempt, boolean completed)
    {
        if (attempt != null && attempt == recovery)
        {
            if (completed && attempt.started.getCount() == 0)
            {
                recovered.add(attempt.project);
            }
            recovery = null;
        }
    }

    public synchronized boolean recorded()
    {
        return !ambiguous && result != null;
    }

    public synchronized boolean confirmed(String project)
    {
        // Only this epoch's explicit root owns its token. EDT resolves dependents when the job runs.
        // A post-build submission also requires its own observed transition on the explicit root.
        return recorded() && ((!deferredReceipt && target.equals(project) && result.isOK())
            || states.get(project) == ServiceState.STARTED || recovered.contains(project));
    }

    public synchronized boolean stranded(String project)
    {
        return recorded() && !result.isOK() && states.get(project) == ServiceState.STOPPED;
    }
}
