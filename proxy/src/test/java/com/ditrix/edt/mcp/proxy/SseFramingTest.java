/**
 * MCP Server for EDT - Multi-EDT proxy
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.proxy;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/**
 * How the proxy reads a Server-Sent-Events body: the payload of the last event for a response it decodes, and
 * every event rewritten in place for one it relays - both through one reader, so both split a body into the same
 * events.
 */
public class SseFramingTest
{
    /**
     * The framings of one event whose payload comes in two {@code data:} lines - {@code %1$s} and {@code %2$s} - that
     * the decoder and the relay must both read as that one payload, joined with a newline: the one set of edge cases
     * for both (the relay's half is {@code ProxyRoutingIT}).
     */
    static final String[][] SPLIT_EVENTS = {
        { "data lines in a row", "event: message\ndata: %1$s\ndata: %2$s\n\n" }, //$NON-NLS-1$ //$NON-NLS-2$
        { "a field between the data lines", "event: message\ndata: %1$s\nid: 9\ndata: %2$s\n\n" }, //$NON-NLS-1$ //$NON-NLS-2$
        { "CRLF line endings", "event: message\r\ndata: %1$s\r\ndata: %2$s\r\n\r\n" }, //$NON-NLS-1$ //$NON-NLS-2$
        { "a line of spaces, which ends no event", "data: %1$s\n \ndata: %2$s\n\n" }, //$NON-NLS-1$ //$NON-NLS-2$
        { "no newline after the last line", "data: %1$s\ndata: %2$s" }, //$NON-NLS-1$ //$NON-NLS-2$
    };

    /**
     * @param framing one of {@link #SPLIT_EVENTS}
     * @param first the first data line's payload
     * @param second the second's
     * @return the event
     */
    static String splitEvent(String[] framing, String first, String second)
    {
        return String.format(java.util.Locale.ROOT, framing[1], first, second);
    }

    @Test
    public void everyFramingOfASplitPayloadDecodesToThatPayload()
    {
        for (String[] framing : SPLIT_EVENTS)
        {
            assertEquals(framing[0], "{\"a\":\n1}", Backend.stripSseFraming(splitEvent(framing, "{\"a\":", "1}"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
    }

    @Test
    public void theLastEventsPayloadIsTheResponse()
    {
        assertEquals("{\"id\":2}", Backend.stripSseFraming( //$NON-NLS-1$
            "event: message\nid: 1\ndata: {\"progress\":1}\n\nevent: message\nid: 2\ndata: {\"id\":2}\n\n")); //$NON-NLS-1$
    }

    @Test
    public void carriageReturnsAreLineEndingsNotPayload()
    {
        assertEquals("{\"id\":2}", Backend.stripSseFraming( //$NON-NLS-1$
            "event: message\r\ndata: {\"id\":1}\r\n\r\nevent: message\r\ndata: {\"id\":2}\r\n\r\n")); //$NON-NLS-1$
    }

    @Test
    public void aBodyThatIsNoEventStreamIsReturnedTrimmed()
    {
        assertEquals("{\"id\":1}", Backend.stripSseFraming("  {\"id\":1}\n")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("service unavailable", Backend.stripSseFraming("service unavailable\n")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("", Backend.stripSseFraming(null)); //$NON-NLS-1$
        assertEquals("an event without a payload is no response", "event: ping", //$NON-NLS-1$ //$NON-NLS-2$
            Backend.stripSseFraming("event: ping\n\n")); //$NON-NLS-1$
    }

    /** The plugin writes the same event, pinned to the same vector (its JsonRpcWireBytesTest). */
    @Test
    public void theEventTheProxyWritesIsTheSharedVector()
    {
        assertEquals(WireVectors.SSE_EVENT, SseBody.sseEvent(WireVectors.SSE_EVENT_ID, WireVectors.SSE_EVENT_MESSAGE));
    }

    @Test
    public void anEventTheRelayNeedNotRewriteIsKeptByteForByteInEveryFraming()
    {
        // Untouched, an event keeps every line where it was: the data lines are not joined, a field between them
        // stays there, a line of spaces does not end it, and no newline is added at the end.
        for (String[] framing : SPLIT_EVENTS)
        {
            String body = splitEvent(framing, "{\"jsonrpc\":\"2.0\",", "\"method\":\"notifications/progress\"}"); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals(framing[0], body, McpProxyHandler.rewriteEnvelopesForTest(body));
        }
    }
}
