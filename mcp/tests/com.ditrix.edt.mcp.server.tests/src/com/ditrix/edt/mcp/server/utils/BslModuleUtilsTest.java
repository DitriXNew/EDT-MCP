/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Path;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.resource.URIConverter;
import org.junit.Test;

/**
 * Tests for the pure, static doc-comment boundary helpers in
 * {@link BslModuleUtils}.
 * <p>
 * The unified policy is ADJACENCY: a documentation comment must be contiguous
 * and immediately precede the declaration; the first blank line (or any
 * non-comment line) ends the doc block.
 */
public class BslModuleUtilsTest
{
    // ========== findDocCommentStartLine ==========

    @Test
    public void testStartLineCommentImmediatelyAboveIsIncluded()
    {
        List<String> lines = List.of(
            "// Doc line",                  // 1 //$NON-NLS-1$
            "Procedure A() EndProcedure");  // 2 //$NON-NLS-1$
        // declaration on line 2 → comment block starts at line 1
        assertEquals(1, BslPreamble.findDocCommentStartLine(lines, 2));
    }

    @Test
    public void testStartLineBlankLineSeparatesCommentIsExcluded()
    {
        List<String> lines = List.of(
            "// Doc line",                  // 1 //$NON-NLS-1$
            "",                             // 2 (blank) //$NON-NLS-1$
            "Procedure A() EndProcedure");  // 3 //$NON-NLS-1$
        // blank line ends the block → no adjacent comment → returns declaration line
        assertEquals(3, BslPreamble.findDocCommentStartLine(lines, 3));
    }

    @Test
    public void testStartLineMultipleContiguousCommentLines()
    {
        List<String> lines = List.of(
            "// Line one",                  // 1 //$NON-NLS-1$
            "// Line two",                  // 2 //$NON-NLS-1$
            "// Line three",                // 3 //$NON-NLS-1$
            "Procedure A() EndProcedure");  // 4 //$NON-NLS-1$
        assertEquals(1, BslPreamble.findDocCommentStartLine(lines, 4));
    }

    @Test
    public void testStartLineBlankInMiddleOfBlockKeepsOnlyContiguousPart()
    {
        List<String> lines = List.of(
            "// Far away",                  // 1 //$NON-NLS-1$
            "",                             // 2 (blank breaks the block) //$NON-NLS-1$
            "// Near one",                  // 3 //$NON-NLS-1$
            "// Near two",                  // 4 //$NON-NLS-1$
            "Procedure A() EndProcedure");  // 5 //$NON-NLS-1$
        // only the part contiguous to the declaration (lines 3-4) counts
        assertEquals(3, BslPreamble.findDocCommentStartLine(lines, 5));
    }

    @Test
    public void testStartLineNoCommentReturnsDeclarationLine()
    {
        List<String> lines = List.of(
            "Procedure Before() EndProcedure", // 1 //$NON-NLS-1$
            "Procedure A() EndProcedure");      // 2 //$NON-NLS-1$
        assertEquals(2, BslPreamble.findDocCommentStartLine(lines, 2));
    }

    @Test
    public void testStartLineDeclarationAtLineOneReturnsDeclarationLine()
    {
        List<String> lines = List.of(
            "Procedure A() EndProcedure");  // 1 //$NON-NLS-1$
        assertEquals(1, BslPreamble.findDocCommentStartLine(lines, 1));
    }

    @Test
    public void testStartLineNullSourceReturnsDeclarationLine()
    {
        assertEquals(5, BslPreamble.findDocCommentStartLine(null, 5));
    }

    @Test
    public void testStartLineIndentedCommentIsTrimmedThenMatched()
    {
        List<String> lines = List.of(
            "    // Indented doc",          // 1 (leading whitespace) //$NON-NLS-1$
            "Procedure A() EndProcedure");  // 2 //$NON-NLS-1$
        assertEquals(1, BslPreamble.findDocCommentStartLine(lines, 2));
    }

    // ========== extractDocCommentText ==========

    @Test
    public void testExtractTextSingleCommentStripsSlashesAndSpace()
    {
        List<String> lines = List.of(
            "// Hello world",               // 1 //$NON-NLS-1$
            "Procedure A() EndProcedure");  // 2 //$NON-NLS-1$
        assertEquals("Hello world", BslPreamble.extractDocCommentText(lines, 2));
    }

    @Test
    public void testExtractTextMultiLineJoinsWithSingleSpace()
    {
        List<String> lines = List.of(
            "// Line one",                  // 1 //$NON-NLS-1$
            "// Line two",                  // 2 //$NON-NLS-1$
            "Procedure A() EndProcedure");  // 3 //$NON-NLS-1$
        assertEquals("Line one Line two", BslPreamble.extractDocCommentText(lines, 3));
    }

    @Test
    public void testExtractTextBlankSeparatedCommentIsNull()
    {
        List<String> lines = List.of(
            "// Doc line",                  // 1 //$NON-NLS-1$
            "",                             // 2 (blank) //$NON-NLS-1$
            "Procedure A() EndProcedure");  // 3 //$NON-NLS-1$
        assertNull(BslPreamble.extractDocCommentText(lines, 3));
    }

    @Test
    public void testExtractTextBlankInMiddleKeepsOnlyContiguousPart()
    {
        List<String> lines = List.of(
            "// Far away",                  // 1 //$NON-NLS-1$
            "",                             // 2 (blank) //$NON-NLS-1$
            "// Near one",                  // 3 //$NON-NLS-1$
            "// Near two",                  // 4 //$NON-NLS-1$
            "Procedure A() EndProcedure");  // 5 //$NON-NLS-1$
        assertEquals("Near one Near two", BslPreamble.extractDocCommentText(lines, 5));
    }

    @Test
    public void testExtractTextNoCommentIsNull()
    {
        List<String> lines = List.of(
            "Procedure A() EndProcedure");  // 1 //$NON-NLS-1$
        assertNull(BslPreamble.extractDocCommentText(lines, 1));
    }

    @Test
    public void testExtractTextCommentWithoutLeadingSpacePreserved()
    {
        List<String> lines = List.of(
            "//NoSpace",                    // 1 //$NON-NLS-1$
            "Procedure A() EndProcedure");  // 2 //$NON-NLS-1$
        // only the "//" is stripped; no optional space to drop
        assertEquals("NoSpace", BslPreamble.extractDocCommentText(lines, 2));
    }

    @Test
    public void testExtractTextNullSourceIsNull()
    {
        assertNull(BslPreamble.extractDocCommentText(null, 5));
    }

    @Test
    public void testExtractTextDeclarationAtLineOneIsNull()
    {
        // declarationLine1Based <= 1 → findDocCommentStartLine returns the line
        // itself, so there is no preceding comment block to extract
        List<String> lines = List.of(
            "// Doc above nothing",          // 1 //$NON-NLS-1$
            "Procedure A() EndProcedure");   // 2 //$NON-NLS-1$
        assertNull(BslPreamble.extractDocCommentText(lines, 1));
    }

    @Test
    public void testExtractTextTrailingSlashesAreKeptAfterFirstTwo()
    {
        // only the first "//" is stripped; an inner "//" stays in the text
        List<String> lines = List.of(
            "// see http://example",         // 1 //$NON-NLS-1$
            "Procedure A() EndProcedure");   // 2 //$NON-NLS-1$
        assertEquals("see http://example", BslPreamble.extractDocCommentText(lines, 2)); //$NON-NLS-1$
    }

    @Test
    public void testExtractTextEmptyCommentLineYieldsEmptyToken()
    {
        // a bare "//" with nothing after it contributes an empty token joined by space
        List<String> lines = List.of(
            "// First",                      // 1 //$NON-NLS-1$
            "//",                            // 2 (empty comment body) //$NON-NLS-1$
            "// Third",                      // 3 //$NON-NLS-1$
            "Procedure A() EndProcedure");   // 4 //$NON-NLS-1$
        assertEquals("First  Third", BslPreamble.extractDocCommentText(lines, 4)); //$NON-NLS-1$
    }

    // ========== findDocCommentStartLine — boundary branches ==========

    @Test
    public void testStartLineDeclarationLineZeroReturnedAsIs()
    {
        // declarationLine1Based <= 1 short-circuits and returns the input unchanged
        List<String> lines = List.of(
            "// Doc line",                  // 1 //$NON-NLS-1$
            "Procedure A() EndProcedure");  // 2 //$NON-NLS-1$
        assertEquals(0, BslPreamble.findDocCommentStartLine(lines, 0));
    }

    @Test
    public void testStartLineNegativeDeclarationLineReturnedAsIs()
    {
        assertEquals(-3, BslPreamble.findDocCommentStartLine(null, -3));
    }

    @Test
    public void testStartLineNonCommentLineImmediatelyAboveExcluded()
    {
        // the line above the declaration is code, not a comment → block is empty
        List<String> lines = List.of(
            "// distant doc",               // 1 //$NON-NLS-1$
            "Var Counter;",                 // 2 (code, breaks adjacency) //$NON-NLS-1$
            "Procedure A() EndProcedure");  // 3 //$NON-NLS-1$
        assertEquals(3, BslPreamble.findDocCommentStartLine(lines, 3));
    }

    // ========== findMethodViaText / buildTextMethodNotFoundResponse ==========

    @Test
    public void testMethodEndPatternRequiresKeywordBoundary()
    {
        assertTrue(BslModuleUtils.METHOD_END_PATTERN.matcher("EndProcedure;").find()); //$NON-NLS-1$
        assertTrue(BslModuleUtils.METHOD_END_PATTERN.matcher(
            "\u041a\u043e\u043d\u0435\u0446\u0424\u0443\u043d\u043a\u0446\u0438\u0438 // done").find()); //$NON-NLS-1$
        assertFalse(BslModuleUtils.METHOD_END_PATTERN.matcher("EndProcedureResult = 1;").find()); //$NON-NLS-1$
        assertFalse(BslModuleUtils.METHOD_END_PATTERN.matcher("EndFunctionValue = 1;").find()); //$NON-NLS-1$
        assertFalse(BslModuleUtils.METHOD_END_PATTERN.matcher(
            "\u041a\u043e\u043d\u0435\u0446\u041f\u0440\u043e\u0446\u0435\u0434\u0443\u0440\u044b\u0420\u0435\u0437\u0443\u043b\u044c\u0442\u0430\u0442 = 1;").find()); //$NON-NLS-1$
        assertFalse(BslModuleUtils.METHOD_END_PATTERN.matcher(
            "\u041a\u043e\u043d\u0435\u0446\u0424\u0443\u043d\u043a\u0446\u0438\u0438\u0417\u043d\u0430\u0447\u0435\u043d\u0438\u0435 = 1;").find()); //$NON-NLS-1$
    }

