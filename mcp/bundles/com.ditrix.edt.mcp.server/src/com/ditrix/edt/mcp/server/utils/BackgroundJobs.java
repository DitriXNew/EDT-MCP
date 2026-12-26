/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import com.ditrix.edt.mcp.server.host.DaemonThreads;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.host.HeadlessLifetime;

/**
 * Small bounded registry for long-running MCP work whose result is polled by id.
 * <p>
 * Work runs on daemon worker threads, never on the SWT UI or MCP request thread.
 * The registry retains at most a configured number of jobs and evicts the oldest
 * completed entry before accepting another one. Running jobs are never evicted;
 * when every slot is running, a new submission is rejected instead of leaking
 * an unbounded queue of results.
 */
public final class BackgroundJobs implements AutoCloseable
{
    private static final int DEFAULT_MAX_STORED_JOBS = 100;
    private static final int DEFAULT_WORKER_THREADS = 4;
    private static final long SHUTDOWN_WAIT_SECONDS = 2;
    /**
     * Outer guard for an owner's whole committed-cancellation handler.
     * <p>
     * YAXUnit's normal termination verification is bounded at 10 seconds by default. Thirty
     * seconds leaves twice that budget for a slow {@code ILaunch.terminate()} call and partial
     * report parsing, while still preventing one platform call from wedging its request forever.
     */
    private static final long COMMITTED_CANCELLATION_HANDLER_TIMEOUT_SECONDS = 30L;

    private static final Object SHARED_LOCK = new Object();
    private static BackgroundJobs shared;

    /** Terminal/running states exposed to polling tools. */
    public enum Status
    {
        RUNNING("running"), //$NON-NLS-1$
        DONE("done"), //$NON-NLS-1$
        FAILED("failed"), //$NON-NLS-1$
        CANCELLED("cancelled"); //$NON-NLS-1$

        private final String value;

        Status(String value)
        {
            this.value = value;
        }

        /** @return stable lower-case value used in tool output */
        public String value()
        {
            return value;
        }
    }

    /** Result of an explicit cancellation request. */
    public enum CancellationOutcome
    {
        /** Cancellation was accepted before commit; the worker may still be unwinding. */
        CANCELLED("cancelled"), //$NON-NLS-1$
        /** The owning tool stopped committed work through its declared cancellation capability. */
        TERMINATED("terminated"), //$NON-NLS-1$
        /** The owning tool requested an irreversible stop but could not verify completion. */
        TERMINATION_REQUESTED("terminationRequested"), //$NON-NLS-1$
        /** The owning tool already handed the request over, so it cannot be recalled. */
        ALREADY_COMMITTED("alreadyCommitted"), //$NON-NLS-1$
        /** The job was already done, failed, or cancelled when the request arrived. */
        ALREADY_TERMINAL("alreadyTerminal"); //$NON-NLS-1$

        private final String value;

        CancellationOutcome(String value)
        {
            this.value = value;
        }

        /** @return stable value used in tool output */
        public String value()
        {
            return value;
        }
    }

    /** Result returned by an owning tool's committed-work cancellation handler. */
    public static final class CommittedCancellation
    {
        private final CommittedCancellationState state;
        private final String message;
        private final Object result;

        private CommittedCancellation(CommittedCancellationState state, String message,
            Object result)
        {
            this.state = state;
            this.message = message;
            this.result = result;
        }

        /** Reports that the owning tool really stopped the committed work. */
        public static CommittedCancellation stopped(String message, Object result)
        {
            return new CommittedCancellation(CommittedCancellationState.STOPPED, message, result);
        }

        /**
         * Reports that the owner irreversibly requested a stop but could not verify completion.
         */
        public static CommittedCancellation stopInitiated(String message, Object result)
        {
            return new CommittedCancellation(CommittedCancellationState.STOP_INITIATED, message,
                result);
        }

        /** Reports that the owning tool could not stop the committed work. */
        public static CommittedCancellation notStopped(String message)
        {
            return new CommittedCancellation(CommittedCancellationState.NOT_STOPPED, message, null);
        }
    }

    /** Owner knowledge about a committed-work stop. */
    private enum CommittedCancellationState
    {
        STOPPED,
        STOP_INITIATED,
        NOT_STOPPED
    }

    /** Stops work that has crossed the generic commit handshake, when the owner supports it. */
    @FunctionalInterface
    public interface CommittedCancellationHandler
    {
        CommittedCancellation cancel() throws Exception; // NOSONAR owner-specific boundary
    }

    /**
     * Explicit opt-in capability supplied by a job owner at start time.
     * <p>
     * Most committed work cannot be recalled and supplies no capability. An owner whose committed
     * operation can still be stopped destructively supplies both the consent-preview warning and
     * the handler that performs and verifies that stop. The registry never infers capability from
     * a tool name.
     */
    public static final class CancellationCapability
    {
        private final String previewWarning;
        private final CommittedCancellationHandler handler;

        private CancellationCapability(String previewWarning,
            CommittedCancellationHandler handler)
        {
            this.previewWarning = previewWarning;
            this.handler = handler;
        }

        public static CancellationCapability of(String previewWarning,
            CommittedCancellationHandler handler)
        {
            if (previewWarning == null || previewWarning.isBlank())
            {
                throw new IllegalArgumentException(
                    "Cancellation capability preview must not be blank"); //$NON-NLS-1$
            }
            if (handler == null)
            {
                throw new IllegalArgumentException(
                    "Cancellation capability handler must not be null"); //$NON-NLS-1$
            }
            return new CancellationCapability(previewWarning, handler);
        }
    }

    /** One timestamped progress entry. */
    public static final class ProgressEntry
    {
        private final long timestampMs;
        private final String message;

        ProgressEntry(long timestampMs, String message)
        {
            this.timestampMs = timestampMs;
            this.message = message;
        }

        public long getTimestampMs()
        {
            return timestampMs;
        }

        public String getMessage()
        {
            return message;
        }
    }

    /** Immutable point-in-time view returned to a polling caller. */
    public static final class JobSnapshot
    {
        private final String id;
        private final String owningTool;
        private final Status status;
        private final long startedAtMs;
        private final long completedAtMs;
        private final long elapsedMs;
        private final List<ProgressEntry> progress;
        private final Object result;
        private final String errorMessage;
        private final String errorMarker;
        private final String cancellationPreview;
        private final boolean claimed;
        private final boolean slotHeld;
        private final boolean cancellationHandlerInFlight;
        private final boolean committed;
        private final List<String> callerValues;
        private final String operation;

        /**
         * Who started the job and with what.
         *
         * @param id the job id
         * @param owningTool the MCP tool that created and owns the job
         * @param callerValues the values the starting call passed
         * @param operation what the job does
         */
        record Origin(String id, String owningTool, List<String> callerValues, String operation)
        {
            /** An origin with no caller values, described by its owning tool. */
            static Origin of(String id, String owningTool)
            {
                return new Origin(id, owningTool, List.of(), owningTool);
            }
        }

        /** Start, completion and elapsed time of the job, in milliseconds. */
        record Timing(long startedAtMs, long completedAtMs, long elapsedMs)
        {
        }

        /** The job's result, or its error message and marker. */
        record Outcome(Object result, String errorMessage, String errorMarker)
        {
        }

        /**
         * Whether the job still holds its record, its slot and a cancellation handler, and whether it committed.
         *
         * @param claimed whether the record is still claimed
         * @param cancellationHandlerInFlight whether a committed-cancellation handler is running
         * @param slotHeld whether the job still holds its concurrency slot
         * @param committed whether the job crossed the commit handshake
         */
        record Hold(boolean claimed, boolean cancellationHandlerInFlight, boolean slotHeld, boolean committed)
        {
            /** A hold whose slot follows the claim and that has not committed. */
            static Hold of(boolean claimed, boolean cancellationHandlerInFlight)
            {
                return new Hold(claimed, cancellationHandlerInFlight, claimed, false);
            }
        }

        JobSnapshot(Origin origin, Status status, Timing timing, List<ProgressEntry> progress, Outcome outcome,
            String cancellationPreview, Hold hold)
        {
            this.id = origin.id();
            this.owningTool = origin.owningTool();
            this.status = status;
            this.startedAtMs = timing.startedAtMs();
            this.completedAtMs = timing.completedAtMs();
            this.elapsedMs = timing.elapsedMs();
            this.progress = Collections.unmodifiableList(progress);
            this.result = outcome.result();
            this.errorMessage = outcome.errorMessage();
            this.errorMarker = outcome.errorMarker();
            this.cancellationPreview = cancellationPreview;
            this.claimed = hold.claimed();
            this.slotHeld = hold.slotHeld();
            this.cancellationHandlerInFlight = hold.cancellationHandlerInFlight();
            this.committed = hold.committed();
            this.callerValues = List.copyOf(origin.callerValues());
            this.operation = origin.operation();
        }

        /** @return what the job does, without a claim about its state; the owning tool when nothing more is known */
        public String getOperation()
        {
            return operation;
        }

        /** @return the values the call that started the job passed: a poll's answer keeps them */
        public List<String> getCallerValues()
        {
            return callerValues;
        }

        public String getId()
        {
            return id;
        }

        /** @return MCP tool that created and owns this job */
        public String getOwningTool()
        {
            return owningTool;
        }

