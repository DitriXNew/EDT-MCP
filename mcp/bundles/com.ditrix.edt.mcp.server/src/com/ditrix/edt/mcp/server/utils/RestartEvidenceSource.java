// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceReference;
import org.osgi.util.tracker.ServiceTracker;
import org.osgi.util.tracker.ServiceTrackerCustomizer;

import com.ditrix.edt.mcp.server.host.Log;
import com._1c.g5.v8.dt.lifecycle.IServiceContextLifecycleListener;
import com._1c.g5.v8.dt.lifecycle.IServicesOrchestrator;

/**
 * The single owner of everything the restart journal holds outside itself: the orchestrator service
 * tracker and, per tracked service, one {@link Attachment} that pairs the OSGi service use with the
 * lifecycle listener registered on that service instance. EDT offers no listener registration that
 * the framework removes on its own, so every path below ends in {@link Attachment#retire()}.
 * <p>
 * Invariants:
 * <ul>
 * <li>An attachment is owned (in {@link #attachments}) from before {@code addListener} until both its
 * listener is removed and its service use is released; nothing else can forget it.</li>
 * <li>The service use is released only after the listener was removed, so a retried removal never
 * runs on an instance this bundle has already given back.</li>
 * <li>The tracker tracks an attachment only while its listener is registered. A failed add is rolled
 * back and reported as not tracked, so a later service event attaches again.</li>
 * <li>{@link #close()} never throws and visits every attachment; what could not be released stays
 * owned, records nothing more, and is retried by the next tracker arrival or {@code close()}.</li>
 * <li>No orchestrator or framework call runs under this class's lock, and no thread waits for another:
 * a retirement requested while one is in flight is handed to the thread already inside.</li>
 * </ul>
 * An instance serves one activation: after {@link #close()} it never attaches again.
 */
public final class RestartEvidenceSource implements AutoCloseable
{
    /**
     * A step of bundle activation or shutdown that runs around this source.
     *
     * @param <E> the checked failure the step may raise
     */
    @FunctionalInterface
    public interface Step<E extends Exception>
    {
        /** Runs the step. */
        void run() throws E;
    }

    private enum Phase
    {
        /** {@code addListener} is in flight on the thread that created the attachment. */
        ADDING,
        /** No thread is inside; registered when not muted, awaiting a retry when muted. */
        IDLE,
        /** One thread is removing the listener and releasing the service use. */
        RETIRING,
        /** Listener removed and service use released; no longer owned. */
        RELEASED
    }

    private final Object lock = new Object();
    private final ProjectRestartEvidence journal;
    private final Set<Attachment> attachments = new LinkedHashSet<>();
    private final AtomicReference<ProjectRestartEvidence> published = new AtomicReference<>();
    private ServiceTracker<IServicesOrchestrator, Attachment> tracker;
    private boolean started;
    private boolean stopped;

    /** Creates a source with an empty journal; nothing is tracked until {@link #start}. */
    public RestartEvidenceSource()
    {
        this(new ProjectRestartEvidence());
    }

    /** Journal seam for deterministic clock tests. */
    RestartEvidenceSource(ProjectRestartEvidence journal)
    {
        this.journal = journal;
    }

    /** @return the journal between {@link #start} and {@link #close}, else null; takes no lock */
    public ProjectRestartEvidence current()
    {
        return published.get();
    }

    /**
     * Publishes the journal and tracks every present and future orchestrator service. A second call,
     * or a call after {@link #close()}, does nothing. A failure to open the tracker is rolled back
     * with {@link #close()} before it propagates.
     *
     * @param context the bundle context that owns the service uses
     */
    public void start(BundleContext context)
    {
        synchronized (lock)
        {
            if (started || stopped) { return; }
            started = true;
            published.set(journal);
        }
        var created = new ServiceTracker<>(context, IServicesOrchestrator.class, new Customizer(context));
        boolean opened = false;
        try
        {
            created.open();
            opened = true;
        }
        finally
        {
            if (!opened)
            {
                closeTracker(created);
                close();
            }
        }
        boolean retire;
        synchronized (lock)
        {
            retire = stopped;
            if (!retire) { tracker = created; }
        }
        // close() ran while the tracker was opening: it could not see this tracker, so close it here.
        if (retire) { closeTracker(created); }
    }

