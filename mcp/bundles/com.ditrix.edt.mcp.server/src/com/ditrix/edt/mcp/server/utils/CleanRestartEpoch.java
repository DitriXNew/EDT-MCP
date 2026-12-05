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

import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.jobs.Job;

import com._1c.g5.v8.dt.core.platform.IDtProject;
import com._1c.g5.v8.dt.lifecycle.ServiceState;

/** One CLEAN_BUILD's request, the watchdog that transfers it, and its restart job's receipt. */
public class CleanRestartEpoch
{
    private static final String WATCHDOG = "com._1c.g5.v8.dt.internal.core.lifecycle." //$NON-NLS-1$
        + "DtProjectResourceLifecycleBootstrap$ProjectCleanRestartWatchdogJob"; //$NON-NLS-1$
    private static final String BUILDER = "com._1c.g5.v8.dt.bm.xtext.CustomXtextBuilder"; //$NON-NLS-1$

    private final String target;
    private final Object queueLock;
    private final Map<?, ?> queue;
    private IDtProject root;
    private Thread builder;
    private final BiConsumer<IDtProject, String> enqueue;
    // EDT shallow-copies this map. Preserve the monitoring reason's text while giving this request an identity.
    private final String token = new String("UserStartedProjectCleanup"); //$NON-NLS-1$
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
        if (Thread.currentThread() == builder && queueLock != null && Thread.holdsLock(queueLock)
            && builderWatchdog(job))
        {
            claimRequest();
        }
    }

    void claimRequest()
    {
        if (queue == null || queue.size() != 1)
        {
            return;
        }
        var entry = queue.entrySet().iterator().next();
        if (entry.getKey() instanceof IDtProject project && target.equals(project.getName())
            && token.equals(entry.getValue()))
        {
            ambiguous |= root != null;
            root = project;
            enqueue.accept(project, token);
        }
    }

    /** EDT copies the token to the job before clearing the queue. Delivery thread and timing are immaterial. */
    synchronized void transferred(Job job, Map<?, ?> requests)
    {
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
        return recorded() && (result.isOK() || states.get(project) == ServiceState.STARTED
            || recovered.contains(project));
    }

    public synchronized boolean stranded(String project)
    {
        return recorded() && !result.isOK() && states.get(project) == ServiceState.STOPPED;
    }
}