        public Status getStatus()
        {
            return status;
        }

        public long getStartedAtMs()
        {
            return startedAtMs;
        }

        public long getCompletedAtMs()
        {
            return completedAtMs;
        }

        public long getElapsedMs()
        {
            return elapsedMs;
        }

        public List<ProgressEntry> getProgress()
        {
            return progress;
        }

        public Object getResult()
        {
            return result;
        }

        public String getErrorMessage()
        {
            return errorMessage;
        }

        /**
         * @return the error-contract marker a {@link MarkedFailure} published with the failure,
         *     e.g. {@code mutationCommitted}, or {@code null}
         */
        public String getErrorMarker()
        {
            return errorMarker;
        }

        /** @return destructive committed-cancellation warning, or {@code null} when unsupported */
        public String getCancellationPreview()
        {
            return cancellationPreview;
        }

        /**
         * @return {@code true} while work or a destructive cancellation handler still owns this
         *         job, even when a worker outcome has already made its polling status terminal
         */
        public boolean isClaimed()
        {
            return claimed;
        }

        /** @return whether the owner/children still hold the slot or its release callback has not returned */
        public boolean isSlotHeld()
        {
            return slotHeld;
        }

        /** @return {@code true} until the owner cancellation handler thread actually exits */
        public boolean isCancellationHandlerInFlight()
        {
            return cancellationHandlerInFlight;
        }

        /**
         * @return whether the work won {@link ProgressReporter#tryCommit()}, read under the lock that decides it:
         *         from then on {@code cancel} answers {@link CancellationOutcome#ALREADY_COMMITTED}
         */
        public boolean isCommitted()
        {
            return committed;
        }
    }

    /** Atomic cancellation decision together with the resulting job snapshot. */
    public static final class CancellationResult
    {
        private final CancellationOutcome outcome;
        private final JobSnapshot snapshot;
        private final String detail;

        CancellationResult(CancellationOutcome outcome, JobSnapshot snapshot, String detail)
        {
            this.outcome = outcome;
            this.snapshot = snapshot;
            this.detail = detail;
        }

        public CancellationOutcome getOutcome()
        {
            return outcome;
        }

        public JobSnapshot getSnapshot()
        {
            return snapshot;
        }

        /** @return owner-specific explanation when committed cancellation was attempted */
        public String getDetail()
        {
            return detail;
        }
    }

    /** Adds a timestamped progress message to the current job. */
    @FunctionalInterface
    public interface ProgressReporter
    {
        void add(String message);

        /**
         * Takes the job past the point where it can still be abandoned, in ONE step with the
         * deadline: either this wins and the deadline can no longer publish a retryable
         * failure, or the job is already terminal and the work must NOT go through with it.
         * <p>
         * Work that hands something to another thread - EDT's SWT thread, a remote service -
         * cannot take it back once it is handed over. Publishing "timed out, start a new job"
         * for such a job invites a retry that performs the SAME action a second time. Asking
         * first, and only then checking whether the job is still alive, has the same problem
         * from the other end: the deadline may already have failed the job. Hence one call,
         * made immediately BEFORE the irreversible step, whose answer decides whether that
         * step happens at all.
         * <p>
         * After it succeeds the total budget can still be exceeded, and the outcome is then
         * whatever the work reports; the work stays responsible for terminating on its own,
         * because generic deadline/interruption cancellation no longer acts on it. A job owner
         * may separately declare a {@link CancellationCapability} at start time for committed
         * work that can still be stopped destructively after explicit user consent. That opt-in
         * does not weaken this handshake for jobs without the capability, and the registry never
         * guesses it from a tool name.
         *
         * @return {@code true} when the job is still running and is now committed
         */
        default boolean tryCommit()
        {
            // Work that can always be abandoned simply proceeds.
            return true;
        }

        /**
         * Whether a cancellation has already won this job while its worker is still unwinding -
         * the state in which {@link #tryCommit()} would refuse. Asked by work that never commits,
         * because it stays abandonable throughout, before it starts a step that would otherwise
         * run after its cancelled outcome was decided. Never commits anything.
         *
         * @return {@code true} once a cancellation of this job was accepted
         */
        default boolean isCancellationRequested()
        {
            return false;
        }

        /**
         * Hands in the result of a committed cancellation that settled WITHOUT one - an owner's handler
         * that gave up waiting and answered {@link CommittedCancellation#stopInitiated} with a
         * {@code null} result - so the job, once cancelled, still carries the work's own account of what
         * the stop left behind.
         * <p>
         * Work that has not committed may hand in its report too, before it returns and cancelled or not: a
         * cancellation then ends with that report instead of the owner's
         * {@link BackgroundJobs#uncommittedCancellationAnswer}. Without such an answer, when a committed
         * cancellation already carries a result, or for a reporter that is not registry-backed, this does nothing.
         *
         * @param result the work's report of the stopped run
         */
        default void cancellationResult(Object result)
        {
            // Not registry-backed: nothing to settle.
        }

        /**
         * Retains this owner's admission slot for a child platform job that can outlive its bounded wait.
         * Call the returned idempotent callback only on terminal completion, including scheduling failure.
         */
        default Runnable retainSlot()
        {
            return () -> { };
        }

        /**
         * What is left of the job's TOTAL budget, measured from submission.
         * <p>
         * The budget starts when the job is submitted, not when a worker picks it up, and the
         * shared pool can hold work in its queue in between. Work that bounds its own platform
         * calls must therefore ask, rather than restart the caller's timeout from the moment it
         * happens to begin - which would grant itself the whole queue delay on top.
         *
         * @return remaining milliseconds, or {@link Long#MAX_VALUE} for an unbounded caller
         *     (a test seam or a reporter that is not registry-backed)
         */
        default long remainingMillis()
        {
            return Long.MAX_VALUE;
        }

        /**
         * The id of the job this work runs as, so that a final answer can name it (inline and polled answers are
         * then the same text).
         *
         * @return the job id, or {@code null} for a reporter that is not registry-backed
         */
        default String jobId()
        {
            return null;
        }
    }

    /** Who owns a job's work, and therefore its admission slot. */
    private enum WorkState
    {
        /** Submitted; neither the callable nor a canceller has claimed it yet. */
        NOT_STARTED,
        /** The callable claimed it: it returns the owner reference after its work ends. */
        STARTED,
        /** A canceller claimed it first: the callable will not run, and will not release. */
        CANCELLED_BEFORE_START
    }

    /** Registry-internal cancellation decision plus any owner-specific explanation. */
    private static final class CancellationAttempt
    {
        final CancellationOutcome outcome;
        final String detail;
        final CommittedCancellationHandler handler;

        CancellationAttempt(CancellationOutcome outcome, String detail)
        {
            this.outcome = outcome;
            this.detail = detail;
            handler = null;
        }

        CancellationAttempt(CommittedCancellationHandler handler)
        {
            outcome = null;
            detail = null;
            this.handler = handler;
        }
    }

    /** Actual executor lifecycle of one owner cancellation handler. */
    private enum HandlerExecutionState
    {
        QUEUED,
        RUNNING,
        EXITED
    }

    /**
     * Runs a handler and signals its real exit independently of the request thread's wait budget.
     */
    private static final class HandlerInvocation implements Runnable
    {
        private final JobRecord record;
        private final CommittedCancellationHandler handler;
        private final CountDownLatch exited = new CountDownLatch(1);
        private final AtomicReference<HandlerExecutionState> state =
            new AtomicReference<>(HandlerExecutionState.QUEUED);

        private final AtomicReference<CommittedCancellation> outcome = new AtomicReference<>();
        private final AtomicReference<Throwable> failure = new AtomicReference<>();

        HandlerInvocation(JobRecord record, CommittedCancellationHandler handler)
        {
            this.record = record;
            this.handler = handler;
        }

        @Override
        public void run()
        {
            if (!state.compareAndSet(HandlerExecutionState.QUEUED,
                HandlerExecutionState.RUNNING))
            {
                return;
            }
            try
            {
                outcome.set(handler.cancel());
            }
            catch (Throwable e) // NOSONAR retained for publication on the requesting thread
            {
                failure.set(e);
            }
            finally
            {
                state.set(HandlerExecutionState.EXITED);
                try
                {
                    if (record.committedCancellationHandlerExited(outcome.get(), failure.get()))
                    {
                        // The record monitor is deliberately not held here: cancelling queued
                        // work may release its admission slot through the registry callback.
                        record.cancelWork();
                    }
                }
                finally
                {
                    exited.countDown();
                }
            }
        }

        boolean await(long waitMs) throws InterruptedException
        {
            return exited.await(waitMs, TimeUnit.MILLISECONDS);
        }

        /** Interrupts a running handler, or signals that a cancelled queued handler never ran. */
        void cancel(Future<?> future)
        {
            future.cancel(true);
            if (state.compareAndSet(HandlerExecutionState.QUEUED,
                HandlerExecutionState.EXITED))
            {
                record.committedCancellationHandlerExited(null, null);
                exited.countDown();
            }
        }
    }

    /** Work submitted to the registry. */
    @FunctionalInterface
    public interface JobWork
    {
        Object run(ProgressReporter progress) throws Exception; // NOSONAR arbitrary background work
    }

