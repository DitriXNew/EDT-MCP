// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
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
 * One plugin-owned lifecycle journal, independent of orchestrator service replacements.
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
    private final Set<ListenerRegistration> registrations = new LinkedHashSet<>();

    /**
     * Creates the journal and optionally attaches its first service listener.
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
        this.clock = clock;
        lastCompactionMs = new AtomicLong(clock.getAsLong());
        if (orchestrator != null) { attach(orchestrator); }
    }

    /**
     * Attaches a service to this journal without replacing recorded events. Registration and
     * removal run outside the journal monitor; shutdown also detaches registrations still in flight.
     * Failed adds are rolled back and logged; failed removals remain owned for the next close.
     *
     * @param orchestrator the service to observe
     * @return a handle that retries failed detachment, preserving journal events
     */
    public ListenerRegistration attach(IServicesOrchestrator orchestrator)
    {
        var registration = new ListenerRegistration(orchestrator);
        synchronized (this)
        {
            if (events.get() == null)
            {
                registration.adding = false;
                registration.closed = true;
                registration.detachRequested = true;
                return registration;
            }
            // Own the handle before addListener: it may register the callback and then throw.
            registrations.add(registration);
        }
        try
        {
            orchestrator.addListener(registration.listener);
        }
        catch (RuntimeException | Error e)
        {
            registration.detachRequested = true;
            Log.warning("Could not attach restart evidence listener; rolling back registration", e); //$NON-NLS-1$
        }
        finally
        {
            synchronized (registration) { registration.adding = false; }
            if (registration.detachRequested || events.get() == null) { registration.close(); }
        }
        return registration;
    }

    /** A service attachment has its own listener identity and never owns the journal's events. */
    public final class ListenerRegistration implements AutoCloseable
    {
        private final IServicesOrchestrator orchestrator;
        private boolean adding = true;
        private boolean removing;
        private boolean closed;
        private volatile boolean detachRequested;
        private final IServiceContextLifecycleListener listener = (context, state) -> {
            Map<String, Event> current = events.get();
            if (!detachRequested && current != null && context instanceof ProjectContext projectContext)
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

        private ListenerRegistration(IServicesOrchestrator orchestrator)
        {
            this.orchestrator = orchestrator;
        }

        @Override
        public void close()
        {
            synchronized (this)
            {
                detachRequested = true;
                // An in-flight add performs its own cleanup when it returns; never wait for it.
                if (adding || removing || closed) { return; }
                removing = true;
            }
            boolean removed = false;
            try
            {
                orchestrator.removeListener(listener);
                removed = true;
            }
            catch (RuntimeException | Error e)
            {
                Log.warning("Could not detach restart evidence listener; close will retry", e); //$NON-NLS-1$
            }
            finally
            {
                synchronized (this)
                {
                    removing = false;
                    closed = removed;
                }
                if (removed)
                {
                    synchronized (ProjectRestartEvidence.this) { registrations.remove(this); }
                }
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

    /** Invalidates events immediately, visiting every listener and retaining failed removals for retry. */
    @Override
    public void close()
    {
        List<ListenerRegistration> retired;
        synchronized (this)
        {
            // A callback already in flight can only update the retired map, never the closed journal.
            events.set(null);
            retired = List.copyOf(registrations);
            // Only successful individual removals release handles; repeated close retries the rest.
        }
        retired.forEach(ListenerRegistration::close);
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
