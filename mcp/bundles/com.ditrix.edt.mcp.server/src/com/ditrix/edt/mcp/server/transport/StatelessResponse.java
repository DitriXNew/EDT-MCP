package com.ditrix.edt.mcp.server.transport;

import java.io.IOException;

import com.ditrix.edt.mcp.server.execution.ToolCallResponder;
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

    @Override public void send(String response) throws IOException
    {
        var message = JsonParser.parseString(response).getAsJsonObject();
        int status = 200;
        if (message.has(McpKeys.RESULT))
        {
            McpRevision.complete(message.getAsJsonObject(McpKeys.RESULT), request.getMethod());
        }
        else if (message.getAsJsonObject(McpKeys.ERROR).get(McpKeys.CODE).getAsInt()
            == McpConstants.ERROR_METHOD_NOT_FOUND)
        {
            status = 404;
        }
        HttpRevision.send(exchange, status, message.toString());
    }

    @Override public void close()
    {
        exchange.close();
    }
}
