/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.CoreException;

import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.tools.search.SearchScopeArguments;
import com.ditrix.edt.mcp.server.utils.BslModuleText;
import com.ditrix.edt.mcp.server.utils.Pagination;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.utils.RegexBudget;
import com.ditrix.edt.mcp.server.utils.ResourceTextSearch;
import com.ditrix.edt.mcp.server.utils.SearchResultFormatter;
import com.ditrix.edt.mcp.server.utils.XmlEntityDecoder;

/**
 * Literal/regex full-text search over the DCS schemas of a project: every {@code Template.dcs}
 * (and any other {@code *.dcs}) file under {@code src/}. It is the discovery step before
 * {@code dcs}: a hit is named by the template FQN {@code dcs} takes.
 * <p>
 * The scan and the rendering are the ones {@code search_in_code} uses
 * ({@link ResourceTextSearch}, {@link SearchResultFormatter}); this tool differs only in the
 * files it reads ({@code .dcs}), XML entity decoding for matching, the code fence ({@code xml}),
 * and an empty result that never claims absence on an incomplete scan.
 */
public class SearchInDcsTool implements IMcpTool
{
    public static final String NAME = "search_in_dcs"; //$NON-NLS-1$

    /** Input param: the search string or regex pattern. */
    private static final String KEY_QUERY = "query"; //$NON-NLS-1$

    /** Input param: lines of context before/after each match. */
    private static final String KEY_CONTEXT_LINES = "contextLines"; //$NON-NLS-1$

    /** The file suffix this tool scans. */
    static final String DCS_EXTENSION = ".dcs"; //$NON-NLS-1$

