/**
 * MCP Server for EDT - Proxy Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.proxy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Minimal MCP Streamable-HTTP client, mirroring what the e2e harness does over the wire:
 * {@code initialize} (capturing the {@code MCP-Session-Id} header) +
 * {@code notifications/initialized} (expects 202), then JSON-RPC requests whose SSE
 * responses ({@code data:} frames) are parsed back into JSON objects. The SSE framing
 * is ASSERTED, not tolerated — the proxy must answer exactly like the plugin.
 * <p>
 * The one MCP client of the proxy's tests, and the one place their messages are built: a test that needs the wire
 * itself - a request id written its own way, a cancellation, a call it does not wait for, {@code DELETE} - sends
 * through {@link #send}, {@link #sendAsync} and {@link #delete} with the request builders below, and one that
 * hands a message straight to the handler ({@code RecordingExchange}) takes it from the same builders.
 */
final class McpTestClient
{
    /** MCP protocol version this client speaks (echoed back by initialize). */
    static final String PROTOCOL_VERSION = "2025-11-25"; //$NON-NLS-1$

    /** The {@code Accept} of a client that takes its answer as plain JSON. */
    static final String ACCEPT_JSON = "application/json"; //$NON-NLS-1$

    /** The {@code Accept} of a client that takes it either way; the proxy then answers in SSE framing. */
    static final String ACCEPT_BOTH = "application/json, text/event-stream"; //$NON-NLS-1$

    private static final String SESSION_HEADER = "MCP-Session-Id"; //$NON-NLS-1$

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final URI mcpUri;
    private final String authToken;
    private String sessionId;
    private int nextRequestId = 1;

    /**
     * Creates a client for the proxy on the given port.
     *
     * @param proxyPort the proxy's bound port
     */
    McpTestClient(int proxyPort)
    {
        this(proxyPort, null);
    }

    McpTestClient(int proxyPort, String authToken)
    {
        mcpUri = URI.create("http://127.0.0.1:" + proxyPort + "/mcp"); //$NON-NLS-1$ //$NON-NLS-2$
        this.authToken = authToken;
    }

    /**
     * Performs the full MCP handshake: {@code initialize} (must be 200 SSE and issue a
     * session id) followed by {@code notifications/initialized} (must be 202).
     *
     * @return the parsed initialize JSON-RPC response
     */
    JsonObject handshake() throws IOException, InterruptedException
    {
        return handshake(new JsonObject());
    }

    /**
     * As {@link #handshake()}, but declaring the given client capabilities - the block a real
     * client uses to opt out of {@code structuredContent}.
     *
     * @param capabilities the {@code capabilities} object to send
     * @return the parsed initialize JSON-RPC response
     */
    JsonObject handshake(JsonObject capabilities) throws IOException, InterruptedException
    {
        HttpResponse<String> response = send(jsonRpcRequest("initialize", initializeParams(capabilities)).toString()); //$NON-NLS-1$
        assertEquals("initialize must succeed", 200, response.statusCode()); //$NON-NLS-1$
        sessionId = response.headers().firstValue(SESSION_HEADER).orElse(null);
        assertNotNull("initialize must issue an " + SESSION_HEADER + " header", sessionId); //$NON-NLS-1$ //$NON-NLS-2$
        JsonObject initResponse = parseSseData(response);

        JsonObject initialized = new JsonObject();
        initialized.addProperty("jsonrpc", "2.0"); //$NON-NLS-1$ //$NON-NLS-2$
        initialized.addProperty("method", "notifications/initialized"); //$NON-NLS-1$ //$NON-NLS-2$
        HttpResponse<String> ack = send(initialized.toString());
        assertEquals("notifications/initialized must return 202", 202, ack.statusCode()); //$NON-NLS-1$
        return initResponse;
    }

    /**
     * Sends one JSON-RPC request and returns the inner response parsed from the SSE
     * {@code data:} frame.
     *
     * @param method the JSON-RPC method
     * @param params the params object, may be {@code null}
     * @return the parsed JSON-RPC response
     */
    JsonObject request(String method, JsonObject params) throws IOException, InterruptedException
    {
        HttpResponse<String> response = send(jsonRpcRequest(method, params).toString());
        assertEquals("HTTP status for " + method, 200, response.statusCode()); //$NON-NLS-1$
        return parseSseData(response);
    }

    /**
     * Calls {@code tools/call} for the given tool.
     *
     * @param toolName the tool to call
     * @param arguments the tool arguments, {@code null} for none
     * @return the parsed JSON-RPC response
     */
    JsonObject callTool(String toolName, JsonObject arguments) throws IOException, InterruptedException
    {
        return request("tools/call", toolCallParams(toolName, arguments)); //$NON-NLS-1$
    }

