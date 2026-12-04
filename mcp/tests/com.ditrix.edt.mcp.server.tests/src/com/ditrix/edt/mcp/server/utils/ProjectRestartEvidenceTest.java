// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.RestartEvidenceTestSupport.context;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.Test;

import com._1c.g5.v8.dt.lifecycle.ILifecycleContext;
import com._1c.g5.v8.dt.lifecycle.IServiceContextLifecycleListener;
import com._1c.g5.v8.dt.lifecycle.ServiceState;

/** Deterministic evidence scope, clock, and compaction regressions of the journal itself. */
public class ProjectRestartEvidenceTest
{
    private final AtomicLong now = new AtomicLong(1_000L);

    @Test
    public void stoppedAndStartedEventsSurviveUntilTheInclusiveDeadline()
    {
        try (var journal = new ProjectRestartEvidence(now::get))
        {
            IServiceContextLifecycleListener listener = journal::record;
            listener.contextStateChanged(context("Base"), ServiceState.STOPPED); //$NON-NLS-1$
            now.addAndGet(7L);
            String stopped = journal.evidence("Base"); //$NON-NLS-1$
            assertTrue(stopped, stopped.contains("STOPPED 7 ms ago")); //$NON-NLS-1$
            listener.contextStateChanged(context("Base"), ServiceState.STARTED); //$NON-NLS-1$
            now.addAndGet(15_000L);
            String boundary = journal.evidence("Base"); //$NON-NLS-1$
            assertTrue(boundary, boundary.contains("STARTED 15000 ms ago")); //$NON-NLS-1$
            now.incrementAndGet();
            assertNull(journal.evidence("Base")); //$NON-NLS-1$
        }
    }

    @Test
    public void onlyExplicitNamesContributeEvidence()
    {
        try (var journal = new ProjectRestartEvidence(now::get))
        {
            IServiceContextLifecycleListener listener = journal::record;
            listener.contextStateChanged(context("Other"), ServiceState.STARTED); //$NON-NLS-1$
            assertNull(journal.evidence("Ext", "Base")); //$NON-NLS-1$ //$NON-NLS-2$
            listener.contextStateChanged(context("Ext"), ServiceState.STOPPED); //$NON-NLS-1$
            String dependent = journal.evidence("Ext", "Base"); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(dependent, dependent.contains("'Ext' lifecycle STOPPED")); //$NON-NLS-1$
            assertNull(journal.evidence("Base")); //$NON-NLS-1$
        }
    }

    @Test
    public void baseEventCoversAnExtensionReadWithACapturedBaseName()
    {
        try (var journal = new ProjectRestartEvidence(now::get))
        {
            journal.record(context("Base"), ServiceState.STARTED); //$NON-NLS-1$
            assertNull(journal.evidence("Ext")); //$NON-NLS-1$
            assertNotNull(journal.evidence("Ext", "Base")); //$NON-NLS-1$ //$NON-NLS-2$
            assertNull(journal.evidence("Unrelated")); //$NON-NLS-1$
        }
    }

