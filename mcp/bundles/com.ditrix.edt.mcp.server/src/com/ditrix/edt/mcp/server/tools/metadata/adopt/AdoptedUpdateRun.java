// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.metadata.adopt;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.swt.widgets.Display;

import com.ditrix.edt.mcp.server.host.DaemonThreads;
import com.ditrix.edt.mcp.server.host.HostKind;
import com.ditrix.edt.mcp.server.utils.ServerTiming;

/**
 * Runs EDT's update of an adopted object on its own thread, as EDT's editor command does, and waits for it with a
 * deadline. On the UI thread the wait keeps the event loop running: EDT's form merge waits for comparison jobs,
 * and a UI thread blocked here could never serve them.
 */
public final class AdoptedUpdateRun
{
    /** How long a call waits for EDT's update before it answers that the update is still running. */
    public static final long DEADLINE_MS = ServerTiming.CLIENT_ANSWER_BUDGET_MS;

    /** How the wait ended. */
    public enum Outcome
    {
        /** The update returned; {@link Result#failure()} says whether it threw. */
        COMPLETED,
        /** The deadline passed first: the update may still be running and may still change the extension. */
        TIMED_OUT,
        /** The waiting thread was interrupted: the update may still be running. */
        INTERRUPTED
    }

    /** The outcome and, for a completed run, what the update threw or {@code null}. */
    public record Result(Outcome outcome, Throwable failure)
    {
    }

    /** The update itself. */
    @FunctionalInterface
    public interface Work
    {
        void run() throws Exception; // NOSONAR EDT's update throws CoreException and runtime exceptions
    }

    private AdoptedUpdateRun()
    {
    }

    /**
     * Runs {@code work} on a new daemon thread and waits for it at most {@code deadlineMs}.
     *
     * @param work the update
     * @param deadlineMs the wait, in milliseconds
     * @return how the wait ended
     */
    public static Result run(Work work, long deadlineMs)
    {
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread worker = DaemonThreads.named("EDT-MCP adopted object update").newThread(() -> { //$NON-NLS-1$
            try
            {
                work.run();
            }
            catch (Throwable t) // NOSONAR reported to the caller, which decides what to say
            {
                failure.set(t);
            }
            finally
            {
                done.countDown();
            }
        });
        worker.start();
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(1L, deadlineMs));
        Display display = HostKind.current() == HostKind.HEADLESS ? null : Display.getCurrent();
        try
        {
            boolean finished = display == null ? done.await(Math.max(1L, deadlineMs), TimeUnit.MILLISECONDS)
                : pump(display, done, deadline);
            return finished ? new Result(Outcome.COMPLETED, failure.get()) : new Result(Outcome.TIMED_OUT, null);
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            return new Result(Outcome.INTERRUPTED, null);
        }
    }

    private static boolean pump(Display display, CountDownLatch done, long deadline) throws InterruptedException
    {
        while (done.getCount() > 0)
        {
            if (System.nanoTime() >= deadline)
            {
                return false;
            }
            if (!display.readAndDispatch() && done.await(20L, TimeUnit.MILLISECONDS))
            {
                return true;
            }
        }
        return true;
    }
}
