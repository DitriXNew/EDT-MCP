/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.proxy;

import java.util.List;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * Merges the {@code list_projects} results of every live backend into ONE JSON-RPC response.
 *
 * <p>Each backend answers {@code list_projects} with the plugin's JSON tool envelope
 * ({@code result.structuredContent.projects} = array of {@code {"name": ...}} objects). The
 * proxy fans the call out to all live backends and this class concatenates the
 * {@code projects} arrays in the order the responses are supplied (the handler passes them in
 * ascending backend port order), keeping the FIRST usable response's envelope shape so the
 * merged response is indistinguishable from a single backend's response to the client.</p>
 */
public final class FanOut
{
    /** Error message for the zero-usable-responses case. */
    static final String MSG_NO_BACKENDS = "No running EDT backends"; //$NON-NLS-1$

    /**
     * Budget (characters) for the REBUILT human content, mirroring the plugin's own content-text cap
     * ({@code OutputSizeGuard.MAX_CONTENT_CHARS}). A backend caps its content before sending it, but
     * the merged table is re-rendered here from the (uncapped) structured projects of EVERY backend,
     * so it must be capped again - otherwise a large fleet could return a human channel bigger than a
     * direct {@code list_projects} would ever produce.
     */
    static final int MAX_CONTENT_CHARS = 100_000;

    private static final String KEY_WARNINGS = "warnings"; //$NON-NLS-1$
    private static final String KEY_RESOURCE = "resource"; //$NON-NLS-1$
    private static final String KEY_BLOB = "blob"; //$NON-NLS-1$
    private static final String KEY_URI = "uri"; //$NON-NLS-1$
    private static final String KEY_MIME_TYPE = "mimeType"; //$NON-NLS-1$
    private static final String KEY_STATE = "state"; //$NON-NLS-1$
    private static final String KEY_PATH = "path"; //$NON-NLS-1$
    private static final String KEY_OPEN = "open"; //$NON-NLS-1$
    private static final String KEY_EDT_PROJECT = "edtProject"; //$NON-NLS-1$
    private static final String KEY_NATURES = "natures"; //$NON-NLS-1$

    private FanOut()
    {
        // utility class
    }

