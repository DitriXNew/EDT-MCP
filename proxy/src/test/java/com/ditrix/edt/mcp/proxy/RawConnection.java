/**
 * MCP Server for EDT - Multi-EDT proxy
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.proxy;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * One raw HTTP/1.1 connection to the proxy. The JDK client hides which connection a request went out on and
 * whether the server kept it, and it decides for itself when to stop sending a body; a test of what the proxy does
 * with a body it refuses needs to see and to control both.
 */
final class RawConnection implements AutoCloseable
{
    /** A response read off the connection; the header names are lower-cased. */
    record Response(int status, Map<String, String> headers, String body) { }

    private final Socket socket;
    private final InputStream in;
    private final OutputStream out;

    RawConnection(int port) throws IOException
    {
        socket = new Socket("127.0.0.1", port); //$NON-NLS-1$
        socket.setSoTimeout(20_000);
        in = new BufferedInputStream(socket.getInputStream());
        out = socket.getOutputStream();
    }

    void send(byte[] bytes) throws IOException
    {
        out.write(bytes);
        out.flush();
    }

    /** @return whether the server has started to answer */
    boolean answered() throws IOException
    {
        return in.available() > 0;
    }

    /** Reads one response with a {@code Content-Length} body (or none). */
    Response read() throws IOException
    {
        String statusLine = readLine();
        int status = Integer.parseInt(statusLine.split(" ")[1]); //$NON-NLS-1$
        Map<String, String> headers = new HashMap<>();
        for (String line = readLine(); !line.isEmpty(); line = readLine())
        {
            int colon = line.indexOf(':');
            headers.put(line.substring(0, colon).trim().toLowerCase(Locale.ROOT), line.substring(colon + 1).trim());
        }
        int length = Integer.parseInt(headers.getOrDefault("content-length", "0")); //$NON-NLS-1$ //$NON-NLS-2$
        byte[] body = in.readNBytes(length);
        if (body.length < length)
        {
            throw new EOFException("the connection ended inside the response body"); //$NON-NLS-1$
        }
        return new Response(status, headers, new String(body, StandardCharsets.UTF_8));
    }

    private String readLine() throws IOException
    {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        while (true)
        {
            int b = in.read();
            if (b < 0)
            {
                throw new EOFException("the connection ended before a response"); //$NON-NLS-1$
            }
            if (b == '\n')
            {
                return line.toString(StandardCharsets.US_ASCII).stripTrailing();
            }
            line.write(b);
        }
    }

    @Override
    public void close() throws IOException
    {
        socket.close();
    }
}
