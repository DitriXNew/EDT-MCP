/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.Timer;
import java.util.TimerTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.IJobChangeEvent;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.core.runtime.jobs.JobChangeAdapter;

import com.ditrix.edt.mcp.server.host.Log;

/**
 * Runs a unit of platform work in a background {@link Job} and waits for it with a hard
 * deadline, so an unattended MCP call can never be held open indefinitely by a wedged
 * platform operation.
 *
 * <p>Two layers of protection, but only ONE of them is always present:
 * <ul>
 * <li>the work receives the {@link Job}'s own {@link IProgressMonitor}, which is cancelled
 * when the deadline elapses — a platform call that polls its monitor (notably one waiting
 * for a conflicting scheduling rule) unwinds with {@code OperationCanceledException}. This
 * layer only exists for work that HAS a monitor to poll: {@code ApplicationSupport}'s six
 * bounded entry points wrap {@code IApplicationManager} calls that take no monitor at all
 * (EDT declares no such overload), so for every one of them this layer is inert by
 * construction and the deadline below is the whole guarantee;</li>
 * <li>the caller stops waiting at the deadline regardless — cancellation is cooperative and
 * cannot preempt code that never polls, so the bound on the CALLER is what actually
 * guarantees an answer.</li>
 * </ul>
 *
 * <p><b>A timed-out job usually keeps running.</b> Cancelling only asks it to stop; the caller
 * must report the timeout honestly rather than pretend the work was undone. The one exception is
 * a job the deadline caught while it was still QUEUED: cancelling it there stops it from ever
 * starting, and reporting THAT as "it may still be running" is the opposite of the truth — hence
 * the separate {@link Outcome#TIMED_OUT_BEFORE_START}.
 *
 * <p>The job is joined synchronously only until the caller's deadline. A caller whose unattended-
 * safety guard must outlive that bounded wait can use the completion-callback overload to release
 * the guard when the Job manager reports eventual completion.
 */
public final class BoundedJob
{
    /**
     * A monotonic, replaceable phase deadline. Moving it wakes the caller, so a shorter phase
     * takes effect immediately. Expiry/cancellation permanently closes it: late work cannot
     * reopen admission. The clock seam lets phase transitions be tested without sleeping.
     */
    public static final class Deadline
    {
        private final LongSupplier nanoTime;
        private long endNanos;
        private boolean closed;
        private boolean completed;

        public Deadline(long timeoutMs)
        {
            this(timeoutMs, System::nanoTime);
        }

        /** A deadline on a given clock, for owners whose callers inject time in tests. */
        public Deadline(long timeoutMs, LongSupplier nanoTime)
        {
            this.nanoTime = nanoTime;
            endNanos = nanoTime.getAsLong() + TimeUnit.MILLISECONDS.toNanos(Math.max(1L, timeoutMs));
        }

        /**
         * A deadline that ends at the same instant on the same clock, for one of several jobs sharing this budget:
         * ending that job closes the copy, not this deadline.
         */
        public synchronized Deadline copy()
        {
            return new Deadline(this);
        }

        private Deadline(Deadline source)
        {
            nanoTime = source.nanoTime;
            endNanos = source.endNanos;
            closed = source.closed;
        }

        /** Returns false after expiry, completion or cancellation; never revives an expired phase. */
        public synchronized boolean startPhase(long timeoutMs)
        {
            return startPhaseNanos(TimeUnit.MILLISECONDS.toNanos(Math.max(1L, timeoutMs)));
        }

        /** Replaces a live phase without rounding the saved operation remainder to milliseconds. */
        public synchronized boolean startPhaseNanos(long timeoutNanos)
        {
            long now = nanoTime.getAsLong();
            if (closed || completed || endNanos - now <= 0L || timeoutNanos <= 0L)
            {
                cancel();
                return false;
            }
            endNanos = now + timeoutNanos;
            notifyAll();
            return true;
        }

        /** Atomically saves the exact live remainder and replaces it with the consent deadline. */
        public synchronized long suspendFor(long timeoutMs)
        {
            long now = nanoTime.getAsLong();
            long remaining = endNanos - now;
            if (closed || completed || remaining <= 0L)
            {
                cancel();
                return 0L;
            }
            endNanos = now + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
            notifyAll();
            return remaining;
        }

