/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.eclipse.core.resources.IContainer;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.IPath;

import com.ditrix.edt.mcp.server.host.PluginContext;
import com.ditrix.edt.mcp.server.host.PluginState;
import com.ditrix.edt.mcp.server.protocol.WorkspaceId;

/**
 * Removes the private locations of this host from forwarded text: every project folder, the workspace, the
 * plugin state folder, the temporary folder and the user's home. Each is replaced by value - as written, with
 * flipped separators and JSON-escaped - never guessed by the shape of a path. A path inside a project keeps its
 * project-relative rest behind the project name, and a module file becomes its {@code fqn moduleType} label.
 * <p>
 * A location the caller passed in the same call is kept: a match that lies inside one of the {@code keep} values
 * is left as written.
 */
public final class LocationScrubber
{
    /** What the workspace folder becomes. */
    public static final String WORKSPACE = "{workspace}"; //$NON-NLS-1$

    /** What the plugin state folder becomes. */
    public static final String PLUGIN_STATE = "{plugin state}"; //$NON-NLS-1$

    /** What the temporary folder becomes. */
    public static final String TEMP = "{temp}"; //$NON-NLS-1$

    /** What the user's home folder becomes. */
    public static final String HOME = "{user home}"; //$NON-NLS-1$

    /** What a repository work tree outside every project becomes. */
    public static final String REPOSITORY = "{repository}"; //$NON-NLS-1$

    /** A location and its replacement; {@code project} names the project a project folder belongs to. */
    public record Root(String location, String replacement, String project)
    {
        /** @return a project folder, replaced by the project name */
        public static Root project(String name, String location)
        {
            return new Root(location, name, name);
        }

        /** @return any other private folder, replaced by {@code token} */
        public static Root of(String location, String token)
        {
            return new Root(location, token, null);
        }
    }

    private record Spelling(String text, Root root, boolean escaped, boolean ignoreCase) { }

    private record Match(int start, int end, Spelling spelling) { }

    private final List<Spelling> spellings = new ArrayList<>();

    /**
     * @param roots the private locations; blank ones and file-system roots are ignored
     */
    public LocationScrubber(Collection<Root> roots)
    {
        Set<String> seen = new LinkedHashSet<>();
        for (Root root : roots)
        {
            String location = trimSeparators(root.location());
            if (location == null || isFileSystemRoot(location))
            {
                continue;
            }
            boolean windows = WorkspaceId.isWindowsLocation(location) || location.indexOf('\\') >= 0;
            for (String text : variants(location, windows))
            {
                // The first root of a spelling wins: a project folder that IS the work tree stays the project.
                if (seen.add(windows ? text.toLowerCase(Locale.ROOT) : text))
                {
                    boolean escaped = text.contains("\\\\"); //$NON-NLS-1$
                    spellings.add(new Spelling(text, new Root(location, root.replacement(), root.project()), escaped,
                        windows));
                }
            }
        }
        // The longest first: a project folder inside the workspace is replaced as the project.
        spellings.sort(Comparator.comparingInt((Spelling s) -> s.text().length()).reversed());
    }

    /**
     * The scrubber of this host: every workspace project, the workspace, the plugin state folder, the temporary
     * folder and the user's home. Never throws; a part that cannot be read is left out.
     *
     * @return the scrubber
     */
    public static LocationScrubber current()
    {
        return current(List.of());
    }

    /**
     * {@link #current()} plus more roots, such as a repository work tree.
     *
     * @param extra additional roots, checked after the projects
     * @return the scrubber
     */
    public static LocationScrubber current(Collection<Root> extra)
    {
        List<Root> roots = new ArrayList<>();
        try
        {
            IWorkspaceRoot workspace = ResourcesPlugin.getWorkspace().getRoot();
            for (IProject project : workspace.getProjects(IContainer.INCLUDE_HIDDEN))
            {
                addLocation(roots, project.getLocation(), project.getName(), null);
            }
            roots.addAll(extra);
            PluginContext plugin = PluginState.current();
            if (plugin != null)
            {
                addLocation(roots, plugin.getStateLocation(), null, PLUGIN_STATE);
            }
            addLocation(roots, workspace.getLocation(), null, WORKSPACE);
        }
        catch (RuntimeException | LinkageError e) // NOSONAR no workspace (headless test, shutdown): scrub the rest
        {
            roots.addAll(extra);
        }
        addSystemFolder(roots, System.getProperty("java.io.tmpdir"), TEMP); //$NON-NLS-1$
        addSystemFolder(roots, System.getProperty("user.home"), HOME); //$NON-NLS-1$
        return new LocationScrubber(roots);
    }

