/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;

import com.ditrix.edt.mcp.server.ActiveToolCall.Outcome;
import com.ditrix.edt.mcp.server.transport.ToolCallResponder;

/** The cancellation registry: a cancellation and the registration of its call, in either order. */
public class McpServerCallRegistryTest
{
    private static final int RACES = 20_000;

    private static ActiveToolCall call(Object id)
    {
        return new ActiveToolCall(new ToolCallResponder() {
            @Override public void send(String response) { /* nothing is delivered in this test */ }
        }, "tool", id, null);
    }

    @Test
    public void cancellationRacingRegistrationAlwaysReachesTheCall() throws Exception
    {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try
        {
            int missed = 0;
            for (int i = 0; i < RACES; i++)
            {
                int id = i;
                McpServer server = new McpServer();
                ActiveToolCall call = call(id);
                CyclicBarrier start = new CyclicBarrier(2);
                Future<Boolean> register = pool.submit(() -> { start.await(); return server.registerToolCall("s", call); });
                Future<?> cancel = pool.submit(() -> { start.await(); server.cancelToolCall("s", id); return null; });
                boolean admitted = register.get(5, TimeUnit.SECONDS);
                cancel.get(5, TimeUnit.SECONDS);
                // Either the cancellation found the registered call, or registration consumed its mark
                // and told the caller not to start: never a call that runs uncancelled.
                if (admitted && call.getOutcome() != Outcome.CANCELLED)
                {
                    missed++;
                }
            }
            assertEquals("cancellations lost to the register/cancel race", 0, missed);
        }
        finally
        {
            pool.shutdownNow();
        }
    }

    @Test
    public void cancellationBeforeRegistrationRefusesTheCall()
    {
        McpServer server = new McpServer();
        assertFalse("nothing to cancel yet", server.cancelToolCall("s", 7));
        ActiveToolCall call = call(7);
        assertFalse("a call cancelled before it arrived must not start", server.registerToolCall("s", call));
        assertFalse("registration must not select an outcome itself", call.hasResponded());
        assertTrue("the mark is consumed: the same id may be used again", server.registerToolCall("s", call(7)));
    }

    @Test
    public void anOversizedIdLeavesNoMarkButStillReachesARegisteredCall()
    {
        McpServer server = new McpServer();
        String huge = "x".repeat(McpServer.EARLY_CANCELLATION_MAX_ID_CHARS + 1);
        server.cancelToolCall("s", huge);
        assertTrue("no mark keeps an id that long", server.registerToolCall("s", call(huge)));
        ActiveToolCall registered = call("y".repeat(McpServer.EARLY_CANCELLATION_MAX_ID_CHARS + 1));
        assertTrue(server.registerToolCall("s", registered));
        assertTrue("a registered call is still reached",
            server.cancelToolCall("s", "y".repeat(McpServer.EARLY_CANCELLATION_MAX_ID_CHARS + 1)));
        assertTrue(registered.hasResponded());
    }

    @Test
    public void aCompositeIdLeavesNoMark()
    {
        // Gson hands an array or object requestId over as a List / Map: it names no call and must not be kept.
        McpServer server = new McpServer();
        assertFalse(server.cancelToolCall("s", java.util.List.of("x".repeat(100))));
        assertFalse(server.cancelToolCall("s", java.util.Map.of("k", "v")));
        assertEquals(0, server.cancellationMarkCount());
    }

    @Test
    public void cancellationAfterRegistrationSelectsCancelledOnce()
    {
        McpServer server = new McpServer();
        ActiveToolCall call = call("a");
        assertTrue(server.registerToolCall("s", call));
        assertTrue(server.cancelToolCall("s", "a"));
        assertEquals(Outcome.CANCELLED, call.getOutcome());
        assertFalse("a repeated cancellation changes nothing", server.cancelToolCall("s", "a"));
    }

    @Test
    public void cancellationOfAnotherSessionDoesNotReachTheCall()
    {
        McpServer server = new McpServer();
        ActiveToolCall call = call(1);
        assertTrue(server.registerToolCall("s", call));
        assertFalse(server.cancelToolCall("other", 1));
        assertFalse(call.hasResponded());
        assertFalse(server.cancelToolCall("other", 2));
        assertTrue("a foreign mark on the same id does not block the owner's call", server.registerToolCall("s", call(2)));
    }

    @Test
    public void unregisterLeavesANewerCallWithTheSameKey()
    {
        McpServer server = new McpServer();
        ActiveToolCall older = call(3);
        ActiveToolCall newer = call(3);
        server.registerToolCall("s", older);
        server.registerToolCall("s", newer);
        server.unregisterToolCall("s", older);
        assertTrue(server.cancelToolCall("s", 3));
        assertTrue(newer.hasResponded());
        assertFalse(older.hasResponded());
    }

    @Test
    public void closedSessionForgetsItsMarks()
    {
        McpServer server = new McpServer();
        server.cancelToolCall("s", 4);
        server.forgetCancellations("s");
        assertTrue(server.registerToolCall("s", call(4)));
    }

    @Test
    public void aMarkExpiresAfterItsLifetime()
    {
        McpServer server = new McpServer();
        long[] now = { 1_000_000L };
        server.clock = () -> now[0];
        server.cancelToolCall("s", 5);
        now[0] += 10_001L;
        assertTrue("an expired cancellation must not refuse a later call", server.registerToolCall("s", call(5)));
        server.cancelToolCall("s", 6);
        now[0] += 9_999L;
        assertFalse("a live one still does", server.registerToolCall("s", call(6)));
    }

    @Test
    public void expiredMarksMakeRoomForNewOnes()
    {
        McpServer server = new McpServer();
        long[] now = { 1_000_000L };
        server.clock = () -> now[0];
        for (int i = 0; i < 256; i++)
        {
            server.cancelToolCall("s", i);
        }
        now[0] += 10_001L;
        server.cancelToolCall("s", "fresh");
        assertFalse("a full table of expired marks must not drop a new cancellation",
            server.registerToolCall("s", call("fresh")));
    }

    @Test
    public void concurrentCancellationsNeverExceedTheBound() throws Exception
    {
        McpServer server = new McpServer();
        ExecutorService pool = Executors.newFixedThreadPool(16);
        try
        {
            CyclicBarrier start = new CyclicBarrier(16);
            List<Future<?>> futures = new java.util.ArrayList<>();
            for (int t = 0; t < 16; t++)
            {
                int thread = t;
                futures.add(pool.submit(() -> {
                    start.await();
                    for (int i = 0; i < 100; i++)
                    {
                        server.cancelToolCall("s", thread * 1000 + i);
                    }
                    return null;
                }));
            }
            for (Future<?> future : futures)
            {
                future.get(10, TimeUnit.SECONDS);
            }
            int kept = 0;
            for (int t = 0; t < 16; t++)
            {
                for (int i = 0; i < 100; i++)
                {
                    if (!server.registerToolCall("s", call(t * 1000 + i)))
                    {
                        kept++;
                    }
                }
            }
            assertEquals("exactly the bound, never more", 256, kept);
        }
        finally
        {
            pool.shutdownNow();
        }
    }

    @Test
    public void marksAreBounded()
    {
        McpServer server = new McpServer();
        for (int i = 0; i < 1000; i++)
        {
            server.cancelToolCall("s", i);
        }
        AtomicInteger refused = new AtomicInteger();
        for (int i = 0; i < 1000; i++)
        {
            if (!server.registerToolCall("s", call(i)))
            {
                refused.incrementAndGet();
            }
        }
        assertEquals("only the bounded number of early cancellations is kept", 256, refused.get());
    }
}
