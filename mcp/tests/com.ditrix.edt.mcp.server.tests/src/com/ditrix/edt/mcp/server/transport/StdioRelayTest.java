package com.ditrix.edt.mcp.server.transport;

import com.ditrix.edt.mcp.server.tools.*;
import com.ditrix.edt.mcp.server.ipc.*;
import static org.junit.Assert.*;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.*;

import com.ditrix.edt.mcp.server.ToolAnswers;
import com.ditrix.edt.mcp.server.GatedDispatcher;
import com.ditrix.edt.mcp.server.TestFrames;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.JsonRpcResponse;
import com.google.gson.*;

public class StdioRelayTest extends StdioTestSupport
{
    /** Whether a call of this JVM went through a bridge and a listener: see {@link #sendOneCallThroughFirst}. */
    private static boolean warm;

    /** How long the listener's side may take over the first call of a JVM: a bound against a hang only. */
    private static final long FIRST_CALL_MS = 6 * com.ditrix.edt.mcp.server.Poller.PATIENCE_MS;

    @Test public void inlineModernCallAttachesWithoutLegacyHandshakeAndReadsLiveSkills() throws Exception
    {
        var registry = registry();
        var output = new ByteArrayOutputStream();
        tools.replaceAll(List.of(tool("read", NO_PROPERTIES, IMcpTool.ResponseType.MARKDOWN, args -> "inline-ok")));
        String meta = "\"_meta\":{\"io.modelcontextprotocol/protocolVersion\":\"2026-07-28\","
            + "\"io.modelcontextprotocol/clientCapabilities\":{}}";
        try (var listener = TestIpcListeners.open(registry);
             var bridge = new StdioBootstrap(registry, () -> { fail("Unexpected launch"); return null; }, output, catalog()))
        {
            bridge.accept(TestFrames.request("1", "server/discover", "{" + meta.replace("2026", "2099") + "}"));
            bridge.accept(TestFrames.request("2", "tools/call", "{\"name\":\"read\",\"arguments\":{}," + meta + "}"));
            awaitOutput(output, "inline-ok");
            bridge.accept(TestFrames.request("3", "skills/list", "{" + meta + "}"));
            awaitOutput(output, "edt-bsl-code");
            bridge.accept(TestFrames.request("4", "skills/list"));
        }
        var messages = frames(output).stream().map(line -> JsonParser.parseString(line).getAsJsonObject()).toList();
        assertEquals(messages.toString(), 4, messages.size());
        var error = messages.get(0).getAsJsonObject("error");
        assertEquals(-32022, error.get("code").getAsInt());
        assertEquals("2099-07-28", error.getAsJsonObject("data").get("requested").getAsString());
        assertEquals("2026-07-28", error.getAsJsonObject("data").getAsJsonArray("supported").get(0).getAsString());
        assertEquals("complete", messages.get(1).getAsJsonObject("result").get("resultType").getAsString());
        assertEquals(5, messages.get(2).getAsJsonObject("result").getAsJsonArray("skills").size());
        assertEquals(-32602, messages.get(3).getAsJsonObject("error").get("code").getAsInt());
    }

    /**
     * Sends one call through a bridge and a listener before the first test of the class bounds its waits. The first
     * call of a JVM loads and initialises what every later one finds ready - the listener's dispatch, the plugin's
     * preferences that decide whether a tool is enabled, the call history - while the test runtime's platform is still
     * starting; under CPU load that took from one second to more than ten, inside the four seconds of
     * {@link #awaitOutput} in whichever test came first. The listener's side goes first, on a connection of its own
     * and with no timer of the bridge's: while it is cold, an attach outlasts {@code ATTACH_WAIT_MS} and every call
     * through the bridge is refused. Then one call goes through a bridge, again until one is answered with its
     * result. Tried once per JVM: a warm-up that fails fails the test it came before, and still gives the class's
     * tools back and clears the call history.
     */
    @Before public void sendOneCallThroughFirst() throws Exception
    {
        if (warm) { return; }
        warm = true;
        Collection<IMcpTool> found = tools.getAllTools();
        tools.replaceAll(List.of(tool("read", NO_PROPERTIES, IMcpTool.ResponseType.MARKDOWN, arguments -> "warm-up done")));
        try
        {
            var server = com.ditrix.edt.mcp.server.Activator.getDefault() != null
                ? com.ditrix.edt.mcp.server.Activator.getDefault().getMcpServer()
                : new com.ditrix.edt.mcp.server.McpServer();
            BlockingQueue<String> replies = new LinkedBlockingQueue<>();
            try (var connection = new IpcConnection(server,
                new com.ditrix.edt.mcp.server.dispatch.McpProtocolHandler(), replies::add))
            {
                connection.accept(TestFrames.initialize("1")); connection.accept(TestFrames.initialized());
                connection.accept(TestFrames.call("2", "read"));
                com.ditrix.edt.mcp.server.Poller.waitUntil("the listener's side answers its first call", FIRST_CALL_MS,
                    () -> replies.stream().anyMatch(reply -> reply.contains("warm-up done")));
            }
            var registry = registry(); var output = new ByteArrayOutputStream();
            try (var listener = TestIpcListeners.open(registry);
                 var bootstrap = new StdioBootstrap(() -> registry,
                     () -> { fail("A warm host must not start EDT"); return null; }, output, catalog()))
            {
                bootstrap.accept(TestFrames.initialize("1")); bootstrap.accept(TestFrames.initialized());
                for (int id = 2; !frames(output).stream().anyMatch(frame -> frame.contains("warm-up done")); id++)
                {
                    assertTrue("a call reaches the listener within a few attempts: " + frames(output), id < 7);
                    int call = id;
                    bootstrap.accept(TestFrames.call(Integer.toString(call), "read"));
                    com.ditrix.edt.mcp.server.Poller.waitUntil("the answer to the call " + call,
                        () -> frames(output).stream().anyMatch(frame -> answers(frame, call)));
                }
            }
        }
        finally
        {
            tools.replaceAll(found);
            com.ditrix.edt.mcp.server.history.McpCallHistory.getInstance().clear();
        }
    }

    @Test public void bootstrapModeReachesTheAuthenticatedSession() throws Exception
    {
        String payload = "{\"value\":\"" + "full result ".repeat(100) + "\"}";
        IMcpTool tool = tool("read", NO_PROPERTIES, IMcpTool.ResponseType.JSON, arguments -> payload);
        var registry = registry();
        tools.replaceAll(List.of(tool));
        try (var listener = TestIpcListeners.open(registry))
        {
            for (boolean mode : new boolean[] {true, false})
            {
                var output = new ByteArrayOutputStream();
                try (var bootstrap = new StdioBootstrap(() -> registry,
                    () -> { fail("A warm host must not start EDT"); return null; }, output, catalog(), false, mode))
                {
                    bootstrap.accept(TestFrames.initialize("1")); bootstrap.accept(TestFrames.initialized());
                    bootstrap.accept(TestFrames.call("2", "read"));
                    awaitOutput(output, "structuredContent");
                    JsonObject result = null;
                    for (String frame : frames(output))
                    {
                        if (answers(frame, 2)) { result = JsonParser.parseString(frame).getAsJsonObject().getAsJsonObject("result"); }
                    }
                    assertNotNull(result);
                    assertEquals(JsonParser.parseString(payload), result.get("structuredContent"));
                    String text = ToolAnswers.textOf(result);
                    if (mode) { assertEquals(JsonParser.parseString(payload), JsonParser.parseString(text)); }
                    else { assertTrue(text.length() <= 500); assertNotEquals(payload, text); }
                }
            }
        }
    }

    @Test public void aCallCancelledWhileEdtIsBeingAttachedNeverReachesEdt() throws Exception
    {
        List<String> executed = new CopyOnWriteArrayList<>();
        IMcpTool tool = recordingWrite(executed);
        var registry = registry();
        var output = new ByteArrayOutputStream(); JsonObject catalog = catalog(WRITE);
        CountDownLatch attaching = new CountDownLatch(1), attach = new CountDownLatch(1);
        var history = com.ditrix.edt.mcp.server.history.McpCallHistory.getInstance();
        // EDT records a row for every call that reaches it, also for one cancelled before its tool ran.
        history.clear(); history.setRecordingEnabled(true);
        tools.replaceAll(List.of(tool));
        try (var listener = TestIpcListeners.open(registry);
             var bootstrap = new StdioBootstrap(held(registry, attaching, attach),
                 () -> { fail("A warm host must not start EDT"); return null; }, output, catalog);
             var client = new PipedOutputStream(); var stdin = new PipedInputStream(client, 1 << 16))
        {
            // The one thread that reads the client's stdin, as in the bridge's main loop.
            Thread reader = new Thread(() -> {
                try { bootstrap.serve(stdin); }
                catch (IOException e) { /* the pipe closed with the test */ }
            }, "stdio-test-reader");
            reader.setDaemon(true); reader.start();
            send(client, TestFrames.initialize("1")); send(client, TestFrames.initialized());
            // A write, at once its cancellation, and a ping that only a reader not held by the attach answers.
            send(client, write(2)); send(client, TestFrames.cancellation("2"));
            send(client, TestFrames.ping("8"));
            assertTrue("the first call must begin the attach", attaching.await(5, TimeUnit.SECONDS));
            boolean readAhead = com.ditrix.edt.mcp.server.Poller.sees(
                () -> output.toString(StandardCharsets.UTF_8).contains("\"id\":8"), com.ditrix.edt.mcp.server.Poller.PATIENCE_MS);
            attach.countDown();
            awaitOutput(output, "\"id\":8");
            send(client, write(3));
            awaitOutput(output, "\"id\":3");
            assertEquals("a call cancelled before EDT was attached must never run", List.of("3"), executed);
            assertTrue("nor reach EDT at all: " + history.snapshot().size(), history.snapshot().stream()
                .noneMatch(row -> row.getRequestJson() != null && row.getRequestJson().contains("\"n\":\"2\"")));
            assertTrue("the reader read the cancellation while the attach was still pending", readAhead);
            for (String frame : frames(output)) { assertFalse("a cancelled request is never answered: " + frame, answers(frame, 2)); }
        }
    }

    /**
     * A client's bridge whose attach waits for the test, with an EDT listener behind it, past its handshake: every
     * call the client sends meanwhile is parked for the attach. {@link #attaching} says the attach began,
     * {@link #attach} lets it reach EDT.
     */
    private final class ParkedForTheAttach implements AutoCloseable
    {
        final EndpointRegistry registry = registry();
        final ByteArrayOutputStream output = new ByteArrayOutputStream();
        final CountDownLatch attaching = new CountDownLatch(1), attach = new CountDownLatch(1);
        final IpcListener listener;
        final StdioBootstrap bootstrap;

        /** @param server the server EDT's listener hands its calls to; {@code null} for its own */
        ParkedForTheAttach(JsonObject catalog, com.ditrix.edt.mcp.server.McpServer server) throws Exception
        {
            listener = server == null ? TestIpcListeners.open(registry) : new IpcListener(registry, "test", null, server);
            bootstrap = new StdioBootstrap(held(registry, attaching, attach),
                () -> { fail("A warm host must not start EDT"); return null; }, output, catalog);
            bootstrap.accept(TestFrames.initialize("1")); bootstrap.accept(TestFrames.initialized());
        }

