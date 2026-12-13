/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.launch;

import java.util.ArrayList;
import java.util.List;

import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.ExternalInfobaseChangesPolicy;
import com.ditrix.edt.mcp.server.utils.LaunchConfigUtils;
import com.ditrix.edt.mcp.server.utils.LaunchOverrides;

/** Standalone configuration and override compatibility checks. */
final class StandaloneLaunchPolicy
{
    private StandaloneLaunchPolicy() { }

    /** Whether the configuration type routes to the standalone-server service. */
    static boolean isStandaloneServerConfiguration(String typeId)
    {
        return LaunchConfigUtils.STANDALONE_SERVER_LAUNCH_CONFIG_TYPE_ID.equals(typeId);
    }

    /** Refuses parameters that require a runtime client before a standalone server is started. */
    static String standaloneOverridesRefusal(String configName, LaunchOverrides overrides)
    {
        if (overrides == null || overrides.isEmpty())
        {
            return null;
        }
        List<String> parameters = clientOverrideNames(overrides);
        String names = parameters.stream().map(name -> "'" + name + "'") //$NON-NLS-1$ //$NON-NLS-2$
            .collect(java.util.stream.Collectors.joining(", ")); //$NON-NLS-1$
        String subject = parameters.size() == 1 ? "Parameter " : "Parameters "; //$NON-NLS-1$ //$NON-NLS-2$
        String remove = parameters.size() == 1 ? "Remove it" : "Remove them"; //$NON-NLS-1$ //$NON-NLS-2$
        return ToolResult.error(subject + names + " cannot be used with standalone-server " //$NON-NLS-1$
            + "launch configuration '" + configName + "' because a standalone server starts " //$NON-NLS-1$ //$NON-NLS-2$
            + "no client. " + remove + " or use a runtime-client configuration.") //$NON-NLS-1$ //$NON-NLS-2$
            .toJson();
    }

    private static List<String> clientOverrideNames(LaunchOverrides overrides)
    {
        List<String> parameters = new ArrayList<>();
        if (!LaunchOverrides.blank(overrides.startupOption()))
        {
            parameters.add(LaunchTool.KEY_STARTUP_OPTION);
        }
        if (!LaunchOverrides.blank(overrides.externalObjectProjectName()))
        {
            parameters.add(LaunchTool.KEY_EXTERNAL_OBJECT_PROJECT_NAME);
        }
        if (!LaunchOverrides.blank(overrides.externalObjectName()))
        {
            parameters.add(LaunchTool.KEY_EXTERNAL_OBJECT_NAME);
        }
        if (!LaunchOverrides.blank(overrides.automatedTestingMode()))
        {
            parameters.add(LaunchTool.KEY_AUTOMATED_TESTING_MODE);
        }
        if (overrides.automatedTestingPort() != null)
        {
            parameters.add(LaunchTool.KEY_AUTOMATED_TESTING_PORT);
        }
        return parameters;
    }

    /** Refuses update options that the direct standalone-server start cannot honour. */
    static String standaloneUpdateRefusal(String configName, boolean updateRequested,
        boolean policyRequested, ExternalInfobaseChangesPolicy policy)
    {
        if (!updateRequested && !policyRequested)
        {
            return null;
        }
        if (updateRequested && policyRequested)
        {
            return ToolResult.error("Parameters 'updateBeforeLaunch' and " //$NON-NLS-1$
                + "'externalInfobaseChanges' cannot be honoured for standalone-server launch " //$NON-NLS-1$
                + "configuration '" + configName + "'. This direct route only starts the server " //$NON-NLS-1$ //$NON-NLS-2$
                + "and performs no database update. Run update_database with " //$NON-NLS-1$
                + "externalInfobaseChanges='" + policy.wireValue() //$NON-NLS-1$
                + "' first, then call launch with updateBeforeLaunch=false and omit " //$NON-NLS-1$
                + "externalInfobaseChanges.").toJson(); //$NON-NLS-1$
        }
        if (updateRequested)
        {
            return ToolResult.error("Parameter 'updateBeforeLaunch' cannot be true for " //$NON-NLS-1$
                + "standalone-server launch configuration '" + configName + "'. This direct " //$NON-NLS-1$ //$NON-NLS-2$
                + "route only starts the server and performs no database update. Run " //$NON-NLS-1$
                + "update_database first, then call launch with updateBeforeLaunch=false.") //$NON-NLS-1$
                .toJson();
        }
        return ToolResult.error("Parameter 'externalInfobaseChanges'='" + policy.wireValue() //$NON-NLS-1$
            + "' cannot be honoured for standalone-server launch configuration '" + configName //$NON-NLS-1$
            + "' because this direct route performs no database update. Run update_database " //$NON-NLS-1$
            + "with externalInfobaseChanges='" + policy.wireValue() //$NON-NLS-1$
            + "' first, then call launch with updateBeforeLaunch=false and omit " //$NON-NLS-1$
            + "externalInfobaseChanges.").toJson(); //$NON-NLS-1$
    }
}
