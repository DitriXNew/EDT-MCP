/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.BiPredicate;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.CoreException;

import com.ditrix.edt.mcp.server.utils.ToolParameterSettings;
import com.ditrix.edt.mcp.server.protocol.AgentTexts;
import com.ditrix.edt.mcp.server.protocol.JsonArrayArguments;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.tools.search.SearchScopeArguments;
import com.ditrix.edt.mcp.server.utils.BackgroundJobPolling;
import com.ditrix.edt.mcp.server.utils.BackgroundJobRenderer;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.TimeoutMessages;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils.MetadataTypeInfo;
import com.ditrix.edt.mcp.server.utils.ModuleTextIndex;
import com.ditrix.edt.mcp.server.utils.Pagination;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.utils.RegexBudget;
import com.ditrix.edt.mcp.server.utils.ResourceTextSearch;
import com.ditrix.edt.mcp.server.utils.SearchInCodeJobs;
import com.ditrix.edt.mcp.server.utils.SearchResultFormatter;
import com.ditrix.edt.mcp.server.utils.TextTemplateSearch;

/**
 * Full-text search across BSL modules, with optional bounded literal text-template search.
 * BSL supports plain text and regex search with context lines.
 * <p>
 * EDT's text index picks the modules that can hold the text ({@link ModuleTextIndex}) and only those are read;
 * {@code fullScan} reads every module, which is the only way to match a regex.
 * <p>
 * The search is a pure read, so it runs as a background job on a registry of its own ({@link SearchInCodeJobs}): when it finishes
 * within {@code waitSeconds} the caller gets the ordinary markdown, otherwise a {@code jobId} to poll
 * with {@code get_job_status}. A cold full scan after EDT starts can exceed a client's own timeout.
 */
public class SearchInCodeTool implements IMcpTool
{
    public static final String NAME = "search_in_code"; //$NON-NLS-1$

    /** Input param: the search string or regex pattern. */
    private static final String KEY_QUERY = "query"; //$NON-NLS-1$
    private static final String KEY_ALL_OF = "allOf"; //$NON-NLS-1$
    private static final int MAX_EXTRA_PATTERNS = 16;
    private static final String KEY_TEXT_TEMPLATES = "includeTextTemplates"; //$NON-NLS-1$
    private static final String KEY_REGEX = "isRegex"; //$NON-NLS-1$
    /** Input param: read every module instead of those EDT's text index names. */
    private static final String KEY_FULL_SCAN = "fullScan"; //$NON-NLS-1$

    /** Input param: deprecated alias for the result limit. */
    private static final String KEY_MAX_RESULTS = "maxResults"; //$NON-NLS-1$

    /** Default and maximum limits */
    private static final int DEFAULT_MAX_RESULTS = 100;
    private static final int ABSOLUTE_MAX_RESULTS = 500;
    private static final int DEFAULT_CONTEXT_LINES = 2;
    private static final int MAX_CONTEXT_LINES = 5;

    /** Output modes */
    private static final String MODE_FULL = "full"; //$NON-NLS-1$
    private static final String MODE_COUNT = "count"; //$NON-NLS-1$
    private static final String MODE_FILES = "files"; //$NON-NLS-1$

    /** Input param: lines of context before/after each match. */
    private static final String KEY_CONTEXT_LINES = "contextLines"; //$NON-NLS-1$

    /** Input param: seconds to wait inline before returning a job id. */
    private static final String KEY_WAIT_SECONDS = "waitSeconds"; //$NON-NLS-1$

    /**
     * The metadataType families this tool accepts: the shared module-bearing families plus
     * commonTemplates, which this tool alone searches for saved text templates. Kept in catalogue order.
     */
    private static final Set<MetadataTypeInfo> METADATA_TYPES = metadataTypes();

    private static Set<MetadataTypeInfo> metadataTypes()
    {
        EnumSet<MetadataTypeInfo> types = EnumSet.copyOf(MetadataTypeUtils.getModuleTypeFamilies());
        types.add(MetadataTypeInfo.COMMON_TEMPLATE);
        return Collections.unmodifiableSet(types);
    }

    /** Per-call wait used when the caller names none. */
    static final int DEFAULT_WAIT_SECONDS = 20;

