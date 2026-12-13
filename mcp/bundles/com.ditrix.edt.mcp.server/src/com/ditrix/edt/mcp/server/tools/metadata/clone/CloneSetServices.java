/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.metadata.clone;

import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.core.filesystem.IProjectFileSystemSupport;
import com._1c.g5.v8.dt.core.filesystem.IProjectFileSystemSupportProvider;
import com._1c.g5.v8.dt.core.naming.ITopObjectFqnGenerator;
import com._1c.g5.v8.dt.core.platform.IExtensionProject;
import com._1c.g5.v8.dt.core.platform.IV8Project;
import com._1c.g5.v8.dt.md.copy.IModelObjectCopySupport;
import com._1c.g5.wiring.ServiceAccess;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.metadata.clone.CloneSetPlan.Request;
import com.ditrix.edt.mcp.server.tools.metadata.clone.CloneSetPlan.Setup;
import com.ditrix.edt.mcp.server.utils.BmModelResolver;
import com.ditrix.edt.mcp.server.utils.CloneCallEvidence;
import com.ditrix.edt.mcp.server.utils.EdtAccess;

import org.eclipse.core.resources.IProject;

record CloneSetServices(IProject source, IProject target, BmModelResolver.Resolution sourceResolution,
    BmModelResolver.Resolution targetResolution, BmModelResolver.Resolution baseResolution, IProject baseProject)
{
    String execute(String projectName, String targetName, Request request, CloneCallEvidence evidence) throws Exception
    {
        IProjectFileSystemSupportProvider provider = ServiceAccess.get(IProjectFileSystemSupportProvider.class);
        ITopObjectFqnGenerator generator = ServiceAccess.get(ITopObjectFqnGenerator.class);
        if (ServiceAccess.get(IModelObjectCopySupport.class) == null || provider == null || generator == null)
        {
            return ToolResult.error("EDT native metadata-copy/filesystem services are unavailable. "
                + "Wait for the projects to load or restart EDT, then preview again.").toJson();
        }
        IProjectFileSystemSupport sourceFs = provider.getProjectFileSystemSupport(source);
        IProjectFileSystemSupport targetFs = provider.getProjectFileSystemSupport(target);
        if (sourceFs == null || targetFs == null)
        {
            return ToolResult.error("Project filesystem is unavailable for '" + (sourceFs == null ? projectName
                : targetName) + "'. Refresh/reopen the project and preview again.").toJson();
        }
        Setup setup = setup(sourceFs, targetFs, generator);
        return CloneSetExecution.run(setup, projectName, targetName, request, evidence);
    }

    private Setup setup(IProjectFileSystemSupport sourceFs, IProjectFileSystemSupport targetFs,
        ITopObjectFqnGenerator generator)
    {
        IBmModel sourceModel = sourceResolution.getModel();
        IBmModel model = targetResolution.getModel();
        String targetNamespace = model.getEngine().getId();
        String baseNamespace = baseResolution == null ? null : baseResolution.getModel().getEngine().getId();
        IV8Project sourceProject = EdtAccess.projects().getV8ProjectManager().getProject(source);
        String sourceBaseNamespace = CloneProjects.sourceBaseNamespace(
            sourceProject instanceof IExtensionProject ? ((IExtensionProject)sourceProject).getParentProject() : null,
            target, targetNamespace, baseProject, baseNamespace);
        return new Setup(source, target, sourceModel, model,
            sourceModel.getEngine().getId(), targetNamespace, baseProject != null,
            baseProject == null ? null : baseProject.getName(), baseNamespace, sourceBaseNamespace, sourceFs,
            targetFs, generator);
    }
}
