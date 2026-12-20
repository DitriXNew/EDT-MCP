/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.Rule;
import org.junit.Test;

import com.ditrix.edt.mcp.server.dispatch.McpProtocolHandler;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.SavedToolsAndHistory;
import com.ditrix.edt.mcp.server.TestFrames;
import com.ditrix.edt.mcp.server.protocol.OutputSizeGuard;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** A top-level argument the schema does not declare: refused for a writer, named in the answer of a reader. */
public class UnknownArgumentsTest
{
    private static final String SCHEMA = "{\"type\":\"object\",\"properties\":{\"projectName\":{\"type\":\"string\"}," //$NON-NLS-1$
        + "\"full\":{\"type\":\"boolean\"},\"location\":{\"type\":\"string\"}}}"; //$NON-NLS-1$

    @Rule
    public final SavedToolsAndHistory savedToolsAndHistory = new SavedToolsAndHistory();

    private static Map<String, Object> args(Object... keyValues)
    {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2)
        {
            m.put((String) keyValues[i], keyValues[i + 1]);
        }
        return m;
    }

    @Test
    public void declaredParametersAreNotUnknown()
    {
        assertTrue(UnknownArguments.find("demo", SCHEMA, args("projectName", "P", "full", true)).isEmpty()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(UnknownArguments.find("demo", SCHEMA, null).isEmpty()); //$NON-NLS-1$
    }

    @Test
    public void typoIsFoundInArgumentOrder()
    {
        assertEquals(List.of("ful", "zzz"), //$NON-NLS-1$ //$NON-NLS-2$
            UnknownArguments.find("demo", SCHEMA, args("ful", true, "projectName", "P", "zzz", 1))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
    }

    @Test
    public void metaAndRetiredKeysAreNotUnknown()
    {
        assertTrue(UnknownArguments.find("demo", SCHEMA, args("_meta", Map.of("progressToken", 1))).isEmpty()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(UnknownArguments.find("modify_metadata", SCHEMA, args("template", "x")).isEmpty()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertFalse(UnknownArguments.find("demo", SCHEMA, args("template", "x")).isEmpty()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    public void schemaWithoutPropertiesOrOpenSchemaChecksNothing()
    {
        assertTrue(UnknownArguments.find("demo", "{\"type\":\"object\"}", args("x", 1)).isEmpty()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(UnknownArguments.find("demo", "not json", args("x", 1)).isEmpty()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(UnknownArguments.find("demo", //$NON-NLS-1$
            "{\"properties\":{\"a\":{}},\"additionalProperties\":true}", args("x", 1)).isEmpty()); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(UnknownArguments.find("demo", //$NON-NLS-1$
            "{\"properties\":{\"a\":{}},\"additionalProperties\":false}", args("x", 1)).isEmpty()); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void refusalNamesKeyClosestParameterAndAcceptedList()
    {
        String message = UnknownArguments.refusal("create_project", SCHEMA, List.of("locaton")); //$NON-NLS-1$ //$NON-NLS-2$

        assertTrue(message, message.startsWith("Unknown argument 'locaton' for 'create_project'. " //$NON-NLS-1$
            + McpConstants.NOTHING_RAN));
        assertTrue(message, message.contains("Did you mean 'location' for 'locaton'?")); //$NON-NLS-1$
        assertTrue(message, message.contains("Accepted top-level parameters: projectName, full, location.")); //$NON-NLS-1$
    }

    @Test
    public void noSuggestionWhenNothingIsClose()
    {
        String message = UnknownArguments.refusal("demo", SCHEMA, List.of("qwertyuiop")); //$NON-NLS-1$ //$NON-NLS-2$

        assertFalse(message, message.contains("Did you mean")); //$NON-NLS-1$
    }

    @Test
    public void readOnlyClassificationIsTheAnnotationOne()
    {
        assertTrue(UnknownArguments.isReadOnly(new Stub("get_metadata_details", IMcpTool.ResponseType.JSON, "{}"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(UnknownArguments.isReadOnly(new Stub("create_project", IMcpTool.ResponseType.JSON, "{}"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(UnknownArguments.isReadOnly(new Stub("delete_project", IMcpTool.ResponseType.JSON, "{}"))); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void jsonAnswerGetsIgnoredArgumentsMember()
    {
        String annotated = UnknownArguments.annotate("{\"value\":7}", IMcpTool.ResponseType.JSON, "demo", SCHEMA, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            List.of("ful")); //$NON-NLS-1$
        JsonObject json = JsonParser.parseString(annotated).getAsJsonObject();

        assertEquals(7, json.get("value").getAsInt()); //$NON-NLS-1$
        assertEquals("ful", json.getAsJsonArray(UnknownArguments.MEMBER).get(0).getAsString()); //$NON-NLS-1$
    }

    @Test
    public void markdownAndTextAnswersGetOneWarningLine()
    {
        String markdown = UnknownArguments.annotate("# Title", IMcpTool.ResponseType.MARKDOWN, "demo", SCHEMA, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            List.of("ful")); //$NON-NLS-1$
        assertTrue(markdown, markdown.startsWith("**Warning:** Ignored argument 'ful'")); //$NON-NLS-1$
        assertTrue(markdown, markdown.endsWith("# Title")); //$NON-NLS-1$
        assertTrue(markdown, markdown.contains("**Warning:** Ignored argument 'ful'")); //$NON-NLS-1$
        assertTrue(markdown, markdown.contains("Did you mean 'full' for 'ful'?")); //$NON-NLS-1$

        String text = UnknownArguments.annotate("body", IMcpTool.ResponseType.TEXT, "demo", SCHEMA, List.of("zzz")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertTrue(text, text.contains("Ignored argument 'zzz'")); //$NON-NLS-1$
        assertEquals(text, 1, text.split("Ignored argument", -1).length - 1); //$NON-NLS-1$
    }

    @Test
    public void yamlAnswerStartsWithAYamlCommentWarning()
    {
        String yaml = UnknownArguments.annotate("a: 1\n", IMcpTool.ResponseType.YAML, "demo", SCHEMA, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            List.of("ful")); //$NON-NLS-1$

        assertTrue(yaml, yaml.startsWith("# WARNING: Ignored argument 'ful'")); //$NON-NLS-1$
        assertTrue(yaml, yaml.endsWith("\na: 1\n")); //$NON-NLS-1$
    }

    @Test
    public void imageAnswerIsUnchanged()
    {
        assertEquals("base64data", UnknownArguments.annotate("base64data", IMcpTool.ResponseType.IMAGE, "demo", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            SCHEMA, List.of("ful"))); //$NON-NLS-1$
    }

    @Test
    public void jsonSuccessPayloadOfAMarkdownToolGetsTheMemberNotALine()
    {
        String annotated = UnknownArguments.annotate("{\"success\":true}", IMcpTool.ResponseType.MARKDOWN, "demo", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            SCHEMA, List.of("ful")); //$NON-NLS-1$

        JsonObject json = JsonParser.parseString(annotated).getAsJsonObject();
        assertTrue(json.get("success").getAsBoolean()); //$NON-NLS-1$
        assertEquals("ful", json.getAsJsonArray(UnknownArguments.MEMBER).get(0).getAsString()); //$NON-NLS-1$
        assertFalse(annotated, annotated.contains("Warning")); //$NON-NLS-1$
    }

    @Test
    public void warningSurvivesTheHandlerCapOfAnOversizedAnswer()
    {
        String body = "x".repeat(OutputSizeGuard.MAX_CONTENT_CHARS); //$NON-NLS-1$
        String annotated = UnknownArguments.annotate(body, IMcpTool.ResponseType.MARKDOWN, "demo", SCHEMA, //$NON-NLS-1$
            List.of("ful")); //$NON-NLS-1$
        String capped = OutputSizeGuard.cap(annotated);

        assertTrue(capped.length() <= OutputSizeGuard.MAX_CONTENT_CHARS);
        assertTrue(capped.startsWith("**Warning:** Ignored argument 'ful'")); //$NON-NLS-1$
    }

    @Test
    public void valueValidatorRefusalWinsOverUnknownKeyRefusal()
    {
        McpToolRegistry registry = McpToolRegistry.getInstance();
        registry.clear();
        Stub writer = new Stub("create_project", IMcpTool.ResponseType.JSON, "{\"success\":true}"); //$NON-NLS-1$ //$NON-NLS-2$
        registry.register(writer);

        String response = new McpProtocolHandler().processRequest(callWith("create_project", //$NON-NLS-1$
            "{\"projectName\":\"P\",\"full\":\"notABoolean\",\"zzz\":1}")); //$NON-NLS-1$

        assertFalse(writer.ran);
        assertTrue(response, response.contains("full")); //$NON-NLS-1$
        assertFalse(response, response.contains("Unknown argument")); //$NON-NLS-1$
    }

    @Test
    public void errorPayloadOfAMarkdownToolStaysJson()
    {
        String error = ToolResult.error("boom").toJson(); //$NON-NLS-1$
        String annotated = UnknownArguments.annotate(error, IMcpTool.ResponseType.MARKDOWN, "demo", SCHEMA, //$NON-NLS-1$
            List.of("ful")); //$NON-NLS-1$

        assertTrue(ToolResult.isErrorPayload(annotated));
        assertTrue(annotated, JsonParser.parseString(annotated).getAsJsonObject().has(UnknownArguments.MEMBER));
    }

    // ---- through the handler: refusal before the tool runs, warning on a reader ----------------------------

    @Test
    public void writerWithTypoIsRefusedBeforeItRuns()
    {
        McpToolRegistry registry = McpToolRegistry.getInstance();
        registry.clear();
        Stub writer = new Stub("create_project", IMcpTool.ResponseType.JSON, "{\"success\":true}"); //$NON-NLS-1$ //$NON-NLS-2$
        registry.register(writer);

        String response = new McpProtocolHandler().processRequest(callWith("create_project", //$NON-NLS-1$
            "{\"projectName\":\"P\",\"locaton\":\"/x\"}")); //$NON-NLS-1$
        JsonObject result = JsonParser.parseString(response).getAsJsonObject().getAsJsonObject("result"); //$NON-NLS-1$

        assertFalse("the tool must not run", writer.ran); //$NON-NLS-1$
        assertTrue(result.get("isError").getAsBoolean()); //$NON-NLS-1$
        assertTrue(response, response.contains("Unknown argument 'locaton' for 'create_project'")); //$NON-NLS-1$
        assertTrue(response, response.contains(McpConstants.NOTHING_RAN));
    }

    @Test
    public void writerWithMetaAndDeclaredKeysRuns()
    {
        McpToolRegistry registry = McpToolRegistry.getInstance();
        registry.clear();
        Stub writer = new Stub("create_project", IMcpTool.ResponseType.JSON, "{\"success\":true}"); //$NON-NLS-1$ //$NON-NLS-2$
        registry.register(writer);

        String response = new McpProtocolHandler().processRequest(callWith("create_project", //$NON-NLS-1$
            "{\"projectName\":\"P\",\"location\":\"/x\",\"_meta\":{\"progressToken\":1}}")); //$NON-NLS-1$

        assertTrue(response, writer.ran);
        assertFalse(response, response.contains(UnknownArguments.MEMBER));
    }

    @Test
    public void readerWithTypoRunsAndNamesTheIgnoredKey()
    {
        McpToolRegistry registry = McpToolRegistry.getInstance();
        registry.clear();
        Stub reader = new Stub("get_metadata_details", IMcpTool.ResponseType.JSON, "{\"value\":7}"); //$NON-NLS-1$ //$NON-NLS-2$
        registry.register(reader);

        String response = new McpProtocolHandler().processRequest(callWith("get_metadata_details", //$NON-NLS-1$
            "{\"projectName\":\"P\",\"ful\":true}")); //$NON-NLS-1$
        JsonObject result = JsonParser.parseString(response).getAsJsonObject().getAsJsonObject("result"); //$NON-NLS-1$

        assertTrue(reader.ran);
        assertEquals(7, result.getAsJsonObject("structuredContent").get("value").getAsInt()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("ful", result.getAsJsonObject("structuredContent") //$NON-NLS-1$ //$NON-NLS-2$
            .getAsJsonArray(UnknownArguments.MEMBER).get(0).getAsString());
    }

    @Test
    public void readerWithMarkdownAnswerCarriesTheWarning()
    {
        McpToolRegistry registry = McpToolRegistry.getInstance();
        registry.clear();
        registry.register(new Stub("get_things", IMcpTool.ResponseType.MARKDOWN, "# Things")); //$NON-NLS-1$ //$NON-NLS-2$

        String response = new McpProtocolHandler().processRequest(callWith("get_things", "{\"ful\":true}")); //$NON-NLS-1$ //$NON-NLS-2$

        assertTrue(response, response.contains("Ignored argument 'ful'")); //$NON-NLS-1$
    }

    @Test
    public void readerWithARetiredPathIsRefusedBeforeItRuns()
    {
        McpToolRegistry registry = McpToolRegistry.getInstance();
        registry.clear();
        Stub reader = new Stub("get_metadata_details", IMcpTool.ResponseType.JSON, "{\"value\":7}"); //$NON-NLS-1$ //$NON-NLS-2$
        registry.register(reader);

        String response = new McpProtocolHandler().processRequest(callWith("get_metadata_details", //$NON-NLS-1$
            "{\"projectName\":\"P\",\"modulePaths\":[\"CommonModules/M/Module.bsl\"]}")); //$NON-NLS-1$
        JsonObject result = JsonParser.parseString(response).getAsJsonObject().getAsJsonObject("result"); //$NON-NLS-1$

        assertFalse("the tool must not run unfiltered", reader.ran); //$NON-NLS-1$
        assertTrue(result.get("isError").getAsBoolean()); //$NON-NLS-1$
        assertTrue(response, response.contains("Unknown argument 'modulePaths' for 'get_metadata_details'")); //$NON-NLS-1$
        assertTrue(response, response.contains(RetiredPathArguments.ADVICE.strip()));
    }

    @Test
    public void activeEditorReaderWithATypoAndNoFqnIsRefused()
    {
        McpToolRegistry registry = McpToolRegistry.getInstance();
        registry.clear();
        EditorStub reader = new EditorStub();
        registry.register(reader);

        String response = new McpProtocolHandler().processRequest(callWith("get_metadata_details", //$NON-NLS-1$
            "{\"projectName\":\"P\",\"fgn\":\"CommonForm.F\"}")); //$NON-NLS-1$

        assertFalse("without fqn the tool would read the active editor", reader.ran); //$NON-NLS-1$
        assertTrue(response, response.contains("Unknown argument 'fgn'")); //$NON-NLS-1$
        assertFalse(response, response.contains(RetiredPathArguments.ADVICE.strip()));

        String named = new McpProtocolHandler().processRequest(callWith("get_metadata_details", //$NON-NLS-1$
            "{\"projectName\":\"P\",\"fqn\":\"CommonForm.F\",\"ful\":true}")); //$NON-NLS-1$
        assertTrue("a call that names its form runs: " + named, reader.ran); //$NON-NLS-1$
        assertTrue(named, named.contains(UnknownArguments.MEMBER));
    }

    private static String callWith(String tool, String arguments)
    {
        return TestFrames.request("1", "tools/call", "{\"name\":\"" + tool + "\",\"arguments\":" + arguments + "}"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
    }

    private static final class EditorStub implements IMcpTool, ActiveEditorFallback
    {
        boolean ran;

        @Override
        public String getName() { return "get_metadata_details"; } //$NON-NLS-1$

        @Override
        public String getDescription() { return "stub"; } //$NON-NLS-1$

        @Override
        public String getInputSchema()
        {
            return "{\"type\":\"object\",\"properties\":{\"projectName\":{\"type\":\"string\"}," //$NON-NLS-1$
                + "\"fqn\":{\"type\":\"string\"}}}"; //$NON-NLS-1$
        }

        @Override
        public ResponseType getResponseType() { return ResponseType.JSON; }

        @Override
        public String execute(Map<String, String> params)
        {
            ran = true;
            return "{\"value\":1}"; //$NON-NLS-1$
        }
    }

    private static final class Stub implements IMcpTool
    {
        private final String name;
        private final ResponseType type;
        private final String payload;
        boolean ran;

        Stub(String name, ResponseType type, String payload)
        {
            this.name = name;
            this.type = type;
            this.payload = payload;
        }

        @Override
        public String getName() { return name; }

        @Override
        public String getDescription() { return "stub"; } //$NON-NLS-1$

        @Override
        public String getInputSchema() { return SCHEMA; }

        @Override
        public ResponseType getResponseType() { return type; }

        @Override
        public String execute(Map<String, String> params)
        {
            ran = true;
            return payload;
        }
    }
}
