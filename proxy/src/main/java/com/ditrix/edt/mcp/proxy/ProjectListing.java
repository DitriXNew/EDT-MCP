/**
 * MCP Server for EDT - Multi-EDT proxy
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.proxy;

import java.util.ArrayList;
import java.util.List;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * One backend's answer to the machine project listing, {@code list_projects(format=json)}, decoded once - and
 * the one place that request and its answer are spelled.
 *
 * <p>Three callers ask for it: discovery, the workspace check before a forwarded call, and the
 * {@code list_projects} fan-out. Each reads the facts from here and keeps its own policy for what a refused, a
 * failed or an incomplete listing means to it.
 *
 * <p>The machine list is read from {@code result.structuredContent.projects} normally, and - when the backend runs
 * in PLAIN-TEXT mode (the Cursor-compatibility preference, which delivers a JSON tool result as text instead of
 * structuredContent) - from the JSON carried in {@code result.content[*].text}. That is the SAME machine contract
 * in the other transport channel, not a Markdown fallback: the human Markdown is never parsed.
 */
final class ProjectListing
{
    /** {@code list_projects} argument selecting the output format. */
    private static final String ARG_FORMAT = "format"; //$NON-NLS-1$

    /** {@link #ARG_FORMAT} value asking for the machine-readable project list. */
    private static final String FORMAT_JSON = "json"; //$NON-NLS-1$

    /**
     * The notice the plugin appends when its output size guard cuts a result: part of the plugin's notice, which
     * {@link FanOut#TRUNCATION_NOTICE} mirrors ({@code MirroredSourcesTest} pins both).
     */
    static final String TRUNCATION_MARKER = "[OUTPUT TRUNCATED]"; //$NON-NLS-1$

    private static final int HTTP_OK = 200;

    private final int status;
    private final JsonObject envelope;
    private final JsonObject result;
    private final JsonObject payload;

    private ProjectListing(int status, JsonObject envelope, JsonObject result)
    {
        this.status = status;
        this.envelope = envelope;
        this.result = result;
        this.payload = machinePayload(result);
    }

    /**
     * The arguments of the machine listing.
     *
     * @return a new {@code {"format":"json"}}
     */
    static JsonObject arguments()
    {
        JsonObject arguments = new JsonObject();
        arguments.addProperty(ARG_FORMAT, FORMAT_JSON);
        return arguments;
    }

    /**
     * Whether a {@code list_projects} call asked for the machine listing.
     *
     * @param arguments the call's arguments, may be {@code null}
     * @return {@code true} when they carry {@code format=json}
     */
    static boolean asksForJson(JsonObject arguments)
    {
        String format = Json.str(arguments, ARG_FORMAT);
        return format != null && FORMAT_JSON.equalsIgnoreCase(format.trim());
    }

    /**
     * Decodes an answer.
     *
     * @param status the HTTP status it came under
     * @param body the JSON-RPC response, its SSE framing already stripped; may be anything
     * @return the listing; never {@code null}
     */
    static ProjectListing decode(int status, String body)
    {
        JsonObject envelope = Json.parseObject(body);
        return new ProjectListing(status, envelope, Json.obj(envelope, McpWire.KEY_RESULT));
    }

    /** A listing from the {@code result} object alone, for a caller that holds one already. */
    static ProjectListing ofResult(JsonObject result)
    {
        return new ProjectListing(HTTP_OK, null, result);
    }

    /** @return the whole JSON-RPC response, or {@code null} when the body was not a JSON object */
    JsonObject envelope()
    {
        return envelope;
    }

    /**
     * Whether the backend answered the listing: a {@code 2xx}, a JSON-RPC response with a {@code result} and no
     * {@code error}, from a tool that did not report failure. The one test of it for every caller; what an
     * unanswered or an incomplete listing means stays with each of them. An unanswered listing says nothing about
     * the plugin's version and nothing about the workspace - the EDT may only be busy.
     *
     * @return {@code true} when the listing was answered
     */
    boolean answered()
    {
        return status / 100 == 2 && envelope != null && !envelope.has(McpWire.KEY_ERROR) && result != null
            && !toolError();
    }