        public synchronized long remainingMs()
        {
            long remaining = endNanos - nanoTime.getAsLong();
            if (closed || remaining <= 0L)
            {
                closed = true;
                notifyAll();
                return 0L;
            }
            return TimeUnit.NANOSECONDS.toMillis(remaining - 1L) + 1L;
        }

        /**
         * Admits an action only while the phase is live. Synchronize on this deadline around the call and
         * the caller's own entry flag: {@link #close()} then separates "entered before" from "never will".
         */
        public synchronized boolean admit()
        {
            return !completed && remainingMs() > 0L;
        }

        /** Closes admission permanently; idempotent. */
        public synchronized void close()
        {
            cancel();
        }

        private synchronized void complete()
        {
            completed = remainingMs() > 0L;
            notifyAll();
        }

        private synchronized void cancel()
        {
            closed = true;
            notifyAll();
        }

        private synchronized boolean await() throws InterruptedException
        {
            long remaining;
            while (!completed && (remaining = remainingMs()) > 0L)
            {
                wait(remaining);
            }
            return completed;
        }
    }

    /**
     * Evidence around a platform call, shared with set_extension_base_project (#1091).
     * Entry and revocation each use one CAS: a revoked queued job cannot mutate later.
     */
    public static class CallEvidence
    {
        private enum Stage
        {
            /** The platform has not been called; it still can be. */
            NOT_ENTERED,
            /** The platform was not called and never will be. */
            REVOKED,
            /** The platform was called and has not returned. */
            ENTERED,
            /** The platform returned or raised. */
            RETURNED
        }

        private final AtomicReference<Stage> stage = new AtomicReference<>(Stage.NOT_ENTERED);
        /**
         * The job, immediately before it calls the platform.
         *
         * @return false when the call was revoked: the platform must not be called
         */
        public boolean enter()
        {
            return stage.compareAndSet(Stage.NOT_ENTERED, Stage.ENTERED);
        }

        /** Whether the platform was called and has not returned. */
        boolean isEntered()
        {
            return stage.get() == Stage.ENTERED;
        }

        /** Records that the platform call returned or raised. */
        public void returned()
        {
            // Cleanup of work revoked before entry must not reopen its admission.
            stage.compareAndSet(Stage.ENTERED, Stage.RETURNED);
        }

        /**
         * The caller, when it stops waiting: a call that has not entered the platform must not enter it later.
         *
         * @return true when the platform was not entered and now never will be
         */
        public boolean revoke()
        {
            stage.compareAndSet(Stage.NOT_ENTERED, Stage.REVOKED);
            return stage.get() == Stage.REVOKED;
        }

        /** Whether the call was given up before the platform was entered. */
        public boolean isRevoked()
        {
            return stage.get() == Stage.REVOKED;
        }

        /** Whether the platform call has ended (returned or raised). */
        public boolean hasReturned()
        {
            return stage.get() == Stage.RETURNED;
        }

    }

    /** How a bounded run ended. */
    public enum Outcome
    {
        /** The work returned before the deadline (it may still have failed — see the failure). */
        COMPLETED,
        /** The deadline elapsed first; the job was cancelled but may still be running. */
        TIMED_OUT,
        /**
         * The deadline elapsed while the job was still QUEUED, and cancelling it kept it from ever
         * starting. The work did NOT run and will not run — the opposite of {@link #TIMED_OUT},
         * where it is still in flight, and the distinction the caller's message turns on.
         *
         * <p>RARE for the job shape used here. A rule-less job is never held by
         * {@code findBlockingJob}, and {@code jobQueued} always produces a worker for it, so it
         * normally starts at once; a SUSPENDED job manager makes {@code join} return immediately
         * and lands on {@link #NOT_RUN} instead. Treat this as the narrow race where our cancel
         * beats the worker to the start line, not as "the queue was busy".
         */
        TIMED_OUT_BEFORE_START,
        /**
         * The waiting thread was interrupted, before the wait or during it; the job was cancelled but may still be
         * running.
         */
        INTERRUPTED,
        /**
         * The bounded wait ended without observing entry into the work. Something else may have
         * cancelled it, but a suspended manager can still hold the queued job and run it after
         * resume. This outcome alone proves neither cancellation nor that the work cannot run.
         * Distinguished from {@link #COMPLETED} because success is not established; distinguished from
         * {@link #TIMED_OUT_BEFORE_START} because OUR deadline was not what stopped it, so
         * "retry with a larger timeout" would be the wrong advice.
         */
        NOT_RUN
    }

