/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

import org.junit.Test;

/** Tests for {@link EnclosingMethods}: which method each line of a module is attributed to. */
public class EnclosingMethodsTest
{
    private static final String BODY = "module body"; //$NON-NLS-1$

    /** The label of every line, {@code null} for one the text cannot tell. */
    private static List<String> labels(String... lines)
    {
        List<String> labels = new ArrayList<>();
        for (EnclosingMethods.Place place : EnclosingMethods.of(List.of(lines),
            IntStream.range(0, lines.length).toArray()))
        {
            labels.add(place == null ? null : place.label());
        }
        return labels;
    }

    private static List<String> expected(Object... countsAndLabels)
    {
        List<String> labels = new ArrayList<>();
        for (int i = 0; i < countsAndLabels.length; i += 2)
        {
            for (int n = 0; n < (Integer)countsAndLabels[i]; n++)
            {
                labels.add((String)countsAndLabels[i + 1]);
            }
        }
        return labels;
    }

    @Test
    public void testBothLanguagesAndTheModuleBodyAroundTheMethods()
    {
        assertEquals(expected(2, BODY, 3, "Function CalcPrice", 1, BODY, 3, "Procedure Записать", 1, BODY), //$NON-NLS-1$ //$NON-NLS-2$
            labels("Var Total;", "", //$NON-NLS-1$ //$NON-NLS-2$
                "Function CalcPrice(Rate) Export", "    Return Rate;", "EndFunction", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                "", //$NON-NLS-1$
                "Процедура Записать() Экспорт", "    Итог = 1;", "КонецПроцедуры // Записать", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                "Total = 0;")); //$NON-NLS-1$
    }

    @Test
    public void testAsyncMethodsAndASignatureOverSeveralLines()
    {
        assertEquals(expected(5, "Function Загрузить", 4, "Procedure Send"), //$NON-NLS-1$ //$NON-NLS-2$
            labels("Асинх Функция Загрузить(Адрес,", "    Параметры = Неопределено, // Процедура Лишняя()", //$NON-NLS-1$ //$NON-NLS-2$
                "    Знач Срок = 5) Экспорт", "    Возврат Адрес;", "КонецФункции", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                "Async", "Procedure Send(A,", "    B)", "endprocedure")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    }

    @Test
    public void testKeywordsInCommentsAndLiteralsAreNotBoundaries()
    {
        assertEquals(expected(9, "Procedure Run"), //$NON-NLS-1$
            labels("Procedure Run(Mode = \"EndProcedure\")", //$NON-NLS-1$
                "    // EndProcedure", "    // Function Other()", //$NON-NLS-1$ //$NON-NLS-2$
                "    Text = \"first", "    |EndProcedure", "    |Function Another()\";", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                "    Object.", "    EndProcedure();", //$NON-NLS-1$ //$NON-NLS-2$
                "EndProcedure")); //$NON-NLS-1$
    }

    @Test
    public void testAnnotationsAndTheDocCommentBelongToTheMethodBelowThem()
    {
        assertEquals(expected(5, "Procedure Ext_Write", 1, BODY, 3, "Function Расш_Цена", 2, BODY), //$NON-NLS-1$ //$NON-NLS-2$
            labels("// Runs before the base method.", "&AtServer", "&Before(\"Write\")", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                "Procedure Ext_Write()", "EndProcedure", //$NON-NLS-1$ //$NON-NLS-2$
                "", //$NON-NLS-1$
                "&Вместо(\"Цена\")", "Функция Расш_Цена()", "КонецФункции", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                "#Region Tail", "#EndRegion")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("a comment a blank line separates from the declaration is the module's", //$NON-NLS-1$
            expected(2, BODY, 2, "Procedure Run"), //$NON-NLS-1$
            labels("// Section: writes.", "", "Procedure Run()", "EndProcedure")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    }

    @Test
    public void testABrokenMethodIsNotNamedWhileItsNeighboursAre()
    {
        assertEquals(expected(2, "Procedure First", 3, null, 2, "Procedure Last"), //$NON-NLS-1$ //$NON-NLS-2$
            labels("Procedure First()", "EndProcedure", //$NON-NLS-1$ //$NON-NLS-2$
                "Function Broken()", "    Return 1;", "", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                "Procedure Last()", "EndProcedure")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("a comment between a broken method and the next one may be either's", //$NON-NLS-1$
            expected(3, null, 2, "Procedure Last"), //$NON-NLS-1$
            labels("Function Broken()", "    Return 1;", "    // tail", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                "Procedure Last()", "EndProcedure")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testAModuleWhoseBoundariesAreHiddenNamesNothing()
    {
        assertEquals("the declaration is split across lines", expected(5, null), //$NON-NLS-1$
            labels("Procedure First()", "EndProcedure", "Procedure Second", "()", "EndProcedure")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        assertEquals("a terminator no declaration claims", expected(5, null), //$NON-NLS-1$
            labels("Procedure First()", "EndProcedure", "Procedure 2nd()", "    A = 1;", "EndProcedure")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
    }

    @Test
    public void testAnEmptyModuleHasNoPlaces()
    {
        assertEquals(List.of(), EnclosingMethods.of(List.of(), new int[0]));
    }

    @Test
    public void testTheKeywordGateLetsEveryDeclarationAndTerminatorThrough()
    {
        for (String line : List.of("Procedure A()", "\tEndPROCEDURE", "async function A()", "ENDFUNCTION;", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "ПРОЦЕДУРА А()", "Асинх функция А()", "конецпроцедуры", "x = 1; КонецФункции")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        {
            assertTrue(line, BslDeclarationShape.mentionsMethodKeyword(line));
        }
        for (String line : List.of("", "Price = Proc(Func);", "Цена = Процент + Фун;", "#Region Private")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        {
            assertFalse(line, BslDeclarationShape.mentionsMethodKeyword(line));
        }
    }
}
