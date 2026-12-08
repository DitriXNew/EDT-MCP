// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;

import java.util.Map;
import org.eclipse.core.resources.IProject;
import org.junit.Test;

import com.ditrix.edt.mcp.server.utils.ProjectLifecycle.Phase;
import com.ditrix.edt.mcp.server.utils.ProjectLifecycle.Snapshot;

/** #1106 items 3 and 5: the lifecycle snapshot, its phase, its wire form and the writers' refusal. */
public class ProjectLifecycleTest
{
    private static final IProject PROJECT = mock(IProject.class);

    /** A platform with fixed answers that records whether the lifecycle facts were asked. */
    private static final class Fixed implements ProjectLifecycle.Platform
    {
        boolean open = true;
        Boolean nature = Boolean.TRUE;
        Boolean registered = Boolean.TRUE;
        Boolean started = Boolean.TRUE;
        Boolean pending = Boolean.FALSE;
        Boolean model = Boolean.TRUE;
        Boolean ownQueued = Boolean.FALSE;
        /** {@code null} by default: the cheap snapshot then keeps a pending restart unknown, as before #1154. */
        Boolean anyRestart;
        int anyRestartReads;
        boolean lifecycleRead;
        /** Set by a test of the UI-thread re-check: a read it must not make fails the test. */
        boolean uiThread;

        @Override
        public boolean existsAndOpen(IProject project)
        {
            return open;
        }

        @Override
        public Boolean hasEdtNature(IProject project)
        {
            assertFalse("the nature read on the UI thread", uiThread); //$NON-NLS-1$
            return nature;
        }

        @Override
        public Boolean dtProjectRegistered(IProject project)
        {
            return registered;
        }

        @Override
        public Boolean contextStarted(IProject project)
        {
            lifecycleRead = true;
            return started;
        }

        @Override
        public Boolean restartPending(IProject project)
        {
            assertFalse("the full restart read (base, jobs) on the UI thread", uiThread); //$NON-NLS-1$
            lifecycleRead = true;
            return pending;
        }

        @Override
        public Boolean ownRestartQueued(IProject project)
        {
            lifecycleRead = true;
            return ownQueued;
        }

        @Override
        public Boolean anyRestartUnderway()
        {
            anyRestartReads++;
            return anyRestart;
        }

        @Override
        public Boolean bmModelRegistered(IProject project)
        {
            assertFalse("the BM model manager on the UI thread", uiThread); //$NON-NLS-1$
            lifecycleRead = true;
            return model;
        }
    }

    private static Snapshot read(Fixed platform)
    {
        return ProjectLifecycle.read(PROJECT, platform);
    }

