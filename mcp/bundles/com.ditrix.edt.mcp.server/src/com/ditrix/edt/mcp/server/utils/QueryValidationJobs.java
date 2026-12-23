/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

import org.eclipse.xtext.util.CancelIndicator;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.host.DaemonThreads;
import com.ditrix.edt.mcp.server.host.HeadlessLifetime;
import com.ditrix.edt.mcp.server.host.HeadlessLifetime.Lease;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.CancellationOutcome;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.CancellationResult;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.ProgressEntry;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.Status;

/**
 * Dedicated, admission-bounded executor for the read tool. Ordinary calls own no job record visible to
 * the polling tools. Detachment and callback exit are serialized; only detached callbacks use
 * this separate registry, and their slot stays occupied until their Java runnable actually exits.
 */
public final class QueryValidationJobs implements AutoCloseable
{
    public static final String TOOL = "validate_query"; //$NON-NLS-1$
    private static final long INTERRUPT_POLL_NANOS = TimeUnit.MILLISECONDS.toNanos(100);
    // The shared lane belongs to this bundle instance, not to an individual activation.
    // An uncooperative native callback cannot be made to release its slot by restarting MCP.
    private static final QueryValidationJobs SHARED = new QueryValidationJobs(2, 32);

    private final ThreadPoolExecutor workers;
    private final int limit;
    private final int maxCompleted;
    private final LongSupplier nanoTime;
    private final LinkedHashMap<String, Task> detached = new LinkedHashMap<>();
    private final LinkedHashSet<Task> admitted = new LinkedHashSet<>();
    private boolean paused;
    private boolean closed;
    private long generation;

    public record Result(String response, String jobId) { }

    /** Only detached jobs are actionable through get_job_status. */
    public static final class CapacityException extends RejectedExecutionException
    {
        private static final long serialVersionUID = 1L;
        private final List<String> blockingJobIds;

        CapacityException(List<String> blockingJobIds)
        {
            super("Query validation slots are held by detached work."); //$NON-NLS-1$
            this.blockingJobIds = List.copyOf(blockingJobIds);
        }

        public List<String> blockingJobIds() { return blockingJobIds; }
    }

    public QueryValidationJobs(int threadCount, int maxCompleted)
    {
        this(threadCount, maxCompleted, System::nanoTime);
    }

    QueryValidationJobs(int threadCount, int maxCompleted, LongSupplier nanoTime)
    {
        this(threadCount, maxCompleted, nanoTime, DaemonThreads.named("MCP-Query-Validation")); //$NON-NLS-1$
    }

    QueryValidationJobs(int threadCount, int maxCompleted, LongSupplier nanoTime, ThreadFactory threadFactory)
    {
        limit = threadCount;
        this.maxCompleted = Math.max(1, maxCompleted);
        this.nanoTime = nanoTime;
        // The queue covers executor handoff after a logical slot is released but before the
        // underlying worker asks for its next task. It does not add admission capacity.
        workers = DaemonThreads.pool(threadCount, new ArrayBlockingQueue<>(threadCount), 60L, threadFactory);
    }

    public static QueryValidationJobs shared()
    {
        return SHARED;
    }

    /** Only bundle activation can reopen admission; old native work keeps its slot and ID. */
    public static void startShared()
    {
        SHARED.resume();
    }

    public static void shutdownShared()
    {
        SHARED.pause();
    }

    synchronized void resume()
    {
        if (!closed)
        {
            paused = false;
        }
    }

    /** Stops admission without forgetting running callbacks or their executor. */
    synchronized void pause()
    {
        paused = true;
        generation++;
        for (Task task : admitted)
        {
            if (task.started)
            {
                publish(task);
            }
            task.cancel();
        }
        // A worker may take a task concurrently, but it observes sticky cancellation before
        // entering the action. Removed tasks never run and must release their own reservation.
        List<Runnable> queued = new ArrayList<>();
        workers.getQueue().drainTo(queued);
        for (Runnable task : queued)
        {
            ((Task)task).discard();
        }
        notifyAll();
    }

    /** Returns the original response, or the same id the polling tools see if work is still active. */
    public Result run(String projectName, long timeoutMs, BooleanSupplier responseDelivered,
        Function<CancelIndicator, String> action)
    {
        return run(projectName, timeoutMs, responseDelivered, action, QueryValidationJobs::acquireHostLease);
    }

