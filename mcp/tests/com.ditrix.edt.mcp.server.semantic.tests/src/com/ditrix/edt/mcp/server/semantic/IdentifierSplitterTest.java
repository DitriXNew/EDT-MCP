// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import static org.junit.Assert.*;
import java.util.List;
import org.junit.Test;

public class IdentifierSplitterTest
{
    @Test public void identifiers()
    {
        assertEquals("НДС По Ставке", IdentifierSplitter.words("НДСПоСтавке"));
        assertEquals("HTTP Запрос", IdentifierSplitter.words("HTTPЗапрос"));
        assertEquals("Общего Назначения Значение Реквизита Объекта",
            IdentifierSplitter.words("ОбщегоНазначения.ЗначениеРеквизитаОбъекта"));
        assertEquals("xml файл", IdentifierSplitter.words("xmlфайл"));
        assertEquals("XML Parser 42 Value 2", IdentifierSplitter.words("XMLParser42_Value2"));
        assertEquals("HTTP Server", IdentifierSplitter.words("HTTPServer"));
        assertEquals("Строка JSON В XML 2", IdentifierSplitter.words("СтрокаJSONВXML2"));
        assertEquals("GCP из GTIN", IdentifierSplitter.words("GCPизGTIN"));
        assertEquals("XDTO из Структуры", IdentifierSplitter.words("XDTOизСтруктуры"));
        assertEquals("GTIN по Таблице", IdentifierSplitter.words("GTINпоТаблице"));
        assertEquals("JSON или XML", IdentifierSplitter.words("JSONилиXML"));
    }

    @Test public void analyzerChains() throws Exception
    {
        try (var en = new KeywordAnalyzer("en", false);
             var sig = new KeywordAnalyzer("en", true);
             var ru = new KeywordAnalyzer("ru", true);
             var generic = new KeywordAnalyzer("generic", false))
        {
            assertEquals(List.of("procedur", "execut", "export"), en.tokens("ProcedureExecuteExport"));
            assertEquals(List.of("execut"), sig.tokens("ProcedureExecuteExport"));
            assertEquals(List.of("значен", "реквизит"), ru.tokens("Функция ЗначениеРеквизита Экспорт"));
            assertEquals(List.of("cafe","xml","файл","12"), generic.tokens("Café_XML_файл12"));
            assertEquals(List.of("gcp", "из", "gtin", "json", "или", "xml"),
                generic.tokens("GCPизGTIN JSONилиXML"));
        }
    }

    @Test public void emitsLinearOffsets() throws Exception
    {
        var tokenizer = new org.apache.lucene.analysis.standard.StandardTokenizer();
        tokenizer.setReader(new java.io.StringReader("HTTPЗапрос 1_ABC"));
        try (var stream = new IdentifierSplitter(tokenizer)) {
            var term = stream.addAttribute(org.apache.lucene.analysis.tokenattributes.CharTermAttribute.class);
            var offsets = stream.addAttribute(org.apache.lucene.analysis.tokenattributes.OffsetAttribute.class);
            var positions = stream.addAttribute(org.apache.lucene.analysis.tokenattributes.PositionIncrementAttribute.class);
            var tokens = new java.util.ArrayList<String>();
            stream.reset();
            while (stream.incrementToken()) {
                assertEquals(1, positions.getPositionIncrement());
                tokens.add(term.toString() + ":" + offsets.startOffset() + "-" + offsets.endOffset());
            }
            stream.end();
            assertEquals(List.of("HTTP:0-4", "Запрос:4-10", "1:11-12", "ABC:13-16"), tokens);
        }
    }
}

