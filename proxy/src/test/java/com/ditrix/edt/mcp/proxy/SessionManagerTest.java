/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.proxy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Unit tests for {@link SessionManager}: session lifecycle ({@code create}/{@code isValid}/
 * {@code close}), rejection of unknown or {@code null} ids, idempotent close, the
 * active-session count, and the {@link SessionManager#MAX_SESSIONS} hard cap (issue #253
 * hardening).
 */
public class SessionManagerTest
{
    @Test
    public void admissionReclaimsOnlyIdleSessions()
    {
        java.util.concurrent.atomic.AtomicLong clock = new java.util.concurrent.atomic.AtomicLong();
        SessionManager sessions = new SessionManager(clock::get);
        String active = sessions.create(false);
        String idle = sessions.create();
        for (int i = 2; i < SessionManager.MAX_SESSIONS; i++)
        {
            org.junit.Assert.assertNotNull(sessions.create());
        }
        org.junit.Assert.assertNull(sessions.create());
        clock.set(java.time.Duration.ofMinutes(59).toNanos());
        org.junit.Assert.assertEquals(Boolean.FALSE, sessions.capabilityOf(active));
        clock.set(java.time.Duration.ofHours(1).toNanos());
        org.junit.Assert.assertNotNull(sessions.create());
        org.junit.Assert.assertNull(sessions.capabilityOf(idle));
        org.junit.Assert.assertEquals(Boolean.FALSE, sessions.capabilityOf(active));
        org.junit.Assert.assertEquals(2, sessions.activeCount());
    }

    @Test
    public void aReclaimedSessionIsReportedOutsideTheMonitorAndAFailingListenerDoesNotFailAdmission()
        throws Exception
    {
        java.util.concurrent.atomic.AtomicLong clock = new java.util.concurrent.atomic.AtomicLong();
        SessionManager sessions = new SessionManager(clock::get);
        String idle = sessions.create(true, DeliveryMode.PLAIN_TEXT);
        while (sessions.activeCount() < SessionManager.MAX_SESSIONS)
        {
            sessions.create();
        }
        clock.set(java.time.Duration.ofHours(1).toNanos());
        java.util.List<String> reported = new java.util.ArrayList<>();
        sessions.onReclaim((id, mode) -> {
            reported.add(id + " " + mode); //$NON-NLS-1$
            if (!id.equals(idle))
            {
                return;
            }
            // Another thread can use the manager meanwhile: the listener does not hold its monitor.
            java.util.concurrent.CompletableFuture<Integer> other =
                java.util.concurrent.CompletableFuture.supplyAsync(sessions::activeCount);
            try
            {
                other.get(5, java.util.concurrent.TimeUnit.SECONDS);
            }
            catch (Exception e)
            {
                throw new IllegalStateException(e);
            }
            throw new IllegalStateException("an EDT failed"); //$NON-NLS-1$
        });

        org.junit.Assert.assertNotNull("admitted although the listener failed", sessions.create()); //$NON-NLS-1$
        org.junit.Assert.assertEquals(SessionManager.MAX_SESSIONS, reported.size());
        org.junit.Assert.assertTrue(reported.contains(idle + " " + DeliveryMode.PLAIN_TEXT)); //$NON-NLS-1$
    }

    @Test
    public void aSessionWithARequestInFlightIsNotIdleAndItsIdleTimeStartsWhenTheRequestEnds()
    {
        java.util.concurrent.atomic.AtomicLong clock = new java.util.concurrent.atomic.AtomicLong();
        SessionManager sessions = new SessionManager(clock::get);
        String busy = sessions.create();
        org.junit.Assert.assertEquals(Boolean.TRUE, sessions.enter(busy, DeliveryMode.STRUCTURED));
        org.junit.Assert.assertEquals(Boolean.TRUE, sessions.enter(busy, DeliveryMode.STRUCTURED));
        fill(sessions);
        java.util.List<String> reclaimed = new java.util.ArrayList<>();
        sessions.onReclaim((id, mode) -> reclaimed.add(id));
        clock.set(java.time.Duration.ofHours(2).toNanos());

        org.junit.Assert.assertNotNull(sessions.create());
        org.junit.Assert.assertEquals("every idle session but the busy one", SessionManager.MAX_SESSIONS - 1, reclaimed.size()); //$NON-NLS-1$
        org.junit.Assert.assertFalse(reclaimed.contains(busy));
        sessions.leave(busy);
        sessions.leave(busy);
        fill(sessions);
        clock.set(java.time.Duration.ofHours(2).toNanos() + java.time.Duration.ofMinutes(59).toNanos());
        org.junit.Assert.assertNull("idle for 59 minutes since its last request ended", sessions.create()); //$NON-NLS-1$
        clock.set(java.time.Duration.ofHours(3).toNanos());
        org.junit.Assert.assertNotNull(sessions.create());
        org.junit.Assert.assertTrue(reclaimed.contains(busy));
    }

