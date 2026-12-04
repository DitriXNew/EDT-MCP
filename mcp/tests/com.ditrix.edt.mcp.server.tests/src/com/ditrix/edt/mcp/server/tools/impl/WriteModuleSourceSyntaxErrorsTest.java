/** Copyright (c) 2026 DitriX */
package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.*;

import java.util.List;
import java.util.Map;

import org.junit.Test;

import com.ditrix.edt.mcp.server.utils.AdoptedModuleState;
import com.ditrix.edt.mcp.server.utils.BslSyntaxDiagnostics;
import com.ditrix.edt.mcp.server.utils.BslSyntaxDiagnostics.Error;
import com.ditrix.edt.mcp.server.utils.BslSyntaxDiagnostics.Mode;
import com.google.gson.JsonParser;

/** Tests the tool's input contract and actual success renderer, not an imitation response. */
public class WriteModuleSourceSyntaxErrorsTest
{
    @Test
    public void schemaExposesModesAndExplainsIndependentGuards()
    {
        var schema = JsonParser.parseString(new WriteModuleSourceTool().getInputSchema()).getAsJsonObject();
        var properties = schema.getAsJsonObject("properties"); //$NON-NLS-1$
        var parameter = properties.getAsJsonObject("syntaxErrors"); //$NON-NLS-1$
        assertEquals("[\"new\",\"all\",\"none\"]", parameter.get("enum").toString()); //$NON-NLS-1$ //$NON-NLS-2$
        String description = parameter.get("description").getAsString(); //$NON-NLS-1$
        assertTrue(description, description.contains("default")); //$NON-NLS-1$
        assertTrue(properties.getAsJsonObject("skipSyntaxCheck").toString() //$NON-NLS-1$
            .contains("block-balance")); //$NON-NLS-1$
    }

    @Test
    public void invalidModeIsRefusedByArgumentValidation() throws Exception
    {
        Class<?> requestType = Class.forName(WriteModuleSourceTool.class.getName() + "$WriteRequest"); //$NON-NLS-1$
        var from = requestType.getDeclaredMethod("from", Map.class); //$NON-NLS-1$
        var validate = WriteModuleSourceTool.class.getDeclaredMethod("validateWriteArguments", //$NON-NLS-1$
            Map.class, requestType);
        from.setAccessible(true);
        validate.setAccessible(true);
        for (String invalid : List.of("", "ALL", "old", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            " new ")) //$NON-NLS-1$
        {
            var args = Map.of("projectName", "MissingProject", //$NON-NLS-1$ //$NON-NLS-2$
                "modulePath", "CommonModules/OK/Module.bsl", //$NON-NLS-1$ //$NON-NLS-2$
                "mode", "append", "source", "", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                "syntaxErrors", invalid, "awaitMarkers", "false"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            String result = (String) validate.invoke(null, args, from.invoke(null, args));
            assertTrue(result, result.contains("Invalid syntaxErrors '" + invalid + "'")); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(result, result.contains("Use new, all or none")); //$NON-NLS-1$
        }
    }

    private static String response(boolean skip, BslSyntaxDiagnostics.Report syntax)
    {
        return WriteModuleSourceTool.buildSuccessResponse("P", //$NON-NLS-1$
            "CommonModules/OK/Module.bsl", //$NON-NLS-1$
            "append", //$NON-NLS-1$
            skip, List.of("Return X * ;"), true, 1, "0123456789abcdef", null, //$NON-NLS-1$ //$NON-NLS-2$
            AdoptedModuleState.Result.notApplicable(), null, null, null, null, syntax);
    }

    @Test
    public void parserErrorsWarnWithoutChangingSuccessfulWriteOrHash()
    {
        String result = response(false, new BslSyntaxDiagnostics.Report(Mode.NEW,
            List.of(new Error(2, 16, "Unexpected ';'", "Return X * ;")), null)); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(result, result.contains("\nstatus: success\n")); //$NON-NLS-1$
        assertTrue(result, result.contains("\ncontentHash: 0123456789abcdef\n")); //$NON-NLS-1$
        assertTrue(result, result.contains("\nsyntaxCheck: passed\n")); //$NON-NLS-1$
        assertTrue(result,
            result.contains("\nsyntaxCheckScope: block balance and duplicate method names only\n")); //$NON-NLS-1$
        assertTrue(result, result.contains("\nsyntaxParser: checked\nsyntaxErrors: [{")); //$NON-NLS-1$
        assertTrue(result, result.contains("Module written, but EDT reports 1 new syntax error.")); //$NON-NLS-1$
    }

    @Test
    public void noneExplicitlySaysParserNotCheckedAndOmitsErrors()
    {
        String result = response(false, new BslSyntaxDiagnostics.Report(Mode.NONE, List.of(), null));
        assertTrue(result, result.contains("\nsyntaxParser: notChecked\n")); //$NON-NLS-1$
        assertTrue(result,
            result.contains("\nsyntaxCheckScope: block balance and duplicate method names only\n")); //$NON-NLS-1$
        assertFalse(result, result.contains("syntaxErrors:")); //$NON-NLS-1$
    }

    @Test
    public void skippingTextGuardsDoesNotSkipParserAndAllIsNotCalledNew()
    {
        String result = response(true, new BslSyntaxDiagnostics.Report(Mode.ALL,
            List.of(new Error(2, 16, "Unexpected ';'", "Return X * ;")), null)); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(result, result.contains("\nsyntaxCheck: skipped\n")); //$NON-NLS-1$
        assertTrue(result, result.contains("\nsyntaxParser: checked\n")); //$NON-NLS-1$
        assertTrue(result, result.contains("EDT reports 1 syntax error in the module.")); //$NON-NLS-1$
        assertFalse(result, result.contains("new syntax errors")); //$NON-NLS-1$
    }
}
