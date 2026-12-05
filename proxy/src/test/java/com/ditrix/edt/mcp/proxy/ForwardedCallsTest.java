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


import org.junit.Test;

import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

/**
 * The proxy's tickets for forwarded calls: the cancel/send order, where a cancellation goes, and who answers.
 * Which call an id names and the life of an early cancellation are {@link WireIdsTest} and
 * {@link CancellationSlotsTest}; here they are only shown to be wired in.
 */
public class ForwardedCallsTest
{
    private final Backend backend = FakeBackend.handleAt(1);

    @Test
    public void aCancellationBeforeTheCallRefusesItAndIsConsumed()
    {
        ForwardedCalls calls = new ForwardedCalls();
        assertNull("nothing to forward yet", calls.cancel("s", new JsonPrimitive(7)));
        assertNull("the call is refused", open(calls, new JsonPrimitive(7)));
        assertNotNull("the mark is consumed", open(calls, new JsonPrimitive(7)));
    }

    @Test
    public void aCancellationBeforeTheSendRefusesTheSendAndIsNotForwarded() throws Exception
    {
        ForwardedCalls calls = new ForwardedCalls();
        ForwardedCalls.Call call = open(calls, new JsonPrimitive(3));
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
        ForwardedCalls.Call call = open(calls, new JsonPrimitive(4));
        call.sending("backend-session");
        ForwardedCalls.Target target = calls.cancel("s", new JsonPrimitive(4));
        assertNotNull(target);
        assertSame(backend, target.backend());
        assertEquals("backend-session", target.session());
        assertNull("another proxy session reaches nothing", calls.cancel("other", new JsonPrimitive(4)));
    }

    @Test
    public void aCancellationNamesItsCallByTheIdAsTheClientWroteIt()
    {
        ForwardedCalls calls = new ForwardedCalls();
        // 2^53 and 2^53 + 1 are one double and two ids: the id reaches the key as the token the client wrote.
        calls.cancel("s", JsonParser.parseString("9007199254740992"));
        assertNotNull("another id", open(calls, JsonParser.parseString("9007199254740993")));
        assertNull("the id it named", open(calls, JsonParser.parseString("9007199254740992")));
        calls.cancel("s", JsonParser.parseString("1e2"));
        assertNull("the same number, spelled differently", open(calls, new JsonPrimitive(100)));
    }

    @Test
    public void theIdBoundIsMeasuredOnTheIdItself()
    {
        ForwardedCalls calls = new ForwardedCalls();
        String longest = "x".repeat(WireIds.MAX_MARK_ID_CHARS);
        calls.cancel("s", new JsonPrimitive(longest));
        assertNull("an id of exactly the bound keeps its mark", open(calls, new JsonPrimitive(longest)));
        String tooLong = longest + "x";
        calls.cancel("s", new JsonPrimitive(tooLong));
        assertNotNull("no mark keeps a longer id", open(calls, new JsonPrimitive(tooLong)));
    }

    @Test
    public void aRepeatedCancellationIsForwardedOnce() throws Exception
    {
        ForwardedCalls calls = new ForwardedCalls();
        ForwardedCalls.Call call = open(calls, new JsonPrimitive(6));
        call.sending("backend-session");
        assertNotNull("the first one goes to the backend", calls.cancel("s", new JsonPrimitive(6)));
        assertNull("a repeat adds nothing to forward", calls.cancel("s", new JsonPrimitive(6)));
    }

    @Test
    public void aCancellationRelayForAFinishedCallIsNotSent() throws Exception
    {
        ForwardedCalls calls = new ForwardedCalls();
        ForwardedCalls.Call call = open(calls, new JsonPrimitive(8));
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
        ForwardedCalls.Call call = open(calls, new JsonPrimitive(9));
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
        ForwardedCalls.Call call = open(calls, new JsonPrimitive(10));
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
        ForwardedCalls.Call call = open(calls, new JsonPrimitive(11));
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
        ForwardedCalls.Call call = open(calls, new JsonPrimitive(5));
        call.sending(null);
        assertNull("the backend could not tell clients apart", calls.cancel("s", new JsonPrimitive(5)));
    }

    @Test
    public void aCallWhoseAnswerIsDecidedNoLongerHoldsItsId() throws Exception
    {
        ForwardedCalls calls = new ForwardedCalls();
        ForwardedCalls.Call answered = open(calls, new JsonPrimitive(6));
        answered.sending("backend-session");
        assertNull("under way: its id is held", open(calls, new JsonPrimitive(6)));
        assertTrue(answered.claimAnswer());

        // Its answer is being written, and its client may read it before the handler closes the call.
        ForwardedCalls.Call next = open(calls, new JsonPrimitive(6));
        assertNotNull("a request reusing the id once the answer is decided is a new call", next);
        calls.close("s", new JsonPrimitive(6), answered);
        next.sending("backend-session-2");
        assertEquals("closing the answered call leaves the new one, which a cancellation reaches", "backend-session-2",
            calls.cancel("s", new JsonPrimitive(6)).session());
    }

    /** Opens a call the way the proxy does: before its route is known, then handed to its backend. */
    private ForwardedCalls.Call open(ForwardedCalls calls, com.google.gson.JsonElement id)
    {
        ForwardedCalls.Call call = new ForwardedCalls.Call();
        if (calls.open("s", id, call) != CancellationSlots.Registration.REGISTERED) //$NON-NLS-1$
        {
            return null;
        }
        call.handOff(backend);
        return call;
    }
}
