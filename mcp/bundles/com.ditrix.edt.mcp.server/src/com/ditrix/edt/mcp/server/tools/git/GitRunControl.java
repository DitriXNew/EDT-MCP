// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.git;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import com.ditrix.edt.mcp.server.utils.BackgroundJobs.CommittedCancellation;

/**
 * The state the cancellation of a git process in a background job and its worker decide over, so exactly one of
 * them wins: either the worker CONCLUDES first and a later cancel leaves the run alone, or the cancel STOPS it
 * first - git and every child it saw are killed - and the worker reports what the stop left.
 */
class GitRunControl
{
    /** How long a cancel waits for the worker's report before answering - below the registry's 30 s handler guard. */
    static final long CANCEL_WAIT_MILLIS = 25_000;

    /** How long the worker waits, after the kill, for git and every child it saw to exit. */
    static final long EXIT_WAIT_MILLIS = 15_000;

    private enum State
    {
        RUNNING, STOPPING, CONCLUDED
    }

    /** What a cancel says when the worker's report does not decide it. */
    record Wording(String alreadyEnded, String reportNotReady, String interrupted)
    {
    }

    /** How long a cancel waits for the report; a test shortens it. */
    volatile long cancelWaitMillis = CANCEL_WAIT_MILLIS;

    private final AtomicReference<State> state = new AtomicReference<>(State.RUNNING);
    private final CompletableFuture<String> report = new CompletableFuture<>();
    private final GitProcessTree.ProcessWatch watch;

    /** @param watch the process watch (a test passes one whose processes do not exit) */
    GitRunControl(GitProcessTree.ProcessWatch watch)
    {
        this.watch = watch;
    }

    /** @return {@code true} when the worker concluded before any cancel (the cancel then leaves it alone) */
    boolean conclude()
    {
        return state.compareAndSet(State.RUNNING, State.CONCLUDED) || state.get() == State.CONCLUDED;
    }

    /** @return {@code true} once a cancel has won */
    boolean stopRequested()
    {
        return state.get() == State.STOPPING;
    }

    GitProcessTree.ProcessWatch watch()
    {
        return watch;
    }

    /** Publishes the run's final answer to a cancel waiting for it. */
    void finished(String json)
    {
        report.complete(json);
    }

    /**
     * Stops a running git: wins the state for the cancel and kills git and every child it saw.
     *
     * @return {@code false} when the worker had already concluded
     */
    boolean requestStop()
    {
        if (!state.compareAndSet(State.RUNNING, State.STOPPING))
        {
            return false;
        }
        watch.killAll();
        return true;
    }

    /**
     * cancel_job's handler: stops the run and waits for the worker's report, which {@code outcome} turns into the
     * job's cancellation result.
     */
    CommittedCancellation cancel(Wording wording, Function<String, CommittedCancellation> outcome)
    {
        if (!requestStop())
        {
            return CommittedCancellation.notStopped(wording.alreadyEnded());
        }
        try
        {
            return outcome.apply(report.get(cancelWaitMillis, TimeUnit.MILLISECONDS));
        }
        catch (TimeoutException | ExecutionException e)
        {
            return CommittedCancellation.stopInitiated(wording.reportNotReady(), null);
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            return CommittedCancellation.stopInitiated(wording.interrupted(), null);
        }
    }
}
