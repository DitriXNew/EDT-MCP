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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com.google.gson.JsonObject;

/**
 * A message the proxy cannot dispatch is answered as the EDT plugin answers it, whatever its method, to the byte.
 * The table below and the plugin's {@code JsonRpcWireBytesTest} table hold the same rows, input and exact answer
 * bytes, as literals - or, for an answer {@link WireVectors} holds, as its constant - and {@code MirroredSourcesTest}
 * fails when they differ. Such a message is answered here and never forwarded. A message that is not valid is refused
 * before its session is asked for, as the plugin does; a valid one the proxy refuses is refused only once its session
 * is known.
 */
public class JsonRpcRefusalIT
{
    /** The answer to an invalid request whose id cannot be told. */
    private static final String REFUSED = WireVectors.INVALID_REQUEST_NULL_ID;

    /** The answer to a message that is not JSON. */
    private static final String PARSE_ERROR =
        "{\"jsonrpc\":\"2.0\",\"id\":null,\"error\":{\"code\":-32700,\"message\":\"Invalid JSON\"}}"; //$NON-NLS-1$

    /**
     * The third column of a row the proxy answers only once its session is known: without a valid session the
     * session's own refusal comes first, under the id of the row's answer - none for a notification.
     */
    private static final String AFTER_SESSION = "after session"; //$NON-NLS-1$

    /** The session's own refusal: the id as written, then the message, which holds nothing JSON must escape. */
    private static final String SESSION_REFUSAL =
        "{\"jsonrpc\":\"2.0\",\"id\":%s,\"error\":{\"code\":-32600,\"message\":\"%s\"}}"; //$NON-NLS-1$

    /** The id of an answer, as written. */
    private static final Pattern ANSWER_ID = Pattern.compile("^\\{\"jsonrpc\":\"2\\.0\",\"id\":(.*?),\"error\":"); //$NON-NLS-1$

    /** The plugin's {@code UNREADABLE_NUMERIC_ID}: a numeric id too long for Gson to read as a number. */
    private static final String UNREADABLE_NUMERIC_ID = "{\"jsonrpc\":\"2.0\",\"id\":" + "1".repeat(WireIds.LONGEST_READABLE_NUMBER + 1) //$NON-NLS-1$ //$NON-NLS-2$
        + ",\"method\":\"ping\"}"; //$NON-NLS-1$

