package com.ditrix.edt.mcp.server.transport;

import com.ditrix.edt.mcp.server.tools.*;
import com.ditrix.edt.mcp.server.protocol.*;
import com.ditrix.edt.mcp.server.ipc.*;
import static org.junit.Assert.*;
import static org.mockito.Mockito.when;

import java.net.*;
import java.nio.channels.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.*;

import com.ditrix.edt.mcp.server.dispatch.ToolInvocation;
import com.ditrix.edt.mcp.server.dispatch.McpProtocolHandler;
import com.ditrix.edt.mcp.server.execution.ToolsChangedListeners;
import com.ditrix.edt.mcp.server.ToolAnswers;
import com.ditrix.edt.mcp.server.GatedDispatcher;
import com.ditrix.edt.mcp.server.execution.ActiveToolCall;
import com.ditrix.edt.mcp.server.ActivatorSwap;
import com.ditrix.edt.mcp.server.host.HeadlessLifetime;
import com.ditrix.edt.mcp.server.Hooked;
import com.ditrix.edt.mcp.server.host.HostKind;
import com.ditrix.edt.mcp.server.McpServer;
import com.ditrix.edt.mcp.server.Poller;
import com.ditrix.edt.mcp.server.TestFrames;
import com.google.gson.*;

public class IpcConnectionTest extends StdioTestSupport
{
    @Test public void anAdmittedRequestRunsWhenShutdownBeginsBeforeProtocolDispatch() throws Exception
    {
        try (var fixture = new DrainFixture())
        {
            fixture.startCall();
            fixture.lifetime.requestShutdown(fixture.drained::countDown);
            assertEquals("the admitted request is still pending", 1, fixture.drained.getCount());

            fixture.finishTool.countDown();
            fixture.dispatch.countDown();
            String response = fixture.frames.poll(5, TimeUnit.SECONDS);
            assertNotNull("the admitted request must answer", response);
            var reply = JsonParser.parseString(response).getAsJsonObject();
            assertEquals(2, reply.get("id").getAsInt());
            assertTrue(response, reply.has("result"));
            assertEquals("ran", reply.getAsJsonObject("result").getAsJsonObject("structuredContent")
                .get("value").getAsString());
            assertTrue("shutdown can finish after delivery", fixture.drained.await(5, TimeUnit.SECONDS));
        }
    }

    @Test public void clientCancellationSuppressesTheResponseOfItsOwnCall() throws Exception
    {
        try (var fixture = new DrainFixture())
        {
            fixture.startCall();
            fixture.dispatch.countDown();
            assertTrue("the tool must start", fixture.executed.await(5, TimeUnit.SECONDS));
            fixture.connection.accept(TestFrames.cancellation("2"));
            assertEquals(ActiveToolCall.Outcome.CANCELLED, fixture.active.get().getOutcome());
            fixture.finishTool.countDown();
            DrainFixture.join(fixture.worker.get());
            assertNull("a cancelled request is never answered", fixture.frames.poll(300, TimeUnit.MILLISECONDS));
        }
    }

    @Test public void aCancellationThatPrecedesItsCallKeepsTheOperationFromStarting() throws Exception
    {
        try (var fixture = new DrainFixture())
        {
            fixture.connection.accept(TestFrames.initialize("1"));
            assertNotNull("initialize must answer", fixture.frames.poll(5, TimeUnit.SECONDS));
            fixture.connection.accept(TestFrames.initialized());
            fixture.connection.accept(TestFrames.cancellation("2"));
            fixture.connection.accept(TestFrames.call("2", DrainFixture.TOOL));
            fixture.dispatch.countDown();
            fixture.finishTool.countDown();
            assertNull("a cancelled request is never answered", fixture.frames.poll(300, TimeUnit.MILLISECONDS));
            assertEquals("the operation must never start", 1, fixture.beforeDispatch.getCount());
            assertEquals(1, fixture.executed.getCount());
            fixture.lifetime.requestShutdown(fixture.drained::countDown);
            assertTrue("both leases of the refused call are back", fixture.drained.await(5, TimeUnit.SECONDS));
        }
    }

    @Test public void initializeOverIpcCarriesTheServerInstructions() throws Exception
    {
        try (var fixture = new DrainFixture())
        {
            fixture.connection.accept(TestFrames.initialize("1"));
            String answer = fixture.frames.poll(5, TimeUnit.SECONDS);
            assertNotNull("initialize must answer", answer);
            assertEquals(McpConstants.SERVER_INSTRUCTIONS, JsonParser.parseString(answer).getAsJsonObject()
                .getAsJsonObject("result").get("instructions").getAsString());
        }
    }

    @Test public void idsBeyondDoublePrecisionNameSeparateCallsAndAreEchoedExactly() throws Exception
    {
        try (var fixture = new DrainFixture())
        {
            fixture.connection.accept(TestFrames.initialize("1"));
            assertNotNull("initialize must answer", fixture.frames.poll(5, TimeUnit.SECONDS));
            fixture.connection.accept(TestFrames.initialized());
            fixture.dispatch.countDown();
            // 2^53 and 2^53 + 1: one and the same double, two different ids. Both are registered when accept returns.
            fixture.connection.accept(TestFrames.call("9007199254740992", DrainFixture.TOOL));
            fixture.connection.accept(TestFrames.call("9007199254740993", DrainFixture.TOOL));
            fixture.connection.accept(TestFrames.cancellation("9007199254740992"));
            fixture.finishTool.countDown();
            String answer = fixture.frames.poll(5, TimeUnit.SECONDS);
            assertNotNull("the call that was not cancelled answers", answer);
            assertTrue("with its id exactly as written: " + answer, answer.contains("\"id\":9007199254740993"));
            assertTrue(answer, JsonParser.parseString(answer).getAsJsonObject().has("result"));
            assertNull("the cancelled call is never answered", fixture.frames.poll(300, TimeUnit.MILLISECONDS));
        }
    }