    /**
     * Merges the {@code list_projects} answers of several backends into one response.
     *
     * <p>The {@code result.structuredContent.projects} arrays are concatenated in the order the answers are given.
     * The first {@link ProjectListing#answered() answered} listing donates the envelope (content digest,
     * structuredContent shape); its {@code id} is rewritten to {@code requestId}; the others that were not
     * answered are skipped. When not a single answered listing remains, the answer is a tool error carrying the
     * {@code warnings} when there are any, else a JSON-RPC error (code {@link McpWire#ERROR_BACKEND_UNREACHABLE}, message
     * {@value #MSG_NO_BACKENDS}).</p>
     *
     * <p>The response takes the format the CALLER asked for: {@code jsonFormat=true} keeps the machine payload
     * ({@code structuredContent.projects}), {@code false} (the {@code format=md} default) returns the human table
     * only, exactly like a direct {@code list_projects} call of that format - the fan-out always QUERIES the
     * backends with {@code format=json}. It also honours the CLIENT's structuredContent opt-out, which no backend
     * sees because the proxy terminates the handshake itself: with {@code allowStructuredContent=false} and
     * {@code format=json} the merged payload is delivered as a TEXT block and no {@code structuredContent} is
     * written, exactly like a direct call to a backend by such a client.</p>
     *
     * @param listings the backends' answers, one per backend
     * @param requestId the client's request id to echo (String, Number, or {@code null})
     * @param jsonFormat whether the caller asked for {@code format=json}
     * @param allowStructuredContent whether the client accepts {@code structuredContent}
     * @param warnings what the answer must say about the backends whose projects it lacks, in every format
     * @return the merged JSON-RPC response, never {@code null}
     */
    static String mergeListings(List<ProjectListing> listings, Object requestId,
        boolean jsonFormat, boolean allowStructuredContent, List<String> warnings)
    {
        JsonArray mergedProjects = new JsonArray();
        JsonObject firstEnvelope = null;
        int supportedBackends = 0;
        int answeringBackends = 0;

        for (ProjectListing listing : listings)
        {
            BackendRegistry.Listing kind = listing.kind();
            if (kind == BackendRegistry.Listing.UNANSWERED)
            {
                continue;
            }
            answeringBackends++;
            if (firstEnvelope == null)
            {
                firstEnvelope = listing.envelope();
            }
            // Only the MACHINE contract is merged: the fan-out asks every backend for format=json, so a response
            // without a machine project list comes from a plugin too old to support it, or was cut by the output
            // size cap. Such a backend contributes nothing here and is named by the caller's warnings - the proxy
            // deliberately does NOT scrape the human Markdown as a fallback.
            if (kind == BackendRegistry.Listing.ANSWERED)
            {
                appendStructuredProjects(listing, mergedProjects);
                supportedBackends++;
            }
        }

        if (firstEnvelope == null)
        {
            if (!warnings.isEmpty())
            {
                return JsonRpc.toolError("No requested EDT backend returned a usable project list. "
                    + String.join(" ", warnings) + " Use router_status to inspect each backend.",
                    requestId, allowStructuredContent);
            }
            return JsonRpc.error(McpWire.ERROR_BACKEND_UNREACHABLE, MSG_NO_BACKENDS, requestId);
        }
        if (supportedBackends == 0)
        {
            // Backends ANSWERED, but none returned a machine-readable list. Reporting success with an
            // empty table would read as "no projects anywhere", hiding a live EDT whose list was cut or whose
            // plugin is too old. Why, for each of them, is what the warnings say.
            return JsonRpc.error(McpWire.ERROR_BACKEND_UNREACHABLE, answeringBackends
                + " live EDT backend(s) answered, but none returned a machine-readable project list." //$NON-NLS-1$
                + " 'router_status' names them." //$NON-NLS-1$
                + (warnings.isEmpty() ? "" : " " + String.join(" ", warnings)), requestId);
        }

        JsonObject result = Json.obj(firstEnvelope, McpWire.KEY_RESULT);
        // The merged human table, rebuilt from the COMPLETE merged projects (the uncapped structured
        // source, so a large table is not truncated mid-row like a transport-capped content markdown
        // would be) and capped, so a client reading `content` sees ALL backends - not just the first
        // envelope's.
        // A backend queried with format=json answers with a JSON envelope, so its content SHAPE says
        // nothing about how a markdown call would look. Mirror a DIRECT call instead: markdown is an
        // embedded text/markdown resource, unless the backend runs in plain-text mode (Cursor), which
        // a direct call would also deliver as a text block.
        boolean plainText = isPlainTextEnvelope(result);
        // A client that opted out of structuredContent gets the machine payload as TEXT (what a
        // direct call gives it), not the structured field it declared it cannot accept.
        // A backend in plain-text mode (the Cursor compatibility setting) never sends
        // structuredContent: a direct format=json call there returns the machine payload AS TEXT. The
        // proxy mirrors what that backend would have answered, so it must not invent the field here
        // either - the same reason the Markdown path already follows the donor's shape.
        boolean structuredJson = jsonFormat && allowStructuredContent && !plainText;
        String warningText = warnings.isEmpty() ? ""
            : "**Warning: partial project list.**\n\n- " + String.join("\n- ", warnings) + "\n\n";
        if (structuredJson)
        {
            rebuildContent(result, capMarkdown(warningText + renderProjectsTable(mergedProjects), true));
        }
        else if (jsonFormat)
        {
            // Opted out: the machine payload as text - the table would be rendered only to be thrown
            // away, and its "read the full list from structuredContent" hint would name a field this
            // response deliberately omits.
            result.add(McpWire.KEY_CONTENT, JsonRpc.payloadAsText(machinePayload(mergedProjects, warnings)));
        }
        else
        {
            String markdown = capMarkdown(warningText + renderProjectsTable(mergedProjects), false);
            result.add(McpWire.KEY_CONTENT, plainText ? JsonRpc.textContent(markdown) : freshResourceContent(markdown));
        }
        if (structuredJson)
        {
            // format=json: the caller wants the machine payload, exactly like a direct call.
            JsonObject structured = Json.obj(result, McpWire.KEY_STRUCTURED_CONTENT);
            if (structured == null)
            {
                structured = new JsonObject();
                result.add(McpWire.KEY_STRUCTURED_CONTENT, structured);
            }
            // Keep the success flag a direct format=json call carries, even when the donating
            // envelope came from a backend that answered without structuredContent.
            structured.addProperty(McpWire.KEY_SUCCESS, true);
            addWarnings(structured, warnings);
            structured.remove(WorkspaceRouting.WORKSPACE_PATH);
            structured.add(McpWire.KEY_PROJECTS, mergedProjects);
        }
        else
        {
            // format=md (the default), or a client that opted out: no structuredContent at all -
            // a direct markdown call carries none, and an opted-out client must not be sent one.
            result.remove(McpWire.KEY_STRUCTURED_CONTENT);
        }
        JsonRpc.writeId(firstEnvelope, requestId);
        return Json.compact(firstEnvelope);
    }

