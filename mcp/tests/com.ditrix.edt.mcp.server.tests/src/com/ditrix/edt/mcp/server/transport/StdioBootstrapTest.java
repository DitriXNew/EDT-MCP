package com.ditrix.edt.mcp.server.transport;

import com.ditrix.edt.mcp.server.ipc.*;
import static org.junit.Assert.*;

import java.io.*;
import java.net.*;
import java.nio.channels.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.*;

import com.ditrix.edt.mcp.server.McpServer;
import com.ditrix.edt.mcp.server.TestFrames;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.dispatch.McpProtocolHandler;
import com.google.gson.*;

public class StdioBootstrapTest extends StdioTestSupport
{
    @Test public void launcherDeliveryModeIsExplicitAndValidated() throws Exception
    {
        assertNull(StdioBootstrap.plainTextMode(new String[] {"-headless"}));
        assertEquals(Boolean.TRUE, StdioBootstrap.plainTextMode(new String[] {"-resultMode", "plaintext"}));
        assertEquals(Boolean.FALSE, StdioBootstrap.plainTextMode(new String[] {"-resultMode", "structured"}));
        for (String[] args : List.of(new String[] {"-resultMode"}, new String[] {"-resultMode", "other"}))
        {
            var failure = assertThrows(IOException.class, () -> StdioBootstrap.plainTextMode(args));
            assertTrue(failure.getMessage().contains("plaintext or structured"));
        }
    }
    private static final String OCCUPIED = StartupCoordinator.OCCUPIED;
    /** What a live claim of an EDT whose listener is not up yet answers, with the starter's default message. */
    private static final String BLOCKING_DIALOG = ((StartupCoordinator.Starter)() -> null).notReadyMessage() + " "
        + McpConstants.NOTHING_RAN;