    private static void fill(SessionManager sessions)
    {
        while (sessions.activeCount() < SessionManager.MAX_SESSIONS)
        {
            sessions.create();
        }
    }

    @Test
    public void testCreateIssuesAValidSession()
    {
        SessionManager sessions = new SessionManager();

        String id = sessions.create();

        assertNotNull(id);
        assertTrue(sessions.isValid(id));
        assertEquals(1, sessions.activeCount());
    }

    @Test
    public void testCreateIssuesDistinctIds()
    {
        SessionManager sessions = new SessionManager();

        String first = sessions.create();
        String second = sessions.create();

        assertNotEquals(first, second);
        assertEquals(2, sessions.activeCount());
    }

    @Test
    public void testCloseInvalidatesTheSession()
    {
        SessionManager sessions = new SessionManager();
        String id = sessions.create();

        sessions.close(id);

        assertFalse(sessions.isValid(id));
        assertEquals(0, sessions.activeCount());
    }

    @Test
    public void testCloseIsIdempotent()
    {
        SessionManager sessions = new SessionManager();
        String id = sessions.create();

        sessions.close(id);
        sessions.close(id); // must not throw and must not go negative

        assertFalse(sessions.isValid(id));
        assertEquals(0, sessions.activeCount());
    }

    @Test
    public void testCloseNullIsIgnored()
    {
        SessionManager sessions = new SessionManager();
        sessions.create();

        sessions.close(null); // must not throw

        assertEquals(1, sessions.activeCount());
    }

    @Test
    public void testCloseUnknownIdIsIgnored()
    {
        SessionManager sessions = new SessionManager();
        sessions.create();

        sessions.close("never-issued"); //$NON-NLS-1$

        assertEquals(1, sessions.activeCount());
    }

    @Test
    public void testIsValidRejectsNullAndUnknownIds()
    {
        SessionManager sessions = new SessionManager();
        sessions.create();

        assertFalse(sessions.isValid(null));
        assertFalse(sessions.isValid("not-a-real-session")); //$NON-NLS-1$
    }

    @Test
    public void testActiveCountReflectsMultipleSessionsIndependently()
    {
        SessionManager sessions = new SessionManager();
        String a = sessions.create();
        String b = sessions.create();
        String c = sessions.create();

        sessions.close(b);

        assertEquals(2, sessions.activeCount());
        assertTrue(sessions.isValid(a));
        assertFalse(sessions.isValid(b));
        assertTrue(sessions.isValid(c));
    }

    @Test
    public void testActiveCountStartsAtZero()
    {
        SessionManager sessions = new SessionManager();

        assertEquals(0, sessions.activeCount());
    }

    /**
     * Fills the session set exactly to {@link SessionManager#MAX_SESSIONS}, then proves the
     * next {@code create()} is rejected ({@code null}, no growth) while every session created
     * under the cap remains valid — the hard cap must not evict or corrupt existing sessions.
     */
    @Test
    public void testCreateReturnsNullPastCapAndExistingSessionsStayValid()
    {
        SessionManager sessions = new SessionManager();
        String first = sessions.create();
        for (int i = 1; i < SessionManager.MAX_SESSIONS; i++)
        {
            assertNotNull("create must succeed under the cap (i=" + i + ")", sessions.create());
        }
        assertEquals(SessionManager.MAX_SESSIONS, sessions.activeCount());

        String rejected = sessions.create();

        assertNull("create must return null once MAX_SESSIONS is reached", rejected);
        assertEquals("a rejected create must not grow the session set",
            SessionManager.MAX_SESSIONS, sessions.activeCount());
        assertTrue("sessions created under the cap must remain valid", sessions.isValid(first));
    }

