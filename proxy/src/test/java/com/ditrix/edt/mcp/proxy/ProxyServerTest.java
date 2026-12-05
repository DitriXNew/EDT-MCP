/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.proxy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;

/**
 * Unit tests for {@link ProxyServer#isLoopbackRequest}: the address-check helper behind
 * {@code POST /admin/shutdown}'s loopback-only guard (issue #253 follow-up, spec section 7/8).
 * A genuinely non-loopback remote socket cannot be faked in an in-process integration test (see
 * {@link AdminShutdownIT} for the loopback-accepted wire behaviour), so the {@code 403} branch
 * is proven directly on this helper instead. And for how a stop writes the answers it decides.
 */
public class ProxyServerTest
{
    @Test
    public void testNullRemoteAddressIsNotLoopback()
    {
        assertFalse(ProxyServer.isLoopbackRequest(null));
    }

    @Test
    public void testLoopbackIpv4AddressIsAccepted()
    {
        InetSocketAddress loopback = new InetSocketAddress(InetAddress.getLoopbackAddress(), 54321);

        assertTrue(ProxyServer.isLoopbackRequest(loopback));
    }

    @Test
    public void testExplicit127AddressIsAccepted() throws UnknownHostException
    {
        InetAddress explicitLoopback = InetAddress.getByAddress(new byte[] { 127, 0, 0, 1 });

        assertTrue(ProxyServer.isLoopbackRequest(new InetSocketAddress(explicitLoopback, 1)));
    }

    /**
     * The helpers a stop writes its answers with ({@code Backend.stopCalls}): {@link ProxyServer#startAnswers} writes
     * them on at most {@link ProxyServer#STOP_ANSWER_THREADS} threads, however many EDTs the scan range holds, and
     * {@link ProxyServer#awaitAnswers} returns once they are written. It is given the test's patience to wait, so what
     * ends the wait here is the answers. How the stop itself waits for them is {@code ProxyStopIT}'s.
     */
    @Test
    public void theAnswerHelpersOfAStopWriteOnABoundedPoolAndTheWaitEndsOnceTheyAreWritten() throws InterruptedException
    {
        // More answers than one pool holds threads for: what one EDT's stop returns at most, and then some.
        int count = 2 * ProxyServer.STOP_ANSWER_THREADS + 1;
        CountDownLatch written = new CountDownLatch(1);
        CountDownLatch writing = new CountDownLatch(ProxyServer.STOP_ANSWER_THREADS);
        AtomicInteger done = new AtomicInteger();
        Set<Thread> writers = ConcurrentHashMap.newKeySet();
        List<Runnable> answers = new ArrayList<>();
        for (int i = 0; i < count; i++)
        {
            answers.add(() -> {
                writers.add(Thread.currentThread());
                writing.countDown();
                Poller.quietly(written);
                done.incrementAndGet();
            });
        }
        Thread stop = new Thread(() -> ProxyServer.awaitAnswers(ProxyServer.startAnswers(answers), Poller.PATIENCE_MS));
        try
        {
            stop.start();
            assertTrue("a pool's worth of answers is being written", Poller.quietly(writing)); //$NON-NLS-1$
            assertTrue("the stop waits for the answers it decided", stop.isAlive()); //$NON-NLS-1$
            assertEquals(0, done.get());
        }
        finally
        {
            written.countDown();
        }
        stop.join(Poller.PATIENCE_MS);
        assertFalse("the stop returns once they are written", stop.isAlive()); //$NON-NLS-1$
        assertEquals("every answer is written before the stop returns", count, done.get()); //$NON-NLS-1$
        assertTrue("no more threads than " + ProxyServer.STOP_ANSWER_THREADS + " wrote them: " + writers.size(), //$NON-NLS-1$ //$NON-NLS-2$
            writers.size() <= ProxyServer.STOP_ANSWER_THREADS);
    }

    @Test
    public void testNonLoopbackAddressIsRejected() throws UnknownHostException
    {
        InetAddress remote = InetAddress.getByAddress(new byte[] { 8, 8, 8, 8 });

        assertFalse(ProxyServer.isLoopbackRequest(new InetSocketAddress(remote, 54321)));
    }
}