    @Test public void aDetachedWaiterDoesNotReleaseThePendingExecution() throws Exception
    {
        try (var fixture = new DrainFixture())
        {
            fixture.startCall();
            fixture.lifetime.requestShutdown(fixture.drained::countDown);
            fixture.connection.close();
            assertEquals(ActiveToolCall.Outcome.ABORTED, fixture.active.get().getOutcome());
            assertEquals("shutdown must still wait for the worker", 1, fixture.drained.getCount());

            fixture.dispatch.countDown();
            assertTrue("the detached call still runs", fixture.executed.await(5, TimeUnit.SECONDS));
            assertEquals("shutdown must still wait inside the tool", 1, fixture.drained.getCount());
            fixture.finishTool.countDown();
            assertTrue("the worker releases the final lease", fixture.drained.await(5, TimeUnit.SECONDS));
            assertTrue("a detached peer gets no tool result", fixture.frames.isEmpty());
        }
    }

    @Test public void directProtocolDispatchStillRequiresItsOwnAdmission() throws Exception
    {
        try (var fixture = new DrainFixture())
        {
            fixture.startCall();
            fixture.lifetime.requestShutdown(fixture.drained::countDown);
            // Another request cannot borrow the lease held by the paused IPC worker.
            fixture.finishTool.countDown();
            String response = fixture.dispatcher.processRequest(TestFrames.call("3", DrainFixture.TOOL));
            // Assert the machine-readable payload, not prose that depends on the JVM locale.
            var refused = JsonParser.parseString(response).getAsJsonObject();
            assertNotNull(response, refused.get("result"));
            assertTrue(response, refused.getAsJsonObject("result").get("isError").getAsBoolean());
            assertEquals("unadmitted tool must not run", 1, fixture.executed.getCount());
        }
    }

    @Test public void aDrainingHostRefusesAToolCallWithTheSameResultWhicheverLayerRefuses() throws Exception
    {
        // One refusal, one wire format, whatever the tool's own format, whether the client takes structuredContent, and
        // whether the host still drains a call or has drained already.
        assertADrainingHostRefusesAlike(IMcpTool.ResponseType.JSON, TestFrames.initialize("1"), true);
        assertADrainingHostRefusesAlike(IMcpTool.ResponseType.MARKDOWN, TestFrames.initializeWithoutStructuredContent("1"),
            false);
    }

    /**
     * A draining host refuses a new call "nothing ran", but not under the id of a call still running: there that
     * answer would read as the running call's outcome. The repeat is refused as a repeated id, as when the host admits
     * calls, and the call that holds the id goes on.
     */
    @Test public void aDrainingHostRefusesARepeatOfARunningCallsIdAsARepeatedId() throws Exception
    {
        try (var fixture = new DrainFixture())
        {
            fixture.startCall();
            fixture.lifetime.requestShutdown(fixture.drained::countDown);
            fixture.connection.accept(TestFrames.call("2", DrainFixture.TOOL));
            String refused = fixture.frames.poll(5, TimeUnit.SECONDS);
            assertNotNull("the repeat must be answered", refused);
            assertEquals("a request JSON-RPC does not allow, whether or not the host drains",
                JsonParser.parseString(TestFrames.error("2", McpConstants.ERROR_INVALID_REQUEST,
                    McpConstants.REFUSAL_DUPLICATE_ID)), JsonParser.parseString(refused));
            fixture.dispatch.countDown();
            fixture.finishTool.countDown();
            String result = fixture.frames.poll(5, TimeUnit.SECONDS);
            assertNotNull("the call that holds the id answers", result);
            var reply = JsonParser.parseString(result).getAsJsonObject();
            assertEquals(2, reply.get("id").getAsInt());
            assertEquals("ran", reply.getAsJsonObject("result").getAsJsonObject("structuredContent")
                .get("value").getAsString());
            assertTrue("shutdown finishes after the running call", fixture.drained.await(5, TimeUnit.SECONDS));
        }
    }