    /**
     * The work to run under a deadline.
     */
    @FunctionalInterface
    public interface IBoundedWork
    {
        /**
         * Performs the work.
         *
         * @param monitor the job's monitor; cancelled when the deadline elapses
         * @throws Exception any failure — captured into {@link Result#getFailure()}, never
         *     propagated out of the job thread
         */
        void run(IProgressMonitor monitor) throws Exception; // NOSONAR the work is arbitrary platform code
    }

    /**
     * Hands a prepared job to the job manager. Production is {@link McpJobs#schedule(Job)}; a
     * test substitutes a scheduler that never schedules the job, or schedules it with a delay the
     * deadline cannot outlast, and so produces the two never-ran outcomes
     * ({@link Outcome#NOT_RUN}, {@link Outcome#TIMED_OUT_BEFORE_START}) on demand - the only
     * deterministic way to reach a branch a caller keeps for them.
     */
    @FunctionalInterface
    public interface IJobScheduler
    {
        /**
         * Schedules {@code job} - or, in a test, deliberately holds it back.
         *
         * @param job the job to schedule
         */
        void schedule(Job job);
    }

    static class CompletionListener extends JobChangeAdapter
    {
        private final String jobName;
        private final Runnable completion;
        private final AtomicBoolean completionCalled = new AtomicBoolean();
        private final AtomicReference<Job> attachedJob = new AtomicReference<>();

        CompletionListener(String jobName, Runnable completion)
        {
            this.jobName = jobName;
            this.completion = completion;
        }

        void attach(Job job)
        {
            if (!attachedJob.compareAndSet(null, job))
            {
                throw new IllegalStateException("Completion listener is already attached"); //$NON-NLS-1$
            }
            try
            {
                job.addJobChangeListener(this);
            }
            catch (RuntimeException | Error e)
            {
                attachedJob.compareAndSet(job, null);
                throw e;
            }
        }

        @Override
        public void done(IJobChangeEvent event)
        {
            complete();
        }

        synchronized void complete()
        {
            if (!completionCalled.compareAndSet(false, true))
            {
                return;
            }
            Job job = attachedJob.getAndSet(null);
            try
            {
                if (job != null)
                {
                    job.removeJobChangeListener(this);
                }
            }
            finally
            {
                runCompletion();
            }
        }

        private void runCompletion()
        {
            try
            {
                completion.run();
            }
            catch (Throwable t) // NOSONAR lifecycle notification must not damage the Job manager
            {
                Log.error("Bounded job completion callback failed: " + jobName, t); //$NON-NLS-1$
            }
        }
    }

    /**
     * The outcome of a bounded run.
     */
    public static final class Result
    {
        private final Outcome outcome;
        private final long elapsedMs;
        private final Throwable failure;

        Result(Outcome outcome, long elapsedMs, Throwable failure)
        {
            this.outcome = outcome;
            this.elapsedMs = elapsedMs;
            this.failure = failure;
        }

        /**
         * @return how the run ended
         */
        public Outcome getOutcome()
        {
            return outcome;
        }

        /**
         * @return wall-clock milliseconds the caller waited
         */
        public long getElapsedMs()
        {
            return elapsedMs;
        }

        /**
         * @return the throwable the work raised, or {@code null} when it did not raise one
         *     (always {@code null} for {@link Outcome#TIMED_OUT}, where the work never returned)
         */
        public Throwable getFailure()
        {
            return failure;
        }

        /**
         * @return {@code true} when the work returned before the deadline WITHOUT raising
         */
        public boolean isSuccess()
        {
            return outcome == Outcome.COMPLETED && failure == null;
        }
    }

    /**
     * How long to wait, after cancelling a timed-out job, for it to leave the scheduler.
     * <p>
     * Paid only when the job has not entered the work yet, which for a job that IS running is a
     * window of microseconds (the flag is the first statement of the job body) — so in the normal
     * wedged case this costs nothing, and in the queued case it buys a definite answer.
     */
    public static final long NOT_STARTED_GRACE_MS = 500;

