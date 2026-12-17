/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.junit.Assert.assertSame;
import static org.mockito.Mockito.*;

import java.io.IOException;

import org.junit.Test;

import com.ditrix.edt.mcp.server.execution.ServerLifecycleReason;
import com.ditrix.edt.mcp.server.execution.UserSignal;
import com.ditrix.edt.mcp.server.dispatch.McpProtocolHandler;
import org.eclipse.core.runtime.IStatus;
import com.ditrix.edt.mcp.server.execution.ActiveToolCall;
import com.ditrix.edt.mcp.server.transport.HttpAuthorization;

/**
 * The start-time admission decision of {@link McpServer}. Binding every interface exposes the
 * whole tool surface - arbitrary BSL included - and the shared-token check is a no-op while the
 * token is empty, so that combination is refused instead of warned about (#562).
 */
public class McpServerTest
{
    private static final int PORT = 8765;

    @Test
    public void activeCallKeepsStatusBarInterruptEnabledAfterOlderCallIsCleared()
    {
        McpServer server = new McpServer();
        ActiveToolCall active = mock(ActiveToolCall.class);
        when(active.getToolName()).thenReturn("newer_call");
        when(active.getElapsedSeconds()).thenReturn(7L);
        server.publishActiveToolCall(active);
        server.clearActiveToolCall(mock(ActiveToolCall.class));
        assertTrue("The status-bar menu must still offer interruption", server.isToolExecuting());
        assertEquals("newer_call", server.getCurrentToolName());
        assertEquals(7L, server.getToolExecutionSeconds());
    }

    @Test
    public void theHistoryToolThatTheAnswersOfAStuckCallNameHasSlotsOfItsOwn()
    {
        McpServer server = new McpServer();
        String history = com.ditrix.edt.mcp.server.tools.impl.GetMcpHistoryTool.NAME;
        assertTrue("an answer that sends the agent to " + history + " must not send it into the queue that refused it",
            server.laneFor(history) != server.laneFor(null));
        assertTrue(McpServer.CONTROL_TOOLS.contains(history));
    }

    @Test
    public void signalCleanupKeepsCallRegisteredDuringSignalDelivery()
    {
        McpServer server = new McpServer();
        ActiveToolCall first = mock(ActiveToolCall.class);
        ActiveToolCall second = mock(ActiveToolCall.class);
        UserSignal signal = new UserSignal(UserSignal.SignalType.CANCEL, "Stop waiting");
        when(first.selectSignal(signal)).thenAnswer(invocation -> {
            server.publishActiveToolCall(second);
            return true;
        });
        server.publishActiveToolCall(first);
        assertTrue(server.interruptToolCall(signal));
        assertSame("Signal delivery must only clear its own call", second, server.getActiveToolCall());
        verify(second, never()).selectSignal(signal);
    }

    @Test
    public void testRemoteAccessWithNoTokenIsRefused()
    {
        String refusal = McpServer.remoteBindRefusal(true, "", PORT);

        assertNotNull("remote access with an empty token must not start", refusal);
        assertTrue(refusal, refusal.contains(Integer.toString(PORT)));
        // Both ways out have to be in the message: the caller cannot guess that turning the
        // preference off is an option, and cannot find the token field without being told.
        assertTrue(refusal, refusal.contains("auth token"));
        assertTrue(refusal, refusal.contains("Allow remote access"));
    }

    @Test
    public void testRemoteAccessWithNoTokenAtAllIsRefused()
    {
        // No preference store (headless, or a shutdown race) reads the token back as null.
        assertNotNull(McpServer.remoteBindRefusal(true, null, PORT));
    }

    @Test
    public void testAWhitespaceOnlyTokenCountsAsNoToken()
    {
        assertNotNull(McpServer.remoteBindRefusal(true, "   ", PORT));
        assertNotNull(McpServer.remoteBindRefusal(true, "\t\n", PORT));
    }

    @Test
    public void testRemoteAccessWithATokenStarts()
    {
        assertNull(McpServer.remoteBindRefusal(true, "s3cret", PORT));
    }

