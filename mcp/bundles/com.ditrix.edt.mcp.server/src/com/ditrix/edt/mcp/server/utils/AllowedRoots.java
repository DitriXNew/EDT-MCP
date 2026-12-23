/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.io.IOException;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;

import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.preferences.IEclipsePreferences;
import org.eclipse.core.runtime.preferences.InstanceScope;
import org.osgi.service.prefs.BackingStoreException;

import com.ditrix.edt.mcp.server.host.HostKind;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.host.PluginContext;
import com.ditrix.edt.mcp.server.protocol.InputSchemaCompactor;

/**
 * The one owner of locations outside a project. The user names folders (Allowed roots); a caller passes
 * {@code <root>/<relative path>}, and this class resolves it to a location contained in that root, judged by name
 * and then on its real location. Answers print a location the same way ({@link #display}); {@link LocationScrubber}
 * replaces a root's folder in free text.
 * <p>
 * Configuration: {@code EDT_MCP_ALLOWED_ROOTS} at launch, else the {@link ToolPreferences#PREF_ALLOWED_ROOTS}
 * preference, both {@code name=folder;name=folder}. An unnamed entry (the earlier format) gets a generated name,
 * written back once; an empty preference means the workspace and its parent.
 */
public final class AllowedRoots
{
    /** The launch override, never stored. */
    public static final String ENV = "EDT_MCP_ALLOWED_ROOTS"; //$NON-NLS-1$

    /** The default root names. */
    public static final String WORKSPACE = "workspace"; //$NON-NLS-1$
    public static final String WORKSPACE_PARENT = "workspace-parent"; //$NON-NLS-1$

    /** The value shape every location parameter's description ends with; the compactor keeps such descriptions. */
    public static final String SHAPE = InputSchemaCompactor.LOCATION_SHAPE;

    /** Letters, digits, '_' and '-': never a drive, a separator, a dot segment or a '~'. */
    private static final Pattern NAME = Pattern.compile("[\\p{L}\\p{N}_-]{1,64}"); //$NON-NLS-1$

    private static final Pattern NOT_NAME = Pattern.compile("[^\\p{L}\\p{N}_-]+"); //$NON-NLS-1$

    private static final String SETTINGS = "Allowed roots in EDT Preferences > MCP Server"; //$NON-NLS-1$

    /** Test seam for the launch override. */
    static UnaryOperator<String> environment = System::getenv;

    private AllowedRoots()
    {
    }

    /** A named root folder. */
    public record Root(String name, Path location)
    {
    }

    /**
     * A parsed configuration.
     *
     * @param roots the roots; empty when {@code problems} is not
     * @param problems why the configuration is unusable, for the preference page
     * @param generated whether a name was generated for an unnamed entry
     */
    public record Config(List<Root> roots, List<String> problems, boolean generated)
    {
    }

    /**
     * A caller's value resolved inside a root.
     *
     * @param root the root
     * @param relative the path below the root, '/'-separated, empty for the root itself
     * @param path the absolute location
     */
    public record Location(Root root, String relative, Path path)
    {
        /** @return {@code <root>/<relative>}, the form answers print and calls accept; a headless plain path as passed */
        public String display()
        {
            if (root == null)
            {
                return relative;
            }
            return relative.isEmpty() ? root.name() : root.name() + '/' + relative;
        }
    }

    /** Whether any path is accepted: headless EDT is operator-controlled, so the roots bound only windowed EDT. */
    static java.util.function.BooleanSupplier anyPath = () -> HostKind.current() == HostKind.HEADLESS;

    // ==================== configuration ====================

