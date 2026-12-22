/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.registry;

import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.regex.Pattern;

import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.tools.WorkmateTools;
import com.ditrix.edt.mcp.server.tools.impl.WorkmateTool;
import com.ditrix.edt.mcp.server.utils.DestructiveConsentGate;
import com.ditrix.edt.mcp.server.utils.WorkmateGateway;
import com.ditrix.edt.mcp.server.utils.WorkmateGateway.GatewayException;

/** Dynamic functions have Workmate's own contracts and are absent from the static build catalogue. */
public final class WorkmateToolCatalogue
{
    private WorkmateToolCatalogue() {}

    /**
     * Functions that start processes, run Java inside EDT or send HTTP requests are never forwarded, nor is JGit:
     * the git tools here own repository access. The JShell family is matched by prefix: Workmate adds members
     * between releases.
     */
    public static boolean isDenied(String registryName)
    {
        String name = registryName.toLowerCase(Locale.ROOT);
        return name.startsWith("jshell") || name.equals("execute") || name.equals("fetch") || name.equals("jgit");
    }

    private static final Pattern NAME = Pattern.compile("[a-zA-Z0-9_.-]{1,128}");

    static Function<Set<String>, WorkmateTools> live()
    {
        WorkmateGateway gateway = new WorkmateGateway();
        return reserved -> discover(gateway, reserved);
    }

    public static WorkmateTools discover(WorkmateGateway gateway, Set<String> reserved)
    {
        try
        {
            Map<String, IMcpTool> tools = new TreeMap<>();
            Set<String> used = new HashSet<>();
            for (var spec : gateway.specifications())
            {
                String name = WorkmateGateway.PREFIX + spec.name();
                if (spec.name() != null && !spec.name().isEmpty() && NAME.matcher(name).matches()
                    && !isDenied(spec.name())
                    && !reserved.contains(name) && used.add(name.toLowerCase(Locale.ROOT)))
                {
                    tools.put(name, new WorkmateTool(spec, gateway, DestructiveConsentGate.getInstance()::requireConsent));
                }
            }
            return new WorkmateTools(tools,
                tools.isEmpty() ? "No available Workmate functions" : "Available");
        }
        catch (GatewayException failure)
        {
            return WorkmateTools.empty(switch (failure.getKind())
            {
                case NOT_INSTALLED -> "NOT_INSTALLED: Workmate bundles are missing";
                case INCOMPATIBLE -> "INCOMPATIBLE: Workmate registry requires EDT 2027.1 or later";
                default -> "Workmate services are not ready on this host";
            });
        }
        catch (RuntimeException | LinkageError unavailable)
        {
            return WorkmateTools.empty("Workmate registry unavailable or incompatible");
        }
    }
}
