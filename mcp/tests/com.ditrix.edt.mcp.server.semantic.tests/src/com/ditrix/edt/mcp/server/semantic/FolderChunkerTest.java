// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import static org.junit.Assert.*;
import java.util.List;
import org.junit.Test;

public class FolderChunkerTest {
    @Test public void aTestPreviewShowsTheFeatureHeaderTheRuleAndTheWholeScenario() {
        String feature = String.join("\n",
            "# language: en",
            "@orders",
            "Feature: Orders",
            "  Reserves goods for orders.",
            "",
            "Background:",
            "  Given a stock",
            "",
            "Rule: Free balance",
            "  Only free stock is reserved.",
            "",
            "  # Covers the shortage case.",
            "  @shortage",
            "  Scenario: Not enough stock",
            "    Given an order for 5 items",
            "    When I reserve it",
            "    Then the reservation fails",
            "",
            "  Scenario: Enough stock",
            "    Given an order for 1 item");
        var scenario = FolderChunker.gherkin("P", "f", "a.feature", feature).get(0);
        assertEquals(String.join("\n",
            "# language: en",
            "@orders",
            "Feature: Orders",
            "  Reserves goods for orders.",
            "",
            "Rule: Free balance",
            "  Only free stock is reserved.",
            "",
            "  # Covers the shortage case.",
            "  @shortage",
            "  Scenario: Not enough stock",
            "    Given an order for 5 items",
            "    When I reserve it",
            "    Then the reservation fails"), FolderChunker.scenarioPreview(feature, scenario.start(), scenario.end()));
        assertNull(FolderChunker.scenarioPreview(feature, 99, 100));
    }

    @Test public void aTestPreviewLeavesOutTheVariablesSection() {
        String feature = String.join("\n",
            "#language: en",
            "@tree",
            "Feature: Receipts",
            "  Postponed receipts.",
            "",
            "Variables:",
            "import \"Variables.feature\"",
            "",
            "Receipt = ",
            "\"\"\"xml",
            "<CheckPackage>",
            "\"\"\"",
            "",
            "Background:",
            "  Given a client",
            "",
            "Scenario: Postpone",
            "  When I postpone the receipt");
        var scenario = FolderChunker.gherkin("P", "f", "a.feature", feature).get(0);
        assertEquals(String.join("\n", "#language: en", "@tree", "Feature: Receipts", "  Postponed receipts.", "",
            "Scenario: Postpone", "  When I postpone the receipt"), FolderChunker.scenarioPreview(feature, scenario.start(), scenario.end()));
        // Ordinary prose that starts with "import" or ends with a colon stays in the description.
        String prose = String.join("\n", "Feature: Duties", "  Calculates", "  import duties for overseas orders.", "  Notes:",
            "  rounded per line.", "", "\u041f\u0435\u0440\u0435\u043c\u0435\u043d\u043d\u044b\u0435:", "X = 1", "", "Scenario: S", "  When I calculate");
        var first = FolderChunker.gherkin("P", "f", "a.feature", prose).get(0);
        assertEquals(String.join("\n", "Feature: Duties", "  Calculates", "  import duties for overseas orders.", "  Notes:",
            "  rounded per line.", "", "Scenario: S", "  When I calculate"), FolderChunker.scenarioPreview(prose, first.start(), first.end()));
    }

