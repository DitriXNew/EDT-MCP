// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;

import com._1c.g5.v8.dt.core.lifecycle.ProjectContext;
import com._1c.g5.v8.dt.lifecycle.IServiceContextLifecycleListener;
import com._1c.g5.v8.dt.lifecycle.IServicesOrchestrator;
import com._1c.g5.v8.dt.lifecycle.ServiceState;
import com.ditrix.edt.mcp.server.Activator;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker.ProjectState;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker.SearchDependenciesResult;

/** Plugin-owned lifecycle journal and non-waiting, project-scoped restart evidence. */
public final class ProjectRestartEvidence implements AutoCloseable
{
    /** Inclusive event age limit; measured with a monotonic clock in production. */
    static final long RECENT_EVENT_MS = 15_000L;

    private final IServicesOrchestrator orchestrator;
    private final LongSupplier clock;
    private final AtomicReference<Map<String, Event>> events =
        new AtomicReference<>(new ConcurrentHashMap<>());
    private final IServiceContextLifecycleListener listener;

    /**
     * Registers the permanent journal when the service is available.
     *
     * @param orchestrator the service, or null for an empty event source
     */
    public ProjectRestartEvidence(IServicesOrchestrator orchestrator)
    {
        this(orchestrator, () -> TimeUnit.NANOSECONDS.toMillis(System.nanoTime()));
    }

    /** Registration and clock seam for deterministic lifecycle tests. */
    ProjectRestartEvidence(IServicesOrchestrator orchestrator, LongSupplier clock)
    {
        this.orchestrator = orchestrator;
        this.clock = clock;
        listener = (context, state) -> {
            Map<String, Event> current = events.get();
            if (current != null && context instanceof ProjectContext projectContext)
            {
                var project = projectContext.getProject();
                if (project != null && state != null)
                {
                    current.put(project.getName(), new Event(state, clock.getAsLong()));
                }
            }
        };
        if (orchestrator != null)
        {
            orchestrator.addListener(listener);
        }
    }

    /**
     * Probes the read's settle scope once, without waiting or registering temporary listeners.
     * Unavailable services and undetermined membership alone are not evidence of a restart.
     *
     * @param scopeProject the settle base (whose scope includes its dependents)
     * @return a short event/state reason, or null
     */
    public static String forProject(String scopeProject)
    {
        Activator activator = Activator.getDefault();
        ProjectRestartEvidence journal = activator == null ? null : activator.getProjectRestartEvidence();
        if (journal == null || scopeProject == null || scopeProject.isEmpty())
        {
            return null;
        }
        String recent = journal.recentEvent(scopeProject);
        if (recent != null)
        {
            return recent;
        }
        try
        {
            return journal.evidence(scopeProject, ProjectStateChecker.awaitSearchScopeReady(scopeProject, 0L));
        }
        catch (RuntimeException e)
        {
            // A failed probe is not independent evidence. Preserve the original failure's severity.
            return null;
        }
    }

    /** Uses the same captured membership/readiness as the search-scope settle. */
    String evidence(String scopeProject, SearchDependenciesResult snapshot)
    {
        Set<String> scope = new LinkedHashSet<>();
        scope.add(scopeProject);
        scope.addAll(snapshot.getProjectNames());
        for (String name : scope)
        {
            String recent = recentEvent(name);
            if (recent != null)
            {
                return recent;
            }
        }
        for (Map.Entry<String, ProjectState> entry : snapshot.getReadiness().entrySet())
        {
            if (entry.getValue() != ProjectState.READY && entry.getValue() != ProjectState.UNKNOWN)
            {
                return "project '" + entry.getKey() + "' is not ready (" //$NON-NLS-1$ //$NON-NLS-2$
                    + entry.getValue().getValue() + ")"; //$NON-NLS-1$
            }
        }
        return null;
    }

    private String recentEvent(String projectName)
    {
        Map<String, Event> current = events.get();
        Event event = current == null || projectName == null ? null : current.get(projectName);
        if (event == null)
        {
            return null;
        }
        long age = clock.getAsLong() - event.atMs;
        if (age >= 0L && age <= RECENT_EVENT_MS)
        {
            return "project '" + projectName + "' lifecycle " + event.state //$NON-NLS-1$ //$NON-NLS-2$
                + " " + age + " ms ago"; //$NON-NLS-1$ //$NON-NLS-2$
        }
        current.remove(projectName, event);
        return null;
    }

    @Override
    public void close()
    {
        // A callback already in flight can only update the retired map, never the closed journal.
        if (orchestrator != null && events.get() != null)
        {
            orchestrator.removeListener(listener);
        }
        events.set(null);
    }

    private static final class Event
    {
        final ServiceState state;
        final long atMs;

        Event(ServiceState state, long atMs)
        {
            this.state = state;
            this.atMs = atMs;
        }
    }
}
