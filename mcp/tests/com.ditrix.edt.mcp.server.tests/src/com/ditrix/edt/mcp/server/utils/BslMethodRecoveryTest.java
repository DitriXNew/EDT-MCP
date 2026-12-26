/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.List;

import org.junit.Test;

import com._1c.g5.v8.dt.bsl.model.BslFactory;

public class BslMethodRecoveryTest
{
    @Test
    public void reportsRecoveredLocationsWhenSemanticAnalysisNeedsAnAst()
    {
        var module = BslFactory.eINSTANCE.createModule();
        var method = BslFactory.eINSTANCE.createProcedure();
        method.setName("Before");
        module.getMethods().add(method);
        var text = BslMethodRecovery.scan(List.of("Procedure Before()", "EndProcedure",
            "#Область Внешняя", "Функция Пропущенная() Экспорт", "Возврат 1;", "КонецФункции",
            "#КонецОбласти", "Procedure Tail()", "EndProcedure"));

        for (String name : List.of("пРОПУЩЕННАЯ", "tail"))
        {
            String result = BslMethodRecovery.missingMethodInScan(module, "Module.bsl", name, text);
            assertTrue(result, result.contains("Method '" + name + "' in Module.bsl was found in saved source at lines "
                + (name.equals("tail") ? "8-9" : "4-6")));
            assertTrue(result, result.contains("EDT's parse of the module is incomplete"));
            assertTrue(result, result.contains("read_method_source"));
            assertFalse(result, result.contains("not found"));
        }

        String missing = BslMethodRecovery.missingMethodInScan(module, "Module.bsl", "Missing", text);
        assertTrue(missing, missing.contains("Method 'Missing' not found in Module.bsl"));
        assertTrue(missing, missing.contains("**Available methods** (3):\n\n- Before\n- Пропущенная\n- Tail\n"));
    }

    /** A resolved module file is scanned and named by the caller's label, never by its path. */
    @Test
    public void aResolvedFileIsScannedAndNamedByItsLabel() throws Exception
    {
        try (SearchFixtureProject fixture = SearchFixtureProject.create())
        {
            var file = fixture.file("src/CommonModules/Calc/Module.bsl", //$NON-NLS-1$
                "Procedure Before()\nEndProcedure\nФункция Пропущенная()\nВозврат 1;\nКонецФункции\n"); //$NON-NLS-1$
            var module = BslFactory.eINSTANCE.createModule();
            String result = BslMethodRecovery.missingMethodForAnalysis(module, file, "CommonModule.Calc Module", //$NON-NLS-1$
                "Пропущенная"); //$NON-NLS-1$
            assertTrue(result, result.startsWith("Method 'Пропущенная' in CommonModule.Calc Module was found in saved " //$NON-NLS-1$
                + "source at lines 3-5.")); //$NON-NLS-1$
            assertFalse(result, result.contains("src/")); //$NON-NLS-1$
            assertNull(BslMethodRecovery.scanSavedModule(fixture.project().getFile("src/CommonModules/None/Module.bsl"), //$NON-NLS-1$
                "CommonModule.None Module")); //$NON-NLS-1$
            assertNull(BslMethodRecovery.scanSavedModule((org.eclipse.core.resources.IFile)null, "x")); //$NON-NLS-1$
        }
    }

    /** Declaration line, end line (1-based) and kind of every method of both marker fixtures. */
    private static final int[][] MARKER_SPANS = { { 2, 3, 12 }, { 14, 15, 24 }, { 26, 27, 35 }, { 37, 38, 43 }, { 45, 45, 46 } };

    @Test
    public void markerModulesScanToTheRealTerminatorsInBothDialects()
    {
        for (List<String> lines : List.of(BslTestModules.RUSSIAN_MARKERS, BslTestModules.ENGLISH_MARKERS))
        {
            var text = BslMethodRecovery.scan(lines);
            assertEquals(MARKER_SPANS.length, text.spans().size());
            for (int i = 0; i < MARKER_SPANS.length; i++)
            {
                var span = text.spans().get(i);
                assertTrue(span.name, span.complete);
                assertEquals(span.name, MARKER_SPANS[i][0], text.firstCodeLine(span) + 1);
                assertEquals(span.name, MARKER_SPANS[i][1], span.declarationLine + 1);
                assertEquals(span.name, MARKER_SPANS[i][2], span.endLine + 1);
            }
        }
    }