    /**
     * A failure of work that changed something before it failed. The marker is kept with the
     * failure, so a caller polling the job learns what a caller of the owning tool would.
     */
    public static final class MarkedFailure extends Exception
    {
        private static final long serialVersionUID = 1L;

        private final String marker;

        /**
         * @param message the failure to publish
         * @param marker the error-contract marker, e.g. {@code mutationCommitted}, or {@code null}
         */
        public MarkedFailure(String message, String marker)
        {
            super(message);
            this.marker = marker;
        }

        /** @return the marker, or {@code null} */
        public String getMarker()
        {
            return marker;
        }
    }

    /** The job whose work runs on this thread. */
    private static final ThreadLocalScope.Slot<JobRecord> RUNNING_HERE = new ThreadLocalScope.Slot<>();

    /**
     * Jobs admitted whose work has not finished running yet.
     * <p>
     * Counted rather than derived from job STATUS on purpose: a timed-out job is published
     * as failed immediately, but its worker thread keeps the pool slot until the work
     * actually unwinds - and work that ignores interruption can hold it far longer. Admitting
     * a replacement on the strength of the status alone would hand out a slot that is still
     * occupied, which is exactly the starvation an admission limit exists to prevent.
     */
    private final AtomicInteger inFlight = new AtomicInteger();

    private final Object jobsLock = new Object();
    private final Map<String, JobRecord> jobs = new LinkedHashMap<>();
    private final int maxStoredJobs;
    private final int workerThreads;
    private final ExecutorService workers;
    private final ScheduledThreadPoolExecutor deadlines;
    private final ExecutorService cancellationHandlers;
    private final long committedCancellationHandlerTimeoutMs;
    /** Held while a stop sends its interrupts; guards {@link JobRecord#interruptsSent}. */
    private final Object interruptLock = new Object();

    private volatile boolean closed;

    /**
     * Creates an isolated registry. The public constructor is useful for tools
     * that need a separately owned lifecycle and for deterministic headless tests.
     *
     * @param maxStoredJobs maximum retained running/completed jobs
     * @param workerThreads number of non-UI worker threads
     */
    public BackgroundJobs(int maxStoredJobs, int workerThreads)
    {
        this(maxStoredJobs, workerThreads, TimeUnit.SECONDS.toMillis(
            COMMITTED_CANCELLATION_HANDLER_TIMEOUT_SECONDS));
    }

    /** Package-local constructor with a shorter handler guard for deterministic lifecycle tests. */
    BackgroundJobs(int maxStoredJobs, int workerThreads,
        long committedCancellationHandlerTimeoutMs)
    {
        this(maxStoredJobs, workerThreads, committedCancellationHandlerTimeoutMs,
            DaemonThreads.numbered("EDT-MCP background-job-worker")); //$NON-NLS-1$
    }

    /** Package-local constructor with the worker threads of a test that steps through a stop. */
    BackgroundJobs(int maxStoredJobs, int workerThreads,
        long committedCancellationHandlerTimeoutMs, ThreadFactory workerFactory)
    {
        if (maxStoredJobs < 1 || workerThreads < 1 || committedCancellationHandlerTimeoutMs < 1L)
        {
            throw new IllegalArgumentException("BackgroundJobs limits must be positive"); //$NON-NLS-1$
        }
        this.maxStoredJobs = maxStoredJobs;
        this.workerThreads = workerThreads;
        this.committedCancellationHandlerTimeoutMs = committedCancellationHandlerTimeoutMs;
        workers = Executors.newFixedThreadPool(workerThreads, workerFactory);
        // A job's deadline is cancelled when the job ends first, as most do: the timer drops it at once.
        deadlines = DaemonThreads.timer(DaemonThreads.named("EDT-MCP background-job-deadline"), //$NON-NLS-1$
            DaemonThreads.IDLE_THREAD_SECONDS);
        // A cached daemon pool is deliberate: a handler that ignores interruption after its guard
        // expires must not occupy the only cancellation thread and wedge every unrelated job.
        cancellationHandlers = Executors.newCachedThreadPool(
            DaemonThreads.numbered("EDT-MCP background-job-cancellation")); //$NON-NLS-1$
    }

    /**
     * The fixed number of worker threads. A caller that must not queue behind other tools' jobs
     * passes it as {@code maxRunning}: while fewer jobs than workers are admitted, a free worker
     * picks the new job up at once, so its deadline never runs down in the queue.
     *
     * @return the worker thread count this registry was created with
     */
    public int getWorkerThreads()
    {
        return workerThreads;
    }

    /** @return how many deadlines the timer holds, a cancelled one included until it leaves the queue */
    int scheduledDeadlines()
    {
        return deadlines.getQueue().size();
    }

    /** @return bundle-wide registry, recreated lazily after bundle restart */
    public static BackgroundJobs shared()
    {
        synchronized (SHARED_LOCK)
        {
            if (shared == null || shared.closed)
            {
                shared = new BackgroundJobs(DEFAULT_MAX_STORED_JOBS, DEFAULT_WORKER_THREADS);
            }
            return shared;
        }
    }

    /** Stops and forgets the bundle-wide registry. Safe to call repeatedly. */
    public static void shutdownShared()
    {
        BackgroundJobs toClose;
        synchronized (SHARED_LOCK)
        {
            toClose = shared;
            shared = null;
        }
        if (toClose != null)
        {
            toClose.close();
        }
    }

    /**
     * Starts a job with a total wall-clock budget measured from submission.
     *
     * @param owningTool MCP tool that creates and owns the job
     * @param timeoutMs total job budget in milliseconds
     * @param initialProgress first domain-specific progress message
     * @param work work to execute off the caller thread
     * @return initial snapshot, usually {@link Status#RUNNING}
     * @throws RejectedExecutionException when the registry is stopped or full of running jobs
     */
    public JobSnapshot start(String owningTool, long timeoutMs, String initialProgress, JobWork work)
    {
        return start(owningTool, timeoutMs, Integer.MAX_VALUE, initialProgress, null, work);
    }

    /**
     * Starts a job whose owner explicitly supports destructive cancellation after commit.
     *
     * @param owningTool MCP tool that creates and owns the job
     * @param timeoutMs total job budget in milliseconds
     * @param initialProgress first domain-specific progress message
     * @param cancellation owner-declared committed-work cancellation capability
     * @param work work to execute off the caller thread
     * @return initial snapshot, usually {@link Status#RUNNING}
     */
    public JobSnapshot start(String owningTool, long timeoutMs, String initialProgress,
        CancellationCapability cancellation, JobWork work)
    {
        return start(owningTool, timeoutMs, Integer.MAX_VALUE, initialProgress, cancellation, work);
    }

    /** Package-local compatibility overload for lifecycle tests; production callers name an owner. */
    JobSnapshot start(long timeoutMs, String initialProgress, JobWork work)
    {
        return start("background_jobs_test", timeoutMs, initialProgress, work); //$NON-NLS-1$
    }

    /**
     * Starts a job only while fewer than {@code maxRunning} jobs are running, counting and
     * admitting under ONE lock.
     * <p>
     * A caller that counts first and starts afterwards has a window in which several
     * concurrent requests all see room and all start, which defeats the very reservation the
     * count was meant to enforce. Admission has to be part of the insertion, not a check
     * before it.
     *
     * @param owningTool MCP tool that creates and owns the job
     * @param timeoutMs total job budget in milliseconds
     * @param maxRunning admit only while strictly fewer jobs are running
     * @param initialProgress first domain-specific progress message
     * @param work work to execute off the caller thread
     * @return the initial snapshot, or {@code null} when the running limit is reached
     * @throws RejectedExecutionException when the registry is stopped or full
     */
    public JobSnapshot start(String owningTool, long timeoutMs, int maxRunning,
        String initialProgress, JobWork work)
    {
        return start(owningTool, timeoutMs, maxRunning, initialProgress, null, work);
    }

    /**
     * {@link #start(String, long, int, String, JobWork)} for an owner that also declares a
     * committed-work cancellation capability: admitted only while fewer than {@code maxRunning}
     * jobs run, and stoppable after its commit through {@code cancellation}.
     *
     * @param owningTool MCP tool that creates and owns the job
     * @param timeoutMs total job budget in milliseconds
     * @param maxRunning admit only while strictly fewer jobs are running
     * @param initialProgress first domain-specific progress message
     * @param cancellation owner-declared committed-work cancellation capability, or {@code null}
     * @param work work to execute off the caller thread
     * @return the initial snapshot, or {@code null} when the running limit is reached
     * @throws RejectedExecutionException when the registry is stopped or full
     */
    public JobSnapshot start(String owningTool, long timeoutMs, int maxRunning,
        String initialProgress, CancellationCapability cancellation, JobWork work)
    {
        return start(owningTool, timeoutMs, maxRunning, initialProgress, cancellation, null, work);
    }

    /** Owner-specific deadline messages; the registry still arbitrates timeout against commit atomically. */
    public record TimeoutMessages(String beforeCommit, String afterCommit)
    {
        public TimeoutMessages
        {
            java.util.Objects.requireNonNull(beforeCommit);
            java.util.Objects.requireNonNull(afterCommit);
        }
    }

    /** Starts ordinary work with deadline wording supplied by its owner, without guessing from a tool name. */
    public JobSnapshot startWithTimeoutMessages(String owningTool, long timeoutMs, String initialProgress,
        TimeoutMessages messages, JobWork work)
    {
        return start(owningTool, timeoutMs, Integer.MAX_VALUE, initialProgress, null, messages, work);
    }

