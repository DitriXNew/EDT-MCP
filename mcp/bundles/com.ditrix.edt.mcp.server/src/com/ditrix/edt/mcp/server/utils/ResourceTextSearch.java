/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IResourceVisitor;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.OperationCanceledException;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.EnclosingMethods.Place;

/**
 * The one line-by-line text scanner over a project's {@code src/} tree, shared by the
 * full-text search tools ({@code search_in_code} over {@code *.bsl} and opt-in text templates,
 * {@code search_in_dcs}
 * over {@code *.dcs}). Run it with {@link #scan(IResource)} and read the result back from the accessors:
 * the walk picks the files, then they are read and matched on a bounded pool ({@link InOrderPool}) and
 * merged in path order for code pages and in walk order for DCS.
 * <p>
 * <b>Keys and names.</b> The result maps are keyed by each file's project-relative path
 * ({@code src/...}); an answer never prints it, but names the file by its {@link SearchHit}. The
 * {@link SearchScope} decides which files are read by that same name.
 * <p>
 * <b>Counting.</b> Every file is scanned to the end, so {@link #getTotalMatches()} and the
 * per-file counts are exact; only the detailed matches (line plus context) stop at
 * {@code maxResults}, and only when details are collected at all. A line counts once however
 * many times the pattern occurs on it.
 * <p>
 * <b>Completeness.</b> A file whose lines cannot be read is skipped and counted
 * ({@link #getSkippedFiles()}); an interrupted thread stops the walk ({@link #wasInterrupted()}).
 * Either makes {@link #isComplete()} false: the absence of a match then proves nothing.
 * <p>
 * <b>A scope that selects nothing.</b> When the {@link SearchScope} rejects every file of the
 * extension, nothing was searched at all, and {@link #scopeMatchedNoFile()} says so - a bare
 * "0 matches" would read as "the text is absent".
 */
public final class ResourceTextSearch implements IResourceVisitor
{
    /** The project folder a {@code folderPrefix} is read under. */
    private static final String SRC_PREFIX = "src/"; //$NON-NLS-1$

    /** Reads a file's lines; a seam so a test can make a file unreadable. */
    @FunctionalInterface
    public interface LineReader
    {
        /**
         * @param file the file to read
         * @return its lines, without terminators
         * @throws Exception when the file cannot be read
         */
        List<String> read(IFile file) throws Exception; // NOSONAR mirrors BslModuleText.readFileLines
    }

    /** One matched line with context, or a bounded template snippet with a match column. */
    public static final class Match
    {
        private final int lineNumber;
        private final String lineText;
        private final List<String> contextLines;
        private final int column;
        private final String method;

        Match(int lineNumber, String lineText, List<String> contextLines, String method)
        {
            this(lineNumber, lineText, contextLines, 0, method);
        }

        Match(int lineNumber, String lineText, List<String> contextLines, int column)
        {
            this(lineNumber, lineText, contextLines, column, null);
        }

        private Match(int lineNumber, String lineText, List<String> contextLines, int column, String method)
        {
            this.lineNumber = lineNumber;
            this.lineText = lineText;
            this.contextLines = Collections.unmodifiableList(contextLines);
            this.column = column;
            this.method = method;
        }

        /**
         * @return the method that holds the line ({@code Function CalcPrice}) or {@code module body}; {@code null} when
         *     the search names no methods, for a template, or when the module text does not tell it
         */
        public String getMethod()
        {
            return method;
        }

        /** @return the 1-based template match column, or zero for a legacy line match */
        public int getColumn()
        {
            return column;
        }

        /** @return the 1-based number of the matched line */
        public int getLineNumber()
        {
            return lineNumber;
        }

        /**
         * @return the original matched BSL/DCS line (no line number or transform), or a template
         *     snippet capped at 300 characters
         */
        public String getLineText()
        {
            return lineText;
        }

        /** @return numbered BSL/DCS context lines, or the single unnumbered template snippet */
        public List<String> getContextLines()
        {
            return contextLines;
        }
    }

