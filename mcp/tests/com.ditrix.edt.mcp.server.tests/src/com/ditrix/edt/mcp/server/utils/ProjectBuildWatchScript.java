// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.IJobChangeEvent;
import org.eclipse.core.runtime.jobs.IJobChangeListener;
import org.eclipse.core.runtime.jobs.IJobManager;
import org.eclipse.core.runtime.jobs.Job;

/** Manual event delivery into the real scoped watch; no jobs are scheduled and no clocks are used. */
public final class ProjectBuildWatchScript
{
    public enum Event { TARGET_FAILED, TARGET_SUCCEEDED, FOREIGN_FAILED, UNATTRIBUTED_FAILED }

    private final Object family = new Object();
    private final AtomicReference<IJobChangeListener> listener = new AtomicReference<>();
    private final IProject target;
    private final IProject other = mock(IProject.class);
    private final Job reusable = job();
    public final BuildUtils.BuildWatch watch;

    public ProjectBuildWatchScript(IProject target)
    {
        this.target = target;
        when(target.contains(target)).thenReturn(true);
        when(target.isConflicting(target)).thenReturn(true);
        when(other.contains(other)).thenReturn(true);
        when(other.isConflicting(other)).thenReturn(true);
        IJobManager manager = (IJobManager)Proxy.newProxyInstance(IJobManager.class.getClassLoader(),
            new Class<?>[] {IJobManager.class}, (proxy, method, args) -> {
                switch (method.getName())
                {
                case "addJobChangeListener": //$NON-NLS-1$
                    listener.set((IJobChangeListener)args[0]); return null;
                case "removeJobChangeListener": //$NON-NLS-1$
                    listener.set(null); return null;
                case "find": //$NON-NLS-1$
                    return new Job[0];
                default:
                    throw new UnsupportedOperationException(method.getName());
                }
            });
        watch = BuildUtils.watchJobFamilies(manager, List.of(family),
            (ended, result) -> BuildUtils.buildOutcomeForProject(ended, target, result));
    }

    public void complete(Event event, boolean sameJob)
    {
        Job job = sameJob ? reusable : job();
        job.setRule(event == Event.FOREIGN_FAILED ? other : event == Event.UNATTRIBUTED_FAILED ? null : target);
        IJobChangeEvent notification = new Ended(job, event == Event.TARGET_SUCCEEDED ? Status.OK_STATUS
            : new Status(IStatus.ERROR, "test", "scripted build failed")); //$NON-NLS-1$ //$NON-NLS-2$
        listener.get().scheduled(notification);
        listener.get().done(notification);
    }

    /** Not a mock: nothing else holds this event, and Mockito fails when a mock is collected during its own call. */
    private record Ended(Job getJob, IStatus getResult) implements IJobChangeEvent
    {
        @Override public long getDelay() { return 0; }
        @Override public IStatus getJobGroupResult() { return null; }
    }

    private Job job()
    {
        return new Job("project build observation") //$NON-NLS-1$
        {
            @Override public boolean belongsTo(Object candidate) { return candidate == family; }
            @Override protected IStatus run(IProgressMonitor monitor) { throw new AssertionError(); }
        };
    }
}
