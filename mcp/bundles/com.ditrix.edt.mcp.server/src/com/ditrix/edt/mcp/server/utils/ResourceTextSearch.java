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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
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

/**
 * The one line-by-line text scanner over a project's {@code src/} tree, shared by the
 * full-text search tools ({@code search_in_code} over {@code *.bsl} and opt-in text templates,
 * {@code search_in_dcs}
 * over {@code *.dcs}). Run it with {@link #scan(IResource)} and read the result back from the accessors:
 * the walk picks the files, then they are read and matched on a bounded pool ({@link InOrderPool}) and
 * merged in walk order, so the result is the one a serial walk gives.
 * <p>
 * <b>Display path.</b> Every file is identified by its project-relative path with the leading
 * {@code src/} removed (e.g. {@code Reports/Stock/Templates/Main/Template.dcs}). The same string
 * is what {@code fileMask} is matched against, what {@code folderPrefix} must start with, and
 * what the result maps are keyed by - so a caller never sees one path in a filter and another
 * in the output.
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
 * <b>A mask that selects nothing.</b> When the {@code fileMask} ({@link PathMask}) rejects every
 * file of the extension, nothing was searched at all, and {@link #fileMaskMatchedNoFile()} says so
 * - a bare "0 matches" would read as "the text is absent".
 */
public final class ResourceTextSearch implements IResourceVisitor
{
    /** The leading project folder stripped from every display path. */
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

        Match(int lineNumber, String lineText, List<String> contextLines)
        {
            this(lineNumber, lineText, contextLines, 0);
        }

