// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.Test;
import org.mockito.ArgumentCaptor;
import com.ditrix.edt.mcp.server.protocol.ServerResponses;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.*;

public class SemanticSearchToolTest
{
    @Test public void descriptionIsExact()
    {
        assertEquals("Find existing BSL methods by meaning (also project documentation and Gherkin tests). "
            + "Matches each method's name, signature and doc comment, not its body: use search_in_code for exact text in code. "
            + "Write the query in an indexed project's code language (named in every result).",
            new SemanticSearchTool(() -> null).getDescription());
    }

    @Test public void schemaDeclaresExactRequiredAndOptionalParameters()
    {
        var schema = com.google.gson.JsonParser.parseString(new SemanticSearchTool(() -> null).getInputSchema()).getAsJsonObject();
        var properties = schema.getAsJsonObject("properties");
        assertEquals("Page size (default top, maximum 50).",
            properties.getAsJsonObject("limit").get("description").getAsString());
        assertEquals("How many best-ranked candidates to return besides exact-name matches (default 20, maximum 100).",
            properties.getAsJsonObject("top").get("description").getAsString());
        assertEquals("integer", properties.getAsJsonObject("top").get("type").getAsString());
        assertEquals(Set.of("projects", "query", "moduleKinds", "visibility", "includeDeprecated", "hybrid", "sources", "top", "limit", "offset"),
            properties.keySet());
        assertEquals("[\"query\"]", schema.getAsJsonArray("required").toString());
        assertEquals("[\"methods\",\"documentation\",\"tests\"]",
            properties.getAsJsonObject("sources").getAsJsonObject("items").getAsJsonArray("enum").toString());
        assertEquals("[\"common\",\"manager\",\"object\",\"other\",\"form\"]",
            properties.getAsJsonObject("moduleKinds").getAsJsonObject("items").getAsJsonArray("enum").toString());
    }

    @Test public void absentServiceIsActionable()
    {
        String result = new SemanticSearchTool().execute(Map.of("projects", "[\"P\"]", "query", "find"));
        assertTrue(ServerResponses.isErrorResponse(result));
        assertTrue(result, result.contains("optional semantic-search feature"));
        assertTrue(result, result.contains("2026.2+"));
    }

    @Test public void mapsAllParametersAndRendersPage()
    {
        var service = mock(SemanticSearchService.class);
        var coverage = new Coverage(Readiness.indexing, List.of(new SourceCoverage(Source.methods,
            "common|manager", 2, 3, 0, "pending")), "Partial", Map.of("ERP", "Russian", "MyExt", "English"));
        when(service.search(any())).thenReturn(new SearchResult(coverage, 8, List.of(
            new MethodHit(new Location("P", "CommonModules/X|Y/Module.bsl", 2, 4),
                "Find", 2, "hash", true, true, "Find()", "one|two\nthree"),
            new DocumentationHit(new Location("P", "docs/a.md", 5, 6), List.of("Heading"), "text"))));
        String result = new SemanticSearchTool(() -> service).execute(Map.of(
            "projects", "[\"P\"]", "query", "Find", "moduleKinds", "[\"common\",\"form\"]",
            "visibility", "all", "includeDeprecated", "false", "sources", "[\"methods\",\"documentation\"]",
            "limit", "2", "offset", "3", "hybrid", "true"));
        var captor = ArgumentCaptor.forClass(SearchRequest.class);
        verify(service).search(captor.capture());
        assertEquals(new SearchRequest(Set.of("P"), "Find", Set.of(ModuleKind.common, ModuleKind.form), Visibility.all,
            false, Set.of(Source.methods, Source.documentation), 2, 3, true, 20), captor.getValue());
        assertTrue(result, result.contains("Code language: Russian (ERP); English (MyExt). Keyword and hybrid ranking need queries in it; dense ranking also matches other languages."));
        assertTrue(result, result.contains("next page: offset=5"));
        assertTrue(result, result.contains("X\\|Y"));
        assertTrue(result, result.contains("one\\|two"));
        assertTrue(result, result.contains("read_module_source startLine/endLine"));
        assertTrue(result, result.contains("[deprecated]"));
        assertTrue(result, result.contains("documentation"));
    }