    private final Pattern pattern;
    private List<Pattern> required = List.of();
    private int lineOffset;

    private java.util.function.LongSupplier regexClock = System::nanoTime;
    private int threads = InOrderPool.defaultThreads();
    /** The files the walk picked, in walk order; read and matched by {@link #scan(IResource)}. */
    private final List<Candidate> candidates = new ArrayList<>();
    private Predicate<IFile> canMatch = file -> true;
    private final String extension;
    private final SearchScope scope;
    private final String folderPrefix;
    private final int maxResults;
    private final int contextLines;
    private final boolean collectDetails;
    private final LineReader lineReader;
    private final UnaryOperator<String> matchLineTransform;

    private final Map<String, List<Match>> matchesByFile = new LinkedHashMap<>();
    private final Map<String, Integer> matchCountByFile = new LinkedHashMap<>();
    private int totalMatches;
    private int totalMatchedFiles;
    private int skippedFiles;
    private int outsideProject;
    /** The names of the first entries not entered because they lead outside the project. */
    private final List<String> outsideProjectPaths = new ArrayList<>();
    private int collectedMatches;
    private boolean interrupted;
    private int filesOfExtension;
    private int filesInScope;
    private String firstLabelOfExtension;
    private TextTemplateSearch textTemplates;
    private Predicate<String> templateValidator;

    /** Whether the module hits name their enclosing method. */
    private boolean namesMethods;
    /** Without details: the matched files, in path order, whose methods are kept. */
    private long firstNamedFile;
    private long namedFilesEnd;
    private final Map<String, FileMethods> methodsByFile = new LinkedHashMap<>();
    /** Set by the merging caller, read on the pool: whether the next hits need their method, or none does any more. */
    private volatile boolean methodsWanted;
    private volatile boolean methodsDone = true;

    /**
     * The methods that hold a file's matches.
     *
     * @param names the distinct method names in line order; {@code module body} for matches outside any method
     * @param complete whether the method of every match is known
     */
    public record FileMethods(List<String> names, boolean complete)
    {
        private static FileMethods of(List<Place> places)
        {
            Map<String, String> names = new LinkedHashMap<>();
            for (Place place : places)
            {
                if (place != null)
                {
                    names.putIfAbsent(place.name().toLowerCase(Locale.ROOT), place.name());
                }
            }
            return new FileMethods(List.copyOf(names.values()), !places.contains(null));
        }
    }

    /**
     * Creates the opt-in BSL + literal text-template scan. The validator checks project metadata
     * inside a read boundary, after filters and before disk reads. A failed check makes the scan incomplete.
     */
    public static ResourceTextSearch withTextTemplates(Pattern pattern, SearchScope scope,
        String folderPrefix, int maxResults, int contextLines, boolean collectDetails,
        Predicate<String> templateValidator)
    {
        ResourceTextSearch search = new ResourceTextSearch(pattern, ".bsl", scope, folderPrefix, //$NON-NLS-1$
            maxResults, contextLines, collectDetails);
        search.textTemplates = new TextTemplateSearch();
        search.templateValidator = Objects.requireNonNull(templateValidator);
        return search;
    }

    /**
     * Creates a scanner that reads files with {@link BslModuleText#readFileLines(IFile)}.
     *
     * @param pattern the compiled pattern each line is matched against ({@code find()})
     * @param extension the file-name suffix to scan, e.g. {@code ".bsl"}; other files are skipped
     * @param scope the files to read, or {@code null} for every file
     * @param folderPrefix a prefix the {@code src}-relative path must start with (e.g. {@code "Documents/"}),
     *     or {@code null} for none
     * @param maxResults how many detailed matches to keep
     * @param contextLines lines of context kept before and after each detailed match
     * @param collectDetails whether to keep detailed matches at all (counts are always kept)
     */
    public ResourceTextSearch(Pattern pattern, String extension, SearchScope scope, String folderPrefix,
        int maxResults, int contextLines, boolean collectDetails)
    {
        this(pattern, extension, scope, folderPrefix, new Details(maxResults, contextLines, collectDetails),
            BslModuleText::readFileLines);
    }

