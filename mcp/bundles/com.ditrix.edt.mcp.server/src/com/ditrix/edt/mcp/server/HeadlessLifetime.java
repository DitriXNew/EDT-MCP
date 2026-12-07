// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2025-2026 DitriX
package com.ditrix.edt.mcp.server;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.utils.DaemonThreads;

/** Connection admission, tool leases and idle expiry share one lock. */
public final class HeadlessLifetime implements AutoCloseable
{
    public interface Timer { AutoCloseable schedule(Runnable task, long delayNanos); }
    public interface Lease extends AutoCloseable
    {
        @Override void close();

        /**
         * Gives a lease back, if there is one: a host without a lifetime - the windowed IDE - hands out none.
         *
         * @param lease the lease, or {@code null}
         */
        static void release(Lease lease)
        {
            if (lease != null)
            {
                lease.close();
            }
        }
    }

    /** The two independent owners of an admitted IPC call. */
    public record ToolRequest(Lease execution, Lease delivery) { }
    private final long idleNanos;
    private final Timer timer;
    private final Runnable shutdown;
    private final ScheduledExecutorService scheduler;
    private AutoCloseable deadline;
    private long generation;
    private int clients;
    private int tools;
    private boolean stopping;
    private boolean closed;
    private Runnable afterDrain;
    private final List<Runnable> preDrain = new ArrayList<>();
    private static final long CALLBACK_SECONDS = 3;

    public HeadlessLifetime(Duration idle, Runnable shutdown)
    {
        this(idle, null, shutdown);
    }

    public HeadlessLifetime(Duration idle, Timer timer, Runnable shutdown)
    {
        if (idle.isNegative()) { throw new IllegalArgumentException("Idle duration must be nonnegative"); }
        idleNanos = idle.toNanos();
        this.shutdown = shutdown;
        scheduler = timer == null
            ? DaemonThreads.timer(DaemonThreads.named("edt-mcp-headless-idle"), DaemonThreads.IDLE_THREAD_SECONDS) : null;
        this.timer = timer != null ? timer : (task, delay) -> {
            ScheduledFuture<?> future = scheduler.schedule(task, delay, TimeUnit.NANOSECONDS);
            return () -> future.cancel(false);
        };
        arm();
    }

    /** @return the lifetime of the headless host, or {@code null} in the windowed IDE and without a plugin context */
    public static HeadlessLifetime current()
    {
        Activator activator = Activator.getDefault();
        return activator == null ? null : activator.getHeadlessLifetime();
    }

    /**
     * The {@link #nestedTool} lease of the work an admitted call starts, from the lifetime there is: the one way such
     * work asks for it.
     *
     * @return the lease, or {@code null} where there is no headless lifetime (see {@link #current()})
     * @throws RejectedExecutionException with {@link McpConstants#HOST_SHUTTING_DOWN} when the drain admits nothing
     */
    public static Lease nestedToolOrRefuse()
    {
        return nestedToolOrRefuse(current());
    }

    /**
     * {@link #nestedToolOrRefuse()} of a given lifetime.
     *
     * @param lifetime the lifetime, or {@code null} for none
     * @return the lease, or {@code null} for no lifetime
     * @throws RejectedExecutionException with {@link McpConstants#HOST_SHUTTING_DOWN} when the drain admits nothing
     */
    public static Lease nestedToolOrRefuse(HeadlessLifetime lifetime)
    {
        Lease lease = lifetime == null ? null : lifetime.nestedTool();
        if (lifetime != null && lease == null) { throw new RejectedExecutionException(McpConstants.HOST_SHUTTING_DOWN); }
        return lease;
    }

    /** Whether shutdown has stopped admitting new operations. */
    public synchronized boolean isStopping() { return stopping; }

    public synchronized Lease connect() { return acquire(true); }

    /**
     * Admits a new top-level tool call. Refused once the drain has begun.
     *
     * @return the lease, or {@code null} when the call arrived after the drain started
     */
    public synchronized Lease tool() { return acquire(false); }

    /** Admits an IPC call once, reserving leases for both execution and response delivery. */
    public synchronized ToolRequest toolRequest()
    {
        if (stopping) { return null; }
        return new ToolRequest(acquire(false), acquire(false));
    }

    /**
     * Admits tool work started by an operation that is already running - the follow-up a tool
     * schedules after its own commit. While any lease is held the drain is still waiting for the
     * work in flight, so this nested work must be admitted or the operation fails halfway; once
     * every lease is released the drain completes and nothing further is admitted.
     *
     * @return the lease, or {@code null} when no operation is in flight
     */
    public synchronized Lease nestedTool()
    {
        // Normally a nested lease is just a lease. It only needs the drain exception once the
        // shutdown has begun, and then only while an operation is still in flight - the work it is
        // finishing. With nothing in flight there is nothing for it to belong to.
        if (!stopping) { return acquire(false); }
        return tools == 0 ? null : acquire(false, true);
    }

