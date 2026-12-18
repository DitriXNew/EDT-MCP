// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils.clientwindow;

import static com.ditrix.edt.mcp.server.utils.clientwindow.ClientWindowLaunch.message;
import static com.ditrix.edt.mcp.server.utils.clientwindow.ClientWindowLaunch.error;
import static com.ditrix.edt.mcp.server.utils.clientwindow.ClientWindowLaunch.fields;
import static com.ditrix.edt.mcp.server.utils.clientwindow.ClientWindowLaunch.ownedLaunch;
import static com.ditrix.edt.mcp.server.utils.clientwindow.ClientWindowLaunch.isolatedMessage;

import java.util.Map;

import org.eclipse.debug.core.DebugPlugin;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.ILaunchManager;
import org.eclipse.debug.core.model.IProcess;

import com.ditrix.edt.mcp.server.utils.clientwindow.ClientWindowLaunch.Execution;
import com.ditrix.edt.mcp.server.utils.DebugSessionRegistry;
import com.ditrix.edt.mcp.server.utils.ExternalInfobaseChangesPolicy;
import com.ditrix.edt.mcp.server.utils.InfobaseAuthDialogSuppressor;
import com.ditrix.edt.mcp.server.utils.LaunchConfigUtils;
import com.ditrix.edt.mcp.server.utils.LaunchOverrides;
import com.ditrix.edt.mcp.server.utils.StandaloneServerPortConflictPolicy;
import com._1c.g5.v8.dt.debug.core.model.IDebugMonitoringManager;
import com._1c.g5.wiring.ServiceAccess;

/** Owns isolated startup and rolls back each acquired process or launch on failure. */
final class IsolatedClientDispatch
{
    private IsolatedClientDispatch() { }

    static Execution start(ILaunchConfiguration config, WindowRequest request, String mode,
        boolean update, ExternalInfobaseChangesPolicy policy, StandaloneServerPortConflictPolicy portPolicy,
        LaunchOverrides.Prepared overrides, ClientPlatforms.Os os)
    {
        IsolatedClientLauncher.OwnedClient owner = null;
        OwnedClientProcess process = null;
        ILaunch launch = null;
        boolean handedOver = false;
        var manager = LaunchConfigUtils.getLaunchManager();
        try
        {
            // Resolve prerequisites before the update changes the infobase.
            IsolatedClientLauncher launcher = ClientPlatforms.isolated(os, WindowCommands.system());
            IDebugMonitoringManager monitoring = ServiceAccess.get(IDebugMonitoringManager.class);
            if (monitoring == null || manager == null)
            {
                return error("EDT's debug launch services are unavailable; enable the EDT debugger and retry.");
            }
            launch = ownedLaunch(config, mode, monitoring);
            DebugSessionRegistry.get().ensureListenerRegistered();
            // From here EDT holds the launch and the preparation may update the infobase.
            handedOver = true;
            manager.addLaunch(launch);
            InfobaseAuthDialogSuppressor.markActivityStart();
            EdtClientCommand.Command command;
            try { command = EdtClientPreparation.prepare(config, launch, update, policy, portPolicy, overrides); }
            finally { InfobaseAuthDialogSuppressor.markActivityEnd(); }
            owner = launcher.start(command.arguments());
            process = new OwnedClientProcess(owner);
            ClientWindowRegistry.owned(launch, request, owner, process);
            DebugPlugin.newProcess(launch, process, "1C client (isolated)", Map.of(IProcess.ATTR_PROCESS_ID, "" + owner.pid()));
            Map<String, Object> fields = fields(request, new WindowAdjustment.Outcome(true, owner.limitation()), owner.pid());
            boolean alive = process.isAlive();
            fields.put("status", alive ? "running" : "terminated");
            fields.put("message", isolatedMessage(alive, owner.pid(), ILaunchManager.DEBUG_MODE.equals(mode)));
            return new Execution(null, fields);
        }
        catch (Exception | LinkageError e)
        {
            if (e instanceof InterruptedException) { Thread.currentThread().interrupt(); }
            String reason = "Could not launch the isolated client: " + message(e);
            return new Execution(cleanup(reason, process, owner, launch, manager), Map.of(), handedOver);
        }
    }

    private static String cleanup(String reason, OwnedClientProcess process, IsolatedClientLauncher.OwnedClient owner,
        ILaunch launch, ILaunchManager manager)
    {
        reason = closeProcess(reason, process, owner);
        if (launch != null)
        {
            // An attach target may have existed before this call; failed client startup must not terminate it.
            for (var target : launch.getDebugTargets()) { launch.removeDebugTarget(target); }
            try { launch.terminate(); }
            catch (Exception cleanup) { reason += ". EDT lifecycle cleanup failed: " + message(cleanup); }
        }
        try { if (manager != null && launch != null) { manager.removeLaunch(launch); } }
        catch (RuntimeException cleanup) { reason += ". Launch cleanup failed: " + message(cleanup); }
        return reason;
    }

    private static String closeProcess(String reason, OwnedClientProcess process, IsolatedClientLauncher.OwnedClient owner)
    {
        try
        {
            if (process != null) { process.destroy(); }
            else if (owner != null) { owner.close(); }
        }
        catch (RuntimeException cleanup) { reason += ". Process cleanup failed: " + message(cleanup); }
        return reason;
    }
}
