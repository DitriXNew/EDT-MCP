/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.dispatch;

import java.util.Map;

import com.ditrix.edt.mcp.server.execution.UserSignal;
import com.ditrix.edt.mcp.server.protocol.ClientCapabilities;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.tools.WorkmateTools.Forwarded;

/** Selects delivery channels and resources for each declared tool response type. */
final class ToolResponses
{
    private ToolResponses()
    {
    }

    /** MIME type for Markdown resource bodies. */
    private static final String MIME_TEXT_MARKDOWN = "text/markdown"; //$NON-NLS-1$

    /**
     * Builds the tools/call response from the raw tool {@code result}, dispatching on
     * the tool's declared {@link IMcpTool.ResponseType}. Holds the per-type delivery
     * logic extracted verbatim from {@link ToolInvocation#handleToolCall}: signal augmentation, the
     * plain-text fallback, the structuredContent capability gate (JSON), and the
     * error-diversion to a structured JSON error (non-JSON types). Returns the same
     * response in the same case as the original inline switch.
     *
     * @param tool the resolved tool
     * @param result the raw tool result payload (may be augmented per type)
     * @param signal a user signal raised during execution, or {@code null}
     * @param plainTextMode whether Cursor-compatible plain-text mode is enabled
     * @param requestId the JSON-RPC request id to echo
     * @param params the tool params (used only for the result file name)
     * @param capabilities the calling client's declared capabilities, consulted by the JSON path
     * @return the serialized JSON-RPC response
     */
    static String buildToolCallResponse(IMcpTool tool, String result, UserSignal signal,
        boolean plainTextMode, Object requestId, Map<String, String> params, ClientCapabilities capabilities)
    {
        // Per-call response type: a tool whose caller can choose the output format (e.g.
        // list_projects' format=md|json) decides from the arguments; every other tool falls back to
        // its fixed getResponseType().
        switch (tool.getResponseType(params))
        {
            case JSON:
                return buildJsonToolResponse(tool, result, signal, plainTextMode, requestId, capabilities);
            case MARKDOWN:
                return buildMarkdownToolResponse(tool, result, signal, plainTextMode, requestId,
                    params);
            case YAML:
                return buildYamlToolResponse(tool, result, signal, plainTextMode, requestId, params);
            case IMAGE:
                return buildImageToolResponse(tool, result, requestId, params);
            case TEXT:
            default:
                return buildTextToolResponse(tool, result, signal, requestId);
        }
    }

    /**
     * Delivers a {@code ResponseType.MARKDOWN} tools/call result, holding the MARKDOWN-case
     * logic extracted verbatim from {@link #buildToolCallResponse}: a {@code ToolResult.error}
     * JSON payload is diverted to a structured JSON error (machine-detectable regardless of
     * the declared response type); otherwise a user signal is appended as markdown, plain-text
     * mode delivers the body as text, and the default is an embedded {@code text/markdown}
     * resource. Returns the same response in the same case as the original inline branch.
     */
    private static String buildMarkdownToolResponse(IMcpTool tool, String result, UserSignal signal,
        boolean plainTextMode, Object requestId, Map<String, String> params)
    {
        // A ToolResult.error JSON payload is delivered as a structured JSON
        // error (isError:true) instead of a markdown resource, so failures
        // are machine-detectable regardless of the declared response type.
        if (ToolResult.isErrorPayload(result))
        {
            return ToolContent.buildToolCallJsonResponse(result, requestId, tool.getName());
        }
        // Append user signal as markdown
        if (signal != null)
        {
            result = ResponseNotices.addUserSignalToMarkdown(result, signal);
        }
        // In plain text mode, return markdown as plain text instead of embedded resource
        if (plainTextMode)
        {
            return ToolContent.buildToolCallTextResponse(result, requestId);
        }
        String fileName = tool.getResultFileName(params);
        return ToolContent.buildToolCallResourceResponse(result, MIME_TEXT_MARKDOWN, fileName, requestId);
    }

