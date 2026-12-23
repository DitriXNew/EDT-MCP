/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.transport;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.After;
import org.junit.Test;
import org.mockito.Mockito;

import com.ditrix.edt.mcp.server.McpServer;
import com.ditrix.edt.mcp.server.TestFrames;
import com.ditrix.edt.mcp.server.dispatch.McpProtocolHandler;
import com.ditrix.edt.mcp.server.execution.SseStreamRegistry;
import com.ditrix.edt.mcp.server.protocol.ClientCapabilities;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.McpSession;
import com.ditrix.edt.mcp.server.utils.ServerTiming;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;

/**
 * The server ends an SSE stream itself before the JDK would cut it, and a change of the tool list the client missed
 * between two streams is told on the next one. The clock is the test's: a pause of a stream only moves it on.
 */
public class SseStreamLifetimeTest
{
    private static final String END_OF_GET = "retry: 500\n\n";

    private final SseStreamRegistry registry = SseStreamRegistry.getInstance();
    private final ExecutorService streams = Executors.newCachedThreadPool();
    private final McpHttpHandler route = MockedExchange.route(new McpServer()
    {
        @Override public ExecutorService getSseExecutor() { return streams; }
    }, new McpProtocolHandler());
    private final Clock clock = new Clock();

    /** A clock its only stream moves by pausing. */
    private static final class Clock implements McpHttpHandler.StreamClock
    {
        private long now = 1_000L;

        @Override public synchronized long millis() { return now; }
        @Override public synchronized void pause(long millis) { now += millis; }
    }

    public SseStreamLifetimeTest()
    {
        route.streamClock = clock;
    }

    @After
    public void stopStreams()
    {
        streams.shutdownNow();
    }

    @Test
    public void aGetStreamIsEndedBeforeTheJdkCutsItAndAsksToReconnect() throws Exception
    {
        int before = registry.activeStreamCount();
        long opened = clock.millis();

        String body = get(session(), null);

        assertTrue(body, body.contains(": keep-alive\n\n"));
        assertTrue("its last word: " + body, body.endsWith(END_OF_GET));
        assertEquals("open for as long as it may be", ServerTiming.SSE_STREAM_LIFETIME_MS, clock.millis() - opened);
        assertTrue("before the JDK's limit", clock.millis() - opened < ServerTiming.RESPONSE_TIMEOUT_S * 1000L);
        assertEquals("it is not kept", before, registry.activeStreamCount());
    }