    /**
     * The transport refuses at its admission; a direct dispatch is refused by the protocol layer itself.
     *
     * @param callPending whether a call is still running when the host is asked to shut down
     */
    private static void assertADrainingHostRefusesAlike(IMcpTool.ResponseType type, String initialize,
        boolean callPending) throws Exception
    {
        try (var fixture = new DrainFixture(type))
        {
            // The client's capabilities hold on the connection and on the dispatcher's own slot alike.
            if (callPending)
            {
                fixture.startCall(initialize);
            }
            else
            {
                fixture.handshake(initialize);
            }
            fixture.dispatcher.processRequest(initialize);
            var leaseReleasePath = new java.util.concurrent.atomic.AtomicBoolean();
            fixture.lifetime.requestShutdown(() -> {
                leaseReleasePath.set(StackWalker.getInstance().walk(frames -> frames.anyMatch(frame ->
                    frame.getClassName().startsWith(HeadlessLifetime.class.getName() + "$")
                        && frame.getMethodName().equals("close"))));
                fixture.drained.countDown();
            });
            assertTrue(fixture.lifetime.awaitPreDrain(java.time.Duration.ofSeconds(5)));
            if (callPending) { assertEquals(1, fixture.drained.getCount()); }
            else { assertTrue("a host with no call left drains", fixture.drained.await(5, TimeUnit.SECONDS)); }
            fixture.connection.accept(TestFrames.call("4", DrainFixture.TOOL));
            String byTransport = fixture.frames.poll(5, TimeUnit.SECONDS);
            assertNotNull("the transport must answer the refused call", byTransport);
            String byProtocol = fixture.dispatcher.processRequest(TestFrames.call("4", DrainFixture.TOOL));
            assertEquals(type + ": one refusal, one wire format",
                JsonParser.parseString(byProtocol).getAsJsonObject().get("result"),
                JsonParser.parseString(byTransport).getAsJsonObject().get("result"));
            assertEquals(type + ": nothing ran - the one form of a call ended without its tool's result",
                ToolInvocation.shuttingDownResponse(4L), byTransport);
            assertEquals("the tool never ran", 1, fixture.executed.getCount());
            if (callPending) {
                fixture.dispatch.countDown();
                assertTrue("the previously admitted call runs", fixture.executed.await(5, TimeUnit.SECONDS));
                assertEquals("the running call still holds its lease", 1, fixture.drained.getCount());
            }
            fixture.finishTool.countDown();
            assertTrue("the pending call releases the drain", fixture.drained.await(5, TimeUnit.SECONDS));
            if (callPending) { assertTrue("drained ran during lease release", leaseReleasePath.get()); }
        }
    }

    /**
     * An outcome a connection delivers off its reader - a UI signal here - is written however many wait for a client
     * that does not read: more than the connection holds its reader for, and more than the server's delivery queue.
     */
    @Test public void everyOutcomeWaitingForAClientThatDoesNotReadIsWrittenOnceItReads() throws Exception
    {
        var server = new McpServer();
        var connection = new IpcConnection(server, new McpProtocolHandler(), frame -> { });
        try
        {
            CountDownLatch writing = new CountDownLatch(1), reads = new CountDownLatch(1);
            List<String> written = new CopyOnWriteArrayList<>();
            int calls = IpcConnection.UNDELIVERED_OUTCOMES + 1;
            for (int id = 0; id < calls; id++)
            {
                boolean first = id == 0;
                var call = new ActiveToolCall(response -> {
                    if (first)
                    {
                        // The client stops reading at its first answer.
                        writing.countDown();
                        Hooked.holdUntil(reads);
                    }
                    written.add(response);
                }, "tool", (long)id, null); //$NON-NLS-1$
                call.deliveredOn(connection::deliverOutcome);
                assertTrue(server.interruptToolCall(call,
                    new com.ditrix.edt.mcp.server.execution.UserSignal(com.ditrix.edt.mcp.server.execution.UserSignal.SignalType.BACKGROUND, "Return"))); //$NON-NLS-1$
                if (first)
                {
                    assertTrue("the first answer is being written", writing.await(5, TimeUnit.SECONDS)); //$NON-NLS-1$
                }
            }
            reads.countDown();
            Poller.waitUntil("every outcome written", () -> written.size() == calls); //$NON-NLS-1$
        }
        finally { connection.close(); }
    }

    /**
     * The reader starts no tool call while {@link IpcConnection#UNDELIVERED_OUTCOMES} outcomes wait for a client that
     * does not read, and goes on once they are written: the back-pressure that keeps those outcomes bounded.
     */
    @Test public void theReaderHoldsANewCallWhileTheConnectionsOutcomesWaitForTheClient() throws Exception
    {
        var server = new McpServer();
        List<String> frames = new CopyOnWriteArrayList<>();
        var connection = new IpcConnection(server, new McpProtocolHandler(), frames::add);
        try
        {
            connection.accept(TestFrames.initialize("1")); connection.accept(TestFrames.initialized()); //$NON-NLS-1$
            CountDownLatch writing = new CountDownLatch(1), reads = new CountDownLatch(1);
            for (int id = 0; id < IpcConnection.UNDELIVERED_OUTCOMES; id++)
            {
                boolean first = id == 0;
                var call = new ActiveToolCall(response -> {
                    if (first) { writing.countDown(); Hooked.holdUntil(reads); }
                }, "tool", (long)id, null); //$NON-NLS-1$
                call.deliveredOn(connection::deliverOutcome);
                assertTrue(server.interruptToolCall(call,
                    new com.ditrix.edt.mcp.server.execution.UserSignal(com.ditrix.edt.mcp.server.execution.UserSignal.SignalType.BACKGROUND, "Return"))); //$NON-NLS-1$
                if (first) { assertTrue(writing.await(5, TimeUnit.SECONDS)); }
            }
            int before = frames.size();
            AtomicReference<Throwable> failed = new AtomicReference<>();
            Thread reader = new Thread(() -> {
                try { connection.accept(TestFrames.call("9", "no_such_tool")); } //$NON-NLS-1$ //$NON-NLS-2$
                catch (Throwable e) { failed.set(e); }
            }, "test-ipc-reader"); //$NON-NLS-1$
            reader.start();
            Poller.waitUntil("the reader holds the call", () -> reader.getState() == Thread.State.WAITING); //$NON-NLS-1$
            assertEquals("the held call is not answered yet", before, frames.size()); //$NON-NLS-1$
            reads.countDown();
            // The reader goes on once the outcomes are written.
            GatedDispatcher.awaitEnded(List.of(reader));
            assertNull(failed.get());
            Poller.waitUntil("the call is answered", () -> frames.size() > before); //$NON-NLS-1$
        }
        finally { connection.close(); }
    }