    /**
     * After a rejection at the cap, closing one existing session must free exactly one slot -
     * proving the cap check is a live size comparison, not a one-shot latch.
     */
    @Test
    public void testCreateSucceedsAgainAfterClosingASessionAtTheCap()
    {
        SessionManager sessions = new SessionManager();
        String toClose = sessions.create();
        for (int i = 1; i < SessionManager.MAX_SESSIONS; i++)
        {
            sessions.create();
        }
        assertNull("must be rejected while at the cap", sessions.create());

        sessions.close(toClose);
        String afterClose = sessions.create();

        assertNotNull("create must succeed again once a slot is freed", afterClose);
        assertEquals(SessionManager.MAX_SESSIONS, sessions.activeCount());
    }

    /**
     * The structuredContent capability belongs to the SESSION: several clients share one proxy, so
     * one client's opt-out must not change what another client receives.
     */
    @Test
    public void testStructuredContentCapabilityIsPerSession()
    {
        SessionManager sessions = new SessionManager();

        String optedOut = sessions.create(false);
        String normal = sessions.create(true);

        assertFalse("the opted-out session must report its opt-out", //$NON-NLS-1$
            sessions.allowsStructuredContent(optedOut));
        assertTrue("another client's session must be unaffected", //$NON-NLS-1$
            sessions.allowsStructuredContent(normal));
    }

    /**
     * Everything that is not an explicit opt-out keeps the permissive default - including a session
     * created by the capability-less {@link SessionManager#create()}, an unknown id (a call whose
     * session was already closed) and a missing header.
     */
    @Test
    public void testUnknownAndDefaultSessionsAllowStructuredContent()
    {
        SessionManager sessions = new SessionManager();

        assertTrue("create() must default to allowing structuredContent", //$NON-NLS-1$
            sessions.allowsStructuredContent(sessions.create()));
        assertTrue("an unknown session must not suppress the field", //$NON-NLS-1$
            sessions.allowsStructuredContent("no-such-session")); //$NON-NLS-1$
        assertTrue("a missing session header must not suppress the field", //$NON-NLS-1$
            sessions.allowsStructuredContent(null));
    }

    /**
     * Validation and the capability must come from ONE lookup: a session closed in between would
     * otherwise pass validation and then read back as an unknown - i.e. permissive - session.
     */
    @Test
    public void testCapabilityOfDistinguishesClosedFromOptedOut()
    {
        SessionManager sessions = new SessionManager();
        String optedOut = sessions.create(false);

        assertEquals(Boolean.FALSE, sessions.capabilityOf(optedOut));

        sessions.close(optedOut);

        assertNull("a closed session must be reported as unknown, not as permissive", //$NON-NLS-1$
            sessions.capabilityOf(optedOut));
        assertNull("a null id must be reported as unknown", sessions.capabilityOf(null)); //$NON-NLS-1$
    }

    @Test
    public void aSessionIsKnownAndClosedOnlyOnTheEndpointThatOpenedIt()
    {
        SessionManager sessions = new SessionManager();
        String plain = sessions.create(false, DeliveryMode.PLAIN_TEXT);
        assertEquals(Boolean.FALSE, sessions.capabilityOf(plain, DeliveryMode.PLAIN_TEXT));
        assertNull(sessions.capabilityOf(plain, DeliveryMode.STRUCTURED));
        assertFalse(sessions.isValid(plain));

        assertEquals("a DELETE on the other endpoint keeps it", SessionManager.Closure.OTHER_ENDPOINT, //$NON-NLS-1$
            sessions.close(plain, DeliveryMode.STRUCTURED));
        assertTrue(sessions.isValid(plain, DeliveryMode.PLAIN_TEXT));
        assertEquals(SessionManager.Closure.CLOSED, sessions.close(plain, DeliveryMode.PLAIN_TEXT));
        assertFalse(sessions.isValid(plain, DeliveryMode.PLAIN_TEXT));
        assertEquals("an id open nowhere is unknown on both endpoints", SessionManager.Closure.UNKNOWN, //$NON-NLS-1$
            sessions.close(plain, DeliveryMode.STRUCTURED));
        assertEquals(SessionManager.Closure.UNKNOWN, sessions.close(plain, DeliveryMode.PLAIN_TEXT));
    }
}
