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
import com.ditrix.edt.mcp.server.utils.RestartEvidenceTestSupport.Orchestrator;

/** Deterministic evidence scope, clock, and listener-lifetime regressions. */
public class ProjectRestartEvidenceTest
{
    private final Orchestrator orchestrator = new Orchestrator();
    private final AtomicLong now = new AtomicLong(1_000L);

    private IServiceContextLifecycleListener listener()
    {
        return orchestrator.listener();
    }

    @Test
    public void stoppedAndStartedEventsSurviveUntilTheInclusiveDeadline()
    {
        try (var journal = new ProjectRestartEvidence(orchestrator, now::get))
        {
            var listener = listener();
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
        try (var journal = new ProjectRestartEvidence(orchestrator, now::get))
        {
            var listener = listener();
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
        try (var journal = new ProjectRestartEvidence(orchestrator, now::get))
        {
            listener().contextStateChanged(context("Base"), ServiceState.STARTED); //$NON-NLS-1$
            assertNull(journal.evidence("Ext")); //$NON-NLS-1$
            assertNotNull(journal.evidence("Ext", "Base")); //$NON-NLS-1$ //$NON-NLS-2$
            assertNull(journal.evidence("Unrelated")); //$NON-NLS-1$
        }
    }

    @Test
    public void capturedReadScopeRejectsAnUnrelatedModuleProject()
    {
        try (var journal = new ProjectRestartEvidence(orchestrator, now::get))
        {
            listener().contextStateChanged(context("B"), ServiceState.STARTED); //$NON-NLS-1$
            var scoped = ProjectRestartEvidence.forRead("A", "Base", journal::evidence); //$NON-NLS-1$ //$NON-NLS-2$
            ProjectRestartEvidence.withReadEvidence(scoped, () -> {
                assertNull(ProjectRestartEvidence.inReadScope("B", journal::evidence)); //$NON-NLS-1$
                return null;
            });
            assertNotNull(ProjectRestartEvidence.inReadScope("B", journal::evidence)); //$NON-NLS-1$
            listener().contextStateChanged(context("Base"), ServiceState.STOPPED); //$NON-NLS-1$
            assertTrue(scoped.apply("B").contains("'Base' lifecycle STOPPED")); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    @Test
    public void missingOrchestratorIsAnEmptyEventSource()
    {
        try (var journal = new ProjectRestartEvidence(null, now::get))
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
    public void nonProjectAndNullStateEventsAreIgnored()
    {
        try (var journal = new ProjectRestartEvidence(orchestrator, now::get))
        {
            var listener = listener();
            listener.contextStateChanged(null, ServiceState.STARTED);
            listener.contextStateChanged(new ILifecycleContext() { }, ServiceState.STARTED);
            listener.contextStateChanged(context("Base"), null); //$NON-NLS-1$
            assertNull(journal.evidence("Base")); //$NON-NLS-1$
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
        orchestrator.assertRemovedOnce();
        listener.contextStateChanged(context("Base"), ServiceState.STARTED); //$NON-NLS-1$
        assertNull(journal.evidence("Base")); //$NON-NLS-1$
    }

    @Test
    public void reversedInjectedClockDoesNotExtendTheWindow()
    {
        try (var journal = new ProjectRestartEvidence(orchestrator, now::get))
        {
            listener().contextStateChanged(context("Base"), ServiceState.STARTED); //$NON-NLS-1$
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
    public void serviceAttachmentsShareEventsWithoutExtendingTheirDeadline()
    {
        var replacement = new Orchestrator();
        try (var journal = new ProjectRestartEvidence(null, now::get))
        {
            var oldRegistration = journal.attach(orchestrator);
            listener().contextStateChanged(context("Base"), ServiceState.STARTED); //$NON-NLS-1$
            now.addAndGet(7L);
            var newRegistration = journal.attach(replacement);
            oldRegistration.close();
            oldRegistration.close();
            assertTrue(journal.evidence("Base").contains("STARTED 7 ms ago")); //$NON-NLS-1$ //$NON-NLS-2$
            replacement.listener().contextStateChanged(context("Ext"), ServiceState.STOPPED); //$NON-NLS-1$
            newRegistration.close();
            assertNotNull(journal.evidence("Base", "Ext")); //$NON-NLS-1$ //$NON-NLS-2$
            now.set(16_001L);
            assertNull(journal.evidence("Base")); //$NON-NLS-1$
            assertNotNull(journal.evidence("Ext")); //$NON-NLS-1$
            journal.close();
            assertNull(journal.evidence("Ext")); //$NON-NLS-1$
        }
        orchestrator.assertRemovedOnce();
        replacement.assertRemovedOnce();
    }

    @Test
    public void failedRegistrationDetachesItsListenerAndPreservesTheJournal()
    {
        var failure = new IllegalStateException("registration failed"); //$NON-NLS-1$
        var broken = new Orchestrator(() -> { throw failure; });
        try (var journal = new ProjectRestartEvidence(orchestrator, now::get))
        {
            listener().contextStateChanged(context("Base"), ServiceState.STARTED); //$NON-NLS-1$
            journal.attach(broken);
            broken.assertRemovedOnce();
            assertNotNull(journal.evidence("Base")); //$NON-NLS-1$
        }
        broken.assertRemovedOnce();
        orchestrator.assertRemovedOnce();
    }

    @Test
    public void failedRemovalIsRetriedByBothTheHandleAndJournal() throws Exception
    {
        var journal = new ProjectRestartEvidence(null, now::get);
        var registration = journal.attach(orchestrator);
        orchestrator.removeFailures.set(2);
        registration.close();
        assertEquals(1, retainedRegistrations(journal));
        journal.close();
        assertEquals(2, orchestrator.removeAttempts.get());
        assertEquals(1, retainedRegistrations(journal));
        journal.close();
        registration.close();
        assertEquals(3, orchestrator.removeAttempts.get());
        assertEquals(0, retainedRegistrations(journal));
        orchestrator.assertRemovedOnce();
    }

    @Test
    public void firstRemovalFailureDoesNotSkipTheSecondListener()
    {
        var other = new Orchestrator();
        var journal = new ProjectRestartEvidence(orchestrator, now::get);
        journal.attach(other);
        orchestrator.removeFailures.set(1);
        journal.close();
        assertEquals(1, orchestrator.removeAttempts.get());
        other.assertRemovedOnce();
        journal.close();
        orchestrator.assertRemovedOnce();
        other.assertRemovedOnce();
    }

    @Test
    public void failedAddAndFailedRollbackRetainTheHandleForJournalClose()
    {
        var failure = new IllegalStateException("registration failed"); //$NON-NLS-1$
        var broken = new Orchestrator(() -> { throw failure; });
        var journal = new ProjectRestartEvidence(null, now::get);
        broken.removeFailures.set(1);
        journal.attach(broken);
        assertEquals(1, broken.removeAttempts.get());
        journal.close();
        broken.assertRemovedOnce();
    }

    @Test
    public void constructorRetainsAFailedAddRollbackForRepeatedClose()
    {
        var broken = new Orchestrator(() -> { throw new IllegalStateException(); });
        broken.removeFailures.set(1);
        var journal = new ProjectRestartEvidence(broken, now::get);
        journal.close();
        broken.assertRemovedOnce();
    }

    @Test
    public void attachingAfterCloseDoesNotRegisterAListener()
    {
        var journal = new ProjectRestartEvidence(null, now::get);
        journal.close();
        var neverAdded = new Orchestrator(() -> { throw new AssertionError("must not add"); }); //$NON-NLS-1$
        journal.attach(neverAdded).close();
        assertEquals(0, neverAdded.removeAttempts.get());
    }

    @Test
    public void failedDetachmentDisablesCallbacksWithoutClearingExistingEvidence()
    {
        try (var journal = new ProjectRestartEvidence(null, now::get))
        {
            var registration = journal.attach(orchestrator);
            listener().contextStateChanged(context("Base"), ServiceState.STARTED); //$NON-NLS-1$
            orchestrator.removeFailures.set(1);
            registration.close();
            listener().contextStateChanged(context("Ext"), ServiceState.STARTED); //$NON-NLS-1$
            assertNotNull(journal.evidence("Base")); //$NON-NLS-1$
            assertNull(journal.evidence("Ext")); //$NON-NLS-1$
        }
        orchestrator.assertRemovedOnce();
    }

    @Test
    public void eventWritesReclaimExpiredProjectNamesAcrossManyBatches() throws Exception
    {
        try (var journal = new ProjectRestartEvidence(orchestrator, now::get))
        {
            var listener = listener();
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
        try (var journal = new ProjectRestartEvidence(orchestrator, now::get))
        {
            var listener = listener();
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

    private static int retainedRegistrations(ProjectRestartEvidence journal) throws Exception
    {
        var field = ProjectRestartEvidence.class.getDeclaredField("registrations"); //$NON-NLS-1$
        field.setAccessible(true);
        return ((java.util.Set<?>)field.get(journal)).size();
    }
}
