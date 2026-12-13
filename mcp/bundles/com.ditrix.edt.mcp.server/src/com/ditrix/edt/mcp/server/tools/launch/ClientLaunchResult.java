/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.launch;

import com.ditrix.edt.mcp.server.utils.LaunchPortConflictMessages;
import com.ditrix.edt.mcp.server.utils.LaunchSessionLookup;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.debug.core.ILaunchConfiguration;

import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.ExternalInfobaseChangesPolicy;
import com.ditrix.edt.mcp.server.utils.LaunchConfigUtils;
import com.ditrix.edt.mcp.server.utils.LaunchOverrides;
import com.ditrix.edt.mcp.server.utils.LaunchUpdateDialogAutoConfirmer;
import com.ditrix.edt.mcp.server.utils.StartingLaunches;

/** Client launch and existing-session responses. */
final class ClientLaunchResult
{
    private ClientLaunchResult() { }

    /** Builds the by-name response with testing settings from the dispatched configuration. */
    static String buildLaunchSuccess(ILaunchConfiguration config, String typeId, boolean isAttach, // NOSONAR one argument per independent caller-visible decision; a parameter object would only rename them
        String configProject, String effectiveAppId, LaunchOverrides overrides,
        LaunchOverrides.Prepared prepared, String mode)
    {
        ToolResult result = ToolResult.success()
            .put(LaunchTool.KEY_LAUNCH_CONFIGURATION, config.getName())
            .put(LaunchTool.KEY_CONFIGURATION_TYPE, typeId)
            .put(LaunchTool.KEY_ATTACH, isAttach)
            .put(LaunchTool.KEY_MODE, mode)
            .put(LaunchTool.KEY_STATUS, "launching") //$NON-NLS-1$
            .put(McpKeys.MESSAGE, startingMessage(mode, isAttach));
        if (configProject != null && !configProject.isEmpty())
        {
            result.put(McpKeys.PROJECT, configProject);
        }
        if (effectiveAppId != null)
        {
            result.put(McpKeys.APPLICATION_ID, effectiveAppId);
        }
        return echoOverrides(result, overrides, prepared, config).toJson();
    }

    /** Returns a mode-appropriate asynchronous-launch status message. */
    static String startingMessage(String mode, boolean isAttach)
    {
        if (isAttach)
        {
            return "Attach debug session is connecting — poll debug_status to confirm it is " //$NON-NLS-1$
                + "running, then wait_for_break to block until a breakpoint is hit."; //$NON-NLS-1$
        }
        String then = LaunchTool.MODE_RUN.equals(mode) ? "." : ", then use wait_for_break."; //$NON-NLS-1$ //$NON-NLS-2$
        return (LaunchTool.MODE_RUN.equals(mode) ? "Run" : "Debug") //$NON-NLS-1$ //$NON-NLS-2$
            + " session is starting asynchronously; this call does NOT wait for it. When the configuration " //$NON-NLS-1$
            + "changed, EDT first updates the infobase (minutes on a large configuration; debug_status " //$NON-NLS-1$
            + "state 'starting'), then starts the 1C client. Poll debug_status until the launch state is " //$NON-NLS-1$
            + "'running'" + then + " Do not terminate_launch or relaunch while it is starting: that interrupts " //$NON-NLS-1$ //$NON-NLS-2$
            + "the load and leaves an EDT error dialog."; //$NON-NLS-1$
    }

    /** Reports effective testing settings and applied startup overrides, without asserting readiness. */
    static ToolResult echoOverrides(ToolResult result, LaunchOverrides overrides,
        LaunchOverrides.Prepared prepared, ILaunchConfiguration config)
    {
        try
        {
            String testingMode = config.getAttribute(LaunchConfigUtils.ATTR_AUTOMATED_TESTING_MODE, ""); //$NON-NLS-1$
            if (LaunchConfigUtils.VALUE_AUTOMATED_TESTING_TEST_CLIENT.equals(testingMode)
                || LaunchConfigUtils.VALUE_AUTOMATED_TESTING_TEST_MANAGER.equals(testingMode))
            {
                result.put(LaunchTool.KEY_AUTOMATED_TESTING_MODE, testingMode);
                if (LaunchConfigUtils.VALUE_AUTOMATED_TESTING_TEST_CLIENT.equals(testingMode))
                {
                    result.put(LaunchTool.KEY_AUTOMATED_TESTING_PORT, overrides.effectiveAutomatedTestingPort(config));
                }
            }
        }
        catch (CoreException e) // Response enrichment must not fail an already-dispatched launch.
        {
            // Leave unreadable settings absent.
        }
        if (!LaunchOverrides.blank(overrides.startupOption()))
        {
            result.put(LaunchTool.KEY_STARTUP_OPTION, overrides.startupOption());
        }
        // The RESOLVED name, so the echo names what is running - a qualified request resolves to
        // a bare name, and that bare name is what was stamped onto the launch.
        String resolved = prepared.resolvedExternalObjectName();
        if (!LaunchOverrides.blank(resolved))
        {
            result.put(LaunchTool.KEY_EXTERNAL_OBJECT_PROJECT_NAME, overrides.externalObjectProjectName());
            result.put(LaunchTool.KEY_EXTERNAL_OBJECT_NAME, resolved);
        }
        return result;
    }

