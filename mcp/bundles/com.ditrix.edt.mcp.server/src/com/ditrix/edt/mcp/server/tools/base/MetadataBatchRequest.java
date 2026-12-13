// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.base;

import java.util.Locale;
import java.util.Map;

import com.ditrix.edt.mcp.server.protocol.JsonNumbers;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.base.MetadataBatchRunner.Env;
import com.ditrix.edt.mcp.server.utils.BackgroundJobPolling;
import com.ditrix.edt.mcp.server.utils.WriteReadinessWait;

/** Checks request arguments and the content hash before admitting a job. */
final class MetadataBatchRequest
{
    private MetadataBatchRequest()
    {
    }

    static String validateAndSubmit(Env env, Map<String, String> params)
    {
        String projectName = params.get(McpKeys.PROJECT_NAME);
        if (projectName == null || projectName.isBlank())
        {
            return ToolResult.error("projectName is required. " + McpConstants.NOTHING_RAN).toJson(); //$NON-NLS-1$
        }
        Integer ready = readySeconds(params);
        if (ready == null)
        {
            return ToolResult.error(WriteReadinessWait.invalidMessage(params, MetadataBatchRunner.MAX_READY_SECONDS) + " " + McpConstants.NOTHING_RAN).toJson(); //$NON-NLS-1$
        }
        Integer waitSeconds = BackgroundJobPolling.readWaitSeconds(params, WriteReadinessWait.KEY_WAIT_SECONDS,
            WriteReadinessWait.DEFAULT_WAIT_SECONDS, WriteReadinessWait.MAX_WAIT_SECONDS);
        if (waitSeconds == null)
        {
            return ToolResult.error(WriteReadinessWait.KEY_WAIT_SECONDS + " must be an integer from 0 to " //$NON-NLS-1$
                + WriteReadinessWait.MAX_WAIT_SECONDS + ". " + McpConstants.NOTHING_RAN).toJson(); //$NON-NLS-1$
        }
        String confirm = params.get(MetadataBatchRunner.KEY_CONFIRM);
        if (!validConfirm(confirm))
        {
            return ToolResult.error("confirm must be true or false, but was '" + confirm + "'. " + McpConstants.NOTHING_RAN).toJson(); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return checkBatch(env, params, projectName, confirm, ready, waitSeconds);
    }

    private static boolean validConfirm(String confirm)
    {
        return confirm == null || "true".equalsIgnoreCase(confirm) || "false".equalsIgnoreCase(confirm); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static String checkBatch(Env env, Map<String, String> params, String projectName, String confirm,
        Integer ready, Integer waitSeconds)
    {
        MetadataChangeBatch batch = MetadataChangeBatch.parse(projectName, params.get(MetadataBatchRunner.KEY_OPERATIONS), env.tools(),
            env.enabled());
        if (!batch.errors().isEmpty())
        {
            return MetadataBatchAnswers.invalidBatch(batch, batch.errors());
        }
        Boolean confirmed = confirm == null ? null : Boolean.valueOf(confirm.toLowerCase(Locale.ROOT));
        boolean preview = Boolean.FALSE.equals(confirmed) || confirmed == null && batch.hasDelete();
        String hash = batch.contentHash();
        String expected = params.get(MetadataBatchRunner.KEY_EXPECTED_HASH);
        if (!preview && mismatchedHash(batch, expected, hash))
        {
            return MetadataBatchAnswers.hashMismatch(batch, expected, hash);
        }
        return MetadataBatchJob.submit(env, params, batch, preview, hash, ready.intValue(), waitSeconds.intValue());
    }

    private static boolean mismatchedHash(MetadataChangeBatch batch, String expected, String hash)
    {
        // A batch whose delete steps reach into forms has a hash that also binds each such preview's scope: it is
        // known only once the job has read the model, so that comparison runs there (before anything is written).
        return batch.hasDelete() && expected == null
            || expected != null && !MetadataBatchForms.hasScopedDelete(batch) && !expected.equals(hash);
    }

    private static Integer readySeconds(Map<String, String> params)
    {
        try
        {
            return Integer.valueOf(JsonNumbers.extractStrictInt(params, WriteReadinessWait.KEY, MetadataBatchRunner.DEFAULT_READY_SECONDS, 0,
                MetadataBatchRunner.MAX_READY_SECONDS));
        }
        catch (IllegalArgumentException e)
        {
            return null;
        }
    }
}