    /**
     * {@link #startWithTimeoutMessages(String, long, String, TimeoutMessages, JobWork)} for an owner that also
     * declares a committed-work cancellation capability.
     *
     * @param owningTool MCP tool that creates and owns the job
     * @param timeoutMs total job budget in milliseconds
     * @param initialProgress first domain-specific progress message
     * @param cancellation owner-declared committed-work cancellation capability, or {@code null}
     * @param messages owner-specific deadline wording
     * @param work work to execute off the caller thread
     * @return initial snapshot
     */
    public JobSnapshot startWithTimeoutMessages(String owningTool, long timeoutMs, String initialProgress,
        CancellationCapability cancellation, TimeoutMessages messages, JobWork work)
    {
        return start(owningTool, timeoutMs, Integer.MAX_VALUE, initialProgress, cancellation, messages, work);
    }

    private JobSnapshot start(String owningTool, long timeoutMs, int maxRunning,
        String initialProgress, CancellationCapability cancellation, TimeoutMessages messages, JobWork work)
    {
        if (owningTool == null || owningTool.isBlank())
        {
            throw new IllegalArgumentException("Background job owning tool must not be blank"); //$NON-NLS-1$
        }
        if (work == null)
        {
            throw new IllegalArgumentException("Background job work must not be null"); //$NON-NLS-1$
        }
        long boundedTimeoutMs = Math.max(1L, timeoutMs);
        JobRecord record = new JobRecord(UUID.randomUUID().toString(), owningTool,
            initialProgress, cancellation, interruptLock);

        synchronized (jobsLock)
        {
            ensureOpen();
            // The running limit is checked FIRST, before anything is discarded: eviction makes
            // room for a job that is about to be stored, and a start rejected here stores
            // nothing. Evicting on the way to a refusal would throw away a completed job's
            // result for nobody, and its owner - still polling by id - would be told the job
            // never existed.
            if (inFlight.get() >= maxRunning)
            {
                return null;
            }
            evictOldestCompleted();
            if (jobs.size() >= maxStoredJobs)
            {
                throw new RejectedExecutionException("Background job registry is full with " //$NON-NLS-1$
                    + maxStoredJobs + " running jobs"); //$NON-NLS-1$
            }
            // Nested: the registry is starting work on behalf of a call that is already running.
            HeadlessLifetime.Lease lease = HeadlessLifetime.nestedToolOrRefuse();
            // Install ownership before publication: shutdown may cancel a newly visible record.
            record.onSlotRelease(() -> {
                inFlight.decrementAndGet();
                HeadlessLifetime.Lease.release(lease);
            });
            jobs.put(record.id, record);
            inFlight.incrementAndGet();
        }

        FutureTask<Void> task = new FutureTask<>(() -> {
            if (record.beginWork())
            {
                try (var running = ThreadLocalScope.open(RUNNING_HERE, record))
                {
                    runWork(record, timeoutMs, work);
                }
                finally
                {
                    record.releaseSlot();
                }
            }
            return null;
        });
        record.setWorkFuture(task);
        if (!record.isRunning())
        {
            // Already terminal before it could be submitted (a budget of a millisecond or two).
            record.cancelWork();
        }

        try
        {
            ScheduledFuture<?> deadline = deadlines.schedule(
                () -> timeOut(record, boundedTimeoutMs, messages), boundedTimeoutMs,
                TimeUnit.MILLISECONDS);
            record.setDeadlineFuture(deadline);
            workers.execute(task);
        }
        catch (RejectedExecutionException e)
        {
            record.fail("Background job could not start because the registry is stopping."); //$NON-NLS-1$
            // Nothing will run this task, so the cancelling side is the one that owes the slot.
            record.cancelWork();
            throw e;
        }
        return record.snapshot();
    }

    /** Package-local compatibility overload for lifecycle tests; production callers name an owner. */
    JobSnapshot start(long timeoutMs, int maxRunning, String initialProgress, JobWork work)
    {
        return start("background_jobs_test", timeoutMs, maxRunning, initialProgress, work); //$NON-NLS-1$
    }

    /**
     * Guards the interrupt of this thread against a platform call that swallows it: one pending now, and, on the
     * thread of a job, a stop that arrives during the call. On any other thread an interrupt that arrives during the
     * call can still be lost. A stop whose interrupt the work took itself before this call is left alone.
     *
     * @return to run right after the platform call: interrupts this thread again when that call lost an interrupt
     */
    static Runnable keepInterrupt()
    {
        JobRecord running = RUNNING_HERE.get();
        if (running == null)
        {
            return Thread.currentThread().isInterrupted() ? Thread.currentThread()::interrupt : () -> { };
        }
        boolean pending;
        int sentBefore;
        // Under the lock a stop has sent its interrupt or has not begun: it is counted on one side only.
        synchronized (running.interruptLock)
        {
            pending = Thread.currentThread().isInterrupted();
            sentBefore = running.interruptsSent;
        }
        return () -> {
            synchronized (running.interruptLock)
            {
                if (pending || running.interruptsSent != sentBefore)
                {
                    Thread.currentThread().interrupt();
                }
            }
        };
    }

    /**
     * @return whether the job on this thread was stopped before it committed: nothing it still waits for is wanted
     */
    static boolean stoppedBeforeCommit()
    {
        JobRecord running = RUNNING_HERE.get();
        return running != null && running.isStoppedBeforeCommit();
    }

    /** @return whether {@link #close()} has run, so no further job is admitted */
    public boolean isClosed()
    {
        return closed;
    }

    /**
     * Forgets a job whose result the caller has already received, so it neither occupies a registry
     * slot nor is evicted ahead of another owner's unread result. A running job is left alone.
     *
     * @param jobId job identifier
     * @return {@code true} when a terminal record was removed
     */
    public boolean discard(String jobId)
    {
        synchronized (jobsLock)
        {
            JobRecord record = jobs.get(jobId);
            if (record == null || record.completedAtMs() <= 0)
            {
                return false;
            }
            jobs.remove(jobId);
            return true;
        }
    }

    /** Sets {@link JobSnapshot#getOperation()} of a job its admission has just started. */
    void describe(String jobId, String operation)
    {
        synchronized (jobsLock)
        {
            JobRecord record = jobs.get(jobId);
            if (record != null)
            {
                record.operation = operation;
            }
        }
    }

    /** @return current job snapshot, or {@code null} when the id is unknown/evicted */

    public JobSnapshot get(String jobId)
    {
        JobRecord record;
        synchronized (jobsLock)
        {
            record = jobs.get(jobId);
        }
        return record != null ? record.snapshot() : null;
    }

    /**
     * The jobs whose status is {@link Status#RUNNING}, oldest first (admission order). The records
     * are collected under the registry lock and snapshotted outside it, as {@link #get} does, so a
     * reader never holds the registry while it waits on a record.
     *
     * @return snapshots of the running jobs; never {@code null}
     */
    public List<JobSnapshot> running()
    {
        List<JobRecord> records;
        synchronized (jobsLock)
        {
            records = new ArrayList<>(jobs.values());
        }
        List<JobSnapshot> running = new ArrayList<>();
        for (JobRecord record : records)
        {
            JobSnapshot snapshot = record.snapshot();
            if (snapshot.getStatus() == Status.RUNNING)
            {
                running.add(snapshot);
            }
        }
        return running;
    }

    /**
     * Waits at most the caller-provided budget for a job to become terminal.
     *
     * @param jobId job identifier
     * @param waitMs per-call wait budget in milliseconds
     * @return latest snapshot, or {@code null} when the id is unknown/evicted
     */
    public JobSnapshot await(String jobId, long waitMs)
    {
        JobRecord record;
        synchronized (jobsLock)
        {
            record = jobs.get(jobId);
        }
        if (record == null)
        {
            return null;
        }
        record.await(Math.max(0L, waitMs));
        return record.snapshot();
    }

    /**
     * Records what a cancellation of {@code jobId} that wins before the commit publishes as its result, for an owner
     * whose call already changed something before the job (the generic text would say nothing was handed over).
     * A cancellation that already won takes it too. Does nothing for an unknown id.
     *
     * @param jobId job identifier
     * @param answer the owner's answer for such a cancellation
     */
    public void uncommittedCancellationAnswer(String jobId, Object answer)
    {
        JobRecord record;
        synchronized (jobsLock)
        {
            record = jobs.get(jobId);
        }
        if (record != null)
        {
            record.uncommittedCancellationAnswer(answer);
        }
    }

