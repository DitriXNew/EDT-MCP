/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.BitSet;
import java.util.List;

import org.junit.Test;

/** Literal data and supplied-position boundaries of the approved normalization contract (#1067). */
public class InvalidFileCharactersContextTest
{
    private static InvalidFileCharacters.Result all(String text, boolean enabled)
    {
        BitSet supplied = new BitSet();
        supplied.set(0, text.length());
        return InvalidFileCharacters.normalizeSupplied(text, supplied, enabled);
    }

    @Test
    public void codeAndCommentsChangeButStringDataDoesNot()
    {
        String text = "A = 1 \u2013 2; T = \"\u00a0\u00ad\"; // \u2014\n"; //$NON-NLS-1$
        InvalidFileCharacters.Result result = all(text, true);
        assertEquals("A = 1 - 2; T = \"\u00a0\u00ad\"; // -\n", result.text()); //$NON-NLS-1$
        assertEquals("EN DASH (U+2013) x1, EM DASH (U+2014) x1", result.summary()); //$NON-NLS-1$
        assertEquals("SOFT HYPHEN (U+00AD) x1, NO-BREAK SPACE (U+00A0) x1", result.keptSummary()); //$NON-NLS-1$
        assertEquals(List.of(1), result.keptLines());
        assertTrue(result.warning().contains("they are data")); //$NON-NLS-1$
    }

    @Test
    public void continuationsKeepDoubledQuotesAndUrlsWhileInterposedCommentsNormalize()
    {
        String text = "T = \"http://x\u2014\"\"y\n// \" \u2014\n\n  |z\u00a0\"; // \u2212\n"; //$NON-NLS-1$
        InvalidFileCharacters.Result result = all(text, true);
        assertEquals("T = \"http://x\u2014\"\"y\n// \" -\n\n  |z\u00a0\"; // -\n", result.text()); //$NON-NLS-1$
        assertEquals(List.of(1, 4), result.keptLines());
        assertEquals("EM DASH (U+2014) x1, MINUS SIGN (U+2212) x1", result.summary()); //$NON-NLS-1$
    }

    @Test
    public void anUnclosedQuoteProtectsTheUncertainTailIncludingLaterCode()
    {
        InvalidFileCharacters.Result result = all("A = \"x\u2014\nB = 1 \u2013 2;\n", true); //$NON-NLS-1$
        assertEquals("A = \"x\u2014\nB = 1 \u2013 2;\n", result.text()); //$NON-NLS-1$
        assertNull(result.summary());
        assertEquals(List.of(1, 2), result.keptLines());
    }

    @Test
    public void datesAreCodeAndCommentQuotesDoNotOpenStrings()
    {
        InvalidFileCharacters.Result result =
            all("D = '2026\u201312'; // \" \u2014\nA = 1 \u2212 2;", true); //$NON-NLS-1$
        assertEquals("D = '2026-12'; // \" -\nA = 1 - 2;", result.text()); //$NON-NLS-1$
        assertNull(result.keptSummary());
    }

    @Test
    public void optOutReportsWithoutChangingAnyCharacter()
    {
        String text = "A = 1 \u2013 2; // \u2014\r\nT = \"\u00a0\";"; //$NON-NLS-1$
        InvalidFileCharacters.Result result = all(text, false);
        assertEquals(text, result.text());
        assertNull(result.summary());
        assertEquals(List.of(1, 2), result.keptLines());
        assertTrue(result.warning().contains("normalizeInvalidCharacters=false")); //$NON-NLS-1$
    }

    @Test
    public void aFragmentUsesItsPositionInTheMultilineLiteralAndIgnoresOldForbiddenText()
    {
        String text = "// old \u2014\nT = \"SELECT\n |\u00a0\";\n"; //$NON-NLS-1$
        BitSet supplied = new BitSet();
        supplied.set(text.indexOf('\u00a0'));
        InvalidFileCharacters.Result result = InvalidFileCharacters.normalizeSupplied(text, supplied, true);
        assertEquals(text, result.text());
        assertEquals("NO-BREAK SPACE (U+00A0) x1", result.keptSummary()); //$NON-NLS-1$
        assertEquals(List.of(3), result.keptLines());
        assertNull(result.summary());
    }

