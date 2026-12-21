/**
 * MCP Server for EDT
 * Copyright (C) 2026 Diversus23 (https://github.com/Diversus23)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

/**
 * #1430: the splice engine of block edits and the method-boundary rule. The rule is judged by the line scanner
 * over text whose literals and comments are masked, so keywords inside them are no boundary.
 */
public class BslBlockEditsTest
{
    private static final List<String> MODULE = List.of(
        "Var Counter;", //                       1
        "", //                                   2
        "// Doc of A", //                        3
        "Procedure A()", //                      4
        "    X = 1;", //                         5
        "EndProcedure", //                       6
        "", //                                   7
        "Function B()", //                       8
        "    Return 2;", //                      9
        "EndFunction"); //                       10

    private static final List<String> RU_MODULE = List.of(
        "\u041f\u0435\u0440\u0435\u043c \u0421\u0447\u0435\u0442\u0447\u0438\u043a;", // Перем Счетчик;
        "",
        "\u041f\u0440\u043e\u0446\u0435\u0434\u0443\u0440\u0430 \u0410()", // Процедура А()
        "    \u0425 = 1;",
        "\u041a\u043e\u043d\u0435\u0446\u041f\u0440\u043e\u0446\u0435\u0434\u0443\u0440\u044b", // КонецПроцедуры
        "",
        "\u0424\u0443\u043d\u043a\u0446\u0438\u044f \u0411()", // Функция Б()
        "    \u0412\u043e\u0437\u0432\u0440\u0430\u0442 2;", // Возврат 2;
        "\u041a\u043e\u043d\u0435\u0446\u0424\u0443\u043d\u043a\u0446\u0438\u0438"); // КонецФункции

    private static List<String> with(List<String> lines, int index, String... replacement)
    {
        List<String> result = new ArrayList<>(lines);
        result.remove(index);
        result.addAll(index, List.of(replacement));
        return result;
    }

    private static String boundary(List<String> original, List<String> result)
    {
        BslBlockEdits.Splice splice = BslBlockEdits.Splice.between(0, original, result);
        return BslBlockEdits.boundaryViolation(original, splice, result, "mode=replaceLines");
    }

