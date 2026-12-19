// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.dispatch;

import java.util.Map;

import com.ditrix.edt.mcp.server.protocol.ClientCapabilities;
import com.ditrix.edt.mcp.server.tools.IMcpTool;

/** The production tools/call delivery, for tests outside the dispatch package. */
public final class ToolDelivery
{
    private ToolDelivery()
    {
    }

    /** The JSON-RPC response a client that declared no capabilities receives for the tool's answer. */
    public static String deliver(IMcpTool tool, String answer)
    {
        return ToolResponses.buildToolCallResponse(tool, answer, null, false, 1, Map.of(), ClientCapabilities.ABSENT);
    }
}
