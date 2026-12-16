/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.launch;

import org.eclipse.core.resources.IProject;

import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.MutationMarkers;
import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.StandaloneServerStateRecovery;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Standalone server success and failure responses. */
final class StandaloneStartResult
{
    private static final String FAILED_TO_START_STANDALONE_SERVER = "Failed to start standalone server '"; //$NON-NLS-1$

    private StandaloneStartResult() { }

    @FunctionalInterface
    interface RestorationAppender
    {
        String append(String original, IProject project, String launchConfigurationName);
    }

    /** Builds the completed standalone-server result with EDT's effective DEBUG mode. */
    static String standaloneStartSuccess(String configName, String typeId, String projectName,
        String applicationId, boolean portsReassigned)
    {
        ToolResult result = ToolResult.success()
            .put(LaunchTool.KEY_LAUNCH_CONFIGURATION, configName)
            .put(LaunchTool.KEY_CONFIGURATION_TYPE, typeId)
            .put(LaunchTool.KEY_ATTACH, false)
            .put(LaunchTool.KEY_MODE, LaunchTool.MODE_DEBUG)
            .put(LaunchTool.KEY_STATUS, "running") //$NON-NLS-1$
            .put(McpKeys.PROJECT, projectName)
            .put(McpKeys.APPLICATION_ID, applicationId);
        if (portsReassigned)
        {
            result.put(LaunchTool.KEY_STANDALONE_SERVER_PORTS_REASSIGNED, true);
        }
        return result.put(McpKeys.MESSAGE, "Standalone server '" + configName //$NON-NLS-1$
                + "' is running in DEBUG mode. EDT starts standalone servers in DEBUG mode " //$NON-NLS-1$
                + "regardless of the requested mode. No database update was performed." //$NON-NLS-1$
                + (portsReassigned
                    ? " NOTE: the standalone server's ports were busy, so EDT moved it to free " //$NON-NLS-1$
                        + "ports and rewrote its configuration " //$NON-NLS-1$
                        + "(standaloneServerPortConflict=reassign) — clients must use the new address." //$NON-NLS-1$
                    : "")) //$NON-NLS-1$
            .toJson();
    }

    /** Carries a persistent port reassignment on the failed direct-start path as well. */
    static String standaloneStartFailure(String failure, boolean portsReassigned)
    {
        return standaloneStartFailure(failure, portsReassigned, false);
    }

    /** Carries either the observed port rewrite or an inconclusive mutation outcome. */
    static String standaloneStartFailure(String failure, boolean portsReassigned,
        boolean portReassignmentOutcomeUnknown)
    {
        if (portReassignmentOutcomeUnknown)
        {
            return MutationMarkers.markErrorWithUnknownMutationOutcome(failure);
        }
        if (!portsReassigned)
        {
            return failure;
        }
        String marked = MutationMarkers.markErrorAfterMutation(failure);
        try
        {
            JsonObject result = JsonParser.parseString(marked).getAsJsonObject();
            result.addProperty(LaunchTool.KEY_STANDALONE_SERVER_PORTS_REASSIGNED, true);
            return GsonProvider.toJson(result);
        }
        catch (RuntimeException e)
        {
            // All callers supply ToolResult JSON. Preserve an unexpected legacy payload rather than
            // replacing its error text with a parser failure.
            return marked;
        }
    }

    /** Explains why a reassigning policy has an unknown mutation outcome after an in-flight start. */
    static String appendPossiblePortReassignmentNotice(String failure)
    {
        String separator = failure.endsWith(".") || failure.endsWith("!") || failure.endsWith("?") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            ? " " : ". "; //$NON-NLS-1$ //$NON-NLS-2$
        return failure + separator + "The standalone server's ports may have been rewritten while " //$NON-NLS-1$
            + "the start continued under standaloneServerPortConflict='reassign'; check the " //$NON-NLS-1$
            + "standalone-server configuration before connecting or retrying."; //$NON-NLS-1$
    }

    /** Builds a precondition error without suggesting an inapplicable thin-client fallback. */
    static String standalonePreconditionError(String configName, String reason)
    {
        return ToolResult.error(FAILED_TO_START_STANDALONE_SERVER + configName + "': " //$NON-NLS-1$
            + reason).toJson();
    }

    /** Builds an attempted-start error with the measured thin-client fallback. */
    static String standaloneAttemptError(String configName, String reason)
    {
        String separator = reason.endsWith(".") || reason.endsWith("!") || reason.endsWith("?") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            ? " " : ". "; //$NON-NLS-1$ //$NON-NLS-2$
        return ToolResult.error(FAILED_TO_START_STANDALONE_SERVER + configName + "': " //$NON-NLS-1$
            + reason + separator + LaunchTool.STANDALONE_THIN_CLIENT_FALLBACK).toJson();
    }

    /** Builds an inconclusive attempted-start error without recommending a duplicate start. */
    static String standaloneInconclusiveAttemptError(String configName, String reason)
    {
        String separator = reason.endsWith(".") || reason.endsWith("!") || reason.endsWith("?") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            ? " " : ". "; //$NON-NLS-1$ //$NON-NLS-2$
        return ToolResult.error(FAILED_TO_START_STANDALONE_SERVER + configName + "': " //$NON-NLS-1$
            + reason + separator
            + StandaloneServerStateRecovery.inconclusiveStartGuidance(configName)).toJson();
    }
}