    /** Default and maximum limits */
    private static final int DEFAULT_LIMIT = 100;
    private static final int MAX_LIMIT = 500;
    private static final int DEFAULT_CONTEXT_LINES = 2;
    private static final int MAX_CONTEXT_LINES = 5;

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Literal/regex full-text search inside DCS schemas; each hit names the template FQN " //$NON-NLS-1$
            + "to pass to dcs. " //$NON-NLS-1$
            + "Parameters and examples: get_tool_guide('search_in_dcs')."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        JsonSchemaBuilder schema = JsonSchemaBuilder.object()
            .stringProperty(McpKeys.PROJECT_NAME,
                "EDT project name (required)", true) //$NON-NLS-1$
            .stringProperty(KEY_QUERY,
                "Search string or regex pattern (required); matched literally unless isRegex=true", true) //$NON-NLS-1$
            .booleanProperty("caseSensitive", //$NON-NLS-1$
                "Case-sensitive search. Default: false") //$NON-NLS-1$
            .booleanProperty("isRegex", //$NON-NLS-1$
                "Treat query as a regular expression. Default: false") //$NON-NLS-1$
            .integerProperty("limit", //$NON-NLS-1$
                "Max matches (full/lines) or file rows (files). Default: 100, max: 500") //$NON-NLS-1$
            .integerProperty("offset", //$NON-NLS-1$
                "Skip this many matched files in path order (files mode only, default: 0)") //$NON-NLS-1$
            .integerProperty(KEY_CONTEXT_LINES,
                "Lines of context before/after each match. Default: 2, max: 5"); //$NON-NLS-1$
        return SearchScopeArguments.addObjectScope(schema)
            .enumProperty("outputMode", //$NON-NLS-1$
                "Output mode: 'full' (matches with context, default), 'lines' (one 'fqn:line: text' " //$NON-NLS-1$
                + "row per match, no context), 'count', or 'files'", //$NON-NLS-1$
                SearchResultFormatter.MODE_FULL, SearchResultFormatter.MODE_LINES,
                SearchResultFormatter.MODE_COUNT, SearchResultFormatter.MODE_FILES)
            .build();
    }

    @Override
    public ResponseType getResponseType()
    {
        return ResponseType.MARKDOWN;
    }

    @Override
    public String getResultFileName(Map<String, String> params)
    {
        String query = JsonUtils.extractStringArgument(params, KEY_QUERY);
        if (query != null && !query.isEmpty())
        {
            String safeName = query.replaceAll("[^a-zA-Z0-9\\u0400-\\u04FF]", "-") //$NON-NLS-1$ //$NON-NLS-2$
                .toLowerCase(Locale.ROOT);
            if (safeName.length() > 40)
            {
                safeName = safeName.substring(0, 40);
            }
            return "search-dcs-" + safeName + ".md"; //$NON-NLS-1$ //$NON-NLS-2$
        }
        return "search-dcs-results.md"; //$NON-NLS-1$
    }

    @Override
    public String execute(Map<String, String> params)
    {
        String err = JsonUtils.requireArguments(params, McpKeys.PROJECT_NAME, KEY_QUERY);
        if (err != null)
        {
            return err;
        }

        String projectName = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);
        String query = JsonUtils.extractStringArgument(params, KEY_QUERY);
        boolean caseSensitive = JsonUtils.extractBooleanArgument(params, "caseSensitive", false); //$NON-NLS-1$
        boolean isRegex = JsonUtils.extractBooleanArgument(params, "isRegex", false); //$NON-NLS-1$
        int limit = JsonUtils.extractIntArgument(params, "limit", DEFAULT_LIMIT); //$NON-NLS-1$
        int contextLines = JsonUtils.extractIntArgument(params, KEY_CONTEXT_LINES, DEFAULT_CONTEXT_LINES);
        String outputMode = JsonUtils.extractStringArgument(params, "outputMode"); //$NON-NLS-1$

        outputMode = normalizeOutputMode(outputMode);
        if (outputMode == null)
        {
            return ToolResult.error("outputMode must be 'full', 'lines', 'count', or 'files'").toJson(); //$NON-NLS-1$
        }

        limit = Pagination.clampLimit(limit, MAX_LIMIT);
        contextLines = Math.min(Math.max(0, contextLines), MAX_CONTEXT_LINES);
        int offset = Math.max(0, JsonUtils.extractIntArgument(params, "offset", 0)); //$NON-NLS-1$

        Pattern pattern;
        try
        {
            pattern = compile(query, isRegex, caseSensitive);
        }
        catch (PatternSyntaxException e)
        {
            return ToolResult.error("Invalid regex pattern '" + query + "': " + e.getDescription() //$NON-NLS-1$ //$NON-NLS-2$
                + ". Fix the pattern, or pass isRegex=false to search for the text literally.").toJson(); //$NON-NLS-1$
        }

        ProjectContext ctx = ProjectContext.of(projectName);
        if (!ctx.exists())
        {
            return ToolResult.error(ProjectContext.notFoundMessage(projectName)).toJson();
        }
        IProject project = ctx.project();
        SearchScopeArguments scope = SearchScopeArguments.read(params, projectName, List.of());
        if (scope.errorJson() != null)
        {
            return scope.errorJson();
        }

        ResourceTextSearch search = new ResourceTextSearch(pattern, DCS_EXTENSION, scope.scope(), null,
            new ResourceTextSearch.Details(limit, contextLines, SearchResultFormatter.MODE_FULL.equals(outputMode)
                || SearchResultFormatter.MODE_LINES.equals(outputMode)),
            BslModuleText::readFileLines, XmlEntityDecoder::decode);
        try
        {
            IResource srcFolder = project.findMember("src"); //$NON-NLS-1$
            if (srcFolder == null)
            {
                return ToolResult.error("Project " + projectName + " has no src/ folder. " //$NON-NLS-1$ //$NON-NLS-2$
                    + "It may not be a configuration or extension project, or it is not loaded yet. " //$NON-NLS-1$
                    + "Use list_projects to check its type and state.").toJson(); //$NON-NLS-1$
            }
            search.scan(srcFolder);
        }
        catch (RegexBudget.Stopped stopped)
        {
            return ToolResult.error(stopped.getMessage() + " Use isRegex=false for literal search.").toJson(); //$NON-NLS-1$
        }
        catch (CoreException e)
        {
            return ToolResult.error("Failed to search project " + projectName + ": " + e.getMessage()).toJson(); //$NON-NLS-1$ //$NON-NLS-2$
        }

        return scope.withWarnings(SearchResultFormatter.forTemplates("xml") //$NON-NLS-1$
            .format(outputMode, query, search, limit, offset));
    }

    /**
     * @param outputMode the raw argument
     * @return the lower-cased mode ({@code full} when absent), or {@code null} when it is not one
     *     of the four
     */
    static String normalizeOutputMode(String outputMode)
    {
        if (outputMode == null || outputMode.isEmpty())
        {
            return SearchResultFormatter.MODE_FULL;
        }
        String mode = outputMode.toLowerCase(Locale.ROOT);
        if (SearchResultFormatter.MODE_FULL.equals(mode) || SearchResultFormatter.MODE_LINES.equals(mode)
            || SearchResultFormatter.MODE_COUNT.equals(mode) || SearchResultFormatter.MODE_FILES.equals(mode))
        {
            return mode;
        }
        return null;
    }

    /**
     * Compiles the query with the flags {@code search_in_code} uses: Unicode character classes,
     * and Unicode-aware case folding unless the search is case-sensitive.
     *
     * @throws PatternSyntaxException when {@code isRegex} and the pattern is invalid
     */
    static Pattern compile(String query, boolean isRegex, boolean caseSensitive)
    {
        return RegexBudget.searchPattern(query, isRegex, caseSensitive);
    }
}
