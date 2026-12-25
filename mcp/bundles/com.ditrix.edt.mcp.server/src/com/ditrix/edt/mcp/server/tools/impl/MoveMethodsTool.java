/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import java.util.List;
import java.util.Map;

import com._1c.g5.v8.dt.common.StringUtils;
import com.ditrix.edt.mcp.server.protocol.JsonArrayArguments;
import com.ditrix.edt.mcp.server.protocol.JsonNumbers;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.tools.move.MoveOperation;
import com.ditrix.edt.mcp.server.tools.move.MoveOperation.Request;
import com.ditrix.edt.mcp.server.tools.rename.DisableRequest;
import com.ditrix.edt.mcp.server.utils.BackgroundJobPolling;
import com.ditrix.edt.mcp.server.utils.BslMethodTransfer;
import com.ditrix.edt.mcp.server.utils.MetadataCascadeBudget;
import com.ditrix.edt.mcp.server.utils.Pagination;

/** Preview and confirm one BSL refactoring. Both phases use the same planner. */
public final class MoveMethodsTool implements IMcpTool
{
    public static final String NAME = "move_methods";
    private static final String FROM = "fromFqn";
    private static final String TO = "toFqn";
    private static final String METHODS = "methodNames";
    private static final String ONLY = "callersOnly";
    private static final String SCOPE = "scope";
    private static final String PROJECT = "project";
    private static final String EXTENSIONS = "projectAndExtensions";
    private static final String CONFIRM = "confirm";
    private static final String HASH = "expectedHash";
    private static final String DISABLE = "disableIndices";
    private static final String WAIT = "waitSeconds";
    private static final String OFFSET = "offset";
    private static final int MAX_WAIT = MetadataCascadeBudget.RENAME_PREVIEW_WAIT_SECONDS;
    private static final int PAGE = Pagination.DEFAULT_LIMIT;
    private final MoveOperation operation = new MoveOperation();

    @Override public String getName() { return NAME; }
    @Override public ResponseType getResponseType() { return ResponseType.JSON; }

    @Override
    public String getDescription()
    {
        return "Move exported BSL methods between common modules and rewrite calls across the configuration. "
            + "CASCADES. Preview without confirm, review all pages and manual fixes, then repeat with "
            + "confirm=true and expectedHash=contentHash. Poll get_job_status for a running jobId. "
            + "Never repeat a running confirm.";
    }

