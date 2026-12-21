// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.settings;

import java.util.List;
import java.util.Set;

/** Live, read-only view of the tool settings. The registry never caches a preference snapshot. */
public interface ToolPolicy
{
    /** Shipped opt-ins in preference serialization order, also used before a host is bound. */
    List<String> DEFAULT_DISABLED = List.of("git", "ask_workmate", "get_form_screenshot"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

    /** Includes any launch preset override. */
    default boolean workmateEnabled() { return false; }
    default Set<String> workmateDisabledTools() { return getDisabledTools(); }
    Set<String> getDisabledTools();

    /** The stored choice, consulted only when the environment does not override it. */
    boolean storedProgressiveDisclosure();
}
