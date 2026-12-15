// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.host;

import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/** Looks up the live host without retaining it after shutdown. */
public final class PluginState
{
    private static final AtomicReference<Supplier<PluginContext>> PROVIDER = new AtomicReference<>(() -> null);

    public static void install(Supplier<PluginContext> source)
    {
        PROVIDER.set(source);
    }

    public static PluginContext current()
    {
        return PROVIDER.get().get();
    }

    private PluginState() { }
}
