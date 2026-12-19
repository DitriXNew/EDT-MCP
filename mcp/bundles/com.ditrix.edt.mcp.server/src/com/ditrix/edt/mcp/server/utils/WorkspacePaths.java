/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.core.filesystem.EFS;
import org.eclipse.core.resources.IContainer;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.preferences.InstanceScope;

import com.ditrix.edt.mcp.server.host.PluginContext;
import com.ditrix.edt.mcp.server.protocol.WorkspaceId;

/**
 * Helpers for relating filesystem paths to the Eclipse workspace, shared by the
 * tools that read/write arbitrary absolute paths (configuration XML
 * export/import).
 */
public final class WorkspacePaths
{
    private WorkspacePaths()
    {
    }

    /**
     * Returns true if {@code path} is not under the Eclipse workspace root. Used to
     * flag (not block) reads/writes to external locations. Deliberately fails OPEN
     * (returns {@code false} on any uncertainty): this is an advisory-only check, so
     * a false negative merely omits a warning and never rejects a legitimate path.
     *
     * @param path an absolute, normalized filesystem path
     * @return {@code true} only when the workspace root is known and {@code path}
     *         is outside it
     */
    public static boolean isOutsideWorkspace(Path path)
    {
        try
        {
            IPath loc = ResourcesPlugin.getWorkspace().getRoot().getLocation();
            if (loc == null)
            {
                return false;
            }
            Path wsRoot = loc.toFile().toPath().toAbsolutePath().normalize();
            return !path.startsWith(wsRoot);
        }
        catch (Exception e)
        {
            return false; // cannot determine — do not flag
        }
    }

    /**
     * Strict containment for destructive operations. Both locations must resolve on disk;
     * unlike {@link #isOutsideWorkspace(Path)}, uncertainty must never authorize deletion.
     * Real paths follow symlinks; file identity also respects the actual volume's case rule
     * (including case-insensitive macOS volumes), without folding case on sensitive volumes.
     *
     * @param folder the project folder
     * @param workspaceRoot the workspace folder
     * @return whether the real project folder is strictly below the real workspace folder
     * @throws IOException when either location cannot be resolved
     */
    public static boolean isWithinWorkspace(Path folder, Path workspaceRoot) throws IOException
    {
        Path realFolder = folder.toRealPath();
        Path realRoot = workspaceRoot.toRealPath();
        // The root itself is not a project folder and must not qualify for unguarded deletion.
        for (Path ancestor = realFolder.getParent(); ancestor != null; ancestor = ancestor.getParent())
        {
            if (Files.isSameFile(ancestor, realRoot))
            {
                return true;
            }
        }
        return false;
    }

    /** Whether one folder contains the other (or they are equal), by normalized absolute paths. */
    public static boolean overlap(Path first, Path second)
    {
        return contains(first, second) || contains(second, first);
    }

    /**
     * {@link #overlap} on real locations of possibly missing folders, so a link or junction alias cannot hide it;
     * an unresolvable pair counts as overlapping.
     */
    public static boolean realOverlap(Path first, Path second)
    {
        try
        {
            // Missing suffixes keep the caller's spelling, so compare them with the file system's case rule.
            return overlap(realLocation(first), realLocation(second), projectFoldersAreCaseSensitive());
        }
        catch (IOException | RuntimeException e)
        {
            return true;
        }
    }

    /**
     * The real location of a possibly missing path: its nearest existing entry resolved, the rest appended. A dangling
     * link (its target missing) or any other resolution error throws, so callers fail closed instead of comparing a
     * path that may start pointing elsewhere.
     */
    static Path realLocation(Path path) throws IOException
    {
        return realLocation(path, FileProbe.SYSTEM);
    }

    static Path realLocation(Path path, FileProbe probe) throws IOException
    {
        Path absolute = path.toAbsolutePath().normalize();
        Path existing = absolute;
        while (existing != null && !probe.entryExists(existing))
        {
            existing = existing.getParent();
        }
        return existing == null ? absolute : probe.realPath(existing).resolve(existing.relativize(absolute));
    }