    /**
     * What the scan keeps of the matches beyond their counts.
     *
     * @param maxResults how many detailed matches to keep
     * @param contextLines lines of context kept before and after each detailed match
     * @param collect whether to keep detailed matches at all (counts are always kept)
     */
    public record Details(int maxResults, int contextLines, boolean collect)
    {
    }

    /**
     * Creates a scanner with an explicit line reader (the test seam).
     *
     * @param details what the scan keeps of the matches
     * @param lineReader reads one file's lines
     * @see #ResourceTextSearch(Pattern, String, SearchScope, String, int, int, boolean)
     */
    public ResourceTextSearch(Pattern pattern, String extension, SearchScope scope, String folderPrefix,
        Details details, LineReader lineReader)
    {
        this(pattern, extension, scope, folderPrefix, details, lineReader, UnaryOperator.identity());
    }

    /**
     * Creates a scanner that transforms each source line for matching only. Detailed context and
     * line numbers still refer to the original file, including when a transform decodes a newline.
     *
     * @param details what the scan keeps of the matches
     * @param lineReader reads one file's lines
     * @param matchLineTransform transforms one source line before matching, without splitting lines
     * @see #ResourceTextSearch(Pattern, String, SearchScope, String, int, int, boolean)
     */
    public ResourceTextSearch(Pattern pattern, String extension, SearchScope scope, String folderPrefix,
        Details details, LineReader lineReader, UnaryOperator<String> matchLineTransform)
    {
        this.pattern = pattern;
        this.extension = extension;
        this.scope = scope == null ? SearchScope.ALL : scope;
        this.folderPrefix = folderPrefix;
        this.maxResults = details.maxResults();
        this.contextLines = details.contextLines();
        this.collectDetails = details.collect();
        this.lineReader = lineReader;
        this.matchLineTransform = matchLineTransform;
    }

    /**
     * The key of a resource in the result maps: its project-relative path.
     *
     * @param resource the resource
     * @return the project-relative path, {@code src/...}
     */
    public static String pathOf(IResource resource)
    {
        return resource.getProjectRelativePath().toString();
    }

    /** How the answer names an entry: a file by its {@link SearchHit}, a folder by its project-relative path. */
    private static String nameOf(IResource resource)
    {
        String path = pathOf(resource);
        return resource.getType() == IResource.FILE && !path.isEmpty() ? SearchHit.ofPath(path).label() : path;
    }

    public void requirePatterns(List<Pattern> patterns)
    {
        required = List.copyOf(patterns);
    }

    /**
     * Makes the module hits name their enclosing method: each detailed match ({@link Match#getMethod()}), or without
     * details the matched files of one page in path order ({@link #getMethodsByFile()}). Only those modules are
     * scanned for methods, and never parsed.
     *
     * @param offset how many matched lines (details) or files precede the page
     * @param limit how many files the page holds
     * @return this search
     */
    public ResourceTextSearch namingMethods(int offset, int limit)
    {
        namesMethods = true;
        lineOffset = collectDetails ? offset : 0;
        firstNamedFile = offset;
        namedFilesEnd = (long)offset + limit;
        methodsDone = false;
        updateMethodsWanted();
        return this;
    }

    /** Caller side: whether the next merged file's hits are shown, so that the pool names their methods. */
    private void updateMethodsWanted()
    {
        methodsDone = !namesMethods
            || (collectDetails ? collectedMatches >= maxResults : totalMatchedFiles >= namedFilesEnd);
        methodsWanted = !methodsDone && (collectDetails ? totalMatches >= lineOffset : totalMatchedFiles >= firstNamedFile);
    }

    /** Test seam: the monotonic clock of the per-line regex deadline. */
    ResourceTextSearch regexClock(java.util.function.LongSupplier nanoTime)
    {
        regexClock = nanoTime;
        return this;
    }

    /** Test seam: the number of pool threads that read and match the files. */
    ResourceTextSearch threads(int count)
    {
        threads = count;
        return this;
    }

