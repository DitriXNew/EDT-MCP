// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server;

import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.Test;
import org.mockito.ArgumentCaptor;

import com._1c.g5.v8.dt.lifecycle.IServiceContextLifecycleListener;
import com._1c.g5.v8.dt.lifecycle.IServicesOrchestrator;
import com.ditrix.edt.mcp.server.utils.ProjectRestartEvidence;

/** Listener ownership regressions without constructing a UI plugin or starting EDT. */
public class ActivatorRestartEvidenceTest
{
    @Test
    public void stopBetweenRegistrationAndPublicationRemovesTheListener() throws Exception
    {
        var orchestrator = mock(IServicesOrchestrator.class);
        var owner = new Activator.RestartEvidenceOwner();
        var registered = new CountDownLatch(1);
        var publish = new CountDownLatch(1);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try
        {
            var start = executor.submit(() -> owner.start(() -> {
                var journal = new ProjectRestartEvidence(orchestrator);
                registered.countDown();
                try
                {
                    assertTrue(publish.await(5, TimeUnit.SECONDS));
                }
                catch (InterruptedException e)
                {
                    journal.close();
                    Thread.currentThread().interrupt();
                    throw new AssertionError(e);
                }
                catch (AssertionError e)
                {
                    journal.close();
                    throw e;
                }
                return journal;
            }));
            assertTrue(registered.await(5, TimeUnit.SECONDS));
            owner.close();
            publish.countDown();
            start.get(5, TimeUnit.SECONDS);
            owner.close();
            var listener = ArgumentCaptor.forClass(IServiceContextLifecycleListener.class);
            verify(orchestrator).addListener(listener.capture());
            verify(orchestrator, times(1)).removeListener(listener.getValue());
        }
        finally
        {
            publish.countDown();
            owner.close();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    @Test
    public void stopAfterPublicationRemovesTheListenerOnce()
    {
        var orchestrator = mock(IServicesOrchestrator.class);
        try (var owner = new Activator.RestartEvidenceOwner())
        {
            owner.start(() -> new ProjectRestartEvidence(orchestrator));
        }
        var listener = ArgumentCaptor.forClass(IServiceContextLifecycleListener.class);
        verify(orchestrator).addListener(listener.capture());
        verify(orchestrator, times(1)).removeListener(listener.getValue());
    }
}