    /**
     * Requests cancellation through the same commit handshake used by deadlines.
     * <p>
     * The decision is atomic with {@link ProgressReporter#tryCommit()}: either cancellation
     * wins while the work can still be abandoned, or the work has already been handed to an
     * external service and this method reports {@link CancellationOutcome#ALREADY_COMMITTED}
     * without interrupting it. The only exception is an explicit
     * {@link CancellationCapability} declared by the owner when the job starts: after consent,
     * that handler may stop committed work and produce {@link CancellationOutcome#TERMINATED}.
     * The registry never infers this from the owning tool's name. Reporting unsupported committed
     * work as cancelled would invite a retry of work that is already in flight.
     *
     * @param jobId job identifier
     * @return the cancellation decision and latest snapshot, or {@code null} for an unknown id
     */
    public CancellationResult cancel(String jobId)
    {
        JobRecord record;
        synchronized (jobsLock)
        {
            record = jobs.get(jobId);
        }
        if (record == null)
        {
            return null;
        }

        CancellationAttempt attempt = record.cancel();
        if (attempt.handler != null)
        {
            attempt = runCommittedCancellationHandler(record, attempt.handler);
        }
        if (attempt.outcome == CancellationOutcome.CANCELLED
            || attempt.outcome == CancellationOutcome.TERMINATED)
        {
            record.cancelWork();
        }
        return new CancellationResult(attempt.outcome, record.snapshot(), attempt.detail);
    }

    /**
     * As {@link #cancel}, but only while the owner has not handed the work over: committed work is left
     * running and no owner cancellation handler runs. For a call that stops waiting for its own job
     * before it could return the job's id.
     *
     * @param jobId job identifier
     * @return the cancellation decision and latest snapshot, or {@code null} for an unknown id
     */
    public CancellationResult cancelBeforeCommit(String jobId)
    {
        JobRecord record;
        synchronized (jobsLock)
        {
            record = jobs.get(jobId);
        }
        if (record == null)
        {
            return null;
        }
        CancellationAttempt attempt = record.cancelBeforeCommit();
        if (attempt.outcome == CancellationOutcome.CANCELLED)
        {
            record.cancelWork();
        }
        return new CancellationResult(attempt.outcome, record.snapshot(), attempt.detail);
    }

    private CancellationAttempt runCommittedCancellationHandler(JobRecord record,
        CommittedCancellationHandler handler)
    {
        HandlerInvocation invocation = new HandlerInvocation(record, handler);
        Future<?> handlerFuture;
        try
        {
            handlerFuture = cancellationHandlers.submit(invocation);
        }
        catch (RejectedExecutionException e)
        {
            record.committedCancellationHandlerExited(null, null);
            String detail = "The owning tool's cancellation handler could not start because the " //$NON-NLS-1$
                + "registry is stopping, so the committed work was NOT reported as stopped."; //$NON-NLS-1$
            return record.publishCommittedCancellation(null, detail);
        }

        try
        {
            if (invocation.await(committedCancellationHandlerTimeoutMs))
            {
                return publishHandlerInvocation(record, invocation);
            }
        }
        catch (InterruptedException e)
        {
            String detail = "The cancellation request was interrupted before the owning tool's " //$NON-NLS-1$
                + "handler completed, so the committed work was NOT reported as stopped and may " //$NON-NLS-1$
                + "still be running."; //$NON-NLS-1$
            invocation.cancel(handlerFuture);
            // No grace window: whether the handler is one millisecond or one hour from
            // returning is unknowable here, so its real outcome is reconciled on its own exit
            // instead of being guessed at by a timer.
            CancellationAttempt attempt = record.publishCommittedCancellation(null, detail);
            Thread.currentThread().interrupt();
            return attempt;
        }

        invocation.cancel(handlerFuture);
        String detail = "The owning tool's cancellation handler did not complete within " //$NON-NLS-1$
            + formatSeconds(committedCancellationHandlerTimeoutMs)
            + ", so the committed work was NOT reported as stopped and may still be running."; //$NON-NLS-1$
        return record.publishCommittedCancellation(null, detail);
    }

    private static CancellationAttempt publishHandlerInvocation(JobRecord record,
        HandlerInvocation invocation)
    {
        if (invocation.failure.get() == null)
        {
            return record.publishCommittedCancellation(invocation.outcome.get(), null);
        }

        String detail = committedCancellationFailureDetail(invocation.failure.get(), record.callerValues);
        CancellationAttempt attempt = record.publishCommittedCancellation(null, detail);
        if (invocation.failure.get() instanceof Error)
        {
            // Publishing first releases the deferred worker outcome. The Error then remains
            // visible instead of being dressed up as an ordinary handler failure.
            throw (Error)invocation.failure.get();
        }
        return attempt;
    }

    @Override
    public void close()
    {
        if (closed)
        {
            return;
        }
        closed = true;

        List<JobRecord> records;
        synchronized (jobsLock)
        {
            records = new ArrayList<>(jobs.values());
        }
        for (JobRecord record : records)
        {
            // Shutdown gets the same treatment as the deadline: a job whose request is already
            // handed over must not be published as "cancelled, try again", because the retry
            // after the restart would perform the action a second time. The pool is torn down
            // either way below - what is at stake here is only what a poller is told.
            if (record.failUnlessCommitted(
                "EDT-MCP is stopping; the background job was cancelled.", //$NON-NLS-1$
                "EDT-MCP is stopping, but this request was already handed over and cannot be " //$NON-NLS-1$
                    + "taken back.")) //$NON-NLS-1$
            {
                // Only what was actually failed gets cancelled, exactly as on the deadline path:
                // interrupting a committed job would turn into a gateway failure and publish a
                // retryable error over a request that is already on its way.
                record.cancelWork();
            }
        }

        deadlines.shutdownNow();
        cancellationHandlers.shutdownNow();
        // shutdown(), not shutdownNow(): a committed job was deliberately NOT cancelled above,
        // and interrupting its worker here would undo that - the gateway turns the interrupt
        // into a failure and the caller is told to retry work that is already under way. Every
        // job that COULD be abandoned has had its task cancelled, so nothing queued will run,
        // and awaitTermination still escalates to shutdownNow when the grace period is up: a
        // request that outlives the bundle cannot be saved, only reported honestly.
        workers.shutdown();
        awaitTermination(deadlines, deadlines::shutdownNow);
        awaitTermination(cancellationHandlers, cancellationHandlers::shutdownNow);
        awaitTermination(workers, () -> {
            // Counted as a stop: a worker inside a platform call that swallows the interrupt must learn of it.
            synchronized (interruptLock)
            {
                workers.shutdownNow();
                records.forEach(record -> record.interruptsSent++);
            }
        });

        synchronized (jobsLock)
        {
            jobs.clear();
        }
    }

    private void ensureOpen()
    {
        if (closed)
        {
            throw new RejectedExecutionException("Background job registry is stopped"); //$NON-NLS-1$
        }
    }

    private void evictOldestCompleted()
    {
        while (jobs.size() >= maxStoredJobs)
        {
            String oldestId = null;
            long oldestCompletion = Long.MAX_VALUE;
            for (Map.Entry<String, JobRecord> entry : jobs.entrySet())
            {
                long completedAt = entry.getValue().completedAtMs();
                if (completedAt > 0 && completedAt < oldestCompletion)
                {
                    oldestCompletion = completedAt;
                    oldestId = entry.getKey();
                }
            }
            if (oldestId == null)
            {
                return;
            }
            jobs.remove(oldestId);
        }
    }

    /**
     * Publishes a failure for any Throwable raised by the work, including after commit.
     * Errors are logged and rethrown after recording the failure; existing terminal and
     * cancellation decisions remain authoritative.
     */
    private static void runWork(JobRecord record, long timeoutMs, JobWork work)
    {
        if (!record.isRunning())
        {
            return;
        }
        // The worker scrubs as the call that started the job: that call's own values stay whole.
        try (var caller = LocationScrubber.asCaller(record.callerValues))
        {
            runWorkAsCaller(record, timeoutMs, work);
        }
    }

    private static void runWorkAsCaller(JobRecord record, long timeoutMs, JobWork work)
    {
        try
        {
            Object result = work.run(new ProgressReporter()
            {
                @Override
                public void add(String message)
                {
                    record.addProgress(message);
                }

                @Override
                public String jobId()
                {
                    return record.id;
                }

                @Override
                public boolean tryCommit()
                {
                    return record.tryCommit();
                }

                @Override
                public boolean isCancellationRequested()
                {
                    return record.isCancellationRequested();
                }

                @Override
                public Runnable retainSlot()
                {
                    return record.retainSlot();
                }

                @Override
                public long remainingMillis()
                {
                    return record.remainingMillis(timeoutMs);
                }

                @Override
                public void cancellationResult(Object result)
                {
                    record.lateCancellationResult(result);
                }
            });
            record.complete(result);
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            record.failFromWork("Background job was interrupted.", null); //$NON-NLS-1$
        }
        catch (MarkedFailure e)
        {
            record.failFromWork(failureMessage(e, record.callerValues), e.getMarker());
        }
        catch (Exception e) // NOSONAR job failures are retained for polling
        {
            record.failFromWork(failureMessage(e, record.callerValues), null);
        }
        catch (Error e) // NOSONAR fail the record before logging and rethrowing the Error
        {
            record.failFromWork(failureMessage(e, record.callerValues), null);
            Log.error("Background job " + record.id + " failed with an Error", e); //$NON-NLS-1$ //$NON-NLS-2$
            throw e;
        }
    }

