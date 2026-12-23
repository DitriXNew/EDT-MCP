/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.transport;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import com.ditrix.edt.mcp.server.utils.ServerTiming;
import com.ditrix.edt.mcp.server.execution.ServerRuntime;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.execution.ToolCallResponder;
import com.ditrix.edt.mcp.server.execution.TrackedCalls;
import com.ditrix.edt.mcp.server.execution.ActiveToolCall;
import com.ditrix.edt.mcp.server.host.HeadlessLifetime;
import com.ditrix.edt.mcp.server.ipc.Handshake;
import com.ditrix.edt.mcp.server.ipc.StdioBootstrap;
import com.ditrix.edt.mcp.server.protocol.ClientCapabilities;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.McpSession;
import com.ditrix.edt.mcp.server.dispatch.McpRequestRouter;
import com.ditrix.edt.mcp.server.dispatch.McpProtocolHandler;
import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.InitializeResult;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.McpRevision;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.JsonRpcRequest;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.JsonRpcResponse;
import com.ditrix.edt.mcp.server.host.DaemonThreads;
import com.ditrix.edt.mcp.server.utils.CurrentSession;

/** One authenticated UDS peer with private capabilities, response waiters and notification sink. */
public final class IpcConnection implements AutoCloseable
{
    private final ServerRuntime server;
    private final HeadlessLifetime lifetime;
    private final McpProtocolHandler dispatcher;
    private final Consumer<String> sink;
    /** Closes the peer; used when a bounded send cannot make room. */
    private final Runnable detach;
    private final InterruptibleToolExecutor executor;
    /**
     * Delivers what is selected off a call's worker - a cancellation, a UI signal, a handoff that failed - and the
     * notice that the tool list changed, on a thread of this connection, in turn. Its calls take no place among the
     * server's deferred exchanges, so they must not take a thread of its pool either; and the notice is not written by
     * whoever announced the change ({@link ToolsChangedListeners}). So a client that cancels a stream of calls, or does
     * not read what is written to it, holds up this thread and its own reader, and no other connection.
     * <p>
     * Its queue takes every outcome handed to it, so none is dropped: each belongs to a call of this connection, which
     * has one outcome. So the queue holds at most one task for each call this connection started and has not delivered
     * yet, and one notice ({@link #toolsChanged}). The reader starts no call while {@link #UNDELIVERED_OUTCOMES}
     * outcomes wait ({@link #awaitDeliveryRoom});
     * that gate stands only before a {@code tools/call}. A cancellation passes it, but adds no task of its own: it
     * selects the one outcome of a call already started, which a UI signal or a handoff that failed would select
     * otherwise. The operations already started are bounded by nothing - an IPC call takes no lane. The stdio bridge
     * keeps no more than {@link StdioBootstrap#MAX_OUTSTANDING} requests outstanding, but a request it relayed a
     * cancellation for stops counting there while its operation runs on here: each call a client cancels once its
     * operation began leaves that operation running and frees a place for another call. A client other than the
     * bridge, which holds the connection's secret, is bounded only by the calls it sends. Only
     * {@link #deliverOutcome} and {@link #toolsChanged} hand tasks to it.
     */
    private final ExecutorService deliveries = DaemonThreads.pool(1, new LinkedBlockingQueue<>(),
        ServerTiming.IDLE_DELIVERY_THREAD_S, DaemonThreads.numbered("MCP-IPC-Delivery")); //$NON-NLS-1$
    /**
     * How many outcomes of this connection may wait for {@link #deliveries} before its reader holds the next tool
     * call: the most requests the stdio bridge keeps outstanding. A client that reads its answers takes them as they
     * are written; one that sends call after call without reading them holds up its own reading, as the bridge does.
     */
    public static final int UNDELIVERED_OUTCOMES = StdioBootstrap.MAX_OUTSTANDING;
    /** Whether a notice of {@link #toolsChanged} is handed to {@link #deliveries} and not yet being written. */
    private final AtomicBoolean toolsChangedWaiting = new AtomicBoolean();
    /** Guards {@link #undelivered}; the reader waits on it for room. */
    private final Object deliveryRoom = new Object();
    /** Outcomes handed to {@link #deliveries} whose delivery has not ended yet; guarded by {@link #deliveryRoom}. */
    private int undelivered;
    private final Boolean plainTextMode;
    private final ShutdownReceipts shutdown = new ShutdownReceipts();

