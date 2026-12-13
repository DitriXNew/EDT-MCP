/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.metadata.clone;

import static com.ditrix.edt.mcp.server.tools.impl.CloneMetadataSetTool.NAME;

import java.util.List;

import com._1c.g5.v8.dt.core.platform.IExtensionProject;
import com._1c.g5.v8.dt.core.platform.IV8Project;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.metadata.clone.CloneSetPlan.Request;
import com.ditrix.edt.mcp.server.utils.BmModelResolver;
import com.ditrix.edt.mcp.server.utils.CloneCallEvidence;
import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com.ditrix.edt.mcp.server.utils.MetadataScope;

import org.eclipse.core.resources.IProject;

public final class CloneSetProjects
{
    private CloneSetProjects() { }

    public static String execute(String projectName, String targetName, Request request,
        CloneCallEvidence evidence) throws Exception
    {
        var source = com.ditrix.edt.mcp.server.utils.ProjectContext.of(projectName);
        var target = com.ditrix.edt.mcp.server.utils.ProjectContext.of(targetName);
        for (var context : List.of(source, target))
        {
            String error = projectError(context.project(), context.name());
            if (error != null)
            {
                return error;
            }
        }
        String reload = com.ditrix.edt.mcp.server.utils.ProjectStateChecker.checkoutReloadErrorOrNull(targetName);
        if (reload != null)
        {
            return ToolResult.error(reload).toJson();
        }
        if (EdtAccess.projects().getV8ProjectManager() == null)
        {
            return ToolResult.error("EDT's project manager is unavailable. Wait for the project to load "
                + "or restart EDT, then preview again.").toJson();
        }
        return resolveModels(projectName, targetName, request, evidence, source.project(), target.project());
    }

    private static String resolveModels(String projectName, String targetName, Request request,
        CloneCallEvidence evidence, IProject source, IProject target) throws Exception
    {
        IV8Project destinationProject = EdtAccess.projects().getV8ProjectManager().getProject(target);
        boolean extension = destinationProject instanceof IExtensionProject;
        IProject baseProject = extension ? ((IExtensionProject)destinationProject).getParentProject() : null;
        if (extension && baseProject == null)
        {
            return ToolResult.error("Extension '" + targetName + "' has no loaded base configuration project. Import "
                + "or open its base project, wait for list_projects to report it ready, then preview again.").toJson();
        }
        BmModelResolver.Resolution sourceResolution = BmModelResolver.resolve(source);
        BmModelResolver.Resolution targetResolution = BmModelResolver.resolve(target);
        BmModelResolver.Resolution baseResolution = extension ? BmModelResolver.resolve(baseProject) : null;
        for (BmModelResolver.Resolution resolution : java.util.Arrays.asList(sourceResolution, targetResolution,
            baseResolution))
        {
            if (resolution != null && !resolution.isAvailable())
            {
                return ToolResult.error(resolution.actionableError(NAME, "Nothing was written.")).toJson();
            }
        }
        return new CloneSetServices(source, target, sourceResolution, targetResolution, baseResolution, baseProject)
            .execute(projectName, targetName, request, evidence);
    }

    /** Workspace classification only; Configuration roots are resolved later through capture's transaction. */
    public static String projectError(IProject project, String name)
    {
        if (project == null || !project.exists())
        {
            return ToolResult.error(com.ditrix.edt.mcp.server.utils.ProjectContext.notFoundMessage(name)).toJson();
        }
        if (!project.isOpen())
        {
            return ToolResult.error("Project '" + name + "' is closed. Open it and preview again.").toJson();
        }
        if (MetadataScope.of(project, null).isExternalObjects())
        {
            return ToolResult.error("Project '" + name + "' is an external-objects project. Pass configuration or "
                + "extension projects; external-objects projects are unsupported by " + NAME + ".").toJson();
        }
        return null;
    }
}