    private static void timeOut(JobRecord record, long timeoutMs, TimeoutMessages messages)
    {
        String timeout = formatSeconds(timeoutMs);
        // Committed-or-fail is decided under the record's own lock. Reading the flag first and
        // failing afterwards would leave a window in which the work commits in between, and
        // the job would be published as a retryable failure for a request already on its way.
        if (record.failUnlessCommitted(
            messages != null ? messages.beforeCommit() : "Job exceeded its total timeoutSeconds budget of " //$NON-NLS-1$
                + timeout + ". Start a new job with a larger timeoutSeconds value, or check " //$NON-NLS-1$
                + "Workmate and network status.", //$NON-NLS-1$
            messages != null ? messages.afterCommit() : "The total timeoutSeconds budget of " + timeout //$NON-NLS-1$
                + " expired after the request was already handed over, so it is left to " //$NON-NLS-1$
                + "finish instead of being reported as failed.")) //$NON-NLS-1$
        {
            record.cancelWork();
        }
    }

    private static String formatSeconds(long timeoutMs)
    {
        if (timeoutMs % 1000L == 0)
        {
            return Long.toString(timeoutMs / 1000L) + " seconds"; //$NON-NLS-1$
        }
        return timeoutMs + " ms"; //$NON-NLS-1$
    }

    /** Polled by later calls too: private locations go, except those the call that started the job passed. */
    private static String failureMessage(Throwable failure, List<String> callerValues)
    {
        String message = failure.getMessage();
        return message == null || message.isBlank()
            ? failure.getClass().getSimpleName() : LocationScrubber.current().scrub(message, callerValues);
    }

    private static String committedCancellationFailureDetail(Throwable failure, List<String> callerValues)
    {
        return "The owning tool's cancellation handler failed, so the committed " //$NON-NLS-1$
            + "work was NOT reported as stopped: " + failureMessage(failure, callerValues); //$NON-NLS-1$
    }

    private static void awaitTermination(ExecutorService executor, Runnable shutDownNow)
    {
        try
        {
            if (!executor.awaitTermination(SHUTDOWN_WAIT_SECONDS, TimeUnit.SECONDS))
            {
                shutDownNow.run();
            }
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            shutDownNow.run();
        }
    }

    private static final class JobRecord
    {
        private final String id;
        private final String owningTool;
        private final CancellationCapability cancellation;
        private final long startedAtMs = System.currentTimeMillis();
        private final long startedAtNanos = System.nanoTime();
        private final List<ProgressEntry> progress = new ArrayList<>();
        private final CountDownLatch completed = new CountDownLatch(1);

        private Status status = Status.RUNNING;
        /** Set by the work once its request can no longer be taken back. */
        private boolean committed;
        /** True until the registry-owned handler thread actually exits. */
        private boolean cancellationHandlerInFlight;
        /** True once the bounded cancellation requester has published its decision. */
        private boolean committedCancellationSettled;
        /** Real handler outcome that arrived before the requester published its decision. */
        private CommittedCancellation lateCancellationOutcome;
        /** Real handler failure that arrived before the requester published its decision. */
        private Throwable lateCancellationFailure;
        /** Worker terminal publication waits only while the cancellation requester still waits. */
        private boolean terminalOutcomeDeferred;
        /** A cancellation won; its terminal state waits for the owning callable to exit. */
        private boolean cancellationRequested;
        private CancellationOutcome cancellationOutcome;
        private Object cancellationResult;
        /** The owner's answer for a cancellation that wins before the commit, or {@code null} for the generic one. */
        private Object uncommittedCancellationAnswer;
        /** What the work reported before it committed; it wins over {@link #uncommittedCancellationAnswer}. */
        private Object uncommittedReport;
        private String cancellationDetail;
        /** Terminal worker outcome held until an owner cancellation attempt is published. */
        private PendingTerminalOutcome pendingTerminalOutcome;
        private Object pendingResult;
        private String pendingErrorMessage;
        private String pendingErrorMarker;
        private long completedAtMs;
        private long completedAtNanos;
        private Object result;
        private String errorMessage;
        private String errorMarker;
        private Future<?> workFuture;
        /** The registry's; see {@link BackgroundJobs#interruptLock}. */
        private final Object interruptLock;
        /** How many interrupts the registry has sent to this work. */
        private int interruptsSent;
        private ScheduledFuture<?> deadlineFuture;
        /** Gives the admission slot back; see {@link #releaseSlot()}. */
        private Runnable slotRelease;
        private boolean slotReleased;
        private boolean ownerSlotReturned;
        private int slotHolds = 1;
        /** Opens once the owner's part of {@link #releaseSlot()} has returned, its release callback included. */
        private final CountDownLatch ownerExited = new CountDownLatch(1);
        /** The published DONE or FAILED came from the owning callable, so {@link #await} waits for the owner too. */
        private boolean ownerOutcome;
        private boolean pendingOwnerOutcome;
        /**
         * Which side owns the work, decided ONCE: the callable that starts it, or the canceller
         * that gets there first. Whoever wins the transition out of {@link WorkState#NOT_STARTED}
         * owes the admission slot, which is why this cannot be two separate flags.
         */
        private final AtomicReference<WorkState> workState =
            new AtomicReference<>(WorkState.NOT_STARTED);

        /** The values the call that started the job passed: its failure text keeps them. */
        final List<String> callerValues = LocationScrubber.callerValues();

        /** See {@link JobSnapshot#getOperation()}. */
        volatile String operation;

        JobRecord(String id, String owningTool, String initialProgress,
            CancellationCapability cancellation, Object interruptLock)
        {
            this.interruptLock = interruptLock;
            this.id = id;
            this.owningTool = owningTool;
            this.operation = owningTool;
            this.cancellation = cancellation;
            addProgress(initialProgress);
        }

        synchronized boolean isRunning()
        {
            return status == Status.RUNNING;
        }

        /**
         * Milliseconds left of this job's budget, counted from SUBMISSION (its {@code
         * startedAtNanos}), so queue time is spent budget like any other.
         *
         * @param timeoutMs the job's total budget
         * @return remaining milliseconds, never negative
         */
        long remainingMillis(long timeoutMs)
        {
            long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAtNanos);
            return Math.max(0L, timeoutMs - elapsed);
        }

        synchronized boolean tryCommit()
        {
            if (status != Status.RUNNING || cancellationRequested)
            {
                // The deadline (or anything else) already published a terminal outcome, so the
                // caller must not go through with the irreversible step it was about to take. A
                // cancellation whose worker is still unwinding is non-terminal but has won the
                // same handshake, so it must refuse the commit as well.
                return false;
            }
            committed = true;
            return true;
        }

        synchronized boolean isStoppedBeforeCommit()
        {
            return !committed && (cancellationRequested || status != Status.RUNNING);
        }

        synchronized boolean isCancellationRequested()
        {
            return cancellationRequested;
        }

        /** See {@link BackgroundJobs#uncommittedCancellationAnswer}; also fills a cancellation that already won. */
        synchronized void uncommittedCancellationAnswer(Object answer)
        {
            uncommittedCancellationAnswer = answer;
            if (cancellationRequested && cancellationOutcome == CancellationOutcome.CANCELLED
                && cancellationResult == null)
            {
                cancellationResult = answer;
                if (status == Status.CANCELLED && result == null)
                {
                    result = settledCancellationResult();
                }
            }
        }

        /** The result a won cancellation publishes; see {@link ProgressReporter#cancellationResult}. */
        private Object settledCancellationResult()
        {
            return cancellationOutcome == CancellationOutcome.CANCELLED && uncommittedCancellationAnswer != null
                && uncommittedReport != null ? uncommittedReport : cancellationResult;
        }

        /** See {@link ProgressReporter#cancellationResult}. */
        synchronized void lateCancellationResult(Object late)
        {
            if (!committed)
            {
                uncommittedReport = late;
                return;
            }
            boolean committedStop = cancellationOutcome == CancellationOutcome.TERMINATED
                || cancellationOutcome == CancellationOutcome.TERMINATION_REQUESTED;
            if (late == null || !cancellationRequested || !committedStop || cancellationResult != null)
            {
                return;
            }
            cancellationResult = late;
            if (status == Status.CANCELLED && result == null)
            {
                result = late;
            }
        }

        synchronized void setWorkFuture(Future<?> future)
        {
            workFuture = future;
        }

        /** @param release runs exactly once, when the worker thread is provably free */
        void onSlotRelease(Runnable release)
        {
            synchronized (this)
            {
                slotRelease = release;
            }
        }

        /** Adds one child reference while this owner still holds the slot. */
        synchronized Runnable retainSlot()
        {
            if (ownerSlotReturned)
            {
                throw new IllegalStateException("The owner has already returned its slot"); //$NON-NLS-1$
            }
            slotHolds++;
            AtomicBoolean returned = new AtomicBoolean();
            return () -> {
                if (returned.compareAndSet(false, true))
                {
                    releaseSlotHold();
                }
            };
        }

        /** Publishes owner cancellation at callable exit; child slots and release callbacks can outlive it. */
        void releaseSlot()
        {
            try
            {
                synchronized (this)
                {
                    if (ownerSlotReturned)
                    {
                        return;
                    }
                    ownerSlotReturned = true;
                    if (status == Status.RUNNING && cancellationRequested)
                    {
                        markCancelled(settledCancellationResult());
                    }
                }
                releaseSlotHold();
            }
            finally
            {
                ownerExited.countDown();
            }
        }

