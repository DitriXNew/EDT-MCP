/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.transport;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

import com.ditrix.edt.mcp.server.ActiveToolCall;

/**
 * The tool calls one transport endpoint - an HTTP listener or an IPC connection - still owns. Closing the
 * endpoint and handing a new call to it are one decision under one lock: a call is either added before
 * the close, and then the close ends it, or refused, and then it never starts.
 *
 * <p>The endpoint owns how its calls end when it goes away: one abort action, set by its owner, ends both a call
 * the close finds and one refused because the close came first.
 */
public final class TrackedCalls
{
    private final Set<ActiveToolCall> calls = new HashSet<>();
    private final Consumer<ActiveToolCall> abort;
    private boolean closed;

    /**
     * @param abort ends a call of this endpoint because the endpoint went away, if the call has not ended otherwise;
     *            runs on the thread that closes the endpoint or refuses the call, and must not block
     */
    public TrackedCalls(Consumer<ActiveToolCall> abort)
    {
        this.abort = abort;
    }

    /**
     * Adds a call that is being handed over.
     *
     * @param call the call
     * @return false when the endpoint is already closed: the call must not start, and {@link #abort} ends it
     */
    public synchronized boolean add(ActiveToolCall call)
    {
        if (closed)
        {
            return false;
        }
        calls.add(call);
        return true;
    }

    /**
     * Decides whether a call of this endpoint may begin its operation. The decision and {@link #close} are
     * taken under one lock: a call that asks after the close must not start - not even when it gets its
     * execution permit only then - while one that asked before it started first, and the close merely ends
     * its exchange, as for any running call.
     *
     * @return false once the endpoint was closed
     */
    public synchronized boolean mayStart()
    {
        return !closed;
    }

    /**
     * Removes a call that has ended.
     *
     * @param call the call
     */
    public synchronized void remove(ActiveToolCall call)
    {
        calls.remove(call);
    }

    /**
     * Ends a call of this endpoint because the endpoint went away: the endpoint's own way, whether the close found
     * the call or refused it.
     *
     * @param call the call
     */
    public void abort(ActiveToolCall call)
    {
        abort.accept(call);
    }

    /**
     * Closes the endpoint: later {@link #add} calls are refused, and the calls still in flight are ended by
     * {@link #abort}, outside the lock.
     */
    public void close()
    {
        List<ActiveToolCall> open;
        synchronized (this)
        {
            closed = true;
            open = new ArrayList<>(calls);
        }
        for (ActiveToolCall call : open)
        {
            abort(call);
        }
    }

    /** @return how many calls are tracked; a test seam */
    public synchronized int size()
    {
        return calls.size();
    }

    /** @return whether no call is in flight; a test seam */
    public synchronized boolean isEmpty()
    {
        return calls.isEmpty();
    }
}