    /**
     * The tool calls of this connection still in flight; guarded by itself. A call this connection ends because it
     * went away is told nothing - nobody is left to tell - so it is delivered here, which writes nothing.
     */
    private final TrackedCalls calls = new TrackedCalls(
        call -> ActiveToolCall.handOver(call.selectAbortedSilently(), call, ActiveToolCall::deliver));
    private volatile boolean closed;
    private ClientCapabilities capabilities = ClientCapabilities.ABSENT;
    private final Handshake handshake = new Handshake();
    /** This connection is the client's session. */
    private final McpSession session = new McpSession();

    public IpcConnection(ServerRuntime server, McpProtocolHandler dispatcher, Consumer<String> sink)
    { this(server, dispatcher, sink, null); }

    public IpcConnection(ServerRuntime server, McpProtocolHandler dispatcher, Consumer<String> sink, Boolean plainTextMode)
    { this(server, dispatcher, sink, plainTextMode, () -> { }); }

    /**
     * @param detach closes the peer, so a send that cannot make room releases the socket instead
     *            of waiting for a client that stopped reading
     */
    public IpcConnection(ServerRuntime server, McpProtocolHandler dispatcher, Consumer<String> sink,
        Boolean plainTextMode, Runnable detach)
    {
        this(server, dispatcher, sink, plainTextMode, detach, HeadlessLifetime.current());
    }

    IpcConnection(ServerRuntime server, McpProtocolHandler dispatcher, Consumer<String> sink,
        Boolean plainTextMode, Runnable detach, HeadlessLifetime lifetime)
    {
        this.server = server;
        this.lifetime = lifetime;
        this.dispatcher = dispatcher; this.sink = sink; this.detach = detach;
        this.executor = new InterruptibleToolExecutor(server, dispatcher, InterruptibleToolExecutor.DEFAULT_WORKER_THREADS,
            this::deliverOutcome);
        this.plainTextMode = plainTextMode;
    }

    public void accept(String frame) throws IOException
    {
        if (closed) { return; }
        long start = System.nanoTime();
        JsonRpcRequest request = JsonRpcRequest.readValid(frame);
        if (request == null) { send(JsonRpcRequest.refusal(frame)); return; }
        // In every state of the connection, a host shutdown with an id too: a notifications/ method with an id is a
        // request for a method that does not exist. From here a message without an id is a notification.
        String refused = request.answerBeforeDispatch();
        if (refused != null) { send(refused); return; }
        Handshake.Admission admission = handshake.admit(request);
        if (!admission.passes())
        {
            if (admission.answer() != null) { send(admission.answer()); }
            return;
        }
        // A stateless request belongs to no session, on this transport as on HTTP.
        try (var bound = CurrentSession.bind(request.stateless() ? McpSession.SHARED : session))
        {
            dispatch(frame, start, request);
        }
    }

