/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.transport;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;

import com.ditrix.edt.mcp.server.GatedDispatcher;
import com.ditrix.edt.mcp.server.execution.ActiveToolCall;
import com.ditrix.edt.mcp.server.McpServer;
import com.ditrix.edt.mcp.server.SavedToolsAndHistory;
import com.ditrix.edt.mcp.server.TestFrames;
import com.ditrix.edt.mcp.server.execution.UserSignal;
import com.ditrix.edt.mcp.server.execution.UserSignal.SignalType;
import com.ditrix.edt.mcp.server.history.McpCallHistory;
import com.ditrix.edt.mcp.server.history.McpCallRecord;
import com.ditrix.edt.mcp.server.history.StatsAggregator;
import com.ditrix.edt.mcp.server.dispatch.McpProtocolHandler;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.tools.McpToolRegistry;
import com.ditrix.edt.mcp.server.tools.impl.GetMcpHistoryTool;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;

/** Real protocol recorder and registered tool, with latches instead of timing-dependent races. */
public class InterruptibleToolHistoryTest
{
    private static final String NAME = "history_interrupt_probe";
    private static final String BODY = TestFrames.call("577", NAME);
    @Rule
    public final SavedToolsAndHistory savedToolsAndHistory = new SavedToolsAndHistory();
    private final McpCallHistory history = McpCallHistory.getInstance();
    private final McpToolRegistry registry = McpToolRegistry.getInstance();

    @Before
    public void setUp()
    {
        history.clear();
        history.setRecordingEnabled(true);
        registry.clear();
    }

    @Test
    public void signalIsRecordedWhileOperationIsStillRunning() throws Exception
    {
        try (Call call = new Call(false))
        {
            call.start();
            assertTrue(call.signal());
            call.awaitRequest();
            McpCallRecord row = assertSignal(call);
            assertNull(row.getBackgroundOutcome());
            assertTrue(call.worker.get().isAlive());
            assertEquals(1, StatsAggregator.aggregate(history.snapshot()).getTotalErrors());
        }
    }

    @Test
    public void backgroundSuccessUpdatesSignalRowAndKeepsStats() throws Exception
    {
        assertCompletionAfterSignal(false);
    }

    @Test
    public void backgroundErrorUpdatesSignalRowAndKeepsStats() throws Exception
    {
        assertCompletionAfterSignal(true);
    }

    private void assertCompletionAfterSignal(boolean error) throws Exception
    {
        try (Call call = new Call(error))
        {
            call.start();
            assertTrue(call.signal());
            call.awaitRequest();
            McpCallRecord before = assertSignal(call);
            call.finishWork();
            McpCallRecord after = assertSignal(call);
            assertEquals(error ? "error" : "success", after.getBackgroundOutcome().getStatus());
            assertFalse(after.getBackgroundOutcome().getMessage().isEmpty());
            assertEquals(before.getTimestampMs(), after.getTimestampMs());
            assertEquals(before.getDurationMs(), after.getDurationMs());
            assertEquals(before.getOriginalResponseChars(), after.getOriginalResponseChars());
            assertNull("Snapshots remain immutable", before.getBackgroundOutcome());
            assertEquals(1, StatsAggregator.aggregate(history.snapshot()).getTotalCalls());
            assertEquals(1, StatsAggregator.aggregate(history.snapshot()).getTotalErrors());
            assertEquals(before.getOriginalResponseChars(),
                StatsAggregator.aggregate(history.snapshot()).getTotalOutputChars());
            assertEquals(1, call.appended);
            assertEquals(1, call.updated);

            JsonObject page = JsonParser.parseString(new GetMcpHistoryTool().execute(
                Map.of("tool", NAME, "status", "error", "includeStats", "true", "includeBodies", "true")))
                .getAsJsonObject();
            assertEquals(1, page.get("matched").getAsInt());
            JsonObject exposed = page.getAsJsonArray("records").get(0).getAsJsonObject();
            assertTrue(exposed.get("interrupted").getAsBoolean());
            assertEquals(after.getResponseJson(), exposed.get("responseJson").getAsString());
            assertEquals(error ? "error" : "success",
                exposed.getAsJsonObject("backgroundOutcome").get("status").getAsString());
        }
    }

