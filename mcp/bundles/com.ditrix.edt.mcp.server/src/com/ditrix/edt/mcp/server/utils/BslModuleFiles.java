/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.BslModuleUtils.SOURCE_FOLDER;
import static com.ditrix.edt.mcp.server.utils.BslPathLookup.resolveIgnoringCase;

import java.io.File;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.Path;

public final class BslModuleFiles
{
    private BslModuleFiles()
    {
    }

    /**
     * Resolves a module path (relative to the project's source folder) to an IFile.
     * Centralizes the source-folder assumption that every module tool previously
     * inlined as {@code project.getFile(new Path("src").append(path))}.
     * <p>
     * Resolution tries {@link BslModuleUtils#SOURCE_FOLDER} ({@code src/}) first - the EDT
     * convention - and, only if nothing exists there, falls back to scanning the
     * project's other top-level folders, so a project laid out under a non-standard
     * source folder still resolves. When the module is found nowhere, the
     * conventional {@code src/} handle is returned so the caller's own
     * "file not found" message points at the expected location.
     * <p>
     * The returned file is NOT guaranteed to exist; each caller keeps its own
     * existence check and tool-specific error message.
     *
     * Exact paths are preferred across all source folders. After exact misses, each
     * segment is matched against real resource names, preferring an exact name over
     * a unique case-insensitive match. Ambiguity and unreadable resource trees are
     * refused before a write can mistake an existing module for a new file.
     *
     * @param project    the EDT project
     * @param modulePath path from the source folder, e.g.
     *                   "CommonModules/MyModule/Module.bsl" (no leading "src/")
     * @return the resolved IFile (may not exist)
     * @throws IllegalArgumentException if case-insensitive lookup is ambiguous
     * @throws IllegalStateException if the resource tree cannot be read
     */
    public static IFile resolveModuleFile(IProject project, String modulePath)
    {
        if (modulePath == null || modulePath.isEmpty())
        {
            return null;
        }
        String problem = modulePathProblem(modulePath, "modulePath"); //$NON-NLS-1$
        if (problem != null)
        {
            throw Refusals.argument(problem + ": '" + modulePath + "'. Use list_modules to select a module."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        // Debugger calls may omit the project. A supplied project always scopes the lookup,
        // including when several projects map the same physical file.
        if (looksLikeAbsolutePath(modulePath))
        {
            IFile[] files = ResourcesPlugin.getWorkspace().getRoot()
                .findFilesForLocationURI(new File(modulePath).toURI());
            return moduleInProject(project, files);
        }
        if (project == null)
        {
            return null;
        }
        IFile inSourceFolder = project.getFile(new Path(SOURCE_FOLDER).append(modulePath));
        if (inSourceFolder.exists())
        {
            return inSourceFolder;
        }
        return resolveAlternative(project, modulePath, inSourceFolder);
    }

    private static IFile resolveAlternative(IProject project, String modulePath, IFile inSourceFolder)
    {
        try
        {
            IResource[] sourceFolders = project.members();
            IFile exact = exactAlternative(sourceFolders, modulePath);
            if (exact != null)
            {
                return exact;
            }
            IFile resolved = resolveIgnoringCase(project, sourceFolders, modulePath);
            return resolved == null ? inSourceFolder : resolved;
        }
        catch (CoreException e)
        {
            throw Refusals.state("Cannot resolve modulePath '" + modulePath //$NON-NLS-1$
                + "': project resources could not be read. Open and refresh the project in EDT, " //$NON-NLS-1$
                + "then use list_modules and retry. Details: " + e.getMessage()); //$NON-NLS-1$
        }
    }

    private static IFile exactAlternative(IResource[] sourceFolders, String modulePath)
    {
        for (IResource member : sourceFolders)
        {
            if (member.getType() == IResource.FOLDER && !SOURCE_FOLDER.equals(member.getName()))
            {
                IFile candidate = ((IFolder) member).getFile(new Path(modulePath));
                if (candidate.exists())
                {
                    return candidate;
                }
            }
        }
        return null;
    }

    /**
     * Returns a module's canonical path relative to its source root, including
     * nonstandard source folders accepted by {@link #resolveModuleFile}.
     *
     * @param file the resolved workspace file
     * @return the project-relative path without its first (source-root) segment
     */
    public static String sourceRelativePath(IFile file)
    {
        return file.getProjectRelativePath().removeFirstSegments(1).toString();
    }

    /**
     * Heuristic: a string is treated as an absolute filesystem path if it starts
     * with a slash, a backslash, or matches a Windows drive prefix like {@code C:}.
     * Used by {@link #resolveModuleFile(IProject, String)} to accept both
     * src/-relative and absolute module paths.
     *
     * @param s the candidate path
     * @return true if it looks like an absolute path
     */
    public static boolean looksLikeAbsolutePath(String s)
    {
        if (s == null || s.isEmpty())
        {
            return false;
        }
        char c0 = s.charAt(0);
        if (c0 == '/' || c0 == '\\')
        {
            return true;
        }
        return s.length() >= 2 && s.charAt(1) == ':';
    }

    /**
     * Extracts module path from EMF URI (removes /src/ prefix).
     *
     * @param path URI path string
     * @return module path relative to src/
     */
    public static String extractModulePath(String path)
    {
        if (path == null)
        {
            return "Unknown module"; //$NON-NLS-1$
        }

        String marker = "/" + SOURCE_FOLDER + "/"; //$NON-NLS-1$ //$NON-NLS-2$
        int srcIdx = path.indexOf(marker);
        if (srcIdx >= 0)
        {
            return path.substring(srcIdx + marker.length());
        }

        return path;
    }

    /**
     * Read-only lookup: a module, or a saved text template in the shape search_in_code returns
     * ({@link TextTemplateSearch#isTemplate}), which its documentation names a valid modulePath.
     */
    public static IFile resolveReadableFile(IProject project, String modulePath)
    {
        if (project != null && modulePath != null && !modulePath.contains("..") //$NON-NLS-1$
            && TextTemplateSearch.isTemplate(modulePath))
        {
            return project.getFile(new Path(SOURCE_FOLDER).append(modulePath));
        }
        return resolveModuleFile(project, modulePath);
    }

    /** Validate before Eclipse normalizes the path or any workspace lookup runs. */
    public static String modulePathProblem(String modulePath, String parameter)
    {
        if (modulePath.contains("..")) //$NON-NLS-1$
        {
            return parameter + " must not contain '..'"; //$NON-NLS-1$
        }
        if (!modulePath.toLowerCase(java.util.Locale.ROOT).endsWith(".bsl")) //$NON-NLS-1$
        {
            return parameter + " accepts only .bsl module files"; //$NON-NLS-1$
        }
        return null;
    }

    /** The workspace file at an absolute path in any project; only to name its owner in a refusal. */
    public static IFile workspaceFileAt(String modulePath)
    {
        if (modulePath == null || !looksLikeAbsolutePath(modulePath))
        {
            return null;
        }
        IFile[] files = ResourcesPlugin.getWorkspace().getRoot()
            .findFilesForLocationURI(new File(modulePath).toURI());
        return files.length > 0 ? files[0] : null;
    }

    static IFile moduleInProject(IProject project, IFile[] files)
    {
        for (IFile file : files)
        {
            if (project == null || project.equals(file.getProject()))
            {
                return file;
            }
        }
        return null;
    }

    /** Actionable refusal when an absolute path has no workspace resource in the requested project. */
    public static String missingModule(String modulePath)
    {
        return "Module '" + modulePath + "' not found in this project. Use list_modules."; //$NON-NLS-1$ //$NON-NLS-2$
    }
}
