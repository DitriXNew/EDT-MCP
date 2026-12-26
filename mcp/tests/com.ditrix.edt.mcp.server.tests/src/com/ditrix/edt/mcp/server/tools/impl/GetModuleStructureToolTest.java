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
import java.util.List;
import java.util.Map;

import org.junit.Test;

import com._1c.g5.v8.dt.bsl.model.Module;
import com.ditrix.edt.mcp.server.tools.IMcpTool.ResponseType;
import com.ditrix.edt.mcp.server.utils.BslMethodRecovery;
import com.ditrix.edt.mcp.server.utils.BslModuleUtils;

/**
 * Tests for {@link GetModuleStructureTool}.
 * <p>
 * Covers tool metadata, the input schema, the {@link GetModuleStructureTool#getResultFileName}
 * name slugging, the pure region-marker helpers, and the projectName/fqn
 * required-argument validation that returns before the first
 * {@code PlatformUI.getWorkbench()} call. Parsing the module structure needs a
 * live workbench and is covered by the E2E suite.
 */
public class GetModuleStructureToolTest
{
    private static Module parseModule(List<String> lines)
    {
        return com.ditrix.edt.mcp.server.utils.BslTestModules.parse(lines);
    }

    @Test
    public void aStatementWithoutSemicolonBeforeAPreprocessorEndIsNotAnIncompleteParse()
    {
        // EDT drops the grammar's "expected ';'" before #EndRegion/#EndIf, as the platform does.
        List<String> source = List.of(
            "#Область Публичный", "Процедура Запросы() Экспорт", "\t#Область Текст", "\tТекст = 1",
            "\t#КонецОбласти", "КонецПроцедуры", "#КонецОбласти", "Procedure Tail()", "\t#If Server Then",
            "\tValue = 2", "\t#EndIf", "EndProcedure");
        Module module = parseModule(source);
        assertNull(BslMethodRecovery.firstSyntaxIssue(module.eResource()));
        assertFalse(BslMethodRecovery.isParseUnverified(module.eResource()));

        String result = new GetModuleStructureTool().formatStructure("CommonModule.Calc Module", module, source, false, false, false);
        assertFalse(result, result.contains("Incomplete EDT parse"));
        assertTrue(result, result.contains("**Total:** 2 procedures, 0 functions"));
    }

    @Test
    public void reportsRealEdtSyntaxErrorAndRecoversDeclarationsInBothDialects()
    {
        List<String> source = List.of(
            "Procedure Head()", "EndProcedure", "#Если Сервер Тогда", "Процедура П1()", "КонецПроцедуры",
            "#Область Несовместимый", "Процедура П2()", "КонецПроцедуры", "#КонецЕсли",
            "Процедура П3()", "КонецПроцедуры", "#КонецОбласти", "#Область Хвост",
            "Функция Остаток() Экспорт", "Возврат 42;", "КонецФункции", "Procedure Tail()", "EndProcedure",
            "#КонецОбласти");
        Module module = parseModule(source);
        assertTrue(BslMethodRecovery.isParseUnverified(module.eResource()));
        var diagnostic = BslMethodRecovery.firstSyntaxIssue(module.eResource());
        assertEquals(9, diagnostic.line());
        // EDT localizes this parser diagnostic, so accept either supported spelling.
        assertTrue(diagnostic.message(),
            diagnostic.message().contains("#EndRegion") || diagnostic.message().contains("#КонецОбласти")); //$NON-NLS-1$

        String result = new GetModuleStructureTool().formatStructure("CommonModule.Calc Module", module, source, false, false, false);
        assertTrue(result, result.contains("EDT model methods: 4. Saved text declarations: 6."));
        assertTrue(result, result.contains("First syntax error at line 9: " + diagnostic.message()));
        assertTrue(result, result.contains("EDT could not reliably parse past"));
        assertTrue(result, result.contains("| Function | Остаток _(recovered from text)_ | Yes | - | 14-16 | Хвост |"));
        assertTrue(result, result.contains("| Procedure | Tail _(recovered from text)_ | - | - | 17-18 | Хвост |"));
        assertTrue(result, result.contains("**Total:** 5 procedures, 1 functions | **Lines:** 19"));
    }

