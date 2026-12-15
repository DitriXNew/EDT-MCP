// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.groups;

import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/** The navigator service follows the bundle lifecycle. */
public final class GroupServices
{
    private static final AtomicReference<Supplier<IGroupService>> PROVIDER = new AtomicReference<>(() -> null);

    public static void install(Supplier<IGroupService> source)
    {
        PROVIDER.set(source);
    }

    public static IGroupService current()
    {
        return PROVIDER.get().get();
    }

    private GroupServices() { }
}
