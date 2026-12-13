/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.transport;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.Test;

import com.ditrix.edt.mcp.server.execution.CancellationSlots;
import com.ditrix.edt.mcp.server.execution.ToolCallResponder;
import com.ditrix.edt.mcp.server.execution.TrackedCalls;
import com.ditrix.edt.mcp.server.GatedDispatcher;
import com.ditrix.edt.mcp.server.host.HeadlessLifetime;
import com.ditrix.edt.mcp.server.McpServer;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.JsonRpcRequest;
import com.ditrix.edt.mcp.server.Poller;
import com.ditrix.edt.mcp.server.TestFrames;
import com.ditrix.edt.mcp.server.execution.UserSignal;
import com.ditrix.edt.mcp.server.execution.UserSignal.SignalType;
import com.ditrix.edt.mcp.server.protocol.ClientCapabilities;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.sun.net.httpserver.HttpExchange;

/** Transport isolation at the protocol dispatch boundary; no live platform operation is started. */
public class InterruptibleToolExecutorTest
{
    private static final String BODY = TestFrames.call("7", "update_database", "{\"confirm\":true}");
    private static final String RESULT = GatedDispatcher.resultOf("7");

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
            assertTrue(call.operationThread().isAlive());
            call.release();
            call.awaitRequest();
            assertTrue(call.completed());
            verify(call.exchange).sendResponseHeaders(eq(200), anyLong());
        }
    }

    @Test
    public void dispatchThreadReturnsWhileTheOperationRuns() throws Exception
    {
        try (Call call = new Call())
        {
            call.start();
            call.post.requestThread.join(TimeUnit.SECONDS.toMillis(MockedExchange.WAIT_S));
            assertFalse("the dispatch thread must not wait for the tool", call.post.requestThread.isAlive());
            assertNull(call.post.failure.get());
            assertEquals("the call owns the exchange until it ends", 1, call.closed.getCount());
            assertFalse(call.completed());
            assertTrue(call.operationThread().isAlive());
            verify(call.exchange, never()).sendResponseHeaders(anyInt(), anyLong());
            call.release();
            call.awaitRequest();
            assertTrue(call.completed());
            verify(call.exchange).sendResponseHeaders(eq(200), anyLong());
        }
    }

    @Test
    public void sessionDeletionDoesNotCancelAnAlreadyDispatchedOperation() throws Exception
    {
        try (Call call = new Call())
        {
            call.start();
            MockedExchange.delete(call.http, call.sessionId).answer();
            assertFalse(call.http.getSessions().isValid(call.sessionId));
            assertTrue(call.operationThread().isAlive());
            call.release();
            call.awaitRequest();
            assertTrue(call.completed());
        }
    }

    @Test
    public void clientCancellationReleasesTheWaiterWithoutAResponse() throws Exception
    {
        try (Call call = new Call())
        {
            call.start();
            HttpExchange cancel = call.cancel(call.sessionId);
            verify(cancel).sendResponseHeaders(202, -1);
            call.awaitRequest();
            // No JSON-RPC response: an empty 202 ends the exchange so the JDK stops counting it.
            verify(call.exchange).sendResponseHeaders(202, -1);
            verify(call.exchange, never()).sendResponseHeaders(eq(200), anyLong());
            assertFalse(call.completed());
            assertTrue(call.operationThread().isAlive());
            call.release();
            call.awaitOperation();
            assertTrue(call.completed());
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
                    call.cancel(call.sessionId);
                }
                // Reaching this line while the write is held proves the caller did not do the write.
                assertTrue(writing.await(5, TimeUnit.SECONDS));
                assertNotSame("the write runs on a delivery thread", Thread.currentThread(), writer.get());
                release.countDown();
                call.awaitRequest();
                call.release();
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
            call.release();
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
            HttpExchange cancel = call.cancel(call.sessionId);
            verify(cancel).sendResponseHeaders(202, -1);
            call.post.start();
            call.awaitRequest();
            verify(call.exchange).sendResponseHeaders(202, -1);
            verify(call.exchange, times(1)).sendResponseHeaders(anyInt(), anyLong());
            verify(call.exchange, times(1)).close();
            assertEquals("the operation must never start", 0, call.protocol.entered.get());
            assertTrue(call.protocol.workers.isEmpty());
            assertTrue("its execution permit is back",
                call.server.laneFor("update_database").availablePermits() == McpServer.EXECUTION_SLOTS);
        }
    }

    @Test
    public void cancellationFromAnotherSessionDoesNotReachTheCall() throws Exception
    {
        try (Call call = new Call())
        {
            call.start();
            String otherSession = call.http.getSessions().create(ClientCapabilities.ABSENT);
            call.cancel(otherSession);
            assertFalse("a foreign session must not end the call", call.closed.await(300, TimeUnit.MILLISECONDS));
            call.release();
            call.awaitRequest();
            verify(call.exchange).sendResponseHeaders(eq(200), anyLong());
        }
    }

    @Test
    public void explicitUiSignalStillReturnsBeforeOperationCompletes() throws Exception
    {
        try (Call call = new Call())
        {
            call.start();
            assertTrue(call.server.interruptToolCall(new UserSignal(SignalType.CANCEL, "Stop waiting")));
            call.awaitRequest();
            assertFalse(call.completed());
            com.ditrix.edt.mcp.server.ToolAnswers.assertOutcomeUnknown(com.ditrix.edt.mcp.server.ToolAnswers.textOf(
                com.google.gson.JsonParser.parseString(call.post.body()).getAsJsonObject().getAsJsonObject("result")));
            call.release();
            call.awaitOperation();
            assertTrue(call.completed());
        }
    }

    @Test public void normalSseCompletionKeepsItsStatusHeadersAndSingleEvent() throws Exception
    {
        try (Call call = new Call())
        {
            call.exchange.getRequestHeaders().add("Accept", "text/event-stream");
            call.start(); call.release(); call.awaitRequest();
            assertEquals("text/event-stream", call.exchange.getResponseHeaders().getFirst("Content-Type"));
            assertEquals(ToolCallResponder.Http.sseEvent(1, RESULT), call.post.body());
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
            var response = com.google.gson.JsonParser.parseString(call.post.body()).getAsJsonObject();
            assertEquals(7, response.get("id").getAsInt()); assertTrue(response.getAsJsonObject("result").get("isError").getAsBoolean());
            call.release(); call.awaitOperation();
            verify(call.exchange).sendResponseHeaders(eq(200), anyLong()); verify(call.exchange, times(1)).close();
        }
    }

    @Test
    public void aStartThatFailsBeforeItPublishedAnythingIsAnsweredNotRunAndGivesTheLeasesBack() throws Exception
    {
        for (Throwable failure : new Throwable[] { new IllegalStateException("no place for the test"),
            new OutOfMemoryError("no place for the test") })
        {
            // The first step of a call that takes a permit, before anything is published.
            McpServer server = new McpServer() {
                @Override public boolean reserveDeferredExchange()
                {
                    if (failure instanceof Error error)
                    {
                        throw error;
                    }
                    throw (RuntimeException)failure;
                }
            };
            HeadlessLifetime lifetime = new HeadlessLifetime(java.time.Duration.ZERO, () -> { });
            com.ditrix.edt.mcp.server.RecordingResponder responder = new com.ditrix.edt.mcp.server.RecordingResponder();
            InterruptibleToolExecutor.Start start = new InterruptibleToolExecutor.Start(responder, BODY,
                JsonRpcRequest.fromJson(BODY), System.nanoTime(), null, "s", null, null, new TrackedCalls(call -> { }),
                0, server.laneFor("update_database"), McpServer.TOOL_QUEUE_WAIT_MS, () -> true);
            boolean tookOver;
            try
            {
                tookOver = new InterruptibleToolExecutor(server, new GatedDispatcher()).handOff(start, lifetime);
                assertFalse("a VirtualMachineError is rethrown: " + failure, failure instanceof Error);
            }
            catch (OutOfMemoryError rethrown)
            {
                assertSame("a VirtualMachineError is rethrown once answered", failure, rethrown);
                tookOver = false;
            }
            assertFalse(failure.toString(), tookOver);
            assertEquals("answered in the transport's normal framing, and not closed: the transport still owns it",
                List.of(com.ditrix.edt.mcp.server.RecordingResponder.SEND), responder.actions);
            com.ditrix.edt.mcp.server.ToolAnswers.assertNotRun(responder.lastResponse);
            assertEquals("under its id", 7, com.google.gson.JsonParser.parseString(responder.lastResponse)
                .getAsJsonObject().get("id").getAsInt());
            assertEquals("on the request's own thread", List.of(Thread.currentThread()), responder.threads);
            CountDownLatch drained = new CountDownLatch(1);
            lifetime.requestShutdown(drained::countDown);
            assertTrue("both leases are back: nothing holds the drain", drained.await(5, TimeUnit.SECONDS));
            lifetime.close();
        }
    }

    @Test
    public void aStartThatFailsUnderTheIdOfACallStillUnderWayIsRefusedAsARepeatedId() throws Exception
    {
        McpServer server = new McpServer() {
            @Override public boolean reserveDeferredExchange()
            {
                throw new IllegalStateException("no place for the test");
            }
        };
        // Another call of the session, still under way, holds the id.
        assertEquals(CancellationSlots.Registration.REGISTERED, server.registerToolCall("s",
            new com.ditrix.edt.mcp.server.execution.ActiveToolCall(response -> { }, "update_database", 7L, null)));
        com.ditrix.edt.mcp.server.RecordingResponder responder = new com.ditrix.edt.mcp.server.RecordingResponder();
        InterruptibleToolExecutor.Start start = new InterruptibleToolExecutor.Start(responder, BODY,
            JsonRpcRequest.fromJson(BODY), System.nanoTime(), null, "s", null, null, new TrackedCalls(call -> { }),
            0, server.laneFor("update_database"), McpServer.TOOL_QUEUE_WAIT_MS, () -> true);
        assertFalse(new InterruptibleToolExecutor(server, new GatedDispatcher()).handOff(start, null));
        assertEquals("not \"nothing ran\" under the id of a call that may be running",
            com.google.gson.JsonParser.parseString(TestFrames.error("7", McpConstants.ERROR_INVALID_REQUEST,
                McpConstants.REFUSAL_DUPLICATE_ID)), com.google.gson.JsonParser.parseString(responder.lastResponse));
    }

    private static final class Call implements AutoCloseable
    {
        final McpServer server = new McpServer();
        final GatedDispatcher protocol = new GatedDispatcher();
        final McpHttpHandler http = MockedExchange.route(server, protocol);
        final MockedExchange post = MockedExchange.post(http, BODY);
        final HttpExchange exchange = post.exchange;
        /** Counted down when the call closes its exchange - the end of the HTTP request. */
        final CountDownLatch closed = post.closed;
        final String sessionId = post.sessionId;

        void start() throws Exception
        {
            post.start();
            Poller.waitUntil("dispatch started", () -> protocol.entered.get() == 1);
        }

        /** Lets the operation return. */
        void release()
        {
            protocol.release.release(1);
        }

        /** @return whether the operation returned, its thread never interrupted */
        boolean completed()
        {
            return protocol.finished.get() == 1 && protocol.interrupted.get() == 0;
        }

        Thread operationThread()
        {
            return protocol.workers.get(0);
        }

        void awaitRequest() throws Exception
        {
            post.awaitAnswer();
        }

        /** Posts the cancellation of this call on {@code session} and waits for its answer. */
        HttpExchange cancel(String session) throws Exception
        {
            // A client may say why it cancels; the reason changes nothing.
            return MockedExchange.post(http, "/mcp", session, TestFrames.cancellation("7", "the user stopped it")).answer()
                .exchange;
        }

        void awaitOperation() throws Exception
        {
            protocol.awaitWorkersGone();
        }

        @Override
        public void close() throws Exception
        {
            protocol.releaseAll();
            post.join();
            awaitOperation();
        }
    }
}
