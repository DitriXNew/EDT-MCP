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
import java.util.concurrent.atomic.AtomicLong;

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

    @Test public void singleQuotedPathsEscapeAllPowerShellDelimiters()
    {
        for (String quote : List.of("'", "\u2018", "\u2019", "\u201a", "\u201b"))
        {
            assertEquals("'C:\\Dev" + quote + quote + "s EDT'",
                WindowsEdtStarter.literal("C:\\Dev" + quote + "s EDT"));
        }
    }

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

    private static final String OTHER_PID = "981234567"; //$NON-NLS-1$
    private static final String OTHER_COMMAND = "java.exe -Dpassword=TOP_SECRET -jar private.jar"; //$NON-NLS-1$

    private static String otherRow()
    {
        return OTHER_PID + "\t" //$NON-NLS-1$
            + Base64.getEncoder().encodeToString(OTHER_COMMAND.getBytes(StandardCharsets.UTF_8));
    }

    private static void assertNoProcessData(String text)
    {
        assertFalse(text, text.contains(OTHER_PID));
        assertFalse(text, text.contains("TOP_SECRET")); //$NON-NLS-1$
        assertFalse(text, text.contains(OTHER_COMMAND));
        assertFalse(text, text.contains(Base64.getEncoder().encodeToString(
            OTHER_COMMAND.getBytes(StandardCharsets.UTF_8))));
    }

    private static void assertNoProcessData(Throwable failure)
    {
        var text = new java.io.StringWriter();
        failure.printStackTrace(new java.io.PrintWriter(text));
        assertNoProcessData(text.toString());
    }

    private static class ProviderProcess extends Process
    {
        private final InputStream output;
        private final InputStream errors;
        private final int exit;
        private final boolean exits;
        protected boolean killed;
        private long budget;

        ProviderProcess(String output, int exit, boolean exits)
        { this(new ByteArrayInputStream(output.getBytes(StandardCharsets.UTF_8)), exit, exits); }

        ProviderProcess(InputStream output, int exit, boolean exits)
        { this(output, InputStream.nullInputStream(), exit, exits); }

        ProviderProcess(String output, String errors, int exit, boolean exits)
        {
            this(new ByteArrayInputStream(output.getBytes(StandardCharsets.UTF_8)),
                new ByteArrayInputStream(errors.getBytes(StandardCharsets.UTF_8)), exit, exits);
        }

        ProviderProcess(InputStream output, InputStream errors, int exit, boolean exits)
        { this.output = output; this.errors = errors; this.exit = exit; this.exits = exits; }

        @Override public OutputStream getOutputStream() { return OutputStream.nullOutputStream(); }
        @Override public InputStream getInputStream() { return output; }
        @Override public InputStream getErrorStream() { return errors; }
        @Override public int waitFor() { throw new AssertionError("Unbounded process wait"); } //$NON-NLS-1$
        @Override public boolean waitFor(long timeout, TimeUnit unit) throws InterruptedException
        { budget = unit.toMillis(timeout); return exits || killed; }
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
            () -> starter(script -> new ProviderProcess("", "Access denied", 5, true), //$NON-NLS-1$ //$NON-NLS-2$
                1000).runningFor());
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

    private String listingFailurePreventsLaunch(ProviderProcess listing, String reason) throws Exception
    {
        AtomicInteger providers = new AtomicInteger();
        var starter = starter(script -> providers.incrementAndGet() == 1
            ? listing : new ProviderProcess(pid(), 0, true), 1000);
        var coordinator = new StartupCoordinator(registry, starter);
        AtomicInteger launching = new AtomicInteger();
        String answer = coordinator.ensureStarted(launching::incrementAndGet);
        assertTrue(answer, answer.contains(reason));
        assertWaitAndCheck(answer);
        assertTrue(answer, answer.endsWith(McpConstants.NOTHING_RAN));
        assertEquals(1, providers.get());
        assertEquals(0, launching.get());
        assertNull(registry.readStartupClaim());
        return answer;
    }

    @Test public void listingTimeoutPreventsLaunchAndKillsTheProvider() throws Exception
    {
        var listing = new ProviderProcess("", 0, false); //$NON-NLS-1$
        listingFailurePreventsLaunch(listing, "process listing timed out"); //$NON-NLS-1$
        assertTrue(listing.killed);
        assertTrue(listing.budget >= 0 && listing.budget <= 1000);
    }

    @Test public void listingRefusalPreventsLaunch() throws Exception
    {
        listingFailurePreventsLaunch(new ProviderProcess("", "WMI policy denied", 1, true), //$NON-NLS-1$ //$NON-NLS-2$
            "WMI policy denied"); //$NON-NLS-1$
    }

    @Test public void unavailableListingProviderDoesNotInviteManualLaunch() throws Exception
    {
        AtomicInteger providers = new AtomicInteger();
        AtomicInteger launching = new AtomicInteger();
        var coordinator = new StartupCoordinator(registry, starter(script -> {
            providers.incrementAndGet(); throw new IOException(OTHER_COMMAND);
        }, 1000));
        String answer = coordinator.ensureStarted(launching::incrementAndGet);
        assertTrue(answer, answer.contains("Cannot start Windows WMI provider.")); //$NON-NLS-1$
        assertWaitAndCheck(answer);
        assertTrue(answer, answer.endsWith(McpConstants.NOTHING_RAN));
        assertNoProcessData(answer);
        assertEquals(1, providers.get());
        assertEquals(0, launching.get());
        assertNull(registry.readStartupClaim());
    }

    @Test public void aListingRefusalMarkerCannotProveWorkspaceAbsence() throws Exception
    {
        listingFailurePreventsLaunch(new ProviderProcess("", //$NON-NLS-1$
            "WMI Create failed: 2", 64, true), //$NON-NLS-1$
            "process listing failed (exit 64)"); //$NON-NLS-1$
    }

    @Test public void partialListingFailureReportsOnlySanitizedStderr() throws Exception
    {
        String stderr = "Access denied\n" + otherRow() + "\n" + OTHER_COMMAND //$NON-NLS-1$ //$NON-NLS-2$
            + "\n+ Get-CimInstance: " + OTHER_COMMAND //$NON-NLS-1$
            + "\nWMI provider failed (HRESULT -2147024891)\n"; //$NON-NLS-1$
        String answer = listingFailurePreventsLaunch(new ProviderProcess(otherRow(), stderr, 5, true),
            "process listing failed (exit 5): Access denied; WMI provider failed (HRESULT -2147024891)"); //$NON-NLS-1$
        assertNoProcessData(answer);
        var failure = assertThrows(IOException.class,
            () -> starter(script -> new ProviderProcess(otherRow(), stderr, 5, true), 1000).runningFor());
        assertNoProcessData(failure);
    }

    @Test public void stderrCannotSubstituteForSuccessfulListingRows() throws Exception
    {
        assertNull(starter(script -> new ProviderProcess("", otherRow(), 0, true), 1000).runningFor()); //$NON-NLS-1$
    }

    @Test public void malformedListingNeverEchoesRowsOrParserCauses() throws Exception
    {
        for (String output : List.of(OTHER_COMMAND, OTHER_COMMAND + "\tYQ==", //$NON-NLS-1$
            OTHER_PID + "\t" + OTHER_COMMAND, OTHER_PID + "\t", //$NON-NLS-1$ //$NON-NLS-2$
            "-" + otherRow())) //$NON-NLS-1$
        {
            String answer = listingFailurePreventsLaunch(new ProviderProcess(output, 0, true),
                "Invalid WMI process listing."); //$NON-NLS-1$
            assertNoProcessData(answer);
            var failure = assertThrows(IOException.class,
                () -> starter(script -> new ProviderProcess(output, 0, true), 1000).runningFor());
            assertNoProcessData(failure);
        }
    }

    @Test public void listingReadFailurePreventsLaunch() throws Exception
    {
        listingFailurePreventsLaunch(new ProviderProcess(new InputStream() {
            @Override public int read() throws IOException { throw new IOException("broken pipe"); } //$NON-NLS-1$
        }, 0, true), "Cannot read Windows WMI process listing output"); //$NON-NLS-1$
    }

    @Test public void malformedListingIsUnknownRatherThanEmpty() throws Exception
    {
        for (String output : List.of("unexpected text", "0\tYQ==", "123\t%%%", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "not-a-pid\tYQ==", "123\t/w==", "123\t")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        { listingFailurePreventsLaunch(new ProviderProcess(output, 0, true), "Cannot determine"); } //$NON-NLS-1$
    }

    @Test public void confirmedEmptyListingAllowsExactlyOneLaunch() throws Exception
    {
        AtomicInteger calls = new AtomicInteger();
        var coordinator = new StartupCoordinator(registry, starter(script -> new ProviderProcess(
            calls.incrementAndGet() == 1 ? "" : pid(), 0, true), 1000)); //$NON-NLS-1$
        assertEquals(StartupCoordinator.STARTING, coordinator.ensureStarted());
        assertEquals(StartupCoordinator.STARTING, coordinator.ensureStarted());
        assertEquals(2, calls.get());
        assertEquals(Long.valueOf(ProcessHandle.current().pid()), registry.readStartupClaim().pid());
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
            () -> starter(script -> new ProviderProcess("", "WMI Create failed: 2", //$NON-NLS-1$ //$NON-NLS-2$
                64, true), 1000).start());
        assertTrue(refused.getMessage().contains("launch failed (exit 64)")); //$NON-NLS-1$
        assertTrue(refused.getMessage().contains("WMI Create failed: 2")); //$NON-NLS-1$
        assertTrue(refused.getMessage().endsWith(StartupCoordinator.ASK_TO_OPEN_WORKSPACE));
    }

    private static void assertUncertain(String message)
    {
        assertTrue(message, message.endsWith(StartupCoordinator.UNCERTAIN_START));
        assertWaitAndCheck(message);
    }

    private static void assertWaitAndCheck(String message)
    {
        assertTrue(message, message.contains(StartupCoordinator.UNCERTAIN_START));
        assertTrue(message, message.contains(McpConstants.OUTCOME_UNKNOWN_NO_TOOL));
        assertTrue(message, message.contains("in about 15 seconds")); //$NON-NLS-1$
        assertTrue(message, message.contains("Do not start EDT manually until you have confirmed")); //$NON-NLS-1$
        assertTrue(message, message.contains("that it is not running for this workspace.")); //$NON-NLS-1$
        assertFalse(message, message.contains(StartupCoordinator.ASK_TO_OPEN_WORKSPACE));
    }

    @Test public void genericProviderExitDoesNotProveCreateWasRefused() throws Exception
    {
        var failure = assertThrows(StartupCoordinator.AdvisedFailure.class,
            () -> starter(script -> new ProviderProcess(otherRow(), "Access denied", //$NON-NLS-1$
                1, true), 1000).start());
        assertTrue(failure.getMessage().contains("launch failed (exit 1): Access denied")); //$NON-NLS-1$
        assertNoProcessData(failure);
        assertUncertain(failure.getMessage());
    }

    @Test public void stdoutRefusalMarkerCannotProveCreateWasRefused() throws Exception
    {
        var failure = assertThrows(StartupCoordinator.AdvisedFailure.class,
            () -> starter(script -> new ProviderProcess("WMI Create failed: 2", 64, true), 1000).start()); //$NON-NLS-1$
        assertTrue(failure.getMessage().contains("no safe provider diagnostics")); //$NON-NLS-1$
        assertUncertain(failure.getMessage());
    }

    @Test public void truncatedStderrCannotProveCreateWasRefused() throws Exception
    {
        String marker = "WMI Create failed: 2"; //$NON-NLS-1$
        String stderr = " ".repeat(4096 - marker.length()) + marker + OTHER_COMMAND; //$NON-NLS-1$
        var failure = assertThrows(StartupCoordinator.AdvisedFailure.class,
            () -> starter(script -> new ProviderProcess("", stderr, 64, true), 1000).start()); //$NON-NLS-1$
        assertNoProcessData(failure);
        assertUncertain(failure.getMessage());
    }

    @Test public void malformedLaunchNeverEchoesItsStdout() throws Exception
    {
        for (String output : List.of(otherRow(), OTHER_COMMAND, "-" + OTHER_PID)) //$NON-NLS-1$
        {
            var failure = assertThrows(StartupCoordinator.AdvisedFailure.class,
                () -> starter(script -> new ProviderProcess(output, 0, true), 1000).start());
            assertNoProcessData(failure);
            assertUncertain(failure.getMessage());
        }
    }

    @Test public void providerUnavailableAsksTheUserToOpenTheWorkspace() throws Exception
    {
        var refused = assertThrows(StartupCoordinator.AdvisedFailure.class, () -> starter(script -> {
            throw new IOException(OTHER_COMMAND);
        }, 1000).start());
        assertTrue(refused.getMessage().contains("Windows WMI")); //$NON-NLS-1$
        assertTrue(refused.getMessage().contains("Cannot start Windows WMI provider.")); //$NON-NLS-1$
        assertNoProcessData(refused);
        assertTrue(refused.getMessage().endsWith(StartupCoordinator.ASK_TO_OPEN_WORKSPACE));
    }

    @Test public void invalidLaunchResponseOrMissingIdentityWarnsAgainstManualLaunch() throws Exception
    {
        for (String output : List.of("", "not a PID", //$NON-NLS-1$ //$NON-NLS-2$
            "0", "-1", Long.toString(Long.MAX_VALUE))) //$NON-NLS-1$ //$NON-NLS-2$
        {
            var refused = assertThrows(StartupCoordinator.AdvisedFailure.class,
                () -> starter(script -> new ProviderProcess(output, 0, true), 1000).start());
            assertUncertain(refused.getMessage());
        }
    }

    @Test(timeout = 3000) public void outputHangAfterProviderExitIsBoundedAndReaderIsCancelled() throws Exception
    {
        var output = new HungOutput();
        var process = new ProviderProcess(output, 0, true);
        var refused = assertThrows(StartupCoordinator.AdvisedFailure.class,
            () -> starter(script -> process, 200).start());
        assertTrue(refused.getMessage().contains("WMI launch timed out")); //$NON-NLS-1$
        assertUncertain(refused.getMessage());
        assertTrue(process.killed);
        assertTrue(output.entered.await(1, TimeUnit.SECONDS));
        assertTrue(output.closed.await(1, TimeUnit.SECONDS));
    }

    @Test public void launchReadFailureWarnsAgainstManualLaunch() throws Exception
    {
        var failure = assertThrows(StartupCoordinator.AdvisedFailure.class,
            () -> starter(script -> new ProviderProcess(new InputStream() {
                @Override public int read() throws IOException { throw new IOException(OTHER_COMMAND); }
            }, 0, true), 1000).start());
        assertNoProcessData(failure);
        assertUncertain(failure.getMessage());
    }

    @Test public void stderrReadFailureDoesNotExposeItsCause() throws Exception
    {
        var failure = assertThrows(StartupCoordinator.AdvisedFailure.class,
            () -> starter(script -> new ProviderProcess(InputStream.nullInputStream(), new InputStream() {
                @Override public int read() throws IOException { throw new IOException(OTHER_COMMAND); }
            }, 1, true), 1000).start());
        assertTrue(failure.getMessage().contains("Cannot read Windows WMI launch output.")); //$NON-NLS-1$
        assertNoProcessData(failure);
        assertUncertain(failure.getMessage());
    }

    @Test(timeout = 3000) public void stderrHangAfterExitIsBoundedAndReaderIsCancelled() throws Exception
    {
        var errors = new HungOutput();
        var process = new ProviderProcess(InputStream.nullInputStream(), errors, 1, true);
        var failure = assertThrows(StartupCoordinator.AdvisedFailure.class,
            () -> starter(script -> process, 200).start());
        assertUncertain(failure.getMessage());
        assertTrue(process.killed);
        assertTrue(errors.entered.await(1, TimeUnit.SECONDS));
        assertTrue(errors.closed.await(1, TimeUnit.SECONDS));
    }

    private static final class DelayedOutput extends InputStream
    {
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        volatile Thread reader;
        @Override public int read()
        {
            reader = Thread.currentThread(); entered.countDown();
            boolean interrupted = false;
            while (true)
            {
                try { release.await(); break; }
                catch (InterruptedException e) { interrupted = true; }
            }
            if (interrupted) { Thread.currentThread().interrupt(); }
            return -1;
        }
    }

    @Test(timeout = 3000) public void cleanupReapsForcedProviderAndJoinsItsOutputReader() throws Exception
    {
        var output = new DelayedOutput();
        var errors = new DelayedOutput();
        AtomicInteger waits = new AtomicInteger();
        var warnings = new ArrayList<String>();
        var process = new ProviderProcess(output, errors, 0, false) {
            @Override public boolean waitFor(long timeout, TimeUnit unit) throws InterruptedException
            {
                assertTrue(timeout > 0);
                if (waits.incrementAndGet() == 1)
                {
                    assertTrue(output.entered.await(1, TimeUnit.SECONDS));
                    assertTrue(errors.entered.await(1, TimeUnit.SECONDS));
                    return false;
                }
                assertTrue(killed);
                output.release.countDown();
                errors.release.countDown();
                return true;
            }
        };
        try
        {
            var probe = new WindowsEdtStarter.WmiProbe(true, script -> process, 1000, 100, warnings::add);
            assertThrows(IOException.class, () -> probe.run("", "launch")); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals(2, waits.get());
            assertFalse("Cleanup must join the actual thread, not just cancel its Future", //$NON-NLS-1$
                output.reader.isAlive());
            assertFalse(errors.reader.isAlive());
            assertTrue(warnings.toString(), warnings.isEmpty());
        }
        finally { output.release.countDown(); errors.release.countDown(); }
    }

    @Test(timeout = 3000) public void cleanupLogsAnUnresponsiveProviderAndReaderWithinItsBounds() throws Exception
    {
        var output = new DelayedOutput();
        var warnings = new ArrayList<String>();
        AtomicInteger waits = new AtomicInteger();
        var process = new ProviderProcess(output, 0, false) {
            @Override public boolean waitFor(long timeout, TimeUnit unit) throws InterruptedException
            {
                assertTrue(output.entered.await(1, TimeUnit.SECONDS));
                if (waits.incrementAndGet() == 2)
                {
                    assertTrue(killed);
                    assertEquals(20, unit.toMillis(timeout));
                }
                return false;
            }
        };
        try
        {
            var probe = new WindowsEdtStarter.WmiProbe(true, script -> process, 1000, 20, warnings::add);
            assertThrows(IOException.class, () -> probe.run("", "launch")); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals(2, waits.get());
            assertEquals(2, warnings.size());
            assertTrue(warnings.get(0).contains("provider did not exit")); //$NON-NLS-1$
            assertTrue(warnings.get(1).contains("reader did not exit")); //$NON-NLS-1$
        }
        finally
        {
            output.release.countDown();
            if (output.reader != null) { output.reader.join(1000); assertFalse(output.reader.isAlive()); }
        }
    }

    @Test public void interruptedLaunchStillCleansUpAndPreservesTheInterrupt() throws Exception
    {
        AtomicInteger waits = new AtomicInteger();
        var process = new ProviderProcess("", 0, false) { //$NON-NLS-1$
            @Override public boolean waitFor(long timeout, TimeUnit unit) throws InterruptedException
            {
                if (waits.incrementAndGet() == 1) { throw new InterruptedException("cancelled"); } //$NON-NLS-1$
                assertTrue(killed);
                return true;
            }
        };
        try
        {
            var failure = assertThrows(StartupCoordinator.AdvisedFailure.class,
                () -> starter(script -> process, 1000).start());
            assertUncertain(failure.getMessage());
            assertEquals(2, waits.get());
            assertTrue(Thread.currentThread().isInterrupted());
        }
        finally { Thread.interrupted(); }
    }

    private static InputStream closingInput(String text, CountDownLatch drained)
    {
        return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)) {
            @Override public void close() { drained.countDown(); }
        };
    }

    @Test(timeout = 3000) public void bothPipesDrainWhileTheProviderIsStillRunning() throws Exception
    {
        var drained = new CountDownLatch(2);
        String text = "diagnostic".repeat(16384); //$NON-NLS-1$
        Process process = new ProviderProcess(closingInput(text, drained), closingInput(text, drained), 0, true) {
            @Override public boolean waitFor(long timeout, TimeUnit unit) throws InterruptedException
            { return drained.await(timeout, unit); }
        };
        var probe = new WindowsEdtStarter.WmiProbe(true, script -> process, 1000);
        assertEquals(text, probe.run("", "launch")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test(timeout = 3000) public void stderrDiagnosticsAreBoundedAndDiscardFreeText() throws Exception
    {
        var drained = new CountDownLatch(2);
        String stderr = "Access denied\nWMI provider failed (HRESULT -2147024891)\n" //$NON-NLS-1$
            + (otherRow() + "\n" + OTHER_COMMAND + "\n").repeat(4096); //$NON-NLS-1$ //$NON-NLS-2$
        Process process = new ProviderProcess(closingInput(otherRow(), drained), closingInput(stderr, drained),
            5, true) {
            @Override public boolean waitFor(long timeout, TimeUnit unit) throws InterruptedException
            { return drained.await(timeout, unit); }
        };
        var probe = new WindowsEdtStarter.WmiProbe(true, script -> process, 1000);
        var failure = assertThrows(IOException.class,
            () -> probe.run("", "process listing")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Windows WMI process listing failed (exit 5): Access denied; " //$NON-NLS-1$
            + "WMI provider failed (HRESULT -2147024891)", failure.getMessage()); //$NON-NLS-1$
        assertNoProcessData(failure);
        assertEquals(0, drained.getCount());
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
            registry.directory().resolve("socket").toString(), "secret", null)); //$NON-NLS-1$ //$NON-NLS-2$
        var coordinator = new StartupCoordinator(registry, starter(script -> {
            throw new AssertionError("Attaching to a live endpoint must not require WMI"); //$NON-NLS-1$
        }, 1000));
        assertEquals(StartupCoordinator.CONNECTING, coordinator.ensureStarted());
    }

    @Test public void failedLaunchKeepsTheUncertainClaimWithoutAnotherLaunch() throws Exception
    {
        AtomicInteger calls = new AtomicInteger();
        var coordinator = new StartupCoordinator(registry, starter(script -> {
            String reply = calls.incrementAndGet() == 1 ? "" : "invalid launch reply"; //$NON-NLS-1$ //$NON-NLS-2$
            return new ProviderProcess(reply, 0, true);
        }, 1000));
        assertThrows(StartupCoordinator.AdvisedFailure.class, coordinator::ensureStarted);
        assertNotNull(registry.readStartupClaim());
        assertEquals(StartupCoordinator.STARTING, coordinator.ensureStarted());
        assertEquals("One listing and one WMI launch; no ordinary child fallback", 2, calls.get()); //$NON-NLS-1$
    }

    private void assertBootstrapAdvice(java.util.function.Supplier<ProviderProcess> failure, String reason,
        boolean listingFails, String advice)
        throws Exception
    {
        AtomicInteger calls = new AtomicInteger();
        var output = new ByteArrayOutputStream();
        var catalog = JsonParser.parseString("{\"versions\":[\"2025-11-25\"],\"initialize\":{" //$NON-NLS-1$
            + "\"protocolVersion\":\"2025-11-25\",\"capabilities\":{\"tools\":{}}," //$NON-NLS-1$
            + "\"serverInfo\":{\"name\":\"test\",\"version\":\"1\"}},\"tools\":{\"tools\":[{" //$NON-NLS-1$
            + "\"name\":\"read\",\"inputSchema\":{\"type\":\"object\"}}]}}").getAsJsonObject(); //$NON-NLS-1$
        try (var bootstrap = new StdioBootstrap(registry, starter(script -> {
            return calls.incrementAndGet() == 1 && !listingFails
                ? new ProviderProcess("", 0, true) : failure.get(); //$NON-NLS-1$
        }, 200), output, catalog))
        {
            bootstrap.accept(TestFrames.initialize("1")); bootstrap.accept(TestFrames.initialized()); //$NON-NLS-1$
            AtomicInteger request = new AtomicInteger(2);
            Poller.waitUntil("WMI failure reports the appropriate recovery advice", () -> { //$NON-NLS-1$
                try
                {
                    String id = Integer.toString(request.getAndIncrement());
                    bootstrap.accept(TestFrames.call(id, "read")); //$NON-NLS-1$
                }
                catch (IOException e) { throw new AssertionError(e); }
                return output.toString(StandardCharsets.UTF_8).contains(advice);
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
                if (!text.contains(advice)) { continue; }
                assertTrue(result.get("isError").getAsBoolean()); //$NON-NLS-1$
                assertTrue(text, text.contains(reason));
                assertTrue(text, text.endsWith(McpConstants.NOTHING_RAN));
                if (advice.equals(StartupCoordinator.UNCERTAIN_START))
                { assertWaitAndCheck(text); }
                advised = true;
            }
            assertTrue(advised);
            if (listingFails)
            {
                assertTrue(calls.get() >= 1);
                assertNull(registry.readStartupClaim());
            }
            else { assertEquals(2, calls.get()); }
            assertNoProcessData(output.toString(StandardCharsets.UTF_8));
        }
    }

    @Test public void wmiLaunchTimeoutWarnsAgainstManualLaunchOnTheWire() throws Exception
    {
        assertBootstrapAdvice(() -> new ProviderProcess("", 0, false), //$NON-NLS-1$
            "WMI launch timed out", false, StartupCoordinator.UNCERTAIN_START); //$NON-NLS-1$
    }

    @Test(timeout = 5000) public void wmiOutputHangWarnsAgainstManualLaunchOnTheWire() throws Exception
    {
        assertBootstrapAdvice(() -> new ProviderProcess(new HungOutput(), 0, true),
            "WMI launch timed out", false, StartupCoordinator.UNCERTAIN_START); //$NON-NLS-1$
    }

    @Test public void wmiRefusalDegradesToOpenWorkspaceOnTheWire() throws Exception
    {
        assertBootstrapAdvice(() -> new ProviderProcess("", //$NON-NLS-1$
            "WMI Create failed: 2", 64, true), //$NON-NLS-1$
            "WMI Create failed: 2", false, StartupCoordinator.ASK_TO_OPEN_WORKSPACE); //$NON-NLS-1$
    }

    @Test public void wmiListingFailureWarnsAgainstManualLaunchOnTheWire() throws Exception
    {
        assertBootstrapAdvice(() -> new ProviderProcess(otherRow(),
            "Access denied\n" + OTHER_COMMAND + "\n" + otherRow(), 1, true), //$NON-NLS-1$ //$NON-NLS-2$
            "process listing failed (exit 1)", true, StartupCoordinator.UNCERTAIN_START); //$NON-NLS-1$
    }

    @Test public void wmiListingTimeoutWarnsAgainstManualLaunchOnTheWire() throws Exception
    {
        assertBootstrapAdvice(() -> new ProviderProcess("", 0, false), //$NON-NLS-1$
            "process listing timed out", true, StartupCoordinator.UNCERTAIN_START); //$NON-NLS-1$
    }

    @Test public void malformedWmiListingWarnsAgainstManualLaunchOnTheWire() throws Exception
    {
        assertBootstrapAdvice(() -> new ProviderProcess(otherRow() + "\n" + OTHER_COMMAND, 0, true), //$NON-NLS-1$
            "Invalid WMI process listing.", true, StartupCoordinator.UNCERTAIN_START); //$NON-NLS-1$
    }

    @Test public void uncertainLaunchRetriesTheCoordinatorAndRecoversInTheSameClient() throws Exception
    {
        assertBootstrapLaunchRetry(new StartupCoordinator.AdvisedFailure(
            "Unknown launch outcome. " + StartupCoordinator.UNCERTAIN_START)); //$NON-NLS-1$
    }

    @Test public void genericLaunchFailureCanRecoverAfterItsInspectionAdvice() throws Exception
    { assertBootstrapLaunchRetry(new IOException("Provider failed.")); } //$NON-NLS-1$

    @Test public void advisedLaunchRefusalCanRecoverAfterTheRetryDelay() throws Exception
    {
        assertBootstrapLaunchRetry(new StartupCoordinator.AdvisedFailure(
            "Provider refused. " + StartupCoordinator.ASK_TO_OPEN_WORKSPACE)); //$NON-NLS-1$
    }

    private void assertBootstrapLaunchRetry(IOException failure) throws Exception
    {
        var output = new ByteArrayOutputStream();
        AtomicLong now = new AtomicLong();
        AtomicInteger listings = new AtomicInteger(), starts = new AtomicInteger();
        var starter = new StartupCoordinator.Starter() {
            @Override public Long runningFor() throws IOException
            {
                int probe = listings.incrementAndGet();
                if (probe == 2) { throw new IOException("Listing unavailable."); } //$NON-NLS-1$
                return probe == 3 ? ProcessHandle.current().pid() : null;
            }
            @Override public StartupCoordinator.Started start() throws IOException
            {
                if (starts.incrementAndGet() == 1) { throw failure; }
                return new StartupCoordinator.Started(ProcessHandle.current().pid(),
                    ProcessHandle.current().info().startInstant().orElseThrow().toString());
            }
        };
        var catalog = JsonParser.parseString("{\"versions\":[\"2025-11-25\"],\"initialize\":{" //$NON-NLS-1$
            + "\"protocolVersion\":\"2025-11-25\",\"capabilities\":{\"tools\":{}}," //$NON-NLS-1$
            + "\"serverInfo\":{\"name\":\"test\",\"version\":\"1\"}},\"tools\":{\"tools\":[{" //$NON-NLS-1$
            + "\"name\":\"read\",\"inputSchema\":{\"type\":\"object\"}}]}}").getAsJsonObject(); //$NON-NLS-1$
        try (var bootstrap = new StdioBootstrap(() -> registry, starter, output, catalog, false, null, now::get))
        {
            bootstrap.accept(TestFrames.initialize("1")); bootstrap.accept(TestFrames.initialized()); //$NON-NLS-1$
            assertTrue(bootstrapReply(bootstrap, output, 2).contains(McpConstants.NOTHING_RAN));
            String cached = bootstrapReply(bootstrap, output, 3);
            assertTrue(cached, cached.contains(failure.getMessage()));
            assertTrue(cached, cached.endsWith(McpConstants.NOTHING_RAN));
            String claim = Files.readString(registry.claimPath());
            long delay = TimeUnit.SECONDS.toNanos(StartupCoordinator.START_RETRY_SECONDS);
            now.set(delay - 1);
            assertEquals(cached, bootstrapReply(bootstrap, output, 4));
            assertEquals(1, listings.get()); assertEquals(1, starts.get());
            now.set(delay);
            // Expiring the failure must re-enter the coordinator; the recent claim still prevents another launch.
            assertEquals(StartupCoordinator.STARTING, bootstrapReply(bootstrap, output, 5));
            assertEquals(claim, Files.readString(registry.claimPath()));
            assertEquals(1, listings.get()); assertEquals(1, starts.get());
            String expired = "{\"requested\":\"" + Instant.now() //$NON-NLS-1$
                .minus(EndpointRegistry.CLAIM_WINDOW).minusSeconds(1) + "\"}"; //$NON-NLS-1$
            EndpointRegistry.atomicWrite(registry.claimPath(), expired);
            String unknown = bootstrapReply(bootstrap, output, 6);
            assertWaitAndCheck(unknown);
            assertTrue(unknown, unknown.contains("Listing unavailable.")); //$NON-NLS-1$
            assertTrue(unknown, unknown.endsWith(McpConstants.NOTHING_RAN));
            assertEquals(expired, Files.readString(registry.claimPath()));
            assertEquals(2, listings.get()); assertEquals(1, starts.get());
            // Even with an expired claim and no workspace lock, a listed EDT prevents a duplicate start.
            assertEquals(StartupCoordinator.startingElsewhere(ProcessHandle.current().pid()),
                bootstrapReply(bootstrap, output, 7));
            assertEquals(expired, Files.readString(registry.claimPath()));
            assertEquals(3, listings.get()); assertEquals(1, starts.get());
            assertEquals(StartupCoordinator.STARTING, bootstrapReply(bootstrap, output, 8));
            assertEquals(4, listings.get()); assertEquals(2, starts.get());
            assertEquals(Long.valueOf(ProcessHandle.current().pid()), registry.readStartupClaim().pid());
            assertEquals(StartupCoordinator.STARTING, bootstrapReply(bootstrap, output, 9));
            assertEquals(4, listings.get()); assertEquals(2, starts.get());
        }
    }

    /** Waits for both the response and its attach worker to finish before the test advances time or the claim. */
    private static String bootstrapReply(StdioBootstrap bootstrap, ByteArrayOutputStream output, int id)
        throws Exception
    {
        var field = StdioBootstrap.class.getDeclaredField("attaching"); //$NON-NLS-1$
        field.setAccessible(true);
        var attaching = (java.util.concurrent.atomic.AtomicBoolean)field.get(bootstrap);
        bootstrap.accept(TestFrames.call(Integer.toString(id), "read")); //$NON-NLS-1$
        Poller.waitUntil("the bootstrap response and completed attach", //$NON-NLS-1$
            () -> !attaching.get() && bootstrapResponse(output, id) != null);
        return bootstrapResponse(output, id);
    }

    private static String bootstrapResponse(ByteArrayOutputStream output, int id)
    {
        try
        {
            var input = new ByteArrayInputStream(output.toByteArray());
            for (String frame = JsonFrames.read(input); frame != null; frame = JsonFrames.read(input))
            {
                var message = JsonParser.parseString(frame).getAsJsonObject();
                if (!message.has("id") || message.get("id").getAsInt() != id) { continue; } //$NON-NLS-1$ //$NON-NLS-2$
                var result = message.getAsJsonObject("result"); //$NON-NLS-1$
                assertTrue(result.get("isError").getAsBoolean()); //$NON-NLS-1$
                return result.getAsJsonArray("content").get(0).getAsJsonObject() //$NON-NLS-1$
                    .get("text").getAsString(); //$NON-NLS-1$
            }
            return null;
        }
        catch (IOException e) { throw new AssertionError(e); }
    }
}