    @Test public void aRussianTestPreviewKeepsTheHeaderAndSteps() {
        String feature = String.join("\n",
            "#language: ru",
            "\u0424\u0443\u043d\u043a\u0446\u0438\u043e\u043d\u0430\u043b: \u0417\u0430\u043a\u0430\u0437\u044b",
            "",
            "\u0421\u0446\u0435\u043d\u0430\u0440\u0438\u0439: \u0420\u0435\u0437\u0435\u0440\u0432",
            "  \u0414\u0430\u043d\u043e \u0437\u0430\u043a\u0430\u0437",
            "  \u041a \u0442\u043e\u043c\u0443 \u0436\u0435 \u0441\u043a\u043b\u0430\u0434");
        var scenario = FolderChunker.gherkin("P", "f", "a.feature", feature).get(0);
        String shown = FolderChunker.scenarioPreview(feature, scenario.start(), scenario.end());
        assertEquals(String.join("\n", "#language: ru",
            "\u0424\u0443\u043d\u043a\u0446\u0438\u043e\u043d\u0430\u043b: \u0417\u0430\u043a\u0430\u0437\u044b", "",
            "\u0421\u0446\u0435\u043d\u0430\u0440\u0438\u0439: \u0420\u0435\u0437\u0435\u0440\u0432",
            "  \u0414\u0430\u043d\u043e \u0437\u0430\u043a\u0430\u0437",
            "  \u041a \u0442\u043e\u043c\u0443 \u0436\u0435 \u0441\u043a\u043b\u0430\u0434"), shown);
        var tokens = FolderChunker.gherkinTokens(shown);
        var keywords = tokens.stream().filter(t -> t.kind() == BslHighlighter.Kind.KEYWORD)
            .map(t -> shown.substring(t.start(), t.start() + t.length())).toList();
        assertEquals(List.of("\u0424\u0443\u043d\u043a\u0446\u0438\u043e\u043d\u0430\u043b:",
            "\u0421\u0446\u0435\u043d\u0430\u0440\u0438\u0439:", "\u0414\u0430\u043d\u043e",
            "\u041a \u0442\u043e\u043c\u0443 \u0436\u0435"), keywords);
        assertEquals(BslHighlighter.Kind.COMMENT, tokens.get(0).kind());
    }

