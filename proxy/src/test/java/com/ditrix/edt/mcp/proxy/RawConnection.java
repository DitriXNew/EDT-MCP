/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
// Mirrors com.ditrix.edt.mcp.server.transport.RawConnection of the EDT plugin's tests, which this module does not compile against.
// Everything but this note and the package line is identical to it; MirroredSourcesTest compares the two files.
package com.ditrix.edt.mcp.proxy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * One raw HTTP/1.1 connection to a server on this machine. The JDK client hides which connection a request went out
 * on and whether the server kept it, and it decides for itself when to stop sending a body; a test of what a server
 * does with a body it refuses needs to see and to control both. The multi-EDT proxy's tests hold a copy of this file,
 * which the proxy's MirroredSourcesTest keeps identical to it, so the plugin's and the proxy's refusals of a body are
 * driven alike.
 */
public final class RawConnection implements AutoCloseable
{
    /** A response read off the connection; the header names are lower-cased. */
    public record Response(int status, Map<String, String> headers, String body) { }

    /** How long a read waits for the server, in ms: longer than any bound a server under test is given. */
    private static final int READ_TIMEOUT_MS = 20_000;

    /** The size of each chunk of a {@link #chunked} body, in bytes. */
    private static final int CHUNK_BYTES = 64 * 1024;

    private final Socket socket;
    private final InputStream in;
    private final OutputStream out;

    /**
     * @param port the port of the server, on the loopback address
     */
    public RawConnection(int port) throws IOException
    {
        socket = new Socket(InetAddress.getLoopbackAddress(), port);
        socket.setSoTimeout(READ_TIMEOUT_MS);
        in = new BufferedInputStream(socket.getInputStream());
        out = socket.getOutputStream();
    }

    /**
     * @param bytes what to send, at once
     */
    public void send(byte[] bytes) throws IOException
    {
        out.write(bytes);
        out.flush();
    }

    /**
     * Sends a body piece by piece, a pause after each, until the server starts to answer, stops taking it, or the whole
     * of it is sent: a client that is still uploading when its answer comes.
     *
     * @param bytes the size of the whole body
     * @param pieceBytes the size of a piece
     * @param pauseMillis the pause after a piece, which paces the upload
     * @return how many bytes were sent
     */
    public long trickle(long bytes, int pieceBytes, long pauseMillis) throws IOException, InterruptedException
    {
        byte[] piece = new byte[pieceBytes];
        long sent = 0;
        while (!answered() && sent < bytes)
        {
            try
            {
                send(piece);
            }
            catch (IOException e)
            {
                // The server closed the connection with the body unread, which Linux answers with a reset: the
                // upload is over, and what the server answered is left to read.
                break;
            }
            sent += piece.length;
            Thread.sleep(pauseMillis);
        }
        return sent;
    }

    /** @return whether the server has started to answer */
    public boolean answered() throws IOException
    {
        return in.available() > 0;
    }

    /** Reads one response with a {@code Content-Length} body (or none). */
    public Response read() throws IOException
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

    /**
     * Sends a request whose body the server refuses, then another request on this connection, and asserts what a
     * refused body that was read off to its end leaves: a {@code 413} that does not ask to close the connection, and
     * a connection that serves the next request.
     *
     * @param head the head of the refused request
     * @param body its body, as it goes on the wire
     * @param nextHead the head of the next request
     * @param nextBody its body
     * @return the refusal and the answer to the next request, in that order, for what a server's own test checks of
     *         their bodies
     */
    public Response[] assertRefusedAndStillUsable(byte[] head, byte[] body, byte[] nextHead, byte[] nextBody)
    {
        Response refused;
        Response next;
        try
        {
            send(head);
            send(body);
            refused = read();
            send(nextHead);
            send(nextBody);
            next = read();
        }
        catch (IOException dropped)
        {
            throw new AssertionError("the connection was dropped instead of the refused body being read off: " //$NON-NLS-1$
                + dropped, dropped);
        }
        assertEquals(refused.body(), HttpURLConnection.HTTP_ENTITY_TOO_LARGE, refused.status());
        assertNull("the whole body was read off: nothing asks to close the connection", //$NON-NLS-1$
            refused.headers().get("connection")); //$NON-NLS-1$
        assertEquals("the next request on the same connection is served: " + next.body(), //$NON-NLS-1$
            HttpURLConnection.HTTP_OK, next.status());
        return new Response[] { refused, next };
    }

    /**
     * Asserts the answer to a request whose body was refused before it was read to its end: a {@code 413} that says
     * the connection closes - the rest of the body is still on it, so it cannot be used again.
     *
     * @param refused the answer
     */
    public static void assertRefusedAndClosing(Response refused)
    {
        assertEquals(refused.body(), HttpURLConnection.HTTP_ENTITY_TOO_LARGE, refused.status());
        assertEquals("the rest of the body was not read: the connection cannot be used again", //$NON-NLS-1$
            "close", refused.headers().get("connection")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * A body in the chunked transfer coding, whose length no header announces: chunks of 64 KiB until there are at
     * least as many bytes as asked for, then the last chunk.
     *
     * @param bytes how many bytes of content it carries at least
     * @return the body, as it goes on the wire
     */
    public static byte[] chunked(long bytes) throws IOException
    {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        byte[] chunk = new byte[CHUNK_BYTES];
        Arrays.fill(chunk, (byte)'x');
        for (long sent = 0; sent < bytes; sent += chunk.length)
        {
            body.write((Integer.toHexString(chunk.length) + "\r\n").getBytes(StandardCharsets.US_ASCII)); //$NON-NLS-1$
            body.write(chunk);
            body.write("\r\n".getBytes(StandardCharsets.US_ASCII)); //$NON-NLS-1$
        }
        body.write("0\r\n\r\n".getBytes(StandardCharsets.US_ASCII)); //$NON-NLS-1$
        return body.toByteArray();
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
