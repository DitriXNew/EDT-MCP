/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Strict, model-free preflight for the single-form delete subset. Indexes are zero-based. */
public final class MetadataDeleteBatch
{
    private static final String FORCE = "force";
    private static final String CONFIRM = "confirm"; //$NON-NLS-1$
    private static final String UNSUPPORTED_BATCH = "unsupportedBatch";
    private static final String OPERATION_INDEX = "operationIndex";
    private static final String REASON = "reason";
    private static final String FAILED_OPERATION = "failedOperation";
    private static final String ROLLBACK_PERFORMED = "rollbackPerformed";

    public static final String OPERATIONS = "operations";
    public static final String ATOMIC = "atomic";
    public static final int MAX_OPERATIONS = 100;
    /** The argument that runs a delete as a background job without a readiness wait (#1080). */
    public static final String JOB_BY_DEFAULT_WHEN = "confirm=true"; //$NON-NLS-1$
    private static final Set<String> KEYS = Set.of("projectName", OPERATIONS, ATOMIC, CONFIRM, FORCE, WriteReadinessWait.KEY,
        WriteReadinessWait.KEY_WAIT_SECONDS);

    public final List<Operation> deletions = new ArrayList<>();
    public final List<Map<String, Object>> errors = new ArrayList<>();
    /** The fqn each operation index carried, as sent: kept for the failure fact when it could not be parsed. */
    private final Map<Integer, String> rawFqns = new LinkedHashMap<>();

    public static final class Operation
    {
        public final int index;
        public final String fqn;
        public final FormElementWriter.FormMemberRef ref;

        private Operation(int index, String fqn, FormElementWriter.FormMemberRef ref)
        {
            this.index = index;
            this.fqn = fqn;
            this.ref = ref;
        }
    }

    private MetadataDeleteBatch()
    {
    }

    public static MetadataDeleteBatch parse(Map<String, String> params)
    {
        MetadataDeleteBatch batch = new MetadataDeleteBatch();
        for (String key : params.keySet())
        {
            if (!KEYS.contains(key))
            {
                batch.error(-1, MetadataBatchVirtualState.INVALID_NOW, "Parameter '" + key
                    + "' is not supported in a batch. Pass operations instead of fqn; omit timeout.");
            }
        }
        String project = JsonUtils.extractStringArgument(params, "projectName");
        if (project == null || project.isBlank())
        {
            batch.error(-1, MetadataBatchVirtualState.INVALID_NOW, "Provide a non-empty projectName.");
        }
        batch.checkBooleans(params);
        String waitError = WriteReadinessWait.invalidMessage(params, MetadataCascadeBudget.MAX_READY_WAIT_SECONDS);
        if (waitError != null)
        {
            batch.error(-1, MetadataBatchVirtualState.INVALID_NOW, waitError);
        }
        String waitSecondsError = WriteReadinessWait.waitSecondsInvalidMessage(params,
            MetadataCascadeBudget.MAX_READY_WAIT_SECONDS, JOB_BY_DEFAULT_WHEN,
            JsonUtils.extractBooleanArgument(params, CONFIRM, false));
        if (waitError == null && waitSecondsError != null)
        {
            batch.error(-1, MetadataBatchVirtualState.INVALID_NOW, waitSecondsError);
        }
        if ("false".equals(params.get(ATOMIC)) || "true".equals(params.get(FORCE)))
        {
            batch.error(-1, UNSUPPORTED_BATCH, "Only atomic=true and force=false are supported. "
                + "Omit these parameters to use the safe defaults.");
        }
        batch.parseOperations(params);
        return batch;
    }

    /** Each of atomic, confirm and force, when present, must be the string true or false. */
    private void checkBooleans(Map<String, String> params)
    {
        for (String key : List.of(ATOMIC, CONFIRM, FORCE))
        {
            if (params.containsKey(key) && !"true".equals(params.get(key)) && !"false".equals(params.get(key)))
            {
                error(-1, MetadataBatchVirtualState.INVALID_NOW, "Parameter '" + key + "' must be a boolean; pass true or false.");
            }
        }
    }

    /** Parses the operations array: 1..MAX_OPERATIONS objects, each checked by {@link #parseOperation}. */
    private void parseOperations(Map<String, String> params)
    {
        try
        {
            JsonElement input = JsonParser.parseString(params.get(OPERATIONS));
            if (!input.isJsonArray() || input.getAsJsonArray().isEmpty()
                || input.getAsJsonArray().size() > MAX_OPERATIONS)
            {
                error(-1, MetadataBatchVirtualState.INVALID_NOW, "operations must be an array of 1..100 {action:'delete', fqn:'...'} objects.");
                return;
            }
            int index = 0;
            for (JsonElement item : input.getAsJsonArray())
            {
                if (!item.isJsonObject())
                {
                    error(index, MetadataBatchVirtualState.INVALID_NOW, "operations[" + index + "] must be an object with action and fqn.");
                }
                else
                {
                    parseOperation(index, item.getAsJsonObject());
                }
                index++;
            }
        }
        catch (RuntimeException e)
        {
            error(-1, MetadataBatchVirtualState.INVALID_NOW, "Cannot parse operations. Pass a JSON array of {action:'delete', fqn:'...'} objects.");
        }
    }