    /**
     * Identity fields echoed into an {@code alreadyRunning:true} short-circuit so the
     * unified {@link ClientLaunchSessions#handleExistingClientSession} can build a per-call-site payload
     * that matches what each legacy guard emitted (output-schema parity). Optional
     * fields ({@code null}/empty) are omitted.
     */
    static final class AlreadyRunningContext
    {
        String launchConfiguration;
        String configurationType;
        Boolean attach;
        String project;
        final String message;

        AlreadyRunningContext(String message)
        {
            this.message = message;
        }

        ToolResult buildAlreadyRunning(String mode, String applicationId)
        {
            ToolResult already = ToolResult.success()
                .put("alreadyRunning", true) //$NON-NLS-1$
                .put("mode", mode) //$NON-NLS-1$
                .put(McpKeys.MESSAGE, message);
            putIfPresent(already, LaunchTool.KEY_LAUNCH_CONFIGURATION, launchConfiguration);
            putIfPresent(already, LaunchTool.KEY_CONFIGURATION_TYPE, configurationType);
            if (attach != null)
            {
                already.put(LaunchTool.KEY_ATTACH, attach.booleanValue());
            }
            putIfPresent(already, McpKeys.PROJECT, project);
            putIfPresent(already, McpKeys.APPLICATION_ID, applicationId);
            return already;
        }

        private static void putIfPresent(ToolResult result, String key, String value)
        {
            if (value != null && !value.isEmpty())
            {
                result.put(key, value);
            }
        }
    }

    /** Short-circuit for a session whose debug target outlived its exited 1C client process. */
    static final String CLIENT_EXITED_MESSAGE =
        "The launch still holds a debug session, but its 1C client process has exited; EDT has not " //$NON-NLS-1$
            + "finished ending the session (seen after terminating while profiling). terminate_launch " //$NON-NLS-1$
            + "may time out on it; pass restartIfRunning=true to replace it."; //$NON-NLS-1$

    /** The already-running message, naming the exited-client case instead of claiming a live client. */
    static String alreadyRunningMessage(org.eclipse.debug.core.ILaunch launch)
    {
        if (LaunchSessionLookup.emptyLaunch(launch))
        {
            StartingLaunches.Phase phase = StartingLaunches.phase(launch);
            return phase.starting() && StartingLaunches.startJobActive(launch)
                ? "The launch is still starting (state: " + phase.token() + "). " + StartingLaunches.note(phase) //$NON-NLS-1$ //$NON-NLS-2$
                : EMPTY_LAUNCH_MESSAGE;
        }
        return LaunchSessionLookup.clientExited(launch) ? CLIENT_EXITED_MESSAGE : ALREADY_RUNNING_MESSAGE;
    }

    /** Short-circuit for a launch that has neither a client process nor a debug target yet. */
    static final String EMPTY_LAUNCH_MESSAGE =
        "The launch is registered but has no 1C client process or debug target: it is still starting " //$NON-NLS-1$
            + "(a database update, or an EDT dialog - check edt_dialog action=list) or was cancelled at a " //$NON-NLS-1$
            + "dialog. Pass restartIfRunning=true to replace it (a launch started from EDT's UI must finish starting " //$NON-NLS-1$
            + "first)."; //$NON-NLS-1$

    /** Default short-circuit message for a still-running client session. */
    private static final String ALREADY_RUNNING_MESSAGE =
        "Launch configuration is already running — skipped re-launch. " //$NON-NLS-1$
            + "Call terminate_launch first, or pass restartIfRunning=true, to start a fresh session."; //$NON-NLS-1$

    /**
     * The actionable message for a launch that was stopped by a modal this plugin auto-answered —
     * a standalone-server port conflict (the server never started) or an external-changes dialog
     * cancelled while the launch delegate performed the DB update — or {@code null} when neither
     * happened.
     *
     * @param policy the policy the call ran with (may be {@code null})
     * @param conflicts the cancel window opened around the launch
     * @return the message, or {@code null}
     */
    static String declinedConflictMessage(ExternalInfobaseChangesPolicy policy,
        LaunchUpdateDialogAutoConfirmer.ConflictWatch conflicts)
    {
        if (conflicts == null)
        {
            return null;
        }
        // A standalone-server launch STARTS its server first, so a busy port stops it before the
        // DB update is even reached. That modal is auto-cancelled (it would otherwise hang the
        // launch Job forever), and EDT then reports a bare cancellation — checked first because it
        // is the earlier, more specific cause: nothing about the caller's data was declined.
        if (conflicts.portConflicted())
        {
            return LaunchPortConflictMessages.portConflictError(conflicts.portConflictDetail(),
                conflicts.portConflictReason());
        }
        // Consulted ONLY when this launch armed the external-changes matcher: the window also
        // covers the port matcher (armed even with updateBeforeLaunch=false), and an
        // unattributed cancel from a concurrent operation is not this launch's declined update.
        if (policy == null || !conflicts.cancelled())
        {
            return null;
        }
        return ExternalInfobaseChangesPolicy.declinedUpdateError(policy, conflicts.reason());
    }

    /** Describes a launch delegate that returned normally after cancelling its monitor. */
    static String abandonedLaunchMessage(String configName, String reason)
    {
        String prefix = "Launch of '" + configName //$NON-NLS-1$
            + "' was abandoned by EDT (the launch delegate cancelled it)"; //$NON-NLS-1$
        if (reason == null || reason.isEmpty())
        {
            return prefix + "; no reason was logged."; //$NON-NLS-1$
        }
        return prefix + ". EDT logged while it ran: " + reason //$NON-NLS-1$
            + ". That error may belong to another operation running at the same time."; //$NON-NLS-1$
    }
}
