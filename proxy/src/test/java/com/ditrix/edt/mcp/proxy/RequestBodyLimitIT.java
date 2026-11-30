/**
 * MCP Server for EDT - Proxy Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.proxy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.Timeout;

import com.ditrix.edt.mcp.proxy.ProxyRoutingIT.ProxyFixture;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Integration test for the {@code McpProxyHandler} request-body size cap (issue #253
 * hardening, {@code McpProxyHandler.MAX_BODY_BYTES} = 4 MiB).
 *
 * <p>Two ways an oversized body can reach the handler, both proven to be rejected with
 * {@code 413} without the handler ever buffering the whole thing:
 * <ul>
 * <li>a real body sent with a genuine, oversized {@code Content-Length} header - rejected
 * up front, before a single byte of the body is read;</li>
 * <li>a body with NO declared length (chunked transfer, the JDK client's behaviour for
 * {@link HttpRequest.BodyPublishers#ofInputStream}) that only turns out to be oversized while
 * streaming - caught by the bounded read itself.</li>
 * </ul>
 *
 * <p>Either way the refused body is read off and dropped before the {@code 413} is written, within a byte and a
 * time bound: a server that answers and closes while its client is still uploading resets the connection, and the
 * client then sees the reset instead of the refusal. The raw-socket tests pin that: the connection stays usable
 * after a body the proxy could read off, and is closed - announced with {@code Connection: close} - after one it
 * gave up on.
 *
 * <p>No backend is needed: the size cap is enforced in {@code McpProxyHandler.readBody}, before
 * any session or routing logic runs, so a bare {@code initialize} POST is enough to exercise it.
 * A payload a few MiB over the cap stands in for an attacker-scale (multi-GB) one; what proves
 * the fix does not OOM on that scale is that the handler caps its buffer at
 * {@code MAX_BODY_BYTES + 1} bytes regardless of how much more the client sends (see
 * {@code McpProxyHandler.readBody}), which these tests exercise the same code path for.
 */
public class RequestBodyLimitIT
{
    /** Mirrors {@code McpProxyHandler.MAX_BODY_BYTES} - kept independent on purpose (a black-box test). */
    private static final int MAX_BODY_BYTES = 4 * 1024 * 1024;

    /** Comfortably over the cap without being an unreasonably slow test payload. */
    private static final int OVERSIZED_BODY_BYTES = MAX_BODY_BYTES + (1024 * 1024);

    /** Hard cap per test so a transport hang fails fast instead of wedging the build. */
    @Rule
    public final Timeout globalTimeout = Timeout.seconds(60);

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    private ProxyFixture proxy;
    private URI mcpUri;

    /**
     * Starts the proxy with an empty (both ports closed) scan range - no backend is needed to
     * exercise the body-size cap, which is enforced before routing.
     */
    @Before
    public void setUp() throws Exception
    {
        int[] deadPorts = ProxyRoutingIT.reserveFreePorts(2); //$NON-NLS-1$
        proxy = new ProxyFixture(deadPorts[0], deadPorts[1]);
        proxy.start();
        mcpUri = URI.create("http://127.0.0.1:" + proxy.port() + "/mcp"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** Stops the proxy. */
    @After
    public void tearDown()
    {
        if (proxy != null)
        {
            proxy.stop();
        }
    }

    /**
     * A body sent with a genuine {@code Content-Length} header over the cap must be rejected
     * with {@code 413} - proving the header fast-path: the handler must reject before reading
     * any of the (oversized) body.
     */
    @Test
    public void testOversizedContentLengthBodyRejectedWith413() throws Exception
    {
        byte[] body = oversizedPayload();
        HttpRequest request = HttpRequest.newBuilder(mcpUri)
            .timeout(Duration.ofSeconds(30)) //$NON-NLS-1$
            .header("Content-Type", "application/json") //$NON-NLS-1$ //$NON-NLS-2$
            .header("Accept", "application/json") //$NON-NLS-1$ //$NON-NLS-2$
            .POST(HttpRequest.BodyPublishers.ofByteArray(body))
            .build();

        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));

        assertRejectedWith413(response);
    }