        @Override public void close() throws Exception
        {
            attach.countDown();
            try { bootstrap.close(); } finally { listener.close(); }
        }
    }

    /**
     * A client's bridge attached to EDT, past its handshake, with a read tool whose first call runs until
     * {@link #release} and whose later calls answer at once.
     */
    private final class AttachedWithASlowCall implements AutoCloseable
    {
        final EndpointRegistry registry = registry();
        final ByteArrayOutputStream output = new ByteArrayOutputStream();
        final CountDownLatch started = new CountDownLatch(1), release = new CountDownLatch(1);
        final IpcListener listener;
        final StdioBootstrap bootstrap;

        /** @param others the tools EDT has beside the read tool */
        AttachedWithASlowCall(IMcpTool... others) throws Exception
        {
            List<IMcpTool> registered = new ArrayList<>(List.of(others));
            registered.add(slowFirstRead(started, release));
            tools.replaceAll(registered);
            listener = TestIpcListeners.open(registry);
            bootstrap = new StdioBootstrap(registry, () -> { fail("Should attach"); return null; }, output, catalog());
            bootstrap.accept(TestFrames.initialize("1")); bootstrap.accept(TestFrames.initialized());
        }

        /** Sends the slow call under this id and waits until its tool runs. */
        void startSlowCall(String idLiteral) throws Exception
        {
            bootstrap.accept(TestFrames.call(idLiteral, "read"));
            assertTrue("the tool must start", started.await(5, TimeUnit.SECONDS));
        }

        @Override public void close() throws Exception
        {
            release.countDown();
            try { bootstrap.close(); } finally { listener.close(); }
        }
    }

    /**
     * A registry the bridge's attach reaches only once the test lets it: {@code attaching} says it is waiting. It waits
     * longer than any wait of a test on what the attach holds back ({@link GatedDispatcher#RELEASE_TIMEOUT_S}).
     */
    private static StdioBootstrap.RegistryProvider held(EndpointRegistry registry, CountDownLatch attaching,
        CountDownLatch attach)
    {
        return () -> {
            attaching.countDown();
            try { assertTrue(attach.await(GatedDispatcher.RELEASE_TIMEOUT_S, TimeUnit.SECONDS)); }
            catch (InterruptedException e) { throw new IOException(e); }
            return registry;
        };
    }

    @Test public void callsParkedForTheAttachReachEdtInTheOrderTheyArrived() throws Exception
    {
        // EDT registers a call as it reads its frame, so the order of registration is the order of arrival.
        List<String> arrived = new CopyOnWriteArrayList<>();
        var server = new com.ditrix.edt.mcp.server.Hooked();
        server.beforeRegistration = call -> arrived.add(call.getToolName());
        JsonObject catalog = catalog("second");
        catalog.getAsJsonObject("tools").getAsJsonArray("tools")
            .add(JsonParser.parseString("{\"name\":\"first\",\"inputSchema\":{\"type\":\"object\"}}"));
        tools.replaceAll(List.of(tool("second", OBJECT, IMcpTool.ResponseType.JSON, arguments -> "{\"text\":\"second-done\"}"),
            tool("first", OBJECT, IMcpTool.ResponseType.JSON, arguments -> "{\"text\":\"first-done\"}")));
        try (var parked = new ParkedForTheAttach(catalog, server))
        {
            parked.bootstrap.accept(TestFrames.call("2", "second")); parked.bootstrap.accept(TestFrames.call("3", "first"));
            assertTrue("the first call must begin the attach", parked.attaching.await(5, TimeUnit.SECONDS));
            parked.attach.countDown();
            awaitOutput(parked.output, "second-done"); awaitOutput(parked.output, "first-done");
            assertEquals(List.of("second", "first"), arrived);
        }
    }

    @Test public void aRequestIdAlreadyOutstandingIsRefusedWhetherItsCallIsParkedOrSent() throws Exception
    {
        var started = new CountDownLatch(1); var release = new CountDownLatch(1);
        String duplicate = TestFrames.error("5", McpConstants.ERROR_INVALID_REQUEST, McpConstants.REFUSAL_DUPLICATE_ID);
        tools.replaceAll(List.of(slowFirstRead(started, release)));
        try (var parked = new ParkedForTheAttach(catalog(), null))
        {
            var output = parked.output; var bootstrap = parked.bootstrap;
            bootstrap.accept(TestFrames.call("5", "read"));
            assertTrue("the call must begin the attach", parked.attaching.await(5, TimeUnit.SECONDS));
            bootstrap.accept(TestFrames.call("5", "read"));
            // Requests the bridge answers by itself are refused alike: of any method, the answer is the call's.
            bootstrap.accept(TestFrames.ping("5"));
            bootstrap.accept(TestFrames.toolsList("5"));
            bootstrap.accept(TestFrames.initialize("5"));
            bootstrap.accept(TestFrames.request("5", McpConstants.METHOD_INITIALIZED));
            bootstrap.accept(TestFrames.request("5", "resources/list"));
            bootstrap.accept(TestFrames.request("5", McpConstants.METHOD_TOOLS_CALL, "{}"));
            bootstrap.accept(TestFrames.call("5", "unknown"));
            assertEquals("the same id as a call parked for the attach", Collections.nCopies(8, duplicate),
                frames(output).stream().filter(frame -> answers(frame, 5)).toList());
            parked.attach.countDown();
            assertTrue("the parked call is sent and runs", started.await(5, TimeUnit.SECONDS));
            bootstrap.accept(TestFrames.call("5", "read"));
            bootstrap.accept(TestFrames.ping("5"));
            assertEquals("the same id as a call EDT runs", Collections.nCopies(10, duplicate),
                frames(output).stream().filter(frame -> answers(frame, 5)).toList());
            release.countDown();
            awaitOutput(output, "slow-done");
            assertEquals("the one call with that id still answers", 11,
                frames(output).stream().filter(frame -> answers(frame, 5)).count());
        }
        finally { release.countDown(); }
    }

    /** The bridge's answer to a tool call past the bound of a client's outstanding requests: an error result that nothing ran. */
    private static String tooManyOutstanding(int id)
    {
        return JsonRpcResponse.toolRefusal(id, McpConstants.REFUSAL_TOO_MANY_OUTSTANDING + " "
            + McpConstants.NOTHING_RAN_RETRY_IS_SAFE);
    }

    @Test public void theOutstandingBoundCountsTheCallsParkedForTheAttach() throws Exception
    {
        tools.replaceAll(List.of(tool("read", OBJECT, IMcpTool.ResponseType.JSON, arguments -> "{\"text\":\"read-done\"}")));
        try (var parked = new ParkedForTheAttach(catalog(), null))
        {
            var output = parked.output; var bootstrap = parked.bootstrap;
            // As many calls as the bound of this client's outstanding requests wait for the attach.
            int past = 2 + StdioBootstrap.MAX_OUTSTANDING;
            for (int id = 2; id < past; id++) { bootstrap.accept(TestFrames.call(String.valueOf(id), "read")); }
            assertTrue("the first call must begin the attach", parked.attaching.await(5, TimeUnit.SECONDS));
            bootstrap.accept(TestFrames.call(String.valueOf(past), "read"));
            assertEquals("a call refused for the bound is told nothing ran, as HTTP and the proxy tell one they have no room for",
                List.of(tooManyOutstanding(past)), frames(output).stream().filter(frame -> answers(frame, past)).toList());
            parked.attach.countDown();
            assertTrue("every parked call is sent and answered", com.ditrix.edt.mcp.server.Poller.sees(() -> frames(output)
                .stream().filter(frame -> frame.contains("read-done")).count() == StdioBootstrap.MAX_OUTSTANDING, com.ditrix.edt.mcp.server.Poller.PATIENCE_MS));
        }
    }

    @Test public void aParkedCallRefusedForItsWaitIsNotSentWhenTheAttachEndsLater() throws Exception
    {
        List<String> executed = new CopyOnWriteArrayList<>();
        tools.replaceAll(List.of(recordingWrite(executed)));
        try (var parked = new ParkedForTheAttach(catalog(WRITE), null))
        {
            var output = parked.output; var bootstrap = parked.bootstrap;
            bootstrap.accept(write(2));
            assertTrue("the call must begin the attach", parked.attaching.await(5, TimeUnit.SECONDS));
            assertRefusal(output, 2, StartupCoordinator.CONNECTING);
            parked.attach.countDown();
            bootstrap.accept(write(3));
            awaitOutput(output, "\"id\":3,");
            assertEquals("a call refused while it waited must never run", List.of("3"), executed);
            assertEquals("and is answered once", 1, frames(output).stream().filter(frame -> answers(frame, 2)).count());
        }
    }

    @Test public void noCallStaysParkedOnceTheAttachPublishesItsConnection() throws Exception
    {
        CountDownLatch ran = new CountDownLatch(1);
        tools.replaceAll(List.of(tool("read", OBJECT, IMcpTool.ResponseType.JSON,
            arguments -> { ran.countDown(); return "{\"text\":\"read-done\"}"; })));
        var registry = registry();
        CountDownLatch attaching = new CountDownLatch(1), attach = new CountDownLatch(1);
        CountDownLatch announcing = new CountDownLatch(1), announce = new CountDownLatch(1);
        // The client's stdout holds the attach at its tools/list_changed: past the publication, before the attach ends.
        var output = heldAt(McpConstants.METHOD_TOOLS_LIST_CHANGED, announcing, announce);
        CountDownLatch timerHeld = new CountDownLatch(1), timerFree = new CountDownLatch(1);
        try (var listener = TestIpcListeners.open(registry);
             var bootstrap = new StdioBootstrap(held(registry, attaching, attach),
                 () -> { fail("A warm host must not start EDT"); return null; }, output, catalog()))
        {
            // The attach timer is held for the test: the call's own wait cannot end it, so what is parked once the
            // connection is published was left there by the attach.
            ((java.util.concurrent.ScheduledExecutorService)field(bootstrap, "attachTimeouts")).execute(() -> {
                timerHeld.countDown();
                com.ditrix.edt.mcp.server.Poller.quietly(timerFree);
            });
            assertTrue("the test holds the timer", timerHeld.await(5, TimeUnit.SECONDS));
            bootstrap.accept(TestFrames.initialize("1")); bootstrap.accept(TestFrames.initialized());
            bootstrap.accept(TestFrames.call("2", "read"));
            assertTrue("the call must begin the attach", attaching.await(5, TimeUnit.SECONDS));
            attach.countDown();
            assertTrue("the attach publishes its connection", announcing.await(5, TimeUnit.SECONDS));
            var waiting = (java.util.Deque<?>)field(bootstrap, "waiting");
            synchronized (waiting) { assertTrue("no call stays parked once a connection is published", waiting.isEmpty()); }
            assertTrue("the call reached EDT before the attach ended", ran.await(5, TimeUnit.SECONDS));
            announce.countDown(); timerFree.countDown();
            awaitOutput(output, "read-done");
            assertEquals(1, frames(output).stream().filter(frame -> answers(frame, 2)).count());
        }
        finally { attach.countDown(); announce.countDown(); timerFree.countDown(); }
    }