    @Test public void closingAConnectionForgetsItsCancellationMarks() throws Exception
    {
        var server = new McpServer();
        var connection = new IpcConnection(server, new McpProtocolHandler(), frame -> { });
        try
        {
            connection.accept(TestFrames.initialize("1")); connection.accept(TestFrames.initialized());
            connection.accept(TestFrames.cancellation("5"));
            assertEquals("a cancellation that precedes its call is remembered", 1, marks(server));
        }
        finally { connection.close(); }
        assertEquals("no frame of a closed connection can arrive to use it", 0, marks(server));
    }

    @Test public void aCallRefusedBecauseItsConnectionClosedEndsLikeOneTheCloseEnded() throws Exception
    {
        var history = com.ditrix.edt.mcp.server.history.McpCallHistory.getInstance();
        CountDownLatch running = new CountDownLatch(1), release = new CountDownLatch(1);
        AtomicReference<IpcConnection> connection = new AtomicReference<>();
        var server = new Hooked();
        // The peer goes away while this call is on its way in: read by the connection, not yet tracked by it.
        server.beforeRegistration = call -> {
            if ("3".equals(String.valueOf(call.getRequestId()))) { connection.get().close(); }
        };
        List<String> frames = new CopyOnWriteArrayList<>();
        try
        {
            history.clear(); history.setRecordingEnabled(true);
            tools.replaceAll(List.of(tool("slow", "{\"type\":\"object\"}", IMcpTool.ResponseType.JSON, arguments -> {
                running.countDown();
                com.ditrix.edt.mcp.server.Poller.quietly(release, TimeUnit.SECONDS.toMillis(GatedDispatcher.RELEASE_TIMEOUT_S));
                return "{\"value\":\"ran\"}";
            })));
            connection.set(new IpcConnection(server, new McpProtocolHandler(), frames::add));
            connection.get().accept(TestFrames.initialize("1")); connection.get().accept(TestFrames.initialized());
            connection.get().accept(TestFrames.call("2", "slow"));
            assertTrue("the first call runs", running.await(5, TimeUnit.SECONDS));
            connection.get().accept(TestFrames.call("3", "slow"));
            var ended = history.snapshot().stream().filter(row -> "slow".equals(row.getToolName())).toList();
            assertEquals("one row each, recorded as their outcome was selected: " + ended, 2, ended.size());
            for (var row : ended)
            {
                assertTrue(row.getRequestJson(), row.isInterrupted());
                assertNull("a closing connection tells nobody anything: " + row.getRequestJson(), row.getResponseJson());
            }
            assertEquals("nothing was written but the initialize answer", 1, frames.size());
        }
        finally
        {
            release.countDown();
            if (connection.get() != null) { connection.get().close(); }
        }
    }

    /** The server's count of early-cancellation marks, which it shows only to its own package. */
    private static int marks(McpServer server) throws ReflectiveOperationException
    {
        var count = McpServer.class.getDeclaredMethod("cancellationMarkCount");
        count.setAccessible(true);
        return (int)count.invoke(server);
    }

    @Test public void onlyAJsonRpc2NotificationCancelsOverIpc() throws Exception
    {
        try (var fixture = new DrainFixture())
        {
            fixture.startCall();
            fixture.dispatch.countDown();
            assertTrue("the tool must start", fixture.executed.await(5, TimeUnit.SECONDS));
            // A request, not a notification: it carries an id, cancels nothing and is answered.
            fixture.connection.accept(TestFrames.request("9", McpConstants.METHOD_CANCELLED, "{\"requestId\":2}"));
            assertEquals("a request for a method this server does not have", TestFrames.methodNotFound("9"),
                fixture.frames.poll(5, TimeUnit.SECONDS));
            // The version as a number, not the string "2.0".
            fixture.connection.accept("{\"jsonrpc\":2.0,\"method\":\"notifications/cancelled\",\"params\":{\"requestId\":2}}");
            String invalid = fixture.frames.poll(5, TimeUnit.SECONDS);
            assertNotNull("a message that is not JSON-RPC 2.0 is answered as invalid", invalid);
            assertTrue(invalid, invalid.contains(String.valueOf(McpConstants.ERROR_INVALID_REQUEST)));
            assertNull("neither message cancelled the call", fixture.active.get().getOutcome());
            fixture.finishTool.countDown();
            String result = fixture.frames.poll(5, TimeUnit.SECONDS);
            assertNotNull("the call answers", result);
            assertEquals(2, JsonParser.parseString(result).getAsJsonObject().get("id").getAsInt());
        }
    }

