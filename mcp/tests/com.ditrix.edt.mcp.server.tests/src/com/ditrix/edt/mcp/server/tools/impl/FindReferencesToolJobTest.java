/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.After;
import org.junit.Test;

import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.BackgroundJobRenderer;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.Status;
import com.ditrix.edt.mcp.server.utils.DedicatedJobRegistry;
import com.ditrix.edt.mcp.server.utils.ReferenceSearchBound;

/** Issue #1651: a search that outlives the wait of its call goes on as a job and loses nothing. */
public class FindReferencesToolJobTest
{
    private final BackgroundJobs jobs = new BackgroundJobs(4, 1);
    private final CountDownLatch started = new CountDownLatch(1);
    private final CountDownLatch finish = new CountDownLatch(1);
    private final AtomicReference<ReferenceSearchBound> bound = new AtomicReference<>();
    /** What the search answers; set before it starts. */
    private volatile String answer = "complete answer"; //$NON-NLS-1$

    @After
    public void closeJobs()
    {
        finish.countDown();
        jobs.close();
    }

    private FindReferencesTool tool(BackgroundJobs registry)
    {
        return new FindReferencesTool((name, budget) -> true, (name, budget) -> null,
            (name, fqn, searchBound, scope, pending, progress) -> {
                bound.set(searchBound);
                started.countDown();
                try
                {
                    finish.await(30, TimeUnit.SECONDS);
                }
                catch (InterruptedException e)
                {
                    Thread.currentThread().interrupt();
                }
                return answer;
            }, () -> registry, System::nanoTime);
    }

    private static Map<String, String> params(String waitSeconds)
    {
        Map<String, String> params = new HashMap<>(Map.of("projectName", "P", "objectFqn", "CommonModule.X")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        if (waitSeconds != null)
        {
            params.put("waitSeconds", waitSeconds); //$NON-NLS-1$
        }
        return params;
    }

    private String startedJob(String answer)
    {
        var id = java.util.regex.Pattern.compile("background job `([0-9a-f-]{36})`").matcher(answer); //$NON-NLS-1$
        assertTrue(answer, id.find());
        return id.group(1);
    }

    @Test
    public void aWaitThatEndsFirstAnswersTheJobAndTheJobDeliversTheCompleteAnswer() throws Exception
    {
        String running = tool(jobs).execute(params("0")); //$NON-NLS-1$

        String id = startedJob(running);
        assertEquals("# References to CommonModule.X\n\n**References found so far:** 0\n\n" //$NON-NLS-1$
            + "**Search still running:** it continues in background job `" + id //$NON-NLS-1$
            + "`, so more references may exist and the total is unknown. Poll `get_job_status` with `jobId=\"" + id //$NON-NLS-1$
            + "\"` for the complete answer; do not call find_references again for it. `cancel_job` stops the search." //$NON-NLS-1$
            + "\n\nNo references found yet.\n", running); //$NON-NLS-1$

        finish.countDown();
        BackgroundJobs.JobSnapshot done = jobs.await(id, 30_000);
        assertEquals(Status.DONE, done.getStatus());
        assertEquals("complete answer", done.getResult()); //$NON-NLS-1$
    }

    @Test
    public void cancellingTheJobStopsTheSearch() throws Exception
    {
        String id = startedJob(tool(jobs).execute(params("0"))); //$NON-NLS-1$
        assertTrue(started.await(30, TimeUnit.SECONDS));
        assertFalse(bound.get().shouldStop(0));

        jobs.cancel(id);

        assertTrue(bound.get().shouldStop(0));
        assertEquals(ReferenceSearchBound.StopReason.CANCELLED, bound.get().stopReason());
    }

    @Test
    public void aCancelledJobAnswersTheReferencesItHadFound() throws Exception
    {
        String report = "# References to CommonModule.X\n\n**References shown:** 1\n\n- CommonModule.User Module [Line 7]\n"; //$NON-NLS-1$
        answer = report;
        String id = startedJob(tool(jobs).execute(params("0"))); //$NON-NLS-1$
        assertTrue(started.await(30, TimeUnit.SECONDS));

        jobs.cancel(id);

        BackgroundJobs.JobSnapshot ended = jobs.await(id, 30_000);
        assertEquals(Status.CANCELLED, ended.getStatus());
        assertEquals(report, ended.getResult());
        String status = BackgroundJobRenderer.render(ended);
        assertTrue(status, status.contains("## Cancellation\n\n" + report)); //$NON-NLS-1$
        assertFalse(status, status.contains(McpConstants.NOTHING_RAN));
    }

    /** An error is no report: the cancelled job keeps the answer that nothing ran. */
    @Test
    public void aCancelledJobWhoseSearchFailedSaysThatNothingRan() throws Exception
    {
        answer = ToolResult.error("Project not found: P").toJson(); //$NON-NLS-1$
        String id = startedJob(tool(jobs).execute(params("0"))); //$NON-NLS-1$
        assertTrue(started.await(30, TimeUnit.SECONDS));

        jobs.cancel(id);

        String result = String.valueOf(jobs.await(id, 30_000).getResult());
        assertTrue(result, result.contains("it was cancelled before the first change")); //$NON-NLS-1$
    }

    @Test
    public void aWaitOutsideTheRangeStartsNoSearch()
    {
        for (String bad : new String[] {"46", "-1", "abc"}) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            String refused = tool(jobs).execute(params(bad));
            assertTrue(refused, refused.contains("waitSeconds") && refused.contains(bad) && refused.contains("0 to 45")); //$NON-NLS-1$ //$NON-NLS-2$
        }
        assertEquals(1, started.getCount());
        String schema = new FindReferencesTool().getInputSchema();
        assertTrue(schema, schema.contains("(0-45, default 45)")); //$NON-NLS-1$
    }

    @Test
    public void aStoppingHostRunsNothing()
    {
        String refused = tool(null).execute(params(null));
        assertTrue(refused, refused.contains(McpConstants.HOST_SHUTTING_DOWN + ' ' + McpConstants.NOTHING_RAN));
        assertEquals(1, started.getCount());
    }

    @Test
    public void theJobsOfTheSearchAreClosedAndListedWithTheOthers()
    {
        assertTrue(DedicatedJobRegistry.ALL.contains(DedicatedJobRegistry.REFERENCES));
    }
}
