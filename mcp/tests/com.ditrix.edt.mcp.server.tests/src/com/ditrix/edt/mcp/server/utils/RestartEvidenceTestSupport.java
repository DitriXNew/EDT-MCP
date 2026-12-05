// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;

import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IProgressMonitor;

import com._1c.g5.v8.dt.core.lifecycle.ProjectContext;
import com._1c.g5.v8.dt.core.platform.IDtProject;
import com._1c.g5.v8.dt.lifecycle.ILifecycleContext;
import com._1c.g5.v8.dt.lifecycle.IServiceContextLifecycleListener;
import com._1c.g5.v8.dt.lifecycle.IServicesOrchestrator;

/** Handwritten EDT fixtures avoid generating mocks in Mockito's OSGi class loader. */
public final class RestartEvidenceTestSupport
{
    private RestartEvidenceTestSupport() { }

    public static ProjectContext context(String name)
    {
        return new ProjectContext(new IDtProject()
        {
            @Override
            public String getName() { return name; }

            @Override
            public String getId() { return null; }

            @Override
            public String getType() { return null; }

            @Override
            public IProject getWorkspaceProject() { return null; }
        });
    }

    /** Records listener identity and multiplicity, with scripted add/remove failures and hooks. */
    public static final class Orchestrator implements IServicesOrchestrator
    {
        private final List<IServiceContextLifecycleListener> added = new CopyOnWriteArrayList<>();
        private final List<IServiceContextLifecycleListener> removed = new CopyOnWriteArrayList<>();
        private final Runnable onAdd;
        /** Each pending failure registers the listener and then throws, like a half-done add. */
        public final AtomicInteger addFailures = new AtomicInteger();
        public final AtomicInteger removeFailures = new AtomicInteger();
        public final AtomicInteger removeAttempts = new AtomicInteger();
        /** Runs at the start of every removal attempt, before a scripted failure. */
        public volatile Runnable onRemove = () -> { };

        public Orchestrator() { this(() -> { }); }

        public Orchestrator(Runnable onAdd) { this.onAdd = onAdd; }

        @Override
        public void addListener(IServiceContextLifecycleListener listener)
        {
            added.add(listener);
            onAdd.run();
            if (addFailures.getAndUpdate(value -> Math.max(0, value - 1)) > 0)
            {
                throw new IllegalStateException("listener registration failed"); //$NON-NLS-1$
            }
        }

        @Override
        public void removeListener(IServiceContextLifecycleListener listener)
        {
            removeAttempts.incrementAndGet();
            onRemove.run();
            if (removeFailures.getAndUpdate(value -> Math.max(0, value - 1)) > 0)
            {
                throw new IllegalStateException("listener removal failed"); //$NON-NLS-1$
            }
            removed.add(listener);
        }

        public IServiceContextLifecycleListener listener()
        {
            assertEquals(1, added.size());
            return added.get(0);
        }

        /** @return the most recently offered listener, when several adds were attempted */
        public IServiceContextLifecycleListener lastListener() { return added.get(added.size() - 1); }

        public int addAttempts() { return added.size(); }

        public void assertNeverAdded() { assertEquals(List.of(), added); }

        public void assertNotRemoved() { assertEquals(List.of(), removed); }

        public void assertRemovedOnce() { assertEquals(List.of(listener()), removed); }

        /** Every listener ever offered, including by a failed add, was removed exactly once. */
        public void assertEachRemovedOnce()
        {
            assertEquals(added.size(), removed.size());
            assertEquals(Set.copyOf(added), Set.copyOf(removed));
        }

        @Override
        public void startServices(ILifecycleContext context, IProgressMonitor monitor) { throw new AssertionError(); }

        @Override
        public void stopServices(ILifecycleContext context, IProgressMonitor monitor) { throw new AssertionError(); }

        @Override
        public boolean isInfrastructureReady() { throw new AssertionError(); }
    }
}