    @Test
    public void testTerminatorMustOwnItsWholeLine()
    {
        assertTrue(BslModuleUtils.isMethodTerminatorLine(
            "EndProcedure", BslModuleUtils.PROCEDURE_END_PATTERN)); //$NON-NLS-1$
        assertTrue(BslModuleUtils.isMethodTerminatorLine(
            "\tEndProcedure;", BslModuleUtils.PROCEDURE_END_PATTERN)); //$NON-NLS-1$
        assertTrue(BslModuleUtils.isMethodTerminatorLine(
            "EndProcedure // done", BslModuleUtils.PROCEDURE_END_PATTERN)); //$NON-NLS-1$
        assertTrue(BslModuleUtils.isMethodTerminatorLine(
            "\u041a\u043e\u043d\u0435\u0446\u0424\u0443\u043d\u043a\u0446\u0438\u0438 // done", //$NON-NLS-1$
            BslModuleUtils.FUNCTION_END_PATTERN));
        // BSL puts module-level statements after the methods, so this line is valid code in
        // which the terminator does NOT end the line - and a whole-line span would carry it.
        assertFalse(BslModuleUtils.isMethodTerminatorLine(
            "EndProcedure; ModuleValue = DangerousCall();", //$NON-NLS-1$
            BslModuleUtils.PROCEDURE_END_PATTERN));
        assertFalse(BslModuleUtils.isMethodTerminatorLine(
            "EndProcedureResult = 1;", BslModuleUtils.PROCEDURE_END_PATTERN)); //$NON-NLS-1$
        assertFalse(BslModuleUtils.isMethodTerminatorLine(
            null, BslModuleUtils.PROCEDURE_END_PATTERN));
    }

    @Test
    public void testMethodSpanStopsAtTheNextDeclaration()
    {
        List<String> lines = List.of(
            "Procedure Target()", //$NON-NLS-1$
            "// Other documentation", //$NON-NLS-1$
            "Procedure Other()", //$NON-NLS-1$
            "EndProcedure"); //$NON-NLS-1$

        List<BslModuleUtils.MethodSpan> spans = BslModuleUtils.findMethodSpansViaText(lines);
        assertEquals(2, spans.size());
        assertFalse("an unterminated method must not borrow the next method's terminator", //$NON-NLS-1$
            spans.get(0).complete);
        assertEquals(1, spans.get(0).endLine);
        assertTrue(spans.get(1).complete);
        assertEquals(1, spans.get(1).startLine);
        assertEquals(3, spans.get(1).endLine);
    }

    @Test
    public void testAnnotationSeparatedByBlankLineStaysWithTheDeclaration()
    {
        // Whitespace is a hidden terminal in the BSL grammar and Procedure carries its
        // pragmas directly, so the directive still binds across the blank line.
        List<String> lines = List.of(
            "&AtClient", //$NON-NLS-1$
            "", //$NON-NLS-1$
            "Procedure Target()", //$NON-NLS-1$
            "EndProcedure"); //$NON-NLS-1$

        assertEquals(0, BslModuleUtils.findMethodSpansViaText(lines).get(0).startLine);
    }

    /**
     * Comments are hidden trivia too, so a comment between the directive and the blank line does
     * not detach the directive either: the whole group belongs to the declaration below it.
     */
    @Test
    public void testAnnotationAboveACommentAndABlankLineIsStillOwned()
    {
        List<String> lines = List.of(
            "&AtClient", //$NON-NLS-1$
            "// explanation", //$NON-NLS-1$
            "", //$NON-NLS-1$
            "Procedure Target()", //$NON-NLS-1$
            "EndProcedure"); //$NON-NLS-1$

        assertEquals(0, BslModuleUtils.findMethodSpansViaText(lines).get(0).startLine);
    }

    /**
     * Crossing a blank line reaches the ANNOTATION, not everything above it: a comment on the far
     * side of the blank reads as the previous method's trailing note just as easily, and claiming
     * it would let replaceMethod delete somebody else's line.
     */
    @Test
    public void testACommentAboveACrossedAnnotationIsNotClaimed()
    {
        List<String> lines = List.of(
            "// footer for the previous method", //$NON-NLS-1$
            "&AtClient", //$NON-NLS-1$
            "// explanation", //$NON-NLS-1$
            "", //$NON-NLS-1$
            "Procedure Target()", //$NON-NLS-1$
            "EndProcedure"); //$NON-NLS-1$

        assertEquals(1, BslModuleUtils.findMethodSpansViaText(lines).get(0).startLine);
    }

    /**
     * A declaration whose opening parenthesis sits on the NEXT line is real BSL (the newline is
     * hidden) and this whole-line scanner can neither locate nor bound it. It is therefore
     * DETECTED so the caller can refuse, rather than guessed at - guessing produced a span that
     * ran through the hidden method and a duplicate-name check that could not see it.
     */
    /**
     * The false refusal this closes: a member call split after its dot puts a reserved word
     * alone on a line, and the rule used to read that as a nameless declaration and refuse the
     * whole module. A declaration only counts as unaddressable when it names something.
     */
    /**
     * The mirror of the member-name exemption: a NUMERIC literal ends in a dot too, and reading
     * that as a member access would suppress the real terminator on the next line - the span
     * would then run to a later closer and a replace would delete everything in between.
     */
    @Test
    public void testADotEndingANumberDoesNotSuppressTheTerminator()
    {
        List<String> lines = List.of(
            "Procedure Target()", //$NON-NLS-1$
            "\tValue = 1.", //$NON-NLS-1$
            "EndProcedure", //$NON-NLS-1$
            "ModuleValue = Call();", //$NON-NLS-1$
            "EndProcedure"); //$NON-NLS-1$

        BslModuleUtils.MethodSpan span = BslModuleUtils.findMethodSpansViaText(lines).get(0);
        assertTrue(span.complete);
        assertEquals("the method must end at ITS terminator, not a later one", 2, span.endLine); //$NON-NLS-1$
    }

    /**
     * A whole method on one physical line is legal and equally unaddressable by a whole-line
     * scanner - the closer cannot be seen by a matcher that reads terminators at line start - so
     * it is named and refused rather than silently borrowing a later terminator.
     */
    @Test
    public void testAMethodWrittenOnOneLineIsReportedAsUnaddressable()
    {
        assertEquals(0, BslModuleUtils.unaddressableDeclarationLine(List.of(
            "Procedure Target() EndProcedure Procedure Other()", //$NON-NLS-1$
            "EndProcedure"))); //$NON-NLS-1$
    }
    /**
     * Every line rule reads text with literals and comments masked, so a keyword inside a DEFAULT
     * VALUE is not code: this declaration is ordinary and must not make the module unaddressable.
     */
    /**
     * A literal continues onto the next physical line only through a leading "|", so a quote left
     * open by BROKEN source must not keep masking the code underneath it - otherwise the mask
     * hides the method's own terminator and the span runs on to an unrelated one.
     */
    @Test
    public void testAnUnterminatedStringDoesNotMaskTheTerminatorBelowIt()
    {
        List<String> lines = List.of(
            "Procedure Target()", //$NON-NLS-1$
            "\tValue = \"broken", //$NON-NLS-1$
            "EndProcedure", //$NON-NLS-1$
            "ModuleValue = \"also broken", //$NON-NLS-1$
            "EndProcedure"); //$NON-NLS-1$

        BslModuleUtils.MethodSpan span = BslModuleUtils.findMethodSpansViaText(lines).get(0);
        assertTrue(span.complete);
        assertEquals("the method must end at its OWN terminator", 2, span.endLine); //$NON-NLS-1$
    }
    /**
     * A multi-line literal is lexed as a "-opened part and |-continued parts, with whitespace and
     * comments hidden BETWEEN them - so a blank line inside one does not end it. Resetting the
     * mask there exposed the continuation as code, and "Object." on it then suppressed the
     * method's real terminator.
     */
    @Test
    public void testABlankLineInsideAMultiLineLiteralDoesNotEndIt()
    {
        List<String> lines = List.of(
            "Procedure Target()", //$NON-NLS-1$
            "\tText = \"first", //$NON-NLS-1$
            "", //$NON-NLS-1$
            "|Object.\";", //$NON-NLS-1$
            "EndProcedure"); //$NON-NLS-1$

        BslModuleUtils.MethodSpan span = BslModuleUtils.findMethodSpansViaText(lines).get(0);
        assertTrue("the literal continues across the blank line, so the terminator is real", //$NON-NLS-1$
            span.complete);
        assertEquals(4, span.endLine);
    }

    /**
     * A declaration sharing its line with its pragma is legal and invisible to a scan anchored on
     * the keyword at line start - invisible to the span search AND to the duplicate-name check -
     * so it is reported unaddressable instead of being silently skipped.
     */
    /**
     * A comment hidden between two parts of a literal may itself contain a quote. Lexing it would
     * close the literal early, after which the REAL closing quote reads as an opener and the code
     * following it vanishes from the mask - taking a method terminator with it.
     */
    @Test
    public void testAQuoteInsideTriviaDoesNotCloseTheLiteral()
    {
        List<String> lines = List.of(
            "Procedure Target()", //$NON-NLS-1$
            "\tText = \"first", //$NON-NLS-1$
            "\t// comment with a \" quote", //$NON-NLS-1$
            "|last\";", //$NON-NLS-1$
            "\tValue = 1;", //$NON-NLS-1$
            "EndProcedure"); //$NON-NLS-1$

        BslModuleUtils.MethodSpan span = BslModuleUtils.findMethodSpansViaText(lines).get(0);
        assertTrue("the code after the literal must stay visible", span.complete); //$NON-NLS-1$
        assertEquals(5, span.endLine);
    }

