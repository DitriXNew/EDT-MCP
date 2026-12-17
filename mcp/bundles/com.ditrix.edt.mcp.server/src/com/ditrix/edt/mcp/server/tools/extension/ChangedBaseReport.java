// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.extension;

import static com.ditrix.edt.mcp.server.tools.extension.BaseProjectImpact.adoptedWarnings;
import static com.ditrix.edt.mcp.server.tools.extension.BaseProjectImpact.applicationWarnings;
import static com.ditrix.edt.mcp.server.tools.extension.BaseProjectImpact.appsJson;
import static com.ditrix.edt.mcp.server.tools.extension.BaseProjectImpact.nextSteps;
import static com.ditrix.edt.mcp.server.tools.extension.BaseProjectImpact.putAdopted;
import static com.ditrix.edt.mcp.server.tools.extension.BaseProjectImpact.readAdopted;
import static com.ditrix.edt.mcp.server.tools.extension.RestartChecks.keepUnlessOver;
import static com.ditrix.edt.mcp.server.tools.extension.RestartChecks.remainingMs;
import static com.ditrix.edt.mcp.server.tools.extension.RestartChecks.settle;
import static com.ditrix.edt.mcp.server.tools.impl.SetExtensionBaseProjectTool.NAME;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.extension.BaseProjectChange.Request;
import com.ditrix.edt.mcp.server.tools.extension.BaseProjectChecks.State;
import com.ditrix.edt.mcp.server.tools.extension.BaseProjectImpact.AdoptedView;
import com.ditrix.edt.mcp.server.tools.extension.RestartChecks.RestartWait;
import com.ditrix.edt.mcp.server.tools.extension.RestartChecks.Settled;

final class ChangedBaseReport
{
    private static final String THE_BASE_PROJECT_OF = "The base project of '"; //$NON-NLS-1$

    private ChangedBaseReport() { }

    private static final String PENDING = "pending"; //$NON-NLS-1$

    static String afterChange(Request request, State state, AppsView before, String previous,
        RestartWait wait, Platform platform, byte[] manifestBefore)
    {
        String extension = request.projectName();
        String base = request.baseProjectName();
        Restart restart = wait.restart();
        boolean restarted = restart.awaitRestart(remainingMs(wait.deadline()));
        // A manifest delta can ask for one more restart; everything that follows is waited for within the same
        // allowance and has to hold for one generation of the context.
        Settled seen = settle(restart, extension, wait.deadline(), platform, true, true);
        boolean jobsDone = seen.quiet();
        boolean started = seen.started();
        boolean derived = seen.derived();
        // A restart still ahead - out of time, or one more request behind a restart that failed - keeps the
        // projects until it is over, whatever is answered below.
        keepUnlessOver(seen, platform, extension, wait);
        if (restart.hasFailed())
        {
            return ToolResult.errorAfterMutation(THE_BASE_PROJECT_OF + extension + "' was changed to '" + base //$NON-NLS-1$
                + "', but EDT's restart of the project failed: " + restart.failure() + ". Run clean_project on '" //$NON-NLS-1$ //$NON-NLS-2$
                + extension + "' and check list_projects.").toJson(); //$NON-NLS-1$
        }
        BaseReading declared = platform.projects().declaredBase(extension);
        boolean settled = restarted && jobsDone && started && derived;
        if (!declared.is(base))
        {
            return readBackError(extension, base, declared, platform.projects().runtimeBase(extension));
        }
        BaseReading runtime = platform.projects().runtimeBase(extension);
        // Nothing is restarting any more (no restart job, context started) yet EDT still resolves another base:
        // no restart is left to apply the manifest, so this is a disagreement, not a pending restart.
        boolean idle = jobsDone && started;
        if ((settled || idle) && !runtime.is(base))
        {
            return readBackError(extension, base, declared, runtime);
        }
        return report(request, state, before, previous, platform, manifestBefore, settled, declared);
    }

    private static String report(Request request, State state, AppsView before, String previous,
        Platform platform, byte[] manifestBefore, boolean settled, BaseReading declared)
    {
        String extension = request.projectName();
        String base = request.baseProjectName();
        ToolResult result = ToolResult.success().put(McpKeys.ACTION, "changed") //$NON-NLS-1$
            .put(McpKeys.PROJECT, extension)
            .put("previousBase", previous) //$NON-NLS-1$
            .put("baseProject", base) //$NON-NLS-1$
            .put("manifestBase", declared.name()) //$NON-NLS-1$
            .put("restart", settled ? "completed" : PENDING); //$NON-NLS-1$ //$NON-NLS-2$
        List<String> warnings = new ArrayList<>(state.warnings());
        if (settled)
        {
            AdoptedView adopted = readAdopted(request, platform);
            putAdopted(result, adopted);
            AppsView after = platform.dependencies().applications(extension, true);
            Map<String, Object> applications = new LinkedHashMap<>();
            applications.put("before", appsJson(before)); //$NON-NLS-1$
            applications.put("after", appsJson(after)); //$NON-NLS-1$
            result.put("applications", applications); //$NON-NLS-1$
            warnings.addAll(adoptedWarnings(adopted, request, false));
            warnings.addAll(applicationWarnings(extension, before, after, true));
            result.put("next", nextSteps(request, adopted)); //$NON-NLS-1$
            result.put(McpKeys.MESSAGE, THE_BASE_PROJECT_OF + extension + "' is now '" + base + "'."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        else
        {
            result.put("adopted", Map.of("unavailable", "the extension is still restarting")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            result.put("applications", Map.of("before", appsJson(before))); //$NON-NLS-1$ //$NON-NLS-2$
            result.put("next", List.of("list_projects until '" + extension + "' is ready, then get_project_errors " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "for it. Do not call " + NAME + " again.")); //$NON-NLS-1$ //$NON-NLS-2$
            result.put(McpKeys.MESSAGE, THE_BASE_PROJECT_OF + extension + "' is changed to '" + base //$NON-NLS-1$
                + "' but EDT is still restarting it: do not call again; wait until list_projects shows '" //$NON-NLS-1$
                + extension + "' ready."); //$NON-NLS-1$
        }
        byte[] manifestAfter = platform.projects().manifestBytes(extension);
        // Only a real difference is worth a warning: moving back to the original base leaves the file as it was.
        if (manifestBefore == null || manifestAfter == null)
        {
            warnings.add("Could not verify whether DT-INF/PROJECT.PMF of '" + extension + "' changed on disk (it " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "could not be read); check the extension's version-control status."); //$NON-NLS-1$
        }
        else if (!Arrays.equals(manifestBefore, manifestAfter))
        {
            warnings.add("DT-INF/PROJECT.PMF of '" + extension + "' changed on disk; commit or revert it with the " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "extension."); //$NON-NLS-1$
        }
        result.put("warnings", warnings); //$NON-NLS-1$
        return result.toJson();
    }

    private static String readBackError(String extension, String base, BaseReading declared, BaseReading runtime)
    {
        return ToolResult.errorAfterMutation("EDT did not settle on the requested base project for '" + extension //$NON-NLS-1$
            + "': requested '" + base + "', DT-INF/PROJECT.PMF declares " + declared.quoted() //$NON-NLS-1$ //$NON-NLS-2$
            + ", EDT resolves " + runtime.quoted() + ". Check list_projects and " //$NON-NLS-1$ //$NON-NLS-2$
            + "get_project_errors; call " + NAME + " again to retry or to restore the old base.").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
    }
}