    Result run(String projectName, long timeoutMs, BooleanSupplier responseDelivered,
        Function<CancelIndicator, String> action, Supplier<Lease> acquireLease)
    {
        if (Thread.currentThread().isInterrupted() || responseDelivered.getAsBoolean())
        {
            return new Result(null, null);
        }
        long startNanos = nanoTime.getAsLong();
        long startMs = System.currentTimeMillis();
        final long expectedGeneration;
        synchronized (this)
        {
            if (closed || paused)
            {
                throw new RejectedExecutionException("Query validation is shutting down."); //$NON-NLS-1$
            }
            expectedGeneration = generation;
        }
        // The host lease can belong to an activation that has since been stopped. Do not
        // accept it into a later generation even if the same lane has already resumed.
        Lease lease = acquireLease.get();
        final long budget = TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        Task task = new Task(projectName, startNanos, startMs, budget, action, lease);
        boolean submitted = false;
        try
        {
            synchronized (this)
            {
                submitted = admit(task, expectedGeneration, responseDelivered);
            }
        }
        finally
        {
            if (!submitted)
            {
                Lease.release(lease);
            }
        }
        if (!submitted)
        {
            return new Result(null, null);
        }
        boolean interrupted = false;
        try
        {
            synchronized (this)
            {
                while (!interrupted && !task.finished() && !task.cancellationRequested
                    && !responseDelivered.getAsBoolean())
                {
                    long remaining = task.remaining();
                    if (remaining <= 0)
                    {
                        break;
                    }
                    try
                    {
                        TimeUnit.NANOSECONDS.timedWait(this, Math.min(remaining, INTERRUPT_POLL_NANOS));
                    }
                    catch (InterruptedException e)
                    {
                        interrupted = true;
                    }
                }
                return settle(task, interrupted);
            }
        }
        finally
        {
            if (interrupted)
            {
                Thread.currentThread().interrupt();
            }
        }
    }

    /** Waits for a free slot and submits the task; false means an empty result. Caller holds this monitor. */
    private boolean admit(Task task, long expectedGeneration, BooleanSupplier responseDelivered)
    {
        while (true)
        {
            ensureAdmissionOpen(expectedGeneration);
            if (Thread.currentThread().isInterrupted() || responseDelivered.getAsBoolean())
            {
                return false;
            }
            long remaining = task.remaining();
            if (admitted.size() < limit)
            {
                return submit(task, remaining);
            }
            // Attached calls can finish and free capacity without creating a job. Only
            // report actionable IDs; a waiting caller never owns a slot or visible job.
            List<String> blockingIds = admitted.stream().filter(t -> t.published)
                .map(t -> t.id).toList();
            if (blockingIds.size() == limit)
            {
                throw new CapacityException(blockingIds);
            }
            if (remaining <= 0 || !awaitSlot(remaining))
            {
                return false;
            }
        }
    }

    /** Refuses admission once the lane closed, paused or restarted. Caller holds this monitor. */
    private void ensureAdmissionOpen(long expectedGeneration)
    {
        if (closed || paused)
        {
            throw new RejectedExecutionException("Query validation is shutting down."); //$NON-NLS-1$
        }
        if (generation != expectedGeneration)
        {
            throw new RejectedExecutionException("MCP restarted during query admission."); //$NON-NLS-1$
        }
    }

    /** Takes a free slot for the task; false when its budget is already spent. Callers already hold this monitor. */
    private synchronized boolean submit(Task task, long remaining)
    {
        if (remaining <= 0)
        {
            return false;
        }
        admitted.add(task);
        try
        {
            workers.execute(task);
            return true;
        }
        catch (RuntimeException | Error e) // NOSONAR clean up, then rethrow the same failure
        {
            admitted.remove(task);
            notifyAll();
            throw e;
        }
    }

