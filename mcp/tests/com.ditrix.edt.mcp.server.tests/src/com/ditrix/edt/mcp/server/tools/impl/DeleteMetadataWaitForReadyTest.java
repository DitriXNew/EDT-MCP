// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;

import com.ditrix.edt.mcp.server.utils.MetadataCascadeBudget;
import com.ditrix.edt.mcp.server.utils.MetadataDeleteBatch;
import com.ditrix.edt.mcp.server.utils.WriteReadinessWait;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * #582 waitForReadySeconds on delete_metadata: a fake lifecycle that becomes ready after N reads proceeds, one that
 * never does is refused with the ordinary refusal naming the wait, 0/omitted is the old immediate refusal.
 */
public class DeleteMetadataWaitForReadyTest
{
    private static final String REFUSAL = "EDT is restarting project 'TestConfiguration'. Nothing ran. " //$NON-NLS-1$
        + "delete_metadata was refused before any change. Please wait and retry."; //$NON-NLS-1$

    private final AtomicInteger settles = new AtomicInteger();
    private final AtomicInteger gateCalls = new AtomicInteger();
    private final AtomicInteger uiWork = new AtomicInteger();
    private final java.util.concurrent.atomic.AtomicLong boundSeen = new java.util.concurrent.atomic.AtomicLong(-1L);
    private final AtomicInteger outsideWaitReads = new AtomicInteger();
    private volatile boolean stackAware;
    private volatile String outsideRefusal = REFUSAL;
    private volatile boolean outsideOpen;
    private volatile boolean closedThroughoutWait;

    private static boolean inWait()
    {
        for (StackTraceElement frame : Thread.currentThread().getStackTrace())
        {
            if (frame.getClassName().endsWith("WriteReadinessWait")) //$NON-NLS-1$
            {
                return true;
            }
        }
        return false;
    }

    /** A delete whose lifecycle refuses the first {@code closedReads} reads, then opens ({@code -1}: never). */
    private DeleteMetadataTool delete(int closedReads, boolean onUiThread)
    {
        return new DeleteMetadataTool((tool, preview) -> {
            throw new AssertionError("consent requested"); //$NON-NLS-1$
        }, (projectName, timeoutMs) -> {
            settles.incrementAndGet();
            return "settled-refusal"; //$NON-NLS-1$
        })
        {
            @Override
            protected String lifecycleRefusalOrNull(String projectName)
            {
                int read = gateCalls.incrementAndGet();
                if (stackAware)
                {
                    if (inWait())
                    {
                        return read == 1 || closedThroughoutWait ? REFUSAL : null; // closed once, then open for the whole quiet period
                    }
                    outsideWaitReads.incrementAndGet();
                    return outsideOpen ? null : outsideRefusal;
                }
                return closedReads < 0 || read <= closedReads ? REFUSAL : null;
            }

            @Override
            protected String buildingRefusalOrNull(String projectName)
            {
                return null; // no workspace in a unit test; the build gate is the lifecycle's sibling
            }

            @Override
            protected String beforeUiThreadOrError(Map<String, String> params)
            {
                boundSeen.set(DeleteMetadataTool.resolveDeleteTimeoutMs(params));
                return super.beforeUiThreadOrError(params);
            }

            @Override
            protected long waitForReadyQuietMs()
            {
                return 30L;
            }

            @Override
            protected boolean onUiThreadForWait()
            {
                return onUiThread;
            }

            @Override
            protected String executeOnUiThread(Map<String, String> params)
            {
                uiWork.incrementAndGet();
                throw new AssertionError("UI work started"); //$NON-NLS-1$
            }
        };
    }