    /** A file the walk picked. */
    private record Candidate(IFile file, String path, boolean template)
    {
    }

    /**
     * One file read and matched on a pool thread: the matched line indexes, the lines when details or methods may be
     * needed, and the places of the matched lines when they were wanted at that moment. A template is not read
     * there ({@link #TEMPLATE}): its budget is shared and counted in merge order.
     */
    private record FileScan(List<String> lines, int[] matchedLines, List<Place> places, Exception failure)
    {
        @Override
        public boolean equals(Object other)
        {
            return other instanceof FileScan that && Objects.equals(lines, that.lines)
                && Arrays.equals(matchedLines, that.matchedLines) && Objects.equals(places, that.places)
                && Objects.equals(failure, that.failure);
        }

        @Override
        public int hashCode()
        {
            return 31 * Objects.hash(lines, places, failure) + Arrays.hashCode(matchedLines);
        }

        /** Names only sizes: the lines are a whole file's text. */
        @Override
        public String toString()
        {
            return "FileScan[lines=" + (lines == null ? 0 : lines.size()) + ", matchedLines="
                + (matchedLines == null ? 0 : matchedLines.length) + ", failure=" + failure + "]";
        }
    }

    private static final FileScan TEMPLATE = new FileScan(null, null, null, null);

    /**
     * Walks {@code folder}, then reads and matches the picked files on the pool and merges them deterministically. A
     * regex that exceeds its per-line budget throws {@link RegexBudget.Stopped}; an interrupt of the calling
     * thread stops the scan with {@link #wasInterrupted()} and keeps what was merged before it.
     *
     * @param folder the folder to scan, usually the project's {@code src}
     * @throws CoreException when the walk fails
     */
    public void scan(IResource folder) throws CoreException
    {
        scan(folder, modules -> file -> true);
    }

    /**
     * {@link #scan(IResource)} that leaves out the modules known not to match. Text templates are always read.
     *
     * @param folder the folder to scan, usually the project's {@code src}
     * @param picker given the modules the walk picked, says whether one has to be read; {@code false} only when no
     *     line of it matches. Not asked when the walk was interrupted; the answer is asked on the pool, by several
     *     threads at once
     * @throws CoreException when the walk fails
     */
    public void scan(IResource folder, Function<List<IFile>, Predicate<IFile>> picker) throws CoreException
    {
        folder.accept(this);
        // A cancel during the last visit meets no later one.
        interrupted |= Thread.currentThread().isInterrupted();
        if (!interrupted)
        {
            canMatch = picker.apply(candidates.stream().filter(candidate -> !candidate.template())
                .map(Candidate::file).toList());
            interrupted = Thread.currentThread().isInterrupted();
        }
        finish();
    }

    /**
     * Reads and matches the files visited since the last call, as {@link #scan(IResource)} does after its walk;
     * for a caller that visits files itself.
     */
    public void finish()
    {
        if (namesMethods || textTemplates != null)
        {
            // All code pages and the shared template read budget follow path order.
            candidates.sort(Comparator.comparing(Candidate::path));
        }
        List<Candidate> picked = List.copyOf(candidates);
        candidates.clear();
        if (interrupted || picked.isEmpty())
        {
            return;
        }
        java.util.function.Consumer<Runnable> inReadScope = ProjectRestartEvidence.propagateReadScope(Runnable::run);
        try
        {
            InOrderPool.forEachInOrder(picked, candidate -> {
                if (candidate.template())
                {
                    return TEMPLATE;
                }
                FileScan[] scanned = new FileScan[1];
                inReadScope.accept(() -> scanned[0] = readAndMatch(candidate));
                return scanned[0];
            }, () -> false, threads, "MCP-text-search", //$NON-NLS-1$
                (i, scanned) -> merge(picked.get(i), scanned));
        }
        catch (OperationCanceledException cancelled)
        {
            interrupted = true;
        }
    }

