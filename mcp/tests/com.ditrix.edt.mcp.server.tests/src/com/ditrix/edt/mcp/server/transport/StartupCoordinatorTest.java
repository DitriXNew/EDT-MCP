package com.ditrix.edt.mcp.server.transport;

import static org.junit.Assert.*;
import java.io.ByteArrayOutputStream;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.time.Instant;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.*;
import com.ditrix.edt.mcp.server.TestFrames;
import com.ditrix.edt.mcp.server.ipc.*;
import com.ditrix.edt.mcp.server.protocol.AgentTexts;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.google.gson.Gson;

public class StartupCoordinatorTest extends StdioTestSupport
{
    private void claim(EndpointRegistry registry, StartupCoordinator.Started process) throws Exception
    {
        var value = new java.util.HashMap<String, Object>();
        value.put("requested", Instant.now().toString()); value.put("process", process);
        EndpointRegistry.atomicWrite(registry.claimPath(), new Gson().toJson(value));
    }

    @Test public void unreadableEndpointDoesNotLaunchAnotherHost() throws Exception
    {
        var registry = registry(); AtomicInteger starts = new AtomicInteger();
        EndpointRegistry.atomicWrite(registry.recordPath(), "not an endpoint");
        var coordinator = new StartupCoordinator(registry, () -> { starts.incrementAndGet(); return null; });
        assertThrows(java.io.IOException.class, coordinator::ensureStarted);
        assertEquals(0, starts.get());
    }

