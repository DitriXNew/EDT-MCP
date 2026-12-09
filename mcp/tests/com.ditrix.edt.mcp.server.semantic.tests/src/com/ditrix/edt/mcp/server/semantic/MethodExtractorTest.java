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
            // Устарела.
            // Ищет товар.
            // Параметры:
            // Код - Строка - код товара.
            // Возвращаемое значение:
            // Строка - имя товара.
            Функция НайтиТовар(Знач Код) Экспорт
                Возврат Код;
            КонецФункции
            #КонецОбласти
            """;
        var doc = MethodExtractor.extract("ext", "Catalogs/Товары/ManagerModule.bsl", "Russian", true, parse(text)).get(0);
        assertEquals("Справочники.Товары.НайтиТовар", doc.callPath());
        assertTrue(doc.description(), doc.description().contains("Ищет товар."));
        assertEquals("Код - Строка - код товара.", doc.parameters());
        assertEquals("Строка - имя товара.", doc.returns());
        assertTrue(doc.deprecated());
        assertEquals(ModuleKind.manager, doc.kind());
        assertEquals("internalApi", doc.visibility());
        assertEquals("Найти Товар", doc.nameWords());
        assertEquals(8, doc.start());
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
    @Test public void incompleteMethodDoesNotDiscardValidMethod()
    {
        var result = parser.parse(new StringReader("Procedure Valid() Export\nEndProcedure\nProcedure Broken("));
        var docs = MethodExtractor.extract("base", "CommonModules/Test/Module.bsl", "English", false,
            (Module) result.getRootASTElement());
        assertEquals(1, docs.size());
        assertEquals("Valid", docs.get(0).name());
    }

    @Test public void multilineAsyncAndExtensionAnnotationsNormalizeSignature()
    {
        for (String source : java.util.List.of(
            "// Description.\n&After(\"Original\")\nAsync Procedure Work(Val A, // inline\n B) Export\nEndProcedure\n",
            "// Описание.\n&Вместо(\"Исходная\")\nАсинх Процедура Work(Знач A, // inline\n B) Экспорт\nКонецПроцедуры\n")) {
            var docs = MethodExtractor.extract("base", "CommonModules/Test/Module.bsl", "English", false, parse(source));
            assertEquals(1, docs.size());
            var doc = docs.get(0);
            assertEquals(source.contains("&After") ? "Description." : "Описание.", doc.description());
            assertFalse(doc.signature(), doc.signature().contains("//"));
            assertFalse(doc.signature(), doc.signature().contains("\n"));
            assertTrue(doc.signature(), doc.signature().contains(", B)"));
        }
    }
    @Test public void externalObjectModuleKindAndLocator() {
        String path = "ExternalDataProcessors/Import/ObjectModule.bsl";
        var doc = MethodExtractor.extract("external", path, "English", false,
            parse("Procedure ImportData() Export\nEndProcedure")).get(0);
        assertEquals(ModuleKind.object, doc.kind());
        assertEquals("ExternalDataProcessors.Import.ObjectModule.ImportData", doc.callPath());
        assertEquals("external", doc.project());
    }
}