        Match(int lineNumber, String lineText, List<String> contextLines, int column)
        {
            this.lineNumber = lineNumber;
            this.lineText = lineText;
            this.contextLines = Collections.unmodifiableList(contextLines);
            this.column = column;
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
    private java.util.function.LongSupplier regexClock = System::nanoTime;
    private int threads = InOrderPool.defaultThreads();
    /** The files the walk picked, in walk order; read and matched by {@link #scan(IResource)}. */
    private final List<Candidate> candidates = new ArrayList<>();
    private final String extension;
    private final PathMask fileMask;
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
    /** The src-relative paths of the first entries not entered because they lead outside the project. */
    private final List<String> outsideProjectPaths = new ArrayList<>();
    private int collectedMatches;
    private boolean interrupted;
    private int filesOfExtension;
    private int filesSelectedByMask;
    private String firstPathOfExtension;
    private TextTemplateSearch textTemplates;
    private Predicate<String> templateValidator;

    /**
     * Creates the opt-in BSL + literal text-template scan. The validator checks project metadata
     * inside a read boundary, after filters and before disk reads. A failed check makes the scan incomplete.
     */
    public static ResourceTextSearch withTextTemplates(Pattern pattern, String fileMask,
        String folderPrefix, int maxResults, int contextLines, boolean collectDetails,
        Predicate<String> templateValidator)
    {
        ResourceTextSearch search = new ResourceTextSearch(pattern, ".bsl", fileMask, folderPrefix, //$NON-NLS-1$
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
     * @param fileMask the display-path filter read by {@link PathMask#of(String)} (a
     *     case-insensitive substring, or a glob when it holds {@code *} or {@code ?}), or
     *     {@code null}/empty for no mask
     * @param folderPrefix a prefix the display path must start with (e.g. {@code "Documents/"}),
     *     or {@code null} for none
     * @param maxResults how many detailed matches to keep
     * @param contextLines lines of context kept before and after each detailed match
     * @param collectDetails whether to keep detailed matches at all (counts are always kept)
     */
    public ResourceTextSearch(Pattern pattern, String extension, String fileMask, String folderPrefix,
        int maxResults, int contextLines, boolean collectDetails)
    {
        this(pattern, extension, fileMask, folderPrefix, maxResults, contextLines, collectDetails,
            BslModuleText::readFileLines);
    }

    /**
     * Creates a scanner with an explicit line reader (the test seam).
     *
     * @param lineReader reads one file's lines
     * @see #ResourceTextSearch(Pattern, String, String, String, int, int, boolean)
     */
    public ResourceTextSearch(Pattern pattern, String extension, String fileMask, String folderPrefix,
        int maxResults, int contextLines, boolean collectDetails, LineReader lineReader)
    {
        this(pattern, extension, fileMask, folderPrefix, maxResults, contextLines, collectDetails,
            lineReader, UnaryOperator.identity());
    }

    /**
     * Creates a scanner that transforms each source line for matching only. Detailed context and
     * line numbers still refer to the original file, including when a transform decodes a newline.
     *
     * @param lineReader reads one file's lines
     * @param matchLineTransform transforms one source line before matching, without splitting lines
     * @see #ResourceTextSearch(Pattern, String, String, String, int, int, boolean)
     */
    public ResourceTextSearch(Pattern pattern, String extension, String fileMask, String folderPrefix,
        int maxResults, int contextLines, boolean collectDetails, LineReader lineReader,
        UnaryOperator<String> matchLineTransform)
    {
        this.pattern = pattern;
        this.extension = extension;
        this.fileMask = PathMask.of(fileMask);
        this.folderPrefix = folderPrefix;
        this.maxResults = maxResults;
        this.contextLines = contextLines;
        this.collectDetails = collectDetails;
        this.lineReader = lineReader;
        this.matchLineTransform = matchLineTransform;
    }

    /**
     * The display path of a resource: its project-relative path without the leading
     * {@code src/}.
     *
     * @param resource the resource
     * @return the display path
     */
    public static String displayPath(IResource resource)
    {
        String relativePath = resource.getProjectRelativePath().toString();
        if (relativePath.startsWith(SRC_PREFIX))
        {
            return relativePath.substring(SRC_PREFIX.length());
        }
        return relativePath;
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
    private record Candidate(IFile file, String displayPath, boolean template)
    {
    }

    /**
     * One file read and matched on a pool thread: the matched line indexes, and the lines when details may be
     * needed. A template is not read there ({@link #TEMPLATE}): its budget is shared and counted in walk order.
     */
    private record FileScan(List<String> lines, int[] matchedLines, Exception failure)
    {
        @Override
        public boolean equals(Object other)
        {
            return other instanceof FileScan that && Objects.equals(lines, that.lines)
                && Arrays.equals(matchedLines, that.matchedLines) && Objects.equals(failure, that.failure);
        }

        @Override
        public int hashCode()
        {
            return 31 * (31 * Objects.hashCode(lines) + Arrays.hashCode(matchedLines)) + Objects.hashCode(failure);
        }

        /** Names only sizes: the lines are a whole file's text. */
        @Override
        public String toString()
        {
            return "FileScan[lines=" + (lines == null ? 0 : lines.size()) + ", matchedLines="
                + (matchedLines == null ? 0 : matchedLines.length) + ", failure=" + failure + "]";
        }
    }

    private static final FileScan TEMPLATE = new FileScan(null, null, null);

    /**
     * Walks {@code folder}, then reads and matches the picked files on the pool and merges them in walk order. A
     * regex that exceeds its per-line budget throws {@link RegexBudget.Stopped}; an interrupt of the calling
     * thread stops the scan with {@link #wasInterrupted()} and keeps what was merged before it.
     *
     * @param folder the folder to scan, usually the project's {@code src}
     * @throws CoreException when the walk fails
     */
    public void scan(IResource folder) throws CoreException
    {
        folder.accept(this);
        finish();
    }

    /**
     * Reads and matches the files visited since the last call, as {@link #scan(IResource)} does after its walk;
     * for a caller that visits files itself.
     */
    public void finish()
    {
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
                skipOutside(displayPath(resource));
                return false;
            }
            return true; // Continue visiting children
        }

        boolean template = textTemplates != null && TextTemplateSearch.isTemplate(displayPath(resource));
        if (!resource.getName().endsWith(extension) && !template)
        {
            return false;
        }

        String displayPath = displayPath(resource);

        filesOfExtension++;
        if (firstPathOfExtension == null)
        {
            firstPathOfExtension = displayPath;
        }
        if (!fileMask.matches(displayPath))
        {
            return false;
        }
        filesSelectedByMask++;

        if (folderPrefix != null && !displayPath.startsWith(folderPrefix))
        {
            return false;
        }

        try
        {
            if (template && !templateValidator.test(displayPath))
            {
                return false; // Not a TextDocument in this owner's metadata: consume no read budget.
            }
            candidates.add(new Candidate((IFile)resource, displayPath, template));
        }
        catch (Exception e) // NOSONAR a failed template check skips the file and is reported, never thrown
        {
            skip(displayPath, e);
        }

        return false;
    }

    /** A folder or file that leads outside the project is not searched, and is counted apart from read failures. */
    private void skipOutside(String displayPath)
    {
        Log.warning("Search did not enter " + displayPath + ": " + WorkspacePaths.LEAVES_PROJECT); //$NON-NLS-1$ //$NON-NLS-2$
        outsideProject++;
        if (outsideProjectPaths.size() < OUTSIDE_PATHS_SHOWN)
        {
            outsideProjectPaths.add(displayPath);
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

    private void skip(String displayPath, Exception e)
    {
        if (e instanceof OutsideProject)
        {
            skipOutside(displayPath);
            return;
        }
        Log.warning("Failed to search in file: " + displayPath + " - " + e.getMessage()); //$NON-NLS-1$ //$NON-NLS-2$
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
            lines = lineReader.read(candidate.file());
        }
        catch (Exception e) // NOSONAR any read failure skips the file and is reported, never thrown
        {
            return new FileScan(null, null, e);
        }
        // Per thread and per line, so reading a large project's files never counts as matching (#1267).
        RegexBudget budget = regexBudget();
        int[] matched = new int[lines.size()];
        int count = 0;
        for (int i = 0; i < lines.size(); i++)
        {
            if (find(budget, matchLineTransform.apply(lines.get(i))) != null)
            {
                matched[count++] = i;
            }
        }
        return new FileScan(count > 0 && collectDetails ? lines : null, java.util.Arrays.copyOf(matched, count),
            null);
    }

    /** @return a per-line budget for a regex, or {@code null} for a literal search */
    private RegexBudget regexBudget()
    {
        return (pattern.flags() & Pattern.LITERAL) == 0 ? RegexBudget.perInput(regexClock) : null;
    }

    /** @return the matcher positioned on the line's first match, or {@code null} when the line does not match */
    private Matcher find(RegexBudget budget, String line)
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

    /** Caller side, in walk order: adds one file's matches; a template is read and matched here. */
    private void merge(Candidate candidate, FileScan scanned)
    {
        if (scanned == TEMPLATE)
        {
            try
            {
                searchTemplate(candidate.file(), candidate.displayPath());
            }
            catch (RegexBudget.Stopped stopped)
            {
                throw stopped;
            }
            catch (Exception e) // NOSONAR any read failure skips the file and is reported, never thrown
            {
                skip(candidate.displayPath(), e);
            }
            return;
        }
        if (scanned.failure() != null)
        {
            skip(candidate.displayPath(), scanned.failure());
            return;
        }
        int[] matched = scanned.matchedLines();
        List<String> lines = scanned.lines();
        for (int i : matched)
        {
            totalMatches++;
            if (lines != null && collectedMatches < maxResults)
            {
                int from = Math.max(0, i - contextLines);
                int to = Math.min(lines.size() - 1, i + contextLines);
                List<String> context = new ArrayList<>();
                for (int j = from; j <= to; j++)
                {
                    context.add((j + 1) + ": " + lines.get(j)); //$NON-NLS-1$
                }
                matchesByFile.computeIfAbsent(candidate.displayPath(), k -> new ArrayList<>())
                    .add(new Match(i + 1, lines.get(i), context));
                collectedMatches++;
            }
        }
        if (matched.length > 0)
        {
            totalMatchedFiles++;
            matchCountByFile.put(candidate.displayPath(), matched.length);
        }
    }

    private void searchTemplate(IFile file, String displayPath) throws IOException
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
        int fileMatches = 0;
        for (int i = 0; i < lines.size(); i++)
        {
            Matcher matcher = find(budget, matchLineTransform.apply(lines.get(i)));
            if (matcher == null)
            {
                continue;
            }
            totalMatches++;
            fileMatches++;
            if (collectDetails && collectedMatches < maxResults)
            {
                String snippet = TextTemplateSearch.snippet(lines.get(i), matcher.start());
                matchesByFile.computeIfAbsent(displayPath, k -> new ArrayList<>())
                    .add(new Match(i + 1, snippet, List.of(snippet), matcher.start() + 1));
                collectedMatches++;
            }
        }
        if (fileMatches > 0)
        {
            totalMatchedFiles++;
            matchCountByFile.put(displayPath, fileMatches);
        }
    }

    /** @return detailed matches by display path, in walk order (empty unless details are collected) */
    public Map<String, List<Match>> getMatchesByFile()
    {
        return Collections.unmodifiableMap(matchesByFile);
    }

    /** @return the exact match count of every matched file by display path, in walk order */
    public Map<String, Integer> getMatchCountByFile()
    {
        return Collections.unmodifiableMap(matchCountByFile);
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

    /** @return the src-relative paths of the first {@link #OUTSIDE_PATHS_SHOWN} entries not searched */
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
     * @return {@code true} when a {@code fileMask} was given, the walk finished, and the mask
     *     rejected every one of the (at least one) files of the extension - nothing was searched
     */
    public boolean fileMaskMatchedNoFile()
    {
        return !fileMask.isEmpty() && !interrupted && filesOfExtension > 0 && filesSelectedByMask == 0;
    }

    /** @return the {@code fileMask} as the caller sent it ({@code ""} when none) */
    public String getFileMask()
    {
        return fileMask.text();
    }

    /** @return how many files of the extension the walk met, before any mask */
    public int getFilesOfExtension()
    {
        return filesOfExtension;
    }

    /** @return the display path of the first file of the extension met, or {@code null} for none */
    public String getFirstPathOfExtension()
    {
        return firstPathOfExtension;
    }
}
