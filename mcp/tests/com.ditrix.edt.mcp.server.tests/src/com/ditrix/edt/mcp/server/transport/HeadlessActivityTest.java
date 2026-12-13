// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2025-2026 DitriX
package com.ditrix.edt.mcp.server.transport;

import com.ditrix.edt.mcp.server.tools.*;
import com.ditrix.edt.mcp.server.ipc.*;
import com.ditrix.edt.mcp.server.*;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

import java.io.ByteArrayOutputStream;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;

import com.ditrix.edt.mcp.server.host.HeadlessLifetime;
import com.ditrix.edt.mcp.server.host.HostKind;

public class HeadlessActivityTest extends StdioTestSupport
{
    @Test public void socketEofCannotEndTheLifetimeOfTheStillExecutingTool() throws Exception {
        BlockingQueue<Runnable> timers = new LinkedBlockingQueue<>();
        AtomicInteger exits = new AtomicInteger();
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        String previousApplication = System.getProperty("eclipse.application");
        try (var lifetime = new HeadlessLifetime(Duration.ofMinutes(30), (task, delay) -> { timers.add(task); return () -> { }; }, exits::incrementAndGet);
             var swap = ActivatorSwap.install(activator -> {
                 ActivatorSwap.carries(activator, lifetime);
                 when(activator.getMcpServer()).thenReturn(new McpServer());
             })) {
            Runnable originalDeadline = timers.take();
            System.setProperty("eclipse.application", HostKind.APPLICATION_ID);
            tools.replaceAll(List.of(new IMcpTool() {
                public String getName() { return "list_projects"; }
                public String getDescription() { return "Blocked read"; }
                public String getInputSchema() { return "{\"type\":\"object\"}"; }
                public String execute(Map<String, String> params) {
                    entered.countDown();
                    try { assertTrue(release.await(GatedDispatcher.RELEASE_TIMEOUT_S, TimeUnit.SECONDS)); }
                    catch (InterruptedException e) { throw new AssertionError("EDT operation must survive peer EOF", e); }
                    return "completed";
                }
            }));
            var registry = registry(); var catalog = catalog();
            catalog.getAsJsonObject("tools").getAsJsonArray("tools").get(0).getAsJsonObject().addProperty("name", "list_projects");
            try (var listener = TestIpcListeners.open(registry);
                 var bootstrap = new StdioBootstrap(registry, () -> { fail("Existing host must be reused"); return null; }, new ByteArrayOutputStream(), catalog)) {
                bootstrap.accept(TestFrames.initialize("1")); bootstrap.accept(TestFrames.initialized()); bootstrap.accept(TestFrames.call("2", "list_projects"));
                assertTrue(entered.await(3, TimeUnit.SECONDS));
                bootstrap.close();
                for (int i = 0; i < 100; i++) { originalDeadline.run(); }
                assertEquals(0, exits.get());
                assertNull("No new idle interval while the detached tool still runs", timers.poll(200, TimeUnit.MILLISECONDS));
                release.countDown();
                Runnable afterTool = timers.poll(5, TimeUnit.SECONDS); assertNotNull("Completion must rearm idle expiry", afterTool);
                originalDeadline.run(); assertEquals(0, exits.get());
                afterTool.run(); assertEquals(1, exits.get());
            }
        }
        finally {
            release.countDown();
            if (previousApplication == null) { System.clearProperty("eclipse.application"); } else { System.setProperty("eclipse.application", previousApplication); }
        }
    }

    @Test public void acceptedSocketKeepsTheHeadlessHostAliveUntilEof() throws Exception {
        BlockingQueue<Runnable> timers = new LinkedBlockingQueue<>();
        AtomicInteger exits = new AtomicInteger();
        try (var lifetime = new HeadlessLifetime(Duration.ofMinutes(30), (task, delay) -> { timers.add(task); return () -> { }; }, exits::incrementAndGet);
             var swap = ActivatorSwap.install(activator -> {
                 ActivatorSwap.carries(activator, lifetime);
                 when(activator.getMcpServer()).thenReturn(new McpServer());
             })) {
            Runnable original = timers.take();
            var registry = registry();
            try (var listener = TestIpcListeners.open(registry)) {
                var endpoint = registry.read();
                try (var socket = new JsonFrames.Socket(java.nio.channels.SocketChannel.open(java.net.StandardProtocolFamily.UNIX))) {
                    socket.connect(java.net.UnixDomainSocketAddress.of(endpoint.socket())); IpcHandshake.client(socket, endpoint);
                    original.run(); assertEquals(0, exits.get()); assertNull(timers.poll(50, TimeUnit.MILLISECONDS));
                }
                Runnable afterEof = timers.poll(5, TimeUnit.SECONDS); assertNotNull(afterEof);
                afterEof.run(); assertEquals(1, exits.get());
            }
        }
    }
}
