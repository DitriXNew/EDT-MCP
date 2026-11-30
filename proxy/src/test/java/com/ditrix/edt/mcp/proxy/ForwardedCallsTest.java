/**
 * MCP Server for EDT - Multi-EDT proxy
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.proxy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.net.http.HttpClient;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.Test;

import com.google.gson.JsonElement;
import com.google.gson.JsonPrimitive;

/** The proxy's tickets for forwarded calls: early marks, their lifetime and bound, and the cancel/send order. */
public class ForwardedCallsTest
{
    private final Backend backend = new Backend(1, HttpClient.newHttpClient(), 5);

    @Test
    public void aCancellationBeforeTheCallRefusesItAndIsConsumed()
    {
        ForwardedCalls calls = new ForwardedCalls();
        assertNull("nothing to forward yet", calls.cancel("s", new JsonPrimitive(7)));
        assertNull("the call is refused", calls.open("s", new JsonPrimitive(7), backend));
        assertNotNull("the mark is consumed", calls.open("s", new JsonPrimitive(7), backend));
    }

    @Test
    public void aMarkExpiresAfterItsLifetime()
    {
        ForwardedCalls calls = new ForwardedCalls();
        long[] now = { 1_000_000L };
        calls.clock = () -> now[0];
        calls.cancel("s", new JsonPrimitive(1));
        now[0] += ForwardedCalls.MARK_TTL_MS + 1;
        assertNotNull("an expired mark refuses nothing", calls.open("s", new JsonPrimitive(1), backend));
        calls.cancel("s", new JsonPrimitive(2));
        now[0] += ForwardedCalls.MARK_TTL_MS - 1;
        assertNull("a live mark still refuses", calls.open("s", new JsonPrimitive(2), backend));
    }