    @Test public void hitsAndCoverageNameNoPrivateLocation()
    {
        String home = System.getProperty("user.home");
        String sep = java.io.File.separator;
        var service = mock(SemanticSearchService.class);
        var coverage = new Coverage(Readiness.ready, List.of(new SourceCoverage(Source.documentation,
            "[" + home + sep + "docs]", 1, 0, 0, "Indexed folders: [" + home + sep + "docs]")), null, Map.of());
        when(service.search(any())).thenReturn(new SearchResult(coverage, 2, List.of(
            new MethodHit(new Location("P", "CommonModules/Calc/Module.bsl", 2, 4),
                "Find", 1, "hash", false, false, "Find()", "body"),
            new DocumentationHit(new Location("", home + sep + "docs" + sep + "guide.md", 1, 2),
                List.of("Heading"), "text"))));
        String result = new SemanticSearchTool(() -> service).execute(Map.of("query", "Find"));
        assertTrue(result, result.contains("| CommonModule.Calc Module |"));
        assertFalse(result, result.contains("CommonModules/Calc/Module.bsl"));
        assertTrue(result, result.contains("by the module's fqn and moduleType"));
        assertFalse(result, result.contains(home + sep));
        assertTrue(result, result.contains("{user home}" + sep + "docs" + sep + "guide.md"));
    }

