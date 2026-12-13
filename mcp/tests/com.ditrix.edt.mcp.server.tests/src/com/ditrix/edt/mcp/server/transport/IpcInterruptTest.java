package com.ditrix.edt.mcp.server.transport;

import com.ditrix.edt.mcp.server.tools.*;
import com.ditrix.edt.mcp.server.protocol.*;
import com.ditrix.edt.mcp.server.ipc.*;
import com.ditrix.edt.mcp.server.history.*;
import com.ditrix.edt.mcp.server.*;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

import java.net.*;
import java.nio.channels.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.stream.Collectors;

import org.junit.*;

import com.ditrix.edt.mcp.server.dispatch.McpProtocolHandler;
import com.ditrix.edt.mcp.server.execution.ActiveToolCall;
import com.ditrix.edt.mcp.server.execution.UserSignal;
import com.google.gson.*;

/** Real authenticated IPC frames with controlled tool completion; no EDT work is started. */
public class IpcInterruptTest extends StdioTestSupport
{
    private static final String TOOL = "ipc_interrupt_probe";

    @Test public void cancelAnswersWhileToolRunsAndDropsItsLateCompletion() throws Exception
    { assertEarlySignal(UserSignal.SignalType.CANCEL); }

    @Test public void backgroundAnswersWhileToolRunsAndDropsItsLateCompletion() throws Exception
    { assertEarlySignal(UserSignal.SignalType.BACKGROUND); }

    private void assertEarlySignal(UserSignal.SignalType type) throws Exception
    {
        try (Fixture f = new Fixture(); Peer p = f.peer())
        {
            Stage stage = f.stage("blocked"); p.call(71, stage); stage.awaitEntered();
            assertFalse("This fixture has no HTTP listener", f.server.isRunning());
            boolean menuEnabled = f.server.isToolExecuting();
            ActiveToolCall active = f.server.getActiveToolCall();
            assertTrue("The menu signal must be delivered before the tool completes", f.signal(type));
            assertTrue("Signal menu items use isToolExecuting even with HTTP off", menuEnabled);
            assertSignal(p.await(71)); assertEquals(1, stage.finished.getCount());
            assertFalse(stage.interrupted.get());
            var rows = f.history.snapshot().stream().filter(r -> TOOL.equals(r.getToolName())).toList();
            assertEquals(1, rows.size()); assertTrue(rows.get(0).isInterrupted());
            stage.release.countDown(); f.awaitWaiter(active); p.barrier(); p.assertIds(71, "barrier");
            assertFalse(stage.interrupted.get());
            assertEquals(1, f.history.snapshot().stream().filter(r -> TOOL.equals(r.getToolName())).count());
            // The signal ended the delivery long ago; the worker attaches the late outcome when the tool returns.
            Poller.waitUntil("the late outcome on the signal's row", () -> f.history.snapshot().stream()
                .filter(r -> TOOL.equals(r.getToolName())).findFirst().orElseThrow().getBackgroundOutcome() != null);
            assertEquals("success", f.history.snapshot().stream().filter(r -> TOOL.equals(r.getToolName()))
                .findFirst().orElseThrow().getBackgroundOutcome().getStatus());
        }
    }

    @Test public void normalCallReturnsExactlyOneResponse() throws Exception
    {
        try (Fixture f = new Fixture(); Peer p = f.peer())
        {
            Stage stage = f.stage("normal"); p.call(72, stage); stage.awaitEntered();
            stage.release.countDown(); assertNormal(p.await(72), stage);
            p.barrier(); p.assertIds(72, "barrier");
        }
    }

    @Test public void completionBeforeInterruptKeepsItsOnlyNormalResponse() throws Exception
    {
        try (Fixture f = new Fixture(); Peer p = f.peer())
        {
            Stage stage = f.stage("first"); p.call(73, stage); stage.awaitEntered();
            ActiveToolCall active = f.server.getActiveToolCall();
            stage.release.countDown(); assertNormal(p.await(73), stage);
            assertFalse(f.signal(UserSignal.SignalType.CANCEL));
            assertNotNull("The shared executor must register normal calls too", active);
            assertFalse(active.selectSignal(new UserSignal(UserSignal.SignalType.CANCEL, "Late signal")));
            f.awaitWaiter(active); p.barrier(); p.assertIds(73, "barrier");
        }
    }

