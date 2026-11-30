/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.transport;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.core.runtime.NullProgressMonitor;
import org.junit.Test;

import com.ditrix.edt.mcp.server.McpServer;
import com.ditrix.edt.mcp.server.UserSignal;
import com.ditrix.edt.mcp.server.UserSignal.SignalType;
import com.ditrix.edt.mcp.server.protocol.ClientCapabilities;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.McpProtocolHandler;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;

/** Transport isolation at the protocol dispatch boundary; no live platform operation is started. */
public class InterruptibleToolExecutorTest
{
    private static final String BODY = "{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"tools/call\","
        + "\"params\":{\"name\":\"update_database\",\"arguments\":{\"confirm\":true}}}";
    private static final String RESULT = "{\"jsonrpc\":\"2.0\",\"id\":7,\"result\":{}}";

    @Test
    public void brokenJsonResponseDoesNotCancelCompletedOperation() throws Exception
    {
        brokenResponseDoesNotCancelOperation(false);
    }

    @Test
    public void brokenSseResponseDoesNotCancelCompletedOperation() throws Exception
    {
        brokenResponseDoesNotCancelOperation(true);
    }

    private void brokenResponseDoesNotCancelOperation(boolean sse) throws Exception
    {
        try (Call call = new Call())
        {
            if (sse)
            {
                call.exchange.getRequestHeaders().add("Accept", "text/event-stream");
            }
            doThrow(new IOException("Broken pipe")).when(call.exchange).sendResponseHeaders(anyInt(), anyLong());
            call.start();
            // The peer is gone while dispatch is still running. Response I/O is attempted only later.
            assertFalse(call.monitor.isCanceled());
            assertTrue(call.operationThread.get().isAlive());
            call.release.countDown();
            call.awaitRequest();
            assertTrue(call.completed.get());
            assertFalse(call.interrupted.get());
            assertFalse(call.monitor.isCanceled());
            verify(call.exchange).sendResponseHeaders(eq(200), anyLong());
        }
    }

    @Test
    public void dispatchThreadReturnsWhileTheOperationRuns() throws Exception
    {
        try (Call call = new Call())
        {
            call.start();
            call.requestThread.join(5000);
            assertFalse("the dispatch thread must not wait for the tool", call.requestThread.isAlive());
            assertNull(call.requestFailure.get());
            assertEquals("the call owns the exchange until it ends", 1, call.closed.getCount());
            assertFalse(call.completed.get());
            assertTrue(call.operationThread.get().isAlive());
            verify(call.exchange, never()).sendResponseHeaders(anyInt(), anyLong());
            call.release.countDown();
            call.awaitRequest();
            assertTrue(call.completed.get());
            assertFalse(call.interrupted.get());
            verify(call.exchange).sendResponseHeaders(eq(200), anyLong());
        }
    }

    @Test
    public void sessionDeletionDoesNotCancelAnAlreadyDispatchedOperation() throws Exception
    {
        try (Call call = new Call())
        {
            call.start();
            HttpExchange deletion = mock(HttpExchange.class);
            when(deletion.getRequestMethod()).thenReturn("DELETE");
            Headers headers = new Headers();
            headers.add(McpConstants.HEADER_SESSION_ID, call.sessionId);
            when(deletion.getRequestHeaders()).thenReturn(headers);
            when(deletion.getResponseBody()).thenReturn(new ByteArrayOutputStream());
            call.http.handle(deletion);
            assertFalse(call.http.getSessions().isValid(call.sessionId));
            assertFalse(call.monitor.isCanceled());
            assertTrue(call.operationThread.get().isAlive());
            call.release.countDown();
            call.awaitRequest();
            assertTrue(call.completed.get());
            assertFalse(call.interrupted.get());
        }
    }

    @Test
    public void clientCancellationReleasesTheWaiterWithoutAResponse() throws Exception
    {
        try (Call call = new Call())
        {
            call.start();
            HttpExchange cancel = notification(call.sessionId, 7);
            call.http.handle(cancel);
            verify(cancel).sendResponseHeaders(202, -1);
            call.awaitRequest();
            // No JSON-RPC response: an empty 202 ends the exchange so the JDK stops counting it.
            verify(call.exchange).sendResponseHeaders(202, -1);
            verify(call.exchange, never()).sendResponseHeaders(eq(200), anyLong());
            assertFalse(call.completed.get());
            assertTrue(call.operationThread.get().isAlive());
            assertFalse(call.monitor.isCanceled());
            call.release.countDown();
            call.awaitOperation();
            assertTrue(call.completed.get());
            assertFalse(call.interrupted.get());
            // Counted after BOTH paths finished: the late result neither writes nor closes again.
            verify(call.exchange, times(1)).sendResponseHeaders(anyInt(), anyLong());
            verify(call.exchange, times(1)).close();
        }
    }

