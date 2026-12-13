/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.launch;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.core.resources.IProject;
import org.junit.Test;

import com.ditrix.edt.mcp.server.tools.PublicationLockAssertions;
import com.ditrix.edt.mcp.server.utils.StandaloneServerStateRecovery;
import com.ditrix.edt.mcp.server.utils.StandaloneServerStateRecovery.StartClaim;

public class ToolPublicationLocksSonarZeroTest extends PublicationLockAssertions
{
    @Test(timeout = 10000)
    public void standalonePublisherAndCloserUseTheSameMonitor() throws Exception
    {
        StandaloneLaunchPublication.PreparationPublicationLock lock = new StandaloneLaunchPublication.PreparationPublicationLock();
        Object monitor = monitor(lock);
        AtomicReference<StandaloneLaunch.StandalonePreparation> prepared = new AtomicReference<>();
        AtomicBoolean accepting = new AtomicBoolean(true);
        StandaloneLaunch.StandalonePreparation candidate = StandaloneLaunch.StandalonePreparation.failed("prepared");
        AtomicReference<StandaloneLaunch.StandalonePreparation> closed = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Method publish = method(StandaloneLaunchPublication.class, "publishStandalonePreparation", AtomicReference.class,
            StandaloneLaunchPublication.PreparationPublicationLock.class, AtomicBoolean.class, StandaloneLaunch.StandalonePreparation.class);
        Method close = method(StandaloneLaunchPublication.class, "closeStandalonePreparationPublication", AtomicReference.class,
            StandaloneLaunchPublication.PreparationPublicationLock.class, AtomicBoolean.class);
        Thread publisher = thread(() -> publish.invoke(null, prepared, lock, accepting, candidate), failure);
        Thread closer = thread(() -> closed.set((StandaloneLaunch.StandalonePreparation)
            close.invoke(null, prepared, lock, accepting)), failure);
        try
        {
            synchronized (monitor)
            {
                publisher.start();
                closer.start();
                assertBlockedOn(publisher, monitor);
                assertBlockedOn(closer, monitor);
                assertNull(prepared.get());
                assertTrue(accepting.get());
            }
        }
        finally
        {
            publisher.join(2000);
            closer.join(2000);
        }
        assertFalse(publisher.isAlive());
        assertFalse(closer.isAlive());
        assertNull(failure.get());
        assertFalse(accepting.get());
        assertSame("closure sees exactly the preparation that won publication", prepared.get(), closed.get());
        IProject project = mock(IProject.class);
        when(project.getName()).thenReturn("SonarPublicationLockProject");
        String applicationId = "ServerApplication.SonarPublication";
        try (StartClaim lateClaim = StandaloneServerStateRecovery.claimStartWithinBound(project, applicationId, null))
        {
            assertNotNull(lateClaim);
            assertNull("the late preparation owns the start claim before publication",
                StandaloneServerStateRecovery.claimStartWithinBound(project, applicationId, null));
            StandaloneLaunch.StandalonePreparation late = StandaloneLaunch.StandalonePreparation.ready(project, applicationId,
                null, null, null, false, lateClaim);
            publish.invoke(null, prepared, lock, accepting, late);
            try (StartClaim replacement = StandaloneServerStateRecovery.claimStartWithinBound(project, applicationId, null))
            {
                assertNotNull("rejecting a late result releases its unstarted claim", replacement);
            }
            assertSame("late results cannot replace the closed publication", closed.get(), prepared.get());
        }
    }
}