    @Test public void corruptReadableClaimFallsThroughToWorkspaceOccupancy() throws Exception
    {
        var registry = registry(); var starts = new AtomicInteger();
        var coordinator = new StartupCoordinator(registry, () -> { starts.incrementAndGet(); return null; });
        EndpointRegistry.atomicWrite(registry.claimPath(), "not a startup claim");
        var metadata = Files.createDirectories(registry.workspace().resolve(".metadata"));
        try (var channel = FileChannel.open(metadata.resolve(".lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             var lock = channel.lock())
        {
            assertTrue(coordinator.ensureStarted().contains("already open"));
            assertEquals(0, starts.get());
        }
        assertEquals(StartupCoordinator.STARTING, coordinator.ensureStarted());
        assertEquals(1, starts.get());
    }

    @Test public void recentClaimWithKnownDeadIdentityRecoversImmediately() throws Exception
    {
        var registry = registry(); AtomicInteger starts = new AtomicInteger();
        var coordinator = new StartupCoordinator(registry, () -> {
            starts.incrementAndGet(); return new StartupCoordinator.Started(Long.MAX_VALUE, Instant.EPOCH.toString());
        });
        coordinator.ensureStarted(); assertEquals(1, starts.get());
        assertEquals(StartupCoordinator.STARTING, coordinator.ensureStarted());
        assertEquals("A known-dead launch must not consume the 180-second lease", 2, starts.get());
    }

    @Test public void recentUncertainAndLiveClaimsStillPreventAnotherLaunch() throws Exception
    {
        var registry = registry(); AtomicInteger starts = new AtomicInteger();
        var coordinator = new StartupCoordinator(registry, () -> { starts.incrementAndGet(); return null; });
        claim(registry, null); assertEquals(StartupCoordinator.STARTING, coordinator.ensureStarted());
        claim(registry, new StartupCoordinator.Started(ProcessHandle.current().pid(),
            ProcessHandle.current().info().startInstant().orElseThrow().toString()));
        assertEquals(StartupCoordinator.STARTING, coordinator.ensureStarted());
        assertEquals(0, starts.get());
    }

    @Test public void knownDeadClaimStillRespectsAnOccupiedWorkspace() throws Exception
    {
        var registry = registry(); AtomicInteger starts = new AtomicInteger();
        var metadata = Files.createDirectories(registry.workspace().resolve(".metadata"));
        claim(registry, new StartupCoordinator.Started(Long.MAX_VALUE, Instant.EPOCH.toString()));
        try (var channel = FileChannel.open(metadata.resolve(".lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             var lock = channel.lock())
        {
            var coordinator = new StartupCoordinator(registry, () -> { starts.incrementAndGet(); return null; });
            assertTrue(coordinator.ensureStarted().contains("already open"));
            assertEquals(0, starts.get());
        }
    }

    private static StartupCoordinator.Starter starter(AtomicInteger starts, java.util.concurrent.Callable<Long> running)
    {
        return new StartupCoordinator.Starter()
        {
            @Override public StartupCoordinator.Started start() { starts.incrementAndGet(); return null; }
            @Override public Long runningFor() throws Exception { return running.call(); }
        };
    }

    @Test public void anEdtStartedElsewhereForThisWorkspaceIsNotStartedAgain() throws Exception
    {
        var registry = registry(); AtomicInteger starts = new AtomicInteger();
        String answer = new StartupCoordinator(registry, starter(starts, () -> 4242L)).ensureStarted();
        assertTrue(answer, answer.contains("already starting (process 4242)")
            && answer.endsWith(McpConstants.NOTHING_RAN_RETRY_IS_SAFE));
        assertEquals(0, starts.get());
        assertFalse("No claim is taken for an EDT this bootstrap did not start", Files.exists(registry.claimPath()));
    }

    @Test public void anUnreadableProcessListPreventsStartupUntilListingRecovers() throws Exception
    {
        var registry = registry(); AtomicInteger starts = new AtomicInteger();
        AtomicInteger listings = new AtomicInteger();
        var coordinator = new StartupCoordinator(registry, starter(starts, () -> {
            if (listings.incrementAndGet() == 1) { throw new java.io.IOException("WMI down"); } //$NON-NLS-1$
            return null;
        }));
        String answer = coordinator.ensureStarted();
        assertTrue(answer, answer.contains("WMI down")); //$NON-NLS-1$
        assertUnknownStartupAdvice(answer);
        assertEquals(0, starts.get());
        assertFalse(Files.exists(registry.claimPath()));
        assertEquals(StartupCoordinator.STARTING, coordinator.ensureStarted());
        assertEquals(1, starts.get());
    }

    private static void assertUnknownStartupAdvice(String answer)
    {
        assertTrue(answer, answer.contains(AgentTexts.uncertainEdtStartup(15)));
        assertTrue(answer, answer.endsWith(McpConstants.NOTHING_RAN));
        assertFalse(answer, answer.contains("open this workspace in EDT")); //$NON-NLS-1$
    }

    private void assertUnknownStartupOnTheWire(EndpointRegistry registry, StartupCoordinator.Starter starter,
        String answer) throws Exception
    {
        var output = new ByteArrayOutputStream();
        try (var bootstrap = new StdioBootstrap(registry, starter, output, catalog()))
        {
            bootstrap.accept(TestFrames.initialize("1")); bootstrap.accept(TestFrames.initialized()); //$NON-NLS-1$
            bootstrap.accept(TestFrames.call("2", "read")); //$NON-NLS-1$ //$NON-NLS-2$
            assertRefusal(output, 2, answer);
            bootstrap.accept(TestFrames.call("3", "read")); //$NON-NLS-1$ //$NON-NLS-2$
            assertRefusal(output, 3, answer);
        }
    }

    @Test public void anUnreadableClaimAsksForARecheckWithoutProbingOrLaunching() throws Exception
    {
        var registry = registry(); var starts = new AtomicInteger(); var launching = new AtomicInteger();
        Files.createDirectory(registry.claimPath());
        assertThrows(java.io.IOException.class, registry::readStartupClaim);
        var starter = starter(starts, () -> {
            fail("An unreadable claim must prevent the listing as well as the launch"); return null; //$NON-NLS-1$
        });
        var coordinator = new StartupCoordinator(registry, starter);
        String answer = coordinator.ensureStarted(launching::incrementAndGet);
        assertTrue(answer, answer.contains("Cannot probe the EDT startup claim")); //$NON-NLS-1$
        assertUnknownStartupAdvice(answer);
        assertUnknownStartupOnTheWire(registry, starter, answer);
        assertEquals(0, starts.get());
        assertEquals(0, launching.get());
        assertTrue(Files.isDirectory(registry.claimPath()));
    }

    @Test public void anUnknownWorkspaceLockAsksForARecheckWithoutProbingOrLaunching() throws Exception
    {
        var registry = registry(); var starts = new AtomicInteger(); var launching = new AtomicInteger();
        Files.createDirectories(registry.workspace().resolve(".metadata/.lock")); //$NON-NLS-1$
        assertEquals(EndpointRegistry.LockState.UNKNOWN, registry.workspaceLockState());
        var starter = starter(starts, () -> {
            fail("An unknown workspace lock must prevent the listing as well as the launch"); return null; //$NON-NLS-1$
        });
        var coordinator = new StartupCoordinator(registry, starter);
        String answer = coordinator.ensureStarted(launching::incrementAndGet);
        assertUnknownStartupAdvice(answer);
        assertUnknownStartupOnTheWire(registry, starter, answer);
        assertEquals(0, starts.get());
        assertEquals(0, launching.get());
        assertFalse(Files.exists(registry.claimPath()));
    }

    @Test public void aHeadlessEdtWhoseIpcIsNotReadyIsToldWhenToRetryLikeAWindowedOne()
    {
        var headless = new WindowsEdtStarter(Path.of("edt"), Path.of("workspace"), null, true); //$NON-NLS-1$ //$NON-NLS-2$
        // The windowed default, with the log in place of the window: the same fact and the same step before a retry,
        // in the words the agent reads.
        assertEquals("Headless EDT is running but IPC is not ready. Ask the user to inspect the EDT workspace log. " //$NON-NLS-1$
            + "Retry the same call once that is done.", headless.notReadyMessage()); //$NON-NLS-1$
        assertEquals("EDT is running but IPC is not ready. Ask the user to inspect the EDT window for a blocking dialog. " //$NON-NLS-1$
            + "Retry the same call once that is done.", //$NON-NLS-1$
            new WindowsEdtStarter(Path.of("edt"), Path.of("workspace"), null, false).notReadyMessage()); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test public void workspaceLaunchMatchingFollowsWindowsArguments()
    {
        Path ws = Path.of("D:\\WS\\My Space");
        assertTrue(WindowsEdtStarter.launchesWorkspace("\"C:\\EDT\\1cedt.exe\" -clean -data \"D:\\WS\\My Space\"", ws));
        assertTrue(WindowsEdtStarter.launchesWorkspace("javaw.exe -jar plugins/launcher.jar -DATA \"d:/ws/my space/\"", ws));
        assertFalse("A longer sibling path is another workspace",
            WindowsEdtStarter.launchesWorkspace("1cedt.exe -data \"D:\\WS\\My Space2\"", ws));
        assertFalse("A stdio bootstrap names the workspace but is not an EDT",
            WindowsEdtStarter.launchesWorkspace("1cedtc.exe -startup C:\\Users\\u\\EDT-MCP\\bootstrap\\x\\edt-mcp-bootstrap.jar -data \"D:\\WS\\My Space\"", ws));
        assertFalse("-data without a value", WindowsEdtStarter.launchesWorkspace("1cedt.exe -data", ws));
    }

    @Test public void startupMutexAllowsOneStarterAcrossRacingClients() throws Exception
    {
        var registry = registry(); AtomicInteger starts = new AtomicInteger();
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        var first = new StartupCoordinator(registry, () -> { starts.incrementAndGet(); entered.countDown(); release.await(); return null; });
        var second = new StartupCoordinator(registry, () -> { starts.incrementAndGet(); return null; });
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try
        {
            Future<String> result = executor.submit(() -> first.ensureStarted()); assertTrue(entered.await(3, TimeUnit.SECONDS));
            assertTrue(second.ensureStarted().contains("starting")); release.countDown();
            assertTrue(result.get(3, TimeUnit.SECONDS).contains("starting"));
            assertTrue(second.ensureStarted().contains("starting")); assertEquals(1, starts.get());
        }
        finally { release.countDown(); executor.shutdownNow(); }
    }

    @Test public void expiredClaimAndDeadRecordCanStartButLiveOwnerCannot() throws Exception
    {
        var registry = registry(); AtomicInteger starts = new AtomicInteger();
        var coordinator = new StartupCoordinator(registry, () -> { starts.incrementAndGet(); return null; });
        registry.publish(endpoint(registry, "crashed", Long.MAX_VALUE));
        EndpointRegistry.atomicWrite(registry.claimPath(), "{\"requested\":\"2000-01-01T00:00:00Z\"}");
        assertTrue(coordinator.ensureStarted().contains("starting")); assertEquals(1, starts.get());
        registry.publish(endpoint(registry, "live", ProcessHandle.current().pid()));
        coordinator.ensureStarted(); assertEquals(1, starts.get());
    }
}
