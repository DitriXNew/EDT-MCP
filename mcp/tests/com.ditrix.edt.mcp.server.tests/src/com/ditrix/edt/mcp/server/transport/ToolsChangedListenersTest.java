/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.transport;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.function.Consumer;

import org.junit.Test;

import com.ditrix.edt.mcp.server.execution.ToolsChangedListeners;
import com.ditrix.edt.mcp.server.Hooked;
import com.ditrix.edt.mcp.server.McpServer;
import com.ditrix.edt.mcp.server.Poller;
import com.ditrix.edt.mcp.server.TestFrames;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.McpSession;
import com.ditrix.edt.mcp.server.dispatch.McpProtocolHandler;

/**
 * A change of the tool list is handed to each connection, which writes the notification on its own: a client that
 * does not take it holds up no other client, and a change made while one is still being written is told once more.
 */
public class ToolsChangedListenersTest extends StdioTestSupport
{
    @Test
    public void aConnectionWhoseWriteBlocksDoesNotHoldUpTheNotificationOfAnother() throws Exception
    {
        CountDownLatch writing = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        List<String> stuck = new CopyOnWriteArrayList<>();
        List<String> reading = new CopyOnWriteArrayList<>();
        McpServer server = new McpServer();
        try (IpcConnection blocked = initialized(server, frame -> {
                if (frame.contains(McpConstants.METHOD_TOOLS_LIST_CHANGED))
                {
                    writing.countDown();
                    Hooked.holdUntil(release);
                }
                stuck.add(frame);
            });
            IpcConnection other = initialized(server, reading::add))
        {
            Consumer<McpSession> blockedListener = blocked::toolsChanged;
            Consumer<McpSession> otherListener = other::toolsChanged;
            ToolsChangedListeners.add(blockedListener);
            ToolsChangedListeners.add(otherListener);
            try
            {
                ToolsChangedListeners.notifyChanged(null);
                assertTrue("the notification to the client that does not read is being written",
                    Poller.quietly(writing));
                int toldBefore = told(reading);
                ToolsChangedListeners.notifyChanged(null);
                Poller.waitUntil("the other client is told of the change while the first one does not read",
                    () -> told(reading) > toldBefore);

                for (int change = 0; change < 5; change++)
                {
                    ToolsChangedListeners.notifyChanged(null);
                }
                release.countDown();
                // The connection's deliveries run in turn: once this one has run, every notification before it has.
                CountDownLatch drained = new CountDownLatch(1);
                blocked.deliverOutcome(drained::countDown);
                assertTrue("the blocked connection delivers what waited for it", Poller.quietly(drained));
                assertEquals("the one being written, then one for every change made while it was: a later change"
                    + " says the same", 2, told(stuck));
            }
            finally
            {
                release.countDown();
                ToolsChangedListeners.remove(blockedListener);
                ToolsChangedListeners.remove(otherListener);
            }
        }
    }

    private static IpcConnection initialized(McpServer server, Consumer<String> sink) throws Exception
    {
        IpcConnection connection = new IpcConnection(server, new McpProtocolHandler(), sink);
        connection.accept(TestFrames.initialize("1"));
        connection.accept(TestFrames.initialized());
        return connection;
    }

    private static int told(List<String> frames)
    {
        return (int)frames.stream().filter(frame -> frame.contains(McpConstants.METHOD_TOOLS_LIST_CHANGED)).count();
    }
}
