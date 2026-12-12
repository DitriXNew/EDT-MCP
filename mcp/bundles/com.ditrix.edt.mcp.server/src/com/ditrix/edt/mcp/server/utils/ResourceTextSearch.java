/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.io.BufferedReader;
import java.io.StringReader;
import java.util.ArrayList;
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

import com.ditrix.edt.mcp.server.Activator;

/**
 * The one line-by-line text scanner over a project's {@code src/} tree, shared by the
 * full-text search tools ({@code search_in_code} over {@code *.bsl} and opt-in text templates,
 * {@code search_in_dcs}
 * over {@code *.dcs}). It is a resource visitor: walk a folder with
 * {@code folder.accept(search)} and read the result back from the accessors.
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
 * <b>Reading.</b> The walk only selects files; they are read on a bounded pool
 * ({@link InOrderPool}) when a result is first asked for, and merged in walk order, so every
 * count, path and detailed match is what a serial scan gives. Opt-in text templates keep their
 * serial read on the caller thread, in the same order.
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
         * @return its lines, without terminators, or {@code null} to pass over the file uncounted
         * @throws Exception when the file cannot be read
         */
        List<String> read(IFile file) throws Exception; // NOSONAR mirrors BslModuleUtils.readFileLines
    }

    /**
     * Reads a file's whole text for a literal search, which passes over a file without the literal
     * before splitting it into lines; a seam so a test can see which files are split.
     */
    @FunctionalInterface
    interface TextReader
    {
        /**
         * @param file the file to read
         * @return its text
         * @throws Exception when the file cannot be read
         */
        String read(IFile file) throws Exception; // NOSONAR mirrors BslModuleUtils.readFileText

        /**
         * @param text a file's text
         * @return its lines, split as {@link BslModuleUtils#readFileLines(IFile)} splits a file
         */
        default List<String> lines(String text)
        {
            return new BufferedReader(new StringReader(text)).lines().toList();
        }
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
    private final String extension;
    private final PathMask fileMask;
    private final String folderPrefix;
    private final int maxResults;
    private final int contextLines;
    private final boolean collectDetails;
    private final LineReader lineReader;
    private final UnaryOperator<String> matchLineTransform;
    private final TextReader textReader;

    /** Whether files are read whole through {@link #textReader} and checked for the literal first. */
    private final boolean literal;

    /** Set once the detailed matches are full: the pool then stops building details nobody keeps. */
    private volatile boolean detailsFull;

    private final Map<String, List<Match>> matchesByFile = new LinkedHashMap<>();
    private final Map<String, Integer> matchCountByFile = new LinkedHashMap<>();
    private int totalMatches;
    private int totalMatchedFiles;
    private int skippedFiles;
    private int collectedMatches;
    private boolean interrupted;
    private int filesOfExtension;
    private int filesSelectedByMask;
    private String firstPathOfExtension;
    private TextTemplateSearch textTemplates;
    private Predicate<String> templateValidator;

    /** Files the walk selected and that are not read yet, in walk order. */
    private final List<Selected> selected = new ArrayList<>();

    private record Selected(IFile file, String displayPath, boolean template) { }

    /** One file's scan: the exact count and up to {@code maxResults} detailed matches. */
    private record FileHits(int count, List<Match> details, Exception failure)
    {
        static final FileHits TEMPLATE = new FileHits(0, List.of(), null);
        static final FileHits LIMIT_SKIP = new FileHits(0, List.of(), null);
        static final FileHits NONE = new FileHits(0, List.of(), null);
    }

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
     * Creates a scanner that reads files with {@link BslModuleUtils#readFileLines(IFile)}.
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
            BslModuleUtils::readFileLines, UnaryOperator.identity(), BslModuleUtils::readFileText);
    }

    /** A scanner that reads a literal search's files whole through {@code textReader} (the test seam). */
    static ResourceTextSearch withTextReader(Pattern pattern, String extension, String fileMask,
        String folderPrefix, int maxResults, int contextLines, boolean collectDetails, TextReader textReader)
    {
        return new ResourceTextSearch(pattern, extension, fileMask, folderPrefix, maxResults, contextLines,
            collectDetails, BslModuleUtils::readFileLines, UnaryOperator.identity(), textReader);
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
        this(pattern, extension, fileMask, folderPrefix, maxResults, contextLines, collectDetails, lineReader,
            matchLineTransform, null);
    }

    private ResourceTextSearch(Pattern pattern, String extension, String fileMask, String folderPrefix,
        int maxResults, int contextLines, boolean collectDetails, LineReader lineReader,
        UnaryOperator<String> matchLineTransform, TextReader textReader)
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
        this.textReader = textReader;
        this.literal = textReader != null && isQuotedLiteral(pattern);
    }

    /** Whether {@code pattern} is one {@link Pattern#quote(String) quoted} literal with no flag but case ones. */
    private static boolean isQuotedLiteral(Pattern pattern)
    {
        int caseFlags = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.UNICODE_CHARACTER_CLASS;
        String source = pattern.pattern();
        return (pattern.flags() & ~caseFlags) == 0 && source.startsWith("\\Q") //$NON-NLS-1$
            && source.indexOf("\\E", 2) == source.length() - 2; //$NON-NLS-1$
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
            selected.add(new Selected((IFile)resource, displayPath, template));
        }
        catch (Exception e) // NOSONAR any failure skips the file and is reported, never thrown
        {
            skip(displayPath, e);
        }

        return false;
    }

    private void skip(String displayPath, Exception e)
    {
        Activator.logWarning("Failed to search in file: " + displayPath + " - " + e.getMessage()); //$NON-NLS-1$ //$NON-NLS-2$
        skippedFiles++;
    }

    /** Reads every selected file on the pool and merges the results in walk order. */
    private void readSelected()
    {
        if (selected.isEmpty())
        {
            return;
        }
        List<Selected> files = List.copyOf(selected);
        selected.clear();
        try
        {
            InOrderPool.forEachInOrder(files, file -> file.template() ? FileHits.TEMPLATE : readAndScan(file),
                () -> false, InOrderPool.defaultThreads(), "MCP-text-search", //$NON-NLS-1$
                (i, hits) -> merge(files.get(i), hits));
        }
        catch (OperationCanceledException e)
        {
            interrupted = true;
        }
    }

    /** Pool side: reads and scans one BSL/DCS file; a read failure is returned, not thrown. */
    private FileHits readAndScan(Selected file)
    {
        try
        {
            List<String> lines;
            if (literal)
            {
                // A literal match on a line is a match in the whole text, so a file without one has no matching line.
                String text = textReader.read(file.file());
                lines = text == null || !pattern.matcher(text).find() ? null : textReader.lines(text);
            }
            else
            {
                lines = lineReader.read(file.file());
            }
            return lines == null ? FileHits.NONE : scan(lines, false);
        }
        catch (Exception e) // NOSONAR any read failure skips the file and is reported, never thrown
        {
            return new FileHits(0, List.of(), e);
        }
    }

    /** Caller side, in walk order: templates are read here, serially, with their budget. */
    private void merge(Selected file, FileHits hits)
    {
        if (hits == FileHits.TEMPLATE)
        {
            try
            {
                List<String> lines = textTemplates.read(file.file());
                // A template limit skip is reported separately from an I/O failure.
                hits = lines == null ? FileHits.LIMIT_SKIP : scan(lines, true);
            }
            catch (Exception e) // NOSONAR any read failure skips the file and is reported, never thrown
            {
                hits = new FileHits(0, List.of(), e);
            }
        }
        if (hits.failure() != null)
        {
            skip(file.displayPath(), hits.failure());
            return;
        }
        if (hits.count() == 0)
        {
            return;
        }
        totalMatches += hits.count();
        totalMatchedFiles++;
        matchCountByFile.put(file.displayPath(), hits.count());
        for (Match match : hits.details())
        {
            if (collectedMatches >= maxResults)
            {
                break;
            }
            matchesByFile.computeIfAbsent(file.displayPath(), k -> new ArrayList<>()).add(match);
            collectedMatches++;
        }
        detailsFull = collectedMatches >= maxResults;
    }

    /** Counts the matched lines of one file and keeps up to {@code maxResults} detailed matches. */
    private FileHits scan(List<String> lines, boolean template)
    {
        int fileMatches = 0;
        List<Match> details = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++)
        {
            Matcher matcher = pattern.matcher(matchLineTransform.apply(lines.get(i)));
            if (!matcher.find())
            {
                continue;
            }
            fileMatches++;
            // Collect detailed match info only when asked and within the limit
            if (!collectDetails || detailsFull || details.size() >= maxResults)
            {
                continue;
            }
            if (template)
            {
                String snippet = TextTemplateSearch.snippet(lines.get(i), matcher.start());
                details.add(new Match(i + 1, snippet, List.of(snippet), matcher.start() + 1));
                continue;
            }
            int from = Math.max(0, i - contextLines);
            int to = Math.min(lines.size() - 1, i + contextLines);
            List<String> context = new ArrayList<>();
            for (int j = from; j <= to; j++)
            {
                context.add((j + 1) + ": " + lines.get(j)); //$NON-NLS-1$
            }
            details.add(new Match(i + 1, lines.get(i), context));
        }
        return new FileHits(fileMatches, details, null);
    }

    /** @return detailed matches by display path, in walk order (empty unless details are collected) */
    public Map<String, List<Match>> getMatchesByFile()
    {
        readSelected();
        return Collections.unmodifiableMap(matchesByFile);
    }

    /** @return the exact match count of every matched file by display path, in walk order */
    public Map<String, Integer> getMatchCountByFile()
    {
        readSelected();
        return Collections.unmodifiableMap(matchCountByFile);
    }

    /** @return the exact number of matched lines across every scanned file */
    public int getTotalMatches()
    {
        readSelected();
        return totalMatches;
    }

    /** @return the number of files with at least one match */
    public int getTotalMatchedFiles()
    {
        readSelected();
        return totalMatchedFiles;
    }

    /** @return the number of detailed matches kept (at most {@code maxResults}) */
    public int getShownMatches()
    {
        readSelected();
        return collectedMatches;
    }

    /** @return the number of files skipped because reading or template metadata verification failed */
    public int getSkippedFiles()
    {
        readSelected();
        return skippedFiles;
    }

    /** @return whether the walk stopped on an interrupted thread */
    public boolean wasInterrupted()
    {
        readSelected();
        return interrupted;
    }

    /** @return {@code true} when every candidate file was read and the walk was not interrupted */
    public boolean isComplete()
    {
        readSelected();
        return !interrupted && skippedFiles == 0 && (textTemplates == null || textTemplates.isComplete());
    }

    /** @return the opt-in template budget/status, or null for the legacy scan */
    public TextTemplateSearch getTextTemplates()
    {
        readSelected();
        return textTemplates;
    }

    /**
     * @return {@code true} when a {@code fileMask} was given, the walk finished, and the mask
     *     rejected every one of the (at least one) files of the extension - nothing was searched
     */
    public boolean fileMaskMatchedNoFile()
    {
        readSelected();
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