    /**
     * Whether {@code resource} lies physically inside {@code project}: no ancestor (nor the resource) is an Eclipse
     * linked resource, and its real location - links and junctions resolved; for a missing file, the nearest
     * existing ancestor - is inside the project's real location. Anything that cannot be determined (no local
     * location, an unresolvable or dangling link) answers {@code false}.
     *
     * @param project the project the resource must belong to
     * @param resource the resolved resource, which may not exist yet
     * @return whether reading or writing the resource stays inside the project
     */
    public static boolean physicallyInside(IProject project, IResource resource)
    {
        if (project == null || resource == null)
        {
            return false;
        }
        try
        {
            if (resource.isLinked(IResource.CHECK_ANCESTORS))
            {
                return false;
            }
            Path root = localPath(project.getLocation());
            Path path = localPath(resource.getLocation());
            if (root == null || path == null || !path.isAbsolute() || !contains(root, path))
            {
                return false;
            }
            return startsWith(realLocation(path), realLocation(root), projectFoldersAreCaseSensitive());
        }
        catch (IOException | RuntimeException e)
        {
            return false;
        }
    }

    /** Why a walk skipped a resource {@link #leavesProject} refused; content-free. */
    public static final String LEAVES_PROJECT =
        "it leads outside the project through a linked resource, a symbolic link or a junction"; //$NON-NLS-1$

    /**
     * Whether a walk of a project must skip {@code resource} rather than follow it: an Eclipse linked resource, or a
     * symbolic link, junction or other reparse point whose real location is outside the project. A plain folder or
     * file costs one attribute read without following links; a resource without a local location is judged by the
     * linked flag alone, and a failed check skips (fail closed).
     *
     * @param resource a folder or file met during the walk
     * @return whether the walk must not descend into or read it
     */
    public static boolean leavesProject(IResource resource)
    {
        if (resource == null)
        {
            return false;
        }
        try
        {
            if (resource.isLinked())
            {
                return true;
            }
            Path path = localPath(resource.getLocation());
            IProject project = resource.getProject();
            Path root = project == null ? null : localPath(project.getLocation());
            if (path == null || root == null)
            {
                return false;
            }
            BasicFileAttributes attributes = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            return isLink(attributes) && leavesRoot(path, attributes, realLocation(root));
        }
        catch (NoSuchFileException e)
        {
            // Nothing on disk to read through: the walk meets only what Eclipse still lists.
            return false;
        }
        catch (IOException | RuntimeException e)
        {
            return true;
        }
    }

    /**
     * Whether a walk entry is a symbolic link, junction or other reparse point whose real location is outside
     * {@code realRoot}. Only such entries are resolved, so a plain folder or file costs nothing beyond the
     * attributes the walk already read without following links.
     *
     * @param entry the entry met during the walk
     * @param attributes its attributes, read without following links
     * @param realRoot the real location of the root being walked
     * @return whether the walk must not follow the entry
     * @throws IOException when a link cannot be resolved
     */
    public static boolean leavesRoot(Path entry, BasicFileAttributes attributes, Path realRoot) throws IOException
    {
        return isLink(attributes) && !startsWith(entry.toRealPath(), realRoot, projectFoldersAreCaseSensitive());
    }

    /** A symbolic link, or a junction or other reparse point (which Java reports as "other", not as a link). */
    private static boolean isLink(BasicFileAttributes attributes)
    {
        return attributes.isSymbolicLink() || attributes.isOther();
    }

    /** Compares normalized absolute paths using the filesystem's Path rules. */
    static boolean contains(Path parent, Path folder)
    {
        return folder.toAbsolutePath().normalize().startsWith(parent.toAbsolutePath().normalize());
    }

    /** {@link #overlap} where, on a case-insensitive file system, names differing only by case are one folder. */
    static boolean overlap(Path first, Path second, boolean caseSensitive)
    {
        if (caseSensitive)
        {
            return overlap(first, second);
        }
        Path a = first.toAbsolutePath().normalize();
        Path b = second.toAbsolutePath().normalize();
        return startsWithIgnoringCase(a, b) || startsWithIgnoringCase(b, a);
    }

    /** Whether {@code path} equals or lies inside {@code prefix} (normalized; case folded when not sensitive). */
    static boolean startsWith(Path path, Path prefix, boolean caseSensitive)
    {
        Path a = path.toAbsolutePath().normalize();
        Path b = prefix.toAbsolutePath().normalize();
        return caseSensitive ? a.startsWith(b) : startsWithIgnoringCase(a, b);
    }

    private static boolean startsWithIgnoringCase(Path path, Path prefix)
    {
        if (prefix.getNameCount() > path.getNameCount()
            || !String.valueOf(path.getRoot()).equalsIgnoreCase(String.valueOf(prefix.getRoot())))
        {
            return false;
        }
        for (int i = 0; i < prefix.getNameCount(); i++)
        {
            if (!path.getName(i).toString().equalsIgnoreCase(prefix.getName(i).toString()))
            {
                return false;
            }
        }
        return true;
    }

