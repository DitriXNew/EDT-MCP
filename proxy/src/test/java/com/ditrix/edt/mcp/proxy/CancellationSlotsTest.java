/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
// Mirrors com.ditrix.edt.mcp.server.transport.CancellationSlotsTest of the EDT plugin, which this module does not compile against.
// Everything but this note and the package line is identical to it; MirroredSourcesTest compares the two files.
package com.ditrix.edt.mcp.proxy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.Test;

/** A cancellation and the registration of its call, in either order, and the bounds on what is kept between them. */
public class CancellationSlotsTest
{
    private static final int RACES = 20_000;

    private static final int MAX_KEY = 12;

    private final long[] now = { 1_000_000L };

    private final CancellationSlots<Object> slots = new CancellationSlots<>(MAX_KEY, () -> now[0]);

    @Test
    public void cancellationRacingRegistrationAlwaysReachesTheCall() throws Exception
    {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try
        {
            int missed = 0;
            for (int i = 0; i < RACES; i++)
            {
                String key = "k" + i;
                Object call = new Object();
                CancellationSlots<Object> raced = new CancellationSlots<>(MAX_KEY, System::currentTimeMillis);
                CyclicBarrier start = new CyclicBarrier(2);
                Future<Boolean> register = pool.submit(() -> { start.await(); return raced.register("s", key, call); });
                Future<Object> cancel = pool.submit(() -> { start.await(); return raced.cancel("s", key); });
                boolean admitted = register.get(5, TimeUnit.SECONDS);
                Object reached = cancel.get(5, TimeUnit.SECONDS);
                // Either the cancellation found the registered call, or registration consumed its mark and told
                // the caller not to start: never a call that runs uncancelled.
                if (admitted && reached != call)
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
    public void aCancellationBeforeItsCallRefusesThatCallOnce()
    {
        assertNull("nothing to cancel yet", slots.cancel("s", "a"));
        assertEquals(1, slots.markCount());
        assertFalse("a call cancelled before it arrived must not start", slots.register("s", "a", new Object()));
        assertEquals("the mark is consumed", 0, slots.markCount());
        assertEquals("and the refused call is not registered", 0, slots.registeredCount());
        assertTrue("the same id may be used again", slots.register("s", "a", new Object()));
    }

    @Test
    public void aCancellationAfterItsCallReturnsThatCallEveryTime()
    {
        Object call = new Object();
        assertTrue(slots.register("s", "a", call));
        assertSame(call, slots.cancel("s", "a"));
        assertSame("the caller decides what a repeated cancellation means", call, slots.cancel("s", "a"));
        assertEquals("a registered call leaves no mark", 0, slots.markCount());
    }

    @Test
    public void aCancellationOfAnotherSessionDoesNotReachTheCall()
    {
        Object call = new Object();
        assertTrue(slots.register("s", "a", call));
        assertNull(slots.cancel("other", "a"));
        assertNull(slots.cancel("other", "b"));
        assertTrue("a foreign mark on the same id does not refuse the owner's call", slots.register("s", "b", new Object()));
    }

    @Test
    public void unregisteringLeavesANewerCallUnderTheSameKey()
    {
        // Equal but not the same: a call is told apart by identity.
        Object older = new String("call");
        Object newer = new String("call");
        slots.register("s", "a", older);
        slots.register("s", "a", newer);
        slots.unregister("s", "a", older);
        assertSame(newer, slots.cancel("s", "a"));
        slots.unregister("s", "a", newer);
        assertEquals(0, slots.registeredCount());
    }

    @Test
    public void anOverlongKeyLeavesNoMarkButStillReachesARegisteredCall()
    {
        String longest = "k".repeat(MAX_KEY);
        String overlong = "k".repeat(MAX_KEY + 1);
        assertNull(slots.cancel("s", overlong));
        assertEquals("no mark keeps a key that long", 0, slots.markCount());
        assertTrue(slots.register("s", overlong, new Object()));
        assertNull(slots.cancel("s", longest));
        assertEquals("a key of exactly the bound is kept", 1, slots.markCount());

        Object registered = new Object();
        String another = "y".repeat(MAX_KEY + 1);
        assertTrue(slots.register("s", another, registered));
        assertSame("a registered call is reached whatever the length of its key", registered, slots.cancel("s", another));
    }

    @Test
    public void aCallWithoutASessionOrAKeyIsNeitherRegisteredNorMarked()
    {
        assertTrue(slots.register(null, "a", new Object()));
        assertTrue(slots.register("s", null, new Object()));
        assertNull(slots.cancel(null, "a"));
        assertNull(slots.cancel("s", null));
        slots.unregister(null, "a", new Object());
        slots.forget(null);
        assertEquals(0, slots.registeredCount());
        assertEquals(0, slots.markCount());
    }

    @Test
    public void aRepeatedCancellationRefreshesItsMarkWithoutAddingOne()
    {
        slots.cancel("s", "a");
        now[0] += 9_000L;
        slots.cancel("s", "a");
        assertEquals(1, slots.markCount());
        now[0] += 9_000L;
        assertFalse("the mark counts its lifetime from the last cancellation", slots.register("s", "a", new Object()));
    }

    @Test
    public void aClosedSessionForgetsItsMarksOnly()
    {
        slots.cancel("s", "a");
        slots.cancel("other", "a");
        Object call = new Object();
        slots.register("s", "b", call);
        slots.forget("s");
        assertEquals(1, slots.markCount());
        assertTrue(slots.register("s", "a", new Object()));
        assertFalse(slots.register("other", "a", new Object()));
        assertSame("a call in progress is not a mark", call, slots.cancel("s", "b"));
    }

    @Test
    public void aMarkExpiresAfterItsLifetime()
    {
        slots.cancel("s", "a");
        now[0] += CancellationSlots.MARK_TTL_MS + 1;
        assertTrue("an expired cancellation must not refuse a later call", slots.register("s", "a", new Object()));
        assertEquals(0, slots.markCount());
        slots.cancel("s", "b");
        now[0] += CancellationSlots.MARK_TTL_MS - 1;
        assertFalse("a live one still does", slots.register("s", "b", new Object()));
    }

    @Test
    public void expiredMarksMakeRoomForNewOnes()
    {
        for (int i = 0; i < CancellationSlots.MARK_LIMIT; i++)
        {
            slots.cancel("s", "k" + i);
        }
        now[0] += CancellationSlots.MARK_TTL_MS + 1;
        slots.cancel("s", "fresh");
        assertEquals("the expired marks are gone", 1, slots.markCount());
        assertFalse("a full table of expired marks must not drop a new cancellation",
            slots.register("s", "fresh", new Object()));
    }

    @Test
    public void marksOfAnIdleSessionAreDroppedByAge()
    {
        slots.cancel("idle", "a");
        now[0] += CancellationSlots.MARK_TTL_MS + 1;
        slots.cancel("s", "b");
        assertEquals("the next cancellation sweeps what outlived its lifetime, well below the limit", 1,
            slots.markCount());
    }

    @Test
    public void marksAreBounded()
    {
        for (int i = 0; i < 1000; i++)
        {
            slots.cancel("s", "k" + i);
        }
        assertEquals(CancellationSlots.MARK_LIMIT, slots.markCount());
        int refused = 0;
        for (int i = 0; i < 1000; i++)
        {
            if (!slots.register("s", "k" + i, new Object()))
            {
                refused++;
            }
        }
        assertEquals("only the bounded number of early cancellations is kept", CancellationSlots.MARK_LIMIT, refused);
    }

    @Test
    public void concurrentCancellationsNeverExceedTheBound() throws Exception
    {
        ExecutorService pool = Executors.newFixedThreadPool(16);
        try
        {
            CyclicBarrier start = new CyclicBarrier(16);
            List<Future<?>> futures = new ArrayList<>();
            for (int t = 0; t < 16; t++)
            {
                int thread = t;
                futures.add(pool.submit(() -> {
                    start.await();
                    for (int i = 0; i < 100; i++)
                    {
                        slots.cancel("s", "k" + (thread * 1000 + i));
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
                    if (!slots.register("s", "k" + (t * 1000 + i), new Object()))
                    {
                        kept++;
                    }
                }
            }
            assertEquals("exactly the bound, never more", CancellationSlots.MARK_LIMIT, kept);
        }
        finally
        {
            pool.shutdownNow();
        }
    }
}
