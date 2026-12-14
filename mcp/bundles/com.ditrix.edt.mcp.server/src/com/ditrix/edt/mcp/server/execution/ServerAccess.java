// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.execution;

import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/** Resolves the host-owned server for callers outside the startup path. */
public final class ServerAccess
{
    private static final AtomicReference<Supplier<? extends ServerRuntime>> PROVIDER =
        new AtomicReference<>(() -> null);

    public static void install(Supplier<? extends ServerRuntime> source)
    {
        PROVIDER.set(source);
    }

    public static ServerRuntime current()
    {
        return PROVIDER.get().get();
    }

    private ServerAccess() { }
}
