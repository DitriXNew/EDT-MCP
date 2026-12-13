/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.metadata.clone;

import static com.ditrix.edt.mcp.server.tools.impl.CloneMetadataObjectTool.NAME;
import static com.ditrix.edt.mcp.server.tools.metadata.clone.CloneProjects.sourceBaseNamespace;

import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.core.filesystem.IProjectFileSystemSupport;
import com._1c.g5.v8.dt.core.filesystem.IProjectFileSystemSupportProvider;
import com._1c.g5.v8.dt.core.naming.ITopObjectFqnGenerator;
import com._1c.g5.v8.dt.core.platform.IExtensionProject;
import com._1c.g5.v8.dt.md.copy.IModelObjectCopySupport;
import com._1c.g5.wiring.ServiceAccess;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.BmModelResolver;
import com.ditrix.edt.mcp.server.utils.CloneCallEvidence;
import com.ditrix.edt.mcp.server.utils.EdtAccess;

import org.eclipse.core.resources.IProject;

public record CrossCloneProjects(IProject source, IProject target, String projectName, String targetName, String fqn,
    String newName, boolean confirm, String expectedHash, CloneCallEvidence evidence)
{
    /**
     * Issue #933 PR-3: a clone into another project. EDT's own cross-project paste runs the DESTINATION's copier in one
     * destination task; a BM transaction reads every active namespace by URI, so this preview and this write each read
     * the source, the destination and an extension destination's base configuration in ONE transaction of the
     * destination model - no second transaction is opened on this thread. Incoming relations stay in the source.
     */
    public String execute() throws Exception
    {
        com._1c.g5.v8.dt.core.platform.IV8Project destinationProject =
            EdtAccess.projects().getV8ProjectManager().getProject(target);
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
        return prepare(sourceResolution, targetResolution, baseResolution, baseProject, extension);
    }

    private String prepare(
        BmModelResolver.Resolution sourceResolution, BmModelResolver.Resolution targetResolution,
        BmModelResolver.Resolution baseResolution, IProject baseProject, boolean extension) throws Exception
    {
        IProjectFileSystemSupportProvider provider = ServiceAccess.get(IProjectFileSystemSupportProvider.class);
        if (!available(provider))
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
        IBmModel sourceModel = sourceResolution.getModel();
        IBmModel model = targetResolution.getModel();
        String sourceNamespace = sourceModel.getEngine().getId();
        String targetNamespace = model.getEngine().getId();
        String baseNamespace = baseResolution == null ? null : baseResolution.getModel().getEngine().getId();
        String baseName = baseProject == null ? null : baseProject.getName();
        com._1c.g5.v8.dt.core.platform.IV8Project sourceProject =
            EdtAccess.projects().getV8ProjectManager().getProject(source);
        String sourceBaseNamespace = sourceBaseNamespace(sourceProject instanceof IExtensionProject
            ? ((IExtensionProject)sourceProject).getParentProject() : null, target, targetNamespace,
            baseProject, baseNamespace);
        return new CrossClone(source, target, projectName, targetName, fqn, newName, sourceModel, model, sourceFs,
            targetFs, sourceNamespace, targetNamespace, extension, baseName, baseNamespace, sourceBaseNamespace)
            .run(confirm, expectedHash, evidence);
    }

    private static boolean available(IProjectFileSystemSupportProvider provider)
    {
        return ServiceAccess.get(IModelObjectCopySupport.class) != null && provider != null
            && ServiceAccess.get(ITopObjectFqnGenerator.class) != null;
    }
}