    /** Scrubs {@code text} with {@link #current()}; {@code null} stays {@code null}. */
    public static String scrubCurrent(String text, Collection<String> keep)
    {
        if (text == null || text.isEmpty())
        {
            return text;
        }
        return current().scrub(text, keep);
    }

    private static void addLocation(List<Root> roots, IPath location, String project, String token)
    {
        if (location != null)
        {
            String text = location.toOSString();
            roots.add(project != null ? Root.project(project, text) : Root.of(text, token));
        }
    }

    private static void addSystemFolder(List<Root> roots, String folder, String token)
    {
        if (folder == null || folder.isBlank())
        {
            return;
        }
        roots.add(Root.of(folder, token));
        try
        {
            // A short (8.3) or linked spelling of the same folder is replaced too.
            String real = Path.of(folder).toRealPath().toString();
            if (!real.equals(trimSeparators(folder)))
            {
                roots.add(Root.of(real, token));
            }
        }
        catch (Exception e) // NOSONAR a folder that cannot be resolved keeps only its written spelling
        {
            // nothing to add
        }
    }

    /**
     * @param text any text, may be {@code null}
     * @return the text without private locations
     */
    public String scrub(String text)
    {
        return scrub(text, List.of());
    }

    /**
     * @param text any text, may be {@code null}
     * @param keep values the caller passed in this call; a location inside one of them is kept
     * @return the text without private locations, or the same instance when it holds none
     */
    public String scrub(String text, Collection<String> keep)
    {
        if (text == null || text.isEmpty() || spellings.isEmpty())
        {
            return text;
        }
        List<Match> matches = matches(text);
        if (matches.isEmpty())
        {
            return text;
        }
        List<int[]> kept = keptRanges(text, keep);
        StringBuilder out = new StringBuilder(text.length());
        int copied = 0;
        for (Match match : matches)
        {
            if (match.start() < copied || inside(kept, match.start(), match.end()))
            {
                continue;
            }
            out.append(text, copied, match.start());
            copied = replace(text, match, out);
        }
        if (copied == 0)
        {
            return text;
        }
        return out.append(text, copied, text.length()).toString();
    }

    /** Appends the replacement of {@code match}; returns where the copy continues. */
    private static int replace(String text, Match match, StringBuilder out)
    {
        Root root = match.spelling().root();
        if (root.project() != null)
        {
            int end = moduleEnd(text, match.end());
            if (end > match.end())
            {
                String rest = text.substring(match.end(), end).replace('\\', '/').replaceAll("/+", "/") //$NON-NLS-1$ //$NON-NLS-2$
                    .substring(1);
                ModuleAddressAnswer answer = ModuleAddressAnswer.ofPath(rest);
                if (!answer.outsideMetadata())
                {
                    out.append(answer.label()).append(" in project ").append(root.project()); //$NON-NLS-1$
                    return end;
                }
            }
        }
        out.append(root.replacement());
        return match.end();
    }

    /**
     * Where a module file path that follows a project folder ends ({@code \src\...\Module.bsl}), or {@code from}
     * when none follows. Metadata names hold no blanks, so the path ends at the first character a name cannot hold.
     */
    private static int moduleEnd(String text, int from)
    {
        if (from >= text.length() || !isSeparator(text.charAt(from)))
        {
            return from;
        }
        int end = from;
        while (end < text.length() && isPathCharacter(text.charAt(end)))
        {
            end++;
        }
        String candidate = text.substring(from, end).toLowerCase(Locale.ROOT);
        return candidate.endsWith(BslModuleAddress.BSL_EXTENSION) ? end : from;
    }

    private static boolean isPathCharacter(char c)
    {
        return Character.isLetterOrDigit(c) || c == '_' || c == '.' || c == '-' || isSeparator(c);
    }

    private List<Match> matches(String text)
    {
        List<Match> found = new ArrayList<>();
        for (Spelling spelling : spellings)
        {
            String needle = spelling.text();
            int from = 0;
            while (true)
            {
                int start = indexOf(text, needle, from, spelling.ignoreCase());
                if (start < 0)
                {
                    break;
                }
                int end = start + needle.length();
                if (startsMention(text, start) && endsMention(text, end))
                {
                    found.add(new Match(start, end, spelling));
                }
                from = start + 1;
            }
        }
        // By position; at one position the longest (the most specific root) first.
        found.sort(Comparator.comparingInt(Match::start).thenComparing(m -> -(m.end() - m.start())));
        return found;
    }