    /**
     * How the listing ended: the one classification of it for every caller. An unanswered listing is checked
     * first, so a failed answer carrying a partial or stale projects array cannot register names.
     *
     * @return how it ended
     */
    BackendRegistry.Listing kind()
    {
        if (!answered())
        {
            return BackendRegistry.Listing.UNANSWERED;
        }
        if (payload != null)
        {
            return BackendRegistry.Listing.ANSWERED;
        }
        return truncated() ? BackendRegistry.Listing.TRUNCATED : BackendRegistry.Listing.UNSUPPORTED;
    }

    /**
     * What the backend said instead of answering, in its own words where it gave any: the text of its tool error,
     * the message of its JSON-RPC error, or the HTTP status. Its words end before it says what became of the listing
     * ({@link McpWire#NOTHING_RAN}, {@link McpWire#OUTCOME_UNKNOWN} and what it advises after them): that is said of
     * a listing the proxy asked for, and each caller says what became of the request it answers itself.
     *
     * @return the reason; {@code null} when the listing was {@link #answered()}
     */
    String unansweredReason()
    {
        if (answered())
        {
            return null;
        }
        if (toolError())
        {
            String text = contentText(result);
            return text != null ? withoutOutcome(text) : McpWire.UNKNOWN_ERROR;
        }
        if (Json.obj(envelope, McpWire.KEY_ERROR) != null)
        {
            return withoutOutcome(Json.jsonRpcErrorMessage(envelope));
        }
        return status / 100 != 2 ? "HTTP " + status : "no JSON-RPC result"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** A backend's reason up to where it says what became of the listing, or {@link McpWire#UNKNOWN_ERROR} for none. */
    private static String withoutOutcome(String reason)
    {
        int outcome = reason.length();
        for (String said : new String[] { McpWire.NOTHING_RAN, McpWire.OUTCOME_UNKNOWN })
        {
            int at = reason.indexOf(said);
            if (at >= 0 && at < outcome)
            {
                outcome = at;
            }
        }
        String why = reason.substring(0, outcome).strip();
        return why.isEmpty() ? McpWire.UNKNOWN_ERROR : why;
    }

    /** The text blocks of a result's {@code content}, joined; {@code null} when it has none. */
    private static String contentText(JsonObject result)
    {
        JsonElement content = result.get(McpWire.KEY_CONTENT);
        if (content == null || !content.isJsonArray())
        {
            return null;
        }
        List<String> texts = new ArrayList<>();
        for (JsonElement item : content.getAsJsonArray())
        {
            String text = item.isJsonObject() ? Json.str(item.getAsJsonObject(), McpWire.KEY_TEXT) : null;
            if (text != null && !text.isBlank())
            {
                texts.add(Json.singleLine(text.strip()));
            }
        }
        return texts.isEmpty() ? null : String.join(" ", texts); //$NON-NLS-1$
    }

    /**
     * @return whether the tool ran and reported failure ({@code result.isError == true}) - a transient failure of
     *         a CURRENT plugin, not evidence that it lacks {@code format=json}
     */
    boolean toolError()
    {
        JsonElement isError = result == null ? null : result.get(McpWire.KEY_IS_ERROR);
        return isError != null && isError.isJsonPrimitive() && isError.getAsJsonPrimitive().isBoolean()
            && isError.getAsBoolean();
    }

    /** @return the machine project list, or {@code null} when there is no machine payload */
    JsonArray projects()
    {
        return projectsArray(payload);
    }

    /**
     * Whether the answer carries a machine payload that was CUT by the output cap: the content text begins like
     * the {@code {"success":...,"projects":[...]}} envelope but no longer parses.
     * <p>
     * Only a plain-text-mode backend can hit this - there the payload travels as content text and is capped like
     * any other text. Such a backend is NOT an old plugin without the machine list, and saying so would send the
     * operator after the wrong problem.
     *
     * @return {@code true} when a machine payload is present but unparseable
     */
    boolean truncated()
    {
        return result != null && payload == null && textChannelCarries(true);
    }

    /**
     * Whether the backend put the machine payload in the TEXT channel, whole or cut by its output cap - what its
     * plain-text mode does, with or without {@code structuredContent} beside it. A digest or a Markdown table there
     * is not the payload.
     *
     * @return {@code true} when a content text block carries the payload
     */
    boolean payloadInText()
    {
        return result != null && textChannelCarries(false);
    }

    /** Whether a content text block is the machine payload: one that parses, unless only a cut one is asked for. */
    private boolean textChannelCarries(boolean cutOnly)
    {
        JsonElement content = result.get(McpWire.KEY_CONTENT);
        if (content == null || !content.isJsonArray())
        {
            return false;
        }
        for (JsonElement item : content.getAsJsonArray())
        {
            String text = item.isJsonObject() ? Json.str(item.getAsJsonObject(), McpWire.KEY_TEXT) : null;
            if (text != null && (cutPayload(text) || !cutOnly && projectsArray(Json.parseObject(text)) != null))
            {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether a text is the machine envelope cut by the plugin's output cap. Both halves are required: the envelope's
     * opening AND the plugin's own truncation marker - text that merely fails to parse is not evidence of a cut.
     */
    private static boolean cutPayload(String text)
    {
        String head = text.stripLeading();
        return head.startsWith("{") && head.contains("\"" + McpWire.KEY_PROJECTS + "\"") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            && text.contains(TRUNCATION_MARKER);
    }

    /**
     * The listed project names: {@code projects[*].name}. Any missing level or unexpected shape yields the names
     * collected so far (usually none) - never an exception.
     *
     * @return the names; never {@code null}
     */
    List<String> names()
    {
        List<String> names = new ArrayList<>();
        JsonArray projects = projects();
        if (projects == null)
        {
            return names;
        }
        for (JsonElement element : projects)
        {
            if (!element.isJsonObject())
            {
                continue;
            }
            String name = Json.str(element.getAsJsonObject(), McpWire.KEY_NAME);
            if (name != null && !name.isBlank())
            {
                names.add(name);
            }
        }
        return names;
    }

    /** @return the workspace id the backend reported, or derived from its folder; {@code null} if neither */
    String workspace()
    {
        return WorkspaceRouting.reported(payload);
    }

    private static JsonObject machinePayload(JsonObject result)
    {
        if (result == null)
        {
            return null;
        }
        JsonObject structured = Json.obj(result, McpWire.KEY_STRUCTURED_CONTENT);
        if (projectsArray(structured) != null)
        {
            return structured;
        }
        // Plain-text mode: the same JSON payload arrives as content text.
        JsonElement content = result.get(McpWire.KEY_CONTENT);
        if (content == null || !content.isJsonArray())
        {
            return null;
        }
        for (JsonElement item : content.getAsJsonArray())
        {
            if (!item.isJsonObject())
            {
                continue;
            }
            JsonObject text = Json.parseObject(Json.str(item.getAsJsonObject(), McpWire.KEY_TEXT));
            if (projectsArray(text) != null)
            {
                return text;
            }
        }
        return null;
    }

    /** The {@code projects} array of a payload object, or {@code null} when absent/not an array. */
    private static JsonArray projectsArray(JsonObject payload)
    {
        if (payload == null)
        {
            return null;
        }
        // A payload that declares FAILURE is not a project list, even if it happens to carry a
        // 'projects' array - accepting it would register phantom projects for routing.
        JsonElement success = payload.get(McpWire.KEY_SUCCESS);
        if (success != null && success.isJsonPrimitive() && success.getAsJsonPrimitive().isBoolean()
            && !success.getAsBoolean())
        {
            return null;
        }
        JsonElement projects = payload.get(McpWire.KEY_PROJECTS);
        return projects != null && projects.isJsonArray() ? projects.getAsJsonArray() : null;
    }
}
