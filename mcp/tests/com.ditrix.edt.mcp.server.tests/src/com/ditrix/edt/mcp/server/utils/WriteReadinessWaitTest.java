// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;

import com.ditrix.edt.mcp.server.HostKind;
import com.ditrix.edt.mcp.server.McpServer;
import com.google.gson.JsonParser;

/** #582: the bounded readiness wait of a writer, driven with a fake gate. */
public class WriteReadinessWaitTest
{
    private static Map<String, String> params(String value)
    {
        Map<String, String> params = new HashMap<>();
        if (value != null)
        {
            params.put(WriteReadinessWait.KEY, value);
        }
        return params;
    }

    @Test
    public void anOpenGateIsReadyWithoutWaiting()
    {
        AtomicInteger asked = new AtomicInteger();
        assertEquals(WriteReadinessWait.Outcome.READY, WriteReadinessWait.await(() -> {
            asked.incrementAndGet();
            return null;
        }, 5_000L, 30L));
        assertEquals(1, asked.get());
    }

    @Test
    public void aGateThatOpensAfterSomePollsProceeds()
    {
        AtomicInteger asked = new AtomicInteger();
        long start = System.nanoTime();
        assertEquals(WriteReadinessWait.Outcome.READY, WriteReadinessWait.await(
            () -> asked.incrementAndGet() <= 4 ? "restarting" : null, 10_000L, 30L));
        assertTrue("polled until it opened", asked.get() > 4);
        assertTrue("did not run out the bound", (System.nanoTime() - start) / 1_000_000L < 5_000L);
    }

    @Test
    public void aGateThatStaysClosedTimesOutAfterTheBound()
    {
        long start = System.nanoTime();
        assertEquals(WriteReadinessWait.Outcome.TIMED_OUT,
            WriteReadinessWait.await(() -> "restarting", 200L, 30L));
        long elapsedMs = (System.nanoTime() - start) / 1_000_000L;
        assertTrue("waited the bound: " + elapsedMs, elapsedMs >= 150L);
        assertTrue("and no longer: " + elapsedMs, elapsedMs < 3_000L);
        assertFalse(Thread.currentThread().isInterrupted());
    }

    @Test
    public void aCancelledCallStopsWaitingAndKeepsTheInterrupt()
    {
        Thread.currentThread().interrupt();
        try
        {
            assertEquals(WriteReadinessWait.Outcome.INTERRUPTED,
                WriteReadinessWait.await(() -> "restarting", 10_000L, 30L));
            assertTrue("the flag is kept for the caller", Thread.currentThread().isInterrupted());
        }
        finally
        {
            Thread.interrupted();
        }
    }

    @Test
    public void omittedAndValidValuesAreAccepted()
    {
        assertEquals(Integer.valueOf(0), WriteReadinessWait.requestedSeconds(params(null), 264));
        assertEquals(Integer.valueOf(0), WriteReadinessWait.requestedSeconds(params("0"), 264));
        assertEquals(Integer.valueOf(30), WriteReadinessWait.requestedSeconds(params("30"), 264));
        assertEquals(Integer.valueOf(264), WriteReadinessWait.requestedSeconds(params("264"), 264));
        assertNull(WriteReadinessWait.invalidMessage(params(null), 264));
        assertNull(WriteReadinessWait.invalidMessage(params("5"), 264));
    }

    @Test
    public void invalidValuesAreRefusedNotClamped()
    {
        for (String bad : new String[] {"-1", "265", "abc", "1.5", "", "600"})
        {
            assertNull(bad, WriteReadinessWait.requestedSeconds(params(bad), 264));
            String message = WriteReadinessWait.invalidMessage(params(bad), 264);
            assertTrue(bad, message.contains(WriteReadinessWait.KEY) && message.contains("0 to 264"));
        }
    }

    @Test
    public void theRefusalKeepsTheGateTextAndNamesTheWait()
    {
        String timedOut = WriteReadinessWait.refusal("Project is building.", WriteReadinessWait.Outcome.TIMED_OUT, 7);
        String error = JsonParser.parseString(timedOut).getAsJsonObject().get("error").getAsString();
        assertTrue(error, error.startsWith("Project is building."));
        assertTrue(error, error.contains("Waited 7 s") && error.contains("still not ready"));
        assertTrue(error, error.contains("Nothing ran."));
        String interrupted = WriteReadinessWait.refusal(timedOut, WriteReadinessWait.Outcome.INTERRUPTED, 7);
        assertTrue(interrupted, interrupted.contains("interrupted"));
    }

    /** The wait, the shortened delete bound and every other phase fit the HTTP deadline on both hosts. */
    @Test
    public void theWaitAndTheShortenedDeleteBoundStayWithinTheHttpDeadline()
    {
        int max = MetadataCascadeBudget.MAX_READY_WAIT_SECONDS;
        assertTrue(max > 0);
        assertEquals(60, MetadataCascadeBudget.operationSecondsAfterReadyWait(
            MetadataCascadeBudget.MAX_DELETE_TIMEOUT_SECONDS, max));
        assertEquals("no wait, no change", MetadataCascadeBudget.MAX_DELETE_TIMEOUT_SECONDS,
            MetadataCascadeBudget.operationSecondsAfterReadyWait(MetadataCascadeBudget.MAX_DELETE_TIMEOUT_SECONDS, 0));
        assertEquals("a short bound is not lengthened", 60, MetadataCascadeBudget.operationSecondsAfterReadyWait(60, 5));
        for (HostKind host : HostKind.values())
        {
            for (MetadataCascadeBudget.Path path : new MetadataCascadeBudget.Path[] {
                MetadataCascadeBudget.Path.DELETE_PREVIEW, MetadataCascadeBudget.Path.DELETE_CONFIRM})
            {
                for (int wait : new int[] {0, 1, max / 2, max})
                {
                    int bound = MetadataCascadeBudget.operationSecondsAfterReadyWait(
                        MetadataCascadeBudget.MAX_DELETE_TIMEOUT_SECONDS, wait);
                    assertTrue(path + " " + host + " wait=" + wait,
                        path.totalMs(bound * 1000L, host) + wait * 1000L <= McpServer.DEFERRED_RESPONSE_DEADLINE_MS);
                }
            }
        }
    }
}
