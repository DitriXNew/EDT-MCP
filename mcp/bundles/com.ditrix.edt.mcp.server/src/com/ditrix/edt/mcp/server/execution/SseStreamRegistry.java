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
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;

import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.McpSession;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.InitializeResult;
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

    private static final String TOOLS_CHANGED =
        JsonRpcResponse.notification(McpConstants.METHOD_TOOLS_LIST_CHANGED, null);

    private final Set<SseStream> streams = ConcurrentHashMap.newKeySet();

    /** Numbers the events sent on the GET streams. */
    private final AtomicLong events = new AtomicLong(0);

    /** Tells the event ids of this run from those of an earlier one, which a client may still present. */
    private final String run = UUID.randomUUID().toString().substring(0, 8);

    /** The number of the last announced change of every client's list; {@code 0} for none. */
    private final AtomicLong lastChangeForAll = new AtomicLong(0);

    /** The number of the last announced change of any list; {@code 0} for none. */
    private final AtomicLong lastChange = new AtomicLong(0);

    private SseStreamRegistry()
    {
        // Singleton
    }

    public static SseStreamRegistry getInstance()
    {
        return INSTANCE;
    }

    /**
     * Registers the output of a GET stream that opens; the transport calls {@link #unregister} when it closes. A
     * change of the client's tool list that it may have missed is told at once: every change says the same, so one
     * notification stands for all of them.
     *
     * @param out the SSE stream's output stream
     * @param client the client that opened it, or {@code null} when the request named no open session: whose stream
     *            it is cannot be told then, and it gets the changes of every client
     * @param lastEventId the {@code Last-Event-ID} the client sent, or {@code null}: only the id of the last change
     *            proves that the client missed none
     * @return the registered handle (used for heartbeat writes and unregister)
     * @throws IOException if the client has disconnected; the stream is not registered then
     */
    public SseStream register(OutputStream out, McpSession client, String lastEventId) throws IOException
    {
        return open(new SseStream(out, client, null, ToolCallResponder.Http.RECONNECT), null, lastEventId);
    }

    private SseStream open(SseStream stream, String greeting, String lastEventId) throws IOException
    {
        // Under the lock, so that a change announced meanwhile is written behind the greeting.
        synchronized (stream.lock)
        {
            // Registered first and the last change read after that, while notifyToolsListChanged records a change before
            // it goes through the streams: a change made right now is sent there or found here, never missed by both.
            streams.add(stream);
            try
            {
                if (greeting != null)
                {
                    stream.write(greeting);
                }
                long change = lastChangeOf(stream.client);
                String frame = change == 0 || eventId(change).equals(lastEventId) ? null
                    : toolsChangedFrame(stream, change);
                if (frame != null)
                {
                    stream.write(frame);
                }
            }
            catch (IOException | RuntimeException e)
            {
                unregister(stream);
                throw e;
            }
        }
        return stream;
    }

    private long lastChangeOf(McpSession client)
    {
        return client == null ? lastChange.get() : Math.max(lastChangeForAll.get(), client.toolsChange());
    }

    private String eventId(long number)
    {
        return run + '-' + number;
    }

    /** @return the notification as this stream takes it, or {@code null} when its client did not ask for it */
    private String toolsChangedFrame(SseStream stream, long change)
    {
        if (stream.subscription == null)
        {
            return ToolCallResponder.Http.sseEvent(eventId(change), TOOLS_CHANGED);
        }
        return stream.subscription.isEmpty() ? null : ToolCallResponder.Http.sseEvent(stream.subscription);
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

    /**
     * Registers the response stream of a {@code subscriptions/listen} request and acknowledges it. The revision of that
     * request has no event ids and no resumption, so whether the client missed a change cannot be told: once there was
     * one, a new subscription to it is told so right behind the acknowledgement.
     *
     * @param out the SSE stream's output stream
     * @param id the id of the request
     * @param tools whether it asks for {@code notifications/tools/list_changed}
     * @return the registered handle
     * @throws IOException if the client has disconnected; the stream is not registered then
     */
    public SseStream subscribe(OutputStream out, JsonElement id, boolean tools) throws IOException
    {
        JsonObject meta = new JsonObject();
        meta.add(McpRevision.NS + "subscriptionId", id);
        JsonObject completed = new JsonObject();
        completed.add(McpRevision.META, meta.deepCopy());
        McpRevision.complete(completed, "subscriptions/listen", GsonProvider.get().toJsonTree(InitializeResult.identity()));
        JsonObject params = new JsonObject();
        params.add(McpRevision.META, meta);
        String changed = JsonRpcResponse.notification(McpConstants.METHOD_TOOLS_LIST_CHANGED, params);
        var stream = new SseStream(out, McpSession.SHARED, tools ? changed : "",
            ToolCallResponder.Http.sseEvent(JsonRpcResponse.resultEnvelope(id, completed)));
        JsonObject accepted = new JsonObject();
        if (tools)
        {
            accepted.addProperty("toolsListChanged", true);
        }
        params.add("notifications", accepted);
        return open(stream, ToolCallResponder.Http.sseEvent(
            JsonRpcResponse.notification("notifications/subscriptions/acknowledged", params)), null);
    }

    /** Number of currently-open server-initiated SSE streams. */
    public int activeStreamCount()
    {
        return streams.size();
    }

    /**
     * Pushes a JSON-RPC message to every open GET stream as an {@code event: message}
     * frame. Streams that fail to accept the write (client gone) are dropped. Returns
     * how many streams received it.
     *
     * @param jsonRpcMessage the serialized JSON-RPC notification/request
     * @return the number of streams the message was written to
     */
    public int broadcast(String jsonRpcMessage)
    {
        if (jsonRpcMessage == null)
        {
            return 0;
        }
        String frame = ToolCallResponder.Http.sseEvent(eventId(events.incrementAndGet()), jsonRpcMessage);
        return send(stream -> stream.subscription == null ? frame : null);
    }

    /** Writes to every stream its frame; {@code null} from {@code frames} passes the stream over. */
    private int send(Function<SseStream, String> frames)
    {
        int delivered = 0;
        for (SseStream stream : streams)
        {
            String frame = frames.apply(stream);
            if (frame == null)
            {
                continue;
            }
            try
            {
                stream.write(frame);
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
     * Pushes {@code notifications/tools/list_changed} to the clients whose {@code tools/list} surface changed. A client
     * between two streams is told when it opens the next one ({@link #register}).
     *
     * @param changed the client whose list changed (it revealed a toolset), {@code null} for every client's
     * @return the number of SSE streams notified
     */
    public int notifyToolsListChanged(McpSession changed)
    {
        long change = events.incrementAndGet();
        // Recorded before it is sent: see open.
        if (changed == null)
        {
            lastChangeForAll.accumulateAndGet(change, Math::max);
        }
        else
        {
            changed.toolsChanged(change);
        }
        lastChange.accumulateAndGet(change, Math::max);
        ToolsChangedListeners.notifyChanged(changed);
        return send(stream -> changed == null || stream.client == null || stream.client == changed
            ? toolsChangedFrame(stream, change) : null);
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

        /** The notification of a {@code subscriptions/listen} stream, empty when not asked for; {@code null} for a GET. */
        private final String subscription;

        /** What {@link #end} writes. */
        private final String lastFrame;

        private SseStream(OutputStream out, McpSession client, String subscription, String lastFrame)
        {
            this.client = client;
            this.subscription = subscription;
            this.lastFrame = lastFrame;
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

        /**
         * Ends the stream in good order: its client is told what to do next, and the response is complete. A
         * notification written concurrently comes before that or fails, and then the next stream tells it.
         *
         * @throws IOException if the client has disconnected
         */
        public void end() throws IOException
        {
            synchronized (lock)
            {
                try (out)
                {
                    write(lastFrame);
                }
            }
        }
    }
}
