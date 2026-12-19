/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;

import org.eclipse.core.resources.IContainer;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.IStatus;

/** Shared destination validation for new projects and CLI imports. */
public final class ProjectLocation
{
    private static final String LOCATION = "location '"; //$NON-NLS-1$

    /** Answer key saying where a project folder lies, by {@link #placement(IPath)}. */
    public static final String KEY_PLACEMENT = "placement"; //$NON-NLS-1$
    public static final String PLACEMENT_WORKSPACE = "workspace"; //$NON-NLS-1$
    public static final String PLACEMENT_EXTERNAL = "external"; //$NON-NLS-1$

    public static final String PARAM_DESCRIPTION =
        "Absolute project folder. Default: <workspace>/<projectName>."; //$NON-NLS-1$
    public static final String IMPORT_PARAM_DESCRIPTION =
        PARAM_DESCRIPTION + " Its last folder is the project name."; //$NON-NLS-1$

    private ProjectLocation()
    {
    }

    /** Parses a supplied absolute folder. Null selects the default. */
    public static Path parse(String value)
    {
        if (value == null)
        {
            return null;
        }
        Path folder;
        try
        {
            folder = Path.of(value);
        }
        catch (InvalidPathException e)
        {
            throw new IllegalArgumentException("Invalid location '" + value + "'. Pass an absolute folder path.", e); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (!folder.isAbsolute())
        {
            throw new IllegalArgumentException(LOCATION + value + "' must be an absolute folder path."); //$NON-NLS-1$
        }
        return WorkspacePaths.requireAllowed(folder.normalize(), "location"); //$NON-NLS-1$
    }

    /** EDT's path-based CLI import uses the last folder as the project name. */
    public static String importProjectName(Path location, String requestedName)
    {
        if (location == null)
        {
            return requestedName;
        }
        Path last = location.getFileName();
        if (last == null)
        {
            throw new IllegalArgumentException(LOCATION + location
                + "' needs a last folder matching projectName. Pass a folder below the filesystem root."); //$NON-NLS-1$
        }
        String name = last.toString();
        if (requestedName != null && !requestedName.equals(name))
        {
            throw new IllegalArgumentException("projectName '" + requestedName + "' differs from the last folder '" //$NON-NLS-1$ //$NON-NLS-2$
                + name + "' of location '" + location + "'. Make projectName and the last folder equal."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return name;
    }

    /** Resolves the destination for checks and messages, preserving the default EDT location. */
    public static Path effectiveFolder(String projectName, Path location)
    {
        return location == null ? WorkspacePaths.defaultProjectFolder(projectName) : location;
    }

    /** Returns the workspace or filesystem refusal for an explicit destination. */
    public static String validate(String projectName, Path location)
    {
        IWorkspace workspace = ResourcesPlugin.getWorkspace();
        IProject project = workspace.getRoot().getProject(projectName);
        IStatus status = workspace.validateProjectLocation(project,
            org.eclipse.core.runtime.Path.fromOSString(location.toString()));
        if (!status.isOK())
        {
            return "Invalid location '" + location + "'. " //$NON-NLS-1$ //$NON-NLS-2$
                + WorkspacePaths.withoutWorkspaceLocation(status.getMessage(), workspace.getRoot().getLocation())
                + " Choose another location."; //$NON-NLS-1$
        }
        Path root = WorkspacePaths.localPath(workspace.getRoot().getLocation());
        // Eclipse can accept deeply nested locations. Keep project folders disjoint.
        if (root != null && WorkspacePaths.contains(root, location) && !root.resolve(projectName).equals(location))
        {
            return LOCATION + location + "' is nested in the workspace. Use the default project folder " //$NON-NLS-1$
                + "or choose a folder outside the workspace."; //$NON-NLS-1$
        }
        for (IProject existing : workspace.getRoot().getProjects(IContainer.INCLUDE_HIDDEN))
        {
            Path folder = WorkspacePaths.localPath(existing.getLocation());
            if (folder != null && WorkspacePaths.realOverlap(folder, location))
            {
                return LOCATION + location + "' overlaps the folder of project '" + existing.getName() //$NON-NLS-1$
                    + "'. Choose another location."; //$NON-NLS-1$
            }
        }
        return directoryProblem(location);
    }

    /** An explicit destination may be missing or an empty directory. */
    public static String directoryProblem(Path location)
    {
        String alternative = " Choose a new or empty folder."; //$NON-NLS-1$
        try
        {
            if (Files.notExists(location, LinkOption.NOFOLLOW_LINKS))
            {
                return null;
            }
            if (!Files.isDirectory(location, LinkOption.NOFOLLOW_LINKS))
            {
                return LOCATION + location + "' exists or cannot be verified as a directory." + alternative; //$NON-NLS-1$
            }
            try (var entries = Files.newDirectoryStream(location))
            {
                return entries.iterator().hasNext()
                    ? LOCATION + location + "' is a non-empty directory." + alternative : null; //$NON-NLS-1$
            }
        }
        catch (IOException | RuntimeException e)
        {
            return "Could not check location '" + location + "'. Check that it is accessible." + alternative; //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    /** Reads the actual folder; answers report it only through {@link #placement(IPath)}. */
    public static IPath actual(IProject project)
    {
        return project != null && project.exists() ? project.getLocation() : null;
    }

    /** {@value #PLACEMENT_WORKSPACE} when the project folder lies in the workspace folder, else {@value #PLACEMENT_EXTERNAL}. */
    public static String placement(IPath actual)
    {
        return actual != null && WorkspacePaths.isOutsideWorkspace(WorkspacePaths.localPath(actual))
            ? PLACEMENT_EXTERNAL : PLACEMENT_WORKSPACE;
    }

    /** Returns the deletion requirement when the observed location is outside the workspace. */
    public static String externalDeleteAdvice(IPath actual)
    {
        return actual != null && WorkspacePaths.isOutsideWorkspace(WorkspacePaths.localPath(actual))
            ? "delete_project requires deleteExternalContent=true to erase this folder." : ""; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** Invokes the CLI overload for the requested destination. */
    public static void importXml(Object api, Path source, String name, Path location, String version,
        String baseProjectName) throws ReflectiveOperationException
    {
        Method method = api.getClass().getMethod("importProject", //$NON-NLS-1$
            Path.class, location == null ? String.class : Path.class, String.class, String.class);
        method.invoke(api, source, location == null ? name : location, version, baseProjectName);
    }
}