    /**
     * Calls {@code tools/call} with a CALLER-CHOSEN {@code Accept} header (instead of this
     * client's default {@link #ACCEPT_BOTH}), returning the raw HTTP response so the
     * caller can assert on the framing (SSE vs plain JSON) rather than the parsed body.
     *
     * @param toolName the tool to call
     * @param arguments the tool arguments, {@code null} for none
     * @param acceptHeader the {@code Accept} header value to send
     * @return the raw HTTP response
     */
    HttpResponse<String> callToolRaw(String toolName, JsonObject arguments, String acceptHeader)
        throws IOException, InterruptedException
    {
        HttpResponse<String> response =
            send(jsonRpcRequest("tools/call", toolCallParams(toolName, arguments)).toString(), acceptHeader); //$NON-NLS-1$
        assertEquals("HTTP status for tools/call", 200, response.statusCode()); //$NON-NLS-1$
        return response;
    }

    private JsonObject jsonRpcRequest(String method, JsonObject params)
    {
        JsonObject request = new JsonObject();
        request.addProperty("jsonrpc", "2.0"); //$NON-NLS-1$ //$NON-NLS-2$
        request.addProperty("id", nextRequestId++); //$NON-NLS-1$
        request.addProperty("method", method); //$NON-NLS-1$
        if (params != null)
        {
            request.add("params", params); //$NON-NLS-1$
        }
        return request;
    }

    /**
     * @return the session {@code initialize} issued; {@code null} before the handshake
     */
    String sessionId()
    {
        return sessionId;
    }

    /**
     * The {@code params} of an {@code initialize} request.
     *
     * @param capabilities the client capabilities to declare
     * @return the params object
     */
    static JsonObject initializeParams(JsonObject capabilities)
    {
        JsonObject clientInfo = new JsonObject();
        clientInfo.addProperty("name", "edt-mcp-proxy-it"); //$NON-NLS-1$ //$NON-NLS-2$
        clientInfo.addProperty("version", "0.0.1"); //$NON-NLS-1$ //$NON-NLS-2$
        JsonObject params = new JsonObject();
        params.addProperty("protocolVersion", PROTOCOL_VERSION); //$NON-NLS-1$
        params.add("capabilities", capabilities); //$NON-NLS-1$
        params.add("clientInfo", clientInfo); //$NON-NLS-1$
        return params;
    }

