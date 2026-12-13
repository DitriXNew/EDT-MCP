/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.launch;

import com.ditrix.edt.mcp.server.utils.LaunchShells;
import com.ditrix.edt.mcp.server.utils.LaunchAttribution;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.debug.core.ILaunchConfiguration;

import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com.ditrix.edt.mcp.server.utils.ApplicationSupport;
import com.ditrix.edt.mcp.server.utils.EdtDialogs;
import com.ditrix.edt.mcp.server.utils.InfobaseAuthDialogSuppressor;
import com.ditrix.edt.mcp.server.utils.LaunchConfigUtils;
import com.ditrix.edt.mcp.server.utils.LaunchLifecycleUtils;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.e1c.g5.dt.applications.ApplicationUpdateState;
import com.e1c.g5.dt.applications.IApplicationManager;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Launch dialog attribution and reporting. */
final class LaunchDialogReport
{
    private LaunchDialogReport() { }

    static boolean dialogWatchNeeded(boolean updateBeforeLaunch, boolean attach,
        String projectName, String applicationId)
    {
        if (!shouldWatchDialogs(updateBeforeLaunch, attach, ApplicationUpdateState.UNKNOWN)
            || LaunchShells.workbenchDisplayOrNull() == null)
        {
            return false;
        }
        EdtDialogs.getInstance().ensureInstalled();
        var services = EdtAccess.applications();
        IApplicationManager manager = services == null ? null : services.getApplicationManager();
        if (manager == null || projectName == null || applicationId == null)
        {
            return true;
        }
        IProject project = ProjectContext.of(projectName).project();
        var read = ApplicationSupport.readBounded("Read launch update state", applicationId, 200,
            () -> manager.getApplication(project, applicationId)
                .map(manager::getUpdateState).orElse(ApplicationUpdateState.UNKNOWN));
        try
        {
            return shouldWatchDialogs(updateBeforeLaunch, attach,
                read.concluded() ? read.valueOrRethrow() : ApplicationUpdateState.UNKNOWN);
        }
        catch (Exception e)
        {
            return true;
        }
    }

    static boolean shouldWatchDialogs(boolean updateBeforeLaunch, boolean attach, ApplicationUpdateState state)
    {
        return !updateBeforeLaunch && !attach && state != ApplicationUpdateState.UPDATED;
    }

    static String reportLaunchDialogs(String result, boolean watch, EdtDialogs observer)
    {
        JsonArray dialogs = observer.awaitDialogs(watch, 750);
        if (dialogs.isEmpty())
        {
            return result;
        }
        JsonObject response = JsonParser.parseString(result).getAsJsonObject();
        response.add("edtDialogs", dialogs);
        return response.toString();
    }

    /**
     * Resolves BOTH attribution names for the application this launch configuration targets — the
     * infobase name EDT states in its "Infobase \"<name>\" configuration was changed…" conflict
     * modal, and the WST server name its port-conflict modal quotes — so the launch-time
     * auto-confirmer window can be armed with ATTRIBUTABLE names. Best-effort: absent names simply
     * refuse the writing answer.
     *
     * <p>HALF the bounded reads (#622). Each name previously cost a delegate-id resolution PLUS an
     * application read, and a launch needs both — four wedge-prone reads for two strings taken off
     * ONE application. Here the delegate id is resolved once and one application read serves both
     * names.
     *
     * <p><b>The two steps keep INDEPENDENT bounds, each the one it already had</b> — the
     * delegate-id step {@link ApplicationSupport#LOOKUP_TIMEOUT_MS}, the attribution read
     * {@link LaunchLifecycleUtils#ATTRIBUTION_LOOKUP_TIMEOUT_MS}. Sharing one budget was tried and
     * reverted: a slow first step left the second with milliseconds, so the name came back
     * {@code null} and {@code LaunchConflictPolicy.attributableAnswer} silently
     * downgraded the caller's {@code externalInfobaseChanges} policy to {@code cancel}. Halving
     * the read COUNT is the win here; squeezing each read's deadline only re-creates the failure
     * the names exist to prevent.
     *
     * @param config the launch configuration about to be started (may be {@code null})
     * @return the names, never {@code null}; {@code inconclusive()} separates "no such name" from
     *     "the read did not answer"
     */
    static LaunchLifecycleUtils.AttributionNames launchAttributionNames(ILaunchConfiguration config)
    {
        // Remote Attach does not update the infobase or start a server. Its application lookup
        // belongs exclusively to the guarded dispatch, after the checkout reload check.
        if (config == null
            || LaunchConfigUtils.TYPE_REMOTE_RUNTIME.equals(LaunchConfigUtils.getConfigTypeId(config)))
        {
            return LaunchAttribution.attributionNames(null, null, null);
        }
        try
        {
            String projectName = config.getAttribute(LaunchConfigUtils.ATTR_PROJECT_NAME, ""); //$NON-NLS-1$
            ProjectContext ctx = ProjectContext.of(projectName);
            if (!ctx.isOpen())
            {
                return LaunchAttribution.attributionNames(null, null, null);
            }
            // The DELEGATE application, the same one standaloneServerPortPolicy resolves (a
            // synthetic "launch:<name>" id is known to no IApplicationManager). An unanswered
            // default lookup stays inconclusive rather than becoming a definitive "no name".
            return LaunchAttribution.delegateAttributionNames(config, ctx.project(),
                EdtAccess.applications().getApplicationManager());
        }
        catch (Exception e) // NOSONAR a best-effort hint must never break the launch
        {
            // A raised read answered nothing: unknown, not absent.
            return LaunchAttribution.attributionUnanswered();
        }
    }

    static IStatus appendAccessSettingsDialogFailure(IStatus status, long before, long after)
    {
        return InfobaseAuthDialogSuppressor.appendFailureNote(status, before, after);
    }

    static String appendAccessSettingsDialogFailure(String message, long before, long after)
    {
        return InfobaseAuthDialogSuppressor.appendFailureNote(message, before, after);
    }
}
