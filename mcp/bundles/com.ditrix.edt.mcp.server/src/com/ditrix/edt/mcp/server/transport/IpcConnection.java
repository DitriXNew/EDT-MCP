/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.transport;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import com.ditrix.edt.mcp.server.Activator;
import com.ditrix.edt.mcp.server.ActiveToolCall;
import com.ditrix.edt.mcp.server.HeadlessLifetime;
import com.ditrix.edt.mcp.server.McpServer;
import com.ditrix.edt.mcp.server.protocol.ClientCapabilities;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.McpProtocolHandler;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.JsonRpcRequest;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.JsonRpcResponse;
import com.ditrix.edt.mcp.server.utils.DaemonThreads;
import com.ditrix.edt.mcp.server.utils.Log;
import com.google.gson.JsonParser;
import com.google.gson.JsonNull;
import com.google.gson.JsonElement;

/** One authenticated UDS peer with private capabilities, response waiters and notification sink. */
public final class IpcConnection implements AutoCloseable
{
    private final McpServer server;
    private final HeadlessLifetime lifetime;
    private final McpProtocolHandler dispatcher;
    private final Consumer<String> sink;
    /** Closes the peer; used when a bounded send cannot make room. */
    private final Runnable detach;
    private final InterruptibleToolExecutor executor;
    private final Boolean plainTextMode;
    /** How long a client gets to take the shutdown receipt before its socket is closed. */
    private static final long RECEIPT_TIMEOUT_MILLIS = 5000;

    /** A shutdown notification frame; {@code params} is null for the plain accepted/refused ones. */
    private static String receipt(String method, Boolean success)
    {
        com.google.gson.JsonObject params = null;
        if (success != null) { params = new com.google.gson.JsonObject(); params.addProperty("success", success); }
        return JsonRpcResponse.notification(method, params);
    }
    /** The tool calls of this connection still in flight; guarded by itself. */
    private final TrackedCalls calls = new TrackedCalls();
    private volatile boolean closed;
    private ClientCapabilities capabilities = ClientCapabilities.ABSENT;
    private volatile boolean initialized;
    private boolean initializeReceived;

    public IpcConnection(McpServer server, McpProtocolHandler dispatcher, Consumer<String> sink)
    { this(server, dispatcher, sink, null); }

    public IpcConnection(McpServer server, McpProtocolHandler dispatcher, Consumer<String> sink, Boolean plainTextMode)
    { this(server, dispatcher, sink, plainTextMode, () -> { }); }

    /**
     * @param detach closes the peer, so a send that cannot make room releases the socket instead
     *            of waiting for a client that stopped reading
     */
    public IpcConnection(McpServer server, McpProtocolHandler dispatcher, Consumer<String> sink,
        Boolean plainTextMode, Runnable detach)
    {
        this(server, dispatcher, sink, plainTextMode, detach, currentLifetime());
    }

    IpcConnection(McpServer server, McpProtocolHandler dispatcher, Consumer<String> sink,
        Boolean plainTextMode, Runnable detach, HeadlessLifetime lifetime)
    {
        this.server = server;
        this.lifetime = lifetime;
        this.dispatcher = dispatcher; this.sink = sink; this.detach = detach;
        this.executor = new InterruptibleToolExecutor(server, dispatcher);
        this.plainTextMode = plainTextMode;
    }