    /**
     * Starts this source and then runs the rest of the activation. A failed bundle activation never
     * reaches the activator's {@code stop}, and the framework releases service uses but not a
     * listener registered directly on the orchestrator, so any failure closes this source before the
     * original failure propagates unchanged.
     *
     * @param <E> the checked failure of the remaining steps
     * @param context the bundle context that owns the service uses
     * @param remainingActivation the activation steps that follow, which may throw
     * @throws E the failure of the remaining steps, after this source was closed
     */
    public <E extends Exception> void startThen(BundleContext context, Step<E> remainingActivation) throws E
    {
        boolean activated = false;
        try
        {
            start(context);
            remainingActivation.run();
            activated = true;
        }
        finally
        {
            if (!activated) { close(); }
        }
    }

    /**
     * Runs earlier shutdown steps and closes this source whether or not they fail; their failure
     * propagates unchanged because {@link #close()} never throws.
     *
     * @param <E> the checked failure of the earlier steps
     * @param earlierShutdown the shutdown steps that precede this source, which may throw
     * @throws E the failure of the earlier steps, after this source was closed
     */
    public <E extends Exception> void closeAfter(Step<E> earlierShutdown) throws E
    {
        try
        {
            earlierShutdown.run();
        }
        finally
        {
            close();
        }
    }

    /**
     * Stops publication, invalidates the journal, closes the tracker and retires every attachment.
     * Never throws; repeated calls retry whatever an earlier call could not release.
     */
    @Override
    public void close()
    {
        ServiceTracker<IServicesOrchestrator, Attachment> retired;
        synchronized (lock)
        {
            stopped = true;
            published.set(null);
            retired = tracker;
            tracker = null;
        }
        journal.close();
        if (retired != null) { closeTracker(retired); }
        // Also covers what the tracker no longer tracks: pending removals and adds still in flight.
        owned(false).forEach(Attachment::retire);
    }

    private List<Attachment> owned(boolean pendingOnly)
    {
        synchronized (lock)
        {
            List<Attachment> result = new ArrayList<>();
            for (Attachment attachment : attachments)
            {
                if (!pendingOnly || attachment.muted) { result.add(attachment); }
            }
            return result;
        }
    }

    private static void closeTracker(ServiceTracker<IServicesOrchestrator, Attachment> tracker)
    {
        try
        {
            tracker.close();
        }
        catch (RuntimeException | Error e)
        {
            warn("Could not close restart evidence service tracker", e); //$NON-NLS-1$
        }
    }

    /** Cleanup must reach every attachment, so a failing log sink cannot abort it. */
    private static void warn(String message, Throwable error)
    {
        try
        {
            Log.warning(message, error);
        }
        catch (RuntimeException | Error e) // NOSONAR nothing left to report to; the caller's state transition must complete
        {
            // Nothing left to report to; the caller's state transition still has to complete.
        }
    }

    private final class Customizer implements ServiceTrackerCustomizer<IServicesOrchestrator, Attachment>
    {
        private final BundleContext context;

        Customizer(BundleContext context)
        {
            this.context = context;
        }

        @Override
        public Attachment addingService(ServiceReference<IServicesOrchestrator> reference)
        {
            // A service event is the only moment before shutdown to retry an earlier failed removal.
            owned(true).forEach(Attachment::retire);
            IServicesOrchestrator service;
            try
            {
                service = context.getService(reference);
            }
            catch (RuntimeException | Error e)
            {
                warn("Could not obtain restart evidence service", e); //$NON-NLS-1$
                return null;
            }
            if (service == null) { return null; }
            var attachment = new Attachment(context, reference, service);
            // Null leaves the reference untracked, so its next service event attaches again.
            return attachment.attach() ? attachment : null;
        }

