/**
 * MCP Server for EDT - Multi-EDT proxy
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.proxy;

import static org.junit.Assert.assertTrue;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;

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
}
