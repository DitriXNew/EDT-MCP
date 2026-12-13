// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.extension;

import static com.ditrix.edt.mcp.server.tools.extension.BaseProjectImpact.adoptedWarnings;
import static com.ditrix.edt.mcp.server.tools.extension.BaseProjectImpact.applicationWarnings;
import static com.ditrix.edt.mcp.server.tools.extension.BaseProjectImpact.appsJson;
import static com.ditrix.edt.mcp.server.tools.extension.BaseProjectImpact.forecastApplications;
import static com.ditrix.edt.mcp.server.tools.extension.BaseProjectImpact.nextSteps;
import static com.ditrix.edt.mcp.server.tools.extension.BaseProjectImpact.putAdopted;
import static com.ditrix.edt.mcp.server.tools.extension.BaseProjectImpact.readAdopted;
import static com.ditrix.edt.mcp.server.tools.impl.SetExtensionBaseProjectTool.NAME;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.extension.BaseProjectChange.Request;
import com.ditrix.edt.mcp.server.tools.extension.BaseProjectChecks.State;
import com.ditrix.edt.mcp.server.tools.extension.BaseProjectImpact.AdoptedView;

final class BaseProjectPreview
{
    private BaseProjectPreview() { }

    static String unchangedAnswer(Request request, State state, Platform platform)
    {
        ToolResult result = ToolResult.success().put(McpKeys.ACTION, "unchanged") //$NON-NLS-1$
            .put(McpKeys.PROJECT, request.projectName())
            .put("previousBase", request.baseProjectName()) //$NON-NLS-1$
            .put("baseProject", request.baseProjectName()) //$NON-NLS-1$
            .put("manifestBase", state.declaredBase()); //$NON-NLS-1$
        AdoptedView adopted = readAdopted(request, platform);
        putAdopted(result, adopted);
        AppsView apps = platform.dependencies().applications(request.projectName(), true);
        Map<String, Object> applications = new LinkedHashMap<>();
        applications.put("before", appsJson(apps)); //$NON-NLS-1$
        applications.put("after", appsJson(apps)); //$NON-NLS-1$
        result.put("applications", applications); //$NON-NLS-1$
        List<String> warnings = adoptedWarnings(adopted, request, true);
        result.put("warnings", warnings); //$NON-NLS-1$
        result.put("next", nextSteps(request, adopted)); //$NON-NLS-1$
        result.put(McpKeys.MESSAGE, "'" + request.projectName() + "' already has '" + request.baseProjectName() //$NON-NLS-1$ //$NON-NLS-2$
            + "' as its base project (EDT and DT-INF/PROJECT.PMF agree); nothing was changed."); //$NON-NLS-1$
        return result.toJson();
    }

    static String previewAnswer(Request request, State state, Platform platform)
    {
        String extension = request.projectName();
        String previous = state.previousBase();
        AdoptedView adopted = readAdopted(request, platform);
        AppsView before = platform.dependencies().applications(extension, true);
        AppsView after = forecastApplications(extension, before, platform, request.baseProjectName());
        ToolResult result = ToolResult.success().put(McpKeys.ACTION, "preview") //$NON-NLS-1$
            .put("confirmationRequired", true) //$NON-NLS-1$
            .put(McpKeys.PROJECT, extension)
            .put("previousBase", previous) //$NON-NLS-1$
            .put("baseProject", request.baseProjectName()); //$NON-NLS-1$
        putAdopted(result, adopted);
        Map<String, Object> applications = new LinkedHashMap<>();
        applications.put("before", appsJson(before)); //$NON-NLS-1$
        applications.put("after", appsJson(after)); //$NON-NLS-1$
        result.put("applications", applications); //$NON-NLS-1$
        List<String> warnings = new ArrayList<>(state.warnings());
        warnings.addAll(adoptedWarnings(adopted, request, false));
        warnings.addAll(applicationWarnings(extension, before, after, false));
        result.put("warnings", warnings); //$NON-NLS-1$
        result.put("next", List.of("Call " + NAME + " again with the same arguments and confirm=true to apply.")); //$NON-NLS-1$ //$NON-NLS-2$
        result.put(McpKeys.MESSAGE, "PREVIEW: '" + extension + "' would change its base project from '" //$NON-NLS-1$ //$NON-NLS-2$
            + (previous == null ? "none" : previous) + "' to '" + request.baseProjectName() //$NON-NLS-1$ //$NON-NLS-2$
            + "'. EDT would rewrite DT-INF/PROJECT.PMF and restart the extension. Re-call with confirm=true to apply."); //$NON-NLS-1$
        return result.toJson();
    }
}
