/**
 * MCP Server for EDT - Multi-EDT proxy
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.proxy;

import static com.ditrix.edt.mcp.proxy.ProxyRoutingIT.reserveFreePorts;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.List;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com.google.gson.JsonObject;

/**
 * A message the proxy cannot dispatch is answered as the EDT plugin answers it, whatever its method: the rows of
 * the plugin's {@code JsonRpcWireBytesTest} table - {@code MirroredSourcesTest} fails when one is missing here -
 * compared by code, message and id. Such a message is answered
 * here and never forwarded. A message that is not valid is refused before its session is asked for, as the plugin
 * does; a valid one the proxy refuses is refused only once its session is known.
 */
public class JsonRpcRefusalIT
{
    private static final String INVALID = "Invalid JSON-RPC request"; //$NON-NLS-1$

    /** The empty 202 of a valid notification; it carries no id, so a refused session is answered under none. */
    private static final Answer ACCEPTED = new Answer("null", 0, null, true); //$NON-NLS-1$

    /** Each message and its answer. */
    private static final Object[][] REFUSALS = {
        // The plugin's rows.
        { "{", refusal("null", -32700, "Invalid JSON") }, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        { "", refusal("null", -32700, "Invalid JSON") }, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        { " ", refusal("null", -32700, "Invalid JSON") }, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        { "[]", refusal("null", -32600, INVALID) }, //$NON-NLS-1$ //$NON-NLS-2$
        { "[1]", refusal("null", -32600, INVALID) }, //$NON-NLS-1$ //$NON-NLS-2$
        { "123", refusal("null", -32600, INVALID) }, //$NON-NLS-1$ //$NON-NLS-2$
        { "\"x\"", refusal("null", -32600, INVALID) }, //$NON-NLS-1$ //$NON-NLS-2$
        { "true", refusal("null", -32600, INVALID) }, //$NON-NLS-1$ //$NON-NLS-2$
        { "null", refusal("null", -32600, INVALID) }, //$NON-NLS-1$ //$NON-NLS-2$
        { "{\"jsonrpc\":\"1.0\",\"id\":7,\"method\":\"ping\"}", refusal("7", -32600, INVALID) }, //$NON-NLS-1$ //$NON-NLS-2$
        { "{\"jsonrpc\":\"1.0\",\"id\":\"a\\\"b\",\"method\":\"ping\"}", refusal("\"a\\\"b\"", -32600, INVALID) }, //$NON-NLS-1$ //$NON-NLS-2$
        { "{\"jsonrpc\":\"2.0\",\"id\":7}", refusal("7", -32600, INVALID) }, //$NON-NLS-1$ //$NON-NLS-2$
        { "{\"jsonrpc\":2.0,\"id\":7,\"method\":\"ping\"}", refusal("7", -32600, INVALID) }, //$NON-NLS-1$ //$NON-NLS-2$
        { "{\"jsonrpc\":\"2.0\",\"id\":true,\"method\":\"ping\"}", refusal("null", -32600, INVALID) }, //$NON-NLS-1$ //$NON-NLS-2$
        { "{\"jsonrpc\":\"2.0\",\"id\":[1],\"method\":\"ping\"}", refusal("null", -32600, INVALID) }, //$NON-NLS-1$ //$NON-NLS-2$
        { "{\"jsonrpc\":\"2.0\",\"id\":{},\"method\":\"ping\"}", refusal("null", -32600, INVALID) }, //$NON-NLS-1$ //$NON-NLS-2$
        { "{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"ping\",\"params\":[]}", refusal("7", -32600, INVALID) }, //$NON-NLS-1$ //$NON-NLS-2$
        { "{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"ping\",\"params\":{\"a\":1,\"a\":2}}", refusal("7", -32600, INVALID) }, //$NON-NLS-1$ //$NON-NLS-2$
        { "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/x\",\"params\":[]}", refusal("null", -32600, INVALID) }, //$NON-NLS-1$ //$NON-NLS-2$
        { "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/x\",\"params\":{\"a\":1,\"a\":2}}", refusal("null", -32600, INVALID) }, //$NON-NLS-1$ //$NON-NLS-2$
        { "{\"jsonrpc\":\"2.0\",\"id\":9,\"method\":\"notifications/cancelled\",\"params\":{\"requestId\":5}}", //$NON-NLS-1$
            afterSession("9", -32601, "Method not found") }, //$NON-NLS-1$ //$NON-NLS-2$
        { "{\"jsonrpc\":\"2.0\",\"id\":9,\"method\":\"notifications/initialized\"}", afterSession("9", -32601, "Method not found") }, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        { "{\"jsonrpc\":\"2.0\",\"id\":\"n\",\"method\":\"notifications/x\"}", afterSession("\"n\"", -32601, "Method not found") }, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        { "{\"jsonrpc\":\"2.0\",\"id\":null,\"method\":\"notifications/initialized\"}", ACCEPTED }, //$NON-NLS-1$
        // A request method without an id is no notification: never served, never forwarded. The proxy cannot
        // tell a method no EDT has from one it would forward, so each is an invalid request.
        { "{\"jsonrpc\":\"2.0\",\"method\":\"ping\"}", afterSession("null", -32600, INVALID) }, //$NON-NLS-1$ //$NON-NLS-2$
        { "{\"jsonrpc\":\"2.0\",\"id\":null,\"method\":\"ping\"}", afterSession("null", -32600, INVALID) }, //$NON-NLS-1$ //$NON-NLS-2$
        { "{\"jsonrpc\":\"2.0\",\"method\":\"foo\"}", afterSession("null", -32600, INVALID) }, //$NON-NLS-1$ //$NON-NLS-2$
        { "{\"jsonrpc\":\"2.0\",\"id\":null,\"method\":\"foo\"}", afterSession("null", -32600, INVALID) }, //$NON-NLS-1$ //$NON-NLS-2$
        { "{\"jsonrpc\":\"2.0\",\"id\":null,\"method\":\"tools/list\"}", afterSession("null", -32600, INVALID) }, //$NON-NLS-1$ //$NON-NLS-2$
        { "{\"jsonrpc\":\"2.0\",\"method\":\"tools/call\",\"params\":{\"name\":\"read\"}}", afterSession("null", -32600, INVALID) }, //$NON-NLS-1$ //$NON-NLS-2$
        { "{\"jsonrpc\":\"2.0\",\"id\":null,\"method\":\"tools/call\",\"params\":{\"name\":\"read\"}}", //$NON-NLS-1$
            afterSession("null", -32600, INVALID) }, //$NON-NLS-1$
        // initialize needs no session, so it is refused alike with one and without.
        { "{\"jsonrpc\":\"2.0\",\"method\":\"initialize\",\"params\":{}}", refusal("null", -32600, INVALID) }, //$NON-NLS-1$ //$NON-NLS-2$
        { "{\"jsonrpc\":\"2.0\",\"id\":null,\"method\":\"initialize\",\"params\":{}}", refusal("null", -32600, INVALID) }, //$NON-NLS-1$ //$NON-NLS-2$
        { "{\"jsonrpc\":\"2.0\",\"method\":\"resources/list\"}", afterSession("null", -32600, INVALID) }, //$NON-NLS-1$ //$NON-NLS-2$
        // Not JSON, but the lenient reader takes a bare word for a JSON string: JSON that is not an object.
        { "hello", refusal("null", -32600, INVALID) }, //$NON-NLS-1$ //$NON-NLS-2$
        // A member named twice is refused also when its first value is null.
        { "{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"ping\",\"params\":{\"a\":null,\"a\":1}}", refusal("7", -32600, INVALID) }, //$NON-NLS-1$ //$NON-NLS-2$
        // A request of another version is refused, not served.
        { "{\"jsonrpc\":\"1.0\",\"id\":3,\"method\":\"initialize\",\"params\":{}}", refusal("3", -32600, INVALID) }, //$NON-NLS-1$ //$NON-NLS-2$
        { "{\"jsonrpc\":\"1.0\",\"id\":1,\"method\":\"tools/list\"}", refusal("1", -32600, INVALID) }, //$NON-NLS-1$ //$NON-NLS-2$
        // A notification that is not a JSON-RPC 2.0 notification, whatever it names: an invalid request.
        { "{\"jsonrpc\":\"1.0\",\"method\":\"notifications/initialized\"}", refusal("null", -32600, INVALID) }, //$NON-NLS-1$ //$NON-NLS-2$
        // With an id it is no request for a missing method either: the version is wrong first.
        { "{\"jsonrpc\":\"1.0\",\"id\":5,\"method\":\"notifications/cancelled\",\"params\":{\"requestId\":39}}", refusal("5", -32600, INVALID) }, //$NON-NLS-1$ //$NON-NLS-2$
        { "{\"method\":\"notifications/initialized\"}", refusal("null", -32600, INVALID) }, //$NON-NLS-1$ //$NON-NLS-2$
        { "{\"jsonrpc\":\"2.0\",\"id\":true,\"method\":\"notifications/initialized\"}", refusal("null", -32600, INVALID) }, //$NON-NLS-1$ //$NON-NLS-2$
        { "{\"jsonrpc\":\"1.0\",\"method\":\"notifications/cancelled\",\"params\":{\"requestId\":39}}", refusal("null", -32600, INVALID) }, //$NON-NLS-1$ //$NON-NLS-2$
        { "{\"method\":\"notifications/cancelled\",\"params\":{\"requestId\":39}}", refusal("null", -32600, INVALID) }, //$NON-NLS-1$ //$NON-NLS-2$
        { "{\"jsonrpc\":2.0,\"method\":\"notifications/cancelled\",\"params\":{\"requestId\":39}}", refusal("null", -32600, INVALID) }, //$NON-NLS-1$ //$NON-NLS-2$
    };

