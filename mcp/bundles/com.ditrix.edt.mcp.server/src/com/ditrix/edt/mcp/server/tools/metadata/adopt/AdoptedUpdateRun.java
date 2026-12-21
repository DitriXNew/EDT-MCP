// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.metadata.adopt;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.swt.widgets.Display;

import com.ditrix.edt.mcp.server.host.DaemonThreads;
import com.ditrix.edt.mcp.server.host.HostKind;

/**
 * Runs EDT's update of an adopted object to its end, one update per extension at a time. The caller's wait is
 * bounded outside this class, by the tool's bounded UI hand-off; that hand-off keeps the call's execution permit
 * until the work here has really ended. On the UI thread the update runs on its own thread, as EDT's editor
 * command runs it, and the UI loop keeps running: EDT's form merge waits for comparison jobs.
 */
public final class AdoptedUpdateRun
{
    /** Extensions with an update running, kept until EDT's update returns. */
    private static final Set<String> IN_FLIGHT = ConcurrentHashMap.newKeySet();

    /** The update itself. */
    @FunctionalInterface
    public interface Work
    {
        void run() throws Exception; // NOSONAR EDT's update throws CoreException and runtime exceptions
    }

    /** The claim on one extension; {@link #close()} releases it once the update has ended. */
    public static final class Lease implements AutoCloseable
    {
        private final String extension;

        private Lease(String extension)
        {
            this.extension = extension;
        }

        @Override
        public void close()
        {
            IN_FLIGHT.remove(extension);
        }
    }

    private AdoptedUpdateRun()
    {
    }

    /**
     * Claims {@code extension} for an update.
     *
     * @return the lease, or {@code null} when an update of that extension is still running
     */
    public static Lease tryBegin(String extension)
    {
        return IN_FLIGHT.add(extension) ? new Lease(extension) : null;
    }

    /**
     * Runs {@code work} to its end.
     *
     * @return what the work threw, or {@code null}
     */
    public static Throwable runToEnd(Work work)
    {
        Display display = HostKind.current() == HostKind.HEADLESS ? null : Display.getCurrent();
        if (display == null)
        {
            return call(work);
        }
        return runOnWorker(work, new Pump()
        {
            @Override
            public boolean stopped()
            {
                return display.isDisposed();
            }

            @Override
            public void turn()
            {
                if (!display.readAndDispatch())
                {
                    display.sleep();
                }
            }

            @Override
            public void wake()
            {
                if (!display.isDisposed())
                {
                    display.wake();
                }
            }
        });
    }

    /** The UI event loop that keeps running while the worker updates. */
    interface Pump
    {
        boolean stopped();

        void turn();

        void wake();
    }

    /**
     * Runs {@code work} on its own thread and turns {@code pump} until it ends. Whatever the pump throws, the
     * worker is awaited first, so the extension's lease is never released while EDT's update still runs.
     */
    static Throwable runOnWorker(Work work, Pump pump)
    {
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread worker = DaemonThreads.named("EDT-MCP adopted object update").newThread(() -> { //$NON-NLS-1$
            try
            {
                failure.set(call(work));
            }
            finally
            {
                done.countDown();
                pump.wake();
            }
        });
        worker.start();
        try
        {
            while (done.getCount() > 0 && !pump.stopped())
            {
                pump.turn();
            }
        }
        finally
        {
            awaitUninterruptibly(done);
        }
        return failure.get();
    }

    private static Throwable call(Work work)
    {
        try
        {
            work.run();
            return null;
        }
        catch (Throwable t) // NOSONAR reported to the caller, which decides what to say
        {
            return t;
        }
    }

    private static void awaitUninterruptibly(CountDownLatch done)
    {
        boolean interrupted = false;
        while (done.getCount() > 0)
        {
            try
            {
                done.await();
            }
            catch (InterruptedException e)
            {
                interrupted = true;
            }
        }
        if (interrupted)
        {
            Thread.currentThread().interrupt();
        }
    }
}