    /** Converts an Eclipse location to a local filesystem path, if present. */
    public static Path localPath(IPath location)
    {
        return location == null ? null : location.toFile().toPath();
    }

    /**
     * Asks the workspace whether {@code name} is a legal project name.
     *
     * @param name the proposed project name
     * @return {@code null} when it is legal, otherwise the workspace's reason
     */
    public static String projectNameProblem(String name)
    {
        IStatus status = ResourcesPlugin.getWorkspace().validateName(name, IResource.PROJECT);
        return status.isOK() ? null : status.getMessage();
    }

    /**
     * Uses the local file system's case rule, the same criterion Eclipse uses for
     * Workspace.caseSensitive and its CASE_VARIANT_EXISTS refusal.
     *
     * @return whether default project folders distinguish letter case
     */
    public static boolean projectFoldersAreCaseSensitive()
    {
        return EFS.getLocalFileSystem().isCaseSensitive();
    }

    /**
     * Compares default project folders using Eclipse's case rule. The CLI creates
     * each project at {@code <workspace root>/<name>}, with one root per session.
     * Eclipse's resource-variant check uses {@link String#equalsIgnoreCase(String)},
     * rather than a locale-dependent upper/lowercase normalization.
     *
     * @param first the first project name
     * @param second the second project name
     * @param caseSensitive whether the local file system distinguishes letter case
     * @return whether both names identify the same default project folder
     */
    public static boolean sameProjectFolder(String first, String second, boolean caseSensitive)
    {
        return caseSensitive ? first.equals(second) : first.equalsIgnoreCase(second);
    }

    /**
     * @param first the first project name
     * @param second the second project name
     * @return whether both names identify the same default folder on this platform
     */
    public static boolean sameProjectFolder(String first, String second)
    {
        return sameProjectFolder(first, second, projectFoldersAreCaseSensitive());
    }

    /**
     * Finds an existing workspace project with the requested folder identity.
     * Hidden projects participate just as they do in an exact {@code exists()} check.
     *
     * @param name the requested project name
     * @param caseSensitive whether default project folders distinguish letter case
     * @return the exact project or its case variant, or {@code null} if none exists
     */
    public static IProject existingProjectVariant(String name, boolean caseSensitive)
    {
        IWorkspaceRoot root = ResourcesPlugin.getWorkspace().getRoot();
        IProject exact = root.getProject(name);
        if (exact.exists())
        {
            return exact;
        }
        if (!caseSensitive)
        {
            for (IProject project : root.getProjects(IContainer.INCLUDE_HIDDEN))
            {
                if (sameProjectFolder(name, project.getName(), caseSensitive))
                {
                    return project;
                }
            }
        }
        return null;
    }

    /**
     * @param name the requested project name
     * @return an existing project with the same default folder on this platform, or {@code null}
     */
    public static IProject existingProjectVariant(String name)
    {
        return existingProjectVariant(name, projectFoldersAreCaseSensitive());
    }

    /**
     * The folder a new project of this name gets by default: {@code <workspace root>/<name>}.
     *
     * @param name a legal project name
     * @return the folder, or {@code null} when the workspace root has no local location
     */
    public static Path defaultProjectFolder(String name)
    {
        IPath loc = ResourcesPlugin.getWorkspace().getRoot().getLocation();
        return loc == null ? null : loc.toFile().toPath().resolve(name);
    }

    /**
     * Replaces the workspace folder in a platform message with a word, keeping longer paths that merely start with
     * it (a caller's own folder below the workspace stays as the caller spelled it).
     *
     * @param message a platform message, may be {@code null}
     * @return the message without the bare workspace location
     */
    public static String withoutWorkspaceLocation(String message)
    {
        return withoutWorkspaceLocation(message,
            message == null ? null : ResourcesPlugin.getWorkspace().getRoot().getLocation());
    }

    /** {@link #withoutWorkspaceLocation(String)} for the given workspace folder, may be {@code null}. */
    public static String withoutWorkspaceLocation(String message, IPath workspaceLocation)
    {
        return workspaceLocation == null ? message
            : withoutLocation(message, workspaceLocation.toOSString(), "the workspace folder"); //$NON-NLS-1$
    }

