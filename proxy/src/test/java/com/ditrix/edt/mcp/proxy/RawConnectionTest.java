/**
 * MCP Server for EDT - Multi-EDT proxy
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.proxy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import org.junit.Test;

/** {@link RawConnection} as the tests of a refused body need it on every operating system. */
public class RawConnectionTest
{
    /**
     * A server that closes a connection with the body unread resets it on Linux, and a piece of the upload still
     * under way then fails: the upload is over, it is not the test's failure. The reset is forced here, so the case
     * Linux makes of a plain close happens on every system.
     */
    @Test(timeout = Poller.PATIENCE_MS)
    public void anUploadTheServerResetsEndsInsteadOfFailing() throws Exception
    {
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
            RawConnection connection = new RawConnection(server.getLocalPort()))
        {
            try (Socket accepted = server.accept())
            {
                accepted.setSoLinger(true, 0);
            }
            long bytes = 64L * 1024 * 1024;
            long sent = connection.trickle(bytes, 64 * 1024, 1);
            assertTrue("the upload ended at the reset, after " + sent + " bytes", sent < bytes); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    /**
     * What the server answered before it reset the upload is still read once {@link RawConnection#trickle} ended at that
     * reset: the refusal the tests of a refused body read on Linux, where the server's close with the body unread is a
     * reset. Linux keeps the bytes that came before a reset for the reader; Windows drops them, so this runs on Linux.
     */
    @Test(timeout = Poller.PATIENCE_MS)
    public void anAnswerSentBeforeTheResetIsReadOnceTheUploadEndedAtIt() throws Exception
    {
        assumeTrue("Linux keeps what came before a reset", //$NON-NLS-1$
            System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("linux")); //$NON-NLS-1$ //$NON-NLS-2$
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
            RawConnection connection = new RawConnection(server.getLocalPort());
            Socket accepted = server.accept())
        {
            // One piece larger than both sides' buffers hold: it cannot all go out while the server reads none of it.
            int bytes = 64 * 1024 * 1024;
            CompletableFuture<Long> upload = new CompletableFuture<>();
            Thread uploader = new Thread(() -> {
                try
                {
                    upload.complete(connection.trickle(bytes, bytes, 0));
                }
                catch (Exception e)
                {
                    upload.completeExceptionally(e);
                }
            }, "uploader"); //$NON-NLS-1$
            uploader.setDaemon(true);
            uploader.start();
            Poller.waitUntil("the upload is under way", () -> java.util.Arrays.stream(uploader.getStackTrace()) //$NON-NLS-1$
                .anyMatch(frame -> frame.getClassName().equals(RawConnection.class.getName())
                    && frame.getMethodName().equals("send"))); //$NON-NLS-1$

            accepted.getOutputStream().write(("HTTP/1.1 413 Payload Too Large\r\nContent-Length: 0\r\n" //$NON-NLS-1$
                + "Connection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII)); //$NON-NLS-1$
            accepted.setSoLinger(true, 0);
            accepted.close();

            long sent = upload.get(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS);
            assertTrue("the upload ended at the reset, after " + sent + " bytes", sent < bytes); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals("the answer is read after the reset", HttpURLConnection.HTTP_ENTITY_TOO_LARGE, //$NON-NLS-1$
                connection.read().status());
        }
    }
}
