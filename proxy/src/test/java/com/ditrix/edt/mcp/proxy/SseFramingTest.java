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
    @Test
    public void theLastEventsPayloadIsTheResponse()
    {
        assertEquals("{\"id\":2}", Backend.stripSseFraming( //$NON-NLS-1$
            "event: message\nid: 1\ndata: {\"progress\":1}\n\nevent: message\nid: 2\ndata: {\"id\":2}\n\n")); //$NON-NLS-1$
    }

    @Test
    public void theDataLinesOfOneEventAreJoinedWithANewline()
    {
        assertEquals("{\"a\":\n1}", Backend.stripSseFraming("data: {\"a\":\ndata: 1}\n\n")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("fields may sit between the data lines of one event", //$NON-NLS-1$
            "{\"a\":\n1}", Backend.stripSseFraming("data: {\"a\":\nid: 7\nevent: message\ndata: 1}\n\n")); //$NON-NLS-1$ //$NON-NLS-2$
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

    @Test
    public void onlyAnEmptyLineEndsAnEvent()
    {
        // A line of spaces is not an empty line: the relay never ended an event there, and a decoded response must
        // be cut into the same events as a relayed one.
        String body = "data: {\"a\":\n \ndata: 1}\n\n"; //$NON-NLS-1$
        assertEquals("{\"a\":\n1}", Backend.stripSseFraming(body)); //$NON-NLS-1$
        assertEquals("the relay keeps such an event whole too", body, McpProxyHandler.rewriteEnvelopesForTest(body)); //$NON-NLS-1$
    }
}
