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
import com.ditrix.edt.mcp.server.ipc.*;
import com.ditrix.edt.mcp.server.tools.*;
import com.google.gson.*;

public class StdioRelayTest extends StdioTestSupport
{
    @Test public void bootstrapModeReachesTheAuthenticatedSession() throws Exception
    {
        var tools = McpToolRegistry.getInstance(); var saved = tools.getAllTools();
        String payload = "{\"value\":\"" + "full result ".repeat(100) + "\"}";
        IMcpTool tool = new IMcpTool() {
            public String getName() { return "read"; }
            public String getDescription() { return "Test read"; }
            public String getInputSchema() { return "{\"type\":\"object\",\"properties\":{}}"; }
            public ResponseType getResponseType() { return ResponseType.JSON; }
            public String execute(Map<String, String> arguments) { return payload; }
        };
        var registry = registry();
        try
        {
            tools.replaceAll(List.of(tool));
            try (var listener = new IpcListener(registry, "test"))
            {
                for (boolean mode : new boolean[] {true, false})
                {
                    var output = new ByteArrayOutputStream();
                    try (var bootstrap = new StdioBootstrap(() -> registry,
                        () -> { fail("A warm host must not start EDT"); return null; }, output, catalog(), false, mode))
                    {
                        bootstrap.accept(init(1, false)); bootstrap.accept(initialized());
                        bootstrap.accept(call(2, "read"));
                        awaitOutput(output, "structuredContent");
                        var input = new ByteArrayInputStream(output.toByteArray());
                        JsonObject result = null; String frame;
                        while ((frame = JsonFrames.read(input)) != null)
                        {
                            var response = JsonParser.parseString(frame).getAsJsonObject();
                            if (response.has("id") && response.get("id").getAsInt() == 2)
                            { result = response.getAsJsonObject("result"); }
                        }
                        assertNotNull(result);
                        assertEquals(JsonParser.parseString(payload), result.get("structuredContent"));
                        String text = result.getAsJsonArray("content").get(0).getAsJsonObject().get("text").getAsString();
                        if (mode) { assertEquals(JsonParser.parseString(payload), JsonParser.parseString(text)); }
                        else { assertTrue(text.length() <= 500); assertNotEquals(payload, text); }
                    }
                }
            }
        }
        finally { tools.replaceAll(saved); }
    }

    @Test public void aCallCancelledWhileEdtIsBeingAttachedNeverReachesEdt() throws Exception
    {
        var tools = McpToolRegistry.getInstance(); var saved = tools.getAllTools();
        List<String> executed = new CopyOnWriteArrayList<>();
        IMcpTool tool = new IMcpTool() {
            public String getName() { return "test_write"; }
            public String getDescription() { return "Test write"; }
            public String getInputSchema() { return "{\"type\":\"object\",\"properties\":{\"n\":{\"type\":\"string\"}}}"; }
            public String execute(Map<String,String> arguments) { executed.add(String.valueOf(arguments.get("n"))); return "committed"; }
        };
        var registry = registry();
        var output = new ByteArrayOutputStream(); JsonObject catalog = catalog();
        catalog.getAsJsonObject("tools").getAsJsonArray("tools").get(0).getAsJsonObject().addProperty("name", "test_write");
        CountDownLatch attaching = new CountDownLatch(1), attach = new CountDownLatch(1);
        var history = com.ditrix.edt.mcp.server.history.McpCallHistory.getInstance();
        boolean recording = history.isRecordingEnabled();
        try
        {
            // EDT records a row for every call that reaches it, also for one cancelled before its tool ran.
            history.clear(); history.setRecordingEnabled(true);
            tools.replaceAll(List.of(tool));
            try (var listener = new IpcListener(registry, "test");
                 var bootstrap = new StdioBootstrap(() -> {
                     attaching.countDown();
                     try { assertTrue(attach.await(10, TimeUnit.SECONDS)); }
                     catch (InterruptedException e) { throw new IOException(e); }
                     return registry;
                 }, () -> { fail("A warm host must not start EDT"); return null; }, output, catalog);
                 var client = new PipedOutputStream(); var stdin = new PipedInputStream(client, 1 << 16))
            {
                // The one thread that reads the client's stdin, as in the bridge's main loop.
                Thread reader = new Thread(() -> {
                    try { bootstrap.serve(stdin); }
                    catch (IOException e) { /* the pipe closed with the test */ }
                }, "stdio-test-reader");
                reader.setDaemon(true); reader.start();
                send(client, init(1, false)); send(client, initialized());
                // A write, at once its cancellation, and a ping that only a reader not held by the attach answers.
                send(client, write(2)); send(client, "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/cancelled\",\"params\":{\"requestId\":2}}");
                send(client, "{\"jsonrpc\":\"2.0\",\"id\":8,\"method\":\"ping\"}");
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
                var frames = new ByteArrayInputStream(output.toByteArray()); String frame;
                while ((frame = JsonFrames.read(frames)) != null)
                {
                    var answer = JsonParser.parseString(frame).getAsJsonObject();
                    assertFalse("a cancelled request is never answered: " + frame,
                        answer.has("id") && answer.get("id").isJsonPrimitive() && answer.get("id").getAsInt() == 2);
                }
            }
        }
        finally { tools.replaceAll(saved); history.clear(); history.setRecordingEnabled(recording); }
    }