    @Test
    public void aModelSpanEndedEarlyIsCorrectedOnlyWhenTheParseIsIncomplete()
    {
        for (List<String> lines : List.of(BslTestModules.RUSSIAN_MARKERS, BslTestModules.ENGLISH_MARKERS))
        {
            var text = BslMethodRecovery.scan(lines);
            for (int i = 0; i < MARKER_SPANS.length; i++)
            {
                var span = text.spans().get(i);
                String upper = span.name.toUpperCase(java.util.Locale.ROOT);
                // EDT's node starts at the annotation and stops before the terminator.
                assertSame(span, text.correctedSpan(true, upper, MARKER_SPANS[i][0], MARKER_SPANS[i][1]));
                assertNull(text.correctedSpan(false, span.name, MARKER_SPANS[i][0], MARKER_SPANS[i][1]));
                // A model that already reaches the terminator, or a node of another name, keeps its span.
                assertNull(text.correctedSpan(true, span.name, MARKER_SPANS[i][0], MARKER_SPANS[i][2]));
                assertNull(text.correctedSpan(true, span.name + "X", MARKER_SPANS[i][0], 1)); //$NON-NLS-1$
                assertNull(text.correctedSpan(true, span.name, MARKER_SPANS[i][2], 1));
            }
        }
    }

