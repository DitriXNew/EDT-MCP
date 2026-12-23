/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.execution;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.McpSession;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.McpRevision;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.JsonRpcResponse;

/**
 * Registry of the open server-initiated SSE streams (the standalone {@code GET}
 * {@code text/event-stream} connections per the MCP Streamable HTTP transport),
 * the server uses to push a JSON-RPC message to one client or to all of them.
 * <p>
 * This is how the server delivers notifications it originates — currently
 * {@code notifications/tools/list_changed}, from the two things that change the
 * {@code tools/list} surface: {@code enable_toolset} revealing a toolset to its caller under
 * progressive disclosure, and the Tools preference tab enabling/disabling tools for everybody. A
 * client only receives it if it keeps a GET SSE stream open; clients that don't fall
 * back to re-requesting {@code tools/list} (the pull path that {@code enable_toolset}
 * points them to).
 * <p>
 * Thread-safe: streams are added/removed from a concurrent set, and each stream's
 * writes (heartbeat from its own SSE thread, broadcasts from a request thread or the
 * preferences' own sender thread) are serialized by the per-stream lock in
 * {@link SseStream}.
 */
public final class SseStreamRegistry // NOSONAR intentional singleton (Eclipse service / getInstance); a single instance is by design
{
    private static final SseStreamRegistry INSTANCE = new SseStreamRegistry();

    private final Set<SseStream> streams = ConcurrentHashMap.newKeySet();
    private final AtomicLong eventId = new AtomicLong(0);

    private SseStreamRegistry()
    {
        // Singleton
    }

    public static SseStreamRegistry getInstance()
    {
        return INSTANCE;
    }

    /**
     * Registers an open SSE stream's output. The transport calls this when a GET SSE
     * stream opens and {@link #unregister} when it closes.
     *
     * @param out the SSE stream's output stream
     * @param client the client that opened it, or {@code null} when the request named no open session: whose stream
     *            it is cannot be told then, and it gets the changes of every client
     * @return the registered handle (used for heartbeat writes and unregister)
     */
    public SseStream register(OutputStream out, McpSession client)
    {
        SseStream stream = new SseStream(out, client, null);
        streams.add(stream);
        return stream;
    }

    /**
     * Removes a stream from the registry (on disconnect / close).
     *
     * @param stream the handle returned by {@link #register}
     */
    public void unregister(SseStream stream)
    {
        if (stream != null)
        {
            streams.remove(stream);
        }
    }

    public SseStream subscribe(OutputStream out, JsonElement id, boolean tools) throws IOException
    {
        JsonObject meta = new JsonObject();
        meta.add(McpRevision.NS + "subscriptionId", id);
        JsonObject params = new JsonObject();
        params.add(McpRevision.META, meta);
        String changed = JsonRpcResponse.notification(McpConstants.METHOD_TOOLS_LIST_CHANGED, params);
        var stream = new SseStream(out, McpSession.SHARED, tools ? changed : "");
        JsonObject accepted = new JsonObject();
        if (tools)
        {
            accepted.addProperty("toolsListChanged", true);
        }
        params.add("notifications", accepted);
        synchronized (stream.lock)
        {
            streams.add(stream);
            try
            {
                stream.write(ToolCallResponder.Http.sseEvent(
                    JsonRpcResponse.notification("notifications/subscriptions/acknowledged", params)));
            }
            catch (IOException | RuntimeException e)
            {
                unregister(stream);
                throw e;
            }
        }
        return stream;
    }

    /** Number of currently-open server-initiated SSE streams. */
    public int activeStreamCount()
    {
        return streams.size();
    }

    /**
     * Pushes a JSON-RPC message to every open SSE stream as an {@code event: message}
     * frame. Streams that fail to accept the write (client gone) are dropped. Returns
     * how many streams received it.
     *
     * @param jsonRpcMessage the serialized JSON-RPC notification/request
     * @return the number of streams the message was written to
     */
    public int broadcast(String jsonRpcMessage)
    {
        return broadcast(jsonRpcMessage, false, null);
    }

    private int broadcast(String jsonRpcMessage, boolean toolsChanged, McpSession concerned)
    {
        if (jsonRpcMessage == null || streams.isEmpty())
        {
            return 0;
        }
        String frame = null;
        int delivered = 0;
        for (SseStream stream : streams)
        {
            if (concerned != null && stream.client != null && stream.client != concerned)
            {
                continue;
            }
            try
            {
                if (stream.subscription != null)
                {
                    if (!toolsChanged || stream.subscription.isEmpty())
                    {
                        continue;
                    }
                    stream.write(ToolCallResponder.Http.sseEvent(stream.subscription));
                }
                else
                {
                    if (frame == null)
                    {
                        frame = ToolCallResponder.Http.sseEvent(eventId.incrementAndGet(), jsonRpcMessage);
                    }
                    stream.write(frame);
                }
                delivered++;
            }
            catch (IOException e)
            {
                // Client disconnected mid-write: drop the stream (its own heartbeat
                // loop will also break and unregister, which is idempotent).
                streams.remove(stream);
            }
        }
        return delivered;
    }

    /**
     * Pushes {@code notifications/tools/list_changed} to the clients whose {@code tools/list} surface changed.
     *
     * @param changed the client whose list changed (it revealed a toolset), {@code null} for every client's
     * @return the number of SSE streams notified
     */
    public int notifyToolsListChanged(McpSession changed)
    {
        ToolsChangedListeners.notifyChanged(changed);
        return broadcast(JsonRpcResponse.notification(McpConstants.METHOD_TOOLS_LIST_CHANGED, null), true, changed);
    }

    /**
     * One open SSE stream. Writes (heartbeat + broadcast) are serialized by the
     * per-instance lock so frames never interleave.
     */
    public static final class SseStream
    {
        private final OutputStream out;
        private final Object lock = new Object();

        /** Whose stream it is; {@code null} when that cannot be told. */
        private final McpSession client;

        private final String subscription;

        private SseStream(OutputStream out, McpSession client, String subscription)
        {
            this.client = client;
            this.subscription = subscription;
            this.out = out;
        }

        /**
         * Writes a raw SSE chunk (an {@code event:} frame or a {@code :} heartbeat
         * comment) and flushes. Serialized against concurrent writers.
         *
         * @param chunk the SSE text to write
         * @throws IOException if the client has disconnected
         */
        public void write(String chunk) throws IOException
        {
            byte[] bytes = chunk.getBytes(StandardCharsets.UTF_8);
            synchronized (lock)
            {
                out.write(bytes);
                out.flush();
            }
        }
    }
}
