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
        boolean lifecycleRead;

        @Override
        public boolean existsAndOpen(IProject project)
        {
            return open;
        }

        @Override
        public Boolean hasEdtNature(IProject project)
        {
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
            lifecycleRead = true;
            return pending;
        }

        @Override
        public Boolean bmModelRegistered(IProject project)
        {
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

    @Test
    public void aRegisteredContextThatIsNotStartedIsStartingAndRefused()
    {
        Fixed platform = new Fixed();
        platform.started = Boolean.FALSE;
        platform.model = null;
        Snapshot snapshot = read(platform);
        assertEquals(Phase.STARTING, snapshot.phase());
        String refusal = snapshot.writeRefusalOrNull("TestConfiguration", "create_metadata"); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(refusal,
            refusal.contains("has not finished starting the context of project 'TestConfiguration'")); //$NON-NLS-1$
        assertTrue(refusal, refusal.contains("Nothing ran. create_metadata was refused")); //$NON-NLS-1$
        assertTrue(refusal, refusal.contains("BM model registered: unknown")); //$NON-NLS-1$
        assertTrue(refusal, refusal.endsWith("Please wait and retry.")); //$NON-NLS-1$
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
