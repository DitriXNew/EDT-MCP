// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

import com._1c.g5.v8.dt.core.lifecycle.ProjectContext;
import com._1c.g5.v8.dt.lifecycle.ILifecycleContext;
import com._1c.g5.v8.dt.lifecycle.ServiceState;
import com.ditrix.edt.mcp.server.Activator;

/**
 * One plugin-owned lifecycle journal, independent of orchestrator service replacements. It is plain
 * state with no listener or service to release; {@link RestartEvidenceSource} feeds it.
 * Evidence reads only recorded events for supplied project names:
 * no EDT locks, readiness/dependency discovery, waits or sleeps, even inside UI/BM reads.
 * <p>
 * Restarting a base in EDT also restarts its dependent extension contexts, so an extension has
 * its own lifecycle event. The observed fast-throw failure followed such an event by only 7 ms.
 * A dispatched read checks only its requested project and its already captured settle base,
 * when different, even if a module belongs to another project. Outside a dispatcher, the supplied
 * project name alone is checked without trying to resolve EDT dependencies.
 */
public final class ProjectRestartEvidence implements AutoCloseable
{
    /** Inclusive event age limit; measured with a monotonic clock in production. */
    static final long RECENT_EVENT_MS = 15_000L;

    private static final ThreadLocal<Function<String, String>> READ_EVIDENCE = new ThreadLocal<>();

    private final LongSupplier clock;
    private final AtomicReference<Map<String, Event>> events =
        new AtomicReference<>(new ConcurrentHashMap<>());
    private final AtomicLong lastCompactionMs;

    /** Creates an empty journal on the monotonic production clock. */
    public ProjectRestartEvidence()
    {
        this(() -> TimeUnit.NANOSECONDS.toMillis(System.nanoTime()));
    }

    /** Clock seam for deterministic window tests. */
    ProjectRestartEvidence(LongSupplier clock)
    {
        this.clock = clock;
        lastCompactionMs = new AtomicLong(clock.getAsLong());
    }

    /**
     * Records one lifecycle callback. Only project contexts with a state are kept; a closed journal
     * ignores the call. The journal owns no listener: {@link RestartEvidenceSource} delivers events.
     *
     * @param context the lifecycle context reported by the orchestrator
     * @param state the reported state
     */
    public void record(ILifecycleContext context, ServiceState state)
    {
        Map<String, Event> current = events.get();
        if (current != null && state != null && context instanceof ProjectContext projectContext)
        {
            var project = projectContext.getProject();
            if (project != null)
            {
                long now = clock.getAsLong();
                current.put(project.getName(), new Event(state, now));
                compact(current, now);
            }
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

    /** Captures the only eligible names; an inner module's owner cannot widen the dispatch scope. */
    static Function<String, String> forRead(String requestedProject, String settleProject,
        Function<String, String> source)
    {
        return project -> {
            String reason = requestedProject == null || requestedProject.isEmpty()
                ? null : source.apply(requestedProject);
            if (reason == null && settleProject != null && !settleProject.isEmpty()
                && !Objects.equals(requestedProject, settleProject))
            {
                reason = source.apply(settleProject);
            }
            return reason;
        };
    }

    /** Runs with already captured requested/base names, without discovering EDT state inside the read. */
    public static <T> T withReadScope(String requestedProject, String settleProject, Supplier<T> read)
    {
        return withReadEvidence(forRead(requestedProject, settleProject,
            ProjectRestartEvidence::forProject), read);
    }

    /**
     * Captures this read's evidence before crossing a host boundary. Each invocation installs it
     * on the executing thread and restores that thread's previous scope, including on failure.
     * A missing caller scope also masks an unrelated scope already present on the host thread.
     */
    public static Consumer<Runnable> propagateReadScope(Consumer<Runnable> host)
    {
        Function<String, String> evidence = READ_EVIDENCE.get();
        return work -> host.accept(() -> withReadEvidence(evidence, () -> { work.run(); return null; }));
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

    /** Invalidates the recorded events; idempotent, and a late {@link #record} cannot repopulate them. */
    @Override
    public void close()
    {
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
