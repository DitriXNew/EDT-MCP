// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import static org.junit.Assert.*;
import java.io.StringReader;
import org.eclipse.xtext.parser.IParser;
import org.junit.BeforeClass;
import org.junit.Test;
import com._1c.g5.v8.dt.bsl.BslStandaloneSetup;
import com._1c.g5.v8.dt.bsl.model.Module;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.ModuleKind;

public class MethodExtractorTest
{
    private static IParser parser;
    @BeforeClass public static void setup()
    {
        parser = new BslStandaloneSetup().createInjectorAndDoEMFRegistration().getInstance(IParser.class);
    }

    static Module parse(String text)
    {
        var result = parser.parse(new StringReader(text));
        assertFalse("Fixture must parse", result.hasSyntaxErrors());
        return (Module) result.getRootASTElement();
    }

    @Test public void english()
    {
        String text = """
            #Region Public
            // Finds a product.
            // Parameters:
            //  Code - String - product code.
            // Returns:
            //  String - product name.
            Function FindProduct(Val Code) Export
                Return Code;
            EndFunction
            #EndRegion
            """;
        var docs = MethodExtractor.extract("base", "CommonModules/Products/Module.bsl", "English", false, parse(text));
        assertEquals(1, docs.size());
        var doc = docs.get(0);
        assertEquals("Products.FindProduct", doc.callPath());
        assertEquals("Function FindProduct(Val Code) Export", doc.signature());
        assertEquals("Find Product", doc.nameWords());
        assertEquals("publicApi", doc.visibility());
        assertEquals(7, doc.start());
        assertEquals(9, doc.end());
        assertEquals("Finds a product.", doc.description());
        assertEquals("Code - String - product code.", doc.parameters());
        assertEquals("String - product name.", doc.returns());
        assertEquals(64, doc.hash().length());
    }

    @Test public void russian()
    {
        String text = """
            #Область СлужебныйПрограммныйИнтерфейс
            // Ищет товар.
            Функция НайтиТовар(Знач Код) Экспорт
                Возврат Код;
            КонецФункции
            #КонецОбласти
            """;
        var doc = MethodExtractor.extract("ext", "Catalogs/Товары/ManagerModule.bsl", "Russian", true, parse(text)).get(0);
        assertEquals("Справочники.Товары.НайтиТовар", doc.callPath());
        assertEquals(ModuleKind.manager, doc.kind());
        assertEquals("internalApi", doc.visibility());
        assertEquals("Найти Товар", doc.nameWords());
        assertEquals(3, doc.start());
    }

    @Test public void duplicateNamesAndNestedRegionLocators()
    {
        String text = """
            #Region Public
            #Region Deprecated
            #If Server Then
            Procedure P() Export
            EndProcedure
            #Else
            Procedure p()
            EndProcedure
            #EndIf
            #EndRegion
            #EndRegion
            """;
        var docs = MethodExtractor.extract("base", "CommonModules/Test/Module.bsl", "English", false, parse(text));
        assertEquals(2, docs.size());
        assertEquals(0, docs.get(0).ordinal());
        assertEquals(1, docs.get(1).ordinal());
        assertTrue(docs.get(0).duplicate());
        assertTrue(docs.get(1).duplicate());
        assertTrue(docs.get(0).deprecated());
        assertEquals(java.util.List.of("Public", "Deprecated"), docs.get(0).regions());
        assertEquals(4, docs.get(0).start());
        assertEquals(5, docs.get(0).end());
        assertEquals(7, docs.get(1).start());
        assertNotEquals(docs.get(0).hash(), docs.get(1).hash());
        assertNotEquals(docs.get(0).key(), docs.get(1).key());
    }

    @Test public void pragmaAndLiteralSignaturePreserveDeclarationBytes()
    {
        String declaration = "Function Build(Val Text = \"a  b\") Export\r\n    Return Text;\r\nEndFunction";
        String text = "// Generates text.\r\n&AtServer\r\n" + declaration + "\r\n";
        var doc = MethodExtractor.extract("base", "CommonModules/Test/Module.bsl", "English", false, parse(text)).get(0);
        assertEquals("Generates text.", doc.description());
        assertEquals("Function Build(Val Text = \"a  b\") Export", doc.signature());
        assertEquals(3, doc.start());
        assertEquals(5, doc.end());
        assertEquals(MethodExtractor.hash(declaration), doc.hash());
    }
}

