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
 * Removes the private locations of this host from forwarded text: every project folder, each Allowed root (as its
 * name, so a location inside it reads {@code <root>/<relative path>}), the workspace, the plugin state folder, the
 * temporary folder and the user's home, each also by its real path; the most specific folder wins. Each is replaced by
 * value, never guessed by the shape of a path: on Windows a separator matches {@code /}, {@code \} or a
 * JSON-escaped {@code \\}, in any mix, and letters match in either case. A path inside a project keeps its
 * project-relative rest behind the project name, and a module file becomes its {@code fqn moduleType} label.
 * <p>
 * A location the caller passed in the same call is kept: a match that lies inside one of the {@code keep} values,
 * each taken whole, is left as written.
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

    /**
     * A location and its replacement; {@code project} names the project a project folder belongs to, and an
     * {@code address} root (an Allowed root) prints what follows it with {@code /}, as a root address.
     */
    public record Root(String location, String replacement, String project, boolean address)
    {
        /** A root that is no address. */
        public Root(String location, String replacement, String project)
        {
            this(location, replacement, project, false);
        }

        /** @return an Allowed root, replaced by {@code <name>/<relative path>} */
        public static Root address(String name, String location)
        {
            return new Root(location, name, null, true);
        }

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

        /** @return a folder the user configured, replaced by {@code {folder <its name>}} */
        public static Root folder(String location)
        {
            String name = trimSeparators(location);
            name = name == null ? "" : name.substring(Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\')) + 1);
            return new Root(location, "{folder " + name + "}", null); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    /** A root as matched: its separators are {@code /} on Windows, where letters also match in either case. */
    private record Spelling(String text, Root root, boolean windows) { }

    private record Match(int start, int end, Spelling spelling) { }

    private final List<Spelling> spellings = new ArrayList<>();

    /** The values of the call executing on this thread, for work it hands on (a background job). */
    private static final ThreadLocal<List<String>> CALLER = new ThreadLocal<>();

    /** Ends a {@link #asCaller} scope; never throws. */
    @FunctionalInterface
    public interface CallerScope extends AutoCloseable
    {
        @Override
        void close();
    }

    /**
     * Marks {@code values} as the caller's own for this thread until the scope closes, so text that a job of this
     * call shows later keeps them. Close it in a {@code finally} on this thread; scopes nest.
     *
     * @param values the call's argument values
     * @return the scope
     */
    public static CallerScope asCaller(Collection<String> values)
    {
        List<String> previous = CALLER.get();
        CALLER.set(values.stream().filter(java.util.Objects::nonNull).toList());
        return () -> {
            if (previous == null)
            {
                CALLER.remove();
            }
            else
            {
                CALLER.set(previous);
            }
        };
    }

    /**
     * Adds values the executing call passed inside one argument, already parsed into whole operands (the git
     * command), to its caller values until its scope closes. Outside a call it does nothing.
     *
     * @param operands the call's parsed operands, each kept whole
     */
    public static void keepAsCaller(Collection<String> operands)
    {
        List<String> values = CALLER.get();
        if (values != null)
        {
            List<String> joined = new ArrayList<>(values);
            operands.stream().filter(java.util.Objects::nonNull).forEach(joined::add);
            CALLER.set(List.copyOf(joined));
        }
    }

    /** @return the values of the call executing on this thread, empty outside a call */
    public static List<String> callerValues()
    {
        List<String> values = CALLER.get();
        return values == null ? List.of() : values;
    }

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
            boolean windows = isWindows(location);
            String text = normalized(location, windows);
            // The first root of a spelling wins: a project folder that IS the work tree stays the project.
            if (seen.add(windows ? text.toLowerCase(Locale.ROOT) : text))
            {
                spellings.add(new Spelling(text, new Root(location, root.replacement(), root.project(), root.address()), windows));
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
            roots.addAll(allowedRoots());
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
            roots.addAll(allowedRoots());
        }
        roots.add(Root.of(System.getProperty("java.io.tmpdir"), TEMP)); //$NON-NLS-1$
        roots.add(Root.of(System.getProperty("user.home"), HOME)); //$NON-NLS-1$
        return new LocationScrubber(withRealPaths(roots));
    }

    /** Each Allowed root, replaced by its name; none when the configuration cannot be read. */
    private static List<Root> allowedRoots()
    {
        try
        {
            return rootsOf(AllowedRoots.current());
        }
        catch (RuntimeException | LinkageError e) // NOSONAR no preferences (headless test, shutdown): the rest apply
        {
            return List.of();
        }
    }

    /** The roots of an Allowed-roots configuration: each folder becomes its name, so its rest reads as a root address. */
    static List<Root> rootsOf(AllowedRoots.Config config)
    {
        return config.roots().stream().map(root -> Root.address(root.name(), root.location().toString())).toList();
    }

    /**
     * Scrubs a successful answer of the executing call, which the dispatch does not scrub, keeping the call's own
     * values; {@code null} stays {@code null}.
     *
     * @param text the answer
     * @return the answer without private locations
     */
    public static String scrubAnswer(String text)
    {
        return scrubCurrent(text, callerValues());
    }

    /** How long a resolved real path is reused: a retargeted link is seen again after it. */
    static final long REAL_PATH_TTL_NANOS = java.util.concurrent.TimeUnit.SECONDS.toNanos(30);

    private record Resolved(String real, long atNanos) { }

    /** Real paths resolved recently, by written location; a failed resolution is not kept. */
    private static final Map<String, Resolved> REAL_PATHS = java.util.Collections.synchronizedMap(
        new java.util.LinkedHashMap<String, Resolved>(16, 0.75f, true)
        {
            private static final long serialVersionUID = 1L;

            @Override
            protected boolean removeEldestEntry(Map.Entry<String, Resolved> eldest)
            {
                return size() > 512;
            }
        });

    /**
     * {@code roots}, each followed by its real path where it differs (a link, a junction, a short name), with the
     * same replacement and project: an alias keeps its root's priority when two roots share a spelling.
     *
     * @param roots the roots as written
     * @return the roots with their real-path aliases
     */
    static List<Root> withRealPaths(List<Root> roots)
    {
        return withRealPaths(roots, System.nanoTime());
    }

    /** {@link #withRealPaths(List)} at {@code nowNanos} on the {@link System#nanoTime()} scale. */
    static List<Root> withRealPaths(List<Root> roots, long nowNanos)
    {
        List<Root> result = new ArrayList<>();
        for (Root root : roots)
        {
            result.add(root);
            String written = trimSeparators(root.location());
            if (written == null)
            {
                continue;
            }
            String real = realPath(written, nowNanos);
            if (!real.isEmpty() && !real.equals(written))
            {
                result.add(new Root(real, root.replacement(), root.project(), root.address()));
            }
        }
        return result;
    }

    private static String realPath(String written, long nowNanos)
    {
        Resolved cached = REAL_PATHS.get(written);
        if (cached != null && nowNanos - cached.atNanos() < REAL_PATH_TTL_NANOS)
        {
            return cached.real();
        }
        String real = realPath(written);
        if (real.isEmpty())
        {
            REAL_PATHS.remove(written);
        }
        else
        {
            REAL_PATHS.put(written, new Resolved(real, nowNanos));
        }
        return real;
    }

    private static String realPath(String location)
    {
        try
        {
            return Path.of(location).toRealPath().toString();
        }
        catch (Exception e) // NOSONAR a folder that cannot be resolved keeps only its written spelling
        {
            return ""; //$NON-NLS-1$
        }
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
        return root.address() ? addressRest(text, match.end(), out) : match.end();
    }

    /** Appends the path that follows a root with {@code /} separators (plain or JSON-escaped); returns its end. */
    private static int addressRest(String text, int from, StringBuilder out)
    {
        int end = from;
        while (end < text.length() && isPathCharacter(text.charAt(end)))
        {
            end++;
        }
        while (end > from && text.charAt(end - 1) == '.')
        {
            end--; // a sentence-ending dot is no part of the path
        }
        String rest = text.substring(from, end).replace('\\', '/').replaceAll("/+", "/"); //$NON-NLS-1$ //$NON-NLS-2$
        out.append(rest);
        return end;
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
            for (int start = 0; start < text.length(); start++)
            {
                int end = matchAt(text, start, spelling.text(), spelling.windows());
                if (end >= 0 && startsMention(text, start) && endsMention(text, end))
                {
                    found.add(new Match(start, end, spelling));
                }
            }
        }
        // By position; at one position the longest (the most specific root) first.
        found.sort(Comparator.comparingInt(Match::start).thenComparing(m -> -(m.end() - m.start())));
        return found;
    }

    /** Where {@code needle} ends when it is spelled at {@code start}, plainly or JSON-escaped; -1 when it is not. */
    private static int matchAt(String text, int start, String needle, boolean windows)
    {
        int end = matchAt(text, start, needle, windows, false);
        return end >= 0 || !windows ? end : matchAt(text, start, needle, true, true);
    }

    /** {@code escaped}: a backslash separator is the JSON pair {@code \\}; a {@code /} matches either way. */
    private static int matchAt(String text, int start, String needle, boolean windows, boolean escaped)
    {
        int at = start;
        for (int i = 0; i < needle.length(); i++)
        {
            if (at >= text.length())
            {
                return -1;
            }
            char wanted = needle.charAt(i);
            char found = text.charAt(at);
            if (windows && wanted == '/')
            {
                int width = separatorWidth(text, at, found, escaped);
                if (width < 0)
                {
                    return -1;
                }
                at += width;
            }
            else if (sameChar(found, wanted, windows))
            {
                at++;
            }
            else
            {
                return -1;
            }
        }
        return at;
    }

    /** How many characters at {@code at} spell a {@code /} of a Windows location; -1 when they do not. */
    private static int separatorWidth(String text, int at, char found, boolean escaped)
    {
        if (found == '/')
        {
            return 1;
        }
        if (found == '\\' && !escaped)
        {
            return 1;
        }
        if (found == '\\' && at + 1 < text.length() && text.charAt(at + 1) == '\\')
        {
            return 2;
        }
        return -1;
    }

    /** Whether {@code found} spells {@code wanted}; case-insensitively on Windows. */
    private static boolean sameChar(char found, char wanted, boolean windows)
    {
        return found == wanted || windows && Character.toLowerCase(found) == Character.toLowerCase(wanted)
            && Character.toUpperCase(found) == Character.toUpperCase(wanted);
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

    /** The ranges of the text that spell a value the caller passed, whole, in any spelling a location may take. */
    private static List<int[]> keptRanges(String text, Collection<String> keep)
    {
        List<int[]> ranges = new ArrayList<>();
        if (keep == null)
        {
            return ranges;
        }
        for (String value : new LinkedHashSet<>(keep))
        {
            String trimmed = value == null ? null : value.strip();
            if (trimmed == null || trimmed.length() < 3)
            {
                continue;
            }
            boolean windows = isWindows(trimmed);
            String needle = normalized(trimmed, windows);
            for (int start = 0; start < text.length(); start++)
            {
                int end = matchAt(text, start, needle, windows);
                if (end >= 0)
                {
                    ranges.add(new int[] { start, end });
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

    private static boolean isWindows(String location)
    {
        return WorkspaceId.isWindowsLocation(location) || location.indexOf('\\') >= 0;
    }

    /** On Windows every separator becomes {@code /}, a run of them one; elsewhere the location stays as written. */
    private static String normalized(String location, boolean windows)
    {
        if (!windows)
        {
            return location;
        }
        String forward = location.replace('\\', '/');
        // A UNC path keeps its leading pair; a doubled separator further on is one.
        String lead = forward.startsWith("//") ? "//" : ""; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        return lead + forward.substring(lead.length()).replaceAll("/+", "/"); //$NON-NLS-1$ //$NON-NLS-2$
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
