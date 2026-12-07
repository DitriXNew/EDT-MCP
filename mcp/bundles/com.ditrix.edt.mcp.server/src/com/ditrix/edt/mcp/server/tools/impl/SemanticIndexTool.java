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
        return "Start, inspect, rebuild or clear the semantic index; poll or cancel its job with get_job_status or cancel_job. See get_tool_guide('semantic_index').";
    }
    @Override public ResponseType getResponseType() { return ResponseType.MARKDOWN; }
    @Override public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .stringProperty(McpKeys.PROJECT_NAME, "Project to index.", true)
            .enumProperty(McpKeys.ACTION, "clearIndex removes this project's index and manifest, not the shared cache.",
                true, "start", "status", "reindex", "clearIndex").build();
    }

    @Override public String execute(Map<String, String> params)
    {
        var required = JsonUtils.requireArgument(params, McpKeys.PROJECT_NAME);
        if (required != null) { return required; }
        required = JsonUtils.requireArgument(params, McpKeys.ACTION, ". Use start, status, reindex or clearIndex.");
        if (required != null) { return required; }
        String project = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);
        if (project.isBlank()) {
            return ToolResult.error("projectName is blank; use list_projects to choose a project.").toJson();
        }
        String action = JsonUtils.extractStringArgument(params, McpKeys.ACTION);
        if (!java.util.List.of("start", "status", "reindex", "clearIndex").contains(action)) {
            return ToolResult.error("action='" + action + "' is invalid; use start, status, reindex or clearIndex.").toJson();
        }
        try {
            var provider = service.get();
            if (provider == null) { return SemanticToolSupport.notInstalled(); }
            if ("status".equals(action)) {
                var status = provider.status(project);
                return "# Semantic index\n\n" + job(status.jobId()) + SemanticToolSupport.coverage(status.coverage());
            }
            String jobId = switch (action) {
                case "start" -> provider.start(project);
                case "reindex" -> provider.reindex(project);
                default -> provider.clearIndex(project);
            };
            if (jobId == null && "clearIndex".equals(action)) { return "# Semantic index: clearIndex\n\nIndex cleared for " + MarkdownUtils.inlineCode(project) + "."; }
            if (jobId == null || jobId.isBlank()) {
                return ToolResult.error("Semantic index did not return a jobId. Check semantic_index action=status before retrying.").toJson();
            }
            return "# Semantic index: " + action + "\n\n" + job(jobId)
                + "Poll get_job_status with the jobId and projectName. To stop it, use cancel_job.";
        } catch (RuntimeException e) {
            return ToolResult.error("Semantic index failed: " + SemanticToolSupport.failureSentence(e) + " Check the project and semantic_index action=status.").toJson();
        }
    }

    private static String job(String id)
    {
        return id == null ? "" : "**jobId:** " + MarkdownUtils.inlineCode(id) + "\n\n";
    }
}
