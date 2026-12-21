// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2025-2026 DitriX
package com.ditrix.edt.mcp.server.host;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

import com.ditrix.edt.mcp.server.protocol.McpConstants;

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
    public static final Duration CALLBACK_BUDGET = Duration.ofSeconds(3);
    public static final Duration STOP_GRACE = Duration.ofSeconds(10);
    private final boolean expireLeases;
    private final long callbackNanos;
    private final long graceNanos;
    private final Consumer<String> warning;
    private final ThreadFactory callbackThreads;
    private final ThreadFactory coordinatorThreads;
    private final ThreadFactory leaseStopThreads;
    private final List<BoundedLease> bounded = new ArrayList<>();
    private CompletableFuture<Void> preDrainPhase;
    private boolean preDrainDone;

    public HeadlessLifetime(Duration idle, Runnable shutdown)
    {
        this(idle, null, shutdown);
    }

    public HeadlessLifetime(Duration idle, Timer timer, Runnable shutdown)
    {
        this(idle, timer, shutdown, true, CALLBACK_BUDGET, STOP_GRACE, Log::warning);
    }

    public static HeadlessLifetime windowed()
    {
        return new HeadlessLifetime(Duration.ZERO, null, () -> { }, false,
            CALLBACK_BUDGET, STOP_GRACE, Log::warning);
    }

    /** How long pre-drain callbacks may run, and how long the drain waits before it stops what is left. */
    record Budgets(Duration callback, Duration grace)
    {
    }

    /** The threads that run pre-drain callbacks, coordinate the drain and stop expired leases. */
    record Threads(ThreadFactory callback, ThreadFactory coordinator, ThreadFactory leaseStop)
    {
        Threads()
        {
            this(DaemonThreads.named("edt-mcp-pre-drain"));
        }

        Threads(ThreadFactory callback)
        {
            this(callback, DaemonThreads.named("edt-mcp-drain"));
        }

        Threads(ThreadFactory callback, ThreadFactory coordinator)
        {
            this(callback, coordinator, DaemonThreads.named("edt-mcp-lease-stop"));
        }
    }

    HeadlessLifetime(Duration idle, Timer timer, Runnable shutdown, boolean expireLeases,
        Duration callbackBudget, Duration grace, Consumer<String> warning)
    {
        this(idle, timer, shutdown, expireLeases, new Budgets(callbackBudget, grace), warning, new Threads());
    }

    HeadlessLifetime(Duration idle, Timer timer, Runnable shutdown, boolean expireLeases, Budgets budgets,
        Consumer<String> warning, Threads threads)
    {
        this.callbackThreads = Objects.requireNonNull(threads.callback());
        this.coordinatorThreads = Objects.requireNonNull(threads.coordinator());
        this.leaseStopThreads = Objects.requireNonNull(threads.leaseStop());
        this.expireLeases = expireLeases;
        callbackNanos = budgets.callback().toNanos();
        graceNanos = budgets.grace().toNanos();
        this.warning = warning;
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
        PluginContext activator = PluginState.current();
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
        if (closed || (stopping && (!nested || tools == 0))) { return null; }
        cancel();
        if (client) { clients++; } else { tools++; }
        return new Lease() {
            private boolean released;
            @Override public void close() {
                Runnable ready;
                synchronized (HeadlessLifetime.this) {
                    if (released) { return; }
                    released = true;
                    ready = releaseLocked(client);
                }
                if (ready != null) { ready.run(); }
            }
        };
    }

    /**
     * Counts a lease out; the caller holds this lifetime's monitor.
     *
     * @return the after-drain callback to run outside the monitor, or {@code null}
     */
    private Runnable releaseLocked(boolean client)
    {
        Runnable ready = null;
        if (client) { clients--; } else { tools--; }
        if (tools == 0 && preDrainDone && afterDrain != null) {
            ready = afterDrain;
            afterDrain = null;
        }
        arm();
        return ready;
    }

    /** A worker retains its lease until exit is confirmed or the stop grace expires. */
    public synchronized Lease boundedLease(Duration maximumDuration, Runnable onExpiry)
    {
        long nanos = maximumDuration.toNanos();
        if (nanos <= 0) { throw new IllegalArgumentException("Lease duration must be positive"); }
        Objects.requireNonNull(onExpiry);
        Lease held = acquire(false);
        if (held == null) { throw new RejectedExecutionException(McpConstants.HOST_SHUTTING_DOWN); }
        var lease = new BoundedLease(held, onExpiry);
        bounded.add(lease);
        try {
            if (expireLeases) { lease.expiry = timer.schedule(lease::expire, nanos); }
            return lease;
        } catch (RuntimeException e) {
            lease.close();
            throw e;
        }
    }

    private final class BoundedLease implements Lease
    {
        private final Lease held;
        private final Runnable onExpiry;
        private AutoCloseable expiry;
        private AutoCloseable grace;
        private boolean expiryRequested;

        BoundedLease(Lease held, Runnable onExpiry) { this.held = held; this.onExpiry = onExpiry; }

        void expire()
        {
            boolean inline = false;
            synchronized (HeadlessLifetime.this) {
                if (closed || stopping || expiryRequested || !bounded.contains(this)) { return; }
                expiryRequested = true;
                var tasks = startCallbacks(List.of(onExpiry));
                try {
                    leaseStopThreads.newThread(() -> {
                        awaitCallbacks(tasks);
                        armGraceOrRelease(this);
                    }).start();
                } catch (RuntimeException | Error e) { // NOSONAR a thread that cannot start falls back to the inline path
                    reportDrainFailure("Cannot start lease stop thread", e);
                    inline = true;
                }
            }
            // Without the waiting thread the grace starts at once; it still bounds the lease.
            if (inline) { armGraceOrRelease(this); }
        }

        // All timer admission and cancellation is serialized with lifetime close.
        void armGrace()
        {
            if (closed || grace != null || !bounded.contains(this)) { return; }
            cancelTimer(expiry);
            expiry = null;
            grace = timer.schedule(() -> release(true), graceNanos);
        }

        @Override public void close() { release(false); }

        private void release(boolean forced)
        {
            synchronized (HeadlessLifetime.this) {
                if (!bounded.remove(this)) { return; }
                cancelTimer(expiry);
                cancelTimer(grace);
                HeadlessLifetime.this.notifyAll();
            }
            try {
                if (forced) { warning.accept("Semantic worker did not confirm its exit; force-releasing its lease."); }
            } finally { held.close(); }
        }
    }

    private static void cancelTimer(AutoCloseable timer)
    {
        if (timer == null) { return; }
        try { timer.close(); }
        catch (Exception | Error e) { reportDrainFailure("Cannot cancel lifetime timer", e); } // NOSONAR a failed cancel must not strand the drain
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

    /** Called under the lifetime lock so no callback thread can start after close. */
    private List<FutureTask<Void>> startCallbacks(List<Runnable> callbacks)
    {
        var tasks = new ArrayList<FutureTask<Void>>();
        if (!closed) {
            for (var callback : callbacks) {
                var task = new FutureTask<Void>(callback, null);
                try {
                    callbackThreads.newThread(task).start();
                    tasks.add(task);
                } catch (RuntimeException | Error e) { // NOSONAR a callback that cannot start must not strand the others
                    reportDrainFailure("Cannot start lifetime callback", e);
                }
            }
        }
        return tasks;
    }

    private void awaitCallbacks(List<FutureTask<Void>> tasks)
    {
        long until = System.nanoTime() + callbackNanos;
        for (var task : tasks) {
            try { task.get(Math.max(0, until - System.nanoTime()), TimeUnit.NANOSECONDS); }
            catch (TimeoutException e) {
                try { Log.warning("Lifetime callback timed out; leaving it running."); }
                catch (RuntimeException | Error ignored) { /* Continue draining. */ } // NOSONAR a logging failure must not strand the drain
            }
            catch (ExecutionException e) { reportDrainFailure("Lifetime callback failed", e); }
            catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    /** Signal shutdown and return; the coordinator owns pre-drain and the drain check. */
    public void requestShutdown(Runnable drained)
    {
        boolean start;
        synchronized (this) {
            if (stopping) { return; }
            afterDrain = Objects.requireNonNull(drained);
            start = beginPreDrain();
        }
        if (start) { startCoordinator(); }
    }

    private boolean beginPreDrain()
    {
        if (preDrainPhase != null || closed) { return false; }
        stopping = true;
        preDrainPhase = new CompletableFuture<>();
        return true;
    }

    private void startCoordinator()
    {
        try { coordinatorThreads.newThread(this::preDrain).start(); }
        catch (RuntimeException | Error e) { // NOSONAR a coordinator that cannot start falls back to draining inline
            reportDrainFailure("Cannot start drain coordinator", e);
            preDrain();
        }
    }

    private void preDrain()
    {
        try {
            List<FutureTask<Void>> tasks;
            synchronized (this) {
                cancel();
                tasks = startCallbacks(preDrain);
                preDrain.clear();
            }
            awaitCallbacks(tasks);
        } catch (RuntimeException | Error e) { // NOSONAR a failed pre-drain phase must still release the leases below
            reportDrainFailure("Pre-drain callback phase failed", e);
        } finally {
            try {
                List<BoundedLease> leases;
                synchronized (this) { leases = List.copyOf(bounded); }
                for (var lease : leases) { armGraceOrRelease(lease); }
            } finally {
                Runnable ready = null;
                synchronized (this) {
                    preDrain.clear();
                    preDrainDone = true;
                    if (!closed && tools == 0) {
                        ready = afterDrain;
                        afterDrain = null;
                    }
                    preDrainPhase.complete(null);
                }
                if (ready != null) { ready.run(); }
            }
        }
    }

    private void armGraceOrRelease(BoundedLease lease)
    {
        try {
            synchronized (this) { lease.armGrace(); }
        } catch (RuntimeException | Error e) { // NOSONAR without a grace timer the worker is released at once
            // Without a grace timer there is no bounded wait for this worker.
            reportDrainFailure("Cannot schedule worker stop grace", e);
            try { lease.release(true); }
            catch (RuntimeException | Error failure) { // NOSONAR a failed release must not strand the drain
                reportDrainFailure("Cannot release semantic worker", failure);
            }
        }
    }

    private static void reportDrainFailure(String message, Throwable failure)
    {
        try { Log.error(message, failure); }
        catch (RuntimeException | Error ignored) { /* Logging must not strand the drain. */ } // NOSONAR logging must not strand the drain
    }

    /** Test hook: wait for callback admission and grace scheduling, not for outstanding tool leases. */
    public boolean awaitPreDrain(Duration timeout) throws InterruptedException
    {
        CompletableFuture<Void> phase;
        synchronized (this) { phase = preDrainPhase; }
        if (phase == null) { return false; }
        try {
            phase.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
            return true;
        } catch (TimeoutException e) {
            return false;
        } catch (ExecutionException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Stop semantic work before disposing the services it uses. */
    public void quiesce()
    {
        CompletableFuture<Void> phase;
        boolean start;
        synchronized (this) {
            if (closed) { return; }
            start = beginPreDrain();
            phase = preDrainPhase;
        }
        if (start) { startCoordinator(); }
        phase.join();
        boolean interrupted = false;
        try {
            synchronized (this) {
                while (!closed && !bounded.isEmpty()) {
                    try { wait(); }
                    catch (InterruptedException e) { interrupted = true; }
                }
            }
        } finally {
            if (interrupted) { Thread.currentThread().interrupt(); }
        }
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
            cancelTimer(deadline);
            deadline = null;
        }
    }

    @Override public synchronized void close()
    {
        if (closed) { return; }
        stopping = true;
        closed = true;
        afterDrain = null;
        preDrain.clear();
        cancel();
        for (var lease : bounded) {
            cancelTimer(lease.expiry);
            cancelTimer(lease.grace);
        }
        bounded.clear();
        notifyAll();
        if (scheduler != null) { scheduler.shutdown(); }
    }
}
