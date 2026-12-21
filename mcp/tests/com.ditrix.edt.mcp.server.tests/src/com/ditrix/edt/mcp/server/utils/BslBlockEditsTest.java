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
        int limit = Math.min(original.size(), result.size());
        int prefix = 0;
        while (prefix < limit && original.get(prefix).equals(result.get(prefix)))
        {
            prefix++;
        }
        int suffix = 0;
        while (suffix < limit - prefix
            && original.get(original.size() - 1 - suffix).equals(result.get(result.size() - 1 - suffix)))
        {
            suffix++;
        }
        BslBlockEdits.Splice splice = new BslBlockEdits.Splice(prefix, original.size() - suffix,
            result.subList(prefix, result.size() - suffix));
        return BslBlockEdits.boundaryViolation(original, splice, result, "mode=replaceLines", 0);
    }

    /** An edit's own range anchors its splice: deleting the first of two equal lines is not the second. */
    @Test
    public void aSpliceKeepsTheRangeTheEditNamed()
    {
        List<String> original = List.of("Procedure A()", "\tX = 1;", "\tX = 1;", "EndProcedure"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        List<String> result = List.of("Procedure A()", "\tX = 1;", "EndProcedure"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        BslBlockEdits.Splice first = BslBlockEdits.Splice.covering(original, result, 1, 2);
        assertEquals(1, first.start);
        assertEquals(2, first.end);
        assertTrue(first.lines.isEmpty());
        // Widened only where the result differs outside the range.
        BslBlockEdits.Splice wider = BslBlockEdits.Splice.covering(original, List.of("Procedure A()"), 1, 2); //$NON-NLS-1$
        assertEquals(1, wider.start);
        assertEquals(4, wider.end);
        BslBlockEdits.Splice one = BslBlockEdits.Splice.covering(MODULE, with(MODULE, 4, "    X = 5;"), 4, 5);
        assertEquals(4, one.start);
        assertEquals(5, one.end);
        assertEquals(List.of("    X = 5;"), one.lines);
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

    /** Two edits that rewrite one line are refused by both indexes, an insertion inside a range too. */
    @Test
    public void conflictingClaimsAreRefusedNamingBothIndexes()
    {
        BslBlockEdits.Claim a = new BslBlockEdits.Claim(0, 3, 6, false);
        BslBlockEdits.Claim b = new BslBlockEdits.Claim(4, 5, 7, false);
        String error = BslBlockEdits.conflict(List.of(b, a));
        assertNotNull(error);
        assertTrue(error, error.contains("edits[0] (lines 4-6) and edits[4] (lines 6-7) overlap"));
        assertNotNull(BslBlockEdits.conflict(List.of(a, new BslBlockEdits.Claim(2, 4, 4, false))));
    }

    /** Adjacent ranges, insertions at one point or at a range's edge, and parts of one edit do not conflict. */
    @Test
    public void adjacentClaimsAndInsertionsAtOnePointDoNotConflict()
    {
        assertNull(BslBlockEdits.conflict(List.of(new BslBlockEdits.Claim(0, 3, 4, false),
            new BslBlockEdits.Claim(1, 4, 5, false), new BslBlockEdits.Claim(2, 5, 5, false),
            new BslBlockEdits.Claim(3, 5, 5, false), new BslBlockEdits.Claim(4, 3, 3, false))));
        assertNull(BslBlockEdits.conflict(List.of(new BslBlockEdits.Claim(0, 0, 4, true),
            new BslBlockEdits.Claim(0, 2, 6, true))));
    }

    /** Method insertions and deletions share the blank lines between methods; a line edit of them does not. */
    @Test
    public void methodSeamsShareBlankLinesOnly()
    {
        BslBlockEdits.Claim insertion = new BslBlockEdits.Claim(0, 6, 7, true);
        assertNull(BslBlockEdits.conflict(List.of(insertion, new BslBlockEdits.Claim(1, 6, 7, true))));
        assertNull(BslBlockEdits.conflict(List.of(insertion, new BslBlockEdits.Claim(1, 6, 10, true))));
        assertNotNull(BslBlockEdits.conflict(List.of(insertion, new BslBlockEdits.Claim(1, 6, 7, false))));
    }

    /** An edit that opens a method it does not close leaves a module the scan cannot read: refused. */
    @Test
    public void anEditThatLeavesAMethodOpenLosesJudgeability()
    {
        assertNull(BslBlockEdits.judgeabilityLost(MODULE, MODULE, "mode=insertLines"));
        String error = BslBlockEdits.judgeabilityLost(MODULE, with(MODULE, 0, "Var Counter;", "Procedure C()"),
            "mode=insertLines");
        assertNotNull(error);
        assertTrue(error, error.contains("on a line of its own"));
        String inline = BslBlockEdits.judgeabilityLost(MODULE,
            with(MODULE, 9, "EndFunction", "", "Procedure C() EndProcedure"), "mode=append");
        assertNotNull(inline);
        assertTrue(inline, inline.startsWith("mode=append leaves a module the method scan cannot read"));
        // A blank module has nothing to protect, an unreadable one nothing to keep.
        assertNull(BslBlockEdits.judgeabilityLost(List.of("", " "), List.of("Procedure C() EndProcedure"), "mode=create"));
        assertNull(BslBlockEdits.judgeabilityLost(List.of("Procedure A()"), List.of("Procedure A() EndProcedure"),
            "mode=append"));
    }

    /** A deleted method the module still declares (a batch moved it) is not reported as still called. */
    @Test
    public void aMovedMethodIsNotStillCalled()
    {
        List<String> moved = List.of("Procedure B()", "    A();", "EndProcedure", "", "Procedure A()", "EndProcedure");
        assertTrue(BslBlockEdits.stillCalled(moved, List.of("A")).isEmpty());
        assertEquals(1, BslBlockEdits.stillCalled(moved.subList(0, 3), List.of("A")).size());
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
