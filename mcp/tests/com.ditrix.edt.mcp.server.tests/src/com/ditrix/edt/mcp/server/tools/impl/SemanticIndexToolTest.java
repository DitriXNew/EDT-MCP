// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.tools.impl;

import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.*;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

import java.util.List;
import java.util.Map;

import org.junit.Test;

import com.ditrix.edt.mcp.server.protocol.ServerResponses;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService;

public class SemanticIndexToolTest
{
    @Test public void schemaDeclaresExactActions()
    {
        var schema = com.google.gson.JsonParser.parseString(new SemanticIndexTool(() -> null).getInputSchema()).getAsJsonObject();
        var properties = schema.getAsJsonObject("properties");
        assertEquals(java.util.Set.of("action"), properties.keySet());
        assertEquals("[\"action\"]", schema.getAsJsonArray("required").toString());
        assertEquals("[\"start\",\"status\",\"reindex\",\"clearIndex\"]",
            properties.getAsJsonObject("action").getAsJsonArray("enum").toString());
    }

    @Test public void absentServiceIsActionable()
    {
        for (String action : List.of("start", "status", "reindex", "clearIndex")) {
            String result = new SemanticIndexTool().execute(Map.of("action", action));
            assertTrue(result, ServerResponses.isErrorResponse(result));
            assertTrue(result, result.contains("optional semantic-search feature"));
        }
    }

    @Test public void mapsEveryActionAndEscapesCoverage()
    {
        var service = mock(SemanticSearchService.class);
        when(service.submit(false)).thenReturn(new Submission("job-start", Placement.started, null, false));
        when(service.submit(true)).thenReturn(new Submission("job-reindex", Placement.started, null, false));
        when(service.clearIndex()).thenReturn("job-clear");
        when(service.status()).thenReturn(new IndexStatus(new Coverage(Readiness.indexing,
            List.of(new SourceCoverage(Source.documentation, "docs|team", 2, 1, 0, "partial")), "Indexing",
            Map.of("ERP", "Russian", "My_Ext|A\nB", "English*"),
            new PhaseProgress("Indexing", 12.5, 250L, 20L),
            new PhaseProgress("Not supported", null, null, null)), "job-start"));
        var tool = new SemanticIndexTool(() -> service);
        for (String action : List.of("start", "reindex", "clearIndex")) {
            String result = tool.execute(Map.of("action", action));
            assertTrue(result, result.contains("job-" + (action.equals("clearIndex") ? "clear" : action)));
            assertTrue(result, result.contains("get_job_status"));
        }
        String status = tool.execute(Map.of("action", "status"));
        assertTrue(status, status.contains("Code language: Russian (ERP); English\\* (My\\_Ext\\|A B). Keyword and hybrid ranking need queries in it; dense ranking also matches other languages."));
        assertTrue(status, status.contains("docs\\|team"));
        assertTrue(status, status.contains("job-start"));
        assertTrue(status, status.contains("Keyword progress: Indexing; 12.5 documents/s; estimated remaining documents: 250; ETA: 20 s"));
        assertTrue(status, status.contains("Vector progress: Not supported"));
        verify(service).submit(false);
        verify(service).submit(true);
        verify(service).clearIndex();
        verify(service, times(1)).status();
    }

    private static Coverage withFreshness(Freshness freshness, PhaseProgress keyword, PhaseProgress vector)
    {
        return new Coverage(freshness.state() == FreshnessState.indexing ? Readiness.indexing : Readiness.ready,
            List.of(), "m", Map.of(), keyword, vector, null, freshness);
    }

    @Test public void startSaysWhetherItStartedJoinedOrQueued()
    {
        var service = mock(SemanticSearchService.class);
        var tool = new SemanticIndexTool(() -> service);
        when(service.submit(false)).thenReturn(new Submission("new-job", Placement.started, null, false));
        String started = tool.execute(Map.of("action", "start"));
        assertTrue(started, started.contains("Started a new indexing pass."));
        assertTrue(started, started.contains("new-job"));

        when(service.submit(false)).thenReturn(new Submission("user-job", Placement.joined, "user-job", false));
        when(service.submit(true)).thenReturn(new Submission("user-job", Placement.joined, "user-job", false));
        String joined = tool.execute(Map.of("action", "start"));
        assertTrue(joined, joined.contains("Indexing was already running (an explicit start by the user or an earlier call); joined it, no second pass was started."));
        assertTrue(joined, joined.contains("`user-job`"));
        assertFalse(joined, joined.contains("full rebuild"));
        String reindex = tool.execute(Map.of("action", "reindex"));
        assertTrue(reindex, reindex.contains("The full rebuild was not applied: wait for this job to end, then call reindex again."));

        when(service.submit(false)).thenReturn(new Submission("explicit-job", Placement.queued, "auto-job", true));
        String queued = tool.execute(Map.of("action", "start"));
        assertTrue(queued, queued.contains("An automatic refresh, job `auto-job`, is running; this explicit pass is queued and starts when it ends."));
        assertTrue(queued, queued.contains("**jobId:** `explicit-job`"));
        // The placement comes from the submission itself, never from a status read that can race it.
        verify(service, never()).status();
    }

