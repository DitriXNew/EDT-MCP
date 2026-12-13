/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.fileexport;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.core.resources.IProject;

import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com._1c.g5.v8.dt.core.platform.IConfigurationProject;
import com._1c.g5.v8.dt.core.platform.IExtensionProject;
import com._1c.g5.v8.dt.core.platform.IV8Project;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import com.ditrix.edt.mcp.server.utils.ConfigurationFileExportSupport;
import com.ditrix.edt.mcp.server.utils.ProjectContext;

/** Resolves configuration and extension projects for a binary dump. */
final class FileExportTargets
{
    private FileExportTargets()
    {
    }

    /**
     * Resolves what is exported: the configuration project the application belongs to, the
     * extension name (for an extension), and the project whose equality with the infobase decides
     * whether the dump is stale.
     *
     * @param projectName the caller's project
     * @param requestedExtension the caller's extensionName, or {@code null}
     * @return the target, or one carrying the refusal
     */
    static Target resolveTarget(String projectName, String requestedExtension)
    {
        ProjectContext ctx = ProjectContext.of(projectName);
        if (!ctx.exists())
        {
            return Target.failed(ProjectContext.notFoundMessage(projectName));
        }
        if (!ctx.isOpen())
        {
            return Target.failed("Project is closed: " + projectName //$NON-NLS-1$
                + ". Open it in EDT, then retry."); //$NON-NLS-1$
        }
        IV8ProjectManager v8Projects = EdtAccess.projects().getV8ProjectManager();
        if (v8Projects == null)
        {
            return Target.failed("EDT's project manager is not available yet; retry once EDT " //$NON-NLS-1$
                + "has finished starting."); //$NON-NLS-1$
        }
        return resolveProject(ctx.project(), projectName, requestedExtension, v8Projects);
    }

    private static Target resolveProject(IProject project, String projectName, String requestedExtension,
        IV8ProjectManager v8Projects)
    {
        IV8Project v8Project = v8Projects.getProject(project);
        if (v8Project instanceof IExtensionProject)
        {
            return extensionProjectTarget(project, (IExtensionProject)v8Project, requestedExtension);
        }
        if (!(v8Project instanceof IConfigurationProject))
        {
            return Target.failed("Project '" + projectName + "' is not a configuration or " //$NON-NLS-1$ //$NON-NLS-2$
                + "extension project. " + FileExport.NAME + " dumps a configuration (.cf) or an extension " //$NON-NLS-1$ //$NON-NLS-2$
                + "(.cfe) from an application's infobase; list_projects shows each project's kind."); //$NON-NLS-1$
        }
        return matchRequestedExtension(requestedExtension, v8Projects, project);
    }

    private static Target matchRequestedExtension(String requestedExtension, IV8ProjectManager v8Projects,
        IProject project)
    {
        if (requestedExtension == null)
        {
            return new Target(project, null, project, null);
        }
        List<ExtensionCandidate> candidates = new ArrayList<>();
        for (IExtensionProject candidate : v8Projects.getProjects(IExtensionProject.class))
        {
            IProject candidateProject = candidate.getProject();
            if (project.equals(candidate.getParentProject()) && candidateProject != null
                && candidateProject.isOpen())
            {
                candidates.add(new ExtensionCandidate(candidateProject,
                    ConfigurationFileExportSupport.configurationName(candidateProject, candidate)));
            }
        }
        return matchExtension(project, candidates, requestedExtension);
    }

    /**
     * Picks the extension {@code requested} names among the configuration's extension projects.
     * The infobase knows an extension by its configuration name; the EDT project name is accepted
     * as a fallback, since callers often pass it. An unmatched name goes to the Designer as given.
     *
     * @param configurationProject the configuration project
     * @param candidates its open extension projects
     * @param requested the caller's extensionName
     * @return the target; its extension name is always the configuration name when one matched
     */
    static Target matchExtension(IProject configurationProject, List<ExtensionCandidate> candidates,
        String requested)
    {
        ExtensionCandidate byProjectName = null;
        ExtensionCandidate unresolvedByProjectName = null;
        for (ExtensionCandidate candidate : candidates)
        {
            String name = candidate.configurationName();
            if (name == null)
            {
                if (candidate.project().getName().equalsIgnoreCase(requested))
                {
                    unresolvedByProjectName = candidate;
                }
                continue;
            }
            if (name.equalsIgnoreCase(requested))
            {
                return new Target(configurationProject, name, candidate.project(), null);
            }
            if (candidate.project().getName().equalsIgnoreCase(requested))
            {
                byProjectName = candidate;
            }
        }
        if (byProjectName != null)
        {
            return new Target(configurationProject, byProjectName.configurationName(),
                byProjectName.project(), null);
        }
        if (unresolvedByProjectName != null)
        {
            return Target.failed("Extension project '" + unresolvedByProjectName.project().getName() //$NON-NLS-1$
                + "' is not loaded yet, so the configuration name the infobase knows it by is unknown. " //$NON-NLS-1$
                + "Nothing was exported. Wait for the project with wait_for_project_ready, then retry."); //$NON-NLS-1$
        }
        return new Target(configurationProject, requested, null, null);
    }

    private static Target extensionProjectTarget(IProject project, IExtensionProject extension,
        String requestedExtension)
    {
        IProject base = extension.getParentProject();
        if (base == null || !base.exists() || !base.isOpen())
        {
            return Target.failed("Extension project '" + project.getName() + "' has no open base " //$NON-NLS-1$ //$NON-NLS-2$
                + "configuration project, and the infobase belongs to that project's application. " //$NON-NLS-1$
                + "Open or link the base project, then retry."); //$NON-NLS-1$
        }
        String name = ConfigurationFileExportSupport.configurationName(project, extension);
        if (name == null)
        {
            return Target.failed("The extension name of project '" + project.getName() //$NON-NLS-1$
                + "' could not be read - its model is not ready. Wait until list_projects shows " //$NON-NLS-1$
                + "it ready, or pass projectName='" + base.getName() //$NON-NLS-1$
                + "' with extensionName set to the extension's name."); //$NON-NLS-1$
        }
        if (requestedExtension != null && !requestedExtension.equalsIgnoreCase(name)
            && !requestedExtension.equalsIgnoreCase(project.getName()))
        {
            return Target.failed("projectName '" + project.getName() + "' is the project of " //$NON-NLS-1$ //$NON-NLS-2$
                + "extension '" + name + "', but extensionName is '" + requestedExtension //$NON-NLS-1$ //$NON-NLS-2$
                + "'. Omit extensionName, or pass projectName='" + base.getName() //$NON-NLS-1$
                + "' to export another extension of that configuration."); //$NON-NLS-1$
        }
        return new Target(base, name, project, null);
    }

    /**
     * An open extension project of the configuration being exported.
     *
     * @param project the extension project
     * @param configurationName its configuration's name, or {@code null} when its model is not ready
     */
    record ExtensionCandidate(IProject project, String configurationName)
    {
    }

    /** What is exported and against which project its staleness is judged. */
    static final class Target
    {
        final IProject configurationProject;
        final String extensionName;
        /** The project the dump corresponds to; {@code null} for an extension with no project. */
        final IProject syncProject;
        final String error;

        Target(IProject configurationProject, String extensionName, IProject syncProject, String error)
        {
            this.configurationProject = configurationProject;
            this.extensionName = extensionName;
            this.syncProject = syncProject;
            this.error = error;
        }

        static Target failed(String message)
        {
            return new Target(null, null, null, message);
        }
    }
}
