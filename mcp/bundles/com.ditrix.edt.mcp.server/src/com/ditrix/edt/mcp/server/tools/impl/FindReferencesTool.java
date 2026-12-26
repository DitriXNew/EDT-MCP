/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import java.util.Locale;
import java.util.Map;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.BackgroundJobPolling;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.BoundedJob;
import com.ditrix.edt.mcp.server.utils.BslIndexBuild;
import com.ditrix.edt.mcp.server.utils.BuildUtils;
import com.ditrix.edt.mcp.server.utils.DedicatedJobRegistry;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.tools.base.OperationJob;
import com.ditrix.edt.mcp.server.utils.MetadataReferenceService;
import com.ditrix.edt.mcp.server.utils.MetadataReferenceService.Scope;
import com.ditrix.edt.mcp.server.utils.ReferenceSearchBound;
import com.ditrix.edt.mcp.server.utils.Pagination;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker.SearchDependenciesResult;
import com.ditrix.edt.mcp.server.utils.ServerTiming;

/**
 * Tool to find all references to a metadata object.
 * Returns all places where the object is used: in other metadata objects and BSL code.
 * <p>
 * The search is a pure read and runs as a background job: the code of a large configuration takes longer to walk
 * than a client waits for one call. A call whose wait ends first answers what the search has found so far.
 */
public class FindReferencesTool implements IMcpTool
{
    public static final String NAME = "find_references"; //$NON-NLS-1$

    /** Fixed, shared budget for the pure-query search-scope settle before the search. */
    static final long SEARCH_SCOPE_SETTLE_TIMEOUT_MS = 10_000L;

    /** What the search leaves of the job budget, so it reports what it found before the job itself is ended. */
    static final long REPORT_RESERVE_MS = 60_000L;

    /** The default and the largest wait of one call, in seconds. */
    static final int WAIT_SECONDS = (int)(ServerTiming.CLIENT_ANSWER_BUDGET_MS / 1000L);

    /** The bounded pre-scan readiness wait; production is {@link ProjectStateChecker#awaitSearchScopeReady}. */
    interface SearchScopeSettler
    {
        /**
         * @return the last snapshot the wait saw; the scan ignores it and captures its own fresh one,
         *     the value exists so the production wiring is observable
         */
        SearchDependenciesResult settle(String projectName, long budgetMs);
    }

    /** The bounded wait for the build that indexes written modules; production is {@link #awaitIndexBuild}. */
    interface IndexBuildWaiter
    {
        /** @return whether every pending workspace build has ended well */
        boolean await(String projectName, long budgetMs);
    }

    /** The bounded reference search itself; production is {@link MetadataReferenceService#findReferences}. */
    interface ReferenceSearch
    {
        /** @param indexPending whether modules written lately may be missing from the BSL index */
        String find(String projectName, String objectFqn, ReferenceSearchBound bound, Scope scope,
            boolean indexPending, MetadataReferenceService.Progress progress);
    }

    private final IndexBuildWaiter indexBuildWaiter;
    private final SearchScopeSettler searchScopeSettler;
    private final ReferenceSearch referenceSearch;
    private final Supplier<BackgroundJobs> jobsSupplier;
    /** Monotonic clock the time budget is measured on. */
    private final LongSupplier nanoClock;

    public FindReferencesTool()
    {
        this(FindReferencesTool::awaitIndexBuild, ProjectStateChecker::awaitSearchScopeReady,
            new MetadataReferenceService()::findReferences, DedicatedJobRegistry.REFERENCES::shared, System::nanoTime);
    }

    FindReferencesTool(IndexBuildWaiter indexBuildWaiter, SearchScopeSettler searchScopeSettler,
        ReferenceSearch referenceSearch, Supplier<BackgroundJobs> jobsSupplier, LongSupplier nanoClock)
    {
        this.indexBuildWaiter = indexBuildWaiter;
        this.searchScopeSettler = searchScopeSettler;
        this.referenceSearch = referenceSearch;
        this.jobsSupplier = jobsSupplier;
        this.nanoClock = nanoClock;
    }

    /** An unknown project is the caller's error to report at once, not a build to wait for. */
    private static boolean awaitIndexBuild(String projectName, long budgetMs)
    {
        return !ProjectContext.of(projectName).exists()
            || BslIndexBuild.awaitPending(budgetMs) == BuildUtils.BuildWait.DRAINED;
    }

    /** Package-visible so a headless test can prove what the public constructor wired. */
    IndexBuildWaiter indexBuildWaiter()
    {
        return indexBuildWaiter;
    }

    /** Package-visible so a headless test can prove what the public constructor wired. */
    SearchScopeSettler searchScopeSettler()
    {
        return searchScopeSettler;
    }

    /** Input param: FQN of the metadata object to find references to. */
    private static final String KEY_OBJECT_FQN = "objectFqn"; //$NON-NLS-1$

    /** Input param: which part of the references to search for. */
    private static final String KEY_SCOPE = "scope"; //$NON-NLS-1$

