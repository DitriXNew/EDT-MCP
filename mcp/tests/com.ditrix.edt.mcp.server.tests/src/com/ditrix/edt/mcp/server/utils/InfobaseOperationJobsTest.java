// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.After;
import org.junit.Test;

import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.MutationMarkers;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** The job mode shared by infobase_extensions and standalone_server (#1080). */
public class InfobaseOperationJobsTest
{
    private static final String TOOL = "standalone_server"; //$NON-NLS-1$

    private final BackgroundJobs jobs = new BackgroundJobs(10, 2);

    @After
    public void tearDown()
    {
        jobs.close();
    }

    private static InfobaseOperationJobs.Call call(boolean changes)
    {
        return new InfobaseOperationJobs.Call(TOOL, "stop of the server", changes, "Cancel scope.", //$NON-NLS-1$ //$NON-NLS-2$
            Map.of("action", "stop")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private BackgroundJobAdmission admission()
    {
        return new BackgroundJobAdmission(jobs, TOOL, "Accepted."); //$NON-NLS-1$
    }

    private static JsonObject json(String answer)
    {
        return JsonParser.parseString(answer).getAsJsonObject();
    }

    @Test
    public void aFinishedJobAnswersTheToolsJsonByteForByte()
    {
        String success = "{\"success\":true,\"b\":1,\"a\":2}"; //$NON-NLS-1$
        assertEquals(success, InfobaseOperationJobs.run(admission(), "app", call(true), 45, progress -> success)); //$NON-NLS-1$
        String error = ToolResult.errorAfterMutation("stopped, not started").toJson(); //$NON-NLS-1$
        assertEquals(error, InfobaseOperationJobs.run(admission(), "app", call(true), 45, progress -> error)); //$NON-NLS-1$
    }

    @Test
    public void anotherAdmissionSeesTheApplicationHeldAndAnotherApplicationIsFree() throws Exception
    {
        CountDownLatch release = new CountDownLatch(1);
        try
        {
            String jobId = json(InfobaseOperationJobs.run(admission(), "app", call(true), 0, progress -> { //$NON-NLS-1$
                await(release);
                return ToolResult.success().toJson();
            })).get("jobId").getAsString(); //$NON-NLS-1$

            String busy = InfobaseOperationJobs.busyRefusal(admission(), "app", call(true)); //$NON-NLS-1$
            assertEquals(jobId, json(busy).get("jobId").getAsString()); //$NON-NLS-1$
            assertTrue(busy, ToolResult.isErrorPayload(busy));
            assertNull(InfobaseOperationJobs.busyRefusal(admission(), "other", call(true))); //$NON-NLS-1$
            String second = InfobaseOperationJobs.run(admission(), "app", call(true), 45, progress -> { //$NON-NLS-1$
                throw new AssertionError("a second operation must not run"); //$NON-NLS-1$
            });
            assertEquals(busy, second);

            release.countDown();
            assertEquals(BackgroundJobs.Status.DONE, jobs.await(jobId, 30_000L).getStatus());
            assertNull(InfobaseOperationJobs.busyRefusal(admission(), "app", call(true))); //$NON-NLS-1$
        }
        finally
        {
            release.countDown();
        }
    }

    @Test
    public void aLostJobOfAWriteHasAnUnknownOutcomeAndOfAReadHasNone()
    {
        assertTrue(json(InfobaseOperationJobs.render(call(true), null)).get("mutationOutcomeUnknown").getAsBoolean()); //$NON-NLS-1$
        assertFalse(json(InfobaseOperationJobs.render(call(false), null)).has("mutationOutcomeUnknown")); //$NON-NLS-1$
    }

    @Test
    public void aStoppedRegistryRunsNothing()
    {
        BackgroundJobAdmission admission = admission();
        jobs.close();
        String answer = InfobaseOperationJobs.run(admission, "app", call(true), 45, progress -> { //$NON-NLS-1$
            throw new AssertionError("must not run"); //$NON-NLS-1$
        });
        assertTrue(answer, json(answer).get("error").getAsString().endsWith(McpConstants.NOTHING_RAN_RETRY_IS_SAFE)); //$NON-NLS-1$
    }

    @Test
    public void theMarkerOfAnErrorIsItsStrongestEvidence()
    {
        assertEquals("mutationCommitted", MutationMarkers.markerOf(ToolResult.errorAfterMutation("x").toJson())); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("mutationOutcomeUnknown", //$NON-NLS-1$
            MutationMarkers.markerOf(ToolResult.errorWithUnknownMutationOutcome("x").toJson())); //$NON-NLS-1$
        assertNull(MutationMarkers.markerOf(ToolResult.error("x").toJson())); //$NON-NLS-1$
        assertNull(MutationMarkers.markerOf(ToolResult.success().put("mutationCommitted", true).toJson())); //$NON-NLS-1$
        assertNull(MutationMarkers.markerOf(null));
    }

    private static void await(CountDownLatch latch)
    {
        try
        {
            assertTrue(latch.await(30, TimeUnit.SECONDS));
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
        }
    }
}
