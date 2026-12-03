/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.List;

import org.junit.Test;

/** Contextual replacement must bound the emitted text, including when a huge raw expansion shrinks. */
public class BslWholeWordNormalizationTest
{
    @Test
    public void reviewSoftHyphenExpansionFitsAfterNormalization()
    {
        String content = "// X\n".repeat(21); //$NON-NLS-1$
        String source = "Y" + "\u00ad".repeat(499999); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(500000, source.length());
        assertEquals(10500084L, content.length() + 21L * (source.length() - 1));
        BslWholeWordReplace.Result result =
            BslWholeWordReplace.replaceNormalized(content, "X", source, true); //$NON-NLS-1$
        assertTrue(result.failureMessage(), result.replaced());
        assertEquals("// Y\n".repeat(21), result.newContent()); //$NON-NLS-1$
        assertEquals(105, result.newContent().length());
        assertEquals(21, result.replacements());
        assertEquals("1-21", result.replacedLinesText()); //$NON-NLS-1$
        assertEquals("SOFT HYPHEN (U+00AD) x10499979", result.characters().summary()); //$NON-NLS-1$
    }

    @Test
    public void aLiteralExpansionAndAnOptOutStillRespectTheEmittedLimit()
    {
        String source = "Y" + "\u00ad".repeat(499999); //$NON-NLS-1$ //$NON-NLS-2$
        BslWholeWordReplace.Result literal = BslWholeWordReplace.replaceNormalized(
            "T = \"X\";\n".repeat(21), "X", source, true); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(literal.replaced());
        assertTrue(literal.failureMessage(), literal.failureMessage().contains("10500168")); //$NON-NLS-1$
        BslWholeWordReplace.Result optOut = BslWholeWordReplace.replaceNormalized(
            "// X\n".repeat(21), "X", source, false); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(optOut.replaced());
        assertTrue(optOut.failureMessage(), optOut.failureMessage().contains("10500084")); //$NON-NLS-1$
    }

    @Test
    public void theBoundAppliesAfterPerOccurrenceContextIncludingUncertainTails()
    {
        String source = "Y\u00ad"; //$NON-NLS-1$
        BslWholeWordReplace.Result result = BslWholeWordReplace.replaceNormalized(
            "// X\nT = \"X\";", "X", source, true, 15); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(result.failureMessage(), result.replaced());
        assertEquals("// Y\nT = \"Y\u00ad\";", result.newContent()); //$NON-NLS-1$
        assertEquals(List.of(2), result.characters().keptLines());
        assertEquals("SOFT HYPHEN (U+00AD) x1", result.characters().summary()); //$NON-NLS-1$
        assertEquals("SOFT HYPHEN (U+00AD) x1", result.characters().keptSummary()); //$NON-NLS-1$
        BslWholeWordReplace.Result uncertain = BslWholeWordReplace.replaceNormalized(
            "T = \"unclosed\n// X", "X", source, true, 17); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(uncertain.replaced());
    }

    @Test
    public void quotePairsAndCommentStartsCanCrossReplacementSeams()
    {
        BslWholeWordReplace.Result result = BslWholeWordReplace.replaceNormalized(
            "T = \"a~\"\u2014\"; // ~\n", "~", "\u00ad\"", true); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(result.failureMessage(), result.replaced());
        assertEquals("T = \"a\u00ad\"\"\u2014\"; // \"\n", result.newContent()); //$NON-NLS-1$
        assertEquals("SOFT HYPHEN (U+00AD) x1", result.characters().keptSummary()); //$NON-NLS-1$
        assertEquals("SOFT HYPHEN (U+00AD) x1", result.characters().summary()); //$NON-NLS-1$
        BslWholeWordReplace.Result comment = BslWholeWordReplace.replaceNormalized(
            "/~\n", "~", "/\u2014", true); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals("//-\n", comment.newContent()); //$NON-NLS-1$
    }

    @Test
    public void replacementCanFormCrlfAcrossAnOriginalSuppliedSeam()
    {
        BslWholeWordReplace.Result result = BslWholeWordReplace.replaceNormalized(
            "//before\rX\nA = \"X\";\n", "X", "\u00ad", true); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(result.failureMessage(), result.replaced());
        assertEquals("//before\r\nA = \"\u00ad\";\n", result.newContent()); //$NON-NLS-1$
        assertEquals(List.of(2), result.characters().keptLines());
    }

    @Test
    public void reviewEqualEnDashesChangeCodeAndKeepLiteralData()
    {
        BslWholeWordReplace.Result result = BslWholeWordReplace.replaceNormalized(
            "A = 1 \u2013 2; T = \"\u2013\";", "\u2013", "\u2013", true); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals("A = 1 - 2; T = \"\u2013\";", result.newContent()); //$NON-NLS-1$
        assertEquals("EN DASH (U+2013) x1", result.characters().summary()); //$NON-NLS-1$
        assertEquals("EN DASH (U+2013) x1", result.characters().keptSummary()); //$NON-NLS-1$
    }

    @Test
    public void emittedCommentAndContinuationTokensCrossSuppliedOriginalSeams()
    {
        BslWholeWordReplace.Result comment = BslWholeWordReplace.replaceNormalized(
            "X\n".repeat(2), "X", "/\u00ad/ \"x\u2014\"", true); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals("// \"x-\"\n".repeat(2), comment.newContent()); //$NON-NLS-1$
        BslWholeWordReplace.Result seam = BslWholeWordReplace.replaceNormalized(
            "/X\n", "X", "\u00ad/ \"x\u2014\"", true); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals("// \"x-\"\n", seam.newContent()); //$NON-NLS-1$
        BslWholeWordReplace.Result joined = BslWholeWordReplace.replaceNormalized(
            "/X/ \"x\u2014\"; // X\n", "X", "\u00ad", true); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals("// \"x\u2014\"; // \n", joined.newContent()); //$NON-NLS-1$
        BslWholeWordReplace.Result continuation = BslWholeWordReplace.replaceNormalized(
            "T = \"a\nX|bX\"; // X\n", "X", "\u00ad", true); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals("T = \"a\n|bX\"; // \n", continuation.newContent()); //$NON-NLS-1$
    }
}