    private BoundedJob()
    {
        // Utility
    }

    /** Whether the bounded caller returned while the underlying work may still be running. */
    public static boolean isInconclusive(Outcome outcome)
    {
        return outcome == Outcome.TIMED_OUT || outcome == Outcome.INTERRUPTED;
    }

    /**
     * Whether a bounded run PROVES its Job has ended, for ownership that must outlive anything the
     * Job can still do. Stricter than {@code !isInconclusive}: {@link Outcome#NOT_RUN} is not proof
     * (a suspended Job manager still holds the queued Job and runs it after resume), and neither is
     * any other never-ran outcome - their terminal notification, which EDT also sends for a Job
     * cancelled before it ran, is what ends such ownership.
     *
     * @param result the bounded result, or {@code null} when the run rethrew an {@link Error}
     *     (which it does only after its Job has terminated)
     * @return {@code true} only when the Job has definitely ended
     */
    public static boolean provablyEnded(Result result)
    {
        return result == null || result.getOutcome() == Outcome.COMPLETED;
    }

    /**
     * Runs {@code work} in a background job and waits at most {@code timeoutMs} for it.
     *
     * <p>An {@link Error} raised by the work is NOT captured as a result: it is rethrown on the
     * calling thread, exactly as it would have propagated before the work moved off that thread.
     * Only {@link Exception}s are reportable outcomes.
     *
     * @param jobName   the job name shown in EDT's progress UI
     * @param timeoutMs the deadline in milliseconds (values below 1 are treated as 1). A run that
     *     expires WITHOUT the work having started may exceed it by up to
     *     {@value #NOT_STARTED_GRACE_MS} ms while it establishes that fact — the alternative is
     *     answering "it may still be running" about work that never began
     * @param work      the work to run
     * @return the outcome — never {@code null}, never throws for a work that raised an Exception
     */
    public static Result run(String jobName, long timeoutMs, IBoundedWork work)
    {
        return run(jobName, timeoutMs, work, null);
    }

    /**
     * Releases an operation guard after a bounded wait without releasing it while inconclusive work
     * may still be running.
     *
     * <p>Pass {@link #jobFinished()} to the completion-callback overload of {@link #run}, then call
     * {@link #afterBoundedWait(boolean)} in the bounded caller's {@code finally}. A conclusive wait
     * releases immediately. A timeout or interruption defers release until the Job's terminal
     * notification, with a caller-supplied hard cap so a broken Job lifecycle cannot leak the guard
     * forever. Completion and the cap converge on one exactly-once release.
     */
    public static final class DeferredCleanup
    {
        private final Runnable cleanup;
        private final long capMs;
        private final String timerName;
        private final AtomicBoolean jobFinished = new AtomicBoolean();
        private final AtomicBoolean deferred = new AtomicBoolean();
        private final AtomicBoolean cleaned = new AtomicBoolean();
        private final AtomicReference<Timer> deadline = new AtomicReference<>();

        /**
         * @param cleanup the guard release, invoked exactly once
         * @param capMs maximum time to retain the guard after an inconclusive bounded wait
         * @param timerName diagnostic name for the daemon timer enforcing the hard cap
         */
        public DeferredCleanup(Runnable cleanup, long capMs, String timerName)
        {
            this(cleanup, Math.max(1L, capMs), timerName, true);
        }

        private DeferredCleanup(Runnable cleanup, long capMs, String timerName, boolean capped)
        {
            this.cleanup = cleanup;
            this.capMs = capped ? capMs : NO_CAP;
            this.timerName = timerName;
        }

        /**
         * A cleanup with NO time cap: after an inconclusive wait it runs only on the Job's terminal
         * notification. For ownership whose early release is worse than a retained record - a stop
         * that, finishing late, would take down a server started in the meantime.
         *
         * @param cleanup the release, invoked exactly once
         * @return the uncapped cleanup
         */
        public static DeferredCleanup untilJobFinished(Runnable cleanup)
        {
            return new DeferredCleanup(cleanup, NO_CAP, null, false);
        }

        /** Marker for {@link #untilJobFinished}: no deadline is ever scheduled. */
        private static final long NO_CAP = -1L;

        /** Records the underlying Job's terminal notification. */
        public void jobFinished()
        {
            jobFinished.set(true);
            if (deferred.get())
            {
                cleanOnce();
            }
        }