    /**
     * Replaces each complete mention of {@code location} - as written, with flipped separators or JSON-escaped
     * backslashes, and on Windows in any case. Unlike an id, a scrub may over-match: it only replaces text, so
     * treating two spellings as one folder hides at most a path that was not the workspace. A mention is complete when it starts the text or follows a space or
     * an opening mark, and ends the text, or is followed by closing punctuation, a sentence-ending dot, or a space and
     * a word that does not continue a path ({@code ws copy\Trade} does). A longer path - a child, a sibling such as
     * {@code ws.bak} or {@code ws\u0442} - is the caller's own and is kept. A bare sibling {@code ws copy} cannot be
     * told from the workspace followed by a word and is replaced. Package-visible for tests.
     */
    static String withoutLocation(String message, String location, String replacement)
    {
        if (message == null || location == null || location.isEmpty())
        {
            return message;
        }
        boolean windows = WorkspaceId.isWindowsLocation(location);
        int flags = windows ? Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE : 0;
        String result = message;
        for (String spelling : spellings(location, windows))
        {
            Matcher matcher = Pattern.compile(Pattern.quote(spelling), flags).matcher(result);
            StringBuilder out = new StringBuilder();
            int last = 0;
            while (matcher.find())
            {
                if (completeMention(result, matcher.start(), matcher.end()))
                {
                    out.append(result, last, matcher.start()).append(replacement);
                    last = matcher.end();
                }
            }
            result = out.append(result, last, result.length()).toString();
        }
        return result;
    }

    private static final String MENTION_OPENERS = "\"'`([{<=,;:"; //$NON-NLS-1$
    private static final String MENTION_CLOSERS = "\"'`)]}>,;:!?"; //$NON-NLS-1$

