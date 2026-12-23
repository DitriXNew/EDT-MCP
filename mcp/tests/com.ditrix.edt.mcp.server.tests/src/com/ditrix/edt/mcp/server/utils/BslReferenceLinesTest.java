/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.xtext.parser.IParser;
import org.junit.Test;

import com._1c.g5.v8.dt.bsl.BslStandaloneSetup;
import com._1c.g5.v8.dt.bsl.model.FeatureAccess;

/** The lines read from the text must be the lines EDT gives when it loads the module. */
public class BslReferenceLinesTest
{
    private static final List<String> ENGLISH = List.of(
        "#Region Public", //$NON-NLS-1$
        "#If Server Then", //$NON-NLS-1$
        "Var Shared;", //$NON-NLS-1$
        "// A comment naming Products", //$NON-NLS-1$
        "&AtServer", //$NON-NLS-1$
        "Function First(Item,", //$NON-NLS-1$
        "\tOther = Undefined) Export", //$NON-NLS-1$
        "\tQuiet = 1;", //$NON-NLS-1$
        "\tReturn Quiet;", //$NON-NLS-1$
        "EndFunction", //$NON-NLS-1$
        "#Region Inner", //$NON-NLS-1$
        "Procedure Second() Export", //$NON-NLS-1$
        "\tIf True Then", //$NON-NLS-1$
        "\t\tText = \"SELECT", //$NON-NLS-1$
        "\t\t|EndProcedure\";", //$NON-NLS-1$
        "\t\tRef = Catalogs.Products", //$NON-NLS-1$
        "\t\t\t.EmptyRef();", //$NON-NLS-1$
        "\tEndIf;", //$NON-NLS-1$
        "\t#Region Body", //$NON-NLS-1$
        "\tFind(1,", //$NON-NLS-1$
        "\t\tCatalogs.products);", //$NON-NLS-1$
        "\t#EndRegion", //$NON-NLS-1$
        "EndProcedure", //$NON-NLS-1$
        "#EndRegion", //$NON-NLS-1$
        "#EndIf", //$NON-NLS-1$
        "#EndRegion", //$NON-NLS-1$
        "Procedure Third()", //$NON-NLS-1$
        "\tNoise = Second();", //$NON-NLS-1$
        "EndProcedure", //$NON-NLS-1$
        "", //$NON-NLS-1$
        "Shared = Catalogs.Products.EmptyRef();"); //$NON-NLS-1$

    private static final List<String> RUSSIAN = List.of(
        "#Область Программный", //$NON-NLS-1$
        "&НаСервере", //$NON-NLS-1$
        "Функция Первая() Экспорт", //$NON-NLS-1$
        "\tВозврат 1;", //$NON-NLS-1$
        "КонецФункции", //$NON-NLS-1$
        "", //$NON-NLS-1$
        "Процедура Вторая(Товар) Экспорт", //$NON-NLS-1$
        "\tДля Каждого Строка Из Товар Цикл", //$NON-NLS-1$
        "\t\tСсылка = Справочники.Товары.ПустаяСсылка();", //$NON-NLS-1$
        "\tКонецЦикла;", //$NON-NLS-1$
        "КонецПроцедуры", //$NON-NLS-1$
        "#КонецОбласти"); //$NON-NLS-1$

    @Test
    public void linesMatchTheLoadedModule()
    {
        assertEquals(List.of(16, 21, 31), assertSameLines(ENGLISH, "Products")); //$NON-NLS-1$
        assertEquals(List.of(9), assertSameLines(RUSSIAN, "\u0422\u043E\u0432\u0430\u0440\u044B")); //$NON-NLS-1$
    }

    /** A module EDT parses with errors: the tree, and so the lines, are the same in both. */
    @Test
    public void linesMatchWhereEdtReportsSyntaxErrors()
    {
        assertSameLines(BslTestModules.RUSSIAN_MARKERS, null);
        assertSameLines(BslTestModules.ENGLISH_MARKERS, null);
        List<String> broken = new ArrayList<>(ENGLISH);
        broken.set(7, "\tQuiet = = (1;"); //$NON-NLS-1$
        assertSameLines(broken, "Products"); //$NON-NLS-1$
    }

    /** A place the text does not hold gets no line instead of a guessed one. */
    @Test
    public void aPlaceTheTextDoesNotHoldGetsNoLine()
    {
        for (String fragment : List.of("/0/@declareStatements.99/@item", "/0/@noSuchFeature.0", "/1", "other")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        {
            URI place = URI.createURI("module.bsl").appendFragment(fragment); //$NON-NLS-1$
            assertEquals(Map.of(), find(ENGLISH, List.of(place)));
        }
        assertEquals(Map.of(), find(ENGLISH, List.of(URI.createURI("module.bsl")))); //$NON-NLS-1$
    }

    private static List<Integer> assertSameLines(List<String> lines, String name)
    {
        Map<URI, Integer> expected = places(lines, name);
        assertFalse("the fixture mentions " + name, expected.isEmpty()); //$NON-NLS-1$

        assertEquals(expected, find(lines, expected.keySet()));

        return expected.values().stream().sorted().distinct().toList();
    }

    private static Map<URI, Integer> find(List<String> lines, Collection<URI> sources)
    {
        IParser parser = new BslStandaloneSetup().createInjectorAndDoEMFRegistration().getInstance(IParser.class);
        return BslReferenceLines.find(parser, String.join("\r\n", lines) + "\r\n", sources); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** The feature accesses of that name ({@code null}: of any) in the module as EDT loads it, with their lines. */
    private static Map<URI, Integer> places(List<String> lines, String name)
    {
        Map<URI, Integer> places = new HashMap<>();
        for (Iterator<EObject> all = BslTestModules.parse(lines).eAllContents(); all.hasNext();)
        {
            EObject element = all.next();
            if (element instanceof FeatureAccess access
                && (name == null || name.equalsIgnoreCase(access.getName())))
            {
                places.put(EcoreUtil.getURI(access), BslSourceLocations.getStartLine(access));
            }
        }
        return places;
    }
}