    /**
     * Delivers a {@code ResponseType.YAML} tools/call result, holding the YAML-case logic
     * extracted verbatim from {@link #buildToolCallResponse}: same delivery as
     * {@link #buildMarkdownToolResponse} (error diversion, signal append, plain-text
     * fallback) but the signal banner uses the YAML comment form and the embedded resource
     * advertises a {@code text/yaml} mimeType so it agrees with the {@code .yaml} resource
     * URI and body. Returns the same response in the same case as the original inline branch.
     */
    private static String buildYamlToolResponse(IMcpTool tool, String result, UserSignal signal,
        boolean plainTextMode, Object requestId, Map<String, String> params)
    {
        // Same delivery as MARKDOWN (error diversion, signal append, plain
        // text fallback) but the embedded resource advertises a YAML
        // mimeType so it agrees with the .yaml resource URI and the body.
        if (ToolResult.isErrorPayload(result))
        {
            return ToolContent.buildToolCallJsonResponse(result, requestId, tool.getName());
        }
        if (signal != null)
        {
            result = result + "\n\n---\n# USER SIGNAL: " + signal.getMessage();
        }
        if (plainTextMode)
        {
            return ToolContent.buildToolCallTextResponse(result, requestId);
        }
        String yamlFileName = tool.getResultFileName(params);
        return ToolContent.buildToolCallResourceResponse(result, "text/yaml", yamlFileName, requestId); //$NON-NLS-1$
    }

    /**
     * Delivers a {@code ResponseType.IMAGE} tools/call result, holding the IMAGE-case logic
     * extracted verbatim from {@link #buildToolCallResponse}: an error payload is diverted to
     * a structured JSON error; otherwise the (base64) image is returned as an embedded
     * {@code image/png} resource blob — plain-text mode and user signals are ignored for
     * images. Returns the same response in the same case as the original inline branch.
     */
    private static String buildImageToolResponse(IMcpTool tool, String result, Object requestId,
        Map<String, String> params)
    {
        // Images always returned as embedded resource (ignore plain text mode)
        // For images, user signals are ignored
        if (ToolResult.isErrorPayload(result))
        {
            return ToolContent.buildToolCallJsonResponse(result, requestId, tool.getName());
        }
        String imageFileName = tool.getResultFileName(params);
        return ToolContent.buildToolCallResourceBlobResponse(result, "image/png", imageFileName, requestId); //$NON-NLS-1$
    }

    /**
     * Delivers a {@code ResponseType.TEXT} (and default) tools/call result, holding the
     * TEXT-case logic extracted verbatim from {@link #buildToolCallResponse}: an error payload
     * is diverted to a structured JSON error; otherwise a user signal is appended as plain
     * text and the body is delivered as a text result. Returns the same response in the same
     * case as the original inline branch.
     */
    private static String buildTextToolResponse(IMcpTool tool, String result, UserSignal signal,
        Object requestId)
    {
        // See MARKDOWN: a ToolResult.error JSON payload is delivered as a
        // structured JSON error regardless of the declared response type.
        if (ToolResult.isErrorPayload(result))
        {
            return ToolContent.buildToolCallJsonResponse(result, requestId, tool.getName());
        }
        if (tool instanceof Forwarded)
        {
            return ToolContent.forwardedText(com.google.gson.JsonParser.parseString(result).getAsString(),
                requestId);
        }
        // Append user signal as text
        if (signal != null)
        {
            result = result + "\n\n---\nUSER SIGNAL: " + signal.getMessage();
        }
        return ToolContent.buildToolCallTextResponse(result, requestId);
    }

    /**
     * Builds the {@code ResponseType.JSON} tools/call response, holding the JSON-case
     * logic extracted verbatim from {@link ToolInvocation#handleToolCall}: a user signal is merged in
     * as a {@code userSignal} field; plain-text mode delivers the payload as text; the
     * structuredContent capability gate suppresses structured content only when the
     * client explicitly opted out (default keeps it). Returns the same response in the
     * same case as the original inline {@code JSON} branch.
     *
     * @param tool the resolved tool (its name is used for the JSON response)
     * @param result the raw JSON tool result payload
     * @param signal a user signal raised during execution, or {@code null}
     * @param plainTextMode whether Cursor-compatible plain-text mode is enabled
     * @param requestId the JSON-RPC request id to echo
     * @param capabilities the calling client's declared capabilities; only an explicit opt-out
     *        here suppresses the structured payload
     * @return the serialized JSON-RPC response
     */
    private static String buildJsonToolResponse(IMcpTool tool, String result, UserSignal signal,
        boolean plainTextMode, Object requestId, ClientCapabilities capabilities)
    {
        // For JSON, add signal as a separate field if present
        if (signal != null)
        {
            // Parse JSON and add userSignal field
            result = ResponseNotices.addUserSignalToJson(result, signal);
        }
        return deliverJson(result, tool.getName(), plainTextMode, requestId, capabilities);
    }

