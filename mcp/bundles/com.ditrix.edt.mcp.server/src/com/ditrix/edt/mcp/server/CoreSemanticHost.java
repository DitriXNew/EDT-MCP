// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiFunction;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IProgressMonitor;
import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceRegistration;
import org.osgi.util.tracker.ServiceTracker;

import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.bsl.model.Module;
import com.ditrix.edt.mcp.server.semantic.api.SemanticHost;
import com.ditrix.edt.mcp.server.semantic.api.SemanticJobSource;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService;
import com.ditrix.edt.mcp.server.utils.BmModelResolver;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.BslModuleUtils;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.utils.SemanticJobs;

/** Owns the optional service connection and its registrations for one core lifetime. */
final class CoreSemanticHost implements SemanticHost, AutoCloseable
{
    private final HeadlessLifetime lifetime;
    private final boolean ownsLifetime;
    private final ServiceTracker<SemanticSearchService, SemanticSearchService> tracker;
    private final List<Registration> registrations = new ArrayList<>();
    private ServiceRegistration<SemanticHost> service;
    private boolean closed;

    CoreSemanticHost(BundleContext context, HeadlessLifetime headless)
    {
        ownsLifetime = headless == null;
        lifetime = ownsLifetime ? new HeadlessLifetime(Duration.ZERO, () -> { }) : headless;
        tracker = new ServiceTracker<>(context, SemanticSearchService.class, null);
        try { tracker.open(); }
        catch (RuntimeException | Error e) {
            if (ownsLifetime) { lifetime.close(); }
            throw e;
        }
    }

    void publish(BundleContext context) { service = context.registerService(SemanticHost.class, this, null); }

    SemanticSearchService searchService() { return tracker.getService(); }

    private static IProject project(String projectName)
    {
        var context = ProjectContext.of(projectName);
        if (!context.isOpen()) { throw new IllegalArgumentException(ProjectContext.notFoundMessage(projectName)); }
        return context.project();
    }

    @Override public <T> T readBatch(String projectName, String taskName,
        BiFunction<IBmTransaction, IProgressMonitor, T> read)
    {
        var resolved = BmModelResolver.resolve(project(projectName));
        if (!resolved.isAvailable())
        {
            throw new IllegalStateException("BM model unavailable for '" + projectName + "'; wait until EDT is ready and retry.");
        }
        return BmTransactions.read(resolved.getModel(), taskName, read::apply);
    }

    @Override public Module loadModule(String projectName, String modulePath)
    {
        return BslModuleUtils.loadModule(project(projectName), modulePath);
    }

    @Override public Kind kind() { return HostKind.current() == HostKind.HEADLESS ? Kind.HEADLESS : Kind.GUI; }

    @Override public synchronized Registration registerJobSource(SemanticJobSource source)
    {
        ensureOpen();
        return remember(SemanticJobs.register(source));
    }

    @Override public synchronized Registration acquireLease(Duration maximumDuration, Runnable onExpiry)
    {
        ensureOpen();
        return remember(lifetime.boundedLease(maximumDuration, onExpiry)::close);
    }

    @Override public synchronized Registration registerPreDrain(Runnable callback)
    {
        ensureOpen();
        return remember(lifetime.registerPreDrain(callback)::close);
    }

    private void ensureOpen()
    {
        if (closed) { throw new IllegalStateException("Semantic host is stopping"); }
    }

    private Registration remember(Registration registration)
    {
        registrations.add(registration);
        return () -> {
            synchronized (this) {
                if (!registrations.remove(registration)) { return; }
            }
            registration.close();
        };
    }

    @Override public void close()
    {
        List<Registration> pending;
        synchronized (this) {
            if (closed) { return; }
            closed = true;
            pending = List.copyOf(registrations);
            registrations.clear();
        }
        try {
            if (service != null) { service.unregister(); }
        } finally {
            try { tracker.close(); }
            finally {
                for (var registration : pending) {
                    try { registration.close(); }
                    catch (RuntimeException e) { Activator.logError("Cannot close semantic host registration", e); }
                }
                if (ownsLifetime) { lifetime.close(); }
            }
        }
    }
}
