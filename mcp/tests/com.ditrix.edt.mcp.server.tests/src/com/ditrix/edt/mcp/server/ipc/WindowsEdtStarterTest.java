/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.ipc;

import static org.junit.Assert.*;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.ditrix.edt.mcp.server.Poller;
import com.ditrix.edt.mcp.server.TestFrames;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.google.gson.JsonParser;

/** Real startup/stdio paths with controlled WMI subprocesses, on any OS. */
public class WindowsEdtStarterTest
{
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private Path install;
    private EndpointRegistry registry;

    @Before public void prepare() throws Exception
    {
        install = temporary.newFolder("install").toPath(); //$NON-NLS-1$
        Files.writeString(install.resolve("1cedt.ini"), "-Dosgi.requiredJavaVersion=17\n"); //$NON-NLS-1$ //$NON-NLS-2$
        registry = new EndpointRegistry(PrivatePaths.directory(temporary.newFolder("registry").toPath()), //$NON-NLS-1$
            temporary.newFolder("workspace").toPath()); //$NON-NLS-1$
    }

    private WindowsEdtStarter starter(WindowsEdtStarter.Provider provider, long timeoutMillis)
    {
        return new WindowsEdtStarter(install, registry.workspace(), null, false,
            new WindowsEdtStarter.WmiProbe(true, provider, timeoutMillis));
    }

    private static String pid()
    { return Long.toString(ProcessHandle.current().pid()); }

    private static class ProviderProcess extends Process
    {
        private final InputStream output;
        private final int exit;
        private final boolean exits;
        private boolean killed;
        private long budget;

        ProviderProcess(String output, int exit, boolean exits)
        { this(new ByteArrayInputStream(output.getBytes(StandardCharsets.UTF_8)), exit, exits); }

        ProviderProcess(InputStream output, int exit, boolean exits)
        { this.output = output; this.exit = exit; this.exits = exits; }

        @Override public OutputStream getOutputStream() { return OutputStream.nullOutputStream(); }
        @Override public InputStream getInputStream() { return output; }
        @Override public InputStream getErrorStream() { return InputStream.nullInputStream(); }
        @Override public int waitFor() { throw new AssertionError("Unbounded process wait"); } //$NON-NLS-1$
        @Override public boolean waitFor(long timeout, TimeUnit unit) throws InterruptedException
        { budget = unit.toMillis(timeout); return exits; }
        @Override public int exitValue() { return exit; }
        @Override public void destroy() { destroyForcibly(); }
        @Override public Process destroyForcibly() { killed = true; return this; }
    }

