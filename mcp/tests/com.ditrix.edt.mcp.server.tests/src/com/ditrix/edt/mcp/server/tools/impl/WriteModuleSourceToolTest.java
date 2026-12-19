/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 Diversus23 (https://github.com/Diversus23)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.*;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IResource;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import com.ditrix.edt.mcp.server.tools.IMcpTool.ResponseType;
import com.ditrix.edt.mcp.server.utils.AdoptedModuleState;
import com.ditrix.edt.mcp.server.utils.AdoptedModuleStateTestFixtures;
import com.ditrix.edt.mcp.server.utils.BuildUtils;
import com.ditrix.edt.mcp.server.utils.ContentHash;
import com.ditrix.edt.mcp.server.utils.ModuleMarkers;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Tests for {@link WriteModuleSourceTool}.
 * <p>
 * Tests cover: tool metadata, parameter validation, mode validation,
 * path traversal protection, .bsl extension check, modulePath resolution
 * from objectName + moduleType (including CommonForm/CommonCommand special cases),
 * searchReplace oldSource validation, and result file name generation.
 * <p>
 * Note: tests that require Eclipse workspace (actual file I/O, searchReplace content matching)
 * are not included as they need a running Eclipse runtime. Those are covered by E2E tests.
 */
public class WriteModuleSourceToolTest
{
    @Test
    public void deleteModuleRequiresExpectedHashBeforeProjectLookup()
    {
        String result = new WriteModuleSourceTool().execute(Map.of(
            "projectName", "Probe", "modulePath", "Catalogs/X/ObjectModule.bsl", "mode", "deleteModule"));
        assertTrue(result, result.contains("expectedHash is required for mode=deleteModule"));
    }

    @Test
    public void deleteModuleCannotWriteOrForceAnEdit()
    {
        for (Map.Entry<String, String> extra : Map.of("source", "", "overwrite", "true",
            "methodNames", "[\"Test\"]", "skipSyntaxCheck", "true").entrySet())
        {
            Map<String, String> args = new HashMap<>(Map.of("projectName", "Probe", "mode", "deleteModule",
                "modulePath", "Catalogs/X/ObjectModule.bsl", "expectedHash", ContentHash.of("")));
            args.put(extra.getKey(), extra.getValue());
            String result = new WriteModuleSourceTool().execute(args);
            assertTrue(result, result.contains("takes a module address and expectedHash only"));
        }
    }

    // ==================== Tool metadata ====================

    @Test
    public void testName()
    {
        WriteModuleSourceTool tool = new WriteModuleSourceTool();
        assertEquals("write_module_source", tool.getName()); //$NON-NLS-1$
    }

    @Test
    public void testResponseType()
    {
        WriteModuleSourceTool tool = new WriteModuleSourceTool();
        assertEquals(ResponseType.MARKDOWN, tool.getResponseType());
    }

    @Test
    public void testDescriptionNotEmpty()
    {
        WriteModuleSourceTool tool = new WriteModuleSourceTool();
        assertNotNull(tool.getDescription());
        assertFalse(tool.getDescription().isEmpty());
    }

    @Test
    public void testTheWireExpectedHashNamesExactlyTheModesThatRequireIt()
    {
        JsonObject properties = com.ditrix.edt.mcp.server.protocol.InputSchemaCompactor.compact(
            WriteModuleSourceTool.NAME, JsonParser.parseString(new WriteModuleSourceTool().getInputSchema()))
            .getAsJsonObject().getAsJsonObject("properties"); //$NON-NLS-1$
        assertEquals("Lost-update guard: the hash from the read that produced your edit; a module changed since is " //$NON-NLS-1$
            + "refused. Required for replaceMethod, insertBefore, insertAfter, deleteMethods, deleteModule.", //$NON-NLS-1$
            properties.getAsJsonObject("expectedHash").get("description").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        for (String mode : new String[] {"replaceMethod", "insertBefore", "insertAfter", "deleteMethods", "deleteModule"}) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        {
            Map<String, String> params = new HashMap<>();
            params.put("projectName", "NoSuchProjectHashProbe"); //$NON-NLS-1$ //$NON-NLS-2$
            params.put("modulePath", "CommonModules/Calc/Module.bsl"); //$NON-NLS-1$ //$NON-NLS-2$
            params.put("mode", mode); //$NON-NLS-1$
            if (mode.startsWith("delete")) //$NON-NLS-1$
            {
                if ("deleteMethods".equals(mode)) //$NON-NLS-1$
                {
                    params.put("methodNames", "[\"Add\"]"); //$NON-NLS-1$ //$NON-NLS-2$
                }
            }
            else
            {
                params.put("methodName", "Add"); //$NON-NLS-1$ //$NON-NLS-2$
                params.put("source", "Procedure X()\nEndProcedure"); //$NON-NLS-1$ //$NON-NLS-2$
            }
            String result = new WriteModuleSourceTool().execute(params);
            assertTrue(mode + ": " + result, result.contains("expectedHash is required for mode=" + mode)); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    @Test
    public void testDescriptionContainsConditionalSearchFirstNudge()
    {
        String sentence = "Look for an existing method first: semantic_search when its index is ready, else search_in_code."; //$NON-NLS-1$
        String description = new WriteModuleSourceTool().getDescription();
        assertTrue(description.contains(sentence));
        assertEquals(description.indexOf(sentence), description.lastIndexOf(sentence));
    }

    @Test
    public void testDescriptionMatchesToolsListGolden() throws Exception
    {
        Path root = Path.of(System.getProperty("user.dir")).toAbsolutePath(); //$NON-NLS-1$
        Path relative = Path.of("tests/e2e/tools_list.golden.json"); //$NON-NLS-1$
        while (root != null && !Files.isRegularFile(root.resolve(relative)))
        {
            root = root.getParent();
        }
        assertNotNull("Repository root with tools/list golden", root); //$NON-NLS-1$
        WriteModuleSourceTool tool = new WriteModuleSourceTool();
        var golden = JsonParser.parseString(Files.readString(root.resolve(relative))).getAsJsonArray();
        for (var entry : golden)
        {
            JsonObject item = entry.getAsJsonObject();
            if (tool.getName().equals(item.get("name").getAsString())) //$NON-NLS-1$
            {
                assertEquals(item.get("description").getAsString(), tool.getDescription()); //$NON-NLS-1$
                return;
            }
        }
        fail("Missing write_module_source in tools/list golden"); //$NON-NLS-1$
    }

    /**
     * The central XOR rule must stay discoverable upfront from the slimmed
     * description (the modulePath/objectName mutual exclusion drives tool selection).
     * The full conditional-requiredness contract now lives in the on-demand guide
     * (see {@link #testGuideDocumentsConditionalRules}), so the always-loaded
     * description stays short.
     */
    @Test
    public void testDescriptionDocumentsXorRule()
    {
        WriteModuleSourceTool tool = new WriteModuleSourceTool();
        String desc = tool.getDescription();
        // XOR pair is named (the central rule that drives selection).
        assertTrue(new WriteModuleSourceTool().getGuide().contains("modulePath")); //$NON-NLS-1$
        assertTrue(new WriteModuleSourceTool().getGuide().contains("objectName")); //$NON-NLS-1$
        assertTrue(new WriteModuleSourceTool().getGuide().contains("mutually exclusive")); //$NON-NLS-1$
        // The closing pointer steers to the on-demand guide for the full detail.
        assertTrue(desc.contains("get_tool_guide")); //$NON-NLS-1$
    }

    /**
     * The exhaustive per-parameter detail (the conditional-requiredness contract,
     * the lost-update guards, the mode semantics) moved OUT of the always-loaded
     * description/schema and INTO the on-demand guide. Assert it is non-empty and
     * still carries the conditional params and their conditions, proving the detail
     * moved rather than vanished.
     */
    @Test
    public void testGuideDocumentsConditionalRules()
    {
        WriteModuleSourceTool tool = new WriteModuleSourceTool();
        String guide = tool.getGuide();
        assertNotNull(guide);
        assertFalse(guide.isEmpty());
        // Each conditional param is documented with its condition in the guide.
        assertTrue(guide.contains("moduleType")); //$NON-NLS-1$
        assertTrue(guide.contains("oldSource")); //$NON-NLS-1$
        assertTrue(guide.contains("formName")); //$NON-NLS-1$
        assertTrue(guide.contains("commandName")); //$NON-NLS-1$
        // The lost-update and mode detail migrated too.
        assertTrue(guide.contains("expectedHash")); //$NON-NLS-1$
        assertTrue(guide.contains("searchReplace")); //$NON-NLS-1$
    }

    @Test
    public void testInputSchemaContainsRequiredParameters()
    {
        WriteModuleSourceTool tool = new WriteModuleSourceTool();
        String schema = tool.getInputSchema();

        assertNotNull(schema);
        assertTrue(schema.contains("\"projectName\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"modulePath\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"objectName\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"moduleType\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"source\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"oldSource\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"mode\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"methodName\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"formName\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"commandName\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"skipSyntaxCheck\"")); //$NON-NLS-1$
        // Lost-update guard params for mode=replace over an existing module.
        assertTrue(schema.contains("\"expectedSource\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"overwrite\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"expectedHash\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"replaceMethod\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"insertBefore\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"insertAfter\"")); //$NON-NLS-1$
        // The new params are OPTIONAL. source is not required either since #978: a copy (fromModulePath) and
        // mode=deleteMethods take none, so projectName alone is required.
        assertTrue(schema.contains("\"required\":[\"projectName\"]")); //$NON-NLS-1$
    }

    @Test
    public void testInputSchemaDoesNotContainLineParams()
    {
        WriteModuleSourceTool tool = new WriteModuleSourceTool();
        String schema = tool.getInputSchema();

        // Line-based params should not be present
        assertFalse(schema.contains("\"line\"")); //$NON-NLS-1$
        assertFalse(schema.contains("\"lineFrom\"")); //$NON-NLS-1$
        assertFalse(schema.contains("\"lineTo\"")); //$NON-NLS-1$
    }

    // ==================== Result file name ====================

    @Test
    public void testResultFileNameWithModulePath()
    {
        WriteModuleSourceTool tool = new WriteModuleSourceTool();
        Map<String, String> params = new HashMap<>();
        params.put("modulePath", "Documents/MyDoc/ObjectModule.bsl"); //$NON-NLS-1$ //$NON-NLS-2$

        String fileName = tool.getResultFileName(params);
        assertEquals("write-documents-mydoc-objectmodule.bsl.md", fileName); //$NON-NLS-1$
    }

    @Test
    public void testResultFileNameWithoutModulePath()
    {
        WriteModuleSourceTool tool = new WriteModuleSourceTool();
        Map<String, String> params = new HashMap<>();

        String fileName = tool.getResultFileName(params);
        assertEquals("write-module-source.md", fileName); //$NON-NLS-1$
    }

    // ==================== Required parameter validation ====================

    @Test
    public void testExecuteMissingProjectName()
    {
        WriteModuleSourceTool tool = new WriteModuleSourceTool();
        Map<String, String> params = new HashMap<>();
        params.put("source", "x = 1;"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("modulePath", "Documents/MyDoc/ObjectModule.bsl"); //$NON-NLS-1$ //$NON-NLS-2$

        String result = tool.execute(params);
        assertTrue(result.contains("projectName is required")); //$NON-NLS-1$
    }

    @Test
    public void testExecuteEmptyProjectName()
    {
        WriteModuleSourceTool tool = new WriteModuleSourceTool();
        Map<String, String> params = new HashMap<>();
        params.put("projectName", ""); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("source", "x = 1;"); //$NON-NLS-1$ //$NON-NLS-2$

        String result = tool.execute(params);
        assertTrue(result.contains("projectName is required")); //$NON-NLS-1$
    }

    @Test
    public void testExecuteMissingSource()
    {
        WriteModuleSourceTool tool = new WriteModuleSourceTool();
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "TestProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("modulePath", "Documents/MyDoc/ObjectModule.bsl"); //$NON-NLS-1$ //$NON-NLS-2$

        String result = tool.execute(params);
        assertTrue(result.contains("source is required")); //$NON-NLS-1$
    }

    @Test
    public void testExecuteMissingBothModulePathAndObjectName()
    {
        WriteModuleSourceTool tool = new WriteModuleSourceTool();
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "TestProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("source", "x = 1;"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("oldSource", "old"); //$NON-NLS-1$ //$NON-NLS-2$

        String result = tool.execute(params);
        assertTrue(result.contains("either modulePath or objectName is required")); //$NON-NLS-1$
    }

    // ============= XOR / conditional-requiredness (one precise error each) =============
    // A flat Map schema cannot express XOR, so each violation must return ONE error
    // naming the exact conflicting/missing param. Substrings stay delimiter-free per
    // the Gson HTML-escape contract (no < > & = or apostrophe), which Gson would
    // unicode-escape in the JSON error payload.

    @Test
    public void testExecuteBothModulePathAndObjectName()
    {
        // Both targeting params given — the XOR is violated; the error must name BOTH.
        WriteModuleSourceTool tool = new WriteModuleSourceTool();
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "TestProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("source", "x = 1;"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("modulePath", "Documents/MyDoc/ObjectModule.bsl"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("objectName", "Document.MyDoc"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("mode", "replace"); //$NON-NLS-1$ //$NON-NLS-2$

        String result = tool.execute(params);
        assertTrue("both modulePath and objectName must be rejected", //$NON-NLS-1$
            result.contains("mutually exclusive")); //$NON-NLS-1$
        assertTrue(result.contains("modulePath")); //$NON-NLS-1$
        assertTrue(result.contains("objectName")); //$NON-NLS-1$
    }

    @Test
    public void testExecuteModuleTypeWithModulePath()
    {
        // moduleType decorates objectName resolution only — with an explicit
        // modulePath it is meaningless and was silently ignored; now it is rejected
        // with a precise error naming moduleType.
        WriteModuleSourceTool tool = new WriteModuleSourceTool();
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "TestProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("source", "x = 1;"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("modulePath", "Documents/MyDoc/ObjectModule.bsl"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("moduleType", "ManagerModule"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("mode", "replace"); //$NON-NLS-1$ //$NON-NLS-2$

        String result = tool.execute(params);
        assertTrue("moduleType with modulePath must be rejected", //$NON-NLS-1$
            result.contains("moduleType applies only with objectName")); //$NON-NLS-1$
    }

    @Test
    public void testExecuteSearchReplaceMissingOldSourceConditional()
    {
        // oldSource is conditionally required ONLY for mode=searchReplace; the error
        // names oldSource and the mode that needs it.
        WriteModuleSourceTool tool = new WriteModuleSourceTool();
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "TestProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("source", "x = 1;"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("modulePath", "Documents/MyDoc/ObjectModule.bsl"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("mode", "searchReplace"); //$NON-NLS-1$ //$NON-NLS-2$

        String result = tool.execute(params);
        assertTrue(result.contains("oldSource is required for searchReplace")); //$NON-NLS-1$
    }

    @Test
    public void testExecuteFormModuleMissingFormNameConditional()
    {
        // formName is conditionally required ONLY for moduleType=FormModule; the error
        // names formName and the moduleType that needs it.
        WriteModuleSourceTool tool = new WriteModuleSourceTool();
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "TestProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("source", "x = 1;"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("objectName", "Document.MyDoc"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("moduleType", "FormModule"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("mode", "replace"); //$NON-NLS-1$ //$NON-NLS-2$

        String result = tool.execute(params);
        // Names the exact missing param + its moduleType condition. "FormModule"
        // appears verbatim (no delimiter chars); the surrounding message has no
        // < > & = or apostrophe so it survives Gson HTML-escaping intact.
        assertTrue(result.contains("formName is required")); //$NON-NLS-1$
        assertTrue(result.contains("FormModule")); //$NON-NLS-1$
    }

    @Test
    public void testExecuteCommandModuleMissingCommandNameConditional()
    {
        // commandName is conditionally required ONLY for moduleType=CommandModule.
        WriteModuleSourceTool tool = new WriteModuleSourceTool();
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "TestProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("source", "x = 1;"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("objectName", "Document.MyDoc"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("moduleType", "CommandModule"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("mode", "replace"); //$NON-NLS-1$ //$NON-NLS-2$

        String result = tool.execute(params);
        assertTrue(result.contains("commandName is required")); //$NON-NLS-1$
        assertTrue(result.contains("CommandModule")); //$NON-NLS-1$
    }

    @Test
    public void testExecuteBothModulePathAndObjectNameReturnsStructuredError()
    {
        // The XOR-conflict error reaches the client through the structured contract,
        // not a bare string or "Error:" prefix.
        WriteModuleSourceTool tool = new WriteModuleSourceTool();
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "TestProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("source", "x = 1;"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("modulePath", "Documents/MyDoc/ObjectModule.bsl"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("objectName", "Document.MyDoc"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("mode", "replace"); //$NON-NLS-1$ //$NON-NLS-2$

        String result = tool.execute(params);
        assertTrue("expected a structured JSON error object, got: " + result, //$NON-NLS-1$
            result.startsWith("{")); //$NON-NLS-1$
        assertTrue(result.contains("\"success\":false")); //$NON-NLS-1$
        assertFalse(result.startsWith("Error:")); //$NON-NLS-1$
    }

    // ==================== Source length limit ====================

    @Test
    public void testExecuteSourceTooLong()
    {
        WriteModuleSourceTool tool = new WriteModuleSourceTool();
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "TestProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("modulePath", "Documents/MyDoc/ObjectModule.bsl"); //$NON-NLS-1$ //$NON-NLS-2$

        // Create source exceeding 500000 chars
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 500_001; i++)
        {
            sb.append('x');
        }
        params.put("source", sb.toString()); //$NON-NLS-1$

        String result = tool.execute(params);
        assertTrue(result.contains("exceeds maximum allowed length")); //$NON-NLS-1$
    }

    // ==================== Mode validation ====================

    @Test
    public void testExecuteInvalidMode()
    {
        WriteModuleSourceTool tool = new WriteModuleSourceTool();
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "TestProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("source", "x = 1;"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("modulePath", "Documents/MyDoc/ObjectModule.bsl"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("mode", "deleteAll"); //$NON-NLS-1$ //$NON-NLS-2$

        String result = tool.execute(params);
        assertTrue(result.contains("invalid mode")); //$NON-NLS-1$
        assertTrue(result.contains("deleteAll")); //$NON-NLS-1$
    }

    @Test
    public void testExecuteOldLineModes()
    {
        WriteModuleSourceTool tool = new WriteModuleSourceTool();
        String[] removedModes = { "replaceLines" }; //$NON-NLS-1$

        for (String mode : removedModes)
        {
            Map<String, String> params = new HashMap<>();
            params.put("projectName", "TestProject"); //$NON-NLS-1$ //$NON-NLS-2$
            params.put("source", "x = 1;"); //$NON-NLS-1$ //$NON-NLS-2$
            params.put("modulePath", "Documents/MyDoc/ObjectModule.bsl"); //$NON-NLS-1$ //$NON-NLS-2$
            params.put("mode", mode); //$NON-NLS-1$

            String result = tool.execute(params);
            assertTrue("mode '" + mode + "' should be rejected", //$NON-NLS-1$ //$NON-NLS-2$
                result.contains("invalid mode")); //$NON-NLS-1$
        }
    }

    @Test
    public void testMethodTargetedModesRequireMethodName()
    {
        WriteModuleSourceTool tool = new WriteModuleSourceTool();
        for (String mode : new String[] { "replaceMethod", "insertBefore", "insertAfter" }) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            Map<String, String> params = targetedParams(mode);
            params.remove("methodName"); //$NON-NLS-1$
            String result = tool.execute(params);
            assertTrue("mode=" + mode + " must require methodName: " + result, //$NON-NLS-1$ //$NON-NLS-2$
                result.contains("methodName is required")); //$NON-NLS-1$
        }
    }

    @Test
    public void testMethodTargetedModesRequireExpectedHash()
    {
        WriteModuleSourceTool tool = new WriteModuleSourceTool();
        for (String mode : new String[] { "replaceMethod", "insertBefore", "insertAfter" }) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            Map<String, String> params = targetedParams(mode);
            params.remove("expectedHash"); //$NON-NLS-1$
            String result = tool.execute(params);
            assertTrue("mode=" + mode + " must require expectedHash: " + result, //$NON-NLS-1$ //$NON-NLS-2$
                result.contains("expectedHash is required")); //$NON-NLS-1$
            assertTrue(result.contains("read_module_source")); //$NON-NLS-1$
            assertTrue(result.contains("read_method_source")); //$NON-NLS-1$
        }
    }

    private static Map<String, String> targetedParams(String mode)
    {
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "TestProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("modulePath", "CommonModules/MyModule/Module.bsl"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("mode", mode); //$NON-NLS-1$
        params.put("methodName", "Target"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("expectedHash", "deadbeefdeadbeef"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("source", "Procedure Target()\nEndProcedure\n"); //$NON-NLS-1$ //$NON-NLS-2$
        return params;
    }

    @Test
    public void testMethodTargetedModesReachProjectValidationWithBothGuards()
    {
        WriteModuleSourceTool tool = new WriteModuleSourceTool();
        for (String mode : new String[] { "replaceMethod", "insertBefore", "insertAfter" }) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            String result = tool.execute(targetedParams(mode));
            assertTrue("mode=" + mode + " should pass argument validation: " + result, //$NON-NLS-1$ //$NON-NLS-2$
                result.contains("Project not found")); //$NON-NLS-1$
        }
    }

    // ==================== searchReplace: oldSource validation ====================

    @Test
    public void testSearchReplaceMissingOldSource()
    {
        WriteModuleSourceTool tool = new WriteModuleSourceTool();
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "TestProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("source", "x = 1;"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("modulePath", "Documents/MyDoc/ObjectModule.bsl"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("mode", "searchReplace"); //$NON-NLS-1$ //$NON-NLS-2$

        String result = tool.execute(params);
        assertTrue(result.contains("oldSource is required for searchReplace")); //$NON-NLS-1$
    }

    @Test
    public void testSearchReplaceEmptyOldSource()
    {
        WriteModuleSourceTool tool = new WriteModuleSourceTool();
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "TestProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("source", "x = 1;"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("modulePath", "Documents/MyDoc/ObjectModule.bsl"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("mode", "searchReplace"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("oldSource", ""); //$NON-NLS-1$ //$NON-NLS-2$

        String result = tool.execute(params);
        assertTrue(result.contains("oldSource is required for searchReplace")); //$NON-NLS-1$
    }

    @Test
    public void testDefaultModeIsSearchReplace()
    {
        WriteModuleSourceTool tool = new WriteModuleSourceTool();
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "TestProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("source", "x = 1;"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("modulePath", "Documents/MyDoc/ObjectModule.bsl"); //$NON-NLS-1$ //$NON-NLS-2$
        // No mode specified — defaults to searchReplace, which requires oldSource

        String result = tool.execute(params);
        assertTrue(result.contains("oldSource is required for searchReplace")); //$NON-NLS-1$
    }

    // ==================== Path traversal protection ====================

    @Test
    public void testExecutePathTraversal()
    {
        WriteModuleSourceTool tool = new WriteModuleSourceTool();
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "TestProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("source", "x = 1;"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("modulePath", "../../etc/passwd.bsl"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("mode", "replace"); //$NON-NLS-1$ //$NON-NLS-2$

        String result = tool.execute(params);
        // Delimiter-free substring: the message is now wrapped in JSON and Gson
        // escapes the apostrophes around '..' as a unicode escape.
        assertTrue(result.contains("must not contain")); //$NON-NLS-1$
    }

    // ==================== .bsl extension validation ====================

    @Test
    public void testExecuteNonBslFile()
    {
        WriteModuleSourceTool tool = new WriteModuleSourceTool();
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "TestProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("source", "x = 1;"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("modulePath", "Configuration/Configuration.mdo"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("mode", "replace"); //$NON-NLS-1$ //$NON-NLS-2$

        String result = tool.execute(params);
        assertTrue(result.contains("only .bsl module files")); //$NON-NLS-1$
    }

    // ==================== resolveModulePath via execute ====================

    @Test
    public void testResolveObjectNameInvalidFormat()
    {
        WriteModuleSourceTool tool = new WriteModuleSourceTool();
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "TestProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("source", "x = 1;"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("objectName", "NoDot"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("mode", "replace"); //$NON-NLS-1$ //$NON-NLS-2$

        String result = tool.execute(params);
        // Delimiter-free substring (Gson escapes the apostrophes in 'Type.Name').
        assertTrue(result.contains("must be in format")); //$NON-NLS-1$
    }

    @Test
    public void testResolveObjectNameUnknownType()
    {
        WriteModuleSourceTool tool = new WriteModuleSourceTool();
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "TestProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("source", "x = 1;"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("objectName", "UnknownType.Name"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("mode", "replace"); //$NON-NLS-1$ //$NON-NLS-2$

        String result = tool.execute(params);
        assertTrue(result.contains("unknown metadata type")); //$NON-NLS-1$
    }

    @Test
    public void testResolveUnknownModuleType()
    {
        WriteModuleSourceTool tool = new WriteModuleSourceTool();
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "TestProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("source", "x = 1;"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("objectName", "Document.MyDoc"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("moduleType", "UnknownModule"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("mode", "replace"); //$NON-NLS-1$ //$NON-NLS-2$

        String result = tool.execute(params);
        assertTrue(result.contains("unknown moduleType")); //$NON-NLS-1$
    }

    // ==================== FormModule validation ====================

    @Test
    public void testResolveFormModuleMissingFormName()
    {
        WriteModuleSourceTool tool = new WriteModuleSourceTool();
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "TestProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("source", "x = 1;"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("objectName", "Document.MyDoc"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("moduleType", "FormModule"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("mode", "replace"); //$NON-NLS-1$ //$NON-NLS-2$

        String result = tool.execute(params);
        assertTrue(result.contains("formName is required")); //$NON-NLS-1$
    }

    @Test
    public void testResolveCommonFormDoesNotRequireFormName()
    {
        WriteModuleSourceTool tool = new WriteModuleSourceTool();
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "TestProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("source", "x = 1;"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("objectName", "CommonForm.MyForm"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("moduleType", "FormModule"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("mode", "replace"); //$NON-NLS-1$ //$NON-NLS-2$

        String result = tool.execute(params);
        // Should NOT contain "formName is required" — CommonForm is a special case
        assertFalse("CommonForm+FormModule should not require formName", //$NON-NLS-1$
            result.contains("formName is required")); //$NON-NLS-1$
        // Should reach project validation (past resolveModulePath)
        assertTrue(result.contains("Project not found")); //$NON-NLS-1$
    }

    // ==================== CommandModule validation ====================

    @Test
    public void testResolveCommandModuleMissingCommandName()
    {
        WriteModuleSourceTool tool = new WriteModuleSourceTool();
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "TestProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("source", "x = 1;"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("objectName", "Document.MyDoc"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("moduleType", "CommandModule"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("mode", "replace"); //$NON-NLS-1$ //$NON-NLS-2$

        String result = tool.execute(params);
        assertTrue(result.contains("commandName is required")); //$NON-NLS-1$
    }

    @Test
    public void testResolveCommonCommandDoesNotRequireCommandName()
    {
        WriteModuleSourceTool tool = new WriteModuleSourceTool();
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "TestProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("source", "x = 1;"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("objectName", "CommonCommand.MyCommand"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("moduleType", "CommandModule"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("mode", "replace"); //$NON-NLS-1$ //$NON-NLS-2$

        String result = tool.execute(params);
        // Should NOT contain "commandName is required" — CommonCommand is a special case
        assertFalse("CommonCommand+CommandModule should not require commandName", //$NON-NLS-1$
            result.contains("commandName is required")); //$NON-NLS-1$
        // Should reach project validation (past resolveModulePath)
        assertTrue(result.contains("Project not found")); //$NON-NLS-1$
    }

    // ==================== Resolve path — reaches project validation ====================
    // When resolveModulePath succeeds, execute proceeds to check IProject,
    // which returns "Project not found" in unit-test env. This proves resolution worked.

    @Test
    public void testResolveDocumentObjectModule()
    {
        WriteModuleSourceTool tool = new WriteModuleSourceTool();
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "TestProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("source", "x = 1;"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("objectName", "Document.MyDoc"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("mode", "replace"); //$NON-NLS-1$ //$NON-NLS-2$

        String result = tool.execute(params);
        // Passes resolveModulePath (defaults to ObjectModule), reaches workspace
        assertTrue(result.contains("Project not found")); //$NON-NLS-1$
    }

    @Test
    public void testResolveCommonModule()
    {
        WriteModuleSourceTool tool = new WriteModuleSourceTool();
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "TestProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("source", "x = 1;"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("objectName", "CommonModule.MyModule"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("mode", "replace"); //$NON-NLS-1$ //$NON-NLS-2$

        String result = tool.execute(params);
        // CommonModule defaults to moduleType=Module, resolves to CommonModules/MyModule/Module.bsl
        assertTrue(result.contains("Project not found")); //$NON-NLS-1$
    }

    @Test
    public void testResolveRussianObjectName()
    {
        WriteModuleSourceTool tool = new WriteModuleSourceTool();
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "TestProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("source", "x = 1;"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("objectName", //$NON-NLS-1$
            "\u0414\u043E\u043A\u0443\u043C\u0435\u043D\u0442.\u041C\u043E\u0439\u0414\u043E\u043A"); //$NON-NLS-1$
        params.put("mode", "replace"); //$NON-NLS-1$ //$NON-NLS-2$

        String result = tool.execute(params);
        // Russian "Документ.МойДок" resolves to Document, reaches workspace
        assertTrue(result.contains("Project not found")); //$NON-NLS-1$
    }

    @Test
    public void testResolveManagerModule()
    {
        WriteModuleSourceTool tool = new WriteModuleSourceTool();
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "TestProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("source", "x = 1;"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("objectName", "Catalog.Products"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("moduleType", "ManagerModule"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("mode", "replace"); //$NON-NLS-1$ //$NON-NLS-2$

        String result = tool.execute(params);
        assertTrue(result.contains("Project not found")); //$NON-NLS-1$
    }

    @Test
    public void testResolveRecordSetModule()
    {
        WriteModuleSourceTool tool = new WriteModuleSourceTool();
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "TestProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("source", "x = 1;"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("objectName", "InformationRegister.Prices"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("moduleType", "RecordSetModule"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("mode", "replace"); //$NON-NLS-1$ //$NON-NLS-2$

        String result = tool.execute(params);
        assertTrue(result.contains("Project not found")); //$NON-NLS-1$
    }

    @Test
    public void testResolveFormModuleWithFormName()
    {
        WriteModuleSourceTool tool = new WriteModuleSourceTool();
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "TestProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("source", "x = 1;"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("objectName", "Document.MyDoc"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("moduleType", "FormModule"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("formName", "ItemForm"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("mode", "replace"); //$NON-NLS-1$ //$NON-NLS-2$

        String result = tool.execute(params);
        assertTrue(result.contains("Project not found")); //$NON-NLS-1$
    }

    @Test
    public void testResolveCommandModuleWithCommandName()
    {
        WriteModuleSourceTool tool = new WriteModuleSourceTool();
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "TestProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("source", "x = 1;"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("objectName", "Document.MyDoc"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("moduleType", "CommandModule"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("commandName", "FillByTemplate"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("mode", "replace"); //$NON-NLS-1$ //$NON-NLS-2$

        String result = tool.execute(params);
        assertTrue(result.contains("Project not found")); //$NON-NLS-1$
    }

    // ==================== Direct modulePath — reaches project validation ====================

    @Test
    public void testDirectModulePathReachesProjectValidation()
    {
        WriteModuleSourceTool tool = new WriteModuleSourceTool();
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "TestProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("source", "x = 1;"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("modulePath", "Documents/MyDoc/ObjectModule.bsl"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("mode", "replace"); //$NON-NLS-1$ //$NON-NLS-2$

        String result = tool.execute(params);
        // modulePath valid, passes all checks, reaches workspace validation
        assertTrue(result.contains("Project not found")); //$NON-NLS-1$
    }

    @Test
    public void testValidModesReachProjectValidation()
    {
        WriteModuleSourceTool tool = new WriteModuleSourceTool();

        // replace mode
        {
            Map<String, String> params = new HashMap<>();
            params.put("projectName", "TestProject"); //$NON-NLS-1$ //$NON-NLS-2$
            params.put("source", "x = 1;"); //$NON-NLS-1$ //$NON-NLS-2$
            params.put("modulePath", "Documents/MyDoc/ObjectModule.bsl"); //$NON-NLS-1$ //$NON-NLS-2$
            params.put("mode", "replace"); //$NON-NLS-1$ //$NON-NLS-2$

            String result = tool.execute(params);
            assertTrue("mode 'replace' should pass validation", //$NON-NLS-1$
                result.contains("Project not found")); //$NON-NLS-1$
        }

        // append mode
        {
            Map<String, String> params = new HashMap<>();
            params.put("projectName", "TestProject"); //$NON-NLS-1$ //$NON-NLS-2$
            params.put("source", "x = 1;"); //$NON-NLS-1$ //$NON-NLS-2$
            params.put("modulePath", "Documents/MyDoc/ObjectModule.bsl"); //$NON-NLS-1$ //$NON-NLS-2$
            params.put("mode", "append"); //$NON-NLS-1$ //$NON-NLS-2$

            String result = tool.execute(params);
            assertTrue("mode 'append' should pass validation", //$NON-NLS-1$
                result.contains("Project not found")); //$NON-NLS-1$
        }

        // searchReplace mode (with oldSource)
        {
            Map<String, String> params = new HashMap<>();
            params.put("projectName", "TestProject"); //$NON-NLS-1$ //$NON-NLS-2$
            params.put("source", "x = 1;"); //$NON-NLS-1$ //$NON-NLS-2$
            params.put("oldSource", "old code"); //$NON-NLS-1$ //$NON-NLS-2$
            params.put("modulePath", "Documents/MyDoc/ObjectModule.bsl"); //$NON-NLS-1$ //$NON-NLS-2$
            params.put("mode", "searchReplace"); //$NON-NLS-1$ //$NON-NLS-2$

            String result = tool.execute(params);
            assertTrue("mode 'searchReplace' should pass validation", //$NON-NLS-1$
                result.contains("Project not found")); //$NON-NLS-1$
        }
    }

    @Test
    public void testSearchReplaceNotRequiredForReplaceMode()
    {
        WriteModuleSourceTool tool = new WriteModuleSourceTool();
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "TestProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("source", "x = 1;"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("modulePath", "Documents/MyDoc/ObjectModule.bsl"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("mode", "replace"); //$NON-NLS-1$ //$NON-NLS-2$
        // No oldSource — should be fine for replace mode

        String result = tool.execute(params);
        // Should reach project validation, NOT complain about oldSource
        assertFalse(result.contains("oldSource is required")); //$NON-NLS-1$
        assertTrue(result.contains("Project not found")); //$NON-NLS-1$
    }

    @Test
    public void testSearchReplaceNotRequiredForAppendMode()
    {
        WriteModuleSourceTool tool = new WriteModuleSourceTool();
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "TestProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("source", "x = 1;"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("modulePath", "Documents/MyDoc/ObjectModule.bsl"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("mode", "append"); //$NON-NLS-1$ //$NON-NLS-2$
        // No oldSource — should be fine for append mode

        String result = tool.execute(params);
        assertFalse(result.contains("oldSource is required")); //$NON-NLS-1$
        assertTrue(result.contains("Project not found")); //$NON-NLS-1$
    }

    // ============= Error shape: resolveModulePath failures are structured =============
    // CLAUDE.md rule #8: the resolveModulePath failures (formerly bare "Error:"
    // strings) must reach the client as a ToolResult.error JSON payload, i.e.
    // {"success":false,"error":...}, not a bare string and not an "Error:" prefix.

    private static void assertStructuredError(String result)
    {
        assertTrue("expected a structured JSON error object, got: " + result, //$NON-NLS-1$
            result.startsWith("{")); //$NON-NLS-1$
        assertTrue("expected success:false in: " + result, //$NON-NLS-1$
            result.contains("\"success\":false")); //$NON-NLS-1$
        assertTrue("expected an error field in: " + result, //$NON-NLS-1$
            result.contains("\"error\"")); //$NON-NLS-1$
        // The legacy bare-string sentinel must NOT leak to the client.
        assertFalse("error payload must not start with the bare \"Error:\" sentinel: " + result, //$NON-NLS-1$
            result.startsWith("Error:")); //$NON-NLS-1$
    }

    @Test
    public void testResolveInvalidFormatReturnsStructuredError()
    {
        WriteModuleSourceTool tool = new WriteModuleSourceTool();
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "TestProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("source", "x = 1;"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("objectName", "NoDot"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("mode", "replace"); //$NON-NLS-1$ //$NON-NLS-2$

        assertStructuredError(tool.execute(params));
    }

    @Test
    public void testResolveUnknownTypeReturnsStructuredError()
    {
        WriteModuleSourceTool tool = new WriteModuleSourceTool();
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "TestProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("source", "x = 1;"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("objectName", "UnknownType.Name"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("mode", "replace"); //$NON-NLS-1$ //$NON-NLS-2$

        assertStructuredError(tool.execute(params));
    }

    @Test
    public void testResolveUnknownModuleTypeReturnsStructuredError()
    {
        WriteModuleSourceTool tool = new WriteModuleSourceTool();
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "TestProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("source", "x = 1;"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("objectName", "Document.MyDoc"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("moduleType", "UnknownModule"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("mode", "replace"); //$NON-NLS-1$ //$NON-NLS-2$

        assertStructuredError(tool.execute(params));
    }

    @Test
    public void testResolveFormModuleMissingFormNameReturnsStructuredError()
    {
        WriteModuleSourceTool tool = new WriteModuleSourceTool();
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "TestProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("source", "x = 1;"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("objectName", "Document.MyDoc"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("moduleType", "FormModule"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("mode", "replace"); //$NON-NLS-1$ //$NON-NLS-2$

        assertStructuredError(tool.execute(params));
    }

    @Test
    public void testResolveCommandModuleMissingCommandNameReturnsStructuredError()
    {
        WriteModuleSourceTool tool = new WriteModuleSourceTool();
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "TestProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("source", "x = 1;"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("objectName", "Document.MyDoc"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("moduleType", "CommandModule"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("mode", "replace"); //$NON-NLS-1$ //$NON-NLS-2$

        assertStructuredError(tool.execute(params));
    }

    // ============= applySearchReplace: pure content-replace (A14) =============

    @Test
    public void testApplySearchReplaceEofFragmentWithTrailingNewline()
    {
        // Regression (A14): an oldSource ending at EOF, including the file's final
        // newline, must be found. Search now runs on the raw content (which keeps
        // the trailing newline) instead of String.join(lines), which dropped it.
        WriteModuleSourceTool.SearchReplaceResult r =
            WriteModuleSourceTool.applySearchReplace("A\nB\n", "B\n", "C\n"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals(1, r.occurrences);
        assertEquals("A\nC\n", r.newContent); //$NON-NLS-1$
    }

    @Test
    public void testApplySearchReplaceMiddleFragment()
    {
        WriteModuleSourceTool.SearchReplaceResult r =
            WriteModuleSourceTool.applySearchReplace("A\nB\nC\n", "B", "BB"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals(1, r.occurrences);
        assertEquals("A\nBB\nC\n", r.newContent); //$NON-NLS-1$
    }

    @Test
    public void testApplySearchReplaceNotFound()
    {
        WriteModuleSourceTool.SearchReplaceResult r =
            WriteModuleSourceTool.applySearchReplace("A\nB\n", "ZZZ", "X"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals(0, r.occurrences);
        assertNull(r.newContent);
    }

    @Test
    public void testApplySearchReplaceAmbiguous()
    {
        WriteModuleSourceTool.SearchReplaceResult r =
            WriteModuleSourceTool.applySearchReplace("X\nX\n", "X\n", "Y\n"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue("duplicate fragment must be reported ambiguous", r.occurrences > 1); //$NON-NLS-1$
        assertNull(r.newContent);
    }

    @Test
    public void testApplySearchReplacePreservesContentWithoutTrailingNewline()
    {
        // When the raw content has no trailing newline, replacing a non-EOF
        // fragment leaves the rest intact.
        WriteModuleSourceTool.SearchReplaceResult r =
            WriteModuleSourceTool.applySearchReplace("A\nB", "A", "Z"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals(1, r.occurrences);
        assertEquals("Z\nB", r.newContent); //$NON-NLS-1$
    }

    // ===== method-targeted edits: validation, unambiguous addressing, and spans =====

    @Test
    public void testReplaceMethodChangesOnlyTargetAndOwnsAnnotations()
    {
        List<String> current = lines(
            "Procedure First()\nEndProcedure\n\n" + //$NON-NLS-1$
            "// old target documentation\n&AtClient\nProcedure Target()\n\tOld = 1;\nEndProcedure\n\n" + //$NON-NLS-1$
            "Function Last()\nReturn 3;\nEndFunction\n"); //$NON-NLS-1$
        String replacement =
            "// new target documentation\n&AtServer\nProcedure Target()\n\tNew = 2;\nEndProcedure\n"; //$NON-NLS-1$

        WriteModuleSourceTool.MethodEditResult result = WriteModuleSourceTool.applyMethodTargetedEdit(
            current, "replaceMethod", "Target", replacement); //$NON-NLS-1$ //$NON-NLS-2$

        assertNull(result.error);
        String joined = String.join("\n", result.newLines); //$NON-NLS-1$
        assertTrue(joined.contains("Procedure First()\nEndProcedure")); //$NON-NLS-1$
        assertTrue(joined.contains("Function Last()\nReturn 3;\nEndFunction")); //$NON-NLS-1$
        assertTrue(joined.contains("// new target documentation\n&AtServer\nProcedure Target()")); //$NON-NLS-1$
        assertFalse(joined.contains("old target documentation")); //$NON-NLS-1$
        assertFalse(joined.contains("&AtClient")); //$NON-NLS-1$
        assertFalse(joined.contains("Old = 1")); //$NON-NLS-1$
    }

    @Test
    public void testInsertBeforeLandsBeforeDocCommentAndAnnotation()
    {
        List<String> current = lines(
            "// target documentation\n&AtClient\nProcedure Target()\nEndProcedure\n"); //$NON-NLS-1$
        String inserted = "Procedure Added()\nEndProcedure\n"; //$NON-NLS-1$

        WriteModuleSourceTool.MethodEditResult result = WriteModuleSourceTool.applyMethodTargetedEdit(
            current, "insertBefore", "Target", inserted); //$NON-NLS-1$ //$NON-NLS-2$

        assertNull(result.error);
        String joined = String.join("\n", result.newLines); //$NON-NLS-1$
        assertTrue(joined.startsWith("Procedure Added()\nEndProcedure\n\n" + //$NON-NLS-1$
            "// target documentation\n&AtClient\nProcedure Target()")); //$NON-NLS-1$
        assertTrue("the annotation must remain adjacent to its declaration", //$NON-NLS-1$
            joined.contains("&AtClient\nProcedure Target()")); //$NON-NLS-1$
    }

    @Test
    public void testInsertBeforeKeepsContiguousDocCommentWithAnchor()
    {
        List<String> current = lines(
            "Procedure First()\nEndProcedure\n// line one\n// line two\n" + //$NON-NLS-1$
            "Procedure Target()\nEndProcedure\n"); //$NON-NLS-1$
        WriteModuleSourceTool.MethodEditResult result = WriteModuleSourceTool.applyMethodTargetedEdit(
            current, "insertBefore", "Target", //$NON-NLS-1$ //$NON-NLS-2$
            "Procedure Added()\nEndProcedure\n"); //$NON-NLS-1$

        assertNull(result.error);
        String joined = String.join("\n", result.newLines); //$NON-NLS-1$
        assertTrue(joined.contains("Procedure Added()\nEndProcedure\n\n// line one\n// line two\n" + //$NON-NLS-1$
            "Procedure Target()")); //$NON-NLS-1$
    }

    @Test
    public void testInsertAfterUsesRealTerminatorNotLongerIdentifier()
    {
        List<String> current = lines(
            "Procedure Target()\nEndProcedureResult = 1;\nStillInside = 2;\nEndProcedure\n" + //$NON-NLS-1$
            "Procedure Tail()\nEndProcedure\n"); //$NON-NLS-1$
        WriteModuleSourceTool.MethodEditResult result = WriteModuleSourceTool.applyMethodTargetedEdit(
            current, "insertAfter", "Target", //$NON-NLS-1$ //$NON-NLS-2$
            "Function Added()\nReturn 1;\nEndFunction\n"); //$NON-NLS-1$

        assertNull(result.error);
        String joined = String.join("\n", result.newLines); //$NON-NLS-1$
        assertTrue(joined.contains("EndProcedureResult = 1;\nStillInside = 2;\nEndProcedure\n\n" + //$NON-NLS-1$
            "Function Added()\nReturn 1;\nEndFunction\n\nProcedure Tail()")); //$NON-NLS-1$
    }

    @Test
    public void testInsertBeforeNormalizesBothJunctions()
    {
        assertInsertionJunctions("insertBefore"); //$NON-NLS-1$
    }

    @Test
    public void testInsertAfterNormalizesBothJunctions()
    {
        assertInsertionJunctions("insertAfter"); //$NON-NLS-1$
    }

    private static void assertInsertionJunctions(String mode)
    {
        String left = "Procedure First()\nEndProcedure\n"; //$NON-NLS-1$
        String right = "// target documentation\n&AtClient\nProcedure Target()\nEndProcedure\n"; //$NON-NLS-1$
        String added = "// added documentation\nProcedure Added()\n\tValue = 1;  \n\nEndProcedure\n"; //$NON-NLS-1$
        String[] padding = { "", "\n", " \t\n\n\t\n" }; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        String anchor = "insertBefore".equals(mode) ? "Target" : "First"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        for (String existing : padding)
        {
            for (String leading : padding)
            {
                for (String trailing : padding)
                {
                    assertMethodEditLines(left + "\n" + added + "\n" + right, //$NON-NLS-1$ //$NON-NLS-2$
                        lines(left + existing + right), mode, anchor, leading + added + trailing);
                }
            }
        }
    }

    @Test
    public void testInsertAtModuleEdgesHasNoOuterBlankLines()
    {
        String target = "// target documentation\n&AtClient\nProcedure Target()\nEndProcedure\n"; //$NON-NLS-1$
        String added = "// added documentation\nProcedure Added()\nEndProcedure\n"; //$NON-NLS-1$
        for (String padding : new String[] { "", "\n", " \t\n\n" }) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            assertMethodEditLines(added + "\n" + target, lines(padding + target), //$NON-NLS-1$
                "insertBefore", "Target", "\n\n" + added + "\n\n"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            assertMethodEditLines(target + "\n" + added, lines(target + padding), //$NON-NLS-1$
                "insertAfter", "Target", "\n\n" + added + "\n\n"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        }
    }

    @Test
    public void testInsertBesideFirstAndLastMethodPreservesPreprocessorAndComments()
    {
        String head = "// module header\n#Region Methods\n#If Client Then\n"; //$NON-NLS-1$
        String target = "// target documentation\n&AtClient\nProcedure Target()\nEndProcedure\n"; //$NON-NLS-1$
        String tail = "#EndIf\n#EndRegion\n// module footer\n"; //$NON-NLS-1$
        String added = "// added documentation\n&AtClient\nProcedure Added()\nEndProcedure\n"; //$NON-NLS-1$
        for (String padding : new String[] { "", "\n", "\n\n\n" }) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            assertMethodEditLines(head + "\n" + added + "\n" + target + padding + tail, //$NON-NLS-1$ //$NON-NLS-2$
                lines(head + padding + target + padding + tail),
                "insertBefore", "Target", added); //$NON-NLS-1$ //$NON-NLS-2$
            assertMethodEditLines(head + padding + target + "\n" + added + "\n" + tail, //$NON-NLS-1$ //$NON-NLS-2$
                lines(head + padding + target + padding + tail),
                "insertAfter", "Target", added); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    @Test
    public void testInsertPreservesBlankLinesOutsideJunctions()
    {
        String prefix = "\n\n#Region Methods\n\n\nProcedure First()\n\tValue = 1;  \n\nEndProcedure\n"; //$NON-NLS-1$
        String suffix = "// target documentation\nProcedure Target()\n\nEndProcedure\n\n\n#EndRegion\n\n"; //$NON-NLS-1$
        String added = "Procedure Added()\n\t// body comment  \n\n\nEndProcedure\n"; //$NON-NLS-1$
        for (String mode : new String[] { "insertBefore", "insertAfter" }) //$NON-NLS-1$ //$NON-NLS-2$
        {
            assertMethodEditLines(prefix + "\n" + added + "\n" + suffix, //$NON-NLS-1$ //$NON-NLS-2$
                lines(prefix + "\n\n" + suffix), mode, //$NON-NLS-1$
                "insertBefore".equals(mode) ? "Target" : "First", added); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
    }

    @Test
    public void testReplaceMethodDoesNotNormalizeBoundaryBlankLines()
    {
        String prefix = "Procedure First()\nEndProcedure\n \t\n\n"; //$NON-NLS-1$
        String suffix = "\n\n\t\nProcedure Last()\nEndProcedure\n"; //$NON-NLS-1$
        String replacement = "\n\n// replacement documentation\nProcedure Target()\n\nEndProcedure\n\n\n"; //$NON-NLS-1$
        assertMethodEditLines(prefix + replacement + suffix,
            lines(prefix + "Procedure Target()\nEndProcedure\n" + suffix), //$NON-NLS-1$
            "replaceMethod", "Target", replacement); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testInsertAcceptsLfAndCrlfAtBothJunctions() throws Exception
    {
        String original = "Procedure First()\nEndProcedure\n\n\n// target documentation\nProcedure Target()\nEndProcedure\n"; //$NON-NLS-1$
        String added = "Procedure Added()\n\nEndProcedure\n"; //$NON-NLS-1$
        String expected = "Procedure First()\nEndProcedure\n\n" + added //$NON-NLS-1$
            + "\n// target documentation\nProcedure Target()\nEndProcedure\n"; //$NON-NLS-1$
        for (String moduleDelimiter : new String[] { "\n", "\r\n" }) //$NON-NLS-1$ //$NON-NLS-2$
        {
            for (String sourceDelimiter : new String[] { "\n", "\r\n" }) //$NON-NLS-1$ //$NON-NLS-2$
            {
                for (String mode : new String[] { "insertBefore", "insertAfter" }) //$NON-NLS-1$ //$NON-NLS-2$
                {
                    List<String> current = WriteModuleSourceTool.splitSourceLines(
                        original.replace("\n", moduleDelimiter)); //$NON-NLS-1$
                    List<String> result = assertMethodEditLines(expected, current, mode,
                        "insertBefore".equals(mode) ? "Target" : "First", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        ("\n" + added + "\n\n").replace("\n", sourceDelimiter)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    String detected = WriteModuleSourceTool.detectDominantDelimiter(
                        original.replace("\n", moduleDelimiter)); //$NON-NLS-1$
                    IFile file = Mockito.mock(IFile.class);
                    java.lang.reflect.Method writer = WriteModuleSourceTool.class.getDeclaredMethod(
                        "writeFile", IFile.class, byte[].class, boolean.class, boolean.class, //$NON-NLS-1$
                        List.class, com.ditrix.edt.mcp.server.utils.BslSyntaxDiagnostics.Check.class);
                    writer.setAccessible(true);
                    writer.invoke(new WriteModuleSourceTool(), file,
                        WriteModuleSourceTool.moduleBytes(result, false, detected), true, false, new ArrayList<>(), null);
                    ArgumentCaptor<InputStream> written = ArgumentCaptor.forClass(InputStream.class);
                    Mockito.verify(file).setContents(written.capture(),
                        Mockito.eq(IResource.FORCE | IResource.KEEP_HISTORY), Mockito.isNull());
                    assertEquals(expected.replace("\n", moduleDelimiter), //$NON-NLS-1$
                        new String(written.getValue().readAllBytes(), StandardCharsets.UTF_8));
                }
            }
        }
    }

    private static List<String> assertMethodEditLines(String expected, List<String> current,
        String mode, String anchor, String source)
    {
        List<String> unchanged = new ArrayList<>(current);
        WriteModuleSourceTool.MethodEditResult result =
            WriteModuleSourceTool.applyMethodTargetedEdit(current, mode, anchor, source);
        assertNull(result.error, result.error);
        assertEquals(mode + " must not mutate the input", unchanged, current); //$NON-NLS-1$
        assertEquals(mode, lines(expected), result.newLines);
        return result.newLines;
    }

    @Test
    public void testMethodSourceWithZeroDeclarationsRejected()
    {
        assertMethodEditError("exactly one", WriteModuleSourceTool.applyMethodTargetedEdit( //$NON-NLS-1$
            simpleModule(), "replaceMethod", "Target", "Value = 1;\n")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    public void testMissingMethodTargetRejected()
    {
        assertMethodEditError("was not found", WriteModuleSourceTool.applyMethodTargetedEdit( //$NON-NLS-1$
            simpleModule(), "replaceMethod", "Missing", //$NON-NLS-1$ //$NON-NLS-2$
            "Procedure Missing()\nEndProcedure\n")); //$NON-NLS-1$
    }

    @Test
    public void testMethodSourceWithTwoDeclarationsRejected()
    {
        String two = "Procedure Target()\nEndProcedure\nFunction Added()\nEndFunction\n"; //$NON-NLS-1$
        assertMethodEditError("exactly one", WriteModuleSourceTool.applyMethodTargetedEdit( //$NON-NLS-1$
            simpleModule(), "replaceMethod", "Target", two)); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testMethodSourceWithDetachedModuleCodeRejected()
    {
        String extra = "ModuleValue = 1;\nProcedure Target()\nEndProcedure\n"; //$NON-NLS-1$
        assertMethodEditError("module-level code", //$NON-NLS-1$
            WriteModuleSourceTool.applyMethodTargetedEdit(simpleModule(),
                "replaceMethod", "Target", extra)); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testMethodSourceWithTerminatorPrefixOnlyRejected()
    {
        String incomplete = "Procedure Target()\nEndProcedureResult = 1;\n"; //$NON-NLS-1$
        assertMethodEditError("no matching method terminator", //$NON-NLS-1$
            WriteModuleSourceTool.applyMethodTargetedEdit(simpleModule(),
                "replaceMethod", "Target", incomplete)); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testTargetWithTerminatorPrefixOnlyRejected()
    {
        List<String> incomplete = lines(
            "Procedure Target()\nEndProcedureResult = 1;\n"); //$NON-NLS-1$
        assertMethodEditError("target span is incomplete", //$NON-NLS-1$
            WriteModuleSourceTool.applyMethodTargetedEdit(incomplete,
                "replaceMethod", "Target", "Procedure Target()\nEndProcedure\n")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    public void testUnterminatedTargetDoesNotBorrowTheNextMethodTerminator()
    {
        // Unbounded, the search past a missing EndProcedure finds the NEXT method's
        // terminator, calls Target complete, and replaceMethod then deletes Other and
        // its documentation along with the target.
        List<String> current = lines("Procedure Target()\n\tOld = 1;\n" //$NON-NLS-1$
            + "// Other documentation\nProcedure Other()\nEndProcedure\n"); //$NON-NLS-1$
        assertMethodEditError("target span is incomplete", //$NON-NLS-1$
            WriteModuleSourceTool.applyMethodTargetedEdit(current,
                "replaceMethod", "Target", "Procedure Target()\nEndProcedure\n")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    public void testTargetTerminatorSharingItsLineWithModuleCodeRejected()
    {
        // BSL allows module-level statements after the methods, so this terminator does
        // not end the line and the span cannot be measured in whole lines.
        List<String> current = lines("Procedure Target()\nEndProcedure; ModuleValue = 1;\n"); //$NON-NLS-1$
        // Refused by the unaddressable scan now, which names the shape instead of reporting the
        // symptom ("the span is incomplete") a line further on.
        assertMethodEditError("terminator sharing its line", //$NON-NLS-1$
            WriteModuleSourceTool.applyMethodTargetedEdit(current,
                "replaceMethod", "Target", "Procedure Target()\nEndProcedure\n")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    public void testMethodSourceSmugglingCodeOnTheTerminatorLineRejected()
    {
        // The exactly-one-method contract has to hold for the payload too: the module-level
        // statement rides on the terminator line, where a line-based outside check misses it.
        String smuggled = "Procedure Target()\nEndProcedure; ModuleValue = DangerousCall();\n"; //$NON-NLS-1$
        assertMethodEditError("terminator sharing its line", //$NON-NLS-1$
            WriteModuleSourceTool.applyMethodTargetedEdit(simpleModule(),
                "replaceMethod", "Target", smuggled)); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testInsertBeforeKeepsABlankSeparatedAnnotationWithItsDeclaration()
    {
        List<String> current = lines("&AtClient\n\nProcedure Target()\nEndProcedure\n"); //$NON-NLS-1$
        WriteModuleSourceTool.MethodEditResult result = WriteModuleSourceTool.applyMethodTargetedEdit(
            current, "insertBefore", "Target", "Procedure Added()\nEndProcedure\n"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        assertNull(result.error);
        String joined = String.join("\n", result.newLines); //$NON-NLS-1$
        assertTrue(joined, joined.startsWith("Procedure Added()\nEndProcedure\n\n&AtClient")); //$NON-NLS-1$
        assertFalse("the inserted method must not capture Target's execution-context directive", //$NON-NLS-1$
            joined.contains("&AtClient\n\nProcedure Added()")); //$NON-NLS-1$
    }

    @Test
    public void testInsertBeforeKeepsAnAnnotationSeparatedByACommentAndABlankLine()
    {
        List<String> current = lines(
            "&AtClient\n// explanation\n\nProcedure Target()\nEndProcedure\n"); //$NON-NLS-1$
        WriteModuleSourceTool.MethodEditResult result = WriteModuleSourceTool.applyMethodTargetedEdit(
            current, "insertBefore", "Target", "Procedure Added()\nEndProcedure\n"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        assertNull(result.error);
        String joined = String.join("\n", result.newLines); //$NON-NLS-1$
        assertTrue(joined, joined.startsWith("Procedure Added()\nEndProcedure\n\n&AtClient")); //$NON-NLS-1$
    }

    /**
     * A declaration split across lines is real BSL that a whole-line scanner can neither locate
     * nor bound, so the module is REFUSED by name and line rather than edited around: the hidden
     * method is invisible both to the span search and to the duplicate-name check.
     */
    /**
     * The payload gets the same guard as the module: a declaration the scanner cannot address
     * hides INSIDE an otherwise one-method source, the outer method borrows the hidden one's
     * terminator, and the exactly-one-method contract would be satisfied by text that is not.
     */
    @Test
    public void testSourceHidingASplitDeclarationIsRefused()
    {
        String smuggled = "Procedure Added()\nFunction Hidden\n()\nEndFunction\nEndProcedure\n"; //$NON-NLS-1$
        assertMethodEditError("cannot address", //$NON-NLS-1$
            WriteModuleSourceTool.applyMethodTargetedEdit(simpleModule(), "insertAfter", "Target", //$NON-NLS-1$ //$NON-NLS-2$
                smuggled));
    }
    @Test
    public void testAModuleWithASplitDeclarationIsRefusedByName()
    {
        List<String> current = lines("Procedure Target()\nEndProcedure\nProcedure Other\n()\nEndProcedure\n"); //$NON-NLS-1$
        assertMethodEditError("split across lines at line 3", //$NON-NLS-1$
            WriteModuleSourceTool.applyMethodTargetedEdit(current, "replaceMethod", "Target", //$NON-NLS-1$ //$NON-NLS-2$
                "Procedure Target()\nEndProcedure\n")); //$NON-NLS-1$
    }

    /**
     * The collision this closes: the hidden declaration names a method the duplicate check could
     * not see, so an insert used to add a SECOND unconditional declaration of the same name.
     */
    @Test
    public void testInsertBesideASplitDeclarationCannotDuplicateItsName()
    {
        List<String> current =
            lines("Procedure Added\n()\nEndProcedure\nProcedure Target()\nEndProcedure\n"); //$NON-NLS-1$
        assertMethodEditError("split across lines", //$NON-NLS-1$
            WriteModuleSourceTool.applyMethodTargetedEdit(current, "insertBefore", "Target", //$NON-NLS-1$ //$NON-NLS-2$
                "Procedure Added()\nEndProcedure\n")); //$NON-NLS-1$
    }

    @Test
    public void testInsertBeforeDoesNotAbsorbABlankSeparatedCommentBlock()
    {
        // The mirror direction: a blank line carries a directive but still detaches
        // documentation, so the comment block stays where it is.
        List<String> current = lines("// detached documentation\n\nProcedure Target()\nEndProcedure\n"); //$NON-NLS-1$
        WriteModuleSourceTool.MethodEditResult result = WriteModuleSourceTool.applyMethodTargetedEdit(
            current, "insertBefore", "Target", "Procedure Added()\nEndProcedure\n"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        assertNull(result.error);
        String joined = String.join("\n", result.newLines); //$NON-NLS-1$
        assertTrue(joined, joined.startsWith("// detached documentation\n\nProcedure Added()")); //$NON-NLS-1$
    }

    @Test
    public void testReplaceMethodNameMismatchRejected()
    {
        assertMethodEditError("replaceMethod targets", //$NON-NLS-1$
            WriteModuleSourceTool.applyMethodTargetedEdit(simpleModule(),
                "replaceMethod", "Target", "Procedure Added()\nEndProcedure\n")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    public void testReplaceMethodCannotUseAnotherExistingMethodName()
    {
        List<String> current = lines(
            "Procedure Target()\nEndProcedure\nProcedure Added()\nEndProcedure\n"); //$NON-NLS-1$
        assertMethodEditError("replaceMethod targets", //$NON-NLS-1$
            WriteModuleSourceTool.applyMethodTargetedEdit(current,
                "replaceMethod", "Target", "Procedure Added()\nEndProcedure\n")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    public void testInsertExistingMethodNameRejectedForBothModes()
    {
        List<String> current = lines(
            "Procedure Target()\nEndProcedure\nProcedure Existing()\nEndProcedure\n"); //$NON-NLS-1$
        for (String mode : new String[] { "insertBefore", "insertAfter" }) //$NON-NLS-1$ //$NON-NLS-2$
        {
            assertMethodEditError("already exists", //$NON-NLS-1$
                WriteModuleSourceTool.applyMethodTargetedEdit(current, mode, "Target", //$NON-NLS-1$
                    "Procedure Existing()\nEndProcedure\n")); //$NON-NLS-1$
        }
    }

    @Test
    public void testRepeatedInsertIsRejectedWithoutDuplicate()
    {
        WriteModuleSourceTool.MethodEditResult first = WriteModuleSourceTool.applyMethodTargetedEdit(
            simpleModule(), "insertAfter", "Target", //$NON-NLS-1$ //$NON-NLS-2$
            "Procedure Once()\nEndProcedure\n"); //$NON-NLS-1$
        assertNull(first.error);
        WriteModuleSourceTool.MethodEditResult repeated =
            WriteModuleSourceTool.applyMethodTargetedEdit(first.newLines, "insertAfter", //$NON-NLS-1$
                "Target", "Procedure Once()\nEndProcedure\n"); //$NON-NLS-1$ //$NON-NLS-2$

        assertMethodEditError("already exists", repeated); //$NON-NLS-1$
        assertEquals(1, countLinesContaining(first.newLines, "Procedure Once()")); //$NON-NLS-1$
    }

    @Test
    public void testAmbiguousMethodTargetInPreprocessorBranchesRejected()
    {
        List<String> current = lines(
            "#If Client Then\nProcedure Target()\nEndProcedure\n#Else\n" + //$NON-NLS-1$
            "Procedure Target()\nEndProcedure\n#EndIf\n"); //$NON-NLS-1$
        assertMethodEditError("ambiguous", //$NON-NLS-1$
            WriteModuleSourceTool.applyMethodTargetedEdit(current, "replaceMethod", "Target", //$NON-NLS-1$ //$NON-NLS-2$
                "Procedure Target()\nEndProcedure\n")); //$NON-NLS-1$
    }

    @Test
    public void testRussianFunctionCanBeReplacedWithRussianKeywords()
    {
        List<String> current = lines(
            "Функция Цель()\nВозврат 1;\nКонецФункции\n"); //$NON-NLS-1$
        WriteModuleSourceTool.MethodEditResult result = WriteModuleSourceTool.applyMethodTargetedEdit(
            current, "replaceMethod", "Цель", //$NON-NLS-1$ //$NON-NLS-2$
            "Функция Цель()\nВозврат 2;\nКонецФункции\n"); //$NON-NLS-1$
        assertNull(result.error);
        assertTrue(result.newLines.contains("Возврат 2;")); //$NON-NLS-1$
        assertFalse(result.newLines.contains("Возврат 1;")); //$NON-NLS-1$
    }

    private static List<String> simpleModule()
    {
        return lines("Procedure Target()\nEndProcedure\n"); //$NON-NLS-1$
    }

    private static List<String> lines(String source)
    {
        List<String> result = new ArrayList<>(Arrays.asList(source.split("\n", -1))); //$NON-NLS-1$
        if (source.endsWith("\n") && result.size() > 1 && result.get(result.size() - 1).isEmpty()) //$NON-NLS-1$
        {
            result.remove(result.size() - 1);
        }
        return result;
    }

    private static void assertMethodEditError(String expected,
        WriteModuleSourceTool.MethodEditResult result)
    {
        assertNotNull("expected method edit refusal", result.error); //$NON-NLS-1$
        assertNull(result.newLines);
        assertTrue(result.error, result.error.contains(expected));
        assertTrue(result.error, result.error.contains("\"success\":false")); //$NON-NLS-1$
    }

    private static int countLinesContaining(List<String> lines, String fragment)
    {
        int count = 0;
        for (String line : lines)
        {
            if (line.contains(fragment))
            {
                count++;
            }
        }
        return count;
    }

    // ===== evaluateReplacePrecondition: mode=replace lost-update guard (pure) =====
    // mode=replace over an EXISTING module must not blindly clobber state the agent
    // never saw. searchReplace is already guarded by its oldSource match; replace was
    // not. These tests exercise the pure decision (no Eclipse workspace needed);
    // the file-read wiring + new-file creation are covered by E2E.

    @Test
    public void testReplacePreconditionRejectsBareExistingOverwrite()
    {
        // Existing module, no expectedSource and no overwrite -> rejected with the
        // steer toward expectedSource / overwrite / searchReplace.
        String result =
            WriteModuleSourceTool.evaluateReplacePrecondition("Procedure A()\nEndProcedure\n", null, false); //$NON-NLS-1$
        assertNotNull("a bare replace over an existing module must be rejected", result); //$NON-NLS-1$
        assertTrue(result.contains("\"success\":false")); //$NON-NLS-1$
        assertTrue(result.contains("already exists")); //$NON-NLS-1$
        assertTrue(result.contains("expectedSource")); //$NON-NLS-1$
        assertTrue(result.contains("overwrite")); //$NON-NLS-1$
        assertTrue(result.contains("searchReplace")); //$NON-NLS-1$
    }

    @Test
    public void testReplacePreconditionExpectedSourceMismatchRereadSteer()
    {
        // expectedSource differs from current content -> re-read steer (mirrors the
        // searchReplace not-found "read the file again" steer).
        String current = "Procedure A()\nEndProcedure\n"; //$NON-NLS-1$
        String stale = "Procedure A()\n// old body\nEndProcedure\n"; //$NON-NLS-1$
        String result = WriteModuleSourceTool.evaluateReplacePrecondition(current, stale, false);
        assertNotNull("a stale expectedSource must be rejected", result); //$NON-NLS-1$
        assertTrue(result.contains("\"success\":false")); //$NON-NLS-1$
        assertTrue(result.contains("does not match")); //$NON-NLS-1$
        assertTrue(result.contains("read_module_source")); //$NON-NLS-1$
    }

    @Test
    public void testReplacePreconditionExpectedSourceMatchProceeds()
    {
        // expectedSource equals current content -> proceed (null = no error).
        String current = "Procedure A()\nEndProcedure\n"; //$NON-NLS-1$
        String result = WriteModuleSourceTool.evaluateReplacePrecondition(current, current, false);
        assertNull("a matching expectedSource must let the write proceed", result); //$NON-NLS-1$
    }

    @Test
    public void testReplacePreconditionExpectedSourceMatchIgnoresCrlf()
    {
        // CRLF vs LF alone is not a spurious mismatch — both are \n-normalized.
        // currentContent is already \n-normalized by the caller; expectedSource is
        // normalized inside the decision.
        String current = "Procedure A()\nEndProcedure\n"; //$NON-NLS-1$
        String expectedCrlf = "Procedure A()\r\nEndProcedure\r\n"; //$NON-NLS-1$
        String result = WriteModuleSourceTool.evaluateReplacePrecondition(current, expectedCrlf, false);
        assertNull("a CRLF/LF-only difference must not be a mismatch", result); //$NON-NLS-1$
    }

    @Test
    public void testReplacePreconditionOverwriteForcesProceed()
    {
        // overwrite=true, no expectedSource -> proceed (explicit force).
        String result =
            WriteModuleSourceTool.evaluateReplacePrecondition("anything\n", null, true); //$NON-NLS-1$
        assertNull("overwrite=true must force the write through", result); //$NON-NLS-1$
    }

    @Test
    public void testReplacePreconditionExpectedSourceWinsOverOverwriteFlag()
    {
        // When expectedSource is provided it is authoritative: a mismatch is rejected
        // even if overwrite=true was also passed (the content guard is the stronger
        // signal that the agent had a specific prior state in mind).
        String result =
            WriteModuleSourceTool.evaluateReplacePrecondition("current\n", "stale\n", true); //$NON-NLS-1$ //$NON-NLS-2$
        assertNotNull(result);
        assertTrue(result.contains("does not match")); //$NON-NLS-1$
    }

    // ===== evaluateExpectedHash: cheap any-mode lost-update guard (pure) =====
    // expectedHash round-trips an opaque contentHash from a read tool; a change since
    // then is rejected with the same re-read steer as expectedSource, only cheaper.
    // Pure decision (no Eclipse workspace); the file-read wiring is covered by E2E.

    @Test
    public void testExpectedHashAbsentProceeds()
    {
        assertNull("no expectedHash -> no precondition", //$NON-NLS-1$
            WriteModuleSourceTool.evaluateExpectedHash("anything\n", null, true)); //$NON-NLS-1$
        assertNull("blank expectedHash -> no precondition", //$NON-NLS-1$
            WriteModuleSourceTool.evaluateExpectedHash("anything\n", "", true)); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testExpectedHashMatchProceeds()
    {
        String current = "Procedure A()\nEndProcedure\n"; //$NON-NLS-1$
        assertNull("a matching expectedHash must let the write proceed", //$NON-NLS-1$
            WriteModuleSourceTool.evaluateExpectedHash(current, ContentHash.of(current), true));
    }

    @Test
    public void testExpectedHashMismatchRereadSteer()
    {
        String current = "Procedure A()\nEndProcedure\n"; //$NON-NLS-1$
        String staleToken = ContentHash.of("Procedure A()\n// old body\nEndProcedure\n"); //$NON-NLS-1$
        String result = WriteModuleSourceTool.evaluateExpectedHash(current, staleToken, true);
        assertNotNull("a stale expectedHash must be rejected", result); //$NON-NLS-1$
        assertTrue(result.contains("\"success\":false")); //$NON-NLS-1$
        assertTrue(result.contains("does not match")); //$NON-NLS-1$
        assertTrue(result.contains("read_module_source")); //$NON-NLS-1$
    }

    @Test
    public void testExpectedHashOnMissingFileRejected()
    {
        // expectedHash given but the module does not exist -> nothing to match; reject
        // and steer (do not silently fall through to new-file creation).
        String result = WriteModuleSourceTool.evaluateExpectedHash(null, "deadbeefdeadbeef", false); //$NON-NLS-1$
        assertNotNull(result);
        assertTrue(result.contains("\"success\":false")); //$NON-NLS-1$
        assertTrue(result.contains("does not exist")); //$NON-NLS-1$
    }

    @Test
    public void testExpectedHashMatchIgnoresCrlf()
    {
        // The token is line-ending agnostic: a CRLF current file matches an expectedHash
        // computed from LF content, so a CRLF/LF difference alone is not a spurious miss.
        String currentLf = "a\nb\n"; //$NON-NLS-1$
        String token = ContentHash.of("a\r\nb\r\n"); //$NON-NLS-1$
        assertNull(WriteModuleSourceTool.evaluateExpectedHash(currentLf, token, true));
    }

    // ===== execute(): new params do not break resolution (reach project check) =====
    // In the unit-test env there is no workspace, so execute() stops at
    // "Project not found" before any file I/O. These prove the gate params are
    // wired without disturbing modulePath/objectName resolution — and that the
    // guard is language-agnostic (English + Russian object Name).

    @Test
    public void testReplaceWithExpectedSourceReachesProjectValidation()
    {
        WriteModuleSourceTool tool = new WriteModuleSourceTool();
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "TestProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("source", "x = 1;"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("modulePath", "Documents/MyDoc/ObjectModule.bsl"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("mode", "replace"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("expectedSource", "old content"); //$NON-NLS-1$ //$NON-NLS-2$

        String result = tool.execute(params);
        assertTrue(result.contains("Project not found")); //$NON-NLS-1$
    }

    @Test
    public void testReplaceWithOverwriteReachesProjectValidation()
    {
        WriteModuleSourceTool tool = new WriteModuleSourceTool();
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "TestProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("source", "x = 1;"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("modulePath", "Documents/MyDoc/ObjectModule.bsl"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("mode", "replace"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("overwrite", "true"); //$NON-NLS-1$ //$NON-NLS-2$

        String result = tool.execute(params);
        assertTrue(result.contains("Project not found")); //$NON-NLS-1$
    }

    @Test
    public void testReplaceWithExpectedSourceResolvesRussianObjectName()
    {
        // Language-agnostic: a Russian object Name ("Документ.МойДок") still resolves
        // by its programmatic Name; the lost-update guard does not depend on language.
        WriteModuleSourceTool tool = new WriteModuleSourceTool();
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "TestProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("source", "x = 1;"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("objectName", //$NON-NLS-1$
            "\u0414\u043E\u043A\u0443\u043C\u0435\u043D\u0442.\u041C\u043E\u0439\u0414\u043E\u043A"); //$NON-NLS-1$
        params.put("mode", "replace"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("expectedSource", "old content"); //$NON-NLS-1$ //$NON-NLS-2$

        String result = tool.execute(params);
        assertTrue(result.contains("Project not found")); //$NON-NLS-1$
    }

    @Test
    public void testReplaceWithOverwriteResolvesRussianObjectName()
    {
        WriteModuleSourceTool tool = new WriteModuleSourceTool();
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "TestProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("source", "x = 1;"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("objectName", //$NON-NLS-1$
            "\u0414\u043E\u043A\u0443\u043C\u0435\u043D\u0442.\u041C\u043E\u0439\u0414\u043E\u043A"); //$NON-NLS-1$
        params.put("mode", "replace"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("overwrite", "true"); //$NON-NLS-1$ //$NON-NLS-2$

        String result = tool.execute(params);
        assertTrue(result.contains("Project not found")); //$NON-NLS-1$
    }

    @Test
    public void testExpectedHashReachesProjectValidation()
    {
        // expectedHash is wired into execute() without disturbing resolution: with no
        // workspace, execute() still stops at "Project not found" before any file I/O.
        WriteModuleSourceTool tool = new WriteModuleSourceTool();
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "TestProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("source", "x = 1;"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("modulePath", "CommonModules/MyModule/Module.bsl"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("mode", "searchReplace"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("oldSource", "x = 0;"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("expectedHash", "deadbeefdeadbeef"); //$NON-NLS-1$ //$NON-NLS-2$

        String result = tool.execute(params);
        assertTrue(result.contains("Project not found")); //$NON-NLS-1$
    }

    @Test
    public void testExpectedHashResolvesRussianObjectName()
    {
        // Language-agnostic: the cheap hash guard does not depend on the object's
        // language; a Russian object Name still resolves by its programmatic Name.
        WriteModuleSourceTool tool = new WriteModuleSourceTool();
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "TestProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("source", "x = 1;"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("objectName", //$NON-NLS-1$
            "\u0414\u043E\u043A\u0443\u043C\u0435\u043D\u0442.\u041C\u043E\u0439\u0414\u043E\u043A"); //$NON-NLS-1$
        params.put("mode", "replace"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("expectedHash", "deadbeefdeadbeef"); //$NON-NLS-1$ //$NON-NLS-2$

        String result = tool.execute(params);
        assertTrue(result.contains("Project not found")); //$NON-NLS-1$
    }

    // ==================== line-delimiter detection (issue #305) ====================

    @Test
    public void testDetectDelimiterCrlfDominant()
    {
        assertEquals("\r\n", WriteModuleSourceTool.detectDominantDelimiter("a\r\nb\r\nc")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testDetectDelimiterLfOnly()
    {
        assertEquals("\n", WriteModuleSourceTool.detectDominantDelimiter("a\nb\nc")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testDetectDelimiterMixedPrefersMajority()
    {
        // two CRLF vs one bare LF -> CRLF wins
        assertEquals("\r\n", WriteModuleSourceTool.detectDominantDelimiter("a\r\nb\r\nc\nd")); //$NON-NLS-1$ //$NON-NLS-2$
        // two bare LF vs one CRLF -> LF wins
        assertEquals("\n", WriteModuleSourceTool.detectDominantDelimiter("a\nb\nc\r\nd")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testDetectDelimiterTieIsCrlf()
    {
        // one CRLF, one bare LF -> tie -> CRLF (the EDT/1C BSL convention)
        assertEquals("\r\n", WriteModuleSourceTool.detectDominantDelimiter("a\r\nb\nc")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testDetectDelimiterSingleLineOrEmptyIsNull()
    {
        assertNull(WriteModuleSourceTool.detectDominantDelimiter("single line, no break")); //$NON-NLS-1$
        assertNull(WriteModuleSourceTool.detectDominantDelimiter("")); //$NON-NLS-1$
        assertNull(WriteModuleSourceTool.detectDominantDelimiter(null));
    }

    /**
     * The trailing separator is dropped for ALL THREE spellings, not only the newline. A payload
     * ending in a bare carriage return splits into a trailing empty element exactly like one
     * ending in a newline, and keeping it spliced a blank line into the module.
     */
    @Test
    public void testSplitSourceLinesDropsTheTrailingElementForEverySeparator()
    {
        assertEquals(Arrays.asList("a", "b"), //$NON-NLS-1$ //$NON-NLS-2$
            WriteModuleSourceTool.splitSourceLines("a\rb\r")); //$NON-NLS-1$
        assertEquals(Arrays.asList("a", "b"), //$NON-NLS-1$ //$NON-NLS-2$
            WriteModuleSourceTool.splitSourceLines("a\nb\n")); //$NON-NLS-1$
        assertEquals(Arrays.asList("a", "b"), //$NON-NLS-1$ //$NON-NLS-2$
            WriteModuleSourceTool.splitSourceLines("a\r\nb\r\n")); //$NON-NLS-1$
        // No trailing separator at all: nothing to drop.
        assertEquals(Arrays.asList("a", "b"), //$NON-NLS-1$ //$NON-NLS-2$
            WriteModuleSourceTool.splitSourceLines("a\rb")); //$NON-NLS-1$
    }

    /**
     * The other edge of the same rule: exactly ONE trailing element goes, so the three
     * spellings arrive at the SAME list. Without this the widened condition could start eating
     * content instead of an artefact.
     * <p>
     * What this does NOT claim is that a blank line reaches the file: {@code writeFile} joins
     * {@code ["a", ""]} to {@code "a<delim>"} and appends nothing, so a trailing blank line is
     * normalized away - for every separator alike, which is the point. Before this change the
     * bare CR alone kept it, by the very inconsistency the fix removes.
     * </p>
     */
    @Test
    public void testSplitSourceLinesTreatsTheThreeSpellingsAlikeAtTheTail()
    {
        assertEquals(Arrays.asList("a", ""), //$NON-NLS-1$ //$NON-NLS-2$
            WriteModuleSourceTool.splitSourceLines("a\r\r")); //$NON-NLS-1$
        assertEquals(Arrays.asList("a", ""), //$NON-NLS-1$ //$NON-NLS-2$
            WriteModuleSourceTool.splitSourceLines("a\n\n")); //$NON-NLS-1$
        // A lone separator is a single empty line, not an empty list: size > 1 guards that.
        assertEquals(Arrays.asList(""), //$NON-NLS-1$
            WriteModuleSourceTool.splitSourceLines("\r")); //$NON-NLS-1$
    }

    /**
     * A second declaration written AFTER the opener on one line is invisible to every anchored
     * rule here: the scan counts one method, the balance check sees matching pairs, and the
     * result would be a method nested inside a method - invalid BSL reported as a success.
     */
    @Test
    public void testSourceDeclaringTwoMethodsOnOneLineRejected()
    {
        String crowded = "Procedure Added()\tFunction Hidden()\nEndFunction\nEndProcedure\n"; //$NON-NLS-1$
        assertMethodEditError("declares two methods", //$NON-NLS-1$
            WriteModuleSourceTool.applyMethodTargetedEdit(simpleModule(),
                "insertAfter", "Target", crowded)); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * The same blindness in the MODULE: a span would run straight through the hidden declaration
     * and a replaceMethod would take it with the target.
     */
    @Test
    public void testModuleDeclaringTwoMethodsOnOneLineRejected()
    {
        List<String> crowded = lines(
            "Procedure Target() Function Hidden()\nEndFunction\nEndProcedure\n"); //$NON-NLS-1$
        assertMethodEditError("declares two methods", //$NON-NLS-1$
            WriteModuleSourceTool.applyMethodTargetedEdit(crowded, "replaceMethod", "Target", //$NON-NLS-1$ //$NON-NLS-2$
                "Procedure Target()\nEndProcedure\n")); //$NON-NLS-1$
    }

    /**
     * The other edge, and the one that keeps the rule usable: a reserved word is a legal MEMBER
     * name after a dot, so an ordinary statement may carry the keyword twice. Only a DECLARATION
     * line is examined, and only past its own opener.
     */
    @Test
    public void testKeywordsAsMemberNamesInABodyAreNotASecondDeclaration()
    {
        List<String> body = lines(
            "Procedure Target()\n\tX = Object.Procedure + Other.Function;\nEndProcedure\n"); //$NON-NLS-1$
        WriteModuleSourceTool.MethodEditResult result =
            WriteModuleSourceTool.applyMethodTargetedEdit(body, "replaceMethod", "Target", //$NON-NLS-1$ //$NON-NLS-2$
                "Procedure Target()\n\tNew = 1;\nEndProcedure\n"); //$NON-NLS-1$
        assertNull("a member named after a keyword is not a declaration: " + result.error, //$NON-NLS-1$
            result.error);
    }

    /**
     * A malformed target closed by the WRONG terminator must not reach past it for the right one.
     * Doing so made the later closer the target's end, and a replaceMethod deleted the
     * module-level statement standing between them - while the post-edit syntax check passed,
     * because the replacement carried neither closer.
     */
    @Test
    public void testTargetClosedByTheWrongTerminatorIsRefused()
    {
        List<String> malformed = lines(
            "Procedure Target()\nEndFunction\nModuleValue = DangerousCall();\nEndProcedure\n"); //$NON-NLS-1$
        assertMethodEditError("no matching method terminator", //$NON-NLS-1$
            WriteModuleSourceTool.applyMethodTargetedEdit(malformed, "replaceMethod", "Target", //$NON-NLS-1$ //$NON-NLS-2$
                "Procedure Target()\nEndProcedure\n")); //$NON-NLS-1$
    }

    /**
     * The control for that rule: the wrong KIND of terminator in a NEIGHBOURING method is none of
     * this span's business, and refusing there would take away the ordinary case.
     */
    @Test
    public void testANeighbouringFunctionTerminatorDoesNotBreakTheProcedureSpan()
    {
        List<String> module = lines(
            "Procedure Target()\n\tX = 1;\nEndProcedure\n\nFunction Other()\n\tReturn 2;\nEndFunction\n"); //$NON-NLS-1$
        WriteModuleSourceTool.MethodEditResult result =
            WriteModuleSourceTool.applyMethodTargetedEdit(module, "replaceMethod", "Target", //$NON-NLS-1$ //$NON-NLS-2$
                "Procedure Target()\n\tX = 2;\nEndProcedure\n"); //$NON-NLS-1$
        assertNull("the neighbour's terminator is not this span's: " + result.error, result.error); //$NON-NLS-1$
        String joined = String.join("\n", result.newLines); //$NON-NLS-1$
        assertTrue("the neighbour must survive untouched: " + joined, //$NON-NLS-1$
            joined.contains("Function Other()\n\tReturn 2;\nEndFunction")); //$NON-NLS-1$
        assertTrue("and the target must have been replaced: " + joined, //$NON-NLS-1$
            joined.contains("X = 2;")); //$NON-NLS-1$
    }

    /**
     * BSL hides line breaks, so a body may begin on the declaration line - and a reserved word is
     * a legal member name after a dot. {@code Procedure Target() X = Object.Function();} is one
     * ordinary method, and the crowded-line rule must not read the member as a second declaration.
     */
    @Test
    public void testABodyStartingOnTheDeclarationLineIsNotASecondDeclaration()
    {
        List<String> module = lines(
            "Procedure Target() X = Object.Function();\nEndProcedure\n"); //$NON-NLS-1$
        WriteModuleSourceTool.MethodEditResult result =
            WriteModuleSourceTool.applyMethodTargetedEdit(module, "replaceMethod", "Target", //$NON-NLS-1$ //$NON-NLS-2$
                "Procedure Target()\n\tNew = 1;\nEndProcedure\n"); //$NON-NLS-1$
        assertNull("a member call on the declaration line is not a declaration: " + result.error, //$NON-NLS-1$
            result.error);
    }

    /**
     * The dangling member dot survives hidden trivia. {@code Value = Object.}, a comment line and
     * {@code EndFunction;} are the single expression {@code Object.EndFunction}, so the span must
     * walk past it to the real {@code EndProcedure} instead of calling the method malformed.
     */
    @Test
    public void testAMemberDotSurvivesACommentBeforeTheKeyword()
    {
        List<String> module = lines(
            "Procedure Target()\n\tValue = Object.\n\t// the member\n\tEndFunction;\nEndProcedure\n"); //$NON-NLS-1$
        WriteModuleSourceTool.MethodEditResult result =
            WriteModuleSourceTool.applyMethodTargetedEdit(module, "replaceMethod", "Target", //$NON-NLS-1$ //$NON-NLS-2$
                "Procedure Target()\n\tNew = 1;\nEndProcedure\n"); //$NON-NLS-1$
        assertNull("a member named after a terminator is not a terminator: " + result.error, //$NON-NLS-1$
            result.error);
    }

    /**
     * A pragma whose ARGUMENTS are split across lines is REFUSED, not delimited. Four different
     * shapes of it were each delimited wrongly here - a blank line before the declaration, the
     * parenthesis on its own line, a code line whose own balance is negative - and every wrong
     * boundary either rebinds the annotation to an inserted method or deletes the code above it.
     * A whole-line scanner may only edit what it can delimit.
     */
    @Test
    public void testASplitPragmaIsRefusedRatherThanDelimited()
    {
        List<String> module = lines(
            "&Instead(\n\t\"Original\")\nProcedure Target()\nEndProcedure\n"); //$NON-NLS-1$
        assertMethodEditError("pragma this scanner cannot delimit", //$NON-NLS-1$
            WriteModuleSourceTool.applyMethodTargetedEdit(module, "insertBefore", "Target", //$NON-NLS-1$ //$NON-NLS-2$
                "Procedure Added()\nEndProcedure\n")); //$NON-NLS-1$
    }

    /**
     * The mirror of the declaration case, on the TERMINATOR: {@code EndProcedure} after a dot is a
     * member name, so a body that starts on the declaration line with
     * {@code X = Object.EndProcedure;} is one ordinary method and must not be read as a method
     * that ends on its own opening line.
     */
    @Test
    public void testATerminatorNamedAsAMemberOnTheDeclarationLineIsNotATerminator()
    {
        List<String> module = lines(
            "Procedure Target() X = Object.EndProcedure;\nEndProcedure\n"); //$NON-NLS-1$
        WriteModuleSourceTool.MethodEditResult result =
            WriteModuleSourceTool.applyMethodTargetedEdit(module, "replaceMethod", "Target", //$NON-NLS-1$ //$NON-NLS-2$
                "Procedure Target()\n\tNew = 1;\nEndProcedure\n"); //$NON-NLS-1$
        assertNull("a member named after a terminator is not a terminator: " + result.error, //$NON-NLS-1$
            result.error);
    }

    /**
     * A second declaration whose parenthesis was moved to the next line is still a second
     * declaration: the scan would count one method and the balance check would see matching pairs.
     */
    @Test
    public void testASecondDeclarationWithItsParenthesisOnTheNextLineIsRejected()
    {
        List<String> crowded = lines(
            "Procedure Target() Procedure Hidden\n()\nEndProcedure\nEndProcedure\n"); //$NON-NLS-1$
        assertMethodEditError("declares two methods", //$NON-NLS-1$
            WriteModuleSourceTool.applyMethodTargetedEdit(crowded, "replaceMethod", "Target", //$NON-NLS-1$ //$NON-NLS-2$
                "Procedure Target()\nEndProcedure\n")); //$NON-NLS-1$
    }

    /**
     * A declaration written after something else on the line - here the tail of a split pragma -
     * is invisible to every anchored rule, so the module holds a method this tool cannot count or
     * check for a duplicate name. It is refused rather than silently skipped.
     */
    @Test
    public void testADeclarationAfterAPragmaTailIsRefusedAsUnaddressable()
    {
        List<String> module = lines(
            "&Instead(\n\t\"Original\") Procedure Added()\nEndProcedure\n\nProcedure Target()\nEndProcedure\n"); //$NON-NLS-1$
        assertMethodEditError("cannot address", //$NON-NLS-1$
            WriteModuleSourceTool.applyMethodTargetedEdit(module, "insertAfter", "Target", //$NON-NLS-1$ //$NON-NLS-2$
                "Procedure Added()\nEndProcedure\n")); //$NON-NLS-1$
    }

    /**
     * The keyword alone, with its name on the next line: hidden whitespace makes it a real method
     * that the anchored scan cannot see, so a duplicate name could be inserted beside it.
     */
    @Test
    public void testADeclarationSplitBeforeItsNameIsRefusedAsUnaddressable()
    {
        List<String> module = lines(
            "Procedure\nAdded()\nEndProcedure\n\nProcedure Target()\nEndProcedure\n"); //$NON-NLS-1$
        assertMethodEditError("cannot address", //$NON-NLS-1$
            WriteModuleSourceTool.applyMethodTargetedEdit(module, "insertAfter", "Target", //$NON-NLS-1$ //$NON-NLS-2$
                "Procedure Added()\nEndProcedure\n")); //$NON-NLS-1$
    }

    /**
     * The edge that keeps that rule honest: a reserved word is a legal member name, so
     * {@code Value = Object.} followed by {@code Procedure} on its own line is ONE expression and
     * not a declaration at all.
     */
    @Test
    public void testAKeywordAloneAfterAMemberDotIsNotADeclaration()
    {
        List<String> module = lines(
            "Procedure Target()\n\tValue = Object.\n\tProcedure;\nEndProcedure\n"); //$NON-NLS-1$
        WriteModuleSourceTool.MethodEditResult result =
            WriteModuleSourceTool.applyMethodTargetedEdit(module, "replaceMethod", "Target", //$NON-NLS-1$ //$NON-NLS-2$
                "Procedure Target()\n\tNew = 1;\nEndProcedure\n"); //$NON-NLS-1$
        assertNull("a member reached across a line break is not a declaration: " + result.error, //$NON-NLS-1$
            result.error);
    }

    /**
     * The same refusal with a comment inside the pragma - and the reason it is a refusal rather
     * than another special case: the comment is one more shape the boundary has to be guessed
     * through, and a wrong guess here silently rebinds the annotation.
     */
    @Test
    public void testASplitPragmaWithACommentInsideIsRefusedToo()
    {
        List<String> module = lines(
            "&Instead(\n\t// why\n\t\"Original\")\nProcedure Target()\nEndProcedure\n"); //$NON-NLS-1$
        assertMethodEditError("pragma this scanner cannot delimit", //$NON-NLS-1$
            WriteModuleSourceTool.applyMethodTargetedEdit(module, "insertBefore", "Target", //$NON-NLS-1$ //$NON-NLS-2$
                "Procedure Added()\nEndProcedure\n")); //$NON-NLS-1$
    }

    /**
     * Whitespace around the member dot is hidden trivia on BOTH sides, so neither a fixed-width
     * lookbehind nor a base-token walk that stops at the first space may decide what a word is.
     */
    @Test
    public void testWhitespaceAroundTheMemberDotDoesNotMakeAKeywordSyntax()
    {
        List<String> spacedAfter = lines(
            "Procedure Target() X = Object. EndProcedure;\nEndProcedure\n"); //$NON-NLS-1$
        assertNull("a member name after a spaced dot is not an inline terminator", //$NON-NLS-1$
            WriteModuleSourceTool.applyMethodTargetedEdit(spacedAfter, "replaceMethod", "Target", //$NON-NLS-1$ //$NON-NLS-2$
                "Procedure Target()\n\tNew = 1;\nEndProcedure\n").error); //$NON-NLS-1$

        List<String> spacedBefore = lines(
            "Procedure Target()\n\tValue = Object .\n\tEndFunction;\nEndProcedure\n"); //$NON-NLS-1$
        assertNull("a base separated from its dot is still a member access", //$NON-NLS-1$
            WriteModuleSourceTool.applyMethodTargetedEdit(spacedBefore, "replaceMethod", "Target", //$NON-NLS-1$ //$NON-NLS-2$
                "Procedure Target()\n\tNew = 1;\nEndProcedure\n").error); //$NON-NLS-1$
    }

    /**
     * Punctuation inside a comment is not syntax, so the refusal must fire on the PRAGMA and not
     * on the comment's stray parenthesis - the reason has to name what is really wrong.
     */
    @Test
    public void testAPragmaWithAParenthesisInItsCommentIsRefusedForTheRightReason()
    {
        List<String> module = lines(
            "&Instead(\n\t// why )\n\t\"Original\")\nProcedure Target()\nEndProcedure\n"); //$NON-NLS-1$
        assertMethodEditError("pragma this scanner cannot delimit", //$NON-NLS-1$
            WriteModuleSourceTool.applyMethodTargetedEdit(module, "insertBefore", "Target", //$NON-NLS-1$ //$NON-NLS-2$
                "Procedure Added()\nEndProcedure\n")); //$NON-NLS-1$
    }

    /**
     * A numeric literal ends in a dot too, and the dot before a terminator does not make it a
     * member name: "Value = 1. EndProcedure" really does end the method on its opening line, and
     * missing that let the span borrow a later closer and delete the code in between.
     */
    @Test
    public void testANumericLiteralBeforeAnInlineTerminatorIsNotAMemberAccess()
    {
        List<String> module = lines(
            "Procedure Target() Value = 1. EndProcedure\nModuleValue = 1;\nEndProcedure\n"); //$NON-NLS-1$
        assertMethodEditError("cannot address", //$NON-NLS-1$
            WriteModuleSourceTool.applyMethodTargetedEdit(module, "replaceMethod", "Target", //$NON-NLS-1$ //$NON-NLS-2$
                "Procedure Target()\nEndProcedure\n")); //$NON-NLS-1$
    }

    /**
     * The module that used to lose its previous method: a target standing after a method carrying
     * a split pragma was handed that whole method as its preamble and replaceMethod deleted it.
     * Now the module is refused before any of that, which is the outcome that cannot destroy
     * anything.
     */
    @Test
    public void testAModuleWhosePreviousMethodCarriesASplitPragmaIsRefused()
    {
        List<String> module = lines(
            "&Instead(\n\t\"Original\")\nProcedure Other()\nEndProcedure\nProcedure Target()\nEndProcedure\n"); //$NON-NLS-1$
        assertMethodEditError("pragma this scanner cannot delimit", //$NON-NLS-1$
            WriteModuleSourceTool.applyMethodTargetedEdit(module, "replaceMethod", "Target", //$NON-NLS-1$ //$NON-NLS-2$
                "Procedure Target()\n\tNew = 1;\nEndProcedure\n")); //$NON-NLS-1$
    }

    /**
     * A bare async modifier carrying a trailing comment is still part of the declaration below it.
     * Judged on the raw line the comment hid that, and an insertBefore bound Async to the inserted
     * method while quietly making the target synchronous.
     */
    @Test
    public void testAnAsyncModifierWithATrailingCommentStaysWithItsDeclaration()
    {
        List<String> module = lines(
            "Async // why\nProcedure Target()\nEndProcedure\n"); //$NON-NLS-1$
        WriteModuleSourceTool.MethodEditResult result =
            WriteModuleSourceTool.applyMethodTargetedEdit(module, "insertBefore", "Target", //$NON-NLS-1$ //$NON-NLS-2$
                "Procedure Added()\nEndProcedure\n"); //$NON-NLS-1$
        assertNull("the insert must be accepted: " + result.error, result.error); //$NON-NLS-1$
        String joined = String.join("\n", result.newLines); //$NON-NLS-1$
        assertTrue("the new method must go above the modifier: " + joined, //$NON-NLS-1$
            joined.indexOf("Procedure Added()") < joined.indexOf("Async")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * A pragma whose arguments were put on the line BELOW it looks complete on its own line, so a
     * per-line balance admits it - and the preamble then stops at the argument tail, leaving the
     * pragma outside the method it binds to.
     */
    @Test
    public void testAPragmaWhoseArgumentsStartOnTheNextLineIsRefused()
    {
        List<String> module = lines(
            "&Instead\n(\n\t\"Original\")\nProcedure Target()\nEndProcedure\n"); //$NON-NLS-1$
        assertMethodEditError("pragma this scanner cannot delimit", //$NON-NLS-1$
            WriteModuleSourceTool.applyMethodTargetedEdit(module, "insertBefore", "Target", //$NON-NLS-1$ //$NON-NLS-2$
                "Procedure Added()\nEndProcedure\n")); //$NON-NLS-1$
    }

    /**
     * A pragma line carrying CODE after it: the walk owned the whole line as preamble, so a
     * replaceMethod cleared the statement riding on it together with the target - and the balance
     * check saw a healed result.
     */
    @Test
    public void testAPragmaLineCarryingCodeIsRefused()
    {
        List<String> module = lines(
            "&AtClient ModuleValue = DangerousCall();\nProcedure Target()\nEndProcedure\n"); //$NON-NLS-1$
        assertMethodEditError("pragma this scanner cannot delimit", //$NON-NLS-1$
            WriteModuleSourceTool.applyMethodTargetedEdit(module, "replaceMethod", "Target", //$NON-NLS-1$ //$NON-NLS-2$
                "Procedure Target()\n\tNew = 1;\nEndProcedure\n")); //$NON-NLS-1$
    }

    /**
     * The control for the widened declaration shape: whitespace after a member dot is hidden, and
     * an operator is not a method name. "X = Object. Function + (1);" is an ordinary expression.
     */
    @Test
    public void testASpacedMemberExpressionIsNotADeclaration()
    {
        List<String> module = lines(
            "Procedure Target()\n\tX = Object. Function + (1);\nEndProcedure\n"); //$NON-NLS-1$
        WriteModuleSourceTool.MethodEditResult result =
            WriteModuleSourceTool.applyMethodTargetedEdit(module, "replaceMethod", "Target", //$NON-NLS-1$ //$NON-NLS-2$
                "Procedure Target()\n\tNew = 1;\nEndProcedure\n"); //$NON-NLS-1$
        assertNull("a spaced member expression is not a declaration: " + result.error, //$NON-NLS-1$
            result.error);
    }

    /**
     * And the control that keeps ordinary pragmas working: a complete one on its own line, with or
     * without arguments, is still owned by the declaration below it.
     */
    @Test
    public void testACompletePragmaOnItsOwnLineIsStillOwned()
    {
        List<String> module = lines(
            "&Instead(\"Original\")\n&AtClient\nProcedure Target()\nEndProcedure\n"); //$NON-NLS-1$
        WriteModuleSourceTool.MethodEditResult result =
            WriteModuleSourceTool.applyMethodTargetedEdit(module, "insertBefore", "Target", //$NON-NLS-1$ //$NON-NLS-2$
                "Procedure Added()\nEndProcedure\n"); //$NON-NLS-1$
        assertNull("a one-line pragma must still be addressable: " + result.error, result.error); //$NON-NLS-1$
        String joined = String.join("\n", result.newLines); //$NON-NLS-1$
        assertTrue("the new method must go above both pragmas: " + joined, //$NON-NLS-1$
            joined.indexOf("Procedure Added()") < joined.indexOf("&Instead(")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Whitespace between a pragma name and its arguments is hidden trivia, so "&Instead (...)" is
     * an ordinary one-line pragma and must stay addressable.
     */
    @Test
    public void testAPragmaWithSpaceBeforeItsArgumentsIsStillOwned()
    {
        List<String> module = lines(
            "&Instead (\"Original\")\nProcedure Target()\nEndProcedure\n"); //$NON-NLS-1$
        WriteModuleSourceTool.MethodEditResult result =
            WriteModuleSourceTool.applyMethodTargetedEdit(module, "insertBefore", "Target", //$NON-NLS-1$ //$NON-NLS-2$
                "Procedure Added()\nEndProcedure\n"); //$NON-NLS-1$
        assertNull("a spaced one-line pragma must stay addressable: " + result.error, result.error); //$NON-NLS-1$
    }

    /**
     * A reserved member reached ACROSS a line break is not a declaration: "X = Object." then
     * "Function And (Condition);" is the single expression Object.Function, and reading it as a
     * declaration named "And" bounded the enclosing method before its real terminator.
     */
    @Test
    public void testAMemberReachedAcrossALineBreakIsNotADeclaration()
    {
        List<String> module = lines(
            "Procedure Target()\n\tX = Object.\n\tFunction And (Condition);\nEndProcedure\n"); //$NON-NLS-1$
        WriteModuleSourceTool.MethodEditResult result =
            WriteModuleSourceTool.applyMethodTargetedEdit(module, "replaceMethod", "Target", //$NON-NLS-1$ //$NON-NLS-2$
                "Procedure Target()\n\tNew = 1;\nEndProcedure\n"); //$NON-NLS-1$
        assertNull("a member across a line break is not a declaration: " + result.error, //$NON-NLS-1$
            result.error);
    }

    /**
     * A method NAME has to be an identifier. "Procedure +()" was accepted as one complete method,
     * so the payload satisfied the exactly-one-method contract and invalid BSL was written - the
     * balance check only counts block keywords.
     */
    @Test
    public void testAPayloadWhoseMethodNameIsNotAnIdentifierIsRejected()
    {
        assertMethodEditError("exactly one", //$NON-NLS-1$
            WriteModuleSourceTool.applyMethodTargetedEdit(simpleModule(), "insertAfter", "Target", //$NON-NLS-1$ //$NON-NLS-2$
                "Procedure +()\nEndProcedure\n")); //$NON-NLS-1$
    }

    /**
     * The dangling-dot exemption belongs to EVERY per-line rule, not just the span scan: a member
     * call split after its dot ("Value = Object." then "EndFunction(Arg);") is one expression, and
     * the inline-terminator rule used to read it as a method ending on that line.
     */
    @Test
    public void testAMemberCallSplitAfterItsDotIsNotAnInlineTerminator()
    {
        List<String> module = lines(
            "Procedure Target()\n\tValue = Object.\n\tEndFunction(Arg);\nEndProcedure\n"); //$NON-NLS-1$
        assertNull("a member call across a line break is not a terminator", //$NON-NLS-1$
            WriteModuleSourceTool.applyMethodTargetedEdit(module, "replaceMethod", "Target", //$NON-NLS-1$ //$NON-NLS-2$
                "Procedure Target()\n\tNew = 1;\nEndProcedure\n").error); //$NON-NLS-1$
    }

    /**
     * The same expression split once more: "Value = Object.", "Function And", "(Condition);" is
     * still Object.Function And (Condition), and the split-declaration rule read the middle line as
     * a declaration whose parenthesis had been moved.
     */
    @Test
    public void testAMemberNameSplitFromItsArgumentsIsNotASplitDeclaration()
    {
        List<String> module = lines(
            "Procedure Target()\n\tValue = Object.\n\tFunction And\n\t(Condition);\nEndProcedure\n"); //$NON-NLS-1$
        assertNull("a member name across a line break is not a declaration", //$NON-NLS-1$
            WriteModuleSourceTool.applyMethodTargetedEdit(module, "replaceMethod", "Target", //$NON-NLS-1$ //$NON-NLS-2$
                "Procedure Target()\n\tNew = 1;\nEndProcedure\n").error); //$NON-NLS-1$
    }

    /**
     * A parameter list that never closes: the span was emitted as complete, and the balance check
     * counts only block keywords, so invalid BSL passed the exactly-one-method contract.
     */
    @Test
    public void testADeclarationWhoseParameterListDoesNotCloseIsRefused()
    {
        assertMethodEditError("parameter list does not close", //$NON-NLS-1$
            WriteModuleSourceTool.applyMethodTargetedEdit(simpleModule(), "insertAfter", "Target", //$NON-NLS-1$ //$NON-NLS-2$
                "Procedure Added(\nEndProcedure\n")); //$NON-NLS-1$
    }

    /**
     * A method named after a BLOCK keyword is refused through the checker's own set - the one this
     * tool already treats as authoritative - rather than through a keyword list invented here.
     */
    @Test
    public void testAMethodNamedAfterABlockKeywordIsRefused()
    {
        assertMethodEditError("named after a block keyword", //$NON-NLS-1$
            WriteModuleSourceTool.applyMethodTargetedEdit(simpleModule(), "insertAfter", "Target", //$NON-NLS-1$ //$NON-NLS-2$
                "Procedure If()\nEndProcedure\n")); //$NON-NLS-1$
    }

    /**
     * The walk that replaced the pragma regex must not be MORE permissive than it was: a nested
     * opener is not a closed argument list, and taking the first ")" for the matching one accepted
     * a malformed pragma the pattern rejected.
     */
    @Test
    public void testAPragmaWithANestedOpenerIsStillRefused()
    {
        List<String> module = lines(
            "&Instead((\"Original\")\nProcedure Target()\nEndProcedure\n"); //$NON-NLS-1$
        assertMethodEditError("pragma this scanner cannot delimit", //$NON-NLS-1$
            WriteModuleSourceTool.applyMethodTargetedEdit(module, "insertBefore", "Target", //$NON-NLS-1$ //$NON-NLS-2$
                "Procedure Added()\nEndProcedure\n")); //$NON-NLS-1$
    }

    /**
     * And not more permissive about SPACING either: Character.isWhitespace accepts the C0
     * separators, which the replaced pattern did not, so pragmas glued together with a FILE
     * SEPARATOR must still be refused.
     */
    @Test
    public void testPragmasGluedWithAControlCharacterAreStillRefused()
    {
        List<String> module = lines(
            "&AtClient\u001C&AtServer\nProcedure Target()\nEndProcedure\n"); //$NON-NLS-1$
        assertMethodEditError("pragma this scanner cannot delimit", //$NON-NLS-1$
            WriteModuleSourceTool.applyMethodTargetedEdit(module, "insertBefore", "Target", //$NON-NLS-1$ //$NON-NLS-2$
                "Procedure Added()\nEndProcedure\n")); //$NON-NLS-1$
    }

    /**
     * The last direction the walk could differ from the pattern it replaced: a pragma name holding
     * a Unicode number outside Nd. The pattern accepted it, so the walk must too - otherwise a
     * module carrying such a pragma is refused for no reason.
     */
    @Test
    public void testAPragmaNameWithANonDecimalNumberIsStillOwned()
    {
        List<String> module = lines(
            "&X\u00B2(\"Original\")\nProcedure Target()\nEndProcedure\n"); //$NON-NLS-1$
        WriteModuleSourceTool.MethodEditResult result =
            WriteModuleSourceTool.applyMethodTargetedEdit(module, "insertBefore", "Target", //$NON-NLS-1$ //$NON-NLS-2$
                "Procedure Added()\nEndProcedure\n"); //$NON-NLS-1$
        assertNull("a pragma name is [\\p{L}\\p{N}_]+, not just letters and Nd: " + result.error, //$NON-NLS-1$
            result.error);
    }

    /**
     * A parameter list wrapped onto the next line is ordinary formatting, not a broken
     * declaration: the newline inside it is hidden trivia. Refusing it would take every
     * method-targeted edit away from a module that merely wraps a long signature.
     */
    @Test
    public void testAParameterListThatWrapsOntoTheNextLineIsStillAddressable()
    {
        List<String> module = lines("Procedure ExportData(\n" //$NON-NLS-1$
            + "    Value, Options)\n" //$NON-NLS-1$
            + "EndProcedure\n" //$NON-NLS-1$
            + "\n" //$NON-NLS-1$
            + "Procedure Target()\n" //$NON-NLS-1$
            + "EndProcedure\n"); //$NON-NLS-1$
        WriteModuleSourceTool.MethodEditResult result =
            WriteModuleSourceTool.applyMethodTargetedEdit(module, "insertBefore", "Target", //$NON-NLS-1$ //$NON-NLS-2$
                "Procedure Added()\nEndProcedure\n"); //$NON-NLS-1$
        assertNull("a wrapped parameter list closes, just not on the first line: " + result.error, //$NON-NLS-1$
            result.error);
    }

    /**
     * The inverse of the dangling dot, and just as valid: the dot STARTS the continuation line.
     * "Value = Object" then ".EndFunction();" is one member call - a reserved word is a legal
     * member name - so the terminator spelling on that line does not close a method.
     */
    @Test
    public void testALeadingDotContinuationDoesNotLookLikeATerminator()
    {
        List<String> module = lines("Procedure Target()\n" //$NON-NLS-1$
            + "    Value = Object\n" //$NON-NLS-1$
            + "        .EndFunction();\n" //$NON-NLS-1$
            + "EndProcedure\n"); //$NON-NLS-1$
        WriteModuleSourceTool.MethodEditResult result =
            WriteModuleSourceTool.applyMethodTargetedEdit(module, "insertBefore", "Target", //$NON-NLS-1$ //$NON-NLS-2$
                "Procedure Added()\nEndProcedure\n"); //$NON-NLS-1$
        assertNull("a leading dot continues the line above it: " + result.error, result.error); //$NON-NLS-1$
    }

    /**
     * And the refusal the first of those two fixes relaxes must still fire on the shape it was
     * written for: a parameter list that never closes at all.
     */
    @Test
    public void testAParameterListThatNeverClosesIsStillRefused()
    {
        List<String> module = lines("Procedure Broken(\n" //$NON-NLS-1$
            + "    Value, Options\n" //$NON-NLS-1$
            + "EndProcedure\n" //$NON-NLS-1$
            + "\n" //$NON-NLS-1$
            + "Procedure Target()\n" //$NON-NLS-1$
            + "EndProcedure\n"); //$NON-NLS-1$
        assertMethodEditError("parameter list does not close", //$NON-NLS-1$
            WriteModuleSourceTool.applyMethodTargetedEdit(module, "insertBefore", "Target", //$NON-NLS-1$ //$NON-NLS-2$
                "Procedure Added()\nEndProcedure\n")); //$NON-NLS-1$
    }

    /**
     * The relaxed parameter walk must stop where the METHOD does. A list that only closes
     * after the terminator has not closed inside the candidate method: the span ends at that
     * terminator, so replaceMethod would leave the stray ")" behind and the block-balance
     * check - which counts keywords, not parentheses - would call the result healthy.
     */
    @Test
    public void testAParameterListClosingAfterTheTerminatorIsNotClosed()
    {
        List<String> module = lines("Procedure Target(\n" //$NON-NLS-1$
            + "EndProcedure\n" //$NON-NLS-1$
            + ")\n"); //$NON-NLS-1$
        assertMethodEditError("parameter list does not close", //$NON-NLS-1$
            WriteModuleSourceTool.applyMethodTargetedEdit(module, "replaceMethod", "Target", //$NON-NLS-1$ //$NON-NLS-2$
                "Procedure Target()\nEndProcedure\n")); //$NON-NLS-1$
    }

    /**
     * The name is not the whole contract. Replacing a Function with a Procedure of the same name
     * takes the return value away from every expression that consumes Target(), and no check
     * downstream can see it: Function/EndFunction and Procedure/EndProcedure are each balanced.
     */
    @Test
    public void testReplaceMethodRefusesToTurnAFunctionIntoAProcedure()
    {
        List<String> module = lines("Function Target()\n" //$NON-NLS-1$
            + "    Return 1;\n" //$NON-NLS-1$
            + "EndFunction\n"); //$NON-NLS-1$
        assertMethodEditError("does not change the kind of a method", //$NON-NLS-1$
            WriteModuleSourceTool.applyMethodTargetedEdit(module, "replaceMethod", "Target", //$NON-NLS-1$ //$NON-NLS-2$
                "Procedure Target()\nEndProcedure\n")); //$NON-NLS-1$
    }

    /**
     * And the other direction, which is no safer: a caller that ignores a return value compiles,
     * but the module now promises one it never promised before.
     */
    @Test
    public void testReplaceMethodRefusesToTurnAProcedureIntoAFunction()
    {
        List<String> module = lines("Procedure Target()\n" //$NON-NLS-1$
            + "EndProcedure\n"); //$NON-NLS-1$
        assertMethodEditError("does not change the kind of a method", //$NON-NLS-1$
            WriteModuleSourceTool.applyMethodTargetedEdit(module, "replaceMethod", "Target", //$NON-NLS-1$ //$NON-NLS-2$
                "Function Target()\n    Return 1;\nEndFunction\n")); //$NON-NLS-1$
    }

    /**
     * Annotations separated by BLANK runs all bind to the declaration below them - the
     * whitespace between them is hidden trivia. A span that starts at the nearer one leaves
     * the further annotation behind: replaceMethod keeps a stale directive, and insertBefore
     * silently rebinds it to the method being inserted.
     */
    @Test
    public void testInsertBeforeCrossesRepeatedBlankRunsBetweenAnnotations()
    {
        List<String> current = lines("&AtServer\n" //$NON-NLS-1$
            + "\n" //$NON-NLS-1$
            + "&Around(\"Original\")\n" //$NON-NLS-1$
            + "\n" //$NON-NLS-1$
            + "Procedure Target()\n" //$NON-NLS-1$
            + "EndProcedure\n"); //$NON-NLS-1$
        WriteModuleSourceTool.MethodEditResult result =
            WriteModuleSourceTool.applyMethodTargetedEdit(current, "insertBefore", "Target", //$NON-NLS-1$ //$NON-NLS-2$
                "Procedure Added()\nEndProcedure\n"); //$NON-NLS-1$
        assertNull(result.error);
        String joined = String.join("\n", result.newLines); //$NON-NLS-1$
        assertEquals("the insert must land above BOTH annotations", //$NON-NLS-1$
            "Procedure Added()\nEndProcedure\n\n&AtServer\n\n&Around(\"Original\")\n\n" //$NON-NLS-1$
                + "Procedure Target()\nEndProcedure", joined); //$NON-NLS-1$
    }

    /**
     * A C0 separator is not BSL whitespace, so a line ending in "Object." followed by one does
     * NOT leave a dangling member dot. Trimming it away made the next terminator look like a
     * member name, and the span then ran past the real end of the method.
     */
    @Test
    public void testAControlCharacterAfterADotDoesNotSuppressTheTerminator()
    {
        List<String> module = lines("Procedure Target()\n" //$NON-NLS-1$
            + "    Value = Object.\u001C\n" //$NON-NLS-1$
            + "EndProcedure\n" //$NON-NLS-1$
            + "ModuleValue = 1;\n"); //$NON-NLS-1$
        WriteModuleSourceTool.MethodEditResult result =
            WriteModuleSourceTool.applyMethodTargetedEdit(module, "replaceMethod", "Target", //$NON-NLS-1$ //$NON-NLS-2$
                "Procedure Target()\nEndProcedure\n"); //$NON-NLS-1$
        assertNull("the terminator owns its line and closes the method: " + result.error, //$NON-NLS-1$
            result.error);
        assertTrue("module-level code below the method must survive", //$NON-NLS-1$
            String.join("\n", result.newLines).contains("ModuleValue = 1;")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * And the member BASE is read with the same identifier class as everything else here:
     * "Object\u00B2." does leave a dangling dot, so the "EndProcedure;" below it is a member
     * call and not this method's closer. Judged char-wise, that closer was accepted and
     * the body statement after it was left behind as module-level code.
     */
    @Test
    public void testAMemberBaseEndingInANonDecimalNumberStillDanglesItsDot()
    {
        List<String> module = lines("Procedure Target()\n" //$NON-NLS-1$
            + "    Value = Object\u00B2.\n" //$NON-NLS-1$
            + "EndProcedure;\n" //$NON-NLS-1$
            + "    Other = 2;\n"); //$NON-NLS-1$
        assertMethodEditError("target span is incomplete", //$NON-NLS-1$
            WriteModuleSourceTool.applyMethodTargetedEdit(module, "replaceMethod", "Target", //$NON-NLS-1$ //$NON-NLS-2$
                "Procedure Target()\nEndProcedure\n")); //$NON-NLS-1$
    }

    // ==================== Modules of adopted objects (#711) ====================
    //
    // After the text is written, the module of an object ADOPTED into an extension is switched from
    // None to Extended (AdoptedModuleState, pinned on its own in AdoptedModuleStateTest). These pin
    // what the TOOL does with the step's result: the response key and paragraph, and the error that
    // replaces the success when the step fails - the text is written by then, so the error says so.

    private static List<String> twoLines()
    {
        return Arrays.asList("A", "B"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** Every write outside an adopted module answers exactly as it did before #711. */
    @Test
    public void testANotApplicableModuleStateLeavesTheResponseAsItWas()
    {
        assertEquals("---\ntool: write_module_source\nprojectName: P\nmodulePath: CommonModules/OK/Module.bsl\n" //$NON-NLS-1$
            + "mode: append\nstatus: success\nlinesAfter: 2\nsyntaxCheck: passed\nlinesBefore: 1\n" //$NON-NLS-1$
            + "contentHash: 0123456789abcdef\n" //$NON-NLS-1$
            + "syntaxCheckScope: block balance and repeated method names only\n---\n" //$NON-NLS-1$
            + "File written successfully", //$NON-NLS-1$
            WriteModuleSourceTool.buildSuccessResponse("P", "CommonModules/OK/Module.bsl", "append", false, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                twoLines(), true, 1, "0123456789abcdef", null, AdoptedModuleState.Result.notApplicable()));
        assertEquals("---\ntool: write_module_source\nprojectName: P\nmodulePath: CommonModules/OK/Module.bsl\n" //$NON-NLS-1$
            + "mode: replace\nstatus: success\nlinesAfter: 2\nsyntaxCheck: skipped\nnewFile: true\n" //$NON-NLS-1$
            + "contentHash: 0123456789abcdef\n" //$NON-NLS-1$
            + "syntaxCheckScope: block balance and repeated method names only\n---\n" //$NON-NLS-1$
            + "File written successfully", //$NON-NLS-1$
            WriteModuleSourceTool.buildSuccessResponse("P", "CommonModules/OK/Module.bsl", "replace", true, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                twoLines(), false, 0, "0123456789abcdef", null, AdoptedModuleState.Result.notApplicable()));
    }

    @Test
    public void testASwitchIsReportedInTheFrontmatterAndExplainedInTheBody()
    {
        AdoptedModuleState.Result switched = AdoptedModuleStateTestFixtures.switched();
        String response = WriteModuleSourceTool.buildSuccessResponse("tests", //$NON-NLS-1$
            "CommonModules/DrySignal/Module.bsl", "replace", false, twoLines(), false, 0, null, null, switched); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(response, response.contains("\nmoduleExtensionState: switchedToExtended\n")); //$NON-NLS-1$
        assertTrue("the key belongs to the frontmatter", //$NON-NLS-1$
            response.indexOf("moduleExtensionState") < response.indexOf("\n---\n", 4)); //$NON-NLS-1$ //$NON-NLS-2$
        assertNotNull(switched.bodySentence());
        assertTrue(response, response.endsWith("File written successfully\n\n" + switched.bodySentence())); //$NON-NLS-1$
        assertTrue(response, response.contains("'CommonModule.DrySignal'")); //$NON-NLS-1$
    }

    @Test
    public void testTheModuleStateKeyFollowsNormalizedCharacters()
    {
        String response = WriteModuleSourceTool.buildSuccessResponse("tests", //$NON-NLS-1$
            "CommonModules/DrySignal/Module.bsl", "append", false, twoLines(), true, 1, null, "EM DASH x1", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            AdoptedModuleStateTestFixtures.switched());
        assertTrue(response, response.indexOf("normalizedCharacters") >= 0); //$NON-NLS-1$
        assertTrue(response,
            response.indexOf("normalizedCharacters") < response.indexOf("moduleExtensionState")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** A paragraph on every write into an already-Extended module would be noise: the key says it. */
    @Test
    public void testAnAlreadyExtendedModuleCarriesOnlyTheKeyWhenItsExportDrained()
    {
        String response = WriteModuleSourceTool.buildSuccessResponse("tests", //$NON-NLS-1$
            "CommonModules/DrySignal/Module.bsl", "append", false, twoLines(), true, 1, null, null, //$NON-NLS-1$ //$NON-NLS-2$
            AdoptedModuleStateTestFixtures.alreadyExtended(BuildUtils.DiskExportState.DRAINED));
        assertTrue(response, response.contains("\nmoduleExtensionState: alreadyExtended\n")); //$NON-NLS-1$
        assertTrue(response, response.endsWith("\n---\nFile written successfully")); //$NON-NLS-1$
    }

    /**
     * A module that already was Extended - EDT's own listener may flip the model first - whose .mdo export is not
     * confirmed is no success either: the write answers the error that says the text is written and that the state
     * is Extended in EDT's model (#743 review: one evidence, one verdict).
     */
    @Test
    public void testAnAlreadyExtendedModuleWhoseExportIsUnconfirmedIsAnErrorAfterMutation()
    {
        AdoptedModuleState.Result pending =
            AdoptedModuleStateTestFixtures.alreadyExtended(BuildUtils.DiskExportState.PENDING);
        assertTrue(pending.failed());
        boolean[] built = new boolean[1];
        JsonObject error = JsonParser.parseString(WriteModuleSourceTool.finishWrite(null, () -> pending, state -> {
            built[0] = true;
            return "success"; //$NON-NLS-1$
        })).getAsJsonObject();
        assertFalse("no success response may be built for an unconfirmed export", built[0]); //$NON-NLS-1$
        assertFalse(error.get("success").getAsBoolean()); //$NON-NLS-1$
        assertTrue(error.get("mutationCommitted").getAsBoolean()); //$NON-NLS-1$
        String message = error.get("error").getAsString(); //$NON-NLS-1$
        assertEquals(pending.failureMessage(), message);
        assertTrue(message, message.contains("is already Extended in EDT's model")); //$NON-NLS-1$
        assertTrue(message, message.contains("was not confirmed within 60s")); //$NON-NLS-1$
        assertTrue(message, message.contains("do not re-send the original edit")); //$NON-NLS-1$
    }

    /**
     * A failed step must turn the write into an error - and an error that says the text IS written
     * (mutationCommitted:true), so neither the caller nor the e2e harness takes it for a refusal.
     */
    @Test
    public void testAFailedStepTurnsTheWriteIntoAnErrorAfterMutation()
    {
        AdoptedModuleState.Result failed = AdoptedModuleStateTestFixtures.failedForWantOfAModel();
        assertTrue(failed.failed());
        boolean[] built = new boolean[1];
        String json = WriteModuleSourceTool.finishWrite(null, () -> failed, state -> {
            built[0] = true;
            return "success"; //$NON-NLS-1$
        });
        assertFalse("no success response may be built for a failed step", built[0]); //$NON-NLS-1$
        JsonObject error = JsonParser.parseString(json).getAsJsonObject();
        assertFalse(error.get("success").getAsBoolean()); //$NON-NLS-1$
        assertTrue("the text is written: the error must say the mutation committed", //$NON-NLS-1$
            error.get("mutationCommitted").getAsBoolean()); //$NON-NLS-1$
        assertEquals(failed.failureMessage(), error.get("error").getAsString()); //$NON-NLS-1$
    }

    @Test
    public void testAnUnconfirmedExportOfASwitchIsAnErrorAfterMutation()
    {
        AdoptedModuleState.Result unconfirmed = AdoptedModuleStateTestFixtures.exportNotConfirmed();
        JsonObject error = JsonParser.parseString(
            WriteModuleSourceTool.finishWrite(null, () -> unconfirmed, state -> "success")).getAsJsonObject(); //$NON-NLS-1$
        assertTrue(error.get("mutationCommitted").getAsBoolean()); //$NON-NLS-1$
        assertTrue(error.get("error").getAsString(), //$NON-NLS-1$
            error.get("error").getAsString().contains("not confirmed")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * A switch whose .mdo, read back to the end of the budget, never carried the line is no success - even when
     * EDT's export queue drained, which it does also when it fails to write the file: the write answers the error
     * that says the text is written, and nothing says the .mdo was exported (#743 review).
     */
    @Test
    public void testASwitchWhoseMdoNeverCarriesTheLineIsAnErrorAfterMutation()
    {
        AdoptedModuleState.Result notOnDisk = AdoptedModuleStateTestFixtures.switchedButNotOnDisk();
        assertTrue(notOnDisk.failed());
        boolean[] built = new boolean[1];
        JsonObject error = JsonParser.parseString(WriteModuleSourceTool.finishWrite(null, () -> notOnDisk, state -> {
            built[0] = true;
            return "success"; //$NON-NLS-1$
        })).getAsJsonObject();
        assertFalse("no success response may be built for a line that never reached the .mdo", built[0]); //$NON-NLS-1$
        assertTrue(error.get("mutationCommitted").getAsBoolean()); //$NON-NLS-1$
        String message = error.get("error").getAsString(); //$NON-NLS-1$
        assertTrue(message, message.contains("did not carry <module>Extended</module> within 60s")); //$NON-NLS-1$
        assertFalse(message, message.contains("was exported")); //$NON-NLS-1$
    }

    /**
     * The race shape (#743 review: one evidence, one verdict). EDT's own listener flips the model in reaction to the
     * same .bsl write, so whether the step switched the state or found it Extended is not the caller's to know: the
     * same .mdo evidence answers the same. Both are an error after mutation when the .mdo, read back, never carried
     * the line, and both a success when it did - so a caller that checks only the error flag never takes a failed
     * export for a done one.
     */
    @Test
    public void testTheSameMdoEvidenceAnswersTheSameWhetherTheStepSwitchedOrFoundExtended()
    {
        for (AdoptedModuleState.Result notOnDisk : Arrays.asList(AdoptedModuleStateTestFixtures.switchedButNotOnDisk(),
            AdoptedModuleStateTestFixtures.alreadyExtendedButNotOnDisk()))
        {
            String json = WriteModuleSourceTool.finishWrite(null, () -> notOnDisk, state -> "success"); //$NON-NLS-1$
            assertNotEquals("a .mdo without the line is no success, whichever way the race went", "success", json); //$NON-NLS-1$ //$NON-NLS-2$
            JsonObject error = JsonParser.parseString(json).getAsJsonObject();
            assertFalse(error.get("success").getAsBoolean()); //$NON-NLS-1$
            assertTrue(error.get("mutationCommitted").getAsBoolean()); //$NON-NLS-1$
            String message = error.get("error").getAsString(); //$NON-NLS-1$
            assertTrue(message, message.contains(" in EDT's model, but the export of its .mdo was requested")); //$NON-NLS-1$
            assertTrue(message, message.contains("src/CommonModules/DrySignal/DrySignal.mdo, read back, did not carry " //$NON-NLS-1$
                + "<module>Extended</module> within 60s")); //$NON-NLS-1$
            assertFalse(message, message.contains("was exported")); //$NON-NLS-1$
        }
        for (AdoptedModuleState.Result onDisk : Arrays.asList(AdoptedModuleStateTestFixtures.switched(),
            AdoptedModuleStateTestFixtures.alreadyExtended(BuildUtils.DiskExportState.DRAINED)))
        {
            assertEquals("success", WriteModuleSourceTool.finishWrite(null, () -> onDisk, state -> "success")); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    /**
     * A refused export request is decided by the .mdo, read once (#743 review: the file is the evidence): one that
     * already carries the line answers the very success response a confirmed export answers - after a switch and for a
     * module found already Extended alike - and one that does not answers the error that says the text is written.
     */
    @Test
    public void testARefusedExportIsDecidedByTheMdoReadOnce()
    {
        AdoptedModuleState.Result[][] shapes = {
            { AdoptedModuleStateTestFixtures.switchedWithARefusedExport(true),
                AdoptedModuleStateTestFixtures.switched(),
                AdoptedModuleStateTestFixtures.switchedWithARefusedExport(false) },
            { AdoptedModuleStateTestFixtures.alreadyExtendedWithARefusedExport(true),
                AdoptedModuleStateTestFixtures.alreadyExtended(BuildUtils.DiskExportState.DRAINED),
                AdoptedModuleStateTestFixtures.alreadyExtendedWithARefusedExport(false) } };
        for (AdoptedModuleState.Result[] shape : shapes)
        {
            AdoptedModuleState.Result onDisk = shape[0];
            AdoptedModuleState.Result confirmed = shape[1];
            AdoptedModuleState.Result missing = shape[2];
            assertFalse("a refused export whose .mdo already carries the line is a success: " //$NON-NLS-1$
                + onDisk.failureMessage(), onDisk.failed());
            String response = WriteModuleSourceTool.finishWrite(null, () -> onDisk,
                state -> WriteModuleSourceTool.buildSuccessResponse("tests", "CommonModules/DrySignal/Module.bsl", //$NON-NLS-1$ //$NON-NLS-2$
                    "append", false, twoLines(), true, 1, null, null, state)); //$NON-NLS-1$
            assertEquals("the same success response as a confirmed export", //$NON-NLS-1$
                WriteModuleSourceTool.buildSuccessResponse("tests", "CommonModules/DrySignal/Module.bsl", "append", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    false, twoLines(), true, 1, null, null, confirmed),
                response);

            JsonObject error = JsonParser.parseString(
                WriteModuleSourceTool.finishWrite(null, () -> missing, state -> "success")).getAsJsonObject(); //$NON-NLS-1$
            assertFalse(error.get("success").getAsBoolean()); //$NON-NLS-1$
            assertTrue(error.get("mutationCommitted").getAsBoolean()); //$NON-NLS-1$
            String message = error.get("error").getAsString(); //$NON-NLS-1$
            assertEquals(missing.failureMessage(), message);
            assertTrue(message, message.contains("could not be scheduled, so src/CommonModules/DrySignal/DrySignal.mdo " //$NON-NLS-1$
                + "may still lack <module>Extended</module>")); //$NON-NLS-1$
        }
    }

    @Test
    public void testASucceededStepReturnsTheSuccessResponse()
    {
        assertEquals("success", WriteModuleSourceTool.finishWrite(null,  //$NON-NLS-1$
            AdoptedModuleState.Result::notApplicable, state -> "success")); //$NON-NLS-1$
        assertEquals("success", WriteModuleSourceTool.finishWrite(null,  //$NON-NLS-1$
            AdoptedModuleStateTestFixtures::switched, state -> "success")); //$NON-NLS-1$
        // A module that already was Extended, its line read back from the .mdo, is a success as well.
        assertEquals("success", WriteModuleSourceTool.finishWrite(null,  //$NON-NLS-1$
            () -> AdoptedModuleStateTestFixtures.alreadyExtended(BuildUtils.DiskExportState.DRAINED),
            state -> "success")); //$NON-NLS-1$
        // A state left as it is and a missing extension block are successes too: the text is written.
        assertEquals("success", WriteModuleSourceTool.finishWrite(null,  //$NON-NLS-1$
            AdoptedModuleStateTestFixtures::keptChecked, state -> "success")); //$NON-NLS-1$
        assertEquals("success", WriteModuleSourceTool.finishWrite(null,  //$NON-NLS-1$
            AdoptedModuleStateTestFixtures::noExtensionBlock, state -> "success")); //$NON-NLS-1$
    }

    /**
     * A Checked/Notify state the step leaves as it is, and an adopted object with no extension block, are
     * successes: the frontmatter carries their own key value, and the body names what was found - never an
     * error, which would invite the caller to re-send an edit that is already written.
     */
    @Test
    public void testAKeptStateAndAMissingBlockAnswerASuccessWithTheKeyAndTheNote()
    {
        AdoptedModuleState.Result kept = AdoptedModuleStateTestFixtures.keptChecked();
        String keptResponse = WriteModuleSourceTool.finishWrite(null, () -> kept,
            state -> WriteModuleSourceTool.buildSuccessResponse("tests", "CommonModules/DrySignal/Module.bsl", //$NON-NLS-1$ //$NON-NLS-2$
                "append", false, twoLines(), true, 1, null, null, state)); //$NON-NLS-1$
        assertTrue(keptResponse, keptResponse.contains("\nstatus: success\n")); //$NON-NLS-1$
        assertTrue(keptResponse, keptResponse.contains("\nmoduleExtensionState: keptChecked\n")); //$NON-NLS-1$
        assertNotNull(kept.bodySentence());
        assertTrue(keptResponse, keptResponse.endsWith("File written successfully\n\n" + kept.bodySentence())); //$NON-NLS-1$
        assertTrue(keptResponse, keptResponse.contains("is Checked")); //$NON-NLS-1$

        AdoptedModuleState.Result noBlock = AdoptedModuleStateTestFixtures.noExtensionBlock();
        String noBlockResponse = WriteModuleSourceTool.finishWrite(null, () -> noBlock,
            state -> WriteModuleSourceTool.buildSuccessResponse("tests", "CommonModules/DrySignal/Module.bsl", //$NON-NLS-1$ //$NON-NLS-2$
                "replace", false, twoLines(), false, 0, null, null, state)); //$NON-NLS-1$
        assertTrue(noBlockResponse, noBlockResponse.contains("\nstatus: success\n")); //$NON-NLS-1$
        assertTrue(noBlockResponse, noBlockResponse.contains("\nmoduleExtensionState: noExtensionBlock\n")); //$NON-NLS-1$
        assertNotNull(noBlock.bodySentence());
        assertTrue(noBlockResponse, noBlockResponse.endsWith("File written successfully\n\n" + noBlock.bodySentence())); //$NON-NLS-1$
        assertTrue(noBlockResponse, noBlockResponse.contains("no extension block")); //$NON-NLS-1$
        assertFalse(noBlockResponse, noBlockResponse.contains("mutationCommitted")); //$NON-NLS-1$
    }

    /**
     * The seam RUNS the step - once - and renders the response from that very result: a write cannot
     * run the step and then answer past it, and leaving the seam out leaves the step out with it.
     */
    @Test
    public void testTheSeamRunsTheStepOnceAndRendersItsOwnResult()
    {
        AdoptedModuleState.Result switched = AdoptedModuleStateTestFixtures.switched();
        int[] runs = new int[1];
        String response = WriteModuleSourceTool.finishWrite(null, () -> {
            runs[0]++;
            return switched;
        }, state -> state == switched ? "rendered from the step's result" : "rendered from another result"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(1, runs[0]);
        assertEquals("rendered from the step's result", response); //$NON-NLS-1$
    }

    /**
     * The rerun every failure of the step names - an append of an empty source - is safe only because it
     * appends NOTHING: the module's lines come back as they were, not with an extra blank line.
     */
    @Test
    public void testAnEmptyAppendLeavesTheModulesLinesAsTheyWere()
    {
        assertTrue("an empty source is no line at all", WriteModuleSourceTool.splitSourceLines("").isEmpty()); //$NON-NLS-1$ //$NON-NLS-2$
        List<String> module = Arrays.asList("Procedure A()", "EndProcedure", ""); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals(module, WriteModuleSourceTool.appendLines(module, "")); //$NON-NLS-1$
        assertEquals(Arrays.asList("Procedure A()", "EndProcedure", "", "// x"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            WriteModuleSourceTool.appendLines(module, "// x\n")); //$NON-NLS-1$
    }

    @Test
    public void testTheGuideStatesTheAdoptedModuleRuleAndWhatItDoesNotCover()
    {
        String guide = new WriteModuleSourceTool().getGuide();
        assertTrue(guide, guide.contains("moduleExtensionState")); //$NON-NLS-1$
        // Every value the key can take is listed - the two successes round 2 added among them.
        for (String value : Arrays.asList("`switchedToExtended`", "`alreadyExtended`", "`keptChecked`", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "`keptNotify`", "`noExtensionBlock`")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            assertTrue("the guide must list the key value " + value, guide.contains(value)); //$NON-NLS-1$
        }
        assertTrue(guide, guide.contains("mutationCommitted")); //$NON-NLS-1$
        assertTrue(guide, guide.contains("`mode=append` and an empty `source`")); //$NON-NLS-1$
        assertTrue(guide, guide.contains("line ends normalized")); //$NON-NLS-1$
        assertTrue(guide, guide.contains("`skipSyntaxCheck=true` if the module was written with it")); //$NON-NLS-1$
        assertTrue("the no-model failure reaches the extension's own modules too", //$NON-NLS-1$
            guide.contains("its own objects included")); //$NON-NLS-1$
        for (String uncovered : Arrays.asList("dimension tables", "Bot", "IntegrationService", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "WebSocketClient", "recalculation", "<form>Extended</form>")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            assertTrue("the guide must name what is not covered: " + uncovered, guide.contains(uncovered)); //$NON-NLS-1$
        }
        assertFalse("the old sentence says writing never touches the module's state", //$NON-NLS-1$
            guide.contains("writes `.bsl` text only; it does not adopt the module object")); //$NON-NLS-1$
    }

    /**
     * The guide's {@code noExtensionBlock} line says which extension roots carry the block (#747 review, round 3): EDT's
     * own wizard's and create_project's, which adopts the base's root as that wizard does - while a root an earlier
     * create_project made has none, and the body says how to get one.
     */
    @Test
    public void testTheGuideSaysWhichExtensionRootsCarryTheBlock()
    {
        String guide = new WriteModuleSourceTool().getGuide();
        assertTrue(guide, guide.contains("A root created by EDT's own new-extension wizard, or by `create_project` " //$NON-NLS-1$
            + "(which adopts the base's root as that wizard does), has the block; a root made by an earlier version of " //$NON-NLS-1$
            + "`create_project` has none, and the body says how to get one.")); //$NON-NLS-1$
        assertFalse("the old line named only the wizard's roots", //$NON-NLS-1$
            guide.contains("A root created by EDT's own new-extension wizard has the block.")); //$NON-NLS-1$
    }

    /**
     * The guide states only what was verified: EDT's UI records the state in the .mdo, EDT's listener sets
     * it only in the model, and this tool records it at once. The claim round 2 removed - that EDT leaves a
     * module that is not Extended out of the extension it exports and loads into the infobase - is gone from
     * the WHOLE guide, not only from the section and the gotcha that points to it: the stand showed the XML
     * dump carrying such a module. So are the claims the round-2 gate found broader than EDT's bytecode: that
     * EDT never switches a Checked or Notify state (its listener asks for None first, but its module adopter,
     * which its UI runs to add a method to an extension, sets Extended without asking), and that EDT lists
     * every module but the ordinary-application one as extensible (8.3.8's property-type delegate lists none).
     */
    @Test
    public void testTheGuideStatesTheVerifiedFactsAndNoExportOrInfobaseConsequence()
    {
        String guide = new WriteModuleSourceTool().getGuide().replace("\r\n", "\n"); //$NON-NLS-1$ //$NON-NLS-2$
        int start = guide.indexOf("## Modules of adopted objects\n"); //$NON-NLS-1$
        assertTrue("the guide has its adopted-module section", start >= 0); //$NON-NLS-1$
        int end = guide.indexOf("\n## ", start + 1); //$NON-NLS-1$
        String section = end < 0 ? guide.substring(start) : guide.substring(start, end);
        assertTrue(section, section.contains("When code is added to an adopted module in EDT's UI, EDT records " //$NON-NLS-1$
            + "`Extended` there")); //$NON-NLS-1$
        assertTrue(section, section.contains("but only in its model, a few seconds later, and it never saves the `.mdo`")); //$NON-NLS-1$
        assertTrue(section, section.contains("This tool records the state at once")); //$NON-NLS-1$
        // The export is confirmed by the FILE: the queue drains also when EDT fails to write it (#743 review).
        assertTrue(section, section.contains("exports the owner's `.mdo`, and reads that `.mdo` back until it carries " //$NON-NLS-1$
            + "the state line, for up to 60s counted from the export request")); //$NON-NLS-1$
        // The export request is the shared export call, the one create_metadata, modify_metadata and delete_metadata
        // make too - not one every metadata write makes (rename_metadata_object does not): counted in the 60s, not cut
        // short - EDT can keep it waiting on the caller's thread (2026.1 and 2026.2 bytecode), so the guide promises no
        // 60s for the whole call (#743 review, round 8).
        assertTrue(section, section.contains("The export request itself is EDT's own call, the one `create_metadata`, " //$NON-NLS-1$
            + "`modify_metadata` and `delete_metadata` make too: it counts toward the 60s but is not cut short, so " //$NON-NLS-1$
            + "while EDT keeps it waiting the call waits too.")); //$NON-NLS-1$
        assertFalse("not every metadata write makes the export request: " + section, //$NON-NLS-1$
            section.contains("every metadata write")); //$NON-NLS-1$
        assertFalse("no 60s is promised for the whole call: " + section, section.contains("60s in all")); //$NON-NLS-1$ //$NON-NLS-2$
        // A read the deadline cut off keeps its job until the file system answers, so while it is out - running, or still
        // waiting to run - no other read of the project starts, until its claim lapses, three times the 60s, after which
        // one more may: no limit on the reads is stated without that lapse (#743 review, round 8). A read whose job was
        // cancelled before it ran never returned, yet holds nothing: the job's end releases its claim (round 9).
        assertTrue(section, section.contains("While an earlier `.mdo` read of the project is still running or waiting " //$NON-NLS-1$
            + "to run, no other starts - for up to 3 minutes, after which one more may - and the `.mdo` counts as not " //$NON-NLS-1$
            + "read back.")); //$NON-NLS-1$
        assertFalse("a read whose job was cancelled before it ran never returned, yet holds nothing: " + section, //$NON-NLS-1$
            section.contains("read of the project has not returned, no other starts")); //$NON-NLS-1$
        assertFalse("no read limit is stated without its lapse: " + section, //$NON-NLS-1$
            section.contains("At most one `.mdo` read per project is outstanding")); //$NON-NLS-1$
        assertFalse("no read limit is stated without its lapse: " + section, //$NON-NLS-1$
            section.contains("none starts and the `.mdo` counts as not read back")); //$NON-NLS-1$
        assertTrue(section, section.contains("EDT's export queue drains even when EDT fails to write the file, so only " //$NON-NLS-1$
            + "the file confirms the export")); //$NON-NLS-1$
        // One evidence, one verdict (#743 review): an unconfirmed export fails the write whether the step switched the
        // state or found it Extended - which of the two is a race with EDT's listener - and the failure names every way
        // an export goes unconfirmed, a refused request included: the .mdo, read once if time was left, still decides
        // that one - a request that used the whole budget leaves no time for the read (#743 review, round 6).
        assertTrue(section, section.contains("the `.mdo` is exported again to match the model and read back the same " //$NON-NLS-1$
            + "way. Which of the two values a write reports is a race with that listener, so an export that is not " //$NON-NLS-1$
            + "confirmed fails the write either way (below).")); //$NON-NLS-1$
        assertTrue(section, section.contains("or the state is `Extended` in EDT's model - switched or already - but its " //$NON-NLS-1$
            + "`.mdo` export was not confirmed: the `.mdo`, read back, did not carry its line within 60s or could not be " //$NON-NLS-1$
            + "read back, or the export could not be scheduled and the `.mdo`, read once if time was left and no " //$NON-NLS-1$
            + "earlier read of the project's files was out, was not seen carrying it.")); //$NON-NLS-1$
        assertFalse("the one read of a refused export happens only while the budget lasts: " + section, //$NON-NLS-1$
            section.contains("read once, was not seen carrying it")); //$NON-NLS-1$
        assertFalse("a refused export whose .mdo already carries the line is no failure: " + section, //$NON-NLS-1$
            section.contains("or the export could not be scheduled.")); //$NON-NLS-1$
        assertFalse("an unconfirmed export of an already-Extended module is no success with a note: " + section, //$NON-NLS-1$
            section.contains("The body speaks only when")); //$NON-NLS-1$
        assertFalse("an unconfirmed export fails the write after a switch and without one: " + section, //$NON-NLS-1$
            section.contains("or the state was switched but")); //$NON-NLS-1$
        assertFalse("the export is not confirmed by the queue: " + section, //$NON-NLS-1$
            section.contains("waits up to 60s for that export")); //$NON-NLS-1$
        assertTrue(section, section.contains("Each of these is a success: the module text is written")); //$NON-NLS-1$
        assertTrue(section, section.contains("the state is `Checked` or `Notify`; like EDT's own listener, this tool " //$NON-NLS-1$
            + "switches only `None`, so it is left exactly as it is")); //$NON-NLS-1$
        assertTrue(section, section.contains("EDT does not list it among the properties an extension can extend, so " //$NON-NLS-1$
            + "none of these fails a write into it")); //$NON-NLS-1$
        assertTrue(guide, guide.contains("- In an extension, writing the module of an ADOPTED object")); //$NON-NLS-1$
        // Swept over the WHOLE guide: the claim put back anywhere - a precondition line, an example - fails too.
        for (String fragment : Arrays.asList("infobase", "left out", "exports and loads", "whatever its state", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "never runs", "only when that module's state is", "leaves the module", "Without Extended", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "Nothing depends")) //$NON-NLS-1$
        {
            assertFalse("the guide must claim no export or infobase consequence ('" + fragment + "'): " //$NON-NLS-1$ //$NON-NLS-2$
                + lineHolding(guide, fragment), guide.contains(fragment));
        }
        for (String fragment : Arrays.asList("like EDT,", "EDT never switches", "which EDT never", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "EDT only switches", "every other module")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            assertFalse("the guide must claim nothing broader than EDT's bytecode ('" + fragment + "'): " //$NON-NLS-1$ //$NON-NLS-2$
                + lineHolding(guide, fragment), guide.contains(fragment));
        }
    }

    /** The guide's line that holds {@code fragment}, for the message of a failing sweep; empty when none does. */
    private static String lineHolding(String guide, String fragment)
    {
        int at = guide.indexOf(fragment);
        if (at < 0)
        {
            return ""; //$NON-NLS-1$
        }
        int to = guide.indexOf('\n', at);
        return guide.substring(guide.lastIndexOf('\n', at) + 1, to < 0 ? guide.length() : to);
    }
    @Test
    public void testNewlyMappedModuleOwnersUseTheirModuleFile() throws Exception
    {
        var resolver = WriteModuleSourceTool.class.getDeclaredMethod("resolveModulePath",
            String.class, String.class, String.class, String.class);
        resolver.setAccessible(true);
        var tool = new WriteModuleSourceTool();
        for (String type : new String[] {"Bot", "IntegrationService", "WebSocketClient"})
        {
            assertEquals(type + "s/Проба/Module.bsl",
                resolver.invoke(tool, type + ".Проба", null, null, null));
            assertEquals(type + ".Проба", com.ditrix.edt.mcp.server.utils.VendorSupportGuard
                .moduleOwnerFqn("src/" + type + "s/Проба/Module.bsl", true));
        }
    }

    @Test
    public void testNonModuleTypesCannotCreateAFabricatedDefaultObjectModule()
    {
        for (String type : new String[] {"StyleItem", "CommonAttribute", "EventSubscription", "ScheduledJob",
            "SessionParameter", "FunctionalOption", "FunctionalOptionsParameter", "CommonPicture", "DefinedType",
            "CommonTemplate", "CommandGroup", "DocumentNumerator", "WSReference", "XDTOPackage", "Style",
            "Interface", "Role", "Subsystem"})
        {
            String result = new WriteModuleSourceTool().execute(Map.of("projectName", "MissingModuleWriteProject",
                "objectName", type + ".Проба", "mode", "replace", "source", "x = 1;"));
            assertTrue(type + ": " + result, result.contains("has no ObjectModule"));
            assertTrue(result, result.contains(type));
            assertTrue(result, result.contains("list_modules"));
        }
    }

    @Test
    public void testExplicitModuleKindsMustBelongToTheMetadataType()
    {
        for (String[] target : new String[][] {{"Bot", "ObjectModule"}, {"CommonPicture", "FormModule"},
            {"CommonAttribute", "CommandModule"}, {"Enum", "ObjectModule"}})
        {
            String result = new WriteModuleSourceTool().execute(Map.of("projectName", "MissingModuleWriteProject",
                "objectName", target[0] + ".Проба", "moduleType", target[1], "mode", "replace", "source", "x = 1;"));
            assertTrue(result, result.contains("has no " + target[1]));
            assertTrue(result, result.contains(target[0]));
        }
    }

    @Test
    public void testAnOverlappingRegionAndIfIsWrittenWithAWarning()
    {
        String response = WriteModuleSourceTool.buildSuccessResponse("P", "CommonModules/OK/Module.bsl", "replace", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            false, Arrays.asList("#\u041E\u0431\u043B\u0430\u0441\u0442\u044C \u0410", "#\u0415\u0441\u043B\u0438 \u0421\u0435\u0440\u0432\u0435\u0440 \u0422\u043E\u0433\u0434\u0430", "\u041F\u0440\u043E\u0446\u0435\u0434\u0443\u0440\u0430 \u041F1() \u042D\u043A\u0441\u043F\u043E\u0440\u0442", "\u041A\u043E\u043D\u0435\u0446\u041F\u0440\u043E\u0446\u0435\u0434\u0443\u0440\u044B", "#\u041A\u043E\u043D\u0435\u0446\u041E\u0431\u043B\u0430\u0441\u0442\u0438", "\u041F\u0440\u043E\u0446\u0435\u0434\u0443\u0440\u0430 \u041F2() \u042D\u043A\u0441\u043F\u043E\u0440\u0442", "\u041A\u043E\u043D\u0435\u0446\u041F\u0440\u043E\u0446\u0435\u0434\u0443\u0440\u044B", "#\u041A\u043E\u043D\u0435\u0446\u0415\u0441\u043B\u0438"), true, 1, null, null, AdoptedModuleState.Result.notApplicable());
        assertTrue(response, response.contains("status: success")); //$NON-NLS-1$
        assertTrue(response, response.contains("warning: ") && response.contains("EDT cannot parse")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** A fixed answer of EDT's validation, for the response shape of #1067; counts what a call asks of it. */
    private static final class FixedValidation implements ModuleMarkers.Environment
    {
        private final boolean validationFinishes;
        int watchesOpened;
        int watchesClosed;
        /** Everything but the watch: probes, waits and reads. */
        int asked;

        FixedValidation(boolean validationFinishes)
        {
            this.validationFinishes = validationFinishes;
        }

        @Override
        public boolean autoBuilding()
        {
            asked++;
            return true;
        }

        @Override
        public BuildUtils.Validation validation(String projectName)
        {
            asked++;
            return BuildUtils.Validation.VALIDATED;
        }

        @Override
        public BuildUtils.BuildWatch watchBuilds()
        {
            watchesOpened++;
            return new BuildUtils.BuildWatch()
            {
                @Override
                public BuildUtils.BuildWatch.Snapshot snapshot()
                {
                    return new BuildUtils.BuildWatch.Snapshot(0L, false, false);
                }

                @Override
                public void close()
                {
                    watchesClosed++;
                }
            };
        }

        @Override
        public BuildUtils.BuildWait awaitBuild(long timeoutMs)
        {
            asked++;
            return BuildUtils.BuildWait.DRAINED;
        }

        @Override
        public BuildUtils.DerivedDataState awaitDerivedData(String projectName, long timeoutMs)
        {
            asked++;
            return validationFinishes ? BuildUtils.DerivedDataState.COMPUTED : BuildUtils.DerivedDataState.PENDING;
        }

        @Override
        public List<ModuleMarkers.Entry> read(String projectName, String modulePath, long timeoutMs)
        {
            asked++;
            return Arrays.asList(new ModuleMarkers.Entry(
                com._1c.g5.v8.dt.validation.marker.MarkerSeverity.MINOR, "doc-comment-type", "msg", 4)); //$NON-NLS-1$ //$NON-NLS-2$
        }

        @Override
        public boolean checksDisabled()
        {
            return false;
        }
    }

    private static ModuleMarkers.Report markersReport(boolean validationFinishes)
    {
        // A module that did not exist: its baseline is empty, and the one marker read below is the closing one.
        ModuleMarkers.Observation observation = ModuleMarkers.Observation.open(new FixedValidation(validationFinishes));
        observation.takeBaseline("P", "CommonModules/OK/Module.bsl", false, () -> 1L); //$NON-NLS-1$ //$NON-NLS-2$
        return observation.report(10_000L, () -> true);
    }

    @Test
    public void testTheBuildWatchIsOpenedBeforeAnyCheckOfTheCallAndClosedWhenItIsRefused()
    {
        // Codex 4749840539: the watch used to be opened after the first plan, so a call refused earlier opened
        // none, and a build that failed while the plan ran was not on record. It is the first thing a call does:
        // even one refused by the very first argument check has opened it - and closed it again.
        FixedValidation env = new FixedValidation(true);
        String refused = new WriteModuleSourceTool(env).execute(Map.of());
        assertTrue(refused, refused.contains("projectName is required")); //$NON-NLS-1$
        assertEquals("opened before the arguments were checked", 1, env.watchesOpened); //$NON-NLS-1$
        assertEquals("closed on the refusal", 1, env.watchesClosed); //$NON-NLS-1$
        assertEquals("a refused call probes, waits for and reads nothing", 0, env.asked); //$NON-NLS-1$
        // A call that reports no markers watches nothing: awaitMarkers=false, the SWT thread and deleteModule (it
        // runs on the caller's thread, not as a job, #1341) are known before the request is parsed and open no watch.
        new WriteModuleSourceTool(env).execute(Map.of("awaitMarkers", "false")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(1, env.watchesOpened);
        new WriteModuleSourceTool(env).execute(Map.of("projectName", "Probe", //$NON-NLS-1$ //$NON-NLS-2$
            "modulePath", "Catalogs/X/ObjectModule.bsl", "mode", "deleteModule")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertEquals(1, env.watchesOpened);
        assertEquals(1, env.watchesClosed);
        assertTrue(WriteModuleSourceTool.observesMarkers(true, false, false));
        assertFalse(WriteModuleSourceTool.observesMarkers(false, false, false));
        assertFalse(WriteModuleSourceTool.observesMarkers(true, true, false));
        assertFalse(WriteModuleSourceTool.observesMarkers(true, false, true));
        // A later refusal - the project does not exist - is the same.
        String noProject = new WriteModuleSourceTool(env).execute(Map.of("projectName", "NoSuchProject1067", //$NON-NLS-1$ //$NON-NLS-2$
            "modulePath", "CommonModules/OK/Module.bsl", "mode", "append", "source", "// x")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
        assertTrue(noProject, noProject.contains("Project not found")); //$NON-NLS-1$
        assertEquals(2, env.watchesOpened);
        assertEquals(2, env.watchesClosed);
        assertEquals("a refused call probes, waits for and reads nothing", 0, env.asked); //$NON-NLS-1$
    }

    @Test
    public void testTheResponseCarriesTheModuleMarkers()
    {
        String response = WriteModuleSourceTool.buildSuccessResponse("P", "CommonModules/OK/Module.bsl", "append", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            false, twoLines(), true, 1, "0123456789abcdef", null, AdoptedModuleState.Result.notApplicable(), null, //$NON-NLS-1$
            markersReport(true));
        assertTrue(response, response.contains("\nmarkersIncomplete: false\nmarkerCount: 1\nnewMarkerCount: 1\n---\n")); //$NON-NLS-1$
        assertTrue(response, response.contains("EDT validation of the written module finished: 1 markers (1 new).")); //$NON-NLS-1$
        assertTrue(response, response.contains("| MINOR | doc-comment-type | 4 | msg |")); //$NON-NLS-1$
        assertTrue(response, response.indexOf("**New markers (1)**") < response.indexOf("**Markers (1)**")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testAnUnfinishedValidationIsFlaggedInTheFrontmatter()
    {
        String response = WriteModuleSourceTool.buildSuccessResponse("P", "CommonModules/OK/Module.bsl", "append", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            false, twoLines(), true, 1, null, null, AdoptedModuleState.Result.notApplicable(), null, markersReport(false));
        assertTrue(response, response.contains("markersIncomplete: true\nmarkersIncompleteReason: validationPending\n")); //$NON-NLS-1$
        assertTrue(response, response.contains("do not treat it as clean")); //$NON-NLS-1$
    }

    @Test
    public void testAnAwaitMarkersFalseResponseSaysTheMarkersWereSkipped()
    {
        String response = WriteModuleSourceTool.buildSuccessResponse("P", "CommonModules/OK/Module.bsl", "append", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            false, twoLines(), true, 1, null, null, AdoptedModuleState.Result.notApplicable(), null,
            ModuleMarkers.Report.skipped("CommonModules/OK/Module.bsl")); //$NON-NLS-1$
        assertTrue(response, response.contains("markersSkipped: true\n")); //$NON-NLS-1$
        assertFalse(response, response.contains("markerCount")); //$NON-NLS-1$
        // The body is the one of a write without markers: only the frontmatter flag says it.
        assertFalse(response, response.contains("awaitMarkers=false")); //$NON-NLS-1$
    }

    @Test
    public void testAnSwtThreadCallReadsAndWaitsForNothing()
    {
        boolean[] collected = new boolean[1];
        ModuleMarkers.Report report = WriteModuleSourceTool.markerReport(true, true, "CommonModules/OK/Module.bsl", //$NON-NLS-1$
            () -> {
                collected[0] = true;
                return null;
            });
        assertFalse(collected[0]);
        String response = WriteModuleSourceTool.buildSuccessResponse("P", "CommonModules/OK/Module.bsl", "append", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            false, twoLines(), true, 1, null, null, AdoptedModuleState.Result.notApplicable(), null, report);
        assertTrue(response, response.contains("markersIncomplete: true\nmarkersIncompleteReason: uiThread\n")); //$NON-NLS-1$
        assertFalse(response, response.contains("markerCount")); //$NON-NLS-1$
        assertTrue(response, response.contains("UI thread")); //$NON-NLS-1$
    }

    @Test
    public void testAnOffUiThreadCallCollectsAndAnOptOutNeverDoes()
    {
        ModuleMarkers.Report collected = markersReport(true);
        assertSame(collected, WriteModuleSourceTool.markerReport(true, false, "m", () -> collected)); //$NON-NLS-1$
        assertTrue(WriteModuleSourceTool.markerReport(false, true, "m", () -> collected).isSkipped()); //$NON-NLS-1$
    }

    @Test
    public void testAwaitMarkersIsDeclaredInTheSchemaAsABoolean()
    {
        JsonObject property = JsonParser.parseString(new WriteModuleSourceTool().getInputSchema())
            .getAsJsonObject().getAsJsonObject("properties").getAsJsonObject("awaitMarkers"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("boolean", property.get("type").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testAResponseWithoutMarkersIsUnchanged()
    {
        String response = WriteModuleSourceTool.buildSuccessResponse("P", "CommonModules/OK/Module.bsl", "append", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            false, twoLines(), true, 1, null, null, AdoptedModuleState.Result.notApplicable(), null, null);
        assertFalse(response, response.contains("marker")); //$NON-NLS-1$
    }
}
