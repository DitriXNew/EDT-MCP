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
}
