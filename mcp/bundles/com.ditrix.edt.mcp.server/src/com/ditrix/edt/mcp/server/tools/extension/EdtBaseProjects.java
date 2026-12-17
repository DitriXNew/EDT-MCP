// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.extension;

import static com.ditrix.edt.mcp.server.tools.extension.BaseProjectChange.BASE_DISCOVERY_HINT;

import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import com._1c.g5.v8.dt.core.platform.IConfigurationProject;
import com._1c.g5.v8.dt.core.platform.IDependentProject;
import com._1c.g5.v8.dt.core.platform.IExtensionProject;
import com._1c.g5.v8.dt.core.platform.IV8Project;
import com.ditrix.edt.mcp.server.host.HostKind;
import com.ditrix.edt.mcp.server.utils.ApplicationSupport;
import com.ditrix.edt.mcp.server.utils.BmModelResolver;
import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com.ditrix.edt.mcp.server.utils.ExtensionOriginUtils;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.utils.ProjectImportValidation;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker;
import com.ditrix.edt.mcp.server.utils.UnsavedModelContexts;
import com.ditrix.edt.mcp.server.utils.WorkspacePaths;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.Path;

final class EdtBaseProjects implements BaseProjects
{
    private static final Path MANIFEST_PATH = new Path("DT-INF/PROJECT.PMF"); //$NON-NLS-1$

    /** The refusal for a base project that does not exist (the generic "Project not found" does not say which). */
    static String baseNotFoundMessage(String base)
    {
        return "Base project '" + base + "' not found" + BASE_DISCOVERY_HINT; //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Override
    public String servicesRefusal()
    {
        EdtAccess.Projects activator = EdtAccess.projects();
        if (activator == null || activator.getExtensionProjectManager() == null
            || activator.getV8ProjectManager() == null || activator.getDtProjectManager() == null
            || activator.getWorkspaceOrchestrator() == null || activator.getServicesOrchestrator() == null
            || activator.getDtProjectLifecycleBootstrap() == null)
        {
            return "EDT project services are unavailable; retry once EDT has started."; //$NON-NLS-1$
        }
        return null;
    }

    @Override
    public String extensionRefusal(String project)
    {
        ProjectContext context = ProjectContext.of(project);
        if (!context.exists())
        {
            return ProjectContext.notFoundMessage(project);
        }
        if (!context.isOpen())
        {
            return "Project '" + project + "' is closed. Open it in EDT first."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        IProject handle = context.project();
        if (ExtensionOriginUtils.isClassificationUnknown(handle))
        {
            return "Cannot classify '" + project + "' (EDT may still be loading it). Retry when list_projects " //$NON-NLS-1$ //$NON-NLS-2$
                + "shows it ready."; //$NON-NLS-1$
        }
        if (ExtensionOriginUtils.isExternalObjectsProject(handle))
        {
            return "'" + project + "' is an external-objects project; this tool changes the base of extension " //$NON-NLS-1$ //$NON-NLS-2$
                + "projects only."; //$NON-NLS-1$
        }
        IV8Project v8 = ExtensionOriginUtils.resolveV8Project(handle);
        if (v8 instanceof IExtensionProject)
        {
            return null;
        }
        if (v8 == null)
        {
            return "EDT has not loaded '" + project + "' yet; retry when list_projects shows it ready."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        return "'" + project + "' is a configuration project; only an extension has a base project. Pass the " //$NON-NLS-1$ //$NON-NLS-2$
            + "extension (list_projects)."; //$NON-NLS-1$
    }

    @Override
    public String baseRefusal(String base)
    {
        if (WorkspacePaths.projectNameProblem(base) != null || !ProjectContext.of(base).exists())
        {
            return baseNotFoundMessage(base);
        }
        AtomicReference<IProject> resolved = new AtomicReference<>();
        String refusal = ProjectImportValidation.validateConfigurationBase(base, "extension", resolved); //$NON-NLS-1$
        if (refusal != null)
        {
            return refusal;
        }
        if (!(ExtensionOriginUtils.resolveV8Project(resolved.get()) instanceof IConfigurationProject))
        {
            return "Base project '" + base + "' is not loaded yet; retry when list_projects shows it ready."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        return null;
    }

    @Override
    public BaseReading runtimeBase(String extension)
    {
        try
        {
            IV8Project v8 = ExtensionOriginUtils.resolveV8Project(ProjectContext.of(extension).project());
            if (!(v8 instanceof IDependentProject))
            {
                // Not loaded (it is restarting), or not what was checked: EDT was not asked about a base.
                return BaseReading.unavailable(v8 == null ? "EDT has not loaded the project" //$NON-NLS-1$
                    : "EDT does not see the project as an extension"); //$NON-NLS-1$
            }
            IProject parent = ((IDependentProject)v8).getParentProject();
            return BaseReading.of(parent == null ? null : parent.getName());
        }
        catch (RuntimeException e)
        {
            return BaseReading.unavailable(PlatformFailures.describe(e));
        }
    }

    @Override
    public BaseReading declaredBase(String extension)
    {
        ExtensionOriginUtils.DeclaredBase read;
        try
        {
            // By EDT's own rules of a valid manifest: what EDT loaded must not be "unreadable" here.
            read = ExtensionOriginUtils.readDeclaredBaseAsEdt(ProjectContext.of(extension).project());
        }
        catch (RuntimeException e)
        {
            return BaseReading.unavailable(PlatformFailures.describe(e));
        }
        switch (read.state())
        {
        case DECLARED:
            return BaseReading.of(read.name());
        case NONE:
            return BaseReading.of(null);
        case UNREADABLE:
        default:
            return BaseReading.unavailable("the manifest is missing, malformed or being rewritten"); //$NON-NLS-1$
        }
    }

    @Override
    public byte[] manifestBytes(String extension)
    {
        try
        {
            IFile file = ProjectContext.of(extension).project().getFile(MANIFEST_PATH);
            java.nio.file.Path location = file.getLocation() == null ? null : file.getLocation().toFile().toPath();
            return location == null || !Files.isRegularFile(location) ? null : Files.readAllBytes(location);
        }
        catch (IOException | RuntimeException e)
        {
            return null; // NOSONAR null = missing or unreadable, distinct from an empty file
        }
    }

    @Override
    public String notReadyRefusal(String extension, String base)
    {
        return ApplicationSupport.notReadyRefusal(extension, base, ProjectStateChecker::strictWriteErrorOrNull);
    }

    @Override
    public String unsavedRefusal(String extension)
    {
        if (HostKind.current() != HostKind.WINDOWED)
        {
            return null;
        }
        String unverified = "Could not verify unsaved editor changes in '" + extension //$NON-NLS-1$
            + "'. Retry once the project finishes loading; if it keeps failing, check get_server_status."; //$NON-NLS-1$
        try
        {
            UnsavedModelContexts.Result inspected = UnsavedModelContexts.inspect(
                List.of(ProjectContext.of(extension).project()), project -> {
                    BmModelResolver.Resolution resolution = BmModelResolver.resolve(project);
                    return resolution.isAvailable() ? resolution.getModel() : null;
                });
            if (!inspected.isVerified())
            {
                return unverified;
            }
            if (!inspected.dirtyProjects().isEmpty())
            {
                return "Open EDT editors have unsaved changes in '" + extension + "'; the restart after a base " //$NON-NLS-1$ //$NON-NLS-2$
                    + "change would discard them. Save or discard them, then retry."; //$NON-NLS-1$
            }
            return null;
        }
        catch (RuntimeException e)
        {
            return unverified;
        }
    }

}
