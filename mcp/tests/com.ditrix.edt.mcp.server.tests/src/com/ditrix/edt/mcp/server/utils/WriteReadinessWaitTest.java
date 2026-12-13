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

import com.ditrix.edt.mcp.server.host.HostKind;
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
        }, 5_000L, 30L, () -> false));
        assertEquals(1, asked.get());
    }

    @Test
    public void aGateThatOpensAfterSomePollsProceeds()
    {
        AtomicInteger asked = new AtomicInteger();
        long start = System.nanoTime();
        assertEquals(WriteReadinessWait.Outcome.READY, WriteReadinessWait.await(
            () -> asked.incrementAndGet() <= 4 ? "restarting" : null, 10_000L, 30L, () -> false));
        assertTrue("polled until it opened", asked.get() > 4);
        assertTrue("did not run out the bound", (System.nanoTime() - start) / 1_000_000L < 5_000L);
    }

    @Test
    public void aGateThatStaysClosedTimesOutAfterTheBound()
    {
        long start = System.nanoTime();
        assertEquals(WriteReadinessWait.Outcome.TIMED_OUT,
            WriteReadinessWait.await(() -> "restarting", 200L, 30L, () -> false));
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
                WriteReadinessWait.await(() -> "restarting", 10_000L, 30L, () -> false));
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

    @Test
    public void theCancelPredicateAloneStopsTheWaitWithoutNeedingAnInterrupt()
    {
        java.util.concurrent.atomic.AtomicBoolean cancelled = new java.util.concurrent.atomic.AtomicBoolean();
        AtomicInteger asked = new AtomicInteger();
        long start = System.nanoTime();
        assertEquals(WriteReadinessWait.Outcome.CANCELLED, WriteReadinessWait.await(() -> {
            if (asked.incrementAndGet() == 3)
            {
                cancelled.set(true);
            }
            return "restarting";
        }, 10_000L, 30L, cancelled::get));
        assertTrue("stopped soon after the cancel", (System.nanoTime() - start) / 1_000_000L < 3_000L);
        assertFalse(Thread.currentThread().isInterrupted());
        String refusal = WriteReadinessWait.refusal("Project is building.", WriteReadinessWait.Outcome.CANCELLED, 10);
        assertTrue(refusal, refusal.contains("cancelled") && refusal.contains("Nothing ran."));
    }

    @Test
    public void waitSecondsIsRefusedWithoutAPositiveReadyWaitAndRangeChecked()
    {
        Map<String, String> params = new HashMap<>();
        params.put(WriteReadinessWait.KEY_WAIT_SECONDS, "5");
        assertTrue(WriteReadinessWait.waitSecondsInvalidMessage(params, 900).contains("applies only with"));
        params.put(WriteReadinessWait.KEY, "0");
        assertTrue(WriteReadinessWait.waitSecondsInvalidMessage(params, 900).contains("applies only with"));
        params.put(WriteReadinessWait.KEY, "10");
        assertNull(WriteReadinessWait.waitSecondsInvalidMessage(params, 900));
        for (String bad : new String[] {"-1", "46", "abc", "1.5"})
        {
            params.put(WriteReadinessWait.KEY_WAIT_SECONDS, bad);
            assertTrue(bad, WriteReadinessWait.waitSecondsInvalidMessage(params, 900).contains("0 to 45"));
        }
        params.remove(WriteReadinessWait.KEY_WAIT_SECONDS);
        assertNull(WriteReadinessWait.waitSecondsInvalidMessage(params, 900));
    }

    /** A positive wait runs as a job, off the HTTP call: the cap is no longer derived from the call budget. */
    @Test
    public void theReadyWaitCapIsTheJobCapAndTheJobBudgetCoversWaitAndPhases()
    {
        assertEquals(900, MetadataCascadeBudget.MAX_READY_WAIT_SECONDS);
        int t = MetadataCascadeBudget.DEFAULT_DELETE_TIMEOUT_SECONDS;
        for (HostKind host : HostKind.values())
        {
            assertTrue(host.toString(), MetadataCascadeBudget.jobBudgetMs(30, t)
                >= 30_000L + MetadataCascadeBudget.Path.DELETE_CONFIRM.totalMs(t * 1000L, host));
        }
        assertTrue(MetadataCascadeBudget.jobBudgetMs(0, t) <= McpServer.DEFERRED_RESPONSE_DEADLINE_MS);
    }
}
