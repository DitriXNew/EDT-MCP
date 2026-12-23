/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

import com.ditrix.edt.mcp.server.protocol.McpSession;
import com.ditrix.edt.mcp.server.utils.CurrentSession;

/**
 * Which toolsets one client revealed for progressive tool disclosure: a view of its
 * {@link McpSession}, so it starts from the core set and goes away with the session. The
 * client drives it through {@code enable_toolset}.
 * <p>
 * The {@link Toolsets#CORE} toolset is ALWAYS visible and is not stored here; this
 * set holds only the non-core toolsets the client has revealed. When progressive
 * disclosure is off the whole mechanism is bypassed (see
 * {@code McpToolRegistry.getVisibleTools}), so this state is irrelevant then.
 */
public final class ToolsetState
{
    /** Non-core toolset ids the client has revealed. Thread-safe (transport threads). */
    private final Set<String> enabled;

    private ToolsetState(Set<String> enabled)
    {
        this.enabled = enabled;
    }

    /** @return the state of the client the current thread serves; callers without a session share one */
    public static ToolsetState current()
    {
        return new ToolsetState(CurrentSession.get().toolsets());
    }

    /**
     * Reveals a toolset. {@link Toolsets#CORE} is always visible, so enabling it is a
     * no-op. Unknown ids are ignored (the caller validates and reports them).
     *
     * @param toolsetId the toolset id to reveal
     * @return {@code true} if this changed the visible set
     */
    public boolean enable(String toolsetId)
    {
        if (toolsetId == null || Toolsets.CORE.equals(toolsetId) || !Toolsets.exists(toolsetId))
        {
            return false;
        }
        return enabled.add(toolsetId);
    }

    /**
     * Hides a previously revealed toolset. {@link Toolsets#CORE} cannot be hidden.
     *
     * @param toolsetId the toolset id to hide
     * @return {@code true} if this changed the visible set
     */
    public boolean disable(String toolsetId)
    {
        if (toolsetId == null || Toolsets.CORE.equals(toolsetId))
        {
            return false;
        }
        return enabled.remove(toolsetId);
    }

    /**
     * Whether a toolset is currently visible: {@link Toolsets#CORE} always is; any
     * other toolset only after it has been enabled.
     *
     * @param toolsetId the toolset id
     * @return {@code true} if visible
     */
    public boolean isVisible(String toolsetId)
    {
        return Toolsets.CORE.equals(toolsetId) || enabled.contains(toolsetId);
    }

    /**
     * The non-core toolset ids currently revealed (a snapshot copy).
     *
     * @return the enabled non-core toolset ids
     */
    public Set<String> getEnabledToolsetIds()
    {
        return Collections.unmodifiableSet(new LinkedHashSet<>(enabled));
    }

    /**
     * Clears all revealed toolsets (back to core-only). Used by tests.
     */
    public void reset()
    {
        enabled.clear();
    }
}