    @Test public void simultaneousInterruptAndCompletionWriteOneWholeFrame() throws Exception
    {
        try (Fixture f = new Fixture(); Peer p = f.peer())
        {
            for (int attempt = 0; attempt < 8; attempt++)
            {
                Stage stage = f.stage("race-" + attempt); int id = 80 + attempt;
                p.call(id, stage); stage.awaitEntered(); ActiveToolCall active = f.server.getActiveToolCall();
                assertNotNull(active);
                boolean sent = Race.run(() -> f.signal(UserSignal.SignalType.CANCEL),
                    () -> { stage.release.countDown(); return null; }).first();
                JsonObject response = p.await(id);
                if (sent) { assertSignal(response); } else { assertNormal(response, stage); }
                f.awaitWaiter(active);
            }
            p.barrier(); p.assertIds(80, 81, 82, 83, 84, 85, 86, 87, "barrier");
        }
    }

    @Test public void pingIsReadableWhileAToolIsBlocked() throws Exception
    {
        try (Fixture f = new Fixture(); Peer p = f.peer())
        {
            Stage stage = f.stage("ping"); p.call(91, stage); stage.awaitEntered();
            p.barrier(); assertEquals(1, stage.finished.getCount());
            stage.release.countDown(); assertNormal(p.await(91), stage); p.assertIds("barrier", 91);
        }
    }

    @Test public void disconnectDetachesTheWaiterWithoutCancellingOrRepeatingTheTool() throws Exception
    {
        try (Fixture f = new Fixture(); Peer p = f.peer())
        {
            Stage stage = f.stage("disconnect"); p.call(92, stage); stage.awaitEntered();
            ActiveToolCall active = f.server.getActiveToolCall(); p.close();
            assertNotNull("EOF must detach a registered call", active); f.awaitWaiter(active);
            assertNull(f.server.getActiveToolCall()); assertFalse(stage.interrupted.get());
            assertEquals(1, stage.finished.getCount()); assertFalse(f.signal(UserSignal.SignalType.CANCEL));
            stage.release.countDown(); assertTrue(stage.finished.await(3, TimeUnit.SECONDS));
            p.assertIds(); assertEquals(1, stage.invocations.get());
            try (Peer next = f.peer())
            {
                Stage other = f.stage("reconnected"); other.release.countDown(); next.call(92, other);
                assertNormal(next.await(92), other); next.barrier(); next.assertIds(92, "barrier");
                assertEquals(1, stage.invocations.get());
            }
        }
    }

    @Test public void twoConnectionsWithTheSameIdKeepTheNewestCallInterruptible() throws Exception
    {
        try (Fixture f = new Fixture(); Peer first = f.peer(); Peer second = f.peer())
        {
            Stage a = f.stage("older"); first.call(93, a); a.awaitEntered();
            ActiveToolCall older = f.server.getActiveToolCall();
            Stage b = f.stage("newer"); second.call(93, b); b.awaitEntered();
            ActiveToolCall newer = f.server.getActiveToolCall(); assertNotNull(newer);
            a.release.countDown(); assertNormal(first.await(93), a); f.awaitWaiter(older);
            assertSame(newer, f.server.getActiveToolCall()); assertTrue(f.signal(UserSignal.SignalType.BACKGROUND));
            assertSignal(second.await(93)); b.release.countDown(); f.awaitWaiter(newer);
            first.barrier(); second.barrier(); first.assertIds(93, "barrier"); second.assertIds(93, "barrier");
        }
    }

    @Test public void newerCompletionDoesNotRestoreTheOlderInterruptTarget() throws Exception
    {
        try (Fixture f = new Fixture(); Peer first = f.peer(); Peer second = f.peer())
        {
            Stage a = f.stage("older"); first.call(94, a); a.awaitEntered();
            Stage b = f.stage("newer"); second.call(95, b); b.awaitEntered();
            assertNotNull(f.server.getActiveToolCall());
            b.release.countDown(); assertNormal(second.await(95), b);
            assertNull(f.server.getActiveToolCall()); assertFalse(f.signal(UserSignal.SignalType.CANCEL));
            a.release.countDown(); assertNormal(first.await(94), a);
            first.barrier(); second.barrier(); first.assertIds(94, "barrier"); second.assertIds(95, "barrier");
        }
    }

    @Test public void olderDisconnectKeepsTheNewerConnectionsInterruptTarget() throws Exception
    {
        try (Fixture f = new Fixture(); Peer first = f.peer(); Peer second = f.peer())
        {
            Stage a = f.stage("disconnected-older"); first.call(110, a); a.awaitEntered();
            ActiveToolCall older = f.server.getActiveToolCall();
            Stage b = f.stage("connected-newer"); second.call(111, b); b.awaitEntered();
            ActiveToolCall newer = f.server.getActiveToolCall(); assertNotNull(newer);
            first.close(); f.awaitWaiter(older);
            assertSame(newer, f.server.getActiveToolCall()); assertTrue(f.signal(UserSignal.SignalType.CANCEL));
            assertSignal(second.await(111)); a.release.countDown(); b.release.countDown(); f.awaitWaiter(newer);
            second.barrier(); first.assertIds(); second.assertIds(111, "barrier");
            assertFalse(a.interrupted.get()); assertFalse(b.interrupted.get());
        }
    }

