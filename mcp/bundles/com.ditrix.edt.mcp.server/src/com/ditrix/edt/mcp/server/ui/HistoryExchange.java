/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.ui;

import com.ditrix.edt.mcp.server.history.McpCallRecord;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

/** Formats a recorded exchange for the text pane and JSON clipboard. */
final class HistoryExchange
{
    /** Pretty-printer for the JSON detail pane (own instance, HTML-escaping off). */
    private final Gson prettyGson = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    /**
     * The human-readable detail-pane rendering of one exchange: a "Request" section and a
     * "Response" section, each pretty-printed. This is display-only (it carries section
     * headers and is NOT valid JSON); the clipboard uses {@link #buildClipboardJson}.
     */
    String buildDisplayText(McpCallRecord record)
    {
        StringBuilder sb = new StringBuilder();
        sb.append(Messages.McpHistoryView_RequestSection).append('\n');
        sb.append(prettyOrNone(record.getRequestJson()));
        sb.append("\n\n").append(Messages.McpHistoryView_ResponseSection).append('\n'); //$NON-NLS-1$
        sb.append(prettyOrNone(record.getResponseJson()));
        return sb.toString();
    }

    /**
     * Builds the Copy-JSON clipboard payload: ONE valid, pretty-printed JSON object
     * {@code {"request": <req>, "response": <resp>}}. Each body is parsed back to a JSON
     * value so structured payloads stay structured; a {@code null} body becomes JSON
     * {@code null}, and a truncated / non-JSON body is kept as a JSON string value — so
     * the result is always valid JSON, unlike the two-section display text.
     */
    String buildClipboardJson(McpCallRecord record)
    {
        JsonObject root = new JsonObject();
        root.add("request", asJsonOrString(record.getRequestJson())); //$NON-NLS-1$
        root.add("response", asJsonOrString(record.getResponseJson())); //$NON-NLS-1$
        return prettyGson.toJson(root);
    }

    /**
     * Parses {@code json} to a JSON element, or wraps it as a JSON string value when it is
     * {@code null} (→ JSON null) or not parseable (e.g. a body carrying the truncation
     * marker), so the enclosing object is always valid JSON.
     */
    private static JsonElement asJsonOrString(String json)
    {
        if (json == null)
        {
            return JsonNull.INSTANCE;
        }
        try
        {
            return JsonParser.parseString(json);
        }
        catch (RuntimeException e) // NOSONAR a non-JSON / truncated body is kept as a string value
        {
            return new JsonPrimitive(json);
        }
    }

    private String prettyOrNone(String json)
    {
        String pretty = prettyJson(json);
        return pretty.isEmpty() ? Messages.McpHistoryView_DetailNone : pretty;
    }

    /**
     * Pretty-prints a JSON payload with the view's own Gson; a {@code null}/blank
     * payload yields an empty string and any non-JSON text is returned verbatim.
     */
    private String prettyJson(String json)
    {
        if (json == null || json.isBlank())
        {
            return ""; //$NON-NLS-1$
        }
        try
        {
            JsonElement element = JsonParser.parseString(json);
            return prettyGson.toJson(element);
        }
        catch (RuntimeException e) // NOSONAR non-JSON payloads are shown verbatim, never thrown
        {
            return json;
        }
    }
}
