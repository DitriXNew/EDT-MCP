/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.HashMap;
import java.util.Map;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool.ResponseType;
import com.ditrix.edt.mcp.server.utils.BackgroundJobPolling;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.Status;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Contract and headless polling tests for {@link GetJobStatusTool}. */
public class GetJobStatusToolTest
{
    /** Longer than any wait here, so the job's own deadline never replaces the outcome under test. */
    private static final long NO_DEADLINE_MS = 600_000L;
    /** Bounds a broken test only; a job that ends releases its waiter at once. */
    private static final long END_WAIT_MS = 120_000L;

    private BackgroundJobs jobs;
    private GetJobStatusTool tool;

    @Before
    public void setUp()
    {
        jobs = new BackgroundJobs(20, 2);
        tool = new GetJobStatusTool(jobs);
    }

    @After
    public void tearDown()
    {
        jobs.close();
    }

    @Test
    public void testContract()
    {
        assertEquals(GetJobStatusTool.NAME, tool.getName());
        assertEquals(ResponseType.MARKDOWN, tool.getResponseType());
        assertTrue(tool.getDescription().contains("get_tool_guide('get_job_status')")); //$NON-NLS-1$

        JsonObject schema = JsonParser.parseString(tool.getInputSchema()).getAsJsonObject();
        JsonObject properties = schema.getAsJsonObject("properties"); //$NON-NLS-1$
        assertTrue(properties.has("jobId")); //$NON-NLS-1$
        assertTrue(properties.has("waitSeconds")); //$NON-NLS-1$
        assertTrue(schema.getAsJsonArray("required").contains( //$NON-NLS-1$
            JsonParser.parseString("\"jobId\""))); //$NON-NLS-1$
        assertFalse(schema.getAsJsonArray("required").contains( //$NON-NLS-1$
            JsonParser.parseString("\"waitSeconds\""))); //$NON-NLS-1$
        String waitDescription = properties.getAsJsonObject("waitSeconds") //$NON-NLS-1$
            .get("description").getAsString(); //$NON-NLS-1$
        assertTrue(waitDescription.contains("0 to " + AskWorkmateTool.MAX_WAIT_SECONDS)); //$NON-NLS-1$
    }

    @Test
    public void semanticJobSourceIsPolledWithProjectRoutingParameter()
    {
        var source = org.mockito.Mockito.mock(com.ditrix.edt.mcp.server.semantic.api.SemanticJobSource.class);
        var snapshot = new com.ditrix.edt.mcp.server.semantic.api.SemanticJobSource.Snapshot(
            "semantic-1", "semantic_index",
            com.ditrix.edt.mcp.server.semantic.api.SemanticJobSource.State.RUNNING,
            1, 0, 3, java.util.List.of(new com.ditrix.edt.mcp.server.semantic.api.SemanticJobSource.Progress(
                2, "Keyword: Indexing; 12.5 documents/s; estimated remaining documents: 250; ETA: 20 s")),
            null, null, null);
        org.mockito.Mockito.when(source.await("semantic-1", 0)).thenReturn(snapshot);
        try (var registration = com.ditrix.edt.mcp.server.utils.SemanticJobs.register(source)) {
            assertContains(tool.execute(Map.of("jobId", "semantic-1", "projectName", "P", "waitSeconds", "0")),
                "semantic-1", "semantic_index", "running", "12.5 documents/s", "ETA: 20 s");
        }
        assertContains(tool.execute(Map.of("jobId", "semantic-1", "waitSeconds", "0")), "Unknown or expired");
    }