    @Test public void overlappingRequestsOnOneConnectionMatchTheirOwnIds() throws Exception
    {
        try (Fixture f = new Fixture(); Peer p = f.peer())
        {
            Stage a = f.stage("slow"); p.call(96, a); a.awaitEntered();
            Stage b = f.stage("fast"); p.call("string-request", b); b.awaitEntered();
            b.release.countDown(); assertNormal(p.await("string-request"), b);
            a.release.countDown(); assertNormal(p.await(96), a); p.barrier(); p.assertIds(96, "string-request", "barrier");
        }
    }

    @Test public void olderHttpCompletionKeepsTheNewerIpcCallInterruptible() throws Exception
    { assertMixedOverlap(true); }

    @Test public void olderIpcCompletionKeepsTheNewerHttpCallInterruptible() throws Exception
    { assertMixedOverlap(false); }

    private void assertMixedOverlap(boolean httpFirst) throws Exception
    {
        try (Fixture f = new Fixture(); Peer p = f.peer())
        {
            Stage a = f.stage("http"); Stage b = f.stage("ipc");
            MockedExchange http = MockedExchange.post(MockedExchange.route(f.server, new McpProtocolHandler()), request(97, a));
            if (httpFirst) { http.start(); a.awaitEntered(); p.call(98, b); b.awaitEntered(); }
            else { p.call(98, b); b.awaitEntered(); http.start(); a.awaitEntered(); }
            ActiveToolCall newest = f.server.getActiveToolCall(); assertNotNull(newest);
            if (httpFirst) { a.release.countDown(); http.awaitAnswer(); assertNormal(http.json(), a); }
            else { b.release.countDown(); assertNormal(p.await(98), b); }
            assertSame(newest, f.server.getActiveToolCall()); assertTrue(f.signal(UserSignal.SignalType.CANCEL));
            if (httpFirst) { assertSignal(p.await(98)); b.release.countDown(); f.awaitWaiter(newest); }
            else { http.awaitAnswer(); assertSignal(http.json()); a.release.countDown(); }
            p.barrier(); p.assertIds(98, "barrier");
            verify(http.exchange, times(1)).sendResponseHeaders(anyInt(), anyLong()); assertEquals(200, http.status());
            assertEquals(97, http.json().get("id").getAsInt());
        }
    }

    private static void assertSignal(JsonObject response)
    { assertTrue(response.getAsJsonObject("result").get("isError").getAsBoolean()); }

    private static void assertNormal(JsonObject response, Stage stage)
    {
        JsonObject result = response.getAsJsonObject("result");
        assertFalse(result.has("isError") && result.get("isError").getAsBoolean());
        assertEquals("finished:" + stage.key, ToolAnswers.textOf(result));
    }

    private static String request(Object id, Stage stage)
    {
        return TestFrames.call(GsonProvider.toJson(id), TOOL, GsonProvider.toJson(Map.of("key", stage.key)));
    }