    @Test
    public void reportsSyntaxErrorsEvenIfEdtRecoveredEveryDeclaration()
    {
        List<String> source = List.of(
            "#Область Внешняя", "Процедура П1()", "КонецПроцедуры", "#Если Сервер Тогда",
            "#Область Несовместимый", "Процедура П2()", "КонецПроцедуры", "#КонецЕсли",
            "#КонецОбласти", "Функция П3() Экспорт", "Возврат 42;", "КонецФункции",
            "#КонецОбласти", "Procedure Tail()", "EndProcedure");
        Module module = parseModule(source);
        assertTrue(BslMethodRecovery.isParseUnverified(module.eResource()));

        String result = new GetModuleStructureTool().formatStructure("CommonModule.Calc Module", module, source, false, false, false);
        assertTrue(result, result.contains("EDT model methods: 4. Saved text declarations: 4. First syntax error at line 8:"));
        assertFalse(result, result.contains("recovered from text"));
    }

    @Test
    public void aRecoveredMethodTheTextCannotDelimitHasNoBorrowedEndInBothDialects()
    {
        List<String> english = com.ditrix.edt.mcp.server.utils.BslMethodRecoveryTest.DROPPED_UNDELIMITED;
        for (List<String> source : List.of(english, com.ditrix.edt.mcp.server.utils.BslMethodRecoveryTest.russian(english)))
        {
            Module module = parseModule(source);
            com.ditrix.edt.mcp.server.utils.BslMethodRecoveryTest.assertDroppedAndBorrowed(source, module);

            String result = new GetModuleStructureTool().formatStructure("CommonModule.Calc Module", module, source, false, false, false);
            assertTrue(result, result.contains("| Procedure | Target _(recovered from text, end line unknown)_ | - | - | 5-? | - |"));
            assertFalse(result, result.contains("5-8"));
            assertTrue(result, result.contains("Methods recovered from text have no end line: the module has "));
            com.ditrix.edt.mcp.server.utils.BslMethodRecoveryTest.assertQuotesNoSource(result);
        }
    }

    @Test
    public void comparesSavedDeclarationsEvenWhenEdtReportsACleanParse()
    {
        List<String> prefix = List.of("Procedure Head()", "EndProcedure");
        Module module = parseModule(prefix);
        assertFalse(BslMethodRecovery.isParseUnverified(module.eResource()));
        var tool = new GetModuleStructureTool();
        String baseline = tool.formatStructure("CommonModule.Calc Module", module, prefix, false, false, false);
        assertFalse(baseline, baseline.contains("Incomplete EDT parse"));
        assertTrue(baseline, baseline.contains("| Procedure | Head | - | - | 1-2 | - |"));

        List<String> saved = List.of("Procedure Head()", "EndProcedure", "Function Added() Export",
            "Return 7;", "EndFunction");
        String result = tool.formatStructure("CommonModule.Calc Module", module, saved, false, false, false);
        assertTrue(result, result.contains("EDT model methods: 1. Saved text declarations: 2."));
        assertTrue(result, result.contains("| Function | Added _(recovered from text)_ | Yes | - | 3-5 | - |"));
        assertFalse(result, result.contains("First syntax error"));
    }

