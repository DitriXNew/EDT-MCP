// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.tools.semantic;

import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.*;
import static org.junit.Assert.*;

import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import org.junit.Test;

import com.ditrix.edt.mcp.server.preferences.ToolPreset;

public class SemanticToolSupportTest {
    @Test public void coverageProseKeepsToolNamesButNeutralizesMarkdownInPathsAndErrors() {
        assertEquals("run semantic_index action=start", SemanticToolSupport.prose("run semantic_index action=start"));
        assertEquals("D:\\docs\\\\_drafts\\\\*.md", SemanticToolSupport.prose("D:\\docs\\_drafts\\*.md"));
        assertEquals("value \\[x\\](y) &lt;b> \\`c\\` \\_lead trail\\_",
            SemanticToolSupport.prose("value [x](y) <b> `c` _lead trail_"));
        assertNull(SemanticToolSupport.prose(null));
    }
    @Test public void codeReviewAdviceUsesIndicatorWhenIndexingToolsAreDisabled() {
        var disabled = ToolPreset.CODE_REVIEW.getDisabledTools();
        assertFalse(disabled.contains("semantic_search"));
        assertTrue(disabled.contains("semantic_index"));
        assertTrue(disabled.contains("get_job_status"));
        assertTrue(disabled.contains("cancel_job"));
        assertFalse(SemanticToolSupport.indexingToolsEnabled(name -> !disabled.contains(name)));
        assertFalse(SemanticToolSupport.indexingToolsEnabled(name -> !name.equals("get_job_status")));
        var coverage = new Coverage(Readiness.notIndexed, List.of(), "m", Map.of(), null, null, null,
            new Freshness(FreshnessState.notIndexed, null, null, false, null, List.of()));
        String line = SemanticToolSupport.indexLine(coverage, 0, ZoneId.of("UTC"), false);
        assertTrue(line, line.contains("ask the user to start indexing from the Semantic status-bar indicator"));
        assertFalse(line, line.contains("get_job_status"));
        String reason = SemanticToolSupport.guidance("Configured folders not indexed yet; run semantic_index action=start.", false);
        assertTrue(reason, reason.contains("ask the user to start indexing from the Semantic status-bar indicator"));
        assertFalse(reason, reason.contains("semantic_index"));
        assertEquals("run semantic_index action=start", SemanticToolSupport.guidance("run semantic_index action=start", true));
    }
}
