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

import com.ditrix.edt.mcp.server.tools.IMcpTool.ResponseType;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Contract and headless polling tests for {@link GetJobStatusTool}. */
public class GetJobStatusToolTest
{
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
        JobSnapshot started = jobs.start("test_owner", 5_000L, "Accepted | safely", progress -> { //$NON-NLS-1$ //$NON-NLS-2$
            progress.add("Finished work"); //$NON-NLS-1$
            return "terminal result"; //$NON-NLS-1$
        });
        jobs.await(started.getId(), 2_000L);

        String result = tool.execute(Map.of("jobId", started.getId(), "waitSeconds", "0")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertContains(result, "# Background job: done", "| owningTool | test_owner |", //$NON-NLS-1$ //$NON-NLS-2$
            "Accepted | safely", "Finished work", "## Result", "terminal result"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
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
                started = search.start("search_in_code", 5_000L, "Accepted", progress -> "searched " + supplied); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            }
            search.await(started.getId(), 2_000L);
            String result = withSearch.execute(Map.of("jobId", started.getId(), "waitSeconds", "0")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            assertContains(result, "searched " + supplied); //$NON-NLS-1$
        }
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