    /** Largest per-call wait: any valid call stays inside a 30 s client timeout. */
    static final int MAX_WAIT_SECONDS = 25;

    /** Total budget of the background scan, measured from submission. */
    static final long JOB_TIMEOUT_MS = TimeUnit.MINUTES.toMillis(10);

    private final Supplier<BackgroundJobs> jobsSupplier;
    private final long jobTimeoutMs;

    /** Production wiring: the search registry of its own, resolved on first use. */
    public SearchInCodeTool()
    {
        this(SearchInCodeJobs::shared, JOB_TIMEOUT_MS);
    }

    /**
     * @param jobs the background-job registry (an isolated one in tests)
     */
    SearchInCodeTool(BackgroundJobs jobs)
    {
        this(() -> jobs, JOB_TIMEOUT_MS);
    }

    /**
     * @param jobs the background-job registry (an isolated one in tests)
     * @param jobTimeoutMs the total budget of a scan, so a test can exhaust it without waiting minutes
     */
    SearchInCodeTool(BackgroundJobs jobs, long jobTimeoutMs)
    {
        this(() -> jobs, jobTimeoutMs);
    }

    SearchInCodeTool(Supplier<BackgroundJobs> jobsSupplier, long jobTimeoutMs)
    {
        this.jobsSupplier = jobsSupplier;
        this.jobTimeoutMs = jobTimeoutMs;
    }

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Full-text search across BSL modules: literal by default, a regex only with isRegex=true and " //$NON-NLS-1$
            + "fullScan=true together. Matching is textual and NOT ru/en " //$NON-NLS-1$
            + "dialect-aware, so a query in one BSL language will not find the other spelling - for a " //$NON-NLS-1$
            + "symbol's usages use find_references, for where it is defined use go_to_definition. " //$NON-NLS-1$
            + "Parameters and examples: get_tool_guide('search_in_code')."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        JsonSchemaBuilder schema = JsonSchemaBuilder.object()
            .stringProperty(McpKeys.PROJECT_NAME,
                "EDT project name (required)", true) //$NON-NLS-1$
            .stringProperty(KEY_QUERY,
                "Search string or regex pattern (required); matched literally unless isRegex=true", true) //$NON-NLS-1$
            .stringArrayProperty(KEY_ALL_OF,
                "Keep files containing every extra pattern (up to " + MAX_EXTRA_PATTERNS //$NON-NLS-1$
                + ", same flags). Only query hits count.") //$NON-NLS-1$
            .booleanProperty("caseSensitive", //$NON-NLS-1$
                "Case-sensitive search. Default: false") //$NON-NLS-1$
            .booleanProperty(KEY_REGEX,
                "Treat query as a regular expression; requires fullScan=true. Default: false") //$NON-NLS-1$
            .booleanProperty(KEY_FULL_SCAN,
                "Read every module instead of asking EDT's text index; slow on a large project. Default: false") //$NON-NLS-1$
            .booleanProperty(KEY_TEXT_TEMPLATES,
                "Include saved Template.txt text templates (default: false); requires isRegex=false. " //$NON-NLS-1$
                + "Required for metadataType=commonTemplates. " //$NON-NLS-1$
                + "Limits: 256 KiB/template, 4 MiB total; skipped templates make results incomplete.") //$NON-NLS-1$
            .integerProperty("limit", //$NON-NLS-1$
                "Max matches (full/lines) or file rows (files). Default: 100, max: 500") //$NON-NLS-1$
            .integerProperty(KEY_MAX_RESULTS,
                "Deprecated alias for 'limit'. Default: 100, max: 500") //$NON-NLS-1$
            .integerProperty("offset", //$NON-NLS-1$
                "Skip matching lines (full/lines) or files (files) in path order. Default: 0") //$NON-NLS-1$
            .integerProperty(KEY_CONTEXT_LINES,
                "Lines of context before/after each match. Default: 2, max: 5") //$NON-NLS-1$
            .stringProperty("metadataType", //$NON-NLS-1$
                "Filter by metadata type (e.g. 'documents', 'catalogs', 'commonModules'). " + //$NON-NLS-1$
                "See guide for the full list."); //$NON-NLS-1$
        SearchScopeArguments.addModuleTypes(SearchScopeArguments.addObjectScope(schema));
        return schema
            .integerProperty(KEY_WAIT_SECONDS,
                "Seconds to wait inline before returning a jobId (0-" + MAX_WAIT_SECONDS //$NON-NLS-1$
                + ", default " + DEFAULT_WAIT_SECONDS + ")", 0, MAX_WAIT_SECONDS) //$NON-NLS-1$ //$NON-NLS-2$
            .enumProperty("outputMode", //$NON-NLS-1$
                "Output mode: 'full' (matches with context, default), 'lines' (one 'name:line [method]: text' " //$NON-NLS-1$
                + "row per match, no context), 'count', or 'files'", //$NON-NLS-1$
                "full", SearchResultFormatter.MODE_LINES, MODE_COUNT, MODE_FILES) //$NON-NLS-1$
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
            return "search-" + safeName + ".md"; //$NON-NLS-1$ //$NON-NLS-2$
        }
        return "search-results.md"; //$NON-NLS-1$
    }

    @Override
    public String execute(Map<String, String> params)
    {
        return execute(params, ProjectContext::of, TextTemplateSearch::isTextTemplate);
    }

    /** Test seam for project lookup and metadata eligibility; scanning and rendering stay shared. */
    String execute(Map<String, String> params, Function<String, ProjectContext> projectResolver,
        BiPredicate<ProjectContext, String> templateValidator)
    {
        String projectName = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);
        String query = JsonUtils.extractStringArgument(params, KEY_QUERY);
        boolean caseSensitive = JsonUtils.extractBooleanArgument(params, "caseSensitive", false); //$NON-NLS-1$
        boolean isRegex = JsonUtils.extractBooleanArgument(params, KEY_REGEX, false);
        boolean fullScan = JsonUtils.extractBooleanArgument(params, KEY_FULL_SCAN, false);
        boolean includeTextTemplates = JsonUtils.extractBooleanArgument(params, KEY_TEXT_TEMPLATES, false);
        int configuredMaxResults = ToolParameterSettings.getInstance()
            .getParameterValue(NAME, KEY_MAX_RESULTS, DEFAULT_MAX_RESULTS);
        int configuredContextLines = ToolParameterSettings.getInstance()
            .getParameterValue(NAME, KEY_CONTEXT_LINES, DEFAULT_CONTEXT_LINES);
        // Canonical param is "limit" (consistent with other paginated tools); // NOSONAR explanatory comment, not commented-out code
        // "maxResults" is kept as a deprecated alias (precedence: limit, then maxResults).
        int maxResultsAlias = JsonUtils.extractIntArgument(params, KEY_MAX_RESULTS, configuredMaxResults);
        int maxResults = JsonUtils.extractIntArgument(params, "limit", maxResultsAlias); //$NON-NLS-1$
        int contextLines = JsonUtils.extractIntArgument(params, KEY_CONTEXT_LINES, configuredContextLines);
        String metadataType = JsonUtils.extractStringArgument(params, "metadataType"); //$NON-NLS-1$
        String outputMode = JsonUtils.extractStringArgument(params, "outputMode"); //$NON-NLS-1$

        // Validate required parameters
        String err = JsonUtils.requireArguments(params, McpKeys.PROJECT_NAME, KEY_QUERY);
        if (err != null)
        {
            return err;
        }
        Integer waitSeconds = BackgroundJobPolling.readWaitSeconds(params, KEY_WAIT_SECONDS,
            DEFAULT_WAIT_SECONDS, MAX_WAIT_SECONDS);
        if (waitSeconds == null)
        {
            return BackgroundJobPolling.waitSecondsError(KEY_WAIT_SECONDS,
                params.get(KEY_WAIT_SECONDS), DEFAULT_WAIT_SECONDS, MAX_WAIT_SECONDS);
        }
        String templateOptionsError = textTemplateOptionsError(includeTextTemplates, isRegex, metadataType);
        if (templateOptionsError != null)
        {
            return templateOptionsError;
        }
        if (isRegex && !fullScan)
        {
            return ToolResult.error("isRegex=true requires fullScan=true: EDT's text index finds literal text only, " //$NON-NLS-1$
                + "so a regular expression has to be matched against every module. Add fullScan=true (narrow it with " //$NON-NLS-1$
                + "objects, objectFqns, moduleTypes or metadataType), or set isRegex=false to search for " //$NON-NLS-1$
                + "a literal.").toJson(); //$NON-NLS-1$
        }

        outputMode = normalizeOutputMode(outputMode);
        if (outputMode == null)
        {
            return ToolResult.error("outputMode must be 'full', 'lines', 'count', or 'files'").toJson(); //$NON-NLS-1$
        }

        // Clamp limits
        maxResults = Pagination.clampLimit(maxResults, ABSOLUTE_MAX_RESULTS);
        contextLines = Math.min(Math.max(0, contextLines), MAX_CONTEXT_LINES);
        int offset = Math.max(0, JsonUtils.extractIntArgument(params, "offset", 0)); //$NON-NLS-1$

        // Get project
        ProjectContext ctx = projectResolver.apply(projectName);
        if (!ctx.exists())
        {
            return ToolResult.error(ProjectContext.notFoundMessage(projectName)).toJson();
        }
        IProject project = ctx.project();

        // Compile pattern
        Pattern pattern;
        try
        {
            pattern = RegexBudget.searchPattern(query, isRegex, caseSensitive);
        }
        catch (PatternSyntaxException e)
        {
            return ToolResult.error("Invalid regex pattern '" + query + "': " + e.getMessage()).toJson(); //$NON-NLS-1$ //$NON-NLS-2$
        }

        List<Pattern> required;
        try
        {
            List<String> extras = params.containsKey(KEY_ALL_OF)
                ? JsonArrayArguments.requireStringArray(params, KEY_ALL_OF) : List.of();
            if (extras.size() > MAX_EXTRA_PATTERNS || extras.stream().anyMatch(String::isBlank))
            {
                return ToolResult.error("Invalid allOf (" + extras.size() + " entries). Pass at most " //$NON-NLS-1$ //$NON-NLS-2$
                    + MAX_EXTRA_PATTERNS + " nonblank patterns.").toJson(); //$NON-NLS-1$
            }
            required = extras.stream().map(value -> RegexBudget.searchPattern(value, isRegex, caseSensitive)).toList();
        }
        catch (PatternSyntaxException e)
        {
            return ToolResult.error("Invalid allOf regex: " + e.getMessage() //$NON-NLS-1$
                + ". Correct the pattern or use isRegex=false.").toJson(); //$NON-NLS-1$
        }
        catch (IllegalArgumentException e)
        {
            return ToolResult.error(e.getMessage()).toJson();
        }

        // Resolve metadataType to folder prefix
        String metadataFolderPrefix = resolveMetadataFolder(metadataType);
        if (metadataType != null && !metadataType.isEmpty() && metadataFolderPrefix == null)
        {
            return ToolResult.error("Unknown metadataType '" + metadataType + "'. Supported: " //$NON-NLS-1$ //$NON-NLS-2$
                + supportedMetadataTypes()
                + ". The singular type name (e.g. Document) and the Russian names are accepted too.").toJson(); //$NON-NLS-1$
        }

        IResource srcFolder = project.findMember("src"); //$NON-NLS-1$
        if (srcFolder == null)
        {
            return ToolResult.error("src/ folder not found in project " + projectName).toJson(); //$NON-NLS-1$
        }

        SearchScopeArguments scope = SearchScopeArguments.read(params, projectName,
            JsonArrayArguments.extractArrayArgument(params, SearchScopeArguments.PARAM_MODULE_TYPES));
        if (scope.errorJson() != null)
        {
            return scope.errorJson();
        }

        // Search
        // full and lines both print detailed matches (lines prints no context, but keeps limit)
        boolean collectDetails = MODE_FULL.equals(outputMode) || SearchResultFormatter.MODE_LINES.equals(outputMode);
        ResourceTextSearch search = includeTextTemplates
            ? ResourceTextSearch.withTextTemplates(pattern, scope.scope(), metadataFolderPrefix,
                maxResults, contextLines, collectDetails, path -> templateValidator.test(ctx, path))
            : new ResourceTextSearch(pattern, ".bsl", scope.scope(), //$NON-NLS-1$
                metadataFolderPrefix, maxResults, contextLines, collectDetails);

        search.requirePatterns(required);
        if (!MODE_COUNT.equals(outputMode))
        {
            search.namingMethods(offset, maxResults);
        }

        String finalOutputMode = outputMode;
        int finalMaxResults = maxResults;
        Function<List<IFile>, ModuleTextIndex> index = fullScan ? null
            : modules -> ModuleTextIndex.lookUp(project, modules, query, caseSensitive);
        return startOrInline(waitSeconds, () -> runSearch(srcFolder, search, index, scope, finalOutputMode, query,
            finalMaxResults, offset));
    }

    /** The error for an includeTextTemplates combination that cannot run, or null when it can. */
    private static String textTemplateOptionsError(boolean includeTextTemplates, boolean isRegex,
        String metadataType)
    {
        if (includeTextTemplates && isRegex)
        {
            return ToolResult.error(
                "includeTextTemplates=true requires literal search: set isRegex=false, " //$NON-NLS-1$
                + "or set includeTextTemplates=false to search BSL with a regex.").toJson(); //$NON-NLS-1$
        }
        if (!includeTextTemplates && MetadataTypeUtils.resolve(metadataType) == MetadataTypeInfo.COMMON_TEMPLATE)
        {
            return ToolResult.error("metadataType='" + metadataType //$NON-NLS-1$
                + "' requires includeTextTemplates=true. Set includeTextTemplates=true " //$NON-NLS-1$
                + "and isRegex=false to search saved TextDocument templates.").toJson(); //$NON-NLS-1$
        }
        return null;
    }

    /** The lower-cased output mode (full when absent), or null when it is not a known mode. */
    private static String normalizeOutputMode(String requested)
    {
        String outputMode = requested;
        if (outputMode == null || outputMode.isEmpty())
        {
            outputMode = MODE_FULL;
        }
        outputMode = outputMode.toLowerCase(Locale.ROOT);
        if (!MODE_FULL.equals(outputMode) && !SearchResultFormatter.MODE_LINES.equals(outputMode)
            && !MODE_COUNT.equals(outputMode) && !MODE_FILES.equals(outputMode))
        {
            return null;
        }
        return outputMode;
    }

    /** Searches and renders; the one body shared by the inline and the background path. */
    private static String runSearch(IResource srcFolder, ResourceTextSearch search,
        Function<List<IFile>, ModuleTextIndex> lookup, SearchScopeArguments scope, String outputMode, String query,
        int maxResults, int offset)
    {
        String[] unavailable = new String[1];
        try
        {
            if (lookup == null)
            {
                search.scan(srcFolder);
            }
            else
            {
                search.scan(srcFolder, modules -> {
                    ModuleTextIndex index = lookup.apply(modules);
                    unavailable[0] = index.unavailable();
                    return index::canHold;
                });
            }
        }
        catch (RegexBudget.Stopped stopped)
        {
            return ToolResult.error(stopped.getMessage() + " Use isRegex=false for literal search.").toJson(); //$NON-NLS-1$
        }
        catch (CoreException e)
        {
            return ToolResult.error("Failed to search project: " + e.getMessage()).toJson(); //$NON-NLS-1$
        }
        String answer = SearchResultFormatter.forCode().format(outputMode, query, search, maxResults, offset);
        if (unavailable[0] != null)
        {
            answer += "\n**Note:** EDT's text index was not used (" + unavailable[0] //$NON-NLS-1$
                + "), so the search went through the saved files.\n"; //$NON-NLS-1$
        }
        return scope.withWarnings(answer);
    }

    /**
     * Runs the scan as a background job and waits up to {@code waitSeconds} for it. A scan that
     * finishes in time answers exactly as an inline scan would; otherwise the caller gets the job id.
     * With every worker busy the job is queued (its budget covers the wait), so the call still returns
     * its jobId within {@code waitSeconds}. A stopping host answers with an error and runs nothing. A result handed
     * back here leaves no record behind; a job still running, or one whose call the client cancelled, is left for
     * polling.
     */
    private String startOrInline(int waitSeconds, Supplier<String> scan)
    {
        BackgroundJobs jobs = jobsSupplier.get();
        if (jobs == null || jobs.isClosed())
        {
            return shuttingDown();
        }
        JobSnapshot started;
        try
        {
            started = jobs.startWithTimeoutMessages(SearchInCodeJobs.TOOL, jobTimeoutMs,
                "Searching src/**/*.bsl", timeoutMessages(jobTimeoutMs), progress -> scan.get()); //$NON-NLS-1$
        }
        catch (RejectedExecutionException e)
        {
            if (jobs.isClosed() || McpConstants.HOST_SHUTTING_DOWN.equals(e.getMessage()))
            {
                return shuttingDown();
            }
            return ToolResult.error(McpConstants.NOTHING_RAN_RETRY_IS_SAFE
                + " Too many searches are running or queued; no job was started. Poll the earlier " //$NON-NLS-1$
                + "search jobs with get_job_status, or " + AgentTexts.retrySameCallIn(30)).toJson(); //$NON-NLS-1$
        }
        JobSnapshot latest = BackgroundJobPolling.await(jobs, started.getId(), waitSeconds);
        if (latest == null)
        {
            return shuttingDown();
        }
        if (latest.getStatus() == BackgroundJobs.Status.RUNNING)
        {
            return "**Pending:** the search continues in background job `" + latest.getId() //$NON-NLS-1$
                + "`. Poll it with `get_job_status` using `jobId=\"" + latest.getId() //$NON-NLS-1$
                + "\"`; do not call " + NAME + " again for this search.\n\n" //$NON-NLS-1$ //$NON-NLS-2$
                + BackgroundJobRenderer.render(latest);
        }
        String answer;
        switch (latest.getStatus())
        {
            case DONE:
                answer = String.valueOf(latest.getResult());
                break;
            case FAILED:
                answer = ToolResult.error("Search failed: " + latest.getErrorMessage()).toJson(); //$NON-NLS-1$
                break;
            default:
                answer = BackgroundJobRenderer.render(latest);
                break;
        }
        BackgroundJobPolling.discardAnswered(jobs, latest.getId());
        return answer;
    }

    /** The host is stopping: no scan was started, and none runs unbounded in the caller's thread. */
    private static String shuttingDown()
    {
        return ToolResult.error(McpConstants.HOST_SHUTTING_DOWN + ' ' + McpConstants.NOTHING_RAN).toJson();
    }

    private static TimeoutMessages timeoutMessages(long budgetMs)
    {
        String message = "The search ran past its " + formatBudget(budgetMs) //$NON-NLS-1$
            + " budget and was stopped. Narrow it with objects, objectFqns, moduleTypes or metadataType."; //$NON-NLS-1$
        return new TimeoutMessages(message, message);
    }

    private static String formatBudget(long budgetMs)
    {
        return budgetMs % 60_000L == 0 ? TimeUnit.MILLISECONDS.toMinutes(budgetMs) + " minute" //$NON-NLS-1$
            : TimeUnit.MILLISECONDS.toSeconds(budgetMs) + " second"; //$NON-NLS-1$
    }

    /**
     * Resolves a metadataType string - any spelling {@link MetadataTypeUtils} knows: plural or singular,
     * English or Russian, any case - to the corresponding folder prefix.
     *
     * @return folder prefix (e.g. "Documents/") or null if type is unknown or is not a metadataType family
     */
    private static String resolveMetadataFolder(String metadataType)
    {
        MetadataTypeInfo info = MetadataTypeUtils.resolve(metadataType);
        return info != null && METADATA_TYPES.contains(info) ? info.getDirectoryName() + "/" : null; //$NON-NLS-1$
    }

    /** The accepted metadataType values, as the plural lowerCamel names, in catalogue order. */
    private static String supportedMetadataTypes()
    {
        StringJoiner names = new StringJoiner(", "); //$NON-NLS-1$
        for (MetadataTypeInfo info : METADATA_TYPES)
        {
            names.add(info.getConfigReferenceName());
        }
        return names.toString();
    }
}
