/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.core.resources.IContainer;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IProjectDescription;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.IWorkspaceRunnable;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.ISchedulingRule;

import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.ToolResult;

/**
 * Registers an existing project folder in the workspace in place - the "Import existing projects
 * into workspace" mechanics shared by the startup importer ({@code EDT_MCP_IMPORT_PROJECTS}) and
 * {@code import_existing_project}.
 *
 * <p>The project lives where it is (a git checkout, say): nothing is copied, moved or deleted.
 */
public final class WorkspaceProjectImport
{
    private static final String THE_FOLDER = "The folder "; //$NON-NLS-1$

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
        return register(workspace, projectDir, null, monitor);
    }

    /** Thrown by {@link #register(IWorkspace, IPath, String, IProgressMonitor)} before anything is created. */
    public static final class DescriptorChangedException extends CoreException
    {
        private static final long serialVersionUID = 1L;

        DescriptorChangedException(String expected, String found)
        {
            this(".project changed while importing (expected '" + expected + "', found '" + found //$NON-NLS-1$ //$NON-NLS-2$
                + "'); nothing was imported - call again"); //$NON-NLS-1$
        }

        DescriptorChangedException(String message)
        {
            super(Status.error(message));
        }
    }

    /**
     * Like {@link #register(IWorkspace, IPath, IProgressMonitor)}, but binds the registration to the
     * project the caller has inspected: when the reloaded descriptor names another project, nothing is
     * created or opened.
     *
     * @param workspace the workspace
     * @param projectDir the folder holding {@code .project}
     * @param expectedName the project name the caller validated, or {@code null} for no check
     * @param monitor the progress monitor, may be {@code null}
     * @return the project and whether this call created it
     * @throws DescriptorChangedException when {@code .project} now names another project
     * @throws CoreException when the descriptor cannot be loaded or the platform refuses to create or open
     */
    public static Result register(IWorkspace workspace, IPath projectDir, String expectedName,
        IProgressMonitor monitor) throws CoreException
    {
        IProjectDescription description = workspace.loadProjectDescription(descriptorOf(projectDir));
        if (expectedName != null && !expectedName.equals(description.getName()))
        {
            throw new DescriptorChangedException(expectedName, description.getName());
        }
        IProject project = workspace.getRoot().getProject(description.getName());
        boolean created = !project.exists();
        if (!created && expectedName != null && !isLocatedAt(project, projectDir.toFile().toPath()))
        {
            // Another writer took the name after the caller's check; opening it would report the
            // wrong folder as imported.
            throw new DescriptorChangedException("Project '" + description.getName() //$NON-NLS-1$
                + "' appeared in the workspace while importing" //$NON-NLS-1$
                + (project.getLocation() == null ? "" : ", located at " + project.getLocation().toOSString()) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + ", not at " + projectDir.toOSString() + "; nothing was imported - call again"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (created)
        {
            // A folder that is the default place of the project needs no explicit location (as in
            // the Eclipse import wizard); anything else is an external location (a git checkout).
            description.setLocation(isDefaultLocation(workspace, description.getName(), projectDir) ? null
                : projectDir);
            project.create(description, monitor);
        }
        if (!project.isOpen())
        {
            project.open(monitor);
        }
        return new Result(project, created);
    }

    /**
     * @param workspace the workspace
     * @param name the project name
     * @param projectDir a project folder
     * @return whether the folder is {@code <workspace root>/<name>}, the place a project gets by default
     */
    static boolean isDefaultLocation(IWorkspace workspace, String name, IPath projectDir)
    {
        IPath rootLocation = workspace.getRoot().getLocation();
        return rootLocation != null && rootLocation.append(name).equals(projectDir);
    }

    /**
     * Decides before anything is created whether the folder may hold the project: a folder directly
     * in the workspace root under another name, nesting in either direction with the folder of
     * another workspace project, then the platform's own location rules.
     *
     * @param workspace the workspace
     * @param name the project name from {@code .project}
     * @param projectDir the folder holding {@code .project}
     * @return an actionable refusal, or {@code null} when the location is acceptable
     */
    public static String locationProblem(IWorkspace workspace, String name, IPath projectDir)
    {
        IWorkspaceRoot root = workspace.getRoot();
        boolean isDefault = isDefaultLocation(workspace, name, projectDir);
        IPath rootLocation = root.getLocation();
        if (!isDefault && rootLocation != null && projectDir.segmentCount() > 0
            && projectDir.removeLastSegments(1).equals(rootLocation))
        {
            return THE_FOLDER + projectDir.toOSString() + " lies directly in the workspace folder, but the " //$NON-NLS-1$
                + "project is named '" + name + "' in .project: a project there must be named after its folder. " //$NON-NLS-1$ //$NON-NLS-2$
                + "Move the folder out of the workspace folder, then retry."; //$NON-NLS-1$
        }
        for (IProject other : root.getProjects(IContainer.INCLUDE_HIDDEN))
        {
            IPath location = other.getLocation();
            if (location == null || name.equals(other.getName()) || location.equals(projectDir))
            {
                continue;
            }
            if (location.isPrefixOf(projectDir))
            {
                return THE_FOLDER + projectDir.toOSString() + " lies inside the folder " //$NON-NLS-1$
                    + location.toOSString() + " of the workspace project '" + other.getName() //$NON-NLS-1$
                    + "'. Projects must not be nested; import a folder outside it."; //$NON-NLS-1$
            }
            if (projectDir.isPrefixOf(location))
            {
                return THE_FOLDER + projectDir.toOSString() + " contains the workspace project '" //$NON-NLS-1$
                    + other.getName() + "' (" + location.toOSString() //$NON-NLS-1$
                    + "). Projects must not be nested; remove that project first (delete_project with " //$NON-NLS-1$
                    + "deleteContent=false keeps its files), then retry."; //$NON-NLS-1$
            }
        }
        IStatus status = workspace.validateProjectLocation(root.getProject(name), isDefault ? null : projectDir);
        if (status != null && !status.isOK())
        {
            return THE_FOLDER + projectDir.toOSString() + " cannot be the location of project '" + name //$NON-NLS-1$
                + "': " + status.getMessage() + ". Move the project folder elsewhere (a git clone outside the " //$NON-NLS-1$ //$NON-NLS-2$
                + "workspace folder is fine), then retry."; //$NON-NLS-1$
        }
        return null;
    }

    /**
     * @param name the project name from {@code .project}
     * @param projectDir the folder holding {@code .project}
     * @return the refusal from {@link #locationProblem(IWorkspace, String, IPath)} for the live workspace
     */
    public static String locationProblem(String name, Path projectDir)
    {
        return locationProblem(ResourcesPlugin.getWorkspace(), name, IPath.fromOSString(projectDir.toString()));
    }

    /**
     * @param project a workspace project
     * @param folder a folder
     * @return whether the project is located at that folder
     */
    public static boolean isLocatedAt(IProject project, Path folder)
    {
        IPath location = project.getLocation();
        if (location == null)
        {
            return false;
        }
        Path actual = location.toFile().toPath();
        try
        {
            return Files.isSameFile(actual, folder);
        }
        catch (IOException e)
        {
            return actual.toAbsolutePath().normalize().equals(folder.toAbsolutePath().normalize());
        }
    }

    /**
     * @param folder a folder
     * @return the live workspace project (hidden ones included) located at that folder, or {@code null}
     */
    public static IProject projectAt(Path folder)
    {
        for (IProject candidate : ResourcesPlugin.getWorkspace().getRoot().getProjects(IContainer.INCLUDE_HIDDEN))
        {
            if (isLocatedAt(candidate, folder))
            {
                return candidate;
            }
        }
        return null;
    }

    /**
     * A project that declares a base must find that base open in the workspace: EDT cannot start a
     * dependent project without it, and a base imported later does not repair the link.
     *
     * @param folder the inspected folder
     * @return the refusal, or {@code null} when the base declaration is consistent and the base is usable
     */
    public static String baseProjectProblem(ExistingProjectFolder folder)
    {
        String base = folder.baseProject();
        if (folder.kind() == ExistingProjectFolder.Kind.CONFIGURATION && base != null)
        {
            return "The configuration '" + folder.name() + "' declares Base-Project '" + base //$NON-NLS-1$ //$NON-NLS-2$
                + "' in DT-INF/PROJECT.PMF, but a configuration depends on no other project. " //$NON-NLS-1$
                + "Remove Base-Project there, or fix the project kind in .project, then retry."; //$NON-NLS-1$
        }
        if (folder.kind() == ExistingProjectFolder.Kind.EXTENSION && base == null)
        {
            return "The extension '" + folder.name() + "' declares no Base-Project in " //$NON-NLS-1$ //$NON-NLS-2$
                + "DT-INF/PROJECT.PMF: an extension is linked to the configuration it extends. " //$NON-NLS-1$
                + "Add Base-Project there (use list_projects to find the configuration), then retry."; //$NON-NLS-1$
        }
        if (base == null)
        {
            return null;
        }
        boolean present = WorkspacePaths.projectNameProblem(base) == null && ProjectContext.of(base).exists();
        if (!present)
        {
            return "The " + folder.kind().label() + " '" + folder.name() //$NON-NLS-1$ //$NON-NLS-2$
                + "' declares Base-Project '" + base + "' (DT-INF/PROJECT.PMF), which is not in the workspace. " //$NON-NLS-1$ //$NON-NLS-2$
                + "Import the base project '" + base + "' first (import_existing_project on its folder), " //$NON-NLS-1$ //$NON-NLS-2$
                + "then retry."; //$NON-NLS-1$
        }
        return ProjectImportValidation.validateConfigurationBase(base, folder.kind().label(),
            new AtomicReference<>());
    }

    /**
     * Registers the folder in the live workspace as one workspace operation, so one batch yields one
     * build/start pass.
     *
     * @param inspected the folder as the caller inspected and validated it; the folder is inspected again
     *        inside the workspace operation and must still match (name, kind, base project, runtime)
     * @return the registered, open project
     * @throws CoreException when the platform refuses or the project metadata changed
     */
    public static Result registerInWorkspace(ExistingProjectFolder inspected) throws CoreException
    {
        return registerInWorkspace(ResourcesPlugin.getWorkspace(), inspected, WriteStartGate.within(RULE_WAIT_MS));
    }

    /** Bound on the wait of {@code import_existing_project} for the workspace root rule (#1352). */
    static final long RULE_WAIT_MS = 30_000L;

    /**
     * Thrown by {@link #registerInWorkspace} when the workspace root rule was not granted in time (#1352): nothing
     * was created or opened, and this call never will. {@link #answer()} is the tool's error JSON.
     */
    public static final class WorkspaceBusyException extends CoreException
    {
        private static final long serialVersionUID = 1L;

        private final String answer;

        public WorkspaceBusyException(String message, String answer)
        {
            super(Status.error(message));
            this.answer = answer;
        }

        /** @return the error JSON naming the holder, with nothing imported */
        public String answer()
        {
            return answer;
        }
    }

    /**
     * Registers the folder under the root rule. The gate bounds the wait for the rule and admits the registration
     * once, right before the first workspace change; a gate that closes first creates nothing, ever.
     */
    static Result registerInWorkspace(IWorkspace workspace, ExistingProjectFolder inspected, WriteStartGate gate)
        throws CoreException
    {
        Path folder = inspected.path();
        AtomicReference<Result> imported = new AtomicReference<>();
        IWorkspaceRunnable operation = monitor -> {
            ExistingProjectFolder.Inspection fresh = ExistingProjectFolder.inspect(folder);
            if (fresh.error() != null || !inspected.sameInputs(fresh.folder()))
            {
                throw new DescriptorChangedException(".project or DT-INF/PROJECT.PMF in " + folder //$NON-NLS-1$
                    + " changed while importing; nothing was imported - call again"); //$NON-NLS-1$
            }
            String baseProblem = baseProjectProblem(inspected);
            if (baseProblem != null)
            {
                // The base may have been closed or deleted after the caller's check; the dependent
                // project could not start, so nothing is created.
                throw new DescriptorChangedException("The base project changed while importing; nothing was " //$NON-NLS-1$
                    + "imported. " + baseProblem); //$NON-NLS-1$
            }
            if (gate.enter())
            {
                imported.set(register(workspace, IPath.fromOSString(folder.toString()), inspected.name(), monitor));
            }
        };
        ISchedulingRule rule = workspace.getRoot();
        try
        {
            workspace.run(operation, rule, IWorkspace.AVOID_UPDATE, gate.monitor());
        }
        catch (OperationCanceledException e)
        {
            if (gate.entered())
            {
                throw e;
            }
            // Given up while waiting for the rule: workspace.run is synchronous, so nothing runs later.
        }
        if (gate.entered())
        {
            return imported.get();
        }
        gate.giveUp();
        String what = "the workspace root"; //$NON-NLS-1$
        if (gate.expiredBeforeEntry())
        {
            throw new WorkspaceBusyException(gate.refusalMessage(TOOL, what, rule),
                gate.refusal(TOOL, what, rule));
        }
        String interrupted = TOOL + " was interrupted before the import started; nothing was imported. " //$NON-NLS-1$
            + McpConstants.NOTHING_RAN_RETRY_IS_SAFE;
        throw new WorkspaceBusyException(interrupted, ToolResult.error(interrupted).toJson());
    }

    /** The tool this registration answers for. */
    private static final String TOOL = "import_existing_project"; //$NON-NLS-1$
}
