/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import com.ditrix.edt.mcp.server.ActiveToolCall.Outcome;
import com.ditrix.edt.mcp.server.protocol.WireIds;
import com.ditrix.edt.mcp.server.transport.ToolCallResponder;

/**
 * How the server joins a call's request id to the cancellation registry. The registry itself - the race between
 * a cancellation and its call, the lifetime and the bounds of the marks - is {@code CancellationSlotsTest}; the
 * id rule is {@code WireIdsTest}.
 */
public class McpServerCallRegistryTest
{
    private static ActiveToolCall call(Object id)
    {
        return new ActiveToolCall(new ToolCallResponder() {
            @Override public void send(String response) { /* nothing is delivered in this test */ }
        }, "tool", id, null);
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
    }

    @Test
    public void anIdBuiltInCodeNamesTheCallWhateverItsNumberType()
    {
        McpServer server = new McpServer();
        ActiveToolCall call = call(3L);
        assertTrue(server.registerToolCall("s", call));
        assertFalse("the string \"3\" is another id", server.cancelToolCall("s", "3"));
        assertFalse(call.hasResponded());
        assertTrue(server.cancelToolCall("s", 3.0));
        assertEquals(Outcome.CANCELLED, call.getOutcome());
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
        assertTrue(server.registerToolCall("s", call(huge)));
        ActiveToolCall registered = call("y".repeat(WireIds.MAX_MARK_ID_CHARS + 1));
        assertTrue(server.registerToolCall("s", registered));
        assertTrue("a registered call is still reached",
            server.cancelToolCall("s", "y".repeat(WireIds.MAX_MARK_ID_CHARS + 1)));
        assertTrue(registered.hasResponded());
    }

    @Test
    public void aCompositeIdLeavesNoMark()
    {
        // An array or object requestId (a List / Map once parsed) names no call and must not be kept.
        McpServer server = new McpServer();
        assertFalse(server.cancelToolCall("s", java.util.List.of("x".repeat(100))));
        assertFalse(server.cancelToolCall("s", java.util.Map.of("k", "v")));
        assertFalse(server.cancelToolCall("s", Boolean.TRUE));
        assertFalse(server.cancelToolCall("s", null));
        assertEquals(0, server.cancellationMarkCount());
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
        assertEquals(1, server.registeredCallCount());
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
        assertEquals(0, server.cancellationMarkCount());
        assertTrue(server.registerToolCall("s", call(4)));
    }

    @Test
    public void theMarksRunOnTheServersClock()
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
}