        /**
         * Records the bounded caller's outcome and either releases now or starts the deferred cap.
         *
         * @param conclusive {@code true} only when the underlying work has definitely ended
         */
        public void afterBoundedWait(boolean conclusive)
        {
            if (conclusive)
            {
                cleanOnce();
                return;
            }
            deferred.set(true);
            if (jobFinished.get())
            {
                cleanOnce();
            }
            if (!cleaned.get() && capMs != NO_CAP)
            {
                scheduleDeadline();
            }
        }

        private void scheduleDeadline()
        {
            boolean capInPlace = false;
            try
            {
                // The timer is made inside the guarded part: starting its thread can fail as well, with an Error
                // (no native thread left), and the guard must not leak for that either.
                Timer timer = new Timer(timerName, true);
                if (deadline.compareAndSet(null, timer))
                {
                    timer.schedule(new TimerTask()
                    {
                        @Override
                        public void run()
                        {
                            cleanOnce();
                        }
                    }, capMs);
                }
                else
                {
                    timer.cancel();
                }
                capInPlace = true;
            }
            catch (RuntimeException e) // NOSONAR nothing to report: the guard is released below
            {
                capInPlace = false;
            }
            finally
            {
                // If the cap itself is unavailable, release now rather than leak a guard forever - whatever made
                // it unavailable: an Error goes on to the caller, after the release.
                if (!capInPlace)
                {
                    cancelDeadline();
                    cleanOnce();
                }
            }
            if (cleaned.get())
            {
                cancelDeadline();
            }
        }

        private void cleanOnce()
        {
            if (cleaned.compareAndSet(false, true))
            {
                cancelDeadline();
                cleanup.run();
            }
        }

        private void cancelDeadline()
        {
            Timer timer = deadline.getAndSet(null);
            if (timer != null)
            {
                timer.cancel();
            }
        }
    }

    /**
     * Runs {@code work} in a background job, waits at most {@code timeoutMs} for it, and invokes
     * {@code completion} when the Job manager eventually reports the job done.
     *
     * <p>The completion belongs to the Job lifecycle, not the caller's bounded wait: after
     * {@link Outcome#TIMED_OUT} or {@link Outcome#INTERRUPTED}, this method still returns on time and
     * the callback runs later when the Job manager reports the Job done. A non-null callback is
     * invoked exactly once, including when the job is cancelled before entering {@code work}. If
     * scheduling itself raises, the callback runs before that failure is propagated. Otherwise it
     * runs on whichever thread EDT delivers the job's {@code done} notification on - e.g. the job's
     * worker, or a thread that cancels the job, possibly before this method returns - so it must not
     * block. A job that a suspended Job manager still holds has not ended: this method answers
     * {@link Outcome#NOT_RUN} for it, and the callback comes only once that job has ended - it ran,
     * or something cancelled it.
     *
     * @param jobName the job name shown in EDT's progress UI
     * @param timeoutMs the caller's deadline in milliseconds
     * @param work the work to run
     * @param completion optional callback invoked after the operation ends, whether work succeeded,
     *     raised, never started, or could not be scheduled
     * @return the bounded outcome
     */
    public static Result run(String jobName, long timeoutMs, IBoundedWork work, Runnable completion)
    {
        return run(jobName, timeoutMs, work, completion, McpJobs::schedule);
    }

    /**
     * {@link #run(String, long, IBoundedWork, Runnable)} with the scheduler injected.
     *
     * <p>A seam, not a policy: production callers pass {@link McpJobs#schedule(Job)} - which is
     * what the four-argument overload does - and a caller whose own handling of a job that never
     * ran needs a test passes a scheduler that keeps the job from running.
     *
     * @param jobName the job name shown in EDT's progress UI
     * @param timeoutMs the caller's deadline in milliseconds
     * @param work the work to run
     * @param completion optional callback invoked after the operation ends, or {@code null}
     * @param scheduler what hands the job to the job manager
     * @return the bounded outcome
     */
    public static Result run(String jobName, long timeoutMs, IBoundedWork work, Runnable completion,
        IJobScheduler scheduler)
    {
        return run(jobName, timeoutMs, work, completion, scheduler, null);
    }