    /** An edit's own range anchors its splice: deleting the first of two equal lines is not the second. */
    @Test
    public void aSpliceKeepsTheRangeTheEditNamed()
    {
        List<String> original = List.of("Procedure A()", "\tX = 1;", "\tX = 1;", "EndProcedure"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        List<String> result = List.of("Procedure A()", "\tX = 1;", "EndProcedure"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals(2, BslBlockEdits.Splice.between(0, original, result).start);
        BslBlockEdits.Splice first = BslBlockEdits.Splice.covering(0, original, result, 1, 2);
        assertEquals(1, first.start);
        assertEquals(2, first.end);
        assertTrue(first.lines.isEmpty());
        // Widened only where the result differs outside the range.
        BslBlockEdits.Splice wider = BslBlockEdits.Splice.covering(0, original, List.of("Procedure A()"), 1, 2); //$NON-NLS-1$
        assertEquals(1, wider.start);
        assertEquals(4, wider.end);
    }

    @Test
    public void theSpliceIsTheSmallestChangedRange()
    {
        BslBlockEdits.Splice splice = BslBlockEdits.Splice.between(3, MODULE, with(MODULE, 4, "    X = 5;"));
        assertEquals(3, splice.index);
        assertEquals(4, splice.start);
        assertEquals(5, splice.end);
        assertEquals(List.of("    X = 5;"), splice.lines);
    }

    @Test
    public void anEditInsideOneMethodPassesInBothDialects()
    {
        assertNull(boundary(MODULE, with(MODULE, 4, "    X = 1;", "    Y = 2;")));
        assertNull(boundary(RU_MODULE, with(RU_MODULE, 3, "    \u0425 = 5;")));
    }

    @Test
    public void anEditOutsideEveryMethodPasses()
    {
        assertNull(boundary(MODULE, with(MODULE, 0, "Var Counter, Total;")));
        assertNull(boundary(RU_MODULE, with(RU_MODULE, 0, "\u041f\u0435\u0440\u0435\u043c \u0418\u0442\u043e\u0433;")));
    }

    @Test
    public void anEditAcrossTwoMethodsIsRefusedNamingThem()
    {
        List<String> result = new ArrayList<>(MODULE);
        result.subList(5, 8).clear();
        result.add(5, "    Y = 1;");
        String error = boundary(MODULE, result);
        assertNotNull(error);
        assertTrue(error, error.contains("crosses the boundary of method A, B"));
        assertTrue(error, error.contains("replaceMethod"));
    }

    @Test
    public void anEditFromModuleCodeIntoAMethodIsRefused()
    {
        List<String> result = new ArrayList<>(MODULE);
        result.subList(0, 4).clear();
        result.add(0, "Procedure A()");
        assertNotNull(boundary(MODULE, result));
    }

    @Test
    public void addingADeclarationOutsideMethodsIsRefusedInBothDialects()
    {
        String error = boundary(MODULE, with(MODULE, 1, "", "Procedure C()", "EndProcedure", ""));
        assertNotNull(error);
        assertTrue(error, error.contains("adds Procedure c"));
        assertTrue(error, error.contains("insertBefore, insertAfter or append"));
        assertNotNull(boundary(RU_MODULE, with(RU_MODULE, 1, "",
            "\u041f\u0440\u043e\u0446\u0435\u0434\u0443\u0440\u0430 \u0412()",
            "\u041a\u043e\u043d\u0435\u0446\u041f\u0440\u043e\u0446\u0435\u0434\u0443\u0440\u044b", "")));
    }

    /** A second declaration of an existing name is named with its line and replaceMethod. */
    @Test
    public void addingASecondDeclarationOfANameNamesTheFirst()
    {
        String error = boundary(MODULE, with(MODULE, 1, "", "function b()", "EndFunction", ""));
        assertTrue(error, error.contains("(adds Function b); 'B' is already declared at line 8 of the module as read, "
            + "so change it with replaceMethod instead. Nothing was written."));
        String other = boundary(MODULE, with(MODULE, 1, "", "Procedure C()", "EndProcedure", ""));
        assertFalse(other, other.contains("already declared"));
    }

    @Test
    public void renamingOrRetypingAMethodIsRefused()
    {
        assertNotNull(boundary(MODULE, with(MODULE, 3, "Procedure Renamed()")));
        assertNotNull(boundary(MODULE, with(MODULE, 7, "Procedure B()")));
    }

    @Test
    public void removingATerminatorIsRefused()
    {
        assertNotNull(boundary(MODULE, with(MODULE, 5, "    // gone")));
    }

    @Test
    public void keywordsInACommentAreNoBoundary()
    {
        assertNull(boundary(MODULE, with(MODULE, 0, "// Procedure C() EndProcedure Function D()")));
        assertNull(boundary(RU_MODULE, with(RU_MODULE, 0,
            "// \u041f\u0440\u043e\u0446\u0435\u0434\u0443\u0440\u0430 \u0412() \u041a\u043e\u043d\u0435\u0446\u041f\u0440\u043e\u0446\u0435\u0434\u0443\u0440\u044b")));
    }

    @Test
    public void keywordsInAStringLiteralAreNoBoundary()
    {
        assertNull(boundary(MODULE, with(MODULE, 4, "    X = \"EndProcedure Function D()\";")));
        assertNull(boundary(RU_MODULE, with(RU_MODULE, 3,
            "    \u0425 = \"\u041a\u043e\u043d\u0435\u0446\u041f\u0440\u043e\u0446\u0435\u0434\u0443\u0440\u044b\";")));
    }

    @Test
    public void keywordsInAMultiLineQueryTextAreNoBoundary()
    {
        assertNull(boundary(MODULE, with(MODULE, 4,
            "    Query = \"SELECT",
            "    |Procedure C()",
            "    |EndProcedure",
            "    |Function D() FROM T\";")));
        assertNull(boundary(RU_MODULE, with(RU_MODULE, 3,
            "    \u0417\u0430\u043f\u0440\u043e\u0441 = \"\u0412\u042b\u0411\u0420\u0410\u0422\u042c",
            "    |\u041f\u0440\u043e\u0446\u0435\u0434\u0443\u0440\u0430 \u0412()",
            "    |\u041a\u043e\u043d\u0435\u0446\u041f\u0440\u043e\u0446\u0435\u0434\u0443\u0440\u044b\";")));
    }

    @Test
    public void anUnterminatedModuleIsUnjudgeable()
    {
        assertNull(BslBlockEdits.unjudgeable(MODULE));
        String why = BslBlockEdits.unjudgeable(List.of("Procedure A()", "    X = 1;"));
        assertNotNull(why);
        assertTrue(why, why.contains("no terminator"));
    }

    @Test
    public void composeAppliesInModuleOrderWhateverTheCallOrder()
    {
        BslBlockEdits.Splice first = BslBlockEdits.Splice.between(0, MODULE, with(MODULE, 0, "Var Total;"));
        BslBlockEdits.Splice second = BslBlockEdits.Splice.between(1, MODULE, with(MODULE, 4, "    X = 7;"));
        BslBlockEdits.Splice third = BslBlockEdits.Splice.between(2, MODULE, with(MODULE, 8, "    Return 9;"));
        List<String> expected = with(with(with(MODULE, 0, "Var Total;"), 4, "    X = 7;"), 8, "    Return 9;");
        assertEquals(expected, BslBlockEdits.compose(MODULE, List.of(first, second, third)).lines);
        assertEquals(expected, BslBlockEdits.compose(MODULE, List.of(third, second, first)).lines);
        assertEquals(expected, BslBlockEdits.compose(MODULE, List.of(second, third, first)).lines);
    }

    @Test
    public void compositionOfLineCountChangesKeepsOriginalPositions()
    {
        BslBlockEdits.Splice grow = new BslBlockEdits.Splice(0, 4, 5, List.of("    X = 1;", "    X = 2;", "    X = 3;"));
        BslBlockEdits.Splice shrink = new BslBlockEdits.Splice(1, 8, 9, List.of());
        BslBlockEdits.Composition composed = BslBlockEdits.compose(MODULE, List.of(shrink, grow));
        assertNull(composed.error);
        assertEquals(11, composed.lines.size());
        assertEquals("    X = 3;", composed.lines.get(6));
        assertEquals("Function B()", composed.lines.get(9));
        assertEquals("EndFunction", composed.lines.get(10));
        assertEquals("5-7", composed.placed.get(0));
        assertEquals("none", composed.placed.get(1));
    }

    @Test
    public void overlappingSplicesAreRefusedNamingBothIndexes()
    {
        BslBlockEdits.Splice a = new BslBlockEdits.Splice(0, 3, 6, List.of("x"));
        BslBlockEdits.Splice b = new BslBlockEdits.Splice(4, 5, 7, List.of("y"));
        String error = BslBlockEdits.compose(MODULE, List.of(a, b)).error;
        assertNotNull(error);
        assertTrue(error, error.contains("edits[0] (lines 4-6) and edits[4] (lines 6-7) overlap"));
        BslBlockEdits.Splice inside = new BslBlockEdits.Splice(2, 4, 4, List.of("z"));
        assertNotNull(BslBlockEdits.compose(MODULE, List.of(a, inside)).error);
    }

    @Test
    public void adjacentSplicesAndInsertionsAtOnePointCompose()
    {
        BslBlockEdits.Splice a = new BslBlockEdits.Splice(0, 3, 4, List.of("Procedure A() // x"));
        BslBlockEdits.Splice b = new BslBlockEdits.Splice(1, 4, 5, List.of("    X = 2;"));
        BslBlockEdits.Splice atEnd = new BslBlockEdits.Splice(2, 5, 5, List.of("    Y = 1;"));
        BslBlockEdits.Splice atEndToo = new BslBlockEdits.Splice(3, 5, 5, List.of("    Z = 1;"));
        BslBlockEdits.Composition composed = BslBlockEdits.compose(MODULE, List.of(atEndToo, b, atEnd, a));
        assertNull(composed.error);
        assertEquals(List.of("Procedure A() // x", "    X = 2;", "    Y = 1;", "    Z = 1;", "EndProcedure"),
            composed.lines.subList(3, 8));
    }

    @Test
    public void aBatchThatSplitsAMethodBetweenTwoEditsIsRefused()
    {
        // Together the two edits declare a method neither declares alone: the composition is judged as well.
        List<String> openOnly = with(MODULE, 0, "Var Counter;", "Procedure C()");
        List<String> closeOnly = with(MODULE, 1, "EndProcedure");
        BslBlockEdits.Splice open = BslBlockEdits.Splice.between(0, MODULE, openOnly);
        BslBlockEdits.Splice close = BslBlockEdits.Splice.between(1, MODULE, closeOnly);
        BslBlockEdits.Composition composed = BslBlockEdits.compose(MODULE, List.of(open, close));
        assertNotNull(BslBlockEdits.compositionViolation(MODULE, List.of(open, close), java.util.Arrays.asList(null, null),
            new boolean[] { true, true }, composed, composed.lines));
    }

    @Test
    public void lineArgumentsAreCheckedAgainstTheModuleAsRead()
    {
        assertNull(BslBlockEdits.lineRangeError("x", 1, 10, 10));
        assertNotNull(BslBlockEdits.lineRangeError("x", 0, 1, 10));
        assertNotNull(BslBlockEdits.lineRangeError("x", 3, 2, 10));
        assertTrue(BslBlockEdits.lineRangeError("x", 1, 11, 10).contains("has 10 lines"));
        assertNotNull(BslBlockEdits.lineRangeError("x", null, 1, 10));
        assertNull(BslBlockEdits.afterLineError("x", 0, 10));
        assertNull(BslBlockEdits.afterLineError("x", 10, 10));
        assertNotNull(BslBlockEdits.afterLineError("x", 11, 10));
        assertNotNull(BslBlockEdits.afterLineError("x", -1, 10));
    }
}
