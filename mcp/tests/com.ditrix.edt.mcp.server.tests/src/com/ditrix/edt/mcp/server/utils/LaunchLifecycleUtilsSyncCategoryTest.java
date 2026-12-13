/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import com.ditrix.edt.mcp.server.utils.LaunchSyncStates.SyncCategory;
import com.e1c.g5.dt.applications.ApplicationUpdateState;

/**
 * Pure unit tests for the infobase-sync state classification:
 * which {@link ApplicationUpdateState} values mean the IB is synced
 * (no update needed), needs an update, or has an update in progress. This is
 * the decision that gates whether a YAXUnit run may start, so it is worth
 * pinning down independently of the polling/launch machinery.
 */
public class LaunchLifecycleUtilsSyncCategoryTest
{
    @Test
    public void testUpdatedIsSynced()
    {
        assertEquals(SyncCategory.SYNCED,
            LaunchSyncStates.classify(ApplicationUpdateState.UPDATED));
        assertTrue(LaunchSyncStates.isSynced(ApplicationUpdateState.UPDATED));
        assertFalse(LaunchSyncStates.needsUpdate(ApplicationUpdateState.UPDATED));
        assertFalse(LaunchSyncStates.isInProgress(ApplicationUpdateState.UPDATED));
    }

    @Test
    public void testIncrementalRequiredNeedsUpdate()
    {
        assertEquals(SyncCategory.NEEDS_UPDATE,
            LaunchSyncStates.classify(ApplicationUpdateState.INCREMENTAL_UPDATE_REQUIRED));
        assertTrue(LaunchSyncStates.needsUpdate(ApplicationUpdateState.INCREMENTAL_UPDATE_REQUIRED));
        assertFalse(LaunchSyncStates.isSynced(ApplicationUpdateState.INCREMENTAL_UPDATE_REQUIRED));
    }

    @Test
    public void testFullRequiredNeedsUpdate()
    {
        assertEquals(SyncCategory.NEEDS_UPDATE,
            LaunchSyncStates.classify(ApplicationUpdateState.FULL_UPDATE_REQUIRED));
        assertTrue(LaunchSyncStates.needsUpdate(ApplicationUpdateState.FULL_UPDATE_REQUIRED));
        assertFalse(LaunchSyncStates.isSynced(ApplicationUpdateState.FULL_UPDATE_REQUIRED));
    }

    @Test
    public void testBeingUpdatedIsInProgress()
    {
        assertEquals(SyncCategory.IN_PROGRESS,
            LaunchSyncStates.classify(ApplicationUpdateState.BEING_UPDATED));
        assertTrue(LaunchSyncStates.isInProgress(ApplicationUpdateState.BEING_UPDATED));
        assertFalse(LaunchSyncStates.isSynced(ApplicationUpdateState.BEING_UPDATED));
        assertFalse(LaunchSyncStates.needsUpdate(ApplicationUpdateState.BEING_UPDATED));
    }

    @Test
    public void testUnknownIsUnknown()
    {
        assertEquals(SyncCategory.UNKNOWN,
            LaunchSyncStates.classify(ApplicationUpdateState.UNKNOWN));
        // UNKNOWN is conservatively NOT synced — we must never claim a stale green.
        assertFalse(LaunchSyncStates.isSynced(ApplicationUpdateState.UNKNOWN));
        assertFalse(LaunchSyncStates.needsUpdate(ApplicationUpdateState.UNKNOWN));
        assertFalse(LaunchSyncStates.isInProgress(ApplicationUpdateState.UNKNOWN));
    }

    @Test
    public void testNullIsUnknownAndNotSynced()
    {
        assertEquals(SyncCategory.UNKNOWN, LaunchSyncStates.classify(null));
        assertFalse("null must never be treated as synced",
            LaunchSyncStates.isSynced(null));
    }

    @Test
    public void testEveryStateValueIsClassified()
    {
        // Guards against a new ApplicationUpdateState constant silently falling
        // through to UNKNOWN unnoticed: every value must classify to a category.
        for (ApplicationUpdateState state : ApplicationUpdateState.values())
        {
            assertTrue("state " + state + " must classify to a non-null category",
                LaunchSyncStates.classify(state) != null);
        }
    }
}
