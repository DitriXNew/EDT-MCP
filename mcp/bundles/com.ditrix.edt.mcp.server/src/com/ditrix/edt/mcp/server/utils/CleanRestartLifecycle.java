// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import java.lang.ref.WeakReference;

import org.eclipse.core.runtime.jobs.Job;

import com._1c.g5.v8.dt.core.lifecycle.ProjectContext;
import com._1c.g5.v8.dt.core.lifecycle.ProjectRestartJob;
import com._1c.g5.v8.dt.lifecycle.LifecycleParticipant;
import com._1c.g5.v8.dt.lifecycle.LifecyclePhase;
import com._1c.g5.v8.dt.lifecycle.LifecycleService;
import com._1c.g5.v8.dt.lifecycle.ServiceState;

/** Records the native operation while EDT performs the phase, before it notifies lifecycle listeners. */
@LifecycleService(name = "com.ditrix.edt.mcp.cleanRestart") //$NON-NLS-1$
public final class CleanRestartLifecycle
{
    private static final String STOP = "com.ditrix.edt.mcp.stopOrigin"; //$NON-NLS-1$
    private static final String START = "com.ditrix.edt.mcp.startOrigin"; //$NON-NLS-1$
    private static final String WORKSPACE =
        "com._1c.g5.v8.dt.internal.core.platform.WorkspaceOrchestrator"; //$NON-NLS-1$

    private static final String SERVICES = "com._1c.g5.v8.dt.internal.lifecycle.ServicesOrchestrator"; //$NON-NLS-1$

    private static final String SERVICES_PROXY =
        "com._1c.g5.v8.dt.lifecycle.IServicesOrchestrator$pbryglu"; //$NON-NLS-1$

    private static final class Origin extends WeakReference<Job>
    {
        Origin(Job job)
        {
            super(job);
        }
    }

    private static final Origin FOREIGN = new Origin(null);

    /**
     * Guards this plugin's reads and writes of a project context's custom service map. The context belongs to EDT,
     * so its monitor is not ours to take; this lock is held only around the single map access.
     */
    private static final Object CONTEXT_LOCK = new Object();

    @LifecycleParticipant(phase = LifecyclePhase.DISPOSING)
    public void disposing(ProjectContext context)
    {
        record(context, STOP);
    }

    @LifecycleParticipant(phase = LifecyclePhase.POST_RESOURCE_LOADING)
    public void loaded(ProjectContext context)
    {
        record(context, START);
    }

    private static void record(ProjectContext context, String key)
    {
        Job job = Job.getJobManager().currentJob();
        // A long-lived context must not retain the job and its entire batch of projects.
        Origin origin = job instanceof ProjectRestartJob ? new Origin(job) : FOREIGN;
        synchronized (CONTEXT_LOCK)
        {
            context.putCustomServiceContext(key, origin);
        }
    }

    static Job origin(ProjectContext context, ServiceState state)
    {
        Object origin = customContext(context, state == ServiceState.STARTED ? START : STOP);
        if (origin != null)
        {
            return origin instanceof Origin phase ? phase.get() : null;
        }
        // EDT discovers phase participants once. A plugin activated later can still prove inline native delivery
        // from the actual workspace invocation. An arbitrary emitter or a standalone workspace start cannot.
        Job current = Job.getJobManager().currentJob();
        return current instanceof ProjectRestartJob && inlineRestart(Thread.currentThread().getStackTrace(), state)
            ? current : null;
    }

    /** Reads one entry of the context's custom service map under {@link #CONTEXT_LOCK}. */
    static Object customContext(ProjectContext context, String key)
    {
        synchronized (CONTEXT_LOCK)
        {
            return context.getCustomServiceContext(key);
        }
    }

    static boolean inlineRestart(StackTraceElement[] stack, ServiceState state)
    {
        String operation = state == ServiceState.STARTED ? "startContext" : "stopContext"; //$NON-NLS-1$ //$NON-NLS-2$
        String services = state == ServiceState.STARTED ? "startServices" : "stopServices"; //$NON-NLS-1$ //$NON-NLS-2$
        for (int i = 0; i + 7 < stack.length; i++)
        {
            if ("contextStateChanged".equals(stack[i].getMethodName())) //$NON-NLS-1$
            {
                // Match the innermost delivery. A listener can re-enter lifecycle code on the same native job.
                int workspace = i + 5;
                if (frame(stack[workspace], SERVICES_PROXY, services))
                {
                    workspace++;
                }
                return workspace + 2 < stack.length
                    && frame(stack[i + 1], SERVICES, "notifyContextListenersIfRequired") //$NON-NLS-1$
                    && frame(stack[i + 2], SERVICES, "performPhase") //$NON-NLS-1$
                    && frame(stack[i + 3], SERVICES, operation) && frame(stack[i + 4], SERVICES, services)
                    && frame(stack[workspace], WORKSPACE, operation)
                    && frame(stack[workspace + 1], WORKSPACE, "cleanRestartProjects") //$NON-NLS-1$
                    && frame(stack[workspace + 2], ProjectRestartJob.class.getName(), "doRestart"); //$NON-NLS-1$
            }
        }
        return false;
    }

    private static boolean frame(StackTraceElement frame, String type, String method)
    {
        return type.equals(frame.getClassName()) && method.equals(frame.getMethodName());
    }
}
