/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import java.util.Map;

import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.metadata.write.DeleteMetadataDeadline;
import com.ditrix.edt.mcp.server.tools.metadata.write.DeleteMetadataPolicy;
import com.ditrix.edt.mcp.server.tools.metadata.write.DeleteMetadataService;
import com.ditrix.edt.mcp.server.tools.metadata.write.DeleteProblems;
import com.ditrix.edt.mcp.server.utils.WriteScope;
import com.ditrix.edt.mcp.server.utils.BoundedJob;
import com.ditrix.edt.mcp.server.utils.MetadataDeleteBatch;
import com.ditrix.edt.mcp.server.utils.MetadataCascadeBudget;
import com.ditrix.edt.mcp.server.utils.WriteReadinessWait;
import com.ditrix.edt.mcp.server.utils.VendorSupportGuard;
import com.ditrix.edt.mcp.server.utils.WrittenObjectMarkers;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Deletes a metadata node (a top-level object or a subordinate member) addressed by a 1C full-name
 * FQN. A TOP-LEVEL object, and an mdclass MEMBER of one, goes through EDT's md-refactoring
 * service, which cascades the cleanup of every reference it CAN clean (forms, other
 * metadata); one it cannot blocks the delete instead. A member living inside another object's own
 * content (an owned form object, a form member, an XDTO package member) is removed from that
 * container directly, with no CROSS-object cascade - only the owner's own pointers (a default-form
 * setting naming the deleted form) are cleaned.
 * Two-phase: a bare call previews the affected references; {@code confirm=true}
 * performs the delete. Replaces the former {@code delete_metadata_object}.
 */
public class DeleteMetadataTool extends DeleteMetadataService
{
    public static final String NAME = DeleteMetadataService.TOOL_NAME;

    /** Output key: the background job's id. */
    static final String KEY_JOB_ID = "jobId"; //$NON-NLS-1$

    /** Output key: the background job's status on the pending branch. */
    static final String KEY_STATUS = "status"; //$NON-NLS-1$

    /** Output key of an unfinished confirmed delete: whether it committed to the model. */
    static final String KEY_DELETE_COMMITTED = "deleteCommitted"; //$NON-NLS-1$

    /** Output key of an unfinished confirmed delete: whether cancel_job still stops it. */
    static final String KEY_CANCELLABLE = "cancellable"; //$NON-NLS-1$

    public DeleteMetadataTool()
    {
        super();
    }

    DeleteMetadataTool(ConsentRequester consentRequester)
    {
        super(consentRequester);
    }

    DeleteMetadataTool(ConsentRequester consentRequester, CascadeSettler cascadeSettler)
    {
        super(consentRequester, cascadeSettler);
    }

    DeleteMetadataTool(ConsentRequester consentRequester, CascadeSettler cascadeSettler,
        ExportSubmitter exportSubmitter)
    {
        super(consentRequester, cascadeSettler, exportSubmitter);
    }

    DeleteMetadataTool(ConsentRequester consentRequester, CascadeSettler cascadeSettler,
        ExportSubmitter exportSubmitter, CascadeParticipants cascadeParticipants)
    {
        super(consentRequester, cascadeSettler, exportSubmitter, cascadeParticipants);
    }