        private void releaseSlotHold()
        {
            Runnable release;
            synchronized (this)
            {
                if (--slotHolds != 0 || slotRelease == null)
                {
                    return;
                }
                // Take the callback exactly once, but retain the claim until it has returned.
                release = slotRelease;
                slotRelease = null;
            }
            // Lease release can run shutdown callbacks; hold neither record nor registry monitor.
            Throwable failure = null;
            try
            {
                release.run();
            }
            catch (RuntimeException | Error e) // NOSONAR the slot is marked released in finally; a runtime failure is logged, an Error is rethrown
            {
                failure = e;
            }
            finally
            {
                synchronized (this)
                {
                    slotReleased = true;
                }
            }
            if (failure != null)
            {
                // The job's outcome is already authoritative; a drain failure must not abort registry cleanup.
                Log.quietly("Background job " + id + " slot release failed", failure); //$NON-NLS-1$ //$NON-NLS-2$
                if (failure instanceof Error error)
                {
                    throw error;
                }
            }
        }

        /**
         * Takes ownership of the work, and with it of the admission slot.
         *
         * @return {@code false} when the job was cancelled before this point, in which case the
         *         work must NOT run and must NOT release the slot - the canceller won the same
         *         compare-and-set and has already accounted for it
         */
        boolean beginWork()
        {
            return workState.compareAndSet(WorkState.NOT_STARTED, WorkState.STARTED);
        }

        synchronized void setDeadlineFuture(ScheduledFuture<?> future)
        {
            deadlineFuture = future;
            if (status != Status.RUNNING)
            {
                future.cancel(false);
            }
        }

        synchronized void addProgress(String message)
        {
            if (status == Status.RUNNING && message != null && !message.isBlank())
            {
                progress.add(new ProgressEntry(System.currentTimeMillis(), message));
            }
        }

        boolean complete(Object completedResult)
        {
            ScheduledFuture<?> deadline;
            synchronized (this)
            {
                if (status != Status.RUNNING)
                {
                    return false;
                }
                if (terminalOutcomeDeferred)
                {
                    pendingTerminalOutcome = PendingTerminalOutcome.DONE;
                    pendingResult = completedResult;
                    pendingOwnerOutcome = true;
                    return true;
                }
                if (cancellationRequested)
                {
                    // A proven stop wins, but cannot become terminal until releaseSlot() proves
                    // that this callable has actually unwound.
                    return true;
                }
                status = Status.DONE;
                result = completedResult;
                ownerOutcome = true;
                completedAtMs = System.currentTimeMillis();
                completedAtNanos = System.nanoTime();
                deadline = deadlineFuture;
            }
            if (deadline != null)
            {
                deadline.cancel(false);
            }
            completed.countDown();
            return true;
        }

        boolean fail(String message)
        {
            return fail(message, null, null);
        }

        /** A failure the owning callable raised; see {@link #await}. */
        boolean failFromWork(String message, String marker)
        {
            return fail(message, null, marker, true);
        }

        /**
         * Fails the job unless the work has committed, deciding both under ONE lock.
         *
         * @param message failure to publish when the job can still be abandoned
         * @param committedNote progress line to record instead when it cannot
         * @return {@code true} when the job was actually failed
         */
        boolean failUnlessCommitted(String message, String committedNote)
        {
            return fail(message, committedNote, null);
        }

        /**
         * Atomically cancels uncommitted work, or claims the owner's explicit destructive
         * cancellation capability for committed work. The caller invokes a claimed handler
         * without this record's monitor and publishes its outcome through
         * {@link #publishCommittedCancellation(CommittedCancellation, String)}.
         *
         * @return the honest outcome of this cancellation request
         */
        synchronized CancellationAttempt cancel()
        {
            if (cancellationHandlerInFlight || terminalOutcomeDeferred)
            {
                // The worker may already have published a terminal result after the bounded
                // waiter gave up, but the destructive handler itself still owns this job.
                return new CancellationAttempt(CancellationOutcome.ALREADY_COMMITTED,
                    "A cancellation of this job is already in progress and has not " //$NON-NLS-1$
                        + "finished, so this request did nothing and did not start a " //$NON-NLS-1$
                        + "second one."); //$NON-NLS-1$
            }
            if (status != Status.RUNNING)
            {
                return new CancellationAttempt(CancellationOutcome.ALREADY_TERMINAL, null);
            }
            if (cancellationRequested)
            {
                // The launch/request was already stopped, but the worker still owns its slot. Do
                // not invoke a destructive owner handler twice while that worker unwinds.
                return new CancellationAttempt(cancellationOutcome, cancellationDetail);
            }
            if (committed)
            {
                if (cancellation != null)
                {
                    committedCancellationSettled = false;
                    lateCancellationOutcome = null;
                    cancellationHandlerInFlight = true;
                    terminalOutcomeDeferred = true;
                    return new CancellationAttempt(cancellation.handler);
                }
                addProgress("Cancellation was requested, but the owning tool had already " //$NON-NLS-1$
                    + "handed the work over and it cannot be recalled."); //$NON-NLS-1$
                return new CancellationAttempt(CancellationOutcome.ALREADY_COMMITTED, null);
            }
            return requestUncommittedCancellation();
        }

        /** {@link #cancel} without the committed branch: committed work and its handler are left alone. */
        synchronized CancellationAttempt cancelBeforeCommit()
        {
            if (cancellationHandlerInFlight || terminalOutcomeDeferred || committed)
            {
                return new CancellationAttempt(CancellationOutcome.ALREADY_COMMITTED, null);
            }
            if (status != Status.RUNNING)
            {
                return new CancellationAttempt(CancellationOutcome.ALREADY_TERMINAL, null);
            }
            if (cancellationRequested)
            {
                return new CancellationAttempt(cancellationOutcome, cancellationDetail);
            }
            return requestUncommittedCancellation();
        }

        private CancellationAttempt requestUncommittedCancellation()
        {
            progress.add(new ProgressEntry(System.currentTimeMillis(),
                "Cancellation requested before the owning tool handed the work over.")); //$NON-NLS-1$
            cancellationRequested = true;
            cancellationOutcome = CancellationOutcome.CANCELLED;
            cancellationResult = uncommittedCancellationAnswer;
            return new CancellationAttempt(CancellationOutcome.CANCELLED, null);
        }

        /**
         * Signals actual handler exit; only the registry-owned handler thread calls this.
         *
         * @return {@code true} when a late verified stop must interrupt the worker after this
         *         method releases the record monitor
         */
        synchronized boolean committedCancellationHandlerExited(CommittedCancellation outcome,
            Throwable failure)
        {
            cancellationHandlerInFlight = false;
            if (outcome == null && failure == null)
            {
                return false;
            }
            if (!committedCancellationSettled)
            {
                lateCancellationOutcome = outcome;
                lateCancellationFailure = failure;
                return false;
            }
            if (failure != null)
            {
                progress.add(new ProgressEntry(System.currentTimeMillis(),
                    "The owning tool's cancellation handler failed after its guard expired; " //$NON-NLS-1$
                        + "no late stop was reconciled: " + failureMessage(failure, callerValues))); //$NON-NLS-1$
                return false;
            }
            return reconcileLateCancellation(outcome);
        }

        /** Settles the bounded wait independently of whether the handler thread is still alive. */
        synchronized CancellationAttempt publishCommittedCancellation(
            CommittedCancellation stopped, String failureDetail)
        {
            if (stopped == null && lateCancellationOutcome != null)
            {
                // The handler exited while this waiter was already past its wait but not yet
                // holding the monitor. Its real outcome wins over the abandonment wording.
                stopped = lateCancellationOutcome;
                failureDetail = null;
            }
            else if (stopped == null && lateCancellationFailure != null)
            {
                // A real failure that won the same narrow race is more precise than saying only
                // that the handler missed its budget.
                failureDetail = committedCancellationFailureDetail(lateCancellationFailure, callerValues);
            }
            lateCancellationOutcome = null;
            lateCancellationFailure = null;
            committedCancellationSettled = true;
            terminalOutcomeDeferred = false;
            if (failureDetail != null)
            {
                addProgress(failureDetail);
                publishPendingTerminalOutcome();
                return new CancellationAttempt(CancellationOutcome.ALREADY_COMMITTED,
                    failureDetail);
            }
            if (stopped == null)
            {
                String detail = "The owning tool's cancellation handler returned no outcome, so " //$NON-NLS-1$
                    + "the committed work was NOT reported as stopped."; //$NON-NLS-1$
                addProgress(detail);
                publishPendingTerminalOutcome();
                return new CancellationAttempt(CancellationOutcome.ALREADY_COMMITTED, detail);
            }
            if (stopped.state == CommittedCancellationState.NOT_STOPPED)
            {
                addProgress(stopped.message);
                publishPendingTerminalOutcome();
                return new CancellationAttempt(CancellationOutcome.ALREADY_COMMITTED,
                    stopped.message);
            }

            boolean verified = stopped.state == CommittedCancellationState.STOPPED;
            progress.add(new ProgressEntry(System.currentTimeMillis(), verified
                ? "The owning tool stopped the committed work through its declared cancellation " //$NON-NLS-1$
                    + "capability." //$NON-NLS-1$
                : "The owning tool requested an irreversible stop of the committed work, but " //$NON-NLS-1$
                    + "could not verify that it finished.")); //$NON-NLS-1$
            cancellationRequested = true;
            cancellationOutcome = verified ? CancellationOutcome.TERMINATED
                : CancellationOutcome.TERMINATION_REQUESTED;
            cancellationResult = stopped.result;
            cancellationDetail = stopped.message;
            clearPendingTerminalOutcome();
            if (ownerSlotReturned)
            {
                // The callable already exited while the handler was running. Retained child slots
                // and resource release callbacks do not defer the owner's polling outcome.
                markCancelled(cancellationResult);
            }
            return new CancellationAttempt(cancellationOutcome, stopped.message);
        }

