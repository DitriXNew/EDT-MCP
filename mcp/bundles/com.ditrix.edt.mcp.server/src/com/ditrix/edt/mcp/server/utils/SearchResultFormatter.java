/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import com.ditrix.edt.mcp.server.protocol.OutputSizeGuard;

/**
 * Renders a {@link ResourceTextSearch} result as Markdown in the four output modes the full-text
 * search tools share: {@code full} (matches with context, capped), {@code lines} (one
 * {@code <name>:line: text} row per match, capped like {@code full}, no context), {@code count}
 * (exact totals only) and {@code files} (a page of matched files with their exact counts).
 * <p>
 * Every file is named by its {@link SearchHit} - a module by its ({@code fqn}, {@code moduleType})
 * pair, a template by its FQN - never by a path, so a hit pastes into the next tool's address.
 * {@link #forCode()} uses a {@code bsl} code fence, the pair as two {@code files} columns and the
 * plain no-match sentinel. {@link #forTemplates(String)} names each file by one {@code fqn} column
 * and has a <b>fail-closed empty result</b>: when nothing matched but the scan was incomplete, the
 * {@code "No matches found."} sentinel is replaced by a line that says the scan is incomplete, so
 * an absence is never claimed on files that were never read.
 * <p>
 * When the search names methods ({@link ResourceTextSearch#namingMethods}), {@code full} and {@code lines} print the
 * enclosing method in brackets after the line number and {@code files} lists the methods of each module.
 * <p>
 * Every rendering adds a warning line when the scope rejected every file
 * ({@link ResourceTextSearch#scopeMatchedNoFile()}): then nothing was searched, and a bare zero
 * would read as "the text is absent".
 */
public final class SearchResultFormatter
{
    private static final String MATCHES = "Matching lines"; //$NON-NLS-1$

    private static final String METHODS = "Methods"; //$NON-NLS-1$

    /** Stands in a file row for matches whose method the module text does not tell. */
    private static final String METHOD_UNKNOWN = "not determined"; //$NON-NLS-1$

    /** How many methods a file row names; the rest are counted. */
    private static final int METHODS_SHOWN = 10;

    /** The source kind of a text-template hit. */
    private static final String TEXT_TEMPLATE = "text template"; //$NON-NLS-1$

    /** Output mode: matches with context. */
    public static final String MODE_FULL = "full"; //$NON-NLS-1$

    /** Output mode: one {@code <name>:line: text} row per match in a single fence, no context. */
    public static final String MODE_LINES = "lines"; //$NON-NLS-1$

    /** Output mode: totals only. */
    public static final String MODE_COUNT = "count"; //$NON-NLS-1$

    /** Output mode: matched files with their counts. */
    public static final String MODE_FILES = "files"; //$NON-NLS-1$

    /** The no-match sentinel of a complete scan. */
    public static final String NO_MATCHES = "No matches found.\n"; //$NON-NLS-1$

    /** Closing quote of a heading echoing the query, followed by a blank line. */
    private static final String QUOTE_NEWLINES = "\"\n\n"; //$NON-NLS-1$

    /** Markdown prefix for inline warnings in the rendered output. */
    private static final String WARNING_PREFIX = "**Warning:** "; //$NON-NLS-1$

    private static final String INTERRUPTED_WARNING =
        "**Warning:** Search was interrupted, results may be incomplete"; //$NON-NLS-1$

    // Reserve space for the page notice, without ever cutting a table row at the transport cap.
    private static final int FILES_PAGE_BUDGET = OutputSizeGuard.MAX_CONTENT_CHARS - 1_000;
    private static final int MAX_FILES_TITLE_QUERY_CHARS = 1_000;

    /** The filters a caller narrows a search_in_code call with. */
    private static final String CODE_FILTERS = "'objects', 'objectFqns', 'moduleTypes' or 'metadataType'"; //$NON-NLS-1$

    /** The filters a caller narrows a template search with. */
    private static final String TEMPLATE_FILTERS = "'objects' or 'objectFqns'"; //$NON-NLS-1$

