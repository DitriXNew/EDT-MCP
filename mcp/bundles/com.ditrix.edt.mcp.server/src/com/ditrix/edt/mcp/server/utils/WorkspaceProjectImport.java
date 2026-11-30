/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IProjectDescription;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.IProgressMonitor;

/**
 * Registers an existing project folder in the workspace in place - the "Import existing projects
 * into workspace" mechanics shared by the startup importer ({@code EDT_MCP_IMPORT_PROJECTS}) and
 * {@code import_existing_project}.
 *
 * <p>The project lives where it is (a git checkout, say): nothing is copied, moved or deleted.
 */
public final class WorkspaceProjectImport
{
    private WorkspaceProjectImport()
    {
    }

    /** The outcome of {@link #register}. */
    public static final class Result
    {
        private final IProject project;
        private final boolean created;

        Result(IProject project, boolean created)
        {
            this.project = project;
            this.created = created;
        }

        /** @return the workspace project, open when {@link #register} returned */
        public IProject project()
        {
            return project;
        }

        /** @return {@code true} when this call created the project, {@code false} when it already existed */
        public boolean created()
        {
            return created;
        }
    }

    /**
     * @param projectDir a project folder
     * @return the path of its {@code .project} descriptor
     */
    public static IPath descriptorOf(IPath projectDir)
    {
        return projectDir.append(IProjectDescription.DESCRIPTION_FILE_NAME);
    }

    /**
     * Loads the folder's {@code .project}, creates the project at that external location unless a
     * project of that name exists, and opens it. Callers run it inside
     * {@code workspace.run(..., IWorkspace.AVOID_UPDATE, ...)} so one batch yields one build/start
     * pass.
     *
     * @param workspace the workspace
     * @param projectDir the folder holding {@code .project}
     * @param monitor the progress monitor, may be {@code null}
     * @return the project and whether this call created it
     * @throws CoreException when the descriptor cannot be loaded or the platform refuses to create or open
     */
    public static Result register(IWorkspace workspace, IPath projectDir, IProgressMonitor monitor)
        throws CoreException
    {
        IProjectDescription description = workspace.loadProjectDescription(descriptorOf(projectDir));
        IProject project = workspace.getRoot().getProject(description.getName());
        boolean created = !project.exists();
        if (created)
        {
            // External location: the project lives outside the workspace (a git checkout).
            description.setLocation(projectDir);
            project.create(description, monitor);
        }
        if (!project.isOpen())
        {
            project.open(monitor);
        }
        return new Result(project, created);
    }
}
