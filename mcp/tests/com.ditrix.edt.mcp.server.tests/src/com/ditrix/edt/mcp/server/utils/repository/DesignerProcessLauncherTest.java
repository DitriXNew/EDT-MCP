/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeoutException;

import org.junit.Assume;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.ditrix.edt.mcp.server.utils.ExternalProcess;

/** The production wrapping of {@link DesignerProcessLauncher#PROCESS}: a failure after the start. */
public class DesignerProcessLauncherTest
{
    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    @Test
    public void failureAfterTheStartIsStartedButUnreadAndStopsTheChild() throws Exception
    {
        Assume.assumeTrue(Files.isExecutable(Path.of("/bin/sh"))); //$NON-NLS-1$
        Path pidFile = temp.getRoot().toPath().resolve("child.pid"); //$NON-NLS-1$
        // The parent lives 1 s, so the watcher sees its child; the child outlives it and holds the output pipe.
        List<String> argv = List.of("/bin/sh", "-c", "sleep 60 & echo $! > '" + pidFile + "'; sleep 1; exit 0"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        DesignerProcessLauncher.Awaiter failing = (process, timeoutMs, input) -> {
            process.waitFor();
            throw new TimeoutException("reader did not finish"); //$NON-NLS-1$
        };
        DesignerProcessLauncher.StartedButUnreadException failure = assertThrows(
            DesignerProcessLauncher.StartedButUnreadException.class,
            () -> DesignerProcessLauncher.launch(argv, 30_000, DesignerProcessLauncher.ProcessWatch::start, failing));
        assertTrue(failure.getCause() instanceof TimeoutException);
        long pid = Long.parseLong(Files.readString(pidFile).strip());
        Optional<ProcessHandle> child = ProcessHandle.of(pid);
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (child.isPresent() && child.get().isAlive() && System.nanoTime() < deadline)
        {
            Thread.sleep(50);
        }
        assertFalse("the child Designer process was left running", child.isPresent() && child.get().isAlive()); //$NON-NLS-1$
    }

    @Test
    public void childSurvivingANormalExitIsStoppedAndNotASuccess() throws Exception
    {
        Assume.assumeTrue(Files.isExecutable(Path.of("/bin/sh"))); //$NON-NLS-1$
        Path pidFile = temp.getRoot().toPath().resolve("child.pid"); //$NON-NLS-1$
        // The child has its streams redirected, so the reader finishes and the parent exits 0: only the survivor shows.
        List<String> argv = List.of("/bin/sh", "-c", //$NON-NLS-1$ //$NON-NLS-2$
            "sleep 60 >/dev/null 2>&1 </dev/null & echo $! > '" + pidFile + "'; sleep 0.5; exit 0"); //$NON-NLS-1$ //$NON-NLS-2$
        DesignerProcessLauncher.StartedButUnreadException failure = assertThrows(
            DesignerProcessLauncher.StartedButUnreadException.class,
            () -> DesignerProcessLauncher.PROCESS.run(argv, 30_000));
        assertTrue(failure.getCause().getMessage(), failure.getCause().getMessage().contains("child process")); //$NON-NLS-1$
        long pid = Long.parseLong(Files.readString(pidFile).strip());
        Optional<ProcessHandle> child = ProcessHandle.of(pid);
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (child.isPresent() && child.get().isAlive() && System.nanoTime() < deadline)
        {
            Thread.sleep(50);
        }
        assertFalse("the child process was left running", child.isPresent() && child.get().isAlive()); //$NON-NLS-1$
        // The runner maps this exception to UNKNOWN with the child-process phrase.
        DesignerOutcome outcome = DesignerOutputParser.startedButUnread(failure.getCause().getMessage(), true);
        assertEquals(DesignerOutcome.Status.UNKNOWN, outcome.status());
        assertTrue(outcome.reason().contains("A Designer child process may still be running")); //$NON-NLS-1$
    }

    @Test
    public void childOrphanedBeforeTheTimeoutIsStoppedOnTimeout() throws Exception
    {
        Assume.assumeTrue(Files.isExecutable(Path.of("/bin/sh"))); //$NON-NLS-1$
        Path pidFile = temp.getRoot().toPath().resolve("child.pid"); //$NON-NLS-1$
        // An intermediate shell starts a redirected child, lives long enough to be seen and exits (orphaning the child), while the main process
        // stays alive past the time limit.
        List<String> argv = List.of("/bin/sh", "-c", //$NON-NLS-1$ //$NON-NLS-2$
            "(sleep 60 >/dev/null 2>&1 </dev/null & echo $! > '" + pidFile + "'; sleep 0.5); sleep 30"); //$NON-NLS-1$ //$NON-NLS-2$
        ExternalProcess.Result result = DesignerProcessLauncher.PROCESS.run(argv, 1500);
        assertTrue(result.timedOut());
        long pid = Long.parseLong(Files.readString(pidFile).strip());
        Optional<ProcessHandle> child = ProcessHandle.of(pid);
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (child.isPresent() && child.get().isAlive() && System.nanoTime() < deadline)
        {
            Thread.sleep(50);
        }
        assertFalse("the orphaned child was left running after the time-out", //$NON-NLS-1$
            child.isPresent() && child.get().isAlive());
    }

    @Test
    public void normalExitReturnsTheResult() throws Exception
    {
        Assume.assumeTrue(Files.isExecutable(Path.of("/bin/sh"))); //$NON-NLS-1$
        ExternalProcess.Result result = DesignerProcessLauncher.PROCESS.run(List.of("/bin/sh", "-c", "echo hi"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            10_000);
        assertNotNull(result);
        assertTrue(new String(result.stdout()).contains("hi")); //$NON-NLS-1$
    }

    @Test
    public void unstartableProcessIsAPlainFailure()
    {
        assertThrows(java.io.IOException.class,
            () -> DesignerProcessLauncher.PROCESS.run(List.of("/nonexistent/1cv8", "DESIGNER"), 1000)); //$NON-NLS-1$ //$NON-NLS-2$
    }
}