    /** The location JSON-escaped and as written, and on Windows with each separator flipped; longest first. */
    private static List<String> spellings(String location, boolean windows)
    {
        List<String> spellings = new ArrayList<>();
        for (String spelling : windows
            ? List.of(location.replace("\\", "\\\\"), location.replace('/', '\\').replace("\\", "\\\\"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                location, location.replace('/', '\\'), location.replace('\\', '/'))
            : List.of(location.replace("\\", "\\\\"), location)) //$NON-NLS-1$ //$NON-NLS-2$
        {
            if (!spellings.contains(spelling))
            {
                spellings.add(spelling);
            }
        }
        return spellings;
    }

    private static boolean completeMention(String text, int start, int end)
    {
        if (start > 0 && !Character.isWhitespace(text.charAt(start - 1))
            && MENTION_OPENERS.indexOf(text.charAt(start - 1)) < 0)
        {
            return false;
        }
        if (end == text.length())
        {
            return true;
        }
        char next = text.charAt(end);
        if (MENTION_CLOSERS.indexOf(next) >= 0)
        {
            return true;
        }
        if (next == '.')
        {
            return end + 1 == text.length() || Character.isWhitespace(text.charAt(end + 1))
                || MENTION_CLOSERS.indexOf(text.charAt(end + 1)) >= 0;
        }
        return Character.isWhitespace(next) && !continuesAPath(text, end);
    }

    /** Whether the word after the space at {@code from} is the rest of a relative path, as in {@code ws copy\Trade}. */
    private static boolean continuesAPath(String text, int from)
    {
        int start = from;
        while (start < text.length() && Character.isWhitespace(text.charAt(start)))
        {
            start++;
        }
        int end = start;
        while (end < text.length() && !Character.isWhitespace(text.charAt(end)))
        {
            end++;
        }
        String word = text.substring(start, end);
        boolean separated = word.indexOf('/') >= 0 || word.indexOf('\\') >= 0;
        boolean absolute = word.startsWith("/") || WorkspaceId.isWindowsLocation(word); //$NON-NLS-1$
        return separated && !absolute;
    }

    /**
     * The workspace metadata folder ({@code .metadata}) and every project location (open, closed or hidden):
     * folders a destructive whole-directory write must never equal or contain ({@code .metadata}: nor lie in).
     * A destination equal to or containing the workspace root also contains {@code .metadata}, so it is guarded
     * too. A plain folder inside the workspace root or inside a project stays a valid destination: replacing it
     * is limited by the caller's previous-export rule, which a project's own source tree never satisfies.
     *
     * @return the local locations, the workspace metadata folder first
     * @throws IllegalStateException when the workspace root has no local location
     */
    public static List<Path> workspaceAndProjectLocations()
    {
        IWorkspaceRoot root = ResourcesPlugin.getWorkspace().getRoot();
        Path rootPath = localPath(root.getLocation());
        if (rootPath == null)
        {
            throw new IllegalStateException("The EDT workspace root has no local location"); //$NON-NLS-1$
        }
        List<Path> locations = new ArrayList<>();
        locations.add(rootPath.resolve(".metadata")); //$NON-NLS-1$
        for (IProject project : root.getProjects(IContainer.INCLUDE_HIDDEN))
        {
            Path location = localPath(project.getLocation());
            if (location != null)
            {
                locations.add(location);
            }
        }
        return locations;
    }

    /**
     * Finds what a whole-directory replacement of {@code destination} would destroy: a guarded location it equals
     * or contains (a guarded {@code .metadata} folder also when the destination lies in it), or {@code home}
     * itself. Real locations are compared (links cannot hide an overlap) and any
     * resolution failure counts as an overlap.
     *
     * @param destination the requested directory
     * @param guarded locations that must not overlap the destination
     * @param home a location the destination must not equal, or {@code null}
     * @return the first location hit, or {@code null} when the destination is clear of all of them
     */
    public static Path protectedOverlap(Path destination, List<Path> guarded, Path home)
    {
        boolean caseSensitive;
        try
        {
            caseSensitive = projectFoldersAreCaseSensitive();
        }
        catch (RuntimeException | LinkageError unknownRule)
        {
            // Folding case can only report more overlaps, never hide one.
            caseSensitive = false;
        }
        return protectedOverlap(destination, guarded, home, caseSensitive);
    }

    static Path protectedOverlap(Path destination, List<Path> guarded, Path home, boolean caseSensitive)
    {
        Path real;
        try
        {
            real = realLocation(destination);
        }
        catch (IOException | RuntimeException e)
        {
            return destination;
        }
        for (Path location : guarded)
        {
            try
            {
                Path realGuarded = realLocation(location);
                boolean sealed = location.getFileName() != null
                    && ".metadata".equals(location.getFileName().toString()); //$NON-NLS-1$
                if (sealed ? overlap(real, realGuarded, caseSensitive)
                    : startsWith(realGuarded, real, caseSensitive))
                {
                    return location;
                }
            }
            catch (IOException | RuntimeException e)
            {
                return location;
            }
        }
        return protectedHomeOverlap(home, caseSensitive, real);
    }

    private static Path protectedHomeOverlap(Path home, boolean caseSensitive, Path real)
    {
        if (home != null)
        {
            try
            {
                Path realHome = realLocation(home);
                if (real.getNameCount() == realHome.getNameCount() && overlap(real, realHome, caseSensitive))
                {
                    return home;
                }
            }
            catch (IOException | RuntimeException e)
            {
                return home;
            }
        }
        return null;
    }

    /** The Allowed roots by name: the configured list, else the workspace and its parent; empty when unusable. */
    private static List<Path> allowedRoots(Path workspace, String configured)
    {
        List<Path> roots = new ArrayList<>();
        if (configured.isBlank())
        {
            if (workspace != null)
            {
                roots.add(workspace);
                if (workspace.getParent() != null)
                {
                    roots.add(workspace.getParent());
                }
            }
            return roots;
        }
        for (String item : configured.split(";", -1)) //$NON-NLS-1$
        {
            Path root = Path.of(item.strip());
            if (!root.isAbsolute() || !root.equals(root.normalize()))
            {
                return List.of();
            }
            roots.add(root);
        }
        return roots;
    }

    /**
     * Refuses a network share or device path ({@link PathSpelling#isNetworkOrDevice}) by its spelling, before
     * anything opens it, unless it lies by name inside an Allowed root. For tools that accept a local absolute
     * path outside the Allowed roots; nothing is probed.
     *
     * @param raw the caller's path exactly as given
     * @param parameter the parameter name, for the message
     * @return the refusal, or {@code null} when the path is not such a path or is under an Allowed root
     */
    public static String networkPathProblem(String raw, String parameter)
    {
        if (!PathSpelling.isNetworkOrDevice(raw))
        {
            return null;
        }
        try
        {
            String configured = InstanceScope.INSTANCE.getNode(PluginContext.PLUGIN_ID)
                .get(ToolPreferences.PREF_ALLOWED_ROOTS, ToolPreferences.DEFAULT_ALLOWED_ROOTS);
            Path workspace = configured.isBlank()
                ? localPath(ResourcesPlugin.getWorkspace().getRoot().getLocation()) : null;
            if (isUnderAllowedRootByName(raw, workspace, configured))
            {
                return null;
            }
        }
        catch (RuntimeException unavailable)
        {
            // Refuse: the roots cannot be read, and the path must not be opened to find out more.
        }
        return parameter + " '" + raw + "' is a network share or device path, which this tool does not open. " //$NON-NLS-1$ //$NON-NLS-2$
            + "Pass a local path, or ask the user to add the share to Allowed roots in EDT Preferences > MCP Server."; //$NON-NLS-1$
    }

    static boolean isUnderAllowedRootByName(String raw, Path workspace, String configured)
    {
        Path path;
        try
        {
            path = Path.of(raw);
        }
        catch (InvalidPathException e)
        {
            return false;
        }
        if (!path.isAbsolute() || !path.equals(path.normalize()))
        {
            return false;
        }
        for (Path root : allowedRoots(workspace, configured))
        {
            if (path.startsWith(root))
            {
                return true;
            }
        }
        return false;
    }

    /** The caller's next step for a path it must get from the user; names no root, so reveals no location. */
    public static final String ASK_USER_FOR_PATH = "Ask the user for an absolute path under Allowed roots " //$NON-NLS-1$
        + "(by default the EDT workspace folder and its parent), or ask the user to add that folder " //$NON-NLS-1$
        + "to Allowed roots in EDT Preferences > MCP Server."; //$NON-NLS-1$

    /** Suffix for {@code "<name> is required"} of a caller-chosen path with no default. */
    public static final String REQUIRED_PATH_HINT = "; ask the user for an absolute path under Allowed roots " //$NON-NLS-1$
        + "(by default the EDT workspace folder and its parent)."; //$NON-NLS-1$

    /** Authorize caller paths before even existence checks. Uncertainty is a uniform refusal. */
    public static String allowedRootProblem(Path path, String parameter)
    {
        return allowedRootProblem(path, parameter, FileProbe.SYSTEM);
    }

    /** Seam of {@link #allowedRootProblem(Path, String)}: {@code probe} answers every filesystem question. */
    public static String allowedRootProblem(Path path, String parameter, FileProbe probe)
    {
        if (!path.isAbsolute())
        {
            return parameter + " must be an absolute path; a relative path is not accepted. " //$NON-NLS-1$
                + ASK_USER_FOR_PATH;
        }
        try
        {
            String configured = InstanceScope.INSTANCE.getNode(PluginContext.PLUGIN_ID)
                .get(ToolPreferences.PREF_ALLOWED_ROOTS, ToolPreferences.DEFAULT_ALLOWED_ROOTS);
            Path workspace = configured.isBlank()
                ? localPath(ResourcesPlugin.getWorkspace().getRoot().getLocation()) : null;
            if (isAllowed(path, workspace, configured, probe))
            {
                return null;
            }
        }
        catch (IOException | RuntimeException unavailable)
        {
            // Do not distinguish a missing path from an unreadable or inaccessible one.
        }
        return parameter + " is outside Allowed roots or cannot be verified. " + ASK_USER_FOR_PATH; //$NON-NLS-1$
    }

    /** For entry points which already translate argument refusals into tool errors. */
    public static Path requireAllowed(Path path, String parameter)
    {
        String problem = allowedRootProblem(path, parameter);
        if (problem != null)
        {
            throw Refusals.argument(problem);
        }
        return path;
    }

    static boolean isAllowed(Path path, Path workspace, String configured) throws IOException
    {
        return isAllowed(path, workspace, configured, FileProbe.SYSTEM);
    }

    /** Seam: {@code probe} answers every filesystem question; a path under no root by name is never asked about. */
    static boolean isAllowed(Path path, Path workspace, String configured, FileProbe probe) throws IOException
    {
        List<Path> roots = allowedRoots(workspace, configured);
        if (roots.isEmpty() || !path.isAbsolute() || !path.equals(path.normalize()))
        {
            return false;
        }
        for (Path root : roots)
        {
            // Reject unrelated paths without probing them. For missing children, resolve the
            // nearest existing ancestor, including any symlinks/junctions in the supplied path.
            if (path.startsWith(root) && probe.isDirectory(root)
                && realLocation(path, probe).startsWith(probe.realPath(root)))
            {
                return true;
            }
        }
        return false;
    }
}