    @Test public void aNewRequestOnAnOpenPeerDoesNotExtendTheDrain() throws Exception
    {
        var frames = new CopyOnWriteArrayList<String>();
        var drained = new CountDownLatch(1);
        try (var lifetime = new com.ditrix.edt.mcp.server.host.HeadlessLifetime(java.time.Duration.ZERO, () -> { });
             var running = lifetime.tool();
             var connection = new IpcConnection(new com.ditrix.edt.mcp.server.McpServer(),
                 new McpProtocolHandler(), frames::add, null, () -> { }, lifetime))
        {
            connection.accept(TestFrames.initialize("1")); connection.accept(TestFrames.initialized());
            lifetime.requestShutdown(drained::countDown);
            connection.accept(TestFrames.call("2", "test_shutdown"));
            assertEquals(2, frames.size());
            assertEquals(ToolInvocation.shuttingDownResponse(2L), frames.get(1));
            running.close();
            assertTrue(drained.await(5, TimeUnit.SECONDS));
        }
    }

    @Test public void ordinaryBackpressureIsNotTimedOut() throws Exception
    {
        var deadlines = Executors.newSingleThreadScheduledExecutor();
        var detached = new CountDownLatch(1);
        try
        {
            IpcListener.withWriteDeadline(deadlines, 50, () -> false, detached::countDown, () -> {
                try { assertFalse("ordinary backpressure must survive the drain budget",
                    detached.await(200, TimeUnit.MILLISECONDS)); }
                catch (InterruptedException e) { throw new AssertionError(e); }
            });
        }
        finally { deadlines.shutdownNow(); }
    }

    @Test public void aStalledResponseReleasesTheDrainLeaseAfterDetaching() throws Exception
    {
        var deadlines = Executors.newSingleThreadScheduledExecutor();
        var detached = new CountDownLatch(1);
        var drained = new CountDownLatch(1);
        try (var lifetime = new com.ditrix.edt.mcp.server.host.HeadlessLifetime(java.time.Duration.ZERO, () -> { });
             var lease = lifetime.tool())
        {
            IpcListener.withWriteDeadline(deadlines, 100, lifetime::isStopping, detached::countDown, () -> {
                assertEquals(1, drained.getCount());
                try {
                    assertFalse("write already blocked before draining", detached.await(250, TimeUnit.MILLISECONDS));
                    lifetime.requestShutdown(drained::countDown);
                    assertTrue(detached.await(3, TimeUnit.SECONDS));
                }
                catch (InterruptedException e) { throw new AssertionError(e); }
            });
            lease.close();
            assertTrue(drained.await(5, TimeUnit.SECONDS));
        }
        finally { deadlines.shutdownNow(); }
    }

    @Test public void concurrentBridgesDeliverTheirOwnModes() throws Exception
    {
        var preferences = com.ditrix.edt.mcp.server.Activator.getDefault().getPreferenceStore();
        String key = com.ditrix.edt.mcp.server.settings.PreferenceConstants.PREF_PLAIN_TEXT_MODE;
        boolean previous = preferences.getBoolean(key);
        var entered = new CountDownLatch(2);
        String payload = "{\"value\":\"" + "complete result ".repeat(100) + "\"}";
        IMcpTool tool = tool("test_delivery", NO_PROPERTIES, IMcpTool.ResponseType.JSON, arguments -> {
            entered.countDown();
            try { assertTrue(entered.await(3, TimeUnit.SECONDS)); }
            catch (InterruptedException e) { throw new AssertionError(e); }
            return payload;
        });
        try
        {
            preferences.setValue(key, true);
            tools.replaceAll(List.of(tool));
            List<String> a = new CopyOnWriteArrayList<>(), b = new CopyOnWriteArrayList<>();
            var server = new com.ditrix.edt.mcp.server.McpServer();
            var shared = new McpProtocolHandler();
            try (var plain = new IpcConnection(server, shared, a::add, true);
                 var structured = new IpcConnection(server, shared, b::add, false))
            {
                plain.accept(TestFrames.initialize("1")); structured.accept(TestFrames.initialize("2"));
                plain.accept(TestFrames.initialized()); structured.accept(TestFrames.initialized());
                plain.accept(TestFrames.call("3", tool.getName())); structured.accept(TestFrames.call("4", tool.getName()));
                Poller.waitUntil("both connections answered", () -> a.size() >= 2 && b.size() >= 2);
                assertEquals(2, a.size()); assertEquals(2, b.size());
                var text =JsonParser.parseString(a.get(1)).getAsJsonObject().getAsJsonObject("result");
                var json = JsonParser.parseString(b.get(1)).getAsJsonObject().getAsJsonObject("result");
                var expected = JsonParser.parseString(payload);
                assertEquals(expected, text.get("structuredContent"));
                assertEquals(expected, json.get("structuredContent"));
                String full = ToolAnswers.textOf(text);
                assertEquals(expected, JsonParser.parseString(full));
                String digest = ToolAnswers.textOf(json);
                assertTrue(digest.length() <= 500); assertNotEquals(full, digest);
            }
        }
        finally { preferences.setValue(key, previous); }
    }

