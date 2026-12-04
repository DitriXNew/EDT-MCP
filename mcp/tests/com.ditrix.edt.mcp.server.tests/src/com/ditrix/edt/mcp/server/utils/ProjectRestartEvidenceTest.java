// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import org.eclipse.core.resources.IProject;
import org.junit.Test;
import org.mockito.ArgumentCaptor;

import com._1c.g5.v8.dt.core.lifecycle.ProjectContext;
import com._1c.g5.v8.dt.core.platform.IDtProject;
import com._1c.g5.v8.dt.lifecycle.IServiceContextLifecycleListener;
import com._1c.g5.v8.dt.lifecycle.IServicesOrchestrator;
import com._1c.g5.v8.dt.lifecycle.ServiceState;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker.ProjectState;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker.SearchDependenciesResult;

/** Deterministic evidence scope, clock, and listener-lifetime regressions. */
public class ProjectRestartEvidenceTest
{
    private final IServicesOrchestrator orchestrator = mock(IServicesOrchestrator.class);
    private final AtomicLong now = new AtomicLong(1_000L);

    private IServiceContextLifecycleListener listener()
    {
        var capture = ArgumentCaptor.forClass(IServiceContextLifecycleListener.class);
        verify(orchestrator).addListener(capture.capture());
        return capture.getValue();
    }

    private static ProjectContext context(String name)
    {
        IDtProject project = mock(IDtProject.class);
        when(project.getName()).thenReturn(name);
        return new ProjectContext(project);
    }

    private static SearchDependenciesResult snapshot(Map<String, ProjectState> states)
    {
        List<IProject> projects = states.keySet().stream().map(name -> {
            IProject project = mock(IProject.class);
            when(project.getName()).thenReturn(name);
            return project;
        }).toList();
        return SearchDependenciesResult.determined(projects, List.of(), states);
    }

    @Test
    public void stoppedAndStartedEventsSurviveUntilTheInclusiveDeadline()
    {
        try (var journal = new ProjectRestartEvidence(orchestrator, now::get))
        {
            var listener = listener();
            listener.contextStateChanged(context("Base"), ServiceState.STOPPED); //$NON-NLS-1$
            now.addAndGet(7L);
            String stopped = journal.evidence("Base", SearchDependenciesResult.undetermined()); //$NON-NLS-1$
            assertTrue(stopped, stopped.contains("STOPPED 7 ms ago")); //$NON-NLS-1$
            listener.contextStateChanged(context("Base"), ServiceState.STARTED); //$NON-NLS-1$
            now.addAndGet(15_000L);
            String boundary = journal.evidence("Base", SearchDependenciesResult.undetermined()); //$NON-NLS-1$
            assertTrue(boundary, boundary.contains("STARTED 15000 ms ago")); //$NON-NLS-1$
            now.incrementAndGet();
            assertNull(journal.evidence("Base", SearchDependenciesResult.undetermined())); //$NON-NLS-1$
        }
    }

    @Test
    public void eventsAreScopedToTheBaseAndItsCapturedDependents()
    {
        try (var journal = new ProjectRestartEvidence(orchestrator, now::get))
        {
            var listener = listener();
            listener.contextStateChanged(context("Other"), ServiceState.STARTED); //$NON-NLS-1$
            var scope = snapshot(Map.of("Base", ProjectState.READY, //$NON-NLS-1$
                "Ext", ProjectState.READY)); //$NON-NLS-1$
            assertNull(journal.evidence("Base", scope)); //$NON-NLS-1$
            listener.contextStateChanged(context("Ext"), ServiceState.STOPPED); //$NON-NLS-1$
            String dependent = journal.evidence("Base", scope); //$NON-NLS-1$
            assertTrue(dependent, dependent.contains("'Ext' lifecycle STOPPED")); //$NON-NLS-1$
        }
    }

    @Test
    public void baseEventCoversAnExtensionReadThatSettlesItsBase()
    {
        try (var journal = new ProjectRestartEvidence(orchestrator, now::get))
        {
            listener().contextStateChanged(context("Base"), ServiceState.STARTED); //$NON-NLS-1$
            var scope = snapshot(Map.of("Base", ProjectState.READY, //$NON-NLS-1$
                "Ext", ProjectState.READY)); //$NON-NLS-1$
            assertNotNull(journal.evidence("Base", scope)); //$NON-NLS-1$
            assertNull(journal.evidence("Unrelated", SearchDependenciesResult.undetermined())); //$NON-NLS-1$
        }
    }

    @Test
    public void currentDependentNonReadinessIsEvidenceWithoutAnyEvent()
    {
        try (var journal = new ProjectRestartEvidence(null, now::get))
        {
            var scope = snapshot(Map.of("Base", ProjectState.READY, //$NON-NLS-1$
                "Ext", ProjectState.BUILDING)); //$NON-NLS-1$
            String reason = journal.evidence("Base", scope); //$NON-NLS-1$
            assertTrue(reason, reason.contains("'Ext' is not ready (building)")); //$NON-NLS-1$
        }
    }

    @Test
    public void missingOrchestratorAndUnknownStateDoNotInventEvidence()
    {
        try (var journal = new ProjectRestartEvidence(null, now::get))
        {
            assertNull(journal.evidence("Base", SearchDependenciesResult.undetermined())); //$NON-NLS-1$
            assertNull(journal.evidence("Base", //$NON-NLS-1$
                snapshot(Map.of("Base", ProjectState.UNKNOWN)))); //$NON-NLS-1$
            assertNull(journal.evidence("Base", //$NON-NLS-1$
                snapshot(Map.of("Base", ProjectState.READY)))); //$NON-NLS-1$
        }
    }

    @Test
    public void nonProjectAndNullStateEventsAreIgnored()
    {
        try (var journal = new ProjectRestartEvidence(orchestrator, now::get))
        {
            var listener = listener();
            listener.contextStateChanged(null, ServiceState.STARTED);
            listener.contextStateChanged(mock(com._1c.g5.v8.dt.lifecycle.ILifecycleContext.class),
                ServiceState.STARTED);
            listener.contextStateChanged(context("Base"), null); //$NON-NLS-1$
            assertNull(journal.evidence("Base", SearchDependenciesResult.undetermined())); //$NON-NLS-1$
        }
    }

    @Test
    public void closeRemovesListenerOnceAndLateCallbacksCannotRepopulateJournal()
    {
        var journal = new ProjectRestartEvidence(orchestrator, now::get);
        var listener = listener();
        listener.contextStateChanged(context("Base"), ServiceState.STARTED); //$NON-NLS-1$
        journal.close();
        journal.close();
        verify(orchestrator, times(1)).removeListener(listener);
        listener.contextStateChanged(context("Base"), ServiceState.STARTED); //$NON-NLS-1$
        assertNull(journal.evidence("Base", SearchDependenciesResult.undetermined())); //$NON-NLS-1$
    }

    @Test
    public void reversedInjectedClockDoesNotExtendTheWindow()
    {
        try (var journal = new ProjectRestartEvidence(orchestrator, now::get))
        {
            listener().contextStateChanged(context("Base"), ServiceState.STARTED); //$NON-NLS-1$
            now.set(999L);
            assertNull(journal.evidence("Base", SearchDependenciesResult.undetermined())); //$NON-NLS-1$
        }
    }

    @Test
    public void clockWindowIsFifteenSeconds()
    {
        assertEquals(15_000L, ProjectRestartEvidence.RECENT_EVENT_MS);
    }
}
