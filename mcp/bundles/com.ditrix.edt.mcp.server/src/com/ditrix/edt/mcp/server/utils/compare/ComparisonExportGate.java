/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.compare;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

/**
 * Keeps an XML export and a comparison out of EDT at the same time.
 * <p>
 * An XML export locks every project EDT lists, the temporary projects of a comparison included. A comparison side
 * that asks for its import meanwhile is refused, EDT logs that and compares without the side's content.
 * <p>
 * Both sides pass one monitor. A comparison is covered by its {@link #enterLaunch} permit until EDT has taken the
 * batch, and by EDT's own answer after that, which also covers a comparison started from EDT's interface. What is
 * left uncovered is a comparison started from EDT's interface while an export is already running.
 */
public final class ComparisonExportGate
{
    /** EDT announces the end of a comparison to nobody here, so a waiting export asks again. */
    private static final long POLL_MILLIS = 500L;

    private static final ComparisonExportGate SHARED = new ComparisonExportGate(ComparisonExportGate::edtCompares,
        POLL_MILLIS);

    private final BooleanSupplier comparisonActive;
    private final long pollMillis;
    private int exports;
    private boolean launching;

    ComparisonExportGate(BooleanSupplier comparisonActive, long pollMillis)
    {
        this.comparisonActive = comparisonActive;
        this.pollMillis = pollMillis;
    }

    /** @return the one gate of this server */
    public static ComparisonExportGate shared()
    {
        return SHARED;
    }

    /**
     * Waits until EDT runs no comparison and none is being handed to it.
     *
     * @param onWait told once, before the first wait
     * @return held until the export has left EDT
     * @throws InterruptedException when the waiting job is cancelled or out of time
     */
    public Permit enterExport(Runnable onWait) throws InterruptedException
    {
        return enter(() -> !launching && !comparisonActive.getAsBoolean(), () -> exports++, () -> exports--, onWait);
    }

    /**
     * Waits until no export is inside EDT.
     *
     * @param onWait told once, before the first wait
     * @return held until EDT has taken the comparison, or the launch failed
     * @throws InterruptedException when the waiting job is cancelled or out of time
     */
    public Permit enterLaunch(Runnable onWait) throws InterruptedException
    {
        return enter(() -> !launching && exports == 0, () -> launching = true, () -> launching = false, onWait);
    }

    private synchronized Permit enter(BooleanSupplier free, Runnable take, Runnable giveBack, Runnable onWait)
        throws InterruptedException
    {
        if (!free.getAsBoolean())
        {
            onWait.run();
            do
            {
                wait(pollMillis);
            }
            while (!free.getAsBoolean());
        }
        take.run();
        AtomicBoolean held = new AtomicBoolean(true);
        return () -> {
            if (held.getAndSet(false))
            {
                leave(giveBack);
            }
        };
    }

    private synchronized void leave(Runnable giveBack)
    {
        giveBack.run();
        notifyAll();
    }

    /** A comparison service that is not there runs nothing. */
    private static boolean edtCompares()
    {
        return ComparisonEngine.get()
            .map(engine -> engine.inspection().hasActiveComparison().orElse(Boolean.FALSE)).orElse(Boolean.FALSE)
            .booleanValue();
    }

    /** One side's stay; closing it twice is harmless. */
    @FunctionalInterface
    public interface Permit
        extends AutoCloseable
    {
        @Override
        void close();
    }
}