    private void dispatch(String frame, long start, JsonRpcRequest request) throws IOException
    {
        if (request.isSessionHandshake())
        {
            capabilities = McpRequestRouter.parseClientCapabilities(request).withPlainTextMode(plainTextMode);
        }
        else if (McpConstants.METHOD_HOST_SHUTDOWN.equals(request.getMethod()))
        {
            shutdown.request(request);
            return;
        }
        // Only a notification cancels: one with an id was answered above as the unknown method it is.
        if (request.isNotification() && McpConstants.METHOD_CANCELLED.equals(request.getMethod()))
        {
            // This connection is the session: only its own calls can be cancelled.
            server.cancelToolCall(this, request.getCancelledRequestId());
            if (closed)
            {
                // close() may have swept the marks just before this one was stored; sweep again.
                server.forgetCancellations(this);
            }
            return;
        }
        ClientCapabilities effective = request.stateless()
            ? McpRequestRouter.parseClientCapabilities(request).withPlainTextMode(plainTextMode) : capabilities;
        if (McpConstants.METHOD_TOOLS_CALL.equals(request.getMethod()))
        {
            awaitDeliveryRoom();
            startToolCall(frame, request, start, effective);
            return;
        }
        // The dispatcher answers nothing but a notification with null.
        String response = dispatcher.processRequest(frame, request, start, effective);
        if (response != null) { respond(request, response); }
    }
    private void respond(JsonRpcRequest request, String response)
    {
        if (request.stateless())
        {
            var envelope = com.google.gson.JsonParser.parseString(response).getAsJsonObject();
            if (envelope.has(McpKeys.RESULT))
            {
                McpRevision.completeStdio(envelope.getAsJsonObject(McpKeys.RESULT), request.getMethod(),
                    GsonProvider.get().toJsonTree(InitializeResult.identity()));
                response = envelope.toString();
            }
        }
        send(response);
    }

    private void startToolCall(String frame, JsonRpcRequest request, long start, ClientCapabilities effective)
        throws IOException
    {
        // The call delivers itself when it ends; a write the socket refuses closes this connection.
        ToolCallResponder responder = new ToolCallResponder.Ipc(response -> {
            try { respond(request, response); }
            catch (RuntimeException e) { close(); throw e; }
        });
        // Admitted once for both owners: the worker can outlive the response waiter. A connection that is
        // closing refuses the call inside the start, and it never runs.
        executor.handOff(new InterruptibleToolExecutor.Start(responder, frame, request, start, effective,
            this, null, null, calls, 0, null, 0, () -> true), lifetime);
    }

    private void send(String response)
    { synchronized (sink) { if (!closed) { sink.accept(response); } } }

    /**
     * The delivery executor of this connection's calls ({@link ActiveToolCall#deliveredOn}): hands the delivery to
     * {@link #deliveries} and counts it among {@link #undelivered} until it has run. Throws only what
     * {@link #deliveries} throws - after {@link #close}, when nobody is left to tell.
     *
     * @param delivery the delivery of one outcome
     */
    void deliverOutcome(Runnable delivery)
    {
        synchronized (deliveryRoom) { undelivered++; }
        try
        {
            deliveries.execute(() -> {
                try { delivery.run(); }
                finally { delivered(); }
            });
        }
        catch (RuntimeException | Error e) // NOSONAR restore the delivery accounting, then rethrow the same failure
        {
            delivered();
            throw e;
        }
    }

    private void delivered()
    {
        synchronized (deliveryRoom) { undelivered--; deliveryRoom.notifyAll(); }
    }

    /**
     * Holds the reader while {@link #UNDELIVERED_OUTCOMES} outcomes wait to be written, until one is delivered or
     * the connection closes. The back-pressure of the outcomes this connection delivers off its reader.
     *
     * @throws InterruptedIOException when the reader is interrupted while it waits
     */
    private void awaitDeliveryRoom() throws InterruptedIOException
    {
        synchronized (deliveryRoom)
        {
            while (!closed && undelivered >= UNDELIVERED_OUTCOMES)
            {
                try { deliveryRoom.wait(); }
                catch (InterruptedException e)
                {
                    Thread.currentThread().interrupt();
                    throw new InterruptedIOException("Interrupted while outcomes of this connection wait to be written"); //$NON-NLS-1$
                }
            }
        }
    }

    private final class ShutdownReceipts
    {
        /** How long a client gets to take the shutdown receipt before its socket is closed. */
        private static final long RECEIPT_TIMEOUT_MILLIS = 5000;

