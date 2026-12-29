/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.Test;

import com.ditrix.edt.mcp.server.protocol.ToolArgumentValidator;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.tools.IMcpTool.ResponseType;
import com.ditrix.edt.mcp.server.tools.UnknownArguments;
import com.ditrix.edt.mcp.server.utils.ModuleAddressSchema;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Tests for {@link SearchInCodeTool}.
 * <p>
 * Covers tool metadata, the input schema, the pure {@code getResultFileName}
 * sanitiser, and the argument-validation branches (projectName, query, outputMode)
 * that return before the first {@code ProjectContext.of(...)} →
 * {@code ResourcesPlugin.getWorkspace()} access (the EDT boundary). The regex-compile,
 * unknown-metadataType and actual file-scan paths run AFTER that boundary and need a
 * live project, so they are covered by the E2E suite, not here.
 */
public class SearchInCodeToolTest
{
    @Test
    public void testName()
    {
        assertEquals("search_in_code", new SearchInCodeTool().getName()); //$NON-NLS-1$
    }

    @Test
    public void testNameConstant()
    {
        assertEquals(SearchInCodeTool.NAME, new SearchInCodeTool().getName());
    }

    @Test
    public void testResponseTypeMarkdown()
    {
        assertEquals(ResponseType.MARKDOWN, new SearchInCodeTool().getResponseType());
    }

    @Test
    public void testDescriptionNotEmpty()
    {
        String desc = new SearchInCodeTool().getDescription();
        assertNotNull(desc);
        assertTrue(desc.length() > 0);
    }

    @Test
    public void testSchemaDeclaresParameters()
    {
        String schema = new SearchInCodeTool().getInputSchema();
        assertNotNull(schema);
        assertTrue(schema.contains("\"projectName\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"query\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"outputMode\"")); //$NON-NLS-1$
    }

