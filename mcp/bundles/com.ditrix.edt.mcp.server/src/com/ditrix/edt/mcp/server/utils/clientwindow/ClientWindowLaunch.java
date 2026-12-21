// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils.clientwindow;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.function.Function;

import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.model.IProcess;

import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.ExternalInfobaseChangesPolicy;
import com.ditrix.edt.mcp.server.utils.LaunchConfigUtils;
import com.ditrix.edt.mcp.server.utils.LaunchOverrides;
import com.ditrix.edt.mcp.server.utils.StandaloneServerPortConflictPolicy;
import com.google.gson.Gson;
import com.google.gson.JsonParser;
import com._1c.g5.v8.dt.debug.core.launchconfigurations.DtLaunch;
import com._1c.g5.v8.dt.debug.core.model.IDebugMonitoringManager;

/** Thin LaunchTool integration: dispatch normally, or prepare EDT then own an isolated process. */
public final class ClientWindowLaunch
{
    /** A dispatch outcome; {@code launchHandedOver} marks an error raised after EDT may have had the launch. */
    public record Execution(String error, Map<String, Object> fields, boolean launchHandedOver)
    {
        public Execution(String error, Map<String, Object> fields) { this(error, fields, false); }

        public String decorate(String response)
        {
            if (fields.isEmpty()) { return response; }
            var json = JsonParser.parseString(response).getAsJsonObject();
            Gson gson = new Gson();
            fields.forEach((key, value) -> json.add(key, gson.toJsonTree(value)));
            return GsonProvider.toJson(json);
        }
    }
    /** Dispatch result; window polling must run only after the operation lease is released. */
    public record Started(Execution result, Supplier<Execution> adjustment)
    {
        public Started(Execution result) { this(result, null); }

        public Execution finish() { return adjustment == null ? result : adjustment.get(); }
    }

    /** How EDT prepares the infobase before an isolated client starts. */
    public record InfobasePreparation(boolean update, ExternalInfobaseChangesPolicy policy,
        StandaloneServerPortConflictPolicy portPolicy, LaunchOverrides.Prepared overrides)
    {
    }

    private ClientWindowLaunch() { }

    /** Refuse invalid screens and missing packages before an existing client can be terminated. */
    public static String preflight(WindowRequest request)
    {
        if (request.mode() == WindowRequest.Mode.NORMAL) { return null; }
        try
        {
            ClientPlatforms.Os os = ClientPlatforms.os(System.getProperty("os.name"));
            if (request.mode() == WindowRequest.Mode.ISOLATED)
            {
                ClientPlatforms.isolated(os, WindowCommands.system());
            }
            else
            {
                return checkController(request, os);
            }
        }
        catch (ClientPlatforms.UnsupportedHostException e)
        {
            return request.mode() == WindowRequest.Mode.ISOLATED ? e.getMessage() : null;
        }
        catch (IllegalArgumentException e) { return e.getMessage(); }
        catch (Exception | LinkageError e)
        {
            if (request.mode() == WindowRequest.Mode.ISOLATED) { return message(e); }
        }
        return null;
    }

    private static String checkController(WindowRequest request, ClientPlatforms.Os os) throws Exception
    {
        if (os == ClientPlatforms.Os.LINUX && "wayland".equals(System.getenv("XDG_SESSION_TYPE")))
        {
            return "Window adjustment requires X11; use an X11 session or windowMode 'isolated' with xvfb on Wayland.";
        }
        WindowController controller = ClientPlatforms.controller(os, WindowCommands.system());
        if (request.mode() == WindowRequest.Mode.OTHER_SCREEN)
        {
            WindowController.selectScreen(controller.screens(), request.screen());
        }
        return null;
    }

    public static String configurationRefusal(ILaunchConfiguration config, WindowRequest request)
    {
        if (request.mode() == WindowRequest.Mode.NORMAL) { return null; }
        if (!LaunchConfigUtils.LAUNCH_CONFIG_TYPE_ID.equals(LaunchConfigUtils.getConfigTypeId(config)))
        {
            return ToolResult.error("windowMode '" + request.mode().token()
                + "' requires a runtime-client configuration; Attach and standalone-server configurations do not start a client.").toJson();
        }
        return null;
    }

    public static Started start(ILaunchConfiguration config, WindowRequest request, String mode,
        InfobasePreparation preparation, Function<ILaunchConfiguration, String> normalDispatch)
    {
        if (request.mode() == WindowRequest.Mode.NORMAL)
        {
            return new Started(new Execution(normalDispatch.apply(config), Map.of()));
        }
        ClientPlatforms.Os os;
        try { os = ClientPlatforms.os(System.getProperty("os.name")); }
        catch (IllegalArgumentException e)
        {
            if (request.mode() == WindowRequest.Mode.ISOLATED) { return new Started(error(e.getMessage())); }
            String failure = normalDispatch.apply(config);
            return new Started(new Execution(failure, fields(request, new WindowAdjustment.Outcome(false, e.getMessage()), null)));
        }
        if (request.mode() == WindowRequest.Mode.ISOLATED)
        {
            return new Started(IsolatedClientDispatch.start(config, request, mode, preparation, os));
        }
        return AdjustedClientDispatch.start(config, request, os, normalDispatch);
    }

    /** The isolated client is already started when the call returns, unlike EDT's asynchronous launch. */
    static String isolatedMessage(boolean alive, long pid, boolean debug)
    {
        if (!alive)
        {
            return "The isolated 1C client (pid " + pid + ") exited right after it started. Check get_event_log " //$NON-NLS-1$ //$NON-NLS-2$
                + "and the launch configuration, then launch again."; //$NON-NLS-1$
        }
        return "The 1C client (pid " + pid + ") was started on an isolated desktop after the infobase was " //$NON-NLS-1$ //$NON-NLS-2$
            + "prepared. debug_status lists its windows, so a blocking dialog is visible there; terminate_launch " //$NON-NLS-1$
            + "ends it with its process tree." //$NON-NLS-1$
            + (debug ? " It attaches to EDT's debug server; use wait_for_break." : ""); //$NON-NLS-1$ //$NON-NLS-2$
    }

    static ILaunch ownedLaunch(ILaunchConfiguration config, String mode, IDebugMonitoringManager monitoring)
    {
        return new DtLaunch(config, mode, "Client", monitoring);
    }

    static Execution error(String message) { return new Execution(message, Map.of()); }
    static String message(Throwable error)
    {
        return error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
    }
    static Map<String, Object> fields(WindowRequest request, WindowAdjustment.Outcome outcome, Long pid)
    {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("windowMode", request.mode().token());
        result.put("windowModeApplied", outcome.applied());
        if (outcome.reason() != null) { result.put("windowModeReason", outcome.reason()); }
        if (pid != null) { result.put("pid", pid); }
        return result;
    }

    static Set<Long> pids(ILaunch launch)
    {
        Set<Long> result = new java.util.LinkedHashSet<>();
        if (launch == null) { return result; }
        for (IProcess process : launch.getProcesses())
        {
            String value = process.isTerminated() ? null : process.getAttribute(IProcess.ATTR_PROCESS_ID);
            if (value == null || !value.matches("\\d+")) { continue; }
            long pid = Long.parseLong(value);
            result.add(pid);
            ProcessHandle.of(pid).ifPresent(handle -> handle.descendants().forEach(child -> result.add(child.pid())));
        }
        return result;
    }
}
