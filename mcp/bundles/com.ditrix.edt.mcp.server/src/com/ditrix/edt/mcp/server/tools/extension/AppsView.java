// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.extension;

import java.util.List;

/** What an application listing found. {@code unavailable} (a reason) replaces the ids when it did not conclude. */
record AppsView(String owner, List<String> ids, String unavailable)
{
    static AppsView unavailable(String reason)
    {
        return new AppsView(null, List.of(), reason);
    }
}
