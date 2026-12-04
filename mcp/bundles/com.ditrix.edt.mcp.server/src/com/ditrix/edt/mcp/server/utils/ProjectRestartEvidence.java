// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

import com._1c.g5.v8.dt.core.lifecycle.ProjectContext;
import com._1c.g5.v8.dt.lifecycle.IServiceContextLifecycleListener;
import com._1c.g5.v8.dt.lifecycle.IServicesOrchestrator;
import com._1c.g5.v8.dt.lifecycle.ServiceState;
import com.ditrix.edt.mcp.server.Activator;

/**
 * Plugin-owned lifecycle journal. Evidence reads only recorded events for supplied project names:
 * no EDT locks, readiness/dependency discovery, waits or sleeps, even inside UI/BM reads.
 * <p>
 * Restarting a base in EDT also restarts its dependent extension contexts, so an extension has
 * its own lifecycle event. The observed fast-throw failure followed such an event by only 7 ms.
 * A read checks its requested project and its already captured settle base, when different;
 * without a captured base, its own name suffices without trying to resolve EDT dependencies.
 */
public final class ProjectRestartEvidence implements AutoCloseable
{
    /** Inclusive event age limit; measured with a monotonic clock in production. */
    static final long RECENT_EVENT_MS = 15_000L;

    private static final ThreadLocal<Function<String, String>> READ_EVIDENCE = new ThreadLocal<>();

    private final IServicesOrchestrator orchestrator;
    private final LongSupplier clock;
    private final AtomicReference<Map<String, Event>> events =
        new AtomicReference<>(new ConcurrentHashMap<>());
    private final AtomicLong lastCompactionMs;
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
        lastCompactionMs = new AtomicLong(clock.getAsLong());
        listener = (context, state) -> {
            Map<String, Event> current = events.get();
            if (current != null && context instanceof ProjectContext projectContext)
            {
                var project = projectContext.getProject();
                if (project != null && state != null)
                {
                    long now = clock.getAsLong();
                    current.put(project.getName(), new Event(state, now));
                    compact(current, now);
                }
            }
        };
        if (orchestrator != null)
        {
            orchestrator.addListener(listener);
        }
    }

    /**
     * Looks up a recorded lifecycle event without consulting EDT state or dependency membership.
     *
     * @param scopeProject a project name already known to the caller
     * @return a short lifecycle event reason, or null
     */
    public static String forProject(String scopeProject)
    {
        Activator activator = Activator.getDefault();
        ProjectRestartEvidence journal = activator == null ? null : activator.getProjectRestartEvidence();
        if (journal == null || scopeProject == null || scopeProject.isEmpty())
        {
            return null;
        }
        return journal.evidence(scopeProject);
    }

    /** Checks only supplied names; ConcurrentHashMap reads do not acquire EDT or map-write locks. */
    String evidence(String... projectNames)
    {
        for (String name : projectNames)
        {
            String recent = recentEvent(name);
            if (recent != null)
            {
                return recent;
            }
        }
        return null;
    }

    /** Captures names before dispatch; inner catches reuse them instead of resolving a base in EDT. */
    static Function<String, String> forRead(String requestedProject, String settleProject,
        Function<String, String> source)
    {
        return project -> {
            String reason = project == null || project.isEmpty() ? null : source.apply(project);
            if (reason == null && requestedProject != null && !requestedProject.isEmpty()
                && !Objects.equals(project, requestedProject))
            {
                reason = source.apply(requestedProject);
            }
            if (reason == null && settleProject != null && !settleProject.isEmpty()
                && !Objects.equals(project, settleProject) && !Objects.equals(requestedProject, settleProject))
            {
                reason = source.apply(settleProject);
            }
            return reason;
        };
    }

    /** Binds captured evidence on the actual host thread, restoring any enclosing read on exit. */
    static <T> T withReadEvidence(Function<String, String> evidence, Supplier<T> read)
    {
        Function<String, String> previous = READ_EVIDENCE.get();
        READ_EVIDENCE.set(evidence);
        try
        {
            return read.get();
        }
        finally
        {
            if (previous == null) { READ_EVIDENCE.remove(); }
            else { READ_EVIDENCE.set(previous); }
        }
    }

    /** The common classifier uses the dispatcher scope in inner catches, or the named project alone. */
    static String inReadScope(String project, Function<String, String> fallback)
    {
        Function<String, String> evidence = READ_EVIDENCE.get();
        return (evidence == null ? fallback : evidence).apply(project);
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
        return null;
    }

    /** Prunes on writes, at most once per window; compare-and-remove preserves concurrent replacements. */
    private void compact(Map<String, Event> current, long now)
    {
        long previous = lastCompactionMs.get();
        if (now - previous > RECENT_EVENT_MS && lastCompactionMs.compareAndSet(previous, now))
        {
            current.forEach((name, event) -> {
                if (now - event.atMs > RECENT_EVENT_MS)
                {
                    current.remove(name, event);
                }
            });
        }
    }

    @Override
    public void close()
    {
        // A callback already in flight can only update the retired map, never the closed journal.
        if (events.getAndSet(null) != null && orchestrator != null)
        {
            orchestrator.removeListener(listener);
        }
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