    @Test
    public void testMissingAndBlankJobIdAreActionable()
    {
        assertContains(tool.execute(Map.of()), "jobId is required", "tool that started"); //$NON-NLS-1$ //$NON-NLS-2$
        assertContains(tool.execute(Map.of("jobId", "   ")), //$NON-NLS-1$ //$NON-NLS-2$
            "jobId", "non-empty", "tool that started"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    public void testUnknownJobIdIsActionable()
    {
        assertContains(tool.execute(Map.of("jobId", "missing-job-42", "waitSeconds", "0")), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "Unknown or expired jobId 'missing-job-42'", "tool that originally created", //$NON-NLS-1$ //$NON-NLS-2$
            "get_job_status"); //$NON-NLS-1$
    }

    @Test
    public void testWaitUsesAskWorkmateTransportBound()
    {
        Map<String, String> params = new HashMap<>();
        params.put("jobId", "any"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("waitSeconds", //$NON-NLS-1$
            Integer.toString(AskWorkmateTool.MAX_WAIT_SECONDS + 1));
        assertContains(tool.execute(params), "waitSeconds", //$NON-NLS-1$
            "0 to " + AskWorkmateTool.MAX_WAIT_SECONDS, "return immediately"); //$NON-NLS-1$ //$NON-NLS-2$

        params.put("waitSeconds", "-1"); //$NON-NLS-1$ //$NON-NLS-2$
        assertContains(tool.execute(params), "waitSeconds", "return immediately"); //$NON-NLS-1$ //$NON-NLS-2$

        // A JSON integer reaches the tool as 60.0; the refusal echoes it as the client sent it.
        params.put("waitSeconds", "60.0"); //$NON-NLS-1$ //$NON-NLS-2$
        String echoed = tool.execute(params);
        assertContains(echoed, "but was '60'"); //$NON-NLS-1$
        assertFalse(echoed, echoed.contains("60.0")); //$NON-NLS-1$
    }

    @Test
    public void testDoneSnapshotIncludesOwnerProgressAndResult()
    {
        JobSnapshot done = ended(Status.DONE, "Accepted | safely", progress -> { //$NON-NLS-1$
            progress.add("Finished work"); //$NON-NLS-1$
            return "terminal result"; //$NON-NLS-1$
        });

        String result = tool.execute(Map.of("jobId", done.getId(), "waitSeconds", "0")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertContains(result, "# Background job: done", "| owningTool | test_owner |", //$NON-NLS-1$ //$NON-NLS-2$
            "Accepted | safely", "Finished work", "## Result", "terminal result"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    }

    @Test
    public void testFailedJobIsTheErrorItsOwnerAnswersInlinePlusTheJobFacts()
    {
        JobSnapshot failed = ended(Status.FAILED, "Accepted", progress -> { //$NON-NLS-1$
            progress.add("Step | one"); //$NON-NLS-1$
            throw new IllegalStateException("Unknown git revision 'x'."); //$NON-NLS-1$
        });

        String result = tool.execute(Map.of("jobId", failed.getId(), "waitSeconds", "0")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(result, ToolResult.isErrorPayload(result));
        JsonObject answer = JsonParser.parseString(result).getAsJsonObject();
        JsonObject job = answer.remove("job").getAsJsonObject(); //$NON-NLS-1$
        assertEquals("the same shape as the owner's inline answer", //$NON-NLS-1$
            JsonParser.parseString(BackgroundJobPolling.failedAnswer(failed)), answer);
        assertEquals("Unknown git revision 'x'.", answer.get("error").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(failed.getId(), answer.get("jobId").getAsString()); //$NON-NLS-1$
        assertFalse(result, result.contains("mutation")); //$NON-NLS-1$

        assertEquals("test_owner", job.get("owningTool").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("failed", job.get("status").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(job.has("elapsed")); //$NON-NLS-1$
        JsonArray progress = job.getAsJsonArray("progress"); //$NON-NLS-1$
        assertEquals("Accepted", progress.get(0).getAsJsonObject().get("message").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Step | one", progress.get(1).getAsJsonObject().get("message").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(progress.get(1).getAsJsonObject().has("at")); //$NON-NLS-1$
    }

    /** The owner's own error object keeps its fields, and the marker of the failure keeps its strength. */
    @Test
    public void testFailedJobKeepsTheOwnersErrorFieldsAndItsMarker()
    {
        JobSnapshot unknown = ended(Status.FAILED, "Accepted", progress -> { //$NON-NLS-1$
            throw new BackgroundJobs.MarkedFailure(
                ToolResult.error("lost").put("reason", "hashMismatch").toJson(), "mutationOutcomeUnknown"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        });
        JsonObject answer = JsonParser.parseString(tool.execute(Map.of("jobId", unknown.getId()))).getAsJsonObject(); //$NON-NLS-1$
        assertFalse(answer.get("success").getAsBoolean()); //$NON-NLS-1$
        assertEquals("lost", answer.get("error").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("hashMismatch", answer.get("reason").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(answer.get("mutationOutcomeUnknown").getAsBoolean()); //$NON-NLS-1$

        JobSnapshot committed = ended(Status.FAILED, "Accepted", progress -> { //$NON-NLS-1$
            throw new BackgroundJobs.MarkedFailure("left a project", "mutationCommitted"); //$NON-NLS-1$ //$NON-NLS-2$
        });
        answer = JsonParser.parseString(tool.execute(Map.of("jobId", committed.getId()))).getAsJsonObject(); //$NON-NLS-1$
        assertTrue(answer.get("mutationCommitted").getAsBoolean()); //$NON-NLS-1$
        assertFalse(answer.has("mutationOutcomeUnknown")); //$NON-NLS-1$
    }

    /** A domain refusal inside a finished job, and a cancelled job, stay snapshots: only a FAILED job is an error. */
    @Test
    public void testDoneRefusalAndCancelledJobStaySnapshots() throws Exception
    {
        JobSnapshot refused = ended(Status.DONE, "Accepted", //$NON-NLS-1$
            progress -> ToolResult.error("refused").toJson()); //$NON-NLS-1$
        String done = tool.execute(Map.of("jobId", refused.getId())); //$NON-NLS-1$
        assertTrue(done, done.startsWith("# Background job: done")); //$NON-NLS-1$

        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        try
        {
            JobSnapshot held = jobs.start("test_owner", NO_DEADLINE_MS, "Accepted", progress -> { //$NON-NLS-1$ //$NON-NLS-2$
                release.await();
                return null;
            });
            jobs.cancel(held.getId());
            // A cancelled job ends when its worker exits, not when cancel returns.
            assertEquals(Status.CANCELLED, jobs.await(held.getId(), END_WAIT_MS).getStatus());
            String cancelled = tool.execute(Map.of("jobId", held.getId(), "waitSeconds", "0")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            assertTrue(cancelled, cancelled.startsWith("# Background job: cancelled")); //$NON-NLS-1$
        }
        finally
        {
            release.countDown();
        }
    }

    /** The UI thread must not wait, whichever registry holds the job; any other thread waits as asked. */
    @Test(timeout = 20_000)
    public void aCallerOnTheUiThreadGetsTheRunningJobWithoutWaiting()
    {
        java.util.concurrent.CountDownLatch finish = new java.util.concurrent.CountDownLatch(1);
        var source = org.mockito.Mockito.mock(com.ditrix.edt.mcp.server.semantic.api.SemanticJobSource.class);
        try (BackgroundJobs search = new BackgroundJobs(20, 2);
            var registration = com.ditrix.edt.mcp.server.utils.SemanticJobs.register(source))
        {
            GetJobStatusTool withSearch = new GetJobStatusTool(jobs, null, search);
            for (BackgroundJobs registry : java.util.List.of(jobs, search))
            {
                String id = registry.start("test_owner", NO_DEADLINE_MS, "Accepted", progress -> { //$NON-NLS-1$ //$NON-NLS-2$
                    finish.await();
                    return "finished"; //$NON-NLS-1$
                }).getId();
                assertContains(withSearch.execute(Map.of("jobId", id, "waitSeconds", "45"), true), id, "running"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            }
            withSearch.execute(Map.of("jobId", "semantic-ui", "waitSeconds", "45"), true); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            org.mockito.Mockito.verify(source).await("semantic-ui", 0); //$NON-NLS-1$
            withSearch.execute(Map.of("jobId", "semantic-other", "waitSeconds", "45"), false); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            org.mockito.Mockito.verify(source).await("semantic-other", 45_000L); //$NON-NLS-1$
        }
        finally
        {
            finish.countDown();
        }
    }

    /** A dedicated registry's job (search_in_code) keeps on a poll the location its starting call supplied. */
    @Test
    public void testADedicatedJobKeepsTheLocationItsStartingCallSupplied() throws Exception
    {
        try (BackgroundJobs search = new BackgroundJobs(20, 2))
        {
            GetJobStatusTool withSearch = new GetJobStatusTool(jobs, null, search);
            String supplied = java.nio.file.Path.of(System.getProperty("java.io.tmpdir"), "caller-search-root") //$NON-NLS-1$
                .toString();
            JobSnapshot started;
            try (var caller = com.ditrix.edt.mcp.server.utils.LocationScrubber.asCaller(java.util.List.of(supplied)))
            {
                started = search.start("search_in_code", NO_DEADLINE_MS, "Accepted", progress -> "searched " + supplied); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            }
            assertEquals(Status.DONE, search.await(started.getId(), END_WAIT_MS).getStatus());
            String result = withSearch.execute(Map.of("jobId", started.getId(), "waitSeconds", "0")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            assertContains(result, "searched " + supplied); //$NON-NLS-1$
        }
    }

    /** A job that has ended with {@code expected}: await returns when the job ends, however late its worker runs. */
    private JobSnapshot ended(Status expected, String initialProgress, BackgroundJobs.JobWork work)
    {
        JobSnapshot started = jobs.start("test_owner", NO_DEADLINE_MS, initialProgress, work); //$NON-NLS-1$
        JobSnapshot ended = jobs.await(started.getId(), END_WAIT_MS);
        assertEquals(expected, ended.getStatus());
        return ended;
    }

    private static void assertContains(String value, String... expected)
    {
        for (String part : expected)
        {
            assertTrue("Expected '" + part + "' in: " + value, value.contains(part)); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }
    @Test public void stoppedSemanticJobReportsCheckpoint()
    {
        var source = org.mockito.Mockito.mock(com.ditrix.edt.mcp.server.semantic.api.SemanticJobSource.class);
        var snapshot = new com.ditrix.edt.mcp.server.semantic.api.SemanticJobSource.Snapshot(
            "semantic-stopped", "semantic_index", com.ditrix.edt.mcp.server.semantic.api.SemanticJobSource.State.CANCELLED,
            1, 4, 3, java.util.List.of(), null, null, null);
        org.mockito.Mockito.when(source.await("semantic-stopped", 0)).thenReturn(snapshot);
        try (var registration = com.ditrix.edt.mcp.server.utils.SemanticJobs.register(source)) {
            String result = tool.execute(Map.of("jobId", "semantic-stopped", "waitSeconds", "0"));
            assertContains(result, "stopped after cancellation was requested", "last checkpoint");
            org.junit.Assert.assertFalse(result, result.contains("before its owning tool"));
        }
    }
    @Test public void semanticPollingDescribesTextlessProviderFailure()
    {
        var source = org.mockito.Mockito.mock(com.ditrix.edt.mcp.server.semantic.api.SemanticJobSource.class);
        org.mockito.Mockito.when(source.await("semantic-error", 0)).thenThrow(new IllegalStateException());
        try (var registration = com.ditrix.edt.mcp.server.utils.SemanticJobs.register(source)) {
            String result = tool.execute(Map.of("jobId", "semantic-error", "waitSeconds", "0"));
            assertTrue(com.ditrix.edt.mcp.server.protocol.ServerResponses.isErrorResponse(result));
            assertContains(result, "IllegalStateException");
        }
    }
}