    @Test public void providerWithoutPlacementMakesNoStartClaim()
    {
        // A provider that only implements start/reindex inherits the default submit().
        var service = new SemanticSearchService() {
            @Override public SearchResult search(SearchRequest request) { throw new UnsupportedOperationException(); }
            @Override public String start() { return "job-a"; }
            @Override public IndexStatus status() { throw new UnsupportedOperationException(); }
            @Override public String reindex() { return "job-b"; }
            @Override public String clearIndex() { throw new UnsupportedOperationException(); }
        };
        var tool = new SemanticIndexTool(() -> service);
        for (String action : List.of("start", "reindex")) {
            String result = tool.execute(Map.of("action", action));
            assertTrue(result, result.contains("job-" + (action.equals("start") ? "a" : "b")));
            assertFalse(result, result.contains("Started a new"));
            assertFalse(result, result.contains("joined"));
            assertFalse(result, result.contains("queued"));
        }
    }

    @Test public void indexLineGivesTheVerdictTheLastTimeAndTheEstimatedFinish()
    {
        var utc = java.time.ZoneOffset.UTC;
        long last = java.time.Instant.parse("2026-12-09T15:40:00Z").toEpochMilli();
        long now = java.time.Instant.parse("2026-12-09T17:00:00Z").toEpochMilli();
        assertEquals("Index: no changes seen since 2026-12-09 15:40 +00:00; changes made while EDT was closed are not detected: run semantic_index action=start after an external update.",
            com.ditrix.edt.mcp.server.tools.semantic.SemanticToolSupport.indexLine(withFreshness(
                new Freshness(FreshnessState.upToDate, last, null, false, null, List.of()), null, null), now, utc));
        String stale = com.ditrix.edt.mcp.server.tools.semantic.SemanticToolSupport.indexLine(withFreshness(new Freshness(FreshnessState.needsIndexing,
            last, null, false, null, List.of("settings changed since the last pass: documentation folders")), null, null), now, utc);
        assertTrue(stale, stale.startsWith("Index: needs indexing (settings changed since the last pass: documentation folders); last completed 2026-12-09 15:40 +00:00."));
        assertTrue(stale, stale.contains("call semantic_index action=start: it returns a jobId; poll get_job_status"));
        String running = com.ditrix.edt.mcp.server.tools.semantic.SemanticToolSupport.indexLine(withFreshness(
            new Freshness(FreshnessState.indexing, last, "job-1", true, "job-2", List.of()),
            new PhaseProgress("Indexing", 5.0, 100L, 600L), new PhaseProgress("Embedding", 4.0, 400L, 5_400L)), now, utc);
        assertTrue(running, running.startsWith("Index: indexing now, job `job-1` (an automatic refresh after a change); "
            + "an explicit pass `job-2` is queued after it; estimated finish about 2026-12-09 18:30 +00:00 (in 1 h 30 min)."));
        assertTrue(running, running.contains("Results come from the last published index (completed 2026-12-09 15:40 +00:00) until it ends."));
        assertTrue(running, running.contains("Do not start another pass"));
        String warming = com.ditrix.edt.mcp.server.tools.semantic.SemanticToolSupport.indexLine(withFreshness(
            new Freshness(FreshnessState.indexing, null, "job-1", false, null, List.of()),
            new PhaseProgress("Warming up", null, null, null), null), now, utc);
        assertTrue(warming, warming.contains("(an explicit start: the user, or a semantic_index call); estimated finish not known yet."));
        assertTrue(com.ditrix.edt.mcp.server.tools.semantic.SemanticToolSupport.indexLine(withFreshness(
            new Freshness(FreshnessState.notIndexed, null, null, false, null, List.of()), null, null), now, utc)
            .startsWith("Index: not indexed yet; call semantic_index action=start"));
        assertNull("No verdict from an older provider", com.ditrix.edt.mcp.server.tools.semantic.SemanticToolSupport.indexLine(
            new Coverage(Readiness.ready, List.of(), "m", Map.of()), now, utc));
    }

    @Test public void validationDoesNotCallProvider()
    {
        var service = mock(SemanticSearchService.class);
        var tool = new SemanticIndexTool(() -> service);
        assertTrue(ServerResponses.isErrorResponse(tool.execute(Map.of())));
        String result = tool.execute(Map.of("action", "bogus"));
        assertTrue(result, ServerResponses.isErrorResponse(result));
        assertTrue(result, result.contains("bogus"));
        verifyZeroInteractions(service);
    }
    @Test public void synchronousClearIsSuccessButStartAndReindexRequireJobIds()
    {
        var tool = new SemanticIndexTool(() -> mock(SemanticSearchService.class));
        assertEquals("# Semantic index: clearIndex\n\nWorkspace index cleared.", tool.execute(Map.of("action", "clearIndex")));
        for (String action : List.of("start", "reindex")) {
            assertTrue(ServerResponses.isErrorResponse(tool.execute(Map.of("action", action))));
        }
    }

    @Test public void providerFailureWithPeriodIsNotDoublePunctuated()
    {
        var tool = new SemanticIndexTool(() -> { throw new IllegalStateException("Index closed."); });
        String result = tool.execute(Map.of("action", "status"));
        assertTrue(result, result.contains("Index closed. Check"));
        assertFalse(result, result.contains("closed.."));
    }

    @Test public void providerFailureWithNoMessageIsDescribed()
    {
        var tool = new SemanticIndexTool(() -> { throw new IllegalStateException(); });
        String result = tool.execute(Map.of("action", "status"));
        assertTrue(result, ServerResponses.isErrorResponse(result));
        assertTrue(result, result.contains("IllegalStateException"));
    }
}
