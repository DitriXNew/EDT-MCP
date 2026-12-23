/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;

import com.ditrix.edt.mcp.server.execution.SseStreamRegistry;

/** An open SSE stream of an unknown client whose bytes a test reads. */
public final class SseSink
{
    private SseSink()
    {
        // Utility class
    }

    /**
     * @param sink receives what the server writes from now on
     * @return the registered stream, for the caller to unregister
     */
    public static SseStreamRegistry.SseStream open(ByteArrayOutputStream sink)
    {
        try
        {
            SseStreamRegistry.SseStream stream = SseStreamRegistry.getInstance().register(sink, null, null);
            // What it was told as it opened depends on the changes earlier tests announced.
            sink.reset();
            return stream;
        }
        catch (IOException e)
        {
            throw new UncheckedIOException(e);
        }
    }
}