    @Test
    public void backgroundFinishingWhileTheSignalIsWrittenUpdatesItsOneRow() throws Exception
    {
        try (Call call = new Call(false))
        {
            CountDownLatch writingSignal = new CountDownLatch(1);
            CountDownLatch releaseSignal = new CountDownLatch(1);
            doAnswer(invocation -> {
                writingSignal.countDown();
                assertTrue(releaseSignal.await(5, TimeUnit.SECONDS));
                return null;
            }).when(call.exchange).sendResponseHeaders(anyInt(), anyLong());
            call.start();
            // Selection returns at once: the write runs on a delivery thread, not the caller's.
            assertTrue(call.signal());
            try
            {
                assertTrue(writingSignal.await(5, TimeUnit.SECONDS));
                call.finishWork();
                assertEquals("The signal row is recorded at selection, once", 1, history.size());
                assertTrue(history.snapshot().get(0).isInterrupted());
                assertEquals("the exchange stays open while the signal is written", 1, call.closed.getCount());
            }
            finally
            {
                releaseSignal.countDown();
            }
            call.awaitRequest();
            assertEquals("success", assertSignal(call).getBackgroundOutcome().getStatus());
            assertEquals(1, call.appended);
            assertEquals(1, call.updated);
        }
    }

    @Test
    public void normalResponseWinsAgainstLateSignal() throws Exception
    {
        try (Call call = new Call(false))
        {
            call.start();
            ActiveToolCall active = call.server.getActiveToolCall();
            call.finishWork();
            call.awaitRequest();
            assertFalse(active.selectSignal(new UserSignal(SignalType.CANCEL, "Too late")));
            assertEquals(1, history.size());
            McpCallRecord row = history.snapshot().get(0);
            assertFalse(row.isInterrupted());
            assertNull(row.getBackgroundOutcome());
            assertEquals(call.response.get(), row.getResponseJson());
            assertEquals(0, StatsAggregator.aggregate(history.snapshot()).getTotalErrors());
        }
    }

    @Test
    public void clearedSignalRowDoesNotReappearOnCompletion() throws Exception
    {
        try (Call call = new Call(false))
        {
            call.start();
            assertTrue(call.signal());
            call.awaitRequest();
            assertSignal(call);
            history.clear();
            call.finishWork();
            assertEquals(0, history.size());
        }
    }

    @Test
    public void truncatedSignalRemainsAnErrorInHistoryAndStats() throws Exception
    {
        try (Call call = new Call(false))
        {
            call.start();
            assertTrue(call.server.interruptToolCall(new UserSignal(SignalType.CUSTOM, "x".repeat(25000))));
            call.awaitRequest();
            assertEquals(1, history.size());
            McpCallRecord row = history.snapshot().get(0);
            assertTrue(row.isInterrupted());
            assertTrue(row.getOriginalResponseChars() > row.getResponseJson().length());
            assertEquals(1, StatsAggregator.aggregate(history.snapshot()).getTotalErrors());
            JsonObject page = JsonParser.parseString(new GetMcpHistoryTool().execute(
                Map.of("tool", NAME, "status", "error"))).getAsJsonObject();
            assertEquals(1, page.get("matched").getAsInt());
            assertEquals("error", page.getAsJsonArray("records").get(0).getAsJsonObject()
                .get("status").getAsString());
        }
    }

    @Test
    public void olderCompletionKeepsOverlappingCallInterruptible() throws Exception
    {
        McpServer server = new McpServer();
        try (Call first = new Call(server, false, "First completed"))
        {
            first.start();
            try (Call second = new Call(server, false, "Second completed"))
            {
                second.start();
                ActiveToolCall target = server.getActiveToolCall();
                first.finishWork();
                first.awaitRequest();
                assertSame("Older completion must retain the newer interrupt target",
                    target, server.getActiveToolCall());
                assertTrue(second.signal());
                second.awaitRequest();
                assertTrue("Signalling must not cancel the background operation", second.worker.get().isAlive());
                assertNull(server.getActiveToolCall());
                second.finishWork();
                assertEquals(2, history.size());
                assertTrue(history.snapshot().get(1).isInterrupted());
                assertEquals("success", history.snapshot().get(1).getBackgroundOutcome().getStatus());
            }
        }
    }

    @Test
    public void olderCallCancellationKeepsOverlappingCallInterruptible() throws Exception
    {
        McpServer server = new McpServer();
        try (Call first = new Call(server, false, "First completed"))
        {
            first.start();
            try (Call second = new Call(server, false, "Second completed"))
            {
                second.start();
                ActiveToolCall target = server.getActiveToolCall();
                assertTrue(first.cancel());
                first.awaitRequest();
                assertSame(target, server.getActiveToolCall());
                assertTrue(second.signal());
                second.awaitRequest();
            }
        }
    }

    @Test
    public void cappedOrdinaryErrorStaysInErrorFilterAndStats() throws Exception
    {
        assertCappedOrdinaryResponse(true);
    }

    @Test
    public void cappedOrdinarySuccessStaysOutOfErrorFilterAndStats() throws Exception
    {
        assertCappedOrdinaryResponse(false);
    }