        @Override
        public void modifiedService(ServiceReference<IServicesOrchestrator> reference, Attachment attachment)
        {
            // Only registered attachments are tracked, and properties do not replace the instance.
        }

        @Override
        public void removedService(ServiceReference<IServicesOrchestrator> reference, Attachment attachment)
        {
            attachment.retire();
        }
    }

    /** One service use plus the one listener registered on that service instance. */
    private final class Attachment
    {
        private final BundleContext context;
        private final ServiceReference<IServicesOrchestrator> reference;
        private final IServicesOrchestrator service;
        /** Its own identity per attachment, so removal can never detach another attachment. */
        private final IServiceContextLifecycleListener listener;
        private Phase phase = Phase.ADDING;
        /** Set once retirement is requested; a listener that is still registered records nothing. */
        private volatile boolean muted;
        /** A retirement was requested while another thread was inside; that thread tries once more. */
        private boolean again;
        /** Touched only by the thread that holds ADDING or RETIRING. */
        private boolean listenerRemoved;

        Attachment(BundleContext context, ServiceReference<IServicesOrchestrator> reference,
            IServicesOrchestrator service)
        {
            this.context = context;
            this.reference = reference;
            this.service = service;
            listener = (lifecycleContext, state) -> {
                if (!muted) { journal.record(lifecycleContext, state); }
            };
        }

        /** @return true when the listener is registered; false when this attachment was retired instead */
        boolean attach()
        {
            boolean skip;
            synchronized (lock)
            {
                skip = stopped;
                // Owned before addListener: it may register the callback and then throw.
                attachments.add(this);
            }
            boolean added = false;
            if (skip)
            {
                // Never offered to the service; only the service use has to be released.
                listenerRemoved = true;
            }
            else
            {
                try
                {
                    service.addListener(listener);
                    added = true;
                }
                catch (RuntimeException | Error e)
                {
                    warn("Could not attach restart evidence listener; rolling back", e); //$NON-NLS-1$
                }
            }
            synchronized (lock)
            {
                if (added && !muted)
                {
                    phase = Phase.IDLE;
                    return true;
                }
                // Failed add, or retirement requested while adding: this thread does the cleanup.
                muted = true;
                again = false;
                phase = Phase.RETIRING;
            }
            release();
            return false;
        }

        /** Requests removal and release; safe to repeat, never throws, never waits for another thread. */
        void retire()
        {
            synchronized (lock)
            {
                muted = true;
                if (phase == Phase.RELEASED) { return; }
                if (phase != Phase.IDLE)
                {
                    again = true;
                    return;
                }
                again = false;
                phase = Phase.RETIRING;
            }
            release();
        }

        /** Runs on the thread that set RETIRING; every request is followed by a full attempt. */
        private void release()
        {
            while (true)
            {
                boolean released = false;
                try
                {
                    if (!listenerRemoved)
                    {
                        service.removeListener(listener);
                        listenerRemoved = true;
                    }
                    // Only now: a factory-backed instance may be disposed by its last unget.
                    context.ungetService(reference);
                    released = true;
                }
                catch (RuntimeException | Error e)
                {
                    warn(listenerRemoved
                        ? "Could not release restart evidence service; will retry" //$NON-NLS-1$
                        : "Could not detach restart evidence listener; will retry", e); //$NON-NLS-1$
                }
                synchronized (lock)
                {
                    if (released)
                    {
                        phase = Phase.RELEASED;
                        attachments.remove(this);
                        return;
                    }
                    if (!again)
                    {
                        phase = Phase.IDLE;
                        return;
                    }
                    again = false;
                }
            }
        }
    }
}