    /**
     * How a message is answered: a JSON-RPC error carrying the id given as JSON text, with its code and message, or
     * the empty {@code 202} of a notification. A message refused before its session is asked for is answered alike
     * with a session, without one and with an expired one; one that goes {@code afterSession} gets the session's
     * own answer first when there is no valid session.
     */
    private record Answer(String id, int code, String message, boolean afterSession)
    {
    }

    private static Answer refusal(String id, int code, String message)
    {
        return new Answer(id, code, message, false);
    }

    private static Answer afterSession(String id, int code, String message)
    {
        return new Answer(id, code, message, true);
    }

    private ProxyRoutingIT.ProxyFixture proxy;

    @Before
    public void setUp() throws Exception
    {
        int port = reserveFreePorts(1)[0];
        proxy = new ProxyRoutingIT.ProxyFixture(port, port);
        proxy.start();
    }

    @After
    public void tearDown()
    {
        if (proxy != null)
        {
            proxy.stop();
        }
    }

    @Test
    public void aMessageThatCannotBeDispatchedIsAnsweredAsTheEdtAnswersIt()
    {
        String session = RecordingExchange.openSession(proxy.handler());
        assertAnswers(session, 0, null);
    }

    @Test
    public void anInvalidMessageWithoutASessionIsRefusedBeforeTheSessionIsAskedFor()
    {
        assertAnswers(null, 400, "Missing " + McpWire.HEADER_SESSION_ID + " header - call initialize first."); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void anInvalidMessageUnderAnExpiredSessionIsRefusedBeforeTheSessionIsAskedFor()
    {
        String session = RecordingExchange.openSession(proxy.handler());
        RecordingExchange.delete(session).handledBy(proxy.handler());
        assertAnswers(session, 404, "Unknown or expired session '" + session + "' - call initialize again."); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void aRequestWithoutParamsOrWithNullParamsIsServed()
    {
        String session = RecordingExchange.openSession(proxy.handler());
        for (String message : List.of("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}", //$NON-NLS-1$
            "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ping\",\"params\":null}", //$NON-NLS-1$
            "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/list\"}", //$NON-NLS-1$
            "{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"tools/list\",\"params\":null}")) //$NON-NLS-1$
        {
            RecordingExchange exchange = RecordingExchange.post(session, message).handledBy(proxy.handler());

            assertEquals(message, List.of(200), exchange.headerWrites());
            JsonObject answer = Json.parseObject(exchange.body());
            assertTrue(message + " -> " + exchange.body(), answer != null && answer.has(McpWire.KEY_RESULT)); //$NON-NLS-1$
        }
    }

    @Test
    public void anIdIsEchoedExactlyAsWrittenOnEveryAnswerTheProxyGivesItself()
    {
        String session = RecordingExchange.openSession(proxy.handler());
        String expired = RecordingExchange.openSession(proxy.handler());
        RecordingExchange.delete(expired).handledBy(proxy.handler());
        for (String id : List.of("9007199254740993", "1.250", "1e2")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            String[][] asked = {
                // Served: ping.
                { session, "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"method\":\"ping\"}" }, //$NON-NLS-1$ //$NON-NLS-2$
                // Refused: an invalid message.
                { session, "{\"jsonrpc\":\"1.0\",\"id\":" + id + ",\"method\":\"ping\"}" }, //$NON-NLS-1$ //$NON-NLS-2$
                // Refused with a 404: an expired session.
                { expired, "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"method\":\"ping\"}" } }; //$NON-NLS-1$ //$NON-NLS-2$
            for (String[] each : asked)
            {
                String body = RecordingExchange.post(each[0], each[1]).handledBy(proxy.handler()).body();
                assertTrue(each[1] + " -> " + body, //$NON-NLS-1$
                    body.contains("\"id\":" + id + ",") || body.contains("\"id\":" + id + "}")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            }
        }
    }

    @Test
    public void anIdThatCannotBeToldIsAnExplicitNullOnTheWire()
    {
        RecordingExchange exchange = RecordingExchange.post(null, "{").handledBy(proxy.handler()); //$NON-NLS-1$

        assertEquals("{\"jsonrpc\":\"2.0\",\"error\":{\"code\":-32700,\"message\":\"Invalid JSON\"},\"id\":null}", //$NON-NLS-1$
            exchange.body());
    }

    /**
     * Sends every row under one session header and checks its answer.
     *
     * @param session the {@code Mcp-Session-Id} to present, or {@code null} for none
     * @param sessionStatus the HTTP status of the session's refusal when that session is not valid, else {@code 0}
     * @param sessionMessage the message of that refusal
     */
    private void assertAnswers(String session, int sessionStatus, String sessionMessage)
    {
        int sessions = proxy.activeSessions();
        for (Object[] row : REFUSALS)
        {
            String message = (String)row[0];
            Answer expected = (Answer)row[1];
            RecordingExchange exchange = RecordingExchange.post(session, message).handledBy(proxy.handler());
            boolean sessionRefused = expected.afterSession() && sessionStatus != 0;
            if (expected == ACCEPTED && !sessionRefused)
            {
                assertEquals(message, List.of(202), exchange.headerWrites());
                continue;
            }
            assertEquals(message, List.of(sessionRefused ? sessionStatus : 200), exchange.headerWrites());
            try
            {
                if (sessionRefused)
                {
                    McpTestClient.assertError(McpWire.ERROR_INVALID_REQUEST, sessionMessage, expected.id(), exchange.body());
                }
                else
                {
                    McpTestClient.assertError(expected.code(), expected.message(), expected.id(), exchange.body());
                }
            }
            catch (AssertionError e)
            {
                throw new AssertionError(message + " -> " + e.getMessage(), e); //$NON-NLS-1$
            }
        }
        assertEquals("no refused initialize opened a session", sessions, proxy.activeSessions()); //$NON-NLS-1$
    }
}
