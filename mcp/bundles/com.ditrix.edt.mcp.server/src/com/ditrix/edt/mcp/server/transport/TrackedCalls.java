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

import com.ditrix.edt.mcp.server.ActiveToolCall;

/**
 * The tool calls one transport endpoint - an HTTP listener or an IPC connection - still owns. Closing the
 * endpoint and handing a new call to it are one decision under one lock: a call is either added before
 * the close, and then the close ends it, or refused, and then it never starts.
 */
public final class TrackedCalls
{
    private final Set<ActiveToolCall> calls = new HashSet<>();
    private boolean closed;

    /**
     * Adds a call that is being handed over.
     *
     * @param call the call
     * @return false when the endpoint is already closed: the call must not start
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
     * Closes the endpoint: later {@link #add} calls are refused.
     *
     * @return the calls still in flight, which the caller ends
     */
    public synchronized List<ActiveToolCall> close()
    {
        closed = true;
        return new ArrayList<>(calls);
    }

    /** @return whether the endpoint was closed */
    public synchronized boolean isClosed()
    {
        return closed;
    }

    /** @return how many calls are tracked */
    public synchronized int size()
    {
        return calls.size();
    }

    /** @return whether no call is in flight */
    public synchronized boolean isEmpty()
    {
        return calls.isEmpty();
    }
}
