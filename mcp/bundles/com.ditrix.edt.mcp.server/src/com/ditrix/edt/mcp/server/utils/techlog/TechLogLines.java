// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2025-2026 DitriX
package com.ditrix.edt.mcp.server.utils.techlog;

import static com.ditrix.edt.mcp.server.utils.techlog.TechLogReader.limitReason;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import com.ditrix.edt.mcp.server.utils.techlog.TechLogReader.Index;

final class TechLogLines
{
    private static final int MAX_LINE = 4 * 1024 * 1024;
    // Chunked reads with one reused line buffer: a per-byte read and a fresh buffer per line dominated the scan.
    private final byte[] buffer = new byte[65536];
    private int pos = 0, limit = 0;
    private final ByteArrayOutputStream line = new ByteArrayOutputStream(4096);
    private final InputStream input;
    long position;
    boolean newline;
    boolean oversized;

    TechLogLines(InputStream input)
    {
        this.input = input;
    }

    String text() { return line.toString(StandardCharsets.UTF_8); }
    int length() { return line.size(); }

    boolean read(Index index, long budget, long deadline) throws IOException
    {
        long offset = position;
        line.reset();
        newline = false;
        oversized = false;
        while (availableChunk())
        {
            copyChunk(index);
            if (newline) return true;
            if (index.bytesRead >= budget || System.nanoTime() >= deadline || Thread.currentThread().isInterrupted())
            {
                index.limited = true;
                index.limitReason = limitReason(index, budget, deadline);
                return false;
            }
        }
        return position != offset;
    }

    private boolean availableChunk() throws IOException
    {
        if (pos < limit) return true;
        limit = Math.max(0, input.read(buffer, 0, buffer.length));
        pos = 0;
        return limit > 0;
    }

    private void copyChunk(Index index)
    {
        int end = pos;
        while (end < limit && buffer[end] != '\n') end++;
        int keep = Math.min(end - pos, MAX_LINE - line.size());
        line.write(buffer, pos, keep);
        if (keep < end - pos) oversized = true;
        position += end - pos; index.bytesRead += end - pos;
        if (end < limit) { position++; index.bytesRead++; pos = end + 1; newline = true; return; }
        pos = limit;
    }
}