    private void parseOperation(int index, JsonObject item)
    {
        for (String key : item.keySet())
        {
            if (!Set.of(McpKeys.ACTION, "fqn").contains(key))
            {
                error(index, MetadataBatchVirtualState.INVALID_NOW, "Unknown operation parameter '" + key + "'. Use only action and fqn.");
            }
        }
        if (!"delete".equals(string(item.get(McpKeys.ACTION))))
        {
            error(index, UNSUPPORTED_BATCH, "Unsupported action '" + item.get(McpKeys.ACTION)
                + "'. This batch supports only action='delete'; use create_metadata or modify_metadata separately.");
        }
        String fqn = string(item.get("fqn"));
        if (fqn != null)
        {
            rawFqns.put(index, fqn);
        }
        if (fqn == null || fqn.isBlank())
        {
            error(index, MetadataBatchVirtualState.INVALID_NOW, "Provide a non-empty string fqn for operations[" + index + "].");
            return;
        }
        try
        {
            String normalized = MetadataTypeUtils.normalizeFqn(fqn);
            FormElementWriter.FormMemberRef ref = FormMemberAddress.parse(normalized);
            if (ref == null || ref.ownerAttributeName != null
                || FormKindTokens.kindForToken(ref.kindToken) == FormElementWriter.Kind.ATTRIBUTE)
            {
                error(index, UNSUPPORTED_BATCH, "Unsupported batch target '" + fqn
                    + "'. Use items, commands, parameters or handlers of ONE form; delete attributes/columns separately.");
                return;
            }
            if (!deletions.isEmpty() && !deletions.get(0).ref.formPath.equalsIgnoreCase(ref.formPath))
            {
                error(index, UNSUPPORTED_BATCH, "Target '" + fqn + "' belongs to another form. Split the batch by form.");
            }
            deletions.add(new Operation(index, normalized, ref));
        }
        catch (RuntimeException e)
        {
            error(index, MetadataBatchVirtualState.INVALID_NOW, "Invalid fqn '" + fqn + "'. Use get_metadata_details to find a form member address.");
        }
    }

    private static String string(JsonElement value)
    {
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()
            ? value.getAsString() : null;
    }

    public void error(int index, String reason, String message)
    {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put(OPERATION_INDEX, index);
        entry.put(REASON, reason);
        entry.put(McpKeys.ERROR, message);
        errors.add(entry);
    }

    /**
     * Uniform "which operation failed" fact carried by every batch failure answer. Index is zero-based;
     * -1 means the failure is not attributable to one operation (request level, export, unknown outcome).
     */
    public static Map<String, Object> failedOperation(int index, String fqn, String reason, String message)
    {
        Map<String, Object> failed = new LinkedHashMap<>();
        failed.put("index", index);
        failed.put(McpKeys.ACTION, "delete");
        failed.put("fqn", fqn);
        failed.put(REASON, reason);
        failed.put("message", message);
        return failed;
    }

    /** The canonical English form of a parsed target, the same form {@code items[].fqn} uses. */
    public static String canonicalFqn(String fqn)
    {
        try
        {
            return MetadataTypeUtils.toCanonicalEnglishFqn(fqn);
        }
        catch (RuntimeException e)
        {
            return fqn;
        }
    }

    /** The target of an operation index: canonical when parsed, the raw value when parsing failed, else null. */
    private String fqnOf(int index)
    {
        return deletions.stream().filter(op -> op.index == index).map(op -> canonicalFqn(op.fqn)).findFirst()
            .orElse(rawFqns.get(index));
    }

    /** The failing operation with the smallest index; a request-level error only when no operation failed. */
    private Map<String, Object> firstFailure()
    {
        Map<String, Object> first = null;
        for (Map<String, Object> entry : errors)
        {
            int index = (Integer)entry.get(OPERATION_INDEX);
            if (index >= 0 && (first == null || index < (Integer)first.get(OPERATION_INDEX)))
            {
                first = entry;
            }
        }
        if (first == null)
        {
            first = errors.get(0);
        }
        int index = (Integer)first.get(OPERATION_INDEX);
        return failedOperation(index, index >= 0 ? fqnOf(index) : null, (String)first.get(REASON),
            (String)first.get(McpKeys.ERROR));
    }