    /** The grammar allows a RUN of pragmas, and a run hides a declaration just as well as one. */
    @Test
    public void testSeveralPragmasOnTheDeclarationLineAreAlsoUnaddressable()
    {
        assertEquals(0, BslModuleUtils.unaddressableDeclarationLine(List.of(
            "&AtClient &Deprecated Procedure Added()", //$NON-NLS-1$
            "EndProcedure"))); //$NON-NLS-1$
    }
    /** BSL takes a no-break space for whitespace, so it separates a pragma from the keyword as well. */
    @Test
    public void testAPragmaSeparatedByANoBreakSpaceIsAlsoUnaddressable()
    {
        BslModuleUtils.Unaddressable found = BslModuleUtils.unaddressable(List.of(
            "&AtClient\u00A0Procedure Added()", //$NON-NLS-1$
            "EndProcedure")); //$NON-NLS-1$
        assertEquals(0, found.line);
        assertEquals("refused for what it is", "a pragma sharing its line with the declaration", found.what); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testAPragmaOnTheDeclarationLineIsReportedAsUnaddressable()
    {
        assertEquals(0, BslModuleUtils.unaddressableDeclarationLine(List.of(
            "&AtClient Procedure Added()", //$NON-NLS-1$
            "EndProcedure"))); //$NON-NLS-1$
    }

    /** The mirror: a pragma on its OWN line is ordinary and stays addressable. */
    @Test
    public void testAPragmaOnItsOwnLineStaysAddressable()
    {
        assertEquals(-1, BslModuleUtils.unaddressableDeclarationLine(List.of(
            "&AtClient", //$NON-NLS-1$
            "Procedure Added()", //$NON-NLS-1$
            "EndProcedure"))); //$NON-NLS-1$
    }
    @Test
    public void testATerminatorWordInsideADefaultValueIsNotCode()
    {
        List<String> lines = List.of(
            "Procedure Target(Mode = \"EndProcedure\")", //$NON-NLS-1$
            "\tValue = 1;", //$NON-NLS-1$
            "EndProcedure"); //$NON-NLS-1$

        assertEquals(-1, BslModuleUtils.unaddressableDeclarationLine(lines));
        BslModuleUtils.MethodSpan span = BslModuleUtils.findMethodSpansViaText(lines).get(0);
        assertTrue("a literal must not end the method early", span.complete); //$NON-NLS-1$
        assertEquals(2, span.endLine);
    }

    /**
     * The mirror: masking must not HIDE a split declaration either. A trailing comment after the
     * name used to defeat the end-of-line requirement, leaving the method invisible to the
     * duplicate-name check.
     */
    @Test
    public void testACommentAfterASplitDeclarationNameStillCounts()
    {
        assertEquals(0, BslModuleUtils.unaddressableDeclarationLine(List.of(
            "Procedure Added // explanation", //$NON-NLS-1$
            "()", //$NON-NLS-1$
            "EndProcedure"))); //$NON-NLS-1$
    }

    /**
     * An identifier may end in a DIGIT, and the member-access test judges the token by its first
     * character rather than its last - otherwise "Object1." looked like a numeric literal and the
     * reserved word on the next line was taken for the method end.
     */
    @Test
    public void testAMemberAccessBaseEndingInADigitIsStillAMemberAccess()
    {
        List<String> lines = List.of(
            "Procedure Target()", //$NON-NLS-1$
            "\tValue = Object1.", //$NON-NLS-1$
            "\t\tEndProcedure;", //$NON-NLS-1$
            "\tOther = 2;", //$NON-NLS-1$
            "EndProcedure"); //$NON-NLS-1$

        BslModuleUtils.MethodSpan span = BslModuleUtils.findMethodSpansViaText(lines).get(0);
        assertTrue(span.complete);
        assertEquals(4, span.endLine);
    }

    /**
     * Hidden whitespace includes a blank line, so an async modifier separated from its
     * declaration still belongs to it - inserting between them would make the target
     * synchronous and hand the modifier to the inserted method.
     */
    @Test
    public void testABareAsyncModifierBindsAcrossABlankLine()
    {
        List<String> lines = List.of(
            "Async", //$NON-NLS-1$
            "", //$NON-NLS-1$
            "Procedure Target()", //$NON-NLS-1$
            "EndProcedure"); //$NON-NLS-1$

        assertEquals(0, BslModuleUtils.findMethodSpansViaText(lines).get(0).startLine);
    }
    @Test
    public void testASplitMemberCallIsNotAnUnaddressableDeclaration()
    {
        assertEquals(-1, BslModuleUtils.unaddressableDeclarationLine(List.of(
            "Procedure Target()", //$NON-NLS-1$
            "\tValue = Object.", //$NON-NLS-1$
            "\t\tFunction;", //$NON-NLS-1$
            "EndProcedure"))); //$NON-NLS-1$
    }

    /**
     * A terminator keyword is a legal MEMBER name too, so "Object." on one line and
     * "EndProcedure" on the next is one expression - the method continues to its real end. The
     * exemption is safe HERE, unlike on the declaration side: a terminator missed by mistake
     * leaves the span incomplete, which is a refusal, never a shorter splice.
     */
    @Test
    public void testATerminatorKeywordUsedAsAMemberNameDoesNotEndTheMethod()
    {
        List<String> lines = List.of(
            "Procedure Target()", //$NON-NLS-1$
            "\tValue = Object.", //$NON-NLS-1$
            "\t\tEndProcedure;", //$NON-NLS-1$
            "\tOther = 2;", //$NON-NLS-1$
            "EndProcedure"); //$NON-NLS-1$

        BslModuleUtils.MethodSpan span = BslModuleUtils.findMethodSpansViaText(lines).get(0);
        assertTrue("the member name must not be taken for the method end", span.complete); //$NON-NLS-1$
        assertEquals(4, span.endLine);
    }

    /**
     * A bare async modifier belongs to the declaration below it: replacing the method without it
     * would leave the modifier behind, bound to whatever is written in its place.
     */
    @Test
    public void testABareAsyncModifierLineIsPartOfTheMethod()
    {
        List<String> lines = List.of(
            "Async", //$NON-NLS-1$
            "Procedure Target()", //$NON-NLS-1$
            "EndProcedure"); //$NON-NLS-1$

        assertEquals(0, BslModuleUtils.findMethodSpansViaText(lines).get(0).startLine);
    }
    @Test
    public void testADeclarationSplitAcrossLinesIsReportedAsUnaddressable()
    {
        List<String> lines = List.of(
            "Procedure Target()", //$NON-NLS-1$
            "Procedure Other", //$NON-NLS-1$
            "()", //$NON-NLS-1$
            "EndProcedure"); //$NON-NLS-1$

        assertEquals(1, BslModuleUtils.unaddressableDeclarationLine(lines));
    }

    /**
     * The mirror: ordinary code must not be mistaken for one. A member access split after its dot
     * opens a line with a reserved word (the grammar rule ExtName allows it), and a whole method
     * on one line is addressable - neither is a hidden declaration.
     */
    @Test
    public void testOrdinaryLinesAreNotReportedAsUnaddressableDeclarations()
    {
        assertEquals(-1, BslModuleUtils.unaddressableDeclarationLine(List.of(
            "Procedure Target()", //$NON-NLS-1$
            "	Value = Object.", //$NON-NLS-1$
            "		Function();", //$NON-NLS-1$
            "EndProcedure"))); //$NON-NLS-1$
        assertEquals(-1, BslModuleUtils.unaddressableDeclarationLine(List.of(
            "Function Value() Export", //$NON-NLS-1$
            "	Return 1;", //$NON-NLS-1$
            "EndFunction"))); //$NON-NLS-1$
    }
    @Test
    public void testBlankLineStillDetachesACommentBlock()
    {
        List<String> lines = List.of(
            "// detached documentation", //$NON-NLS-1$
            "", //$NON-NLS-1$
            "Procedure Target()", //$NON-NLS-1$
            "EndProcedure"); //$NON-NLS-1$

        assertEquals(2, BslModuleUtils.findMethodSpansViaText(lines).get(0).startLine);
    }

    @Test
    public void testBlankRunOverCodeDoesNotExtendThePreamble()
    {
        List<String> lines = List.of(
            "ModuleValue = 1;", //$NON-NLS-1$
            "", //$NON-NLS-1$
            "Procedure Target()", //$NON-NLS-1$
            "EndProcedure"); //$NON-NLS-1$

        assertEquals(2, BslModuleUtils.findMethodSpansViaText(lines).get(0).startLine);
    }

    @Test
    public void testMethodSpanIncludesContiguousDocCommentAndAnnotations()
    {
        List<String> lines = List.of(
            "// unrelated", //$NON-NLS-1$
            "", //$NON-NLS-1$
            "// owned documentation", //$NON-NLS-1$
            "&AtClient", //$NON-NLS-1$
            "&Before(\"Base\")", //$NON-NLS-1$
            "Procedure Target()", //$NON-NLS-1$
            "EndProcedure"); //$NON-NLS-1$

        List<BslModuleUtils.MethodSpan> spans = BslModuleUtils.findMethodSpansViaText(lines);
        assertEquals(1, spans.size());
        BslModuleUtils.MethodSpan span = spans.get(0);
        assertEquals(2, span.startLine);
        assertEquals(5, span.declarationLine);
        assertEquals(6, span.endLine);
        assertTrue(span.complete);
    }

    @Test
    public void testMethodSpanDoesNotStopAtTerminatorPrefixIdentifier()
    {
        List<String> lines = List.of(
            "Procedure Target()", //$NON-NLS-1$
            "EndProcedureResult = 1;", //$NON-NLS-1$
            "StillInside = 2;", //$NON-NLS-1$
            "EndProcedure"); //$NON-NLS-1$

        BslModuleUtils.MethodSpan span = BslModuleUtils.findMethodSpansViaText(lines).get(0);
        assertTrue(span.complete);
        assertEquals(3, span.endLine);
    }

    @Test
    public void testMethodSpanReportsMissingRealTerminator()
    {
        List<String> lines = List.of(
            "Procedure Target()", //$NON-NLS-1$
            "EndProcedureResult = 1;"); //$NON-NLS-1$

        BslModuleUtils.MethodSpan span = BslModuleUtils.findMethodSpansViaText(lines).get(0);
        assertFalse(span.complete);
        assertEquals(1, span.endLine);
    }

    @Test
    public void testFindMethodViaTextLocatesFunctionWithDocComment()
    {
        List<String> lines = List.of(
            "Procedure Alpha()",            // 0 //$NON-NLS-1$
            "EndProcedure",                 // 1 //$NON-NLS-1$
            "",                             // 2 //$NON-NLS-1$
            "// Returns one.",              // 3 //$NON-NLS-1$
            "Function Beta() Export",       // 4 //$NON-NLS-1$
            "  Return 1;",                  // 5 //$NON-NLS-1$
            "EndFunction");                 // 6 //$NON-NLS-1$
        BslModuleUtils.TextMethod tm = BslModuleUtils.findMethodViaText(lines, "Beta"); //$NON-NLS-1$
        assertTrue(tm.found);
        assertTrue(tm.isFunction);
        assertEquals("Beta", tm.matchedName); //$NON-NLS-1$
        assertEquals(3, tm.startLine); // doc-comment at line 3 included (0-indexed)
        assertEquals(6, tm.endLine);   // EndFunction
        assertEquals(2, tm.allMethodNames.size());
    }

    @Test
    public void testFindMethodViaTextProcedureNoDocComment()
    {
        List<String> lines = List.of(
            "Procedure Alpha()",            // 0 //$NON-NLS-1$
            "EndProcedure");                // 1 //$NON-NLS-1$
        BslModuleUtils.TextMethod tm = BslModuleUtils.findMethodViaText(lines, "Alpha"); //$NON-NLS-1$
        assertTrue(tm.found);
        assertFalse(tm.isFunction);
        assertEquals(0, tm.startLine);
        assertEquals(1, tm.endLine);
    }

    @Test
    public void testFindMethodViaTextCaseInsensitive()
    {
        List<String> lines = List.of(
            "Procedure Alpha()",            //$NON-NLS-1$
            "EndProcedure");                //$NON-NLS-1$
        BslModuleUtils.TextMethod tm = BslModuleUtils.findMethodViaText(lines, "alpha"); //$NON-NLS-1$
        assertTrue(tm.found);
        assertEquals("Alpha", tm.matchedName); //$NON-NLS-1$
    }

    @Test
    public void testFindMethodViaTextNotFoundCollectsNames()
    {
        List<String> lines = List.of(
            "Procedure Alpha()",            //$NON-NLS-1$
            "EndProcedure",                 //$NON-NLS-1$
            "Function Beta()",              //$NON-NLS-1$
            "EndFunction");                 //$NON-NLS-1$
        BslModuleUtils.TextMethod tm = BslModuleUtils.findMethodViaText(lines, "Missing"); //$NON-NLS-1$
        assertFalse(tm.found);
        assertEquals(2, tm.allMethodNames.size());
        assertEquals("Alpha", tm.allMethodNames.get(0)); //$NON-NLS-1$
        assertEquals("Beta", tm.allMethodNames.get(1)); //$NON-NLS-1$
    }

    @Test
    public void testFindMethodViaTextUnterminatedClampsToLastLine()
    {
        List<String> lines = List.of(
            "Procedure Alpha()",            // 0 //$NON-NLS-1$
            "  DoSomething();");            // 1 (no EndProcedure) //$NON-NLS-1$
        BslModuleUtils.TextMethod tm = BslModuleUtils.findMethodViaText(lines, "Alpha"); //$NON-NLS-1$
        assertTrue(tm.found);
        assertEquals(1, tm.endLine);
    }

    @Test
    public void testFindMethodViaTextRussianKeywordsAndExportFunction()
    {
        // exercises the Cyrillic \u0424\u0443\u043d\u043a\u0446\u0438\u044f/\u041a\u043e\u043d\u0435\u0446\u0424\u0443\u043d\u043a\u0446\u0438\u0438 alternations and the Export flag
        List<String> lines = List.of(
            "\u0424\u0443\u043d\u043a\u0446\u0438\u044f \u0421\u0443\u043c\u043c\u0430(\u0410, \u0411) \u042d\u043a\u0441\u043f\u043e\u0440\u0442", // \u0424\u0443\u043d\u043a\u0446\u0438\u044f \u0421\u0443\u043c\u043c\u0430(\u0410, \u0411) \u042d\u043a\u0441\u043f\u043e\u0440\u0442 //$NON-NLS-1$
            "  \u0412\u043e\u0437\u0432\u0440\u0430\u0442 \u0410 + \u0411;", // \u0412\u043e\u0437\u0432\u0440\u0430\u0442 \u0410 + \u0411; //$NON-NLS-1$
            "\u041a\u043e\u043d\u0435\u0446\u0424\u0443\u043d\u043a\u0446\u0438\u0438"); // \u041a\u043e\u043d\u0435\u0446\u0424\u0443\u043d\u043a\u0446\u0438\u0438 //$NON-NLS-1$
        BslModuleUtils.TextMethod tm = BslModuleUtils.findMethodViaText(lines, "\u0421\u0443\u043c\u043c\u0430"); // \u0421\u0443\u043c\u043c\u0430 //$NON-NLS-1$
        assertTrue(tm.found);
        assertTrue(tm.isFunction);
        assertEquals("\u0421\u0443\u043c\u043c\u0430", tm.matchedName); // \u0421\u0443\u043c\u043c\u0430 //$NON-NLS-1$
        assertEquals(0, tm.startLine);
        assertEquals(2, tm.endLine);
    }

    @Test
    public void testFindMethodViaTextMatchesSecondMethodNotFirst()
    {
        // the requested method is the second declaration: startLine must point at it,
        // not at the first method, and only its own End* terminates the block
        List<String> lines = List.of(
            "Procedure Alpha()",            // 0 //$NON-NLS-1$
            "EndProcedure",                 // 1 //$NON-NLS-1$
            "Function Beta() Export",       // 2 //$NON-NLS-1$
            "  Return 1;",                  // 3 //$NON-NLS-1$
            "EndFunction");                 // 4 //$NON-NLS-1$
        BslModuleUtils.TextMethod tm = BslModuleUtils.findMethodViaText(lines, "Beta"); //$NON-NLS-1$
        assertTrue(tm.found);
        assertTrue(tm.isFunction);
        assertEquals(2, tm.startLine);
        assertEquals(4, tm.endLine);
        assertEquals(2, tm.allMethodNames.size());
    }

    @Test
    public void testFindMethodViaTextMultiContiguousDocCommentIncluded()
    {
        // a multi-line, blank-separated doc block: only the contiguous part is included
        List<String> lines = List.of(
            "// stray header",              // 0 //$NON-NLS-1$
            "",                             // 1 (blank breaks adjacency) //$NON-NLS-1$
            "// near one",                  // 2 //$NON-NLS-1$
            "// near two",                  // 3 //$NON-NLS-1$
            "Procedure Gamma()",            // 4 //$NON-NLS-1$
            "EndProcedure");                // 5 //$NON-NLS-1$
        BslModuleUtils.TextMethod tm = BslModuleUtils.findMethodViaText(lines, "Gamma"); //$NON-NLS-1$
        assertTrue(tm.found);
        assertFalse(tm.isFunction);
        assertEquals(2, tm.startLine); // contiguous doc block begins at line index 2
        assertEquals(5, tm.endLine);
    }

    @Test
    public void testFindMethodViaTextEmptyInputNotFoundEmptyNames()
    {
        BslModuleUtils.TextMethod tm = BslModuleUtils.findMethodViaText(List.of(), "Whatever"); //$NON-NLS-1$
        assertFalse(tm.found);
        assertEquals(-1, tm.startLine);
        assertEquals(-1, tm.endLine);
        assertNull(tm.matchedName);
        assertTrue(tm.allMethodNames.isEmpty());
    }

    @Test
    public void testBuildTextMethodNotFoundResponse()
    {
        String r = BslMethodDescription.buildTextMethodNotFoundResponse(
            "Foo", "CommonModules/X/Module.bsl", List.of("Alpha", "Beta")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertTrue(r.contains("Method 'Foo' not found in CommonModules/X/Module.bsl")); //$NON-NLS-1$
        assertTrue(r.contains("**Available methods** (2)")); //$NON-NLS-1$
        assertTrue(r.contains("- Alpha")); //$NON-NLS-1$
        assertTrue(r.contains("- Beta")); //$NON-NLS-1$
    }

    @Test
    public void testBuildTextMethodNotFoundResponseEmptyListReportsZero()
    {
        String r = BslMethodDescription.buildTextMethodNotFoundResponse(
            "Foo", "CommonModules/X/Module.bsl", List.of()); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(r.contains("Method 'Foo' not found in CommonModules/X/Module.bsl")); //$NON-NLS-1$
        assertTrue(r.contains("**Available methods** (0)")); //$NON-NLS-1$
        // no method bullets when the list is empty
        assertFalse(r.contains("\n- ")); //$NON-NLS-1$
    }

    @Test
    public void testSingleNameNotFoundTextIsByteIdenticalToTheHistoricalShape()
    {
        // read_method_source / go_to_definition clients match this text: pin it whole.
        assertEquals("Error: Method 'Foo' not found in CommonModules/X/Module.bsl\n\n" //$NON-NLS-1$
            + "**Available methods** (2):\n\n- Alpha\n- Beta\n", //$NON-NLS-1$
            BslMethodDescription.buildTextMethodNotFoundResponse(
                "Foo", "CommonModules/X/Module.bsl", List.of("Alpha", "Beta"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    }

    @Test
    public void testSeveralNamesNotFoundAreAllNamedInRequestOrder()
    {
        assertEquals("Error: Methods 'Zed', 'Foo' not found in CommonModules/X/Module.bsl\n\n" //$NON-NLS-1$
            + "**Available methods** (1):\n\n- Alpha\n", //$NON-NLS-1$
            BslMethodDescription.buildMethodsNotFoundResponse(List.of("Zed", "Foo"), //$NON-NLS-1$ //$NON-NLS-2$
                "CommonModules/X/Module.bsl", List.of("Alpha"))); //$NON-NLS-1$ //$NON-NLS-2$
    }

    // ========== resolveModuleFile source-folder resolution (A27) ==========
    //
    // "src" is the EDT convention (and EDT's own SRC_FOLDER_NAME), so it is tried
    // first; resolution only scans other top-level folders when the module is not
    // under src/, and returns the conventional src/ handle when found nowhere.

    @Test
    public void testResolveModuleFileUsesSrcWhenPresent()
    {
        IProject project = MockLocations.stub(mock(IProject.class), "/P"); //$NON-NLS-1$
        IFile srcFile = MockLocations.stub(mock(IFile.class), "/P/src/CommonModules/Foo/Module.bsl"); //$NON-NLS-1$
        when(project.getFile(any(IPath.class))).thenReturn(srcFile);
        when(srcFile.exists()).thenReturn(true);

        IFile result = BslModuleFiles.resolveModuleFile(project, "CommonModules/Foo/Module.bsl"); //$NON-NLS-1$

        assertSame("must resolve under src/ when the file exists there", srcFile, result); //$NON-NLS-1$
    }

    @Test
    public void testResolveModuleFileFallsBackToOtherTopLevelFolder() throws Exception
    {
        IProject project = MockLocations.stub(mock(IProject.class), "/P"); //$NON-NLS-1$
        IFile srcFile = MockLocations.stub(mock(IFile.class), "/P/src/CommonModules/Foo/Module.bsl"); //$NON-NLS-1$
        when(project.getFile(any(IPath.class))).thenReturn(srcFile);
        when(srcFile.exists()).thenReturn(false);

        IFolder otherFolder = mock(IFolder.class);
        when(otherFolder.getType()).thenReturn(IResource.FOLDER);
        when(otherFolder.getName()).thenReturn("source"); //$NON-NLS-1$
        IFile candidate = MockLocations.stub(mock(IFile.class), "/P/source/CommonModules/Foo/Module.bsl"); //$NON-NLS-1$
        when(otherFolder.getFile(any(IPath.class))).thenReturn(candidate);
        when(candidate.exists()).thenReturn(true);
        when(project.members()).thenReturn(new IResource[] {otherFolder});

        IFile result = BslModuleFiles.resolveModuleFile(project, "CommonModules/Foo/Module.bsl"); //$NON-NLS-1$

        assertSame("must fall back to the non-src folder holding the module", candidate, result); //$NON-NLS-1$
    }

    @Test
    public void testResolveModuleFileReturnsSrcHandleWhenNotFoundAnywhere() throws Exception
    {
        IProject project = MockLocations.stub(mock(IProject.class), "/P"); //$NON-NLS-1$
        IFile srcFile = MockLocations.stub(mock(IFile.class), "/P/src/CommonModules/Foo/Module.bsl"); //$NON-NLS-1$
        when(project.getFile(any(IPath.class))).thenReturn(srcFile);
        when(srcFile.exists()).thenReturn(false);
        when(project.members()).thenReturn(new IResource[0]);

        IFile result = BslModuleFiles.resolveModuleFile(project, "CommonModules/Foo/Module.bsl"); //$NON-NLS-1$

        assertSame("must return the conventional src/ handle when nothing matches", srcFile, result); //$NON-NLS-1$
    }

    @Test
    public void testResolveModuleFileRefusesAFileWhoseLocationCannotBeVerified()
    {
        // No local location (a non-local file system or an unreadable description): fail closed.
        IProject project = MockLocations.stub(mock(IProject.class), "/P"); //$NON-NLS-1$
        IFile srcFile = mock(IFile.class);
        when(project.getFile(any(IPath.class))).thenReturn(srcFile);
        when(srcFile.exists()).thenReturn(true);
        when(project.getName()).thenReturn("P"); //$NON-NLS-1$
        try
        {
            BslModuleFiles.resolveModuleFile(project, "CommonModules/Foo/Module.bsl"); //$NON-NLS-1$
            org.junit.Assert.fail("a file whose location cannot be verified must be refused"); //$NON-NLS-1$
        }
        catch (IllegalArgumentException expected)
        {
            assertTrue(expected.getMessage(), expected.getMessage().contains("resolves outside project 'P'")); //$NON-NLS-1$
        }
    }

    @Test
    public void testResolveModuleFileNullModulePathIsNull()
    {
        // the empty/null modulePath guard returns before the project is dereferenced
        assertNull(BslModuleFiles.resolveModuleFile(null, null));
    }

    @Test
    public void testResolveModuleFileEmptyModulePathIsNull()
    {
        assertNull(BslModuleFiles.resolveModuleFile(null, "")); //$NON-NLS-1$
    }

    @Test
    public void testResolveModuleFileRefusesAbsolutePathsEvenWithoutAProject()
    {
        for (String path : new String[] {"C:\\nonexistent\\Module.bsl", "/var/tmp/missing/Module.bsl"}) //$NON-NLS-1$ //$NON-NLS-2$
        {
            try
            {
                BslModuleFiles.resolveModuleFile(null, path);
                org.junit.Assert.fail(path);
            }
            catch (IllegalArgumentException expected)
            {
                assertTrue(Refusals.messageOf(expected), Refusals.messageOf(expected).contains(path));
            }
        }
    }

    @Test
    public void testResolveModuleFileNullProjectRelativePathIsNull()
    {
        // a relative path with a null project: the absolute heuristic fails, then the
        // project null-guard returns null
        assertNull(BslModuleFiles.resolveModuleFile(null, "CommonModules/Foo/Module.bsl")); //$NON-NLS-1$
    }

    // ========== looksLikeAbsolutePath ==========

    @Test
    public void testLooksLikeAbsolutePathNullIsFalse()
    {
        assertFalse(BslModuleFiles.looksLikeAbsolutePath(null));
    }

    @Test
    public void testLooksLikeAbsolutePathEmptyIsFalse()
    {
        assertFalse(BslModuleFiles.looksLikeAbsolutePath("")); //$NON-NLS-1$
    }

    @Test
    public void testLooksLikeAbsolutePathForwardSlashIsTrue()
    {
        assertTrue(BslModuleFiles.looksLikeAbsolutePath("/home/user/Module.bsl")); //$NON-NLS-1$
    }

    @Test
    public void testLooksLikeAbsolutePathBackslashIsTrue()
    {
        assertTrue(BslModuleFiles.looksLikeAbsolutePath("\\\\server\\share\\Module.bsl")); //$NON-NLS-1$
    }

    @Test
    public void testLooksLikeAbsolutePathWindowsDriveIsTrue()
    {
        assertTrue(BslModuleFiles.looksLikeAbsolutePath("C:\\projects\\Module.bsl")); //$NON-NLS-1$
    }

    @Test
    public void testLooksLikeAbsolutePathRelativeIsFalse()
    {
        assertFalse(BslModuleFiles.looksLikeAbsolutePath("CommonModules/Foo/Module.bsl")); //$NON-NLS-1$
    }

    @Test
    public void testLooksLikeAbsolutePathSingleCharIsFalse()
    {
        // length < 2 and not starting with a slash → cannot be a drive prefix
        assertFalse(BslModuleFiles.looksLikeAbsolutePath("C")); //$NON-NLS-1$
    }

    @Test
    public void testLooksLikeAbsolutePathColonAsSecondCharIsTrue()
    {
        // the heuristic only inspects the second char for a colon (drive-like)
        assertTrue(BslModuleFiles.looksLikeAbsolutePath("z:")); //$NON-NLS-1$
    }

    @Test
    public void testLooksLikeAbsolutePathLeadingBackslashIsTrue()
    {
        // a single leading backslash is enough (not only the UNC double form)
        assertTrue(BslModuleFiles.looksLikeAbsolutePath("\\relative\\Module.bsl")); //$NON-NLS-1$
    }

    @Test
    public void testLooksLikeAbsolutePathTwoCharNonColonIsFalse()
    {
        // length >= 2 but the second char is not a colon → not drive-like
        assertFalse(BslModuleFiles.looksLikeAbsolutePath("ab")); //$NON-NLS-1$
    }

    // ========== extractModulePath ==========

    @Test
    public void testExtractModulePathNullReturnsUnknown()
    {
        assertEquals("Unknown module", BslModuleFiles.extractModulePath(null)); //$NON-NLS-1$
    }

    @Test
    public void testExtractModulePathStripsSrcPrefix()
    {
        assertEquals("CommonModules/Foo/Module.bsl", //$NON-NLS-1$
            BslModuleFiles.extractModulePath("MyProject/src/CommonModules/Foo/Module.bsl")); //$NON-NLS-1$
    }

    @Test
    public void testExtractModulePathReturnsAsIsWhenNoSrcMarker()
    {
        // no "/src/" segment → the path is returned unchanged
        assertEquals("CommonModules/Foo/Module.bsl", //$NON-NLS-1$
            BslModuleFiles.extractModulePath("CommonModules/Foo/Module.bsl")); //$NON-NLS-1$
    }

    @Test
    public void testExtractModulePathUsesFirstSrcMarker()
    {
        // indexOf finds the first "/src/"; the remainder (including a later src/) is kept
        assertEquals("a/src/b/Module.bsl", //$NON-NLS-1$
            BslModuleFiles.extractModulePath("Proj/src/a/src/b/Module.bsl")); //$NON-NLS-1$
    }

    // ========== findRegionForLine ==========

    @Test
    public void testFindRegionNullLinesIsNull()
    {
        assertNull(BslRegions.findRegionForLine(null, 1));
    }

    @Test
    public void testFindRegionTargetLineBelowOneIsNull()
    {
        List<String> lines = List.of(
            "#Region Public",               // 1 //$NON-NLS-1$
            "#EndRegion");                  // 2 //$NON-NLS-1$
        assertNull(BslRegions.findRegionForLine(lines, 0));
    }

    @Test
    public void testFindRegionCodeLineInsideSingleRegion()
    {
        List<String> lines = List.of(
            "#Region Public",               // 1 //$NON-NLS-1$
            "Procedure A() EndProcedure",   // 2 //$NON-NLS-1$
            "#EndRegion");                  // 3 //$NON-NLS-1$
        assertEquals("Public", BslRegions.findRegionForLine(lines, 2)); //$NON-NLS-1$
    }

    @Test
    public void testFindRegionReturnsInnermostWhenNested()
    {
        List<String> lines = List.of(
            "#Region Outer",                // 1 //$NON-NLS-1$
            "#Region Inner",                // 2 //$NON-NLS-1$
            "SomeCode();",                  // 3 //$NON-NLS-1$
            "#EndRegion",                   // 4 //$NON-NLS-1$
            "#EndRegion");                  // 5 //$NON-NLS-1$
        assertEquals("Inner", BslRegions.findRegionForLine(lines, 3)); //$NON-NLS-1$
    }

    @Test
    public void testFindRegionAfterInnerClosedReturnsOuter()
    {
        List<String> lines = List.of(
            "#Region Outer",                // 1 //$NON-NLS-1$
            "#Region Inner",                // 2 //$NON-NLS-1$
            "#EndRegion",                   // 3 (closes Inner) //$NON-NLS-1$
            "Code();",                      // 4 //$NON-NLS-1$
            "#EndRegion");                  // 5 //$NON-NLS-1$
        assertEquals("Outer", BslRegions.findRegionForLine(lines, 4)); //$NON-NLS-1$
    }

    @Test
    public void testFindRegionLineOutsideAnyRegionIsNull()
    {
        List<String> lines = List.of(
            "Procedure A() EndProcedure",   // 1 (before any region) //$NON-NLS-1$
            "#Region Public",               // 2 //$NON-NLS-1$
            "#EndRegion");                  // 3 //$NON-NLS-1$
        assertNull(BslRegions.findRegionForLine(lines, 1));
    }

    @Test
    public void testFindRegionTargetOnRegionStartLine()
    {
        List<String> lines = List.of(
            "#Region Outer",                // 1 //$NON-NLS-1$
            "#Region Inner",                // 2 (the region-start line itself) //$NON-NLS-1$
            "#EndRegion",                   // 3 //$NON-NLS-1$
            "#EndRegion");                  // 4 //$NON-NLS-1$
        assertEquals("Inner", BslRegions.findRegionForLine(lines, 2)); //$NON-NLS-1$
    }

    @Test
    public void testFindRegionRussianDirectivesAndIndentation()
    {
        List<String> lines = List.of(
            "  #\u041e\u0431\u043b\u0430\u0441\u0442\u044c \u041f\u0440\u043e\u0433\u0440\u0430\u043c\u043c\u043d\u044b\u0439\u0418\u043d\u0442\u0435\u0440\u0444\u0435\u0439\u0441", // 1 #\u041e\u0431\u043b\u0430\u0441\u0442\u044c \u041f\u0440\u043e\u0433\u0440\u0430\u043c\u043c\u043d\u044b\u0439\u0418\u043d\u0442\u0435\u0440\u0444\u0435\u0439\u0441 //$NON-NLS-1$
            "Code();",                      // 2 //$NON-NLS-1$
            "  #\u041a\u043e\u043d\u0435\u0446\u041e\u0431\u043b\u0430\u0441\u0442\u0438"); // 3 #\u041a\u043e\u043d\u0435\u0446\u041e\u0431\u043b\u0430\u0441\u0442\u0438 //$NON-NLS-1$
        assertEquals("\u041f\u0440\u043e\u0433\u0440\u0430\u043c\u043c\u043d\u044b\u0439\u0418\u043d\u0442\u0435\u0440\u0444\u0435\u0439\u0441", //$NON-NLS-1$
            BslRegions.findRegionForLine(lines, 2));
    }

    @Test
    public void testFindRegionTargetBeyondAllLinesIsNull()
    {
        // no line satisfies lineNum >= targetLine → the loop exits and returns null
        List<String> lines = List.of(
            "#Region Public",               // 1 //$NON-NLS-1$
            "#EndRegion");                  // 2 //$NON-NLS-1$
        assertNull(BslRegions.findRegionForLine(lines, 99));
    }

    @Test
    public void testFindRegionTargetOnEndRegionLineReturnsClosingRegion()
    {
        // when the target lands on the #EndRegion line, the still-open region is reported
        List<String> lines = List.of(
            "#Region Public",               // 1 //$NON-NLS-1$
            "Code();",                      // 2 //$NON-NLS-1$
            "#EndRegion");                  // 3 (target) //$NON-NLS-1$
        assertEquals("Public", BslRegions.findRegionForLine(lines, 3)); //$NON-NLS-1$
    }

    @Test
    public void testFindRegionStrayEndRegionWithEmptyStackBeforeTarget()
    {
        // a stray #EndRegion with an empty stack must not pop anything; a later code
        // line inside a real region still resolves correctly
        List<String> lines = List.of(
            "#EndRegion",                   // 1 (stray, empty stack) //$NON-NLS-1$
            "#Region Public",               // 2 //$NON-NLS-1$
            "Code();",                      // 3 (target) //$NON-NLS-1$
            "#EndRegion");                  // 4 //$NON-NLS-1$
        assertEquals("Public", BslRegions.findRegionForLine(lines, 3)); //$NON-NLS-1$
    }

    @Test
    public void testFindRegionEmptyLinesIsNull()
    {
        // empty source: the loop never runs and the method returns null
        assertNull(BslRegions.findRegionForLine(List.of(), 1));
    }

    // ---- async declarations (Async/\u0410\u0441\u0438\u043D\u0445 prefix) --------------------------------

    @Test
    public void testFindMethodViaTextAsyncProcedureEnglish()
    {
        List<String> lines = List.of(
            "Async Procedure Foo() Export", //$NON-NLS-1$
            "EndProcedure"); //$NON-NLS-1$
        BslModuleUtils.TextMethod tm = BslModuleUtils.findMethodViaText(lines, "Foo"); //$NON-NLS-1$
        assertTrue("an Async Procedure declaration must be discoverable", tm.found); //$NON-NLS-1$
    }

    @Test
    public void testFindMethodViaTextAsyncFunctionRussian()
    {
        List<String> lines = List.of(
            "\u0410\u0441\u0438\u043D\u0445 \u0424\u0443\u043D\u043A\u0446\u0438\u044F Bar() \u042D\u043A\u0441\u043F\u043E\u0440\u0442", //$NON-NLS-1$
            "\u041A\u043E\u043D\u0435\u0446\u0424\u0443\u043D\u043A\u0446\u0438\u0438"); //$NON-NLS-1$
        BslModuleUtils.TextMethod tm = BslModuleUtils.findMethodViaText(lines, "Bar"); //$NON-NLS-1$
        assertTrue("an async (Russian) Function declaration must be discoverable", tm.found); //$NON-NLS-1$
    }

    /** The text opens with a method wherever Async and the directives stand, in both dialects. */
    @Test
    public void testAFragmentOpensWithAMethodInEveryPreambleLayout()
    {
        for (String text : List.of("Procedure A()", "\n// Doc\n&AtServer\nFunction A()", //$NON-NLS-1$ //$NON-NLS-2$
            "Async\nProcedure A()", "&AtClient\nAsync // why\n\nFunction A()", //$NON-NLS-1$ //$NON-NLS-2$
            "&AtServer Procedure A()", "&AtClient &Around(\"Base\") Async Function A()", //$NON-NLS-1$ //$NON-NLS-2$
            "\u0410\u0441\u0438\u043D\u0445\n\u0424\u0443\u043D\u043A\u0446\u0438\u044F A()", "&\u041D\u0430\u0421\u0435\u0440\u0432\u0435\u0440\u0435 \u041F\u0440\u043E\u0446\u0435\u0434\u0443\u0440\u0430 A()", //$NON-NLS-1$ //$NON-NLS-2$
            "\u00A0\n\u00A0Async\u00A0Procedure A()")) //$NON-NLS-1$
        {
            assertTrue(text, BslPreamble.opensWithMethod(List.of(text.split("\n")))); //$NON-NLS-1$
        }
        for (String text : List.of("", "// Procedure A()", "Async\nX = 1;", "&AtClient\nVar X;", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "#Region Procedure\nProcedure A()", "ProcedureA();", "X = 1;\nProcedure A()")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            assertFalse(text, BslPreamble.opensWithMethod(List.of(text.split("\n")))); //$NON-NLS-1$
        }
    }

    /** Methods, their preamble, Export and regions are found with a no-break space wherever BSL takes a space. */
    @Test
    public void testANoBreakSpaceSeparatesTokensInBothDialects()
    {
        for (List<String> lines : List.of(
            List.of("\u00A0#Region\u00A0Main\u00A0", "\u00A0// Doc", "\u00A0&AtServer", "\u00A0Async\u00A0", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                "\u00A0Function\u00A0A\u00A0()\u00A0Export", "\u00A0EndFunction\u00A0;\u00A0", "\u00A0#EndRegion", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                "Async\u00A0Procedure\u00A0B()", "\u00A0EndProcedure"), //$NON-NLS-1$ //$NON-NLS-2$
            List.of("\u00A0#\u041E\u0431\u043B\u0430\u0441\u0442\u044C\u00A0Main\u00A0", "\u00A0// Doc", //$NON-NLS-1$ //$NON-NLS-2$
                "\u00A0&\u041D\u0430\u0421\u0435\u0440\u0432\u0435\u0440\u0435", "\u00A0\u0410\u0441\u0438\u043D\u0445\u00A0", //$NON-NLS-1$ //$NON-NLS-2$
                "\u00A0\u0424\u0443\u043D\u043A\u0446\u0438\u044F\u00A0A\u00A0()\u00A0\u042D\u043A\u0441\u043F\u043E\u0440\u0442", //$NON-NLS-1$
                "\u00A0\u041A\u043E\u043D\u0435\u0446\u0424\u0443\u043D\u043A\u0446\u0438\u0438\u00A0;\u00A0", //$NON-NLS-1$
                "\u00A0#\u041A\u043E\u043D\u0435\u0446\u041E\u0431\u043B\u0430\u0441\u0442\u0438", //$NON-NLS-1$
                "\u0410\u0441\u0438\u043D\u0445\u00A0\u041F\u0440\u043E\u0446\u0435\u0434\u0443\u0440\u0430\u00A0B()", //$NON-NLS-1$
                "\u00A0\u041A\u043E\u043D\u0435\u0446\u041F\u0440\u043E\u0446\u0435\u0434\u0443\u0440\u044B"))) //$NON-NLS-1$
        {
            assertEquals(-1, BslModuleUtils.unaddressableDeclarationLine(lines));
            List<BslModuleUtils.MethodSpan> spans = BslModuleUtils.findMethodSpansViaText(lines);
            assertEquals(2, spans.size());
            BslModuleUtils.MethodSpan a = spans.get(0);
            assertEquals("A", a.name); //$NON-NLS-1$
            assertTrue(a.isFunction && a.complete);
            assertEquals("the preamble belongs to the method", 1, a.startLine); //$NON-NLS-1$
            assertEquals(4, a.declarationLine);
            assertEquals(5, a.endLine);
            BslModuleUtils.MethodSpan b = spans.get(1);
            assertEquals("B", b.name); //$NON-NLS-1$
            assertTrue(!b.isFunction && b.complete);
            assertEquals(7, b.startLine);
            assertTrue(BslExports.isExportDeclaration(BslSyntaxChecker.maskLiteralsAndComments(lines), 4, 5));
            assertEquals("Main", BslRegions.findRegionForLine(lines, 5)); //$NON-NLS-1$
            assertNull(BslRegions.findRegionForLine(lines, 8));
        }
    }

    /** The refusals see through a no-break space too, and a member name after a dot stays no declaration. */
    @Test
    public void testANoBreakSpaceDoesNotHideAnUnaddressableDeclaration()
    {
        assertEquals("a method declaration split across lines", //$NON-NLS-1$
            BslModuleUtils.unaddressable(List.of("Procedure\u00A0A\u00A0", "()", "EndProcedure")).what); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals("a declaration whose name is on the next line", //$NON-NLS-1$
            BslModuleUtils.unaddressable(List.of("\u0424\u0443\u043D\u043A\u0446\u0438\u044F\u00A0", "A()", //$NON-NLS-1$ //$NON-NLS-2$
                "\u041A\u043E\u043D\u0435\u0446\u0424\u0443\u043D\u043A\u0446\u0438\u0438")).what); //$NON-NLS-1$
        assertEquals(0, BslModuleUtils.secondDeclarationOnLine(List.of("Procedure A() Function\u00A0B()"))); //$NON-NLS-1$
        List<String> member = List.of("Procedure A()", "X = Object.\u00A0EndProcedure;", "Y = Object.\u00A0", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "Function And (Condition);", "EndProcedure"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(-1, BslModuleUtils.unaddressableDeclarationLine(member));
        assertEquals(1, BslModuleUtils.findMethodSpansViaText(member).size());
        assertEquals(4, BslModuleUtils.findMethodSpansViaText(member).get(0).endLine);
    }

    @Test
    public void testFuncKeywordPatternAcceptsAsyncPrefix()
    {
        // The classifier must agree with METHOD_START_PATTERN on async declarations, or an
        // `Async Function` found by the text fallback would be reported as a procedure.
        assertTrue(BslModuleUtils.FUNC_KEYWORD_PATTERN.matcher("Async Function Foo(") //$NON-NLS-1$
            .find());
        assertTrue(BslModuleUtils.FUNC_KEYWORD_PATTERN.matcher(
            "\u0410\u0441\u0438\u043D\u0445 \u0424\u0443\u043D\u043A\u0446\u0438\u044F Bar(") //$NON-NLS-1$
            .find());
        assertFalse("a procedure must still not classify as a function", //$NON-NLS-1$
            BslModuleUtils.FUNC_KEYWORD_PATTERN.matcher("Async Procedure Baz(").find()); //$NON-NLS-1$
    }

    // ========== moduleLoadStatus / uriExists: a missing module is not a failure ==========

    /** The module URI both directions are decided for. */
    private static final URI MODULE_URI =
        URI.createPlatformResourceURI("P/src/CommonModules/M/Module.bsl", true); //$NON-NLS-1$

    @Test
    public void testAbsentModuleLogsAtWarningWithoutAStack()
    {
        // A module that simply is not there is the caller asking for something that does not
        // exist - a refusal, not a defect. loadModule answers null either way.
        IStatus status = BslLoadDiagnostics.moduleLoadStatus(false, MODULE_URI,
            new IllegalStateException("does not exist")); //$NON-NLS-1$

        assertEquals("an absent module must not be logged at ERROR", //$NON-NLS-1$
            IStatus.WARNING, status.getSeverity());
        assertNull("nothing failed, so there is no stack worth keeping", status.getException()); //$NON-NLS-1$
        assertTrue(status.getMessage().contains(MODULE_URI.toString()));
    }

    @Test
    public void testPresentModuleThatFailsToLoadKeepsErrorAndItsStack()
    {
        // The module IS there and the load still failed: a real defect (a broken grammar, a
        // changed platform API). This is the entry the log triage must not lose.
        IllegalStateException failure = new IllegalStateException("parser blew up"); //$NON-NLS-1$

        IStatus status = BslLoadDiagnostics.moduleLoadStatus(true, MODULE_URI, failure);

        assertEquals(IStatus.ERROR, status.getSeverity());
        assertSame("the stack must still reach the log", failure, status.getException()); //$NON-NLS-1$
        assertTrue(status.getMessage().startsWith("Failed to load BSL module: ")); //$NON-NLS-1$
    }

    @Test
    public void testModelBeingDisposedIsAWarningNotAnError()
    {
        // The project's model is closing or reloading: the platform refuses the derived state.
        // That is a lifecycle state the caller retries, not a defect.
        IllegalStateException inactive = new IllegalStateException(
            "External property manager associated with model 'P.tests' is not active"); //$NON-NLS-1$
        IStatus status = BslLoadDiagnostics.moduleLoadStatus(true, MODULE_URI, new RuntimeException("wrapped", inactive)); //$NON-NLS-1$

        assertEquals(IStatus.WARNING, status.getSeverity());
        assertNull(status.getException());
        assertTrue(status.getMessage(), status.getMessage().contains(MODULE_URI.toString()));
        assertTrue(status.getMessage(), status.getMessage().contains("not active")); //$NON-NLS-1$

        // Any other IllegalStateException keeps its ERROR.
        IStatus other = BslLoadDiagnostics.moduleLoadStatus(true, MODULE_URI,
            new IllegalStateException("Model 'P' is active but broken")); //$NON-NLS-1$
        assertEquals(IStatus.ERROR, other.getSeverity());
    }

    @Test
    public void testAContextRestartIsAWarningNotAnError()
    {
        NullPointerException restart = HeadlessReadFixture.restartNpe();
        IStatus status = BslLoadDiagnostics.moduleLoadStatus(true, MODULE_URI, restart);

        assertEquals(IStatus.WARNING, status.getSeverity());
        assertSame("the stack stays in the log", restart, status.getException()); //$NON-NLS-1$
        assertTrue(status.getMessage(), status.getMessage().contains(MODULE_URI.toString()));

        // Any other NullPointerException keeps its ERROR.
        assertEquals(IStatus.ERROR, BslLoadDiagnostics.moduleLoadStatus(true, MODULE_URI,
            new NullPointerException("ours")).getSeverity()); //$NON-NLS-1$
    }

    @Test
    public void testUriExistsAsksTheResourceSetsOwnConverter()
    {
        URIConverter converter = mock(URIConverter.class);
        ResourceSet resourceSet = mock(ResourceSet.class);
        when(resourceSet.getURIConverter()).thenReturn(converter);
        when(converter.exists(any(), any())).thenReturn(false);

        assertFalse("the probe must report what the converter answered", //$NON-NLS-1$
            BslLoadDiagnostics.uriExists(resourceSet, MODULE_URI));
    }

    @Test
    public void testUnanswerableProbeStaysLoud()
    {
        // If we cannot establish that the module is absent, we must NOT demote: an unknown state
        // silencing an error is exactly the failure this change exists to prevent.
        ResourceSet resourceSet = mock(ResourceSet.class);
        when(resourceSet.getURIConverter()).thenThrow(new IllegalStateException("no converter")); //$NON-NLS-1$

        assertTrue("a probe that cannot answer must report 'present' so the ERROR survives", //$NON-NLS-1$
            BslLoadDiagnostics.uriExists(resourceSet, MODULE_URI));
    }

    @Test
    public void testReadModuleRethrowsTheRestartNpeWhenAsked()
    {
        ResourceSet resourceSet = mock(ResourceSet.class);
        NullPointerException restart = HeadlessReadFixture.restartNpe();
        when(resourceSet.getResource(any(URI.class), org.mockito.ArgumentMatchers.anyBoolean()))
            .thenThrow(restart);

        try
        {
            BslModuleModels.readModule(resourceSet, MODULE_URI, true);
            org.junit.Assert.fail("the restart artifact must escape so dispatchReadTool can retry"); //$NON-NLS-1$
        }
        catch (NullPointerException thrown)
        {
            assertSame(restart, thrown);
        }
    }

    @Test
    public void testReadModuleSwallowsTheRestartNpeByDefault()
    {
        // loadModule's null-on-failure contract is what the tools without a retry layer rely on.
        ResourceSet resourceSet = mock(ResourceSet.class);
        when(resourceSet.getResource(any(URI.class), org.mockito.ArgumentMatchers.anyBoolean()))
            .thenThrow(HeadlessReadFixture.restartNpe());

        assertNull(BslModuleModels.readModule(resourceSet, MODULE_URI, false));
    }

    /** A resource set whose module load throws {@code failure}. */
    private static ResourceSet failingSet(RuntimeException failure)
    {
        ResourceSet resourceSet = mock(ResourceSet.class);
        when(resourceSet.getResource(any(URI.class), org.mockito.ArgumentMatchers.anyBoolean()))
            .thenAnswer(invocation -> { throw failure; }); // thenThrow would refill the stack
        return resourceSet;
    }

    private static ResourceSet setWith(com._1c.g5.v8.dt.bsl.model.Module module)
    {
        var resource = new org.eclipse.emf.ecore.resource.impl.ResourceImpl(MODULE_URI);
        resource.getContents().add(module);
        ResourceSet resourceSet = mock(ResourceSet.class);
        when(resourceSet.getResource(any(URI.class), org.mockito.ArgumentMatchers.anyBoolean())).thenReturn(resource);
        return resourceSet;
    }

    @Test
    public void testScopesWithoutAnIndexAreDroppedAndTheModuleIsReadInANewResourceSet()
    {
        var module = com._1c.g5.v8.dt.bsl.model.BslFactory.eINSTANCE.createModule();
        NullPointerException stackless = new NullPointerException();
        stackless.setStackTrace(new StackTraceElement[0]);
        for (RuntimeException failure : List.of(HeadlessReadFixture.restartNpe(), stackless))
        {
            var sets = List.of(failingSet(failure), setWith(module)).iterator();
            int[] drops = {0};
            assertSame(module, BslModuleModels.readModule(sets::next, MODULE_URI, true, "P", name -> null, //$NON-NLS-1$
                () -> ++drops[0] == 1));
            assertEquals(1, drops[0]);
            assertFalse("the second read needs its own resource set", sets.hasNext()); //$NON-NLS-1$
        }
    }

    @Test
    public void testAReadThatStillFailsAfterTheDropIsNotRepeatedAgain()
    {
        NullPointerException second = HeadlessReadFixture.restartNpe();
        var sets = List.of(failingSet(HeadlessReadFixture.restartNpe()), failingSet(second)).iterator();
        try
        {
            BslModuleModels.readModule(sets::next, MODULE_URI, true, "P", name -> null, () -> true); //$NON-NLS-1$
            org.junit.Assert.fail("the second failure must reach the retrying dispatcher"); //$NON-NLS-1$
        }
        catch (NullPointerException thrown)
        {
            assertSame(second, thrown);
        }
    }

    @Test
    public void testAnyOtherFailureDropsNoScopesAndIsReadOnce()
    {
        for (RuntimeException failure : List.of(new IllegalStateException("parser blew up"), //$NON-NLS-1$
            new NullPointerException("ours"))) //$NON-NLS-1$
        {
            ResourceSet only = failingSet(failure);
            assertNull(BslModuleModels.readModule(List.of(only).iterator()::next, MODULE_URI, true, "P", //$NON-NLS-1$
                name -> null, () -> { throw new AssertionError("scopes dropped for " + failure); })); //$NON-NLS-1$
            org.mockito.Mockito.verify(only).getResource(any(URI.class), org.mockito.ArgumentMatchers.anyBoolean());
        }
    }

    @Test
    public void testScopesAreDroppedForTheProjectAndItsBaseOnly()
    {
        var scopes = new com._1c.g5.v8.dt.bsl.scoping.BslCachedScopeProvider();
        IProject base = mock(IProject.class);
        IProject extension = mock(IProject.class);
        IProject unrelated = mock(IProject.class);
        for (IProject project : List.of(base, extension, unrelated))
        {
            scopes.addPropertyScope(project, org.eclipse.xtext.scoping.IScope.NULLSCOPE);
            scopes.addTypeItemScope(project, org.eclipse.xtext.scoping.IScope.NULLSCOPE);
        }
        assertTrue(BslScopeCaches.dropProjectScopes(extension, project -> base, () -> scopes));
        for (IProject project : List.of(base, extension))
        {
            assertNull(scopes.getPropertyScope(project));
            assertNull(scopes.getTypeItemScope(project));
        }
        assertSame(org.eclipse.xtext.scoping.IScope.NULLSCOPE, scopes.getPropertyScope(unrelated));
        assertSame(org.eclipse.xtext.scoping.IScope.NULLSCOPE, scopes.getTypeItemScope(unrelated));
        assertTrue("a configuration has no base", //$NON-NLS-1$
            BslScopeCaches.dropProjectScopes(unrelated, project -> null, () -> scopes));
        assertNull(scopes.getPropertyScope(unrelated));
        assertFalse(BslScopeCaches.dropProjectScopes(extension, project -> null, () -> null));
        assertFalse(BslScopeCaches.dropProjectScopes(extension, project -> null,
            () -> { throw new NoSuchMethodError("gone"); })); //$NON-NLS-1$
    }

    /** A cached scope whose every lookup throws {@code failure}. */
    private static org.eclipse.xtext.scoping.IScope brokenScope(RuntimeException failure)
    {
        return mock(org.eclipse.xtext.scoping.IScope.class, call -> { throw failure; });
    }

    @Test
    public void testScopesAreCheckedAndDroppedOnlyWhenTheyHaveNoIndex()
    {
        var scopes = new com._1c.g5.v8.dt.bsl.scoping.BslCachedScopeProvider();
        var healthy = org.eclipse.xtext.scoping.IScope.NULLSCOPE;
        NullPointerException stackless = new NullPointerException();
        stackless.setStackTrace(new StackTraceElement[0]);
        for (RuntimeException failure : List.of(HeadlessReadFixture.restartNpe(), stackless))
        {
            IProject own = mock(IProject.class);
            scopes.addPropertyScope(own, brokenScope(failure));
            scopes.addTypeItemScope(own, healthy);
            assertTrue(BslScopeCaches.dropScopesWithoutIndex(own, project -> null, () -> scopes));
            assertNull(scopes.getPropertyScope(own));
            assertNull(scopes.getTypeItemScope(own));

            // An extension's module is linked through its base project's scopes too.
            IProject extension = mock(IProject.class);
            IProject base = mock(IProject.class);
            scopes.addPropertyScope(extension, healthy);
            scopes.addTypeItemScope(base, brokenScope(failure));
            assertTrue(BslScopeCaches.dropScopesWithoutIndex(extension, project -> base, () -> scopes));
            assertNull(scopes.getPropertyScope(extension));
            assertNull(scopes.getTypeItemScope(base));
        }
    }

    @Test
    public void testAModuleLinkedWithoutAnIndexIsRecognised()
    {
        var type = com._1c.g5.v8.dt.bsl.scoping.BslCachedScopeProvider.BslCachedScopeType.DELEGATE_LAZY_SCOPE_PROPERTY;
        var server = new com._1c.g5.v8.dt.mcore.util.Environments(com._1c.g5.v8.dt.mcore.util.Environment.SERVER);
        var client = new com._1c.g5.v8.dt.mcore.util.Environments(com._1c.g5.v8.dt.mcore.util.Environment.CLIENT);
        var method = mock(com._1c.g5.v8.dt.bsl.model.Method.class);
        when(method.environments()).thenReturn(client);
        var module = mock(com._1c.g5.v8.dt.bsl.model.Module.class);
        when(module.getUniqueName()).thenReturn("M"); //$NON-NLS-1$
        when(module.environments()).thenReturn(server);
        when(module.allMethods()).thenReturn(org.eclipse.emf.common.util.ECollections.singletonEList(method));
        var errors = new org.eclipse.emf.common.util.BasicEList<org.eclipse.emf.ecore.resource.Resource.Diagnostic>();
        var resource = mock(org.eclipse.xtext.resource.XtextResource.class);
        when(resource.getErrors()).thenReturn(errors);
        when(resource.getContents()).thenReturn(org.eclipse.emf.common.util.ECollections.singletonEList(module));
        var scopes = new com._1c.g5.v8.dt.bsl.scoping.BslCachedScopeProvider();
        scopes.addScope(module, client, type, org.eclipse.xtext.scoping.IScope.NULLSCOPE);
        errors.add(new org.eclipse.xtext.diagnostics.ExceptionDiagnostic(new IllegalStateException("other"))); //$NON-NLS-1$
        assertFalse(BslScopeCaches.isLinkedWithoutIndex(resource, () -> scopes));

        scopes.addScope(module, client, type, brokenScope(HeadlessReadFixture.restartNpe()));
        assertTrue("a scope of the module", BslScopeCaches.isLinkedWithoutIndex(resource, () -> scopes)); //$NON-NLS-1$

        errors.add(new org.eclipse.xtext.diagnostics.ExceptionDiagnostic(HeadlessReadFixture.restartNpe()));
        assertTrue("the failure of the link", BslScopeCaches.isLinkedWithoutIndex(resource, () -> null)); //$NON-NLS-1$
    }

    @Test
    public void testScopesThatHaveAnIndexOrFailOtherwiseAreKept()
    {
        var scopes = new com._1c.g5.v8.dt.bsl.scoping.BslCachedScopeProvider();
        for (var kept : List.of(org.eclipse.xtext.scoping.IScope.NULLSCOPE,
            brokenScope(new IllegalStateException("other")), brokenScope(new NullPointerException("ours")))) //$NON-NLS-1$ //$NON-NLS-2$
        {
            IProject project = mock(IProject.class);
            scopes.addPropertyScope(project, kept);
            assertFalse(BslScopeCaches.dropScopesWithoutIndex(project, p -> null, () -> scopes));
            assertSame(kept, scopes.getPropertyScope(project));
        }
        assertFalse("nothing is cached yet", //$NON-NLS-1$
            BslScopeCaches.dropScopesWithoutIndex(mock(IProject.class), p -> null, () -> scopes));
        assertFalse(BslScopeCaches.dropScopesWithoutIndex(mock(IProject.class), p -> null, () -> null));
        assertFalse(BslScopeCaches.dropScopesWithoutIndex(mock(IProject.class), p -> null,
            () -> { throw new NoSuchMethodError("gone"); })); //$NON-NLS-1$
    }

    @Test
    public void testReadModuleAnswersNullForAnyOtherFailureEvenWhenRethrowing()
    {
        ResourceSet resourceSet = mock(ResourceSet.class);
        when(resourceSet.getResource(any(URI.class), org.mockito.ArgumentMatchers.anyBoolean()))
            .thenThrow(new IllegalStateException("parser blew up")); //$NON-NLS-1$

        assertNull(BslModuleModels.readModule(resourceSet, MODULE_URI, true));
        // An ordinary NPE is not the restart artifact either.
        ResourceSet plain = mock(ResourceSet.class);
        when(plain.getResource(any(URI.class), org.mockito.ArgumentMatchers.anyBoolean()))
            .thenThrow(new NullPointerException("ours")); //$NON-NLS-1$
        assertNull(BslModuleModels.readModule(plain, MODULE_URI, true));
    }

    @Test
    public void testModuleUriAddressesAFileOutsideSrc()
    {
        // resolveModuleFile also finds a module in a non-src top-level folder; the load must
        // address THAT file, not re-derive <project>/src/<path>.
        IFile elsewhere = mock(IFile.class);
        when(elsewhere.getFullPath()).thenReturn(new Path("/P/source/CommonModules/M/Module.bsl")); //$NON-NLS-1$

        assertEquals("platform:/resource/P/source/CommonModules/M/Module.bsl", //$NON-NLS-1$
            BslModuleModels.moduleUri(elsewhere).toString());
    }

    @Test
    public void testModuleUriOfASrcFileIsTheConventionalAddress()
    {
        IFile inSrc = mock(IFile.class);
        when(inSrc.getFullPath()).thenReturn(new Path("/P/src/CommonModules/M/Module.bsl")); //$NON-NLS-1$

        assertEquals("an ordinary src/ module keeps the address it always had", //$NON-NLS-1$
            MODULE_URI, BslModuleModels.moduleUri(inSrc));
    }

    @Test
    public void testModuleUriOfACyrillicPathInASpacedProjectMatchesTheOldAddress()
    {
        // The old construction encoded the joined string; the file's full path must encode the same.
        String path = "My Project/src/CommonModules/\u041E\u0431\u0449\u0438\u0439/Module.bsl"; //$NON-NLS-1$
        IFile file = mock(IFile.class);
        when(file.getFullPath()).thenReturn(new Path("/" + path)); //$NON-NLS-1$

        URI uri = BslModuleModels.moduleUri(file);

        assertEquals(URI.createPlatformResourceURI(path, true), uri);
        assertTrue("the space must be escaped: " + uri, uri.toString().contains("My%20Project")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test(expected = IllegalArgumentException.class)
    public void testLoadModuleOfAnAbsolutePathIsRefused()
    {
        // An absolute path is refused by its spelling instead of being looked up in the workspace.
        BslModuleModels.loadModule((IProject) null, "C:\\nonexistent\\path\\Module.bsl"); //$NON-NLS-1$
    }

    // ========== isExportDeclaration ==========

    /** Whether line 0 of {@code lines} declares an exported method, reading up to {@code last}. */
    private static boolean exported(int last, String... lines)
    {
        return BslExports.isExportDeclaration(BslSyntaxChecker.maskLiteralsAndComments(List.of(lines)), 0,
            last);
    }

    @Test
    public void testExportModifierIsReadInBothDialectsAndAnyCase()
    {
        assertTrue(exported(1, "Function Add(A, B) Export", "EndFunction")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(exported(1, "procedure Run() EXPORT", "EndProcedure")); //$NON-NLS-1$ //$NON-NLS-2$
        // Procedure Test() Export / Async Function Get() export, in the Russian spelling.
        assertTrue(exported(1, "\u041F\u0440\u043E\u0446\u0435\u0434\u0443\u0440\u0430 Test() " //$NON-NLS-1$
            + "\u042D\u043A\u0441\u043F\u043E\u0440\u0442", "End")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(exported(1, "\u0410\u0441\u0438\u043D\u0445 \u0424\u0443\u043D\u043A\u0446\u0438\u044F " //$NON-NLS-1$
            + "Get() \u044D\u043A\u0441\u043F\u043E\u0440\u0442 // note", "End")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testExportModifierAfterAWrappedListOrOnTheNextLineIsRead()
    {
        assertTrue(exported(2, "Function Wrapped(A,", "    B = 1) Export", "EndFunction")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(exported(2, "Procedure Next() // comment", "    Export", "EndProcedure")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    public void testTheWordOutsideTheModifierPositionIsNotExport()
    {
        assertFalse("comment", exported(1, "Function F() // Export", "EndFunction")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertFalse("default value", exported(1, "Procedure P(Mode = \"Export\")", "EndProcedure")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertFalse("parenthesis in a string", //$NON-NLS-1$
            exported(1, "Procedure P(Mode = \")\") ExportX", "EndProcedure")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse("body", exported(2, "Procedure P()", "    Exported = 1;", "EndProcedure")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertFalse("name", exported(1, "Function ExportFlag()", "EndFunction")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue("parenthesis in a string before a real modifier", //$NON-NLS-1$
            exported(1, "Procedure P(Mode = \")(\") Export", "EndProcedure")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testTheWalkStopsAtTheGivenLastLine()
    {
        assertFalse("the modifier past lastLine is not read", exported(0, "Procedure P()", "Export")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(exported(1, "Procedure P()", "Export")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse("an unclosed list is not exported", exported(1, "Procedure P(A,", "Export")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    public void testANonDeclarationLineOrAnOutOfRangeIndexIsNotExport()
    {
        assertFalse(exported(1, "Result = Export;", "x")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(BslExports.isExportDeclaration(List.of("Procedure P() Export"), 5, 5)); //$NON-NLS-1$
        assertFalse(BslExports.isExportDeclaration(null, 0, 0));
    }

    @Test
    public void testMethodReferenceValidatorReadsTheSameSpelling()
    {
        // The validator's pattern is built on the shared alternation; the Russian spelling counts.
        assertTrue(BslModuleUtils.EXPORT_KEYWORD_ALTERNATION.startsWith(
            "\u042D\u043A\u0441\u043F\u043E\u0440\u0442|")); //$NON-NLS-1$
    }
    @Test
    public void testReadModuleUsesTheCapturedBaseOrExtensionEventOnTheHostThread() throws Exception
    {
        var host = java.util.concurrent.Executors.newSingleThreadExecutor();
        var statuses = new java.util.ArrayList<IStatus>();
        Refusals.setSink(statuses::add);
        try
        {
            for (String eventProject : List.of("Base", "Ext")) //$NON-NLS-1$ //$NON-NLS-2$
            {
                statuses.clear();
                try (var journal = new ProjectRestartEvidence())
                {
                    journal.record(RestartEvidenceTestSupport.context(eventProject),
                        com._1c.g5.v8.dt.lifecycle.ServiceState.STARTED);
                    ResourceSet resourceSet = mock(ResourceSet.class);
                    NullPointerException failure = new NullPointerException();
                    failure.setStackTrace(new StackTraceElement[0]);
                    when(resourceSet.getResource(any(URI.class), org.mockito.ArgumentMatchers.anyBoolean()))
                        .thenAnswer(invocation -> { throw failure; });
                    int[] attempts = {0};
                    String answer = ReadToolExecution.dispatchReadTool("Ext", "Base", //$NON-NLS-1$ //$NON-NLS-2$
                        "BSL read test", () -> { //$NON-NLS-1$
                            if (++attempts[0] == 1)
                            {
                                // Production supplies the file owner, even when only the BASE has an event.
                                BslModuleModels.readModule(resourceSet, MODULE_URI, true,
                                    "Ext", name -> null); //$NON-NLS-1$
                                org.junit.Assert.fail("inner catch swallowed the restart"); //$NON-NLS-1$
                            }
                            return "ok"; //$NON-NLS-1$
                        }, e -> "mapped", work -> { //$NON-NLS-1$
                            try { host.submit(work).get(5, java.util.concurrent.TimeUnit.SECONDS); }
                            catch (Exception e) { throw new AssertionError(e); }
                        }, new ReadToolExecution.RetrySeams((name, budget) -> List.of(), () -> true, ms -> true,
                            () -> false, journal::evidence));
                    assertEquals("ok", answer); //$NON-NLS-1$
                    assertEquals(2, attempts[0]);
                    assertEquals(1, statuses.size());
                    assertEquals(IStatus.WARNING, statuses.get(0).getSeverity());
                    // A later read on the reused host thread must not borrow the previous base's event.
                    assertNull(host.submit(() ->
                        PlatformFailures.restartReason(failure, "Other")) //$NON-NLS-1$
                            .get(5, java.util.concurrent.TimeUnit.SECONDS));
                }
            }
        }
        finally
        {
            Refusals.setSink(null);
            host.shutdownNow();
            assertTrue(host.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS));
        }
    }

    @Test
    public void testReadModuleRethrowsStacklessNpeOnlyWithScopedEvidence()
    {
        ResourceSet resourceSet = mock(ResourceSet.class);
        NullPointerException failure = new NullPointerException();
        failure.setStackTrace(new StackTraceElement[0]);
        when(resourceSet.getResource(any(URI.class), org.mockito.ArgumentMatchers.anyBoolean()))
            .thenAnswer(invocation -> { throw failure; });
        try
        {
            BslModuleModels.readModule(resourceSet, MODULE_URI, true, "Base", name -> { //$NON-NLS-1$
                assertEquals("Base", name); //$NON-NLS-1$
                return "STARTED 7 ms ago"; //$NON-NLS-1$
            });
            org.junit.Assert.fail("must propagate to retrying dispatcher"); //$NON-NLS-1$
        }
        catch (NullPointerException thrown)
        {
            assertSame(failure, thrown);
        }
        assertNull(BslModuleModels.readModule(resourceSet, MODULE_URI, true, "Base", name -> null)); //$NON-NLS-1$
        assertNull(BslModuleModels.readModule(resourceSet, MODULE_URI, false, "Base", //$NON-NLS-1$
            name -> { throw new AssertionError("default loader must keep its null contract"); })); //$NON-NLS-1$
    }


    @Test
    public void rejectsTraversalAndNonModulesBeforeLookup()
    {
        IProject project = mock(IProject.class);
        for (String path : new String[] {"../src/Module.bsl", "CommonModules\\..\\Other.bsl",
                "Configuration.mdo", "/tmp/file.xml", "CommonModules/Example/Module.bsl.txt"})
        {
            try
            {
                BslModuleFiles.resolveModuleFile(project, path);
                org.junit.Assert.fail(path);
            }
            catch (IllegalArgumentException ex)
            {
                assertTrue(Refusals.messageOf(ex).contains("list_modules"));
            }
        }
        org.mockito.Mockito.verifyNoMoreInteractions(project);
    }

    @Test
    public void absoluteAndNetworkPathsAreRefusedBeforeAnyProjectLookup()
    {
        IProject project = mock(IProject.class);
        for (String path : new String[] {"C:/case550/Module.bsl", "\\\\192.0.2.1\\share\\Module.bsl", //$NON-NLS-1$ //$NON-NLS-2$
            "CommonModules/Calc/Module.bsl:extra.bsl"}) //$NON-NLS-1$
        {
            try
            {
                BslModuleFiles.resolveModuleFile(project, path);
                org.junit.Assert.fail(path);
            }
            catch (IllegalArgumentException expected)
            {
                assertTrue(Refusals.messageOf(expected), Refusals.messageOf(expected).contains("list_modules")); //$NON-NLS-1$
            }
        }
        org.mockito.Mockito.verifyZeroInteractions(project);
    }
}