    @Test
    public void aHealthyProjectIsStartedAndNotRefused()
    {
        Snapshot snapshot = read(new Fixed());
        assertEquals(Phase.STARTED, snapshot.phase());
        assertNull(snapshot.writeRefusalOrNull("TestConfiguration", "delete_metadata")); //$NON-NLS-1$ //$NON-NLS-2$
        Map<String, Object> map = snapshot.toMap();
        assertEquals("started", map.get("phase")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(Boolean.TRUE, map.get("contextStarted")); //$NON-NLS-1$
        assertEquals(Boolean.FALSE, map.get("restartPending")); //$NON-NLS-1$
        assertEquals(Boolean.TRUE, map.get("bmModelRegistered")); //$NON-NLS-1$
        assertEquals(Boolean.TRUE, map.get("dtProjectRegistered")); //$NON-NLS-1$
    }

    @Test
    public void aPendingRestartWinsOverEveryOtherFactAndIsRefusedSayingNothingRan()
    {
        Fixed platform = new Fixed();
        platform.pending = Boolean.TRUE;
        Snapshot snapshot = read(platform);
        assertEquals(Phase.RESTARTING, snapshot.phase());
        String refusal = snapshot.writeRefusalOrNull("TestConfiguration", "delete_metadata"); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(refusal, refusal.contains("EDT is restarting project 'TestConfiguration'")); //$NON-NLS-1$
        assertTrue(refusal, refusal.contains("Nothing ran. delete_metadata was refused before any change")); //$NON-NLS-1$
        assertTrue(refusal, refusal.contains("restart pending: true")); //$NON-NLS-1$
        // The e2e harness and agents retry on this rule; the state is transient.
        assertTrue(refusal, refusal.endsWith("Please wait and retry.")); //$NON-NLS-1$
    }

    /**
     * A registered context that is not started, with no restart pending, may be stranded after a failed restart:
     * EDT does not start it by itself, so the refusal gives a bounded poll and then clean_project - and NOT the
     * transient retry rule (the e2e harness would retry it in a loop, and waiting does not end it).
     */
    @Test
    public void aRegisteredContextThatIsNotStartedIsRefusedWithBoundedAdviceNotTheRetryRule()
    {
        Fixed platform = new Fixed();
        platform.started = Boolean.FALSE;
        platform.model = null;
        Snapshot snapshot = read(platform);
        assertEquals(Phase.STARTING, snapshot.phase());
        String refusal = snapshot.writeRefusalOrNull("TestConfiguration", "create_metadata"); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(refusal, refusal.contains("EDT holds project 'TestConfiguration' but reports its context as " //$NON-NLS-1$
            + "not in the STARTED state, and no restart of it is pending")); //$NON-NLS-1$
        assertTrue(refusal, refusal.contains("left stopped by a failed restart, which EDT does not retry")); //$NON-NLS-1$
        assertTrue(refusal, refusal.contains("Nothing ran. create_metadata was refused")); //$NON-NLS-1$
        assertTrue(refusal, refusal.contains("BM model registered: unknown")); //$NON-NLS-1$
        assertTrue(refusal, refusal.endsWith(ProjectLifecycle.STARTING_ADVICE));
        assertTrue(refusal, refusal.contains("run clean_project on it")); //$NON-NLS-1$
        assertFalse(refusal, refusal.toLowerCase().contains("please wait and retry")); //$NON-NLS-1$
        assertFalse(refusal, refusal.toLowerCase().contains("project is building")); //$NON-NLS-1$

        platform.pending = null;
        String unknown = read(platform).writeRefusalOrNull("TestConfiguration", "create_metadata"); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(unknown, unknown.contains("whether a restart of it is pending is not known")); //$NON-NLS-1$
        assertTrue(unknown, unknown.endsWith(ProjectLifecycle.STARTING_ADVICE));
    }

    /**
     * The UI-thread re-check reads only the cheap facts: registration, the project's own restart-queue entry and
     * isStarted - never the full restart read (base lookup, job scan), the nature or the BM model manager.
     */
    @Test
    public void theUiThreadReadMakesOnlyTheCheapReads()
    {
        Fixed platform = new Fixed();
        platform.uiThread = true;
        Snapshot healthy = ProjectLifecycle.readOnUiThread(PROJECT, platform);
        assertEquals(Phase.STARTED, healthy.phase());
        assertNull(healthy.writeRefusalOrNull("TestConfiguration", "delete_metadata")); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull("not re-read, so unknown - never false", healthy.restartPending()); //$NON-NLS-1$
        assertNull(healthy.bmModelRegistered());

        platform.ownQueued = Boolean.TRUE;
        Snapshot queued = ProjectLifecycle.readOnUiThread(PROJECT, platform);
        assertEquals(Phase.RESTARTING, queued.phase());
        assertTrue(queued.writeRefusalOrNull("TestConfiguration", "delete_metadata") //$NON-NLS-1$ //$NON-NLS-2$
            .endsWith("Please wait and retry.")); //$NON-NLS-1$

        platform.ownQueued = null;
        platform.started = Boolean.FALSE;
        assertEquals(Phase.STARTING, ProjectLifecycle.readOnUiThread(PROJECT, platform).phase());

        // EDT does not hold it (or cannot say): the full read before the hand-off already judged it
        platform.registered = Boolean.FALSE;
        assertEquals(Phase.NOT_APPLICABLE, ProjectLifecycle.readOnUiThread(PROJECT, platform).phase());
        platform.registered = null;
        assertEquals(Phase.NOT_APPLICABLE, ProjectLifecycle.readOnUiThread(PROJECT, platform).phase());
        platform.open = false;
        assertEquals(Phase.NOT_APPLICABLE, ProjectLifecycle.readOnUiThread(PROJECT, platform).phase());
        assertEquals(Phase.NOT_APPLICABLE, ProjectLifecycle.readOnUiThread(null, platform).phase());
        assertNull(ProjectLifecycle.uiThreadWriteRefusalOrNull("", "delete_metadata")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** #1106 review: a listing made on the UI thread uses only the cheap snapshot; others get the full read. */
    @Test
    public void aListingOnTheUiThreadReadsOnlyTheCheapSnapshot()
    {
        Fixed platform = new Fixed();
        platform.uiThread = true; // fails the test on a nature read or the full restart read
        Snapshot cheap = ProjectLifecycle.readForListing(PROJECT, platform, true);
        assertEquals(Phase.STARTED, cheap.phase());
        assertNull("not read on the UI thread: unknown, never confirming", cheap.bmModelRegistered()); //$NON-NLS-1$
        assertNull(cheap.restartPending());

        platform.uiThread = false;
        Snapshot full = ProjectLifecycle.readForListing(PROJECT, platform, false);
        assertEquals(Boolean.TRUE, full.bmModelRegistered());
        assertEquals(Boolean.FALSE, full.restartPending());
    }

    /**
     * #1106 review (P1): a project EDT held off the UI thread right before the hand-off and no longer holds when the
     * UI thread runs the write (a restart dropped its DtProject) is refused - not turned into "not applicable",
     * which would let the write run into the restart. A project EDT did not hold before keeps the old verdict.
     */
    @Test
    public void aRegistrationLostWhileWaitingForTheUiThreadIsRefused()
    {
        Fixed platform = new Fixed();
        platform.uiThread = true;
        platform.registered = Boolean.FALSE;
        String lost = ProjectLifecycle.uiThreadRefusalOrNull(PROJECT, platform, true, "TestConfiguration", //$NON-NLS-1$
            "delete_metadata"); //$NON-NLS-1$
        assertTrue(lost, lost.contains("EDT stopped holding project 'TestConfiguration'")); //$NON-NLS-1$
        assertTrue(lost, lost.contains(com.ditrix.edt.mcp.server.protocol.McpConstants.NOTHING_RAN));
        assertTrue(lost, lost.endsWith("Please wait and retry.")); //$NON-NLS-1$

        platform.registered = null;
        assertTrue("cannot tell now - fail closed", ProjectLifecycle.uiThreadRefusalOrNull(PROJECT, platform, //$NON-NLS-1$
            true, "TestConfiguration", "delete_metadata") != null); //$NON-NLS-1$ //$NON-NLS-2$

        platform.registered = Boolean.FALSE;
        assertNull("not held before either", ProjectLifecycle.uiThreadRefusalOrNull(PROJECT, platform, false, //$NON-NLS-1$
            "TestConfiguration", "delete_metadata")); //$NON-NLS-1$ //$NON-NLS-2$

        platform.registered = Boolean.TRUE;
        assertNull("still held and started", ProjectLifecycle.uiThreadRefusalOrNull(PROJECT, platform, true, //$NON-NLS-1$
            "TestConfiguration", "delete_metadata")); //$NON-NLS-1$ //$NON-NLS-2$
        platform.ownQueued = Boolean.TRUE;
        assertTrue(ProjectLifecycle.uiThreadRefusalOrNull(PROJECT, platform, true, "TestConfiguration", //$NON-NLS-1$
            "delete_metadata").startsWith("EDT is restarting project")); //$NON-NLS-1$ //$NON-NLS-2$

        platform.ownQueued = Boolean.FALSE;
        platform.registered = Boolean.FALSE;
        platform.open = false;
        assertNull("closed or deleted: the tool's own resolver error stays in charge", //$NON-NLS-1$
            ProjectLifecycle.uiThreadRefusalOrNull(PROJECT, platform, true, "TestConfiguration", "delete_metadata")); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(ProjectLifecycle.dtProjectRegisteredOrNull("")); //$NON-NLS-1$
    }

    /** The normal short window after a healthy start keeps the bounded settle: no fast refusal. */
    @Test
    public void aStartedContextWithoutAModelIsNotRefusedByTheGate()
    {
        Fixed platform = new Fixed();
        platform.model = Boolean.FALSE;
        Snapshot snapshot = read(platform);
        assertEquals(Phase.STARTED, snapshot.phase());
        assertEquals(Boolean.FALSE, snapshot.bmModelRegistered());
        assertNull(snapshot.writeRefusalOrNull("TestConfiguration", "delete_metadata")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** A stranded context without a pending restart keeps its specific not-started error from the resolvers. */
    @Test
    public void anUnregisteredEdtProjectIsNotStartedAndLeftToItsSpecificError()
    {
        Fixed platform = new Fixed();
        platform.registered = Boolean.FALSE;
        platform.started = Boolean.FALSE;
        Snapshot snapshot = read(platform);
        assertEquals(Phase.NOT_STARTED, snapshot.phase());
        assertNull(snapshot.writeRefusalOrNull("TestConfiguration", "delete_metadata")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void unknownFactsAreShownAsUnknownNeverAsFalseAndNeverRefuse()
    {
        Fixed platform = new Fixed();
        platform.registered = null;
        platform.started = null;
        platform.pending = null;
        platform.model = null;
        Snapshot snapshot = read(platform);
        assertEquals(Phase.UNKNOWN, snapshot.phase());
        Map<String, Object> map = snapshot.toMap();
        assertEquals("unknown", map.get("dtProjectRegistered")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("unknown", map.get("contextStarted")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("unknown", map.get("restartPending")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("unknown", map.get("bmModelRegistered")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(snapshot.describe(), snapshot.describe().contains("false")); //$NON-NLS-1$
        assertNull(snapshot.writeRefusalOrNull("TestConfiguration", "delete_metadata")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void aStartedContextWhoseRestartQueueIsUnreadableStaysStartedAndSaysUnknown()
    {
        Fixed platform = new Fixed();
        platform.pending = null;
        Snapshot snapshot = read(platform);
        assertEquals(Phase.STARTED, snapshot.phase());
        assertEquals("unknown", snapshot.toMap().get("restartPending")); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(snapshot.writeRefusalOrNull("TestConfiguration", "delete_metadata")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void closedAndNonEdtProjectsAreNotApplicableAndReadNothingElse()
    {
        Fixed closed = new Fixed();
        closed.open = false;
        Snapshot closedSnapshot = read(closed);
        assertEquals(Phase.NOT_APPLICABLE, closedSnapshot.phase());
        assertFalse(closed.lifecycleRead);
        assertNull(closedSnapshot.describe());
        assertEquals(Map.of("phase", "notApplicable"), closedSnapshot.toMap()); //$NON-NLS-1$ //$NON-NLS-2$

        Fixed plain = new Fixed();
        plain.registered = Boolean.FALSE;
        plain.nature = Boolean.FALSE;
        Snapshot plainSnapshot = read(plain);
        assertEquals(Phase.NOT_APPLICABLE, plainSnapshot.phase());
        assertFalse(plain.lifecycleRead);
        assertNull(plainSnapshot.writeRefusalOrNull("Servers", "delete_metadata")); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals(Phase.NOT_APPLICABLE, ProjectLifecycle.read((IProject) null, new Fixed()).phase());
        assertEquals(Phase.NOT_APPLICABLE, ProjectLifecycle.read("").phase()); //$NON-NLS-1$
    }

    /** A project EDT holds is applicable even when its nature cannot be read. */
    @Test
    public void aRegisteredProjectIsApplicableWhateverItsNatureReads()
    {
        Fixed platform = new Fixed();
        platform.nature = null;
        assertEquals(Phase.STARTED, read(platform).phase());
    }

    private static String uiCaller(Fixed platform)
    {
        platform.uiThread = true; // fails the test on a nature read, the full restart read or the BM model manager
        return ProjectLifecycle.uiThreadCallerRefusalOrNull(PROJECT, platform, "ExtProject", "delete_metadata"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * #1154: a write called ON the UI thread cannot read the project's base nor the restart jobs' project lists. An
     * extension whose BASE is restarting (its own queue entry is empty, it is still held and started) is refused
     * while any restart is underway in the workspace - with only the UI-safe reads, and saying nothing ran.
     */
    @Test
    public void aUiThreadCallerIsRefusedWhileARestartIsUnderwayInTheWorkspace()
    {
        Fixed platform = new Fixed();
        platform.anyRestart = Boolean.TRUE;
        String refusal = uiCaller(platform);
        assertTrue(refusal, refusal.startsWith("EDT is restarting a project in this workspace")); //$NON-NLS-1$
        assertTrue(refusal, refusal.contains("cannot tell whether the restart reaches project 'ExtProject'")); //$NON-NLS-1$
        assertTrue(refusal, refusal.contains(com.ditrix.edt.mcp.server.protocol.McpConstants.NOTHING_RAN
            + " delete_metadata was refused before any change.")); //$NON-NLS-1$
        assertTrue(refusal, refusal.endsWith("Please wait and retry.")); //$NON-NLS-1$
    }

    /** #1154: the healthy UI-thread caller (no restart anywhere) and an unreadable restart state are let through. */
    @Test
    public void aUiThreadCallerWithNoRestartUnderwayOrAnUnknownOneGoesOn()
    {
        Fixed healthy = new Fixed();
        healthy.anyRestart = Boolean.FALSE;
        assertNull(uiCaller(healthy));
        Fixed unknown = new Fixed();
        assertNull("unknown never refuses by itself", uiCaller(unknown)); //$NON-NLS-1$
        assertTrue(unknown.anyRestartReads > 0);
    }

    /** #1154: the project's own facts still answer first, with their own texts. */
    @Test
    public void aUiThreadCallerKeepsTheOwnQueueAndStartingRefusals()
    {
        Fixed queued = new Fixed();
        queued.ownQueued = Boolean.TRUE;
        assertTrue(uiCaller(queued).startsWith("EDT is restarting project 'ExtProject'")); //$NON-NLS-1$

        Fixed starting = new Fixed();
        starting.started = Boolean.FALSE;
        starting.anyRestart = Boolean.FALSE;
        String refusal = uiCaller(starting);
        assertTrue(refusal, refusal.startsWith("EDT holds project 'ExtProject'")); //$NON-NLS-1$
        assertTrue("no restart anywhere is a proof", refusal.contains("no restart of it is pending")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * #1154: EDT drops the DtProject of a project it restarts - an unregistered project is refused on the UI thread
     * while a restart is underway; a closed or missing one keeps its own resolver error.
     */
    @Test
    public void aUiThreadCallerOnAnUnregisteredProjectDuringARestartIsRefusedAClosedOneIsNot()
    {
        Fixed dropped = new Fixed();
        dropped.registered = Boolean.FALSE;
        dropped.anyRestart = Boolean.TRUE;
        assertTrue(uiCaller(dropped).startsWith("EDT is restarting a project in this workspace")); //$NON-NLS-1$

        Fixed closed = new Fixed();
        closed.open = false;
        closed.anyRestart = Boolean.TRUE;
        assertNull(uiCaller(closed));
        assertNull(ProjectLifecycle.uiThreadCallerRefusalOrNull(null, closed, "Missing", "delete_metadata")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * #1154: list_projects on the UI thread reads 'restart pending: false' only when no restart is underway anywhere
     * (a proof); a restart elsewhere leaves it unknown - never 'restarting' for a project it may not reach.
     */
    @Test
    public void aUiThreadListingProvesNoRestartOnlyWhenNoneIsUnderwayAnywhere()
    {
        Fixed none = new Fixed();
        none.uiThread = true;
        none.anyRestart = Boolean.FALSE;
        Snapshot proven = ProjectLifecycle.readForListing(PROJECT, none, true);
        assertEquals(Boolean.FALSE, proven.restartPending());
        assertEquals(Phase.STARTED, proven.phase());

        Fixed elsewhere = new Fixed();
        elsewhere.uiThread = true;
        elsewhere.anyRestart = Boolean.TRUE;
        Snapshot unknown = ProjectLifecycle.readForListing(PROJECT, elsewhere, true);
        assertNull(unknown.restartPending());
        assertEquals(Phase.STARTED, unknown.phase());
    }

    /** #1154 review: the ordinary UI-thread re-check never scans the workspace; the caller gate scans once. */
    @Test
    public void onlyTheUiThreadCallerGateScansTheWorkspaceAndOnlyOnce()
    {
        Fixed ordinary = new Fixed();
        ordinary.uiThread = true;
        ordinary.anyRestart = Boolean.FALSE;
        assertNull(ProjectLifecycle.uiThreadRefusalOrNull(PROJECT, ordinary, true, "TestConfiguration", //$NON-NLS-1$
            "delete_metadata")); //$NON-NLS-1$
        assertNull(ProjectLifecycle.readOnUiThread(PROJECT, ordinary).restartPending());
        assertEquals("the off-UI writers' re-check makes no workspace scan", 0, ordinary.anyRestartReads); //$NON-NLS-1$

        Fixed caller = new Fixed();
        caller.uiThread = true;
        caller.anyRestart = Boolean.FALSE;
        assertNull(uiCaller(caller));
        assertEquals("one scan per caller-gate call", 1, caller.anyRestartReads); //$NON-NLS-1$
        caller.anyRestart = Boolean.TRUE;
        assertTrue(uiCaller(caller).startsWith("EDT is restarting a project in this workspace")); //$NON-NLS-1$
        assertEquals(2, caller.anyRestartReads);
    }

    /** #1154 review: a UI-thread listing scans the workspace at most once, not once per row. */
    @Test
    public void aUiThreadListingScansTheWorkspaceOnceForAllRows()
    {
        Fixed platform = new Fixed();
        platform.uiThread = true;
        platform.anyRestart = Boolean.FALSE;
        java.util.function.Function<IProject, Snapshot> reader = ProjectLifecycle.listingReader(platform, true);
        for (int row = 0; row < 5; row++)
        {
            assertEquals(Boolean.FALSE, reader.apply(PROJECT).restartPending());
        }
        assertEquals(1, platform.anyRestartReads);

        Fixed queued = new Fixed();
        queued.uiThread = true;
        queued.ownQueued = Boolean.TRUE;
        assertEquals(Boolean.TRUE, ProjectLifecycle.listingReader(queued, true).apply(PROJECT).restartPending());
        assertEquals("a queued own request needs no scan", 0, queued.anyRestartReads); //$NON-NLS-1$
    }

    /** #1154 review: one project whose queue query throws does not hide another one definitely queued. */
    @Test
    public void aThrowingQueueQueryOnlyMakesTheAnswerUnknownWhenNothingIsDefinitelyQueued()
    {
        IProject other = mock(IProject.class);
        IProject[] projects = { PROJECT, other };
        assertEquals(Boolean.TRUE, ProjectLifecycle.anyRestartUnderway(projects, p -> {
            if (p == PROJECT)
            {
                throw new IllegalStateException("queue"); //$NON-NLS-1$
            }
            return true;
        }, () -> new org.eclipse.core.runtime.jobs.Job[0]));
        assertNull(ProjectLifecycle.anyRestartUnderway(projects, p -> {
            if (p == PROJECT)
            {
                throw new IllegalStateException("queue"); //$NON-NLS-1$
            }
            return false;
        }, () -> new org.eclipse.core.runtime.jobs.Job[0]));
        assertEquals(Boolean.FALSE,
            ProjectLifecycle.anyRestartUnderway(projects, p -> false, () -> new org.eclipse.core.runtime.jobs.Job[0]));
    }

    /** #1154: the workspace-wide restart read - the queue first, then a restart job that has not ended. */
    @Test
    public void anyRestartUnderwayReadsTheQueueFirstThenTheRestartJobs()
    {
        IProject other = mock(IProject.class);
        IProject[] projects = { PROJECT, other };
        assertEquals(Boolean.TRUE, ProjectLifecycle.anyRestartUnderway(projects, p -> p == other, () -> {
            throw new AssertionError("jobs read after a queued request"); //$NON-NLS-1$
        }));
        org.eclipse.core.runtime.jobs.Job plain = new org.eclipse.core.runtime.jobs.Job("plain") //$NON-NLS-1$
        {
            @Override
            protected org.eclipse.core.runtime.IStatus run(org.eclipse.core.runtime.IProgressMonitor monitor)
            {
                return org.eclipse.core.runtime.Status.OK_STATUS;
            }
        };
        com._1c.g5.v8.dt.core.lifecycle.ProjectRestartJob restart =
            new com._1c.g5.v8.dt.core.lifecycle.ProjectRestartJob(new java.util.HashMap<>(), null)
            {
                @Override
                protected org.eclipse.core.runtime.IStatus run(org.eclipse.core.runtime.IProgressMonitor monitor)
                {
                    return org.eclipse.core.runtime.Status.OK_STATUS;
                }
            };
        org.eclipse.core.runtime.jobs.Job[] jobs = { plain, restart };
        assertEquals("an ended restart job is no restart", Boolean.FALSE, //$NON-NLS-1$
            ProjectLifecycle.anyRestartUnderway(projects, p -> false, () -> jobs));
        restart.schedule(3_600_000L); // SLEEPING: delayed restart work still counts
        try
        {
            assertEquals(Boolean.TRUE, ProjectLifecycle.anyRestartUnderway(projects, p -> false, () -> jobs));
        }
        finally
        {
            restart.cancel();
        }
        assertNull(ProjectLifecycle.anyRestartUnderway(projects, p -> false, () -> null));
        assertNull(ProjectLifecycle.anyRestartUnderway(null, p -> false, () -> jobs));
        assertNull(ProjectLifecycle.anyRestartUnderway(projects, p -> {
            throw new IllegalStateException("queue"); //$NON-NLS-1$
        }, () -> jobs));
    }

    /**
     * #1154: the writers' gate routes an SWT caller to the UI-safe workspace-wide check (no full read made - the
     * fake fails on one), and any other caller to the full read, which sees the base restart precisely.
     */
    @Test
    public void theWritersGateRoutesAUiThreadCallerToTheUiSafeCheck()
    {
        Fixed swt = new Fixed();
        swt.uiThread = true;
        swt.anyRestart = Boolean.TRUE; // the base's restart, seen only as "some restart is underway"
        String refused = ProjectLifecycle.writeRefusalOrNull(PROJECT, swt, true, "ExtProject", "create_metadata"); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(refused, refused.startsWith("EDT is restarting a project in this workspace")); //$NON-NLS-1$
        swt.anyRestart = Boolean.FALSE;
        assertNull(ProjectLifecycle.writeRefusalOrNull(PROJECT, swt, true, "ExtProject", "create_metadata")); //$NON-NLS-1$ //$NON-NLS-2$

        Fixed worker = new Fixed();
        worker.pending = Boolean.TRUE; // the full read: the base's request reaches the project
        assertTrue(ProjectLifecycle.writeRefusalOrNull(PROJECT, worker, false, "ExtProject", "create_metadata") //$NON-NLS-1$ //$NON-NLS-2$
            .startsWith("EDT is restarting project 'ExtProject'")); //$NON-NLS-1$
        assertEquals("the workspace-wide read is the UI thread's only", 0, worker.anyRestartReads); //$NON-NLS-1$
    }
}