    @Test public void aConfiguredFolderOutsideEveryRootIsNamedByItsName()
    {
        String sep = java.io.File.separator;
        String folder = sep.equals("\\") ? "Q:\\srv\\manuals" : "/srv/manuals"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        var service = mock(SemanticSearchService.class);
        when(service.configuredFolders()).thenReturn(List.of(folder));
        var coverage = new Coverage(Readiness.ready, List.of(new SourceCoverage(Source.documentation,
            "[" + folder + "]", 1, 0, 0, "Indexed folders: [" + folder + "]")), null, Map.of()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        when(service.search(any())).thenReturn(new SearchResult(coverage, 1, List.of(
            new DocumentationHit(new Location("", folder + sep + "guide.md", 1, 2), List.of("Heading"), "text")))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        String result = new SemanticSearchTool(() -> service).execute(Map.of("query", "Find")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(result, result.contains(folder));
        assertTrue(result, result.contains("{folder manuals}" + sep + "guide.md")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test public void defaultsAndNotIndexed()
    {
        var service = mock(SemanticSearchService.class);
        when(service.search(any())).thenReturn(new SearchResult(new Coverage(Readiness.notIndexed, List.of(), null, Map.of()), 0, List.of()));
        var tool = new SemanticSearchTool(() -> service);
        String result = tool.execute(Map.of("query", "q"));
        verify(service).search(new SearchRequest(Set.of(), "q", Set.of(), Visibility.exported, true,
            Set.of(Source.values()), 20, 0, false, 20));
        assertTrue(result, result.contains("**Found:** 0 (exact-name matches plus at most top=20 ranked hits)"));
        assertTrue(result, result.contains("semantic_index action=start"));
        assertTrue(result, result.contains("Code language: unavailable."));
    }

    @Test public void clampsLimitToToolMaximum()
    {
        var service = mock(SemanticSearchService.class);
        when(service.search(any())).thenReturn(new SearchResult(
            new Coverage(Readiness.ready, List.of(), null, Map.of("P", "English")), 0, List.of()));
        var tool = new SemanticSearchTool(() -> service);
        tool.execute(Map.of("projects", "[\"P\"]", "query", "q", "limit", "51"));
        verify(service).search(new SearchRequest(Set.of("P"), "q", Set.of(), Visibility.exported, true,
            Set.of(Source.values()), 50, 0, false, 20));
    }

    @Test public void topSetsTheCandidateCountAndTheDefaultPage()
    {
        var service = mock(SemanticSearchService.class);
        when(service.search(any())).thenReturn(new SearchResult(
            new Coverage(Readiness.ready, List.of(), null, Map.of("P", "English")), 0, List.of()));
        var tool = new SemanticSearchTool(() -> service);
        tool.execute(Map.of("query", "q", "top", "5"));
        verify(service).search(new SearchRequest(Set.of(), "q", Set.of(), Visibility.exported, true,
            Set.of(Source.values()), 5, 0, false, 5));
        tool.execute(Map.of("query", "q", "top", "80"));
        verify(service).search(new SearchRequest(Set.of(), "q", Set.of(), Visibility.exported, true,
            Set.of(Source.values()), 50, 0, false, 80));
        tool.execute(Map.of("query", "q", "top", "80", "limit", "10", "offset", "10"));
        verify(service).search(new SearchRequest(Set.of(), "q", Set.of(), Visibility.exported, true,
            Set.of(Source.values()), 10, 10, false, 80));
        for (String bad : List.of("0", "101", "-1", "1.5", "many")) {
            String result = tool.execute(Map.of("query", "q", "top", bad));
            assertTrue(result, ServerResponses.isErrorResponse(result));
            assertTrue(result, result.contains("top='") && result.contains("must be an integer in 1..100"));
        }
    }

    @Test public void hybridFolderHitsShowTheirRanksAndDenseScore()
    {
        var service = mock(SemanticSearchService.class);
        when(service.search(any())).thenReturn(new SearchResult(new Coverage(Readiness.ready, List.of(), null, Map.of("P", "English")),
            2, List.of(new DocumentationHit(new Location("P", "docs/a.md", 82, 97), List.of("Guide"), "text", 0.5f,
                "hybrid: keyword #2, meaning #1"),
            new TestHit(new Location("P", "t.feature", 1, 4), TestKind.scenario, "F", "S", List.of(), "steps", 0, List.of(), null,
                "hybrid: keyword #1, meaning not in top 100"))));
        String result = new SemanticSearchTool(() -> service).execute(Map.of("query", "q", "hybrid", "true"));
        assertTrue(result, result.contains("hybrid: keyword #2, meaning #1; KNN score: 0.5 text"));
        assertTrue(result, result.contains("hybrid: keyword #1, meaning not in top 100 steps"));
    }

    @Test public void coverageCopiesCodeLanguagesAndEscapesValues()
    {
        var service = mock(SemanticSearchService.class);
        var languages = new HashMap<>(Map.of("P_[ext]|A\nB", "English*"));
        var coverage = new Coverage(Readiness.ready, List.of(), null, languages);
        languages.clear();
        when(service.search(any())).thenReturn(new SearchResult(coverage, 0, List.of()));
        String result = new SemanticSearchTool(() -> service).execute(Map.of("projects", "[\"P\"]", "query", "q"));
        assertTrue(result, result.contains("Code language: English\\* (P\\_\\[ext\\]\\|A B). Keyword and hybrid ranking need queries in it; dense ranking also matches other languages."));
    }

    @Test public void rendersTestSourceAndPreservesCyrillicQuery()
    {
        var service = mock(SemanticSearchService.class);
        var location = new Location("P", "tests/a.feature", 10, 12);
        when(service.search(any())).thenReturn(new SearchResult(new Coverage(Readiness.ready, List.of(), null, Map.of("P", "Russian")),
            1, List.of(new TestHit(location, TestKind.scenario, "Feature", "Scenario", List.of("@tag"),
                "Нажать кнопку", 0, List.of(), 0.42f, null))));
        String result = new SemanticSearchTool(() -> service).execute(Map.of("projects", "[\"P\"]",
            "query", "Нажать кнопку", "sources", "[\"tests\"]"));
        verify(service).search(new SearchRequest(Set.of("P"), "Нажать кнопку", Set.of(), Visibility.exported,
            true, Set.of(Source.tests), 20, 0, false, 20));
        assertTrue(result, result.contains("tests/a.feature | 10-12"));
        assertTrue(result, result.contains("KNN score: 0.42"));
        assertTrue(result, result.contains("Нажать кнопку"));
    }

    @Test public void rendersScenarioMetadataAndNoFolderAction() {
        var service = mock(SemanticSearchService.class);
        var location = new Location("P", "fixtures/acceptance.feature", 2, 6);
        var coverage = new Coverage(Readiness.ready, List.of(new SourceCoverage(Source.documentation,
            "none", 0, 0, 0, "no documentation folders configured: set them in Preferences \u2192 MCP Server \u2192 Semantic search")),
            "Ready", Map.of("P", "English"));
        when(service.search(any())).thenReturn(new SearchResult(coverage, 1, List.of(
            new TestHit(location, TestKind.scenario, "Inventory", "Reconcile", List.of("@smoke"), "Given stock", 0, List.of(),
                null, null))));
        String result = new SemanticSearchTool(() -> service).execute(Map.of("projects", "[\"P\"]",
            "query", "inventory", "sources", "[\"tests\"]"));
        assertTrue(result, result.contains("no documentation folders configured"));
        assertTrue(result, result.contains("For documentation and tests, write queries in the document's own language."));
        assertTrue(result, result.contains("| tests | P | fixtures/acceptance.feature | 2-6 |"));
        assertTrue(result, result.contains("scenario: Inventory > Reconcile"));
        assertTrue(result, result.contains("steps are not indexed: read the file at these lines"));
        assertTrue(result, result.contains("@smoke"));
        assertTrue(result, result.contains("Given stock"));
    }
    @Test public void rejectsInvalidArgumentsBeforeProviderCall()
    {
        var service = mock(SemanticSearchService.class);
        var tool = new SemanticSearchTool(() -> service);
        assertTrue(ServerResponses.isErrorResponse(tool.execute(Map.of("projects", "[\"P\"]"))));
        for (var entry : Map.of("moduleKinds", "[\"bogus\"]", "visibility", "bogus",
            "sources", "[\"bogus\"]", "limit", "0", "offset", "-1", "includeDeprecated", "maybe", "hybrid", "maybe").entrySet()) {
            String result = tool.execute(Map.of("projects", "[\"P\"]", "query", "q", entry.getKey(), entry.getValue()));
            assertTrue(result, ServerResponses.isErrorResponse(result));
            assertTrue(result, result.contains(entry.getKey()));
        }
        verifyZeroInteractions(service);
    }
    @Test public void acceptsCommaSeparatedEnums()
    {
        var service = mock(SemanticSearchService.class);
        when(service.search(any())).thenReturn(new SearchResult(new Coverage(Readiness.ready, List.of(), null, Map.of()), 0, List.of()));
        var tool = new SemanticSearchTool(() -> service);
        assertFalse(ServerResponses.isErrorResponse(tool.execute(Map.of("projects", "P, Q", "query", "q",
            "sources", "methods, tests", "moduleKinds", "common,form"))));
        verify(service).search(new SearchRequest(Set.of("P", "Q"), "q", Set.of(ModuleKind.common, ModuleKind.form),
            Visibility.exported, true, Set.of(Source.methods, Source.tests), 20, 0, false, 20));
    }

    @Test public void acceptsAllBooleanTokensUsingSharedParser()
    {
        var service = mock(SemanticSearchService.class);
        var tool = new SemanticSearchTool(() -> service);
        for (var entry : Map.of("true", true, "FALSE", false, " 1 ", true, "0", false, "YeS", true, "no", false).entrySet()) {
            String token = entry.getKey();
            when(service.search(any())).thenReturn(new SearchResult(new Coverage(Readiness.ready, List.of(), null, Map.of()), 0, List.of()));
            var params = Map.of("projects", "[\"P\"]", "query", "q", "includeDeprecated", token);
            assertFalse(token, ServerResponses.isErrorResponse(tool.execute(params)));
            verify(service).search(new SearchRequest(Set.of("P"), "q", Set.of(), Visibility.exported,
                entry.getValue(), Set.of(Source.values()), 20, 0, false, 20));
            reset(service);
        }
    }
    @Test public void oversizedLimitNamesRangeAndMaximum()
    {
        var tool = new SemanticSearchTool(() -> { throw new AssertionError("Provider lookup"); });
        String result = tool.execute(Map.of("projects", "[\"P\"]", "query", "q", "limit", "5000000000"));
        assertTrue(result, ServerResponses.isErrorResponse(result));
        assertTrue(result, result.contains("limit='5000000000' is out of range") && result.contains("maximum page size is 50"));
    }

    @Test public void providerFailureWithPeriodIsNotDoublePunctuated()
    {
        var tool = new SemanticSearchTool(() -> { throw new IllegalStateException("Index closed."); });
        String result = tool.execute(Map.of("projects", "[\"P\"]", "query", "q"));
        assertTrue(result, result.contains("Index closed. Check"));
        assertFalse(result, result.contains("closed.."));
    }

    @Test public void validationIsNotWrappedAndLimitNamesRealMaximum()
    {
        var tool = new SemanticSearchTool(() -> { throw new AssertionError("Provider lookup"); });
        String limit = tool.execute(Map.of("projects", "[\"P\"]", "query", "q", "limit", "-1"));
        assertTrue(limit, ServerResponses.isErrorResponse(limit));
        assertTrue(limit, limit.contains("positive integer") && limit.contains("50"));
        assertFalse(limit, limit.contains("2147483647") || limit.contains("Semantic search failed"));
        for (var entry : Map.of("sources", "bogus", "moduleKinds", "bogus", "includeDeprecated", "").entrySet()) {
            String result = tool.execute(Map.of("projects", "[\"P\"]", "query", "q", entry.getKey(), entry.getValue()));
            assertTrue(result, ServerResponses.isErrorResponse(result));
            assertFalse(result, result.contains("semantic_index action=status"));
        }
    }

    @Test public void droppedHybridAndOutOfScopeRequestsAreStatedBeforeTheCoverage()
    {
        var service = mock(SemanticSearchService.class);
        var source = new SourceCoverage(Source.methods, "DEFAULT", 5, 0, 0,
            "Snapshot. Requested scope includes methods outside the indexed scope; ask the user to widen it.");
        var coverage = new Coverage(Readiness.ready, List.of(source),
            "Dense (KNN); hybrid requested but not applied: no selected project's code script matches the query script Cyrillic; write the query in the code language for keyword ranking. Generation g",
            Map.of("P", "English"));
        when(service.search(any())).thenReturn(new SearchResult(coverage, 0, List.of()));
        String result = new SemanticSearchTool(() -> service).execute(Map.of("query", "q", "hybrid", "true", "moduleKinds", "[\"form\"]"));
        int heading = result.indexOf("# Semantic search");
        int hybrid = result.indexOf("Ranking: dense only for this call; hybrid not applied: no selected project's code script matches the query script Cyrillic; write the query in the code language for keyword ranking\n");
        int scope = result.indexOf("Scope: the requested moduleKinds/visibility include methods the index does not hold (indexed scope DEFAULT)");
        assertTrue(result, hybrid >= 0 && scope > hybrid && heading > scope);
        assertTrue(result, result.contains("Indexing > Scope, or find them with search_in_code\n"));
    }

    @Test public void plainSearchHasNoTopNotes()
    {
        var service = mock(SemanticSearchService.class);
        when(service.search(any())).thenReturn(new SearchResult(new Coverage(Readiness.ready, List.of(), "Dense (KNN). Generation g", Map.of()), 0, List.of()));
        String result = new SemanticSearchTool(() -> service).execute(Map.of("query", "q"));
        assertTrue(result, result.startsWith("# Semantic search"));
    }

    @Test public void numericErrorsShowTheIntegerTheClientSentAndNameBadProjects()
    {
        var tool = new SemanticSearchTool(() -> { throw new AssertionError("Provider lookup"); });
        String limit = tool.execute(Map.of("query", "q", "limit", "0.0"));
        assertTrue(limit, limit.contains("limit='0' must be a positive integer"));
        String offset = tool.execute(Map.of("query", "q", "offset", "-1.0"));
        assertTrue(offset, offset.contains("offset='-1' must be an integer in 0..") && offset.contains("retry with a valid value."));
        assertFalse(offset, offset.contains("-1.0"));
        String projects = tool.execute(Map.of("query", "q", "projects", "IRP,"));
        assertTrue(projects, projects.contains("projects='IRP,'") && projects.contains("no empty elements"));
    }

    @Test public void providerFailureWithNoMessageIsDescribed()
    {
        var tool = new SemanticSearchTool(() -> { throw new IllegalStateException(); });
        String result = tool.execute(Map.of("projects", "[\"P\"]", "query", "q"));
        assertTrue(result, ServerResponses.isErrorResponse(result));
        assertTrue(result, result.contains("IllegalStateException"));
    }
    @Test public void projectsMustBeStringArrayAndUnknownNamesAreActionable() {
        var service = mock(SemanticSearchService.class);
        var tool = new SemanticSearchTool(() -> service);
        for (String value : List.of("{}", "[1]", "[null]", "[\"\"]", ",", "P,,Q", "P,", " ")) {
            String result = tool.execute(Map.of("query", "find", "projects", value));
            assertTrue(result, ServerResponses.isErrorResponse(result));
            assertTrue(result, result.contains("projects"));
        }
        verifyZeroInteractions(service);
        when(service.search(any())).thenThrow(new IllegalArgumentException("Unknown projects [missing]; indexed projects: [P, Q]"));
        String result = tool.execute(Map.of("query", "find", "projects", "[\"missing\"]"));
        assertTrue(result, ServerResponses.isErrorResponse(result));
        assertTrue(result, result.contains("missing") && result.contains("P, Q"));
    }

    @Test public void reportsColdModelOnFirstLineAndScoresForFolderHits() {
        var service = mock(SemanticSearchService.class);
        var loc = new Location("P", "docs/guide.md", 1, 2);
        when(service.search(any())).thenReturn(new SearchResult(new Coverage(Readiness.ready, List.of(),
            "Keyword-only (BM25): the query model is starting; repeat the call in a few seconds", Map.of()), 0, List.of()));
        var tool = new SemanticSearchTool(() -> service);
        assertTrue(tool.execute(Map.of("query", "q")).startsWith("Ranking: keyword-only for this call (the query model is starting)"));
        when(service.search(any())).thenReturn(new SearchResult(new Coverage(Readiness.ready, List.of(),
            "Dense (KNN)", Map.of()), 2, List.of(
                new DocumentationHit(loc, List.of("Guide"), "text", 0.8f),
                new TestHit(loc, TestKind.scenario, "F", "S", List.of(), "text", 0, List.of(), 0.4f, null))));
        var result = tool.execute(Map.of("query", "q"));
        assertTrue(result, result.contains("KNN score: 0.8"));
        assertTrue(result, result.contains("KNN score: 0.4"));
    }
}