    /** The English layout in the Russian dialect: the terminator first, as it contains the declaration keyword. */
    public static List<String> russian(List<String> lines)
    {
        return lines.stream().map(line -> line
            .replace("EndProcedure", "\u041A\u043E\u043D\u0435\u0446\u041F\u0440\u043E\u0446\u0435\u0434\u0443\u0440\u044B") //$NON-NLS-1$ //$NON-NLS-2$
            .replace("Procedure", "\u041F\u0440\u043E\u0446\u0435\u0434\u0443\u0440\u0430")).toList(); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** A syntax error after the methods under test, so EDT's parse is incomplete. */
    private static final List<String> BROKEN_TAIL = List.of("Procedure Broken()", "\tX = ;", "EndProcedure"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

    private static List<String> withBrokenTail(String... lines)
    {
        List<String> all = new java.util.ArrayList<>(List.of(lines));
        all.addAll(BROKEN_TAIL);
        return all;
    }

    /** Layouts a whole-line scanner cannot address, the method under test, and the model's correct end line. */
    private static final List<Object[]> INLINE_TERMINATORS = List.of(
        new Object[] { withBrokenTail("Procedure Target() EndProcedure Procedure Other()", "EndProcedure"), 1 }, //$NON-NLS-1$ //$NON-NLS-2$
        new Object[] { withBrokenTail("Procedure Target()", "EndProcedure Procedure Other()", "EndProcedure"), 2 }, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        new Object[] { withBrokenTail("Procedure Target() EndProcedure", "Procedure Other()", "EndProcedure"), 1 }); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

    @Test
    public void anInlineTerminatorCannotOverrideACorrectModelEndInBothDialects()
    {
        for (Object[] layout : INLINE_TERMINATORS)
        {
            @SuppressWarnings("unchecked")
            List<String> english = (List<String>)layout[0];
            int modelEnd = (Integer)layout[1];
            for (List<String> lines : List.of(english, russian(english)))
            {
                assertTrue(lines.toString(), BslModuleUtils.unaddressable(lines) != null);
                var module = BslTestModules.parse(lines);
                assertTrue(BslMethodRecovery.isParseUnverified(module.eResource()));
                var target = module.allMethods().stream().filter(m -> "Target".equals(m.getName())).findFirst() //$NON-NLS-1$
                    .orElseThrow();
                assertEquals(lines.toString(), modelEnd, BslSourceLocations.getEndLine(target));

                var text = BslMethodRecovery.scan(lines);
                assertNull(lines.toString(), text.correctedSpan(true, "Target", 1, modelEnd)); //$NON-NLS-1$
                assertEquals(lines.toString(), modelEnd,
                    BslMethodRecovery.endLine(target, BslMethodRecovery.scanParsedText(target)));
            }
        }
    }

    /**
     * A stray terminator makes EDT drop every later method; Target's own terminator shares line 6 with Other's
     * declaration, so the line scan pairs Target with Other's terminator on line 8. Line 6 also carries a literal and
     * a comment no diagnostic may quote ({@link #QUOTED_LITERAL}, {@link #QUOTED_COMMENT}).
     */
    public static final List<String> DROPPED_UNDELIMITED = List.of("Procedure Broken()", "\tA = 1;", "EndProcedure", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        "EndProcedure", "Procedure Target()", //$NON-NLS-1$ //$NON-NLS-2$
        "EndProcedure Procedure Other(P = \"SecretLiteral42\") // SecretComment42", "\tB = 1;", "EndProcedure"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

    public static final String QUOTED_LITERAL = "SecretLiteral42"; //$NON-NLS-1$

    public static final String QUOTED_COMMENT = "SecretComment42"; //$NON-NLS-1$

    /** A diagnostic about {@link #DROPPED_UNDELIMITED} names line 6 and quotes nothing of it. */
    public static void assertQuotesNoSource(String diagnostic)
    {
        assertTrue(diagnostic, diagnostic.contains(" at line 6, which a line scan cannot delimit. To read it, ")); //$NON-NLS-1$
        assertFalse(diagnostic, diagnostic.contains(QUOTED_LITERAL));
        assertFalse(diagnostic, diagnostic.contains(QUOTED_COMMENT));
        assertFalse(diagnostic, diagnostic.contains("Procedure Other(")); //$NON-NLS-1$
    }

    /** The precondition every consumer test relies on: EDT dropped Target and the raw scan borrows line 8. */
    public static void assertDroppedAndBorrowed(List<String> lines, com._1c.g5.v8.dt.bsl.model.Module module)
    {
        assertTrue(BslMethodRecovery.isParseUnverified(module.eResource()));
        assertTrue(lines.toString(), module.allMethods().stream().noneMatch(m -> "Target".equals(m.getName()))); //$NON-NLS-1$
        var text = BslMethodRecovery.scan(lines);
        var raw = text.spans().stream().filter(span -> "Target".equals(span.name)).findFirst().orElseThrow(); //$NON-NLS-1$
        assertEquals(lines.toString(), 8, raw.endLine + 1);
        assertFalse(text.addressable());
    }

    @Test
    public void aDroppedMethodTheTextCannotDelimitIsNamedWithoutBorrowedBoundsInBothDialects()
    {
        for (List<String> lines : List.of(DROPPED_UNDELIMITED, russian(DROPPED_UNDELIMITED)))
        {
            var module = BslTestModules.parse(lines);
            assertDroppedAndBorrowed(lines, module);
            var text = BslMethodRecovery.scan(lines);
            assertNull(text.find("tARGET")); //$NON-NLS-1$
            String unbounded = text.unbounded("tARGET", "Module.bsl"); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(unbounded, unbounded.startsWith("Method 'Target' in Module.bsl is declared in saved source at " //$NON-NLS-1$
                + "line 5, but its bounds cannot be read: EDT's model does not provide it, and the module has ")); //$NON-NLS-1$
            assertQuotesNoSource(unbounded);
            assertTrue(unbounded, unbounded.endsWith(", or fix the syntax error that keeps the method out of EDT's model.")); //$NON-NLS-1$
            assertNull(text.unbounded("Missing", "Module.bsl")); //$NON-NLS-1$ //$NON-NLS-2$

            String analysis = BslMethodRecovery.missingMethodInScan(module, "Module.bsl", "Target", text); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(analysis, analysis.startsWith(unbounded + "\n\n**Available methods**")); //$NON-NLS-1$
            assertFalse(analysis, analysis.contains("5-8")); //$NON-NLS-1$
            assertQuotesNoSource(analysis);
            assertFalse(analysis, analysis.contains("not found")); //$NON-NLS-1$
        }
    }

    @Test
    public void aTerminatorInsideALiteralOrCommentStillLetsTheTextCorrectAnEarlyModelEnd()
    {
        List<String> english = List.of("Procedure Target()", "\tX = \"EndProcedure Procedure Other()\";", //$NON-NLS-1$ //$NON-NLS-2$
            "\t// EndProcedure", "EndProcedure"); //$NON-NLS-1$ //$NON-NLS-2$
        for (List<String> lines : List.of(english, russian(english)))
        {
            assertNull(BslModuleUtils.unaddressable(lines));
            var text = BslMethodRecovery.scan(lines);
            assertEquals(3, text.correctedSpan(true, "Target", 1, 2).endLine); //$NON-NLS-1$
            assertNull(text.correctedSpan(true, "Target", 1, 4)); //$NON-NLS-1$
        }
    }

    @Test
    public void theLastStatementNeedsNoSemicolonButAResourceWithoutDiagnosticsProvesNothing() throws Exception
    {
        List<String> english = List.of("Procedure Target()", "\tX = 1", "EndProcedure"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        for (List<String> lines : List.of(english, russian(english)))
        {
            var resource = (org.eclipse.xtext.resource.XtextResource)BslTestModules.parse(lines).eResource();
            assertTrue(resource.getParseResult().hasSyntaxErrors());
            assertNull(BslMethodRecovery.parseGap(resource));

            resource.setValidationDisabled(true);
            resource.reparse(String.join("\n", lines)); //$NON-NLS-1$
            assertEquals(3, BslMethodRecovery.parseGap(resource).syntax().line());
        }
        assertNull(BslMethodRecovery.parseGap(new org.eclipse.emf.ecore.resource.impl.ResourceImpl()).syntax());
    }

    @Test
    public void aMethodWithoutItsTerminatorStaysIncomplete()
    {
        for (List<String> lines : List.of(
            List.of("Function Broken(State)", "\tReturn State", "\t#Insert", "\tOR True;", "\t#EndInsert"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            List.of("\u0424\u0443\u043D\u043A\u0446\u0438\u044F \u0421\u043B\u043E\u043C\u0430\u043D\u0430()", //$NON-NLS-1$
                "\t\u0412\u043E\u0437\u0432\u0440\u0430\u0442 1;", "\u041A\u043E\u043D\u0435\u0446\u041F\u0440\u043E\u0446\u0435\u0434\u0443\u0440\u044B"))) //$NON-NLS-1$ //$NON-NLS-2$
        {
            var text = BslMethodRecovery.scan(lines);
            var span = text.spans().get(0);
            assertFalse(span.complete);
            assertNull(text.correctedSpan(true, span.name, 1, 2));
        }
    }

    /** A no-break space is whitespace in BSL: the annotation keeps its name, argument and interception. */
    @Test
    public void annotationsTakeANoBreakSpaceAsWhitespace()
    {
        for (String name : List.of("Before", "\u041F\u0435\u0440\u0435\u0434")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            var text = BslMethodRecovery.scan(List.of("\u00A0&\u00A0" + name + "\u00A0(\u00A0\"Base\"\u00A0)", //$NON-NLS-1$ //$NON-NLS-2$
                "Procedure Ext_Base()", "EndProcedure")); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals(List.of(new BslMethodRecovery.Annotation(name, "Base", true)), //$NON-NLS-1$
                text.annotations(text.spans().get(0)));
        }
    }

    @Test
    public void annotationsAndSignaturesReadFromSavedText()
    {
        var text = BslMethodRecovery.scan(BslTestModules.ENGLISH_MARKERS);
        var first = text.spans().get(0);
        assertEquals(List.of(new BslMethodRecovery.Annotation("ChangeAndValidate", "IsDone", true)), //$NON-NLS-1$ //$NON-NLS-2$
            text.annotations(first));
        assertEquals("Function Ext_IsDone(State)", text.signature(first)); //$NON-NLS-1$
        assertEquals(new BslMethodRecovery.Annotation("After", "Write", true), text.annotations(text.spans().get(3)).get(0)); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Procedure NoMarkers() Export", text.signature(text.spans().get(4))); //$NON-NLS-1$
        assertTrue(text.annotations(text.spans().get(4)).isEmpty());

        var russian = BslMethodRecovery.scan(BslTestModules.RUSSIAN_MARKERS);
        var annotation = russian.annotations(russian.spans().get(0)).get(0);
        assertEquals("\u0418\u0437\u043C\u0435\u043D\u0435\u043D\u0438\u0435\u0418\u041A\u043E\u043D\u0442\u0440\u043E\u043B\u044C", annotation.name()); //$NON-NLS-1$
        assertEquals("\u042D\u0442\u043E\u0417\u0430\u0432\u0435\u0440\u0448\u0435\u043D", annotation.value()); //$NON-NLS-1$
        assertTrue(annotation.interception());
        assertEquals(BslTestModules.RUSSIAN_MARKERS.get(44), russian.signature(russian.spans().get(4)));

        var other = BslMethodRecovery.scan(List.of("&AtServer", "&Around(\"Base\")", "Async Function Build(Val Text = \"a  b\", // note", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "\tDate = '20200101') // tail", "\tExport", "EndFunction")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        var span = other.spans().get(0);
        assertEquals("Async Function Build(Val Text = \"a  b\", Date = '20200101') Export", other.signature(span)); //$NON-NLS-1$
        assertEquals(List.of(new BslMethodRecovery.Annotation("AtServer", null, false), //$NON-NLS-1$
            new BslMethodRecovery.Annotation("Around", "Base", true)), other.annotations(span)); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(0, other.firstCodeLine(span));
        assertNull(BslMethodRecovery.scan(List.of("Procedure Open(A,", "EndProcedure")).signature( //$NON-NLS-1$ //$NON-NLS-2$
            BslMethodRecovery.scan(List.of("Procedure Open(A,", "EndProcedure")).spans().get(0))); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void anExtensionMarkerInsideAMultiLineLiteralKeepsTheLiteralOpen()
    {
        for (List<String> lines : List.of(BslTestModules.RUSSIAN_MARKERS, BslTestModules.ENGLISH_MARKERS))
        {
            List<String> masked = BslSyntaxChecker.maskLiteralsAndComments(lines);
            // The look-alike terminator in the continuation after the marker stays masked.
            assertFalse(masked.get(30), masked.get(30).matches(".*[\\p{L}].*")); //$NON-NLS-1$
            assertTrue(BslSyntaxChecker.check(lines).getErrors().toString(), BslSyntaxChecker.check(lines).isValid());
        }
    }
}
