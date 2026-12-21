/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.exportxml;

import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.core.runtime.IProgressMonitor;

import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;

/** Per-job outcome evidence across the worker and the bounded wait. */
final class ExportState
{
    private boolean entered;
    private boolean revoked;
    private String settledResult;
    final AtomicReference<Throwable> failure = new AtomicReference<>();
    volatile String operationError;
    volatile boolean interrupted;
    volatile boolean filesystemPrepared;

    synchronized boolean tryEnter(IProgressMonitor monitor)
    {
        if (revoked || monitor.isCanceled())
        {
            return false;
        }
        entered = true;
        return true;
    }

    synchronized boolean isEntered()
    {
        return entered;
    }

    synchronized boolean allowPublication(IProgressMonitor monitor)
    {
        return !revoked && !monitor.isCanceled();
    }

    synchronized void revoke(IProgressMonitor monitor)
    {
        revoked = true;
        monitor.setCanceled(true);
    }

    synchronized void observeSettled(String result)
    {
        if (!revoked)
        {
            settledResult = result;
        }
    }

    synchronized void retirementFinished(String completed, Path retired, boolean cleaned)
    {
        if (!revoked && settledResult != null)
        {
            settledResult = cleaned ? completed : completed + "\n\n> " + String.format(Locale.ROOT, //$NON-NLS-1$
                McpConstants.EXPORT_RETIRED_CLEANUP_WARNING, retired);
        }
    }

    synchronized String finish(Throwable cause)
    {
        revoked = true;
        Throwable observed = cause == null ? failure.get() : cause;
        if (!entered)
        {
            ToolResult result = ToolResult.error(XmlExport.noRun(observed == null
                ? "the owner deadline or admission ended before export" //$NON-NLS-1$
                : PlatformFailures.describe(observed)));
            if (filesystemPrepared)
            {
                result.put("filesystemPrepared", true); //$NON-NLS-1$
            }
            return result.toJson();
        }
        if (settledResult != null)
        {
            return settledResult;
        }
        String detail = observed == null ? "" : ": " + PlatformFailures.describe(observed); //$NON-NLS-1$ //$NON-NLS-2$
        ToolResult result = ToolResult.errorWithUnknownMutationOutcome(
            String.format(Locale.ROOT, McpConstants.EXPORT_COMPLETION_UNOBSERVABLE, detail));
        if (operationError != null)
        {
            result.put("operationError", GsonProvider.fromJson(operationError, Map.class)); //$NON-NLS-1$
        }
        return result.toJson();
    }
}