    @Test public void gherkinTokensMarkTagsTablesAndSkipDocStrings() {
        String text = String.join("\n", "@smoke", "Scenario: A", "  Given rows", "    | a | b |", "    \"\"\"", "    # not a comment", "    \"\"\"", "  Examples:");
        var tokens = FolderChunker.gherkinTokens(text);
        var shown = tokens.stream().map(t -> t.kind() + ":" + text.substring(t.start(), t.start() + t.length())).toList();
        assertEquals(List.of("PREPROCESSOR:@smoke", "KEYWORD:Scenario:", "KEYWORD:Given", "OPERATOR:|", "OPERATOR:|", "OPERATOR:|",
            "KEYWORD:Examples:"), shown);
    }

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
        // The range covers the whole scenario, steps included, for the reader.
        assertEquals(11, first.start());
        assertEquals(14, first.end());
        assertEquals("Example: Add item\n# example comment", first.text());
        assertTrue(first.embedText().contains("Description"));
        assertTrue(first.embedText().contains("Rule: Ordering"));
        for (String step : List.of("Given a user", "Given stock", "When I add it")) {
            assertFalse(step, first.embedText().contains(step));
        }
        assertEquals("Scenario Outline: Pay", chunks.get(1).text());
        assertEquals(20, chunks.get(1).end());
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
        assertFalse(chunks.get(0).embedText().contains("Дано склад"));
        assertEquals("Структура сценария: Оплата", chunks.get(1).text());
        assertEquals("ru", chunks.get(1).language());
        var mixed = FolderChunker.gherkin("P", "folder", "mixed.feature",
            "Feature: mixed\n" + "header ".repeat(100) + "\nСценарий: split\n" + "Given data\n".repeat(300));
        assertEquals(1, mixed.size());
        assertEquals("Сценарий: split", mixed.get(0).text());
        assertFalse(mixed.get(0).header().contains("header ".repeat(65)));
        assertEquals(303, mixed.get(0).end());
    }
    @Test public void characterBudgetIncludesAllMetadata() {
        for (String body : List.of("длинноеслово ".repeat(256), "LongIdentifier".repeat(300))) {
            var chunks = FolderChunker.markdown("P", "folder", "long/" + "path".repeat(40) + ".md",
                "# " + "title".repeat(30) + "\n" + body);
            assertTrue(chunks.size() > 1);
            assertTrue(chunks.stream().allMatch(c -> c.embedText().length() <= 768));
            var scenarios = FolderChunker.gherkin("P", "folder", "long.feature",
                "Feature: " + "header ".repeat(70) + "\n@tag\nScenario: Long\n" + body + "\n# " + body + "\nGiven " + body);
            assertEquals(1, scenarios.size());
            assertTrue(scenarios.get(0).text().length() <= 4 * 768);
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
            assertEquals("Сценарий: One\n# comment", chunks.get(0).text());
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
        assertEquals("Scenario: Real", chunks.get(0).text());
        assertEquals(7, chunks.get(0).end());
    }

    @Test public void russianStepAliasesEndTheDescriptionAndAreNotIndexed() {
        for (String step : List.of("Дано", "То", "Затем", "Также", "К тому же", "А", "Иначе", "Значения:")) {
            var chunks = FolderChunker.gherkin("P", "folder", "a.feature",
                "Функционал: Заказ\nСценарий: Split\nОписание сценария\n" + step + " шаг\nне описание\n# комментарий");
            assertEquals(step, "Сценарий: Split\nОписание сценария\n# комментарий", chunks.get(0).text());
        }
    }

    @Test public void commentsKeepHumanTextNotCommentedOutStepsTablesOrTitles() {
        var chunks = FolderChunker.gherkin("P", "folder", "a.feature", """
            #language: en
            # Sales acceptance suite
            Feature: Orders
              Checks the order flow.
              # TODO: split the suite
              Background:
                # background note
                Given a user
              Scenario: Pay
                The customer pays the order.
                # Step group: fill the header
                Given an order
                # And I click "Post" button
                # | amount |
                # Scenario: retired
                # @wip
                # check the totals: they must match
                Then it is paid
            """);
        assertEquals(1, chunks.size());
        assertEquals("Scenario: Pay\nThe customer pays the order.\n# Step group: fill the header\n# check the totals: they must match",
            chunks.get(0).text());
        assertTrue(chunks.get(0).header(), chunks.get(0).header().contains("# Sales acceptance suite"));
        assertTrue(chunks.get(0).header(), chunks.get(0).header().contains("Checks the order flow."));
        assertTrue(chunks.get(0).header(), chunks.get(0).header().contains("# TODO: split the suite"));
        assertFalse(chunks.get(0).header(), chunks.get(0).header().contains("background note"));
        assertFalse(chunks.get(0).header(), chunks.get(0).header().contains("language"));
    }

    @Test public void exportScenariosAreNotIndexed() {
        assertEquals(List.of(), FolderChunker.gherkin("P", "folder", "a.feature",
            "#language: en\n@ExportScenarios\n@tree\nFeature: export scenarios\nScenario: open the price list\nGiven I open it"));
        var chunks = FolderChunker.gherkin("P", "folder", "b.feature",
            "Feature: Mixed\n@exportscenarios\nScenario: Library\nGiven a\nScenario: Real test\nGiven b");
        assertEquals(1, chunks.size());
        assertEquals("Real test", chunks.get(0).scenario());
        assertEquals("Ordinals keep their place in the file", 1, chunks.get(0).ordinal());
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

    @Test public void atxHeadingsKeepTheirTitlesAndClosingHashesGo() {
        assertEquals(new FolderChunker.AtxHeading(2, "Setup"), FolderChunker.atxHeading("   ## Setup ##  "));
        assertEquals(new FolderChunker.AtxHeading(1, "C#"), FolderChunker.atxHeading("# C#"));
        assertEquals(new FolderChunker.AtxHeading(1, "a #b"), FolderChunker.atxHeading("#\ta #b #"));
        assertEquals(new FolderChunker.AtxHeading(1, ""), FolderChunker.atxHeading("#  "));
        assertNull(FolderChunker.atxHeading("# "));
        assertNull(FolderChunker.atxHeading("#Title"));
        assertNull(FolderChunker.atxHeading("#### Deep"));
        assertNull(FolderChunker.atxHeading("    # Code"));
    }

    @Test(timeout = 10_000) public void aLongHeadingLineIsReadInLinearTime() {
        String line = "# a" + " ".repeat(200_000) + "x";
        assertEquals(new FolderChunker.AtxHeading(1, "a" + " ".repeat(200_000) + "x"), FolderChunker.atxHeading(line));
        String closed = "# a" + " ".repeat(200_000) + "x" + " ".repeat(200_000) + "#";
        assertEquals("a" + " ".repeat(200_000) + "x", FolderChunker.atxHeading(closed).title());
    }
}
