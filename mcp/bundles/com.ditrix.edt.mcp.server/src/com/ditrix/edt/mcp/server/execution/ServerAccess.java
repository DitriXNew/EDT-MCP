// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.execution;

import java.util.function.Supplier;

/** Resolves the host-owned server for callers outside the startup path. */
public final class ServerAccess
{
    private static volatile Supplier<? extends ServerRuntime> provider = () -> null;

    public static void install(Supplier<? extends ServerRuntime> source)
    {
        provider = source;
    }

    public static ServerRuntime current()
    {
        return provider.get();
    }

    private ServerAccess() { }
}
