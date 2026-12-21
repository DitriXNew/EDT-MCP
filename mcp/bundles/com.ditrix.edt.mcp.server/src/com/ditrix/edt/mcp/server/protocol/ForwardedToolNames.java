/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.protocol;

/** The naming rule of tools forwarded from Workmate; owned here so every layer can ask it. */
public final class ForwardedToolNames
{
    public static final String PREFIX = "workmate_"; //$NON-NLS-1$

    private ForwardedToolNames()
    {
        // Utility class
    }

    public static boolean forwarded(String name)
    {
        return name != null && name.startsWith(PREFIX);
    }
}
