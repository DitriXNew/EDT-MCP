/**
 * MCP Server for EDT - Proxy Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.proxy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.net.http.HttpResponse;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.Timeout;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * The proxy's admission control (issue #567): a bounded worker pool, and a retryable {@code 503}
 * once it is carrying more than {@link McpProxyHandler#MAX_IN_FLIGHT_REQUESTS} requests.
 *
 * <p>Before this, the pool was {@code Executors.newCachedThreadPool()} - one thread per concurrent
 * request, with nothing to shed against - in the component most likely to be reachable from a
 * network.
 *
 * <p>The saturation is produced by installing a pool this test controls, rather than by racing
 * real requests: a load test that has to WIN a race to assert anything is a flaky test, and the
 * decision under test is exactly "given a pool this deep, shed". The wire test then proves the
 * shed answer really reaches a client, headers and all.
 */
public class AdmissionControlIT
{
    /** Hard cap per test so a transport hang fails fast instead of wedging the build. */
    @Rule
    public Timeout timeout = Timeout.seconds(60);

    private static final String RETRY_AFTER = Integer.toString(McpProxyHandler.RETRY_AFTER_SECONDS);

    private ProxyRoutingIT.ProxyFixture fixture;

    @After
    public void tearDown()
    {
        if (fixture != null)
        {
            fixture.stop();
        }
    }

    @Test
    public void aHandlerWithNoPoolBehindItShedsNothing()
    {
        // A handler driven directly (a unit test, or before ProxyServer.start installs the pool)
        // has no queue to protect, and must not refuse requests because of it.
        assertFalse(newHandler().overloaded());
    }

    @Test
    public void aQuietPoolIsNotOverloadedAndASaturatedOneIs()
    {
        McpProxyHandler handler = newHandler();
        handler.setWorkerPool(carrying(0));
        assertFalse("an idle pool must not shed", handler.overloaded()); //$NON-NLS-1$

        // Exactly at the threshold is still admitted - the check is "> MAX_IN_FLIGHT_REQUESTS" -
        // and one more sheds. Pinning both edges is what stops the bound drifting by one.
        handler = newHandler();
        handler.setWorkerPool(carrying(McpProxyHandler.MAX_IN_FLIGHT_REQUESTS));
        assertFalse("at the threshold the request is still served", handler.overloaded()); //$NON-NLS-1$

        handler = newHandler();
        handler.setWorkerPool(carrying(McpProxyHandler.MAX_IN_FLIGHT_REQUESTS + 1));
        try (ProblemLog problems = ProblemLog.of(McpProxyHandler.class))
        {
            assertTrue("one past the threshold must shed", handler.overloaded()); //$NON-NLS-1$
            problems.assertNone("a proxy that sheds load does what it is built for"); //$NON-NLS-1$
        }
    }

    @Test
    public void anOverloadedProxyAnswers503WithRetryAfter() throws Exception
    {
        fixture = new ProxyRoutingIT.ProxyFixture(1, 1);
        fixture.start();
        // Replace only the HANDLER's view of the pool: the server keeps serving on its own
        // threads, so the shed answer is produced and delivered exactly as it would be under a
        // genuinely full queue.
        fixture.handler().setWorkerPool(carrying(McpProxyHandler.MAX_IN_FLIGHT_REQUESTS + 1));

        HttpResponse<String> response =
            new McpTestClient(fixture.port()).send(McpTestClient.initializeRequest(new JsonObject()));

        assertEquals("an overloaded proxy sheds with 503, not by dropping the connection", //$NON-NLS-1$
            503, response.statusCode());
        assertEquals("and tells the caller when to come back", //$NON-NLS-1$
            RETRY_AFTER, response.headers().firstValue(McpWire.HEADER_RETRY_AFTER).orElse(null));
        assertTrue("the body must say why, and when to come back: " + response.body(), //$NON-NLS-1$
            response.body().contains("overloaded") && response.body().contains( //$NON-NLS-1$
                McpWire.retrySameCallIn(McpProxyHandler.RETRY_AFTER_SECONDS)));
        McpTestClient.assertNothingRanForNoToolCall(response.body());
        assertEquals("the one code of a refusal for want of room: " + response.body(), McpWire.ERROR_TOO_MANY_REQUESTS, //$NON-NLS-1$
            JsonParser.parseString(response.body()).getAsJsonObject().getAsJsonObject(McpWire.KEY_ERROR)
                .get(McpWire.KEY_CODE).getAsInt());
    }

