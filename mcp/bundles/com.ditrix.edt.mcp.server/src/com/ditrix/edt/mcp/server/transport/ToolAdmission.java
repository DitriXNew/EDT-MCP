/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.transport;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Objects;

import com.ditrix.edt.mcp.server.ActiveToolCall;

/**
 * The execution permits of the HTTP {@code tools/call}s and the queue of calls waiting for one. At most
 * {@code permits} operations run at once; up to {@code queueLimit} more wait in arrival order, holding no
 * thread. A permit that frees goes straight to the first waiting call, so a queued call never loses its turn
 * to a newcomer.
 *
 * <p>A waiting call is an ordinary published call: a cancellation, its session closing or the server stopping
 * ends it through its {@link ActiveToolCall} like any other, and it {@link #remove leaves} this queue with its
 * outcome.
 * One that has ended while it waited still gets the permit when its turn comes: its launch sees the outcome,
 * does not start the operation and gives the permit on.
 */
public final class ToolAdmission
{
    /** How a call was admitted. */
    public enum Admit
    {
        /** A permit was free and is now the call's: launch it. */
        RUN,
        /** The call waits in the queue; {@link Waiting#launch} runs when a permit frees for it. */
        QUEUED,
        /** No permit and no room in the queue. */
        FULL
    }

    /**
     * A call waiting for a permit.
     *
     * @param call the call
     * @param session its HTTP session, for {@link #removeQueuedOf}
     * @param launch starts it once it holds a permit; never throws
     */
    public record Waiting(ActiveToolCall call, Object session, Runnable launch)
    {
    }

    private final int permits;
    private final int queueLimit;
    private final String slots;
    private int free;
    /** How many of the taken permits belong to an operation whose tool has not returned yet. */
    private int working;
    private final Deque<Waiting> queue = new ArrayDeque<>();

    /**
     * @param permits how many operations run at once
     * @param queueLimit how many calls may wait for a permit
     */
    public ToolAdmission(int permits, int queueLimit)
    {
        this(permits, queueLimit, "execution slots"); //$NON-NLS-1$
    }

    /**
     * @param permits how many operations run at once
     * @param queueLimit how many calls may wait for a permit
     * @param slots what the permits are called in the answer to a call that did not get one
     */
    public ToolAdmission(int permits, int queueLimit, String slots)
    {
        this.permits = permits;
        this.queueLimit = queueLimit;
        this.slots = slots;
        this.free = permits;
    }

    /**
     * Takes a permit for the call, or queues it.
     *
     * @param waiting the call and how to launch it later
     * @return {@link Admit#RUN} with a permit taken, {@link Admit#QUEUED}, or {@link Admit#FULL}
     */
    public synchronized Admit admit(Waiting waiting)
    {
        if (free > 0)
        {
            free--;
            return Admit.RUN;
        }
        if (queue.size() >= queueLimit)
        {
            return Admit.FULL;
        }
        queue.addLast(waiting);
        return Admit.QUEUED;
    }

    /** Gives a permit back: to the first waiting call, which is launched on this thread, or to the pool. */
    public void release()
    {
        Waiting next;
        synchronized (this)
        {
            next = queue.pollFirst();
            if (next == null)
            {
                free = Math.min(permits, free + 1);
                return;
            }
        }
        // Outside the lock: the launch starts a thread, and a launch that finds its call ended releases again.
        next.launch().run();
    }

    /**
     * Takes a waiting call out of the queue.
     *
     * @param call the call
     * @return true if it was waiting: it was never launched and holds no permit
     */
    public synchronized boolean remove(ActiveToolCall call)
    {
        return queue.removeIf(waiting -> waiting.call() == call);
    }

    /**
     * Takes every call of a session out of the queue at once: none of them can get a permit afterwards.
     *
     * @param session an HTTP session
     * @return the calls of that session that were waiting, in arrival order; none was launched
     */
    public synchronized List<ActiveToolCall> removeQueuedOf(Object session)
    {
        List<ActiveToolCall> calls = new ArrayList<>();
        queue.removeIf(waiting -> {
            if (Objects.equals(waiting.session(), session))
            {
                calls.add(waiting.call());
                return true;
            }
            return false;
        });
        return calls;
    }

    /** Counts an operation that holds one of these permits and whose tool starts running now. */
    public synchronized void toolStarted()
    {
        working++;
    }

    /** Its tool has returned; the permit may stay taken a while longer, by the jobs that tool scheduled. */
    public synchronized void toolReturned()
    {
        working = Math.max(0, working - 1);
    }

    /**
     * @return how many permits are taken by operations whose tool has returned and that are still finishing:
     *         writing the result, or running a background job
     */
    public synchronized int finishing()
    {
        return Math.max(0, permits - free - working);
    }

    /** @return how many permits are free */
    public synchronized int availablePermits()
    {
        return free;
    }

    /** @return how many calls wait for a permit */
    public synchronized int queued()
    {
        return queue.size();
    }

    /** @return how many operations run at once */
    public int permits()
    {
        return permits;
    }

    /** @return what the permits are called in the answer to a call that did not get one */
    public String slots()
    {
        return slots;
    }

    /** @return how many calls may wait */
    public int queueLimit()
    {
        return queueLimit;
    }
}