    @Test
    public void testSchemaDeclaresAllOptionalParameters()
    {
        String schema = new SearchInCodeTool().getInputSchema();
        assertTrue("schema must declare caseSensitive", schema.contains("\"caseSensitive\"")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("schema must declare isRegex", schema.contains("\"isRegex\"")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("schema must declare fullScan", schema.contains("\"fullScan\"")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("schema must declare limit", schema.contains("\"limit\"")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("schema must declare offset", schema.contains("\"offset\"")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("schema must declare the deprecated maxResults alias", //$NON-NLS-1$
            schema.contains("\"maxResults\"")); //$NON-NLS-1$
        assertTrue("schema must declare contextLines", schema.contains("\"contextLines\"")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(schema.contains("\"objects\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"objectFqns\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"moduleTypes\"")); //$NON-NLS-1$
        assertTrue("schema must declare metadataType", schema.contains("\"metadataType\"")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(schema.contains("\"includeTextTemplates\"")); //$NON-NLS-1$
        assertTrue("schema must declare waitSeconds", schema.contains("\"waitSeconds\"")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testTheModuleTypesAreTheSharedVocabularyInBothLanguages()
    {
        String schema = new SearchInCodeTool().getInputSchema();
        JsonObject moduleTypes = JsonParser.parseString(schema).getAsJsonObject()
            .getAsJsonObject("properties").getAsJsonObject("moduleTypes"); //$NON-NLS-1$ //$NON-NLS-2$
        // Plain strings: an enum would make the argument validator refuse the Russian names the reader accepts.
        assertNull(moduleTypes.getAsJsonObject("items").get("enum")); //$NON-NLS-1$ //$NON-NLS-2$
        String description = moduleTypes.get("description").getAsString(); //$NON-NLS-1$
        for (String token : ModuleAddressSchema.moduleTypes())
        {
            assertTrue(description, description.contains(token));
        }
        Map<String, Object> russian = Map.of("projectName", "P", "query", "x", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "moduleTypes", List.of("\u041c\u043e\u0434\u0443\u043b\u044c\u041c\u0435\u043d\u0435\u0434\u0436\u0435\u0440\u0430", "ObjectModule")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertNull(ToolArgumentValidator.validate(SearchInCodeTool.NAME, schema, russian));
        // An unknown kind passes the validator and is refused by the reader, naming the vocabulary.
        assertNull(ToolArgumentValidator.validate(SearchInCodeTool.NAME, schema,
            Map.of("projectName", "P", "query", "x", "moduleTypes", List.of("Bogus")))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
    }

    @Test
    public void testFormerPathParametersAreUnknownAndNotRead()
    {
        for (IMcpTool tool : List.<IMcpTool> of(new SearchInCodeTool(), new SearchInDcsTool()))
        {
            String schema = tool.getInputSchema();
            assertFalse(schema, schema.contains("\"fileMask\"")); //$NON-NLS-1$
            Map<String, Object> arguments = new LinkedHashMap<>();
            arguments.put("projectName", "P"); //$NON-NLS-1$ //$NON-NLS-2$
            arguments.put("query", "x"); //$NON-NLS-1$ //$NON-NLS-2$
            arguments.put("fileMask", "CommonModules/Calc"); //$NON-NLS-1$ //$NON-NLS-2$
            arguments.put("modulePath", "CommonModules/Calc/Module.bsl"); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals(tool.getName(), List.of("fileMask", "modulePath"), //$NON-NLS-1$ //$NON-NLS-2$
                UnknownArguments.find(tool.getName(), schema, arguments));
            assertTrue(tool.getName() + " is read-only: it runs and names the ignored keys", //$NON-NLS-1$
                UnknownArguments.isReadOnly(tool));
        }
    }

    @Test
    public void testARegexWithoutAFullScanIsRefusedBeforeWorkspaceAccess()
    {
        String result = new SearchInCodeTool().execute(Map.of("projectName", "P", "query", "x", "isRegex", "true")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
        assertTrue(result, result.contains("isRegex=true requires fullScan=true")); //$NON-NLS-1$
        assertTrue(result, result.contains("set isRegex=false")); //$NON-NLS-1$
        assertTrue(result, result.contains("\"success\":false")); //$NON-NLS-1$
    }

    @Test
    public void testTextTemplatesRejectRegexBeforeWorkspaceAccess()
    {
        String result = new SearchInCodeTool().execute(Map.of(
            "projectName", "P", "query", "x", "includeTextTemplates", "true", "isRegex", "true")); //$NON-NLS-1$
        assertTrue(result, result.contains("includeTextTemplates=true requires literal search")); //$NON-NLS-1$
        assertTrue(result, result.contains("set isRegex=false")); //$NON-NLS-1$
        assertTrue(result, result.contains("includeTextTemplates=false")); //$NON-NLS-1$
        assertTrue(result, result.contains("\"success\":false")); //$NON-NLS-1$
    }

    @Test
    public void testCommonTemplatesRequiresOptInBeforeWorkspaceAccessInEveryMode()
    {
        for (String mode : java.util.List.of("full", "lines", "count", "files"))
        {
            for (String type : java.util.List.of("commonTemplates", "COMMONTEMPLATES"))
            {
                for (boolean explicitFalse : java.util.List.of(false, true))
                {
                    Map<String, String> params = new HashMap<>(Map.of("projectName", "P", "query", "x",
                        "metadataType", type, "outputMode", mode));
                    if (explicitFalse)
                    {
                        params.put("includeTextTemplates", "false");
                    }
                    String result = new SearchInCodeTool().execute(params);
                    assertTrue(result, result.contains("metadataType='" + type + "'"));
                    assertTrue(result, result.contains("Set includeTextTemplates=true"));
                    assertTrue(result, result.contains("isRegex=false"));
                    assertTrue(result, result.contains("\"success\":false"));
                }
            }
        }
    }

    @Test
    public void testTemplateScopeAndRegexConstraintSurviveSchemaCompaction()
    {
        com.google.gson.JsonElement schema = com.google.gson.JsonParser
            .parseString(new SearchInCodeTool().getInputSchema());
        String compact = com.ditrix.edt.mcp.server.protocol.InputSchemaCompactor
            .compact(SearchInCodeTool.NAME, schema).getAsJsonObject()
            .getAsJsonObject("properties").getAsJsonObject("includeTextTemplates") //$NON-NLS-1$ //$NON-NLS-2$
            .get("description").getAsString(); //$NON-NLS-1$
        assertTrue(compact, compact.contains("default: false")); //$NON-NLS-1$
        assertTrue(compact, compact.contains("requires isRegex=false")); //$NON-NLS-1$
        assertTrue(compact, compact.contains("Required for metadataType=commonTemplates"));
        assertTrue(compact, compact.contains("256 KiB/template, 4 MiB total")); //$NON-NLS-1$
    }

    @Test
    public void testSchemaRequiresProjectNameAndQuery()
    {
        String schema = new SearchInCodeTool().getInputSchema();
        int requiredIdx = schema.indexOf("\"required\""); //$NON-NLS-1$
        assertTrue("schema must declare a required array", requiredIdx >= 0); //$NON-NLS-1$
        String tail = schema.substring(requiredIdx);
        assertTrue("projectName must be required", tail.contains("\"projectName\"")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("query must be required", tail.contains("\"query\"")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testOutputModeEnumDeclaresAllModes()
    {
        // The outputMode enum pins the vocabulary the validation branch accepts.
        String schema = new SearchInCodeTool().getInputSchema();
        assertTrue("outputMode enum must offer 'full'", schema.contains("\"full\"")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("outputMode enum must offer 'count'", schema.contains("\"count\"")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("outputMode enum must offer 'files'", schema.contains("\"files\"")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testOutputModeEnumDeclaresLines()
    {
        java.util.Set<String> modes = new java.util.TreeSet<>();
        for (com.google.gson.JsonElement element : com.google.gson.JsonParser
            .parseString(new SearchInCodeTool().getInputSchema()).getAsJsonObject()
            .getAsJsonObject("properties").getAsJsonObject("outputMode").getAsJsonArray("enum")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            modes.add(element.getAsString());
        }
        assertEquals(new java.util.TreeSet<>(java.util.Set.of("full", "lines", "count", "files")), modes); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    }

    @Test
    public void testInvalidOutputModeErrorNamesLines()
    {
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "P"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("query", "x"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("outputMode", "sideways"); //$NON-NLS-1$ //$NON-NLS-2$
        String result = new SearchInCodeTool().execute(params);
        assertTrue(result, result.contains("outputMode must be 'full', 'lines', 'count', or 'files'")); //$NON-NLS-1$
    }

    @Test
    public void testDescriptionSteersToGuide()
    {
        String desc = new SearchInCodeTool().getDescription();
        assertTrue("description must point to the on-demand guide", //$NON-NLS-1$
            desc.contains("get_tool_guide('search_in_code')")); //$NON-NLS-1$
    }

    // ==================== getResultFileName (pure sanitiser, no workspace) ====================

    @Test
    public void testResultFileNameDefaultsWhenQueryAbsent()
    {
        Map<String, String> params = new HashMap<>();
        assertEquals("search-results.md", new SearchInCodeTool().getResultFileName(params)); //$NON-NLS-1$
    }

    @Test
    public void testResultFileNameDefaultsWhenQueryEmpty()
    {
        Map<String, String> params = new HashMap<>();
        params.put("query", ""); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("search-results.md", new SearchInCodeTool().getResultFileName(params)); //$NON-NLS-1$
    }

    @Test
    public void testResultFileNameSanitisesAndLowercases()
    {
        // Non-alphanumeric chars become '-', and the whole name is lowercased.
        Map<String, String> params = new HashMap<>();
        params.put("query", "Foo Bar.Baz()"); //$NON-NLS-1$ //$NON-NLS-2$
        String name = new SearchInCodeTool().getResultFileName(params);
        assertEquals("search-foo-bar-baz--.md", name); //$NON-NLS-1$
    }

    @Test
    public void testResultFileNameKeepsCyrillic()
    {
        // Cyrillic (Ѐ-ӿ) is preserved by the sanitiser; only the casing changes.
        Map<String, String> params = new HashMap<>();
        params.put("query", "Справочник"); // "Справочник" //$NON-NLS-1$ //$NON-NLS-2$
        String name = new SearchInCodeTool().getResultFileName(params);
        assertTrue("filename must keep the lowercased Cyrillic token", //$NON-NLS-1$
            name.contains("справочник")); // "справочник" //$NON-NLS-1$
        assertTrue(name.startsWith("search-")); //$NON-NLS-1$
        assertTrue(name.endsWith(".md")); //$NON-NLS-1$
    }

    @Test
    public void testResultFileNameTruncatesLongQueryToForty()
    {
        // The sanitised middle is capped at 40 chars (before the search-/.md wrapping).
        StringBuilder q = new StringBuilder();
        for (int i = 0; i < 60; i++)
        {
            q.append('a');
        }
        Map<String, String> params = new HashMap<>();
        params.put("query", q.toString()); //$NON-NLS-1$
        String name = new SearchInCodeTool().getResultFileName(params);
        // "search-" (7) + 40 sanitised chars + ".md" (3) == 50.
        assertEquals(50, name.length());
        assertTrue(name.startsWith("search-")); //$NON-NLS-1$
        assertTrue(name.endsWith(".md")); //$NON-NLS-1$
    }

    @Test
    public void testGuideHoldsMigratedDetail()
    {
        String guide = new SearchInCodeTool().getGuide();
        assertNotNull(guide);
        assertTrue(guide.length() > 0);
        // Exhaustive detail moved out of description/schema lives here now.
        assertTrue(guide.contains("metadataType")); //$NON-NLS-1$
        assertTrue(guide.contains("outputMode")); //$NON-NLS-1$
        assertTrue(guide.contains("dialect")); //$NON-NLS-1$
    }

    // ==================== Argument validation (no live workspace needed) ====================

    @Test
    public void testMissingProjectName()
    {
        Map<String, String> params = new HashMap<>();
        params.put("query", "Foo"); //$NON-NLS-1$ //$NON-NLS-2$
        String result = new SearchInCodeTool().execute(params);
        assertTrue(result.contains("projectName is required")); //$NON-NLS-1$
    }

    @Test
    public void testMissingQuery()
    {
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "MyProject"); //$NON-NLS-1$ //$NON-NLS-2$
        String result = new SearchInCodeTool().execute(params);
        assertTrue(result.contains("query is required")); //$NON-NLS-1$
    }

    @Test
    public void testInvalidOutputMode()
    {
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "MyProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("query", "Foo"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("outputMode", "sideways"); //$NON-NLS-1$ //$NON-NLS-2$
        String result = new SearchInCodeTool().execute(params);
        assertTrue(result.contains("outputMode must be")); //$NON-NLS-1$
    }

    @Test
    public void testInvalidOutputModeIsCaseInsensitiveStillRejected()
    {
        // The mode is lowercased before the membership check, so an uppercased
        // unknown value is rejected by the same branch (not silently accepted).
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "MyProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("query", "Foo"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("outputMode", "SIDEWAYS"); //$NON-NLS-1$ //$NON-NLS-2$
        String result = new SearchInCodeTool().execute(params);
        assertTrue(result.contains("outputMode must be")); //$NON-NLS-1$
    }

    @Test
    public void testMissingProjectNameWinsOverInvalidOutputMode()
    {
        // requireArguments runs before the outputMode validation: the missing
        // projectName error is reported even when outputMode is also invalid.
        Map<String, String> params = new HashMap<>();
        params.put("query", "Foo"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("outputMode", "sideways"); //$NON-NLS-1$ //$NON-NLS-2$
        String result = new SearchInCodeTool().execute(params);
        assertTrue(result.contains("projectName is required")); //$NON-NLS-1$
        assertFalse("argument validation must precede outputMode validation", //$NON-NLS-1$
            result.contains("outputMode must be")); //$NON-NLS-1$
    }

    @Test
    public void testMissingQueryWinsOverInvalidOutputMode()
    {
        // projectName present, query missing, outputMode invalid: the query-required
        // guard fires first (it is checked before the outputMode membership test).
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "MyProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("outputMode", "sideways"); //$NON-NLS-1$ //$NON-NLS-2$
        String result = new SearchInCodeTool().execute(params);
        assertTrue(result.contains("query is required")); //$NON-NLS-1$
        assertFalse(result.contains("outputMode must be")); //$NON-NLS-1$
    }

    @Test
    public void testNullParamsMissingProjectName()
    {
        // Null-safe extraction: a null map yields the projectName-required error,
        // never an NPE, and never reaches the workspace.
        String result = new SearchInCodeTool().execute(null);
        assertNotNull(result);
        assertTrue(result.contains("projectName is required")); //$NON-NLS-1$
    }
}
