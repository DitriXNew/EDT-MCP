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

    /** @return whether no call is in flight */
    /** @return how many calls are tracked */
    public synchronized int size()
    {
        return calls.size();
    }

    public synchronized boolean isEmpty()
    {
        return calls.isEmpty();
    }
}
