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

    @Test public void openingThematicBreakDoesNotSwallowHeadingAndRequirements() {
        var chunks = FolderChunker.markdown("P", "folder", "a.md",
            "---\n# Setup\nRequirements:\n- JDK 17\n- Maven\n---\nNext");
        assertTrue(chunks.stream().anyMatch(c -> c.headings().equals(List.of("a.md", "Setup"))
            && c.text().contains("Requirements:\n- JDK 17\n- Maven\n---")));
    }

    @Test public void spacedThematicBreakEndsListParagraphBeforeSetext() {
        for (String rule : List.of("* * *", "- - -", "_ _ _")) {
            for (String prefix : List.of("", "- item\ncontinued\n")) {
                var chunks = FolderChunker.markdown("P", "folder", "a.md",
                    prefix + rule + "\nTitle\n-----\nbody");
                assertEquals(rule, 2, chunks.size());
                assertEquals(List.of("a.md", "Title"), chunks.get(1).headings());
                assertEquals("Title\n-----\nbody", chunks.get(1).text());
            }
        }
    }

    @Test public void headingLedBlockIsNeverTakenForFrontMatter() {
        // Dropping real content is worse than indexing a commented YAML block as text.
        for (String body : List.of("runtime: Java 17", "Requirements: # Supported runtimes\n- Java 17")) {
            var chunks = FolderChunker.markdown("P", "folder", "a.md", "---\n# Setup\n" + body + "\n---\nNext");
            String all = chunks.stream().map(c -> c.text()).reduce("", (a, b) -> a + "\n" + b);
            assertTrue(all, chunks.stream().anyMatch(c -> c.headings().contains("Setup")));
            assertTrue(all, all.contains("Java 17"));
        }
    }

    @Test public void listContinuationFollowedByThematicBreakIsNotSetext() {
        for (String continuation : List.of("  continued", "continued")) {
            var chunks = FolderChunker.markdown("P", "folder", "a.md", "- item\n" + continuation + "\n---");
            assertEquals(1, chunks.size());
            assertEquals(List.of("a.md"), chunks.get(0).headings());
            assertEquals("- item\n" + continuation + "\n---", chunks.get(0).text());
        }
    }

    @Test public void markdownOversizeSplitsWithOverlapAndKeepsText() {
        var chunks = FolderChunker.markdown("P", "folder", "a.md",
            "# A\n" + "first ".repeat(65) + "\n\n" + "overlap ".repeat(40) + "\n\n" + "last ".repeat(75));
        assertEquals(2, chunks.size());
        assertTrue(chunks.get(0).text().contains("first"));
        assertTrue(chunks.get(0).text().contains("overlap"));
        assertTrue(chunks.get(1).text().contains("overlap"));
        assertTrue(chunks.get(1).text().contains("last"));
        assertEquals(3, FolderChunker.markdown("P", "folder", "a.md", "word ".repeat(400)).size());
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
    @Test public void characterBudgetIncludesAllMetadata() {
        for (String body : List.of("длинноеслово ".repeat(256), "LongIdentifier".repeat(300))) {
            var chunks = FolderChunker.markdown("P", "folder", "long/" + "path".repeat(40) + ".md",
                "# " + "title".repeat(30) + "\n" + body);
            assertTrue(chunks.size() > 1);
            assertTrue(chunks.stream().allMatch(c -> c.embedText().length() <= 768));
            var scenarios = FolderChunker.gherkin("P", "folder", "long.feature",
                "Feature: " + "header ".repeat(70) + "\n@tag\nScenario: Long\nGiven " + body);
            assertTrue(scenarios.size() > 1);
            assertTrue(scenarios.stream().allMatch(c -> c.embedText().length() <= 768));
        }
    }

    @Test public void setextThematicBreakAndDuplicateHeadings() {
        var chunks = FolderChunker.markdown("P", "folder", "a.md",
            "---\nordinary text\n---\n\nTitle\n===\nbody\n\nSub\n---\nfirst\n\n## Sub\nsecond");
        assertTrue(chunks.stream().anyMatch(c -> c.text().contains("ordinary text")));
        assertTrue(chunks.stream().anyMatch(c -> c.headings().equals(List.of("a.md", "Title", "Sub"))));
        assertEquals(chunks.size(), chunks.stream().map(TextDocument::key).distinct().count());
        assertEquals(2, chunks.stream().filter(c -> c.headings().equals(List.of("a.md", "Title", "Sub"))).count());
    }

    @Test public void russianFeatureAliasesAndTagsAcrossBlankLinesAndDocStrings() {
        for (String keyword : List.of("Функция", "Функциональность", "Фича")) {
            var chunks = FolderChunker.gherkin("P", "folder", "a.feature",
                "@feature\n\n" + keyword + ": Orders\n@scenario\n\n# comment\nСценарий: One\n"
                + "Дано a\n  \"\"\"\nScenario: fake\n  \"\"\"\nТо b\nСценарий: Two\nЗатем c");
            assertEquals(2, chunks.size());
            assertEquals("Orders", chunks.get(0).feature());
            assertEquals(List.of("@feature", "@scenario"), chunks.get(0).tags());
            assertTrue(chunks.get(0).text().contains("Scenario: fake"));
        }
    }
    @Test public void setextHeadingsOutsideFencesOnly() {
        var chunks = FolderChunker.markdown("P", "folder", "a.md",
            "Title\n===\nbody\n\nSub\n---\nbody\n\n```\nNot heading\n===\n```");
        assertEquals(2, chunks.size());
        assertEquals(List.of("a.md", "Title"), chunks.get(0).headings());
        assertEquals(List.of("a.md", "Title", "Sub"), chunks.get(1).headings());
        assertTrue(chunks.get(1).text().contains("Not heading"));
    }

    @Test public void repeatedHeadingChainGetsDistinctPartOrdinals() {
        var chunks = FolderChunker.markdown("P", "folder", "a.md", "# Same\nfirst\n# Same\nsecond");
        assertEquals(2, chunks.size());
        assertEquals(chunks.get(0).headings(), chunks.get(1).headings());
        assertNotEquals(chunks.get(0).key(), chunks.get(1).key());
        assertEquals(0, chunks.get(0).part());
        assertEquals(1, chunks.get(1).part());
    }

    @Test public void frontMatterMustBeShortAndYamlLike() {
        for (String prefix : List.of("---\nhttps://example.test\n---\n", "---\n" + "key: value\n".repeat(101) + "---\n")) {
            var chunks = FolderChunker.markdown("P", "folder", "a.md", prefix + "# Heading\ncontent");
            assertTrue(chunks.stream().anyMatch(c -> c.text().contains(prefix.split("\n")[1])));
        }
        assertFalse(FolderChunker.markdown("P", "folder", "a.md", "---\nkey: value\n---\n# Heading\ncontent")
            .stream().anyMatch(c -> c.text().contains("key: value")));
    }

    @Test public void gherkinTagsAcrossBlankLinesWithoutChangingDialect() {
        var chunks = FolderChunker.gherkin("P", "folder", "a.feature",
            "@feature\n\nFeature: Orders\n@scenario\n\n# comment\nScenario: One\nGiven item");
        assertEquals(List.of("@feature", "@scenario"), chunks.get(0).tags());
    }

    @Test public void docStringScenarioIsNotASeparateScenario() {
        var chunks = FolderChunker.gherkin("P", "folder", "a.feature",
            "Feature: Orders\nScenario: Real\nGiven text\n  \"\"\"\nScenario: Fake\n  \"\"\"\nThen done");
        assertEquals(1, chunks.size());
        assertEquals("Real", chunks.get(0).scenario());
        assertTrue(chunks.get(0).text().contains("Scenario: Fake"));
    }

    @Test public void russianStepAliasesAreBoundaries() {
        for (String step : List.of("То", "Затем", "Также", "К тому же", "А", "Иначе", "Значения:")) {
            var chunks = FolderChunker.gherkin("P", "folder", "a.feature",
                "Функционал: Заказ\nСценарий: Split\nДано " + "a".repeat(350)
                + "\nКогда " + "b".repeat(270) + "\n" + step + " " + "c".repeat(250));
            assertTrue(step, chunks.stream().anyMatch(c -> c.text().startsWith(step + " ")));
        }
    }

    @Test public void yamlListAndContinuationFrontMatterIsDropped() {
        var chunks = FolderChunker.markdown("P", "folder", "a.md",
            "---\ntitle: Guide\ntags:\n  - hiddenTag\n  - another\n# comment\n\ndescription: >\n  continuation\n---\n# Guide\nvisible");
        assertEquals(1, chunks.size());
        assertEquals("# Guide\nvisible", chunks.get(0).text());
        assertEquals(11, chunks.get(0).start());
    }

    @Test public void listFollowedByThematicBreakIsNotSetext() {
        for (String item : List.of("- item", "+ item", "* item", "1. item", "2) item")) {
            var chunks = FolderChunker.markdown("P", "folder", "a.md", item + "\n---\nbody");
            assertEquals(List.of("a.md"), chunks.get(0).headings());
            assertTrue(chunks.get(0).text().contains(item+"\n---"));
        }
    }
}