    @Test public void occupiedWorkspaceRefusesFirstCallAndRetry() throws Exception
    {
        var registry = registry(); var output = new ByteArrayOutputStream();
        var metadata = Files.createDirectories(registry.workspace().resolve(".metadata"));
        try (var channel = FileChannel.open(metadata.resolve(".lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             var lock = channel.lock();
             var bootstrap = new StdioBootstrap(registry, () -> { fail("Occupied workspace must not launch"); return null; }, output, catalog()))
        {
            bootstrap.accept(TestFrames.initialize("1")); bootstrap.accept(TestFrames.initialized());
            bootstrap.accept(TestFrames.call("2", "read")); assertRefusal(output, 2, OCCUPIED);
            bootstrap.accept(TestFrames.call("3", "read")); assertRefusal(output, 3, OCCUPIED);
            assertFalse(Files.exists(registry.claimPath()));
        }
    }

    @Test public void liveExpiredClaimReportsBlockingDialogOnFirstCallAndRetry() throws Exception
    {
        var registry = registry(); var output = new ByteArrayOutputStream();
        var process = new StartupCoordinator.Started(ProcessHandle.current().pid(),
            ProcessHandle.current().info().startInstant().orElseThrow().toString());
        EndpointRegistry.atomicWrite(registry.claimPath(), new Gson().toJson(
            Map.of("requested", "2000-01-01T00:00:00Z", "process", process)));
        try (var bootstrap = new StdioBootstrap(registry, () -> { fail("Live claim must not launch"); return null; }, output, catalog()))
        {
            bootstrap.accept(TestFrames.initialize("1")); bootstrap.accept(TestFrames.initialized());
            bootstrap.accept(TestFrames.call("2", "read")); assertRefusal(output, 2, BLOCKING_DIALOG);
            bootstrap.accept(TestFrames.call("3", "read")); assertRefusal(output, 3, BLOCKING_DIALOG);
        }
    }

    @Test public void endpointPublishedDuringPreparationReportsConnecting() throws Exception
    {
        var registry = registry(); var output = new ByteArrayOutputStream();
        var starter = new StartupCoordinator.Starter() {
            private boolean published;
            public StartupCoordinator.Started start() { fail("Live endpoint must not launch"); return null; }
            public boolean supportsStartup()
            {
                try
                {
                    if (!published) { registry.publish(endpoint(registry, "ready", ProcessHandle.current().pid())); published = true; }
                }
                catch (IOException e) { throw new UncheckedIOException(e); }
                return true;
            }
        };
        try (var bootstrap = new StdioBootstrap(registry, starter, output, catalog()))
        {
            bootstrap.accept(TestFrames.initialize("1")); bootstrap.accept(TestFrames.initialized()); bootstrap.accept(TestFrames.call("2", "read"));
            assertRefusal(output, 2, StartupCoordinator.CONNECTING);
        }
    }

    @Test public void failedLaunchRemainsActionableDuringRetryDelayEvenIfClaimExpires() throws Exception
    {
        assertAFailedLaunchIsTold(new IOException("Launch provider refused EDT."),
            "EDT connection/start failed: Launch provider refused EDT. " + INSPECT_THE_WINDOW_THEN_RETRY);
    }

    /** What the bridge of a windowed EDT asks for after a failure that does not say when to retry, and what it means. */
    private static final String INSPECT_THE_WINDOW_THEN_RETRY = String.format(java.util.Locale.ROOT,
        McpConstants.ASK_USER_THEN_RETRY, StartupCoordinator.INSPECT_WINDOW) + " " + McpConstants.NOTHING_RAN;

    @Test public void aLaunchFailureThatOnlyMentionsRetryingIsStillToldWhenToRetry() throws Exception
    {
        // Whether the bridge says when to retry is decided by the failure's type, not by a word in its message.
        String cause = "Launch provider: this request is not retryable.";
        assertAFailedLaunchIsTold(new IOException(cause), "EDT connection/start failed: " + cause + " "
            + INSPECT_THE_WINDOW_THEN_RETRY);
    }

    @Test public void aLaunchFailureWithoutAMessageIsToldByItsType() throws Exception
    {
        assertAFailedLaunchIsTold(new IOException(),
            "EDT connection/start failed: IOException. " + INSPECT_THE_WINDOW_THEN_RETRY);
    }

    @Test public void aLaunchFailureThatSaysWhenToRetryIsNotInvitedToRetryASecondTime() throws Exception
    {
        // The starter's own failure already says when to retry: the bridge adds what that means for the call, once.
        String ownAdvice = "Launch timed out. " + String.format(java.util.Locale.ROOT, McpConstants.ASK_USER_THEN_RETRY,
            StartupCoordinator.INSPECT_LOG);
        assertAFailedLaunchIsTold(new StartupCoordinator.AdvisedFailure(ownAdvice), "EDT connection/start failed: "
            + ownAdvice + " " + McpConstants.NOTHING_RAN);
        // What the Windows starter throws off Windows is the refusal of a bridge that cannot start EDT.
        assertAFailedLaunchIsTold(new StartupCoordinator.AdvisedFailure(StartupCoordinator.STARTUP_UNSUPPORTED),
            "EDT connection/start failed: " + StartupCoordinator.OPEN_WORKSPACE);
    }

    /**
     * During the retry delay the launch diagnostic remains available, even if the claim expires meanwhile.
     * WindowsEdtStarterTest advances the monotonic clock to verify recovery after that delay.
     */
    private void assertAFailedLaunchIsTold(IOException launchFailure, String failure) throws Exception
    {
        var registry = registry(); var output = new ByteArrayOutputStream();
        AtomicInteger starts = new AtomicInteger(), opens = new AtomicInteger();
        CountDownLatch thrown = new CountDownLatch(1);
        try (var bootstrap = new StdioBootstrap(() -> { opens.incrementAndGet(); return registry; }, () -> {
            starts.incrementAndGet(); thrown.countDown(); throw launchFailure;
        }, output, catalog()))
        {
            bootstrap.accept(TestFrames.initialize("1")); bootstrap.accept(TestFrames.initialized()); bootstrap.accept(TestFrames.call("2", "read"));
            assertTrue(thrown.await(3, TimeUnit.SECONDS));
            AtomicInteger next = new AtomicInteger(3);
            com.ditrix.edt.mcp.server.Poller.waitUntil("a later attach attempt", () -> {
                if (opens.get() >= 2) { return true; }
                try { bootstrap.accept(TestFrames.call(String.valueOf(next.getAndIncrement()), "read")); }
                catch (IOException e) { throw new UncheckedIOException(e); }
                return false;
            });
            assertTrue("A later attach attempt must finish after the throwing attempt", opens.get() >= 2);
            int id = next.get();
            bootstrap.accept(TestFrames.call(String.valueOf(id), "read")); assertRefusal(output, id++, failure);
            assertTrue("The uncertain launch claim must be kept", Files.exists(registry.claimPath()));
            EndpointRegistry.atomicWrite(registry.claimPath(), "{\"requested\":\"2000-01-01T00:00:00Z\"}");
            bootstrap.accept(TestFrames.call(String.valueOf(id), "read")); assertRefusal(output, id, failure);
            assertEquals(1, starts.get());
        }
    }

    @Test public void concurrentCallsShareTheOccupiedVerdict() throws Exception
    {
        var registry = registry(); var output = new ByteArrayOutputStream();
        var metadata = Files.createDirectories(registry.workspace().resolve(".metadata"));
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1), second = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try (var channel = FileChannel.open(metadata.resolve(".lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             var lock = channel.lock();
             var bootstrap = new StdioBootstrap(() -> {
                 entered.countDown();
                 try { assertTrue(release.await(3, TimeUnit.SECONDS)); }
                 catch (InterruptedException e) { throw new IOException(e); }
                 return registry;
             }, () -> { fail("Occupied workspace must not launch"); return null; }, output, catalog()))
        {
            bootstrap.accept(TestFrames.initialize("1")); bootstrap.accept(TestFrames.initialized());
            Future<?> first = executor.submit(() -> { bootstrap.accept(TestFrames.call("2", "read")); return null; });
            assertTrue(entered.await(3, TimeUnit.SECONDS));
            Future<?> other = executor.submit(() -> { second.countDown(); bootstrap.accept(TestFrames.call("3", "read")); return null; });
            assertTrue(second.await(3, TimeUnit.SECONDS)); release.countDown();
            first.get(3, TimeUnit.SECONDS); other.get(3, TimeUnit.SECONDS);
            assertRefusal(output, 2, OCCUPIED); assertRefusal(output, 3, OCCUPIED);
        }
        finally { release.countDown(); executor.shutdownNow(); }
    }

    @Test public void nonWindowsColdStartRefusesWithoutInvokingStarterOrCreatingClaim() throws Exception
    {
        var registry = registry(); var output = new ByteArrayOutputStream();
        var starter = new StartupCoordinator.Starter() {
            public StartupCoordinator.Started start() { fail("Unsupported startup must not run"); return null; }
            public boolean supportsStartup() { return false; }
        };
        try (var bootstrap = new StdioBootstrap(registry, starter, output, catalog()))
        {
            bootstrap.accept(TestFrames.initialize("1")); bootstrap.accept(TestFrames.initialized()); bootstrap.accept(TestFrames.call("2", "read"));
            awaitOutput(output, "Ask the user to open this workspace in EDT");
            assertFalse(Files.exists(registry.claimPath()));
        }
    }

    @Test public void stalledAttachIsBoundedAndNeverQueuesTheInvocation() throws Exception
    {
        var registry = registry();
        var endpoint = endpoint(registry, "stalled", ProcessHandle.current().pid());
        var output = new ByteArrayOutputStream();
        try (var server = ServerSocketChannel.open(StandardProtocolFamily.UNIX);
             var bootstrap = new StdioBootstrap(registry, () -> { fail("A live endpoint must not start another EDT"); return null; }, output, catalog()))
        {
            server.bind(UnixDomainSocketAddress.of(endpoint.socket())); registry.publish(endpoint);
            bootstrap.accept(TestFrames.initialize("1")); bootstrap.accept(TestFrames.initialized());
            long attachWaitMs = (Long)com.ditrix.edt.mcp.server.DocumentedNumbers.constant(
                "com.ditrix.edt.mcp.server.ipc.StdioBootstrap", "ATTACH_WAIT_MS"); //$NON-NLS-1$ //$NON-NLS-2$
            long start = System.nanoTime(); bootstrap.accept(TestFrames.call("2", "read"));
            // Held by the attach, the reader would return only once the attach gave up, after attachWaitMs.
            assertTrue("the reader is not held by the attach", TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < attachWaitMs);
            awaitOutput(output, McpConstants.NOTHING_RAN);
            // Within the bound of the attach and one more of it for a loaded machine: a longer bound still shows.
            assertTrue("the call was answered within the bound of the attach",
                TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < 2 * attachWaitMs);
            assertFalse(Files.exists(registry.claimPath()));
        }
    }
    @Test public void bootstrapInitializeAndListDoNotStartEdtAndFirstCallIsPrompt() throws Exception
    {
        var registry = registry(); AtomicInteger starts = new AtomicInteger();
        var output = new ByteArrayOutputStream();
        CountDownLatch release = new CountDownLatch(1), started = new CountDownLatch(1);
        try (var bootstrap = new StdioBootstrap(registry, () -> {
            starts.incrementAndGet(); started.countDown(); release.await(); return null;
        }, output, catalog()))
        {
            bootstrap.accept(TestFrames.initialize("1")); bootstrap.accept(TestFrames.initialized());
            bootstrap.accept(TestFrames.toolsList("2"));
            assertEquals(0, starts.get());
            long begin = System.nanoTime(); bootstrap.accept(TestFrames.call("3", "read"));
            assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - begin) < 1000);
            assertTrue(started.await(3, TimeUnit.SECONDS));
            bootstrap.accept(TestFrames.call("4", "read")); assertEquals(1, starts.get());
            assertRefusal(output, 3, StartupCoordinator.STARTING);
            assertRefusal(output, 4, StartupCoordinator.STARTING);
            var frames = frames(output);
            assertNotNull(JsonParser.parseString(frames.get(0)).getAsJsonObject().get("result"));
            assertNotNull(JsonParser.parseString(frames.get(1)).getAsJsonObject().get("result"));
            var result = JsonParser.parseString(frames.get(2)).getAsJsonObject();
            assertEquals(3, result.get("id").getAsInt()); assertTrue(result.getAsJsonObject("result").get("isError").getAsBoolean());
            // The words are pinned in McpConstantsTest, the wait docs/stdio.md quotes by DocumentedNumbersTest.
            assertTrue(result.toString().contains(StartupCoordinator.STARTING));
        }
        finally { release.countDown(); }
    }

    @Test public void concurrentColdCallsAnswerBeforeTheStarterReturns() throws Exception
    {
        var registry = registry(); var output = new ByteArrayOutputStream(); AtomicInteger starts = new AtomicInteger();
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try (var bootstrap = new StdioBootstrap(registry, () -> {
            starts.incrementAndGet(); entered.countDown(); release.await(); return null;
        }, output, catalog()))
        {
            bootstrap.accept(TestFrames.initialize("1")); bootstrap.accept(TestFrames.initialized());
            Future<?> first = executor.submit(() -> { bootstrap.accept(TestFrames.call("2", "read")); return null; });
            assertTrue(entered.await(3, TimeUnit.SECONDS));
            Future<?> other = executor.submit(() -> { bootstrap.accept(TestFrames.call("3", "read")); return null; });
            first.get(1, TimeUnit.SECONDS); other.get(1, TimeUnit.SECONDS);
            assertEquals(1, release.getCount()); assertEquals(1, starts.get());
            assertRefusal(output, 2, StartupCoordinator.STARTING); assertRefusal(output, 3, StartupCoordinator.STARTING);
        }
        finally { release.countDown(); executor.shutdownNow(); }
    }

    @Test public void explicitPathsNeverGuessCwd() throws Exception
    {
        assertThrows(IOException.class, () -> StdioBootstrap.explicitPath(new String[0], "-data"));
        assertThrows(IOException.class, () -> StdioBootstrap.explicitPath(new String[]{"-data", "."}, "-data"));
        assertEquals(temporary.getRoot().toPath(), StdioBootstrap.explicitPath(new String[]{"-data", temporary.getRoot().toString()}, "-data"));
    }

    @Test public void retiredNamesAreRefusedWithoutStartingEdt() throws Exception
    {
        var output = new ByteArrayOutputStream();
        try (var bootstrap = new StdioBootstrap(() -> { fail("No workspace lookup"); return null; },
            () -> { fail("No launch"); return null; }, output, catalog()))
        {
            bootstrap.accept(TestFrames.initialize("1"));
            bootstrap.accept(TestFrames.initialized());
            bootstrap.accept(TestFrames.call("2", "debug_launch"));
            bootstrap.accept(TestFrames.call("3", "debug_yaxunit_tests"));
        }
        var answers = frames(output);
        assertEquals(3, answers.size());
        for (int i = 1; i < answers.size(); i++)
        {
            JsonObject answer = JsonParser.parseString(answers.get(i)).getAsJsonObject();
            assertEquals(i + 1, answer.get("id").getAsInt());
            assertEquals(McpConstants.ERROR_METHOD_NOT_FOUND, answer.getAsJsonObject("error").get("code").getAsInt());
        }
    }

    @Test public void malformedBootstrapRequestsProduceErrorsWithoutStarting() throws Exception
    {
        AtomicInteger starts = new AtomicInteger(); var output = new ByteArrayOutputStream();
        try (var bootstrap = new StdioBootstrap(registry(), () -> { starts.incrementAndGet(); return null; }, output, catalog()))
        {
            for (String frame : List.of("[1]", "{", "{\"jsonrpc\":null,\"method\":\"ping\"}",
                "{\"jsonrpc\":\"2.0\",\"method\":{},\"id\":1}")) { bootstrap.accept(frame); }
            var frames = frames(output);
            for (int i = 0; i < 4; i++) { assertTrue(JsonParser.parseString(frames.get(i)).getAsJsonObject().has("error")); }
            assertEquals(0, starts.get());
        }
    }

    @Test public void anInitializeThatNamesNoProtocolVersionGetsTheCatalogsOwn() throws Exception
    {
        var output = new ByteArrayOutputStream();
        try (var bootstrap = new StdioBootstrap(registry(), () -> { fail("No EDT is started in this test"); return null; },
            output, catalog()))
        {
            bootstrap.accept(TestFrames.request("1", com.ditrix.edt.mcp.server.protocol.McpConstants.METHOD_INITIALIZE, "{}"));
        }
        var result = JsonParser.parseString(frames(output).get(0)).getAsJsonObject().getAsJsonObject("result");
        assertNotNull(frames(output).get(0), result);
        assertEquals(catalog().getAsJsonObject("initialize").get("protocolVersion"), result.get("protocolVersion"));
    }

    @Test public void offlineToolSchemasFollowOnlyTheCurrentRequestsCapabilities() throws Exception
    {
        var output = new ByteArrayOutputStream();
        var snapshot = catalog();
        var schema = JsonParser.parseString("{\"type\":\"object\"}");
        snapshot.getAsJsonObject("tools").getAsJsonArray("tools").get(0).getAsJsonObject().add("outputSchema", schema);
        try (var bridge = new StdioBootstrap(registry(), () -> { fail("Unexpected launch"); return null; },
            output, snapshot))
        {
            String params = """
                {"_meta":{"io.modelcontextprotocol/protocolVersion":"2026-07-28",
                "io.modelcontextprotocol/clientCapabilities":%s}}
                """.replace("\n", "");
            bridge.accept(TestFrames.request("1", "tools/list",
                params.formatted("{\"experimental\":{\"structuredContent\":false}}")));
            bridge.accept(TestFrames.request("2", "tools/list", params.formatted("{}")));
        }
        var toolsByRequest = frames(output).stream().map(line -> JsonParser.parseString(line).getAsJsonObject()
            .getAsJsonObject("result").getAsJsonArray("tools").get(0).getAsJsonObject()).toList();
        assertEquals(2, toolsByRequest.size());
        assertEquals("read", toolsByRequest.get(0).get("name").getAsString());
        assertFalse(toolsByRequest.get(0).has("outputSchema"));
        assertEquals(schema, toolsByRequest.get(1).get("outputSchema"));
    }

    @Test public void legacySessionsNeverAcquireModernMethods() throws Exception
    {
        for (String version : McpConstants.SUPPORTED_VERSIONS)
        {
            var output = new ByteArrayOutputStream();
            var ipc = new ArrayList<String>();
            var snapshot = catalog();
            snapshot.add("versions", new Gson().toJsonTree(McpConstants.SUPPORTED_VERSIONS));
            try (var connection = new IpcConnection(new McpServer(), new McpProtocolHandler(), ipc::add);
                 var bootstrap = new StdioBootstrap(registry(), () -> { fail("Unexpected launch"); return null; },
                     output, snapshot))
            {
                for (String frame : List.of(TestFrames.initialize("1").replace(McpConstants.PROTOCOL_VERSION, version),
                    TestFrames.initialized(), TestFrames.request("2", "skills/list"),
                    TestFrames.request("3", "server/discover"), TestFrames.request("4", "skills/get"),
                    TestFrames.ping("5")))
                {
                    bootstrap.accept(frame);
                    connection.accept(frame);
                }
            }
            for (var answers : List.of(ipc, frames(output)))
            {
                var init = JsonParser.parseString(answers.get(0)).getAsJsonObject().getAsJsonObject("result");
                assertEquals(version, init.get("protocolVersion").getAsString());
                assertFalse(init.getAsJsonObject("capabilities").has("extensions"));
                for (int i = 1; i <= 3; i++)
                {
                    String expected = answers == ipc
                        ? com.ditrix.edt.mcp.server.protocol.jsonrpc.JsonRpcErrors.methodNotFound(i + 1)
                        : com.ditrix.edt.mcp.server.protocol.jsonrpc.JsonRpcErrors.notAttached(i + 1);
                    assertEquals(expected, answers.get(i));
                }
                assertEquals(TestFrames.result("5", "{}"), answers.get(4));
            }
        }
    }

    @Test public void theHandshakeGateIsTheSameOverIpcAndStdio() throws Exception
    {
        // Before notifications/initialized nothing of the connection is outstanding: a notification names nothing
        // and is dropped unanswered, a request other than ping is refused, and so is a second initialize.
        List<String> messages = List.of(TestFrames.cancellation("1"), TestFrames.notification("notifications/progress"),
            TestFrames.initialized(), TestFrames.ping("2"), TestFrames.toolsList("3"), TestFrames.initialize("4"),
            TestFrames.initialize("5"), TestFrames.toolsList("6"), TestFrames.initialized(), TestFrames.ping("7"));
        List<String> expected = List.of(TestFrames.result("2", "{}"),
            TestFrames.error("3", McpConstants.ERROR_INVALID_REQUEST, McpConstants.REFUSAL_NOT_INITIALIZED),
            TestFrames.error("5", McpConstants.ERROR_INVALID_REQUEST, McpConstants.REFUSAL_ALREADY_INITIALIZED),
            TestFrames.error("6", McpConstants.ERROR_INVALID_REQUEST, McpConstants.REFUSAL_NOT_INITIALIZED),
            TestFrames.result("7", "{}"));
        List<String> ipc = new CopyOnWriteArrayList<>();
        try (var connection = new IpcConnection(new McpServer(), new McpProtocolHandler(), ipc::add))
        {
            for (String message : messages) { connection.accept(message); }
        }
        var output = new ByteArrayOutputStream();
        try (var bootstrap = new StdioBootstrap(registry(), () -> { fail("No EDT is started in this test"); return null; },
            output, catalog()))
        {
            for (String message : messages) { bootstrap.accept(message); }
        }
        for (List<String> answers : List.of(ipc, frames(output)))
        {
            // The answer to the initialize is each transport's own.
            List<String> others = new ArrayList<>(answers);
            var initialize = JsonParser.parseString(others.remove(2)).getAsJsonObject();
            assertEquals(4, initialize.get("id").getAsInt());
            assertTrue(initialize.has("result"));
            assertEquals(expected, others);
        }
    }
}
