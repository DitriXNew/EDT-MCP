/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.infobase;

import java.util.function.Supplier;

import com._1c.g5.v8.dt.platform.services.core.infobases.InfobaseAssociationContext;
import com.ditrix.edt.mcp.server.protocol.ToolResult;

/** Checks that a confirmed operation still targets the captured context. */
final class InfobaseDeletionGuard
{
    private InfobaseDeletionGuard()
    {
    }

    static String unavailableContextError()
    {
        return ToolResult.error("Could not capture the current infobase context; retry get_applications. Nothing was deleted.").toJson(); //$NON-NLS-1$
    }

    static String afterConsent(InfobaseAssociationContext expected, Supplier<InfobaseAssociationContext> current,
            Supplier<String> consent, Supplier<String> mutation)
    {
        if (!contextMatches(expected, current))
        {
            return changedContextError();
        }
        String declined = consent.get();
        if (declined != null)
        {
            return declined;
        }
        return contextMatches(expected, current) ? mutation.get() : changedContextError();
    }

    static boolean contextMatches(InfobaseAssociationContext expected,
            Supplier<InfobaseAssociationContext> current)
    {
        try
        {
            return expected.equals(current.get());
        }
        catch (Exception e)
        {
            return false;
        }
    }

    static String changedContextError()
    {
        return ToolResult.error("The project's infobase context changed; retry get_applications and request a new preview. Nothing was deleted.").toJson(); //$NON-NLS-1$
    }
}
