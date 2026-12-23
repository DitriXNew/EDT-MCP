/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.transport;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com.ditrix.edt.mcp.server.McpServer;
import com.ditrix.edt.mcp.server.Poller;
import com.ditrix.edt.mcp.server.TestFrames;
import com.ditrix.edt.mcp.server.dispatch.McpProtocolHandler;
import com.ditrix.edt.mcp.server.execution.SseStreamRegistry;
import com.ditrix.edt.mcp.server.execution.ToolsChangedListeners;
import com.ditrix.edt.mcp.server.preferences.ToolSettingsService;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.McpSession;
import com.ditrix.edt.mcp.server.settings.ToolPolicy;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.tools.impl.EnableToolsetTool;

/** With progressive disclosure on, the toolsets one client reveals are its own, on every transport. */
public class ClientToolsetsTest extends StdioTestSupport
{
    /** A tool of the {@code debug} toolset. */
    private static final String REVEALED = "set_breakpoint";
    private static final String STATELESS_META = "\"_meta\":{\"io.modelcontextprotocol/protocolVersion\":\"2026-07-28\","
        + "\"io.modelcontextprotocol/clientCapabilities\":{}}";
    private static final String ENABLE_DEBUG = "{\"toolsets\":[\"debug\"]}";

    private final ExecutorService streams = Executors.newCachedThreadPool();
    private final McpServer server = new McpServer()
    {
        @Override public ExecutorService getSseExecutor() { return streams; }
    };
    private final McpHttpHandler route = MockedExchange.route(server, new McpProtocolHandler());

    @Before
    public void discloseProgressively()
    {
        tools.setPolicy(new ToolPolicy()
        {
            @Override public Set<String> getDisabledTools() { return Set.of(); }
            @Override public boolean storedProgressiveDisclosure() { return true; }
        });
        tools.replaceAll(List.of(new EnableToolsetTool(), new IMcpTool()
        {
            @Override public String getName() { return REVEALED; }
            @Override public String getDescription() { return "A debug tool"; }
            @Override public String getInputSchema() { return NO_PROPERTIES; }
            @Override public String execute(Map<String, String> params) { return "done"; }
        }));
        McpSession.SHARED.toolsets().clear();
    }

    @After
    public void restore()
    {
        streams.shutdownNow();
        McpSession.SHARED.toolsets().clear();
        tools.setPolicy(ToolSettingsService.getInstance());
    }

    @Test
    public void aSessionRevealsToolsetsForItselfOnly() throws Exception
    {
        String one = initialize("test");
        String other = initialize("test");
        assertFalse("a new session starts from core", lists(one));

        reveal(one);

        assertTrue("the session that revealed it", lists(one));
        assertFalse("a session open beside it", lists(other));
        assertFalse("a session opened later", lists(initialize("test")));
        assertFalse("a caller without a session", statelessLists());
    }

    @Test
    public void callersWithoutASessionShareOneState() throws Exception
    {
        String session = initialize("test");
        var call = stateless("tools/call", "{\"name\":\"enable_toolset\",\"arguments\":" + ENABLE_DEBUG + "," + STATELESS_META + "}");
        call.exchange.getRequestHeaders().set("Mcp-Name", EnableToolsetTool.NAME);
        assertTrue(call.answer().body(), call.body().contains("\"applied\":[\"debug\"]"));

        assertTrue("the next stateless request", statelessLists());
        assertFalse("a session", lists(session));
    }

    @Test
    public void theProxysSessionsAreOneClient() throws Exception
    {
        // The proxy calls the tool under its client's backend session and lists the tools under its own.
        String ofItsClient = initialize(McpConstants.PROXY_CLIENT_NAME);
        String ofTheProxy = initialize(McpConstants.PROXY_CLIENT_NAME);
        String direct = initialize("test");

        reveal(ofItsClient);

        assertTrue("the list the proxy publishes", lists(ofTheProxy));
        assertFalse("a client connected directly", lists(direct));
    }

    @Test
    public void theNoticeGoesToTheStreamOfTheCallersSession() throws Exception
    {
        String one = initialize("test");
        String other = initialize("test");
        MockedExchange ofOne = openStream(one);
        MockedExchange ofOther = openStream(other);

        // Delivered before the tool answers, so what is not there now does not come later.
        int before = notices(ofOther);
        int beforeOne = notices(ofOne);
        reveal(one);
        assertEquals(beforeOne + 1, notices(ofOne));
        assertEquals("another session's stream", before, notices(ofOther));

        SseStreamRegistry.getInstance().notifyToolsListChanged(null);
        assertEquals("a changed preference", before + 1, notices(ofOther));
    }

