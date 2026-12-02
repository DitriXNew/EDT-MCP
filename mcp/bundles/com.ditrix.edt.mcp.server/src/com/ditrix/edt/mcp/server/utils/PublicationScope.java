// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import java.util.LinkedHashSet;
import java.util.Set;

import org.eclipse.core.resources.IProject;

import com.e1c.g5.dt.applications.IApplication;

/**
 * The projects a publication is keyed by in {@link PublicationAdmission}.
 *
 * <p>An infobase belongs to an application, and an application to a project: a configuration, or an extension
 * that has applications of its own. An extension without them publishes into the infobase of its base. So a
 * publication asked for a project is keyed by that project, by the base EDT resolves for it and by the base its
 * manifest declares (the two differ while a base change is being applied), and by the project that owns the
 * application when it is known. A base change reserves the extension and both bases, so the two always meet on
 * a name.
 *
 * <p>Never throws: a project that cannot be read is keyed by its own name only.
 */
public final class PublicationScope
{
    private PublicationScope()
    {
        // Utility
    }

    /**
     * @param project the project a publication was asked for (may be {@code null})
     * @return its name and the names of its bases; empty for {@code null}
     */
    public static Set<String> of(IProject project)
    {
        Set<String> names = new LinkedHashSet<>();
        addWithBases(names, project);
        return names;
    }

    /**
     * @param project the project a publication was asked for (may be {@code null})
     * @param application the application it publishes into (may be {@code null})
     * @return {@link #of(IProject)} of the project and of the project that owns the application
     */
    public static Set<String> of(IProject project, IApplication application)
    {
        Set<String> names = of(project);
        if (application != null)
        {
            try
            {
                addWithBases(names, application.getProject());
            }
            catch (RuntimeException e)
            {
                // The owner is unknown: the asked project still keys the publication.
            }
        }
        return names;
    }

    /**
     * @param projectName the name of the project a publication was asked for (may be {@code null})
     * @return the name and, when the project is open, the names of its bases; empty for a blank name
     */
    public static Set<String> ofName(String projectName)
    {
        Set<String> names = new LinkedHashSet<>();
        if (projectName == null || projectName.isBlank())
        {
            return names;
        }
        names.add(projectName);
        try
        {
            ProjectContext context = ProjectContext.of(projectName);
            if (context.isOpen())
            {
                addWithBases(names, context.project());
            }
        }
        catch (RuntimeException e)
        {
            // No workspace to ask: the name itself still keys the publication.
        }
        return names;
    }

    private static void addWithBases(Set<String> names, IProject project)
    {
        if (project == null)
        {
            return;
        }
        try
        {
            add(names, project.getName());
            IProject base = ExtensionOriginUtils.resolveBaseProject(project);
            add(names, base == null ? null : base.getName());
            add(names, ExtensionOriginUtils.declaredBaseProjectName(project));
        }
        catch (RuntimeException e)
        {
            // What was read so far still keys the publication.
        }
    }

    private static void add(Set<String> names, String name)
    {
        if (name != null && !name.isBlank())
        {
            names.add(name);
        }
    }
}