    @Test
    public void testTheBindAgreesWithTheAuthorizerAboutWhatCountsAsAToken()
    {
        // Two notions of "a token is set" would fail in the worst direction: the bind opens the
        // port to the network on a value the authorizer trims away and then rejects, leaving a
        // remotely reachable server that answers nothing. Both read HttpAuthorization.normalizeToken,
        // and this pins them together on the values where they used to disagree.
        for (String configured : new String[] { null, "", "   ", "\t\n", "s3cret", "  s3cret  " })
        {
            boolean bindPermitted = McpServer.remoteBindRefusal(true, configured, PORT) == null;
            boolean authorizerSeesAToken = !HttpAuthorization.normalizeToken(configured).isEmpty();
            assertEquals("the bind and the authorizer disagree about " + describe(configured),
                authorizerSeesAToken, bindPermitted);
        }
    }

    private static String describe(String token)
    {
        return token == null ? "null" : "'" + token + "'";
    }

    @Test
    public void testALoopbackBindNeverNeedsAToken()
    {
        // The token stays OPTIONAL for the default bind: loopback is the access control there,
        // and requiring a token would break every existing local setup.
        assertNull(McpServer.remoteBindRefusal(false, "", PORT));
        assertNull(McpServer.remoteBindRefusal(false, null, PORT));
        assertNull(McpServer.remoteBindRefusal(false, "s3cret", PORT));
    }

    /**
     * The preferences page persists the new settings and then RESTARTS, so a refusal that lived
     * only inside {@code start()} would arrive after {@code stop()} had already taken a healthy
     * loopback listener offline - failing open in the one way the refusal exists to prevent.
     */
    @Test
    public void testARefusedRestartNeverStopsTheRunningServer()
    {
        RecordingServer server = new RecordingServer(new McpServer.BindConfig(true, ""));

        try
        {
            server.restart(PORT, ServerLifecycleReason.PREFERENCES_RESTART_BUTTON);
            fail("a restart into an unauthenticated remote bind must be refused");
        }
        catch (IOException refused)
        {
            assertTrue(refused.getMessage(), refused.getMessage().contains("auth token"));
        }
        assertEquals("a refused reconfiguration must leave the live server running", "",
            server.calls());
    }

    @Test
    public void testAPermittedRestartStopsAndThenStarts() throws IOException
    {
        RecordingServer server = new RecordingServer(new McpServer.BindConfig(true, "s3cret"));

        server.restart(PORT, ServerLifecycleReason.PREFERENCES_RESTART_BUTTON);

        assertEquals("stop start ", server.calls());
    }

    @Test
    public void testARestartNamesItsInitiatorBeforeItStops() throws IOException
    {
        try (PluginLog log = PluginLog.of(status -> status.getMessage().startsWith("MCP Server restart"))) //$NON-NLS-1$
        {
            RecordingServer server = new RecordingServer(new McpServer.BindConfig(false, null));
            server.onStop = () -> server.loggedAtStop = log.records().stream().map(IStatus::getMessage).toList();

            server.restart(PORT, ServerLifecycleReason.TOOL_SET_CHANGED);

            assertEquals(java.util.List.of("MCP Server restart requested: tool set changed in preferences"), //$NON-NLS-1$
                server.loggedAtStop);
        }
    }

    @Test
    public void testEveryStartAndStopNamesItsInitiatorFirst() throws IOException
    {
        McpServer server = new McpServer();
        try (PluginLog log = PluginLog.of(status -> status.getMessage().startsWith("MCP Server ") //$NON-NLS-1$
            && !status.getMessage().startsWith("MCP Server binding"))) //$NON-NLS-1$
        {
            server.start(0, ServerLifecycleReason.STATUS_MENU_START);
            // A start on a running listener stops it first, under the same initiator.
            server.start(0, ServerLifecycleReason.PREFERENCES_HTTP_ENABLED);
            server.stop(ServerLifecycleReason.EDT_SHUTDOWN);
            server.stop(ServerLifecycleReason.EDT_SHUTDOWN);

            assertEquals(java.util.List.of(
                "MCP Server start requested: Start in the status bar menu", //$NON-NLS-1$
                "MCP Server started on port 0", //$NON-NLS-1$
                "MCP Server start requested: HTTP enabled in preferences", //$NON-NLS-1$
                "MCP Server stopped", //$NON-NLS-1$
                "MCP Server started on port 0", //$NON-NLS-1$
                "MCP Server stop requested: EDT shutdown", //$NON-NLS-1$
                "MCP Server stopped"), //$NON-NLS-1$
                log.records().stream().map(IStatus::getMessage).toList());
        }
        finally
        {
            server.stop(ServerLifecycleReason.EDT_SHUTDOWN);
        }
    }

