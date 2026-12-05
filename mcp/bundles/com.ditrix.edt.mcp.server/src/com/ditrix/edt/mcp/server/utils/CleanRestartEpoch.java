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
import java.util.function.BiConsumer;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.jobs.Job;

import com._1c.g5.v8.dt.core.platform.IDtProject;
import com._1c.g5.v8.dt.lifecycle.ServiceState;

/** One CLEAN_BUILD's request, the watchdog that transfers it, and its restart job's receipt. */
public class CleanRestartEpoch
{
    private static final String BOOTSTRAP =
        "com._1c.g5.v8.dt.internal.core.lifecycle.DtProjectResourceLifecycleBootstrap"; //$NON-NLS-1$
    private static final String WATCHDOG = BOOTSTRAP + "$ProjectCleanRestartWatchdogJob"; //$NON-NLS-1$
    private static final String BUILDER = "com._1c.g5.v8.dt.bm.xtext.CustomXtextBuilder"; //$NON-NLS-1$

    private static final String CLEAN_REASON = "UserStartedProjectCleanup"; //$NON-NLS-1$

    private final String target;
    private final Object queueLock;
    private final Map<?, ?> queue;
    private IDtProject root;
    private Thread builder;
    private boolean assistedEnqueue;
    private boolean watchdogSeen;
    private boolean deferredReceipt;
    private final BiConsumer<IDtProject, String> enqueue;
    // EDT shallow-copies this map. Preserve the monitoring reason's text while giving this request an identity.
    private final String token = new String(CLEAN_REASON);
    private Job restart;
    private IStatus result;
    private boolean ambiguous;
    private final Map<String, ServiceState> states = new HashMap<>();

    private String recovering;
    private Job recoveryJob;
    private boolean recoveryStarted;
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
            ambiguous |= root != null || assistedEnqueue;
            claimRequest(null);
        }
        else if (!watchdogSeen && Thread.currentThread() != builder)
        {
            // Eclipse can dispatch scheduled from startJob on another worker while our builder is in schedule.
            // Never take the bootstrap monitor in this callback: the scheduling builder still owns it.
            assistedEnqueue = schedulingClean(builderStack(builder));
        }
        else
        {
            assistedEnqueue = false;
        }
        watchdogSeen = true;
    }

    StackTraceElement[] builderStack(Thread issuingThread)
    {
        return issuingThread.getStackTrace();
    }

    static boolean schedulingClean(StackTraceElement[] stack)
    {
        // The bootstrap calls Job.schedule directly, inside its enqueue monitor, from the native clean builder.
        for (int i = 2; i < stack.length; i++)
        {
            if (BUILDER.equals(stack[i].getClassName()) && "clean".equals(stack[i].getMethodName()) //$NON-NLS-1$
                && BOOTSTRAP.equals(stack[i - 1].getClassName())
                && "scheduleDtProjectRestart".equals(stack[i - 1].getMethodName()) //$NON-NLS-1$
                && Job.class.getName().equals(stack[i - 2].getClassName())
                && "schedule".equals(stack[i - 2].getMethodName())) //$NON-NLS-1$
            {
                return true;
            }
        }
        return false;
    }

    void claimRequest(IDtProject expected)
    {
        if (queue == null || queue.size() != 1)
        {
            return;
        }
        var entry = queue.entrySet().iterator().next();
        // Only EDT's literal can be marked. In particular, never replace another clean's equal-text token.
        if (entry.getKey() instanceof IDtProject project && (expected == null || expected == project)
            && target.equals(project.getName())
            && CLEAN_REASON == entry.getValue())
        {
            deferredReceipt = expected != null;
            root = project;
            enqueue.accept(project, token);
        }
    }

    /** On assisted delivery submit our identified request only into the native build's still-open batch. */
    public void buildReturned(IDtProject expected, IProgressMonitor monitor)
    {
        synchronized (this)
        {
            if (!assistedEnqueue || root != null || expected == null || Thread.currentThread() != builder)
            {
                return;
            }
        }
        synchronized (queueLock)
        {
            synchronized (this)
            {
                if (assistedEnqueue && !monitor.isCanceled() && !Thread.currentThread().isInterrupted())
                {
                    claimRequest(expected);
                }
            }
        }
    }

    /** EDT copies the token to the job before clearing the queue. Delivery thread and timing are immaterial. */
    synchronized void transferred(Job job, Map<?, ?> requests)
    {
        if (root == null)
        {
            assistedEnqueue = false;
        }
        if (root != null && requests != null && requests.get(root) == token)
        {
            ambiguous |= (restart != null && restart != job) || requests.size() != 1;
            restart = job;
        }
    }

    boolean builderWatchdog(Job job)
    {
        return isWatchdog(job) && StackWalker.getInstance().walk(frames -> frames.anyMatch(frame ->
            BUILDER.equals(frame.getClassName()) && "clean".equals(frame.getMethodName()))); //$NON-NLS-1$
    }

    public synchronized void endBuild()
    {
        builder = null;
    }

    synchronized boolean finished(Job job, IStatus status)
    {
        if (restart == null || job != restart)
        {
            return false;
        }
        ambiguous |= result != null || status == null;
        result = status;
        return true;
    }

    /** A delayed or foreign callback cannot supply either half of a failed job's transition. */
    public synchronized boolean observed(String project, Job producer, ServiceState state)
    {
        if (producer != null && producer == recoveryJob && project.equals(recovering) && state == ServiceState.STARTED)
        {
            recoveryStarted = true;
            return true;
        }
        if (producer != null && producer == restart && result == null)
        {
            if (state == ServiceState.STOPPED || state == ServiceState.STARTED
                && states.get(project) == ServiceState.STOPPED)
            {
                states.put(project, state);
            }
        }
        return producer != null && (producer == restart || producer == recoveryJob && project.equals(recovering));
    }

    /** Recovery belongs to the bounded worker that actually issues this single start. */
    public synchronized void beginRecovery(String project, Job producer)
    {
        recovering = project;
        recoveryJob = producer;
        recoveryStarted = false;
    }

    public synchronized void endRecovery(boolean issued)
    {
        if (issued && recoveryStarted)
        {
            recovered.add(recovering);
        }
        recovering = null;
        recoveryJob = null;
    }

    public synchronized boolean recorded()
    {
        return !ambiguous && result != null;
    }

    public synchronized boolean confirmed(String project)
    {
        // Only the explicit root is in the request. EDT resolves dependents when the job runs.
        // A post-build submission also requires its own observed transition on the explicit root.
        return recorded() && ((!deferredReceipt && target.equals(project) && result.isOK())
            || states.get(project) == ServiceState.STARTED || recovered.contains(project));
    }

    public synchronized boolean stranded(String project)
    {
        return recorded() && !result.isOK() && states.get(project) == ServiceState.STOPPED;
    }
}
