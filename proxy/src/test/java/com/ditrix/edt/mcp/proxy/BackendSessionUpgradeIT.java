/**
 * MCP Server for EDT - Proxy Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.proxy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;


import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.Timeout;

import com.google.gson.JsonObject;

/**
 * A long-lived proxy meeting a backend that has been UPGRADED to validate MCP sessions.
 *
 * <p>{@link Backend} handshakes once and keeps the result across registry rescans, so a proxy
 * that handshook with a plugin issuing no {@code Mcp-Session-Id} caches
 * {@code handshakeDone=true} with a {@code null} session. When that plugin is upgraded and
 * starts requiring one, every forwarded call presents no session and is refused - and the
 * stale-session retry only fired on {@code 404}, so nothing ever re-handshook and the backend
 * stayed locked out until someone restarted the proxy. These tests pin the recovery, and pin
 * that it stayed narrow.
 */
public class BackendSessionUpgradeIT
{
    /** Hard cap per test so a transport hang fails fast instead of wedging the build. */
    @Rule
    public Timeout timeout = Timeout.seconds(60);

    private FakeBackend backend;
    private Backend client;

    @Before
    public void setUp() throws Exception
    {
        backend = new FakeBackend("Alpha");
        backend.start();
        client = FakeBackend.handleAt(backend.getPort());
    }

    @After
    public void tearDown()
    {
        if (backend != null)
        {
            backend.stop();
        }
    }

    @Test
    public void aBackendUpgradedToRequireSessionsIsRecoveredWithoutRestartingTheProxy() throws Exception
    {
        // The proxy handshakes with the OLD plugin: no session is issued, and none is needed.
        backend.setIssuesSessions(false);
        assertAnswered("the sessionless handshake must work", forwardPing()); //$NON-NLS-1$
        assertEquals("and it must be cached, not repeated", 1, backend.getInitializeCount());

        // That plugin is upgraded underneath the running proxy. The cached handshake now
        // presents no session, which the upgraded plugin refuses with 400.
        backend.setIssuesSessions(true);

        String response = forwardPing();

        assertAnswered("the refusal must be recovered from, not returned to the client", response); //$NON-NLS-1$
        assertTrue("recovery means a fresh handshake, not a lucky retry: " //$NON-NLS-1$
            + backend.getInitializeCount(), backend.getInitializeCount() >= 2);

        // And the recovery is durable: the next call reuses the session it just obtained.
        int handshakesSoFar = backend.getInitializeCount();
        assertAnswered(forwardPing());
        assertEquals("a recovered backend must not re-handshake on every call", //$NON-NLS-1$
            handshakesSoFar, backend.getInitializeCount());
    }

    @Test
    public void aStaleSessionIsStillRecoveredThroughThe404Path() throws Exception
    {
        // The pre-existing recovery must keep working: this change added a second trigger, it
        // did not replace the first.
        assertAnswered(forwardPing());
        backend.invalidateSessions();

        assertAnswered(forwardPing());
        assertTrue("a 404 must still force a re-handshake", backend.getInitializeCount() >= 2); //$NON-NLS-1$
    }

    @Test
    public void aBadRequestFromACallThatDidPresentASessionIsNotRetried() throws Exception
    {
        // The other direction of the same change: 400 is only a session signal when we sent no
        // session. A backend answering 400 to a properly-sessioned call is reporting a bad
        // request, and retrying it would turn one client error into two calls forever.
        assertAnswered(forwardPing());
        int handshakesAfterFirstCall = backend.getInitializeCount();

        // A malformed body: the fake answers it inside the session, so any 400 here would be
        // about the request, not the session.
        client.send("{\"jsonrpc\":\"2.0\",\"id\":9}", McpWire.METHOD_PING, 30); //$NON-NLS-1$

        assertEquals("a call inside a valid session must not trigger a re-handshake", //$NON-NLS-1$
            handshakesAfterFirstCall, backend.getInitializeCount());
    }

    @Test
    public void aRefusalThatCameWithASessionIsStillARefusal() throws Exception
    {
        // The session header is not evidence that the backend agreed to talk: it is free to mint
        // one and still report the handshake failed. Judging the outcome by "an id arrived" would
        // send notifications/initialized and forward calls into an initialization that never
        // completed - and the caller would never learn why.
        backend.setRefusesInitialize(true);

        try
        {
            forwardPing();
            throw new AssertionError("a refusal is a refusal even when a session came with it"); //$NON-NLS-1$
        }
        catch (java.io.IOException expected)
        {
            assertTrue("the failure must carry the backend's own reason: " + expected.getMessage(), //$NON-NLS-1$
                expected.getMessage().contains(FakeBackend.SESSION_LIMIT_REASON));
        }

        backend.setRefusesInitialize(false);
        assertAnswered("and nothing was cached, so recovery is immediate", forwardPing()); //$NON-NLS-1$
    }

