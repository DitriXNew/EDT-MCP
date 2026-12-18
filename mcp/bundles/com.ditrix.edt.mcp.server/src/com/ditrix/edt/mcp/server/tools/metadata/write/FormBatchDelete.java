/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import static com.ditrix.edt.mcp.server.tools.metadata.write.DeleteRequest.platformVersionOf;
import static com.ditrix.edt.mcp.server.tools.metadata.write.FormMemberPreview.collectRemovedMembers;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.util.EcoreUtil;

import com._1c.g5.v8.dt.form.model.AbstractFormAttribute;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.ConsentPreview;
import com.ditrix.edt.mcp.server.utils.FormDataPathUsage;
import com.ditrix.edt.mcp.server.utils.FormKindTokens;
import com.ditrix.edt.mcp.server.utils.FormElementWriter;
import com.ditrix.edt.mcp.server.utils.FormValidationException;
import com.ditrix.edt.mcp.server.utils.MetadataDeleteBatch;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.WriteScope;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Preflights every requested member before committing one atomic form edit. */
public final class FormBatchDelete
{
    private static final String APPLIED = "applied";
    private static final String COMMITTED = "committed";
    private static final String ROLLBACK_PERFORMED = "rollbackPerformed";
    private static final String PERSISTENCE_STATE = "persistenceState";
    private static final String UNCHANGED = "unchanged";
    private static final String REASON = "reason";
    private static final String REMAINING_STATE = "remainingState";
    private static final String SAFE_RETRY = "safeRetry";
    private static final String FAILED_OPERATION = "failedOperation";

    private final DeleteMetadataService service;

    public FormBatchDelete(DeleteMetadataService service)
    {
        this.service = service;
    }

