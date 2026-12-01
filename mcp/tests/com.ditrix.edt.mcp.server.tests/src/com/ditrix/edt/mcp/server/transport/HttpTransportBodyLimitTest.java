/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.transport;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com.sun.net.httpserver.HttpServer;

/**
 * A request body over the cap is refused with {@code 413} that the client can actually read: the refusal must
 * not be overtaken by a connection reset while the client is still sending. Driven over a raw socket against
 * a real listener, because the reset is the JDK server's doing when an exchange is closed with its body unread.
 */
public class HttpTransportBodyLimitTest
{
    /** A body a megabyte over the cap. */
    private static final int OVERSIZED = HttpTransport.MAX_BODY_BYTES + 1024 * 1024;

    private HttpServer server;
    private ExecutorService pool;

    @Before
    public void setUp() throws IOException
    {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        pool = Executors.newCachedThreadPool();
        server.setExecutor(pool);
        server.createContext("/", exchange -> {
            try
            {
                String body = read(exchange);
                HttpTransport.sendResponse(exchange, body == null ? 413 : 200,
                    body == null ? "too large" : "read " + body.length());
            }
            finally
            {
                exchange.close();
            }
        });
        server.start();
    }

    private volatile long drainMaxBytes = HttpTransport.DRAIN_MAX_BYTES;

    private volatile long drainMaxMillis = HttpTransport.DRAIN_MAX_MILLIS;

    /** How the handler under test reads a body; a test narrows the bounds of the drain. */
    private String read(com.sun.net.httpserver.HttpExchange exchange) throws IOException
    {
        return HttpTransport.readBody(exchange, drainMaxBytes, drainMaxMillis);
    }

    @After
    public void tearDown()
    {
        server.stop(0);
        pool.shutdownNow();
    }

    @Test
    public void anOversizedDeclaredBodyIsRefusedReadablyAndTheConnectionStaysUsable() throws Exception
    {
        byte[] body = new byte[OVERSIZED];
        assertRefusedAndStillUsable("Content-Length: " + body.length + "\r\n", body);
    }

