/**
 * MCP Server for EDT
 * Copyright (C) 2026 Diversus23 (https://github.com/Diversus23)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.eventlog;

import java.io.IOException;
import java.io.Reader;

final class LgInput
{
    private final Reader in;
    private int peeked = NONE;
    private long pos;

    /** Sentinel for "nothing peeked yet" ({@code -2}, distinct from {@code -1} = EOF). */
    private static final int NONE = -2;

    LgInput(Reader in)
    {
        this.in = in;
    }

    /** @return the number of characters consumed so far (for diagnostics). */
    long pos()
    {
        return this.pos;
    }

    static boolean whitespace(int c)
    {
        return c == ' ' || c == '\t' || c == '\r' || c == '\n';
    }

    void skipWhitespace(boolean commas) throws IOException
    {
        while (whitespace(peek()) || commas && peek() == ',')
        {
            read();
        }
    }

    int peek() throws IOException
    {
        if (this.peeked == NONE)
        {
            this.peeked = this.in.read();
        }
        return this.peeked;
    }

    int read() throws IOException
    {
        int c;
        if (this.peeked == NONE)
        {
            c = this.in.read();
        }
        else
        {
            c = this.peeked;
            this.peeked = NONE;
        }
        if (c >= 0)
        {
            this.pos++;
        }
        return c;
    }
}
