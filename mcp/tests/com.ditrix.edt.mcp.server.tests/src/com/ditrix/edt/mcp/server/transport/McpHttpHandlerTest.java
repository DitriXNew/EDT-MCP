/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.transport;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import com.ditrix.edt.mcp.server.ToolAnswers;
import com.ditrix.edt.mcp.server.TestFrames;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.dispatch.McpProtocolHandler;
import com.ditrix.edt.mcp.server.protocol.McpSessionRegistry;
import com.ditrix.edt.mcp.server.transport.McpHttpHandler.Route;

/**
 * The transport's routing decision. {@code handleMcpRequest} needs a live exchange and the
 * server's executors, so the decision itself lives in {@link Route} and is exercised here on
 * bodies parsed by the same {@link McpProtocolHandler#parse} the handler uses.
 */
public class McpHttpHandlerTest
{
    @org.junit.Rule
    public final com.ditrix.edt.mcp.server.SavedToolsAndHistory savedToolsAndHistory =
        new com.ditrix.edt.mcp.server.SavedToolsAndHistory();

    private final McpProtocolHandler handler = new McpProtocolHandler();

    @Test
    public void concurrentRoutesDeliverTheSamePayloadWithoutSharingTheMode() throws Exception
    {
        var registry = com.ditrix.edt.mcp.server.tools.McpToolRegistry.getInstance();
        var preference = com.ditrix.edt.mcp.server.Activator.getDefault().getPreferenceStore();
        String key = com.ditrix.edt.mcp.server.settings.PreferenceConstants.PREF_PLAIN_TEXT_MODE;
        boolean previous = preference.getBoolean(key);
        var bothExecuting = new java.util.concurrent.CountDownLatch(2);
        String payload = "{\"value\":\"" + "full result ".repeat(100) + "\"}";
        var tool = new com.ditrix.edt.mcp.server.tools.IMcpTool() {
            public String getName() { return "test_delivery"; }
            public String getDescription() { return "Test delivery"; }
            public String getInputSchema() { return StdioTestSupport.NO_PROPERTIES; }
            public ResponseType getResponseType() { return ResponseType.JSON; }
            public String execute(java.util.Map<String, String> params) {
                bothExecuting.countDown();
                try { assertTrue(bothExecuting.await(3, java.util.concurrent.TimeUnit.SECONDS)); }
                catch (InterruptedException e) { throw new AssertionError(e); }
                return payload;
            }
        };
        var workers = java.util.concurrent.Executors.newFixedThreadPool(2);
        try
        {
            preference.setValue(key, false);
            registry.replaceAll(java.util.List.of(tool));
            var server = new com.ditrix.edt.mcp.server.McpServer();
            var executor = new InterruptibleToolExecutor(server, handler);
            var defaultRoute = new McpHttpHandler(server, handler, executor, false);
            var textRoute = new McpHttpHandler(server, handler, executor, false, true);
            var structured = workers.submit(() -> callRoute(defaultRoute, "/mcp"));
            var plain = workers.submit(() -> callRoute(textRoute, "/mcp/plaintext"));
            var a = structured.get(5, java.util.concurrent.TimeUnit.SECONDS);
            var b = plain.get(5, java.util.concurrent.TimeUnit.SECONDS);
            var expected = com.google.gson.JsonParser.parseString(payload);
            assertEquals(expected, a.get("structuredContent"));
            assertEquals(expected, b.get("structuredContent"));
            String digest = ToolAnswers.textOf(a);
            String fullText = ToolAnswers.textOf(b);
            assertTrue(digest.length() <= 500);
            org.junit.Assert.assertNotEquals(payload, digest);
            assertEquals(expected, com.google.gson.JsonParser.parseString(fullText));
            org.junit.Assert.assertFalse(preference.getBoolean(key));
        }
        finally
        {
            workers.shutdownNow(); preference.setValue(key, previous);
        }
    }