    /**
     * A complete {@code initialize} message, for a test that delivers it itself.
     *
     * @param capabilities the client capabilities to declare
     * @return the JSON-RPC request
     */
    static String initializeRequest(JsonObject capabilities)
    {
        return requestMessage("0", "initialize", initializeParams(capabilities)); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * A {@code tools/call} whose id is written into the message exactly as given.
     *
     * @param idToken the id as JSON text: {@code 7}, {@code 1e2}, {@code "abc"} with its quotes
     * @param toolName the tool to call
     * @param arguments the tool arguments, {@code null} for none
     * @return the JSON-RPC request
     */
    static String toolCallRequest(String idToken, String toolName, JsonObject arguments)
    {
        return requestMessage(idToken, "tools/call", toolCallParams(toolName, arguments)); //$NON-NLS-1$
    }

    /**
     * A {@code notifications/cancelled} naming a request by its id, written exactly as given.
     *
     * @param idToken the id as JSON text, see {@link #toolCallRequest}
     * @return the JSON-RPC notification
     */
    static String cancellationRequest(String idToken)
    {
        return "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/cancelled\",\"params\":{\"requestId\":" + idToken //$NON-NLS-1$
            + ",\"reason\":\"test\"}}"; //$NON-NLS-1$
    }

    /**
     * As {@link #toolCallRequest(String, String, JsonObject)}, for a small integer id and a call scoped to a
     * project.
     */
    static String toolCallRequest(int id, String toolName, String projectName)
    {
        return toolCallRequest(Integer.toString(id), toolName, projectArgs(projectName));
    }

    /** As {@link #cancellationRequest(String)}, for a small integer id. */
    static String cancellationRequest(int id)
    {
        return cancellationRequest(Integer.toString(id));
    }

    /**
     * The arguments of a call scoped to a project.
     *
     * @param projectName the project
     * @return {@code {"projectName": projectName}}
     */
    static JsonObject projectArgs(String projectName)
    {
        JsonObject arguments = new JsonObject();
        arguments.addProperty("projectName", projectName); //$NON-NLS-1$
        return arguments;
    }

    /** @return the capabilities of a client that declares it cannot accept {@code structuredContent} */
    static JsonObject structuredContentOptOut()
    {
        JsonObject experimental = new JsonObject();
        experimental.addProperty("structuredContent", false); //$NON-NLS-1$
        JsonObject capabilities = new JsonObject();
        capabilities.add("experimental", experimental); //$NON-NLS-1$
        return capabilities;
    }

    private static JsonObject toolCallParams(String toolName, JsonObject arguments)
    {
        JsonObject params = new JsonObject();
        params.addProperty("name", toolName); //$NON-NLS-1$
        params.add("arguments", arguments == null ? new JsonObject() : arguments); //$NON-NLS-1$
        return params;
    }

    /**
     * A request with its id as raw JSON text, so a number keeps the spelling the test gave it.
     *
     * @param idToken the id as JSON text, see {@link #toolCallRequest}
     * @param method the JSON-RPC method
     * @param params the params object; {@code null} leaves the member out
     * @return the JSON-RPC request
     */
    static String requestMessage(String idToken, String method, JsonObject params)
    {
        return "{\"jsonrpc\":\"2.0\",\"id\":" + idToken + ",\"method\":\"" + method + "\"" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + (params == null ? "" : ",\"params\":" + params) + "}"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /**
     * Sends a message as it is, under this client's session, and returns the raw HTTP response.
     *
     * @param body the JSON-RPC message
     * @return the raw HTTP response
     */
    HttpResponse<String> send(String body) throws IOException, InterruptedException
    {
        return send(body, ACCEPT_BOTH);
    }

    /**
     * As {@link #send(String)}, with a caller-chosen {@code Accept} header.
     *
     * @param body the JSON-RPC message
     * @param acceptHeader the {@code Accept} header value to send
     * @return the raw HTTP response
     */
    HttpResponse<String> send(String body, String acceptHeader) throws IOException, InterruptedException
    {
        return http.send(httpRequest("POST", body, acceptHeader), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)); //$NON-NLS-1$
    }

    /**
     * As {@link #send(String)}, without waiting for the answer: a call the test goes on to cancel, or holds.
     *
     * @param body the JSON-RPC message
     * @return the raw HTTP response, when it arrives
     */
    CompletableFuture<HttpResponse<String>> sendAsync(String body)
    {
        return http.sendAsync(httpRequest("POST", body, ACCEPT_BOTH), //$NON-NLS-1$
            HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    /**
     * Closes this client's session with {@code DELETE /mcp}.
     *
     * @return the raw HTTP response
     */
    HttpResponse<String> delete() throws IOException, InterruptedException
    {
        return http.send(httpRequest("DELETE", null, ACCEPT_BOTH), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)); //$NON-NLS-1$
    }

    private HttpRequest httpRequest(String httpMethod, String body, String acceptHeader)
    {
        HttpRequest.Builder builder = HttpRequest.newBuilder(mcpUri)
            .timeout(Duration.ofSeconds(30))
            .header("Content-Type", "application/json") //$NON-NLS-1$ //$NON-NLS-2$
            .header("Accept", acceptHeader) //$NON-NLS-1$
            .header("MCP-Protocol-Version", PROTOCOL_VERSION); //$NON-NLS-1$
        if (sessionId != null)
        {
            builder.header(SESSION_HEADER, sessionId);
        }
        if (authToken != null)
        {
            builder.header("Authorization", "Bearer " + authToken);
        }
        return builder.method(httpMethod, body == null ? HttpRequest.BodyPublishers.noBody()
            : HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8)).build();
    }

    /**
     * Asserts the SSE framing ({@code Content-Type: text/event-stream}) and parses the
     * first {@code data:} frame into a JSON object.
     */
    private static JsonObject parseSseData(HttpResponse<String> response)
    {
        String contentType = response.headers().firstValue("Content-Type").orElse(""); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("expected an SSE response but Content-Type was '" + contentType + "'", //$NON-NLS-1$ //$NON-NLS-2$
            contentType.contains("text/event-stream")); //$NON-NLS-1$
        for (String line : response.body().split("\\r?\\n")) //$NON-NLS-1$
        {
            if (line.startsWith("data:")) //$NON-NLS-1$
            {
                JsonElement parsed = JsonParser.parseString(line.substring("data:".length()).trim()); //$NON-NLS-1$
                assertTrue("SSE data frame must be a JSON object: " + line, parsed.isJsonObject()); //$NON-NLS-1$
                return parsed.getAsJsonObject();
            }
        }
        throw new AssertionError("no 'data:' frame in SSE body: " + response.body()); //$NON-NLS-1$
    }
}