    @Test
    public void neitherTheUiSignalNorACancellationWritesOnTheCallingThread() throws Exception
    {
        for (boolean signal : new boolean[] { true, false })
        {
            try (Call call = new Call())
            {
                CountDownLatch writing = new CountDownLatch(1);
                CountDownLatch release = new CountDownLatch(1);
                AtomicReference<Thread> writer = new AtomicReference<>();
                doAnswer(invocation -> {
                    writer.set(Thread.currentThread());
                    writing.countDown();
                    assertTrue(release.await(5, TimeUnit.SECONDS));
                    return null;
                }).when(call.exchange).sendResponseHeaders(anyInt(), anyLong());
                call.start();
                if (signal)
                {
                    assertTrue(call.server.interruptToolCall(new UserSignal(SignalType.CANCEL, "Stop")));
                }
                else
                {
                    call.http.handle(notification(call.sessionId, 7));
                }
                // Reaching this line while the write is held proves the caller did not do the write.
                assertTrue(writing.await(5, TimeUnit.SECONDS));
                assertNotSame("the write runs on a delivery thread", Thread.currentThread(), writer.get());
                release.countDown();
                call.awaitRequest();
                call.release.countDown();
                call.awaitOperation();
                verify(call.exchange, times(1)).sendResponseHeaders(anyInt(), anyLong());
                verify(call.exchange, times(1)).close();
            }
        }
    }

    @Test
    public void aWriteFailingAfterTheHeadersIsNotFollowedByASecondResponse() throws Exception
    {
        try (Call call = new Call())
        {
            when(call.exchange.getResponseBody()).thenReturn(new java.io.OutputStream() {
                @Override public void write(int b) throws IOException { throw new IOException("Broken pipe"); }
                @Override public void write(byte[] b, int off, int len) throws IOException
                {
                    throw new IOException("Broken pipe");
                }
            });
            call.start();
            call.release.countDown();
            call.awaitRequest();
            call.awaitOperation();
            verify(call.exchange, times(1)).sendResponseHeaders(anyInt(), anyLong());
            verify(call.exchange, times(1)).close();
        }
    }

    @Test
    public void cancellationThatArrivesBeforeTheCallKeepsTheOperationFromStarting() throws Exception
    {
        try (Call call = new Call())
        {
            HttpExchange cancel = notification(call.sessionId, 7);
            call.http.handle(cancel);
            verify(cancel).sendResponseHeaders(202, -1);
            call.requestThread.start();
            call.awaitRequest();
            verify(call.exchange).sendResponseHeaders(202, -1);
            verify(call.exchange, times(1)).sendResponseHeaders(anyInt(), anyLong());
            verify(call.exchange, times(1)).close();
            assertEquals("the operation must never start", 1, call.entered.getCount());
            assertNull(call.operationThread.get());
            assertTrue("its execution permit is back",
                call.server.getToolPermits().availablePermits() == McpServer.TOOL_EXECUTION_PERMITS);
        }
    }

    @Test
    public void cancellationFromAnotherSessionDoesNotReachTheCall() throws Exception
    {
        try (Call call = new Call())
        {
            call.start();
            String otherSession = call.http.getSessions().create(ClientCapabilities.ABSENT);
            call.http.handle(notification(otherSession, 7));
            assertFalse("a foreign session must not end the call", call.closed.await(300, TimeUnit.MILLISECONDS));
            call.release.countDown();
            call.awaitRequest();
            verify(call.exchange).sendResponseHeaders(eq(200), anyLong());
        }
    }