    /** Optional nonblocking admission closure, called BEFORE abandoning the bounded wait. */
    public static Result runWithCancellation(String jobName, long timeoutMs, IBoundedWork work,
            Runnable beforeCancellation)
    {
        return run(jobName, timeoutMs, work, null, McpJobs::schedule, beforeCancellation);
    }

    /** Bounded waiting and terminal completion have separate lifetimes. */
    public static Result runWithCancellation(String jobName, long timeoutMs, IBoundedWork work,
        Runnable beforeCancellation, Runnable completion)
    {
        return run(jobName, timeoutMs, work, completion, McpJobs::schedule, beforeCancellation);
    }

    /** Runs against a phase deadline shared with the work, rather than a fixed join timeout. */
    public static Result runWithDeadline(String jobName, Deadline deadline, IBoundedWork work,
        Runnable completion)
    {
        return run(jobName, 0L, work, completion, McpJobs::schedule, null, deadline);
    }

    private static Result run(String jobName, long timeoutMs, IBoundedWork work, Runnable completion,
            IJobScheduler scheduler, Runnable beforeCancellation)
    {
        return run(jobName, timeoutMs, work, completion, scheduler, beforeCancellation, null);
    }

    private static Result run(String jobName, long timeoutMs, IBoundedWork work, Runnable completion,
            IJobScheduler scheduler, Runnable beforeCancellation, Deadline deadline)
    {
        Runnable cancelAdmission = beforeCancellation == null ? () -> { } : beforeCancellation;
        long startMs = System.currentTimeMillis();
        // Written by the job thread, read by the calling thread only after join() reports the job
        // finished (or the deadline's synchronized completion notification does) — that report
        // is the happens-before edge. On the TIMED_OUT path they are not
        // read at all, precisely because the job may still be writing them.
        final Throwable[] failureHolder = new Throwable[1];
        // Atomic, not a boolean[]: on the TIMEOUT path this is read by the waiting thread with no
        // join() edge in front of it, so it needs to be safely published on its own.
        final AtomicBoolean enteredWork = new AtomicBoolean(false);

        Job job = new Job(jobName)
        {
            /** Consumed by the one and only schedule this job is allowed. */
            private final AtomicBoolean scheduledOnce = new AtomicBoolean(false);

            @Override
            public boolean shouldSchedule()
            {
                // The classification below reads "did the work start?" AFTER the job left the
                // scheduler, and the failure holder is a plain array — both are sound only for a
                // job that runs AT MOST ONCE. Every global IJobChangeListener is handed this Job
                // object and could re-schedule it; refusing every schedule after our own turns
                // "unlikely" into "impossible". The platform asks this exactly once per schedule
                // (InternalJob.schedule), and its own self-reschedule path is short-circuited
                // before the question is put (JobManager.endJob), so a normal run never spends
                // the token.
                return scheduledOnce.compareAndSet(false, true);
            }

            @Override
            protected void canceling()
            {
                if (deadline != null)
                {
                    deadline.cancel();
                }
                cancelAdmission.run();
            }

            @Override
            protected IStatus run(IProgressMonitor monitor)
            {
                enteredWork.set(true);
                try
                {
                    work.run(monitor);
                }
                catch (Throwable t) // NOSONAR captured here, but an Error is rethrown by the caller
                {
                    failureHolder[0] = t;
                }
                return Status.OK_STATUS;
            }
        };
        CompletionListener completionListener = attachCompletion(jobName, job, completion, deadline);
        job.setUser(false);
        try
        {
            scheduler.schedule(job);
        }
        catch (RuntimeException | Error e) // NOSONAR clean up, then rethrow the same failure
        {
            cancelAdmission.run();
            if (completionListener != null)
            {
                completionListener.complete();
            }
            throw e;
        }

        boolean finished;
        try
        {
            finished = deadline == null ? job.join(Math.max(1L, timeoutMs), new NullProgressMonitor())
                : deadline.await();
        }
        catch (InterruptedException e)
        {
            cancelInterrupted(job, deadline, cancelAdmission);
            return new Result(Outcome.INTERRUPTED, System.currentTimeMillis() - startMs, e);
        }

        if (!finished)
        {
            return timedOut(job, deadline, cancelAdmission, enteredWork, startMs);
        }

        long elapsedMs = System.currentTimeMillis() - startMs;
        if (!enteredWork.get())
        {
            // A cancellation or a suspended manager's early join return. The latter leaves the
            // job queued, so callers need terminal completion evidence to claim it cannot run.
            return new Result(Outcome.NOT_RUN, elapsedMs, null);
        }
        if (failureHolder[0] instanceof Error)
        {
            // Preserve pre-#349 semantics: an Error was never a reportable tool outcome, it
            // propagated. Moving the work to a job thread must not turn that into a JSON error.
            throw (Error)failureHolder[0];
        }
        return new Result(Outcome.COMPLETED, elapsedMs, failureHolder[0]);
    }

