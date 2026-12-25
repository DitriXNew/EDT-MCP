/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.AfterClass;
import org.junit.Test;

import com.ditrix.edt.mcp.server.tools.base.OperationJob;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.MetadataReferenceService;
import com.ditrix.edt.mcp.server.utils.ReferenceSearchBound;

/**
 * Issue #931: the tool hands the reference search a REAL bound - the clamped {@code limit} and a time
 * budget counted from the start of its job, so the pre-scan readiness wait is paid out of the same
 * budget and the search reports what it found before the job itself is ended.
 */
public class FindReferencesToolBoundTest
{
    private static final long SETTLE_NANOS = TimeUnit.SECONDS.toNanos(10);

    private static final BackgroundJobs JOBS = new BackgroundJobs(32, 2);

    @AfterClass
    public static void closeJobs()
    {
        JOBS.close();
    }

    private static final class Probe
    {
        final List<ReferenceSearchBound> bounds = new ArrayList<>();
        final List<MetadataReferenceService.Scope> scopes = new ArrayList<>();
        int settles;
        final AtomicLong now = new AtomicLong(TimeUnit.SECONDS.toNanos(1000));

        FindReferencesTool tool()
        {
            return new FindReferencesTool((name, budget) -> true, (name, budget) -> {
                settles++;
                now.addAndGet(SETTLE_NANOS);
                return null;
            }, (projectName, objectFqn, bound, scope, indexPending, progress) -> {
                bounds.add(bound);
                scopes.add(scope);
                return "ok"; //$NON-NLS-1$
            }, () -> JOBS, now::get);
        }

        ReferenceSearchBound run(String limit)
        {
            Map<String, String> params = new HashMap<>();
            params.put("projectName", "P"); //$NON-NLS-1$ //$NON-NLS-2$
            params.put("objectFqn", "Catalog.X"); //$NON-NLS-1$ //$NON-NLS-2$
            if (limit != null)
            {
                params.put("limit", limit); //$NON-NLS-1$
            }
            assertEquals("ok", tool().execute(params)); //$NON-NLS-1$
            return bounds.get(bounds.size() - 1);
        }
    }

    /** The scope reaches the search; a value outside the enum is refused before any wait or search. */
    @Test
    public void theScopeReachesTheSearchAndAnUnknownOneIsRefused()
    {
        Map<String, String> params = new HashMap<>(Map.of("projectName", "P", "objectFqn", "Catalog.X")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        Probe probe = new Probe();
        for (String value : new String[] {null, "all", "metadata", "code"}) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            params.put("scope", value); //$NON-NLS-1$
            assertEquals("ok", probe.tool().execute(params)); //$NON-NLS-1$
        }
        assertEquals(List.of(MetadataReferenceService.Scope.ALL, MetadataReferenceService.Scope.ALL,
            MetadataReferenceService.Scope.METADATA, MetadataReferenceService.Scope.CODE), probe.scopes);

        params.put("scope", "bsl"); //$NON-NLS-1$ //$NON-NLS-2$
        String refused = probe.tool().execute(params);

        assertTrue(refused, refused.contains("scope must be one of 'all', 'metadata', 'code', but was 'bsl'")); //$NON-NLS-1$
        assertEquals(4, probe.scopes.size());
        assertEquals(4, probe.settles);
        assertTrue(new FindReferencesTool().getInputSchema().contains("[\"all\",\"metadata\",\"code\"]")); //$NON-NLS-1$
    }

    @Test
    public void theSearchGetsABoundNotAnOpenEndedScan()
    {
        ReferenceSearchBound bound = new Probe().run("50"); //$NON-NLS-1$
        assertTrue(bound.isBounded());
        assertEquals(50, bound.limit());
        assertTrue("the budget of the job less the reserve for the report: " + bound.budgetMillis(), //$NON-NLS-1$
            bound.budgetMillis() <= OperationJob.DEFAULT_BUDGET_MS - FindReferencesTool.REPORT_RESERVE_MS
                && bound.budgetMillis() > OperationJob.DEFAULT_BUDGET_MS - 2 * FindReferencesTool.REPORT_RESERVE_MS);
    }

    @Test
    public void theLimitIsClampedToOneThroughFiveHundredWithADefaultOfOneHundred()
    {
        Probe probe = new Probe();
        assertEquals(100, probe.run(null).limit());
        assertEquals(500, probe.run("9999").limit()); //$NON-NLS-1$
        assertEquals(1, probe.run("0").limit()); //$NON-NLS-1$
        assertEquals(1, probe.run("-3").limit()); //$NON-NLS-1$
    }

    /** The budget starts before the readiness wait, so the wait is spent out of it. */
    @Test
    public void theTimeBudgetCountsFromTheStartOfTheSearchIncludingTheSettle()
    {
        Probe probe = new Probe();
        long start = probe.now.get();
        ReferenceSearchBound bound = probe.run("10"); //$NON-NLS-1$
        long budget = TimeUnit.MILLISECONDS.toNanos(bound.budgetMillis());

        probe.now.set(start + budget - 1);
        assertFalse(bound.shouldStop(0));
        probe.now.set(start + budget);
        assertTrue(bound.shouldStop(0));
        assertEquals(ReferenceSearchBound.StopReason.TIME_BUDGET, bound.stopReason());
    }
}
