// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;

import java.util.List;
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

    /** Reads the journal for owner tests in the parent package without a live Activator. */
    public static String evidence(ProjectRestartEvidence journal, String projectName)
    {
        return journal.evidence(projectName);
    }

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

    /** Records listener identity and multiplicity, including registration racing with shutdown. */
    public static final class Orchestrator implements IServicesOrchestrator
    {
        private final List<IServiceContextLifecycleListener> added = new CopyOnWriteArrayList<>();
        private final List<IServiceContextLifecycleListener> removed = new CopyOnWriteArrayList<>();
        private final Runnable onAdd;
        public final AtomicInteger removeFailures = new AtomicInteger();
        public final AtomicInteger removeAttempts = new AtomicInteger();

        public Orchestrator() { this(() -> { }); }

        public Orchestrator(Runnable onAdd) { this.onAdd = onAdd; }

        @Override
        public void addListener(IServiceContextLifecycleListener listener)
        {
            added.add(listener);
            onAdd.run();
        }

        @Override
        public void removeListener(IServiceContextLifecycleListener listener)
        {
            removeAttempts.incrementAndGet();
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

        public void assertRemovedOnce() { assertEquals(List.of(listener()), removed); }

        @Override
        public void startServices(ILifecycleContext context, IProgressMonitor monitor) { throw new AssertionError(); }

        @Override
        public void stopServices(ILifecycleContext context, IProgressMonitor monitor) { throw new AssertionError(); }

        @Override
        public boolean isInfrastructureReady() { throw new AssertionError(); }
    }
}
