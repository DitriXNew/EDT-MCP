/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

import org.eclipse.swt.widgets.Display;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.BslIndexBuild;
import com.ditrix.edt.mcp.server.utils.BuildUtils;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.utils.ReadToolExecution;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.utils.MetadataReferenceService;
import com.ditrix.edt.mcp.server.utils.MetadataReferenceService.Scope;
import com.ditrix.edt.mcp.server.utils.ReferenceSearchBound;
import com.ditrix.edt.mcp.server.utils.Pagination;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker.SearchDependenciesResult;

/**
 * Tool to find all references to a metadata object.
 * Returns all places where the object is used: in other metadata objects and BSL code.
 */
public class FindReferencesTool implements IMcpTool
{
    public static final String NAME = "find_references"; //$NON-NLS-1$

    /** Fixed, shared budget for the pure-query search-scope settle before entering the UI thread. */
    static final long SEARCH_SCOPE_SETTLE_TIMEOUT_MS = 10_000L;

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
            boolean indexPending);
    }

    private final IndexBuildWaiter indexBuildWaiter;
    private final SearchScopeSettler searchScopeSettler;
    private final Consumer<Runnable> uiRunner;
    /** Whether the calling thread is the SWT UI thread; there the settle must not sleep. */
    private final BooleanSupplier onUiThread;
    private final ReferenceSearch referenceSearch;
    /** Monotonic clock the time budget is measured on. */
    private final LongSupplier nanoClock;

    public FindReferencesTool()
    {
        this(FindReferencesTool::awaitIndexBuild, ProjectStateChecker::awaitSearchScopeReady,
            ReadToolExecution::dispatch, () -> Display.getCurrent() != null, FindReferencesTool::search,
            System::nanoTime);
    }

    FindReferencesTool(SearchScopeSettler searchScopeSettler, Consumer<Runnable> uiRunner,
        BooleanSupplier onUiThread)
    {
        this((projectName, budgetMs) -> true, searchScopeSettler, uiRunner, onUiThread, FindReferencesTool::search,
            System::nanoTime);
    }

    FindReferencesTool(IndexBuildWaiter indexBuildWaiter, SearchScopeSettler searchScopeSettler,
        Consumer<Runnable> uiRunner, BooleanSupplier onUiThread, ReferenceSearch referenceSearch,
        LongSupplier nanoClock)
    {
        this.indexBuildWaiter = indexBuildWaiter;
        this.searchScopeSettler = searchScopeSettler;
        this.uiRunner = uiRunner;
        this.onUiThread = onUiThread;
        this.referenceSearch = referenceSearch;
        this.nanoClock = nanoClock;
    }

    private static String search(String projectName, String objectFqn, ReferenceSearchBound bound, Scope scope,
        boolean indexPending)
    {
        return new MetadataReferenceService().findReferences(projectName, objectFqn, bound, scope, indexPending);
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
    BooleanSupplier onUiThread()
    {
        return onUiThread;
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

        // Shared typed accessor (handles the "42.0" form and invalid/missing -> default), clamped to
        // [1, 500]. The limit bounds the search itself (issue #931): the scan stops one reference past
        // it, and the time budget - counted from here, so the readiness wait below is paid out of it -
        // stops it with a labelled partial answer before the client's transport timeout.
        int limit = Pagination.clampLimit(
            JsonUtils.extractIntArgument(params, "limit", ReferenceSearchBound.DEFAULT_LIMIT), //$NON-NLS-1$
            ReferenceSearchBound.MAX_LIMIT);
        ReferenceSearchBound bound =
            ReferenceSearchBound.of(limit, ReferenceSearchBound.TIME_BUDGET_MS, nanoClock);

        // EDT can need the UI thread while settling, so the wait runs only off it. The in-process
        // bridge dispatches on its caller's thread, which can be the UI thread: sleeping there would
        // freeze EDT and stall the very derived-data work being awaited. The scan captures its own
        // fresh snapshot either way, so a skipped wait still reports the adopted copies it missed.
        boolean wait = !onUiThread.getAsBoolean();
        long settleStart = nanoClock.getAsLong();
        // The build first: it starts the checks the readiness wait covers. A metadata search reads no index.
        boolean indexPending = scope != Scope.METADATA
            && !indexBuildWaiter.await(projectName, wait ? SEARCH_SCOPE_SETTLE_TIMEOUT_MS : 0L);
        if (wait)
        {
            searchScopeSettler.settle(projectName, Math.max(0L, SEARCH_SCOPE_SETTLE_TIMEOUT_MS
                - TimeUnit.NANOSECONDS.toMillis(nanoClock.getAsLong() - settleStart)));
        }

        // Execute on UI thread
        AtomicReference<String> resultRef = new AtomicReference<>();

        uiRunner.accept(() -> {
            try
            {
                String result = com.ditrix.edt.mcp.server.host.HostKind.current() == com.ditrix.edt.mcp.server.host.HostKind.HEADLESS
                    ? ReadToolExecution.read(projectName, NAME,
                        () -> referenceSearch.find(projectName, objectFqn, bound, scope, indexPending))
                    : referenceSearch.find(projectName, objectFqn, bound, scope, indexPending);
                resultRef.set(result);
            }
            catch (Exception e)
            {
                Log.error("Error finding references", e); //$NON-NLS-1$
                resultRef.set(ToolResult.error(e.getMessage()).toJson());
            }
        });

        return resultRef.get();
    }
}
