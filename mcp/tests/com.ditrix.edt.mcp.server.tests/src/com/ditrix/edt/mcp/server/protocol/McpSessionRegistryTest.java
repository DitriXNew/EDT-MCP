/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.protocol;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;

import com.google.gson.JsonObject;

/**
 * Tests for {@link McpSessionRegistry}: the sessions the plugin issues, validates and closes.
 * The transport wiring (which status code each refusal produces) is asserted end-to-end by the
 * e2e suite; this locks the registry's own contract.
 */
public class McpSessionRegistryTest
{
    @Test
    public void testACreatedSessionIsValidAndCarriesItsCapabilities()
    {
        McpSessionRegistry registry = new McpSessionRegistry();
        ClientCapabilities declared = optedOutOfStructuredContent();

        String sessionId = registry.create(declared);

        assertNotNull("initialize must mint a session id", sessionId); //$NON-NLS-1$
        assertTrue("the id it just issued must validate", registry.isValid(sessionId)); //$NON-NLS-1$
        assertSame("the session must carry the capabilities THAT client declared", //$NON-NLS-1$
            declared, registry.capabilitiesOf(sessionId));
        assertEquals(1, registry.activeCount());
    }

    @Test
    public void testTwoClientsKeepTheirOwnCapabilities()
    {
        // The defect this registry exists for: one server-wide slot meant the LAST initialize
        // decided how everyone's tools/call was formatted.
        McpSessionRegistry registry = new McpSessionRegistry();
        ClientCapabilities optedOut = optedOutOfStructuredContent();

        String pickyClient = registry.create(optedOut);
        String defaultClient = registry.create(ClientCapabilities.ABSENT);

        assertNotEquals("each client gets its own session", pickyClient, defaultClient); //$NON-NLS-1$
        assertFalse("the opted-out client keeps its opt-out after a later initialize", //$NON-NLS-1$
            registry.capabilitiesOf(pickyClient).allowsStructuredContent());
        assertTrue("and the other client is unaffected by it", //$NON-NLS-1$
            registry.capabilitiesOf(defaultClient).allowsStructuredContent());
    }