    /** A {@code notifications/cancelled} POST for {@code requestId} on {@code sessionId}. */
    private static HttpExchange notification(String sessionId, int requestId) throws IOException
    {
        String body = "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/cancelled\",\"params\":{\"requestId\":"
            + requestId + ",\"reason\":\"timeout\"}}";
        HttpExchange exchange = mock(HttpExchange.class);
        Headers headers = new Headers();
        headers.add(McpConstants.HEADER_SESSION_ID, sessionId);
        when(exchange.getRequestMethod()).thenReturn("POST");
        when(exchange.getRequestHeaders()).thenReturn(headers);
        when(exchange.getResponseHeaders()).thenReturn(new Headers());
        when(exchange.getRequestBody()).thenReturn(new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)));
        when(exchange.getResponseBody()).thenReturn(new ByteArrayOutputStream());
        return exchange;
    }

    @Test
    public void explicitUiSignalStillReturnsBeforeOperationCompletes() throws Exception
    {
        try (Call call = new Call())
        {
            call.start();
            assertTrue(call.server.interruptToolCall(new UserSignal(SignalType.CANCEL, "Stop waiting")));
            call.awaitRequest();
            assertFalse(call.completed.get());
            assertFalse(call.monitor.isCanceled());
            assertTrue(call.output.toString(StandardCharsets.UTF_8).contains("may still be running"));
            call.release.countDown();
            call.awaitOperation();
            assertTrue(call.completed.get());
            assertFalse(call.interrupted.get());
        }
    }

    @Test public void normalSseCompletionKeepsItsStatusHeadersAndSingleEvent() throws Exception
    {
        try (Call call = new Call())
        {
            call.exchange.getRequestHeaders().add("Accept", "text/event-stream");
            call.start(); call.release.countDown(); call.awaitRequest();
            assertEquals("text/event-stream", call.exchange.getResponseHeaders().getFirst("Content-Type"));
            assertEquals("event: message\nid: 1\ndata: " + RESULT + "\n\n", call.output.toString(StandardCharsets.UTF_8));
            verify(call.exchange).sendResponseHeaders(eq(200), anyLong());
        }
    }

    @Test public void interruptedSseRequestKeepsItsImmediateJsonResponse() throws Exception
    {
        try (Call call = new Call())
        {
            call.exchange.getRequestHeaders().add("Accept", "text/event-stream"); call.start();
            assertTrue(call.server.interruptToolCall(new UserSignal(SignalType.BACKGROUND, "Return control")));
            call.awaitRequest();
            assertEquals("application/json", call.exchange.getResponseHeaders().getFirst("Content-Type"));
            var response = com.google.gson.JsonParser.parseString(call.output.toString(StandardCharsets.UTF_8)).getAsJsonObject();
            assertEquals(7, response.get("id").getAsInt()); assertTrue(response.getAsJsonObject("result").get("isError").getAsBoolean());
            call.release.countDown(); call.awaitOperation();
            verify(call.exchange).sendResponseHeaders(eq(200), anyLong()); verify(call.exchange, times(1)).close();
        }
    }

    private static final class Call implements AutoCloseable
    {
        final McpServer server = new McpServer();
        final HttpExchange exchange = mock(HttpExchange.class);
        final NullProgressMonitor monitor = new NullProgressMonitor();
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final AtomicBoolean completed = new AtomicBoolean();
        final AtomicBoolean interrupted = new AtomicBoolean();
        final AtomicReference<Thread> operationThread = new AtomicReference<>();
        final AtomicReference<Throwable> requestFailure = new AtomicReference<>();
        final ByteArrayOutputStream output = new ByteArrayOutputStream();
        /** Counted down when the call closes its exchange - the end of the HTTP request. */
        final CountDownLatch closed = new CountDownLatch(1);
        final McpHttpHandler http;
        final String sessionId;
        final Thread requestThread;

        Call() throws Exception
        {
            McpProtocolHandler protocol = mock(McpProtocolHandler.class);
            McpProtocolHandler parser = new McpProtocolHandler();
            when(protocol.parse(anyString())).thenAnswer(invocation -> parser.parse(invocation.getArgument(0)));
            when(protocol.processRequest(eq(BODY), any(), anyLong(), any(), any())).thenAnswer(invocation -> {
                operationThread.set(Thread.currentThread());
                entered.countDown();
                try
                {
                    if (!release.await(10, TimeUnit.SECONDS))
                    {
                        throw new AssertionError("Operation was not released");
                    }
                    interrupted.set(Thread.currentThread().isInterrupted());
                    completed.set(true);
                    return RESULT;
                }
                catch (InterruptedException e)
                {
                    interrupted.set(true);
                    throw e;
                }
            });
            http = new McpHttpHandler(server, protocol, new InterruptibleToolExecutor(server, protocol), false);
            sessionId = http.getSessions().create(ClientCapabilities.ABSENT);
            Headers headers = new Headers();
            headers.add(McpConstants.HEADER_SESSION_ID, sessionId);
            when(exchange.getRequestMethod()).thenReturn("POST");
            when(exchange.getRequestHeaders()).thenReturn(headers);
            when(exchange.getResponseHeaders()).thenReturn(new Headers());
            when(exchange.getRequestBody()).thenReturn(
                new ByteArrayInputStream(BODY.getBytes(StandardCharsets.UTF_8)));
            when(exchange.getResponseBody()).thenReturn(output);
            doAnswer(invocation -> { closed.countDown(); return null; }).when(exchange).close();
            requestThread = new Thread(() -> {
                try
                {
                    http.handle(exchange);
                }
                catch (Throwable e)
                {
                    requestFailure.set(e);
                }
            }, "test-http-waiter");
        }

        void start() throws Exception
        {
            requestThread.start();
            assertTrue("Dispatch did not start", entered.await(5, TimeUnit.SECONDS));
        }

        void awaitRequest() throws Exception
        {
            requestThread.join(5000);
            assertFalse("Dispatch did not return", requestThread.isAlive());
            assertNull(requestFailure.get());
            assertTrue("The call did not close its exchange", closed.await(5, TimeUnit.SECONDS));
        }

        void awaitOperation() throws Exception
        {
            operationThread.get().join(5000);
            assertFalse("Dispatch did not finish", operationThread.get().isAlive());
        }

        @Override
        public void close() throws Exception
        {
            release.countDown();
            if (requestThread.isAlive() || requestThread.getState() != Thread.State.NEW)
            {
                requestThread.join(5000);
            }
            if (operationThread.get() != null)
            {
                awaitOperation();
            }
        }
    }
}