    /** Attaches the terminal completion (the deadline's, then the caller's) when there is any. */
    private static CompletionListener attachCompletion(String jobName, Job job, Runnable completion,
        Deadline deadline)
    {
        CompletionListener completionListener = null;
        if (completion != null || deadline != null)
        {
            completionListener = new CompletionListener(jobName, () -> {
                if (deadline != null)
                {
                    deadline.complete();
                }
                if (completion != null)
                {
                    completion.run();
                }
            });
            completionListener.attach(job);
        }
        return completionListener;
    }

    /** Cancels the job of an interrupted wait and restores the interrupt flag. */
    private static void cancelInterrupted(Job job, Deadline deadline, Runnable cancelAdmission)
    {
        try
        {
            if (deadline != null)
            {
                deadline.cancel();
            }
            cancelAdmission.run();
            job.cancel();
        }
        finally
        {
            // The wait has cleared the flag, and Job.cancel() would drop one set before it.
            Thread.currentThread().interrupt();
        }
    }

    /** Cancels the job whose wait ran out, and tells whether its work can still be running. */
    private static Result timedOut(Job job, Deadline deadline, Runnable cancelAdmission, AtomicBoolean enteredWork,
        long startMs)
    {
        if (deadline != null)
        {
            deadline.cancel();
        }
        // Ask the platform call to unwind at its next monitor poll. It may never poll —
        // hence the caller already stopped waiting, and the job may outlive this call.
        cancelAdmission.run();
        Runnable restoreInterrupt = BackgroundJobs.keepInterrupt();
        try
        {
            job.cancel();
            if (!enteredWork.get() && leftTheSchedulerWithoutStarting(job, enteredWork))
            {
                // Our own cancel() is what kept it from starting, so the work did not happen and
                // will not. Saying "it may still be running" here would be a lie in the one
                // sentence the caller uses to decide whether its state is damaged.
                return new Result(Outcome.TIMED_OUT_BEFORE_START,
                    System.currentTimeMillis() - startMs, null);
            }
            return new Result(Outcome.TIMED_OUT, System.currentTimeMillis() - startMs, null);
        }
        finally
        {
            restoreInterrupt.run();
        }
    }

    /**
     * Whether the just-cancelled {@code job} left the scheduler WITHOUT ever entering the work.
     *
     * <p>Deliberately NOT decided by {@link Job#cancel()}'s return value, which cannot answer this:
     * a job in {@code ABOUT_TO_RUN} is flagged {@code aboutToRunCanceled} and then never runs, yet
     * {@code cancel()} reports {@code false} for it exactly as it does for a job that is genuinely
     * running (see {@code JobManager.cancel} / {@code startJob} in org.eclipse.core.jobs). Using
     * that boolean would classify a rename that never began as one still in flight — the mistake
     * this method exists to avoid.
     *
     * <p>What DOES answer it is the scheduler itself: after {@code cancel()}, a job that was queued
     * (or refused at the start line) settles to {@code NONE} promptly, so a short {@code join}
     * returns {@code true}; a job that is really running keeps the join busy for the whole grace.
     * The work flag is then re-read to separate that from a job which finished in the race window
     * between the deadline and the cancel.
     *
     * @param job the cancelled job
     * @param enteredWork the flag the job body sets as its first statement
     * @return {@code true} only when the job is off the scheduler AND never entered the work
     */
    private static boolean leftTheSchedulerWithoutStarting(Job job, AtomicBoolean enteredWork)
    {
        try
        {
            if (!job.join(NOT_STARTED_GRACE_MS, new NullProgressMonitor()))
            {
                return false;
            }
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            return false;
        }
        return !enteredWork.get();
    }
}