    /**
     * Puts a JSON payload into the channels this client reads. The only case that drops
     * structuredContent is the client's own opt-out, which tools/list reads too - see
     * {@link #jsonDeliveryFor}.
     */
    private static String deliverJson(String result, String toolName, boolean plainTextMode, Object requestId,
        ClientCapabilities capabilities)
    {
        switch (jsonDeliveryFor(plainTextMode, capabilities))
        {
            case TEXT_ONLY:
                return ToolContent.buildTextOnlyJsonResponse(result, requestId);
            case TEXT_PAYLOAD_AND_STRUCTURED:
                return ToolContent.buildPlainTextJsonResponse(result, requestId);
            case STRUCTURED:
            default:
                return ToolContent.buildToolCallJsonResponse(result, requestId, toolName);
        }
    }

    /** Which channels a JSON tool's payload is delivered in. See {@link #jsonDeliveryFor}. */
    enum JsonDelivery
    {
        /** structuredContent carries the payload; the text channel gets a bounded digest. */
        STRUCTURED,
        /** Both channels carry the whole payload (plain-text mode). */
        TEXT_PAYLOAD_AND_STRUCTURED,
        /** Only the text channel; the client refused structuredContent. */
        TEXT_ONLY
    }

    /**
     * How a JSON tool's payload is delivered for this call.
     * <p>
     * Two responses have to agree: {@code tools/call} fills {@code structuredContent}, and
     * {@code tools/list} advertises an {@code outputSchema} declaring its shape. MCP binds them -
     * a tool that declares an output schema must return structured content - and a client that
     * enforces the binding throws the whole call away, which is what Cursor's
     * {@code -32600 "has an output schema but did not return structured content"} is (#574).
     * </p>
     * <p>
     * So exactly ONE input may withhold structuredContent, and it is the client's own explicit
     * {@code experimental.structuredContent:false}: it is declared at initialize and cannot change
     * for the life of that session, so a schema advertised to that client is never contradicted by
     * a later call. {@link #advertisesOutputSchema} reads the same input, and nothing else.
     * </p>
     * <p>
     * Plain-text mode is deliberately NOT such an input, though it used to be. It exists because
     * some clients read only {@code content[0].text} (#39), so it moves the payload INTO the text
     * channel - it has no reason to take it out of the structured one, and doing so tied the
     * advertised schema to a preference the user can flip mid-session, which no notification can
     * make safe for a client that has already been given the list.
     * </p>
     *
     * @param plainTextMode whether Cursor-compatible plain-text mode is enabled
     * @param capabilities the capabilities the client declared, never {@code null}
     * @return the delivery for this call
     */
    static JsonDelivery jsonDeliveryFor(boolean plainTextMode, ClientCapabilities capabilities)
    {
        if (!capabilities.allowsStructuredContent())
        {
            return JsonDelivery.TEXT_ONLY;
        }
        return plainTextMode ? JsonDelivery.TEXT_PAYLOAD_AND_STRUCTURED : JsonDelivery.STRUCTURED;
    }

    /**
     * Whether {@code tools/list} may advertise a JSON tool's {@code outputSchema} to this client.
     * <p>
     * True exactly when {@link #jsonDeliveryFor} will produce structuredContent, for every value of
     * the other input - which is what makes the promise keepable. A test pins that equivalence.
     * </p>
     *
     * @param capabilities the capabilities the client declared, never {@code null}
     * @return {@code true} when the schema may be advertised
     */
    static boolean advertisesOutputSchema(ClientCapabilities capabilities)
    {
        return capabilities.allowsStructuredContent();
    }
}