    @Override
    public boolean visit(IResource resource) throws CoreException
    {
        if (Thread.currentThread().isInterrupted())
        {
            interrupted = true;
            return false;
        }

        if (resource.getType() != IResource.FILE)
        {
            if (WorkspacePaths.leavesProject(resource))
            {
                skipOutside(nameOf(resource));
                return false;
            }
            return !isOtherFamily(pathOf(resource)); // Continue visiting children
        }

        String path = pathOf(resource);
        boolean template = textTemplates != null && TextTemplateSearch.isTemplate(path);
        if (!resource.getName().endsWith(extension) && !template)
        {
            return false;
        }

        SearchHit hit = SearchHit.ofPath(path);
        filesOfExtension++;
        if (firstLabelOfExtension == null)
        {
            firstLabelOfExtension = hit.label();
        }
        if (!scope.keeps(hit))
        {
            return false;
        }
        filesInScope++;

        if (folderPrefix != null && !path.startsWith(SRC_PREFIX + folderPrefix))
        {
            return false;
        }

        try
        {
            if (template && !templateValidator.test(path))
            {
                return false; // Not a TextDocument in this owner's metadata: consume no read budget.
            }
            candidates.add(new Candidate((IFile)resource, path, template));
        }
        catch (Exception e) // NOSONAR a failed template check skips the file and is reported, never thrown
        {
            skip(path, e);
        }

        return false;
    }

    /** Whether nothing under {@code folder} has the folder prefix. A scope still counts the files it rejects there. */
    private boolean isOtherFamily(String folder)
    {
        String wanted = SRC_PREFIX + folderPrefix;
        return folderPrefix != null && scope.isEmpty() && !folder.isEmpty() && !wanted.startsWith(folder + '/')
            && !(folder + '/').startsWith(wanted);
    }

    /** A folder or file that leads outside the project is not searched, and is counted apart from read failures. */
    private void skipOutside(String name)
    {
        Log.warning("Search did not enter " + name + ": " + WorkspacePaths.LEAVES_PROJECT); //$NON-NLS-1$ //$NON-NLS-2$
        outsideProject++;
        if (outsideProjectPaths.size() < OUTSIDE_PATHS_SHOWN)
        {
            outsideProjectPaths.add(name);
        }
    }

    /** How many outside-project entries the answer names; the rest are counted. */
    public static final int OUTSIDE_PATHS_SHOWN = 5;

    /** Thrown on the pool side for a file that leads outside the project. */
    private static final class OutsideProject
        extends IOException
    {
        private static final long serialVersionUID = 1L;

        OutsideProject()
        {
            super(WorkspacePaths.LEAVES_PROJECT);
        }
    }

    private void skip(String path, Exception e)
    {
        String name = SearchHit.ofPath(path).label();
        if (e instanceof OutsideProject)
        {
            skipOutside(name);
            return;
        }
        Log.warning("Failed to search in file: " + name + " - " + e.getMessage()); //$NON-NLS-1$ //$NON-NLS-2$
        skippedFiles++;
    }

    /** Pool side: reads one module and finds its matching lines; touches no shared state. */
    private FileScan readAndMatch(Candidate candidate)
    {
        List<String> lines;
        try
        {
            if (WorkspacePaths.leavesProject(candidate.file()))
            {
                throw new OutsideProject();
            }
            if (!canMatch.test(candidate.file()))
            {
                return new FileScan(null, new int[0], null, null);
            }
            lines = lineReader.read(candidate.file());
        }
        catch (Exception e) // NOSONAR any read failure skips the file and is reported, never thrown
        {
            return new FileScan(null, null, null, e);
        }
        // Per thread and per line, so reading a large project's files never counts as matching (#1267).
        RegexBudget budget = regexBudget();
        if (!containsAll(lines, budget))
        {
            return new FileScan(null, new int[0], null, null);
        }
        int[] matched = new int[lines.size()];
        int count = 0;
        for (int i = 0; i < lines.size(); i++)
        {
            if (find(pattern, budget, matchLineTransform.apply(lines.get(i))) != null)
            {
                matched[count++] = i;
            }
        }
        matched = Arrays.copyOf(matched, count);
        List<Place> places = count > 0 && methodsWanted ? EnclosingMethods.of(lines, matched) : null;
        return new FileScan(count > 0 && (collectDetails || !methodsDone) ? lines : null, matched, places, null);
    }

