/**
 * MCP Server for EDT
 * Copyright (C) 2026 Diversus23 (https://github.com/Diversus23)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.eclipse.core.resources.IProject;

import com.ditrix.edt.mcp.server.host.Log;
import com._1c.g5.v8.dt.core.platform.IExtensionProject;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;

/** Open extension projects that belong to the launch configuration. */
public final class LaunchExtensionProjects
{
    private LaunchExtensionProjects() { }

    /**
     * Returns the launch's project followed by every open extension project whose
     * parent configuration project is the launch's project. Order is preserved
     * and duplicates removed; the launch project is always first.
     *
     * <p>Extensions are discovered via {@link IV8ProjectManager} —
     * {@link IExtensionProject#getParentProject()} links an extension back to the
     * configuration project it extends. When the project manager is unavailable
     * (headless tests, early startup) the list degrades gracefully to just the
     * launch project, so the build wait is still performed for it.
     */
    static List<IProject> collectLaunchAndExtensionProjects(IProject launchProject)
    {
        Set<IProject> projects = new LinkedHashSet<>();
        projects.add(launchProject);

        var services = EdtAccess.projects();
        IV8ProjectManager projectManager = services == null ? null : services.getV8ProjectManager();
        if (projectManager == null)
        {
            return new ArrayList<>(projects);
        }
        try
        {
            Collection<IExtensionProject> extensions =
                projectManager.getProjects(IExtensionProject.class);
            if (extensions != null)
            {
                for (IExtensionProject extension : extensions)
                {
                    IProject extProject = matchingOpenExtensionProject(extension, launchProject);
                    if (extProject != null)
                    {
                        projects.add(extProject);
                    }
                }
            }
        }
        catch (RuntimeException e)
        {
            // Discovery is best-effort: a failure here must not abort the launch.
            // The workspace-wide build join already drained the extension build; // NOSONAR explanatory comment, not commented-out code
            // we just skip the per-extension derived-data wait.
            Log.error("Error collecting extension projects for " //$NON-NLS-1$
                + launchProject.getName(), e);
        }
        return new ArrayList<>(projects);
    }

    /**
     * Returns {@code extension}'s underlying project when it is a non-{@code null}
     * extension whose {@link IExtensionProject#getParentProject() parent} is
     * {@code launchProject} and whose project exists and is open; otherwise
     * {@code null} (the extension is skipped): a stale record whose project is gone or closed
     * is not an extension of anything.
     */
    public static IProject matchingOpenExtensionProject(IExtensionProject extension,
            IProject launchProject)
    {
        if (extension == null)
        {
            return null;
        }
        IProject parent = extension.getParentProject();
        if (!launchProject.equals(parent))
        {
            return null;
        }
        IProject extProject = extension.getProject();
        if (extProject != null && extProject.exists() && extProject.isOpen())
        {
            return extProject;
        }
        return null;
    }
}