    @Test
    public void aToolCallRepeatingTheIdOfOneStillUnderWayNeverStartsAndTheFirstStaysCancellable() throws Exception
    {
        var running = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        var executions = new java.util.concurrent.atomic.AtomicInteger();
        var tool = new com.ditrix.edt.mcp.server.tools.IMcpTool() {
            public String getName() { return "test_held"; }
            public String getDescription() { return "Test held"; }
            public String getInputSchema() { return StdioTestSupport.NO_PROPERTIES; }
            public String execute(java.util.Map<String, String> params) {
                executions.incrementAndGet();
                running.countDown();
                try { release.await(MockedExchange.WAIT_S, java.util.concurrent.TimeUnit.SECONDS); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                return "held";
            }
        };
        com.ditrix.edt.mcp.server.tools.McpToolRegistry.getInstance().replaceAll(java.util.List.of(tool));
        var history = com.ditrix.edt.mcp.server.history.McpCallHistory.getInstance();
        history.clear();
        history.setRecordingEnabled(true);
        McpHttpHandler route = MockedExchange.route(new com.ditrix.edt.mcp.server.McpServer(), handler);
        String session = route.getSessions().create(com.ditrix.edt.mcp.server.protocol.ClientCapabilities.ABSENT);
        MockedExchange first = MockedExchange.post(route, "/mcp", session, TestFrames.call("7", "test_held")).start();
        try
        {
            assertTrue("the first call runs", running.await(MockedExchange.WAIT_S, java.util.concurrent.TimeUnit.SECONDS));

            // Not registered over the call that holds the id, and not started: refused as the bridge and the proxy
            // refuse it.
            MockedExchange repeated = MockedExchange.post(route, "/mcp", session, TestFrames.call("7", "test_held"))
                .answer();
            assertEquals("the repeated call never ran: " + repeated.body(), 1, executions.get());
            assertEquals(200, repeated.status());
            assertEquals(com.google.gson.JsonParser.parseString(TestFrames.error("7",
                McpConstants.ERROR_INVALID_REQUEST, McpConstants.REFUSAL_DUPLICATE_ID)), repeated.json());

            MockedExchange.post(route, "/mcp", session, TestFrames.cancellation("7")).answer();
            first.awaitAnswer();
            assertEquals("the cancellation ended the call that holds the id: an empty 202", 202, first.status());
            assertEquals("", first.body());
            assertEquals("one history row under the id, the holder's: the refused request never became a call", 1,
                history.snapshot().stream().filter(row -> "test_held".equals(row.getToolName())).count());
        }
        finally
        {
            release.countDown();
            first.join();
        }
    }

    private static com.google.gson.JsonObject callRoute(McpHttpHandler route, String path) throws Exception
    {
        var post = MockedExchange.post(route, path, route.getSessions().create(
            com.ditrix.edt.mcp.server.protocol.ClientCapabilities.ABSENT), TestFrames.call("1", "test_delivery"));
        return post.answer().json().getAsJsonObject("result");
    }

    @Test
    public void testAToolCallCarryingTheQuotedWordInitializeStillRoutesAsAToolCall()
    {
        // Exactly the reachable case of #565: an argument whose VALUE is that word - searching
        // the configuration for `initialize`, or naming a method that - serializes as the very
        // token the old probe looked for, and such a call was then answered with a stray
        // Mcp-Session-Id header on both the JSON and the SSE path.
        String body = TestFrames.call("7", "search_in_code", "{\"query\":\"initialize\"}");

        assertTrue("the substring probe this replaced must really match this body, "
            + "or the test proves nothing",
            body.contains("\"" + McpConstants.METHOD_INITIALIZE + "\""));
        assertEquals(Route.TOOL_CALL, Route.of(handler.parse(body)));
    }

    @Test
    public void testTheRealInitializeStillRoutesAsInitialize()
    {
        String body = TestFrames.initialize("1");

        assertEquals(Route.INITIALIZE, Route.of(handler.parse(body)));
    }

    @Test
    public void testEveryOtherMethodTakesThePlainProtocolPath()
    {
        assertEquals(Route.OTHER,
            Route.of(handler.parse(TestFrames.toolsList("2"))));
        assertEquals(Route.OTHER,
            Route.of(handler.parse(TestFrames.ping("3"))));
    }

    @Test
    public void testAnUnparseableBodyTakesThePlainProtocolPath()
    {
        // parse() returns null on a syntax error; the protocol handler answers "invalid request"
        // for it, which is the OTHER path - never a session-issuing initialize.
        assertEquals(Route.OTHER, Route.of(handler.parse("{ not json")));
        assertEquals(Route.OTHER, Route.of(null));
    }

    @Test
    public void testAMethodlessBodyNamingInitializeElsewhereTakesThePlainPath()
    {
        // A notification or a malformed call whose params merely mention the word: no method,
        // so no special path. The substring probe called this one an initialize too.
        String body = "{\"jsonrpc\":\"2.0\",\"params\":{\"text\":\"initialize\"}}";

        assertTrue(body.contains("\"" + McpConstants.METHOD_INITIALIZE + "\""));
        assertEquals(Route.OTHER, Route.of(handler.parse(body)));
    }

    @Test
    public void initializeOnBothHttpRoutesCarriesTheServerInstructions() throws Exception
    {
        var server = new com.ditrix.edt.mcp.server.McpServer();
        var executor = new InterruptibleToolExecutor(server, handler);
        var routes = java.util.Map.of("/mcp", new McpHttpHandler(server, handler, executor, false), //$NON-NLS-1$
            "/mcp/plaintext", new McpHttpHandler(server, handler, executor, false, true)); //$NON-NLS-1$
        for (var route : routes.entrySet())
        {
            var result = MockedExchange.post(route.getValue(), route.getKey(), "none", TestFrames.initialize("1")) //$NON-NLS-1$ //$NON-NLS-2$
                .answer().json().getAsJsonObject("result"); //$NON-NLS-1$
            assertEquals(route.getKey(), McpConstants.SERVER_INSTRUCTIONS, result.get("instructions").getAsString()); //$NON-NLS-1$
        }
    }

    @Test
    public void anInitializePastTheSessionLimitClosesTheSessionLeftLongestAgo() throws Exception
    {
        McpHttpHandler route = MockedExchange.route(new com.ditrix.edt.mcp.server.McpServer(), handler);
        String left = route.getSessions().create(com.ditrix.edt.mcp.server.protocol.ClientCapabilities.ABSENT);
        String next = route.getSessions().create(com.ditrix.edt.mcp.server.protocol.ClientCapabilities.ABSENT);
        while (route.getSessions().activeCount() < McpSessionRegistry.MAX_SESSIONS)
        {
            route.getSessions().create(com.ditrix.edt.mcp.server.protocol.ClientCapabilities.ABSENT);
        }

        var answer = MockedExchange.post(route, "/mcp", "none", TestFrames.initialize("1")).answer().json();

        assertTrue(answer.toString(), answer.has("result"));
        org.junit.Assert.assertFalse(route.getSessions().isValid(left));
        assertTrue(route.getSessions().isValid(next));
    }

    /** Between the session's lookup and the registration of its call only the request itself holds the session. */
    @Test
    public void aSessionIsNotClosedToMakeRoomWhileItsCallIsHandedOver() throws Exception
    {
        var executor = org.mockito.Mockito.mock(InterruptibleToolExecutor.class);
        McpHttpHandler route = new McpHttpHandler(new com.ditrix.edt.mcp.server.McpServer(), handler, executor, false);
        String session = route.getSessions().create(com.ditrix.edt.mcp.server.protocol.ClientCapabilities.ABSENT);
        var open = new java.util.concurrent.atomic.AtomicBoolean();
        org.mockito.Mockito.when(executor.handOff(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any()))
            .thenAnswer(call -> {
                for (int i = 0; i <= McpSessionRegistry.MAX_SESSIONS; i++)
                {
                    route.getSessions().create(com.ditrix.edt.mcp.server.protocol.ClientCapabilities.ABSENT);
                }
                open.set(route.getSessions().isValid(session));
                return false;
            });

        MockedExchange.post(route, "/mcp", session, TestFrames.call("1", "get_edt_version")).answer();

        assertTrue("the session stays open", open.get());
        route.getSessions().create(com.ditrix.edt.mcp.server.protocol.ClientCapabilities.ABSENT);
        org.junit.Assert.assertFalse("the request holds it no longer", route.getSessions().isValid(session));
    }

    @Test
    public void anInitializeIsRefusedInTheOwnersWordsWhenEverySessionHasACallUnderWay() throws Exception
    {
        var server = new com.ditrix.edt.mcp.server.McpServer();
        McpHttpHandler route = MockedExchange.route(server, handler);
        var transport = org.mockito.Mockito.mock(com.ditrix.edt.mcp.server.execution.ToolCallResponder.class);
        for (int i = 0; i < McpSessionRegistry.MAX_SESSIONS; i++)
        {
            String session = route.getSessions().create(com.ditrix.edt.mcp.server.protocol.ClientCapabilities.ABSENT);
            // A header names a session by an equal string, not by the same one.
            server.getDeferredHttpCalls().add(new com.ditrix.edt.mcp.server.execution.ActiveToolCall(transport, "tool", 1, null),
                new String(session));
        }
        // initialize needs no session: the header is not read.
        var error = MockedExchange.post(route, "/mcp", "none", TestFrames.initialize("1")).answer().json()
            .getAsJsonObject("error");
        assertEquals(error.toString(), McpConstants.ERROR_INTERNAL, error.get("code").getAsInt());
        assertEquals(String.format(java.util.Locale.ROOT, McpConstants.REFUSAL_SESSION_LIMIT, McpSessionRegistry.MAX_SESSIONS),
            error.get("message").getAsString());
    }

    @Test
    public void aStreamOpenedWithoutAStreamPoolIsToldTheServerIsStopping() throws Exception
    {
        // A server that is not running has no stream pool, as one that stopped has none.
        assertStreamRefused(new com.ditrix.edt.mcp.server.McpServer(), McpConstants.SERVER_STOPPING);
    }

    @Test
    public void aStreamWhosePoolStopsAsItIsHandedOverIsToldTheServerIsStopping() throws Exception
    {
        java.util.concurrent.ExecutorService stopping = new java.util.concurrent.ThreadPoolExecutor(0, 1, 0,
            java.util.concurrent.TimeUnit.SECONDS, new java.util.concurrent.SynchronousQueue<>())
        {
            @Override
            public void execute(Runnable task)
            {
                shutdown();
                super.execute(task);
            }
        };
        assertStreamRefused(serverWith(stopping), McpConstants.SERVER_STOPPING);
    }

    @Test
    public void aStreamRefusedByAFullPoolIsNotToldTheServerIsStopping() throws Exception
    {
        java.util.concurrent.ThreadPoolExecutor full = new java.util.concurrent.ThreadPoolExecutor(0, 1, 0,
            java.util.concurrent.TimeUnit.SECONDS, new java.util.concurrent.SynchronousQueue<>());
        java.util.concurrent.CountDownLatch held = new java.util.concurrent.CountDownLatch(1);
        try
        {
            full.execute(() -> {
                try
                {
                    held.await();
                }
                catch (InterruptedException e)
                {
                    Thread.currentThread().interrupt();
                }
            });
            String refusal = assertStreamRefused(serverWith(full), null);
            org.junit.Assert.assertNotEquals(McpConstants.SERVER_STOPPING, refusal);
        }
        finally
        {
            held.countDown();
            full.shutdown();
        }
    }

    private static com.ditrix.edt.mcp.server.McpServer serverWith(java.util.concurrent.ExecutorService streams)
    {
        return new com.ditrix.edt.mcp.server.McpServer()
        {
            @Override
            public java.util.concurrent.ExecutorService getSseExecutor()
            {
                return streams;
            }
        };
    }

    /**
     * Opens an SSE stream on {@code server} and asserts it is refused with a 503.
     *
     * @param expected the refusal's text, or {@code null} for any
     * @return the refusal's text
     */
    private String assertStreamRefused(com.ditrix.edt.mcp.server.McpServer server, String expected) throws Exception
    {
        McpHttpHandler route = MockedExchange.route(server, handler);
        MockedExchange stream = MockedExchange.get(route,
            route.getSessions().create(com.ditrix.edt.mcp.server.protocol.ClientCapabilities.ABSENT)).answer();
        assertEquals(stream.body(), 503, stream.status());
        String refusal = stream.json().get("error").getAsString(); //$NON-NLS-1$
        if (expected != null)
        {
            assertEquals(expected, refusal);
        }
        return refusal;
    }
}
