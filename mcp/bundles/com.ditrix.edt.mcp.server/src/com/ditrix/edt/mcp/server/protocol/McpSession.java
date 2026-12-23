/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.protocol;

import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.atomic.AtomicLong;

/**
 * What one MCP client changed for itself only: the toolsets it revealed. The transport that serves the client owns the
 * instance, drops it with the session and binds it to the thread of each request; the instance also names the client
 * whose {@code tools/list} a change concerns.
 */
public final class McpSession
{
    /**
     * The one instance of all callers that have no session of their own here: a stateless request, the in-process
     * bridge, and a client behind the Multi-EDT proxy, which lists the tools under one session and calls them under
     * another.
     */
    public static final McpSession SHARED = new McpSession();

    private static final ThreadLocal<McpSession> CURRENT = new ThreadLocal<>();

    /** The ids of the revealed toolsets; request threads of the same client share it. */
    private final Set<String> toolsets = new CopyOnWriteArraySet<>();

    /** See {@link #toolsChange}. */
    private final AtomicLong toolsChange = new AtomicLong();

    /** @return the session the current thread serves, {@link #SHARED} when no transport bound one */
    public static McpSession current()
    {
        McpSession bound = CURRENT.get();
        return bound != null ? bound : SHARED;
    }

    /** @return the live, thread-safe set of the toolset ids this client revealed */
    public Set<String> toolsets()
    {
        return toolsets;
    }

    /** @return the number of the last announced change of this client's own {@code tools/list}; {@code 0} for none */
    public long toolsChange()
    {
        return toolsChange.get();
    }

    /** @param number the number of an announced change of this client's own {@code tools/list}; numbers only grow */
    public void toolsChanged(long number)
    {
        toolsChange.accumulateAndGet(number, Math::max);
    }

    /**
     * Makes this the {@link #current} session of the calling thread.
     *
     * @return closed on the same thread, puts back what was bound before
     */
    public Binding bind()
    {
        McpSession previous = CURRENT.get();
        CURRENT.set(this);
        return () -> {
            if (previous != null)
            {
                CURRENT.set(previous);
            }
            else
            {
                CURRENT.remove();
            }
        };
    }

    /** Ends what {@link McpSession#bind} began. */
    @FunctionalInterface
    public interface Binding extends AutoCloseable
    {
        @Override
        void close();
    }
}