    @Test
    public void theResponseIsCompleteForARealClient() throws Exception
    {
        HttpServer http = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        http.createContext("/mcp", route);
        http.start();
        try
        {
            // A response that is cut fails here: its body has no end.
            HttpResponse<String> response = HttpClient.newHttpClient().send(HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + http.getAddress().getPort() + "/mcp"))
                .header("Accept", "text/event-stream").timeout(Duration.ofSeconds(20)).build(),
                HttpResponse.BodyHandlers.ofString());
            assertEquals(200, response.statusCode());
            assertTrue(response.body(), response.body().endsWith(END_OF_GET));
        }
        finally
        {
            http.stop(0);
        }
    }

    @Test
    public void changesBetweenTwoStreamsAreToldOnceOnTheNext() throws Exception
    {
        String session = session();
        registry.notifyToolsListChanged(null);
        String seen = lastEventId(get(session, null));

        assertEquals("nothing changed since", 0, notices(get(session, seen)));
        registry.notifyToolsListChanged(null);
        registry.notifyToolsListChanged(route.getSessions().clientOf(session));
        String next = get(session, seen);
        assertEquals("one notice stands for both changes", 1, notices(next));
        assertNotEquals(seen, lastEventId(next));
        assertEquals("and proves that it was received", 0, notices(get(session, lastEventId(next))));
    }

    @Test
    public void aClientThatCannotProveWhatItSawIsTold() throws Exception
    {
        String session = session();
        registry.notifyToolsListChanged(route.getSessions().clientOf(session));

        assertEquals("no id: it was told nothing before", 1, notices(get(session, null)));
        String current = lastEventId(get(session, null));
        String number = current.substring(current.lastIndexOf('-') + 1);
        assertEquals("the id of an earlier run", 1, notices(get(session, "00000000-" + number)));
        assertEquals("a stream without a session", 1, notices(get("unknown", null)));
    }

    @Test
    public void aChangeOfAnotherSessionIsNotTold() throws Exception
    {
        String session = session();
        registry.notifyToolsListChanged(null);
        String seen = lastEventId(get(session, null));

        registry.notifyToolsListChanged(new McpSession());

        assertEquals(0, notices(get(session, seen)));
        assertEquals("whose stream it is cannot be told", 1, notices(get("unknown", seen)));
    }

    @Test
    public void aStreamOpenedWhileAChangeIsSentIsTold() throws Exception
    {
        McpSession client = new McpSession();
        AtomicReference<String> openedMeanwhile = new AtomicReference<>();
        ByteArrayOutputStream next = new ByteArrayOutputStream();
        AtomicInteger opening = new AtomicInteger();
        registry.notifyToolsListChanged(null);
        // The change is on its way to this stream when the client opens the next one.
        ByteArrayOutputStream first = new ByteArrayOutputStream()
        {
            @Override public void flush() throws IOException
            {
                if (openedMeanwhile.compareAndSet(null, ""))
                {
                    SseStreamRegistry.SseStream stream = registry.register(next, client,
                        lastEventId(toString(StandardCharsets.UTF_8).substring(0, opening.get())));
                    openedMeanwhile.set(next.toString(StandardCharsets.UTF_8));
                    registry.unregister(stream);
                }
            }
        };
        openedMeanwhile.set("not yet");
        SseStreamRegistry.SseStream stream = registry.register(first, client, null);
        try
        {
            opening.set(first.toString(StandardCharsets.UTF_8).length());
            openedMeanwhile.set(null);
            registry.notifyToolsListChanged(client);
        }
        finally
        {
            registry.unregister(stream);
        }
        assertEquals("told as it opens", 1, notices(openedMeanwhile.get()));
    }

    @Test
    public void aChangeMadeWhileAStreamEndsIsToldOnTheNext() throws Exception
    {
        McpSession client = new McpSession();
        registry.notifyToolsListChanged(client);
        ByteArrayOutputStream ending = new ByteArrayOutputStream()
        {
            private boolean closed;

            @Override public void write(byte[] bytes) throws IOException
            {
                if (closed) { throw new IOException("closed"); }
                super.write(bytes);
            }

            @Override public void close()
            {
                closed = true;
                registry.notifyToolsListChanged(client);
            }
        };
        registry.register(ending, client, null).end();

        String told = ending.toString(StandardCharsets.UTF_8);
        assertTrue(told, told.endsWith(END_OF_GET));
        ByteArrayOutputStream next = new ByteArrayOutputStream();
        registry.unregister(registry.register(next, client, lastEventId(told)));
        assertEquals(1, notices(next.toString(StandardCharsets.UTF_8)));
    }

    @Test
    public void aSubscriptionIsCompletedAsItsRevisionAsks() throws Exception
    {
        registry.notifyToolsListChanged(null);

        String body = listen(true);

        List<JsonObject> messages = body.lines().filter(line -> line.startsWith("data: "))
            .map(line -> JsonParser.parseString(line.substring(6)).getAsJsonObject()).toList();
        assertEquals(body, 3, messages.size());
        assertEquals("notifications/subscriptions/acknowledged", messages.get(0).get("method").getAsString());
        assertEquals("the change before it", McpConstants.METHOD_TOOLS_LIST_CHANGED,
            messages.get(1).get("method").getAsString());
        JsonObject answer = messages.get(2);
        assertEquals("the answer to the request ends the stream", "7", answer.get("id").toString());
        JsonObject result = answer.getAsJsonObject("result");
        assertEquals("complete", result.get("resultType").getAsString());
        assertEquals("7", result.getAsJsonObject("_meta").get("io.modelcontextprotocol/subscriptionId").toString());
        assertFalse("this revision has no resumption: " + body, body.contains("\nid: ") || body.contains("retry:"));

        assertEquals("not asked for", 0, notices(listen(false)));
    }

    private String session()
    {
        return route.getSessions().create(ClientCapabilities.ABSENT);
    }

    /** The whole body of a GET stream, from its opening to its end. */
    private String get(String session, String lastEventId) throws Exception
    {
        MockedExchange stream = MockedExchange.get(route, session);
        stream.exchange.getRequestHeaders().set("Accept", "text/event-stream");
        if (lastEventId != null)
        {
            stream.exchange.getRequestHeaders().set(McpConstants.HEADER_LAST_EVENT_ID, lastEventId);
        }
        return stream.answer().body();
    }

    private String listen(boolean tools) throws Exception
    {
        MockedExchange post = MockedExchange.post(route, "/mcp", "unused", TestFrames.request("7", "subscriptions/listen",
            "{\"notifications\":{\"toolsListChanged\":" + tools + "},\"_meta\":{"
                + "\"io.modelcontextprotocol/protocolVersion\":\"2026-07-28\","
                + "\"io.modelcontextprotocol/clientCapabilities\":{}}}"));
        post.exchange.getRequestHeaders().set(McpConstants.HEADER_PROTOCOL_VERSION, "2026-07-28");
        post.exchange.getRequestHeaders().set("Mcp-Method", "subscriptions/listen");
        post.exchange.getRequestHeaders().set("Accept", "application/json, text/event-stream");
        String body = post.answer().body();
        Mockito.verify(post.exchange).sendResponseHeaders(200, 0);
        return body;
    }

    private static int notices(String body)
    {
        return body.split(McpConstants.METHOD_TOOLS_LIST_CHANGED, -1).length - 1;
    }

    private static String lastEventId(String body)
    {
        return body.lines().filter(line -> line.startsWith("id: ")).reduce((first, second) -> second)
            .orElseThrow(() -> new AssertionError("no event id in " + body)).substring(4);
    }
}
