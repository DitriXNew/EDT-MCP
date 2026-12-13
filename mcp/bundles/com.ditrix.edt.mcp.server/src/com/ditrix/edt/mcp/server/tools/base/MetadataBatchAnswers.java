// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.base;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.MetadataDeleteBatch;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Builds step entries, retry data and refusals for batches that did not run. */
final class MetadataBatchAnswers
{
    private MetadataBatchAnswers()
    {
    }

    private static List<Integer> allIndexes(MetadataChangeBatch batch, int from)
    {
        List<Integer> indexes = new ArrayList<>();
        for (MetadataChangeBatch.Step step : batch.steps())
        {
            if (step.index() >= from)
            {
                indexes.add(step.index());
            }
        }
        return indexes;
    }

    static Map<String, Object> entry(MetadataChangeBatch.Step step, String status, String answer)
    {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("index", step.index()); //$NON-NLS-1$
        entry.put(McpKeys.ACTION, step.action());
        entry.put("fqn", step.fqn()); //$NON-NLS-1$
        entry.put(MetadataBatchRunner.KEY_STATUS, status);
        if (answer != null)
        {
            entry.put(MetadataBatchRunner.KEY_RESULT, parseOrText(answer));
        }
        return entry;
    }

    private static JsonElement parseOrText(String answer)
    {
        try
        {
            return JsonParser.parseString(answer);
        }
        catch (RuntimeException e)
        {
            return new com.google.gson.JsonPrimitive(answer);
        }
    }

    static Map<String, Object> retry(boolean safe, String instruction, List<JsonObject> remaining)
    {
        Map<String, Object> retry = new LinkedHashMap<>(MetadataDeleteBatch.retry(safe, instruction));
        if (remaining != null)
        {
            retry.put("remainingOperations", remaining); //$NON-NLS-1$
        }
        return retry;
    }

    /** The refusal of a batch whose static or virtual check found errors: nothing was written. */
    static String invalidBatch(MetadataChangeBatch batch, List<Map<String, Object>> errors)
    {
        Map<String, Object> first = errors.get(0);
        int index = (Integer)first.get("operationIndex"); //$NON-NLS-1$
        Map<String, Object> out = new LinkedHashMap<>();
        out.put(MetadataBatchRunner.KEY_SUCCESS, false);
        out.put(MetadataBatchRunner.KEY_REASON, "invalidBatch"); //$NON-NLS-1$
        out.put(ToolResult.KEY_ERROR, "The batch was refused before anything was written: " + errors.size() //$NON-NLS-1$
            + " error(s). Correct all listed errors and send the batch again."); //$NON-NLS-1$
        out.put("errors", errors); //$NON-NLS-1$
        MetadataChangeBatch.Step step = null;
        for (MetadataChangeBatch.Step candidate : batch.steps())
        {
            if (candidate.index() == index)
            {
                step = candidate;
            }
        }
        JsonObject raw = step == null ? batch.rawOperation(index) : null;
        Map<String, Object> failed = new LinkedHashMap<>();
        failed.put("index", index); //$NON-NLS-1$
        failed.put(McpKeys.ACTION, step != null ? step.action() : rawString(raw, McpKeys.ACTION));
        failed.put("fqn", step != null ? step.fqn() : rawString(raw, "fqn")); //$NON-NLS-1$ //$NON-NLS-2$
        failed.put(MetadataBatchRunner.KEY_REASON, first.get(MetadataBatchRunner.KEY_REASON));
        failed.put("message", first.get(ToolResult.KEY_ERROR)); //$NON-NLS-1$
        out.put("failedStep", failed); //$NON-NLS-1$
        out.put("completedSteps", List.of()); //$NON-NLS-1$
        out.put("notExecutedSteps", allIndexes(batch, 0)); //$NON-NLS-1$
        out.put(MetadataBatchRunner.KEY_PERSISTENCE, "unchanged"); //$NON-NLS-1$
        out.put("retry", MetadataDeleteBatch.retry(true, "Correct all listed errors and send the batch again.")); //$NON-NLS-1$ //$NON-NLS-2$
        return com.ditrix.edt.mcp.server.protocol.GsonProvider.toJson(out);
    }

    private static String rawString(JsonObject raw, String key)
    {
        return raw != null && raw.has(key) && raw.get(key).isJsonPrimitive() ? raw.get(key).getAsString() : null;
    }

    static String hashMismatch(MetadataChangeBatch batch, String expected, String hash)
    {
        String message = expected == null
            ? "A batch with a delete step needs confirm=true AND expectedHash from its preview. Call without confirm " //$NON-NLS-1$
                + "to get the preview and its contentHash."  //$NON-NLS-1$
            : "expectedHash does not match these operations, or the forms their delete steps reach into (one of " //$NON-NLS-1$
                + "them changed since the preview). Preview again."; //$NON-NLS-1$
        return stopped(batch, "hashMismatch", message + " " + McpConstants.NOTHING_RAN); //$NON-NLS-1$
    }

    /** A terminal answer in which no step was run. */
    static String stopped(MetadataChangeBatch batch, String reason, String message)
    {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put(MetadataBatchRunner.KEY_SUCCESS, false);
        out.put(McpKeys.ACTION, "stopped"); //$NON-NLS-1$
        out.put(MetadataBatchRunner.KEY_REASON, reason);
        out.put(ToolResult.KEY_ERROR, message);
        out.put("stepCount", batch.steps().size()); //$NON-NLS-1$
        out.put("completedSteps", List.of()); //$NON-NLS-1$
        out.put("notExecutedSteps", allIndexes(batch, 0)); //$NON-NLS-1$
        out.put(MetadataBatchRunner.KEY_PERSISTENCE, "unchanged"); //$NON-NLS-1$
        List<JsonObject> remaining = new ArrayList<>();
        batch.steps().forEach(step -> remaining.add(step.sent()));
        out.put("retry", retry(true, McpConstants.NOTHING_RAN + " Send the batch again once the cause is fixed.", //$NON-NLS-1$
            remaining));
        return com.ditrix.edt.mcp.server.protocol.GsonProvider.toJson(out);
    }
}
