// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.extension;

import java.util.Objects;

/**
 * One reading of a base project: the name (null when the manifest declares none, or EDT resolves none), or
 * why it could not be read. A reading that failed is not "none": it equals nothing, so it can neither show
 * that the base is unchanged nor that it is the requested one.
 */
record BaseReading(String name, String unavailable)
{
    static BaseReading of(String name)
    {
        return new BaseReading(name, null);
    }

    static BaseReading unavailable(String reason)
    {
        return new BaseReading(null, reason == null || reason.isBlank() ? "no reason given" : reason); //$NON-NLS-1$
    }

    boolean known()
    {
        return unavailable == null;
    }

    /** Whether the base was read and is {@code expected} (null = none). */
    boolean is(String expected)
    {
        return known() && Objects.equals(name, expected);
    }

    String quoted()
    {
        String display = name == null ? "none" : name; //$NON-NLS-1$
        return known() ? "'" + display + "'" //$NON-NLS-1$ //$NON-NLS-2$
            : "unreadable (" + unavailable + ")"; //$NON-NLS-1$ //$NON-NLS-2$
    }
}