    /**
     * Builds the machine payload a {@code format=json} call returns - the same
     * {@code {"success": true, "projects": [...]}} object the structured path writes - for delivery
     * as text to a client that cannot accept {@code structuredContent}.
     *
     * @param mergedProjects the merged projects array
     * @param warnings diagnostics for selected backends that rejected authentication
     * @return the payload
     */
    private static JsonObject machinePayload(JsonArray mergedProjects, List<String> warnings)
    {
        JsonObject payload = new JsonObject();
        payload.addProperty(McpWire.KEY_SUCCESS, true);
        // Put warnings before the potentially huge project list so a capped text payload keeps them.
        addWarnings(payload, warnings);
        payload.add(McpWire.KEY_PROJECTS, mergedProjects);
        return payload;
    }

    private static void addWarnings(JsonObject payload, List<String> warnings)
    {
        if (!warnings.isEmpty())
        {
            JsonArray messages = new JsonArray();
            warnings.forEach(messages::add);
            payload.add(KEY_WARNINGS, messages);
        }
    }

    /**
     * Caps a text payload to {@link #MAX_CONTENT_CHARS} the way the plugin's own size guard does:
     * a hard cut plus a truncation notice. Applied to the opted-out JSON text so the proxy never
     * returns a bigger content channel than a direct call would. Like the plugin, a cut that fires
     * leaves the text no longer parseable as JSON - the notice says so, and the alternative
     * (an uncapped response) is what the guard exists to prevent.
     *
     * @param text the payload text
     * @return the capped (or unchanged) text
     */
    static String capText(String text)
    {
        if (text == null || text.length() <= MAX_CONTENT_CHARS)
        {
            return text;
        }
        String notice = "\n\n... [truncated: " + text.length() + " chars, limit " //$NON-NLS-1$ //$NON-NLS-2$
            + MAX_CONTENT_CHARS + "; narrow the request to get a complete payload]"; //$NON-NLS-1$
        return text.substring(0, Math.max(0, MAX_CONTENT_CHARS - notice.length())) + notice;
    }

