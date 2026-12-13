/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static com.ditrix.edt.mcp.server.execution.CancellationSlots.Registration.CANCELLED;
import static com.ditrix.edt.mcp.server.execution.CancellationSlots.Registration.REGISTERED;

import org.junit.Test;

import com.ditrix.edt.mcp.server.execution.ActiveToolCall;
import com.ditrix.edt.mcp.server.execution.ActiveToolCall.Outcome;
import com.ditrix.edt.mcp.server.protocol.WireIds;
import com.ditrix.edt.mcp.server.execution.CancellationSlots;

/**
 * How the server joins a call's request id to the cancellation registry: the session it passes, the id it takes
 * from the call, the bound and the clock it gives the registry, and what a cancellation does with the call it finds.
 * The registry itself - the race between a cancellation and its call, the lifetime and the bounds of the marks - is
 * {@code CancellationSlotsTest}; the id rule is {@code WireIdsTest}.
 */
public class McpServerCallRegistryTest
{
    private static ActiveToolCall call(Object id)
    {
        return new ActiveToolCall(new RecordingResponder(), "tool", id, null);
    }

    @Test
    public void cancellationBeforeRegistrationRefusesTheCall()
    {
        McpServer server = new McpServer();
        assertFalse("nothing to cancel yet", server.cancelToolCall("s", 7));
        ActiveToolCall call = call(7);
        assertEquals("a call cancelled before it arrived must not start", CANCELLED, server.registerToolCall("s", call));
        assertFalse("registration must not select an outcome itself", call.hasResponded());
        assertEquals("the mark is consumed: the same id may be used again", REGISTERED,
            server.registerToolCall("s", call(7)));
    }

    @Test
    public void cancellationAfterRegistrationSelectsCancelledOnce()
    {
        McpServer server = new McpServer();
        ActiveToolCall call = call("a");
        assertEquals(REGISTERED, server.registerToolCall("s", call));
        assertTrue(server.cancelToolCall("s", "a"));
        assertEquals(Outcome.CANCELLED, call.getOutcome());
        assertFalse("a repeated cancellation changes nothing", server.cancelToolCall("s", "a"));
    }

    @Test
    public void aCallWhoseOutcomeIsSelectedNoLongerHoldsItsId()
    {
        McpServer server = new McpServer();
        ActiveToolCall answered = call("r");
        assertEquals(REGISTERED, server.registerToolCall("s", answered));
        assertEquals("under way: its id is held", CancellationSlots.Registration.DUPLICATE,
            server.registerToolCall("s", call("r")));
        assertTrue(answered.select(Outcome.RESULT, "{}"));

        // Its outcome is being written, and its client may read it before the delivery unregisters the call.
        ActiveToolCall next = call("r");
        assertEquals("a request reusing the id once the outcome is selected is a new call", REGISTERED,
            server.registerToolCall("s", next));
        server.unregisterToolCall("s", answered);
        assertTrue("unregistering the answered call leaves the new one, which a cancellation reaches",
            server.cancelToolCall("s", "r"));
        assertEquals(Outcome.CANCELLED, next.getOutcome());
    }

    @Test
    public void cancellationOfAnotherSessionDoesNotReachTheCall()
    {
        McpServer server = new McpServer();
        ActiveToolCall call = call(1);
        assertEquals(REGISTERED, server.registerToolCall("s", call));
        assertFalse(server.cancelToolCall("other", 1));
        assertFalse(call.hasResponded());
    }

    @Test
    public void anOversizedIdLeavesNoMarkButStillReachesARegisteredCall()
    {
        McpServer server = new McpServer();
        String longest = "x".repeat(WireIds.MAX_MARK_ID_CHARS);
        server.cancelToolCall("s", longest);
        assertEquals("an id of exactly the bound is kept: the bound is on the id, not on its key", 1,
            server.cancellationMarkCount());
        String huge = "x".repeat(WireIds.MAX_MARK_ID_CHARS + 1);
        server.cancelToolCall("s", huge);
        assertEquals("no mark keeps an id longer than that", 1, server.cancellationMarkCount());
        assertEquals(REGISTERED, server.registerToolCall("s", call(huge)));
        ActiveToolCall registered = call("y".repeat(WireIds.MAX_MARK_ID_CHARS + 1));
        assertEquals(REGISTERED, server.registerToolCall("s", registered));
        assertTrue("a registered call is still reached",
            server.cancelToolCall("s", "y".repeat(WireIds.MAX_MARK_ID_CHARS + 1)));
        assertTrue(registered.hasResponded());
    }

    @Test
    public void theMarksRunOnTheServersClock()
    {
        McpServer server = new McpServer();
        long[] now = { 1_000_000L };
        server.clock = () -> now[0];
        server.cancelToolCall("s", 5);
        now[0] += CancellationSlots.MARK_TTL_MS + 1;
        assertEquals("an expired cancellation must not refuse a later call", REGISTERED,
            server.registerToolCall("s", call(5)));
        server.cancelToolCall("s", 6);
        now[0] += CancellationSlots.MARK_TTL_MS - 1;
        assertEquals("a live one still does", CANCELLED, server.registerToolCall("s", call(6)));
    }
}