    /** Waits for a slot to free up; false when the wait was interrupted. Caller holds this monitor. */
    private boolean awaitSlot(long remaining)
    {
        try
        {
            TimeUnit.NANOSECONDS.timedWait(this, Math.min(remaining, INTERRUPT_POLL_NANOS));
            return true;
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** Turns the state of an admitted task into the call's result. Caller holds this monitor. */
    private Result settle(Task task, boolean interrupted)
    {
        if (!interrupted && !task.cancellationRequested && task.finished() && task.finishedInTime)
        {
            if (task.failure != null)
            {
                throw task.failure;
            }
            return new Result(task.response, null);
        }
        if (task.cancellationRequested || task.finished())
        {
            return new Result(null, task.published ? task.id : null);
        }
        // An early reply is committed here, under the same lock used at callback exit.
        // A worker already done is not promoted. Once published, the id never changes.
        if (!task.started)
        {
            task.cancel();
            return new Result(null, null);
        }
        publish(task);
        task.cancel();
        return new Result(null, task.id);
    }

    /** Validation runs on behalf of an admitted call, so a drain must still let it start. */
    private static Lease acquireHostLease()
    {
        return HeadlessLifetime.nestedToolOrRefuse();
    }

    public synchronized JobSnapshot await(String id, long waitMs)
    {
        Task task = detached.get(id);
        if (task == null)
        {
            return null;
        }
        long start = nanoTime.getAsLong();
        long budget = TimeUnit.MILLISECONDS.toNanos(waitMs);
        while (!task.finished() && !paused && !closed)
        {
            long remaining = budget - (nanoTime.getAsLong() - start);
            if (remaining <= 0)
            {
                break;
            }
            try
            {
                TimeUnit.NANOSECONDS.timedWait(this, remaining);
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
                return task.snapshot();
            }
        }
        return task.snapshot();
    }

    public synchronized CancellationResult cancel(String id)
    {
        Task task = detached.get(id);
        if (task == null)
        {
            return null;
        }
        if (task.finished())
        {
            return new CancellationResult(CancellationOutcome.ALREADY_TERMINAL, task.snapshot(), null);
        }
        task.cancel();
        return new CancellationResult(CancellationOutcome.CANCELLED, task.snapshot(), null);
    }

    public synchronized List<JobSnapshot> running()
    {
        return detached.values().stream().filter(t -> !t.finished()).map(Task::snapshot).toList();
    }

    public synchronized JobSnapshot runningForProject(String projectName)
    {
        return detached.values().stream().filter(t -> !t.finished() && t.projectName.equals(projectName))
            .findFirst().map(Task::snapshot).orElse(null);
    }

    @Override
    public synchronized void close()
    {
        closed = true;
        pause();
        workers.shutdownNow();
    }

    private synchronized void publish(Task task)
    {
        if (!task.published)
        {
            task.published = true;
            detached.put(task.id, task);
            notifyAll();
        }
    }

    /** Lifecycle is guarded by the registry lock; result fields are handed off at worker exit. */
    private final class Task implements Runnable
    {
        private final String id = UUID.randomUUID().toString();
        private final String projectName;
        private final long startedMs;
        private final long startedNanos;
        private final Lease lease;
        private final long budgetNanos;
        private volatile boolean cancellationRequested;
        private final FutureTask<Void> invocation;
        private boolean started;
        private boolean published;
        private boolean exited;
        private long cancellationAtMs;
        private long completedAtMs;
        private long elapsedAtExit;
        private boolean finishedInTime;
        private String response;
        private RuntimeException failure;

        Task(String projectName, long startedNanos, long startedMs, long budgetNanos,
            Function<CancelIndicator, String> action, Lease lease)
        {
            this.projectName = projectName;
            this.startedNanos = startedNanos;
            this.startedMs = startedMs;
            this.budgetNanos = budgetNanos;
            this.lease = lease;
            invocation = new FutureTask<>(() -> {
                try
                {
                    CancelIndicator cancel = () -> cancellationRequested || remaining() <= 0
                        || Thread.currentThread().isInterrupted();
                    synchronized (QueryValidationJobs.this)
                    {
                        if (cancel.isCanceled())
                        {
                            return null;
                        }
                        started = true;
                    }
                    response = action.apply(cancel);
                }
                catch (RuntimeException e)
                {
                    failure = e;
                }
                catch (Error e)
                {
                    failure = new IllegalStateException("EDT validator failed: " + e.getClass().getSimpleName(), e); //$NON-NLS-1$
                    Log.error("Native query validation failed", e); //$NON-NLS-1$
                }
                return null;
            });
        }

        long remaining()
        {
            return budgetNanos - (nanoTime.getAsLong() - startedNanos);
        }

        boolean finished()
        {
            return exited;
        }

        @Override
        public void run()
        {
            try (lease)
            {
                invocation.run(); // Future.cancel can be terminal while this call remains inside EDT.
            }
            finally
            {
                finish();
            }
        }

        /** Called only on a task atomically drained from the queue, so its runnable never runs. */
        void discard()
        {
            try (lease)
            {
                cancel();
            }
            finally
            {
                finish();
            }
        }

        private void finish()
        {
            long elapsed = nanoTime.getAsLong() - startedNanos;
            synchronized (QueryValidationJobs.this)
            {
                exited = true;
                admitted.remove(this);
                elapsedAtExit = elapsed;
                completedAtMs = System.currentTimeMillis();
                finishedInTime = elapsed < budgetNanos;
                if (cancellationRequested || !finishedInTime)
                {
                    response = null;
                    failure = null;
                }
                trimCompleted();
                QueryValidationJobs.this.notifyAll();
            }
        }

        void cancel()
        {
            if (!cancellationRequested)
            {
                cancellationAtMs = System.currentTimeMillis();
                cancellationRequested = true;
                invocation.cancel(true); // Only interrupts this invocation, never a recycled worker.
            }
        }

        JobSnapshot snapshot()
        {
            List<ProgressEntry> progress = new ArrayList<>();
            progress.add(new ProgressEntry(startedMs, "Validate queries in project '" + projectName + "'.")); //$NON-NLS-1$ //$NON-NLS-2$
            progress.add(new ProgressEntry(cancellationAtMs, "Cancellation requested; wait for native EDT work to exit.")); //$NON-NLS-1$
            long elapsed = exited ? elapsedAtExit : nanoTime.getAsLong() - startedNanos;
            return new JobSnapshot(JobSnapshot.Origin.of(id, TOOL), exited ? Status.CANCELLED : Status.RUNNING,
                new JobSnapshot.Timing(startedMs, completedAtMs, TimeUnit.NANOSECONDS.toMillis(elapsed)), progress,
                new JobSnapshot.Outcome(null, null, null), null, JobSnapshot.Hold.of(!exited, false));
        }

        private void trimCompleted()
        {
            long completed = detached.values().stream().filter(Task::finished).count();
            var entries = detached.values().iterator();
            while (completed > maxCompleted && entries.hasNext())
            {
                if (entries.next().finished())
                {
                    entries.remove();
                    completed--;
                }
            }
        }
    }
}
