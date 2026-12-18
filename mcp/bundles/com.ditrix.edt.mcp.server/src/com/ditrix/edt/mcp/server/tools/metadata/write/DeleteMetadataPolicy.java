/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import static com.ditrix.edt.mcp.server.tools.metadata.write.DeleteMetadataService.KEY_WAIT_FOR_READY;
import static com.ditrix.edt.mcp.server.tools.metadata.write.DeleteMetadataService.KEY_WAIT_SECONDS;

import java.util.Map;

import com.ditrix.edt.mcp.server.host.HostKind;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.base.MetadataWritePolicy;
import com.ditrix.edt.mcp.server.utils.ConsentOperationBudget;
import com.ditrix.edt.mcp.server.utils.MetadataCascadeBudget;
import com.ditrix.edt.mcp.server.utils.MetadataDeleteBatch;
import com.ditrix.edt.mcp.server.utils.WriteReadinessWait;

/** Validates the delete shape and determines which gates and time limits apply to each phase. */
public final class DeleteMetadataPolicy implements MetadataWritePolicy
{
    public static final DeleteMetadataPolicy INSTANCE = new DeleteMetadataPolicy();

    private DeleteMetadataPolicy() {}

    /**
     * A non-forced delete answers "is anything still referencing this?" from the Xtext index, and a
     * predefined-item delete does so even when the strict cascade settle is skipped. That index is
     * built in the NORMAL bucket, which EDT's "important" segment set excludes - so the model gate
     * could admit a delete whose reference check then runs against an index that is still being
     * built and reports a clean bill of health. This tool keeps the strict gate.
     */
    @Override
    public boolean requiresFullDerivedData()
    {
        return true;
    }

    @Override
    public String validateRequest(Map<String, String> params)
    {
        if (params.containsKey(MetadataDeleteBatch.OPERATIONS))
        {
            MetadataDeleteBatch batch = MetadataDeleteBatch.parse(params);
            return batch.errors.isEmpty() ? null : batch.refusal();
        }
        String waitError = WriteReadinessWait.invalidMessage(params, MetadataCascadeBudget.MAX_READY_WAIT_SECONDS);
        if (waitError == null && params.containsKey(KEY_WAIT_SECONDS))
        {
            waitError = WriteReadinessWait.waitSecondsInvalidMessage(params, MetadataCascadeBudget.MAX_READY_WAIT_SECONDS,
                MetadataDeleteBatch.JOB_BY_DEFAULT_WHEN, mutatingCall(params));
        }
        if (waitError != null)
        {
            return ToolResult.error(waitError).toJson();
        }
        String fqn = JsonUtils.extractStringArgument(params, "fqn"); //$NON-NLS-1$
        if (fqn == null || fqn.isBlank())
        {
            return ToolResult.error("fqn or operations is required: pass exactly one of them (fqn for one node, " //$NON-NLS-1$
                + "operations for an atomic batch of one form's members). " //$NON-NLS-1$
                + "Use get_metadata_objects to find an object's FQN.").toJson(); //$NON-NLS-1$
        }
        return params.containsKey("atomic")
            ? ToolResult.error("atomic is only supported with operations. Omit atomic for a single fqn.").toJson() : null;
    }

    /** A confirmed delete runs as a background job even without a readiness wait (#1080); a preview stays inline. */
    public boolean jobByDefault(Map<String, String> params)
    {
        return mutatingCall(params);
    }

    @Override
    public long waitForReadyMs(Map<String, String> params)
    {
        return readyWaitSeconds(params) * 1000L;
    }

    /** A preview never writes: its job never commits and stays abandonable throughout. */
    @Override
    public boolean mutatingCall(Map<String, String> params)
    {
        return JsonUtils.extractBooleanArgument(params, "confirm", false); //$NON-NLS-1$
    }

    /** The delete's target for a job's accepted message: the fqn, or the batch size. */
    @Override
    public String jobTarget(Map<String, String> params)
    {
        String what = params.containsKey(MetadataDeleteBatch.OPERATIONS) ? "an operations batch" //$NON-NLS-1$
            : params.get("fqn"); //$NON-NLS-1$
        if (what == null)
        {
            return null;
        }
        return what + (mutatingCall(params) ? ", confirm" : ", preview"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** The validated {@code waitForReadySeconds}, {@code 0} when omitted (or invalid, which validation refused). */
    public static int readyWaitSeconds(Map<String, String> params)
    {
        if (JsonUtils.extractStringArgument(params, KEY_WAIT_FOR_READY) == null)
        {
            return 0;
        }
        Integer seconds = WriteReadinessWait.requestedSeconds(params, MetadataCascadeBudget.MAX_READY_WAIT_SECONDS);
        return seconds == null ? 0 : seconds.intValue();
    }

    @Override
    public long uiThreadBoundMs(Map<String, String> params)
    {
        return DeleteMetadataDeadline.resolveDeleteTimeoutMs(params);
    }

    @Override
    public ConsentOperationBudget consentOperationBudget(Map<String, String> params)
    {
        return mutatingCall(params)
                ? new ConsentOperationBudget(uiThreadBoundMs(params), HostKind.current()) : null;
    }
}