    private static int indexOf(String text, String needle, int from, boolean ignoreCase)
    {
        if (!ignoreCase)
        {
            return text.indexOf(needle, from);
        }
        for (int i = from; i + needle.length() <= text.length(); i++)
        {
            if (text.regionMatches(true, i, needle, 0, needle.length()))
            {
                return i;
            }
        }
        return -1;
    }

    /** A location starts a mention unless a name character runs into it ({@code xC:\ws}). */
    private static boolean startsMention(String text, int start)
    {
        return start == 0 || !Character.isLetterOrDigit(text.charAt(start - 1));
    }

    /**
     * A location ends a mention at the end of the text, at a separator, or before a character a folder name
     * cannot continue with; a dot ends it only before the end of a sentence ({@code ws.bak} is another folder).
     */
    private static boolean endsMention(String text, int end)
    {
        if (end == text.length())
        {
            return true;
        }
        char next = text.charAt(end);
        if (isSeparator(next))
        {
            return true;
        }
        if (next == '.')
        {
            return end + 1 == text.length() || !Character.isLetterOrDigit(text.charAt(end + 1));
        }
        return !Character.isLetterOrDigit(next) && next != '_' && next != '-';
    }

    private static boolean isSeparator(char c)
    {
        return c == '/' || c == '\\';
    }

    /** The ranges of the text that spell a value the caller passed, in any spelling a location may take. */
    private static List<int[]> keptRanges(String text, Collection<String> keep)
    {
        List<int[]> ranges = new ArrayList<>();
        if (keep == null)
        {
            return ranges;
        }
        for (String value : keep)
        {
            String trimmed = value == null ? null : value.strip();
            if (trimmed == null || trimmed.length() < 3)
            {
                continue;
            }
            boolean windows = WorkspaceId.isWindowsLocation(trimmed) || trimmed.indexOf('\\') >= 0;
            for (String spelling : variants(trimmed, windows))
            {
                int from = 0;
                int start;
                while ((start = indexOf(text, spelling, from, windows)) >= 0)
                {
                    ranges.add(new int[] { start, start + spelling.length() });
                    from = start + 1;
                }
            }
        }
        return ranges;
    }

    private static boolean inside(List<int[]> ranges, int start, int end)
    {
        for (int[] range : ranges)
        {
            if (range[0] <= start && end <= range[1])
            {
                return true;
            }
        }
        return false;
    }

    /**
     * The spellings a location takes in text: as written, JSON-escaped, and on Windows with each separator flipped.
     *
     * @param location the location
     * @param windows whether it is a Windows location
     * @return the distinct spellings, the longest first
     */
    public static List<String> variants(String location, boolean windows)
    {
        Set<String> result = new LinkedHashSet<>();
        String backward = location.replace('/', '\\');
        if (windows)
        {
            result.add(location.replace("\\", "\\\\")); //$NON-NLS-1$ //$NON-NLS-2$
            result.add(backward.replace("\\", "\\\\")); //$NON-NLS-1$ //$NON-NLS-2$
            result.add(location);
            result.add(backward);
            result.add(location.replace('\\', '/'));
        }
        else
        {
            result.add(location.replace("\\", "\\\\")); //$NON-NLS-1$ //$NON-NLS-2$
            result.add(location);
        }
        return new ArrayList<>(result);
    }

    private static String trimSeparators(String location)
    {
        if (location == null)
        {
            return null;
        }
        String result = location.strip();
        while (result.length() > 1 && isSeparator(result.charAt(result.length() - 1)))
        {
            result = result.substring(0, result.length() - 1);
        }
        return result.isEmpty() ? null : result;
    }

    /** A drive or the file-system root would match every path: it is never a private folder of its own. */
    private static boolean isFileSystemRoot(String location)
    {
        String stripped = location.replace('\\', '/');
        return stripped.length() < 3 || stripped.equals("/") || stripped.matches("[A-Za-z]:/?"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * The string values of a call's arguments, at any depth: the locations a caller passed in.
     *
     * @param arguments the call arguments, may be {@code null}
     * @return every string leaf
     */
    public static List<String> stringsOf(Object arguments)
    {
        List<String> values = new ArrayList<>();
        collect(arguments, values);
        return values;
    }

    private static void collect(Object value, List<String> values)
    {
        if (value instanceof String text)
        {
            values.add(text);
        }
        else if (value instanceof Map<?, ?> map)
        {
            map.values().forEach(v -> collect(v, values));
        }
        else if (value instanceof Collection<?> collection)
        {
            collection.forEach(v -> collect(v, values));
        }
        else if (value instanceof Object[] array)
        {
            for (Object v : array)
            {
                collect(v, values);
            }
        }
    }
}