    @Test
    public void aHandshakeAnswerTheProxyCannotReadIsNoConsent() throws Exception
    {
        backend.refuseInitializeTooDeepToRead();

        try
        {
            String answer = forwardPing();
            throw new AssertionError("nothing may be forwarded into it: " + answer); //$NON-NLS-1$
        }
        catch (java.io.IOException expected)
        {
            assertTrue(expected.toString(), expected instanceof Backend.HandshakeRefusedException);
        }
    }

    /** The status of these answers is all the proxy needs; the request timeout ends with their headers. */
    @Test
    public void anAnswerThatStallsInItsBodyHoldsNeitherAHandshakeNorTheDeleteOfARefusedOne() throws Exception
    {
        try (FakeBackend.RequestGate stalled = backend.holdBookkeepingBodies(false))
        {
            assertAnswered("notifications/initialized stalls", forwardPing()); //$NON-NLS-1$
            assertEquals("the notification was answered", 1, stalled.held()); //$NON-NLS-1$

            backend.refuseInitializeTooDeepToRead();
            Backend another = FakeBackend.handleAt(backend.getPort());
            for (int i = 0; i < 3; i++)
            {
                try
                {
                    another.listProjects(5, null);
                    throw new AssertionError("a refused handshake forwards nothing"); //$NON-NLS-1$
                }
                catch (Backend.HandshakeRefusedException expected)
                {
                    // Its session is deleted in the background.
                }
            }
            Poller.waitUntil("each DELETE is sent, and its connection dropped with the notification's", //$NON-NLS-1$
                () -> stalled.held() == 4 && another.notificationsUnderWay() == 0 && backend.bodiesGivenUp() == 4);
        }
    }

    /** Not one byte of the body comes: only the bound on its silence ends these answers. */
    @Test
    public void anAnswerWithoutTheBodyItAnnouncedHoldsNeitherANotificationNorADelete() throws Exception
    {
        Backend another = FakeBackend.handleAt(backend.getPort());
        client.notificationBodyMillis = 200;
        another.deleteAttemptMillis = 200;
        try (FakeBackend.RequestGate silent = backend.holdBookkeepingBodies(true))
        {
            assertAnswered("notifications/initialized is answered without its body", forwardPing()); //$NON-NLS-1$
            assertAnswered("a later call goes out", forwardPing()); //$NON-NLS-1$

            backend.refuseInitializeTooDeepToRead();
            try
            {
                another.listProjects(5, null);
                throw new AssertionError("a refused handshake forwards nothing"); //$NON-NLS-1$
            }
            catch (Backend.HandshakeRefusedException expected)
            {
                // Its session is deleted in the background.
            }
            Poller.waitUntil("the DELETE is sent and over", //$NON-NLS-1$
                () -> silent.held() == 2 && another.notificationsUnderWay() == 0);
            assertEquals("no body was sent yet", 0, backend.bodiesGivenUp()); //$NON-NLS-1$
        }
        Poller.waitUntil("each connection was dropped", () -> backend.bodiesGivenUp() == 2); //$NON-NLS-1$
    }

    @Test
    public void aRefusedHandshakeFailsInsteadOfLookingLikeALegacyBackend() throws Exception
    {
        // JSON-RPC reports failure INSIDE a 200, and the plugin's session cap answers exactly
        // that way: 200, an error, no session header. Cached as "a backend that issues no
        // sessions", it would make every later call present no session, be answered 400, and be
        // retried as a legacy handshake - two calls per request forever, with the real reason
        // (the cap) never reaching the caller.
        backend.setIssuesSessions(false);
        backend.setRefusesInitialize(true);

        try
        {
            forwardPing();
            throw new AssertionError("a refused handshake must not be cached as a successful one"); //$NON-NLS-1$
        }
        catch (java.io.IOException expected)
        {
            assertTrue("the failure must carry the backend's own reason, not a generic one: " //$NON-NLS-1$
                + expected.getMessage(), expected.getMessage().contains(FakeBackend.SESSION_LIMIT_REASON));
        }

        // And nothing was cached: once the backend recovers, the next call handshakes normally
        // rather than staying stuck on a poisoned session.
        backend.setRefusesInitialize(false);
        backend.setIssuesSessions(true);
        assertAnswered(forwardPing());
    }

    private String forwardPing() throws Exception
    {
        return client.send(McpTestClient.requestMessage("1", McpWire.METHOD_PING, null), McpWire.METHOD_PING, 30); //$NON-NLS-1$
    }

    private static void assertAnswered(String body)
    {
        assertAnswered("the ping was answered", body); //$NON-NLS-1$
    }

    /** A JSON-RPC result, not a refusal: the backend took the request and answered it. */
    private static void assertAnswered(String why, String body)
    {
        JsonObject answer = Json.parseObject(body);
        assertTrue(why + ": " + body, answer != null && answer.has(McpWire.KEY_RESULT)); //$NON-NLS-1$
    }
}