    @Test public void perConnectionCapabilitiesIdsAndNotificationSinksAreIsolated() throws Exception
    {
        IMcpTool tool = new IMcpTool() {
            public String getName() { return "test_read"; }
            public String getDescription() { return "Test read"; }
            public String getInputSchema() { return NO_PROPERTIES; }
            public String getOutputSchema() { return "{\"type\":\"object\"}"; }
            public ResponseType getResponseType() { return ResponseType.JSON; }
            public String execute(Map<String,String> arguments) { return "{\"value\":\"Привет\"}"; }
        };
        tools.replaceAll(List.of(tool));
        List<String> a = new CopyOnWriteArrayList<>(), b = new CopyOnWriteArrayList<>();
        // Also exercise the explicit-capabilities overload against ONE shared dispatcher.
        var shared = new McpProtocolHandler();
        try (var first = new IpcConnection(new com.ditrix.edt.mcp.server.McpServer(), shared, a::add);
             var second = new IpcConnection(new com.ditrix.edt.mcp.server.McpServer(), shared, b::add))
        {
            first.accept(TestFrames.initializeWithoutStructuredContent("10")); second.accept(TestFrames.initialize("20"));
            first.accept(TestFrames.initialized()); second.accept(TestFrames.initialized());
            first.accept(TestFrames.call("11", "test_read")); second.accept(TestFrames.call("21", "test_read"));
            Poller.waitUntil("both connections answered", () -> a.size() >= 2 && b.size() >= 2);
            assertEquals(2, a.size()); assertEquals(2, b.size());
            var ar =JsonParser.parseString(a.get(1)).getAsJsonObject(); var br = JsonParser.parseString(b.get(1)).getAsJsonObject();
            assertEquals(11, ar.get("id").getAsInt()); assertEquals(21, br.get("id").getAsInt());
            assertFalse(ar.getAsJsonObject("result").has("structuredContent"));
            assertTrue(br.getAsJsonObject("result").has("structuredContent"));
            // The notice is written on the connection's own delivery thread.
            first.toolsChanged(null); Poller.waitUntil("the first client is told", () -> a.size() == 3);
            assertEquals(3, a.size()); assertEquals(2, b.size());
            assertEquals(McpConstants.METHOD_TOOLS_LIST_CHANGED, JsonParser.parseString(a.get(2)).getAsJsonObject().get("method").getAsString());
        }
    }

    private static final String SHUTDOWN = TestFrames.notification(McpConstants.METHOD_HOST_SHUTDOWN);

    /** A tool that stays callable through a refused shutdown and answers with its payload. */
    private static IMcpTool sentinel(String payload)
    {
        return tool("test_shutdown", NO_PROPERTIES, IMcpTool.ResponseType.JSON, arguments -> payload);
    }

    private static final class DrainFixture implements AutoCloseable
    {
        private static final String TOOL = "get_server_status";
        private final String savedApplication = System.getProperty("eclipse.application");
        private ActivatorSwap swap;
        private final McpToolRegistry registry = McpToolRegistry.getInstance();
        final HeadlessLifetime lifetime = new HeadlessLifetime(Duration.ZERO, () -> { });
        final BlockingQueue<String> frames = new LinkedBlockingQueue<>();
        final CountDownLatch beforeDispatch = new CountDownLatch(1);
        final CountDownLatch dispatch = new CountDownLatch(1);
        final CountDownLatch executed = new CountDownLatch(1);
        final CountDownLatch finishTool = new CountDownLatch(1);
        final CountDownLatch drained = new CountDownLatch(1);
        final AtomicReference<ActiveToolCall> active = new AtomicReference<>();
        final AtomicReference<Thread> worker = new AtomicReference<>();
        final McpProtocolHandler dispatcher = new McpProtocolHandler();
        final IpcConnection connection;

        DrainFixture() throws Exception
        {
            this(IMcpTool.ResponseType.JSON);
        }

        /** @param type how the fixture's tool delivers its result */
        DrainFixture(IMcpTool.ResponseType type) throws Exception
        {
            var server = new McpServer() {
                @Override public void publishActiveToolCall(ActiveToolCall call) {
                    super.publishActiveToolCall(call);
                    active.set(call);
                }
                @Override public void bindToolCall(ActiveToolCall call) {
                    super.bindToolCall(call);
                    worker.set(Thread.currentThread());
                    beforeDispatch.countDown();
                    try { assertTrue("test must release dispatch", dispatch.await(GatedDispatcher.RELEASE_TIMEOUT_S, TimeUnit.SECONDS)); }
                    catch (InterruptedException e) { throw new AssertionError(e); }
                }
            };
            connection = new IpcConnection(server, dispatcher, frames::add, false, () -> { }, lifetime);
            System.setProperty("eclipse.application", HostKind.APPLICATION_ID);
            swap = ActivatorSwap.install(activator -> {
                ActivatorSwap.carries(activator, lifetime);
                when(activator.getMcpServer()).thenReturn(server);
            });
            registry.replaceAll(List.of(tool(TOOL, "{\"type\":\"object\"}", type, arguments -> {
                executed.countDown();
                try { assertTrue("test must release tool", finishTool.await(GatedDispatcher.RELEASE_TIMEOUT_S, TimeUnit.SECONDS)); }
                catch (InterruptedException e) { throw new AssertionError(e); }
                return "{\"value\":\"ran\"}";
            })));
        }

        void startCall() throws Exception
        {
            startCall(TestFrames.initialize("1"));
        }

        /** Completes the handshake with {@code initialize} and sends a call that stops before its dispatch. */
        void startCall(String initialize) throws Exception
        {
            handshake(initialize);
            connection.accept(TestFrames.call("2", TOOL));
            assertTrue("worker must reach the gate before dispatch", beforeDispatch.await(5, TimeUnit.SECONDS));
        }