    private static final class Stage
    {
        final String key; final CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1), finished = new CountDownLatch(1);
        final AtomicBoolean interrupted = new AtomicBoolean(); final AtomicInteger invocations = new AtomicInteger();
        final AtomicReference<Thread> worker = new AtomicReference<>();
        Stage(String key) { this.key = key; }
        void awaitEntered() throws Exception { assertTrue("Tool did not enter: " + key, entered.await(3, TimeUnit.SECONDS)); }
        String execute()
        {
            worker.set(Thread.currentThread()); invocations.incrementAndGet(); entered.countDown();
            try { assertTrue("Tool was not released", release.await(GatedDispatcher.RELEASE_TIMEOUT_S, TimeUnit.SECONDS)); return "finished:" + key; }
            catch (InterruptedException e) { interrupted.set(true); Thread.currentThread().interrupt(); throw new AssertionError(e); }
            finally { finished.countDown(); }
        }
    }

    private static final class TrackingServer extends McpServer
    {
        /** Counted down by the call's own cleanup, which runs once after its outcome was delivered. */
        final Map<ActiveToolCall, CountDownLatch> finished = new ConcurrentHashMap<>();
        @Override public void publishActiveToolCall(ActiveToolCall call)
        { finished.putIfAbsent(call, new CountDownLatch(1)); super.publishActiveToolCall(call); }
        /** How many times each call's cleanup unregistered it: exactly once, whichever outcome won. */
        final Map<ActiveToolCall, AtomicInteger> unregistered = new ConcurrentHashMap<>();
        @Override public void unregisterToolCall(Object session, ActiveToolCall call)
        {
            super.unregisterToolCall(session, call);
            unregistered.computeIfAbsent(call, c -> new AtomicInteger()).incrementAndGet();
            finished.computeIfAbsent(call, c -> new CountDownLatch(1)).countDown();
        }
    }

    private final class Fixture implements AutoCloseable
    {
        final TrackingServer server = new TrackingServer(); final Map<String, Stage> stages = new ConcurrentHashMap<>();
        final McpCallHistory history = McpCallHistory.getInstance();
        final IpcListener listener; final EndpointRegistry.Endpoint endpoint;
        Fixture() throws Exception
        {
            history.clear(); history.setRecordingEnabled(true);
            tools.replaceAll(List.of(tool(TOOL, "{\"type\":\"object\",\"properties\":{\"key\":{\"type\":\"string\"}}}",
                IMcpTool.ResponseType.TEXT, args -> stages.get(args.get("key")).execute())));
            EndpointRegistry registry = registry(); listener = new IpcListener(registry, "test", null, server); endpoint = registry.read();
        }
        Stage stage(String key) { Stage value = new Stage(key); stages.put(key, value); return value; }
        Peer peer() throws Exception { return new Peer(endpoint); }
        boolean signal(UserSignal.SignalType type) { return server.interruptToolCall(new UserSignal(type, "Return control")); }
        void awaitWaiter(ActiveToolCall call) throws Exception
        {
            assertNotNull(call); CountDownLatch done = server.finished.get(call); assertNotNull(done);
            assertTrue("The call must finish its delivery", done.await(3, TimeUnit.SECONDS));
        }
        @Override public void close() throws Exception
        {
            stages.values().forEach(s -> s.release.countDown());
            listener.close();
            for (Stage stage : stages.values())
            {
                if (stage.worker.get() != null) { stage.worker.get().join(3000); assertFalse(stage.worker.get().isAlive()); }
            }
            for (CountDownLatch done : server.finished.values()) { assertTrue(done.await(3, TimeUnit.SECONDS)); }
            for (AtomicInteger count : server.unregistered.values()) { assertEquals("one cleanup per call", 1, count.get()); }
        }
    }

    private static final class Peer implements AutoCloseable
    {
        final JsonFrames.Socket socket = new JsonFrames.Socket(SocketChannel.open(StandardProtocolFamily.UNIX));
        final List<JsonObject> frames = new CopyOnWriteArrayList<>(); final AtomicReference<Throwable> failure = new AtomicReference<>();
        final Thread reader; volatile boolean closing;
        Peer(EndpointRegistry.Endpoint endpoint) throws Exception
        {
            socket.connect(UnixDomainSocketAddress.of(endpoint.socket())); IpcHandshake.client(socket, endpoint);
            reader = new Thread(() -> {
                try
                {
                    String line;
                    while ((line = socket.read()) != null)
                    {
                        JsonObject frame = JsonParser.parseString(line).getAsJsonObject();
                        assertEquals("2.0", frame.get("jsonrpc").getAsString()); assertTrue(frame.has("id"));
                        frames.add(frame);
                    }
                }
                catch (Throwable e) { if (!closing) { failure.set(e); } }
            }, "test-ipc-reader"); reader.setDaemon(true); reader.start();
            socket.write(TestFrames.initialize("0")); await(0); frames.clear(); socket.write(TestFrames.initialized());
        }
        void call(Object id, Stage stage) throws Exception { socket.write(request(id, stage)); }
        JsonObject await(Object id) throws Exception
        {
            JsonElement value = GsonProvider.get().toJsonTree(id); AtomicReference<JsonObject> found = new AtomicReference<>();
            boolean answered = Poller.sees(() -> {
                assertNull("Malformed or broken frame", failure.get());
                frames.stream().filter(frame -> value.equals(frame.get("id"))).findFirst().ifPresent(found::set);
                return found.get() != null;
            }, 3000);
            if (!answered) { throw new AssertionError("No response for id=" + id + "; received=" + frames); }
            return found.get();
        }
        void barrier() throws Exception
        { socket.write(TestFrames.ping(TestFrames.quoted("barrier"))); await("barrier"); }
        void assertIds(Object... ids)
        {
            assertNull(failure.get()); assertEquals(ids.length, frames.size());
            assertEquals(Arrays.stream(ids).map(GsonProvider::toJson)
                .collect(Collectors.groupingBy(v -> v, Collectors.counting())),
                frames.stream().map(frame -> frame.get("id").toString()).collect(Collectors.groupingBy(v -> v, Collectors.counting())));
        }
        @Override public void close() throws Exception
        { closing = true; socket.close(); reader.join(3000); assertFalse(reader.isAlive()); }
    }
}
