/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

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

import com.ditrix.edt.mcp.server.host.Log;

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
    private RegexBudget budget;
    private java.util.function.LongSupplier regexClock = System::nanoTime;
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

    @Override
    public boolean visit(IResource resource) throws CoreException
    {
        // Per line, so reading and decoding a large project's files never count as matching (#1267).
        if (budget == null && (pattern.flags() & Pattern.LITERAL) == 0)
        {
            budget = RegexBudget.perInput(regexClock);
        }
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
            searchInFile((IFile)resource, displayPath, template);
        }
        catch (RegexBudget.Stopped stopped)
        {
            throw stopped;
        }
        catch (Exception e) // NOSONAR any read failure skips the file and is reported, never thrown
        {
            Log.warning("Failed to search in file: " + displayPath + " - " + e.getMessage()); //$NON-NLS-1$ //$NON-NLS-2$
            skippedFiles++;
        }

        return false;
    }

    private void searchInFile(IFile file, String displayPath, boolean template) throws Exception
    {
        List<String> lines = template ? textTemplates.read(file) : lineReader.read(file);
        if (lines == null)
        {
            return; // A template limit skip is reported separately from an I/O failure.
        }
        int fileMatches = 0;

        for (int i = 0; i < lines.size(); i++)
        {
            String line = matchLineTransform.apply(lines.get(i));
            Matcher matcher = budget == null ? pattern.matcher(line) : budget.matcher(pattern, line);
            boolean found;
            try
            {
                found = matcher.find();
            }
            catch (StackOverflowError tooDeep)
            {
                throw new RegexBudget.Stopped();
            }
            if (found)
            {
                totalMatches++;
                fileMatches++;

                // Collect detailed match info only when asked and within the limit
                if (collectDetails && collectedMatches < maxResults)
                {
                    if (template)
                    {
                        String snippet = TextTemplateSearch.snippet(lines.get(i), matcher.start());
                        matchesByFile.computeIfAbsent(displayPath, k -> new ArrayList<>())
                            .add(new Match(i + 1, snippet, List.of(snippet), matcher.start() + 1));
                        collectedMatches++;
                        continue;
                    }
                    int from = Math.max(0, i - contextLines);
                    int to = Math.min(lines.size() - 1, i + contextLines);
                    List<String> context = new ArrayList<>();
                    for (int j = from; j <= to; j++)
                    {
                        context.add((j + 1) + ": " + lines.get(j)); //$NON-NLS-1$
                    }
                    matchesByFile.computeIfAbsent(displayPath, k -> new ArrayList<>())
                        .add(new Match(i + 1, lines.get(i), context));
                    collectedMatches++;
                }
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

    /** @return whether the walk stopped on an interrupted thread */
    public boolean wasInterrupted()
    {
        return interrupted;
    }

    /** @return {@code true} when every candidate file was read and the walk was not interrupted */
    public boolean isComplete()
    {
        return !interrupted && skippedFiles == 0 && (textTemplates == null || textTemplates.isComplete());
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