    /** Each message, its exact answer ({@code null} for the empty 202 of a notification) and when it is given. */
    private static final String[][] REFUSALS = {
        { "{", PARSE_ERROR }, //$NON-NLS-1$
        { "", PARSE_ERROR }, //$NON-NLS-1$
        { " ", PARSE_ERROR }, //$NON-NLS-1$
        { "[]", REFUSED }, //$NON-NLS-1$
        { "[1]", REFUSED }, //$NON-NLS-1$
        { "123", REFUSED }, //$NON-NLS-1$
        { "\"x\"", REFUSED }, //$NON-NLS-1$
        { "true", REFUSED }, //$NON-NLS-1$
        { "null", REFUSED }, //$NON-NLS-1$
        { "{\"jsonrpc\":\"1.0\",\"id\":7,\"method\":\"ping\"}", WireVectors.INVALID_REQUEST_ID_7 }, //$NON-NLS-1$
        { "{\"jsonrpc\":\"1.0\",\"id\":\"a\\\"b\",\"method\":\"ping\"}", "{\"jsonrpc\":\"2.0\",\"id\":\"a\\\"b\",\"error\":{\"code\":-32600,\"message\":\"Invalid JSON-RPC request\"}}" }, //$NON-NLS-1$ //$NON-NLS-2$
        { "{\"jsonrpc\":\"2.0\",\"id\":7}", WireVectors.INVALID_REQUEST_ID_7 }, //$NON-NLS-1$
        { "{\"jsonrpc\":2.0,\"id\":7,\"method\":\"ping\"}", WireVectors.INVALID_REQUEST_ID_7 }, //$NON-NLS-1$
        { "{\"jsonrpc\":\"2.0\",\"id\":true,\"method\":\"ping\"}", REFUSED }, //$NON-NLS-1$
        { "{\"jsonrpc\":\"2.0\",\"id\":[1],\"method\":\"ping\"}", REFUSED }, //$NON-NLS-1$
        { "{\"jsonrpc\":\"2.0\",\"id\":{},\"method\":\"ping\"}", REFUSED }, //$NON-NLS-1$
        { "{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"ping\",\"params\":[]}", WireVectors.INVALID_REQUEST_ID_7 }, //$NON-NLS-1$
        { "{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"ping\",\"params\":{\"a\":1,\"a\":2}}", WireVectors.INVALID_REQUEST_ID_7 }, //$NON-NLS-1$
        { "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/x\",\"params\":[]}", REFUSED }, //$NON-NLS-1$
        { "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/x\",\"params\":{\"a\":1,\"a\":2}}", REFUSED }, //$NON-NLS-1$
        { "{\"jsonrpc\":\"2.0\",\"id\":9,\"method\":\"notifications/cancelled\",\"params\":{\"requestId\":5}}", //$NON-NLS-1$
            "{\"jsonrpc\":\"2.0\",\"id\":9,\"error\":{\"code\":-32601,\"message\":\"Method not found\"}}", AFTER_SESSION }, //$NON-NLS-1$
        { "{\"jsonrpc\":\"2.0\",\"id\":9,\"method\":\"notifications/initialized\"}", "{\"jsonrpc\":\"2.0\",\"id\":9,\"error\":{\"code\":-32601,\"message\":\"Method not found\"}}", AFTER_SESSION }, //$NON-NLS-1$ //$NON-NLS-2$
        { "{\"jsonrpc\":\"2.0\",\"id\":\"n\",\"method\":\"notifications/x\"}", "{\"jsonrpc\":\"2.0\",\"id\":\"n\",\"error\":{\"code\":-32601,\"message\":\"Method not found\"}}", AFTER_SESSION }, //$NON-NLS-1$ //$NON-NLS-2$
        { "{\"jsonrpc\":\"2.0\",\"id\":null,\"method\":\"notifications/initialized\"}", null, AFTER_SESSION }, //$NON-NLS-1$
        // A request method without an id is no notification: never served, never forwarded. The proxy cannot
        // tell a method no EDT has from one it would forward, so each is an invalid request.
        { "{\"jsonrpc\":\"2.0\",\"method\":\"ping\"}", REFUSED, AFTER_SESSION }, //$NON-NLS-1$
        { "{\"jsonrpc\":\"2.0\",\"id\":null,\"method\":\"ping\"}", REFUSED, AFTER_SESSION }, //$NON-NLS-1$
        { "{\"jsonrpc\":\"2.0\",\"method\":\"foo\"}", REFUSED, AFTER_SESSION }, //$NON-NLS-1$
        { "{\"jsonrpc\":\"2.0\",\"id\":null,\"method\":\"foo\"}", REFUSED, AFTER_SESSION }, //$NON-NLS-1$
        { "{\"jsonrpc\":\"2.0\",\"id\":null,\"method\":\"tools/list\"}", REFUSED, AFTER_SESSION }, //$NON-NLS-1$
        { "{\"jsonrpc\":\"2.0\",\"method\":\"tools/call\",\"params\":{\"name\":\"read\"}}", REFUSED, AFTER_SESSION }, //$NON-NLS-1$
        { "{\"jsonrpc\":\"2.0\",\"id\":null,\"method\":\"tools/call\",\"params\":{\"name\":\"read\"}}", //$NON-NLS-1$
            REFUSED, AFTER_SESSION },
        // initialize needs no session, so it is refused alike with one and without.
        { "{\"jsonrpc\":\"2.0\",\"method\":\"initialize\",\"params\":{}}", REFUSED }, //$NON-NLS-1$
        { "{\"jsonrpc\":\"2.0\",\"id\":null,\"method\":\"initialize\",\"params\":{}}", REFUSED }, //$NON-NLS-1$
        { "{\"jsonrpc\":\"2.0\",\"method\":\"resources/list\"}", REFUSED, AFTER_SESSION }, //$NON-NLS-1$
        // Not JSON, but the lenient reader takes a bare word for a JSON string: JSON that is not an object.
        { "hello", REFUSED }, //$NON-NLS-1$
        { UNREADABLE_NUMERIC_ID, REFUSED },
        // An id is echoed exactly as written: nothing in it is escaped that JSON does not require.
        { "{\"jsonrpc\":\"1.0\",\"id\":\"a'b=c<d>&\",\"method\":\"ping\"}", //$NON-NLS-1$
            "{\"jsonrpc\":\"2.0\",\"id\":\"a'b=c<d>&\",\"error\":{\"code\":-32600,\"message\":\"Invalid JSON-RPC request\"}}" }, //$NON-NLS-1$
        // A member named twice is refused also when its first value is null.
        { "{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"ping\",\"params\":{\"a\":null,\"a\":1}}", WireVectors.INVALID_REQUEST_ID_7 }, //$NON-NLS-1$
        // A request of another version is refused, not served.
        { "{\"jsonrpc\":\"1.0\",\"id\":3,\"method\":\"initialize\",\"params\":{}}", "{\"jsonrpc\":\"2.0\",\"id\":3,\"error\":{\"code\":-32600,\"message\":\"Invalid JSON-RPC request\"}}" }, //$NON-NLS-1$ //$NON-NLS-2$
        { "{\"jsonrpc\":\"1.0\",\"id\":1,\"method\":\"tools/list\"}", "{\"jsonrpc\":\"2.0\",\"id\":1,\"error\":{\"code\":-32600,\"message\":\"Invalid JSON-RPC request\"}}" }, //$NON-NLS-1$ //$NON-NLS-2$
        // A notification that is not a JSON-RPC 2.0 notification, whatever it names: an invalid request.
        { "{\"jsonrpc\":\"1.0\",\"method\":\"notifications/initialized\"}", REFUSED }, //$NON-NLS-1$
        // With an id it is no request for a missing method either: the version is wrong first.
        { "{\"jsonrpc\":\"1.0\",\"id\":5,\"method\":\"notifications/cancelled\",\"params\":{\"requestId\":39}}", "{\"jsonrpc\":\"2.0\",\"id\":5,\"error\":{\"code\":-32600,\"message\":\"Invalid JSON-RPC request\"}}" }, //$NON-NLS-1$ //$NON-NLS-2$
        { "{\"method\":\"notifications/initialized\"}", REFUSED }, //$NON-NLS-1$
        { "{\"jsonrpc\":\"2.0\",\"id\":true,\"method\":\"notifications/initialized\"}", REFUSED }, //$NON-NLS-1$
        { "{\"jsonrpc\":\"1.0\",\"method\":\"notifications/cancelled\",\"params\":{\"requestId\":39}}", REFUSED }, //$NON-NLS-1$
        { "{\"method\":\"notifications/cancelled\",\"params\":{\"requestId\":39}}", REFUSED }, //$NON-NLS-1$
        { "{\"jsonrpc\":2.0,\"method\":\"notifications/cancelled\",\"params\":{\"requestId\":39}}", REFUSED }, //$NON-NLS-1$
    };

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
        assertAnswers(null, 400, McpWire.REFUSAL_MISSING_SESSION);
    }

    @Test
    public void anInvalidMessageUnderAnExpiredSessionIsRefusedBeforeTheSessionIsAskedFor()
    {
        String session = RecordingExchange.openSession(proxy.handler());
        RecordingExchange.delete(session).handledBy(proxy.handler());
        assertAnswers(session, 404, String.format(java.util.Locale.ROOT, McpWire.REFUSAL_UNKNOWN_SESSION, session));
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

        assertEquals(PARSE_ERROR, exchange.body());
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
        for (String[] row : REFUSALS)
        {
            String message = row[0];
            String answer = row[1];
            RecordingExchange exchange = RecordingExchange.post(session, message).handledBy(proxy.handler());
            boolean sessionRefused = row.length > 2 && AFTER_SESSION.equals(row[2]) && sessionStatus != 0;
            if (answer == null && !sessionRefused)
            {
                assertEquals(message, List.of(202), exchange.headerWrites());
                assertEquals(message, "", exchange.body()); //$NON-NLS-1$
                continue;
            }
            assertEquals(message, List.of(sessionRefused ? sessionStatus : 200), exchange.headerWrites());
            if (sessionRefused)
            {
                Matcher id = ANSWER_ID.matcher(answer == null ? REFUSED : answer);
                assertTrue(answer, id.find());
                answer = String.format(java.util.Locale.ROOT, SESSION_REFUSAL, id.group(1), sessionMessage);
            }
            assertEquals(message, answer, exchange.body());
        }
        assertEquals("no refused initialize opened a session", sessions, proxy.activeSessions()); //$NON-NLS-1$
    }
}