        /** Completes the handshake with {@code initialize}. */
        void handshake(String initialize) throws Exception
        {
            connection.accept(initialize);
            assertNotNull("initialize must answer", frames.poll());
            connection.accept(TestFrames.initialized());
        }

        static void join(Thread thread) throws InterruptedException
        {
            if (thread != null)
            {
                GatedDispatcher.awaitEnded(List.of(thread));
            }
        }

        @Override public void close() throws Exception
        {
            connection.close();
            dispatch.countDown();
            finishTool.countDown();
            try { join(worker.get()); }
            finally
            {
                lifetime.close();
                swap.close();
                if (savedApplication == null) { System.clearProperty("eclipse.application"); }
                else { System.setProperty("eclipse.application", savedApplication); }
            }
        }
    }

    private static void awaitFrames(List<String> frames, int expected) throws Exception
    {
        Poller.waitUntil(expected + " frames written", () -> frames.size() >= expected);
    }

    @Test public void hostShutdownNotificationRunsItsChannelOnceAndNeverReplies() throws Exception
    {
        tools.replaceAll(List.of(sentinel("{\"value\":\"alive\"}")));
        List<String> frames = new CopyOnWriteArrayList<>();
        var server = new com.ditrix.edt.mcp.server.McpServer();
        java.util.concurrent.atomic.AtomicInteger shutdowns = new java.util.concurrent.atomic.AtomicInteger();
        var receipt = new java.util.concurrent.atomic.AtomicReference<java.util.function.Consumer<Boolean>>();
        server.setHostShutdown(completion -> { shutdowns.incrementAndGet(); receipt.set(completion); });
        try (var connection = new IpcConnection(server, new McpProtocolHandler(), frames::add))
        {
            connection.accept(TestFrames.initialize("1")); connection.accept(TestFrames.initialized());
            assertEquals(1, frames.size());
            connection.accept(TestFrames.request("7", McpConstants.METHOD_HOST_SHUTDOWN));
            assertEquals("A request with an id must not stop the host", 0, shutdowns.get());
            awaitFrames(frames, 2);
            assertEquals("An id is answered rather than left waiting", 2, frames.size());
            assertEquals("A notifications/ method with an id is a request for a method that does not exist",
                TestFrames.methodNotFound("7"), frames.get(1));
            connection.accept("{\"jsonrpc\":\"2.0\",\"id\":null,\"method\":\"" + McpConstants.METHOD_HOST_SHUTDOWN + "\"}");
            awaitFrames(frames, 3);
            assertEquals("An explicit null id does not stop the host either", 0, shutdowns.get());
            assertEquals("and the receipt says it keeps running",
                TestFrames.notification(McpConstants.METHOD_HOST_SHUTDOWN_REFUSED), frames.get(2));
            connection.accept(SHUTDOWN);
            awaitFrames(frames, 4);
            assertEquals("The decision is the first thing the host sends", 4, frames.size());
            assertEquals(McpConstants.METHOD_HOST_SHUTDOWN_ACCEPTED,
                JsonParser.parseString(frames.get(3)).getAsJsonObject().get("method").getAsString());
            assertEquals(1, shutdowns.get());
            // A repeat while the host is already stopping must not start a second cycle; it is
            // still answered as accepted, because the process really is going down.
            connection.accept(SHUTDOWN);
            awaitFrames(frames, 5);
            assertEquals("A repeat is not a second closing cycle", 1, shutdowns.get());
            assertEquals(McpConstants.METHOD_HOST_SHUTDOWN_ACCEPTED,
                JsonParser.parseString(frames.get(4)).getAsJsonObject().get("method").getAsString());
            receipt.get().accept(true);
            awaitFrames(frames, 6);
            assertEquals(6, frames.size());
            var message = JsonParser.parseString(frames.get(5)).getAsJsonObject();
            assertFalse(message.has("id"));
            assertEquals(McpConstants.METHOD_HOST_SHUTDOWN_COMPLETE, message.get("method").getAsString());
            assertTrue(message.getAsJsonObject("params").get("success").getAsBoolean());
        }
    }

