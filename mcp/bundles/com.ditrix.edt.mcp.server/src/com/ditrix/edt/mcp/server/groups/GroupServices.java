// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.groups;

import java.util.function.Supplier;

/** The navigator service follows the bundle lifecycle. */
public final class GroupServices
{
    private static volatile Supplier<IGroupService> provider = () -> null;

    public static void install(Supplier<IGroupService> source)
    {
        provider = source;
    }

    public static IGroupService current()
    {
        return provider.get();
    }

    private GroupServices() { }
}