    @Test
    public void anOversizedChunkedBodyIsRefusedReadablyAndTheConnectionStaysUsable() throws Exception
    {
        ByteArrayOutputStream chunked = new ByteArrayOutputStream();
        byte[] chunk = new byte[64 * 1024];
        int chunks = OVERSIZED / chunk.length;
        for (int i = 0; i < chunks; i++)
        {
            chunked.write((Integer.toHexString(chunk.length) + "\r\n").getBytes(StandardCharsets.US_ASCII));
            chunked.write(chunk);
            chunked.write("\r\n".getBytes(StandardCharsets.US_ASCII));
        }
        chunked.write("0\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
        assertRefusedAndStillUsable("Transfer-Encoding: chunked\r\n", chunked.toByteArray());
    }

    @Test
    public void aBodyBeyondTheDrainBoundIsRefusedWithoutBeingReadToItsEnd() throws Exception
    {
        drainMaxBytes = 64 * 1024;
        try (Socket socket = connect())
        {
            OutputStream out = socket.getOutputStream();
            // Five megabytes are announced, and only as much as the server reads off is ever sent: the answer
            // must not wait for the rest.
            out.write(oversizedHead());
            out.write(new byte[64 * 1024]);
            out.flush();
            Response refused = Response.read(socket.getInputStream());
            assertEquals(413, refused.status);
            assertEquals("the rest was not read: the client must not reuse the connection", "close",
                refused.headers.get("connection"));
        }
    }

    @Test
    public void aBodyThatKeepsComingPastTheDrainTimeIsRefusedWithoutWaitingForItsEnd() throws Exception
    {
        drainMaxMillis = 300;
        try (Socket socket = connect())
        {
            OutputStream out = socket.getOutputStream();
            out.write(oversizedHead());
            out.flush();
            Thread trickle = new Thread(() -> {
                try
                {
                    for (int i = 0; i < 200; i++)
                    {
                        out.write(0);
                        out.flush();
                        Thread.sleep(25);
                    }
                }
                catch (IOException | InterruptedException e)
                {
                    // the server gave the connection up, as it should
                }
            }, "slow-body");
            trickle.setDaemon(true);
            trickle.start();
            long asked = System.nanoTime();
            Response refused = Response.read(socket.getInputStream());
            long waitedMs = (System.nanoTime() - asked) / 1_000_000L;
            assertEquals(413, refused.status);
            assertEquals("close", refused.headers.get("connection"));
            assertTrue("answered at the time bound, not at the end of the five-second trickle: " + waitedMs, waitedMs < 3000);
            trickle.interrupt();
        }
    }

    private void assertRefusedAndStillUsable(String bodyHeader, byte[] body) throws Exception
    {
        try (Socket socket = connect())
        {
            OutputStream out = socket.getOutputStream();
            InputStream in = socket.getInputStream();
            Response refused;
            Response next;
            try
            {
                out.write(("POST / HTTP/1.1\r\nHost: test\r\n" + bodyHeader + "\r\n").getBytes(StandardCharsets.US_ASCII));
                out.write(body);
                out.flush();
                refused = Response.read(in);
                // The whole body was taken off the wire, so the next request on this connection is served.
                out.write("POST / HTTP/1.1\r\nHost: test\r\nContent-Length: 2\r\n\r\n{}".getBytes(StandardCharsets.US_ASCII));
                out.flush();
                next = Response.read(in);
            }
            catch (IOException e)
            {
                fail("the connection broke while an oversized body was refused: " + e);
                return;
            }
            assertEquals(413, refused.status);
            assertEquals("too large", refused.body);
            assertNull("a body read off to its end leaves the connection open", refused.headers.get("connection"));
            assertEquals(200, next.status);
            assertEquals("read 2", next.body);
        }
    }

    /** A raw connection to the listener, whose reads give up after 15 s. */
    private Socket connect() throws IOException
    {
        Socket socket = new Socket(InetAddress.getLoopbackAddress(), server.getAddress().getPort());
        socket.setSoTimeout(15_000);
        return socket;
    }

    /** The head of a request that announces a body of {@link #OVERSIZED} bytes. */
    private static byte[] oversizedHead()
    {
        return ("POST / HTTP/1.1\r\nHost: test\r\nContent-Length: " + OVERSIZED + "\r\n\r\n")
            .getBytes(StandardCharsets.US_ASCII);
    }

    /** One HTTP/1.1 response with a declared length, read off a raw socket. */
    static final class Response
    {
        int status;
        final Map<String, String> headers = new LinkedHashMap<>();
        String body;

        static Response read(InputStream in) throws IOException
        {
            Response response = new Response();
            String statusLine = line(in);
            assertTrue("a status line, not " + statusLine, statusLine.startsWith("HTTP/1.1 "));
            response.status = Integer.parseInt(statusLine.substring(9, 12));
            for (String header = line(in); !header.isEmpty(); header = line(in))
            {
                int colon = header.indexOf(':');
                response.headers.put(header.substring(0, colon).trim().toLowerCase(Locale.ROOT),
                    header.substring(colon + 1).trim());
            }
            int length = Integer.parseInt(response.headers.getOrDefault("content-length", "0"));
            response.body = new String(in.readNBytes(length), StandardCharsets.UTF_8);
            return response;
        }

        private static String line(InputStream in) throws IOException
        {
            ByteArrayOutputStream line = new ByteArrayOutputStream();
            for (int next = in.read(); next != '\n'; next = in.read())
            {
                if (next < 0)
                {
                    throw new IOException("the connection ended in the middle of a response");
                }
                if (next != '\r')
                {
                    line.write(next);
                }
            }
            return line.toString(StandardCharsets.US_ASCII);
        }
    }
}