    @Test
    public void capturedReadScopeRejectsAnUnrelatedModuleProject()
    {
        try (var journal = new ProjectRestartEvidence(now::get))
        {
            journal.record(context("B"), ServiceState.STARTED); //$NON-NLS-1$
            var scoped = ProjectRestartEvidence.forRead("A", "Base", journal::evidence); //$NON-NLS-1$ //$NON-NLS-2$
            ProjectRestartEvidence.withReadEvidence(scoped, () -> {
                assertNull(ProjectRestartEvidence.inReadScope("B", journal::evidence)); //$NON-NLS-1$
                return null;
            });
            assertNotNull(ProjectRestartEvidence.inReadScope("B", journal::evidence)); //$NON-NLS-1$
            journal.record(context("Base"), ServiceState.STOPPED); //$NON-NLS-1$
            assertTrue(scoped.apply("B").contains("'Base' lifecycle STOPPED")); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    @Test
    public void emptyJournalHasNoEvidence()
    {
        try (var journal = new ProjectRestartEvidence(now::get))
        {
            assertNull(journal.evidence("Ext", "Base")); //$NON-NLS-1$ //$NON-NLS-2$
            assertNull(journal.evidence(null, "", "Other")); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    @Test
    public void nestedReadScopesAreRestoredAfterFailureAndClearedAfterExit()
    {
        var outer = ProjectRestartEvidence.forRead("Ext", "Base", name -> //$NON-NLS-1$ //$NON-NLS-2$
            "Base".equals(name) ? "outer event" : null); //$NON-NLS-1$ //$NON-NLS-2$
        var inner = ProjectRestartEvidence.forRead("Other", "OtherBase", name -> //$NON-NLS-1$ //$NON-NLS-2$
            "OtherBase".equals(name) ? "inner event" : null); //$NON-NLS-1$ //$NON-NLS-2$
        ProjectRestartEvidence.withReadEvidence(outer, () -> {
            try
            {
                ProjectRestartEvidence.withReadEvidence(inner, () -> {
                    assertEquals("inner event", //$NON-NLS-1$
                        ProjectRestartEvidence.inReadScope("Other", name -> null)); //$NON-NLS-1$
                    throw new IllegalStateException();
                });
            }
            catch (IllegalStateException expected)
            {
                assertEquals("outer event", //$NON-NLS-1$
                    ProjectRestartEvidence.inReadScope("Ext", name -> null)); //$NON-NLS-1$
            }
            return null;
        });
        assertNull(ProjectRestartEvidence.inReadScope("Ext", name -> null)); //$NON-NLS-1$
    }

    @Test
    public void propagatedScopesRestoreTheHostScopeAfterSuccessAndFailure()
    {
        var executor = ProjectRestartEvidence.withReadEvidence(name -> "caller event", //$NON-NLS-1$
            () -> ProjectRestartEvidence.propagateReadScope(Runnable::run));
        ProjectRestartEvidence.withReadEvidence(name -> "host event", () -> { //$NON-NLS-1$
            executor.accept(() -> assertEquals("caller event", //$NON-NLS-1$
                ProjectRestartEvidence.inReadScope(null, name -> null)));
            assertEquals("host event", ProjectRestartEvidence.inReadScope(null, name -> null)); //$NON-NLS-1$
            org.junit.Assert.assertThrows(IllegalStateException.class, () -> executor.accept(() -> {
                assertEquals("caller event", ProjectRestartEvidence.inReadScope(null, name -> null)); //$NON-NLS-1$
                throw new IllegalStateException();
            }));
            assertEquals("host event", ProjectRestartEvidence.inReadScope(null, name -> null)); //$NON-NLS-1$
            return null;
        });
        assertNull(ProjectRestartEvidence.inReadScope(null, name -> null));
    }

    @Test
    public void aMissingCapturedScopeMasksUnrelatedHostEvidenceAndRestoresIt()
    {
        var executor = ProjectRestartEvidence.propagateReadScope(Runnable::run);
        ProjectRestartEvidence.withReadEvidence(name -> "unrelated host event", () -> { //$NON-NLS-1$
            executor.accept(() -> assertNull(ProjectRestartEvidence.inReadScope(null, name -> null)));
            assertEquals("unrelated host event", ProjectRestartEvidence.inReadScope(null, name -> null)); //$NON-NLS-1$
            return null;
        });
        assertNull(ProjectRestartEvidence.inReadScope(null, name -> null));
    }

    @Test
    public void nonProjectAndNullStateEventsAreIgnored()
    {
        try (var journal = new ProjectRestartEvidence(now::get))
        {
            IServiceContextLifecycleListener listener = journal::record;
            listener.contextStateChanged(null, ServiceState.STARTED);
            listener.contextStateChanged(new ILifecycleContext() { }, ServiceState.STARTED);
            listener.contextStateChanged(context("Base"), null); //$NON-NLS-1$
            assertNull(journal.evidence("Base")); //$NON-NLS-1$
        }
    }

    @Test
    public void closeInvalidatesEventsAndLateRecordsCannotRepopulateJournal()
    {
        var journal = new ProjectRestartEvidence(now::get);
        journal.record(context("Base"), ServiceState.STARTED); //$NON-NLS-1$
        assertNotNull(journal.evidence("Base")); //$NON-NLS-1$
        journal.close();
        journal.close();
        assertNull(journal.evidence("Base")); //$NON-NLS-1$
        journal.record(context("Base"), ServiceState.STARTED); //$NON-NLS-1$
        assertNull(journal.evidence("Base")); //$NON-NLS-1$
    }

    @Test
    public void reversedInjectedClockDoesNotExtendTheWindow()
    {
        try (var journal = new ProjectRestartEvidence(now::get))
        {
            journal.record(context("Base"), ServiceState.STARTED); //$NON-NLS-1$
            now.set(999L);
            assertNull(journal.evidence("Base")); //$NON-NLS-1$
        }
    }

    @Test
    public void clockWindowIsFifteenSeconds()
    {
        assertEquals(15_000L, ProjectRestartEvidence.RECENT_EVENT_MS);
    }

    @Test
    public void eventWritesReclaimExpiredProjectNamesAcrossManyBatches() throws Exception
    {
        try (var journal = new ProjectRestartEvidence(now::get))
        {
            IServiceContextLifecycleListener listener = journal::record;
            for (int batch = 0; batch < 4; batch++)
            {
                for (int project = 0; project < 256; project++)
                {
                    listener.contextStateChanged(context(batch + ":" + project), ServiceState.STARTED); //$NON-NLS-1$
                }
                assertEquals(256, recordedProjects(journal));
                now.addAndGet(ProjectRestartEvidence.RECENT_EVENT_MS + 1L);
            }
            listener.contextStateChanged(context("Current"), ServiceState.STARTED); //$NON-NLS-1$
            assertEquals(1, recordedProjects(journal));
            assertNotNull(journal.evidence("Current")); //$NON-NLS-1$
            assertNull(journal.evidence("0:0")); //$NON-NLS-1$
        }
    }

    @Test
    public void compactionKeepsEventsAtTheInclusiveDeadlineAndRefreshedNames() throws Exception
    {
        try (var journal = new ProjectRestartEvidence(now::get))
        {
            IServiceContextLifecycleListener listener = journal::record;
            listener.contextStateChanged(context("Expired"), ServiceState.STOPPED); //$NON-NLS-1$
            listener.contextStateChanged(context("Refreshed"), ServiceState.STOPPED); //$NON-NLS-1$
            now.incrementAndGet();
            listener.contextStateChanged(context("Boundary"), ServiceState.STARTED); //$NON-NLS-1$
            now.addAndGet(ProjectRestartEvidence.RECENT_EVENT_MS);
            listener.contextStateChanged(context("Refreshed"), ServiceState.STARTED); //$NON-NLS-1$
            assertEquals(2, recordedProjects(journal));
            assertNotNull(journal.evidence("Boundary")); //$NON-NLS-1$
            assertNotNull(journal.evidence("Refreshed")); //$NON-NLS-1$
            assertNull(journal.evidence("Expired")); //$NON-NLS-1$
        }
    }

    private static int recordedProjects(ProjectRestartEvidence journal) throws Exception
    {
        var field = ProjectRestartEvidence.class.getDeclaredField("events"); //$NON-NLS-1$
        field.setAccessible(true);
        return ((Map<?, ?>)((AtomicReference<?>)field.get(journal)).get()).size();
    }
}
