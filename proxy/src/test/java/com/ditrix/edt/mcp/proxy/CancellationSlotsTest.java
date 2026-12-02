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
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.Test;

/** A cancellation and the registration of its call, in either order, and the bounds on what is kept between them. */
public class CancellationSlotsTest
{
    private static final CancellationSlots.Registration REGISTERED = CancellationSlots.Registration.REGISTERED;

    private static final CancellationSlots.Registration CANCELLED = CancellationSlots.Registration.CANCELLED;

    private static final CancellationSlots.Registration DUPLICATE = CancellationSlots.Registration.DUPLICATE;

    private static final int RACES = 20_000;

    private static final int MAX_KEY = 12;

    private final long[] now = { 1_000_000L };

    /** The calls whose answer is decided. */
    private final Set<Object> answered = ConcurrentHashMap.newKeySet();

    private final CancellationSlots<Object> slots = new CancellationSlots<>(MAX_KEY, () -> now[0], answered::contains);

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
                CancellationSlots<Object> raced =
                    new CancellationSlots<>(MAX_KEY, System::currentTimeMillis, answered::contains);
                CyclicBarrier start = new CyclicBarrier(2);
                Future<CancellationSlots.Registration> register =
                    pool.submit(() -> { start.await(); return raced.claim("s", key, call); });
                Future<Object> cancel = pool.submit(() -> { start.await(); return raced.cancel("s", key); });
                boolean admitted = register.get(5, TimeUnit.SECONDS) == REGISTERED;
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
        assertEquals("a call cancelled before it arrived must not start", CANCELLED,
            slots.claim("s", "a", new Object()));
        assertEquals("the mark is consumed", 0, slots.markCount());
        assertEquals("and the refused call is not registered", 0, slots.registeredCount());
        assertEquals("the same id may be used again", REGISTERED, slots.claim("s", "a", new Object()));
    }

    @Test
    public void aCancellationAfterItsCallReturnsThatCallEveryTime()
    {
        Object call = new Object();
        assertEquals(REGISTERED, slots.claim("s", "a", call));
        assertSame(call, slots.cancel("s", "a"));
        assertSame("the caller decides what a repeated cancellation means", call, slots.cancel("s", "a"));
        assertEquals("a registered call leaves no mark", 0, slots.markCount());
    }

    @Test
    public void aCancellationOfAnotherSessionDoesNotReachTheCall()
    {
        Object call = new Object();
        assertEquals(REGISTERED, slots.claim("s", "a", call));
        assertNull(slots.cancel("other", "a"));
        assertNull(slots.cancel("other", "b"));
        assertEquals("a foreign mark on the same id does not refuse the owner's call", REGISTERED,
            slots.claim("s", "b", new Object()));
    }

    @Test
    public void aCallRepeatingTheIdOfOneInProgressIsRefusedAndTheFirstStaysReachable()
    {
        // Equal but not the same: a call is told apart by identity.
        Object first = new String("call");
        Object repeated = new String("call");
        assertEquals(REGISTERED, slots.claim("s", "a", first));
        assertEquals(DUPLICATE, slots.claim("s", "a", repeated));
        assertEquals(REGISTERED, slots.claim("other", "a", new Object()));
        slots.unregister("s", "a", repeated);
        assertSame("the refused call took nothing from the one that holds the id", first, slots.cancel("s", "a"));
        slots.unregister("s", "a", first);
        assertEquals("once the first is done the id is free again", REGISTERED,
            slots.claim("s", "a", repeated));
        slots.unregister("s", "a", first);
        assertSame("a call that is done takes nothing from a later one under its id", repeated, slots.cancel("s", "a"));
    }

    @Test
    public void aCallWhoseAnswerIsDecidedHoldsItsIdNoMore()
    {
        Object first = new Object();
        Object next = new Object();
        assertEquals(REGISTERED, slots.claim("s", "a", first));
        assertTrue("under way", slots.holds("s", "a"));
        assertFalse("in its session only", slots.holds("other", "a"));
        answered.add(first);
        assertFalse("its client may send the id again before the call is unregistered", slots.holds("s", "a"));
        assertEquals(REGISTERED, slots.claim("s", "a", next));
        assertTrue(slots.holds("s", "a"));
        slots.unregister("s", "a", first);
        assertSame("unregistering the answered call leaves the one in its place", next, slots.cancel("s", "a"));
        slots.cancel("s", "b");
        assertFalse("a mark holds no id", slots.holds("s", "b"));
    }

    @Test
    public void anOverlongKeyLeavesNoMarkButStillReachesARegisteredCall()
    {
        String longest = "k".repeat(MAX_KEY);
        String overlong = "k".repeat(MAX_KEY + 1);
        assertNull(slots.cancel("s", overlong));
        assertEquals("no mark keeps a key that long", 0, slots.markCount());
        assertEquals(REGISTERED, slots.claim("s", overlong, new Object()));
        assertNull(slots.cancel("s", longest));
        assertEquals("a key of exactly the bound is kept", 1, slots.markCount());

        Object registered = new Object();
        String another = "y".repeat(MAX_KEY + 1);
        assertEquals(REGISTERED, slots.claim("s", another, registered));
        assertSame("a registered call is reached whatever the length of its key", registered,
            slots.cancel("s", another));
    }

    @Test
    public void aCallWithoutASessionOrAKeyIsNeitherRegisteredNorMarked()
    {
        assertEquals(REGISTERED, slots.claim(null, "a", new Object()));
        assertEquals(REGISTERED, slots.claim("s", null, new Object()));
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
        assertEquals("the mark counts its lifetime from the last cancellation", CANCELLED,
            slots.claim("s", "a", new Object()));
    }

    @Test
    public void aClosedSessionForgetsItsMarksOnly()
    {
        slots.cancel("s", "a");
        slots.cancel("other", "a");
        Object call = new Object();
        slots.claim("s", "b", call);
        slots.forget("s");
        assertEquals(1, slots.markCount());
        assertEquals(REGISTERED, slots.claim("s", "a", new Object()));
        assertEquals(CANCELLED, slots.claim("other", "a", new Object()));
        assertSame("a call in progress is not a mark", call, slots.cancel("s", "b"));
    }

    @Test
    public void aMarkExpiresAfterItsLifetime()
    {
        slots.cancel("s", "a");
        now[0] += CancellationSlots.MARK_TTL_MS + 1;
        assertEquals("an expired cancellation must not refuse a later call", REGISTERED,
            slots.claim("s", "a", new Object()));
        assertEquals(0, slots.markCount());
        slots.cancel("s", "b");
        now[0] += CancellationSlots.MARK_TTL_MS - 1;
        assertEquals("a live one still does", CANCELLED, slots.claim("s", "b", new Object()));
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
        assertEquals("a full table of expired marks must not drop a new cancellation",
            CANCELLED, slots.claim("s", "fresh", new Object()));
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
            if (CANCELLED == slots.claim("s", "k" + i, new Object()))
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
                    if (CANCELLED == slots.claim("s", "k" + (t * 1000 + i), new Object()))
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
