/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.repository;

import java.io.IOException;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import com.ditrix.edt.mcp.server.utils.ExternalProcess;

/**
 * Starts the Designer process and waits for it: the seam unit tests replace with a fake Designer that reads the
 * {@code /@} file and writes a prepared {@code /Out} log. The production launcher kills the process tree on time-out
 * and on interrupt before it returns or throws, so the files can be deleted right after.
 */
@FunctionalInterface
interface DesignerProcessLauncher
{
    /** The production launcher: {@link ProcessBuilder} and {@link ExternalProcess#await}. */
    DesignerProcessLauncher PROCESS = (argv, timeoutMs) -> launch(argv, timeoutMs, ProcessWatch::start,
        ExternalProcess::await);

    /** Starts a process: a seam of {@link #launch}. */
    @FunctionalInterface
    interface Starter
    {
        ProcessWatch start(List<String> argv) throws Exception;
    }

    /** Waits for a process: a seam of {@link #launch}. */
    @FunctionalInterface
    interface Awaiter
    {
        ExternalProcess.Result await(Process process, long timeoutMs, ExternalProcess.InputWriter input)
            throws Exception; // NOSONAR test seam over platform calls that throw unrelated checked exceptions
    }

    /**
     * Starts the process, waits for it and turns a failure after the start into {@link StartedButUnreadException}.
     * <p>
     * While the process runs, its descendants are collected: when waiting fails after the parent exited (a child
     * still holds the output pipe, so the reader does not finish), the parent's descendants are no longer
     * reachable from it, so the collected ones are stopped here - otherwise a Designer child would go on changing the
     * repository after the lock is released and the files are deleted.
     */
    static ExternalProcess.Result launch(List<String> argv, long timeoutMs, Starter starter,
        Awaiter awaiter) throws Exception
    {
        ProcessWatch watch = starter.start(argv);
        ExternalProcess.Result result;
        try
        {
            result = awaiter.await(watch.process(), timeoutMs, child -> child.getOutputStream().close());
        }
        catch (InterruptedException e)
        {
            watch.stopChildren();
            watch.close();
            throw e;
        }
        catch (Exception e)
        {
            // E.g. an output reader that did not finish after the process exited: Designer ran, its result is unread.
            watch.stopChildren();
            watch.close();
            throw new StartedButUnreadException(e);
        }
        try
        {
            // The parent exited normally, but a child may outlive it with its streams closed or redirected: the
            // result would read as a success while Designer still works on the repository.
            // On time-out too: the awaiter stopped only the parent's current descendants, so a child orphaned
            // earlier is reachable only through the collected handles.
            boolean childStopped = watch.stopChildren();
            if (!result.timedOut() && childStopped)
            {
                throw new StartedButUnreadException(new IllegalStateException(
                    "a Designer child process was still running when the main process exited")); //$NON-NLS-1$
            }
            return result;
        }
        finally
        {
            watch.close();
        }
    }

    /** A started process and the descendants seen while it ran. */
    final class ProcessWatch implements AutoCloseable
    {
        private static final long POLL_MS = 20;
        private static final long STOP_WAIT_MS = 1000;

        private final Process process;
        private final Set<ProcessHandle> seen = ConcurrentHashMap.newKeySet();
        private final Thread poller;
        private volatile boolean closed;

        private ProcessWatch(Process process)
        {
            this.process = process;
            poller = new Thread(this::poll, "EDT-MCP Designer child watcher"); //$NON-NLS-1$
            poller.setDaemon(true);
        }

        static ProcessWatch start(List<String> argv) throws IOException
        {
            ProcessWatch watch = new ProcessWatch(new ProcessBuilder(argv).start());
            watch.poller.start();
            return watch;
        }

        Process process()
        {
            return process;
        }

        /**
         * Stops every descendant seen so far that is still alive (the process itself is stopped by the awaiter): a
         * polite stop, a bounded wait, then a forced one.
         *
         * @return whether any of them was alive
         */
        boolean stopChildren()
        {
            collect();
            List<ProcessHandle> alive = seen.stream().filter(ProcessHandle::isAlive).toList();
            for (ProcessHandle handle : alive)
            {
                handle.destroy();
            }
            long deadline = System.nanoTime() + STOP_WAIT_MS * 1_000_000L;
            for (ProcessHandle handle : alive)
            {
                try
                {
                    handle.onExit().get(Math.max(1, (deadline - System.nanoTime()) / 1_000_000L),
                        TimeUnit.MILLISECONDS);
                }
                catch (InterruptedException e)
                {
                    Thread.currentThread().interrupt();
                    break;
                }
                catch (Exception e)
                {
                    // Still alive after the wait: forced below.
                }
            }
            for (ProcessHandle handle : alive)
            {
                if (handle.isAlive())
                {
                    handle.destroyForcibly();
                }
            }
            return !alive.isEmpty();
        }

        private void poll()
        {
            while (!closed && process.isAlive())
            {
                collect();
                try
                {
                    Thread.sleep(POLL_MS);
                }
                catch (InterruptedException e)
                {
                    // The watcher thread ends here; keep the interrupt on it.
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }

        private void collect()
        {
            try (var children = process.descendants())
            {
                children.forEach(seen::add);
            }
            catch (RuntimeException e)
            {
                // No enumeration on this platform: nothing to collect.
            }
        }

        @Override
        public void close()
        {
            closed = true;
            poller.interrupt();
        }
    }

    /**
     * Designer was started, but waiting for it or reading its output failed: whether it changed the repository is not
     * known. The process tree is stopped before this is thrown.
     */
    final class StartedButUnreadException extends Exception
    {
        private static final long serialVersionUID = 1L;

        StartedButUnreadException(Throwable cause)
        {
            super("Designer was started, but its result could not be read.", cause); //$NON-NLS-1$
        }
    }

    /**
     * @param argv the command line: the executable, {@code DESIGNER}, {@code /@} and the parameter file
     * @param timeoutMs the time limit
     * @return the exit code and the captured output; {@code timedOut} when the limit ran out and the process was
     *     stopped
     * @throws InterruptedException when interrupted; the process is stopped first
     * @throws StartedButUnreadException when the process was started but could not be awaited or read
     * @throws Exception when the process cannot be started; nothing ran
     */
    ExternalProcess.Result run(List<String> argv, long timeoutMs) throws Exception; // NOSONAR test seam over platform calls that throw unrelated checked exceptions
}