    @Test
    public void replaceAllHasDifferentCodeAndLiteralReplacements()
    {
        String text = "A = 1 - 2;\nT = \"-\";\n"; //$NON-NLS-1$
        BitSet supplied = new BitSet();
        BslWholeWordReplace.Result replacement =
            BslWholeWordReplace.replace(text, "-", "\u2013", supplied); //$NON-NLS-1$ //$NON-NLS-2$
        InvalidFileCharacters.Result result =
            InvalidFileCharacters.normalizeSupplied(replacement.newContent(), supplied, true);
        assertEquals("A = 1 - 2;\nT = \"\u2013\";\n", result.text()); //$NON-NLS-1$
        assertEquals("EN DASH (U+2013) x1", result.summary()); //$NON-NLS-1$
        assertEquals("EN DASH (U+2013) x1", result.keptSummary()); //$NON-NLS-1$
        assertEquals(List.of(2), result.keptLines());
    }

    @Test
    public void countsAreFullWhileOnlyTwentyFinalLinesAreListed()
    {
        InvalidFileCharacters.Result result = all("T = \"\u2014\";\n".repeat(25), true); //$NON-NLS-1$
        assertEquals("EM DASH (U+2014) x25", result.keptSummary()); //$NON-NLS-1$
        assertEquals(20, result.keptLines().size());
        assertEquals(Integer.valueOf(20), result.keptLines().get(19));
        assertNull(result.summary());
    }

    @Test
    public void standaloneSourceReportsFollowItsSpliceWithoutChangingCounts()
    {
        InvalidFileCharacters.Result result =
            InvalidFileCharacters.normalizeSource("// \u2014\nT = \"\u00a0\";", true).shiftLines(12); //$NON-NLS-1$
        assertEquals("// -\nT = \"\u00a0\";", result.text()); //$NON-NLS-1$
        assertEquals(List.of(14), result.keptLines());
        assertEquals("EM DASH (U+2014) x1", result.summary()); //$NON-NLS-1$
    }

    @Test
    public void equalRawFragmentsCanStillChangeCodeAfterContextualNormalization()
    {
        String text = "A = 1 \u2013 2; T = \"\u2013\";"; //$NON-NLS-1$
        BitSet supplied = new BitSet();
        BslWholeWordReplace.Result replacement =
            BslWholeWordReplace.replace(text, "\u2013", "\u2013", supplied); //$NON-NLS-1$ //$NON-NLS-2$
        InvalidFileCharacters.Result result =
            InvalidFileCharacters.normalizeSupplied(replacement.newContent(), supplied, true);
        assertEquals("A = 1 - 2; T = \"\u2013\";", result.text()); //$NON-NLS-1$
        assertEquals("EN DASH (U+2013) x1", result.summary()); //$NON-NLS-1$
        assertEquals("EN DASH (U+2013) x1", result.keptSummary()); //$NON-NLS-1$
    }

    @Test
    public void nbspBeforeAnInterposedCommentDoesNotProtectLaterComments()
    {
        InvalidFileCharacters.Result result = all("T = \"a\n\u00a0// \u2014\n|b\"; // \u2014", true); //$NON-NLS-1$
        assertEquals("T = \"a\n // -\n|b\"; // -", result.text()); //$NON-NLS-1$
        assertEquals("EM DASH (U+2014) x2, NO-BREAK SPACE (U+00A0) x1", result.summary()); //$NON-NLS-1$
        assertNull(result.keptSummary());
    }

    @Test
    public void nbspBlankLinesAndContinuationIndentationAreOutsideStringData()
    {
        InvalidFileCharacters.Result result = all("T = \"a\n\u00a0\n\u00a0|\u00a0\"; // \u2014", true); //$NON-NLS-1$
        assertEquals("T = \"a\n \n |\u00a0\"; // -", result.text()); //$NON-NLS-1$
        assertEquals("EM DASH (U+2014) x1, NO-BREAK SPACE (U+00A0) x2", result.summary()); //$NON-NLS-1$
        assertEquals("NO-BREAK SPACE (U+00A0) x1", result.keptSummary()); //$NON-NLS-1$
        assertEquals(List.of(3), result.keptLines());
    }

