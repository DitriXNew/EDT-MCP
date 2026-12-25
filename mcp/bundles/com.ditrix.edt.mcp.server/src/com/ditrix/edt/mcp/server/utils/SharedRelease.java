/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import com.ditrix.edt.mcp.server.host.Runnables;

/**
 * Releases a resource shared by a caller and the bounded workers it starts only when the LAST holder lets go.
 * A caller whose bounded wait expired must not close what a still-running worker uses: each worker takes a hold
 * before it is scheduled and lets go on a conclusive outcome at once, else on its Job's terminal notification.
 * Each hold lets go once, however many times its runnable runs.
 */
public final class SharedRelease
{
    private final Runnable release;
    private int holders;
    private boolean released;

    /**
     * @param release run once, after every hold has let go; the creator holds the first hold
     */
    public SharedRelease(Runnable release)
    {
        this.release = release;
        holders = 1;
    }

    /**
     * Takes one more hold. A hold taken after the release is already let go: the resource is gone.
     *
     * @return what lets this hold go; idempotent
     */
    public synchronized Runnable hold()
    {
        if (released)
        {
            return () -> { };
        }
        holders++;
        return Runnables.once(this::letGo);
    }

    /** Lets the creator's own hold go; idempotent through {@link #creatorHold()} only. */
    private final Runnable creator = Runnables.once(this::letGo);

    /** @return the creator's hold, to let go on the creator's exit */
    public Runnable creatorHold()
    {
        return creator;
    }

    /**
     * Passes the creator's hold to a worker: from here the worker's end is what counts, not the creator's exit.
     *
     * @return the worker's hold; idempotent
     */
    public Runnable handOver()
    {
        Runnable worker = hold();
        creator.run();
        return worker;
    }

    /** @return whether the release ran */
    public synchronized boolean isReleased()
    {
        return released;
    }

    private void letGo()
    {
        synchronized (this)
        {
            if (released || --holders > 0)
            {
                return;
            }
            released = true;
        }
        release.run();
    }
}
