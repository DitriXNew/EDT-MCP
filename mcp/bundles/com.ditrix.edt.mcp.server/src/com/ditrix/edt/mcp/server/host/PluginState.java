// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.host;

import java.util.function.Supplier;

/** Looks up the live host without retaining it after shutdown. */
public final class PluginState
{
    private static volatile Supplier<PluginContext> provider = () -> null;

    public static void install(Supplier<PluginContext> source)
    {
        provider = source;
    }

    public static PluginContext current()
    {
        return provider.get();
    }

    private PluginState() { }
}