    /**
     * Caps the rebuilt Markdown to {@link #MAX_CONTENT_CHARS}, mirroring the plugin's own content-text
     * guard so the proxy never returns a human channel bigger than a direct {@code list_projects}
     * would. The cut falls on a LINE boundary (so the table never ends mid-row) and a self-describing
     * truncation notice is appended; the returned string stays within the budget. Text that fits is
     * returned unchanged (the same instance).
     *
     * @param markdown the rendered table Markdown
     * @return the capped (or unchanged) Markdown
     */
    static String capMarkdown(String markdown, boolean jsonFormat)
    {
        if (markdown == null || markdown.length() <= MAX_CONTENT_CHARS)
        {
            return markdown;
        }
        // Point the caller at something it can actually use: the machine list is present in THIS
        // response only when format=json was requested; a markdown caller must re-ask for it.
        String where = jsonFormat
            ? "read the full list from structuredContent.projects" //$NON-NLS-1$
            : "call list_projects again with format='json' for the full list"; //$NON-NLS-1$
        String notice = "\n\n_[truncated: the merged table exceeded " + MAX_CONTENT_CHARS //$NON-NLS-1$
            + " characters; " + where + "]_\n"; //$NON-NLS-1$ //$NON-NLS-2$
        int keep = Math.max(0, MAX_CONTENT_CHARS - notice.length());
        // Cut back to the last complete line so the table never ends mid-row.
        int lastNewline = markdown.lastIndexOf('\n', keep);
        String kept = lastNewline > 0 ? markdown.substring(0, lastNewline) : markdown.substring(0, keep);
        return kept + notice;
    }

    private static void rebuildContent(JsonObject result, String markdown)
    {
        JsonObject item = firstContentItem(result);
        if (item != null)
        {
            JsonObject resource = Json.obj(item, KEY_RESOURCE);
            if (resource != null && resource.has(McpWire.KEY_TEXT) && !resource.has(KEY_BLOB))
            {
                resource.addProperty(McpWire.KEY_TEXT, markdown); // a TEXT embedded resource
                return;
            }
            if (resource == null && McpWire.TYPE_TEXT.equals(Json.str(item, McpWire.KEY_TYPE)))
            {
                item.addProperty(McpWire.KEY_TEXT, markdown); // a plain text block (Cursor plain-text mode)
                return;
            }
        }
        result.add(McpWire.KEY_CONTENT, freshResourceContent(markdown));
    }

    /** The first {@code result.content} item when it is a JSON object, else {@code null}. */
    private static JsonObject firstContentItem(JsonObject result)
    {
        JsonElement content = result.get(McpWire.KEY_CONTENT);
        if (content != null && content.isJsonArray() && content.getAsJsonArray().size() > 0
            && content.getAsJsonArray().get(0).isJsonObject())
        {
            return content.getAsJsonArray().get(0).getAsJsonObject();
        }
        return null;
    }