    private static Map<String, String> params(String wait)
    {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("projectName", "TestConfiguration"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("fqn", "CommonModule.Calc"); //$NON-NLS-1$ //$NON-NLS-2$
        if (wait != null)
        {
            params.put(WriteReadinessWait.KEY, wait);
        }
        return params;
    }

    private static String error(String result)
    {
        JsonObject json = JsonParser.parseString(result).getAsJsonObject();
        assertFalse(result, json.get("success").getAsBoolean()); //$NON-NLS-1$
        assertFalse("a refusal before any change is no mutation", json.has("mutationCommitted")); //$NON-NLS-1$ //$NON-NLS-2$
        return json.get("error").getAsString(); //$NON-NLS-1$
    }

    @Test
    public void theToolKeyIsTheSharedKey()
    {
        assertEquals(WriteReadinessWait.KEY, DeleteMetadataTool.KEY_WAIT_FOR_READY);
    }

    @Test
    public void omittedAndZeroRefuseAtOnceWithTheUnchangedRefusal()
    {
        assertEquals(REFUSAL, error(delete(-1, false).execute(params(null))));
        assertEquals(1, gateCalls.get());
        gateCalls.set(0);
        assertEquals(REFUSAL, error(delete(-1, false).execute(params("0")))); //$NON-NLS-1$
        assertEquals("0 is no wait: one read, as omitted", 1, gateCalls.get()); //$NON-NLS-1$
    }

    @Test
    public void aProjectThatBecomesReadyWithinTheWaitProceedsToTheOrdinaryFlow()
    {
        String result = delete(4, false).execute(params("5")); //$NON-NLS-1$
        assertTrue("polled until ready", gateCalls.get() > 4); //$NON-NLS-1$
        assertEquals("the settle ran: the call went on", 1, settles.get()); //$NON-NLS-1$
        assertEquals("settled-refusal", error(result)); //$NON-NLS-1$
        assertEquals(0, uiWork.get());
    }

    @Test
    public void aProjectThatNeverBecomesReadyIsRefusedAfterTheWaitNamingIt()
    {
        long start = System.nanoTime();
        String message = error(delete(-1, false).execute(params("1"))); //$NON-NLS-1$
        long elapsedMs = (System.nanoTime() - start) / 1_000_000L;
        assertTrue(message, message.startsWith(REFUSAL));
        assertTrue(message, message.contains("Waited 1 s") && message.contains("waitForReadySeconds")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("waited about the bound: " + elapsedMs, elapsedMs >= 900L && elapsedMs < 5_000L); //$NON-NLS-1$
        assertEquals("nothing ran", 0, settles.get() + uiWork.get()); //$NON-NLS-1$
    }

    @Test
    public void aCancelledWaitIsRefusedWithNothingRun()
    {
        Thread.currentThread().interrupt();
        try
        {
            String message = error(delete(-1, false).execute(params("30"))); //$NON-NLS-1$
            assertTrue(message, message.contains("interrupted") && message.contains("Nothing ran.")); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals(0, settles.get() + uiWork.get());
            assertTrue("the cancellation flag survives the refused wait", Thread.currentThread().isInterrupted()); //$NON-NLS-1$
        }
        finally
        {
            Thread.interrupted();
        }
    }

    @Test
    public void theUiThreadNeverWaits()
    {
        long start = System.nanoTime();
        assertEquals(REFUSAL, error(delete(-1, true).execute(params("30")))); //$NON-NLS-1$
        assertEquals(1, gateCalls.get());
        assertTrue((System.nanoTime() - start) / 1_000_000L < 2_000L);
    }

    @Test
    public void invalidValuesAreRefusedBeforeTheGateIsRead()
    {
        for (String bad : new String[] {"-1", "abc", "1.5", String.valueOf(MetadataCascadeBudget.MAX_READY_WAIT_SECONDS + 1)}) //$NON-NLS-1$ //$NON-NLS-2$
        {
            String message = error(delete(-1, false).execute(params(bad)));
            assertTrue(bad + ": " + message, message.startsWith(WriteReadinessWait.KEY + " must be an integer from 0 to ")); //$NON-NLS-1$ //$NON-NLS-2$
        }
        assertEquals(0, gateCalls.get());
    }

    @Test
    public void theBatchAcceptsAValidWaitAndRefusesAnInvalidOneWithTheTypedPreflight()
    {
        Map<String, String> batch = new LinkedHashMap<>();
        batch.put("projectName", "TestConfiguration"); //$NON-NLS-1$ //$NON-NLS-2$
        batch.put("operations", "[{\"action\":\"delete\",\"fqn\":\"Catalog.C.Form.F.Command.A\"}]"); //$NON-NLS-1$ //$NON-NLS-2$
        batch.put(WriteReadinessWait.KEY, "5"); //$NON-NLS-1$
        assertTrue(MetadataDeleteBatch.parse(batch).errors.toString(), MetadataDeleteBatch.parse(batch).errors.isEmpty());
        assertEquals(5, DeleteMetadataTool.readyWaitSeconds(batch));
        batch.put(WriteReadinessWait.KEY, "-3"); //$NON-NLS-1$
        MetadataDeleteBatch parsed = MetadataDeleteBatch.parse(batch);
        assertEquals(1, parsed.errors.size());
        assertEquals("invalidNow", parsed.errors.get(0).get("reason")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(parsed.errors.get(0).get("error").toString().contains(WriteReadinessWait.KEY)); //$NON-NLS-1$
    }

    @Test
    public void theWaitIsTakenFromTheDeleteBoundOnlyWhenAsked()
    {
        long plain = DeleteMetadataTool.resolveDeleteTimeoutMs(params(null));
        assertEquals("byte-identical without a wait", plain, DeleteMetadataTool.resolveDeleteTimeoutMs(params("0"))); //$NON-NLS-1$ //$NON-NLS-2$
        long shortened = DeleteMetadataTool.resolveDeleteTimeoutMs(params("100")); //$NON-NLS-1$
        assertEquals((MetadataCascadeBudget.MAX_DELETE_TIMEOUT_SECONDS - 100) * 1000L,
            Math.min(plain, shortened));
        assertTrue(shortened <= plain);
        assertNull(WriteReadinessWait.invalidMessage(params("100"), MetadataCascadeBudget.MAX_READY_WAIT_SECONDS)); //$NON-NLS-1$
    }

    @Test
    public void aWaitThatWasNotNeededDoesNotLowerTheDeleteBound()
    {
        long plain = DeleteMetadataTool.resolveDeleteTimeoutMs(params(null));
        String requested = String.valueOf(MetadataCascadeBudget.MAX_READY_WAIT_SECONDS);
        error(delete(0, false).execute(params(requested)));
        assertTrue("bound seen " + boundSeen.get() + " vs " + plain,
            boundSeen.get() >= plain - 1000L && boundSeen.get() <= plain);
    }

    @Test
    public void theBoundIsLoweredByTheTimeActuallyWaited()
    {
        long plain = DeleteMetadataTool.resolveDeleteTimeoutMs(params(null));
        error(delete(4, false).execute(params(String.valueOf(MetadataCascadeBudget.MAX_READY_WAIT_SECONDS))));
        assertTrue("bound seen " + boundSeen.get() + " vs " + plain,
            boundSeen.get() >= plain - 2000L && boundSeen.get() <= plain);
    }

    @Test
    public void theOrdinaryGatesStillRunAfterASuccessfulWait()
    {
        stackAware = true;
        String message = error(delete(0, false).execute(params("5"))); //$NON-NLS-1$
        assertEquals("the plain refusal of the gate that closed again", REFUSAL, message); //$NON-NLS-1$
        assertTrue("the gate was read after the wait", outsideWaitReads.get() >= 1); //$NON-NLS-1$
        assertEquals("no preflight", 0, settles.get()); //$NON-NLS-1$
        assertEquals("no UI work", 0, uiWork.get()); //$NON-NLS-1$
    }

    @Test
    public void aGateThatOpensAtTheLastMomentLetsTheCallGoOn()
    {
        stackAware = true;
        closedThroughoutWait = true;
        outsideOpen = true; // the one more read after the timeout (and the ordinary gates) find it open
        String message = error(delete(0, false).execute(params("1"))); //$NON-NLS-1$
        assertEquals("the call went on to the preflight", "settled-refusal", message); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(1, settles.get());
    }

    @Test
    public void aTimedOutWaitRefusesWithTheTextOfTheLastRead()
    {
        stackAware = true;
        closedThroughoutWait = true;
        outsideRefusal = "EDT is rebuilding project 'TestConfiguration'. Nothing ran."; //$NON-NLS-1$
        String message = error(delete(0, false).execute(params("1"))); //$NON-NLS-1$
        assertTrue(message, message.startsWith(outsideRefusal));
        assertTrue(message, message.contains("Waited 1 s")); //$NON-NLS-1$
        assertEquals(0, settles.get() + uiWork.get());
    }
}