    /**
     * A client that stopped reading must not hold the shutdown open: the receipt goes through a
     * bounded path, and a sink that cannot take it detaches the peer instead of blocking the close.
     */
    @Test public void aBlockedSinkDetachesThePeerInsteadOfBlockingTheShutdown() throws Exception
    {
        tools.replaceAll(List.of(sentinel("{\"value\":\"alive\"}")));
        var server = new com.ditrix.edt.mcp.server.McpServer();
        var receipt = new java.util.concurrent.atomic.AtomicReference<java.util.function.Consumer<Boolean>>();
        server.setHostShutdown(completion -> receipt.set(completion));
        var detach = new java.util.concurrent.atomic.AtomicInteger();
        var sends = new java.util.concurrent.atomic.AtomicInteger();
        var held = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        // The first frame (the initialize reply) passes; everything after it is stuck, which
        // is what a client that stopped reading looks like from the host side.
        // Frame 1 is the initialize reply, frame 2 the accepted decision; everything after
        // that is stuck, which is what a client that stopped reading looks like from the host.
        java.util.function.Consumer<String> sink = json -> {
            if (sends.incrementAndGet() > 2)
            {
                held.countDown();
                try { release.await(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }
        };
        try (var connection = new IpcConnection(server, new McpProtocolHandler(), sink, false,
            detach::incrementAndGet))
        {
            connection.accept(TestFrames.initialize("1"));
            connection.accept(TestFrames.initialized());
            connection.accept(SHUTDOWN);
            var shutdownThread = new Thread(() -> receipt.get().accept(true));
            shutdownThread.setDaemon(true);
            shutdownThread.start();
            try
            {
                assertTrue("the receipt must reach the blocked sink", held.await(5, TimeUnit.SECONDS));
                // The sink stays blocked for the whole wait: the shutdown path must give up
                // on its own, not because the client was released.
                assertTrue("a blocked receipt must detach the peer", Poller.sees(() -> detach.get() != 0, 15_000));
                assertEquals("a blocked receipt must detach the peer once", 1, detach.get());
                // The shutdown returns while the client is still stuck.
                GatedDispatcher.awaitEnded(List.of(shutdownThread));
            }
            finally { release.countDown(); shutdownThread.join(5000); }
        }
    }

    @Test public void hostShutdownNotificationIsRefusedByAHostWithoutTheChannel() throws Exception
    {
        tools.replaceAll(List.of(sentinel("{\"value\":\"alive\"}")));
        List<String> frames = new CopyOnWriteArrayList<>();
        // The windowed IDE: no channel armed, so the request is refused in the log - and the
        // session is untouched, which is the half that matters to the user.
        var refusals = new java.util.concurrent.atomic.AtomicInteger();
        var refusingServer = new McpServer() {
            @Override public boolean requestHostShutdown(java.util.function.Consumer<Boolean> completion) {
                refusals.incrementAndGet(); return super.requestHostShutdown(completion);
            }
        };
        try (var connection = new IpcConnection(refusingServer, new McpProtocolHandler(), frames::add))
        {
            connection.accept(TestFrames.initialize("1")); connection.accept(TestFrames.initialized());
            connection.accept(SHUTDOWN);
            assertEquals("refusal must reach the server's logging path", 1, refusals.get());
            awaitFrames(frames, 2);
            assertEquals("A refused shutdown is answered", 2, frames.size());
            assertEquals(McpConstants.METHOD_HOST_SHUTDOWN_REFUSED,
                JsonParser.parseString(frames.get(1)).getAsJsonObject().get("method").getAsString());
            connection.accept(TestFrames.call("2", "test_shutdown"));
            awaitFrames(frames, 3);
            assertEquals(3, frames.size());
            var result = JsonParser.parseString(frames.get(2)).getAsJsonObject().getAsJsonObject("result");
            assertEquals("{\"value\":\"alive\"}",
                result.getAsJsonObject("structuredContent").toString());
        }
    }

    @Test public void hostShutdownWaitsForInitializeLikeEveryOtherNotification() throws Exception
    {
        tools.replaceAll(List.of());
        List<String> frames = new CopyOnWriteArrayList<>();
        var server = new com.ditrix.edt.mcp.server.McpServer();
        java.util.concurrent.atomic.AtomicInteger shutdowns = new java.util.concurrent.atomic.AtomicInteger();
        server.setHostShutdown(completion -> shutdowns.incrementAndGet());
        try (var connection = new IpcConnection(server, new McpProtocolHandler(), frames::add))
        {
            connection.accept(TestFrames.initialized());
            connection.accept(SHUTDOWN);
            assertEquals("An uninitialized peer cannot stop the host", 0, shutdowns.get());
            connection.accept(TestFrames.initialize("1")); connection.accept(TestFrames.initialized());
            connection.accept(SHUTDOWN);
            assertEquals(1, shutdowns.get());
            awaitFrames(frames, 2);
            assertEquals(McpConstants.METHOD_HOST_SHUTDOWN_ACCEPTED,
                JsonParser.parseString(frames.get(1)).getAsJsonObject().get("method").getAsString());
        }
    }

    @Test public void actualUdsCarriesHandshakeRequestsAndPushedNotifications() throws Exception
    {
        var registry = registry();
        try (var listener = TestIpcListeners.open(registry);
             var socket = new JsonFrames.Socket(SocketChannel.open(StandardProtocolFamily.UNIX)))
        {
            var endpoint = registry.read(); socket.connect(UnixDomainSocketAddress.of(endpoint.socket()));
            if (PrivatePaths.posix(Path.of(endpoint.socket())))
            { assertEquals(java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"), Files.getPosixFilePermissions(Path.of(endpoint.socket()))); }
            IpcHandshake.client(socket, endpoint);
            socket.write(TestFrames.initialize("101"));
            assertEquals(101, JsonParser.parseString(socket.read()).getAsJsonObject().get("id").getAsInt());
            socket.write(TestFrames.initialized());
            socket.write(TestFrames.toolsList("102"));
            assertEquals(102, JsonParser.parseString(socket.read()).getAsJsonObject().get("id").getAsInt());
            ToolsChangedListeners.notifyChanged(null);
            ExecutorService reader = Executors.newSingleThreadExecutor();
            try
            {
                String notification = reader.submit(socket::read).get(3, TimeUnit.SECONDS);
                assertEquals(McpConstants.METHOD_TOOLS_LIST_CHANGED, JsonParser.parseString(notification).getAsJsonObject().get("method").getAsString());
            }
            finally { reader.shutdownNow(); }
        }
        assertNull(registry.read());
    }
}
