/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import static org.mockito.Mockito.*;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;

import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.IJobChangeEvent;
import org.eclipse.core.runtime.jobs.Job;

import com._1c.g5.v8.dt.core.lifecycle.ProjectContext;
import com._1c.g5.v8.dt.core.lifecycle.WorkspaceProjectStartRequest;
import com._1c.g5.v8.dt.lifecycle.ServiceState;
import com._1c.g5.v8.dt.core.platform.IDtProject;

/** The EDT enqueue, lifecycle and done notifications, driven independently of the Eclipse scheduler. */
public class CleanRestartTestJob
{
    public final CleanRestartEpoch epoch;
    final Map<IDtProject, String> queue = new HashMap<>();
    final Job watchdog = Job.create("test transfer", monitor -> {});
    final Job job = Job.create("test restart", monitor -> {});

    public CleanRestartTestJob(String target)
    {
        Object lock = new Object();
        IDtProject root = mock(IDtProject.class);
        when(root.getName()).thenReturn(target);
        queue.put(root, "UserStartedProjectCleanup");
        epoch = new CleanRestartEpoch(target, lock, queue, queue::put)
        {
            @Override boolean builderWatchdog(Job event) { return event == watchdog; }
        };
        synchronized (lock) { epoch.scheduled(watchdog); }
        epoch.transferred(job, Map.copyOf(queue));
    }

    /** EDT copies the request properties when constructing the workspace start context. */
    public static ProjectContext startContext(IDtProject project, WorkspaceProjectStartRequest request)
    {
        var context = new ProjectContext(project, null, request.getStartType());
        request.getCustomProperties().forEach(context::putCustomServiceContext);
        return context;
    }

    public void stopped(String name)
    {
        epoch.observed(name, job, ServiceState.STOPPED);
    }

    public void restarted(String name)
    {
        stopped(name);
        epoch.observed(name, job, ServiceState.STARTED);
    }

    static IJobChangeEvent done(Job job, IStatus status)
    {
        IJobChangeEvent event = mock(IJobChangeEvent.class);
        when(event.getJob()).thenReturn(job);
        when(event.getResult()).thenReturn(status);
        return event;
    }

    public void finish(boolean failed)
    {
        epoch.finished(done(job, failed ? Status.CANCEL_STATUS : Status.OK_STATUS));
    }

    /** A receipt whose epoch the given signal owns, so the signal attributes its events and completions. */
    public static CleanRestartEpoch receipt(RestartJobFailureSignal signal, String target, boolean failed,
        Collection<String> restarted, Collection<String> stranded)
    {
        Object lock = new Object();
        IDtProject root = mock(IDtProject.class);
        when(root.getName()).thenReturn(target);
        Map<IDtProject, String> queue = new HashMap<>(Map.of(root, "UserStartedProjectCleanup"));
        CleanRestartEpoch epoch = signal.beginClean(target, lock, queue, queue::put);
        synchronized (lock)
        {
            epoch.claimRequest(null);
        }
        epoch.endBuild();
        Job job = Job.create("test restart", monitor -> {});
        epoch.transferred(job, Map.copyOf(queue));
        for (String name : restarted)
        {
            epoch.observed(name, job, ServiceState.STOPPED);
            epoch.observed(name, job, ServiceState.STARTED);
        }
        stranded.forEach(name -> epoch.observed(name, job, ServiceState.STOPPED));
        epoch.finished(done(job, failed ? Status.CANCEL_STATUS : Status.OK_STATUS));
        return epoch;
    }

    public static CleanRestartEpoch receipt(String target, boolean failed,
        Collection<String> restarted, Collection<String> stranded)
    {
        CleanRestartTestJob source = new CleanRestartTestJob(target);
        restarted.forEach(source::restarted);
        stranded.forEach(source::stopped);
        source.finish(failed);
        return source.epoch;
    }
}