    @Test
    public void testWhatAClientChangedForItselfGoesAwayWithItsSession()
    {
        McpSessionRegistry registry = new McpSessionRegistry();
        String first = registry.create(ClientCapabilities.ABSENT);
        String second = registry.create(ClientCapabilities.ABSENT);
        registry.clientOf(first).toolsets().add("debug"); //$NON-NLS-1$

        assertEquals("its next request sees it", Set.of("debug"), registry.clientOf(first).toolsets()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("another client does not", Set.of(), registry.clientOf(second).toolsets()); //$NON-NLS-1$
        registry.close(first);
        assertNull("closed by its client", registry.clientOf(first)); //$NON-NLS-1$
        while (registry.activeCount() < McpSessionRegistry.MAX_SESSIONS)
        {
            registry.create(ClientCapabilities.ABSENT);
        }
        registry.create(ClientCapabilities.ABSENT);
        assertNull("closed to make room", registry.clientOf(second)); //$NON-NLS-1$
        assertNull(registry.clientOf(null));
    }

    @Test
    public void testNullCapabilitiesAreStoredAsThePermissiveDefault()
    {
        McpSessionRegistry registry = new McpSessionRegistry();

        String sessionId = registry.create(null);

        assertSame(ClientCapabilities.ABSENT, registry.capabilitiesOf(sessionId));
    }

    @Test
    public void testAnUnknownOrAbsentIdIsNotASession()
    {
        McpSessionRegistry registry = new McpSessionRegistry();
        registry.create(ClientCapabilities.ABSENT);

        assertFalse("an id this registry never issued is not open", //$NON-NLS-1$
            registry.isValid("11111111-2222-3333-4444-555555555555")); //$NON-NLS-1$
        assertFalse("and neither is no id at all", registry.isValid(null)); //$NON-NLS-1$
        // null, not ABSENT: the transport tells these apart from an open session and answers 404.
        assertNull(registry.capabilitiesOf("11111111-2222-3333-4444-555555555555")); //$NON-NLS-1$
        assertNull(registry.capabilitiesOf(null));
    }

    @Test
    public void testCloseTerminatesTheSessionAndIsIdempotent()
    {
        McpSessionRegistry registry = new McpSessionRegistry();
        String sessionId = registry.create(ClientCapabilities.ABSENT);

        assertTrue("the first DELETE closes a session that was open", registry.close(sessionId)); //$NON-NLS-1$
        assertFalse("after which it no longer validates", registry.isValid(sessionId)); //$NON-NLS-1$
        assertNull("and its capabilities are gone with it", registry.capabilitiesOf(sessionId)); //$NON-NLS-1$
        assertFalse("a repeated DELETE closes nothing, but is not an error", //$NON-NLS-1$
            registry.close(sessionId));
        assertFalse("nor is a DELETE with no session id", registry.close(null)); //$NON-NLS-1$
        assertEquals(0, registry.activeCount());
    }

    @Test
    public void testClosingOneSessionLeavesTheOthersOpen()
    {
        McpSessionRegistry registry = new McpSessionRegistry();
        String first = registry.create(ClientCapabilities.ABSENT);
        String second = registry.create(ClientCapabilities.ABSENT);

        registry.close(first);

        assertFalse(registry.isValid(first));
        assertTrue("closing one client's session must not disconnect another", //$NON-NLS-1$
            registry.isValid(second));
        assertEquals(1, registry.activeCount());
    }

    @Test
    public void testAtTheCapANewSessionClosesTheLeastRecentlyUsedOne()
    {
        AtomicInteger full = new AtomicInteger();
        McpSessionRegistry registry = new McpSessionRegistry(sessionId -> false, full::incrementAndGet);
        List<String> ids = fill(registry);
        assertEquals("room is made at the cap only", 0, full.get()); //$NON-NLS-1$
        registry.capabilitiesOf(ids.get(0));

        String next = registry.create(ClientCapabilities.ABSENT);

        assertTrue("the new client is let in", registry.isValid(next)); //$NON-NLS-1$
        assertTrue("a session used since stays open", registry.isValid(ids.get(0))); //$NON-NLS-1$
        assertFalse("the one unused for longest is closed", registry.isValid(ids.get(1))); //$NON-NLS-1$
        assertTrue("and no other", registry.isValid(ids.get(2))); //$NON-NLS-1$
        assertEquals(McpSessionRegistry.MAX_SESSIONS, registry.activeCount());

        registry.create(ClientCapabilities.ABSENT);
        assertEquals("it is reported once", 1, full.get()); //$NON-NLS-1$
    }

    @Test
    public void testASessionWithACallUnderWayIsNotClosedToMakeRoom()
    {
        Set<String> busy = new HashSet<>();
        McpSessionRegistry registry = new McpSessionRegistry(busy::contains, () -> { });
        List<String> ids = fill(registry);
        busy.add(ids.get(0));

        assertNotNull(registry.create(ClientCapabilities.ABSENT));
        assertTrue(registry.isValid(ids.get(0)));
        assertFalse(registry.isValid(ids.get(1)));

        McpSessionRegistry allBusy = new McpSessionRegistry(sessionId -> true, () -> { });
        fill(allBusy);
        assertNull("nothing can be closed: refused instead of growing the map", //$NON-NLS-1$
            allBusy.create(ClientCapabilities.ABSENT));
        assertEquals(McpSessionRegistry.MAX_SESSIONS, allBusy.activeCount());
    }

    @Test
    public void testASessionWhoseRequestIsBeingDispatchedIsNotClosedToMakeRoom()
    {
        McpSessionRegistry registry = new McpSessionRegistry();
        String sessionId = registry.create(ClientCapabilities.ABSENT);
        assertNotNull(registry.enter(sessionId));
        assertNotNull("two requests at once", registry.enter(sessionId)); //$NON-NLS-1$
        assertNull("an unknown session is not entered", registry.enter("unknown")); //$NON-NLS-1$ //$NON-NLS-2$

        registry.leave(sessionId);
        fill(registry);
        fill(registry);
        assertTrue("the second request is still being dispatched", registry.isValid(sessionId)); //$NON-NLS-1$

        registry.leave(sessionId);
        registry.create(ClientCapabilities.ABSENT);
        assertFalse("now it is the one unused for longest", registry.isValid(sessionId)); //$NON-NLS-1$
    }

    private static List<String> fill(McpSessionRegistry registry)
    {
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < McpSessionRegistry.MAX_SESSIONS; i++)
        {
            ids.add(registry.create(ClientCapabilities.ABSENT));
        }
        assertEquals("each got a session", McpSessionRegistry.MAX_SESSIONS, registry.activeCount()); //$NON-NLS-1$
        return ids;
    }

    /** A client that explicitly declared it cannot accept {@code structuredContent}. */
    private static ClientCapabilities optedOutOfStructuredContent()
    {
        JsonObject experimental = new JsonObject();
        experimental.addProperty("structuredContent", false); //$NON-NLS-1$
        JsonObject capabilities = new JsonObject();
        capabilities.add("experimental", experimental); //$NON-NLS-1$
        ClientCapabilities parsed = ClientCapabilities.from(capabilities);
        assertFalse("fixture guard: this must be a real opt-out", parsed.allowsStructuredContent()); //$NON-NLS-1$
        return parsed;
    }
}
