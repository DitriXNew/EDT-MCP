// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.impl;

import java.util.LinkedHashMap;
import java.util.Map;

import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.ToolAnnotations;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.tools.base.MetadataBatchRunner;
import com.ditrix.edt.mcp.server.tools.base.MetadataChangeBatch;
import com.ditrix.edt.mcp.server.utils.WriteReadinessWait;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Runs a sequence of {@code create_metadata} / {@code modify_metadata} / {@code delete_metadata} calls on one project
 * in one request (#582). It owns no write logic and no schema of its own for a step: a step is
 * {@code {action, ...that tool's own arguments}}, checked against the delegated tool's live schema and run through its
 * full pipeline. The whole batch is checked first; the steps then run in order and the batch stops at the first step
 * that is not applied. See {@link MetadataBatchRunner}.
 */
public class ApplyMetadataChangesTool implements IMcpTool
{
    private static final String OPERATIONS = "operations"; //$NON-NLS-1$
    private static final String CONFIRM = "confirm"; //$NON-NLS-1$
    private static final String EXPECTED_HASH = "expectedHash"; //$NON-NLS-1$

    /** The tool name. */
    public static final String NAME = MetadataBatchRunner.NAME;

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Run a sequence of create_metadata / modify_metadata / delete_metadata calls on one project in one " //$NON-NLS-1$
            + "request. Each step is {action, ...that tool's own arguments without projectName}. The whole batch " //$NON-NLS-1$
            + "is checked first. Steps then run in order and the batch STOPS at the first failed step: earlier " //$NON-NLS-1$
            + "steps stay applied, each step is atomic on its own, the batch is not. With a delete step, call " //$NON-NLS-1$
            + "WITHOUT confirm to preview, then again with confirm=true and expectedHash. A jobId may be " //$NON-NLS-1$
            + "returned: poll get_job_status. Before any retry check that job and send only " //$NON-NLS-1$
            + "retry.remainingOperations, never completed steps. Parameters and examples: " //$NON-NLS-1$
            + "get_tool_guide('apply_metadata_changes')."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        String schema = JsonSchemaBuilder.object()
            .stringProperty(McpKeys.PROJECT_NAME, "EDT project name (required). One project per batch.", true) //$NON-NLS-1$
            .objectArrayProperty(OPERATIONS,
                "Steps in run order, 1.." + MetadataChangeBatch.MAX_STEPS + " (required). Each: {action:'create'|" //$NON-NLS-1$ //$NON-NLS-2$
                    + "'modify'|'delete', ...}; the other keys are that tool's own arguments as in a direct call, " //$NON-NLS-1$
                    + "without projectName/confirm/expectedHash/waitForReadySeconds.", //$NON-NLS-1$
                true)
            .booleanProperty(CONFIRM,
                "With a delete step: false/omitted = preview only, true = run (needs expectedHash). Without one the " //$NON-NLS-1$
                    + "batch runs at once; false asks for a dry check.") //$NON-NLS-1$
            .stringProperty(EXPECTED_HASH,
                "The preview's contentHash; required with confirm=true when a delete step is present.") //$NON-NLS-1$
            .integerProperty(WriteReadinessWait.KEY,
                "Per step: wait up to this many seconds (0.." + MetadataBatchRunner.MAX_READY_SECONDS //$NON-NLS-1$
                    + ", default " + MetadataBatchRunner.DEFAULT_READY_SECONDS + ") for the project to be ready " //$NON-NLS-1$ //$NON-NLS-2$
                    + "before its write; still not ready: that step is not written and the batch stops.") //$NON-NLS-1$
            .integerProperty(WriteReadinessWait.KEY_WAIT_SECONDS,
                "How long this call waits for the batch job (0.." + WriteReadinessWait.MAX_WAIT_SECONDS //$NON-NLS-1$
                    + ", default " + WriteReadinessWait.DEFAULT_WAIT_SECONDS + "); expiry does not cancel the " //$NON-NLS-1$ //$NON-NLS-2$
                    + "batch, it returns the jobId.", 0, WriteReadinessWait.MAX_WAIT_SECONDS) //$NON-NLS-1$
            .build();
        JsonObject object = JsonParser.parseString(schema).getAsJsonObject();
        JsonObject operations = object.getAsJsonObject("properties").getAsJsonObject(OPERATIONS); //$NON-NLS-1$
        operations.addProperty("minItems", 1); //$NON-NLS-1$
        operations.addProperty("maxItems", MetadataChangeBatch.MAX_STEPS); //$NON-NLS-1$
        JsonObject item = JsonParser.parseString(JsonSchemaBuilder.object()
            .enumProperty("action", "The delegated tool: create_metadata, modify_metadata or delete_metadata (a rename is "
                + "not batched: call rename_metadata_object)", true, //$NON-NLS-1$ //$NON-NLS-2$
                "create", "modify", "delete") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            .build()).getAsJsonObject();
        item.addProperty("additionalProperties", true); //$NON-NLS-1$
        operations.add("items", item); //$NON-NLS-1$
        return GsonProvider.toJson(object);
    }

    @Override
    public String getOutputSchema()
    {
        return JsonSchemaBuilder.object()
            .booleanProperty("success", "true: every step applied, or a preview/pending job (accepted only)", true) //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("jobId", "Background job of this batch; poll get_job_status") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("status", "'running' when the call returned before the job ended: accepted, nothing " //$NON-NLS-1$ //$NON-NLS-2$
                + "reported done yet") //$NON-NLS-1$
            .stringProperty("blockingJobId", "A refused call: the other job that holds the project") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty(McpKeys.ACTION, "'preview', 'executed' or 'stopped'") //$NON-NLS-1$
            .stringProperty("reason", "Why the batch was refused or ended early: invalidBatch, hashMismatch, " //$NON-NLS-1$ //$NON-NLS-2$
                + "consentDenied, notReady, stepFailed, stepOutcomeUnknown, persistenceIncomplete, " //$NON-NLS-1$
                + "stoppedBetweenSteps, previewFailed") //$NON-NLS-1$
            .stringProperty("contentHash", "Preview token; pass as expectedHash with confirm=true") //$NON-NLS-1$ //$NON-NLS-2$
            .integerProperty("stepCount", "Number of steps in the batch") //$NON-NLS-1$ //$NON-NLS-2$
            .objectArrayProperty("errors", "Every error of a refused batch: operationIndex, reason, error") //$NON-NLS-1$ //$NON-NLS-2$
            .objectArrayProperty("steps", "Per step: index, action, fqn, status (applied, failed, outcomeUnknown, " //$NON-NLS-1$ //$NON-NLS-2$
                + "appliedNotPersisted, notExecuted, previewed, previewFailed, checked) and result = that tool's own answer") //$NON-NLS-1$
            .integerArrayProperty("completedSteps", "Indexes of the applied steps") //$NON-NLS-1$ //$NON-NLS-2$
            .integerArrayProperty("notExecutedSteps", "Indexes of the steps left unexecuted") //$NON-NLS-1$ //$NON-NLS-2$
            .integerArrayProperty("outcomeUnknownSteps", "Indexes of steps that may or may not be applied") //$NON-NLS-1$ //$NON-NLS-2$
            .integerArrayProperty("appliedNotPersistedSteps", "Indexes of steps applied in the model but not on disk") //$NON-NLS-1$ //$NON-NLS-2$
            .objectProperty("failedStep", "The step that stopped the batch: index, action, fqn, reason, message") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("persistenceState", "Worst state over the applied steps: unchanged, persisted, " //$NON-NLS-1$ //$NON-NLS-2$
                + "exportPending, unknown") //$NON-NLS-1$
            .stringArrayProperty("writtenProjects", "Projects the applied steps wrote in") //$NON-NLS-1$ //$NON-NLS-2$
            .objectProperty("retry", "safe, instruction and remainingOperations: the exact steps to send as a new batch") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("error", "Why the call was refused or the batch stopped") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty(McpKeys.MESSAGE, "Human-readable summary") //$NON-NLS-1$
            .build();
    }

    @Override
    public ToolAnnotations getAnnotations()
    {
        return new ToolAnnotations(null, Boolean.FALSE, Boolean.TRUE, null, Boolean.FALSE);
    }

    @Override
    public ResponseType getResponseType()
    {
        return ResponseType.JSON;
    }

    @Override
    public String execute(Map<String, String> params)
    {
        // Every declared parameter is read here by its own name; the runner takes the normalised request.
        Map<String, String> request = new LinkedHashMap<>();
        copy(request, McpKeys.PROJECT_NAME, params.get(McpKeys.PROJECT_NAME));
        copy(request, OPERATIONS, params.get(OPERATIONS));
        copy(request, CONFIRM, params.get(CONFIRM));
        copy(request, EXPECTED_HASH, params.get(EXPECTED_HASH));
        copy(request, "waitForReadySeconds", params.get("waitForReadySeconds")); //$NON-NLS-1$ //$NON-NLS-2$
        copy(request, "waitSeconds", params.get("waitSeconds")); //$NON-NLS-1$ //$NON-NLS-2$
        return MetadataBatchRunner.execute(request);
    }

    private static void copy(Map<String, String> request, String key, String value)
    {
        if (value != null)
        {
            request.put(key, value);
        }
    }
}