    /**
     * A body with NO declared {@code Content-Length} (the JDK client streams it chunked when
     * given {@link HttpRequest.BodyPublishers#ofInputStream}) that exceeds the cap only while
     * being read must ALSO be refused - proving the bounded-read fallback catches what the
     * header check cannot see up front.
     */
    @Test
    public void testOversizedChunkedBodyWithNoContentLengthRejectedWith413() throws Exception
    {
        byte[] body = oversizedPayload();
        HttpRequest request = HttpRequest.newBuilder(mcpUri)
            .timeout(Duration.ofSeconds(30)) //$NON-NLS-1$
            .header("Content-Type", "application/json") //$NON-NLS-1$ //$NON-NLS-2$
            .header("Accept", "application/json") //$NON-NLS-1$ //$NON-NLS-2$
            .POST(HttpRequest.BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(body)))
            .build();
        // Sanity-check the premise: an unknown-length publisher carries no Content-Length,
        // which is exactly the case the bounded read (not the header fast-path) must catch.
        assertTrue("test premise: the publisher must report an unknown content length", //$NON-NLS-1$
            request.bodyPublisher().orElseThrow().contentLength() <= 0);

        assertRejectedWith413(http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)));
    }

    /**
     * A body the proxy refuses is still read off: the client finishes its upload, reads the {@code 413}, and the
     * connection serves its next request. Left unread, the rest of the upload would make the server reset the
     * connection when it closes the exchange - and that reset can overtake the refusal.
     */
    @Test
    public void anOversizedDeclaredBodyIsReadOffAndTheConnectionStaysUsable() throws Exception
    {
        assertRefusedAndStillUsable("Content-Length: " + OVERSIZED_BODY_BYTES, oversizedPayload()); //$NON-NLS-1$
    }

    /** As above for a body of undeclared length, which is refused only once the bounded read passes the cap. */
    @Test
    public void anOversizedChunkedBodyIsReadOffAndTheConnectionStaysUsable() throws Exception
    {
        ByteArrayOutputStream chunked = new ByteArrayOutputStream();
        byte[] chunk = new byte[64 * 1024];
        Arrays.fill(chunk, (byte)'x');
        for (int sent = 0; sent < OVERSIZED_BODY_BYTES; sent += chunk.length)
        {
            chunked.write((Integer.toHexString(chunk.length) + "\r\n").getBytes(StandardCharsets.US_ASCII)); //$NON-NLS-1$
            chunked.write(chunk);
            chunked.write("\r\n".getBytes(StandardCharsets.US_ASCII)); //$NON-NLS-1$
        }
        chunked.write("0\r\n\r\n".getBytes(StandardCharsets.US_ASCII)); //$NON-NLS-1$
        assertRefusedAndStillUsable("Transfer-Encoding: chunked", chunked.toByteArray()); //$NON-NLS-1$
    }

    /**
     * The read-off is bounded in time: a body that keeps coming past the bound is refused while it is still
     * coming, and the answer says the connection will be closed.
     */
    @Test
    public void aBodyThatKeepsComingPastTheDrainTimeIsRefusedWithoutWaitingForItsEnd() throws Exception
    {
        proxy.handler().drainMaxMillis = 300;
        try (RawConnection connection = new RawConnection(proxy.port()))
        {
            connection.send(postHead("Content-Length: " + OVERSIZED_BODY_BYTES)); //$NON-NLS-1$
            byte[] piece = new byte[16 * 1024];
            int sent = 0;
            // The whole body would take more than six seconds at this pace.
            while (!connection.answered() && sent < OVERSIZED_BODY_BYTES)
            {
                connection.send(piece);
                sent += piece.length;
                Thread.sleep(20);
            }
            assertTrue("answered while the body was still coming, after " + sent + " bytes", //$NON-NLS-1$ //$NON-NLS-2$
                sent < OVERSIZED_BODY_BYTES);
            assertRefusedAndClosing(connection.read());
        }
    }

    /** The read-off is bounded in bytes: past the bound the proxy answers without waiting for the rest. */
    @Test
    public void aBodyBeyondTheDrainBoundIsRefusedWithoutBeingReadToItsEnd() throws Exception
    {
        int bound = 256 * 1024;
        proxy.handler().drainMaxBytes = bound;
        try (RawConnection connection = new RawConnection(proxy.port()))
        {
            connection.send(postHead("Content-Length: " + OVERSIZED_BODY_BYTES)); //$NON-NLS-1$
            // Just past the bound, and then nothing: an answer that waited for the rest would never come.
            connection.send(new byte[bound + 16 * 1024]);
            assertRefusedAndClosing(connection.read());
        }
    }

    private void assertRefusedAndStillUsable(String bodyHeader, byte[] body) throws Exception
    {
        try (RawConnection connection = new RawConnection(proxy.port()))
        {
            RawConnection.Response refused;
            RawConnection.Response next;
            try
            {
                connection.send(postHead(bodyHeader));
                connection.send(body);
                refused = connection.read();
                byte[] initialize = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{}}" //$NON-NLS-1$
                    .getBytes(StandardCharsets.UTF_8);
                connection.send(postHead("Content-Length: " + initialize.length)); //$NON-NLS-1$
                connection.send(initialize);
                next = connection.read();
            }
            catch (IOException dropped)
            {
                throw new AssertionError("the connection was dropped instead of the refused body being read off: " //$NON-NLS-1$
                    + dropped, dropped);
            }
            assertEquals(refused.body(), 413, refused.status());
            assertTrue("413 message must name the byte limit: " + refused.body(), //$NON-NLS-1$
                refused.body().contains(String.valueOf(MAX_BODY_BYTES)));
            assertNull("the whole body was read off: nothing asks to close the connection", //$NON-NLS-1$
                refused.headers().get("connection")); //$NON-NLS-1$
            assertEquals("the next request on the same connection is served: " + next.body(), 200, next.status()); //$NON-NLS-1$
        }
    }

    private static void assertRefusedAndClosing(RawConnection.Response refused)
    {
        assertEquals(refused.body(), 413, refused.status());
        assertEquals("the rest of the body was not read: the connection cannot be used again", //$NON-NLS-1$
            "close", refused.headers().get("connection")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static byte[] postHead(String bodyHeader)
    {
        return ("POST /mcp HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Type: application/json\r\n" //$NON-NLS-1$
            + "Accept: application/json\r\n" + bodyHeader + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * A body AT the cap (not over it) must still be processed normally - proves the check is
     * "over the cap", not an off-by-one that also rejects legitimate large-but-allowed bodies.
     * An unparseable-but-allowed-size body reaches the existing "malformed JSON-RPC" handling
     * (200 with a JSON-RPC error), never a transport-level 413.
     */
    @Test
    public void testBodyAtTheCapIsNotRejectedByTheSizeCheck() throws Exception
    {
        byte[] body = new byte[MAX_BODY_BYTES];
        Arrays.fill(body, (byte)'x');
        HttpRequest request = HttpRequest.newBuilder(mcpUri)
            .timeout(Duration.ofSeconds(30)) //$NON-NLS-1$
            .header("Content-Type", "application/json") //$NON-NLS-1$ //$NON-NLS-2$
            .header("Accept", "application/json") //$NON-NLS-1$ //$NON-NLS-2$
            .POST(HttpRequest.BodyPublishers.ofByteArray(body))
            .build();

        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));

        assertEquals("a body AT the cap must not hit the 413 size guard: " + response.body(), //$NON-NLS-1$
            200, response.statusCode());
    }

    private static byte[] oversizedPayload()
    {
        byte[] body = new byte[OVERSIZED_BODY_BYTES];
        Arrays.fill(body, (byte)'x');
        return body;
    }

    private static void assertRejectedWith413(HttpResponse<String> response)
    {
        assertEquals("an oversized body must be rejected at the transport level: " + response.body(), //$NON-NLS-1$
            413, response.statusCode());
        JsonObject parsed = JsonParser.parseString(response.body()).getAsJsonObject();
        assertTrue("413 body must carry a JSON-RPC error envelope: " + parsed, parsed.has("error")); //$NON-NLS-1$ //$NON-NLS-2$
        String message = parsed.getAsJsonObject("error").get("message").getAsString(); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("413 message must name the byte limit: " + message, //$NON-NLS-1$
            message.contains(String.valueOf(MAX_BODY_BYTES)));
    }
}
