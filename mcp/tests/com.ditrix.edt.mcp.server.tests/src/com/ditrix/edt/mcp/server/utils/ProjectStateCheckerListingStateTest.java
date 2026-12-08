// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import com.ditrix.edt.mcp.server.utils.ProjectStateChecker.NotReadyReason;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker.ProjectState;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker.ProjectStateResult;

/** #1106 item 3: list_projects does not read 'ready' when the lifecycle definitely contradicts it. */
public class ProjectStateCheckerListingStateTest
{
    private static final ProjectStateResult READY =
        new ProjectStateResult(ProjectState.READY, "Project is ready"); //$NON-NLS-1$

    private static ProjectLifecycle.Snapshot snapshot(Boolean registered, Boolean started, Boolean pending,
        Boolean model)
    {
        return new ProjectLifecycle.Snapshot(true, registered, started, pending, model);
    }

    @Test
    public void readyDerivedDataWithAPendingRestartReadsBuildingRestarting()
    {
        ProjectStateResult result = ProjectStateChecker.listingState(READY, snapshot(true, true, true, true));
        assertEquals("building", result.getStateValue()); //$NON-NLS-1$
        assertEquals(NotReadyReason.CONTEXT_RESTARTING, result.getReason());
        assertTrue(result.getReasonText(), result.getReasonText().contains("EDT is restarting this project")); //$NON-NLS-1$
        assertTrue(result.getReasonText(), result.getReasonText().contains("Lifecycle: restarting")); //$NON-NLS-1$
    }

    /** The reported false ready: quiet derived data while the context is not started. */
    @Test
    public void readyDerivedDataWithANotStartedContextReadsBuildingStarting()
    {
        ProjectStateResult result = ProjectStateChecker.listingState(READY, snapshot(true, false, false, null));
        assertEquals("building", result.getStateValue()); //$NON-NLS-1$
        assertEquals(NotReadyReason.CONTEXT_STARTING, result.getReason());
        assertTrue(result.getReasonText(), result.getReasonText().contains("BM model registered: unknown")); //$NON-NLS-1$
        assertTrue(result.getReasonText(), result.getReasonText().contains("clean_project")); //$NON-NLS-1$
        // #1106 review: the same bounded advice as the writers' refusal - it may be stranded, so no endless poll
        assertTrue(result.getReasonText(), result.getReasonText().contains("no restart of it is pending")); //$NON-NLS-1$
        assertTrue(result.getReasonText(), result.getReasonText().contains("waiting will not help")); //$NON-NLS-1$
        assertFalse(result.getReasonText(), result.getReasonText().contains("until it reads 'ready'")); //$NON-NLS-1$
    }

    @Test
    public void readyDerivedDataWithoutARegisteredModelReadsUnknownWithAnHonestCause()
    {
        ProjectStateResult result = ProjectStateChecker.listingState(READY, snapshot(true, true, false, false));
        assertEquals("unknown", result.getStateValue()); //$NON-NLS-1$
        assertEquals(NotReadyReason.MODEL_NOT_REGISTERED, result.getReason());
        assertTrue(result.getReasonText(),
            result.getReasonText().contains("cause and how long it lasts are unknown")); //$NON-NLS-1$
    }

    /** #1106 review: an unreadable context-started fact does not keep 'ready' next to a definitely absent model. */
    @Test
    public void readyDerivedDataWithAnUnknownContextAndNoRegisteredModelReadsUnknown()
    {
        ProjectStateResult result = ProjectStateChecker.listingState(READY, snapshot(true, null, false, false));
        assertEquals("unknown", result.getStateValue()); //$NON-NLS-1$
        assertEquals(NotReadyReason.MODEL_NOT_REGISTERED, result.getReason());
        assertTrue(result.getReasonText(), result.getReasonText().contains("no BM model registered")); //$NON-NLS-1$
        // an unknown model fact still keeps ready
        assertTrue(ProjectStateChecker.listingState(READY, snapshot(true, null, false, null)).isReady());
    }

    /**
     * #1106 review: EDT registered the project between the lifecycle read (not held) and the state read (ready). The
     * row does not read 'ready' next to phase notStarted.
     */
    @Test
    public void readyDerivedDataWithANotStartedLifecycleReadsBuilding()
    {
        ProjectStateResult result = ProjectStateChecker.listingState(READY, snapshot(false, null, false, null));
        assertEquals("building", result.getStateValue()); //$NON-NLS-1$
        assertEquals(NotReadyReason.CONTEXT_STARTING, result.getReason());
        assertTrue(result.getReasonText(), result.getReasonText().contains("call list_projects again")); //$NON-NLS-1$
        assertTrue(result.getReasonText(), result.getReasonText().contains("Lifecycle: notStarted")); //$NON-NLS-1$
    }

    /** Unknown facts never downgrade a ready verdict. */
    @Test
    public void unknownLifecycleFactsKeepReady()
    {
        assertSame(READY, ProjectStateChecker.listingState(READY, snapshot(true, true, null, null)));
        assertSame(READY, ProjectStateChecker.listingState(READY, snapshot(null, null, null, null)));
        assertSame(READY, ProjectStateChecker.listingState(READY, ProjectLifecycle.Snapshot.notApplicable()));
    }

    @Test
    public void aNotReadyVerdictKeepsItsStateReasonAndMessageAndGainsTheFacts()
    {
        ProjectStateResult building =
            new ProjectStateResult(ProjectState.BUILDING, "Project is building: stage NORMAL"); //$NON-NLS-1$
        ProjectStateResult result = ProjectStateChecker.listingState(building, snapshot(true, true, false, true));
        assertEquals(ProjectState.BUILDING, result.getState());
        assertEquals(NotReadyReason.BUILDING, result.getReason());
        assertEquals("Project is building: stage NORMAL", result.getMessage()); //$NON-NLS-1$
        assertEquals("Project is building: stage NORMAL. Lifecycle: started (context started: true, " //$NON-NLS-1$
            + "restart pending: false, BM model registered: true)", result.getReasonText()); //$NON-NLS-1$
    }

    @Test
    public void aClosedProjectIsUnchanged()
    {
        ProjectStateResult closed = new ProjectStateResult(ProjectState.NOT_AVAILABLE, NotReadyReason.CLOSED,
            "Project is closed"); //$NON-NLS-1$
        assertSame(closed, ProjectStateChecker.listingState(closed, ProjectLifecycle.Snapshot.notApplicable()));
    }
}
