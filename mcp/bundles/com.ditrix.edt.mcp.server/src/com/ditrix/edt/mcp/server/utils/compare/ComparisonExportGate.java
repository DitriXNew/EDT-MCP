/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.compare;

import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.host.Runnables;

/**
 * Keeps an XML export and a comparison out of EDT at the same time.
 * <p>
 * An XML export locks every project EDT lists, the temporary projects of a comparison included. A comparison side
 * that asks for its import meanwhile is refused, EDT logs that and compares without the side's content.
 * <p>
 * Both sides pass one monitor. A comparison is covered by its {@link #enterLaunch} permit until EDT has taken the
 * batch, and by EDT's own answer after that, which also covers a comparison started from EDT's interface. While EDT
 * cannot be asked, a comparison known to exist is taken to go on, and nothing else holds an export back.
 * <p>
 * What is left uncovered is a comparison started from EDT's interface while an export is already running, or one this
 * gate has never seen because EDT could not be asked since.
 */
public final class ComparisonExportGate
{
    /** EDT announces the end of a comparison to nobody here, so a waiting export asks again. */
    private static final long POLL_MILLIS = 500L;

    private static final ComparisonExportGate SHARED = new ComparisonExportGate(ComparisonExportGate::askEdt,
        () -> ComparisonSessionRegistry.shared().mayRun(), POLL_MILLIS);

    private final Supplier<PlatformAnswer<Boolean>> comparisonActive;
    private final BooleanSupplier ownMayRun;
    private final long pollMillis;
    private int exports;
    private boolean launching;
    /**
     * Whether EDT, when it could last be asked, ran a comparison that was none of this server's: EDT runs one at a
     * time, so an own one that is registered and not seen to end is the active one, and its end is seen elsewhere.
     */
    private boolean foreignAtLastReading;
    private boolean readingFailed;

    /**
     * @param comparisonActive EDT's answer, unavailable when it cannot be asked
     * @param ownMayRun whether a comparison of this server is registered and not seen to have ended
     * @param pollMillis how often a waiting side looks again
     */
    ComparisonExportGate(Supplier<PlatformAnswer<Boolean>> comparisonActive, BooleanSupplier ownMayRun,
        long pollMillis)
    {
        this.comparisonActive = comparisonActive;
        this.ownMayRun = ownMayRun;
        this.pollMillis = pollMillis;
    }

    /** @return the one gate of this server */
    public static ComparisonExportGate shared()
    {
        return SHARED;
    }

    /**
     * Waits until EDT runs no comparison, as far as is known, and none is being handed to it.
     *
     * @param onWait told once, before the first wait
     * @return held until the export has left EDT
     * @throws InterruptedException when the waiting job is cancelled or out of time
     */
    public Permit enterExport(Runnable onWait) throws InterruptedException
    {
        return enter(() -> !launching && !comparing(), () -> exports++, () -> exports--, onWait);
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
        return Runnables.once(() -> leave(giveBack))::run;
    }

    private synchronized void leave(Runnable giveBack)
    {
        giveBack.run();
        notifyAll();
    }

    private boolean comparing()
    {
        PlatformAnswer<Boolean> answer = ask();
        if (answer.isUnavailable())
        {
            return foreignAtLastReading || ownMayRun.getAsBoolean();
        }
        boolean active = Boolean.TRUE.equals(answer.orElse(null));
        foreignAtLastReading = active && !ownMayRun.getAsBoolean();
        return active;
    }

    /** A question that threw was not answered; logged once per gap, because a waiting export repeats it. */
    private PlatformAnswer<Boolean> ask()
    {
        try
        {
            PlatformAnswer<Boolean> answer = comparisonActive.get();
            readingFailed = false;
            return answer;
        }
        catch (RuntimeException e)
        {
            if (!readingFailed)
            {
                Log.error("Could not ask EDT whether a comparison is running", e); //$NON-NLS-1$
            }
            readingFailed = true;
            return PlatformAnswer.unavailable();
        }
    }

    /** The attached facade, because {@link ComparisonEngine#get()} answers a gap in EDT's service with nothing. */
    private static PlatformAnswer<Boolean> askEdt()
    {
        return ComparisonEngine.attached().map(engine -> engine.inspection().hasActiveComparison())
            .orElseGet(PlatformAnswer::unavailable);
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