    /**
     * Renders the merged projects as the same Markdown table {@code list_projects} produces, so the
     * aggregated human view mirrors a single backend's columns. A missing structured field renders a
     * {@code "-"} cell; {@code open} and {@code edtProject} render Yes/No, and an ABSENT {@code
     * edtProject} renders {@code "-"} (a closed/uninspected, or legacy name-only, project).
     *
     * @param projects the merged projects array
     * @return the table Markdown (the {@code *No projects found.*} body when empty)
     */
    private static String renderProjectsTable(JsonArray projects)
    {
        StringBuilder md = new StringBuilder();
        md.append("## Workspace Projects\n\n"); //$NON-NLS-1$
        md.append("**Total:** ").append(projects.size()).append(" projects\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
        if (projects.size() == 0)
        {
            md.append("*No projects found.*\n"); //$NON-NLS-1$
            return md.toString();
        }
        md.append("| Name | State | Path | Open | EDT Project | Natures | Workspace |\n"); //$NON-NLS-1$
        md.append("|------|-------|------|------|-------------|--------|-----------|\n"); //$NON-NLS-1$
        for (JsonElement element : projects)
        {
            if (!element.isJsonObject())
            {
                continue;
            }
            JsonObject p = element.getAsJsonObject();
            md.append("| ").append(cell(Json.str(p, McpWire.KEY_NAME))) //$NON-NLS-1$
                .append(" | ").append(cell(Json.str(p, KEY_STATE))) //$NON-NLS-1$
                .append(" | ").append(cell(Json.str(p, KEY_PATH))) //$NON-NLS-1$
                .append(" | ").append(boolCell(p, KEY_OPEN)) //$NON-NLS-1$
                .append(" | ").append(edtCell(p)) //$NON-NLS-1$
                .append(" | ").append(cell(Json.str(p, KEY_NATURES))) //$NON-NLS-1$
                .append(" | ").append(cell(WorkspaceRouting.workspacePath(p))) //$NON-NLS-1$
                .append(" |\n"); //$NON-NLS-1$
        }
        return md.toString();
    }

    /** A table cell: {@code "-"} for a missing value, with {@code |}/newlines escaped (mirrors escapeForTable). */
    private static String cell(String value)
    {
        if (value == null || value.isEmpty())
        {
            return "-"; //$NON-NLS-1$
        }
        return value.replace("|", "\\|").replace("\n", " ").replace("\r", ""); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
    }

    /** Renders a boolean field as Yes/No, or {@code "-"} when absent/not-a-boolean. */
    private static String boolCell(JsonObject p, String key)
    {
        JsonElement el = p.get(key);
        if (el == null || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isBoolean())
        {
            return "-"; //$NON-NLS-1$
        }
        return el.getAsBoolean() ? "Yes" : "No"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** edtProject: Yes/No when present, {@code "-"} when ABSENT (a closed/uninspected or legacy project). */
    private static String edtCell(JsonObject p)
    {
        return p.has(KEY_EDT_PROJECT) ? boolCell(p, KEY_EDT_PROJECT) : "-"; //$NON-NLS-1$
    }

    /**
     * Whether this backend answered in PLAIN-TEXT mode: it carries no {@code structuredContent} yet a
     * machine project list was recoverable from its content text. A direct markdown call to such a
     * backend also returns a text block, so the merged markdown must keep that shape.
     *
     * @param result the donating backend's {@code result} object
     * @return {@code true} when the backend runs in plain-text mode
     */
    private static boolean isPlainTextEnvelope(JsonObject result)
    {
        return Json.obj(result, McpWire.KEY_STRUCTURED_CONTENT) == null
            && ProjectListing.ofResult(result).projects() != null;
    }

    /** A one-item {@code content} array carrying {@code markdown} as an embedded {@code text/markdown} resource. */
    private static JsonArray freshResourceContent(String markdown)
    {
        JsonObject resource = new JsonObject();
        resource.addProperty(KEY_URI, "embedded://list-projects.md"); //$NON-NLS-1$
        resource.addProperty(KEY_MIME_TYPE, "text/markdown"); //$NON-NLS-1$
        resource.addProperty(McpWire.KEY_TEXT, markdown);
        JsonObject item = new JsonObject();
        item.addProperty(McpWire.KEY_TYPE, KEY_RESOURCE);
        item.add(KEY_RESOURCE, resource);
        JsonArray content = new JsonArray();
        content.add(item);
        return content;
    }

    /**
     * Appends the machine project list of an {@link BackendRegistry.Listing#ANSWERED answered} listing to the
     * merged array - accepted from {@code structuredContent.projects} AND from the same JSON delivered as content
     * text by a plain-text-mode backend, never scraped from the Markdown. An empty array is authoritative: that
     * EDT has no projects.
     *
     * @param listing the answered listing
     * @param mergedProjects the accumulator to append to
     */
    private static void appendStructuredProjects(ProjectListing listing, JsonArray mergedProjects)
    {
        JsonArray projects = listing.projects();
        String workspace = listing.workspacePath();
        for (JsonElement project : projects)
        {
            JsonElement copy = project.deepCopy();
            if (copy.isJsonObject())
            {
                JsonObject row = copy.getAsJsonObject();
                row.remove(WorkspaceRouting.WORKSPACE_PATH);
                if (workspace != null)
                {
                    row.addProperty(WorkspaceRouting.WORKSPACE_PATH, workspace);
                }
            }
            mergedProjects.add(copy);
        }
    }
}
