// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.tools.impl;

import java.util.Map;
import java.util.function.Supplier;

import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.utils.MarkdownUtils;
import com.ditrix.edt.mcp.server.utils.SemanticToolSupport;

public class SemanticIndexTool implements IMcpTool
{
    public static final String NAME = "semantic_index";
    private final Supplier<SemanticSearchService> service;

    public SemanticIndexTool() { this(SemanticToolSupport::service); }
    SemanticIndexTool(Supplier<SemanticSearchService> service) { this.service = service; }

    @Override public String getName() { return NAME; }
    @Override public String getDescription()
    {
        return "Start, inspect, rebuild or clear the workspace semantic index; poll or cancel its job with get_job_status or cancel_job. See get_tool_guide('semantic_index').";
    }
    @Override public ResponseType getResponseType() { return ResponseType.MARKDOWN; }
    @Override public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .enumProperty(McpKeys.ACTION, "clearIndex removes the workspace index and manifest, not the shared cache.",
                true, "start", "status", "reindex", "clearIndex").build();
    }

    @Override public String execute(Map<String, String> params)
    {
        var required = JsonUtils.requireArgument(params, McpKeys.ACTION, ". Use start, status, reindex or clearIndex.");
        if (required != null) { return required; }
        String action = JsonUtils.extractStringArgument(params, McpKeys.ACTION);
        if (!java.util.List.of("start", "status", "reindex", "clearIndex").contains(action)) {
            return ToolResult.error("action='" + action + "' is invalid; use start, status, reindex or clearIndex.").toJson();
        }
        try {
            var provider = service.get();
            if (provider == null) { return SemanticToolSupport.notInstalled(); }
            if ("status".equals(action)) {
                var status = provider.status();
                return "# Semantic index\n\n" + job(status.jobId()) + SemanticToolSupport.coverage(status.coverage());
            }
            // What was running before this call: a start then joins it or queues after it.
            var running = "clearIndex".equals(action) ? null : runningPass(provider);
            String jobId = switch (action) {
                case "start" -> provider.start();
                case "reindex" -> provider.reindex();
                default -> provider.clearIndex();
            };
            if (jobId == null && "clearIndex".equals(action)) { return "# Semantic index: clearIndex\n\nWorkspace index cleared."; }
            if (jobId == null || jobId.isBlank()) {
                return ToolResult.error("Semantic index did not return a jobId. Check semantic_index action=status before retrying.").toJson();
            }
            return "# Semantic index: " + action + "\n\n" + job(jobId) + outcome(action, jobId, running)
                + "Poll get_job_status with the jobId (and a workspace projectName when proxy routing requires it). To stop it, use cancel_job.";
        } catch (RuntimeException e) {
            return ToolResult.error("Semantic index failed: " + SemanticToolSupport.failureSentence(e) + " Check semantic_index action=status.").toJson();
        }
    }

    private static SemanticSearchService.Freshness runningPass(SemanticSearchService provider)
    {
        try {
            var status = provider.status();
            var freshness = status == null ? null : status.coverage().freshness();
            return freshness != null && freshness.state() == SemanticSearchService.FreshnessState.indexing ? freshness : null;
        } catch (RuntimeException e) {
            return null; // The start itself still runs and reports its own failure.
        }
    }

    private static String outcome(String action, String jobId, SemanticSearchService.Freshness running)
    {
        if (running == null) { return "Started a new indexing pass.\n\n"; }
        String origin = running.automaticJob() ? "an automatic refresh after a change" : "an explicit start by the user or an earlier call";
        if (jobId.equals(running.jobId())) {
            return "Indexing was already running (" + origin + "); joined it, no second pass was started."
                + ("reindex".equals(action) ? " The full rebuild was not applied: wait for this job to end, then call reindex again." : "")
                + "\n\n";
        }
        return "An automatic refresh, job " + MarkdownUtils.inlineCode(running.jobId())
            + ", is running; this explicit pass is queued and starts when it ends.\n\n";
    }

    private static String job(String id)
    {
        return id == null ? "" : "**jobId:** " + MarkdownUtils.inlineCode(id) + "\n\n";
    }
}
