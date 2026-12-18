/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.launch;

import com.ditrix.edt.mcp.server.utils.LaunchApplications;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.ILaunchManager;

import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.utils.DebugServerTargetSupport;
import com.ditrix.edt.mcp.server.utils.ExternalInfobaseChangesPolicy;
import com.ditrix.edt.mcp.server.utils.LaunchConfigUtils;
import com.ditrix.edt.mcp.server.utils.LaunchOverrides;
import com.ditrix.edt.mcp.server.utils.clientwindow.WindowRequest;
import com.ditrix.edt.mcp.server.utils.StandaloneServerPortConflictPolicy;

/** Launch modes, update policy and restart options. */
final class LaunchRequest
{
    private LaunchRequest() { }

    /**
     * Extracts and validates the public launch mode. Omission preserves the old
     * launch behaviour by selecting {@code debug}.
     *
     * @param params tool arguments
     * @return {@code debug}, {@code run}, or {@code null} for an unknown value
     */
    static String extractLaunchMode(Map<String, String> params)
    {
        String mode = JsonUtils.extractStringArgument(params, LaunchTool.KEY_MODE);
        if (mode == null || mode.isEmpty())
        {
            return LaunchTool.MODE_DEBUG;
        }
        return LaunchTool.MODE_DEBUG.equals(mode) || LaunchTool.MODE_RUN.equals(mode) ? mode : null;
    }

    /** Maps the public mode token to Eclipse's launch-manager token. */
    static String eclipseLaunchMode(String mode)
    {
        return LaunchTool.MODE_RUN.equals(mode) ? ILaunchManager.RUN_MODE : ILaunchManager.DEBUG_MODE;
    }

    /**
     * Extracts the {@code restartIfRunning} flag with its documented default:
     * {@code false} — an already-running session short-circuits with
     * {@code alreadyRunning:true} rather than being terminated. Package-private
     * seam so the default is unit-assertable headlessly; the launch path that
     * consumes the flag needs a live workbench.
     */
    static boolean extractRestartIfRunning(Map<String, String> params)
    {
        return JsonUtils.extractBooleanArgument(params, "restartIfRunning", false); //$NON-NLS-1$
    }

    /**
     * Caller choices shared by both addressing modes, validated before either can stop a session. {@code terminated}
     * is this call's evidence: set once restartIfRunning has stopped a running session of the target.
     */
    record LaunchOptions(boolean updateBeforeLaunch, boolean restartIfRunning,
        ExternalInfobaseChangesPolicy policy, StandaloneServerPortConflictPolicy portPolicy,
        LaunchOverrides overrides, LaunchOverrides.Prepared prepared, String mode, WindowRequest windowRequest,
        int waitSeconds, AtomicBoolean terminated)
    {
    }

    /**
     * Whether the caller ASKED for a pre-launch update. The schema default is true, so reading
     * the defaulted value would refuse every plain standalone start; only an explicit value counts.
     */
    static boolean explicitUpdateRequest(Map<String, String> params)
    {
        return params != null && params.containsKey("updateBeforeLaunch") //$NON-NLS-1$
            && JsonUtils.extractBooleanArgument(params, "updateBeforeLaunch", false); //$NON-NLS-1$
    }

    /** Whether the caller explicitly supplied a non-blank external-change policy. */
    static boolean explicitPolicyRequest(Map<String, String> params)
    {
        String value = JsonUtils.extractStringArgument(params, "externalInfobaseChanges"); //$NON-NLS-1$
        return params != null && params.containsKey("externalInfobaseChanges") //$NON-NLS-1$
            && value != null && !value.trim().isEmpty();
    }

    /**
     * The port-conflict policy this launch may act on: the caller's choice when the launch targets a
     * STANDALONE-SERVER application, {@code null} (matcher unarmed) otherwise.
     *
     * <p>A file or client-server application cannot raise that modal, and an arm held for the whole
     * of such a launch would claim a dialog belonging to a concurrent — or manual — server start.
     *
     * <p>The test uses the DELEGATE-resolved id ({@code ATTR_APPLICATION_ID}, else the project's
     * default application), NOT the synthetic {@code launch:<name>} form: a runtime-client
     * configuration with no application binding is exactly the shape that reaches a standalone
     * server through the project default, and gating on the synthetic id would leave the matcher
     * unarmed in the very case it exists for.
     *
     * @param config the configuration being launched (may be {@code null})
     * @param requested the policy the caller passed (may be {@code null})
     * @return the policy to arm with, or {@code null} to leave the matcher unarmed
     */
    static StandaloneServerPortConflictPolicy standaloneServerPortPolicy(
        ILaunchConfiguration config, StandaloneServerPortConflictPolicy requested)
    {
        if (requested == null || config == null)
        {
            return null;
        }
        try
        {
            String projectName = config.getAttribute(LaunchConfigUtils.ATTR_PROJECT_NAME, ""); //$NON-NLS-1$
            String delegateAppId =
                LaunchApplications.resolveDelegateApplicationId(config, projectName);
            return DebugServerTargetSupport.isServerApplicationId(delegateAppId)
                ? requested : null;
        }
        catch (CoreException e) // NOSONAR an unreadable config must not arm the writing answer
        {
            return null;
        }
    }
}
