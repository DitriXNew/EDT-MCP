package com.ditrix.edt.mcp.server.transport;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import com.ditrix.edt.mcp.server.execution.ActiveToolCall;
import com.ditrix.edt.mcp.server.execution.ServerRuntime;
import com.ditrix.edt.mcp.server.execution.ToolCallResponder;
import com.ditrix.edt.mcp.server.host.DaemonThreads;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.InitializeResult;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.McpRevision;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.JsonRpcRequest;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;

/** Finish every selected response here, including admission, deadline and UI outcomes. */
final class StatelessResponse implements ToolCallResponder
{
    private final HttpExchange exchange;
    private final JsonRpcRequest request;

    StatelessResponse(HttpExchange exchange, JsonRpcRequest request)
    {
        this.exchange = exchange;
        this.request = request;
    }

    private boolean streaming;
    private boolean finished;

    // One writer per admitted deferred exchange. Never block the deadline timer on socket I/O.
    void watch(ActiveToolCall call, ServerRuntime server)
    {
        CountDownLatch selected = new CountDownLatch(1);
        call.whenSelected(selected::countDown);
        DaemonThreads.named("MCP-Response-Heartbeat").newThread(() -> heartbeat(selected, call, server)).start();
    }

    /** Runs on the heartbeat thread: beats until the call is selected, answered or finished. */
    private void heartbeat(CountDownLatch selected, ActiveToolCall call, ServerRuntime server)
    {
        try
        {
            while (!selected.await(500, TimeUnit.MILLISECONDS))
            {
                if (!beat(call))
                {
                    return;
                }
            }
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
        }
        catch (IOException e)
        {
            if (server.endCancelled(call))
            {
                Log.debug(McpConstants.POST_DISCONNECTED);
            }
        }
    }

    /** Writes one heartbeat, opening the stream first; false once the call is finished or answered. */
    private boolean beat(ActiveToolCall call) throws IOException
    {
        synchronized (this)
        {
            if (finished || call.hasResponded())
            {
                return false;
            }
            if (!streaming)
            {
                Http.openStream(exchange, true);
                streaming = true;
            }
            write(Http.HEARTBEAT);
            return true;
        }
    }

    private void write(String frame) throws IOException
    {
        var out = exchange.getResponseBody();
        out.write(frame.getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    @Override public synchronized void send(String response) throws IOException
    {
        var message = JsonParser.parseString(response).getAsJsonObject();
        int status = 200;
        if (message.has(McpKeys.RESULT))
        {
            McpRevision.complete(message.getAsJsonObject(McpKeys.RESULT), request.getMethod(),
                GsonProvider.get().toJsonTree(InitializeResult.identity()));
        }
        else if (message.getAsJsonObject(McpKeys.ERROR).get(McpKeys.CODE).getAsInt()
            == McpConstants.ERROR_METHOD_NOT_FOUND)
        {
            status = 404;
        }
        finished = true;
        if (streaming)
        {
            write(Http.sseEvent(message.toString()));
        }
        else
        {
            HttpRevision.send(exchange, status, message.toString());
        }
    }

    @Override public void close()
    {
        exchange.close();
    }
}