    @Test
    public void extensionMarkersInsideExpressionsKeepEveryMethodWholeInBothDialects()
    {
        for (List<String> source : List.of(com.ditrix.edt.mcp.server.utils.BslTestModules.RUSSIAN_MARKERS,
            com.ditrix.edt.mcp.server.utils.BslTestModules.ENGLISH_MARKERS))
        {
            Module module = parseModule(source);
            // EDT's parser itself fails on the marker inside the expression.
            var syntax = BslMethodRecovery.firstSyntaxIssue(module.eResource());
            assertNotNull(syntax);
            assertEquals(7, syntax.line());

            String result = new GetModuleStructureTool().formatStructure("CommonModule.Calc Module", module, source, false, false, false);
            var text = BslMethodRecovery.scan(source);
            String[] expected = { "| 2-12 |", "| 14-24 |", "| 26-35 |", "| 37-43 |", "| 45-46 |" };
            for (int i = 0; i < expected.length; i++)
            {
                String name = text.spans().get(i).name;
                String row = result.lines().filter(line -> line.contains("| " + name + " ") || line.contains("| " + name + " _"))
                    .findFirst().orElseThrow(() -> new AssertionError(name + " missing in\n" + result));
                assertTrue(row + "\n" + result, row.contains(expected[i]));
                String annotation = i < 3 ? (source == com.ditrix.edt.mcp.server.utils.BslTestModules.ENGLISH_MARKERS
                    ? "&ChangeAndValidate" : "&\u0418\u0437\u043C\u0435\u043D\u0435\u043D\u0438\u0435\u0418\u041A\u043E\u043D\u0442\u0440\u043E\u043B\u044C") //$NON-NLS-1$ //$NON-NLS-2$
                    : i == 3 ? (source == com.ditrix.edt.mcp.server.utils.BslTestModules.ENGLISH_MARKERS ? "&After" : "&\u041F\u043E\u0441\u043B\u0435") : "-"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                assertTrue(row + "\n" + result, row.contains("| " + annotation + " |"));
            }
            // The first method's end comes from the saved text, and the answer says so.
            assertTrue(result, result.contains(text.spans().get(0).name + " _(end line from saved text)_"));
            assertTrue(result, result.contains("**Total:** 3 procedures, 2 functions"));
            // Every interception is listed, the ones EDT's model lost included.
            for (int i = 1; i < 4; i++)
            {
                String name = text.spans().get(i).name;
                assertTrue(name + "\n" + result, result.contains("`" + name + "` -> intercepts core method `")
                    || !result.contains(name + " _(recovered from text)_"));
            }
        }
    }

    @Test
    public void testName()
    {
        assertEquals("get_module_structure", new GetModuleStructureTool().getName()); //$NON-NLS-1$
    }

    @Test
    public void testNameConstant()
    {
        assertEquals(GetModuleStructureTool.NAME, new GetModuleStructureTool().getName());
    }

    @Test
    public void testResponseTypeMarkdown()
    {
        assertEquals(ResponseType.MARKDOWN, new GetModuleStructureTool().getResponseType());
    }

    @Test
    public void testDescriptionNotEmpty()
    {
        String desc = new GetModuleStructureTool().getDescription();
        assertNotNull(desc);
        assertTrue(desc.length() > 0);
    }

