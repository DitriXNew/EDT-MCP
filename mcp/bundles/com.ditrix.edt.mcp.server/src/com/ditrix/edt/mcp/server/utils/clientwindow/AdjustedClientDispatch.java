// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils.clientwindow;

import static com.ditrix.edt.mcp.server.utils.clientwindow.ClientWindowLaunch.message;
import static com.ditrix.edt.mcp.server.utils.clientwindow.ClientWindowLaunch.error;
import static com.ditrix.edt.mcp.server.utils.clientwindow.ClientWindowLaunch.fields;
import static com.ditrix.edt.mcp.server.utils.clientwindow.ClientWindowLaunch.pids;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.function.Function;

import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.ILaunchConfiguration;

import com.ditrix.edt.mcp.server.utils.clientwindow.ClientWindowLaunch.Execution;
import com.ditrix.edt.mcp.server.utils.clientwindow.ClientWindowLaunch.Started;
import com.ditrix.edt.mcp.server.utils.LaunchConfigUtils;

/** Tracks the EDT launch and defers window polling until the operation lease is released. */
final class AdjustedClientDispatch
{
    private AdjustedClientDispatch() { }

    static Started start(ILaunchConfiguration config, WindowRequest request, ClientPlatforms.Os os,
        Function<ILaunchConfiguration, String> normalDispatch)
    {
        WindowController controller = null;
        WindowController.Screen screen = null;
        String unavailable = null;
        try
        {
            controller = ClientPlatforms.controller(os, WindowCommands.system());
            if (request.mode() == WindowRequest.Mode.OTHER_SCREEN)
            {
                screen = WindowController.selectScreen(controller.screens(), request.screen());
            }
        }
        catch (IllegalArgumentException e) { return new Started(error(e.getMessage())); }
        catch (Exception | LinkageError e) { unavailable = message(e); }

        return tracked(config, request, normalDispatch, controller, screen, unavailable);
    }

    private static Started tracked(ILaunchConfiguration config, WindowRequest request,
        Function<ILaunchConfiguration, String> normalDispatch, WindowController resolvedController,
        WindowController.Screen resolvedScreen, String adjustmentUnavailable)
    {
        var manager = LaunchConfigUtils.getLaunchManager();
        Set<ILaunch> previous = manager == null ? Set.of() : new HashSet<>(Arrays.asList(manager.getLaunches()));
        ClientWindowRegistry.Tracking tracking;
        try { tracking = ClientWindowRegistry.track(config, request); }
        catch (Exception e)
        {
            return new Started(new Execution(normalDispatch.apply(config), fields(request,
                new WindowAdjustment.Outcome(false, "Cannot track the window request: " + message(e)), null)));
        }
        String failure;
        try { failure = normalDispatch.apply(tracking.config()); }
        catch (RuntimeException | Error e) { tracking.cancel(); throw e; }
        if (failure != null) { tracking.cancel(); return new Started(new Execution(failure, Map.of())); }
        return new Started(null, () -> {
            Supplier<ILaunch> launched = () -> findNewLaunch(tracking.config(), previous);
            WindowAdjustment.Outcome outcome = adjustmentUnavailable != null
                ? new WindowAdjustment.Outcome(false, adjustmentUnavailable)
                : WindowAdjustment.apply(resolvedController, request, resolvedScreen, () -> pids(launched.get()), 20_000);
            ILaunch launch = launched.get();
            Set<Long> ids = pids(launch);
            Long pid = ids.isEmpty() ? null : ids.iterator().next();
            tracking.finish(outcome, launch, pid);
            return new Execution(null, fields(request, outcome, pid));
        });
    }

    private static ILaunch findNewLaunch(ILaunchConfiguration config, Set<ILaunch> previous)
    {
        var manager = LaunchConfigUtils.getLaunchManager();
        if (manager == null) { return null; }
        for (ILaunch launch : manager.getLaunches())
        {
            if (previous.contains(launch) || launch.getLaunchConfiguration() == null) { continue; }
            if (ClientWindowRegistry.sameRequest(config, launch.getLaunchConfiguration()))
            {
                return launch;
            }
        }
        return null;
    }
}