    DeleteMetadataTool(ConsentRequester consentRequester, CascadeSettler cascadeSettler,
        ExportSubmitter exportSubmitter, CascadeParticipants cascadeParticipants,
        RegistrationVerifier registrationVerifier)
    {
        super(consentRequester, cascadeSettler, exportSubmitter, cascadeParticipants, registrationVerifier);
    }

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Delete a metadata object or member (FQN-addressed). DESTRUCTIVE and CASCADING: on the " //$NON-NLS-1$
            + "md-refactoring path EDT cleans the REFERENCES to the deleted object across forms " //$NON-NLS-1$
            + "and metadata - the referring objects themselves are NOT deleted. Two-phase: call once " //$NON-NLS-1$
            + "WITHOUT confirm to preview what will be removed, then again with confirm=true to apply. A " //$NON-NLS-1$
            + "reference EDT cannot auto-clean leaves the delete BLOCKED and lists the referring " //$NON-NLS-1$
            + "objects; an EDT platform prohibition is listed separately and also blocks. force=true " //$NON-NLS-1$
            + "overrides either block and leaves only genuine incoming references dangling, but never " //$NON-NLS-1$
            + "vendor support: a delete touching an object whose support rule forbids changes is " //$NON-NLS-1$
            + "refused. EXCEPTION - an owned FORM object, a FORM " //$NON-NLS-1$
            + "member or an XDTO package member is removed straight from its container: nothing else " //$NON-NLS-1$
            + "blocks it (force is ignored) and no cross-object cascade runs, so references from elsewhere (a " //$NON-NLS-1$
            + "button's command, an XDTO type) are left broken - re-check with " //$NON-NLS-1$
            + "get_metadata_details (find_references takes TOP-level FQNs only, not these members). " //$NON-NLS-1$
            + "Pass exactly one of fqn or operations: operations deletes members of one form atomically; " //$NON-NLS-1$
            + "preview the complete batch before confirming. confirm=true (or waitForReadySeconds) returns a jobId " //$NON-NLS-1$
            + "when not finished within waitSeconds: poll get_job_status; never repeat the delete while it runs. " //$NON-NLS-1$
            + "Parameters and examples: " //$NON-NLS-1$
            + "get_tool_guide('delete_metadata')."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        String schema = JsonSchemaBuilder.object()
            .stringProperty(McpKeys.PROJECT_NAME,
                "EDT project name (required).", true) //$NON-NLS-1$
            .stringProperty("fqn", //$NON-NLS-1$
                "Full-name FQN of the node to delete (pass exactly one of fqn or operations), e.g. 'Catalog.Products' or " //$NON-NLS-1$
                + "'Document.SalesOrder.Attribute.Amount' (type / kind tokens may be English or " //$NON-NLS-1$
                + "Russian; the Name parts are the programmatic Name, not the synonym).") //$NON-NLS-1$
            .objectArrayProperty(MetadataDeleteBatch.OPERATIONS,
                "Atomic batch of {action:'delete', fqn:'...'} operations on ONE form's items, commands, "
                + "parameters or handlers. Call without confirm to preview, then confirm=true. "
                + "Attributes/columns, force=true and timeout are unsupported; unknown fields are refused.")
            .booleanProperty(MetadataDeleteBatch.ATOMIC, "Batch only: must be true (default). Model all-or-nothing; disk export is separate.")
            .booleanProperty("confirm", //$NON-NLS-1$
                "true = execute the deletion; default false = preview only.") //$NON-NLS-1$
            .stringProperty("expectedHash", //$NON-NLS-1$
                "Optional form-attribute/column scope guard: pass the preview's contentHash on confirm=true; " //$NON-NLS-1$
                + "a changed scope refuses without writing. Omit to use the current scope. Ignored for other targets.") //$NON-NLS-1$
            .booleanProperty("force", //$NON-NLS-1$
                "true = delete despite incoming references the refactoring cannot auto-clean or " //$NON-NLS-1$
                + "platform prohibitions (only the incoming references are left dangling); never " //$NON-NLS-1$
                + "overrides a vendor-support lock. Default " //$NON-NLS-1$
                + "false = on confirm=true either condition BLOCKS deletion and is listed under its " //$NON-NLS-1$
                + "own output fields (independent of 'confirm', which is the preview gate).") //$NON-NLS-1$
            .integerProperty(KEY_WAIT_FOR_READY,
                "Optional: wait up to this many seconds (0.." + MetadataCascadeBudget.MAX_READY_WAIT_SECONDS //$NON-NLS-1$
                + ") for the project to stop restarting/building before the delete, instead of refusing at once. " //$NON-NLS-1$
                + "Positive runs the call as a background job (see waitSeconds); still not ready then: refused, " //$NON-NLS-1$
                + "nothing changed. Default 0 = no wait.") //$NON-NLS-1$
            .integerProperty(KEY_WAIT_SECONDS,
                "Only with confirm=true or waitForReadySeconds > 0: how long this call waits for the job (0.." //$NON-NLS-1$
                + WriteReadinessWait.MAX_WAIT_SECONDS + ", default " + WriteReadinessWait.DEFAULT_WAIT_SECONDS //$NON-NLS-1$
                + "). Finished in time: the final answer; otherwise jobId to poll with get_job_status.", 0, WriteReadinessWait.MAX_WAIT_SECONDS) //$NON-NLS-1$
            .integerProperty(KEY_TIMEOUT,
                "How long to wait for the UI-thread delete work, in seconds (default " //$NON-NLS-1$
                + DEFAULT_DELETE_TIMEOUT_SECONDS + ", clamped to " + MIN_DELETE_TIMEOUT_SECONDS //$NON-NLS-1$
                + ".." + MAX_DELETE_TIMEOUT_SECONDS + "). On expiry the call fails, but EDT may " //$NON-NLS-1$ //$NON-NLS-2$
                + "still finish a confirm=true delete, so verify the model before retrying. Does " //$NON-NLS-1$
                + "not cover the pre-flight cascade settle (a separate 60s bound) or consent " //$NON-NLS-1$
                + "(up to 55s for the prompt, plus its probe).") //$NON-NLS-1$
            .build();
        JsonObject object = JsonParser.parseString(schema).getAsJsonObject();
        JsonObject operations = object.getAsJsonObject("properties").getAsJsonObject(MetadataDeleteBatch.OPERATIONS);
        operations.addProperty("minItems", 1);
        operations.addProperty("maxItems", MetadataDeleteBatch.MAX_OPERATIONS);
        JsonObject item = JsonParser.parseString(JsonSchemaBuilder.object()
            .enumProperty("action", "Operation to perform", true, "delete")
            .stringProperty("fqn", "Form member address", true).build()).getAsJsonObject();
        item.addProperty("additionalProperties", false);
        operations.add("items", item);
        return GsonProvider.toJson(object);
    }

    @Override
    protected DeleteMetadataPolicy writePolicy()
    {
        return DeleteMetadataPolicy.INSTANCE;
    }

    @Override
    protected boolean reportsWrittenObjectMarkers(Map<String, String> params)
    {
        return params.containsKey(MetadataDeleteBatch.OPERATIONS);
    }

    /** A confirmed delete always runs as a job (#1080), so its call answers within waitSeconds; a preview inline. */
    @Override
    protected boolean jobModeRequested(Map<String, String> params)
    {
        return super.jobModeRequested(params) || writePolicy().jobByDefault(params);
    }

    /** The pending answer of a confirmed delete: whether it can still be cancelled and whether it committed. */
    @Override
    protected String jobPendingAnswer(Map<String, String> params, String jobId, String status, WriteJobStage stage)
    {
        if (!writePolicy().mutatingCall(params))
        {
            return null;
        }
        String state = switch (stage)
        {
            case NOT_HANDED_OFF -> "accepted, nothing is deleted yet; cancel_job stops it before the delete starts."; //$NON-NLS-1$
            case HANDED_OFF -> "the delete has started (consent where EDT asks for it, then EDT's delete) and can " //$NON-NLS-1$
                + "no longer be cancelled; no commit is recorded yet, and it may still commit or be refused."; //$NON-NLS-1$
            case COMMITTED -> "the delete committed to the model; the job is finishing the disk export and checks."; //$NON-NLS-1$
            case NOT_COMMITTED -> "the delete ended without a recorded commit; the job is finishing its answer."; //$NON-NLS-1$
        };
        return ToolResult.success().put(KEY_JOB_ID, jobId).put(KEY_STATUS, status)
            .put(KEY_DELETE_COMMITTED, stage == WriteJobStage.COMMITTED)
            .put(KEY_CANCELLABLE, stage == WriteJobStage.NOT_HANDED_OFF)
            .put(McpKeys.MESSAGE, NAME + " is running as job " + jobId + ": " + state //$NON-NLS-1$ //$NON-NLS-2$
                + " Poll get_job_status with this jobId for the final answer; do not repeat the delete while it runs.") //$NON-NLS-1$
            .toJson();
    }

    /** The progress get_job_status shows while a confirmed delete runs. */
    @Override
    protected String jobStageNote(WriteJobStage stage)
    {
        return switch (stage)
        {
            case HANDED_OFF -> "The delete started and can no longer be cancelled; no commit is recorded yet."; //$NON-NLS-1$
            case COMMITTED -> "The delete committed to the model; finishing the disk export and checks."; //$NON-NLS-1$
            case NOT_COMMITTED -> "The delete ended without a recorded commit; finishing the answer."; //$NON-NLS-1$
            case NOT_HANDED_OFF -> null;
        };
    }

    /** The readiness deadline plus every phase a synchronous delete with this bound may take (#582). */
    @Override
    protected long jobBudgetMs(Map<String, String> params)
    {
        return MetadataCascadeBudget.jobBudgetMs(DeleteMetadataPolicy.readyWaitSeconds(params),
            (int)(DeleteMetadataDeadline.resolveDeleteTimeoutMs(params) / 1000L));
    }

    /** A preview cannot mutate, even when its non-preemptible UI work remains in flight. */
    @Override
    protected boolean uiThreadBoundOutcomeMayHaveMutated(Map<String, String> params,
        BoundedJob.Outcome outcome)
    {
        boolean confirm = writePolicy().mutatingCall(params);
        return confirm && super.uiThreadBoundOutcomeMayHaveMutated(params, outcome);
    }

    @Override
    protected String uiThreadBoundError(Map<String, String> params, long timeoutMs,
        BoundedJob.Outcome outcome)
    {
        boolean confirm = writePolicy().mutatingCall(params);
        if (params.containsKey(MetadataDeleteBatch.OPERATIONS))
        {
            return DeleteMetadataDeadline.batchBoundedOutcomeError(confirm, timeoutMs, outcome);
        }
        String fqn = JsonUtils.extractStringArgument(params, "fqn"); //$NON-NLS-1$
        return DeleteMetadataDeadline.boundedOutcomeError(fqn, confirm, timeoutMs, outcome);
    }

    /**
     * Every answer of an {@code operations} batch passes here last (#582): the failure facts
     * {@code failedOperation} and {@code retry} are computed once, from the final answer's mutation evidence.
     */
    @Override
    protected String finishAnswer(Map<String, String> params, String answer)
    {
        return params.containsKey(MetadataDeleteBatch.OPERATIONS) ? MetadataDeleteBatch.finishFailure(answer) : answer;
    }

    @Override
    public String getOutputSchema()
    {
        return WrittenObjectMarkers.declareOutput(JsonSchemaBuilder.object()
            .booleanProperty("success", "Whether the request succeeded", true) //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty(KEY_JOB_ID, "Background job of a confirm=true or waitForReadySeconds call; poll " //$NON-NLS-1$
                + "get_job_status") //$NON-NLS-1$
            .stringProperty(KEY_STATUS, "Job status when the call returned before the job ended ('running')") //$NON-NLS-1$
            .booleanProperty(KEY_DELETE_COMMITTED, "Unfinished confirm=true job: true once the delete committed to " //$NON-NLS-1$
                + "the model; false while no commit is recorded (it may still commit, see message)") //$NON-NLS-1$
            .booleanProperty(KEY_CANCELLABLE, "Unfinished confirm=true job: whether cancel_job still stops it " //$NON-NLS-1$
                + "before the delete starts") //$NON-NLS-1$
            .stringProperty("blockingJobId", "A refused waitForReadySeconds call: the other job that holds the " //$NON-NLS-1$ //$NON-NLS-2$
                + "project (not this call's job; repeat this call after it ends)") //$NON-NLS-1$
            .stringProperty(McpKeys.ACTION, "Either 'preview', 'executed' or 'blocked'") //$NON-NLS-1$
            .stringProperty("fqn", "FQN of the node targeted for deletion") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("contentHash", "Form-attribute/column preview token; pass as expectedHash on confirm") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty(KEY_REFACTORING_TITLE, "Title of the delete refactoring (preview)") //$NON-NLS-1$
            .objectArrayProperty(KEY_ITEMS, "Metadata items the deletion would remove (preview)") //$NON-NLS-1$
            .booleanProperty(KEY_BLOCKING, "Whether blockingReferences or platformProhibitions BLOCK " //$NON-NLS-1$
                + "the delete; a confirm=true delete is refused unless force=true, and always when a " //$NON-NLS-1$
                + "prohibition is a vendor-support lock") //$NON-NLS-1$
            .objectArrayProperty("blockingReferences", "Genuine incoming references the refactoring " //$NON-NLS-1$ //$NON-NLS-2$
                + "cannot auto-clean - EDT CleanReferenceProblem entries and BSL callers (reference='BSL code', " //$NON-NLS-1$
                + "line): listed in the preview, the reason a delete is refused (action='blocked'), or left " //$NON-NLS-1$
                + "dangling when force=true (action='executed')") //$NON-NLS-1$
            .integerProperty("blockingReferencesCount", "Count of blocking references") //$NON-NLS-1$ //$NON-NLS-2$
            .booleanProperty(DeleteProblems.KEY_BSL_SCAN_COMPLETE, "Present and false when the scan for BSL " //$NON-NLS-1$
                + "callers did not complete or EDT skips its checks, so a caller may be missing from blockingReferences") //$NON-NLS-1$
            .objectArrayProperty("affectedReferences", "Deprecated alias of blockingReferences (the " //$NON-NLS-1$ //$NON-NLS-2$
                + "same list), kept for one release for wire compatibility") //$NON-NLS-1$
            .integerProperty("affectedReferencesCount", "Deprecated alias of blockingReferencesCount " //$NON-NLS-1$ //$NON-NLS-2$
                + "(the same count), kept for one release for wire compatibility") //$NON-NLS-1$
            .objectArrayProperty(KEY_PLATFORM_PROHIBITIONS, "EDT refactoring problems other than " //$NON-NLS-1$
                + "CleanReferenceProblem: platform prohibitions, not incoming references; an entry " //$NON-NLS-1$
                + "with supportLock=true is a vendor-support lock, which force does not override") //$NON-NLS-1$
            .integerProperty(KEY_PLATFORM_PROHIBITIONS_COUNT, "Count of platform prohibitions") //$NON-NLS-1$
            .booleanProperty("forced", "Whether the delete was forced past a reference or platform block") //$NON-NLS-1$ //$NON-NLS-2$
            .booleanProperty(KEY_PERSISTED, "Present and false only for a partial result: the model deletion " //$NON-NLS-1$
                + "completed, but a forced delete's registering .mdo is still stale or unverified after the " //$NON-NLS-1$
                + "export wait, a form member's export could not be queued, or a detached form-attribute " //$NON-NLS-1$
                + "file is still on disk or unverified after it") //$NON-NLS-1$
            .stringProperty(KEY_REGISTERING_FILE, "Project-relative .mdo path that still registers the " //$NON-NLS-1$
                + "deleted node or could not be verified (partial forced-delete result only)") //$NON-NLS-1$
            .stringProperty(KEY_REGISTERING_CONTAINER, "FQN of the object serialized in registeringFile " //$NON-NLS-1$
                + "(partial forced-delete result only)") //$NON-NLS-1$
            .stringProperty(McpKeys.MESSAGE, "Human-readable description of the result") //$NON-NLS-1$
            .stringArrayProperty(WriteScope.RESULT_MEMBER, WriteScope.OUTPUT_SCHEMA_DESCRIPTION)
            .booleanProperty("atomic", "Batch model transaction is all-or-nothing; disk export is separate")
            .integerArrayProperty("applied", "Zero-based committed operation indexes; empty for a preview/refusal/rollback")
            .integerArrayProperty("possibleApplied", "Indexes with an unknown outcome; inspect before retrying")
            .objectArrayProperty("errors", "All independent preflight errors with operationIndex, reason and error")
            .integerProperty("failedOperationIndex", "First failed operation, zero-based")
            .objectProperty("failedOperation", "Batch failure: {index (zero-based, -1 = not one operation), "
                + "action, fqn, reason, message}")
            .objectProperty("retry", "Batch failure: {safe, instruction}; safe only when nothing may be applied")
            .booleanProperty("committed", "Whether the complete batch committed to the model")
            .booleanProperty("rollbackPerformed", "Whether a failing task rolled back the batch")
            .stringProperty("rollbackState", "unknown for an opaque transaction failure; notPerformed for a known commit")
            .booleanProperty("exportSubmitted", "Whether the form export was queued; not proof of correct bytes")
            .stringProperty("persistenceState", "Batch export state, separate from model commit")
            .stringProperty("remainingState", "What the batch left in the project")
            .stringProperty("safeRetry", "Instructions for a safe retry"))
            .build();
    }

    /** Vendor support is checked when the context is resolved (issue #642). */
    @Override
    protected VendorSupportGuard.Intent writeIntent()
    {
        return VendorSupportGuard.Intent.DELETE;
    }

    // Re-declared in this package so the tool's same-package tests can call the protected entry point.
    @Override
    protected String executeOnUiThread(Map<String, String> params) // NOSONAR re-declared so same-package tests can call it
    {
        return super.executeOnUiThread(params);
    }
}