    @Test
    public void testSchemaDeclaresParameters()
    {
        String schema = new GetModuleStructureTool().getInputSchema();
        assertNotNull(schema);
        assertTrue(schema.contains("\"projectName\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"fqn\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"moduleType\"")); //$NON-NLS-1$
        assertFalse("the module path is retired", schema.contains("\"modulePath\"")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testSchemaDeclaresResponseFormatEnum()
    {
        // responseFormat must be declared in the schema (schema<->execute parity)
        // and must expose exactly the concise/detailed enum values.
        String schema = new GetModuleStructureTool().getInputSchema();
        assertNotNull(schema);
        assertTrue(schema.contains("\"responseFormat\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"concise\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"detailed\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"enum\"")); //$NON-NLS-1$
    }

    @Test
    public void testSchemaDeclaresOptionalBooleanFlags()
    {
        // The two optional boolean toggles must be present in the schema
        // (schema<->execute parity: execute() reads includeVariables/includeComments).
        String schema = new GetModuleStructureTool().getInputSchema();
        assertNotNull(schema);
        assertTrue(schema.contains("\"includeVariables\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"includeComments\"")); //$NON-NLS-1$
    }

    // ==================== getResultFileName (pure, no live workbench) ====================

    @Test
    public void testResultFileNameNamesTheModuleAddress()
    {
        // The address, lower-cased, every run of other characters one '-'.
        Map<String, String> params = new HashMap<>();
        params.put("fqn", "CommonModule.MyModule"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("moduleType", "Module"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("structure-commonmodule-mymodule-module.md", //$NON-NLS-1$
            new GetModuleStructureTool().getResultFileName(params));
    }

    @Test
    public void testResultFileNameOfAFormModuleWithoutModuleType()
    {
        Map<String, String> params = new HashMap<>();
        params.put("fqn", "Catalog.Goods.Form.ItemForm"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("structure-catalog-goods-form-itemform.md", //$NON-NLS-1$
            new GetModuleStructureTool().getResultFileName(params));
    }

    @Test
    public void testResultFileNameKeepsCyrillicLetters()
    {
        Map<String, String> params = new HashMap<>();
        params.put("fqn", "\u041e\u0431\u0449\u0438\u0439\u041c\u043e\u0434\u0443\u043b\u044c.\u041a\u043e\u0434"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("structure-\u043e\u0431\u0449\u0438\u0439\u043c\u043e\u0434\u0443\u043b\u044c-\u043a\u043e\u0434.md", //$NON-NLS-1$
            new GetModuleStructureTool().getResultFileName(params));
    }

    @Test
    public void testResultFileNameDefaultWhenFqnMissing()
    {
        // No fqn argument → the generic fallback file name.
        assertEquals("module-structure.md", //$NON-NLS-1$
            new GetModuleStructureTool().getResultFileName(new HashMap<>()));
    }

    @Test
    public void testResultFileNameDefaultWhenFqnEmpty()
    {
        // An explicitly empty fqn also falls back to the generic name.
        Map<String, String> params = new HashMap<>();
        params.put("fqn", ""); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("module-structure.md", //$NON-NLS-1$
            new GetModuleStructureTool().getResultFileName(params));
    }

    // ==================== Argument validation (no live workbench needed) ====================

    @Test
    public void testMissingProjectName()
    {
        Map<String, String> params = new HashMap<>();
        String result = new GetModuleStructureTool().execute(params);
        assertTrue(result.contains("projectName is required")); //$NON-NLS-1$
    }

    @Test
    public void testMissingFqn()
    {
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "MyProject"); //$NON-NLS-1$ //$NON-NLS-2$
        String result = new GetModuleStructureTool().execute(params);
        assertTrue(result.contains("fqn is required")); //$NON-NLS-1$
    }

    // ==================== Region end-line matching (pure logic) ====================

    // Russian region markers, built from code points so this source file stays
    // pure ASCII (#Область / #КонецОбласти).
    private static final String RU_REGION =
        "#" + new String(new char[] {0x041E, 0x0431, 0x043B, 0x0430, 0x0441, 0x0442, 0x044C}); //$NON-NLS-1$
    private static final String RU_END_REGION =
        "#" + new String(new char[] //$NON-NLS-1$
            {0x041A, 0x043E, 0x043D, 0x0435, 0x0446, 0x041E, 0x0431, 0x043B, 0x0430, 0x0441, 0x0442, 0x0438});

    @Test
    public void testComputeRegionEndLineSiblingRegions()
    {
        // Two sibling regions with code between them. Each region must end at its
        // own #EndRegion — NOT at the end of the file (the bug this fixes).
        List<String> lines = List.of(
            "#Region Service",              // 1 //$NON-NLS-1$
            "Procedure A() EndProcedure",   // 2 //$NON-NLS-1$
            "#EndRegion",                   // 3 //$NON-NLS-1$
            "#Region Accounts",             // 4 //$NON-NLS-1$
            "Procedure B() EndProcedure",   // 5 //$NON-NLS-1$
            "#EndRegion",                   // 6 //$NON-NLS-1$
            "Procedure Orphan() EndProcedure"); // 7 (outside any region) //$NON-NLS-1$
        assertEquals(3, GetModuleStructureTool.computeRegionEndLine(lines, 1));
        assertEquals(6, GetModuleStructureTool.computeRegionEndLine(lines, 4));
    }

    @Test
    public void testComputeRegionEndLineNested()
    {
        List<String> lines = List.of(
            "#Region Outer",                // 1 //$NON-NLS-1$
            "#Region Inner",                // 2 //$NON-NLS-1$
            "Procedure A() EndProcedure",   // 3 //$NON-NLS-1$
            "#EndRegion",                   // 4 (Inner) //$NON-NLS-1$
            "#EndRegion");                  // 5 (Outer) //$NON-NLS-1$
        assertEquals(5, GetModuleStructureTool.computeRegionEndLine(lines, 1));
        assertEquals(4, GetModuleStructureTool.computeRegionEndLine(lines, 2));
    }

    @Test
    public void testComputeRegionEndLineRussianMarkers()
    {
        List<String> lines = List.of(
            RU_REGION + " Service",         // 1 //$NON-NLS-1$
            "Procedure A() EndProcedure",   // 2 //$NON-NLS-1$
            RU_END_REGION);                 // 3
        assertEquals(3, GetModuleStructureTool.computeRegionEndLine(lines, 1));
    }

    @Test
    public void testComputeRegionEndLineDegenerate()
    {
        // null source → returns the start line unchanged.
        assertEquals(5, GetModuleStructureTool.computeRegionEndLine(null, 5));
        // start line beyond EOF → returns the start line unchanged.
        assertEquals(3, GetModuleStructureTool.computeRegionEndLine(List.of("a", "b"), 3)); //$NON-NLS-1$ //$NON-NLS-2$
        // start line below 1 → returns the start line unchanged (lower guard).
        assertEquals(0, GetModuleStructureTool.computeRegionEndLine(List.of("a", "b"), 0)); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(-2, GetModuleStructureTool.computeRegionEndLine(List.of("a", "b"), -2)); //$NON-NLS-1$ //$NON-NLS-2$
        // unterminated region → returns the start line unchanged.
        List<String> noEnd = List.of("#Region X", "Procedure A() EndProcedure"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(1, GetModuleStructureTool.computeRegionEndLine(noEnd, 1));
    }

    @Test
    public void testComputeRegionEndLineIgnoresPlainCodeLines()
    {
        // Lines that are neither #Region nor #EndRegion must not affect the
        // depth counter — the end marker is still matched correctly.
        List<String> lines = List.of(
            "#Region Service",              // 1 //$NON-NLS-1$
            "X = 1;",                       // 2 (plain code) //$NON-NLS-1$
            "Y = ConfigureRegion();",       // 3 (substring 'Region' but not a marker) //$NON-NLS-1$
            "#EndRegion");                  // 4 //$NON-NLS-1$
        assertEquals(4, GetModuleStructureTool.computeRegionEndLine(lines, 1));
    }

    /** A no-break space is whitespace in BSL: around a marker it hides neither a start nor an end. */
    @Test
    public void testComputeRegionEndLineTakesANoBreakSpaceAsWhitespace()
    {
        for (String[] markers : new String[][] { { "#Region", "#EndRegion" }, { RU_REGION, RU_END_REGION } }) //$NON-NLS-1$ //$NON-NLS-2$
        {
            List<String> lines = List.of(
                "\u00A0" + markers[0] + "\u00A0Outer", // 1 //$NON-NLS-1$ //$NON-NLS-2$
                "\u00A0" + markers[0] + " Inner",      // 2 //$NON-NLS-1$ //$NON-NLS-2$
                "\u00A0" + markers[1],                 // 3 (Inner) //$NON-NLS-1$
                "\t\u00A0" + markers[1] + "\u00A0");   // 4 (Outer) //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals(markers[0], 4, GetModuleStructureTool.computeRegionEndLine(lines, 1));
            assertEquals(markers[0], 3, GetModuleStructureTool.computeRegionEndLine(lines, 2));
        }
    }

    /** A region's name may stand on the line below its marker: the marker still opens a level. */
    @Test
    public void testComputeRegionEndLineCountsAMarkerWhoseNameIsOnTheNextLine()
    {
        for (String[] markers : new String[][] { { "#Region", "#EndRegion" }, { RU_REGION, RU_END_REGION } }) //$NON-NLS-1$ //$NON-NLS-2$
        {
            for (String indent : List.of("", "\t", "\u00A0")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            {
                List<String> nested = List.of(
                    indent + markers[0] + " Outer", // 1 //$NON-NLS-1$
                    indent + markers[0],            // 2
                    "Inner",                        // 3 //$NON-NLS-1$
                    indent + markers[1],            // 4 (Inner)
                    indent + markers[1]);           // 5 (Outer)
                assertEquals(markers[0], 5, GetModuleStructureTool.computeRegionEndLine(nested, 1));
                assertEquals(markers[0], 4, GetModuleStructureTool.computeRegionEndLine(nested, 2));

                List<String> outerSplit = List.of(
                    indent + markers[0],            // 1
                    "Outer",                        // 2 //$NON-NLS-1$
                    indent + markers[0] + " Inner", // 3 //$NON-NLS-1$
                    indent + markers[1],            // 4 (Inner)
                    indent + markers[1]);           // 5 (Outer)
                assertEquals(markers[0], 5, GetModuleStructureTool.computeRegionEndLine(outerSplit, 1));
            }
        }
    }

    /** EDT's lexer ends a marker at its keyword: {@code #RegionX} opens region X and {@code #EndRegionX} closes one. */
    @Test
    public void testARegionMarkerEndsAtItsKeyword()
    {
        for (String marker : List.of("#RegionX", RU_REGION + "X", "#Region", RU_REGION)) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            assertTrue(marker, isRegionStart(marker));
            assertFalse(marker, isRegionEnd(marker));
        }
        for (String marker : List.of("#EndRegionX", RU_END_REGION + "X")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            assertTrue(marker, isRegionEnd(marker));
            assertFalse(marker, isRegionStart(marker));
        }
    }

    private static boolean isRegionStart(String line)
    {
        return BslModuleUtils.REGION_START_MARKER_PATTERN.matcher(line).find();
    }

    private static boolean isRegionEnd(String line)
    {
        return BslModuleUtils.REGION_END_PATTERN.matcher(line).find();
    }

    @Test
    public void testIsRegionStartAndEnd()
    {
        assertTrue(isRegionStart("#Region Foo")); //$NON-NLS-1$
        assertTrue(isRegionStart("#region foo")); // case-insensitive //$NON-NLS-1$
        assertTrue(isRegionStart(RU_REGION + " X")); //$NON-NLS-1$
        assertFalse(isRegionStart("#EndRegion")); //$NON-NLS-1$
        assertFalse(isRegionStart("// #Region in a comment")); //$NON-NLS-1$

        assertTrue(isRegionEnd("#EndRegion")); //$NON-NLS-1$
        assertTrue(isRegionEnd("#endregion")); //$NON-NLS-1$
        assertTrue(isRegionEnd(RU_END_REGION));
        assertFalse(isRegionEnd("#Region Foo")); //$NON-NLS-1$
    }

    @Test
    public void testRegionMarkersRejectPlainAndEmptyLines()
    {
        // A plain code line and an empty line are neither a start nor an end
        // marker.
        assertFalse(isRegionStart("Procedure A() EndProcedure")); //$NON-NLS-1$
        assertFalse(isRegionStart("")); //$NON-NLS-1$
        assertFalse(isRegionEnd("X = 1;")); //$NON-NLS-1$
        assertFalse(isRegionEnd("")); //$NON-NLS-1$
        // A name that merely contains 'Region' as a substring is not a marker.
        assertFalse(isRegionStart("Y = ConfigureRegion();")); //$NON-NLS-1$
    }

    @Test
    public void testWindowedReadParsesOnTheCallingThreadInsideABmRead() throws Exception
    {
        try (var fixture = new com.ditrix.edt.mcp.server.utils.HeadlessReadFixture())
        {
            // The English type token on the English Name, the Russian tokens on the Russian Name.
            String[][] addresses = {
                { "CommonModule.EnglishName", "Module", "CommonModule.EnglishName" }, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                { "\u041e\u0431\u0449\u0438\u0439\u041c\u043e\u0434\u0443\u043b\u044c.\u041a\u043e\u0434", //$NON-NLS-1$
                    "\u041c\u043e\u0434\u0443\u043b\u044c", "CommonModule.\u041a\u043e\u0434" } }; //$NON-NLS-1$ //$NON-NLS-2$
            for (String[] address : addresses)
            {
                String result = fixture.callWindowed(new GetModuleStructureTool(),
                    Map.of("fqn", address[0], "moduleType", address[1])); //$NON-NLS-1$ //$NON-NLS-2$
                assertTrue(result, result.contains("BSL model is not available for module '" + address[2] //$NON-NLS-1$
                    + " Module'")); //$NON-NLS-1$
                assertFalse(result, result.contains("src/") || result.contains(".bsl")); //$NON-NLS-1$ //$NON-NLS-2$
                fixture.assertWindowedReadsStayedOnCaller(true);
            }
        }
    }

    @Test
    public void testAddressRefusalsNameTheAddress() throws Exception
    {
        try (var fixture = new com.ditrix.edt.mcp.server.utils.HeadlessReadFixture())
        {
            String unknown = fixture.call(new GetModuleStructureTool(), Map.of("fqn", "CommonModule.Missing")); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(unknown, unknown.contains("\"success\":false")); //$NON-NLS-1$
            assertTrue(unknown, unknown.contains("CommonModule.Missing")); //$NON-NLS-1$
            String foreign = fixture.call(new GetModuleStructureTool(),
                Map.of("fqn", "CommonModule.EnglishName", "moduleType", "ObjectModule")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            assertTrue(foreign, foreign.contains("\"success\":false")); //$NON-NLS-1$
            assertTrue(foreign, foreign.contains("ObjectModule")); //$NON-NLS-1$
            for (String answer : List.of(unknown, foreign))
            {
                assertFalse(answer, answer.contains("src/") || answer.contains(".bsl")); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
    }

    @Test
    public void testAModuleLoadFailedByAContextRestartIsRetriedOnce() throws Exception
    {
        try (com.ditrix.edt.mcp.server.utils.HeadlessReadFixture fixture =
            new com.ditrix.edt.mcp.server.utils.HeadlessReadFixture())
        {
            // Each attempt loads twice: the loader drops EDT's cached scopes and reads again.
            var restart = com.ditrix.edt.mcp.server.utils.HeadlessReadFixture.restartNpe();
            var set = fixture.failModuleLoads(restart, restart, restart);

            String result = new GetModuleStructureTool().execute(java.util.Map.of("projectName", fixture.name(), "fqn", "CommonModule.EnglishName")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

            org.mockito.Mockito.verify(set, org.mockito.Mockito.times(4)).getResource(
                org.mockito.ArgumentMatchers.any(org.eclipse.emf.common.util.URI.class),
                org.mockito.ArgumentMatchers.anyBoolean());
            assertFalse(result, result.contains("EDT was restarting")); //$NON-NLS-1$
        }
    }

    @Test
    public void testARepeatedContextRestartAnswersARetryableError() throws Exception
    {
        try (com.ditrix.edt.mcp.server.utils.HeadlessReadFixture fixture =
            new com.ditrix.edt.mcp.server.utils.HeadlessReadFixture())
        {
            var restart = com.ditrix.edt.mcp.server.utils.HeadlessReadFixture.restartNpe();
            fixture.failModuleLoads(restart, restart, restart, restart);

            String result = new GetModuleStructureTool().execute(java.util.Map.of("projectName", fixture.name(), //$NON-NLS-1$
                "fqn", "CommonModule.EnglishName")); //$NON-NLS-1$ //$NON-NLS-2$

            assertTrue(result, result.contains("EDT was restarting the context of project")); //$NON-NLS-1$
        }
    }
}