    private Lease acquire(boolean client) { return acquire(client, false); }

    private Lease acquire(boolean client, boolean nested)
    {
        // New work is refused once the drain began; a nested lease is the work the drain is
        // waiting for, so it is admitted while an operation is still in flight.
        if (stopping && (!nested || tools == 0)) { return null; }
        cancel();
        if (client) { clients++; } else { tools++; }
        return new Lease() {
            private boolean released;
            @Override public void close() {
                Runnable ready = null;
                synchronized (HeadlessLifetime.this) {
                    if (released) { return; }
                    released = true;
                    if (client) { clients--; } else { tools--; }
                    if (tools == 0 && afterDrain != null) {
                        ready = afterDrain;
                        afterDrain = null;
                    }
                    arm();
                }
                if (ready != null) { ready.run(); }
            }
        };
    }

    /** A bounded lease for long-running work; expiry requests a final checkpoint before release. */
    public synchronized Lease boundedLease(Duration maximumDuration, Runnable onExpiry)
    {
        long nanos = maximumDuration.toNanos();
        if (nanos <= 0) { throw new IllegalArgumentException("Lease duration must be positive"); }
        Objects.requireNonNull(onExpiry);
        Lease held = acquire(false);
        if (held == null) { throw new RejectedExecutionException(McpConstants.HOST_SHUTTING_DOWN); }
        AtomicBoolean finished = new AtomicBoolean();
        AutoCloseable expiry;
        try {
            expiry = timer.schedule(() -> {
                if (finished.compareAndSet(false, true)) {
                    try {
                        synchronized (HeadlessLifetime.this) { if (closed) { return; } }
                        runBounded(List.of(onExpiry));
                    } finally { held.close(); }
                }
            }, nanos);
        } catch (RuntimeException e) {
            held.close();
            throw e;
        }
        return () -> {
            if (finished.compareAndSet(false, true)) {
                try { expiry.close(); }
                catch (Exception e) { Activator.logError("Cannot cancel semantic lease expiry", e); }
                finally { held.close(); }
            }
        };
    }

    /** Register a callback before shutdown starts; unregistering is idempotent. */
    public synchronized Lease registerPreDrain(Runnable callback)
    {
        if (stopping) { throw new RejectedExecutionException(McpConstants.HOST_SHUTTING_DOWN); }
        Objects.requireNonNull(callback);
        Runnable entry = callback::run;
        preDrain.add(entry);
        return () -> { synchronized (HeadlessLifetime.this) { preDrain.remove(entry); } };
    }

    private static void runBounded(List<Runnable> callbacks)
    {
        var tasks = new ArrayList<FutureTask<Void>>();
        for (var callback : callbacks) {
            var task = new FutureTask<Void>(callback, null);
            tasks.add(task);
            DaemonThreads.named("edt-mcp-pre-drain").newThread(task).start();
        }
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(CALLBACK_SECONDS);
        for (var task : tasks) {
            try { task.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS); }
            catch (TimeoutException e) {
                task.cancel(true);
                Activator.logError("Headless lifetime callback timed out", e);
            }
            catch (ExecutionException e) { Activator.logError("Headless lifetime callback failed", e); }
            catch (InterruptedException e) {
                task.cancel(true);
                Thread.currentThread().interrupt();
                Activator.logError("Headless lifetime callback interrupted", e);
            }
        }
    }

    /**
     * Stop admitting connections and new top-level operations, but let the operations already
     * admitted finish - including the nested leases they take for their own follow-up work.
     */
    public void requestShutdown(Runnable drained)
    {
        List<Runnable> callbacks;
        synchronized (this) {
            if (stopping) { return; }
            stopping = true;
            cancel();
            callbacks = List.copyOf(preDrain);
            preDrain.clear();
        }
        // Do not hold the admission lock while callbacks release their leases.
        runBounded(callbacks);
        synchronized (this) {
            if (closed) { return; }
            if (tools != 0) { afterDrain = drained; return; }
        }
        drained.run();
    }

    private synchronized void arm()
    {
        if (stopping || idleNanos == 0 || clients != 0 || tools != 0) { return; }
        cancel();
        long expected = generation;
        deadline = timer.schedule(() -> expire(expected), idleNanos);
    }

    private void expire(long expected)
    {
        synchronized (this) {
            if (stopping || expected != generation || clients != 0 || tools != 0) { return; }
            stopping = true;
        }
        shutdown.run();
    }

    private void cancel()
    {
        generation++;
        if (deadline != null) {
            try { deadline.close(); } catch (Exception e) { Activator.logError("Cannot cancel headless idle timer", e); }
            deadline = null;
        }
    }

    @Override public synchronized void close()
    {
        stopping = true;
        closed = true;
        afterDrain = null;
        preDrain.clear();
        cancel();
        if (scheduler != null) { scheduler.shutdownNow(); }
    }
}