    @Override
    public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .stringProperty(McpKeys.PROJECT_NAME, "EDT configuration project.", true)
            .stringProperty(FROM, "Source common module, e.g. CommonModule.Old. Use its Name, not a synonym.", true)
            .stringProperty(TO, "Target in the same project, e.g. CommonModule.New. Type tokens may be Russian.", true)
            .stringArrayProperty(METHODS, "1 to 100 distinct exported method names, ignoring case.", true)
            .booleanProperty(ONLY, "True after manual transfer. Only update calls. Default false.")
            .enumProperty(SCOPE, "Default project. projectAndExtensions also edits linked extensions.",
                PROJECT, EXTENSIONS)
            .booleanProperty(CONFIRM, "Apply the reviewed plan. Default false.")
            .stringProperty(HASH, "Required on confirm. Copy the complete preview's contentHash.")
            .stringProperty(DISABLE, "Confirm only. Leave up to 1000 skippable call indices unchanged, e.g. '0,3'.")
            .integerProperty(McpKeys.LIMIT, "Preview rows per page. Default 50.", 1, PAGE)
            .integerProperty(OFFSET, "Start at nextOffset from the previous page. Default 0.")
            .integerProperty(WAIT, "Seconds to wait for this job. Default " + MAX_WAIT
                + ". Use 0 for immediate polling.", 0, MAX_WAIT)
            .build();
    }

    @Override
    public String getOutputSchema()
    {
        return JsonSchemaBuilder.object()
            .booleanProperty("success", "Whether this request succeeded.", true)
            .stringProperty("status", "running, preview or applied. Absent from an error.")
            .stringProperty("jobId", "Poll get_job_status while running.")
            .stringProperty("contentHash", "Revision of the entire reviewed plan.")
            .booleanProperty("complete", "All selected projects were searched.")
            .booleanProperty("canConfirm", "Complete with no blocking problems.")
            .stringArrayProperty(METHODS, "Requested method names.")
            .stringArrayProperty("projects", "Included project names.")
            .stringArrayProperty("skippedProjects", "Projects left outside the scope.")
            .stringArrayProperty("blockers", "Reasons confirmation is unavailable.")
            .integerProperty("totalBlockers", "Number of problems before limiting the list to 50.")
            .integerProperty("total", "Number of rows before paging.")
            .integerProperty("totalCalls", "Number of proposed call edits.")
            .integerProperty("totalText", "Number of manual BSL review locations.")
            .integerProperty("totalMetadata", "Number of manual metadata fixes.")
            .integerProperty("nextOffset", "Start of the next page, when more rows exist.")
            .objectArrayProperty("calls", "Resolved call edits with stable zero-based indices.")
            .objectArrayProperty("textOnly", "Other occurrences. Never changed automatically.")
            .stringArrayProperty("metadata", "Event and job bindings to edit manually.")
            .objectArrayProperty("modules", "Per-module write status and contentHash after read-back.")
            .integerArrayProperty("disabledIndices", "Skipped edits to review manually.")
            .stringProperty(McpKeys.MESSAGE, "Next step.")
            .build();
    }

    @Override
    public String execute(Map<String, String> params)
    {
        String missing = JsonUtils.requireArguments(params, McpKeys.PROJECT_NAME, FROM, TO, METHODS);
        if (missing != null)
        {
            return missing;
        }
        Integer waitSeconds = BackgroundJobPolling.readWaitSeconds(params, WAIT, MAX_WAIT, MAX_WAIT);
        if (waitSeconds == null)
        {
            return BackgroundJobPolling.waitSecondsError(WAIT, params.get(WAIT), MAX_WAIT, MAX_WAIT);
        }
        try
        {
            return operation.start(request(params), waitSeconds);
        }
        catch (IllegalArgumentException invalid)
        {
            return ToolResult.error(invalid.getMessage()).toJson();
        }
    }

    static Request request(Map<String, String> params)
    {
        List<String> methods = JsonArrayArguments.requireStringArray(params, METHODS).stream().map(String::strip).toList();
        String error = BslMethodTransfer.validateNames(methods);
        if (error != null)
        {
            throw new IllegalArgumentException(error);
        }
        if (methods.stream().anyMatch(name -> name.length() > 256 || !StringUtils.isValidName(name)))
        {
            throw new IllegalArgumentException("methodNames must contain only BSL identifiers up to 256 characters.");
        }
        String scope = JsonUtils.extractStringArgument(params, SCOPE);
        if (scope != null && !PROJECT.equals(scope) && !EXTENSIONS.equals(scope))
        {
            throw new IllegalArgumentException("Use scope=project or scope=projectAndExtensions.");
        }
        boolean confirm = JsonUtils.extractBooleanArgument(params, CONFIRM, false, true);
        String expected = JsonUtils.extractStringArgument(params, HASH);
        if (confirm && (expected == null || expected.isBlank()))
        {
            throw new IllegalArgumentException("confirm=true requires expectedHash from a move_methods preview.");
        }
        DisableRequest selection = DisableRequest.parse(JsonUtils.extractStringArgument(params, DISABLE));
        String invalid = selection.validationError("No files changed. Call move_methods");
        if (invalid != null)
        {
            throw new IllegalArgumentException(invalid);
        }
        if (!confirm && !selection.isEmpty())
        {
            throw new IllegalArgumentException("Pass disableIndices only with confirm=true and expectedHash.");
        }
        int offset = JsonNumbers.extractStrictInt(params, OFFSET, 0, 0, Integer.MAX_VALUE);
        if (confirm && offset != 0)
        {
            throw new IllegalArgumentException("Drop offset to confirm the entire plan.");
        }
        return new Request(JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME),
            JsonUtils.extractStringArgument(params, FROM), JsonUtils.extractStringArgument(params, TO), methods,
            JsonUtils.extractBooleanArgument(params, ONLY, false, true), EXTENSIONS.equals(scope), confirm,
            expected, selection.indices(), offset, JsonNumbers.extractStrictInt(params, McpKeys.LIMIT, 50, 1, PAGE));
    }
}
