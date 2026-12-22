/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.compare;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.After;
import org.junit.Test;

import com.ditrix.edt.mcp.server.utils.compare.ComparisonExportGate.Permit;

/** Tests {@link ComparisonExportGate} in both orders. */
public class ComparisonExportGateTest
{
    private final AtomicBoolean edtCompares = new AtomicBoolean();
    private final ComparisonExportGate gate = new ComparisonExportGate(edtCompares::get, 5L);
    private final ExecutorService other = Executors.newSingleThreadExecutor();
    private final CountDownLatch waiting = new CountDownLatch(1);

    @After
    public void tearDown()
    {
        other.shutdownNow();
    }

    @Test
    public void testALaunchWaitsForTheExportInsideEdt() throws Exception
    {
        Permit export = gate.enterExport(this::mustNotWait);
        AtomicBoolean exportLeft = new AtomicBoolean();
        Future<Boolean> launch = other.submit(() -> {
            gate.enterLaunch(waiting::countDown);
            return Boolean.valueOf(exportLeft.get());
        });
        assertTrue(waiting.await(5, TimeUnit.SECONDS));

        exportLeft.set(true);
        export.close();

        assertTrue(launch.get(5, TimeUnit.SECONDS).booleanValue());
    }

    /** The launch hands over to EDT's own answer, so there is no moment at which an export can slip in. */
    @Test
    public void testAnExportWaitsForTheLaunchAndThenForEdt() throws Exception
    {
        Permit launch = gate.enterLaunch(this::mustNotWait);
        AtomicBoolean comparisonEnded = new AtomicBoolean();
        AtomicInteger told = new AtomicInteger();
        Future<Boolean> export = other.submit(() -> {
            gate.enterExport(() -> {
                told.incrementAndGet();
                waiting.countDown();
            });
            return Boolean.valueOf(comparisonEnded.get());
        });
        assertTrue(waiting.await(5, TimeUnit.SECONDS));

        edtCompares.set(true);
        launch.close();
        assertFalse(export.isDone());
        comparisonEnded.set(true);
        edtCompares.set(false);

        assertTrue(export.get(5, TimeUnit.SECONDS).booleanValue());
        assertEquals("the reason is reported once", 1, told.get()); //$NON-NLS-1$
    }

    /** A comparison nobody handed over through this server is seen through EDT's answer alone. */
    @Test
    public void testAnExportWaitsForAComparisonStartedInTheIde() throws Exception
    {
        edtCompares.set(true);
        Future<Permit> export = other.submit(() -> gate.enterExport(waiting::countDown));
        assertTrue(waiting.await(5, TimeUnit.SECONDS));
        assertFalse(export.isDone());

        edtCompares.set(false);

        export.get(5, TimeUnit.SECONDS).close();
    }

    @Test
    public void testExportsDoNotWaitForEachOtherAndALaunchWaitsForAllOfThem() throws Exception
    {
        Permit first = gate.enterExport(this::mustNotWait);
        Permit second = gate.enterExport(this::mustNotWait);
        Future<Permit> launch = other.submit(() -> gate.enterLaunch(waiting::countDown));
        assertTrue(waiting.await(5, TimeUnit.SECONDS));

        first.close();
        first.close();
        // Taken and given back under the monitor the launch waits on, after both closes of the first export.
        gate.enterExport(this::mustNotWait).close();
        assertFalse("closing one permit twice must not count for the other export", launch.isDone()); //$NON-NLS-1$
        second.close();

        launch.get(5, TimeUnit.SECONDS).close();
    }

    @Test
    public void testAnInterruptedWaitTakesNothing() throws Exception
    {
        Permit export = gate.enterExport(this::mustNotWait);
        Future<Permit> launch = other.submit(() -> {
            Thread.currentThread().interrupt();
            return gate.enterLaunch(() -> { });
        });
        try
        {
            launch.get(5, TimeUnit.SECONDS);
            fail("the interrupted launch must not enter"); //$NON-NLS-1$
        }
        catch (ExecutionException e)
        {
            assertTrue(String.valueOf(e.getCause()), e.getCause() instanceof InterruptedException);
        }

        export.close();

        gate.enterLaunch(this::mustNotWait).close();
        gate.enterExport(this::mustNotWait).close();
    }

    private void mustNotWait()
    {
        fail("nothing is in the way"); //$NON-NLS-1$
    }
}