    /**
     * The text of a location parameter: what it is, then {@link #SHAPE}.
     *
     * @param what the parameter's own clause, e.g. "XML directory"
     * @return the description
     */
    public static String describe(String what)
    {
        return what + (what.endsWith(".") ? " " : ". ") + SHAPE; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /** Whether {@code name} is a legal root name: a Windows device name never is, on any platform. */
    public static boolean isName(String name)
    {
        return name != null && NAME.matcher(name).matches() && !PathSpelling.isReservedDevice(name);
    }

    /**
     * Parses a stored or launch configuration. A malformed entry, a relative or non-normalized folder, or a
     * duplicate name (case ignored) makes the whole configuration unusable: no root is better than a wrong one.
     *
     * @param stored {@code name=folder;...}; unnamed entries get generated names; blank selects the defaults
     * @param workspace the workspace folder for the defaults, may be {@code null}
     * @return the configuration
     */
    public static Config parse(String stored, Path workspace)
    {
        if (stored == null || stored.isBlank())
        {
            return defaults(workspace);
        }
        List<String> problems = new ArrayList<>();
        List<String> names = new ArrayList<>();
        List<Path> folders = new ArrayList<>();
        Set<String> taken = new HashSet<>();
        for (String item : stored.split(";", -1)) //$NON-NLS-1$
        {
            String entry = item.strip();
            if (entry.isEmpty())
            {
                continue;
            }
            addEntry(entry, taken, problems, names, folders);
        }
        boolean generated = false;
        List<Root> roots = new ArrayList<>();
        for (int i = 0; i < folders.size(); i++)
        {
            String name = names.get(i);
            if (name == null)
            {
                name = generatedName(folders.get(i), taken);
                generated = true;
            }
            roots.add(new Root(name, folders.get(i)));
        }
        if (roots.isEmpty())
        {
            problems.add("No root is listed"); //$NON-NLS-1$
        }
        return problems.isEmpty() ? new Config(List.copyOf(roots), List.of(), generated)
            : new Config(List.of(), List.copyOf(problems), generated);
    }

    /** The default roots: the workspace and its parent, when known. */
    private static Config defaults(Path workspace)
    {
        List<Root> defaults = new ArrayList<>();
        if (workspace != null)
        {
            defaults.add(new Root(WORKSPACE, workspace));
            if (workspace.getParent() != null)
            {
                defaults.add(new Root(WORKSPACE_PARENT, workspace.getParent()));
            }
        }
        return new Config(List.copyOf(defaults), List.of(), false);
    }

    /** Adds one non-empty entry's name ({@code null} when unnamed) and folder, recording its problems. */
    private static void addEntry(String entry, Set<String> taken, List<String> problems, List<String> names,
        List<Path> folders)
    {
        int eq = entry.indexOf('=');
        String name = eq > 0 ? entry.substring(0, eq).strip() : null;
        String folder = entry;
        if (name != null && NAME.matcher(name).matches() && PathSpelling.isReservedDevice(name))
        {
            problems.add("Root name '" + name + "' is a Windows device name; choose another"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (name != null && NAME.matcher(name).matches())
        {
            folder = entry.substring(eq + 1).strip();
            if (!taken.add(key(name)))
            {
                problems.add("Duplicate root name '" + name + "'"); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        else
        {
            name = null;
        }
        names.add(name);
        folders.add(folder(folder, problems));
    }

    private static Path folder(String text, List<String> problems)
    {
        try
        {
            Path folder = Path.of(text);
            if (folder.isAbsolute() && folder.equals(folder.normalize()))
            {
                return folder;
            }
        }
        catch (InvalidPathException e)
        {
            // reported below
        }
        problems.add("'" + PathSpelling.display(text) + "' is not an absolute folder"); //$NON-NLS-1$ //$NON-NLS-2$
        return null;
    }

    /** {@code text} without its leading and trailing dashes; a loop, so a long run of dashes costs linear time. */
    private static String trimDashes(String text)
    {
        int from = 0;
        int to = text.length();
        while (from < to && text.charAt(from) == '-')
        {
            from++;
        }
        while (to > from && text.charAt(to - 1) == '-')
        {
            to--;
        }
        return text.substring(from, to);
    }

    /** The folder's last name made a legal name, unique among {@code taken} (which it joins). */
    private static String generatedName(Path folder, Set<String> taken)
    {
        String base = folder == null || folder.getFileName() == null ? "" //$NON-NLS-1$
            : NOT_NAME.matcher(folder.getFileName().toString()).replaceAll("-"); //$NON-NLS-1$
        base = trimDashes(base);
        if (base.isEmpty())
        {
            base = "root"; //$NON-NLS-1$
        }
        else if (PathSpelling.isReservedDevice(base))
        {
            base = base + "-root"; //$NON-NLS-1$
        }
        if (base.length() > 56)
        {
            base = base.substring(0, 56);
        }
        String name = base;
        for (int n = 2; !taken.add(key(name)); n++)
        {
            name = base + '-' + n;
        }
        return name;
    }

    /**
     * @param roots the roots
     * @return the stored form, {@code name=folder;name=folder}
     */
    public static String serialize(List<Root> roots)
    {
        StringBuilder out = new StringBuilder();
        for (Root root : roots)
        {
            if (out.length() > 0)
            {
                out.append(';');
            }
            out.append(root.name()).append('=').append(root.location());
        }
        return out.toString();
    }

    /**
     * The configuration in force: the launch override, else the preference (an unnamed entry is named and written
     * back once). Never throws; an unreadable configuration has no roots.
     *
     * @return the configuration
     */
    public static Config current()
    {
        try
        {
            String override = environment.apply(ENV);
            if (override != null && !override.isBlank())
            {
                return parse(override, null);
            }
            IEclipsePreferences node = InstanceScope.INSTANCE.getNode(PluginContext.PLUGIN_ID);
            String stored = node.get(ToolPreferences.PREF_ALLOWED_ROOTS, ToolPreferences.DEFAULT_ALLOWED_ROOTS);
            Config config = parse(stored, stored.isBlank() ? workspace() : null);
            if (config.generated() && config.problems().isEmpty())
            {
                node.put(ToolPreferences.PREF_ALLOWED_ROOTS, serialize(config.roots()));
                flush(node);
            }
            return config;
        }
        catch (RuntimeException unavailable)
        {
            return new Config(List.of(), List.of("The configuration cannot be read"), false); //$NON-NLS-1$
        }
    }

    private static void flush(IEclipsePreferences node)
    {
        try
        {
            node.flush();
        }
        catch (BackingStoreException e)
        {
            // The names stay stable without it: they are generated from the same stored list.
            Log.warning("Allowed roots: the generated names could not be saved"); //$NON-NLS-1$
        }
    }

    private static Path workspace()
    {
        return WorkspacePaths.localPath(ResourcesPlugin.getWorkspace().getRoot().getLocation());
    }

    /** @return the configured root names, in order */
    public static List<String> names()
    {
        return names(current());
    }

    private static List<String> names(Config config)
    {
        return config.roots().stream().map(Root::name).toList();
    }

    // ==================== resolution ====================

    /**
     * Resolves {@code <root>/<relative path>} to a location contained in that root: the spelling first (nothing is
     * probed for a refused one), then the root by name, then the location's real path inside the root's real path
     * (links and junctions resolved on the nearest existing ancestor). Anything unverifiable is refused.
     *
     * @param value the caller's value
     * @param parameter the parameter name, for the refusal
     * @return the location
     * @throws IllegalArgumentException a {@link Refusals#argument} naming the root names
     */
    public static Location resolve(String value, String parameter)
    {
        return resolve(value, parameter, current(), FileProbe.SYSTEM, anyPath.getAsBoolean());
    }

    /** Seam of {@link #resolve(String, String)} for windowed EDT. */
    static Location resolve(String value, String parameter, Config config, FileProbe probe)
    {
        return resolve(value, parameter, config, probe, false);
    }

    /**
     * Seam of {@link #resolve(String, String)}. With {@code anyPath} (headless EDT) a value spelled as a root address
     * still resolves through its root, and anything else is a plain path: {@code ~} is the user's home, a
     * {@code file:} URI its path, and a relative path is taken from the workspace folder.
     */
    static Location resolve(String value, String parameter, Config config, FileProbe probe, boolean anyPath)
    {
        if (value == null || value.isBlank())
        {
            throw Refusals.argument(parameter + " is required. " + advice(config)); //$NON-NLS-1$
        }
        if (anyPath)
        {
            Location rooted = rootAddress(value, config);
            return rooted != null ? rooted : plain(value, parameter);
        }
        String problem = spellingProblem(parameter, value, config, probe);
        if (problem != null)
        {
            throw Refusals.argument(problem + ". " + advice(config)); //$NON-NLS-1$
        }
        List<String> segments = segments(value);
        Root root = segments.isEmpty() ? null : find(config, segments.get(0));
        if (root == null)
        {
            throw refusal(parameter, value, "does not start with a configured root name", config); //$NON-NLS-1$
        }
        String relative = String.join("/", segments.subList(1, segments.size())); //$NON-NLS-1$
        Path path;
        try
        {
            path = relative.isEmpty() ? root.location() : root.location().resolve(relative).normalize();
        }
        catch (InvalidPathException e)
        {
            throw refusal(parameter, value, "is not a usable path", config); //$NON-NLS-1$
        }
        if (!contained(path, root.location(), probe))
        {
            throw refusal(parameter, value, "is outside its root, or its root cannot be verified", config); //$NON-NLS-1$
        }
        return new Location(root, relative, path);
    }

    /** The value's names, without empty and {@code .} segments. */
    private static List<String> segments(String value)
    {
        List<String> segments = new ArrayList<>();
        for (String segment : value.split("[/\\\\]")) //$NON-NLS-1$
        {
            if (!segment.isEmpty() && !".".equals(segment)) //$NON-NLS-1$
            {
                segments.add(segment);
            }
        }
        return segments;
    }

    /** A root address in headless EDT, not held to its root; {@code null} when the value is no root address. */
    private static Location rootAddress(String value, Config config)
    {
        if (PathSpelling.rootRelativeRule(value) != null)
        {
            return null;
        }
        List<String> segments = segments(value);
        Root root = segments.isEmpty() ? null : find(config, segments.get(0));
        if (root == null)
        {
            return null;
        }
        String relative = String.join("/", segments.subList(1, segments.size())); //$NON-NLS-1$
        try
        {
            return new Location(root, relative, relative.isEmpty() ? root.location()
                : root.location().resolve(relative).normalize());
        }
        catch (InvalidPathException e)
        {
            return null;
        }
    }

    /** Any other value in headless EDT, as a normalized absolute path. */
    private static Location plain(String value, String parameter)
    {
        String text = value.strip();
        try
        {
            Path path;
            if ("~".equals(text) || text.startsWith("~/") || text.startsWith("~\\")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            {
                path = Path.of(System.getProperty("user.home")).resolve(text.substring(Math.min(2, text.length()))); //$NON-NLS-1$
            }
            else if (text.regionMatches(true, 0, "file:", 0, 5)) //$NON-NLS-1$
            {
                path = Path.of(java.net.URI.create(text));
            }
            else
            {
                path = Path.of(text);
                if (!path.isAbsolute())
                {
                    path = workspace().resolve(path);
                }
            }
            return new Location(null, value, path.toAbsolutePath().normalize());
        }
        catch (RuntimeException e) // NOSONAR an unusable spelling, URI or a missing workspace: one refusal
        {
            throw Refusals.argument(parameter + " is not a usable path on this host; pass an absolute path."); //$NON-NLS-1$
        }
    }

    /** The one containment check: by name, then by real location. */
    static boolean contained(Path path, Path root, FileProbe probe)
    {
        try
        {
            return path.isAbsolute() && path.equals(path.normalize()) && path.startsWith(root)
                && probe.isDirectory(root) && WorkspacePaths.realLocation(path, probe).startsWith(probe.realPath(root));
        }
        catch (IOException | RuntimeException e)
        {
            return false;
        }
    }

    private static Root find(Config config, String name)
    {
        for (Root root : config.roots())
        {
            if (key(root.name()).equals(key(name)))
            {
                return root;
            }
        }
        return null;
    }

    private static String key(String name)
    {
        return name.toLowerCase(Locale.ROOT);
    }

    /** The root-relative spelling of an absolute value under a root, or {@code null}. */
    private static String insteadOf(String value, Config config)
    {
        try
        {
            return display(Path.of(value), config);
        }
        catch (InvalidPathException e)
        {
            return null;
        }
    }

    /**
     * What is wrong with how a location is spelled, before any root is looked up. An absolute, home,
     * share, device or URI value is never echoed; its root form is offered only when it resolves.
     *
     * @param subject what the value is, e.g. a parameter name
     * @param value the caller's value
     * @return the problem without advice, or {@code null} when the spelling is root-relative
     */
    public static String spellingProblem(String subject, String value)
    {
        return anyPath.getAsBoolean() ? null : spellingProblem(subject, value, current(), FileProbe.SYSTEM);
    }

    static String spellingProblem(String subject, String value, Config config, FileProbe probe)
    {
        String rule = PathSpelling.rootRelativeRule(value);
        if (rule == null)
        {
            return null;
        }
        if (!PathSpelling.ROOT_RELATIVE.equals(rule))
        {
            return subject + " '" + PathSpelling.display(value) + "' " + rule; //$NON-NLS-1$ //$NON-NLS-2$
        }
        String instead = validated(insteadOf(value, config), subject, config, probe);
        return subject + " " + rule + (instead == null ? "" : "; here that is '" + instead + "'"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    }

    /** {@code instead} when the owner itself accepts it, else {@code null}. */
    private static String validated(String instead, String subject, Config config, FileProbe probe)
    {
        if (instead == null || PathSpelling.rootRelativeRule(instead) != null)
        {
            return null;
        }
        try
        {
            resolve(instead, subject, config, probe);
            return instead;
        }
        catch (IllegalArgumentException e)
        {
            return null;
        }
    }

    private static IllegalArgumentException refusal(String parameter, String value, String rule, Config config)
    {
        return Refusals.argument(parameter + " '" + PathSpelling.display(value) + "' " + rule + ". " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + advice(config));
    }

    /**
     * What a caller does about a location: the shape and the root names, never their folders.
     *
     * @return the advice
     */
    public static String advice()
    {
        return advice(current());
    }

    private static String advice(Config config)
    {
        if (config.roots().isEmpty())
        {
            return "No usable Allowed roots are configured; ask the user to fix " + SETTINGS //$NON-NLS-1$
                + " (or " + ENV + " for a headless EDT)."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        return "Pass '<root>/<relative path>' with one of the Allowed roots: " + String.join(", ", names(config)) //$NON-NLS-1$ //$NON-NLS-2$
            + ". For another folder, ask the user to add it to " + SETTINGS + '.'; //$NON-NLS-1$
    }

    // ==================== answers ====================

    /**
     * Prints a location as {@code <root>/<relative>} of the deepest root that contains it by name.
     *
     * @param path an absolute location, may be {@code null}
     * @return the printed location, or {@code null} when no root contains it
     */
    public static String display(Path path)
    {
        return display(path, current());
    }

    static String display(Path path, Config config)
    {
        if (path == null || !path.isAbsolute())
        {
            return null;
        }
        Path normalized = path.normalize();
        Root best = null;
        for (Root root : spelledAndReal(config.roots()))
        {
            if (normalized.startsWith(root.location())
                && (best == null || root.location().getNameCount() > best.location().getNameCount()))
            {
                best = root;
            }
        }
        if (best == null)
        {
            return null;
        }
        Path rest = best.location().relativize(normalized);
        String relative = rest.toString().replace('\\', '/');
        return relative.isEmpty() ? best.name() : best.name() + '/' + relative;
    }

    /**
     * {@link #display(Path)}, or {@code fallback} for a location outside every root.
     *
     * @param path an absolute location
     * @param fallback the words to print instead of a folder outside the roots
     * @return the printed location
     */
    public static String displayOr(Path path, String fallback)
    {
        String shown = display(path);
        return shown == null ? fallback : shown;
    }

    /**
     * Re-checks a location this class resolved earlier, before a later step writes to it: some root still contains
     * it by name and by real location.
     *
     * @param path the resolved location
     * @return whether it is still contained
     */
    public static boolean contains(Path path)
    {
        if (anyPath.getAsBoolean())
        {
            return path != null;
        }
        for (Root root : current().roots())
        {
            if (contained(path, root.location(), FileProbe.SYSTEM))
            {
                return true;
            }
        }
        return false;
    }

    /** Each root as configured, plus its real location when a link or junction leads elsewhere. */
    private static List<Root> spelledAndReal(List<Root> roots)
    {
        List<Root> all = new ArrayList<>(roots);
        for (Root root : roots)
        {
            try
            {
                Path real = FileProbe.SYSTEM.realPath(root.location());
                if (real != null && !real.equals(root.location()))
                {
                    all.add(new Root(root.name(), real));
                }
            }
            catch (IOException | RuntimeException e)
            {
                // a missing root has no other spelling
            }
        }
        return all;
    }
}
