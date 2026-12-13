/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.base;

import java.util.Map;

import com.ditrix.edt.mcp.server.utils.BoundedJob;
import com.ditrix.edt.mcp.server.utils.ConsentOperationBudget;
import com.ditrix.edt.mcp.server.utils.WriteScope;

/** Drives the real protected hooks without exposing test-only bridges on production tools. */
public final class MetadataWriteTestAccess
{
    private MetadataWriteTestAccess() {}

    public static String operationOutcomeError(AbstractMetadataWriteTool tool, Map<String, String> params,
        long timeoutMs, BoundedJob.Outcome outcome, WriteScope scope, BoundedJob.CallEvidence call,
        ConsentOperationBudget budget)
    {
        return tool.boundedOutcomeError(params, timeoutMs, outcome, scope, call, budget);
    }

    public static String refreshAfterExportAwait(AbstractMetadataWriteTool tool, Map<String, String> params,
        String result, boolean drainEstablished)
    {
        return tool.refreshAfterExportAwait(params, result, drainEstablished);
    }

    public static long uiThreadBoundMs(AbstractMetadataWriteTool tool, Map<String, String> params)
    {
        return tool.uiThreadBoundMs(params);
    }

    public static ConsentOperationBudget consentOperationBudget(AbstractMetadataWriteTool tool,
        Map<String, String> params)
    {
        return tool.consentOperationBudget(params);
    }

    public static String validateRequest(AbstractMetadataWriteTool tool, Map<String, String> params)
    {
        return tool.validateRequest(params);
    }
}