        private boolean reconcileLateCancellation(CommittedCancellation outcome)
        {
            if (outcome.state == CommittedCancellationState.NOT_STOPPED)
            {
                // Recorded directly, not through addProgress: the job is usually terminal by
                // now, and "the handler eventually reported it stopped nothing" is exactly the
                // context that explains why the published outcome was left standing.
                progress.add(new ProgressEntry(System.currentTimeMillis(), outcome.message));
                return false;
            }

            String supersession;
            if (status == Status.DONE)
            {
                supersession = "its destructive result supersedes the outcome already " //$NON-NLS-1$
                    + "published. The job had been published as done before the owning tool's " //$NON-NLS-1$
                    + "handler returned."; //$NON-NLS-1$
            }
            else if (status == Status.FAILED)
            {
                supersession = "its destructive result supersedes the outcome already " //$NON-NLS-1$
                    + "published. The job had been published as failed before the owning tool's " //$NON-NLS-1$
                    + "handler returned; the original failure was: " + errorMessage; //$NON-NLS-1$
            }
            else
            {
                supersession = "its destructive result supersedes any worker outcome when " //$NON-NLS-1$
                    + "cancellation is published."; //$NON-NLS-1$
            }
            progress.add(new ProgressEntry(System.currentTimeMillis(),
                "The owning tool's cancellation handler returned after its guard expired; " //$NON-NLS-1$
                    + supersession));
            boolean verified = outcome.state == CommittedCancellationState.STOPPED;
            cancellationRequested = true;
            cancellationOutcome = verified ? CancellationOutcome.TERMINATED
                : CancellationOutcome.TERMINATION_REQUESTED;
            cancellationResult = outcome.result;
            cancellationDetail = outcome.message;
            if (status == Status.DONE || status == Status.FAILED || ownerSlotReturned)
            {
                markCancelled(cancellationResult);
            }
            return verified;
        }

        private void markCancelled(Object cancellationResult)
        {
            clearPendingTerminalOutcome();
            status = Status.CANCELLED;
            ownerOutcome = false;
            result = cancellationResult;
            errorMessage = null;
            completedAtMs = System.currentTimeMillis();
            completedAtNanos = System.nanoTime();
            if (deadlineFuture != null)
            {
                deadlineFuture.cancel(false);
            }
            completed.countDown();
        }

        private boolean fail(String message, String committedNote, String marker)
        {
            return fail(message, committedNote, marker, false);
        }

        private boolean fail(String message, String committedNote, String marker, boolean byOwner)
        {
            ScheduledFuture<?> deadline;
            synchronized (this)
            {
                if (committedNote != null && committed)
                {
                    // The request is already on its way and cannot be taken back, so the
                    // budget is allowed to overrun and the work publishes its own outcome.
                    addProgress(committedNote);
                    return false;
                }
                if (status != Status.RUNNING)
                {
                    return false;
                }
                if (terminalOutcomeDeferred)
                {
                    pendingTerminalOutcome = PendingTerminalOutcome.FAILED;
                    pendingErrorMessage = message;
                    pendingErrorMarker = marker;
                    pendingOwnerOutcome = byOwner;
                    return true;
                }
                if (cancellationRequested)
                {
                    // Interruption is expected after a successful cancellation. The job remains
                    // non-terminal until releaseSlot() proves the callable has exited.
                    return true;
                }
                progress.add(new ProgressEntry(System.currentTimeMillis(),
                    "Failed: " + message)); //$NON-NLS-1$
                status = Status.FAILED;
                errorMessage = message;
                errorMarker = marker;
                ownerOutcome = byOwner;
                completedAtMs = System.currentTimeMillis();
                completedAtNanos = System.nanoTime();
                deadline = deadlineFuture;
            }
            if (deadline != null)
            {
                deadline.cancel(false);
            }
            completed.countDown();
            return true;
        }

        /** Publishes work that finished while the owner cancellation handler was running. */
        private void publishPendingTerminalOutcome()
        {
            if (pendingTerminalOutcome == null)
            {
                return;
            }
            if (cancellationHandlerInFlight)
            {
                progress.add(new ProgressEntry(System.currentTimeMillis(),
                    "A destructive cancellation handler for this job has not exited yet, so " //$NON-NLS-1$
                        + "this outcome may still be superseded.")); //$NON-NLS-1$
            }
            if (pendingTerminalOutcome == PendingTerminalOutcome.DONE)
            {
                status = Status.DONE;
                result = pendingResult;
            }
            else
            {
                progress.add(new ProgressEntry(System.currentTimeMillis(),
                    "Failed: " + pendingErrorMessage)); //$NON-NLS-1$
                status = Status.FAILED;
                errorMessage = pendingErrorMessage;
                errorMarker = pendingErrorMarker;
            }
            ownerOutcome = pendingOwnerOutcome;
            completedAtMs = System.currentTimeMillis();
            completedAtNanos = System.nanoTime();
            if (deadlineFuture != null)
            {
                deadlineFuture.cancel(false);
            }
            clearPendingTerminalOutcome();
            completed.countDown();
        }

        private void clearPendingTerminalOutcome()
        {
            pendingTerminalOutcome = null;
            pendingResult = null;
            pendingErrorMessage = null;
            pendingErrorMarker = null;
            pendingOwnerOutcome = false;
        }

        /**
         * Stops the work, and settles who owes the admission slot in the same step.
         * <p>
         * ONE compare-and-set decides which case this is, so the two sides cannot both act:
         * work that never started is cancelled here and its slot is owed by this side, because
         * the callable that would have released it will never run. Work that HAS started is
         * left to its own callable - it still owns the pool thread, and handing its slot to a
         * replacement would promise a thread that is not free.
         * <p>
         * A started callable is stopped through its own future, never by interrupting a thread
         * this record remembers: the pool reuses threads, so a remembered thread may by then be
         * running somebody else's job, and the interrupt would land on that job instead.
         * {@code FutureTask} interrupts only while its own runner is still set, which is exactly
         * the guarantee needed here.
         */
        void cancelWork()
        {
            Future<?> future;
            synchronized (this)
            {
                future = workFuture;
            }
            if (workState.compareAndSet(WorkState.NOT_STARTED, WorkState.CANCELLED_BEFORE_START))
            {
                if (future != null)
                {
                    future.cancel(false);
                }
                releaseSlot();
                return;
            }
            if (future != null)
            {
                synchronized (interruptLock)
                {
                    if (future.cancel(true))
                    {
                        interruptsSent++;
                    }
                }
            }
        }

        /** Waits within the budget for the job to complete and, where awaited, for its owner to exit. */
        void await(long waitMs)
        {
            if (waitMs <= 0)
            {
                return;
            }
            BoundedJob.Deadline budget = new BoundedJob.Deadline(waitMs);
            try
            {
                // The owner publishes its answer before it returns its slot; within the same budget, the
                // caller sees that slot returned, so a slot still held after an answer is a retained child's.
                for (CountDownLatch pending = pendingExit(); pending != null; pending = pendingExit())
                {
                    if (!pending.await(budget.remainingMs(), TimeUnit.MILLISECONDS))
                    {
                        break; // A timeout still leaves the latest snapshot available to the caller.
                    }
                }
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
            }
        }

        /** What {@link #await} still waits for: the job's completion, then its owner's exit where awaited. */
        private CountDownLatch pendingExit()
        {
            if (completed.getCount() > 0)
            {
                return completed;
            }
            return awaitsOwnerExit() && ownerExited.getCount() > 0 ? ownerExited : null;
        }

        private synchronized boolean awaitsOwnerExit()
        {
            return ownerOutcome && (status == Status.DONE || status == Status.FAILED);
        }

        synchronized long completedAtMs()
        {
            // Terminal publication precedes the worker's slot-release finally. Keep its record
            // until that handshake and any abandoned destructive handler have both finished.
            return !slotReleased || isClaimed() ? 0L : completedAtMs;
        }

        synchronized JobSnapshot snapshot()
        {
            long endNanos = status == Status.RUNNING ? System.nanoTime() : completedAtNanos;
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(
                Math.max(0L, endNanos - startedAtNanos));
            return new JobSnapshot(new JobSnapshot.Origin(id, owningTool, callerValues, operation), status,
                new JobSnapshot.Timing(startedAtMs, completedAtMs, elapsedMs), new ArrayList<>(progress),
                new JobSnapshot.Outcome(result, errorMessage, errorMarker),
                cancellation != null ? cancellation.previewWarning : null,
                new JobSnapshot.Hold(isClaimed(), cancellationHandlerInFlight, !slotReleased, committed));
        }

        private boolean isClaimed()
        {
            return status == Status.RUNNING || cancellationHandlerInFlight
                || terminalOutcomeDeferred;
        }
    }

    /** Worker terminal state deferred while committed cancellation is being attempted. */
    private enum PendingTerminalOutcome
    {
        DONE,
        FAILED
    }
}
