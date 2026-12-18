/**
 * MCP Server for EDT - Proxy Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.proxy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

import com.google.gson.JsonArray;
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
    static final String ACCEPT_BOTH = Backend.ACCEPT_JSON_AND_SSE;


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
        this(proxyPort, authToken, DeliveryMode.STRUCTURED.path());
    }

    /**
     * Creates a client for one path of the proxy - {@code /mcp/plaintext}, or any other.
     *
     * @param proxyPort the proxy's bound port
     * @param authToken the bearer token, or {@code null}
     * @param path the path its requests go to
     */
    McpTestClient(int proxyPort, String authToken, String path)
    {
        mcpUri = URI.create("http://127.0.0.1:" + proxyPort + path); //$NON-NLS-1$
        this.authToken = authToken;
    }

    /** @return the session the handshake issued, or the one {@link #useSession} set */
    String sessionId()
    {
        return sessionId;
    }

    /**
     * Presents another session from now on: one issued on another path, to see how this path takes it.
     *
     * @param session the {@code Mcp-Session-Id} to send
     */
    void useSession(String session)
    {
        sessionId = session;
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
        HttpResponse<String> response =
            send(jsonRpcRequest(McpWire.METHOD_INITIALIZE, initializeParams(capabilities)));
        assertEquals("initialize must succeed", 200, response.statusCode()); //$NON-NLS-1$
        sessionId = response.headers().firstValue(McpWire.HEADER_SESSION_ID).orElse(null);
        assertNotNull("initialize must issue an " + McpWire.HEADER_SESSION_ID + " header", sessionId); //$NON-NLS-1$ //$NON-NLS-2$
        JsonObject initResponse = parseSseData(response);

        HttpResponse<String> ack = send(McpRequests.initializedNotification().toString());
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
        HttpResponse<String> response = send(jsonRpcRequest(method, params));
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
        return request(McpWire.METHOD_TOOLS_CALL, McpRequests.toolCallParams(toolName, arguments));
    }

    /**
     * Calls {@code tools/list}.
     *
     * @return the parsed JSON-RPC response
     */
    JsonObject listTools() throws IOException, InterruptedException
    {
        return request(McpWire.METHOD_TOOLS_LIST, new JsonObject());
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
        HttpResponse<String> response = send(
            jsonRpcRequest(McpWire.METHOD_TOOLS_CALL, McpRequests.toolCallParams(toolName, arguments)), acceptHeader);
        assertEquals("HTTP status for tools/call", 200, response.statusCode()); //$NON-NLS-1$
        return response;
    }

    /** A request with this client's next id. */
    private String jsonRpcRequest(String method, JsonObject params)
    {
        return requestMessage(Integer.toString(nextRequestId++), method, params);
    }

    /**
     * The {@code params} of an {@code initialize} request.
     *
     * @param capabilities the client capabilities to declare
     * @return the params object
     */
    static JsonObject initializeParams(JsonObject capabilities)
    {
        JsonObject params = McpRequests.initializeParams("edt-mcp-proxy-it"); //$NON-NLS-1$
        params.add(McpWire.KEY_CAPABILITIES, capabilities);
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
        return requestMessage("0", McpWire.METHOD_INITIALIZE, initializeParams(capabilities)); //$NON-NLS-1$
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
        return toolCall(idToken, toolName, arguments).toString();
    }

    /**
     * As {@link #toolCallRequest(String, String, JsonObject)}, as the parsed message a router is handed.
     *
     * @return the JSON-RPC request
     */
    static JsonObject toolCall(String idToken, String toolName, JsonObject arguments)
    {
        return buildRequest(idToken, McpWire.METHOD_TOOLS_CALL, McpRequests.toolCallParams(toolName, arguments));
    }

    /**
     * A {@code tools/list} request.
     *
     * @param idToken the id as JSON text, see {@link #toolCallRequest}
     * @return the JSON-RPC request
     */
    static String toolsListRequest(String idToken)
    {
        return requestMessage(idToken, McpWire.METHOD_TOOLS_LIST, null);
    }

    /**
     * A {@code notifications/cancelled} naming a request by its id, written exactly as given.
     *
     * @param idToken the id as JSON text, see {@link #toolCallRequest}
     * @return the JSON-RPC notification
     */
    static String cancellationRequest(String idToken)
    {
        return cancellation(idToken).toString();
    }

    /**
     * As {@link #cancellationRequest(String)}, as an object a test may add members to.
     *
     * @return the JSON-RPC notification
     */
    static JsonObject cancellation(String idToken)
    {
        JsonObject params = new JsonObject();
        params.add(McpWire.KEY_REQUEST_ID, JsonParser.parseString(idToken));
        params.addProperty("reason", "test"); //$NON-NLS-1$ //$NON-NLS-2$
        return JsonRpc.notification(McpWire.METHOD_CANCELLED, params);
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

    /**
     * A request with its id as raw JSON text, so a number keeps the spelling the test gave it.
     *
     * @param idToken the id as JSON text, see {@link #toolCallRequest}
     * @param method the JSON-RPC method
     * @param params the params object; {@code null} for none
     * @return the JSON-RPC request
     */
    static String requestMessage(String idToken, String method, JsonObject params)
    {
        return buildRequest(idToken, method, params).toString();
    }

    /**
     * Builds a request through the proxy's own envelope builder. Only an id a request can carry is taken - a string,
     * a number or {@code null}: a message malformed on purpose is written out literally by its test.
     */
    private static JsonObject buildRequest(String idToken, String method, JsonObject params)
    {
        JsonElement id = JsonParser.parseString(idToken);
        Object answerable = JsonRpc.answerableId(id);
        if (answerable == null && !id.isJsonNull())
        {
            throw new IllegalArgumentException("not an id a request carries: " + idToken); //$NON-NLS-1$
        }
        return JsonRpc.request(answerable, method, params == null ? new JsonObject() : params);
    }

    /**
     * Asserts an answer says the call never left the proxy: nothing ran, so repeating it is safe.
     *
     * @param answer the answer, or its text
     */
    static void assertNothingRan(String answer)
    {
        assertTrue("it says nothing ran: " + answer, answer.contains(McpWire.NOTHING_RAN)); //$NON-NLS-1$
        assertFalse(answer, answer.contains(McpWire.OUTCOME_UNKNOWN));
    }

    /**
     * As {@link #assertNothingRan(String)}, and whether it also says repeating the same call is safe: only where
     * repeating it can meet another answer.
     *
     * @param answer the answer, or its text
     * @param retrySafe whether it says so
     */
    static void assertNothingRan(String answer, boolean retrySafe)
    {
        assertNothingRan(answer);
        assertEquals("it says whether repeating it is safe: " + answer, retrySafe, //$NON-NLS-1$
            answer.contains(McpWire.NOTHING_RAN_RETRY_IS_SAFE));
    }

    /**
     * As {@link #assertNothingRan(String, boolean)}, for a request the proxy itself kept from its EDTs: the one form
     * of such an answer ({@link McpWire#notSent}) says so in the words every one of them uses.
     *
     * @param answer the answer, or its text
     * @param retrySafe whether it says repeating the same call is safe
     */
    static void assertNotSent(String answer, boolean retrySafe)
    {
        assertTrue("it says the proxy did not send it: " + answer, answer.contains(McpWire.NOT_SENT)); //$NON-NLS-1$
        assertNothingRan(answer, retrySafe);
    }

    /**
     * As {@link #assertNotSent}, for a request other than a {@code tools/call}: it says that nothing ran, and nothing
     * of a call the proxy did not send or of a tool that writes ({@link McpWire#notSent(String, boolean, boolean)}).
     *
     * @param answer the answer, or its text
     */
    static void assertNothingRanForNoToolCall(String answer)
    {
        assertNothingRan(answer);
        assertFalse("nothing of a tool call, which it is not: " + answer, //$NON-NLS-1$
            answer.contains(McpWire.NOT_SENT) || answer.contains(McpWire.NOTHING_RAN_RETRY_IS_SAFE));
    }

    /**
     * Asserts the one form a refused {@code tools/call} takes - a tool result, {@code isError} - and returns its text.
     *
     * @param body the answer, bare or in SSE framing
     * @return the text of its content
     */
    static String toolErrorText(String body)
    {
        assertTrue("a tool error result: " + body, isToolError(body)); //$NON-NLS-1$
        return errorText(Json.parseObject(Backend.stripSseFraming(body)));
    }

    /**
     * Asserts an answer says the call was sent and its outcome is unknown, and where to look - which never invites a
     * retry: the call may have run. The rule for that is the plugin's: {@link AgentTextWordings#invitesARetry}. The
     * proxy builds every such text in one place ({@code McpProxyHandler.outcomeUnknownMessage}).
     *
     * @param answer the answer, or its text
     */
    static void assertOutcomeUnknown(String answer)
    {
        assertTrue("it says the outcome is unknown, and where to look: " + answer, //$NON-NLS-1$
            answer.contains(McpWire.OUTCOME_UNKNOWN_SEE_HISTORY));
        assertFalse("it does not invite a retry: " + answer, AgentTextWordings.invitesARetry(answer)); //$NON-NLS-1$
    }

    /**
     * As {@link #assertOutcomeUnknown}, for a request other than a {@code tools/call}: it says the request was sent
     * and its outcome is unknown, and nothing of a tool that writes or of the history of calls - it runs no tool
     * ({@link McpWire#outcomeUnknown}).
     *
     * @param answer the answer, or its text
     */
    static void assertOutcomeUnknownForNoToolCall(String answer)
    {
        assertTrue("it says the outcome is unknown: " + answer, answer.contains(McpWire.OUTCOME_UNKNOWN_NO_TOOL)); //$NON-NLS-1$
        assertFalse("nothing of a tool, which it does not run: " + answer, //$NON-NLS-1$
            answer.contains(McpWire.OUTCOME_UNKNOWN) || answer.contains(McpWire.TOOL_GET_MCP_HISTORY));
        assertFalse("it does not invite a retry: " + answer, AgentTextWordings.invitesARetry(answer)); //$NON-NLS-1$
    }

    /**
     * Asserts a JSON-RPC error answer, as a whole: its code, its message and the id it carries.
     *
     * @param code the error code
     * @param message the error message
     * @param idToken the id the answer carries, as JSON text: the request's, or {@code null}
     * @param body the answer, bare or in SSE framing
     */
    static void assertError(int code, String message, String idToken, String body)
    {
        JsonObject answer = Json.parseObject(Backend.stripSseFraming(body));
        assertNotNull("a JSON-RPC message: " + body, answer); //$NON-NLS-1$
        JsonObject error = answer.getAsJsonObject(McpWire.KEY_ERROR);
        assertNotNull("a JSON-RPC error: " + body, error); //$NON-NLS-1$
        assertEquals("the code: " + body, code, error.get(McpWire.KEY_CODE).getAsInt()); //$NON-NLS-1$
        assertEquals("the message: " + body, message, error.get(McpWire.KEY_MESSAGE).getAsString()); //$NON-NLS-1$
        // An absent member would print as "null" too: an answer must carry the member, a JSON null included.
        assertTrue("the id member is on the wire: " + body, answer.has(McpWire.KEY_ID)); //$NON-NLS-1$
        assertEquals("the id: " + body, idToken, String.valueOf(answer.get(McpWire.KEY_ID))); //$NON-NLS-1$
    }

    /**
     * Tells whether the response carries the plugin's ToolResult-error shape
     * ({@code result.isError == true}).
     *
     * @param response the parsed JSON-RPC response
     * @return {@code true} for a tool-level error response
     */
    static boolean isToolError(JsonObject response)
    {
        if (!response.has(McpWire.KEY_RESULT) || !response.get(McpWire.KEY_RESULT).isJsonObject())
        {
            return false;
        }
        JsonObject result = response.getAsJsonObject(McpWire.KEY_RESULT);
        return result.has(McpWire.KEY_IS_ERROR) && result.get(McpWire.KEY_IS_ERROR).getAsBoolean();
    }

    /**
     * As {@link #isToolError(JsonObject)}, for a response body as it came over the wire.
     *
     * @param body the body: one JSON-RPC response, bare or in SSE framing
     * @return {@code true} for a tool-level error response
     */
    static boolean isToolError(String body)
    {
        JsonObject response = Json.parseObject(Backend.stripSseFraming(body));
        return response != null && isToolError(response);
    }

    /**
     * Collects every human-readable error channel of a JSON-RPC response into one searchable
     * string: {@code result.content[*].text}, {@code result.structuredContent} and the
     * top-level {@code error} envelope. Message-content assertions run against this, so a
     * test stays valid whichever channel the proxy used for the given failure class.
     *
     * @param response the parsed JSON-RPC response
     * @return the concatenated error text (possibly empty, never {@code null})
     */
    static String errorText(JsonObject response)
    {
        StringBuilder text = new StringBuilder();
        if (response.has(McpWire.KEY_RESULT) && response.get(McpWire.KEY_RESULT).isJsonObject())
        {
            JsonObject result = response.getAsJsonObject(McpWire.KEY_RESULT);
            if (result.has(McpWire.KEY_CONTENT) && result.get(McpWire.KEY_CONTENT).isJsonArray())
            {
                for (JsonElement item : result.getAsJsonArray(McpWire.KEY_CONTENT))
                {
                    if (item.isJsonObject() && item.getAsJsonObject().has(McpWire.KEY_TEXT))
                    {
                        text.append(item.getAsJsonObject().get(McpWire.KEY_TEXT).getAsString()).append('\n');
                    }
                }
            }
            if (result.has(McpWire.KEY_STRUCTURED_CONTENT))
            {
                text.append(result.get(McpWire.KEY_STRUCTURED_CONTENT)).append('\n');
            }
        }
        if (response.has(McpWire.KEY_ERROR))
        {
            text.append(response.get(McpWire.KEY_ERROR)).append('\n');
        }
        return text.toString();
    }

    /**
     * Returns {@code result.structuredContent} of a {@code tools/call} response, failing the
     * test when it is absent or not an object.
     *
     * @param response the parsed JSON-RPC response
     * @return the structured content object
     */
    static JsonObject structuredContent(JsonObject response)
    {
        JsonObject result = response.getAsJsonObject(McpWire.KEY_RESULT);
        assertNotNull("response must carry a result: " + response, result); //$NON-NLS-1$
        JsonElement structured = result.get(McpWire.KEY_STRUCTURED_CONTENT);
        assertNotNull("result must carry structuredContent: " + result, structured); //$NON-NLS-1$
        assertTrue("structuredContent must be a JSON object: " + structured, structured.isJsonObject()); //$NON-NLS-1$
        return structured.getAsJsonObject();
    }

    /**
     * Extracts the tool names of a {@code tools/list} JSON-RPC response.
     *
     * @param toolsListResponse the parsed JSON-RPC response
     * @return the tool names, in listing order
     */
    static Set<String> toolNames(JsonObject toolsListResponse)
    {
        JsonObject result = toolsListResponse.getAsJsonObject(McpWire.KEY_RESULT);
        assertNotNull("tools/list must carry a result: " + toolsListResponse, result); //$NON-NLS-1$
        assertTrue("tools/list result must carry a tools array: " + result, //$NON-NLS-1$
            result.has(McpWire.KEY_TOOLS) && result.get(McpWire.KEY_TOOLS).isJsonArray());
        return toolNames(result.getAsJsonArray(McpWire.KEY_TOOLS));
    }

    /**
     * @param tools tool descriptors
     * @return their names, in listing order
     */
    static Set<String> toolNames(JsonArray tools)
    {
        Set<String> names = new LinkedHashSet<>();
        for (JsonElement tool : tools)
        {
            names.add(tool.getAsJsonObject().get(McpWire.KEY_NAME).getAsString());
        }
        return names;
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
        return http.send(httpRequest(McpWire.HTTP_METHOD_DELETE, null, ACCEPT_BOTH), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)); //$NON-NLS-1$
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
            builder.header(McpWire.HEADER_SESSION_ID, sessionId);
        }
        if (authToken != null)
        {
            builder.header("Authorization", "Bearer " + authToken);
        }
        return builder.method(httpMethod, body == null ? HttpRequest.BodyPublishers.noBody()
            : HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8)).build();
    }

    /**
     * Asserts the SSE framing ({@code Content-Type: text/event-stream}) and reads the message of its event with the
     * proxy's own SSE reader.
     */
    private static JsonObject parseSseData(HttpResponse<String> response)
    {
        String contentType = response.headers().firstValue(McpWire.HEADER_CONTENT_TYPE).orElse(""); //$NON-NLS-1$
        assertTrue("expected an SSE response but Content-Type was '" + contentType + "'", //$NON-NLS-1$ //$NON-NLS-2$
            contentType.contains(McpWire.TEXT_EVENT_STREAM));
        String payload = SseBody.lastPayload(response.body());
        assertNotNull("no 'data:' frame in SSE body: " + response.body(), payload); //$NON-NLS-1$
        JsonObject parsed = Json.parseObject(payload);
        assertNotNull("SSE data frame must be a JSON object: " + payload, parsed); //$NON-NLS-1$
        return parsed;
    }
}