    /** Input param: how long this call waits for its search. */
    private static final String KEY_WAIT_SECONDS = "waitSeconds"; //$NON-NLS-1$

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Discover where a metadata object is used throughout the configuration and BSL code. " //$NON-NLS-1$
            + "Parameters and examples: get_tool_guide('find_references')."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .stringProperty(McpKeys.PROJECT_NAME,
                "EDT project name (required)", true) //$NON-NLS-1$
            .stringProperty(KEY_OBJECT_FQN,
                "FQN of the object to search for, e.g. 'Catalog.Products' " + //$NON-NLS-1$
                "(type token may be English or Russian) (required)", true) //$NON-NLS-1$
            .integerProperty("limit", //$NON-NLS-1$
                "Max references to collect (default 100, max 500), overall, not per category; " //$NON-NLS-1$
                + "the search itself stops one past it and says that more exist.") //$NON-NLS-1$
            .enumProperty(KEY_SCOPE,
                "What to search: all (default), metadata (no BSL code, fast), code (BSL code only)", //$NON-NLS-1$
                Scope.ALL.value(), Scope.METADATA.value(), Scope.CODE.value())
            .integerProperty(KEY_WAIT_SECONDS,
                "Seconds to wait before answering the references found so far and a jobId (0-" + WAIT_SECONDS //$NON-NLS-1$
                + ", default " + WAIT_SECONDS + ")", 0, WAIT_SECONDS) //$NON-NLS-1$ //$NON-NLS-2$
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
        String objectFqn = JsonUtils.extractStringArgument(params, KEY_OBJECT_FQN);
        if (objectFqn != null && !objectFqn.isEmpty())
        {
            String safeName = objectFqn.replace(".", "-").toLowerCase(Locale.ROOT); //$NON-NLS-1$ //$NON-NLS-2$
            return "references-" + safeName + ".md"; //$NON-NLS-1$ //$NON-NLS-2$
        }
        return "references.md"; //$NON-NLS-1$
    }

    @Override
    public String execute(Map<String, String> params)
    {
        // Validate required parameters via the shared guard (canonical reference
        // for the broader required-guard migration).
        String missing = JsonUtils.requireArgument(params, McpKeys.PROJECT_NAME);
        if (missing != null)
        {
            return missing;
        }
        missing = JsonUtils.requireArgument(params, KEY_OBJECT_FQN);
        if (missing != null)
        {
            return missing;
        }

        String projectName = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);
        String objectFqn = JsonUtils.extractStringArgument(params, KEY_OBJECT_FQN);
        String scopeValue = JsonUtils.extractStringArgument(params, KEY_SCOPE);
        Scope scope = Scope.of(scopeValue);
        if (scope == null)
        {
            return ToolResult.error("scope must be one of 'all', 'metadata', 'code', but was '" + scopeValue //$NON-NLS-1$
                + "'. Omit it to search both metadata and BSL code.").toJson(); //$NON-NLS-1$
        }

        Integer waitSeconds = BackgroundJobPolling.readWaitSeconds(params, KEY_WAIT_SECONDS, WAIT_SECONDS,
            WAIT_SECONDS);
        if (waitSeconds == null)
        {
            return BackgroundJobPolling.waitSecondsError(KEY_WAIT_SECONDS,
                params.get(KEY_WAIT_SECONDS), WAIT_SECONDS, WAIT_SECONDS);
        }

        // The limit bounds the search itself (issue #931): the scan stops one reference past it.
        int limit = Pagination.clampLimit(
            JsonUtils.extractIntArgument(params, "limit", ReferenceSearchBound.DEFAULT_LIMIT), //$NON-NLS-1$
            ReferenceSearchBound.MAX_LIMIT);

        BackgroundJobs jobs = jobsSupplier.get();
        if (jobs == null)
        {
            return ToolResult.error(McpConstants.HOST_SHUTTING_DOWN + ' ' + McpConstants.NOTHING_RAN).toJson();
        }
        MetadataReferenceService.Progress progress = new MetadataReferenceService.Progress();
        OperationJob.Call call = new OperationJob.Call(NAME, "the reference search for " + objectFqn, null, //$NON-NLS-1$
            OperationJob.DEFAULT_BUDGET_MS, OperationJob.Hold.NOTHING, Map.of());
        return OperationJob.run(jobs, call, waitSeconds, null,
            steps -> search(projectName, objectFqn, limit, scope, steps, progress),
            job -> progress.report(objectFqn, runningNote(job)));
    }

    private String search(String projectName, String objectFqn, int limit, Scope scope, OperationJob.Steps steps,
        MetadataReferenceService.Progress progress)
    {
        progress.onStage(steps::reached);
        // Counted from here, so the readiness wait below is paid out of the budget.
        ReferenceSearchBound bound = ReferenceSearchBound.of(limit,
            Math.max(0L, steps.remainingMillis() - REPORT_RESERVE_MS), nanoClock, steps::cancelled);
        BoundedJob.Deadline settle = new BoundedJob.Deadline(SEARCH_SCOPE_SETTLE_TIMEOUT_MS, nanoClock);
        // The build first: it starts the checks the readiness wait covers. A metadata search reads no index.
        boolean indexPending = scope != Scope.METADATA
            && !indexBuildWaiter.await(projectName, settle.remainingMs());
        searchScopeSettler.settle(projectName, settle.remainingMs());
        try
        {
            String report = referenceSearch.find(projectName, objectFqn, bound, scope, indexPending, progress);
            if (!ToolResult.isErrorPayload(report))
            {
                steps.cancellationResult(report);
            }
            return report;
        }
        catch (RuntimeException e)
        {
            Log.error("Error finding references", e); //$NON-NLS-1$
            return ToolResult.error(PlatformFailures.describe(e)).toJson();
        }
    }

    private static String runningNote(JobSnapshot job)
    {
        return "**Search still running:** it continues in background job `" + job.getId() //$NON-NLS-1$
            + "`, so more references may exist and the total is unknown. Poll `get_job_status` with `jobId=\"" //$NON-NLS-1$
            + job.getId() + "\"` for the complete answer; do not call " + NAME //$NON-NLS-1$
            + " again for it. `cancel_job` stops the search."; //$NON-NLS-1$
    }
}