    private static String write(int id)
    {
        return "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"method\":\"tools/call\",\"params\":{\"name\":\"test_write\","
            + "\"arguments\":{\"n\":\"" + id + "\"}}}";
    }

    private static void send(OutputStream client, String frame) throws IOException
    { JsonFrames.write(client, frame); client.flush(); }

    @Test public void aCancellationThatCarriesAnIdIsAnsweredAndItsSlotGivenBack() throws Exception
    {
        var tools = McpToolRegistry.getInstance(); var saved = tools.getAllTools();
        IMcpTool tool = new IMcpTool() {
            public String getName() { return "read"; }
            public String getDescription() { return "Test read"; }
            public String getInputSchema() { return "{\"type\":\"object\",\"properties\":{}}"; }
            public String execute(Map<String, String> arguments) { return "done"; }
        };
        var registry = registry(); var output = new ByteArrayOutputStream();
        try
        {
            tools.replaceAll(List.of(tool));
            try (var listener = new IpcListener(registry, "test");
                 var bootstrap = new StdioBootstrap(() -> registry,
                     () -> { fail("A warm host must not start EDT"); return null; }, output, catalog()))
            {
                bootstrap.accept(init(1, false)); bootstrap.accept(initialized());
                bootstrap.accept(call(2, "read"));
                awaitOutput(output, "\"id\":2,");
                // Not a notification: EDT must answer it, or the bridge keeps waiting for that answer for good.
                bootstrap.accept("{\"jsonrpc\":\"2.0\",\"id\":9,\"method\":\"notifications/cancelled\",\"params\":{\"requestId\":5}}");
                awaitOutput(output, "\"id\":9,");
                assertTrue(output.toString(StandardCharsets.UTF_8), output.toString(StandardCharsets.UTF_8).contains("\"error\""));
            }
        }
        finally { tools.replaceAll(saved); }
    }