    /** @return a per-line budget for a regex, or {@code null} for a literal search */
    private RegexBudget regexBudget()
    {
        return (pattern.flags() & Pattern.LITERAL) == 0 ? RegexBudget.perInput(regexClock) : null;
    }

    private boolean containsAll(List<String> lines, RegexBudget budget)
    {
        for (Pattern extra : required)
        {
            if (lines.stream().noneMatch(line -> find(extra, budget, line) != null))
            {
                return false;
            }
        }
        return true;
    }

    /** @return the matcher positioned on the line's first match, or {@code null} when the line does not match */
    private static Matcher find(Pattern pattern, RegexBudget budget, String line)
    {
        Matcher matcher = budget == null ? pattern.matcher(line) : budget.matcher(pattern, line);
        try
        {
            return matcher.find() ? matcher : null;
        }
        catch (StackOverflowError tooDeep)
        {
            throw new RegexBudget.Stopped();
        }
    }

    /** Caller side, in merge order: adds one file's matches; a template is read and matched here. */
    private void merge(Candidate candidate, FileScan scanned)
    {
        if (scanned == TEMPLATE)
        {
            mergeTemplate(candidate);
            return;
        }
        if (scanned.failure() != null)
        {
            skip(candidate.path(), scanned.failure());
            return;
        }
        int[] matched = scanned.matchedLines();
        List<String> lines = scanned.lines();
        // The first page hit can be in the middle of a file already scanned without methods.
        boolean needPlaces = collectDetails ? !methodsDone && matched.length > lineOffset - totalMatches : methodsWanted;
        List<Place> places = matched.length > 0 && needPlaces ? placesOf(scanned) : null;
        for (int n = 0; n < matched.length; n++)
        {
            int i = matched[n];
            totalMatches++;
            if (onDetailPage())
            {
                addMatch(candidate.path(), lines, i, methodAt(places, n));
            }
        }
        if (matched.length > 0)
        {
            totalMatchedFiles++;
            matchCountByFile.put(candidate.path(), matched.length);
            if (places != null && !collectDetails)
            {
                methodsByFile.put(candidate.path(), FileMethods.of(places));
            }
            updateMethodsWanted();
        }
    }

    /** Reads and matches a template here, on the caller side; a failed read skips the file and is reported. */
    private void mergeTemplate(Candidate candidate)
    {
        try
        {
            searchTemplate(candidate.file(), candidate.path());
        }
        catch (RegexBudget.Stopped stopped)
        {
            throw stopped;
        }
        catch (Exception e) // NOSONAR any read failure skips the file and is reported, never thrown
        {
            skip(candidate.path(), e);
        }
    }

    /** Adds the match on line {@code i} (0-based) with its context lines. */
    private boolean onDetailPage()
    {
        return collectDetails && totalMatches > lineOffset && collectedMatches < maxResults;
    }

    private void addMatch(String path, List<String> lines, int i, String method)
    {
        int from = Math.max(0, i - contextLines);
        int to = Math.min(lines.size() - 1, i + contextLines);
        List<String> context = new ArrayList<>();
        for (int j = from; j <= to; j++)
        {
            context.add((j + 1) + ": " + lines.get(j)); //$NON-NLS-1$
        }
        matchesByFile.computeIfAbsent(path, k -> new ArrayList<>()).add(new Match(i + 1, lines.get(i), context, method));
        collectedMatches++;
    }

    /** The places of a module's matched lines: from the pool, or found here when it ran before they were wanted. */
    private static List<Place> placesOf(FileScan scanned)
    {
        return scanned.places() != null ? scanned.places()
            : EnclosingMethods.of(scanned.lines(), scanned.matchedLines());
    }

    private static String methodAt(List<Place> places, int index)
    {
        Place place = places == null ? null : places.get(index);
        return place == null ? null : place.label();
    }

