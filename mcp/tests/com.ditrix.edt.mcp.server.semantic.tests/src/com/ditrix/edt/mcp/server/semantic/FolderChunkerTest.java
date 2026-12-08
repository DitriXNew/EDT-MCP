// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import static org.junit.Assert.*;
import java.util.List;
import org.junit.Test;

public class FolderChunkerTest {
    @Test public void markdownHeadingsFrontMatterFencesAndCoordinates() {
        var chunks = FolderChunker.markdown("P", "folder", "sub/Guide.MD", """
            ---
            secret: ignored
            ---
            # First
            Intro
            ### Deep
            Code:
            ```bsl
            # Not a heading
            Function Find()
            ```
            ### Next
            Last
            """);
        assertEquals(3, chunks.size());
        assertEquals(List.of("Guide.MD", "First", "Deep"), chunks.get(1).headings());
        assertEquals(List.of("Guide.MD", "First", "Next"), chunks.get(2).headings());
        assertEquals(4, chunks.get(0).start());
        assertEquals(6, chunks.get(1).start());
        assertEquals(11, chunks.get(1).end());
        assertTrue(chunks.get(1).text().contains("# Not a heading"));
        assertTrue(chunks.get(1).embedText().startsWith("sub/Guide.MD\nGuide.MD > First > Deep\n"));
        assertFalse(chunks.stream().anyMatch(c -> c.text().contains("secret")));
        assertEquals("documentation:[\"folder\",\"sub/Guide.MD\",[\"Guide.MD\",\"First\",\"Deep\"],0]", chunks.get(1).key());
    }

    @Test public void markdownOversizeSplitsWithOverlapAndKeepsText() {
        var chunks = FolderChunker.markdown("P", "folder", "a.md",
            "# A\n" + "first ".repeat(115) + "\n\n" + "overlap ".repeat(100) + "\n\n" + "last ".repeat(110));
        assertEquals(2, chunks.size());
        assertTrue(chunks.get(0).text().contains("first"));
        assertTrue(chunks.get(0).text().contains("overlap"));
        assertTrue(chunks.get(1).text().contains("overlap"));
        assertTrue(chunks.get(1).text().contains("last"));
        assertEquals(2, FolderChunker.markdown("P", "folder", "a.md", "word ".repeat(400)).size());
    }

    @Test public void gherkinEnglishRuleExampleOutlineTagsAndBackground() {
        var chunks = FolderChunker.gherkin("P", "folder", "a.feature", """
            # language: en
            @feature
            Feature: Orders
              Description
              Background:
                Given a user
              @rule
              Rule: Ordering
                Background:
                  Given stock
                @example @smoke
                # example comment
                Example: Add item
                  When I add it
                @outline
                Scenario Outline: Pay
                  Then pay <amount>
                  Examples:
                    | amount |
                    | 2 |
            """);
        assertEquals(2, chunks.size());
        var first = chunks.get(0);
        assertEquals("Orders", first.feature());
        assertEquals("Add item", first.scenario());
        assertEquals(List.of("@feature", "@rule", "@example", "@smoke"), first.tags());
        assertEquals(11, first.start());
        assertTrue(first.text().contains("# example comment"));
        assertFalse(first.text().contains("Given a user"));
        assertTrue(first.embedText().contains("Given a user"));
        assertTrue(first.embedText().contains("Given stock"));
        assertTrue(chunks.get(1).text().contains("| 2 |"));
        assertEquals("tests:[\"folder\",\"a.feature\",1,0]", chunks.get(1).key());
    }

    @Test public void russianAndMixedDialectAndLongScenario() {
        var chunks = FolderChunker.gherkin("P", "folder", "ru.feature", """
            # language: ru
            Функционал: Заказ
            Контекст:
              Дано склад
            Правило: Продажа
              @тег
              Пример: Купить
                Когда покупаю
              Структура сценария: Оплата
                Тогда оплачиваю
                Примеры:
                | сумма |
                | 1 |
            """);
        assertEquals(2, chunks.size());
        assertEquals("Купить", chunks.get(0).scenario());
        assertEquals(List.of("@тег"), chunks.get(0).tags());
        assertTrue(chunks.get(0).embedText().contains("Дано склад"));
        assertTrue(chunks.get(1).text().contains("Примеры:"));
        assertEquals("ru", chunks.get(1).language());
        var mixed = FolderChunker.gherkin("P", "folder", "mixed.feature",
            "Feature: mixed\n" + "header ".repeat(100) + "\nСценарий: split\n" + "Given data\n".repeat(300));
        assertTrue(mixed.size() >= 3);
        assertTrue(mixed.stream().allMatch(c -> c.scenario().equals("split") && !c.header().contains("header ".repeat(65))));
    }
}
