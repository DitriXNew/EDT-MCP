/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import org.apache.lucene.index.Term;
import org.apache.lucene.search.BooleanClause;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.RegexpQuery;
import org.apache.lucene.search.TermQuery;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;

import com._1c.g5.v8.dt.search.core.text.ITextSearchIndex;
import com._1c.g5.v8.dt.search.core.text.ITextSearchIndexProvider;
import com._1c.g5.v8.dt.search.core.text.ITextSearchQuery;
import com.ditrix.edt.mcp.server.host.Log;

/**
 * Asks the text index EDT keeps for its own search which modules can hold a literal, so that a search reads only
 * those. The index only picks files: a caller still matches their lines, so a file picked in vain costs one read,
 * and only a file left out would lose a match.
 * <p>
 * EDT writes a changed module into the index some time after the change, and no state of EDT tells when: it reads as
 * finished while the change still waits for the next workspace build. So a module is left out only while it has the
 * time stamp it had when its text was found in the index ({@link #canHold}). The index is used once EDT has finished
 * building the project and the modules changed last are found in it. In any other case {@link #unavailable()}
 * says why, and every file is accepted.
 */
public final class ModuleTextIndex
{
    /** EDT stores a line longer than 31,768 bytes as blocks that repeat this many characters of the previous one. */
    private static final int REPEATED_CHARS = 8;

    /** How much of a long text picks the files. */
    private static final int PICKING_CHARS = 64;

    /** A text on more lines than this picks no modules: collecting them all costs more than reading every module. */
    static final int COMMON = 10_000;

    /** How many modules in a row have to be in an index that was not used before. */
    static final int COMPARED_FIRST = 50;

    /** How many modules one query compares. */
    private static final int COMPARED_AT_ONCE = 100;