    private void searchTemplate(IFile file, String path) throws IOException
    {
        if (WorkspacePaths.leavesProject(file))
        {
            throw new OutsideProject();
        }
        List<String> lines = textTemplates.read(file);
        if (lines == null)
        {
            return; // A template limit skip is reported separately from an I/O failure.
        }
        RegexBudget budget = regexBudget();
        if (!containsAll(lines, budget))
        {
            return;
        }
        int fileMatches = 0;
        for (int i = 0; i < lines.size(); i++)
        {
            Matcher matcher = find(pattern, budget, matchLineTransform.apply(lines.get(i)));
            if (matcher == null)
            {
                continue;
            }
            totalMatches++;
            fileMatches++;
            if (onDetailPage())
            {
                String snippet = TextTemplateSearch.snippet(lines.get(i), matcher.start());
                matchesByFile.computeIfAbsent(path, k -> new ArrayList<>())
                    .add(new Match(i + 1, snippet, List.of(snippet), matcher.start() + 1));
                collectedMatches++;
            }
        }
        if (fileMatches > 0)
        {
            totalMatchedFiles++;
            matchCountByFile.put(path, fileMatches);
            updateMethodsWanted();
        }
    }

    /** @return detailed matches by project-relative path, in merge order (empty unless details are collected) */
    public Map<String, List<Match>> getMatchesByFile()
    {
        return Collections.unmodifiableMap(matchesByFile);
    }

    /** @return the exact match count of every matched file by project-relative path, in merge order */
    public Map<String, Integer> getMatchCountByFile()
    {
        return Collections.unmodifiableMap(matchCountByFile);
    }

    /** @return whether the search was asked to name the methods of its module hits */
    public boolean namesMethods()
    {
        return namesMethods;
    }

    /** @return the methods that hold the matches of the page's modules by project-relative path, without details only */
    public Map<String, FileMethods> getMethodsByFile()
    {
        return Collections.unmodifiableMap(methodsByFile);
    }

    /** @return the exact number of matched lines across every scanned file */
    public int getTotalMatches()
    {
        return totalMatches;
    }

    /** @return the number of files with at least one match */
    public int getTotalMatchedFiles()
    {
        return totalMatchedFiles;
    }

    /** @return the number of detailed matches kept (at most {@code maxResults}) */
    public int getShownMatches()
    {
        return collectedMatches;
    }

    /** @return the number of files skipped because reading or template metadata verification failed */
    public int getSkippedFiles()
    {
        return skippedFiles;
    }

    /** @return the folders and files not searched because they lead outside the project */
    public int getOutsideProjectEntries()
    {
        return outsideProject;
    }

    /**
     * @return the names of the first {@link #OUTSIDE_PATHS_SHOWN} entries not searched: a file by its
     *     {@link SearchHit#label()}, a folder by its project-relative path
     */
    public List<String> getOutsideProjectPaths()
    {
        return Collections.unmodifiableList(outsideProjectPaths);
    }

    /** @return whether the walk stopped on an interrupted thread */
    public boolean wasInterrupted()
    {
        return interrupted;
    }

    /** @return {@code true} when every candidate file was read and the walk was not interrupted */
    public boolean isComplete()
    {
        return !interrupted && skippedFiles == 0 && outsideProject == 0 && (textTemplates == null || textTemplates.isComplete());
    }

    /** @return the opt-in template budget/status, or null for the legacy scan */
    public TextTemplateSearch getTextTemplates()
    {
        return textTemplates;
    }

    /**
     * @return {@code true} when a scope was given, the walk finished, and the scope rejected every one of
     *     the (at least one) files of the extension - nothing was searched
     */
    public boolean scopeMatchedNoFile()
    {
        return !scope.isEmpty() && !interrupted && filesOfExtension > 0 && filesInScope == 0;
    }

    /** @return how many files of the extension the walk met, before any scope */
    public int getFilesOfExtension()
    {
        return filesOfExtension;
    }

    /** @return the {@link SearchHit#label()} of the first file of the extension met, or {@code null} for none */
    public String getFirstLabelOfExtension()
    {
        return firstLabelOfExtension;
    }
}