    @Test public void closingTheBridgeDropsACallStillWaitingForEdt() throws Exception
    {
        var tools = McpToolRegistry.getInstance(); var saved = tools.getAllTools();
        List<String> executed = new CopyOnWriteArrayList<>();
        IMcpTool tool = new IMcpTool() {
            public String getName() { return "test_write"; }
            public String getDescription() { return "Test write"; }
            public String getInputSchema() { return "{\"type\":\"object\",\"properties\":{\"n\":{\"type\":\"string\"}}}"; }
            public String execute(Map<String,String> arguments) { executed.add(String.valueOf(arguments.get("n"))); return "committed"; }
        };
        var registry = registry();
        var output = new ByteArrayOutputStream(); JsonObject catalog = catalog();
        catalog.getAsJsonObject("tools").getAsJsonArray("tools").get(0).getAsJsonObject().addProperty("name", "test_write");
        CountDownLatch attaching = new CountDownLatch(1), attach = new CountDownLatch(1);
        try
        {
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
                bootstrap.accept(init(1, false)); bootstrap.accept(initialized());
                bootstrap.accept(write(2));
                assertTrue("the call must begin the attach", attaching.await(5, TimeUnit.SECONDS));
                bootstrap.close();
                int written = output.size();
                attach.countDown();
                assertFalse("nothing is sent or answered for a call the bridge was closed over",
                    com.ditrix.edt.mcp.server.Poller.sees(() -> output.size() != written || !executed.isEmpty(), 1500));
            }
        }
        finally { tools.replaceAll(saved); }
    }

    @Test public void bootstrapRelaysAndNeverReplaysADroppedWrite() throws Exception
    {
        var tools = McpToolRegistry.getInstance(); var saved = tools.getAllTools();
        AtomicInteger writes = new AtomicInteger(), starts = new AtomicInteger();
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        CountDownLatch reconnect = new CountDownLatch(1); AtomicInteger attempts = new AtomicInteger();
        IMcpTool tool = new IMcpTool() {
            public String getName() { return "test_write"; }
            public String getDescription() { return "Test write"; }
            public String getInputSchema() { return "{\"type\":\"object\"}"; }
            public String execute(Map<String,String> arguments)
            {
                writes.incrementAndGet(); entered.countDown();
                try { release.await(5, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                return "committed";
            }
        };
        var registry = new EndpointRegistry(temporary.getRoot().toPath(), temporary.newFolder().toPath());
        var output = new ByteArrayOutputStream(); JsonObject catalog = catalog();
        catalog.getAsJsonObject("tools").getAsJsonArray("tools").get(0).getAsJsonObject().addProperty("name", "test_write");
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
                bootstrap.accept(init(1, false)); bootstrap.accept(initialized());
                bootstrap.accept(call(2, "test_write"));
                awaitOutput(output, "notifications/tools/list_changed");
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
                    bootstrap.accept(call(3, "test_write"));
                    assertRefusal(output, 3, "EDT disconnected. Retry a read to reconnect. This call has not executed.");
                    reconnect.countDown(); bootstrap.accept(call(4, "test_write"));
                    assertRefusal(output, 4, "This workspace is already open, but its EDT MCP IPC listener is unavailable. "
                        + "Ask the user to inspect Window > Preferences > MCP Server. This call has not executed.");
                }
                release.countDown();
                assertEquals(1, writes.get()); assertEquals("Attach does not start a second EDT", 0, starts.get());
                assertTrue(output.toString(StandardCharsets.UTF_8).contains("has not replayed"));
            }
        }
        finally { reconnect.countDown(); release.countDown(); tools.replaceAll(saved); }
    }

    @Test public void cancellationIsTranslatedToTheForwardedIdAndTheCallIsNeverAnswered() throws Exception
    {
        var tools = McpToolRegistry.getInstance(); var saved = tools.getAllTools();
        var registry = new EndpointRegistry(temporary.getRoot().toPath(), temporary.newFolder().toPath());
        var output = new ByteArrayOutputStream();
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var calls = new AtomicInteger();
        // The test catalog knows only "read": its first call blocks, the later ones answer at once.
        IMcpTool read = new IMcpTool() {
            public String getName() { return "read"; }
            public String getDescription() { return "Test read"; }
            public String getInputSchema() { return "{\"type\":\"object\"}"; }
            public ResponseType getResponseType() { return ResponseType.JSON; }
            public String execute(Map<String,String> arguments) {
                if (calls.getAndIncrement() > 0) { return "{\"text\":\"read-done\"}"; }
                started.countDown();
                try { release.await(5, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                return "{\"text\":\"slow-done\"}";
            }
        };
        try
        {
            tools.replaceAll(List.of(read));
            try (var listener = new IpcListener(registry, "test");
                 var bootstrap = new StdioBootstrap(registry, () -> { fail("Should attach"); return null; }, output, catalog()))
            {
                bootstrap.accept(init(1, false)); bootstrap.accept(initialized()); bootstrap.accept(call(2, "read"));
                assertTrue("the tool must start", started.await(5, TimeUnit.SECONDS));
                bootstrap.accept("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/cancelled\",\"params\":{\"requestId\":2}}");
                release.countDown();
                bootstrap.accept(call(3, "read"));
                awaitOutput(output, "read-done");
                Thread.sleep(300);
                var frames = new ByteArrayInputStream(output.toByteArray());
                String frame;
                while ((frame = JsonFrames.read(frames)) != null)
                {
                    var message = JsonParser.parseString(frame).getAsJsonObject();
                    assertFalse("a cancelled request is never answered: " + frame,
                        message.has("id") && message.get("id").isJsonPrimitive() && message.get("id").getAsInt() == 2);
                }
                assertFalse(output.toString(StandardCharsets.UTF_8).contains("slow-done"));
            }
        }
        finally { tools.replaceAll(saved); }
    }

    @Test public void malformedCancellationIdsDoNotStopTheBridge() throws Exception
    {
        var tools = McpToolRegistry.getInstance(); var saved = tools.getAllTools();
        var registry = new EndpointRegistry(temporary.getRoot().toPath(), temporary.newFolder().toPath());
        var output = new ByteArrayOutputStream();
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var calls = new AtomicInteger();
        IMcpTool read = new IMcpTool() {
            public String getName() { return "read"; }
            public String getDescription() { return "Test read"; }
            public String getInputSchema() { return "{\"type\":\"object\"}"; }
            public ResponseType getResponseType() { return ResponseType.JSON; }
            public String execute(Map<String,String> arguments) {
                if (calls.getAndIncrement() > 0) { return "{\"text\":\"read-done\"}"; }
                started.countDown();
                try { release.await(5, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                return "{\"text\":\"slow-done\"}";
            }
        };
        try
        {
            tools.replaceAll(List.of(read));
            try (var listener = new IpcListener(registry, "test");
                 var bootstrap = new StdioBootstrap(registry, () -> { fail("Should attach"); return null; }, output, catalog()))
            {
                bootstrap.accept(init(1, false)); bootstrap.accept(initialized());
                // The string id "true": a bridge that took the boolean true below for it would cancel this call.
                bootstrap.accept("{\"jsonrpc\":\"2.0\",\"id\":\"true\",\"method\":\"tools/call\",\"params\":{\"name\":\"read\",\"arguments\":{}}}");
                assertTrue("the tool must start", started.await(5, TimeUnit.SECONDS));
                // A JSON-RPC id is a string or a number; none of these names a request.
                // 100e2147483647 is a valid number whose BigDecimal scale overflows when its zeros are stripped.
                for (String bad : List.of("null", "[]", "{}", "true", "100e2147483647", "1e2147483649"))
                {
                    bootstrap.accept("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/cancelled\",\"params\":{\"requestId\":"
                        + bad + "}}");
                }
                release.countDown();
                awaitOutput(output, "slow-done");
                assertTrue("answered under its own string id", output.toString(StandardCharsets.UTF_8).contains("\"id\":\"true\""));
                bootstrap.accept(call(3, "read"));
                awaitOutput(output, "read-done");
            }
        }
        finally { tools.replaceAll(saved); }
    }

    @Test public void relayPreservesLargeAndStringRequestIdsAndCyrillic() throws Exception
    {
        var tools = McpToolRegistry.getInstance(); var saved = tools.getAllTools();
        var registry = new EndpointRegistry(temporary.getRoot().toPath(), temporary.newFolder().toPath());
        var output = new ByteArrayOutputStream();
        IMcpTool tool = new IMcpTool() {
            public String getName() { return "read"; }
            public String getDescription() { return "Test read"; }
            public String getInputSchema() { return "{\"type\":\"object\"}"; }
            public ResponseType getResponseType() { return ResponseType.JSON; }
            public String execute(Map<String,String> arguments) { return "{\"text\":\"Справочник.Ёж\"}"; }
        };
        try
        {
            tools.replaceAll(List.of(tool));
            try (var listener = new IpcListener(registry, "test");
                 var bootstrap = new StdioBootstrap(registry, () -> { fail("Should attach"); return null; }, output, catalog()))
            {
                bootstrap.accept(init(1, false)); bootstrap.accept(initialized()); bootstrap.accept(call(2, "read"));
                awaitOutput(output, "notifications/tools/list_changed");
                awaitOutput(output, "Справочник.Ёж");
                var frames = new ByteArrayInputStream(output.toByteArray());
                JsonObject first = null;
                String frame;
                while ((frame = JsonFrames.read(frames)) != null)
                {
                    var response = JsonParser.parseString(frame).getAsJsonObject();
                    if (response.has("id") && response.get("id").getAsInt() == 2) { first = response; }
                }
                assertNotNull("The first warm call must return its real result", first);
                assertFalse(first.getAsJsonObject("result").has("isError"));
                bootstrap.accept(call(3, "read").replace("\"id\":3", "\"id\":9007199254740993"));
                awaitOutput(output, "9007199254740993");
                bootstrap.accept(call(4, "read").replace("\"id\":4", "\"id\":\"client-Ё\""));
                awaitOutput(output, "client-Ё");
                assertTrue(output.toString(StandardCharsets.UTF_8).contains("Справочник.Ёж"));
            }
        }
        finally { tools.replaceAll(saved); }
    }
}
