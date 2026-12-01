package com.ditrix.edt.mcp.server.transport;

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
import com.ditrix.edt.mcp.server.ipc.*;
import com.ditrix.edt.mcp.server.tools.*;
import com.google.gson.*;

public class StdioRelayTest extends StdioTestSupport
{
    @Test public void bootstrapModeReachesTheAuthenticatedSession() throws Exception
    {
        String payload = "{\"value\":\"" + "full result ".repeat(100) + "\"}";
        IMcpTool tool = tool("read", NO_PROPERTIES, IMcpTool.ResponseType.JSON, arguments -> payload);
        var registry = registry();
        tools.replaceAll(List.of(tool));
        try (var listener = new IpcListener(registry, "test"))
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
        try (var listener = new IpcListener(registry, "test");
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
                () -> output.toString(StandardCharsets.UTF_8).contains("\"id\":8"), 1000);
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
            listener = server == null ? new IpcListener(registry, "test") : new IpcListener(registry, "test", null, server);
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
            listener = new IpcListener(registry, "test");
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

    /** A registry the bridge's attach reaches only once the test lets it: {@code attaching} says it is waiting. */
    private static StdioBootstrap.RegistryProvider held(EndpointRegistry registry, CountDownLatch attaching,
        CountDownLatch attach)
    {
        return () -> {
            attaching.countDown();
            try { assertTrue(attach.await(10, TimeUnit.SECONDS)); }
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
        String duplicate = TestFrames.error("5", McpConstants.ERROR_INVALID_REQUEST, "Duplicate outstanding request id");
        tools.replaceAll(List.of(slowFirstRead(started, release)));
        try (var parked = new ParkedForTheAttach(catalog(), null))
        {
            var output = parked.output; var bootstrap = parked.bootstrap;
            bootstrap.accept(TestFrames.call("5", "read"));
            assertTrue("the call must begin the attach", parked.attaching.await(5, TimeUnit.SECONDS));
            bootstrap.accept(TestFrames.call("5", "read"));
            assertEquals("the same id as a call parked for the attach", List.of(duplicate),
                frames(output).stream().filter(frame -> answers(frame, 5)).toList());
            parked.attach.countDown();
            assertTrue("the parked call is sent and runs", started.await(5, TimeUnit.SECONDS));
            bootstrap.accept(TestFrames.call("5", "read"));
            assertEquals("the same id as a call EDT runs", List.of(duplicate, duplicate),
                frames(output).stream().filter(frame -> answers(frame, 5)).toList());
            release.countDown();
            awaitOutput(output, "slow-done");
            assertEquals("the one call with that id still answers", 3,
                frames(output).stream().filter(frame -> answers(frame, 5)).count());
        }
        finally { release.countDown(); }
    }

    @Test public void theOutstandingBoundCountsTheCallsParkedForTheAttach() throws Exception
    {
        tools.replaceAll(List.of(tool("read", OBJECT, IMcpTool.ResponseType.JSON, arguments -> "{\"text\":\"read-done\"}")));
        try (var parked = new ParkedForTheAttach(catalog(), null))
        {
            var output = parked.output; var bootstrap = parked.bootstrap;
            // 128 calls wait for the attach: the bound of this client's outstanding requests.
            for (int id = 2; id <= 129; id++) { bootstrap.accept(TestFrames.call(String.valueOf(id), "read")); }
            assertTrue("the first call must begin the attach", parked.attaching.await(5, TimeUnit.SECONDS));
            bootstrap.accept(TestFrames.call("130", "read"));
            assertEquals(List.of(TestFrames.error("130", McpConstants.ERROR_TOO_MANY_REQUESTS,
                "Too many outstanding EDT requests")),
                frames(output).stream().filter(frame -> answers(frame, 130)).toList());
            parked.attach.countDown();
            assertTrue("every parked call is sent and answered", com.ditrix.edt.mcp.server.Poller.sees(
                () -> frames(output).stream().filter(frame -> frame.contains("read-done")).count() == 128, 10000));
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
            assertRefusal(output, 2, "EDT is connecting. Retry the same call in about 2 seconds. No tool ran.");
            parked.attach.countDown();
            bootstrap.accept(write(3));
            awaitOutput(output, "\"id\":3,");
            assertEquals("a call refused while it waited must never run", List.of("3"), executed);
            assertEquals("and is answered once", 1, frames(output).stream().filter(frame -> answers(frame, 2)).count());
        }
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
            try { release.await(GatedDispatcher.RELEASE_TIMEOUT_S, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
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
        try (var listener = new IpcListener(registry, "test");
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
        try (var listener = new IpcListener(registry, "test"))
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
            try { release.await(GatedDispatcher.RELEASE_TIMEOUT_S, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            return "committed";
        });
        var registry = registry();
        var output = new ByteArrayOutputStream(); JsonObject catalog = catalog(WRITE);
        try
        {
            tools.replaceAll(List.of(tool));
            try (var listener = new IpcListener(registry, "test");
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
                assertFalse(output.toString(StandardCharsets.UTF_8).contains("EDT is connecting"));
                listener.close();
                awaitOutput(output, "Outcome is unknown");
                assertRefusal(output, 2, "EDT disconnected during the request. Outcome is unknown; a write may have committed. "
                    + "Read back the state before deciding whether to retry. The bootstrap has not replayed the call.");
                var metadata = Files.createDirectories(registry.workspace().resolve(".metadata"));
                try (var channel = FileChannel.open(metadata.resolve(".lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                     var lock = channel.lock())
                {
                    bootstrap.accept(TestFrames.call("3", WRITE));
                    assertRefusal(output, 3, "EDT disconnected. Retry a read to reconnect. This call has not executed.");
                    reconnect.countDown(); bootstrap.accept(TestFrames.call("4", WRITE));
                    assertRefusal(output, 4, "This workspace is already open, but its EDT MCP IPC listener is unavailable. "
                        + "Ask the user to inspect Window > Preferences > MCP Server. This call has not executed.");
                }
                release.countDown();
                assertEquals(1, writes.get()); assertEquals("Attach does not start a second EDT", 0, starts.get());
                assertTrue(output.toString(StandardCharsets.UTF_8).contains("has not replayed"));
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
                () -> history.snapshot().stream().anyMatch(row -> row.isInterrupted() && "read".equals(row.getToolName())), 4000));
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
        assertAnAttachedBridgeOutlives(call + "a".repeat(JsonFrames.MAX_BYTES - call.length() - end.length()) + end,
            StdioBootstrap.toolError(new JsonPrimitive(7), "The bridge could not send this call to EDT: with the bridge's "
                + "own request id its frame exceeds 16 MiB. It was not sent. No tool ran. Send less data in one call."));
        String other = "{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"resources/list\",\"params\":{\"pad\":\"";
        end = "\"}}";
        assertAnAttachedBridgeOutlives(other + "a".repeat(JsonFrames.MAX_BYTES - other.length() - end.length()) + end,
            TestFrames.error("7", McpConstants.ERROR_INVALID_REQUEST, McpConstants.REFUSAL_INVALID_REQUEST));
    }

    @Test public void anAnswerTooLargeOnceItCarriesTheClientsIdDoesNotDisconnectTheBridge() throws Throwable
    {
        // The request fits a frame; EDT's answer fits under the bridge's short id, but not under this long one, and
        // neither does the error that would replace it: the request stays unanswered, and the bridge says so.
        String call = "{\"jsonrpc\":\"2.0\",\"id\":\"";
        String end = "\",\"method\":\"tools/call\",\"params\":{\"name\":\"read\",\"arguments\":{}}}";
        assertSaysItStaysUnanswered(() -> assertAnAttachedBridgeOutlives(
            call + "i".repeat(JsonFrames.MAX_BYTES - call.length() - end.length()) + end, null));
    }

    @Test public void aRequestThatCanBeNeitherSentNorRefusedUnderItsIdLeavesTheBridgeStanding() throws Throwable
    {
        // A raw control character takes one byte; written again, it is escaped into six. The id and the arguments
        // fit a frame as the client sent them; neither the call under the bridge's id nor its refusal under the
        // client's id fits one once written again.
        String id = TestFrames.quoted("\u0001".repeat(JsonFrames.MAX_BYTES / 5));
        String call = TestFrames.call(id, "read", "{\"pad\":" + id + "}");
        assertTrue(call.getBytes(StandardCharsets.UTF_8).length < JsonFrames.MAX_BYTES);
        assertSaysItStaysUnanswered(() -> assertAnAttachedBridgeOutlives(call, null));
    }

    /** Runs {@code body}, which leaves one request unanswered, and checks what the bridge wrote to stderr meanwhile. */
    private static void assertSaysItStaysUnanswered(org.junit.function.ThrowingRunnable body) throws Throwable
    {
        PrintStream stderr = System.err;
        ByteArrayOutputStream said = new ByteArrayOutputStream();
        System.setErr(new PrintStream(said, true, StandardCharsets.UTF_8));
        try { body.run(); }
        finally { System.setErr(stderr); }
        String line = said.toString(StandardCharsets.UTF_8);
        assertTrue("the bridge says why a request stays unanswered: " + line, line.contains(
            "EDT MCP bridge: a request stays unanswered: its id alone is too large for a frame, so not even an error "
                + "can be sent under it."));
        assertTrue("in one line, without the id: " + line.length(), line.length() < 500);
    }

    @Test public void anAnswerTooLargeForTheClientsIdIsReplacedByAnErrorUnderThatId() throws Exception
    {
        String passedOn = "EDT answered this request, but its answer exceeds the 16 MiB frame limit once it carries "
            + "this request's id, so it was not passed on.";
        // EDT's answers are larger than the error that replaces them: a long result, a long tool list.
        String big = "big" + "g".repeat(2000);
        IMcpTool bigTool = tool(big, OBJECT, IMcpTool.ResponseType.JSON,
            arguments -> "{\"text\":\"" + "x".repeat(10000) + "\"}");
        String id = "i".repeat(JsonFrames.MAX_BYTES - 3000);
        assertAnAttachedBridgeOutlives(TestFrames.call(TestFrames.quoted(id), big), StdioBootstrap.toolError(
            new JsonPrimitive(id), passedOn + " Outcome is unknown; a write may have committed. "
                + "Read back the state before deciding whether to retry."), bigTool);
        id = "i".repeat(JsonFrames.MAX_BYTES - 1000);
        assertAnAttachedBridgeOutlives(TestFrames.toolsList(TestFrames.quoted(id)),
            TestFrames.error(TestFrames.quoted(id), McpConstants.ERROR_INTERNAL, passedOn), bigTool);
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
            "{\"a\":\"" + " ".repeat(JsonFrames.MAX_BYTES / 5) + "\"}");
        assertTrue(notification.getBytes(StandardCharsets.UTF_8).length < JsonFrames.MAX_BYTES);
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
            // EDT answers in arrival order: once this request is answered, whatever EDT said to the offender was read.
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
            try (var listener = new IpcListener(registry, "test");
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
                        try { letGo.await(10, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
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
        try (var listener = new IpcListener(registry, "test");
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
