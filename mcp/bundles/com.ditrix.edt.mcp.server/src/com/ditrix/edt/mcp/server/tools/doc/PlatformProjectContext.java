/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.doc;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.resource.ResourceSet;

import com._1c.g5.v8.dt.bm.xtext.BmAwareResourceSetProvider;
import com._1c.g5.v8.dt.core.platform.IDtProject;
import com._1c.g5.v8.dt.core.platform.IDtProjectManager;
import com._1c.g5.v8.dt.core.platform.IV8Project;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com.ditrix.edt.mcp.server.utils.ProjectContext;

/** Resolves the platform version and project resource set for documentation lookup. */
final class PlatformProjectContext
{
    private PlatformProjectContext()
    {
    }

    /**
     * Gets platform version for a project.
     */
    static Version getProjectVersion(String projectName)
    {
        if (projectName == null || projectName.isEmpty())
        {
            return firstProjectVersion();
        }

        try
        {
            ProjectContext ctx = ProjectContext.of(projectName);
            if (ctx.exists())
            {
                return versionForContext(ctx);
            }
        }
        catch (Exception e)
        {
            Log.error("Error getting project version", e); //$NON-NLS-1$
        }
        return null;
    }

    /**
     * Returns the platform version of the first available project, or {@code null} when
     * there is none. Used as the fallback when no project name is supplied.
     */
    private static Version firstProjectVersion()
    {
        IV8ProjectManager v8pm = EdtAccess.projects().getV8ProjectManager();
        if (v8pm != null)
        {
            java.util.Iterator<IV8Project> it = v8pm.getProjects().iterator();
            if (it.hasNext())
            {
                return it.next().getVersion();
            }
        }
        return null;
    }

    /**
     * Resolves the platform version for an existing project context by walking
     * {@code IProject -> IDtProject -> IV8Project}, returning {@code null} when any link in
     * the chain is unavailable.
     */
    private static Version versionForContext(ProjectContext ctx)
    {
        IProject project = ctx.project();
        IDtProjectManager dtpm = EdtAccess.projects().getDtProjectManager();
        if (dtpm != null)
        {
            IDtProject dtProject = dtpm.getDtProject(project);
            if (dtProject != null)
            {
                IV8ProjectManager v8pm = EdtAccess.projects().getV8ProjectManager();
                if (v8pm != null)
                {
                    IV8Project v8Project = v8pm.getProject(dtProject);
                    if (v8Project != null)
                    {
                        return v8Project.getVersion();
                    }
                }
            }
        }
        return null;
    }

    /**
     * Finds the first non-{@code null} project {@link ResourceSet} (used to resolve proxies),
     * iterating the open V8 projects. Returns {@code null} when no provider / project yields one.
     */
    static ResourceSet findAnyProjectResourceSet()
    {
        // Get ResourceSet for resolving proxies
        ResourceSet resourceSet = null;
        BmAwareResourceSetProvider resourceSetProvider = EdtAccess.projects().getResourceSetProvider();
        IV8ProjectManager v8pm = EdtAccess.projects().getV8ProjectManager();
        if (v8pm != null && resourceSetProvider != null)
        {
            for (IV8Project project : v8pm.getProjects())
            {
                resourceSet = resourceSetProvider.get(project.getProject());
                if (resourceSet != null)
                {
                    break;
                }
            }
        }
        return resourceSet;
    }
}