        /** A shutdown notification frame; {@code params} is null for the plain accepted/refused ones. */
        private static String receipt(String method, Boolean success)
        {
            com.google.gson.JsonObject params = null;
            if (success != null) { params = new com.google.gson.JsonObject(); params.addProperty("success", success); }
            return JsonRpcResponse.notification(method, params);
        }
        void request(JsonRpcRequest request)
        {
            // The connection's handshake secret plus this gate are the whole authorization. The
            // answer is immediate: "accepted" means this host is going down and the caller must
            // wait for the exit, "refused" means it keeps running and must NOT be killed.
            // Stricter than isNotification() on purpose: an explicit "id": null does not start a shutdown, and the
            // receipt says so - the host keeps running.
            if (request.hasIdMember())
            {
                sendBounded(receipt(McpConstants.METHOD_HOST_SHUTDOWN_REFUSED, null));
                return;
            }
            // Answer before starting: the accepted receipt must reach the client before the
            // host begins closing, and the refused one tells it the process keeps running.
            boolean accepted = server.hostShutdownArmed();
            sendBounded(receipt(accepted ? McpConstants.METHOD_HOST_SHUTDOWN_ACCEPTED
                : McpConstants.METHOD_HOST_SHUTDOWN_REFUSED, null));
            server.requestHostShutdown(success -> sendBounded(receipt(
                McpConstants.METHOD_HOST_SHUTDOWN_COMPLETE, success)));
        }

        /**
         * Sends the shutdown receipt without letting a client that stopped reading hold the shutdown
         * open. The receipt is written off the shutdown thread and the wait is bounded; when the
         * socket cannot take it in time, the peer is closed so the write cannot block the close
         * sequence that follows.
         *
         * @param response the receipt frame
         */
        private void sendBounded(String response)
        {
            var writer = Executors.newSingleThreadExecutor(DaemonThreads.named("edt-mcp-shutdown-receipt"));
            try
            {
                writer.submit(() -> send(response)).get(RECEIPT_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
            }
            catch (TimeoutException e)
            {
                // Nobody is reading: drop the peer so the socket write cannot pin the shutdown.
                try { detach.run(); } catch (RuntimeException ignored) { /* the peer is going away anyway */ }
                Log.info("The client did not take the shutdown receipt within "
                    + RECEIPT_TIMEOUT_MILLIS + " ms; its connection was closed and the shutdown continues.");
            }
            catch (ExecutionException e)
            {
                Log.error("Cannot deliver the shutdown receipt", e.getCause());
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
            }
            finally { writer.shutdownNow(); }
        }
    }

    /**
     * Tells this client that the tool list changed, without waiting for it: the notice is written by
     * {@link #deliveries}, in turn with this connection's outcomes. A notice handed over and not yet being written
     * says what a later change would, so a change made meanwhile hands over none: no more than one waits. A write the
     * socket refuses closes this connection, as a call's answer does. Nothing is said before the handshake ends, nor of
     * a change of another client's list.
     *
     * @param changed the client whose list changed, {@code null} for every client's
     */
    public void toolsChanged(McpSession changed)
    {
        if (changed != null && changed != session) { return; }
        if (closed || !handshake.initialized() || !toolsChangedWaiting.compareAndSet(false, true)) { return; }
        try
        {
            deliveries.execute(() -> {
                toolsChangedWaiting.set(false);
                try { send(JsonRpcResponse.notification(McpConstants.METHOD_TOOLS_LIST_CHANGED, null)); }
                catch (RuntimeException e) { close(); }
            });
        }
        catch (RejectedExecutionException e)
        {
            // Closed meanwhile: nobody is left to tell.
            toolsChangedWaiting.set(false);
        }
    }

    @Override public void close()
    {
        // End this connection's calls without a response; their EDT operations keep running.
        closed = true;
        calls.close();
        // No frame of this connection can arrive any more, so its cancellation marks can name nothing.
        server.forgetCancellations(this);
        // What is queued still runs, and writes nothing to a closed connection; what comes later is ended unanswered.
        deliveries.shutdown();
        synchronized (deliveryRoom) { deliveryRoom.notifyAll(); }
    }
}