    /**
     * The preferences page warns that the advertised endpoint refuses everything when the live
     * listener is remote and the token is gone. It asks the server which listener it has, so a
     * server with NO listener must answer "not remote" - otherwise the page would warn about a
     * lockout on a stopped server, where there is nothing to be locked out of.
     */
    @Test
    public void testAServerWithNoListenerIsNotARemoteOne()
    {
        McpServer neverStarted = new McpServer();

        assertFalse("a server that never started is bound to nothing at all", //$NON-NLS-1$
            neverStarted.isBoundRemotely());
        assertFalse("and it is not running either", neverStarted.isRunning()); //$NON-NLS-1$

        // stop() on a server that never bound must not invent a bind to forget.
        neverStarted.stop(ServerLifecycleReason.STATUS_MENU_STOP);
        assertFalse("stopping what never started leaves it bound to nothing", //$NON-NLS-1$
            neverStarted.isBoundRemotely());
    }

    /**
     * A server whose configuration is supplied rather than read, and whose lifecycle calls are
     * recorded instead of performed - {@code start()} binds a socket, which a unit test must not.
     */
    private static final class RecordingServer
        extends McpServer
    {
        private final BindConfig config;
        private final StringBuilder calls = new StringBuilder();
        Runnable onStop = () -> { };
        java.util.List<String> loggedAtStop;

        RecordingServer(BindConfig config)
        {
            this.config = config;
        }

        String calls()
        {
            return calls.toString();
        }

        @Override
        BindConfig readBindConfig()
        {
            return config;
        }

        @Override
        synchronized void stopListener()
        {
            onStop.run();
            calls.append("stop ");
        }

        @Override
        synchronized void start(int port, McpProtocolHandler dispatcher)
        {
            calls.append("start ");
        }
    }

    @Test
    public void overlappingCallsKeepSignalsAndStatusWithTheirInvocation() throws Exception
    {
        McpServer server = new McpServer();
        ActiveToolCall first = new ActiveToolCall(response -> {}, "first", 1, null);
        ActiveToolCall second = new ActiveToolCall(response -> {}, "second", 2, null);
        UserSignal firstSignal = new UserSignal(UserSignal.SignalType.CANCEL, "first only");
        UserSignal secondSignal = new UserSignal(UserSignal.SignalType.BACKGROUND, "second only");
        java.util.concurrent.CountDownLatch firstBound = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch secondBound = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.ExecutorService workers = java.util.concurrent.Executors.newFixedThreadPool(2);
        try
        {
            server.publishActiveToolCall(first);
            var older = workers.submit(() -> {
                server.bindToolCall(first);
                try
                {
                    firstBound.countDown();
                    assertTrue(secondBound.await(2, java.util.concurrent.TimeUnit.SECONDS));
                    assertSame(first, server.getExecutingToolCall());
                    server.clearActiveToolCall(first);
                    assertEquals("second", server.getCurrentToolName());
                    assertSame(firstSignal, first.consumeUserSignal());
                    assertNull(first.consumeUserSignal());
                }
                finally { server.unbindToolCall(); }
                return null;
            });
            assertTrue(firstBound.await(2, java.util.concurrent.TimeUnit.SECONDS));
            server.setUserSignal(first, firstSignal);
            server.publishActiveToolCall(second);
            server.setUserSignal(second, secondSignal);
            var newer = workers.submit(() -> {
                server.bindToolCall(second);
                try { assertSame(second, server.getExecutingToolCall()); secondBound.countDown(); }
                finally { server.unbindToolCall(); }
            });
            newer.get(3, java.util.concurrent.TimeUnit.SECONDS);
            older.get(3, java.util.concurrent.TimeUnit.SECONDS);
            assertSame(secondSignal, second.consumeUserSignal());
            assertNull(second.consumeUserSignal());
            server.clearActiveToolCall(second);
            assertNull(server.getCurrentToolName());
            assertNull(server.getExecutingToolCall());
        }
        finally { workers.shutdownNow(); }
    }
}
