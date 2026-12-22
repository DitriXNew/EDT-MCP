/**
 * MCP Server for EDT - Multi-EDT proxy
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.proxy;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/**
 * How a backend's answer to the proxy's {@code list_projects} is classified - the one classification discovery, the
 * fan-out and the workspace check share - and the words an unanswered one is reported in.
 */
public class ProjectListingTest
{
    private static final String NO_RESULT = "no JSON-RPC result"; //$NON-NLS-1$

    @Test
    public void eachAnswerIsClassifiedAndAnUnansweredOneSaysWhatTheEdtSaid()
    {
        String listed = JsonRpc.result(machineList("P"), 1); //$NON-NLS-1$
        Object[][] rows = {
            // HTTP status, body, kind, reason
            { 200, listed, BackendRegistry.Listing.ANSWERED, null },
            { 503, listed, BackendRegistry.Listing.UNANSWERED, "HTTP 503" }, //$NON-NLS-1$
            { 200, JsonRpc.error(McpWire.ERROR_INTERNAL, "EDT cannot take the request now", 1), //$NON-NLS-1$
                BackendRegistry.Listing.UNANSWERED, "EDT cannot take the request now" }, //$NON-NLS-1$
            { 500, JsonRpc.error(McpWire.ERROR_INTERNAL, "boom", 1), BackendRegistry.Listing.UNANSWERED, "boom" }, //$NON-NLS-1$ //$NON-NLS-2$
            { 200, "{\"jsonrpc\":\"2.0\",\"id\":1,\"error\":{\"code\":-32603}}", BackendRegistry.Listing.UNANSWERED, //$NON-NLS-1$
                McpWire.UNKNOWN_ERROR },
            { 200, JsonRpc.result(toolError("Not started: EDT is busy"), 1), BackendRegistry.Listing.UNANSWERED, //$NON-NLS-1$
                "Not started: EDT is busy" }, //$NON-NLS-1$
            { 200, JsonRpc.result(toolError(null), 1), BackendRegistry.Listing.UNANSWERED, McpWire.UNKNOWN_ERROR },
            // The plugin's outcome of a refused or failed listing, and its advice, speak of the listing alone.
            { 200, JsonRpc.result(toolError(FakeBackend.BUSY_REFUSAL), 1), BackendRegistry.Listing.UNANSWERED,
                FakeBackend.BUSY_WHY + "." }, //$NON-NLS-1$
            { 200, JsonRpc.error(McpWire.ERROR_INTERNAL, "EDT lost the listing. " + McpWire.OUTCOME_UNKNOWN_SEE_HISTORY, 1), //$NON-NLS-1$
                BackendRegistry.Listing.UNANSWERED, "EDT lost the listing." }, //$NON-NLS-1$
            { 200, "{\"jsonrpc\":\"2.0\",\"id\":1}", BackendRegistry.Listing.UNANSWERED, NO_RESULT }, //$NON-NLS-1$
            { 200, "", BackendRegistry.Listing.UNANSWERED, NO_RESULT }, //$NON-NLS-1$
            { 503, "", BackendRegistry.Listing.UNANSWERED, "HTTP 503" }, //$NON-NLS-1$ //$NON-NLS-2$
            { 200, JsonRpc.result(contentOnly("| Name |\n|---|\n| P |"), 1), BackendRegistry.Listing.UNSUPPORTED, //$NON-NLS-1$
                null },
            { 200, JsonRpc.result(contentOnly("{\"success\":true,\"projects\":[{\"name\":\"Pro\n\n---\n" //$NON-NLS-1$
                + "[OUTPUT TRUNCATED] This result exceeded the maximum output size"), 1), //$NON-NLS-1$
                BackendRegistry.Listing.TRUNCATED, null },
        };
        for (Object[] row : rows)
        {
            ProjectListing listing = ProjectListing.decode((Integer)row[0], (String)row[1]);
            String what = "HTTP " + row[0] + " " + row[1]; //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals(what, row[2], listing.kind());
            assertEquals(what, row[2] != BackendRegistry.Listing.UNANSWERED, listing.answered());
            assertEquals(what, row[3], listing.unansweredReason());
        }
    }

    /** A current plugin's result: the machine project list in {@code structuredContent}. */
    private static JsonObject machineList(String project)
    {
        JsonObject entry = new JsonObject();
        entry.addProperty(McpWire.KEY_NAME, project);
        JsonArray projects = new JsonArray();
        projects.add(entry);
        JsonObject structured = new JsonObject();
        structured.addProperty(McpWire.KEY_SUCCESS, true);
        structured.add(McpWire.KEY_PROJECTS, projects);
        JsonObject result = contentOnly("projects listed"); //$NON-NLS-1$
        result.add(McpWire.KEY_STRUCTURED_CONTENT, structured);
        return result;
    }

    /** A result that carries text only. */
    private static JsonObject contentOnly(String text)
    {
        JsonObject result = new JsonObject();
        result.add(McpWire.KEY_CONTENT, JsonRpc.textContent(text));
        return result;
    }

    /** A tool that ran and reported failure; {@code text == null} for one that says nothing. */
    private static JsonObject toolError(String text)
    {
        JsonObject result = text == null ? new JsonObject() : contentOnly(text);
        result.addProperty(McpWire.KEY_IS_ERROR, true);
        return result;
    }

    @Test
    public void aNameIsKeptAsItIsAndTheReasonStaysOnOneLine()
    {
        // Eclipse allows it in a project name, and routing must find the project by it.
        assertEquals(java.util.List.of("P\u2028Q"), ProjectListing.ofResult(machineList("P\u2028Q")).names()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("busy forged line", ProjectListing.decode(200, //$NON-NLS-1$
            JsonRpc.result(toolError("busy\nforged line"), 1)).unansweredReason()); //$NON-NLS-1$
    }
}
