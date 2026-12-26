/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.Test;

/** The time budget of a reference search and the deadline it hands to a module parse. */
public class ReferenceSearchBoundTest
{
    private static final long MS = TimeUnit.MILLISECONDS.toNanos(1);

    /** A delay between two clock reads must not move the parse deadline past the search's own. */
    @Test
    public void theDeadlineEndsWithTheBudgetHoweverLateTheClockIsRead()
    {
        AtomicLong now = new AtomicLong();
        // Every read of the clock takes 10 ms.
        ReferenceSearchBound bound = ReferenceSearchBound.of(5, 100, () -> now.getAndAdd(10 * MS));
        now.set(40 * MS);

        BoundedJob.Deadline deadline = bound.deadline();

        now.set(99 * MS);
        assertEquals(1, deadline.remainingMs());
        now.set(99 * MS);
        assertTrue(bound.timeLeft());
        now.set(100 * MS);
        assertEquals(0, deadline.remainingMs());
        now.set(100 * MS);
        assertFalse(bound.timeLeft());
    }

    /** One module's parse closes its own deadline: the search still has its time for the next module. */
    @Test
    public void closingOneDeadlineLeavesTheSearchAndTheNextDeadlineOpen()
    {
        ReferenceSearchBound bound = ReferenceSearchBound.of(5, 100, () -> 0L);
        BoundedJob.Deadline first = bound.deadline();

        first.close();

        assertFalse(first.admit());
        assertTrue(bound.timeLeft());
        assertTrue(bound.deadline().admit());
    }
}
