/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.proxy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.Test;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * Unit tests for {@link FanOut#mergeListings}: merging usable {@code list_projects}
 * responses in the given order, rewriting the {@code id} to the caller's request id,
 * skipping unusable responses (unparseable body, JSON-RPC error, tool-level error), and the
 * zero-usable-responses JSON-RPC error.
 */
public class FanOutTest
{
    /**
     * Merges backend answers that came under HTTP 200, as the fan-out does: each decoded into a
     * {@link ProjectListing}, the lot handed to {@link FanOut#mergeListings}.
     *
     * @param responses the answers' bodies
     */
    static String merge(List<String> responses, Object requestId, boolean jsonFormat, boolean allowStructuredContent,
        List<String> warnings)
    {
        List<ProjectListing> listings = new ArrayList<>();
        responses.forEach(raw -> listings.add(ProjectListing.decode(200, raw)));
        return FanOut.mergeListings(listings, requestId, jsonFormat, allowStructuredContent, warnings);
    }

    /** As {@link #merge(List, Object, boolean, boolean, List)}, for a client that accepts structuredContent. */
    static String merge(List<String> responses, Object requestId, boolean jsonFormat)
    {
        return merge(responses, requestId, jsonFormat, true, List.of());
    }

    private static String listProjectsResponse(Object id, String... projectNames)
    {
        JsonArray projects = new JsonArray();
        for (String name : projectNames)
        {
            JsonObject project = new JsonObject();
            project.addProperty("name", name); //$NON-NLS-1$
            projects.add(project);
        }
        JsonObject structured = new JsonObject();
        structured.addProperty("success", true); //$NON-NLS-1$
        structured.add("projects", projects); //$NON-NLS-1$

        // The human content table a list_projects response also carries (the fan-out row-merges these).
        StringBuilder table = new StringBuilder();
        table.append("## Workspace Projects\n\n**Total:** ").append(projectNames.length) //$NON-NLS-1$
            .append(" projects\n\n") //$NON-NLS-1$
            .append("| Name | State | Open | EDT Project | Natures | Reason |\n") //$NON-NLS-1$
            .append("|------|-------|------|-------------|--------|--------|\n"); //$NON-NLS-1$
        for (String name : projectNames)
        {
            table.append("| ").append(name).append(" | ready | Yes | Yes | Nature |  |\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        JsonObject result = new JsonObject();
        result.add(McpWire.KEY_CONTENT, JsonRpc.textContent(table.toString()));
        result.addProperty("isError", false); //$NON-NLS-1$
        result.add("structuredContent", structured); //$NON-NLS-1$

        return JsonRpc.result(result, id);
    }

    private static List<String> projectNamesOf(JsonObject response)
    {
        JsonObject structured = Json.obj(Json.obj(response, "result"), "structuredContent"); //$NON-NLS-1$ //$NON-NLS-2$
        List<String> names = new ArrayList<>();
        for (JsonElement project : structured.getAsJsonArray("projects")) //$NON-NLS-1$
        {
            names.add(project.getAsJsonObject().get("name").getAsString()); //$NON-NLS-1$
        }
        return names;
    }

    /** A row from an older plugin may still carry the project folder; neither merged format names it. */
    @Test
    public void mergedListNamesNoProjectFolderEvenFromAnOlderPlugin()
    {
        JsonObject backend = Json.parseObject(listProjectsResponse(1, "Legacy")); //$NON-NLS-1$
        String folder = "C:\\Users\\someone\\ws\\Legacy"; //$NON-NLS-1$
        Json.obj(Json.obj(backend, "result"), "structuredContent").getAsJsonArray("projects") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            .get(0).getAsJsonObject().addProperty("path", folder); //$NON-NLS-1$
        String raw = Json.compact(backend);
        for (boolean jsonFormat : new boolean[] { true, false })
        {
            String merged = merge(List.of(raw), 7, jsonFormat);
            JsonObject response = Json.parseObject(merged);
            assertTrue(merged, contentTextOf(response).contains("| Legacy |")); //$NON-NLS-1$
            assertFalse("no spelling of the folder survives: " + merged, merged.contains("someone")); //$NON-NLS-1$
            assertFalse(merged, contentTextOf(response).contains("| Path |")); //$NON-NLS-1$
            JsonObject structured = Json.obj(response.getAsJsonObject("result"), "structuredContent"); //$NON-NLS-1$ //$NON-NLS-2$
            if (structured != null)
            {
                assertFalse(merged, structured.getAsJsonArray("projects").get(0).getAsJsonObject().has("path")); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
    }

    @Test
    public void partialListPreservesProjectsAndWarningsInStructuredJson()
    {
        List<String> warnings = List.of("EDT at :8766 rejected authentication (HTTP 401).",
            "EDT at :8767 rejected authentication (HTTP 403).");
        JsonObject response = Json.parseObject(merge(
            List.of(listProjectsResponse(1, "Available")), 99, true, true, warnings));
        assertEquals(List.of("Available"), projectNamesOf(response));
        assertFalse(McpTestClient.isToolError(response));
        JsonObject payload = McpTestClient.structuredContent(response);
        assertTrue(payload.get("success").getAsBoolean());
        assertEquals(2, payload.getAsJsonArray("warnings").size());
        for (int i = 0; i < warnings.size(); i++)
        {
            assertEquals(warnings.get(i), payload.getAsJsonArray("warnings").get(i).getAsString());
            assertTrue(contentTextOf(response).contains(warnings.get(i)));
        }
        assertTrue(contentTextOf(response).contains("partial project list"));
        assertEquals(99, response.get("id").getAsInt());
    }

    @Test
    public void partialWarningsReachMarkdownClientsInBothContentModes()
    {
        String backend = listProjectsResponse(1, "Available");
        String warning = "EDT at :8766 rejected authentication (HTTP 401).";
        for (String raw : List.of(backend, asPlainTextJson(backend)))
        {
            for (boolean allowStructured : new boolean[] { true, false })
            {
                JsonObject response = Json.parseObject(merge(
                    List.of(raw), 2, false, allowStructured, List.of(warning)));
                assertNull(Json.obj(response.getAsJsonObject("result"), "structuredContent"));
                assertTrue(contentTextOf(response).contains(warning));
                assertTrue(contentTextOf(response).contains("partial project list"));
                assertTrue(contentTextOf(response).contains("| Available |"));
            }
        }
    }

    @Test
    public void partialWarningsReachJsonClientsWithoutStructuredContent()
    {
        String backend = listProjectsResponse(1, "Available");
        String warning = "EDT at :8766 rejected authentication (HTTP 401).";
        for (String raw : List.of(backend, asPlainTextJson(backend)))
        {
            JsonObject response = Json.parseObject(merge(
                List.of(raw), 2, true, false, List.of(warning)));
            assertNull(Json.obj(response.getAsJsonObject("result"), "structuredContent"));
            JsonObject payload = Json.parseObject(contentTextOf(response));
            assertEquals(warning, payload.getAsJsonArray("warnings").get(0).getAsString());
            assertEquals("Available", payload.getAsJsonArray("projects").get(0).getAsJsonObject()
                .get("name").getAsString());
            assertTrue(payload.get("success").getAsBoolean());
        }
        // A plain-text backend also keeps its response channel when the client has not opted out.
        JsonObject plain = Json.parseObject(merge(
            List.of(asPlainTextJson(backend)), 2, true, true, List.of(warning)));
        assertNull(Json.obj(plain.getAsJsonObject("result"), "structuredContent"));
        assertEquals(warning, Json.parseObject(contentTextOf(plain)).getAsJsonArray("warnings")
            .get(0).getAsString());
    }

    /**
     * A client that opted out of structuredContent reads the machine payload as text: the same object, member for
     * member and in the same order, that a client which accepts it reads from structuredContent.
     */
    @Test
    public void theTextPayloadOfAnOptedOutClientIsTheStructuredPayload()
    {
        String backend = listProjectsResponse(1, "Available"); //$NON-NLS-1$
        List<String> warnings = List.of("EDT at :8766 rejected authentication (HTTP 401)."); //$NON-NLS-1$

        JsonObject structured =
            McpTestClient.structuredContent(Json.parseObject(merge(List.of(backend), 2, true, true, warnings)));
        String text = contentTextOf(Json.parseObject(merge(List.of(backend), 2, true, false, warnings)));

        assertEquals(Json.compact(structured), Json.compact(Json.parseObject(text)));
    }

    @Test
    public void partialWarningsSurviveTheHumanContentSizeCap()
    {
        String[] projects = new String[2000];
        for (int i = 0; i < projects.length; i++)
        {
            projects[i] = "Project" + i + "x".repeat(80);
        }
        String backend = listProjectsResponse(1, projects);
        String warning = "EDT at :8766 rejected authentication (HTTP 401).";
        JsonObject structured = Json.parseObject(merge(
            List.of(backend), 2, true, true, List.of(warning)));
        assertEquals(projects.length, projectNamesOf(structured).size());
        String markdown = contentTextOf(structured);
        assertTrue(markdown.startsWith("**Warning: partial project list.**"));
        assertTrue(markdown.contains(warning));
        assertTrue(markdown.contains(ProjectListing.TRUNCATION_MARKER));
        assertTrue(markdown.length() <= FanOut.MAX_CONTENT_CHARS);
        JsonObject plain = Json.parseObject(merge(
            List.of(backend), 2, true, false, List.of(warning)));
        String text = contentTextOf(plain);
        assertTrue(text.contains(warning));
        assertTrue(text.contains(ProjectListing.TRUNCATION_MARKER));
        assertTrue(text.length() <= FanOut.MAX_CONTENT_CHARS);
    }

    @Test
    public void allRejectedResponsesStayErrorsWithUsefulDiagnostics()
    {
        String warning = "EDT at :8766 rejected authentication (HTTP 401).";
        for (boolean allowStructured : new boolean[] { true, false })
        {
            JsonObject response = Json.parseObject(merge(
                List.of(), 9, true, allowStructured, List.of(warning)));
            assertTrue(McpTestClient.isToolError(response));
            assertTrue(contentTextOf(response).contains(warning));
            assertFalse("a listing that got no result has no structuredContent, whatever the client accepts",
                response.getAsJsonObject("result").has("structuredContent"));
            assertEquals(9, response.get("id").getAsInt());
        }
    }

    @Test
    public void anAccessibleEmptyWorkspaceIsAValidPartialResult()
    {
        JsonObject response = Json.parseObject(merge(
            List.of(listProjectsResponse(1)), 3, true, true, List.of("EDT at :8766 rejected authentication.")));
        assertTrue(projectNamesOf(response).isEmpty());
        assertFalse(McpTestClient.isToolError(response));
        assertEquals(1, McpTestClient.structuredContent(response).getAsJsonArray("warnings").size());
    }

    private static String asPlainTextJson(String backend)
    {
        JsonObject response = Json.parseObject(backend);
        JsonObject result = response.getAsJsonObject("result");
        JsonObject payload = result.remove("structuredContent").getAsJsonObject();
        result.add(McpWire.KEY_CONTENT, JsonRpc.textContent(Json.compact(payload)));
        return Json.compact(response);
    }

    /** A current plugin's plain-text answer: the whole payload as text AND as structuredContent. */
    private static String asPlainTextJsonWithStructured(String backend)
    {
        JsonObject response = Json.parseObject(backend);
        JsonObject result = response.getAsJsonObject("result"); //$NON-NLS-1$
        JsonObject payload = Json.obj(result, "structuredContent"); //$NON-NLS-1$
        result.add(McpWire.KEY_CONTENT, JsonRpc.textContent(Json.compact(payload)));
        return Json.compact(response);
    }

    @Test
    public void aPlainTextBackendThatKeepsStructuredContentGetsATextTableForMarkdown()
    {
        String backend = asPlainTextJsonWithStructured(listProjectsResponse(1, "Available")); //$NON-NLS-1$

        JsonObject item = firstContentItemOf(Json.parseObject(merge(List.of(backend), 2, false)));

        assertEquals("a direct markdown call in plain-text mode answers a text block", //$NON-NLS-1$
            "text", Json.str(item, "type")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(Json.str(item, "text").contains("| Available |")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void aPlainTextBackendThatKeepsStructuredContentGetsThePayloadInBothChannels()
    {
        String backend = asPlainTextJsonWithStructured(listProjectsResponse(1, "Available")); //$NON-NLS-1$

        JsonObject response = Json.parseObject(merge(List.of(backend), 2, true));

        JsonObject structured = McpTestClient.structuredContent(response);
        assertNotNull("a current plain-text backend keeps structuredContent", structured); //$NON-NLS-1$
        assertEquals(List.of("Available"), projectNamesOf(response)); //$NON-NLS-1$
        assertEquals("the text channel carries the same payload, not the table", //$NON-NLS-1$
            Json.compact(structured), Json.compact(Json.parseObject(contentTextOf(response))));
    }

    @Test
    public void aCutPlainTextPayloadStillMarksThePlainTextMode()
    {
        String[] many = new String[3000];
        for (int i = 0; i < many.length; i++)
        {
            many[i] = "Project" + i + "x".repeat(40); //$NON-NLS-1$ //$NON-NLS-2$
        }
        JsonObject response = Json.parseObject(asPlainTextJsonWithStructured(listProjectsResponse(1, many)));
        JsonObject text = firstContentItemOf(response);
        // The plugin caps the text channel; structuredContent keeps the whole list.
        text.addProperty("text", Json.str(text, "text").substring(0, 1000) //$NON-NLS-1$ //$NON-NLS-2$
            + "\n\n---\n" + ProjectListing.TRUNCATION_MARKER + " This result exceeded the maximum output size"); //$NON-NLS-1$ //$NON-NLS-2$

        JsonObject item = firstContentItemOf(Json.parseObject(merge(List.of(Json.compact(response)), 2, false)));

        assertEquals("text", Json.str(item, "type")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void aMarkdownDigestIsNotPlainTextMode()
    {
        // An ordinary structured answer whose text is a digest, and one whose Markdown is an embedded resource,
        // keep the resource shape for a markdown caller.
        String digest = listProjectsResponse(1, "Available"); //$NON-NLS-1$
        JsonObject response = Json.parseObject(digest);
        response.getAsJsonObject("result").add(McpWire.KEY_CONTENT, JsonRpc.textContent("1 project")); //$NON-NLS-1$ //$NON-NLS-2$

        JsonObject item = firstContentItemOf(Json.parseObject(merge(List.of(Json.compact(response)), 2, false)));

        assertEquals("resource", Json.str(item, "type")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    // ---- merging 2 valid responses ----

    @Test
    public void testMergesTwoValidResponsesInGivenOrder()
    {
        String responseA = listProjectsResponse(1, "ProjectA"); //$NON-NLS-1$
        String responseB = listProjectsResponse(2, "ProjectB", "ProjectC"); //$NON-NLS-1$ //$NON-NLS-2$

        String merged = merge(Arrays.asList(responseA, responseB), 99, true);

        assertEquals(List.of("ProjectA", "ProjectB", "ProjectC"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            projectNamesOf(Json.parseObject(merged)));
    }

    @Test
    public void testMergedContentReflectsAllBackendsNotJustFirst()
    {
        // The human `content` channel must show ALL merged projects, not only the first backend's
        // envelope (issue #302): the rebuilt table's total and rows cover every backend.
        String responseA = listProjectsResponse(1, "ProjectA", "ProjectB"); //$NON-NLS-1$ //$NON-NLS-2$
        String responseB = listProjectsResponse(2, "ProjectC"); //$NON-NLS-1$

        String merged = merge(Arrays.asList(responseA, responseB), 99, true);

        String content = contentTextOf(Json.parseObject(merged));
        assertTrue("total must reflect all backends: " + content, //$NON-NLS-1$
            content.contains("**Total:** 3 projects")); //$NON-NLS-1$
        for (String name : new String[] { "ProjectA", "ProjectB", "ProjectC" }) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            assertTrue("content must list " + name + ": " + content, //$NON-NLS-1$ //$NON-NLS-2$
                content.contains("| " + name + " |")); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    private static String contentTextOf(JsonObject response)
    {
        JsonObject item = firstContentItemOf(response);
        JsonObject resource = Json.obj(item, "resource"); //$NON-NLS-1$
        return resource != null ? Json.str(resource, "text") : Json.str(item, "text"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static JsonObject firstContentItemOf(JsonObject response)
    {
        return Json.obj(response, "result").getAsJsonArray("content").get(0).getAsJsonObject(); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testMergedContentIsCappedLikeADirectCall()
    {
        // The merged table is re-rendered from the UNCAPPED structured projects of every backend, so it
        // must be capped again - the proxy must not return a human channel bigger than a direct
        // list_projects would. structuredContent keeps the full list.
        String[] many = new String[4000];
        for (int i = 0; i < many.length; i++)
        {
            many[i] = "AVeryLongProjectNameForCapTesting" + i; //$NON-NLS-1$
        }
        String backend = listProjectsResponse(1, many);

        JsonObject parsed = Json.parseObject(merge(List.of(backend), 1, true));

        String content = contentTextOf(parsed);
        assertTrue("merged content must respect the cap: " + content.length(), //$NON-NLS-1$
            content.length() <= FanOut.MAX_CONTENT_CHARS);
        assertTrue("a capped table must say so, as the plugin says it", content.contains(ProjectListing.TRUNCATION_MARKER)); //$NON-NLS-1$
        assertTrue("the last kept line must be a complete table row", //$NON-NLS-1$
            content.contains("| AVeryLongProjectNameForCapTesting0 |")); //$NON-NLS-1$
        // The full list is still available to a machine consumer.
        assertEquals(many.length, projectNamesOf(parsed).size());
    }

    @Test
    public void testMergedContentUnderTheCapIsNotTruncated()
    {
        String backend = listProjectsResponse(1, "ProjectA"); //$NON-NLS-1$

        String content = contentTextOf(Json.parseObject(merge(List.of(backend), 1, true)));

        assertFalse("a small table must not be truncated", content.contains(ProjectListing.TRUNCATION_MARKER)); //$NON-NLS-1$
    }

    @Test
    public void testOptedOutClientGetsTheJsonPayloadAsTextNotStructuredContent()
    {
        // The proxy answers the handshake itself, so a backend never sees the client's opt-out and
        // cannot apply its own gate. A client that declared it cannot accept structuredContent must
        // get exactly what a DIRECT backend gives it: the machine payload as TEXT, no structured field.
        String backend = listProjectsResponse(1, "ProjectA", "ProjectB"); //$NON-NLS-1$ //$NON-NLS-2$

        JsonObject parsed = Json.parseObject(merge(List.of(backend), 1, true, false, List.of()));

        assertNull("an opted-out client must not be sent structuredContent", //$NON-NLS-1$
            Json.obj(Json.obj(parsed, "result"), "structuredContent")); //$NON-NLS-1$ //$NON-NLS-2$
        JsonObject item = firstContentItemOf(parsed);
        assertEquals("the payload must arrive as a plain text block", //$NON-NLS-1$
            "text", item.get("type").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        // The DATA must survive the downgrade - the text is the same payload, just in another channel.
        JsonObject payload = Json.parseObject(item.get("text").getAsString()); //$NON-NLS-1$
        assertTrue("the text payload must keep the success flag", //$NON-NLS-1$
            payload.get("success").getAsBoolean()); //$NON-NLS-1$
        JsonArray projects = payload.getAsJsonArray("projects"); //$NON-NLS-1$
        assertEquals(2, projects.size());
        assertEquals("ProjectA", //$NON-NLS-1$
            projects.get(0).getAsJsonObject().get("name").getAsString()); //$NON-NLS-1$
        assertEquals("ProjectB", //$NON-NLS-1$
            projects.get(1).getAsJsonObject().get("name").getAsString()); //$NON-NLS-1$
    }

    @Test
    public void testOptedOutClientAskingForMdStillGetsTheTable()
    {
        // The opt-out changes nothing for a markdown caller: that path never carried
        // structuredContent anyway.
        String backend = listProjectsResponse(1, "ProjectA"); //$NON-NLS-1$

        JsonObject parsed = Json.parseObject(merge(List.of(backend), 1, false, false, List.of()));

        assertNull("md format must not carry structuredContent", //$NON-NLS-1$
            Json.obj(Json.obj(parsed, "result"), "structuredContent")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("md format must still render the table", //$NON-NLS-1$
            contentTextOf(parsed).contains("| ProjectA |")); //$NON-NLS-1$
    }

    @Test
    public void testBackendsThatAllLackTheMachineListAreReportedNotHiddenAsEmpty()
    {
        // A live backend whose plugin predates the machine list answers without one. Merging that into
        // a cheerful success would read as "no projects anywhere" and hide a whole EDT.
        String contentOnly = "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"content\":" //$NON-NLS-1$
            + "[{\"type\":\"text\",\"text\":\"| Project |\n|---|\n| Legacy |\"}]}}"; //$NON-NLS-1$

        JsonObject parsed = Json.parseObject(merge(List.of(contentOnly), 1, true));

        String message = McpTestClient.toolErrorText(Json.compact(parsed));
        assertTrue("the error must say what to do: " + message, //$NON-NLS-1$
            message.contains(FanOut.NO_PROJECT_LIST) && message.contains(ProjectRouter.TOOL_ROUTER_STATUS));
    }

    @Test
    public void testABackendWithZeroProjectsIsNotMistakenForAnUnsupportedOne()
    {
        // An EMPTY projects array is authoritative: that EDT really has no projects, and the merge
        // must stay a success.
        String empty = "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"content\":[{\"type\":\"text\"," //$NON-NLS-1$
            + "\"text\":\"Done\"}],\"structuredContent\":{\"success\":true,\"projects\":[]}}}"; //$NON-NLS-1$

        JsonObject parsed = Json.parseObject(merge(List.of(empty), 1, true));

        assertFalse("zero projects is a fact, not an error: " + parsed, parsed.has("error")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(0, projectNamesOf(parsed).size());
    }

    @Test
    public void testPlainTextBackendKeepsItsJsonAnswerInTheTextChannel()
    {
        // A backend in plain-text mode never sends structuredContent: a DIRECT format=json call there
        // returns the machine payload as text. The proxy must mirror that backend, not invent a field
        // it would never have produced.
        String plainText = "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"content\":[{\"type\":\"text\"," //$NON-NLS-1$
            + "\"text\":\"{\\\"success\\\":true,\\\"projects\\\":[{\\\"name\\\":\\\"P\\\"}]}\"}]}}"; //$NON-NLS-1$

        JsonObject parsed = Json.parseObject(merge(List.of(plainText), 1, true));

        assertNull("a plain-text backend's answer must not gain structuredContent", //$NON-NLS-1$
            Json.obj(Json.obj(parsed, "result"), "structuredContent")); //$NON-NLS-1$ //$NON-NLS-2$
        JsonObject payload = Json.parseObject(contentTextOf(parsed));
        assertNotNull("the machine payload must survive in the text channel", payload); //$NON-NLS-1$
        assertEquals(1, payload.getAsJsonArray("projects").size()); //$NON-NLS-1$
    }

    @Test
    public void testATruncatedPayloadIsReportedAsASizeProblemNotAnOldPlugin()
    {
        // A plain-text backend's payload travels as content text and is capped like any other text;
        // the cut JSON no longer parses. Calling that "an old plugin" sends the operator after the
        // wrong problem.
        String truncated = "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"content\":[{\"type\":\"text\"," //$NON-NLS-1$
            + "\"text\":\"{\\\"success\\\":true,\\\"projects\\\":[{\\\"name\\\":\\\"Pro" //$NON-NLS-1$
            + "\n\n---\n[OUTPUT TRUNCATED] This result exceeded the maximum output size\"}]}}"; //$NON-NLS-1$

        // The warning the fan-out gives each EDT whose projects its answer lacks.
        String warning = BackendRegistry.ProjectsUnknown.of(ProjectListing.decode(200, truncated)).sentence(8765) + "."; //$NON-NLS-1$

        JsonObject parsed = Json.parseObject(merge(List.of(truncated), 1, true, true, List.of(warning)));

        String message = McpTestClient.toolErrorText(Json.compact(parsed));
        assertTrue("the error must name the real cause: " + message, //$NON-NLS-1$
            message.contains(BackendRegistry.ProjectsUnknown.of(BackendRegistry.Listing.TRUNCATED).sentence(8765)));
        assertFalse("and not another one: " + message, message.contains("too old")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testDefaultMdFormatReturnsNoStructuredContent()
    {
        // format=md (the default) must look like a DIRECT markdown call: the human table only, with
        // no structuredContent - the proxy must not force the machine payload on a markdown caller.
        String backend = listProjectsResponse(1, "ProjectA"); //$NON-NLS-1$

        JsonObject parsed = Json.parseObject(merge(List.of(backend), 1, false));

        assertNull("md format must not carry structuredContent", //$NON-NLS-1$
            Json.obj(Json.obj(parsed, "result"), "structuredContent")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("md format must still render the table", //$NON-NLS-1$
            contentTextOf(parsed).contains("| ProjectA |")); //$NON-NLS-1$
    }

    @Test
    public void testJsonFormatKeepsSuccessFlagEvenWhenFirstBackendIsContentOnly()
    {
        // The donating envelope may come from a backend that answered without structuredContent; the
        // merged machine payload must still carry success:true like a direct format=json call.
        String contentOnly = legacyContentOnlyResponse(1, "no structured payload here"); //$NON-NLS-1$
        String structured = listProjectsResponse(2, "ProjectA"); //$NON-NLS-1$

        JsonObject parsed = Json.parseObject(
            merge(Arrays.asList(contentOnly, structured), 9, true));

        JsonObject merged = Json.obj(Json.obj(parsed, "result"), "structuredContent"); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("merged machine payload must keep success:true", //$NON-NLS-1$
            merged.get("success").getAsBoolean()); //$NON-NLS-1$
        assertEquals(List.of("ProjectA"), projectNamesOf(parsed)); //$NON-NLS-1$
    }

    @Test
    public void testMergedContentKeepsPlainTextShapeForCursor()
    {
        // A backend in Cursor plain-text mode returns content as a type:"text" block. The merged
        // content MUST stay a text block, not become a resource Cursor cannot consume.
        String backend = listProjectsResponse(1, "ProjectA"); // content is a type:"text" block //$NON-NLS-1$

        JsonObject item = firstContentItemOf(Json.parseObject(merge(List.of(backend), 1, true)));

        assertEquals("text", Json.str(item, "type")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("the text block is rewritten from the merged projects", //$NON-NLS-1$
            Json.str(item, "text").contains("| ProjectA |")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testMergedContentKeepsResourceShape()
    {
        // A backend whose content is a text/markdown embedded resource keeps the resource shape.
        String backend = listProjectsResourceResponse(2, "ProjectB"); //$NON-NLS-1$

        JsonObject item = firstContentItemOf(Json.parseObject(merge(List.of(backend), 2, true)));

        assertEquals("resource", Json.str(item, "type")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("the resource text is rewritten from the merged projects", //$NON-NLS-1$
            Json.str(Json.obj(item, "resource"), "text").contains("| ProjectB |")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /** A structured list_projects response whose content[0] is a text/markdown embedded resource. */
    private static String listProjectsResourceResponse(Object id, String... projectNames)
    {
        JsonArray projects = new JsonArray();
        for (String name : projectNames)
        {
            JsonObject project = new JsonObject();
            project.addProperty("name", name); //$NON-NLS-1$
            projects.add(project);
        }
        JsonObject structured = new JsonObject();
        structured.add("projects", projects); //$NON-NLS-1$

        JsonObject resource = new JsonObject();
        resource.addProperty("uri", "embedded://list-projects.md"); //$NON-NLS-1$ //$NON-NLS-2$
        resource.addProperty("mimeType", "text/markdown"); //$NON-NLS-1$ //$NON-NLS-2$
        resource.addProperty("text", "backend table"); //$NON-NLS-1$ //$NON-NLS-2$
        JsonObject item = new JsonObject();
        item.addProperty("type", "resource"); //$NON-NLS-1$ //$NON-NLS-2$
        item.add("resource", resource); //$NON-NLS-1$
        JsonArray content = new JsonArray();
        content.add(item);

        JsonObject result = new JsonObject();
        result.add("content", content); //$NON-NLS-1$
        result.addProperty("isError", false); //$NON-NLS-1$
        result.add("structuredContent", structured); //$NON-NLS-1$

        return JsonRpc.result(result, id);
    }

    @Test
    public void testContentOnlyBackendContributesNothing()
    {
        // The fan-out asks every backend for format=json, so a response WITHOUT
        // structuredContent.projects comes from a plugin too old to support it. The proxy does NOT
        // scrape its human Markdown as a fallback: such a backend contributes no projects (the
        // registry reports it as an unsupported plugin version instead).
        String legacyTable = "## Workspace Projects\n\n**Total:** 1 projects\n\n" //$NON-NLS-1$
            + "| Name | State | Path | Open | EDT Project | Natures |\n" //$NON-NLS-1$
            + "|------|-------|------|------|-------------|--------|\n" //$NON-NLS-1$
            + "| LegacyProj | ready | /ws/Legacy | Yes | Yes | V8ConfigurationNature |\n"; //$NON-NLS-1$
        String legacy = legacyContentOnlyResponse(1, legacyTable);
        String structured = listProjectsResponse(2, "ProjectA"); //$NON-NLS-1$

        JsonObject parsed = Json.parseObject(merge(Arrays.asList(legacy, structured), 99, true));

        assertEquals(List.of("ProjectA"), projectNamesOf(parsed)); //$NON-NLS-1$
        String content = contentTextOf(parsed);
        assertTrue("content covers only the supported backend: " + content, //$NON-NLS-1$
            content.contains("**Total:** 1 projects") && content.contains("| ProjectA |")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** A usable list_projects response with a human content table but NO structuredContent. */
    private static String legacyContentOnlyResponse(Object id, String text)
    {
        JsonObject result = new JsonObject();
        result.add(McpWire.KEY_CONTENT, JsonRpc.textContent(text));
        result.addProperty("isError", false); //$NON-NLS-1$
        return JsonRpc.result(result, id);
    }

    @Test
    public void testMergePreservesTheOrderOfTheGivenResponseList()
    {
        String responseA = listProjectsResponse(1, "ProjectA"); //$NON-NLS-1$
        String responseB = listProjectsResponse(2, "ProjectB"); //$NON-NLS-1$

        // Reversed input order -> reversed merged order: the merge is order-preserving,
        // not sorting - callers (the handler) are responsible for passing port order.
        String merged = merge(Arrays.asList(responseB, responseA), 1, true);

        assertEquals(List.of("ProjectB", "ProjectA"), projectNamesOf(Json.parseObject(merged))); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testMergeRewritesIdToTheGivenNumericRequestId()
    {
        String responseA = listProjectsResponse(1, "ProjectA"); //$NON-NLS-1$

        String merged = merge(List.of(responseA), 42, true);

        assertEquals(42, Json.parseObject(merged).get("id").getAsInt()); //$NON-NLS-1$
    }

    @Test
    public void testMergeRewritesIdToNullRequestId()
    {
        String responseA = listProjectsResponse(1, "ProjectA"); //$NON-NLS-1$

        String merged = merge(List.of(responseA), null, true);

        // The ORIGINAL backend id (1) never leaks through, and an id that cannot be told is an explicit
        // "id":null - the member stays on the wire.
        com.google.gson.JsonElement id = Json.parseObject(merged).get("id"); //$NON-NLS-1$
        assertTrue(merged, id != null && id.isJsonNull());
    }

    // ---- skipping one broken/unusable response ----

    @Test
    public void testMergeSkipsAnUnparseableResponse()
    {
        String good = listProjectsResponse(1, "ProjectA"); //$NON-NLS-1$
        String broken = "this is not json"; //$NON-NLS-1$

        String merged = merge(Arrays.asList(good, broken), 1, true);

        assertEquals(List.of("ProjectA"), projectNamesOf(Json.parseObject(merged))); //$NON-NLS-1$
    }

    @Test
    public void testMergeSkipsAJsonRpcErrorResponse()
    {
        String good = listProjectsResponse(1, "ProjectA"); //$NON-NLS-1$
        String errorResponse = JsonRpc.error(-32000, "boom", 2); //$NON-NLS-1$

        String merged = merge(Arrays.asList(good, errorResponse), 1, true);

        assertEquals(List.of("ProjectA"), projectNamesOf(Json.parseObject(merged))); //$NON-NLS-1$
    }

    @Test
    public void testMergeSkipsAToolLevelErrorResponse()
    {
        String good = listProjectsResponse(1, "ProjectA"); //$NON-NLS-1$
        JsonObject result = new JsonObject();
        result.addProperty("isError", true); //$NON-NLS-1$

        String merged = merge(Arrays.asList(good, JsonRpc.result(result, 2)), 1, true);

        assertEquals(List.of("ProjectA"), projectNamesOf(Json.parseObject(merged))); //$NON-NLS-1$
    }

    @Test
    public void aListingThatCameUnderAnHttpFailureIsNotMergedEvenWhenItCarriesProjects()
    {
        // The same test discovery and the workspace check apply: a 5xx is no answer, whatever its body says.
        ProjectListing good = ProjectListing.decode(200, listProjectsResponse(1, "ProjectA")); //$NON-NLS-1$
        ProjectListing failed = ProjectListing.decode(500, listProjectsResponse(2, "ProjectB")); //$NON-NLS-1$
        assertFalse(failed.answered());

        String merged = FanOut.mergeListings(List.of(good, failed), 1, true, true, List.of());

        assertEquals(List.of("ProjectA"), projectNamesOf(Json.parseObject(merged))); //$NON-NLS-1$
    }

    // ---- zero usable responses -> the one refusal form of a tools/call, saying there is no list ----

    @Test
    public void testZeroUsableResponsesYieldsNoBackendsError()
    {
        String text = assertNoProjectList(merge(List.of("garbage", "also garbage"), 7, true), 7); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse("EDTs were asked: " + text, text.contains(FanOut.MSG_NO_BACKENDS)); //$NON-NLS-1$
    }

    @Test
    public void testEmptyResponseListYieldsNoBackendsError()
    {
        String text = assertNoProjectList(merge(List.of(), 1, true), 1);
        assertTrue("no EDT runs: " + text, text.contains(FanOut.MSG_NO_BACKENDS)); //$NON-NLS-1$
    }

    /** Asserts the answer of a fan-out with no list to merge and returns its text. */
    private static String assertNoProjectList(String merged, int expectedId)
    {
        String text = McpTestClient.toolErrorText(merged);
        assertEquals("the id: " + merged, expectedId, //$NON-NLS-1$
            Json.parseObject(merged).get(McpWire.KEY_ID).getAsInt());
        assertTrue("it says there is no list: " + text, text.contains(FanOut.NO_PROJECT_LIST)); //$NON-NLS-1$
        return text;
    }
}