    private void assertCappedOrdinaryResponse(boolean error) throws Exception
    {
        try (Call call = new Call(new McpServer(), error, "x".repeat(25000)))
        {
            call.start();
            call.finishWork();
            call.awaitRequest();
            assertEquals(error, StatsAggregator.isErrorResponse(call.response.get()));
            McpCallRecord row = history.snapshot().get(0);
            assertTrue(row.getOriginalResponseChars() > row.getResponseJson().length());
            assertEquals(call.response.get().length(), row.getOriginalResponseChars());
            assertFalse(row.isInterrupted());
            assertNull(row.getBackgroundOutcome());
            assertEquals(error ? 1 : 0, StatsAggregator.aggregate(history.snapshot()).getTotalErrors());
            JsonObject errors = JsonParser.parseString(new GetMcpHistoryTool().execute(
                Map.of("tool", NAME, "status", "error"))).getAsJsonObject();
            assertEquals(error ? 1 : 0, errors.get("matched").getAsInt());
            JsonObject page = JsonParser.parseString(new GetMcpHistoryTool().execute(
                Map.of("tool", NAME, "status", error ? "error" : "ok"))).getAsJsonObject();
            assertEquals(1, page.get("matched").getAsInt());
            assertEquals(error ? "error" : "ok", page.getAsJsonArray("records").get(0)
                .getAsJsonObject().get("status").getAsString());
        }
    }

    private McpCallRecord assertSignal(Call call)
    {
        assertEquals(1, history.size());
        McpCallRecord row = history.snapshot().get(0);
        assertEquals(BODY, row.getRequestJson());
        assertEquals(call.post.body(), row.getResponseJson());
        assertTrue(row.isInterrupted());
        assertTrue(JsonParser.parseString(row.getResponseJson()).getAsJsonObject()
            .getAsJsonObject("result").get("isError").getAsBoolean());
        assertTrue(StatsAggregator.isErrorResponse(row.getResponseJson()));
        return row;
    }

    private final class Call implements AutoCloseable, McpCallHistory.HistoryListener
    {
        final McpServer server;
        final MockedExchange post;
        final HttpExchange exchange;
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final AtomicReference<Thread> worker = new AtomicReference<>();
        /** The response body as it was when the call closed its exchange. */
        final AtomicReference<String> response;
        /** Counted down when the call closes its exchange - the end of the HTTP request. */
        final CountDownLatch closed;
        final String sessionId;
        int appended;
        int updated;

        Call(boolean error) throws Exception
        {
            this(new McpServer(), error, error ? "Probe failed; retry the operation." : "Completed probe");
        }

        Call(McpServer server, boolean error, String text) throws Exception
        {
            this.server = server;
            IMcpTool tool = mock(IMcpTool.class);
            when(tool.getName()).thenReturn(NAME);
            when(tool.getResponseType(anyMap())).thenReturn(IMcpTool.ResponseType.MARKDOWN);
            when(tool.execute(anyMap())).thenAnswer(invocation -> {
                worker.set(Thread.currentThread());
                entered.countDown();
                assertTrue("Work was not released", release.await(GatedDispatcher.RELEASE_TIMEOUT_S, TimeUnit.SECONDS));
                return error ? ToolResult.error(text).toJson() : text;
            });
            registry.register(tool);
            history.addListener(this);
            post = MockedExchange.post(MockedExchange.route(server, new McpProtocolHandler()), BODY);
            exchange = post.exchange;
            response = post.bodyAtClose;
            closed = post.closed;
            sessionId = post.sessionId;
        }

        void start() throws Exception
        {
            post.start();
            assertTrue("Tool did not start", entered.await(5, TimeUnit.SECONDS));
        }

        boolean signal()
        {
            return server.interruptToolCall(new UserSignal(SignalType.CANCEL, "Stop waiting"));
        }

        /** Cancels this call the way its client would, through the call registry. */
        boolean cancel()
        {
            return server.cancelToolCall(sessionId, 577);
        }

        void awaitRequest() throws Exception
        {
            post.awaitAnswer();
        }

        void finishWork() throws Exception
        {
            release.countDown();
            worker.get().join(5000);
            assertFalse("Worker did not finish", worker.get().isAlive());
        }

        @Override
        public void onRecord(McpCallRecord record)
        {
            appended++;
        }

        @Override
        public void onUpdate(McpCallRecord record)
        {
            updated++;
        }

        @Override
        public void close() throws Exception
        {
            release.countDown();
            post.join();
            if (worker.get() != null)
            {
                worker.get().join(5000);
            }
            history.removeListener(this);
        }
    }
}