    @Test
    public void concurrentCancellationsNeverExceedTheBound() throws Exception
    {
        ForwardedCalls calls = new ForwardedCalls();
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
                        calls.cancel("s", new JsonPrimitive(thread * 1000 + i));
                    }
                    return null;
                }));
            }
            for (Future<?> future : futures)
            {
                future.get(10, TimeUnit.SECONDS);
            }
            int refused = 0;
            for (int t = 0; t < 16; t++)
            {
                for (int i = 0; i < 100; i++)
                {
                    if (calls.open("s", new JsonPrimitive(t * 1000 + i), backend) == null)
                    {
                        refused++;
                    }
                }
            }
            assertEquals("exactly the bound, never more", ForwardedCalls.MARK_LIMIT, refused);
        }
        finally
        {
            pool.shutdownNow();
        }
    }

    @Test
    public void aCancellationBeforeTheSendRefusesTheSendAndIsNotForwarded() throws Exception
    {
        ForwardedCalls calls = new ForwardedCalls();
        ForwardedCalls.Call call = calls.open("s", new JsonPrimitive(3), backend);
        assertNull("not sent yet: nothing to forward", calls.cancel("s", new JsonPrimitive(3)));
        try
        {
            call.sending("backend-session");
            fail("a cancelled call must not be sent");
        }
        catch (Backend.CancelledBeforeSendException expected)
        {
            // the send is refused
        }
    }

    @Test
    public void aCancellationAfterTheSendTargetsItsBackendSessionOnly() throws Exception
    {
        ForwardedCalls calls = new ForwardedCalls();
        ForwardedCalls.Call call = calls.open("s", new JsonPrimitive(4), backend);
        call.sending("backend-session");
        ForwardedCalls.Target target = calls.cancel("s", new JsonPrimitive(4));
        assertNotNull(target);
        assertSame(backend, target.backend());
        assertEquals("backend-session", target.session());
        assertNull("another proxy session reaches nothing", calls.cancel("other", new JsonPrimitive(4)));
    }

    @Test
    public void theDocumentedLifetimeAndBoundOfTheMarksHold()
    {
        // docs/clients.md and proxy/README.md promise these two numbers.
        assertEquals(10_000L, ForwardedCalls.MARK_TTL_MS);
        assertEquals(256, ForwardedCalls.MARK_LIMIT);
    }

    /** The rule: an integral value that fits in a long keys by that long, every other number by its raw text. */
    @Test(timeout = 5000)
    public void numbersKeyByTheirLongValueOrElseByTheirText()
    {
        assertEquals("n:100", key("100"));
        assertEquals("100.0 and 1e2 are the same long", key("100"), key("100.0"));
        assertEquals(key("100"), key("1e2"));
        assertEquals("n:-7", key("-7"));
        assertEquals("n:0", key("0.000"));
        assertEquals("a fraction keys by its text", "r:1.5", key("1.5"));
        assertEquals("beyond a long: by its text", "r:9223372036854775808", key("9223372036854775808"));
        // Never expanded, never thrown on - and equal exotic spellings deliberately do not match.
        assertEquals("r:1e100000000", key("1e100000000"));
        assertEquals("r:100e2147483647", key("100e2147483647"));
        assertEquals("r:1e2147483649", key("1e2147483649"));
        ForwardedCalls calls = new ForwardedCalls();
        assertNull(calls.cancel("s", com.google.gson.JsonParser.parseString("100e2147483647")));
        assertNull("the same spelling finds its mark", calls.open("s", com.google.gson.JsonParser.parseString("100e2147483647"), backend));
    }

    @Test(timeout = 5000)
    public void aHugeNumericIdIsKeyedWithoutParsingItsValue()
    {
        // A million digits take BigDecimal about 18 s to parse; such a number is keyed by its text at once. Gson's own
        // parser hands a literal this long over as a string, so the number is built directly here: the guard must
        // not depend on that.
        String huge = "1" + "0".repeat(1_000_000);
        JsonPrimitive number = new JsonPrimitive(new com.google.gson.internal.LazilyParsedNumber(huge));
        assertEquals("r:" + huge, ForwardedCalls.idKey(number));
    }

    private static String key(String literal)
    {
        JsonElement id = com.google.gson.JsonParser.parseString(literal);
        return ForwardedCalls.idKey(id);
    }

    @Test
    public void theIdBoundIsMeasuredOnTheIdItself()
    {
        ForwardedCalls calls = new ForwardedCalls();
        String longest = "x".repeat(ForwardedCalls.MARK_MAX_ID_CHARS);
        calls.cancel("s", new JsonPrimitive(longest));
        assertNull("an id of exactly the bound keeps its mark", calls.open("s", new JsonPrimitive(longest), backend));
        String tooLong = longest + "x";
        calls.cancel("s", new JsonPrimitive(tooLong));
        assertNotNull("no mark keeps a longer id", calls.open("s", new JsonPrimitive(tooLong), backend));
    }

    @Test
    public void aRepeatedCancellationIsForwardedOnce() throws Exception
    {
        ForwardedCalls calls = new ForwardedCalls();
        ForwardedCalls.Call call = calls.open("s", new JsonPrimitive(6), backend);
        call.sending("backend-session");
        assertNotNull("the first one goes to the backend", calls.cancel("s", new JsonPrimitive(6)));
        assertNull("a repeat adds nothing to forward", calls.cancel("s", new JsonPrimitive(6)));
    }

    @Test
    public void aCancellationRelayForAFinishedCallIsNotSent() throws Exception
    {
        ForwardedCalls calls = new ForwardedCalls();
        ForwardedCalls.Call call = calls.open("s", new JsonPrimitive(8), backend);
        call.sending("backend-session");
        ForwardedCalls.Target target = calls.cancel("s", new JsonPrimitive(8));
        assertTrue("the call still runs: the relay may send", target.stillOpen());
        calls.close("s", new JsonPrimitive(8), call);
        assertFalse("the call finished while the relay waited: its id may name another request now",
            target.stillOpen());
    }

    @Test
    public void aRetryAfterAStaleSessionEndsLocallyAgainAndNamesNoExpiredSession() throws Exception
    {
        ForwardedCalls calls = new ForwardedCalls();
        ForwardedCalls.Call call = calls.open("s", new JsonPrimitive(9), backend);
        int[] endedLocally = new int[1];
        assertTrue(call.onCancel(() -> endedLocally[0]++));
        call.beforeAttempt();
        call.sending("expired-session");
        // The backend no longer knew that session: another attempt begins with a handshake and a workspace check.
        call.beforeAttempt();

        assertNull("the expired session gets no cancellation", calls.cancel("s", new JsonPrimitive(9)));
        assertEquals("until the retry is sent the call ends locally", 1, endedLocally[0]);
    }

    @Test
    public void aCancellationAfterTheRetryWasSentTargetsTheReopenedSession() throws Exception
    {
        ForwardedCalls calls = new ForwardedCalls();
        ForwardedCalls.Call call = calls.open("s", new JsonPrimitive(10), backend);
        int[] endedLocally = new int[1];
        assertTrue(call.onCancel(() -> endedLocally[0]++));
        call.beforeAttempt();
        call.sending("expired-session");
        call.beforeAttempt();
        call.sending("reopened-session");

        ForwardedCalls.Target target = calls.cancel("s", new JsonPrimitive(10));
        assertNotNull(target);
        assertEquals("reopened-session", target.session());
        assertEquals("the backend runs it now: its answer ends the exchange", 0, endedLocally[0]);
    }

    @Test
    public void theLoserOfTheAnswerWaitsForTheWinnersWriteEvenWhenInterrupted() throws Exception
    {
        ForwardedCalls calls = new ForwardedCalls();
        ForwardedCalls.Call call = calls.open("s", new JsonPrimitive(11), backend);
        assertTrue("the winner", call.claimAnswer());
        boolean[] interruptKept = new boolean[1];
        Thread loser = new Thread(() -> {
            assertFalse(call.claimAnswer());
            call.awaitAnswer();
            interruptKept[0] = Thread.currentThread().isInterrupted();
        });
        loser.start();
        loser.interrupt();
        loser.join(300);
        // Returning here would let its caller close the exchange under the winner's write.
        assertTrue("the loser returned before the winner had written its answer", loser.isAlive());

        call.answerWritten();
        loser.join(5000);
        assertFalse(loser.isAlive());
        assertTrue("the interrupt is kept for the caller", interruptKept[0]);
    }

    @Test
    public void aSessionlessBackendGetsNoCancellation() throws Exception
    {
        ForwardedCalls calls = new ForwardedCalls();
        ForwardedCalls.Call call = calls.open("s", new JsonPrimitive(5), backend);
        call.sending(null);
        assertNull("the backend could not tell clients apart", calls.cancel("s", new JsonPrimitive(5)));
    }
}
