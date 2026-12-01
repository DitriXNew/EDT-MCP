/**
 * MCP Server for EDT - Multi-EDT proxy
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.proxy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.net.http.HttpClient;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.Test;

/**
 * The notifications the proxy sends a backend off the request threads: each backend has a bounded share of the
 * notifier pool, and that share must come back whatever becomes of a notification.
 */
public class BackendNotifierTest
{
    @Test
    public void aNotificationThatThrowsAnErrorGivesItsShareBack() throws Exception
    {
        Backend backend = new Backend(1, HttpClient.newHttpClient(), 5, null);
        // As many failing notifications as the backend has threads: a share that is not given back would leave
        // every later notification waiting in the queue for good.
        for (int i = 0; i < Backend.NOTIFIER_THREADS_PER_BACKEND; i++)
        {
            assertTrue(backend.notifyLater(() -> {
                throw new Error("a notification that fails hard"); //$NON-NLS-1$
            }));
        }
        Await.until("the failed notifications give their share back", () -> backend.notificationsUnderWay() == 0); //$NON-NLS-1$

        CountDownLatch sent = new CountDownLatch(1);
        assertTrue(backend.notifyLater(sent::countDown));

        assertTrue("the next notification is sent", sent.await(5, TimeUnit.SECONDS)); //$NON-NLS-1$
        Await.until("and nothing stays under way", () -> backend.notificationsUnderWay() == 0); //$NON-NLS-1$
        assertEquals(0, backend.notificationsUnderWay());
    }

    @Test
    public void aNotificationThatThrowsAnErrorWhileOthersWaitLetsThemGoOnInAThreadOfTheirOwn() throws Exception
    {
        Backend backend = new Backend(1, HttpClient.newHttpClient(), 5, null);
        assertEquals("one thread is held, one fails", 2, Backend.NOTIFIER_THREADS_PER_BACKEND); //$NON-NLS-1$
        CountDownLatch running = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch fail = new CountDownLatch(1);
        CountDownLatch rest = new CountDownLatch(2);
        try
        {
            assertTrue(backend.notifyLater(() -> {
                running.countDown();
                Await.quietly(release, 10_000);
            }));
            assertTrue(backend.notifyLater(() -> {
                running.countDown();
                Await.quietly(fail, 10_000);
                throw new Error("a notification that fails hard"); //$NON-NLS-1$
            }));
            assertTrue("the backend's threads are taken", running.await(5, TimeUnit.SECONDS)); //$NON-NLS-1$
            // These wait for one of the two.
            assertTrue(backend.notifyLater(rest::countDown));
            assertTrue(backend.notifyLater(rest::countDown));

            fail.countDown();

            assertTrue("the waiting notifications are sent while the other thread is still held", //$NON-NLS-1$
                rest.await(5, TimeUnit.SECONDS));
        }
        finally
        {
            release.countDown();
        }
        Await.until("and nothing stays under way", () -> backend.notificationsUnderWay() == 0); //$NON-NLS-1$
    }

    @Test
    public void aBackendWhoseThreadsAreTakenKeepsTheDocumentedNumberOfNotificationsWaitingAndDropsTheNext()
        throws Exception
    {
        Backend backend = new Backend(1, HttpClient.newHttpClient(), 5, null);
        CountDownLatch running = new CountDownLatch(Backend.NOTIFIER_THREADS_PER_BACKEND);
        CountDownLatch release = new CountDownLatch(1);
        try
        {
            for (int i = 0; i < Backend.NOTIFIER_THREADS_PER_BACKEND; i++)
            {
                assertTrue(backend.notifyLater(() -> {
                    running.countDown();
                    Await.quietly(release, 10_000);
                }));
            }
            assertTrue("the backend's threads are taken", running.await(5, TimeUnit.SECONDS)); //$NON-NLS-1$
            // The number README states.
            for (int i = 0; i < 256; i++)
            {
                assertTrue("notification " + i + " waits", backend.notifyLater(() -> { })); //$NON-NLS-1$ //$NON-NLS-2$
            }
            assertFalse("one more is dropped", backend.notifyLater(() -> { })); //$NON-NLS-1$
        }
        finally
        {
            release.countDown();
        }
        Await.until("the waiting notifications run once the threads are free", //$NON-NLS-1$
            () -> backend.notificationsUnderWay() == 0);
    }
}
