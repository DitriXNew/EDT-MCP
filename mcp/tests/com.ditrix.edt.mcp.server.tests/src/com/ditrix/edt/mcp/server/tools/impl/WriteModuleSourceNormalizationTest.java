/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.BitSet;
import java.util.List;
import java.util.Map;

import org.eclipse.core.resources.IFile;

import org.junit.Test;

import com.ditrix.edt.mcp.server.utils.AdoptedModuleState;
import com.ditrix.edt.mcp.server.utils.BslSyntaxChecker;
import com.ditrix.edt.mcp.server.utils.InvalidFileCharacters;

/** Production response assembly and the #1011 balance-check boundary without SWT/OSGi. */
public class WriteModuleSourceNormalizationTest
{
    @Test
    public void theResponseNamesBothKindsOfCharactersAndNumericModuleLines()
    {
        String text = "// old\nA = \"\u00a0\"; // \u2014\n"; //$NON-NLS-1$
        BitSet supplied = new BitSet();
        supplied.set(7, text.length());
        InvalidFileCharacters.Result result = InvalidFileCharacters.normalizeSupplied(text, supplied, true);
        String response = WriteModuleSourceTool.buildSuccessResponse(new WriteModuleSourceTool.ModuleWrite(
            "P", "CommonModules/X/Module.bsl", //$NON-NLS-1$ //$NON-NLS-2$
            "append", false, List.of("// old", "A = data;"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            true, 1), new WriteModuleSourceTool.TextReport("hash", result.summary(), result, null), //$NON-NLS-1$
            AdoptedModuleState.Result.notApplicable(), null, null, null);
        assertTrue(response, response.contains("normalizedCharacters: EM DASH (U+2014) x1")); //$NON-NLS-1$
        assertTrue(response, response.contains("keptInvalidCharacters: NO-BREAK SPACE (U+00A0) x1")); //$NON-NLS-1$
        assertTrue(response, response.contains("keptInvalidCharacterLines: [2]")); //$NON-NLS-1$
        assertTrue(response, response.contains("they are data")); //$NON-NLS-1$
        assertEquals(1, response.split("\nwarning:", -1).length - 1); //$NON-NLS-1$
        assertTrue(response, response.contains("status: success")); //$NON-NLS-1$
        assertFalse(response.contains("newMarkerCheck")); //$NON-NLS-1$
    }

    @Test
    public void issue1011ExpressionPassesThePluginCheckWithoutSkipping()
    {
        assertTrue(BslSyntaxChecker.check(List.of("Function Double(Quantity) Export", //$NON-NLS-1$
            "    Return Quantity * ;", "EndFunction")).isValid()); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** Invoke the actual read-only planner without entering SWT/OSGi's execute path. */
    private static Object plan(Map<String, String> params, String current) throws Exception
    {
        Class<?> request = Class.forName(WriteModuleSourceTool.class.getName() + "$WriteRequest"); //$NON-NLS-1$
        Method from = request.getDeclaredMethod("from", Map.class); //$NON-NLS-1$
        from.setAccessible(true);
        Method compute = WriteModuleSourceTool.class.getDeclaredMethod("computeNewLines", request, //$NON-NLS-1$
            IFile.class, boolean.class, List.class, String.class);
        compute.setAccessible(true);
        return compute.invoke(new WriteModuleSourceTool(), from.invoke(null, params), null, false,
            WriteModuleSourceTool.splitSourceLines(current), current);
    }

    private static Object field(Object result, String name) throws Exception
    {
        Field field = result.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(result);
    }

    @Test
    public void theActualReplaceAllPlannerAcceptsTheReviewExpansion() throws Exception
    {
        String source = "Y" + "\u00ad".repeat(499999); //$NON-NLS-1$ //$NON-NLS-2$
        Object result = plan(Map.of("mode", "replaceAll", //$NON-NLS-1$ //$NON-NLS-2$
            "oldSource", "X", "source", source), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "// X\n".repeat(21)); //$NON-NLS-1$
        assertNull(field(result, "error")); //$NON-NLS-1$
        assertEquals(java.util.Collections.nCopies(21, "// Y"), field(result, "newLines")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void everyPlanningModeReportsEmittedLinesAfterSoftHyphenRemoval() throws Exception
    {
        String source = "Procedure Anchor()\n//before\r\u00ad\nA = \"\u00a0\";\nEndProcedure\n"; //$NON-NLS-1$
        String current = "Procedure Anchor()\nEndProcedure\n"; //$NON-NLS-1$
        String[] modes = { "replace", "append", "replaceMethod", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "insertBefore", "insertAfter" }; //$NON-NLS-1$ //$NON-NLS-2$
        // append spaces a method as insertAfter does, so its line lands one lower than the bare end of the module
        int[] expected = { 3, 6, 3, 3, 6 };
        for (int i = 0; i < modes.length; i++)
        {
            boolean insert = modes[i].startsWith("insert"); //$NON-NLS-1$
            String incoming = insert ? source.replace("Anchor", "Incoming") : source; //$NON-NLS-1$ //$NON-NLS-2$
            Object result = plan(Map.of("mode", modes[i], "source", incoming, //$NON-NLS-1$ //$NON-NLS-2$
                "methodName", "Anchor"), current); //$NON-NLS-1$ //$NON-NLS-2$
            assertNull(modes[i], field(result, "error")); //$NON-NLS-1$
            InvalidFileCharacters.Result report =
                (InvalidFileCharacters.Result) field(result, "characters"); //$NON-NLS-1$
            assertEquals(modes[i], List.of(expected[i]), report.keptLines());
        }
        Object searched = plan(Map.of("mode", "searchReplace", //$NON-NLS-1$ //$NON-NLS-2$
            "oldSource", "EndProcedure", //$NON-NLS-1$ //$NON-NLS-2$
            "source", "//before\r\u00ad\nA = \"\u00a0\";\nEndProcedure"), current); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(field(searched, "error")); //$NON-NLS-1$
        InvalidFileCharacters.Result report =
            (InvalidFileCharacters.Result) field(searched, "characters"); //$NON-NLS-1$
        assertEquals(List.of(3), report.keptLines());
    }

    @Test
    public void equalRawEnDashesAreRefusedOnlyForAFinalContextualNoOp() throws Exception
    {
        Map<String, String> params = Map.of("mode", "replaceAll", //$NON-NLS-1$ //$NON-NLS-2$
            "oldSource", "\u2013", "source", "\u2013"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        Object mixed = plan(params, "A = 1 \u2013 2; T = \"\u2013\";\n"); //$NON-NLS-1$
        assertNull(field(mixed, "error")); //$NON-NLS-1$
        assertEquals(List.of("A = 1 - 2; T = \"\u2013\";"), field(mixed, "newLines")); //$NON-NLS-1$ //$NON-NLS-2$
        Object literalOnly = plan(params, "T = \"\u2013\";\n"); //$NON-NLS-1$
        String refusal = (String) field(literalOnly, "error"); //$NON-NLS-1$
        assertTrue(refusal, refusal.contains("nothing to replace")); //$NON-NLS-1$
    }

    @Test
    public void theGuideDescribesContextualNoOpsInsteadOfRefusingRawEquality() throws Exception
    {
        try (java.io.InputStream guide = getClass().getResourceAsStream("/guides/write_module_source.md")) //$NON-NLS-1$
        {
            String text = new String(guide.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            assertTrue(text.contains("Equal raw `oldSource` and `source` are allowed")); //$NON-NLS-1$
            assertTrue(text.contains("final contextual result is unchanged")); //$NON-NLS-1$
            assertFalse(text.contains("`oldSource` equal to `source` is refused")); //$NON-NLS-1$
        }
    }

    @Test
    public void appendRepairsAnOpenMultilineStringWithoutChangingItsData() throws Exception
    {
        Object result = plan(Map.of("mode", "append", //$NON-NLS-1$ //$NON-NLS-2$
            "source", "|b\u2014\"; // \u2014"), "T = \"a\n"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertNull(field(result, "error")); //$NON-NLS-1$
        List<String> expected = List.of("T = \"a", "|b\u2014\"; // -"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(expected, field(result, "newLines")); //$NON-NLS-1$
        InvalidFileCharacters.Result report =
            (InvalidFileCharacters.Result) field(result, "characters"); //$NON-NLS-1$
        assertEquals("EM DASH (U+2014) x1", report.summary()); //$NON-NLS-1$
        assertEquals("EM DASH (U+2014) x1", report.keptSummary()); //$NON-NLS-1$
        assertEquals(List.of(2), report.keptLines());
    }

    @Test
    public void methodModesAndTheirFrontMatterUseTheIncomingModuleState() throws Exception
    {
        String[] modes = { "replaceMethod", "insertBefore", "insertAfter" }; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        for (String mode : modes)
        {
            String name = mode.equals("replaceMethod") //$NON-NLS-1$
                ? "Anchor" : "Incoming"; //$NON-NLS-1$ //$NON-NLS-2$
            String source = "// \u2014\n&AtServer\nProcedure " + name //$NON-NLS-1$
                + "()\n// \u2014\nEndProcedure"; //$NON-NLS-1$
            String current = "T = \"open\nProcedure Anchor()\nEndProcedure\n"; //$NON-NLS-1$
            Map<String, String> params = Map.of("mode", mode, //$NON-NLS-1$
                "methodName", "Anchor", "source", source); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            Object result = plan(params, current);
            assertNull(mode, field(result, "error")); //$NON-NLS-1$
            InvalidFileCharacters.Result report =
                (InvalidFileCharacters.Result) field(result, "characters"); //$NON-NLS-1$
            assertNull(mode, report.summary());
            assertEquals(mode, "EM DASH (U+2014) x2", report.keptSummary()); //$NON-NLS-1$
            @SuppressWarnings("unchecked") //$NON-NLS-1$
            List<String> lines = (List<String>) field(result, "newLines"); //$NON-NLS-1$
            assertEquals(mode, "// \u2014", lines.get(report.keptLines().get(0) - 1)); //$NON-NLS-1$
            assertEquals(mode, "// \u2014", lines.get(report.keptLines().get(1) - 1)); //$NON-NLS-1$
        }
    }
}
