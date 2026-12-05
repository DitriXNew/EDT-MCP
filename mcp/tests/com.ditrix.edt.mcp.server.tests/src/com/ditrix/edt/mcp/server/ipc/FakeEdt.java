/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.ipc;

import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.ServerSocketChannel;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import com.ditrix.edt.mcp.server.utils.DaemonThreads;

/**
 * An EDT a test plays itself over a real Unix-domain socket: it listens at the endpoint's socket, publishes the
 * endpoint, takes one connection, checks the client's handshake as the host does, accepts it, and hands the
 * connection to the test's {@link Peer}. A client that fails the handshake is hung up on.
 */
public final class FakeEdt implements AutoCloseable
{
    /** What the fake EDT does with the connection once it accepted the client's handshake. */
    @FunctionalInterface public interface Peer { void serve(JsonFrames.Socket socket) throws Exception; }

    private final ServerSocketChannel server;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(DaemonThreads.named("fake-edt"));

    public FakeEdt(EndpointRegistry registry, EndpointRegistry.Endpoint endpoint, Peer peer) throws IOException
    {
        server = ServerSocketChannel.open(StandardProtocolFamily.UNIX);
        server.bind(UnixDomainSocketAddress.of(endpoint.socket()));
        registry.publish(endpoint);
        worker.execute(() -> {
            try (var channel = server.accept(); var socket = new JsonFrames.Socket(channel))
            {
                if (!IpcHandshake.accepts(socket.read(), registry.read())) { return; }
                socket.write(IpcHandshake.ACCEPTED);
                peer.serve(socket);
            }
            catch (Exception e) { /* The client hanging up, or the test closing the listener, ends the exchange. */ }
        });
    }

    @Override public void close() throws IOException
    {
        try { server.close(); } finally { worker.shutdownNow(); }
    }
}
