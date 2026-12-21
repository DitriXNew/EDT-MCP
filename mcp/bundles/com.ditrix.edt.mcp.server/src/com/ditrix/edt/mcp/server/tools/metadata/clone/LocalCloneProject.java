/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.metadata.clone;

import static com.ditrix.edt.mcp.server.tools.impl.CloneMetadataObjectTool.NAME;

import java.util.List;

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
import com.ditrix.edt.mcp.server.utils.MetadataCloneEditors;
import com.google.gson.JsonObject;

import org.eclipse.core.resources.IProject;

public final class LocalCloneProject
{
    private LocalCloneProject() { }

    /**
     * The object a local clone copies, the name of its copy and the members it transfers.
     *
     * @param fqn the source object's FQN
     * @param newName the copy's name, or {@code null} for EDT's automatic name
     * @param transfer the members to transfer with the copy
     */
    public record CloneSubject(String fqn, String newName, List<JsonObject> transfer)
    {
    }

    public static String execute(IProject project, String projectName, CloneSubject subject, boolean confirm,
        String expectedHash, CloneCallEvidence evidence) throws Exception
    {
        boolean extensionProject =
            EdtAccess.projects().getV8ProjectManager().getProject(project) instanceof IExtensionProject;
        BmModelResolver.Resolution resolution = BmModelResolver.resolve(project);
        if (!resolution.isAvailable())
        {
            return ToolResult.error(resolution.actionableError(NAME, "Nothing was written.")).toJson();
        }
        IModelObjectCopySupport service = ServiceAccess.get(IModelObjectCopySupport.class);
        IProjectFileSystemSupportProvider provider = ServiceAccess.get(IProjectFileSystemSupportProvider.class);
        ITopObjectFqnGenerator generator = ServiceAccess.get(ITopObjectFqnGenerator.class);
        if (service == null || provider == null || generator == null)
        {
            return ToolResult.error("EDT native metadata-copy/filesystem services are unavailable. "
                + "Wait for the configuration project to load or restart EDT, then preview again.").toJson();
        }
        IBmModel model = resolution.getModel();
        IProjectFileSystemSupport fs = provider.getProjectFileSystemSupport(project);
        if (fs == null)
        {
            return ToolResult.error("Project filesystem is unavailable for '" + projectName
                + "'. Refresh/reopen the configuration and preview again.").toJson();
        }
        MetadataCloneEditors.requireClean(project);
        return prepare(project, projectName, subject, model, fs, generator, extensionProject)
            .run(confirm, expectedHash, evidence);
    }

    private static LocalClone prepare(IProject project, String projectName, CloneSubject subject, IBmModel model,
        IProjectFileSystemSupport fs, ITopObjectFqnGenerator generator, boolean extensionProject)
    {
        // An extension's base configuration is read in the same transaction, by its namespace, like a
        // cross-project clone does: a name taken there is a clash too.
        IProject baseHandle = extensionProject
            ? ((IExtensionProject)EdtAccess.projects().getV8ProjectManager().getProject(project))
                .getParentProject() : null;
        BmModelResolver.Resolution baseResolution = baseHandle == null ? null : BmModelResolver.resolve(baseHandle);
        String baseNamespace = baseResolution != null && baseResolution.isAvailable()
            ? baseResolution.getModel().getEngine().getId() : null;
        String baseName = baseHandle == null ? null : baseHandle.getName();
        return new LocalClone(project, projectName, subject.fqn(), subject.newName(), subject.transfer(), model, fs,
            generator, extensionProject, baseNamespace, baseName);
    }
}