    @Test
    public void aProxyAtItsSessionLimitRefusesInitializeInThePluginsWords() throws Exception
    {
        ProxyConfig config = ProxyConfig.parse(new String[] {"--port", "0", "--scan", "1-1"}, Map.of()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        SessionManager sessions = new SessionManager();
        for (int i = 0; i < SessionManager.MAX_SESSIONS; i++)
        {
            sessions.create();
        }
        McpProxyHandler handler = new McpProxyHandler(config, new BackendRegistry(config), sessions);
        RecordingExchange initialize = RecordingExchange.post(null, McpTestClient.initializeRequest(new JsonObject()));

        handler.handle(initialize);

        String answer = initialize.body();
        JsonObject error = JsonParser.parseString(answer).getAsJsonObject().getAsJsonObject(McpWire.KEY_ERROR);
        assertEquals("the plugin's refusal, word for word: " + answer, FakeBackend.SESSION_LIMIT_REFUSAL, //$NON-NLS-1$
            error.get(McpWire.KEY_MESSAGE).getAsString());
        assertEquals("and its code: " + answer, McpWire.ERROR_INTERNAL, error.get(McpWire.KEY_CODE).getAsInt()); //$NON-NLS-1$
        assertFalse("no session is issued", initialize.getResponseHeaders().containsKey(McpWire.HEADER_SESSION_ID)); //$NON-NLS-1$
    }

    @Test
    public void anOverloadedProxyRefusesAToolCallInAToolResultTheAgentReads() throws Exception
    {
        fixture = new ProxyRoutingIT.ProxyFixture(1, 1);
        fixture.start();
        McpTestClient client = new McpTestClient(fixture.port());
        client.handshake();
        McpTestClient withoutStructuredContent = new McpTestClient(fixture.port());
        withoutStructuredContent.handshake(McpTestClient.structuredContentOptOut());
        fixture.handler().setWorkerPool(carrying(McpProxyHandler.MAX_IN_FLIGHT_REQUESTS + 1));
        String toolCall = McpTestClient.toolCallRequest("7", FakeBackend.TOOL_ECHO_PORT, null); //$NON-NLS-1$

        HttpResponse<String> refused = client.send(toolCall, McpTestClient.ACCEPT_JSON);
        assertEquals("a transport error is opaque to the agent; a tool result is read: " + refused.body(), //$NON-NLS-1$
            200, refused.statusCode());
        JsonObject result = JsonParser.parseString(refused.body()).getAsJsonObject().getAsJsonObject("result"); //$NON-NLS-1$
        assertTrue(refused.body(), McpTestClient.isToolError(refused.body()));
        String text = result.getAsJsonArray("content").get(0).getAsJsonObject().get("text").getAsString(); //$NON-NLS-1$ //$NON-NLS-2$
        McpTestClient.assertNotSent(text, true);
        assertFalse("a call that did not run has no structuredContent: " + result, //$NON-NLS-1$
            result.has(McpWire.KEY_STRUCTURED_CONTENT));

        // Framed as the client asked, and without the structured payload its session opted out of.
        HttpResponse<String> streamed = withoutStructuredContent.send(toolCall);
        assertEquals(200, streamed.statusCode());
        assertTrue(streamed.body(), streamed.body().startsWith("event: message")); //$NON-NLS-1$
        assertTrue(streamed.body(), McpTestClient.isToolError(streamed.body())); //$NON-NLS-1$
        assertFalse(streamed.body(), streamed.body().contains("structuredContent")); //$NON-NLS-1$

        HttpResponse<String> other =
            client.send(McpTestClient.toolsListRequest("8"), McpTestClient.ACCEPT_JSON); //$NON-NLS-1$
        assertEquals("every other method keeps the transport refusal", 503, other.statusCode()); //$NON-NLS-1$
        assertEquals(RETRY_AFTER, other.headers().firstValue(McpWire.HEADER_RETRY_AFTER).orElse(null));
    }

    @Test
    public void aClientThatLeavesBeforeTheShedAnswerIsWrittenGetsNoSecondResponse() throws Exception
    {
        McpProxyHandler handler = newHandler();
        handler.setWorkerPool(carrying(McpProxyHandler.MAX_IN_FLIGHT_REQUESTS + 1));
        RecordingExchange shed = RecordingExchange
            .post(null, McpTestClient.initializeRequest(new JsonObject())).clientGoneAtHeaders();

        handler.handle(shed);

        assertEquals("the shed answer is the only one attempted", java.util.List.of(503), shed.headerWrites()); //$NON-NLS-1$
    }

    /** A handler with no server behind it - enough for the admission decision. */
    private static McpProxyHandler newHandler()
    {
        ProxyConfig config = ProxyConfig.parse(new String[] {"--port", "0", "--scan", "1-1"}, Map.of()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        return new McpProxyHandler(config, new BackendRegistry(config), new SessionManager());
    }

    /**
     * A pool that reads as carrying exactly {@code depth} requests - queued, none of them run: it is given no thread -
     * which is all {@link McpProxyHandler#overloaded()} reads of it. Package-visible: a test of another class installs
     * it as a handler's view of a pool that is full.
     *
     * @param depth how many requests it carries
     * @return the pool
     */
    static ThreadPoolExecutor carrying(int depth)
    {
        LinkedBlockingQueue<Runnable> queue = new LinkedBlockingQueue<>();
        for (int i = 0; i < depth; i++)
        {
            queue.add(() -> { });
        }
        return new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, queue);
    }
}
