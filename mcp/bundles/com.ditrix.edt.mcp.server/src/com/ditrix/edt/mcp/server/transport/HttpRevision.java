package com.ditrix.edt.mcp.server.transport;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.McpVersions;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.McpRevision;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.JsonRpcRequest;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.JsonRpcResponse;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;

/** Resolve the wire era before looking up a session or submitting work. */
final class HttpRevision
{
    private static final String METHOD = "Mcp-Method";
    private static final String NAME = "Mcp-Name";
    static final String MIRRORED_HEADERS = McpConstants.HEADER_PROTOCOL_VERSION + ", " + METHOD + ", " + NAME;
    private static final String SENTINEL = "=?base64?";
    private static final String MISMATCH =
        "Match MCP-Protocol-Version, Mcp-Method and any required Mcp-Name to the request body.";

    private HttpRevision() {}

    static boolean modernHeader(Headers headers)
    {
        var versions = headers.get(McpConstants.HEADER_PROTOCOL_VERSION);
        return versions != null && versions.contains(McpRevision.VERSION);
    }

    static boolean admit(HttpExchange exchange, JsonRpcRequest request) throws IOException
    {
        var headers = exchange.getRequestHeaders();
        var meta = McpRevision.metadata(request);
        String headerVersion = single(headers, McpConstants.HEADER_PROTOCOL_VERSION);
        // Legacy clients can send metadata. An explicit stateless version still needs a matching header.
        if (!McpVersions.stateless(headerVersion, modernHeader(headers),
            meta.containsKey(McpRevision.PROTOCOL) || meta.containsKey(McpRevision.CAPABILITIES),
            meta.get(McpRevision.PROTOCOL)))
        {
            // initialize negotiates the version in its body; after it, a header naming a version this
            // server never speaks is refused, as the transport spec asks, instead of being served.
            if (headerVersion == null || McpRevision.supported().contains(headerVersion)
                || McpConstants.METHOD_INITIALIZE.equals(request.getMethod()))
            {
                return true;
            }
            JsonObject data = new JsonObject();
            data.add("supported", GsonProvider.get().toJsonTree(McpRevision.supported())); //$NON-NLS-1$
            data.addProperty("requested", headerVersion); //$NON-NLS-1$
            return reject(exchange, JsonRpcResponse.errorEnvelope(request.idToken(), McpConstants.ERROR_INVALID_REQUEST,
                "Unsupported MCP-Protocol-Version. Retry with a supported version.", data)); //$NON-NLS-1$
        }
        String error = McpRevision.admit(request, version -> version.equals(headerVersion)
            && request.getMethod().equals(single(headers, METHOD)) && matchesName(headers, request), MISMATCH);
        return error == null || reject(exchange, error);
    }

    private static boolean reject(HttpExchange exchange, String error) throws IOException
    {
        send(exchange, 400, error);
        return false;
    }

    static void send(HttpExchange exchange, int status, String message) throws IOException
    {
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        HttpTransport.sendResponse(exchange, status, message);
    }

    private static boolean matchesName(Headers headers, JsonRpcRequest request)
    {
        String field = switch (request.getMethod())
        {
            case McpConstants.METHOD_TOOLS_CALL, "prompts/get" -> "name";
            case McpConstants.METHOD_RESOURCES_READ -> "uri";
            default -> null;
        };
        if (field == null)
        {
            return !headers.containsKey(NAME) || "skills/get".equals(request.getMethod())
                && matchesName(headers, request, "uri");
        }
        return matchesName(headers, request, field);
    }

    private static boolean matchesName(Headers headers, JsonRpcRequest request, String field)
    {
        String header = single(headers, NAME);
        if (header == null || !(request.getParams().get(field) instanceof String name))
        {
            return false;
        }
        if (!header.startsWith(SENTINEL) || !header.endsWith("?="))
        {
            return name.equals(header);
        }
        if (header.length() < SENTINEL.length() + 2)
        {
            return false;
        }
        try
        {
            byte[] raw = Base64.getDecoder().decode(header.substring(SENTINEL.length(), header.length() - 2));
            return name.equals(StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(raw)).toString());
        }
        catch (IllegalArgumentException | CharacterCodingException e)
        {
            return false;
        }
    }

    private static String single(Headers headers, String name)
    {
        var values = headers.get(name);
        if (values == null || values.size() != 1)
        {
            return null;
        }
        String value = values.get(0);
        return value != null && !value.isBlank() && value.equals(value.strip())
            && value.chars().allMatch(c -> c == '\t' || c >= 32 && c <= 126) ? value : null;
    }
}
