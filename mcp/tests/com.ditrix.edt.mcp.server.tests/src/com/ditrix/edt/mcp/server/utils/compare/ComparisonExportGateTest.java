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
import java.util.concurrent.Semaphore;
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
    private final AtomicBoolean serviceIsUp = new AtomicBoolean(true);
    private final AtomicBoolean serviceThrows = new AtomicBoolean();
    private final AtomicBoolean ownMayRun = new AtomicBoolean();
    /** One permit for each time EDT was asked and could not answer. */
    private final Semaphore readingsInTheGap = new Semaphore(0);
    private final ComparisonExportGate gate = new ComparisonExportGate(this::askEdt, ownMayRun::get, 5L);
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

    /** A gap in EDT's service says nothing about the comparison EDT reported before it. */
    @Test
    public void testAnExportStaysOutWhileTheServiceIsAwayDuringAComparison() throws Exception
    {
        edtCompares.set(true);
        Future<Permit> export = other.submit(() -> gate.enterExport(waiting::countDown));
        assertTrue(waiting.await(5, TimeUnit.SECONDS));

        serviceIsUp.set(false);
        assertTrue(readingsInTheGap.tryAcquire(2, 5, TimeUnit.SECONDS));
        assertFalse("the comparison is not known to be over", export.isDone()); //$NON-NLS-1$

        edtCompares.set(false);
        serviceIsUp.set(true);

        export.get(5, TimeUnit.SECONDS).close();
    }

    /** The service fails right after the hand-over, before any export has asked: the registered comparison counts. */
    @Test
    public void testAnExportWaitsInAGapForAComparisonOfThisServerUntilItIsSeenToEnd() throws Exception
    {
        gate.enterLaunch(this::mustNotWait).close();
        ownMayRun.set(true);
        serviceThrows.set(true);
        Future<Permit> export = other.submit(() -> gate.enterExport(waiting::countDown));
        assertTrue(waiting.await(5, TimeUnit.SECONDS));
        assertTrue(readingsInTheGap.tryAcquire(2, 5, TimeUnit.SECONDS));
        assertFalse(export.isDone());

        ownMayRun.set(false);

        export.get(5, TimeUnit.SECONDS).close();
    }

    /** EDT reported this server's comparison as active; its end is seen in the gap, before EDT answers again. */
    @Test
    public void testAnExportEntersInAGapOnceTheReportedComparisonOfThisServerIsSeenToEnd() throws Exception
    {
        ownMayRun.set(true);
        edtCompares.set(true);
        Future<Permit> export = other.submit(() -> gate.enterExport(waiting::countDown));
        assertTrue(waiting.await(5, TimeUnit.SECONDS));
        serviceIsUp.set(false);
        assertTrue(readingsInTheGap.tryAcquire(2, 5, TimeUnit.SECONDS));
        assertFalse(export.isDone());

        ownMayRun.set(false);

        export.get(5, TimeUnit.SECONDS).close();
    }

    @Test
    public void testAnExportEntersAtOnceWhereTheServiceNeverWasAndNothingIsKnown() throws Exception
    {
        serviceIsUp.set(false);

        gate.enterExport(this::mustNotWait).close();
    }

    /** A comparison EDT has reported as over is no reason to wait in a later gap. */
    @Test
    public void testAnExportEntersInAGapAfterEdtReportedIdle() throws Exception
    {
        edtCompares.set(true);
        Future<Permit> export = other.submit(() -> gate.enterExport(waiting::countDown));
        assertTrue(waiting.await(5, TimeUnit.SECONDS));
        edtCompares.set(false);
        export.get(5, TimeUnit.SECONDS).close();

        serviceIsUp.set(false);

        gate.enterExport(this::mustNotWait).close();
    }

    @Test
    public void testAnExportWaitingInAGapCanBeCancelled() throws Exception
    {
        ownMayRun.set(true);
        serviceIsUp.set(false);
        CountDownLatch interrupted = new CountDownLatch(1);
        Future<?> export = other.submit(() -> {
            try
            {
                gate.enterExport(waiting::countDown);
            }
            catch (InterruptedException e)
            {
                interrupted.countDown();
            }
        });
        assertTrue(waiting.await(5, TimeUnit.SECONDS));

        export.cancel(true);

        assertTrue(interrupted.await(5, TimeUnit.SECONDS));
        gate.enterLaunch(this::mustNotWait).close();
    }

    private PlatformAnswer<Boolean> askEdt()
    {
        if (serviceThrows.get())
        {
            readingsInTheGap.release();
            throw new IllegalStateException("the service is being replaced"); //$NON-NLS-1$
        }
        if (!serviceIsUp.get())
        {
            readingsInTheGap.release();
            return PlatformAnswer.unavailable();
        }
        return PlatformAnswer.of(Boolean.valueOf(edtCompares.get()));
    }

    private void mustNotWait()
    {
        fail("nothing is in the way"); //$NON-NLS-1$
    }
}