    /** Names the readers of a text-template hit, which read_module_source cannot open. */
    private static final String TEMPLATE_READER_NOTE = "\nRead a text template hit with get_metadata_details " //$NON-NLS-1$
        + "(objectFqns: [<its fqn>]); edit it with template_content.\n"; //$NON-NLS-1$

    private final String fenceLanguage;
    private final boolean modules;

    private SearchResultFormatter(String fenceLanguage, boolean modules)
    {
        this.fenceLanguage = fenceLanguage;
        this.modules = modules;
    }

    /**
     * The {@code search_in_code} rendering: {@code bsl} fences, the module pair as two {@code files}
     * columns, and the plain sentinel whatever the completeness (text templates fail closed).
     *
     * @return the formatter
     */
    public static SearchResultFormatter forCode()
    {
        return new SearchResultFormatter("bsl", true); //$NON-NLS-1$
    }

    /**
     * The rendering of a search over template bodies: one {@code fqn} column and a fail-closed empty result.
     *
     * @param fenceLanguage the code-fence language of the context blocks (e.g. {@code xml})
     * @return the formatter
     */
    public static SearchResultFormatter forTemplates(String fenceLanguage)
    {
        return new SearchResultFormatter(fenceLanguage, false);
    }

    /**
     * Renders the result in the given mode.
     *
     * @param outputMode {@link #MODE_FULL}, {@link #MODE_LINES}, {@link #MODE_COUNT} or
     *     {@link #MODE_FILES}; anything else renders as {@code full}
     * @param query the query as the caller sent it (echoed in the heading)
     * @param search the finished scan ({@code full} and {@code lines} need its detailed matches)
     * @param limit the clamped file-row limit for {@code files} (details already capped in the scan)
     * @param offset matched lines to skip in code details, or matched files in {@code files}
     * @return the Markdown text
     */
    public String format(String outputMode, String query, ResourceTextSearch search, int limit, int offset)
    {
        // Keep template-limit warnings visible even when the literal itself exceeds the output cap.
        String titleQuery = search.getTextTemplates() == null ? query : filesTitleQuery(query);
        String filters = filters();
        String text;
        String advice;
        if (MODE_FILES.equals(outputMode))
        {
            text = formatFiles(titleQuery, search, limit, offset);
            advice = "use 'outputMode=count' for totals or narrow the search with " + filters + "."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        else if (MODE_COUNT.equals(outputMode))
        {
            text = formatCount(titleQuery, search);
            advice = "use a shorter query or narrow the search with " + filters + "."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        else
        {
            text = formatDetails(titleQuery, search, offset, MODE_LINES.equals(outputMode));
            advice = "use 'outputMode=count' for totals, 'outputMode=files' for file pages, " //$NON-NLS-1$
                + "a smaller 'limit', or narrow the search with " + filters + "."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (modules && !MODE_COUNT.equals(outputMode) && hasTemplateHit(search))
        {
            text += TEMPLATE_READER_NOTE;
        }
        // File pages already fit at row boundaries. This also handles unusual inputs such as a huge
        // rejected mask echoed by a warning, and keeps truncation advice specific to this mode.
        return OutputSizeGuard.cap(text, OutputSizeGuard.MAX_CONTENT_CHARS, advice);
    }

    private static boolean hasTemplateHit(ResourceTextSearch search)
    {
        return search.getTextTemplates() != null
            && search.getMatchCountByFile().keySet().stream().anyMatch(path -> SearchHit.ofPath(path).isTemplate());
    }

    private String filters()
    {
        return modules ? CODE_FILTERS : TEMPLATE_FILTERS;
    }

    private String formatCount(String query, ResourceTextSearch search)
    {
        StringBuilder sb = new StringBuilder();
        sb.append("## Search Count for \"").append(query).append(QUOTE_NEWLINES); //$NON-NLS-1$
        sb.append("**Total matching lines:** ").append(search.getTotalMatches()); //$NON-NLS-1$
        sb.append(" in **").append(search.getTotalMatchedFiles()).append("** files\n"); //$NON-NLS-1$ //$NON-NLS-2$

        appendScopeWarning(sb, search, "\n"); //$NON-NLS-1$
        appendOutsideProjectWarning(sb, search, "\n"); //$NON-NLS-1$
        if (search.getSkippedFiles() > 0)
        {
            sb.append(WARNING_PREFIX).append(search.getSkippedFiles())
              .append(" file(s) could not be read\n"); //$NON-NLS-1$
        }
        if (search.wasInterrupted())
        {
            sb.append(INTERRUPTED_WARNING).append('\n');
        }
        return sb.toString();
    }

    private String formatFiles(String query, ResourceTextSearch search, int limit, int offset)
    {
        StringBuilder sb = new StringBuilder();
        sb.append("## Search Files for \"").append(filesTitleQuery(query)).append(QUOTE_NEWLINES); //$NON-NLS-1$
        int totalFiles = search.getTotalMatchedFiles();
        sb.append("**Total matching lines:** ").append(search.getTotalMatches()); //$NON-NLS-1$
        sb.append(" in **").append(totalFiles).append("** files"); //$NON-NLS-1$ //$NON-NLS-2$
        int noticeStart = sb.length();
        sb.append("\n\n"); //$NON-NLS-1$

        appendScopeWarning(sb, search, "\n\n"); //$NON-NLS-1$
        appendOutsideProjectWarning(sb, search, "\n\n"); //$NON-NLS-1$
        if (search.getSkippedFiles() > 0)
        {
            sb.append(WARNING_PREFIX).append(search.getSkippedFiles())
              .append(" file(s) could not be read\n\n"); //$NON-NLS-1$
        }
        if (search.wasInterrupted())
        {
            sb.append(INTERRUPTED_WARNING).append("\n\n"); //$NON-NLS-1$
        }

        if (search.getMatchCountByFile().isEmpty())
        {
            sb.append(emptyResult(search));
            return sb.toString();
        }

        if (offset >= totalFiles)
        {
            return sb.append("No files on this page (offset=").append(offset) //$NON-NLS-1$
                .append("). Use a smaller offset.\n").toString(); //$NON-NLS-1$
        }

        sb.append(filesHeader(search));
        int shown = appendFileRows(sb, search, limit, offset);
        if (shown == 0)
        {
            return sb.append("\nA file row exceeds the output budget. Narrow the search with ").append(filters()) //$NON-NLS-1$
                .append(".\n").toString(); //$NON-NLS-1$
        }

        sb.insert(noticeStart, Pagination.pageNotice(offset, shown, totalFiles));
        return sb.toString();
    }

    private String filesHeader(ResourceTextSearch search)
    {
        if (modules)
        {
            String[] pair = SearchHit.headers();
            List<String> headers = new ArrayList<>(List.of(pair[0], pair[1], MATCHES));
            if (search.getTextTemplates() != null)
            {
                headers.add("Source"); //$NON-NLS-1$
            }
            if (search.namesMethods())
            {
                headers.add(METHODS);
            }
            return MarkdownUtils.tableHeader(headers.toArray(String[]::new));
        }
        return MarkdownUtils.tableHeader(SearchHit.headers()[0], MATCHES);
    }

    /** Appends the rows of one page that fit the output budget; returns how many were appended. */
    private int appendFileRows(StringBuilder sb, ResourceTextSearch search, int limit, int offset)
    {
        int shown = 0;
        int index = 0;
        // A resource walk need not produce the same order across calls. Page by project-relative path.
        for (Map.Entry<String, Integer> entry : new TreeMap<>(search.getMatchCountByFile()).entrySet())
        {
            if (index++ >= offset)
            {
                String row = fileRow(entry, search);
                boolean fits = row.length() <= FILES_PAGE_BUDGET - sb.length();
                if (fits)
                {
                    sb.append(row);
                    shown++;
                }
                if (!fits || shown == limit)
                {
                    return shown;
                }
            }
        }
        return shown;
    }

    private static String filesTitleQuery(String query)
    {
        if (query.length() <= MAX_FILES_TITLE_QUERY_CHARS)
        {
            return query;
        }
        int end = MAX_FILES_TITLE_QUERY_CHARS;
        if (Character.isHighSurrogate(query.charAt(end - 1)))
        {
            end--;
        }
        return query.substring(0, end) + "..."; //$NON-NLS-1$
    }

    private String fileRow(Map.Entry<String, Integer> entry, ResourceTextSearch search)
    {
        String count = String.valueOf(entry.getValue());
        SearchHit hit = SearchHit.ofPath(entry.getKey());
        if (!modules)
        {
            return MarkdownUtils.tableRow(hit.label(), count);
        }
        String[] pair = hit.cells();
        List<String> cells = new ArrayList<>(List.of(pair[0], pair[1], count));
        if (search.getTextTemplates() != null)
        {
            cells.add(hit.isTemplate() ? TEXT_TEMPLATE : "BSL module"); //$NON-NLS-1$
        }
        if (search.namesMethods())
        {
            cells.add(methodsCell(search.getMethodsByFile().get(entry.getKey())));
        }
        return MarkdownUtils.tableRow(cells.toArray(String[]::new));
    }

    /** The distinct methods of a file's matches, and that some match's method is not known; empty for a template. */
    private static String methodsCell(ResourceTextSearch.FileMethods methods)
    {
        if (methods == null)
        {
            return ""; //$NON-NLS-1$
        }
        List<String> names = methods.names();
        int shown = Math.min(names.size(), METHODS_SHOWN);
        String text = String.join(", ", names.subList(0, shown)) + andMore(names.size() - shown); //$NON-NLS-1$
        if (methods.complete())
        {
            return text;
        }
        return text.isEmpty() ? METHOD_UNKNOWN : text + ", " + METHOD_UNKNOWN; //$NON-NLS-1$
    }

    /** The bracketed method after a hit's line number, or nothing when it is not known. */
    private static String methodSuffix(ResourceTextSearch.Match match)
    {
        return match.getMethod() == null ? "" : " [" + match.getMethod() + ']'; //$NON-NLS-1$ //$NON-NLS-2$
    }

    private String formatDetails(String query, ResourceTextSearch search, int offset, boolean compact)
    {
        StringBuilder sb = new StringBuilder();
        sb.append(compact ? "## Search Lines for \"" : "## Search Results for \"")
            .append(modules ? filesTitleQuery(query) : query).append(QUOTE_NEWLINES);
        int total = search.getTotalMatches();
        sb.append("**Total:** ").append(total);
        sb.append(" matching lines in ").append(search.getTotalMatchedFiles()).append(" files");
        int noticeStart = sb.length();
        appendDetailWarnings(sb, search);
        if (search.getMatchesByFile().isEmpty())
        {
            if (modules && total > 0 && offset >= total)
            {
                return sb.append("No lines on this page (offset=").append(offset)
                    .append("). Use a smaller offset.\n").toString();
            }
            return sb.append(emptyResult(search)).toString();
        }

        StringBuilder rows = new StringBuilder();
        int shown = 0;
        String fence = "";
        page:
        for (var entry : search.getMatchesByFile().entrySet())
        {
            String location = SearchHit.ofPath(entry.getKey()).label();
            boolean first = true;
            for (ResourceTextSearch.Match match : entry.getValue())
            {
                int start = rows.length();
                String previousFence = fence;
                if (compact)
                {
                    appendLine(rows, location, match);
                    String needed = MarkdownUtils.codeBlockFence(rows.subSequence(start, rows.length()));
                    if (needed.length() > fence.length())
                    {
                        fence = needed;
                    }
                }
                else
                {
                    if (first)
                    {
                        rows.append("### ").append(location).append("\n\n");
                        first = false;
                    }
                    appendFull(rows, match);
                }
                if (modules && !fitsPage(sb, rows, fence))
                {
                    if (shown == 0)
                    {
                        return oversizedFirstMatch(sb, noticeStart, total, offset, location, match, compact);
                    }
                    rows.setLength(start);
                    fence = previousFence;
                    break page;
                }
                shown++;
            }
        }
        sb.insert(noticeStart, modules ? Pagination.pageNotice(offset, shown, total)
            : Pagination.truncationNotice(shown, total));
        return compact ? appendCompact(sb, rows, fence) : sb.append(rows).toString();
    }

    private static boolean fitsPage(StringBuilder header, StringBuilder rows, String fence)
    {
        return header.length() + (long)rows.length() + 2L * fence.length() <= FILES_PAGE_BUDGET;
    }

    private static String appendCompact(StringBuilder header, StringBuilder rows, String fence)
    {
        return header.append(fence).append("text\n").append(rows).append(fence).append('\n').toString();
    }

    private static String oversizedFirstMatch(StringBuilder header, int noticeStart, int total, int offset,
        String location, ResourceTextSearch.Match match, boolean compact)
    {
        if (!compact)
        {
            StringBuilder line = new StringBuilder();
            appendLine(line, location, match);
            String fence = MarkdownUtils.codeBlockFence(line);
            if (fitsPage(header, line, fence))
            {
                header.insert(noticeStart, Pagination.pageNotice(offset, 1, total));
                header.append("Context omitted to fit the matching line.\n\n");
                return appendCompact(header, line, fence);
            }
        }
        return header.append("Matching line at ").append(location).append(':').append(match.getLineNumber())
            .append(" exceeds the output budget. No match was shown at offset=").append(offset)
            .append(". Inspect that line in the module or narrow the search with ").append(CODE_FILTERS)
            .append(". Use 'outputMode=count' for totals.\n").toString();
    }

    private void appendFull(StringBuilder sb, ResourceTextSearch.Match match)
    {
        if (match.getColumn() > 0)
        {
            sb.append("**Text template; Line ").append(match.getLineNumber()) //$NON-NLS-1$
                .append(", Column ").append(match.getColumn()).append(":**\n"); //$NON-NLS-1$ //$NON-NLS-2$
            String fence = MarkdownUtils.codeBlockFence(match.getLineText());
            sb.append(fence).append("text\n").append(match.getLineText()).append('\n') //$NON-NLS-1$
                .append(fence).append("\n\n"); //$NON-NLS-1$
            return;
        }
        sb.append("**Line ").append(match.getLineNumber()).append(methodSuffix(match)) //$NON-NLS-1$
            .append(":**\n"); //$NON-NLS-1$
        sb.append("```").append(fenceLanguage).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        for (String contextLine : match.getContextLines())
        {
            sb.append(contextLine).append("\n"); //$NON-NLS-1$
        }
        sb.append("```\n\n"); //$NON-NLS-1$
    }

    private static void appendLine(StringBuilder sb, String location, ResourceTextSearch.Match match)
    {
        sb.append(location).append(':').append(match.getLineNumber());
        if (match.getColumn() > 0)
        {
            sb.append(':').append(match.getColumn()).append(" [").append(TEXT_TEMPLATE).append(']'); //$NON-NLS-1$
        }
        sb.append(methodSuffix(match));
        sb.append(": ").append(match.getLineText()).append('\n'); //$NON-NLS-1$
    }

    private void appendDetailWarnings(StringBuilder sb, ResourceTextSearch search)
    {
        sb.append("\n"); //$NON-NLS-1$

        appendScopeWarning(sb, search, "\n"); //$NON-NLS-1$
        appendOutsideProjectWarning(sb, search, "\n"); //$NON-NLS-1$
        if (search.getSkippedFiles() > 0)
        {
            sb.append(WARNING_PREFIX).append(search.getSkippedFiles())
              .append(" file(s) could not be read (check EDT Error Log)\n"); //$NON-NLS-1$
        }
        if (search.wasInterrupted())
        {
            sb.append(INTERRUPTED_WARNING).append('\n');
        }
        sb.append("\n"); //$NON-NLS-1$
    }

    /** The warning that linked entries were not entered, naming the first few by their project-relative names. */
    private static void appendOutsideProjectWarning(StringBuilder sb, ResourceTextSearch search, String terminator)
    {
        if (search.getOutsideProjectEntries() > 0)
        {
            sb.append(WARNING_PREFIX).append(search.getOutsideProjectEntries())
                .append(" folder(s) or file(s) were not searched and are not in the matching-line counts (") //$NON-NLS-1$
                .append(namedWithRest(search.getOutsideProjectPaths(), search.getOutsideProjectEntries()))
                .append("): they lead outside ") //$NON-NLS-1$
                .append("the project through a linked resource, a symbolic link or a junction.").append(terminator); //$NON-NLS-1$
        }
    }

    /** The named entries, then how many more were counted but not named. */
    static String namedWithRest(List<String> named, int total)
    {
        StringBuilder sb = new StringBuilder();
        for (String path : named)
        {
            sb.append(sb.length() == 0 ? "" : ", ").append('`').append(path).append('`'); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return sb.append(andMore(total - named.size())).toString();
    }

    private static String andMore(int unnamed)
    {
        return unnamed > 0 ? " and " + unnamed + " more" : ""; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /**
     * The text-template incompleteness warning, and the warning that the scope rejected every file, so
     * nothing was searched; that one names the first file met so the caller sees how files are named.
     */
    private void appendScopeWarning(StringBuilder sb, ResourceTextSearch search, String terminator)
    {
        TextTemplateSearch templates = search.getTextTemplates();
        if (templates != null && !search.isComplete())
        {
            sb.append(WARNING_PREFIX).append("Text template search is INCOMPLETE: ") //$NON-NLS-1$
                .append(templates.getOversizedFiles())
                .append(" template(s) skipped by the 256 KiB/file limit; ") //$NON-NLS-1$
                .append(templates.getBudgetSkippedFiles())
                .append(" template(s) skipped by the 4 MiB total read limit. ") //$NON-NLS-1$
                .append(search.getSkippedFiles())
                .append(" file(s) could not be read or metadata-checked. "); //$NON-NLS-1$
            if (search.wasInterrupted())
            {
                sb.append("The search was interrupted. "); //$NON-NLS-1$
            }
            sb.append("Counts cover only files read; narrow ").append(filters()) //$NON-NLS-1$
                .append(", or read a text template with get_metadata_details.") //$NON-NLS-1$
                .append(terminator);
        }
        if (!search.scopeMatchedNoFile())
        {
            return;
        }
        sb.append(WARNING_PREFIX).append("the scope (").append(filters()) //$NON-NLS-1$
            .append(") selected none of the ").append(search.getFilesOfExtension()) //$NON-NLS-1$
            .append(" files, so nothing was searched (files are named like ") //$NON-NLS-1$
            .append(MarkdownUtils.inlineCode(search.getFirstLabelOfExtension())).append(')').append(terminator);
    }

    /**
     * The empty-result line: the plain sentinel, unless this rendering fails closed and the scan
     * did not read everything it should have.
     */
    private String emptyResult(ResourceTextSearch search)
    {
        if ((modules && search.getTextTemplates() == null) || search.isComplete())
        {
            return NO_MATCHES;
        }
        StringBuilder reason = new StringBuilder();
        if (search.getTextTemplates() != null && !search.getTextTemplates().isComplete())
        {
            reason.append("text templates were skipped by byte limits"); //$NON-NLS-1$
        }
        return describeSkippedFiles(search, reason);
    }

    private String describeSkippedFiles(ResourceTextSearch search, StringBuilder reason)
    {
        if (search.getSkippedFiles() > 0)
        {
            if (reason.length() > 0)
            {
                reason.append("; "); //$NON-NLS-1$
            }
            reason.append(search.getSkippedFiles()).append(" file(s) could not be read"); //$NON-NLS-1$
        }
        if (search.wasInterrupted())
        {
            if (reason.length() > 0)
            {
                reason.append("; "); //$NON-NLS-1$
            }
            reason.append("the search was interrupted"); //$NON-NLS-1$
        }
        return "No matches in the files that were read, but the scan is INCOMPLETE (" + reason //$NON-NLS-1$
            + "), so this is not proof that the text is absent - retry the search.\n"; //$NON-NLS-1$
    }
}
