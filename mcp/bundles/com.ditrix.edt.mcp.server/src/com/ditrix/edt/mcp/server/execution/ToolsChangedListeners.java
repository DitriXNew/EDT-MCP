/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.execution;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

import com.ditrix.edt.mcp.server.protocol.McpSession;

/**
 * Transport adapters subscribe without retaining a mutable last-client sink. A listener only hands the change to its
 * own client's path and returns - an IPC connection writes the notification on a thread of its own
 * ({@link IpcConnection#toolsChanged}) - so whoever announces a change tells every listener in turn on its own thread:
 * a client that does not read holds up no other one, and no announcement is queued or dropped here.
 */
public final class ToolsChangedListeners
{
    private static final Set<Consumer<McpSession>> LISTENERS = ConcurrentHashMap.newKeySet();
    private ToolsChangedListeners() { }
    /**
     * @param listener hands a change to its client's path without waiting for the client, if the change concerns it: it
     *            is given what {@link #notifyChanged} was; one that throws is taken off
     */
    public static void add(Consumer<McpSession> listener) { LISTENERS.add(listener); }
    public static void remove(Consumer<McpSession> listener) { LISTENERS.remove(listener); }
    /**
     * Tells every listener that a tool list changed, on the caller's thread.
     *
     * @param changed the client whose list changed, {@code null} for every client's
     */
    public static void notifyChanged(McpSession changed)
    {
        for (Consumer<McpSession> listener : LISTENERS)
        {
            try { listener.accept(changed); } catch (RuntimeException e) { LISTENERS.remove(listener); }
        }
    }
}
