/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.BslModuleUtils.SOURCE_FOLDER;
import static com.ditrix.edt.mcp.server.utils.BslPathLookup.resolveIgnoringCase;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.Path;

public final class BslModuleFiles
{
    private static final String MODULE_PATH = "modulePath"; //$NON-NLS-1$
    private static final String LIST_MODULES_HINT = ". Use list_modules to select a module."; //$NON-NLS-1$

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
     * <p>
     * The path must be relative ({@link PathSpelling#relativeProblem}): it is refused by its spelling before any
     * workspace call. The resolved file must lie physically inside the project
     * ({@link WorkspacePaths#physicallyInside}): a linked folder, or a link or junction leading out of it, is refused.
     *
     * @param project    the EDT project
     * @param modulePath path from the source folder, e.g.
     *                   "CommonModules/MyModule/Module.bsl" (no leading "src/")
     * @return the resolved IFile (may not exist), or {@code null} without a project
     * @throws IllegalArgumentException if the path is not a relative module path, the lookup is ambiguous, or the
     *         file lies outside the project
     * @throws IllegalStateException if the resource tree cannot be read
     */
    public static IFile resolveModuleFile(IProject project, String modulePath)
    {
        return resolveModuleFile(project, modulePath, MODULE_PATH);
    }

    /**
     * {@link #resolveModuleFile(IProject, String)} for the module named by {@code parameter}, so a refusal names
     * the argument that carried the path ({@code fromModulePath}, {@code filePath}).
     */
    public static IFile resolveModuleFile(IProject project, String modulePath, String parameter)
    {
        IFile resolved = resolveByName(project, modulePath, parameter);
        return resolved == null ? null : requireInsideProject(project, resolved, modulePath, parameter);
    }

    /**
     * {@link #resolveModuleFile(IProject, String)} without the physical containment check, for a listing that
     * builds the path from metadata names and reports only that path: the caller checks the folders it lists
     * ({@link WorkspacePaths#leavesProject}) instead of resolving every file's real location.
     */
    public static IFile resolveModuleFileForListing(IProject project, String modulePath)
    {
        return resolveByName(project, modulePath, MODULE_PATH);
    }

    private static IFile resolveByName(IProject project, String modulePath, String parameter)
    {
        if (modulePath == null || modulePath.isEmpty())
        {
            return null;
        }
        String problem = modulePathProblem(modulePath, parameter);
        if (problem != null)
        {
            throw Refusals.argument(problem);
        }
        if (project == null)
        {
            return null;
        }
        IFile inSourceFolder = project.getFile(new Path(SOURCE_FOLDER).append(modulePath));
        return inSourceFolder.exists() ? inSourceFolder : resolveAlternative(project, modulePath, inSourceFolder);
    }

    /**
     * The file of a module named by its address, found as {@link #resolveModuleFile} finds a path and held to the
     * same containment rule. Refusals name the module, never a path.
     *
     * @param project the project the address was resolved in
     * @param address the resolved address
     * @return the file, which may not exist yet
     * @throws IllegalArgumentException a refusal naming the module
     * @throws IllegalStateException when the project's resources cannot be read
     */
    public static IFile resolveAddressedModuleFile(IProject project, BslModuleAddress address)
    {
        String sourcePath = address.sourcePath();
        String module = "Module '" + address.describe() + "' of project '" + project.getName() + "' "; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        if (modulePathProblem(sourcePath, MODULE_PATH) != null)
        {
            throw Refusals.argument(module + "has a Name this file system cannot store as a folder. " //$NON-NLS-1$
                + "Rename the object in EDT."); //$NON-NLS-1$
        }
        IFile file;
        try
        {
            file = resolveByName(project, sourcePath, MODULE_PATH);
        }
        catch (IllegalArgumentException e)
        {
            // The path is valid (checked above), so the lookup refused an ambiguity.
            throw Refusals.argument(module + "matches more than one file: folders that differ only in letter case, " //$NON-NLS-1$
                + "or a second source folder. Remove the duplicate in EDT, then retry."); //$NON-NLS-1$
        }
        catch (IllegalStateException e)
        {
            throw Refusals.state(module + "cannot be located: the project's resources could not be read. Open and " //$NON-NLS-1$
                + "refresh the project in EDT, then retry."); //$NON-NLS-1$
        }
        if (!WorkspacePaths.physicallyInside(project, file))
        {
            throw Refusals.argument(module + "lies outside the project (through a linked folder, a symbolic link " //$NON-NLS-1$
                + "or a junction). Nothing was read or written."); //$NON-NLS-1$
        }
        return file;
    }

    /** Refuses a resolved file that leaves its project through a linked folder, a link or a junction. */
    private static IFile requireInsideProject(IProject project, IFile file, String modulePath, String parameter)
    {
        if (file != null && !WorkspacePaths.physicallyInside(project, file))
        {
            throw Refusals.argument(parameter + " '" + PathSpelling.display(modulePath) //$NON-NLS-1$
                + "' resolves outside project '" + project.getName() //$NON-NLS-1$
                + "' (through a linked folder, a symbolic link or a junction). Nothing was read or written. " //$NON-NLS-1$
                + "Use list_modules to select a module of the project."); //$NON-NLS-1$
        }
        return file;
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
     * For locations EDT itself produced; a caller's path is judged by {@link PathSpelling#relativeProblem}.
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
        if (project != null && modulePath != null && TextTemplateSearch.isTemplate(modulePath))
        {
            String problem = PathSpelling.relativeProblem(modulePath, MODULE_PATH);
            if (problem != null)
            {
                throw Refusals.argument(problem + LIST_MODULES_HINT);
            }
            return requireInsideProject(project, project.getFile(new Path(SOURCE_FOLDER).append(modulePath)),
                modulePath, MODULE_PATH);
        }
        return resolveModuleFile(project, modulePath);
    }

    /**
     * Validates a caller's module path by its spelling, before Eclipse normalizes it or any workspace lookup runs:
     * a relative path ({@link PathSpelling#relativeProblem}) to a {@code .bsl} file.
     *
     * @return the refusal naming the parameter and the value, or {@code null}
     */
    public static String modulePathProblem(String modulePath, String parameter)
    {
        String problem = PathSpelling.relativeProblem(modulePath, parameter);
        if (problem != null)
        {
            return problem + LIST_MODULES_HINT;
        }
        if (!modulePath.toLowerCase(java.util.Locale.ROOT).endsWith(".bsl")) //$NON-NLS-1$
        {
            return parameter + " accepts only .bsl module files: '" + modulePath + "'" + LIST_MODULES_HINT; //$NON-NLS-1$ //$NON-NLS-2$
        }
        return null;
    }

    /** Actionable refusal when a module path has no file in the requested project. */
    public static String missingModule(String modulePath)
    {
        return "Module '" + modulePath + "' not found in this project. Use list_modules."; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * The refusal for a resolved module file that does not exist, echoing the caller's src-relative path:
     * when its owner's folder exists and the file name is a module kind of that owner, the object is there
     * and only its module was never written; any other name gets the address form.
     *
     * @param file the resolved, missing module file
     * @param modulePath the path as the caller passed it
     * @return the refusal text
     */
    public static String absentModuleFile(IFile file, String modulePath)
    {
        if (file.getParent() != null && file.getParent().exists()
            && AdoptedModuleState.namesAModuleKind(file.getProjectRelativePath().toString()))
        {
            return "Module " + modulePath + " has no source file yet: its object exists, the module was never " //$NON-NLS-1$ //$NON-NLS-2$
                + "written. Create it with write_module_source mode=replace."; //$NON-NLS-1$
        }
        return "File not found: " + modulePath + ". Pass a src/-relative module path, e.g. " //$NON-NLS-1$ //$NON-NLS-2$
            + "'CommonModules/ModuleName/Module.bsl' or 'Documents/DocName/ObjectModule.bsl'; " //$NON-NLS-1$
            + "list_modules lists them."; //$NON-NLS-1$
    }
}