    /**
     * The languages in which {@link String#toLowerCase()} looks at the letters around one, e.g. Turkish
     * {@code "I\u0307"} gives {@code "i"}. A lower-case line of the index then holds what no expression built letter
     * by letter can match.
     */
    private static final Set<String> CONTEXTUAL_LOWER_CASE = Set.of("tr", "az", "lt"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

    /** What the index stores with a line besides its text: a byte order mark, the line's end, the mark of the end. */
    private static final Pattern LINE_ENDS = Pattern.compile("^\\uFEFF|[\\r\\n\\uFFFF]+$"); //$NON-NLS-1$

    /** EDT makes a new index when a project is opened or cleaned. */
    private static final Map<ITextSearchIndex, Contents> INDEXES = Collections.synchronizedMap(new WeakHashMap<>());

    /** What one index is known to hold. */
    static final class Contents
    {
        /** The stamp each module had when its text was in the index, or {@code null} until the index was used. */
        private volatile Map<IFile, Stamp> held;
        /** The modules a search read because they have another stamp. */
        private final Set<IFile> changed = ConcurrentHashMap.newKeySet();
    }

    /**
     * The state of a module in the workspace. A refresh takes the time of the file over at once and tells its
     * listeners after the last file, so a stamp shows the change before any event does.
     */
    private record Stamp(long file, long modification)
    {
        static Stamp of(IFile module)
        {
            return new Stamp(module.getLocalTimeStamp(), module.getModificationStamp());
        }
    }

    private final String unavailable;
    /** The modules the index named, and what it held before it was asked; both {@code null} to accept every module. */
    private final Set<IFile> named;
    private final Map<IFile, Stamp> held;
    private final Set<IFile> changed;

    private ModuleTextIndex(String unavailable, Set<IFile> named, Map<IFile, Stamp> held, Set<IFile> changed)
    {
        this.unavailable = unavailable;
        this.named = named;
        this.held = held;
        this.changed = changed;
    }

    /**
     * Looks {@code literal} up in the index of {@code project}.
     *
     * @param project the project to search
     * @param modules the modules of the project the search would read
     * @param literal the text one line has to contain
     * @param caseSensitive whether the case has to match
     * @return the answer
     */
    public static ModuleTextIndex lookUp(IProject project, List<IFile> modules, String literal, boolean caseSensitive)
    {
        try
        {
            if (!StandardCharsets.UTF_8.name().equalsIgnoreCase(project.getDefaultCharset()))
            {
                return unavailable("it reads modules as UTF-8, and the project's encoding is " //$NON-NLS-1$
                    + project.getDefaultCharset());
            }
            ITextSearchIndexProvider provider = EdtAccess.projects().getTextSearchIndexProvider();
            ITextSearchIndex index = provider == null ? null : provider.get(project);
            if (index == null || Boolean.getBoolean("disableFTS")) //$NON-NLS-1$
            {
                return unavailable("this EDT keeps none for the project"); //$NON-NLS-1$
            }
            // A clean takes the index from the provider first, then empties it while it still answers.
            return lookUp(index, INDEXES.computeIfAbsent(index, i -> new Contents()),
                () -> BuildUtils.probeValidation(project) == BuildUtils.Validation.VALIDATED,
                () -> provider.get(project) == index, () -> modulesOf(project), modules, literal, caseSensitive);
        }
        catch (CoreException | RuntimeException | LinkageError e)
        {
            return failed(e);
        }
    }

    /**
     * The lookup itself, over any index and any project.
     *
     * @param finished whether EDT has finished building the project
     * @param current whether the project still has this index
     * @param everyModule every module of the project
     * @param modules the modules the search would read
     */
    static ModuleTextIndex lookUp(ITextSearchIndex index, Contents contents, BooleanSupplier finished,
        BooleanSupplier current, Supplier<List<IFile>> everyModule, List<IFile> modules, String literal,
        boolean caseSensitive)
    {
        try
        {
            // Taken before the index is asked: what another search finds in it later may be missing in this answer.
            if (!caseSensitive && CONTEXTUAL_LOWER_CASE.contains(Locale.getDefault().getLanguage()))
            {
                return unavailable("the default locale gives letters their lower case by the letters around them"); //$NON-NLS-1$
            }
            Map<IFile, Stamp> held = bringUpToDate(index, contents, finished, everyModule, modules);
            if (held == null)
            {
                return unavailable("EDT has not finished building the project"); //$NON-NLS-1$
            }
            Set<IFile> named = new HashSet<>();
            // EDT calls back for every match of its own pattern inside a line, and for every block of a long line.
            Set<Line> found = new HashSet<>();
            search(index, lineQuery(literal, caseSensitive), (file, line, number) -> {
                if (found.add(new Line(file, number)) && found.size() > COMMON)
                {
                    throw new TooCommon();
                }
                named.add(file);
            });
            stopIfInterrupted();
            if (!current.getAsBoolean())
            {
                return unavailable("EDT replaced it during the search"); //$NON-NLS-1$
            }
            return new ModuleTextIndex(null, named, held, contents.changed);
        }
        catch (TooCommon e)
        {
            return new ModuleTextIndex(null, null, null, null);
        }
        catch (IOException | RuntimeException e)
        {
            return failed(e);
        }
    }

    /**
     * Looks for the changed modules in the index once EDT has finished building.
     *
     * @return the stamps of the modules the index holds, or {@code null} while it is not known to be filled
     */
    private static Map<IFile, Stamp> bringUpToDate(ITextSearchIndex index, Contents contents, BooleanSupplier finished,
        Supplier<List<IFile>> everyModule, List<IFile> modules) throws IOException
    {
        Map<IFile, Stamp> held = contents.held;
        if (held != null && contents.changed.isEmpty() || !finished.getAsBoolean())
        {
            return held;
        }
        // Replaced, not changed: a search that is reading keeps the stamps it began with.
        Map<IFile, Stamp> now;
        if (held == null)
        {
            now = firstStamps(index, modules, everyModule);
        }
        else
        {
            List<IFile> compared = List.copyOf(contents.changed);
            // One that is still missing in the index is met again by the search.
            contents.changed.removeAll(compared);
            now = new HashMap<>(held);
            now.putAll(stampsOfHeld(index, compared));
        }
        if (now != null)
        {
            contents.held = now;
        }
        return now;
    }

    /**
     * The modules an index that was not used before holds. It counts as filled once most of the
     * {@link #COMPARED_FIRST} modules of the project changed last are in it, whatever the search covers: a module that
     * is never held, such as one with a line long enough for blocks, cannot then decide it. Then every module of the
     * search is compared, since the text index can lag behind a finished build for any of them. One the search does
     * not read is compared when a later search reads it, as a changed one.
     *
     * @return the stamps, or {@code null} while the index is not known to be filled
     */
    private static Map<IFile, Stamp> firstStamps(ITextSearchIndex index, List<IFile> modules,
        Supplier<List<IFile>> everyModule) throws IOException
    {
        Map<IFile, Long> times = new HashMap<>();
        everyModule.get().forEach(module -> times.put(module, module.getLocalTimeStamp()));
        List<IFile> lastChanged = times.keySet().stream()
            .sorted(Comparator.comparing(times::get, Comparator.reverseOrder())).limit(COMPARED_FIRST).toList();
        Map<IFile, Stamp> stamps = stampsOfHeld(index, lastChanged);
        if (stamps.size() * 2 < lastChanged.size())
        {
            return null;
        }
        Set<IFile> compared = new HashSet<>(lastChanged);
        stamps.putAll(stampsOfHeld(index, modules.stream().filter(module -> !compared.contains(module)).toList()));
        return stamps;
    }

    /** The modules whose text is in the index now, with the stamps they had before the text was read. */
    private static Map<IFile, Stamp> stampsOfHeld(ITextSearchIndex index, List<IFile> modules) throws IOException
    {
        // A change while the text is being read leaves an old stamp behind.
        Map<IFile, Stamp> stamps = new HashMap<>();
        modules.forEach(module -> stamps.put(module, Stamp.of(module)));
        stamps.keySet().retainAll(heldBy(index, modules));
        return stamps;
    }

    /** The modules every line of which is in the index now. One with a line long enough for blocks never is. */
    private static Set<IFile> heldBy(ITextSearchIndex index, Collection<IFile> modules) throws IOException
    {
        Set<IFile> held = new HashSet<>();
        List<IFile> all = List.copyOf(modules);
        for (int from = 0; from < all.size(); from += COMPARED_AT_ONCE)
        {
            Map<IFile, Map<Long, String>> missing = new HashMap<>();
            BooleanQuery.Builder paths = new BooleanQuery.Builder();
            for (IFile module : all.subList(from, Math.min(from + COMPARED_AT_ONCE, all.size())))
            {
                stopIfInterrupted();
                missing.put(module, linesOf(module));
                paths.add(new TermQuery(new Term("filePath", module.getProjectRelativePath().toString())), //$NON-NLS-1$
                    BooleanClause.Occur.SHOULD);
            }
            search(index, paths.build(), (file, line, number) -> {
                Map<Long, String> lines = missing.get(file);
                if (lines != null)
                {
                    lines.remove(number, LINE_ENDS.matcher(line).replaceAll("")); //$NON-NLS-1$
                }
            });
            missing.forEach((module, lines) -> {
                if (lines.isEmpty())
                {
                    held.add(module);
                }
            });
        }
        return held;
    }

    /** The lines of a module that are not empty, by number; none when the module is gone. */
    private static Map<Long, String> linesOf(IFile module)
    {
        Map<Long, String> lines = new HashMap<>();
        if (module.exists())
        {
            try
            {
                if (WorkspacePaths.leavesProject(module))
                {
                    throw new IOException(WorkspacePaths.LEAVES_PROJECT);
                }
                long number = 0;
                for (String line : BslModuleText.readFileLines(module))
                {
                    number++;
                    if (!line.isEmpty())
                    {
                        lines.put(number, line);
                    }
                }
            }
            catch (Exception e) // NOSONAR the search reads the module again and reports it
            {
                lines.put(0L, "unreadable"); //$NON-NLS-1$
            }
        }
        return lines;
    }

    /** Every module of the project; only the workspace tree is read. */
    private static List<IFile> modulesOf(IProject project)
    {
        List<IFile> modules = new ArrayList<>();
        try
        {
            project.accept(resource -> {
                stopIfInterrupted();
                if (resource.getType() == IResource.FILE && "bsl".equalsIgnoreCase(resource.getFileExtension())) //$NON-NLS-1$
                {
                    modules.add((IFile)resource);
                }
                return true;
            });
        }
        catch (CoreException e)
        {
            throw new IllegalStateException(e);
        }
        return modules;
    }

    /** A line of a module, as the index numbers it. */
    private record Line(IFile file, long number)
    {
    }

    /** A cancelled search stops between modules: EDT returns from its callbacks then, but goes on to the last line. */
    private static void stopIfInterrupted()
    {
        if (Thread.currentThread().isInterrupted())
        {
            throw new OperationCanceledException();
        }
    }

    /** Ends a search that found more than {@link #COMMON} lines. */
    private static final class TooCommon
        extends RuntimeException
    {
        private static final long serialVersionUID = 1L;

        TooCommon()
        {
            super(null, null, false, false);
        }
    }

    private interface LineConsumer
    {
        void accept(IFile file, String line, long number);
    }

    private static void search(ITextSearchIndex index, Query query, LineConsumer lines) throws IOException
    {
        stopIfInterrupted();
        index.search(new LineQuery(query), (file, line, start, length, offset, number) -> lines.accept(file, line, number),
            new NullProgressMonitor()
            {
                @Override
                public boolean isCanceled()
                {
                    return Thread.currentThread().isInterrupted();
                }
            });
    }

    private static ModuleTextIndex unavailable(String reason)
    {
        return new ModuleTextIndex(reason, null, null, null);
    }

    private static ModuleTextIndex failed(Throwable e)
    {
        if (!Thread.currentThread().isInterrupted())
        {
            Log.warning("Could not search EDT's text index: " + e); //$NON-NLS-1$
        }
        return unavailable("it could not be read"); //$NON-NLS-1$
    }

    /** @return why the index was not asked, as the end of a sentence about it, or {@code null} when it was */
    public String unavailable()
    {
        return unavailable;
    }

    /**
     * Any thread may ask.
     *
     * @param module a module
     * @return whether the module may hold the text, and so has to be read
     */
    public boolean canHold(IFile module)
    {
        if (held == null || named.contains(module))
        {
            return true;
        }
        // In this order: a refresh in between changes the stamp. A file changed outside EDT keeps it until the refresh.
        if (module.isSynchronized(IResource.DEPTH_ZERO) && Stamp.of(module).equals(held.get(module)) && isUtf8(module))
        {
            return false;
        }
        changed.add(module);
        return true;
    }

    /** Whether the module is read the way EDT reads it for the index. */
    private static boolean isUtf8(IFile module)
    {
        try
        {
            String own = module.getCharset(false);
            return StandardCharsets.UTF_8.name()
                .equalsIgnoreCase(own != null ? own : module.getParent().getDefaultCharset());
        }
        catch (CoreException e)
        {
            return false;
        }
    }

    /** The lines, and the blocks of a long line, that may hold {@code literal}. */
    private static Query lineQuery(String literal, boolean caseSensitive)
    {
        return new RegexpQuery(new Term(caseSensitive ? "text" : "textLowerCase", expression(literal, caseSensitive))); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private record LineQuery(Query getQuery) implements ITextSearchQuery
    {
        /** EDT looks for this inside each line it found; the lines are matched by the caller, so any will do. */
        @Override
        public String getSearchString()
        {
            return "*"; //$NON-NLS-1$
        }

        @Override
        public boolean isCaseSensitive()
        {
            return true;
        }

        @Override
        public boolean isWholeWord()
        {
            return false;
        }
    }

    /**
     * The Lucene expression for a stored line that contains {@code literal}. A text of more than nine characters can
     * also lie across two blocks of a long line. The second block then starts with an end of the text, nine
     * characters or longer.
     */
    static String expression(String literal, boolean caseSensitive)
    {
        // Characters outside the basic plane are left to the caller, with everything after them.
        String[] parts = literal.chars().limit(PICKING_CHARS).takeWhile(c -> !Character.isSurrogate((char)c))
            .mapToObj(c -> caseSensitive ? escaped((char)c) : anyCase((char)c)).toArray(String[]::new);
        StringBuilder text = new StringBuilder(".*").append(String.join("", parts)); //$NON-NLS-1$ //$NON-NLS-2$
        int certain = REPEATED_CHARS + 1;
        if (parts.length > certain)
        {
            StringBuilder end = new StringBuilder();
            for (int i = 1; i < parts.length; i++)
            {
                end.append(parts[i]);
                if (i < parts.length - certain)
                {
                    end.insert(0, '(').append(")?"); //$NON-NLS-1$
                }
            }
            text.append('|').append(end);
        }
        return "(" + text + ").*"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static String escaped(char c)
    {
        return Character.isLetterOrDigit(c) ? String.valueOf(c) : "\\" + c; //$NON-NLS-1$
    }

    /** What the index, which stores lower-case lines, can hold where the search accepts {@code c} in any case. */
    private static String anyCase(char c)
    {
        char folded = fold(c);
        String others = LowerCase.OTHERS.get(folded);
        return others == null ? escaped(folded) : '(' + escaped(folded) + others + ')';
    }

    /** The case folding of a {@link java.util.regex.Pattern} with {@code UNICODE_CASE}. */
    private static char fold(char c)
    {
        return Character.toLowerCase(Character.toUpperCase(c));
    }

    /** The characters whose lower case is not their folding, e.g. the Turkish dotted and dotless i. */
    private static final class LowerCase
    {
        static final Map<Character, String> OTHERS = new HashMap<>();
        static
        {
            for (int i = 0; i < Character.MIN_SURROGATE; i++)
            {
                char c = (char)i;
                String stored = String.valueOf(c).toLowerCase(Locale.getDefault());
                if (!stored.equals(String.valueOf(fold(c))))
                {
                    OTHERS.merge(fold(c), '|' + stored, String::concat);
                }
            }
        }
    }
}
