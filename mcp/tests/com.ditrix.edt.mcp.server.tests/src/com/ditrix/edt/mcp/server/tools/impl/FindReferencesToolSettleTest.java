/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.*;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.After;
import org.junit.Test;

import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker.SearchDependenciesResult;

/** The readiness wait ends before the scan starts, both on the worker of the search and never on the UI thread. */
public class FindReferencesToolSettleTest
{
    private final BackgroundJobs jobs = new BackgroundJobs(4, 1);

    @After
    public void closeJobs()
    {
        jobs.close();
    }

    @Test
    public void settlesForTenSecondsBeforeTheScanOnTheSameWorker()
    {
        List<String> events = Collections.synchronizedList(new ArrayList<>());
        Thread caller = Thread.currentThread();
        AtomicReference<Thread> worker = new AtomicReference<>();
        FindReferencesTool tool = new FindReferencesTool((name, budget) -> true, (name, budget) -> {
            worker.set(Thread.currentThread());
            events.add("settle:" + name + ":" + budget);
            return null;
        }, (name, fqn, bound, scope, pending, progress) -> {
            assertSame(worker.get(), Thread.currentThread());
            events.add("scan");
            return "answer";
        }, () -> jobs, () -> 0L);

        assertEquals("answer", tool.execute(Map.of("projectName", "P", "objectFqn", "Catalog.X")));

        assertNotSame("a caller on the UI thread must not run the search", caller, worker.get());

        assertEquals(10_000L, FindReferencesTool.SEARCH_SCOPE_SETTLE_TIMEOUT_MS);
        assertEquals(List.of("settle:P:10000", "scan"), events);
    }

    @Test
    public void missingArgumentsStartNoJob()
    {
        FindReferencesTool tool = new FindReferencesTool((name, budget) -> true, (name, budget) -> null,
            (name, fqn, bound, scope, pending, progress) -> "", () -> {
                throw new AssertionError("invalid input reached the jobs");
            }, () -> 0L);
        assertTrue(tool.execute(Map.of("projectName", "P")).contains("objectFqn is required"));
        assertTrue(tool.execute(Map.of("objectFqn", "Catalog.X")).contains("projectName is required"));
    }

    /**
     * The injected-settler tests above prove the ORDER; this proves what the public constructor - the
     * one the registry uses - actually wired: only ProjectStateChecker.awaitSearchScopeReady answers a
     * blank name with an undetermined snapshot (a no-op settler has nothing to return).
     */
    @Test
    public void thePublicConstructorWiresTheRealSearchScopeWait()
    {
        FindReferencesTool.SearchScopeSettler settler = new FindReferencesTool().searchScopeSettler();
        SearchDependenciesResult blank = settler.settle("", FindReferencesTool.SEARCH_SCOPE_SETTLE_TIMEOUT_MS);
        assertNotNull("the public constructor must wire the real search-scope wait", blank);
        assertFalse(blank.isDetermined());
        SearchDependenciesResult missing = settler.settle(null, 0);
        assertNotNull(missing);
        assertFalse(missing.isDetermined());
    }
}