    public void accept(String frame) throws IOException
    {
        if (closed) { return; }
        long start = System.nanoTime();
        JsonRpcRequest request;
        try { request = JsonRpcRequest.fromJson(frame); }
        catch (RuntimeException e)
        { send(JsonRpcResponse.errorEnvelope(null, McpConstants.ERROR_PARSE, McpConstants.REFUSAL_INVALID_JSON)); return; }
        if (request == null || !request.isValid())
        { send(JsonRpcResponse.errorEnvelope(null, McpConstants.ERROR_INVALID_REQUEST, McpConstants.REFUSAL_INVALID_REQUEST)); return; }
        var id = request.idToken();
        if (McpConstants.METHOD_INITIALIZE.equals(request.getMethod()))
        {
            if (initializeReceived)
            { send(JsonRpcResponse.errorEnvelope(id, McpConstants.ERROR_INVALID_REQUEST, McpConstants.REFUSAL_ALREADY_INITIALIZED)); return; }
            capabilities = McpProtocolHandler.parseClientCapabilities(request).withPlainTextMode(plainTextMode);
            initializeReceived = true;
        }
        else if (McpConstants.METHOD_INITIALIZED.equals(request.getMethod()))
        { initialized = initializeReceived; return; }
        else if (!initialized && !McpConstants.METHOD_PING.equals(request.getMethod()))
        {
            if (!id.isJsonNull()) { send(JsonRpcResponse.errorEnvelope(id, McpConstants.ERROR_INVALID_REQUEST, McpConstants.REFUSAL_NOT_INITIALIZED)); }
            return;
        }
        else if (McpConstants.METHOD_HOST_SHUTDOWN.equals(request.getMethod()))
        {
            // The connection's handshake secret plus this gate are the whole authorization. The
            // answer is immediate: "accepted" means this host is going down and the caller must
            // wait for the exit, "refused" means it keeps running and must NOT be killed.
            // Stricter than isNotification() on purpose: an explicit "id": null does not start a shutdown either.
            if (!request.hasIdMember()) {
                // Answer before starting: the accepted receipt must reach the client before the
                // host begins closing, and the refused one tells it the process keeps running.
                boolean accepted = server.hostShutdownArmed();
                sendBounded(receipt(accepted ? McpConstants.METHOD_HOST_SHUTDOWN_ACCEPTED
                    : McpConstants.METHOD_HOST_SHUTDOWN_REFUSED, null));
                server.requestHostShutdown(success -> sendBounded(receipt(
                    McpConstants.METHOD_HOST_SHUTDOWN_COMPLETE, success)));
            }
            else
            {
                // A request with an id expects a response, and an unanswered id leaves the
                // client waiting forever. Answer it, without starting anything.
                send(JsonRpcResponse.errorEnvelope(id, McpConstants.ERROR_INVALID_REQUEST,
                    McpConstants.METHOD_HOST_SHUTDOWN + " is a notification; send it without an id."));
            }
            return;
        }
        // Only a notification cancels: with an id it is a request, cancels nothing and is answered below.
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
        if (McpConstants.METHOD_TOOLS_CALL.equals(request.getMethod()))
        { startToolCall(frame, request, start, id); return; }
        String response = dispatcher.processRequest(frame, request, start, capabilities);
        if (response != null && !id.isJsonNull()) { send(response); }
    }
    private void startToolCall(String frame, JsonRpcRequest request, long start, JsonElement id)
    {
        // Admit once for both owners: the worker can outlive the response waiter.
        var admission = lifetime == null ? null : lifetime.toolRequest();
        if (lifetime != null && admission == null)
        {
            if (!id.isJsonNull()) { send(dispatcher.shuttingDownResponse(id, request.getToolName(), capabilities)); }
            return;
        }
        var execution = admission == null ? null : admission.execution();
        var delivery = admission == null ? null : admission.delivery();
        // The call delivers itself when it ends; a write the socket refuses closes this connection.
        ToolCallResponder responder = new ToolCallResponder.Ipc(response -> {
            if (id.isJsonNull()) { return; }
            try { send(response); }
            catch (RuntimeException e) { close(); throw e; }
        });
        try
        {
            // A connection that is closing refuses the call inside start(), and it never runs.
            executor.start(new InterruptibleToolExecutor.Start(responder, frame, request, start, capabilities,
                this, execution, delivery, null, calls, 0, null, 0));
        }
        catch (RuntimeException | Error e)
        {
            // start() throws only before it published the call: nothing ran, and the leases are still ours.
            Log.quietly("Cannot start the IPC tool call", e);
            if (admission != null)
            {
                execution.close();
                delivery.close();
            }
            if (!id.isJsonNull())
            {
                send(JsonRpcResponse.errorEnvelope(id, McpConstants.ERROR_INTERNAL, InterruptibleToolExecutor.NOT_RUN));
            }
            if (e instanceof VirtualMachineError fatal)
            {
                throw fatal;
            }
        }
    }

    private static HeadlessLifetime currentLifetime()
    {
        var activator = Activator.getDefault();
        return activator == null ? null : activator.getHeadlessLifetime();
    }

    private void send(String response)
    { synchronized (sink) { if (!closed) { sink.accept(response); } } }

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
            Activator.logInfo("The client did not take the shutdown receipt within "
                + RECEIPT_TIMEOUT_MILLIS + " ms; its connection was closed and the shutdown continues.");
        }
        catch (ExecutionException e)
        {
            Activator.logError("Cannot deliver the shutdown receipt", e.getCause());
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
        }
        finally { writer.shutdownNow(); }
    }

    public void toolsChanged()
    {
        if (initialized) { send(JsonRpcResponse.notification(McpConstants.METHOD_TOOLS_LIST_CHANGED, null)); }
    }

    @Override public void close()
    {
        // End this connection's calls without a response; their EDT operations keep running.
        closed = true;
        List<ActiveToolCall> open = calls.close();
        for (ActiveToolCall call : open)
        {
            // Nothing is written for an aborted call on this transport, so it is delivered here.
            ActiveToolCall.handOver(call.select(ActiveToolCall.Outcome.ABORTED, null), call, ActiveToolCall::deliver);
        }
        // No frame of this connection can arrive any more, so its cancellation marks can name nothing.
        server.forgetCancellations(this);
    }
}