    private static final class HungOutput extends InputStream
    {
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch closed = new CountDownLatch(1);
        @Override public int read() throws IOException
        {
            entered.countDown();
            try { new CountDownLatch(1).await(); return -1; }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IOException(e); }
        }
        @Override public void close() { closed.countDown(); }
    }

    @Test public void emptyListingIsDifferentFromAProviderRefusal() throws Exception
    {
        assertNull(starter(script -> new ProviderProcess("", 0, true), 1000).runningFor()); //$NON-NLS-1$
        IOException refused = assertThrows(IOException.class,
            () -> starter(script -> new ProviderProcess("Access denied", 5, true), 1000).runningFor()); //$NON-NLS-1$
        assertTrue(refused.getMessage().contains("process listing failed (exit 5)")); //$NON-NLS-1$
        assertTrue(refused.getMessage().contains("Access denied")); //$NON-NLS-1$
    }

    @Test public void listingRecognizesAnEdtBeforeItTakesTheWorkspaceLock() throws Exception
    {
        String command = "1cedt.exe -data " + WindowsEdtStarter.quote(registry.workspace().toString()); //$NON-NLS-1$
        String listing = pid() + "\t" //$NON-NLS-1$
            + Base64.getEncoder().encodeToString(command.getBytes(StandardCharsets.UTF_8));
        AtomicInteger providers = new AtomicInteger();
        String answer = new StartupCoordinator(registry, starter(script -> {
            assertEquals(1, providers.incrementAndGet());
            assertTrue(script.contains("Get-CimInstance Win32_Process")); //$NON-NLS-1$
            return new ProviderProcess(listing, 0, true);
        }, 1000)).ensureStarted();
        assertTrue(answer, answer.contains("already starting (process " + pid() + ")")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(Files.exists(registry.claimPath()));
    }

    private void listingFailureCanStillLaunch(ProviderProcess listing) throws Exception
    {
        AtomicInteger providers = new AtomicInteger();
        var starter = starter(script -> providers.incrementAndGet() == 1
            ? listing : new ProviderProcess(pid(), 0, true), 1000);
        var coordinator = new StartupCoordinator(registry, starter);
        assertEquals(StartupCoordinator.STARTING, coordinator.ensureStarted());
        assertEquals(StartupCoordinator.STARTING, coordinator.ensureStarted());
        assertEquals(2, providers.get());
        assertEquals(Long.valueOf(ProcessHandle.current().pid()), registry.readStartupClaim().pid());
    }

    @Test public void listingTimeoutIsNonfatalAndKillsTheProvider() throws Exception
    {
        var listing = new ProviderProcess("", 0, false); //$NON-NLS-1$
        listingFailureCanStillLaunch(listing);
        assertTrue(listing.killed);
        assertTrue(listing.budget >= 0 && listing.budget <= 1000);
    }

    @Test public void listingRefusalIsNonfatal() throws Exception
    { listingFailureCanStillLaunch(new ProviderProcess("WMI policy denied", 1, true)); } //$NON-NLS-1$

    @Test public void listingReadFailureIsNonfatal() throws Exception
    {
        listingFailureCanStillLaunch(new ProviderProcess(new InputStream() {
            @Override public int read() throws IOException { throw new IOException("broken pipe"); } //$NON-NLS-1$
        }, 0, true));
    }

    @Test public void launchRetainsBreakawayAndCapturesTheProcessIdentity() throws Exception
    {
        List<String> scripts = new ArrayList<>();
        var started = starter(script -> {
            scripts.add(script); return new ProviderProcess(pid(), 0, true);
        }, 1000).start();
        assertEquals(ProcessHandle.current().pid(), started.pid());
        assertEquals(ProcessHandle.current().info().startInstant().orElseThrow().toString(), started.startTime());
        assertEquals(1, scripts.size());
        assertTrue(scripts.get(0).contains("$s.CreateFlags=16777216")); //$NON-NLS-1$
        assertTrue(scripts.get(0).contains("$r.ReturnValue")); //$NON-NLS-1$
        assertTrue(scripts.get(0).contains("$s.ShowWindow=1")); //$NON-NLS-1$
    }

    @Test public void launchRefusalCarriesReturnValueAndStderrToTheUser() throws Exception
    {
        var refused = assertThrows(StartupCoordinator.AdvisedFailure.class,
            () -> starter(script -> new ProviderProcess("WMI Create failed: 2\nAccess denied by policy", //$NON-NLS-1$
                1, true), 1000).start());
        assertTrue(refused.getMessage().contains("launch failed (exit 1)")); //$NON-NLS-1$
        assertTrue(refused.getMessage().contains("WMI Create failed: 2\nAccess denied by policy")); //$NON-NLS-1$
        assertTrue(refused.getMessage().endsWith(StartupCoordinator.ASK_TO_OPEN_WORKSPACE));
    }

    @Test public void providerUnavailableAsksTheUserToOpenTheWorkspace() throws Exception
    {
        var refused = assertThrows(StartupCoordinator.AdvisedFailure.class, () -> starter(script -> {
            throw new IOException("powershell.exe blocked by policy"); //$NON-NLS-1$
        }, 1000).start());
        assertTrue(refused.getMessage().contains("Windows WMI")); //$NON-NLS-1$
        assertTrue(refused.getMessage().contains("blocked by policy")); //$NON-NLS-1$
        assertTrue(refused.getMessage().endsWith(StartupCoordinator.ASK_TO_OPEN_WORKSPACE));
    }

    @Test public void invalidLaunchResponseAsksTheUserToOpenTheWorkspace() throws Exception
    {
        for (String output : List.of("", "not a PID", //$NON-NLS-1$ //$NON-NLS-2$
            "0", "-1", Long.toString(Long.MAX_VALUE))) //$NON-NLS-1$ //$NON-NLS-2$
        {
            var refused = assertThrows(StartupCoordinator.AdvisedFailure.class,
                () -> starter(script -> new ProviderProcess(output, 0, true), 1000).start());
            assertTrue(refused.getMessage(), refused.getMessage().endsWith(StartupCoordinator.ASK_TO_OPEN_WORKSPACE));
        }
    }

    @Test(timeout = 3000) public void outputHangAfterProviderExitIsBoundedAndReaderIsCancelled() throws Exception
    {
        var output = new HungOutput();
        var process = new ProviderProcess(output, 0, true);
        var refused = assertThrows(StartupCoordinator.AdvisedFailure.class,
            () -> starter(script -> process, 200).start());
        assertTrue(refused.getMessage().contains("WMI launch timed out")); //$NON-NLS-1$
        assertTrue(refused.getMessage().endsWith(StartupCoordinator.ASK_TO_OPEN_WORKSPACE));
        assertTrue(process.killed);
        assertTrue(output.entered.await(1, TimeUnit.SECONDS));
        assertTrue(output.closed.await(1, TimeUnit.SECONDS));
    }

    @Test(timeout = 3000) public void outputDrainsWhileTheProviderIsStillRunning() throws Exception
    {
        var drained = new CountDownLatch(1);
        String text = "diagnostic".repeat(16384); //$NON-NLS-1$
        Process process = new ProviderProcess(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)) {
            @Override public void close() { drained.countDown(); }
        }, 0, true) {
            @Override public boolean waitFor(long timeout, TimeUnit unit) throws InterruptedException
            { return drained.await(timeout, unit); }
        };
        var probe = new WindowsEdtStarter.WmiProbe(true, script -> process, 1000);
        assertEquals(text, probe.run("", "launch")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test public void recentClaimAndOccupiedWorkspaceDoNotProbeOrLaunch() throws Exception
    {
        var coordinator = new StartupCoordinator(registry, starter(script -> {
            throw new AssertionError("No provider call while another EDT owns startup/workspace"); //$NON-NLS-1$
        }, 1000));
        var metadata = Files.createDirectories(registry.workspace().resolve(".metadata")); //$NON-NLS-1$
        try (var channel = FileChannel.open(metadata.resolve(".lock"), //$NON-NLS-1$
            StandardOpenOption.CREATE, StandardOpenOption.WRITE); var lock = channel.lock())
        { assertEquals(StartupCoordinator.OCCUPIED, coordinator.ensureStarted()); }
        EndpointRegistry.atomicWrite(registry.claimPath(),
            "{\"requested\":\"" + Instant.now() + "\"}"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(StartupCoordinator.STARTING, coordinator.ensureStarted());
    }

    @Test public void liveEndpointDoesNotNeedWmi() throws Exception
    {
        registry.publish(new EndpointRegistry.Endpoint(registry.workspace().toString(), "ready", //$NON-NLS-1$
            ProcessHandle.current().pid(), ProcessHandle.current().info().startInstant().orElseThrow().toString(),
            "1.0.0", EndpointRegistry.IPC_VERSION, //$NON-NLS-1$
            registry.directory().resolve("socket").toString(), "secret")); //$NON-NLS-1$ //$NON-NLS-2$
        var coordinator = new StartupCoordinator(registry, starter(script -> {
            throw new AssertionError("Attaching to a live endpoint must not require WMI"); //$NON-NLS-1$
        }, 1000));
        assertEquals(StartupCoordinator.CONNECTING, coordinator.ensureStarted());
    }

    @Test public void failedLaunchKeepsTheUncertainClaimWithoutAnotherLaunch() throws Exception
    {
        AtomicInteger calls = new AtomicInteger();
        var coordinator = new StartupCoordinator(registry, starter(script -> {
            calls.incrementAndGet(); return new ProviderProcess("WMI refused", 1, true); //$NON-NLS-1$
        }, 1000));
        assertThrows(StartupCoordinator.AdvisedFailure.class, coordinator::ensureStarted);
        assertNotNull(registry.readStartupClaim());
        assertEquals(StartupCoordinator.STARTING, coordinator.ensureStarted());
        assertEquals("One listing and one WMI launch; no ordinary child fallback", 2, calls.get()); //$NON-NLS-1$
    }

    private void assertBootstrapOpenWorkspace(java.util.function.Supplier<ProviderProcess> failure, String reason)
        throws Exception
    {
        AtomicInteger calls = new AtomicInteger();
        var output = new ByteArrayOutputStream();
        var catalog = JsonParser.parseString("{\"versions\":[\"2025-11-25\"],\"initialize\":{" //$NON-NLS-1$
            + "\"protocolVersion\":\"2025-11-25\",\"capabilities\":{\"tools\":{}}," //$NON-NLS-1$
            + "\"serverInfo\":{\"name\":\"test\",\"version\":\"1\"}},\"tools\":{\"tools\":[{" //$NON-NLS-1$
            + "\"name\":\"read\",\"inputSchema\":{\"type\":\"object\"}}]}}").getAsJsonObject(); //$NON-NLS-1$
        try (var bootstrap = new StdioBootstrap(registry, starter(script -> {
            calls.incrementAndGet(); return failure.get();
        }, 200), output, catalog))
        {
            bootstrap.accept(TestFrames.initialize("1")); bootstrap.accept(TestFrames.initialized()); //$NON-NLS-1$
            AtomicInteger request = new AtomicInteger(2);
            Poller.waitUntil("WMI failure asks the user to open the workspace", () -> { //$NON-NLS-1$
                try
                {
                    String id = Integer.toString(request.getAndIncrement());
                    bootstrap.accept(TestFrames.call(id, "read")); //$NON-NLS-1$
                }
                catch (IOException e) { throw new AssertionError(e); }
                return output.toString(StandardCharsets.UTF_8).contains(StartupCoordinator.ASK_TO_OPEN_WORKSPACE);
            });
            var frames = new ByteArrayInputStream(output.toByteArray());
            boolean advised = false;
            for (String frame = JsonFrames.read(frames); frame != null; frame = JsonFrames.read(frames))
            {
                var message = JsonParser.parseString(frame).getAsJsonObject();
                if (!message.has("result")) { continue; } //$NON-NLS-1$
                var result = message.getAsJsonObject("result"); //$NON-NLS-1$
                if (!result.has("isError")) { continue; } //$NON-NLS-1$
                String text = result.getAsJsonArray("content").get(0).getAsJsonObject() //$NON-NLS-1$
                    .get("text").getAsString(); //$NON-NLS-1$
                if (!text.contains(StartupCoordinator.ASK_TO_OPEN_WORKSPACE)) { continue; }
                assertTrue(result.get("isError").getAsBoolean()); //$NON-NLS-1$
                assertTrue(text, text.contains(reason));
                assertTrue(text, text.endsWith(McpConstants.NOTHING_RAN));
                advised = true;
            }
            assertTrue(advised);
            assertEquals(2, calls.get());
        }
    }

    @Test public void wmiTimeoutDegradesToOpenWorkspaceOnTheWire() throws Exception
    {
        assertBootstrapOpenWorkspace(() -> new ProviderProcess("", 0, false), //$NON-NLS-1$
            "WMI launch timed out"); //$NON-NLS-1$
    }

    @Test(timeout = 5000) public void wmiOutputHangDegradesToOpenWorkspaceOnTheWire() throws Exception
    {
        assertBootstrapOpenWorkspace(() -> new ProviderProcess(new HungOutput(), 0, true),
            "WMI launch timed out"); //$NON-NLS-1$
    }

    @Test public void wmiRefusalDegradesToOpenWorkspaceOnTheWire() throws Exception
    {
        assertBootstrapOpenWorkspace(
            () -> new ProviderProcess("WMI Create failed: 2; Access denied", 1, true), //$NON-NLS-1$
            "WMI Create failed: 2; Access denied"); //$NON-NLS-1$
    }
}
