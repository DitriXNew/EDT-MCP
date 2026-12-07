/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.Test;

import com._1c.g5.v8.derived.DerivedDataStatus;
import com._1c.g5.v8.derived.IDerivedDataManager;
import com._1c.g5.v8.derived.pipeline.DerivedDataSegmentBucket;
import com._1c.g5.v8.derived.pipeline.PipelineStatus;

/** #1106: the clean admission counts a project busy only when it is actually working. */
public class ProjectStateCheckerActiveComputationTest
{
    private static IDerivedDataManager manager(boolean idle, boolean allComputed, boolean modelSync)
    {
        IDerivedDataManager manager = mock(IDerivedDataManager.class);
        when(manager.isIdle()).thenReturn(idle);
        when(manager.isAllComputed()).thenReturn(allComputed);
        when(manager.getDerivedDataStatus()).thenReturn(new DerivedDataStatus(DerivedDataSegmentBucket.NORMAL,
            PipelineStatus.WAITING_STAGE_PROCCESING_END, modelSync));
        return manager;
    }

    @Test public void aNonIdlePipelineIsWorking()
    {
        assertNotNull(ProjectStateChecker.activeComputationOrNull(manager(false, true, false)));
    }

    @Test public void modelSyncOverIncompleteDataIsWorking()
    {
        assertNotNull(ProjectStateChecker.activeComputationOrNull(manager(true, false, true)));
    }

    @Test public void idleIncompleteWithoutModelSyncIsNotWorking()
    {
        assertNull(ProjectStateChecker.activeComputationOrNull(manager(true, false, false)));
    }

    @Test public void idleAndCompleteIsNotWorking()
    {
        assertNull(ProjectStateChecker.activeComputationOrNull(manager(true, true, true)));
    }

    @Test public void anUnreadableStatusOfAnIdleIncompleteProjectIsUnknown()
    {
        IDerivedDataManager manager = mock(IDerivedDataManager.class);
        when(manager.isIdle()).thenReturn(true);
        when(manager.isAllComputed()).thenReturn(false);
        try
        {
            ProjectStateChecker.activeComputationOrNull(manager);
            org.junit.Assert.fail("a status that cannot be read is unknown, not 'not working'");
        }
        catch (IllegalStateException expected)
        {
            assertTrue(expected.getMessage(), expected.getMessage().contains("status"));
        }
    }
}