    private static final String WRITE = "test_write";

    private static final String OBJECT = "{\"type\":\"object\"}";

    /** A call of the write tool whose argument {@code n} is its id. */
    private static String write(int id)
    {
        return TestFrames.call(Integer.toString(id), WRITE, "{\"n\":\"" + id + "\"}");
    }

    /** A write tool that records the argument {@code n} of every call it runs. */
    private static IMcpTool recordingWrite(List<String> executed)
    {
        return tool(WRITE, "{\"type\":\"object\",\"properties\":{\"n\":{\"type\":\"string\"}}}",
            IMcpTool.ResponseType.MARKDOWN, arguments -> { executed.add(String.valueOf(arguments.get("n"))); return "committed"; });
    }

    /** A read tool whose first call blocks until released; the later ones answer at once. */
    private static IMcpTool slowFirstRead(CountDownLatch started, CountDownLatch release)
    {
        var calls = new AtomicInteger();
        return tool("read", OBJECT, IMcpTool.ResponseType.JSON, arguments -> {
            if (calls.getAndIncrement() > 0) { return "{\"text\":\"read-done\"}"; }
            started.countDown();
            com.ditrix.edt.mcp.server.Poller.quietly(release, TimeUnit.SECONDS.toMillis(GatedDispatcher.RELEASE_TIMEOUT_S));
            return "{\"text\":\"slow-done\"}";
        });
    }

    private static void send(OutputStream client, String frame) throws IOException
    { JsonFrames.write(client, frame); client.flush(); }

    @Test public void aCancellationThatCarriesAnIdIsAnsweredAndItsSlotGivenBack() throws Exception
    {
        IMcpTool tool = tool("read", NO_PROPERTIES, IMcpTool.ResponseType.MARKDOWN, arguments -> "done");
        var registry = registry(); var output = new ByteArrayOutputStream();
        tools.replaceAll(List.of(tool));
        try (var listener = TestIpcListeners.open(registry);
             var bootstrap = new StdioBootstrap(() -> registry,
                 () -> { fail("A warm host must not start EDT"); return null; }, output, catalog()))
        {
            bootstrap.accept(TestFrames.initialize("1")); bootstrap.accept(TestFrames.initialized());
            bootstrap.accept(TestFrames.call("2", "read"));
            awaitOutput(output, "\"id\":2,");
            // Not a notification: it is answered, or the client keeps waiting for that answer for good.
            bootstrap.accept(TestFrames.request("9", McpConstants.METHOD_CANCELLED, "{\"requestId\":5}"));
            awaitOutput(output, "\"id\":9,");
            assertEquals("a request for a method this server does not have, as on every transport",
                List.of(TestFrames.methodNotFound("9")),
                frames(output).stream().filter(frame -> answers(frame, 9)).toList());
            // Answered, it is not outstanding: its id is free for the next request.
            bootstrap.accept(TestFrames.call("9", "read"));
            com.ditrix.edt.mcp.server.Poller.waitUntil("the next request under that id is answered",
                () -> frames(output).stream().filter(frame -> answers(frame, 9)).count() == 2);
            List<String> nine = frames(output).stream().filter(frame -> answers(frame, 9)).toList();
            assertTrue("the next request under that id runs: " + nine.get(1),
                JsonParser.parseString(nine.get(1)).getAsJsonObject().has("result"));
        }
    }

    @Test public void closingTheBridgeDropsACallStillWaitingForEdt() throws Exception
    {
        List<String> executed = new CopyOnWriteArrayList<>();
        IMcpTool tool = recordingWrite(executed);
        var registry = registry();
        var output = new ByteArrayOutputStream(); JsonObject catalog = catalog(WRITE);
        CountDownLatch attaching = new CountDownLatch(1), attach = new CountDownLatch(1);
        tools.replaceAll(List.of(tool));
        try (var listener = TestIpcListeners.open(registry))
        {
            var bootstrap = new StdioBootstrap(() -> {
                attaching.countDown();
                // The attach goes on after the close, which interrupts its thread: wait regardless.
                for (boolean released = false; !released;)
                {
                    try { released = attach.await(10, TimeUnit.SECONDS) || true; }
                    catch (InterruptedException e) { /* keep waiting for the test */ }
                }
                return registry;
            }, () -> { fail("A warm host must not start EDT"); return null; }, output, catalog);
            bootstrap.accept(TestFrames.initialize("1")); bootstrap.accept(TestFrames.initialized());
            bootstrap.accept(write(2));
            assertTrue("the call must begin the attach", attaching.await(5, TimeUnit.SECONDS));
            bootstrap.close();
            int written = output.size();
            attach.countDown();
            assertFalse("nothing is sent or answered for a call the bridge was closed over",
                com.ditrix.edt.mcp.server.Poller.sees(() -> output.size() != written || !executed.isEmpty(), 1500));
        }
    }