    @Test
    public void anIpcConnectionIsItsClientsSession() throws Exception
    {
        List<String> toOne = new CopyOnWriteArrayList<>();
        List<String> toOther = new CopyOnWriteArrayList<>();
        try (IpcConnection one = new IpcConnection(server, new McpProtocolHandler(), toOne::add);
            IpcConnection other = new IpcConnection(server, new McpProtocolHandler(), toOther::add))
        {
            Consumer<McpSession> oneListener = one::toolsChanged;
            Consumer<McpSession> otherListener = other::toolsChanged;
            ToolsChangedListeners.add(oneListener);
            ToolsChangedListeners.add(otherListener);
            try
            {
                for (IpcConnection connection : List.of(one, other))
                {
                    connection.accept(TestFrames.initialize("1"));
                    connection.accept(TestFrames.initialized());
                }
                one.accept(TestFrames.call("2", EnableToolsetTool.NAME, ENABLE_DEBUG));
                Poller.waitUntil("the answer and the notice", () -> toOne.stream().anyMatch(frame -> answers(frame, 2))
                    && toOne.stream().anyMatch(ClientToolsetsTest::isNotice));
                one.accept(TestFrames.toolsList("3"));
                other.accept(TestFrames.toolsList("3"));
                assertTrue("the connection that revealed it", answer(toOne, 3).contains(REVEALED));
                assertFalse("another connection", answer(toOther, 3).contains(REVEALED));
                assertFalse("a caller without a session", statelessLists());

                // The deliveries of a connection run in turn: a notice handed over before this one would be written.
                java.util.concurrent.CountDownLatch drained = new java.util.concurrent.CountDownLatch(1);
                other.deliverOutcome(drained::countDown);
                assertTrue(Poller.quietly(drained));
                assertFalse("another connection is told nothing", toOther.stream().anyMatch(ClientToolsetsTest::isNotice));
            }
            finally
            {
                ToolsChangedListeners.remove(oneListener);
                ToolsChangedListeners.remove(otherListener);
            }
        }
    }

    private String initialize(String client) throws Exception
    {
        String frame = TestFrames.initialize("1").replace("\"name\":\"test\"", "\"name\":\"" + client + "\"");
        return MockedExchange.post(route, "/mcp", "unused", frame).answer()
            .exchange.getResponseHeaders().getFirst(McpConstants.HEADER_SESSION_ID);
    }

    private void reveal(String session) throws Exception
    {
        String body = MockedExchange.post(route, "/mcp", session,
            TestFrames.call("2", EnableToolsetTool.NAME, ENABLE_DEBUG)).answer().body();
        assertTrue(body, body.contains("\"applied\":[\"debug\"]"));
    }

    private boolean lists(String session) throws Exception
    {
        String body = MockedExchange.post(route, "/mcp", session, TestFrames.toolsList("3")).answer().body();
        assertTrue(body, body.contains(EnableToolsetTool.NAME));
        return body.contains(REVEALED);
    }

    private boolean statelessLists() throws Exception
    {
        String body = stateless("tools/list", "{" + STATELESS_META + "}").answer().body();
        assertTrue(body, body.contains(EnableToolsetTool.NAME));
        return body.contains(REVEALED);
    }

    private MockedExchange stateless(String method, String params)
    {
        MockedExchange post = MockedExchange.post(route, "/mcp", "unused", TestFrames.request("4", method, params));
        post.exchange.getRequestHeaders().set(McpConstants.HEADER_PROTOCOL_VERSION, "2026-07-28");
        post.exchange.getRequestHeaders().set("Mcp-Method", method);
        return post;
    }

    private MockedExchange openStream(String session) throws Exception
    {
        MockedExchange stream = MockedExchange.get(route, session);
        stream.exchange.getRequestHeaders().set("Accept", "text/event-stream");
        stream.start();
        Poller.waitUntil("the stream is open", () -> stream.body().contains(": keep-alive"));
        return stream;
    }

    private static int notices(MockedExchange stream)
    {
        return stream.body().split(McpConstants.METHOD_TOOLS_LIST_CHANGED, -1).length - 1;
    }

    private static boolean isNotice(String frame)
    {
        return frame.contains(McpConstants.METHOD_TOOLS_LIST_CHANGED);
    }

    private static String answer(List<String> frames, int id)
    {
        return frames.stream().filter(frame -> answers(frame, id)).findFirst().orElseThrow();
    }
}
