/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com.ditrix.edt.mcp.server.utils.ModuleMarkers.Observation;

/**
 * What the baseline of a module write gets of its window, on a clock the test moves: the settle and the marker
 * read that follows it share ONE window, so a settle that finished early leaves the rest to the read instead of
 * holding it to a fixed floor.
 * <p>
 * The read is the part that can still lose a race with a busy workbench, and losing it costs the caller the
 * WHOLE {@code rejectOnNewMarkers} check: without the markers before the write the new ones are not known
 * either, so the write is kept and the answer says {@code baselineUnknown}. That is how a live run on a loaded
 * CI runner, where a platform job held the model for just over two seconds, left a write that added a syntax
 * error in place.
 */
public class ModuleMarkersClockTest
{
    private static final String PROJECT = "TestConfiguration"; //$NON-NLS-1$
    private static final String MODULE = "CommonModules/OK/Module.bsl"; //$NON-NLS-1$

    /** The whole baseline window: the settle and the read together. */
    private static final long WINDOW_MS = WrittenObjectMarkers.VALIDATION_BUDGET_MS / 2;

    private final AtomicLong millis = new AtomicLong(1_000_000L);
    private LongSupplier previous;

    @Before
    public void setUp()
    {
        previous = WrittenObjectMarkers.useClock(millis::get);
    }

    @After
    public void tearDown()
    {
        WrittenObjectMarkers.useClock(previous);
    }

    private static void takeBaseline(ModuleMarkersTestEnvironment env)
    {
        try (Observation observation = Observation.open(env))
        {
            observation.takeBaseline(PROJECT, MODULE, true, () -> env.revision);
            observation.confirmBaseline();
            assertNotNull("the scripted platform answers the baseline read", observation.baseline()); //$NON-NLS-1$
        }
    }

    @Test
    public void testASettleThatWaitedForNothingLeavesTheWholeWindowToTheBaselineRead()
    {
        // Nothing to settle: the project is validated at the first probe, so the read gets the window whole.
        ModuleMarkersTestEnvironment env = new ModuleMarkersTestEnvironment();
        takeBaseline(env);
        assertEquals("one bounded baseline read", 1, env.readTimeouts.size()); //$NON-NLS-1$
        assertEquals("the read gets what the settle did not spend, not a fixed floor", //$NON-NLS-1$
            Long.valueOf(WINDOW_MS), env.readTimeouts.get(0));
    }

    @Test
    public void testASettleThatSpentTheWindowStillLeavesTheBaselineReadItsFloor()
    {
        // The derived data of an earlier save takes the whole window and more: the read still gets MIN_READ_MS,
        // so a spent window reads the snapshot instead of giving the baseline up.
        ModuleMarkersTestEnvironment env = new ModuleMarkersTestEnvironment();
        env.buildQueued = true;
        env.during("derivedData", 1, () -> millis.addAndGet(2 * WINDOW_MS)); //$NON-NLS-1$
        takeBaseline(env);
        assertEquals(1, env.derivedDataWaits);
        assertEquals("one bounded baseline read", 1, env.readTimeouts.size()); //$NON-NLS-1$
        assertEquals("a spent window still reads the snapshot", //$NON-NLS-1$
            Long.valueOf(WrittenObjectMarkers.MIN_READ_MS), env.readTimeouts.get(0));
    }
}