    @Test public void bootstrapRelaysAndNeverReplaysADroppedWrite() throws Exception
    {
        AtomicInteger writes = new AtomicInteger(), starts = new AtomicInteger();
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        CountDownLatch reconnect = new CountDownLatch(1); AtomicInteger attempts = new AtomicInteger();
        IMcpTool tool = tool(WRITE, OBJECT, IMcpTool.ResponseType.MARKDOWN, arguments -> {
            writes.incrementAndGet(); entered.countDown();
            com.ditrix.edt.mcp.server.Poller.quietly(release, TimeUnit.SECONDS.toMillis(GatedDispatcher.RELEASE_TIMEOUT_S));
            return "committed";
        });
        var registry = registry();
        var output = new ByteArrayOutputStream(); JsonObject catalog = catalog(WRITE);
        try
        {
            tools.replaceAll(List.of(tool));
            try (var listener = TestIpcListeners.open(registry);
                 var bootstrap = new StdioBootstrap(() -> {
                     if (attempts.incrementAndGet() == 2)
                     {
                         try { assertTrue(reconnect.await(5, TimeUnit.SECONDS)); }
                         catch (InterruptedException e) { throw new IOException(e); }
                     }
                     return registry;
                 }, () -> { starts.incrementAndGet(); return null; }, output, catalog))
            {
                bootstrap.accept(TestFrames.initialize("1")); bootstrap.accept(TestFrames.initialized());
                bootstrap.accept(TestFrames.call("2", WRITE));
                awaitOutput(output, McpConstants.METHOD_TOOLS_LIST_CHANGED);
                assertTrue("The first warm call must execute without a retry", entered.await(3, TimeUnit.SECONDS));
                assertFalse(output.toString(StandardCharsets.UTF_8).contains(StartupCoordinator.CONNECTING));
                listener.close();
                assertRefusal(output, 2, DROPPED_CALL);
                var metadata = Files.createDirectories(registry.workspace().resolve(".metadata"));
                try (var channel = FileChannel.open(metadata.resolve(".lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                     var lock = channel.lock())
                {
                    bootstrap.accept(TestFrames.call("3", WRITE));
                    assertRefusal(output, 3, McpConstants.DISCONNECTED);
                    reconnect.countDown(); bootstrap.accept(TestFrames.call("4", WRITE));
                    assertRefusal(output, 4, StartupCoordinator.OCCUPIED);
                }
                release.countDown();
                assertEquals(1, writes.get()); assertEquals("Attach does not start a second EDT", 0, starts.get());
            }
        }
        finally { reconnect.countDown(); release.countDown(); }
    }

    @Test public void cancellationIsTranslatedToTheForwardedIdAndTheCallIsNeverAnswered() throws Exception
    {
        var history = com.ditrix.edt.mcp.server.history.McpCallHistory.getInstance();
        // EDT writes an interrupted row for a call it cancelled, at once, while the tool still runs.
        history.clear(); history.setRecordingEnabled(true);
        try (var attached = new AttachedWithASlowCall())
        {
            var output = attached.output; var bootstrap = attached.bootstrap;
            attached.startSlowCall("2");
            bootstrap.accept(TestFrames.cancellation("2"));
            assertTrue("EDT must cancel the call under the id the bridge gave it", com.ditrix.edt.mcp.server.Poller.sees(
                () -> history.snapshot().stream().anyMatch(row -> row.isInterrupted() && "read".equals(row.getToolName())), com.ditrix.edt.mcp.server.Poller.PATIENCE_MS));
            attached.release.countDown();
            bootstrap.accept(TestFrames.call("3", "read"));
            awaitOutput(output, "read-done");
            assertFalse("a cancelled request is never answered: " + output.toString(StandardCharsets.UTF_8),
                com.ditrix.edt.mcp.server.Poller.sees(() -> frames(output).stream().anyMatch(frame -> answers(frame, 2)), 300));
            assertFalse(output.toString(StandardCharsets.UTF_8).contains("slow-done"));
        }
    }

    @Test public void aRequestWhoseParamsAreNotAnObjectIsRefusedUnderItsIdAndTheBridgeStays() throws Exception
    {
        assertAnAttachedBridgeOutlives("{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"tools/call\",\"params\":[]}",
            TestFrames.error("7", McpConstants.ERROR_INVALID_REQUEST, McpConstants.REFUSAL_INVALID_REQUEST));
    }

    @Test public void aNotificationWithADuplicateParamIsRefusedAndTheBridgeStays() throws Exception
    {
        assertAnAttachedBridgeOutlives("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/x\",\"params\":{\"a\":1,\"a\":2}}",
            TestFrames.error("null", McpConstants.ERROR_INVALID_REQUEST, McpConstants.REFUSAL_INVALID_REQUEST));
    }

    @Test public void anInitializedThatCarriesAnIdIsAnUnknownMethodToAnAttachedBridge() throws Exception
    {
        assertAnAttachedBridgeOutlives(TestFrames.request("7", McpConstants.METHOD_INITIALIZED),
            TestFrames.methodNotFound("7"));
    }

    @Test public void aHostShutdownWithANullIdLeavesTheBridgeStanding() throws Exception
    {
        assertAnAttachedBridgeOutlives("{\"jsonrpc\":\"2.0\",\"id\":null,\"method\":\"notifications/host_shutdown\"}", null);
    }

    @Test public void aRequestTooLargeOnceTheBridgeGivesItItsOwnIdIsRefusedUnderItsIdAndTheBridgeStays() throws Exception
    {
        // Within the frame limit as the client sent it; past it only once the bridge's longer id replaces the 7.
        String call = "{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"tools/call\",\"params\":{\"name\":\"read\",\"arguments\":{\"pad\":\"";
        String end = "\"}}}";
        assertAnAttachedBridgeOutlives(call + "a".repeat(McpConstants.FRAME_LIMIT_BYTES - call.length() - end.length()) + end,
            com.ditrix.edt.mcp.server.protocol.jsonrpc.JsonRpcResponse.toolRefusal(new JsonPrimitive(7), McpConstants.NOT_SENT_TOO_LARGE));
        String other = "{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"resources/list\",\"params\":{\"pad\":\"";
        end = "\"}}";
        assertAnAttachedBridgeOutlives(other + "a".repeat(McpConstants.FRAME_LIMIT_BYTES - other.length() - end.length()) + end,
            TestFrames.error("7", McpConstants.ERROR_INVALID_REQUEST, McpConstants.REFUSAL_INVALID_REQUEST));
    }

    @Test public void anAnswerTooLargeOnceItCarriesTheClientsIdDoesNotDisconnectTheBridge() throws Exception
    {
        // The request fits a frame; EDT's answer fits under the bridge's short id, but not under this long one, and
        // neither does any error under it: the frame-limit error goes under a null id, and says the call reached EDT.
        assertAnAttachedBridgeOutlives(TestFrames.call(TestFrames.quoted(
            idFilling(TestFrames.call(TestFrames.quoted(""), "read"))), "read"), frameLimitError("null", SENT));
    }

    @Test public void aRequestThatCanBeNeitherSentNorRefusedUnderItsIdLeavesTheBridgeStanding() throws Exception
    {
        // A raw control character takes one byte; written again, it is escaped into six. The id and the arguments
        // fit a frame as the client sent them; neither the call under the bridge's id nor any answer under the
        // client's id fits one once written again.
        String id = TestFrames.quoted("\u0001".repeat(McpConstants.FRAME_LIMIT_BYTES / 5));
        String call = TestFrames.call(id, "read", "{\"pad\":" + id + "}");
        assertTrue(call.getBytes(StandardCharsets.UTF_8).length < McpConstants.FRAME_LIMIT_BYTES);
        assertAnAttachedBridgeOutlives(call, frameLimitError("null", NOT_SENT));
    }

    @Test public void aPingWhoseAnswerCannotCarryItsIdIsAnsweredUnderANullIdAndTheBridgeStays() throws Exception
    {
        // Answered by the bridge itself, attached or not: the answer under the id, written again, outgrows a frame.
        String ping = TestFrames.ping(TestFrames.quoted("\u0001".repeat(McpConstants.FRAME_LIMIT_BYTES / 5)));
        assertTrue(ping.getBytes(StandardCharsets.UTF_8).length < McpConstants.FRAME_LIMIT_BYTES);
        assertAnAttachedBridgeOutlives(ping, frameLimitError("null", NOT_SENT));
    }

    @Test public void aColdToolListTooLargeForItsIdIsAnsweredByTheFrameLimitErrorAndTheBridgeStays() throws Exception
    {
        // A catalog whose list outweighs the frame-limit error: under this id that error fits a frame, the list not.
        JsonObject catalog = catalog("read" + "d".repeat(200));
        String id = idFilling(frameLimitError(TestFrames.quoted(""), NOT_SENT));
        assertTrue(TestFrames.toolsList(TestFrames.quoted(id)).length() < McpConstants.FRAME_LIMIT_BYTES);
        var output = new ByteArrayOutputStream();
        try (var bootstrap = new StdioBootstrap(registry(), () -> { fail("A tool list does not start EDT"); return null; },
            output, catalog))
        {
            bootstrap.accept(TestFrames.initialize("1")); bootstrap.accept(TestFrames.initialized());
            bootstrap.accept(TestFrames.toolsList(TestFrames.quoted(id)));
            bootstrap.accept(TestFrames.ping("9"));
            List<String> frames = frames(output);
            assertEquals(3, frames.size());
            assertEquals(frameLimitError(TestFrames.quoted(id), NOT_SENT), frames.get(1));
            assertEquals(TestFrames.result("9", "{}"), frames.get(2));
        }
    }

    @Test public void aColdRefusalTooLargeForTheClientsIdKeepsTheIdUntilTheIdItselfLeavesNoRoom() throws Exception
    {
        // Under the first id the frame-limit refusal fits a frame and the refusal itself does not; under the second,
        // the longest the frame-limit error fits under, that refusal does not; under the third, one byte longer, not
        // even that error does, nor under the fourth, the longest one the call itself fits with. A result cannot go
        // under a null id: the refusal form gives way to the error under the id, and only an id that leaves no room
        // for that error loses it.
        String fits = idFilling(frameLimitRefusal("", NOT_SENT));
        String errorFits = idFilling(frameLimitError(TestFrames.quoted(""), NOT_SENT));
        String longest = idFilling(TestFrames.call(TestFrames.quoted(""), "read"));
        assertTrue(JsonRpcResponse.toolRefusal(new JsonPrimitive(fits), StartupCoordinator.OPEN_WORKSPACE)
            .getBytes(StandardCharsets.UTF_8).length > McpConstants.FRAME_LIMIT_BYTES);
        assertTrue(errorFits.length() > fits.length());
        assertTrue(longest.length() > errorFits.length() + 1);
        assertAColdRefusalIs(fits, frameLimitRefusal(fits, NOT_SENT));
        assertAColdRefusalIs(errorFits, frameLimitError(TestFrames.quoted(errorFits), NOT_SENT));
        assertAColdRefusalIs(errorFits + "i", frameLimitError("null", NOT_SENT));
        assertAColdRefusalIs(longest, frameLimitError("null", NOT_SENT));
    }

    /** Sends a call under this id to a bridge that cannot start EDT, and checks the answer the client gets. */
    private void assertAColdRefusalIs(String id, String answer) throws Exception
    {
        var starter = new StartupCoordinator.Starter() {
            public StartupCoordinator.Started start() { fail("Unsupported startup must not run"); return null; }
            public boolean supportsStartup() { return false; }
        };
        var output = new ByteArrayOutputStream();
        try (var bootstrap = new StdioBootstrap(registry(), starter, output, catalog()))
        {
            bootstrap.accept(TestFrames.initialize("1")); bootstrap.accept(TestFrames.initialized());
            bootstrap.accept(TestFrames.call(TestFrames.quoted(id), "read"));
            // Parked calls are settled in arrival order under one monitor: once 3 is answered, the call before it was.
            bootstrap.accept(TestFrames.call("3", "read"));
            assertRefusal(output, 3, StartupCoordinator.OPEN_WORKSPACE);
            List<String> frames = frames(output);
            assertEquals("the initialize, the long call and 3 are each answered", 3, frames.size());
            assertEquals(answer, frames.get(1));
        }
    }

    @Test public void aDisconnectAnswerTooLargeForTheClientsIdIsTheFrameLimitRefusal() throws Exception
    {
        String id = idFilling(frameLimitRefusal("", SENT));
        String answer = frameLimitRefusal(id, SENT);
        try (var attached = new AttachedWithASlowCall())
        {
            attached.startSlowCall(TestFrames.quoted(id));
            attached.listener.close();
            com.ditrix.edt.mcp.server.Poller.waitUntil("the call EDT dropped is answered",
                () -> frames(attached.output).contains(answer));
            assertEquals(1, frames(attached.output).stream().filter(answer::equals).count());
        }
    }

    @Test public void aDisconnectAnswerTheClientIsSlowToTakeDoesNotHoldUpTheNextCall() throws Exception
    {
        CountDownLatch answering = new CountDownLatch(1), take = new CountDownLatch(1);
        // The client's stdout stalls on the answer to the call EDT dropped, so the bridge is still writing it.
        var output = heldAt("\"id\":\"slow\"", answering, take);
        CountDownLatch started = new CountDownLatch(1), release = new CountDownLatch(1);
        tools.replaceAll(List.of(slowFirstRead(started, release)));
        var registry = registry();
        var refuses = new StartupCoordinator.Starter() {
            public StartupCoordinator.Started start() { fail("Unsupported startup must not run"); return null; }
            public boolean supportsStartup() { return false; }
        };
        try (var listener = TestIpcListeners.open(registry);
             var bootstrap = new StdioBootstrap(registry, refuses, output, catalog()))
        {
            bootstrap.accept(TestFrames.initialize("1")); bootstrap.accept(TestFrames.initialized());
            bootstrap.accept(TestFrames.call(TestFrames.quoted("slow"), "read"));
            assertTrue("the tool must start", started.await(5, TimeUnit.SECONDS));
            listener.close();
            assertTrue("the bridge answers the call EDT dropped", answering.await(5, TimeUnit.SECONDS));
            // The next call asks for an attach while that answer is still being written; it is refused in the end, and
            // that refusal too waits for the client - on the thread that writes such answers, not on the reader.
            Thread next = new Thread(() -> {
                try { bootstrap.accept(TestFrames.call("3", "read")); } catch (IOException e) { throw new UncheckedIOException(e); }
            }, "stdio-test-next");
            next.setDaemon(true); next.start();
            assertTrue("a client slow to take one answer does not hold up the bridge's next request",
                com.ditrix.edt.mcp.server.Poller.sees(() -> next.getState() == Thread.State.TERMINATED, 5000));
            take.countDown();
        }
        finally { take.countDown(); release.countDown(); }
    }

    @Test public void aRepeatOfACallEdtDroppedIsRefusedUntilItsAnswerIsWritten() throws Exception
    {
        CountDownLatch stalled = new CountDownLatch(1), take = new CountDownLatch(1);
        var held = new java.util.concurrent.atomic.AtomicReference<String>();
        // The client's stdout stalls on the answer of one of the calls EDT dropped; the other's waits behind it.
        var output = new ByteArrayOutputStream() {
            @Override public void write(byte[] b, int off, int len)
            {
                String frame = new String(b, off, len, StandardCharsets.UTF_8);
                if (frame.contains(McpConstants.DISCONNECTED_NOT_REPLAYED) && held.compareAndSet(null, frame))
                {
                    stalled.countDown();
                    com.ditrix.edt.mcp.server.Poller.quietly(take);
                }
                super.write(b, off, len);
            }
        };
        CountDownLatch started = new CountDownLatch(2), release = new CountDownLatch(1);
        tools.replaceAll(List.of(tool("read", OBJECT, IMcpTool.ResponseType.JSON, arguments -> {
            started.countDown();
            com.ditrix.edt.mcp.server.Poller.quietly(release, TimeUnit.SECONDS.toMillis(GatedDispatcher.RELEASE_TIMEOUT_S));
            return "{\"text\":\"read-done\"}";
        })));
        var registry = registry();
        try (var listener = TestIpcListeners.open(registry);
             var bootstrap = new StdioBootstrap(registry, () -> { fail("Should attach"); return null; }, output, catalog()))
        {
            bootstrap.accept(TestFrames.initialize("1")); bootstrap.accept(TestFrames.initialized());
            bootstrap.accept(TestFrames.call("5", "read")); bootstrap.accept(TestFrames.call("6", "read"));
            assertTrue("both calls run", started.await(com.ditrix.edt.mcp.server.Poller.PATIENCE_MS, TimeUnit.MILLISECONDS));
            listener.close();
            assertTrue("the bridge writes the answer of one dropped call", stalled.await(com.ditrix.edt.mcp.server.Poller.PATIENCE_MS, TimeUnit.MILLISECONDS));
            assertARepeatIsRefusedWhileItsAnswerWaits(bootstrap, output, answers(held.get(), 5) ? 6 : 5, take);
        }
        finally { take.countDown(); release.countDown(); }
    }

    @Test public void aRepeatOfAParkedCallWhoseRefusalIsNotWrittenYetIsRefused() throws Exception
    {
        CountDownLatch stalled = new CountDownLatch(1), take = new CountDownLatch(1);
        // The client's stdout stalls on the answer to the call EDT dropped; the refusal of the parked call waits behind it.
        var output = heldAt("\"id\":\"slow\"", stalled, take);
        CountDownLatch started = new CountDownLatch(1), release = new CountDownLatch(1);
        tools.replaceAll(List.of(slowFirstRead(started, release)));
        var registry = registry();
        var refuses = new StartupCoordinator.Starter() {
            public StartupCoordinator.Started start() { fail("Unsupported startup must not run"); return null; }
            public boolean supportsStartup() { return false; }
        };
        try (var listener = TestIpcListeners.open(registry);
             var bootstrap = new StdioBootstrap(registry, refuses, output, catalog()))
        {
            bootstrap.accept(TestFrames.initialize("1")); bootstrap.accept(TestFrames.initialized());
            bootstrap.accept(TestFrames.call(TestFrames.quoted("slow"), "read"));
            assertTrue("the tool must start", started.await(com.ditrix.edt.mcp.server.Poller.PATIENCE_MS, TimeUnit.MILLISECONDS));
            listener.close();
            assertTrue("the bridge answers the call EDT dropped", stalled.await(com.ditrix.edt.mcp.server.Poller.PATIENCE_MS, TimeUnit.MILLISECONDS));
            // Parked for an attach that cannot begin: refused, by the thread that is held writing.
            bootstrap.accept(TestFrames.call("3", "read"));
            assertARepeatIsRefusedWhileItsAnswerWaits(bootstrap, output, 3, take);
        }
        finally { take.countDown(); release.countDown(); }
    }

    /**
     * Pings under the id of a request whose answer is decided and waits, behind a frame the client does not take, to be
     * written; then lets the client take. The ping must be refused as a repeat: its own answer, {@code {}}, could
     * otherwise reach the client before the request's, which the client would then read as that request's result.
     */
    private static void assertARepeatIsRefusedWhileItsAnswerWaits(StdioBootstrap bootstrap, ByteArrayOutputStream output,
        int id, CountDownLatch take) throws Exception
    {
        var owed = (AtomicInteger)field(bootstrap, "owed");
        com.ditrix.edt.mcp.server.Poller.waitUntil("the answer is decided and waits to be written", () -> owed.get() == 2);
        Thread repeat = new Thread(() -> {
            try { bootstrap.accept(TestFrames.ping(Integer.toString(id))); } catch (IOException e) { throw new UncheckedIOException(e); }
        }, "stdio-test-repeat");
        repeat.setDaemon(true); repeat.start();
        com.ditrix.edt.mcp.server.Poller.waitUntil("the repeat's answer waits for the client", () -> writing(repeat));
        take.countDown();
        com.ditrix.edt.mcp.server.Poller.waitUntil("both answers under the id are written",
            () -> frames(output).stream().filter(frame -> answers(frame, id)).count() == 2);
        String duplicate = TestFrames.error(Integer.toString(id), McpConstants.ERROR_INVALID_REQUEST,
            McpConstants.REFUSAL_DUPLICATE_ID);
        List<String> under = frames(output).stream().filter(frame -> answers(frame, id)).toList();
        assertEquals("the repeat is refused as one, beside the request's own answer: " + under, 1,
            under.stream().filter(duplicate::equals).count());
    }

    /**
     * A repeat of a call's id that looks at the outstanding requests while EDT's answer takes that call out of
     * {@code pending}: the call is counted among the decided before it leaves, and the repeat looks at {@code pending}
     * first, so it sees the id in one of the two and is refused. The repeat's look is held, by a {@code pending} of the
     * test's, until EDT's answer has taken the call out; that answer then waits behind a frame the client does not take.
     */
    @Test public void aRepeatThatLooksWhileEdtsAnswerTakesItsCallOutIsRefused() throws Exception
    {
        CountDownLatch announcing = new CountDownLatch(1), announce = new CountDownLatch(1);
        // The client does not take the attach's tools/list_changed: EDT's answer waits behind it to be written.
        var output = heldAt(McpConstants.METHOD_TOOLS_LIST_CHANGED, announcing, announce);
        var registry = registry();
        CountDownLatch called = new CountDownLatch(1), answer = new CountDownLatch(1);
        FakeEdt.Peer answersWhenTold = socket -> {
            socket.write(TestFrames.result(JsonParser.parseString(socket.read()).getAsJsonObject().get("id").toString(), "{}"));
            for (String frame = socket.read(); frame != null; frame = socket.read())
            {
                if (!frame.contains(McpConstants.METHOD_TOOLS_CALL)) { continue; }
                called.countDown();
                com.ditrix.edt.mcp.server.Poller.quietly(answer);
                socket.write(TestFrames.result(JsonParser.parseString(frame).getAsJsonObject().get("id").toString(),
                    "{\"content\":[]}"));
            }
        };
        Thread[] repeat = new Thread[1];
        CountDownLatch takenOut = new CountDownLatch(1);
        var pending = new ConcurrentHashMap<Object, Object>() {
            @Override public Set<Map.Entry<Object, Object>> entrySet()
            {
                if (Thread.currentThread() == repeat[0] && !isEmpty())
                {
                    // EDT answers the call now; the repeat looks at pending once that answer has taken the call out.
                    answer.countDown();
                    com.ditrix.edt.mcp.server.Poller.quietly(takenOut);
                }
                return super.entrySet();
            }

            @Override public boolean remove(Object key, Object value)
            {
                boolean removed = super.remove(key, value);
                if (removed) { takenOut.countDown(); }
                return removed;
            }
        };
        try (var fake = new FakeEdt(registry, endpoint(registry, "fake", ProcessHandle.current().pid()), answersWhenTold);
             var bootstrap = new StdioBootstrap(() -> registry,
                 () -> { fail("A live endpoint must not start EDT"); return null; }, output, catalog()))
        {
            try
            {
                var field = StdioBootstrap.class.getDeclaredField("pending");
                field.setAccessible(true);
                field.set(bootstrap, pending);
                bootstrap.accept(TestFrames.initialize("1")); bootstrap.accept(TestFrames.initialized());
                bootstrap.accept(TestFrames.call("2", "read"));
                assertTrue("the attach's frame holds the client's writer",
                    announcing.await(com.ditrix.edt.mcp.server.Poller.PATIENCE_MS, TimeUnit.MILLISECONDS));
                assertTrue("EDT has the call", called.await(com.ditrix.edt.mcp.server.Poller.PATIENCE_MS, TimeUnit.MILLISECONDS));
                repeat[0] = new Thread(() -> {
                    try { bootstrap.accept(TestFrames.ping("2")); } catch (IOException e) { throw new UncheckedIOException(e); }
                }, "stdio-test-repeat");
                repeat[0].setDaemon(true); repeat[0].start();
                com.ditrix.edt.mcp.server.Poller.waitUntil("the repeat's answer waits for the client", () -> writing(repeat[0]));
                announce.countDown();
                com.ditrix.edt.mcp.server.Poller.waitUntil("both answers under the id are written",
                    () -> frames(output).stream().filter(frame -> answers(frame, 2)).count() == 2);
                String duplicate = TestFrames.error("2", McpConstants.ERROR_INVALID_REQUEST, McpConstants.REFUSAL_DUPLICATE_ID);
                List<String> under = frames(output).stream().filter(frame -> answers(frame, 2)).toList();
                assertEquals("the repeat is refused as one, beside the call's own answer: " + under, 1,
                    under.stream().filter(duplicate::equals).count());
            }
            finally { announce.countDown(); answer.countDown(); }
        }
    }

    /**
     * A request counted among the decided whose answer fails before its frame is written - here an answer the bridge
     * cannot even measure - gives its id back: a later request under that id is answered, not refused as a repeat for
     * as long as the bridge lives.
     */
    @Test public void anIdWhoseAnswerFailsBeforeItIsWrittenIsFreeAgain() throws Exception
    {
        var output = new ByteArrayOutputStream();
        var registry = registry();
        var refuses = new StartupCoordinator.Starter() {
            public StartupCoordinator.Started start() { fail("Unsupported startup must not run"); return null; }
            public boolean supportsStartup() { return false; }
        };
        try (var bootstrap = new StdioBootstrap(registry, refuses, output, catalog()))
        {
            JsonElement id = new JsonPrimitive(7);
            Class<?> replyType = Class.forName(StdioBootstrap.class.getName() + "$Reply");
            var newReply = replyType.getDeclaredConstructor(JsonElement.class, boolean.class, String.class, String[].class);
            newReply.setAccessible(true);
            Object reply = newReply.newInstance(id, false, McpConstants.NOTHING_RAN, new String[] { null });
            var decide = StdioBootstrap.class.getDeclaredMethod("decide", JsonElement.class);
            var answerLater = StdioBootstrap.class.getDeclaredMethod("answerLater", replyType);
            decide.setAccessible(true); answerLater.setAccessible(true);
            // The null answer deliberately fails in the encoder. Observe that failure on this bridge's
            // single answer worker, before it handles the reply, without changing JVM-wide handlers.
            var failure = new CompletableFuture<Throwable>();
            var answering = (ExecutorService)field(bootstrap, "answering");
            answering.execute(() -> Thread.currentThread().setUncaughtExceptionHandler(
                (thread, thrown) -> failure.complete(thrown)));
            decide.invoke(bootstrap, id);
            answerLater.invoke(bootstrap, reply);
            Throwable thrown = failure.get(com.ditrix.edt.mcp.server.Poller.PATIENCE_MS, TimeUnit.MILLISECONDS);
            assertEquals("the injected null failed before writing", NullPointerException.class, thrown.getClass());
            assertEquals("no answer frame was started", 0, output.size());
            assertEquals("the failed answer is no longer owed", 0, ((AtomicInteger)field(bootstrap, "owed")).get());

            bootstrap.accept(TestFrames.ping("7"));
            awaitOutput(output, "\"id\":7");
            assertEquals("a ping under that id is answered, not refused as a repeat", List.of(TestFrames.result("7", "{}")),
                frames(output).stream().filter(frame -> answers(frame, 7)).toList());
        }
    }

    /** The longest string id that still lets this message - written here with the empty id - fit a frame. */
    private static String idFilling(String withEmptyId)
    {
        return "i".repeat(McpConstants.FRAME_LIMIT_BYTES - withEmptyId.getBytes(StandardCharsets.UTF_8).length);
    }

    /** What a request that never reached EDT is told, when nothing else fits a frame. */
    private static final String NOT_SENT = McpConstants.NOTHING_RAN;

    /** What a tool call sent to EDT is told, when nothing else fits a frame. */
    private static final String SENT = McpConstants.OUTCOME_UNKNOWN_SEE_HISTORY;

    /** What a request of another method sent to EDT is told, when nothing else fits a frame: it runs no tool. */
    private static final String SENT_NO_TOOL = McpConstants.OUTCOME_UNKNOWN_NO_TOOL;

    /** What a tool call EDT had when the connection to it dropped is told. */
    private static final String DROPPED_CALL = McpConstants.DISCONNECTED_NOT_REPLAYED + " " + SENT;

    /** What a request of another method EDT had when the connection to it dropped is told. */
    private static final String DROPPED_REQUEST = McpConstants.DISCONNECTED_NOT_REPLAYED + " " + SENT_NO_TOOL;

    /**
     * The answer a request gets when the one it would get does not fit a frame, under the id as written here.
     *
     * @param outcome {@link #NOT_SENT}, {@link #SENT} or {@link #SENT_NO_TOOL}
     */
    private static String frameLimitError(String idLiteral, String outcome)
    {
        return TestFrames.error(idLiteral, McpConstants.ERROR_INTERNAL, StdioBootstrap.answerTooLarge(outcome));
    }

    /**
     * The answer a tool call gets when the refusal it would get does not fit a frame, under the string id given: the
     * one refusal form, saying so.
     *
     * @param outcome {@link #NOT_SENT} or {@link #SENT}
     */
    private static String frameLimitRefusal(String id, String outcome)
    {
        return JsonRpcResponse.toolRefusal(new JsonPrimitive(id), StdioBootstrap.answerTooLarge(outcome));
    }

    /**
     * What the test's {@link FakeEdt} does past the handshake: it answers the bridge's {@code initialize} and puts every
     * frame the bridge writes after it on {@code received}, in order.
     */
    private static FakeEdt.Peer recording(BlockingQueue<String> received)
    {
        return socket -> {
            socket.write(TestFrames.result(JsonParser.parseString(socket.read()).getAsJsonObject().get("id").toString(), "{}"));
            for (String frame = socket.read(); frame != null; frame = socket.read()) { received.add(frame); }
        };
    }

    /** @return the next frame the bridge wrote to a {@link #recording} EDT */
    private static String next(BlockingQueue<String> received) throws InterruptedException
    {
        String frame = received.poll(5, TimeUnit.SECONDS);
        assertNotNull("EDT is sent the next frame", frame);
        return frame;
    }

    /** @return the bridge's own id of the request in this frame it wrote to EDT */
    private static String keyOf(String frame) { return JsonParser.parseString(frame).getAsJsonObject().get("id").getAsString(); }

    /** A {@link #recording} EDT this test JVM plays, published in this registry. */
    private FakeEdt recordingEdt(EndpointRegistry registry, BlockingQueue<String> received) throws IOException
    {
        return new FakeEdt(registry, endpoint(registry, "fake", ProcessHandle.current().pid()), recording(received));
    }

    @Test public void aRequestOtherThanACallThatEdtDroppedIsAnsweredWithTheNotAttachedCode() throws Exception
    {
        var registry = registry(); BlockingQueue<String> edt = new LinkedBlockingQueue<>();
        // An EDT that takes the client's requests and hangs up once it holds one that is not a call, unanswered.
        FakeEdt.Peer dropsTheRequest = socket -> {
            socket.write(TestFrames.result(JsonParser.parseString(socket.read()).getAsJsonObject().get("id").toString(), "{}"));
            for (String frame = socket.read(); frame != null; frame = socket.read())
            {
                edt.add(frame);
                if (frame.contains(McpConstants.METHOD_RESOURCES_LIST)) { return; }
            }
        };
        var output = new ByteArrayOutputStream();
        try (var fake = new FakeEdt(registry, endpoint(registry, "fake", ProcessHandle.current().pid()), dropsTheRequest);
             var bootstrap = new StdioBootstrap(registry, () -> { fail("A live endpoint must not start EDT"); return null; },
                 output, catalog()))
        {
            bootstrap.accept(TestFrames.initialize("1")); bootstrap.accept(TestFrames.initialized());
            bootstrap.accept(TestFrames.call("2", "read"));
            assertEquals(TestFrames.initialized(), next(edt));
            next(edt);
            bootstrap.accept(TestFrames.request("3", McpConstants.METHOD_RESOURCES_LIST));
            assertRefusal(output, 2, DROPPED_CALL);
            com.ditrix.edt.mcp.server.Poller.waitUntil("the answer to 3", () -> frames(output).stream().anyMatch(frame -> answers(frame, 3)));
            // It runs no tool: nothing of a tool that writes, nor of a history of calls.
            assertEquals(TestFrames.error("3", McpConstants.ERROR_NOT_ATTACHED, DROPPED_REQUEST),
                frames(output).stream().filter(frame -> answers(frame, 3)).findFirst().orElseThrow());
        }
    }

    @Test public void aCallWhoseConnectionDroppedBeforeItWasWrittenIsToldNothingRan() throws Exception
    {
        var registry = registry(); BlockingQueue<String> edt = new LinkedBlockingQueue<>();
        CountDownLatch hangUp = new CountDownLatch(1), holding = new CountDownLatch(1), letGo = new CountDownLatch(1);
        // An EDT that takes the client's first call and hangs up when the test says so, the call unanswered.
        FakeEdt.Peer hangsUp = socket -> {
            socket.write(TestFrames.result(JsonParser.parseString(socket.read()).getAsJsonObject().get("id").toString(), "{}"));
            for (String frame = socket.read(); frame != null; frame = socket.read())
            {
                edt.add(frame);
                if (frame.contains(McpConstants.METHOD_TOOLS_CALL)) { com.ditrix.edt.mcp.server.Poller.quietly(hangUp); return; }
            }
        };
        var output = new ByteArrayOutputStream();
        try (var fake = new FakeEdt(registry, endpoint(registry, "fake", ProcessHandle.current().pid()), hangsUp);
             var bootstrap = new StdioBootstrap(registry, () -> { fail("A live endpoint must not start EDT"); return null; },
                 output, catalog()))
        {
            bootstrap.accept(TestFrames.initialize("1")); bootstrap.accept(TestFrames.initialized());
            bootstrap.accept(TestFrames.call("2", "read"));
            assertEquals(TestFrames.initialized(), next(edt));
            next(edt);
            var connection = (java.util.concurrent.atomic.AtomicReference<?>)field(bootstrap, "connection");
            assertNotNull("the call reached EDT on a published connection", connection.get());
            // The monitor that decides where a request goes is held: the next call has read the connection and waits
            // to send on it.
            var waiting = field(bootstrap, "waiting");
            Thread holder = new Thread(() -> {
                synchronized (waiting) { holding.countDown(); com.ditrix.edt.mcp.server.Poller.quietly(letGo); }
            }, "stdio-test-monitor");
            holder.setDaemon(true); holder.start();
            assertTrue(holding.await(5, TimeUnit.SECONDS));
            Thread third = new Thread(() -> {
                try { bootstrap.accept(TestFrames.call("3", "read")); } catch (IOException e) { throw new UncheckedIOException(e); }
            }, "stdio-test-third");
            third.setDaemon(true); third.start();
            assertTrue("the next call waits to send on the connection it read",
                com.ditrix.edt.mcp.server.Poller.sees(() -> third.getState() == Thread.State.BLOCKED
                    && Arrays.stream(third.getStackTrace()).anyMatch(frame -> frame.getMethodName().equals("forwardInOrder")), 5000));
            // EDT drops the connection meanwhile: the call it holds was sent, and its outcome is unknown.
            hangUp.countDown();
            assertRefusal(output, 2, DROPPED_CALL);
            com.ditrix.edt.mcp.server.Poller.waitUntil("the connection is dropped", () -> connection.get() == null);
            letGo.countDown();
            // The next call was never written to EDT: nothing of it ran.
            assertRefusal(output, 3, McpConstants.DISCONNECTED);
            assertNull("EDT was sent nothing more", edt.poll());
        }
        finally { hangUp.countDown(); letGo.countDown(); }
    }

    @Test public void aCancellationReachesEdtAsItsRequestAndAShortReasonOnly() throws Exception
    {
        String longest = "r".repeat(McpConstants.MAX_RELAYED_REASON_CHARS);
        var registry = registry(); BlockingQueue<String> edt = new LinkedBlockingQueue<>();
        try (var fake = recordingEdt(registry, edt);
             var bootstrap = new StdioBootstrap(registry, () -> { fail("A live endpoint must not start EDT"); return null; },
                 new ByteArrayOutputStream(), catalog()))
        {
            bootstrap.accept(TestFrames.initialize("1")); bootstrap.accept(TestFrames.initialized());
            bootstrap.accept(TestFrames.call("2", "read")); bootstrap.accept(TestFrames.call("3", "read"));
            assertEquals(TestFrames.initialized(), next(edt));
            String two = keyOf(next(edt));
            String three = keyOf(next(edt));
            // Nothing else of the client's message: neither a reason past the bound nor any other member.
            bootstrap.accept(TestFrames.notification(McpConstants.METHOD_CANCELLED,
                "{\"requestId\":2,\"reason\":\"" + longest + "r\",\"extra\":{\"a\":1}}"));
            assertEquals(TestFrames.notification(McpConstants.METHOD_CANCELLED, "{\"requestId\":\"" + two + "\"}"), next(edt));
            bootstrap.accept(TestFrames.notification(McpConstants.METHOD_CANCELLED,
                "{\"requestId\":3,\"reason\":\"" + longest + "\",\"extra\":1}"));
            assertEquals(TestFrames.notification(McpConstants.METHOD_CANCELLED,
                "{\"requestId\":\"" + three + "\",\"reason\":\"" + longest + "\"}"), next(edt));
        }
    }

    @Test public void aCancellationReachesEdtWhileTheClientIsSlowToTakeAnAnswerTheAttachGave() throws Exception
    {
        // Within the frame limit as the client sent it; past it once the bridge's longer id replaces "big": the attach
        // refuses it as it sends the calls parked for it.
        String head = "{\"jsonrpc\":\"2.0\",\"id\":\"big\",\"method\":\"tools/call\",\"params\":{\"name\":\"read\",\"arguments\":{\"pad\":\"";
        String end = "\"}}}";
        String big = head + "a".repeat(McpConstants.FRAME_LIMIT_BYTES - head.length() - end.length()) + end;
        CountDownLatch answering = new CountDownLatch(1), take = new CountDownLatch(1);
        var output = heldAt("\"id\":\"big\"", answering, take);
        var registry = registry(); BlockingQueue<String> edt = new LinkedBlockingQueue<>();
        CountDownLatch attaching = new CountDownLatch(1), attach = new CountDownLatch(1);
        try (var fake = recordingEdt(registry, edt);
             var bootstrap = new StdioBootstrap(held(registry, attaching, attach),
                 () -> { fail("A live endpoint must not start EDT"); return null; }, output, catalog()))
        {
            bootstrap.accept(TestFrames.initialize("1")); bootstrap.accept(TestFrames.initialized());
            bootstrap.accept(TestFrames.call("2", "read")); bootstrap.accept(big);
            assertTrue("the first call must begin the attach", attaching.await(5, TimeUnit.SECONDS));
            attach.countDown();
            assertTrue("the attach refuses the call it cannot send", answering.await(5, TimeUnit.SECONDS));
            assertEquals(TestFrames.initialized(), next(edt));
            String two = keyOf(next(edt));
            // The client has not taken that refusal yet; the reader reads on, and the cancellation of the call EDT has
            // reaches EDT meanwhile. Read on a thread of its own: a reader held up would hold up the test.
            Thread reader = new Thread(() -> {
                try { bootstrap.accept(TestFrames.cancellation("2")); } catch (IOException e) { throw new UncheckedIOException(e); }
            }, "stdio-test-reader");
            reader.setDaemon(true); reader.start();
            assertEquals(TestFrames.notification(McpConstants.METHOD_CANCELLED, "{\"requestId\":\"" + two + "\"}"), next(edt));
            take.countDown();
            String refusal = com.ditrix.edt.mcp.server.protocol.jsonrpc.JsonRpcResponse.toolRefusal(new JsonPrimitive("big"), McpConstants.NOT_SENT_TOO_LARGE);
            com.ditrix.edt.mcp.server.Poller.waitUntil("the client takes the refusal", () -> frames(output).contains(refusal));
            assertFalse("a cancelled request is never answered", frames(output).stream().anyMatch(frame -> answers(frame, 2)));
        }
        finally { attach.countDown(); take.countDown(); }
    }

    @Test public void theAttachTimerGoesOnWhileTheClientIsSlowToTakeTheAnswerItGave() throws Exception
    {
        CountDownLatch answering = new CountDownLatch(1), take = new CountDownLatch(1);
        var output = heldAt("\"id\":2,", answering, take);
        CountDownLatch attaching = new CountDownLatch(1), attach = new CountDownLatch(1);
        try (var bootstrap = new StdioBootstrap(held(registry(), attaching, attach),
            () -> { fail("A warm host must not start EDT"); return null; }, output, catalog()))
        {
            bootstrap.accept(TestFrames.initialize("1")); bootstrap.accept(TestFrames.initialized());
            bootstrap.accept(TestFrames.call("2", "read"));
            assertTrue("the call must begin the attach", attaching.await(5, TimeUnit.SECONDS));
            // The attach never ends here: past its wait the timer refuses the call, and the client does not take that
            // answer yet. Waited for well past the attach wait.
            assertTrue("the timer refuses the call that waited too long", answering.await(10, TimeUnit.SECONDS));
            CountDownLatch ticked = new CountDownLatch(1);
            ((java.util.concurrent.ScheduledExecutorService)field(bootstrap, "attachTimeouts")).execute(ticked::countDown);
            assertTrue("the timer is free for the other deadlines", ticked.await(5, TimeUnit.SECONDS));
            take.countDown();
            assertRefusal(output, 2, StartupCoordinator.CONNECTING);
        }
        finally { attach.countDown(); take.countDown(); }
    }

    @Test public void closingTheBridgeWritesTheAnswersItHandedOverFirst() throws Exception
    {
        CountDownLatch answering = new CountDownLatch(1), take = new CountDownLatch(1);
        var output = heldAt("\"id\":2,", answering, take);
        var refuses = new StartupCoordinator.Starter() {
            public StartupCoordinator.Started start() { fail("Unsupported startup must not run"); return null; }
            public boolean supportsStartup() { return false; }
        };
        var bootstrap = new StdioBootstrap(registry(), refuses, output, catalog());
        try
        {
            bootstrap.accept(TestFrames.initialize("1")); bootstrap.accept(TestFrames.initialized());
            // The refusal of 2 is handed over and held at the client; the refusal of 3 is handed over behind it.
            bootstrap.accept(TestFrames.call("2", "read"));
            assertTrue("the refusal of 2 is being written", answering.await(5, TimeUnit.SECONDS));
            bootstrap.accept(TestFrames.call("3", "read"));
            var waiting = (java.util.Deque<?>)field(bootstrap, "waiting");
            com.ditrix.edt.mcp.server.Poller.waitUntil("3 is settled", () -> { synchronized (waiting) { return waiting.isEmpty(); } });
            // What the client has when close() returns is all it gets: the process ends then.
            var atClose = new java.util.concurrent.atomic.AtomicReference<byte[]>();
            Thread closer = new Thread(() -> { bootstrap.close(); atClose.set(output.toByteArray()); }, "stdio-test-close");
            closer.setDaemon(true); closer.start();
            assertTrue("close() waits, or is done", com.ditrix.edt.mcp.server.Poller.sees(
                () -> closer.getState() != Thread.State.NEW && closer.getState() != Thread.State.RUNNABLE, 5000));
            take.countDown();
            closer.join(com.ditrix.edt.mcp.server.Poller.PATIENCE_MS);
            assertNotNull("close() returned", atClose.get());
            var taken = new ByteArrayOutputStream(); taken.writeBytes(atClose.get());
            assertEquals("every answer handed over before close() reaches the client before it returns",
                List.of(com.ditrix.edt.mcp.server.protocol.jsonrpc.JsonRpcResponse.toolRefusal(new JsonPrimitive(2), StartupCoordinator.OPEN_WORKSPACE),
                    com.ditrix.edt.mcp.server.protocol.jsonrpc.JsonRpcResponse.toolRefusal(new JsonPrimitive(3), StartupCoordinator.OPEN_WORKSPACE)),
                frames(taken).stream().filter(frame -> answers(frame, 2) || answers(frame, 3)).toList());
        }
        finally { take.countDown(); bootstrap.close(); }
    }

    @Test public void aClientThatDoesNotReadItsAnswersHoldsUpItsOwnReaderOnceItsOutstandingAnswersAreOwed() throws Exception
    {
        CountDownLatch answering = new CountDownLatch(1), take = new CountDownLatch(1);
        // The client never takes the refusal of 2, and with it nothing after it.
        var output = heldAt("\"id\":2,", answering, take);
        var refuses = new StartupCoordinator.Starter() {
            public StartupCoordinator.Started start() { fail("Unsupported startup must not run"); return null; }
            public boolean supportsStartup() { return false; }
        };
        var current = new AtomicInteger();
        try (var bootstrap = new StdioBootstrap(registry(), refuses, output, catalog()))
        {
            bootstrap.accept(TestFrames.initialize("1")); bootstrap.accept(TestFrames.initialized());
            bootstrap.accept(TestFrames.call("2", "read"));
            assertTrue("the refusal of 2 is being written", answering.await(5, TimeUnit.SECONDS));
            // The client goes on sending cold calls: each is refused at once, and its refusal waits for the client.
            // The next is sent once the refusal of the last left the parked calls, so the parked calls alone never
            // reach the bound: only the answers owed to the client can.
            var waiting = (java.util.Deque<?>)field(bootstrap, "waiting");
            int last = 2 + 2 * StdioBootstrap.MAX_OUTSTANDING;
            Thread reader = new Thread(() -> {
                try
                {
                    for (int id = 3; id <= last; id++)
                    {
                        current.set(id);
                        bootstrap.accept(TestFrames.call(String.valueOf(id), "read"));
                        com.ditrix.edt.mcp.server.Poller.waitUntil("the call is settled",
                            () -> { synchronized (waiting) { return waiting.isEmpty(); } });
                    }
                }
                catch (IOException e) { throw new UncheckedIOException(e); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }, "stdio-test-reader");
            reader.setDaemon(true); reader.start();
            assertTrue("the reader is held at the client once the answers it owes reach the bound, or ran through",
                com.ditrix.edt.mcp.server.Poller.sees(() -> !reader.isAlive() || writing(reader), com.ditrix.edt.mcp.server.Poller.PATIENCE_MS));
            assertTrue("a client that does not read is held up at its own reader, not given an answer queue without end",
                reader.isAlive());
            assertEquals("held up at the first call past the answers owed", 2 + StdioBootstrap.MAX_OUTSTANDING, current.get());
            take.countDown();
            reader.join(com.ditrix.edt.mcp.server.Poller.PATIENCE_MS);
            assertFalse("the reader goes on once the client reads", reader.isAlive());
            assertEquals("the call that held up the reader is refused for the bound",
                List.of(tooManyOutstanding(2 + StdioBootstrap.MAX_OUTSTANDING)), frames(output).stream()
                    .filter(frame -> answers(frame, 2 + StdioBootstrap.MAX_OUTSTANDING)).toList());
        }
        finally { take.countDown(); }
    }

    @Test public void anAttachThatCannotBeginIsAnsweredWithTheStatusAndTheReaderGoesOn() throws Exception
    {
        var output = new ByteArrayOutputStream();
        try (var bootstrap = new StdioBootstrap(registry(), () -> { fail("No EDT is started in this test"); return null; },
            output, catalog()))
        {
            bootstrap.accept(TestFrames.initialize("1")); bootstrap.accept(TestFrames.initialized());
            // The attach pool takes no attach: the call waits for none, and the reader does not fail.
            ((java.util.concurrent.ExecutorService)field(bootstrap, "worker")).shutdown();
            bootstrap.accept(TestFrames.call("2", "read"));
            assertRefusal(output, 2, StartupCoordinator.CONNECTING);
            bootstrap.accept(TestFrames.ping("3"));
            awaitOutput(output, "\"id\":3,");
        }
    }

    /** Whether a thread waits to write a frame to the client: another thread is writing one the client does not take. */
    private static boolean writing(Thread thread)
    {
        return thread.getState() == Thread.State.BLOCKED && Arrays.stream(thread.getStackTrace())
            .anyMatch(frame -> frame.getClassName().equals(JsonFrames.Writer.class.getName()));
    }

    @Test public void aClientSlowToTakeTheToolListChangeDoesNotHoldUpTheNextAttach() throws Exception
    {
        CountDownLatch announcing = new CountDownLatch(1), announce = new CountDownLatch(1);
        // The client does not take the tools/list_changed of the first attach.
        var output = heldAt(McpConstants.METHOD_TOOLS_LIST_CHANGED, announcing, announce);
        var registry = registry(); BlockingQueue<String> edt = new LinkedBlockingQueue<>();
        var opens = new AtomicInteger();
        var fake = recordingEdt(registry, edt);
        try (var bootstrap = new StdioBootstrap(() -> { opens.incrementAndGet(); return registry; },
            () -> { fail("A live endpoint must not start EDT"); return null; }, output, catalog()))
        {
            bootstrap.accept(TestFrames.initialize("1")); bootstrap.accept(TestFrames.initialized());
            bootstrap.accept(TestFrames.call("2", "read"));
            assertTrue("the attach publishes its connection", announcing.await(5, TimeUnit.SECONDS));
            assertEquals(TestFrames.initialized(), next(edt));
            assertTrue("EDT is sent the call", next(edt).contains("tools/call"));
            // EDT goes away while the client still does not read: the next call asks for a new attach, and gets one.
            fake.close();
            var connection = (java.util.concurrent.atomic.AtomicReference<?>)field(bootstrap, "connection");
            com.ditrix.edt.mcp.server.Poller.waitUntil("the connection is dropped", () -> connection.get() == null);
            bootstrap.accept(TestFrames.call("3", "read"));
            assertTrue("the next call begins an attach of its own",
                com.ditrix.edt.mcp.server.Poller.sees(() -> opens.get() == 2, 5000));
            announce.countDown();
        }
        finally { announce.countDown(); fake.close(); }
    }

    /**
     * The client's stdout, which holds the thread that writes the frame containing {@code marker} until {@code take}:
     * {@code reached} says it is held. Not synchronized: the gate must not hold the stream's monitor, which
     * {@code frames(output)} takes.
     */
    private static ByteArrayOutputStream heldAt(String marker, CountDownLatch reached, CountDownLatch take)
    {
        return new ByteArrayOutputStream() {
            @Override public void write(byte[] b, int off, int len)
            {
                if (new String(b, off, len, StandardCharsets.UTF_8).contains(marker))
                {
                    reached.countDown();
                    com.ditrix.edt.mcp.server.Poller.quietly(take);
                }
                super.write(b, off, len);
            }
        };
    }

    @Test public void anAnswerTooLargeForTheClientsIdIsReplacedByAnErrorUnderThatId() throws Exception
    {
        // EDT's answer cannot be passed on: each request is told what any request of its kind that reached EDT is
        // told then - a tool list runs no tool.
        String passedOn = StdioBootstrap.answerTooLarge(SENT);
        // EDT's answers are larger than the error that replaces them: a long result, a long tool list.
        String big = "big" + "g".repeat(2000);
        IMcpTool bigTool = tool(big, OBJECT, IMcpTool.ResponseType.JSON,
            arguments -> "{\"text\":\"" + "x".repeat(10000) + "\"}");
        String id = "i".repeat(McpConstants.FRAME_LIMIT_BYTES - 3000);
        assertAnAttachedBridgeOutlives(TestFrames.call(TestFrames.quoted(id), big),
            com.ditrix.edt.mcp.server.protocol.jsonrpc.JsonRpcResponse.toolRefusal(new JsonPrimitive(id), passedOn), bigTool);
        id = "i".repeat(McpConstants.FRAME_LIMIT_BYTES - 1000);
        assertAnAttachedBridgeOutlives(TestFrames.toolsList(TestFrames.quoted(id)),
            TestFrames.error(TestFrames.quoted(id), McpConstants.ERROR_INTERNAL, StdioBootstrap.answerTooLarge(SENT_NO_TOOL)),
            bigTool);
    }

    @Test public void aNotificationWithARawCarriageReturnIsRelayedAndTheBridgeStays() throws Exception
    {
        assertAnAttachedBridgeOutlives("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/x\",\"params\":{\"a\":\"x\ry\"}}", null);
    }

    @Test public void aNotificationTooLargeOnceItIsWrittenAgainIsNotRelayedAndTheBridgeStays() throws Exception
    {
        // A raw U+2028 takes three bytes; written again, it is escaped into six: within the limit as the client sent
        // it, past it as the bridge would relay it.
        String notification = TestFrames.notification("notifications/x",
            "{\"a\":\"" + " ".repeat(McpConstants.FRAME_LIMIT_BYTES / 5) + "\"}");
        assertTrue(notification.getBytes(StandardCharsets.UTF_8).length < McpConstants.FRAME_LIMIT_BYTES);
        assertAnAttachedBridgeOutlives(notification, null);
    }

    /**
     * Sends a message EDT refuses or the frame encoder cannot take as it is, while another call runs in EDT: the
     * connection stays, the running call gets its own result, and the message gets its own answer or none.
     *
     * @param offender the message
     * @param answer the bridge's answer to it, or {@code null} for none
     * @param others the tools EDT has beside the running read tool
     */
    private void assertAnAttachedBridgeOutlives(String offender, String answer, IMcpTool... others) throws Exception
    {
        try (var attached = new AttachedWithASlowCall(others))
        {
            var output = attached.output; var bootstrap = attached.bootstrap;
            attached.startSlowCall("2");
            bootstrap.accept(offender);
            // A tool call is answered when its tool ends, on a worker, so an expected answer is awaited itself. EDT
            // answers what it does not run on a worker in arrival order: once this request is answered, whatever
            // EDT said to such an offender was read.
            if (answer != null) { awaitOutput(output, answer.substring(Math.max(0, answer.length() - 200))); }
            bootstrap.accept(TestFrames.toolsList("8"));
            awaitOutput(output, "\"id\":8,");
            attached.release.countDown();
            awaitOutput(output, "slow-done");
            String text = output.toString(StandardCharsets.UTF_8);
            assertFalse("the connection must stay: " + text, text.contains("disconnected"));
            List<String> offenderAnswers = new ArrayList<>();
            for (String frame : frames(output))
            {
                if (answers(frame, 2))
                { assertFalse(frame, JsonParser.parseString(frame).getAsJsonObject().getAsJsonObject("result").has("isError")); }
                // Anything under an id that none of the fixture's own requests (1, 2, 8) has answers the offender.
                if (JsonParser.parseString(frame).getAsJsonObject().has("id") && !answers(frame, 1) && !answers(frame, 2)
                    && !answers(frame, 8)) { offenderAnswers.add(frame); }
            }
            assertEquals(answer == null ? List.of() : List.of(answer), offenderAnswers);
            bootstrap.accept(TestFrames.call("3", "read"));
            awaitOutput(output, "read-done");
        }
    }

    @Test public void anAttachThatFindsAConnectionAlreadyPublishedLeavesItInPlace() throws Exception
    {
        var registry = registry();
        var output = new ByteArrayOutputStream();
        var opens = new AtomicInteger();
        CountDownLatch firstAttach = new CountDownLatch(1), holding = new CountDownLatch(1), letGo = new CountDownLatch(1);
        try
        {
            tools.replaceAll(List.of(tool("read", OBJECT, IMcpTool.ResponseType.JSON, arguments -> "{\"text\":\"read-done\"}")));
            try (var listener = TestIpcListeners.open(registry);
                 var bootstrap = new StdioBootstrap(() -> {
                     if (opens.incrementAndGet() == 1)
                     {
                         try { assertTrue(firstAttach.await(10, TimeUnit.SECONDS)); }
                         catch (InterruptedException e) { throw new IOException(e); }
                     }
                     return registry;
                 }, () -> { fail("A warm host must not start EDT"); return null; }, output, catalog()))
            {
                bootstrap.accept(TestFrames.initialize("1")); bootstrap.accept(TestFrames.initialized());
                // Begins the first attach, which waits in the registry until it is let go.
                bootstrap.accept(TestFrames.call("2", "read"));
                // The bridge's monitor is held, so the next call sees no connection and then waits to ask for an attach.
                Thread holder = new Thread(() -> {
                    synchronized (bootstrap)
                    {
                        holding.countDown();
                        com.ditrix.edt.mcp.server.Poller.quietly(letGo);
                    }
                }, "stdio-test-monitor");
                holder.setDaemon(true); holder.start();
                assertTrue(holding.await(5, TimeUnit.SECONDS));
                Thread second = new Thread(() -> {
                    try { bootstrap.accept(TestFrames.call("3", "read")); } catch (IOException e) { throw new UncheckedIOException(e); }
                }, "stdio-test-second");
                second.setDaemon(true); second.start();
                assertTrue("the second call waits to ask for an attach",
                    com.ditrix.edt.mcp.server.Poller.sees(() -> second.getState() == Thread.State.BLOCKED, 5000));
                firstAttach.countDown();
                awaitOutput(output, "\"id\":2,");
                var attaching = (java.util.concurrent.atomic.AtomicBoolean)field(bootstrap, "attaching");
                var connection = (java.util.concurrent.atomic.AtomicReference<?>)field(bootstrap, "connection");
                assertTrue("the first attach ends", com.ditrix.edt.mcp.server.Poller.sees(() -> !attaching.get(), 5000));
                Object published = connection.get();
                assertNotNull(published);
                letGo.countDown();
                awaitOutput(output, "\"id\":3,");
                assertTrue("the second call runs a second attach to its end",
                    com.ditrix.edt.mcp.server.Poller.sees(() -> opens.get() == 2 && !attaching.get(), 5000));
                assertSame("the connection in use is not replaced by the second attach's socket", published, connection.get());
                bootstrap.accept(TestFrames.call("4", "read"));
                awaitOutput(output, "\"id\":4,");
                assertFalse(output.toString(StandardCharsets.UTF_8), output.toString(StandardCharsets.UTF_8).contains("disconnected"));
            }
        }
        finally { firstAttach.countDown(); letGo.countDown(); }
    }

    private static Object field(StdioBootstrap bootstrap, String name) throws ReflectiveOperationException
    {
        var field = StdioBootstrap.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(bootstrap);
    }

    @Test public void malformedCancellationIdsDoNotStopTheBridge() throws Exception
    {
        try (var attached = new AttachedWithASlowCall())
        {
            var output = attached.output; var bootstrap = attached.bootstrap;
            // The string id "true": a bridge that took the boolean true below for it would cancel this call.
            attached.startSlowCall(TestFrames.quoted("true"));
            // A JSON-RPC id is a string or a number; none of these names a request.
            // 100e2147483647 is a valid number whose BigDecimal scale overflows when its zeros are stripped.
            for (String bad : List.of("null", "[]", "{}", "true", "100e2147483647", "1e2147483649"))
            {
                bootstrap.accept(TestFrames.cancellation(bad));
            }
            attached.release.countDown();
            awaitOutput(output, "slow-done");
            assertTrue("answered under its own string id", output.toString(StandardCharsets.UTF_8).contains("\"id\":\"true\""));
            bootstrap.accept(TestFrames.call("3", "read"));
            awaitOutput(output, "read-done");
        }
    }

    @Test public void relayPreservesLargeAndStringRequestIdsAndCyrillic() throws Exception
    {
        var registry = registry();
        var output = new ByteArrayOutputStream();
        IMcpTool tool = tool("read", OBJECT, IMcpTool.ResponseType.JSON, arguments -> "{\"text\":\"Справочник.Ёж\"}");
        tools.replaceAll(List.of(tool));
        try (var listener = TestIpcListeners.open(registry);
             var bootstrap = new StdioBootstrap(registry, () -> { fail("Should attach"); return null; }, output, catalog()))
        {
            bootstrap.accept(TestFrames.initialize("1")); bootstrap.accept(TestFrames.initialized()); bootstrap.accept(TestFrames.call("2", "read"));
            awaitOutput(output, McpConstants.METHOD_TOOLS_LIST_CHANGED);
            awaitOutput(output, "Справочник.Ёж");
            JsonObject first = null;
            for (String frame : frames(output))
            {
                if (answers(frame, 2)) { first = JsonParser.parseString(frame).getAsJsonObject(); }
            }
            assertNotNull("The first warm call must return its real result", first);
            assertFalse(first.getAsJsonObject("result").has("isError"));
            bootstrap.accept(TestFrames.call("9007199254740993", "read"));
            awaitOutput(output, "9007199254740993");
            bootstrap.accept(TestFrames.call(TestFrames.quoted("client-Ё"), "read"));
            awaitOutput(output, "client-Ё");
            assertTrue(output.toString(StandardCharsets.UTF_8).contains("Справочник.Ёж"));
        }
    }
}
