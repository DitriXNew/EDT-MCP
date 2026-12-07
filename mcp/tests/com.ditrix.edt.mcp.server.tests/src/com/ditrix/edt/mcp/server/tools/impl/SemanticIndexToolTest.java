// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

import java.util.List;
import java.util.Map;
import org.junit.Test;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.*;

public class SemanticIndexToolTest
{
    @Test public void schemaDeclaresExactActions()
    {
        var schema = com.google.gson.JsonParser.parseString(new SemanticIndexTool(() -> null).getInputSchema()).getAsJsonObject();
        var properties = schema.getAsJsonObject("properties");
        assertEquals(java.util.Set.of("projectName", "action"), properties.keySet());
        assertEquals("[\"projectName\",\"action\"]", schema.getAsJsonArray("required").toString());
        assertEquals("[\"start\",\"status\",\"reindex\",\"clearIndex\"]",
            properties.getAsJsonObject("action").getAsJsonArray("enum").toString());
    }

    @Test public void absentServiceIsActionable()
    {
        for (String action : List.of("start", "status", "reindex", "clearIndex")) {
            String result = new SemanticIndexTool().execute(Map.of("projectName", "P", "action", action));
            assertTrue(result, JsonUtils.isErrorResponse(result));
            assertTrue(result, result.contains("optional semantic-search feature"));
        }
    }

    @Test public void mapsEveryActionAndEscapesCoverage()
    {
        var service = mock(SemanticSearchService.class);
        when(service.start("P")).thenReturn("job-start");
        when(service.reindex("P")).thenReturn("job-reindex");
        when(service.clearIndex("P")).thenReturn("job-clear");
        when(service.status("P")).thenReturn(new IndexStatus(new Coverage(Readiness.indexing,
            List.of(new SourceCoverage(Source.documentation, "docs|team", 2, 1, 0, "partial")), "Indexing",
            Map.of("ERP", "Russian", "My_Ext|A\nB", "English*"),
            new PhaseProgress("Indexing", 12.5, 250L, 20L),
            new PhaseProgress("Not supported", null, null, null)), "job-start"));
        var tool = new SemanticIndexTool(() -> service);
        for (String action : List.of("start", "reindex", "clearIndex")) {
            String result = tool.execute(Map.of("projectName", "P", "action", action));
            assertTrue(result, result.contains("job-" + (action.equals("clearIndex") ? "clear" : action)));
            assertTrue(result, result.contains("get_job_status"));
        }
        String status = tool.execute(Map.of("projectName", "P", "action", "status"));
        assertTrue(status, status.contains("Code language: Russian (ERP); English\\* (My\\_Ext\\|A B). Write queries in it."));
        assertTrue(status, status.contains("docs\\|team"));
        assertTrue(status, status.contains("job-start"));
        assertTrue(status, status.contains("Keyword progress: Indexing; 12.5 documents/s; estimated remaining documents: 250; ETA: 20 s"));
        assertTrue(status, status.contains("Vector progress: Not supported"));
        verify(service).start("P");
        verify(service).reindex("P");
        verify(service).clearIndex("P");
        verify(service).status("P");
    }

    @Test public void validationDoesNotCallProvider()
    {
        var service = mock(SemanticSearchService.class);
        var tool = new SemanticIndexTool(() -> service);
        assertTrue(JsonUtils.isErrorResponse(tool.execute(Map.of("projectName", "P"))));
        String result = tool.execute(Map.of("projectName", "P", "action", "bogus"));
        assertTrue(result, JsonUtils.isErrorResponse(result));
        assertTrue(result, result.contains("bogus"));
        verifyZeroInteractions(service);
    }
    @Test public void synchronousClearIsSuccessButStartAndReindexRequireJobIds()
    {
        var tool = new SemanticIndexTool(() -> mock(SemanticSearchService.class));
        assertEquals("# Semantic index: clearIndex\n\nIndex cleared for `P`.", tool.execute(Map.of("projectName", "P", "action", "clearIndex")));
        for (String action : List.of("start", "reindex")) {
            assertTrue(JsonUtils.isErrorResponse(tool.execute(Map.of("projectName", "P", "action", action))));
        }
    }

    @Test public void providerFailureWithPeriodIsNotDoublePunctuated()
    {
        var tool = new SemanticIndexTool(() -> { throw new IllegalStateException("Index closed."); });
        String result = tool.execute(Map.of("projectName", "P", "action", "status"));
        assertTrue(result, result.contains("Index closed. Check"));
        assertFalse(result, result.contains("closed.."));
    }

    @Test public void providerFailureWithNoMessageIsDescribed()
    {
        var tool = new SemanticIndexTool(() -> { throw new IllegalStateException(); });
        String result = tool.execute(Map.of("projectName", "P", "action", "status"));
        assertTrue(result, JsonUtils.isErrorResponse(result));
        assertTrue(result, result.contains("IllegalStateException"));
    }
}