    /** Preflights the supported batch and authorizes its single form write through the existing gate. */
    String deleteFormBatch(Map<String, String> params)
    {
        MetadataDeleteBatch batch = MetadataDeleteBatch.parse(params);
        if (!batch.errors.isEmpty())
        {
            return batch.refusal();
        }
        try
        {
            String projectName = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);
            DeleteProject ctx = service.resolveDeleteProject(projectName, batch.deletions.get(0).fqn);
            if (ctx.hasError())
            {
                return unchangedBatchError(ctx.error);
            }
            FormElementWriter.FormEditContext fctx = FormElementWriter.resolveForEdit(ctx.project,
                ctx.scope, batch.deletions.get(0).ref.formPath,
                "Form not found. Use get_metadata_details to find the form before previewing operations.");
            Version version = platformVersionOf(ctx);
            List<Map<String, Object>> preview = FormElementWriter.readEditableForm(fctx, "DeleteFormBatchPreflight",
                (formModel, tx) -> formBatchPreflight(formModel, batch, version));
            if (!batch.errors.isEmpty())
            {
                return batch.refusal();
            }
            if (!JsonUtils.extractBooleanArgument(params, "confirm", false))
            {
                WriteScope.recordNothingQueued();
                return ToolResult.success().put(McpKeys.ACTION, DeleteMetadataService.VAL_PREVIEW).put("atomic", true)
                    .put(DeleteMetadataService.KEY_ITEMS, preview).put(APPLIED, Collections.emptyList()).put(COMMITTED, false)
                    .put(ROLLBACK_PERFORMED, false).put(PERSISTENCE_STATE, UNCHANGED)
                    .put(McpKeys.MESSAGE, "Preview only. Confirm the same operations to delete all targets in one "
                        + "model transaction. External references are not rewritten; re-check with get_metadata_details.")
                    .toJson();
            }
            ConsentPreview consent = new ConsentPreview("Delete form members",
                "Removes the listed members and their contained descendants from " + batch.deletions.get(0).ref.formPath
                    + ". External references are not rewritten.", preview.stream().mapToInt(item ->
                        1 + ((List<?>)item.get("descendants")).size()).sum(),
                batch.deletions.stream().map(op -> op.fqn).toList());
            String result = service.deleteWithConsent(consent, () -> performFormBatch(fctx, batch, version, preview));
            return classifyBatchOutcome(result);
        }
        catch (RuntimeException e)
        {
            String ready = FormValidationException.jsonOf(e);
            if (ready != null)
            {
                return unchangedBatchError(ready);
            }
            Log.error("Error preparing form delete batch", e);
            return unchangedBatchError(ToolResult.error("Cannot prepare operations: " + DeleteMetadataService.failureMessage(e)
                + ". Inspect the form with get_metadata_details before retrying.").toJson());
        }
    }

    private static String classifyBatchOutcome(String result)
    {
        JsonObject outcome = JsonParser.parseString(result).getAsJsonObject();
        return ToolResult.isErrorPayload(result) && !outcome.has(APPLIED)
            && !outcome.has("mutationOutcomeUnknown") && !outcome.has("mutationCommitted")
                ? unchangedBatchError(result) : result;
    }

    /** Resolves every target and its removal scope before any model mutation. */
    public static List<Map<String, Object>> formBatchPreflight(EObject formModel, MetadataDeleteBatch batch, Version version)
    {
        List<Map<String, Object>> items = new ArrayList<>();
        List<EObject> targets = new ArrayList<>();
        for (MetadataDeleteBatch.Operation op : batch.deletions)
        {
            boolean handler = FormKindTokens.isHandlerToken(op.ref.kindToken);
            EObject target = FormMemberTarget.resolveFormTarget(formModel, op.ref, handler);
            targets.add(target);
            if (target == null || target instanceof AbstractFormAttribute)
            {
                if (target == null)
                {
                    batch.error(op.index, "invalidNow", JsonParser.parseString(FormMemberTarget.formMemberNotFound(op.ref, handler, //$NON-NLS-1$
                        FormMemberTarget.formTargetAdvice(formModel, op.ref, handler, op.fqn, version)))
                        .getAsJsonObject().get("error").getAsString()); //$NON-NLS-1$
                }
                else
                {
                    batch.error(op.index, "unsupportedBatch", "Target '" + op.fqn //$NON-NLS-1$ //$NON-NLS-2$
                        + "' is an attribute/column. Use a separate delete_metadata call."); //$NON-NLS-1$
                }
                continue;
            }
            Map<String, Object> item = new java.util.LinkedHashMap<>();
            item.put("operationIndex", op.index);
            item.put("fqn", MetadataTypeUtils.toCanonicalEnglishFqn(op.fqn));
            item.put("name", op.ref.name);
            item.put("type", target.eClass().getName());
            List<Map<String, Object>> descendants = new ArrayList<>();
            boolean truncated = collectRemovedMembers(target, descendants);
            if (truncated)
            {
                batch.error(op.index, "unsupportedBatch", "Removal scope of '" + op.fqn
                    + "' exceeds the preview limit. Split this batch or delete the member separately.");
            }
            item.put("descendants", descendants);
            items.add(item);
        }
        rejectOverlappingTargets(batch, targets);
        return items;
    }

    private static void rejectOverlappingTargets(MetadataDeleteBatch batch, List<EObject> targets)
    {
        for (int i = 0; i < targets.size(); i++)
        {
            for (int j = i + 1; j < targets.size(); j++)
            {
                EObject left = targets.get(i);
                EObject right = targets.get(j);
                if (left != null && right != null && (left == right
                    || EcoreUtil.isAncestor(left, right) || EcoreUtil.isAncestor(right, left)))
                {
                    batch.error(batch.deletions.get(j).index, "dependsOnPriorOperation",
                        "Targets overlap with operation " + batch.deletions.get(i).index
                            + ". Keep only the containing target (or remove the duplicate) and preview again.");
                }
            }
        }
    }

    public String performFormBatch(FormElementWriter.FormEditContext fctx, MetadataDeleteBatch batch, Version version,
        List<Map<String, Object>> authorized)
    {
        try
        {
            boolean exported = FormElementWriter.writeEditableForm(fctx, "DeleteFormBatch", (formModel, tx) -> {
                // Consent may have yielded to another editor. Recheck the whole scope before removing anything.
                List<Map<String, Object>> current = formBatchPreflight(formModel, batch, version);
                if (!batch.errors.isEmpty())
                {
                    throw new FormValidationException(batch.refusal());
                }
                if (!authorized.equals(current))
                {
                    throw new FormValidationException(unchangedBatchError(ToolResult.error(
                        "Form changed since consent. Preview the complete operations again before confirming.")
                        .put(REASON, "batchScopeChanged").toJson()));
                }
                removeFormBatchTargets(formModel, batch);
            });
            return ToolResult.success().put(McpKeys.ACTION, DeleteMetadataService.VAL_EXECUTED).put("atomic", true)
                .put(DeleteMetadataService.KEY_ITEMS, authorized).put(APPLIED, batch.indexes()).put(COMMITTED, true)
                .put(ROLLBACK_PERFORMED, false).put("exportSubmitted", exported)
                .put(PERSISTENCE_STATE, "exportPending")
                .put(REMAINING_STATE, "All listed targets and contained descendants removed. External references retained.")
                .put(SAFE_RETRY, "Do not repeat applied operations. Read back the form and check its markers and disk export.")
                .toJson();
        }
        catch (RuntimeException e)
        {
            String ready = FormValidationException.jsonOf(e);
            if (ready != null)
            {
                return ready;
            }
            // A commit/export failure outside the task body is opaque. Never infer rollback from it.
            Log.error("Error applying form delete batch", e);
            String error = WriteScope.markCurrentErrorAfterRecordedWrite(ToolResult.error(
                "Batch transaction/export failed: " + DeleteMetadataService.failureMessage(e)
                    + ". Do not blindly repeat operations; inspect the form and disk first.")
                .put("possibleApplied", batch.indexes()).put("rollbackState", "unknown")
                .put(PERSISTENCE_STATE, "unknown").put(REASON, "batchOutcomeUnknown")
                .put(FAILED_OPERATION, MetadataDeleteBatch.failedOperation(-1, null, "batchOutcomeUnknown",
                    DeleteMetadataService.failureMessage(e)))
                .put(SAFE_RETRY, "Read back every target with get_metadata_details and inspect Form.form before retrying.")
                .toJson());
            JsonObject result = JsonParser.parseString(error).getAsJsonObject();
            if (result.has("mutationCommitted"))
            {
                result.addProperty(COMMITTED, true);
                result.addProperty(ROLLBACK_PERFORMED, false);
                result.addProperty("rollbackState", "notPerformed");
                result.add(APPLIED, GsonProvider.get().toJsonTree(batch.indexes()));
                // The commit is recorded: the answer says so in its reason and text, not "outcome unknown".
                result.addProperty(REASON, "failedAfterCommit");
                result.addProperty("error", "The batch committed to the model, then failed: " + DeleteMetadataService.failureMessage(e)
                    + ". Do not repeat applied operations; read back the form and check its disk export.");
                result.addProperty(PERSISTENCE_STATE, "unconfirmed");
                result.addProperty(REMAINING_STATE,
                    "All listed targets and contained descendants removed in the model; disk export unconfirmed.");
                result.addProperty(SAFE_RETRY,
                    "Do not repeat applied operations. Read back the form and check its markers and disk export.");
                result.add(FAILED_OPERATION, GsonProvider.get().toJsonTree(MetadataDeleteBatch.failedOperation(-1, null,
                    "failedAfterCommit", DeleteMetadataService.failureMessage(e))));
                result.remove("possibleApplied");
            }
            return GsonProvider.toJson(result);
        }
    }

    /** Uses the same member writer as the single-item delete, inside the caller's one transaction. */
    public static void removeFormBatchTargets(EObject formModel, MetadataDeleteBatch batch)
    {
        for (MetadataDeleteBatch.Operation op : batch.deletions)
        {
            try
            {
                EObject target = FormMemberTarget.resolveFormTarget(formModel, op.ref, FormKindTokens.isHandlerToken(op.ref.kindToken));
                FormDataPathUsage.removeFormMember(formModel, target);
            }
            catch (RuntimeException e)
            {
                throw new FormValidationException(ToolResult.error("Operation " + op.index + " ('" + op.fqn
                    + "') failed: " + DeleteMetadataService.failureMessage(e) + ". The model transaction was rolled back; preview again.")
                    .put(REASON, "batchOperationFailed").put("failedOperationIndex", op.index)
                    .put(FAILED_OPERATION, MetadataDeleteBatch.failedOperation(op.index,
                        MetadataDeleteBatch.canonicalFqn(op.fqn), "batchOperationFailed", DeleteMetadataService.failureMessage(e)))
                    .put(APPLIED, Collections.emptyList()).put(COMMITTED, false).put(ROLLBACK_PERFORMED, true)
                    .put(PERSISTENCE_STATE, UNCHANGED).put(REMAINING_STATE, "Project unchanged by this batch.")
                    .put(SAFE_RETRY, "Correct the cause, preview the complete batch again, then confirm.").toJson());
            }
        }
    }

    public static String unchangedBatchError(String error)
    {
        JsonObject result = JsonParser.parseString(error).getAsJsonObject();
        result.add(APPLIED, new JsonArray());
        result.addProperty(COMMITTED, false);
        result.addProperty(ROLLBACK_PERFORMED, false);
        result.addProperty(PERSISTENCE_STATE, UNCHANGED);
        result.addProperty(REMAINING_STATE, "Project unchanged by this request.");
        result.addProperty(SAFE_RETRY, "Resolve the refusal, then preview the complete batch again.");
        // failedOperation and retry are added at the final answer boundary (finishAnswer), with the mutation
        // evidence the write base may still add to this answer.
        return GsonProvider.toJson(result);
    }
}