    public String refusal()
    {
        return ToolResult.error("Batch preflight failed. Correct all listed errors and preview again; nothing was changed.")
            .put(REASON, "invalidBatch").put("errors", errors).put(FAILED_OPERATION, firstFailure())
            .put("applied", Collections.emptyList())
            .put("committed", false).put(ROLLBACK_PERFORMED, false).put("persistenceState", "unchanged")
            .put("remainingState", "Project unchanged by this request.")
            .put("safeRetry", "Correct the listed errors, then preview the complete batch again.").toJson();
    }

    /**
     * The final-answer normaliser of a batch request (#582): every failure answer leaves the tool with
     * {@code failedOperation} (index -1 when not attributable to one operation) and {@code retry}, whose
     * {@code safe} is derived here, once, from the answer's own mutation evidence - so no branch, and no
     * later marker added by the write base (admission, recorded write), can leave {@code safe:true} beside
     * evidence that something may be applied. Successes and non-JSON pass unchanged.
     *
     * @param answer the answer about to leave the tool
     * @return the answer, with the two failure facts on a failure
     */
    public static String finishFailure(String answer)
    {
        if (!ToolResult.isErrorPayload(answer))
        {
            return answer;
        }
        JsonObject result;
        try
        {
            result = JsonParser.parseString(answer).getAsJsonObject();
        }
        catch (RuntimeException e)
        {
            return answer;
        }
        boolean committed = WriteOutcome.committed(result);
        boolean unknown = WriteOutcome.unknown(result);
        if (!result.has(FAILED_OPERATION) || !result.get(FAILED_OPERATION).isJsonObject())
        {
            addRequestLevelFailure(result, committed, unknown);
        }
        String instruction = retryInstruction(result, committed, unknown);
        result.add("retry", GsonProvider.get().toJsonTree(retry(!committed && !unknown, instruction)));
        if (unknown && !committed)
        {
            markOutcomeUnknown(result, instruction);
        }
        return GsonProvider.toJson(result);
    }

    /** Adds a {@code failedOperation} with index -1, its reason taken from the answer or derived from the outcome. */
    private static void addRequestLevelFailure(JsonObject result, boolean committed, boolean unknown)
    {
        String reason = string(result.get(REASON));
        if (reason == null)
        {
            if (committed)
            {
                reason = "failedAfterCommit"; //$NON-NLS-1$
            }
            else if (unknown)
            {
                reason = "batchOutcomeUnknown"; //$NON-NLS-1$
            }
            else
            {
                reason = "batchRefused"; //$NON-NLS-1$
            }
        }
        String message = string(result.get(McpKeys.ERROR));
        result.add(FAILED_OPERATION, GsonProvider.get().toJsonTree(
            failedOperation(-1, null, reason, message == null ? "" : message)));
    }

    /** The retry instruction matching the answer's mutation evidence. */
    private static String retryInstruction(JsonObject result, boolean committed, boolean unknown)
    {
        String instruction;
        if (committed)
        {
            instruction = "Do not repeat applied operations: they are committed. Read back the form with "
                + "get_metadata_details, check Form.form on disk, and send only what remains.";
        }
        else if (unknown)
        {
            instruction = "Do not resend the batch blindly: operations may be applied. Read back every target "
                + "with get_metadata_details and inspect Form.form first.";
        }
        else if (WriteReadinessWait.REASON_BUSY.equals(string(result.get(REASON))))
        {
            instruction = McpConstants.NOTHING_RAN + " Another job holds the project: repeat this call after that job ends.";
        }
        else
        {
            instruction = "Nothing was applied. Correct the cause, preview the complete batch again, then confirm.";
        }
        return instruction;
    }

    /**
     * An admitted mutation that failed is of unknown outcome: the descriptive fields written for a
     * clean rollback must not claim the project is unchanged next to retry.safe:false.
     */
    private static void markOutcomeUnknown(JsonObject result, String instruction)
    {
        boolean claimedRollback = result.has(ROLLBACK_PERFORMED);
        result.remove(ROLLBACK_PERFORMED);
        result.addProperty("rollbackState", "unknown");
        result.addProperty("persistenceState", "unknown");
        result.addProperty("remainingState",
            McpConstants.OUTCOME_IS_UNKNOWN + ": inspect every target with get_metadata_details and Form.form before any retry.");
        result.addProperty("safeRetry", instruction);
        String error = string(result.get(McpKeys.ERROR));
        if (claimedRollback && error != null)
        {
            result.addProperty(McpKeys.ERROR, error + " " + McpConstants.OUTCOME_IS_UNKNOWN + ": read back every target first.");
        }
    }

    /** Machine-readable retry advice that mirrors the free-text safeRetry. */
    public static Map<String, Object> retry(boolean safe, String instruction)
    {
        Map<String, Object> retry = new LinkedHashMap<>();
        retry.put("safe", safe);
        retry.put("instruction", instruction);
        return retry;
    }

    public List<Integer> indexes()
    {
        return deletions.stream().map(op -> op.index).toList();
    }
}