    @Test
    public void retainedLinesCountCrlfFormedByRemovingSoftHyphens()
    {
        InvalidFileCharacters.Result result = all("//before\r\u00ad\nA = \"\u00a0\";\n", true); //$NON-NLS-1$
        assertEquals("//before\r\nA = \"\u00a0\";\n", result.text()); //$NON-NLS-1$
        assertEquals(List.of(2), result.keptLines());
        assertEquals(List.of(9), result.shiftLines(7).keptLines());
    }

    @Test
    public void emittedLinesSpanSuppliedAndOriginalTextAndKeepRealEmptyLines()
    {
        String text = "//old\r\u00ad\nA = \"\u00a0\";\r\u00ad\n\nB = \"\u2014\";\rC = \"\u2013\";"; //$NON-NLS-1$
        BitSet supplied = new BitSet();
        supplied.set(6, text.length());
        InvalidFileCharacters.Result result = InvalidFileCharacters.normalizeSupplied(text, supplied, true);
        assertEquals(List.of(2, 4, 5), result.keptLines());
    }

    @Test
    public void removedSoftHyphensFormCommentTokensBeforeQuotesAreClassified()
    {
        InvalidFileCharacters.Result result = all("/\u00ad/ \"x\u2014\"", true); //$NON-NLS-1$
        assertEquals("// \"x-\"", result.text()); //$NON-NLS-1$
        assertEquals("EM DASH (U+2014) x1, SOFT HYPHEN (U+00AD) x1", result.summary()); //$NON-NLS-1$
        assertNull(result.keptSummary());
    }

    @Test
    public void removedSoftHyphensRevealContinuationsAndInterposedComments()
    {
        String text = "T = \"a\n\u00ad/\u00ad/ \"\u2014\n\u00ad|b\u2014\"; // \u2014"; //$NON-NLS-1$
        InvalidFileCharacters.Result result = all(text, true);
        assertEquals("T = \"a\n// \"-\n|b\u2014\"; // -", result.text()); //$NON-NLS-1$
        assertEquals("EM DASH (U+2014) x2, SOFT HYPHEN (U+00AD) x3", result.summary()); //$NON-NLS-1$
        assertEquals("EM DASH (U+2014) x1", result.keptSummary()); //$NON-NLS-1$
        assertEquals(List.of(3), result.keptLines());
    }

    @Test
    public void aNewlyRevealedContinuationIsDataFromItsFirstEmittedCharacter()
    {
        InvalidFileCharacters.Result result = all("T = \"a\n\u00ad|b\u2014\"; // \u2014", true); //$NON-NLS-1$
        assertEquals("T = \"a\n|b\u2014\"; // -", result.text()); //$NON-NLS-1$
        assertEquals("EM DASH (U+2014) x1, SOFT HYPHEN (U+00AD) x1", result.summary()); //$NON-NLS-1$
        assertEquals("EM DASH (U+2014) x1", result.keptSummary()); //$NON-NLS-1$
    }

    @Test
    public void emittedLexingStillPreservesUncertainTailsAndUnsuppliedSoftHyphens()
    {
        String text = "T = \"a\n\u00ad|b\u2014\nno continuation\u2014"; //$NON-NLS-1$
        assertEquals(text, all(text, true).text());
        String original = "/\u00ad/ \"x\u2014\""; //$NON-NLS-1$
        BitSet supplied = new BitSet();
        supplied.set(original.indexOf('\u2014'));
        InvalidFileCharacters.Result result = InvalidFileCharacters.normalizeSupplied(original, supplied, true);
        assertEquals(original, result.text());
        assertNull(result.summary());
        assertEquals("EM DASH (U+2014) x1", result.keptSummary()); //$NON-NLS-1$
        assertEquals(original, all(original, false).text());
    }
}
