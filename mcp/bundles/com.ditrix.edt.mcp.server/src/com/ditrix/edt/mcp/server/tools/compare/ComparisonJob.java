/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.compare;

import static com.ditrix.edt.mcp.server.tools.compare.CompareConfigurationsTool.JOB_TIMEOUT_MS;
import static com.ditrix.edt.mcp.server.tools.compare.CompareConfigurationsTool.MAX_STARTING_TICKS;
import static com.ditrix.edt.mcp.server.tools.compare.CompareConfigurationsTool.MAX_UNREADABLE_TICKS;
import static com.ditrix.edt.mcp.server.tools.compare.CompareConfigurationsTool.NAME;
import static com.ditrix.edt.mcp.server.tools.compare.ComparisonErrors.messageOf;
import static com.ditrix.edt.mcp.server.tools.compare.ComparisonErrors.refusalText;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.compare.CompareConfigurationsTool.Backend;
import com.ditrix.edt.mcp.server.tools.compare.CompareConfigurationsTool.ComparisonException;
import com.ditrix.edt.mcp.server.tools.compare.CompareConfigurationsTool.LaunchRequest;
import com.ditrix.edt.mcp.server.utils.BackgroundJobPolling;
import com.ditrix.edt.mcp.server.utils.BackgroundJobRenderer;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.CancellationCapability;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.CommittedCancellation;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.ProgressReporter;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.compare.ComparisonExportGate;
import com.ditrix.edt.mcp.server.utils.compare.ComparisonFailures;
import com.ditrix.edt.mcp.server.utils.compare.SideLoadWatch;
import com.ditrix.edt.mcp.server.utils.compare.SlotClaim;
import com.ditrix.edt.mcp.server.utils.compare.SlotHandback.Ending;
import com.ditrix.edt.mcp.server.utils.compare.SlotHandback;

/** Owns the handover, cancellation and final report of one background comparison. */
final class ComparisonJob
{
    private static final String AGAIN = " again."; //$NON-NLS-1$
    private static final String COMPARISON = "Comparison '"; //$NON-NLS-1$

    private final Backend backend;
    private final BackgroundJobs jobs;
    private final long pollIntervalMs;

    ComparisonJob(Backend backend, BackgroundJobs jobs, long pollIntervalMs)
    {
        this.backend = backend;
        this.jobs = jobs;
        this.pollIntervalMs = pollIntervalMs;
    }

    /**
     * Submits the comparison as a background job and returns whatever the bounded wait saw.
     *
     * @param request the validated request
     * @param waitSeconds this call's own bound
     * @return the rendered job snapshot, or an error result
     */
    String start(LaunchRequest request, int waitSeconds)
    {
        Launch launch = new Launch();
        CancellationCapability capability = CancellationCapability.of(
            "Cancelling stops the running comparison and releases the temporary workspace it " //$NON-NLS-1$
                + "built. Nothing in the project is changed, but the comparison has to be " //$NON-NLS-1$
                + "started again from the beginning.", //$NON-NLS-1$
            () -> stopComparison(launch));

        JobSnapshot started;
        try
        {
            started = jobs.start(NAME, JOB_TIMEOUT_MS, "Accepted the comparison request.", //$NON-NLS-1$
                capability, progress -> runComparison(request, progress, launch));
        }
        catch (RejectedExecutionException e)
        {
            // ComparisonFailures.describe, not getMessage(): a rejection raised by the worker
            // pool itself carries that pool's toString() - "…ThreadPoolExecutor@1b6d3586[…]" -
            // and one thrown with no message renders the literal "null". describe names the
            // exception type when there is no text, and scrubs the leaked object identity when
            // there is.
            return ToolResult.error("Could not start " + NAME //$NON-NLS-1$
                + " because the background-job registry is full or stopping: " //$NON-NLS-1$
                + ComparisonFailures.describe(e)
                + ". Poll existing jobs with get_job_status and retry, or restart EDT if the " //$NON-NLS-1$
                + "bundle is stopping.").toJson(); //$NON-NLS-1$
        }
        JobSnapshot latest = BackgroundJobPolling.await(jobs, started.getId(), waitSeconds);
        if (latest == null)
        {
            return ToolResult.error("The comparison background job '" + started.getId() //$NON-NLS-1$
                + "' expired before this call could poll it. Start " + NAME + " again to " //$NON-NLS-1$ //$NON-NLS-2$
                + "create a new job.").toJson(); //$NON-NLS-1$
        }
        return renderStart(latest);
    }

    /**
     * @param job the job snapshot the bounded wait produced
     * @return the caller-facing text, saying explicitly when the work is still running; an error for a failed job
     */
    private static String renderStart(JobSnapshot job)
    {
        if (job.getStatus() == BackgroundJobs.Status.RUNNING)
        {
            return "**Pending:** the comparison continues in background job `" + job.getId() //$NON-NLS-1$
                + "`. Poll it with `get_job_status` using `jobId=\"" + job.getId() //$NON-NLS-1$
                + "\"`; do not call " + NAME + " again for this run.\n\n" //$NON-NLS-1$ //$NON-NLS-2$
                + BackgroundJobRenderer.render(job);
        }
        return BackgroundJobRenderer.answer(job);
    }

    /**
     * Runs the whole launch → poll → read pipeline inside one registry job.
     * <p>
     * Package-visible for one reason that no public entry point can serve: the ownership protocol
     * with the cancellation handler is decided by WHERE a hand-over lands relative to the launch's
     * own checks, and the only way to place one between two of them deterministically is to drive
     * this method with a {@link Launch} the test itself holds.
     *
     * @param request the validated request
     * @param progress the job's reporter
     * @param launch the state shared with the cancellation handler
     * @return the rendered comparison report
     * @throws Exception when the comparison could not be started, failed, or was interrupted
     */
    Object runComparison(LaunchRequest request, ProgressReporter progress,
        Launch launch) throws Exception // NOSONAR passes on ComparisonException and InterruptedException unchanged
    {
        try (SideLoadWatch sides = new SideLoadWatch())
        {
            String id = start(request, progress, launch, sides);
            Conclusion conclusion =
                ComparisonPolling.pollUntilConcluded(backend, pollIntervalMs, progress, launch, id);
            return conclude(request, progress, launch, id, checkedSides(conclusion, sides.failure()));
        }
    }

    /** A comparison with a side EDT could not load ends like any other, but the differences it found are false. */
    private static Conclusion checkedSides(Conclusion conclusion, Throwable failure)
    {
        return failure == null || conclusion.kind() != Conclusion.Kind.FINISHED ? conclusion
            : Conclusion.of(Conclusion.Kind.FAILED, "EDT could not load one of the compared sides (" //$NON-NLS-1$
                + ComparisonFailures.describe(failure) + "), so the differences it found are not real"); //$NON-NLS-1$
    }

    private String start(LaunchRequest request, ProgressReporter progress, Launch launch, SideLoadWatch sides)
        throws ComparisonException, InterruptedException
    {
        // Entered above the claim, which expires, and above the commit, so a job that waits here can be cancelled.
        try (ComparisonExportGate.Permit permit = ComparisonExportGate.shared().enterLaunch(() -> progress.add(
            "Waiting for a running XML export to end: EDT cannot load a comparison meanwhile."))) //$NON-NLS-1$
        {
            return startInTurn(request, progress, launch, sides);
        }
    }

    private String startInTurn(LaunchRequest request, ProgressReporter progress, Launch launch, SideLoadWatch sides)
        throws ComparisonException
    {
        progress.add("Resolving the project and the two revisions."); //$NON-NLS-1$
        // Asked again on the job thread: the check in execute() is a fast refusal, and it cannot
        // see a comparison started between that check and this launch - a comparison opened from
        // EDT's own interface among them, which no claim of ours can rule out either.
        String live = backend.activeComparisonId();
        if (live != null)
        {
            throw new ComparisonException(refusalText(live));
        }

        // ...and then the slot is TAKEN, not merely found free. Every check above is a reading,
        // and the whole preparation - two git revisions, the project lookup, the batch - used to
        // run between the reading and the registration that acted on it. Two jobs arriving
        // together both read "free", both spent that minute, and both registered; EDT refused the
        // second batch, but its registration stood and named the slot as taken by a comparison
        // that had never started. The claim is granted under the registry's monitor, so exactly
        // one of them gets it.
        SlotClaim claim = backend.claimSlot(request);
        if (!claim.granted())
        {
            throw new ComparisonException(messageOf(claim.refusal()));
        }
        boolean handedOver = false;
        try
        {
            // Prepared BELOW the claim and ABOVE the commit, and that second half is the whole of
            // it. Resolving two git revisions, looking the project up and reading an optional
            // rules file are READS: nothing has been handed to anything, so abandoning them costs
            // the caller a retry and nothing else. The registry, meanwhile, stops enforcing this
            // job's deadline the moment tryCommit() succeeds - a committed job is deliberately
            // left to finish - so preparing after the commit put minutes of filesystem work into
            // the one window nothing bounds at all, under a tool that advertises a two-hour
            // budget. Here the budget covers the preparation, and the commit covers only what
            // cannot be taken back.
            Backend.Prepared prepared = backend.prepare(request, claim);
            sides.start();
            String id = handOver(prepared, progress, launch);
            handedOver = true;
            return id;
        }
        finally
        {
            if (!handedOver)
            {
                // The loser of every race that can still happen after the claim - a cancelled
                // job, a revision that would not resolve, a project EDT does not know - gives up
                // its OWN claim, and nothing else. A claim names no handle, so this cannot drop
                // the record of a comparison that may be running; that record is kept precisely
                // when this server does not know, and withdrawing a claim is the case where it
                // does.
                backend.withdrawClaim(claim);
            }
        }
    }

    /**
     * Hands an already prepared batch to EDT, and publishes the launch to the cancellation
     * handler.
     * <p>
     * It takes a {@link Backend.Prepared} rather than the request, and that is the point: the
     * commit below is what stops the job's deadline, so everything ABOVE it must be work the
     * deadline may still interrupt. Preparation cannot be done here, because there is nothing
     * here to do it with.
     *
     * @param prepared the batch this launch will hand over
     * @param progress the job's reporter
     * @param launch the state shared with the cancellation handler
     * @return this plugin's id for the started comparison
     * @throws ComparisonException when the comparison could not be started
     */
    private String handOver(Backend.Prepared prepared, ProgressReporter progress, Launch launch)
        throws ComparisonException
    {
        // Handing a batch to EDT cannot be taken back: the platform owns the comparison from
        // that moment, and a job published as a retryable timeout would invite a second launch
        // that the engine's one-at-a-time assertion refuses. Commit FIRST, in one step with the
        // deadline, and only start if this job is still the one allowed to.
        //
        // And commit here and NOWHERE EARLIER. The commit buys exactly one thing - the deadline
        // may no longer publish a retryable failure over work the platform already owns - and it
        // costs the whole rest of the job its bound. Every step that can still be abandoned
        // therefore stays above this line, in the caller.
        if (!progress.tryCommit())
        {
            throw new ComparisonException("The comparison job ended before it reached EDT, so " //$NON-NLS-1$
                + "nothing was started. Call " + NAME + AGAIN); //$NON-NLS-1$
        }

        if (launch.claimPendingStop())
        {
            // Cancelled in the window between the commit and the launch. Nothing has reached
            // EDT yet, so nothing does: starting a comparison the caller has already asked to
            // stop would take the single slot for work nobody wants.
            launch.armed.countDown();
            throw new ComparisonException("The comparison was cancelled before it was handed " //$NON-NLS-1$
                + "to EDT, so nothing was started. Call " + NAME + " again when you want " //$NON-NLS-1$ //$NON-NLS-2$
                + "one."); //$NON-NLS-1$
        }

        String id = null;
        try
        {
            id = prepared.start();
        }
        finally
        {
            if (id == null)
            {
                // Released on EVERY failure, a platform RuntimeException included: a handler
                // waiting forever on a launch that never happened would block the cancellation
                // of a job that is already failing.
                launch.armed.countDown();
            }
        }
        launch.comparisonId.set(id);
        launch.armed.countDown();
        progress.add("Comparison " + id + " started."); //$NON-NLS-1$ //$NON-NLS-2$
        return id;
    }

    /**
     * The ONE exit from a comparison: it claims an outstanding cancellation, gives EDT's single
     * slot back when the ending calls for it, and words the answer.
     *
     * <h2>Why one exit</h2>
     * Eight things can end a comparison, and each of them used to answer three questions on its
     * own - is a stop still owed, does the slot go back, and what may be claimed about it. Three
     * review rounds found the same mistake in a different one of them each time, because there
     * were eight places to make it. Here there is one, and a ninth ending added to
     * {@link Conclusion.Kind} inherits all three answers instead of restating them.
     *
     * <h2>The claim comes first, for every ending</h2>
     * {@link Launch#claimHandedOverStop()} is asked here and nowhere else, before the ending is
     * even looked at. The terminal branch used to skip it entirely - it read the report and
     * returned - so a cancellation handed over while the comparison was finishing was owed by
     * nobody, and the caller had been told a stop was coming that never came. Re-checking on every
     * tick cannot fix that: after the last tick there is no next tick.
     * <p>
     * An outstanding cancellation is HONOURED rather than noted, the finished ending included. The
     * handler has already told the caller "the request stands and the launch takes it at its next
     * check", so returning the report and keeping the comparison open would leave that promise
     * unkept while the slot stayed taken under an id the caller believes is closing.
     *
     * <h2>The slot goes back by default</h2>
     * Exactly one ending keeps the comparison open by DECISION - a FINISHED one nobody asked to
     * cancel - because its tree is what {@code get_comparison_node} reads and its nodeIds are in
     * the report being returned. Every other ending hands the slot back, and the wording of what
     * that achieved comes from {@link SlotHandback#sentence()} rather than from this method, so no
     * ending can be described here as a stop that did not happen.
     * <p>
     * A comparison EDT has not BEGUN is the case where asking and achieving come apart: the
     * hand-back is asked for like every other ending, and its owner withholds it, because ending a
     * batch that is still waiting to run costs EDT its comparison support until it restarts. That
     * is why NEVER_STARTED is answered rather than thrown - see the branch's own note.
     *
     * @param request the validated request
     * @param progress the job's reporter
     * @param launch the state shared with the cancellation handler
     * @param id this plugin's id for the started comparison
     * @param conclusion how the wait ended
     * @return the rendered report, or the sentence describing what else happened
     * @throws ComparisonException when the comparison did not produce a readable tree
     */
    private Object conclude(LaunchRequest request, ProgressReporter progress, Launch launch,
        String id, Conclusion conclusion) throws ComparisonException
    {
        // Claimed ONCE, here, before anything is decided. Atomic, and only of a duty that was
        // HANDED to the launch: a duty the handler still holds is left with the handler, which
        // can then report a verified stop of its own.
        boolean owesStop = launch.concludeAndClaimHandedOverStop()
            || conclusion.kind() == Conclusion.Kind.HANDED_OVER_STOP;
        if (conclusion.kind() == Conclusion.Kind.FINISHED && !owesStop)
        {
            progress.add("Comparison finished; reading the tree."); //$NON-NLS-1$
            return backend.report(id, request);
        }
        Ending ending = owesStop || conclusion.kind().endsItEarly() ? Ending.CANCELLED : Ending.CLOSED;
        // The job is the last party to this ending, so a stop EDT did not take must outlive it. The exception is a
        // comparison that has not begun and that nobody cancelled: its answer hands the id to the caller.
        SlotHandback handback = owesStop || conclusion.kind() != Conclusion.Kind.NEVER_STARTED
            ? backend.handBackWhenPossible(id, ending, true) : backend.handBack(id, ending);
        if (owesStop)
        {
            String because = conclusion.kind() == Conclusion.Kind.FINISHED
                ? "it had just finished when the cancellation was honoured, so its report was " //$NON-NLS-1$
                    + "not returned." //$NON-NLS-1$
                : conclusion.detail();
            // Also a progress line: a cancelled job keeps no failure text, and this is what became of the slot.
            progress.add(handback.sentence());
            throw new ComparisonException(COMPARISON + id
                + (handback.recordKept() ? "' is NOT stopped yet: " : "' was cancelled: ") + because //$NON-NLS-1$ //$NON-NLS-2$
                + ' ' + handback.sentence() + " Start " + NAME + " again when you want one."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return describeEnding(id, launch, conclusion, handback);
    }

    private String describeEnding(String id, Launch launch, Conclusion conclusion, SlotHandback handback)
        throws ComparisonException
    {
        switch (conclusion.kind())
        {
            case VANISHED:
                // The session is no longer registered. WHY decides what may be said: a
                // cancellation this launch took part in is first-hand evidence and is reported as
                // one; without it, all that is established is that the comparison can no longer
                // be read, and calling that an EDT cancellation would put words in the platform's
                // mouth.
                if (launch.stopWasRequested())
                {
                    return "**Cancelled:** comparison `" + id + "` was stopped before it " //$NON-NLS-1$ //$NON-NLS-2$
                        + "finished. " + conclusion.detail() + ' ' + handback.sentence(); //$NON-NLS-1$
                }
                throw new ComparisonException(COMPARISON + id + "' can no longer be read: " //$NON-NLS-1$
                    + conclusion.detail() + " Nobody asked this job to stop, so the comparison " //$NON-NLS-1$
                    + "was ended outside it - in the workbench, through releaseComparisonId, or " //$NON-NLS-1$
                    + "by the idle sweep. " + handback.sentence() + " Start " + NAME //$NON-NLS-1$ //$NON-NLS-2$
                    + AGAIN);
            case CANCELLED:
                return "**Cancelled:** comparison `" + id + "` was stopped before it finished. " //$NON-NLS-1$ //$NON-NLS-2$
                    + conclusion.detail() + ' ' + handback.sentence();
            case FAILED:
                throw new ComparisonException(COMPARISON + id + "' failed: " //$NON-NLS-1$
                    + conclusion.detail() + ". " + handback.sentence() //$NON-NLS-1$
                    + " Check the revisions with list_git_branches and the project state with " //$NON-NLS-1$
                    + "get_project_errors, then start " + NAME + AGAIN); //$NON-NLS-1$
            case NEVER_STARTED:
                // NOT a failure, and this is the one ending where saying "it did not happen"
                // would be the same defect the rest of this class is about, only mirrored. What
                // was observed is that EDT has not BEGUN the comparison - and a comparison it has
                // not begun cannot be ended either, because cancelling a batch that is still
                // waiting to run removes the job before the platform's own "the slot is free"
                // step ever executes, and EDT then reports a comparison as active until it is
                // restarted (see SlotHandback.Verdict.NOT_STARTED_YET). So the hand-back is
                // WITHHELD by its owner, this comparison stays registered, and it may still start
                // and take EDT's single slot. Calling that a failure told the caller nothing
                // came of an id that is about to hold the platform's only comparison - and the
                // caller's NEXT launch was then refused by a comparison it had been told it never
                // made. The id is handed back instead, and the slot half of the sentence is the
                // hand-back's own, which already names releaseComparisonId as the way out.
                //
                // Withholding is what happens USUALLY, not always: the hand-back is asked for with
                // Ending.CANCELLED, and EDT can begin the comparison inside the one poll interval
                // between the last STARTING answer and that request - in which case it really is
                // cancelled and the verdict is FREED. Which of the two happened is read off the
                // verdict by startingBudgetClaim; nothing is asserted here.
                return "**Not started:** EDT accepted comparison `" + id + "` and has not begun " //$NON-NLS-1$ //$NON-NLS-2$
                    + "it in " + TimeUnit.MILLISECONDS.toSeconds( //$NON-NLS-1$
                        MAX_STARTING_TICKS * pollIntervalMs)
                    + " seconds (" + conclusion.detail() + "), so this job stopped waiting for " //$NON-NLS-1$ //$NON-NLS-2$
                    + "it. " + startingBudgetClaim(handback) + ' ' + handback.sentence() //$NON-NLS-1$
                    + " Check EDT for a stuck background task that is holding up the scheduler."; //$NON-NLS-1$
            default:
                throw waitFailure(id, conclusion, handback);
        }
    }

    private static ComparisonException waitFailure(String id, Conclusion conclusion, SlotHandback handback)
    {
        if (conclusion.kind() == Conclusion.Kind.UNREADABLE)
        {
            return new ComparisonException(COMPARISON + id + "' could not be read: EDT " //$NON-NLS-1$
                + "gave no status for " + MAX_UNREADABLE_TICKS + " polls in a row (" //$NON-NLS-1$ //$NON-NLS-2$
                + conclusion.detail() + "). " + handback.sentence() //$NON-NLS-1$
                + " Check the EDT error log for the failure that was logged, then start " //$NON-NLS-1$
                + NAME + AGAIN);
        }
        return new ComparisonException(COMPARISON + id + "' did not finish within " //$NON-NLS-1$
            + TimeUnit.MILLISECONDS.toMinutes(JOB_TIMEOUT_MS) + " minutes. " //$NON-NLS-1$
            + handback.sentence()
            + " Narrow the comparison with scope, or check EDT for a stuck background " //$NON-NLS-1$
            + "task, and start " + NAME + AGAIN); //$NON-NLS-1$
    }

    /**
     * What may be claimed about a comparison whose STARTING budget ran out - decided by what the
     * hand-back ANSWERED, never by what it was asked for.
     *
     * <h2>The defect this exists to prevent is this branch's own defect, mirrored</h2>
     * The hand-back above is requested with {@link Ending#CANCELLED}, like every other early
     * ending. Between the last STARTING poll and that request - a window one poll interval wide -
     * EDT can begin the comparison, and when it does the hand-back really does cancel it and
     * answers {@link SlotHandback.Verdict#FREED}. An unconditional "the comparison was NOT
     * cancelled" then stood immediately before {@link SlotHandback#sentence()} saying the
     * comparison had been ended and the slot released: one answer, two halves, contradicting each
     * other, and nothing to tell the caller which half looked.
     *
     * <h2>So the claim is made only where it was observed</h2>
     * {@link SlotHandback#platformHasNotBegun()} is true for exactly one verdict - the one that
     * means nothing was asked of the platform BECAUSE EDT had not begun the comparison - and that
     * is the only state in which "not cancelled" is a reading rather than an assumption. Every
     * other verdict gets wording that claims nothing about the cancellation and leaves the answer
     * to {@link SlotHandback#sentence()}, which is the only thing here that actually looked.
     *
     * @param handback what the hand-back's owner answered
     * @return the sentence that stands between the budget and the slot half
     */
    private static String startingBudgetClaim(SlotHandback handback)
    {
        if (handback.platformHasNotBegun())
        {
            return "The comparison was NOT cancelled and this is NOT its result."; //$NON-NLS-1$
        }
        return "This is NOT its result - this job never saw EDT begin it. A stop WAS asked for " //$NON-NLS-1$
            + "when the wait ended, so EDT may have begun the comparison in that window and the " //$NON-NLS-1$
            + "stop may have ended it; what came of it is the next sentence."; //$NON-NLS-1$
    }

    /**
     * Stops the live comparison on behalf of {@code cancel_job}.
     * <p>
     * The wait for the launch to publish its id carries NO bound of its own, and that is the
     * point: the latch is counted down on every path out of the launch, success and failure
     * alike, so this cannot hang, and {@code BackgroundJobs} already bounds this handler and
     * says so honestly when its own bound expires. A private bound here would expire on an
     * ordinary slow hand-over - the session registration and EDT's own scheduling of the batch -
     * and then report a stop that never happened, while the comparison went on to take EDT's
     * single slot with nothing left able to reach it.
     * <p>
     * What this waits for is the HAND-OVER and no longer the preparation, because it is only
     * reachable once the job has committed: {@code BackgroundJobs} invokes an owner's
     * cancellation capability for committed work alone, and cancels an uncommitted job itself,
     * without this handler. A cancellation arriving while the two git revisions are still being
     * resolved therefore ends the job outright - nothing has reached EDT, so there is nothing to
     * stop - and the claim is withdrawn by the launch as it unwinds.
     * <p>
     * A stop EDT cannot take because it is still starting the comparison is passed to the launch, whose poll
     * loop delivers it once the start is over; this handler does not wait for that.
     *
     * @param launch the state shared with the launching job
     * @return what was actually stopped
     */
    private CommittedCancellation stopComparison(Launch launch)
    {
        // Recorded BEFORE the wait, and in ONE step that both records the request and says who
        // owes it: a launch still in flight reads this the moment it has an id, so a cancellation
        // cannot be outrun by the very launch it is cancelling, and there is no instant at which
        // the request exists while nobody owes it.
        launch.requestStop();
        try
        {
            launch.armed.await();
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            if (launch.handOverStop())
            {
                if (!launch.launchOwesStop())
                {
                    return stopAfterTheJob(launch, launch.comparisonId.get());
                }
                // Out of time, and the launch is the only thing left that can reach the
                // comparison it is starting. The promise is deliberately weak: the launch takes
                // the duty at its next poll, and this handler cannot witness that.
                return CommittedCancellation.stopInitiated("The comparison was still being " //$NON-NLS-1$
                    + "handed to EDT when this cancellation ran out of time. The request " //$NON-NLS-1$
                    + "stands and the launch takes it at its next check. Confirm with " //$NON-NLS-1$
                    + "get_job_status.", null); //$NON-NLS-1$
            }
            return CommittedCancellation.stopInitiated("The comparison was still being handed " //$NON-NLS-1$
                + "to EDT when this cancellation ran out of time, and the stop had already " //$NON-NLS-1$
                + "been taken by the launch itself. Confirm with get_job_status.", null); //$NON-NLS-1$
        }
        String id = launch.comparisonId.get();
        if (id == null)
        {
            if (!launch.claimPendingStop())
            {
                return CommittedCancellation.stopped("The comparison had not been handed to " //$NON-NLS-1$
                    + "EDT yet and the launch saw this cancellation in time, so nothing was " //$NON-NLS-1$
                    + "started at all.", null); //$NON-NLS-1$
            }
            return notStopped(launch,
                "The comparison could not be started at all, so there was nothing to stop; " //$NON-NLS-1$
                    + "the job ends by itself with its own error."); //$NON-NLS-1$
        }
        if (!launch.claimPendingStop())
        {
            return CommittedCancellation.stopInitiated(COMPARISON + id + "' was started " //$NON-NLS-1$
                + "just as this cancellation arrived, and the stop was already taken. Confirm " //$NON-NLS-1$
                + "with get_job_status.", null); //$NON-NLS-1$
        }
        SlotHandback handback = backend.handBack(id, Ending.CANCELLED);
        if (handback.withheldWhileStarting())
        {
            if (!launch.passStopToLaunch())
            {
                return stopAfterTheJob(launch, id);
            }
            return CommittedCancellation.stopInitiated("The stop of comparison '" + id //$NON-NLS-1$
                + "' is recorded and not delivered yet: EDT is still starting the comparison, and one " //$NON-NLS-1$
                + "stopped during its start damages EDT until a restart. Nothing else is needed: the stop is " //$NON-NLS-1$
                + "delivered as soon as EDT can take it, which on a " //$NON-NLS-1$
                + "large configuration can take minutes. Poll get_job_status until the job is cancelled " //$NON-NLS-1$
                + "before starting another comparison.", null); //$NON-NLS-1$
        }
        return cancellationOf(launch, handback);
    }

    /** Delivers a stop whose job has already concluded without it; one EDT fails to perform is the caller's again. */
    private CommittedCancellation stopAfterTheJob(Launch launch, String id)
    {
        SlotHandback handback = backend.handBackWhenPossible(id, Ending.CANCELLED, false);
        return handback.stopCanFollow() ? CommittedCancellation.stopInitiated(handback.sentence(), null)
            : cancellationOf(launch, handback);
    }

    private static CommittedCancellation cancellationOf(Launch launch, SlotHandback handback)
    {
        if (handback.slotIsFree())
        {
            return CommittedCancellation.stopped(handback.sentence(), null);
        }
        // NOT stopped, and said as such: a STOPPED verdict is what the job registry turns into
        // TERMINATED, and a caller reading TERMINATED stops looking. The hand-back's own sentence
        // is used verbatim - this site used to word the outcome itself, and worded a stop that
        // had not happened.
        return notStopped(launch, handback.sentence());
    }

    /**
     * The only way to answer that nothing was stopped: it leaves the stop to the caller, so it also gives up the duty
     * and the next cancellation finds one to take.
     */
    private static CommittedCancellation notStopped(Launch launch, String sentence)
    {
        launch.returnStop();
        return CommittedCancellation.notStopped(sentence);
    }

    /**
     * How the wait for one comparison ended, before anything has been said about it and before
     * EDT's single slot has been touched.
     *
     * <h2>Why the endings are a type</h2>
     * They used to be eight {@code return} and {@code throw} statements scattered through the poll
     * loop, and each of them re-answered "does the slot go back", "is a cancellation still owed"
     * and "what may I claim". Three review rounds found the same defect in a different one of them
     * each time. Naming the endings turns those three questions into properties of the ending -
     * answered once, in {@link ComparisonJob#conclude} - so the loop can only REPORT
     * an ending and a new one cannot come with its own answers.
     */
    static final class Conclusion
    {
        /** The eight ways the wait can end. */
        enum Kind
        {
            /** The comparison finished; its tree can be read. */
            FINISHED(false),
            /** The comparison failed; the detail carries the platform's reason. */
            FAILED(false),
            /** EDT reported the comparison as cancelled. */
            CANCELLED(false),
            /** The session is no longer registered here. */
            VANISHED(false),
            /**
             * EDT accepted the batch and has not listed the handle once within the starting
             * budget, so this job stops waiting for it.
             * <p>
             * It asks for the hand-back like every other early ending - the flag below picks only
             * which of EDT's two verbs a hand-back that DOES reach the platform is recorded under,
             * and a comparison that began in the window between the last poll and the hand-back is
             * one this job ended early. When EDT has not begun it, the hand-back's owner withholds
             * it and the comparison stays registered; the caller is told so, with its id.
             */
            NEVER_STARTED(true),
            /** EDT gave no status for the whole unreadable budget; this job ends it. */
            UNREADABLE(true),
            /** The job's own time budget ran out; this job ends it. */
            OUT_OF_TIME(true),
            /** A cancellation was handed to the launch; this job ends it. */
            HANDED_OVER_STOP(true);

            private final boolean endsItEarly;

            Kind(boolean endsItEarly)
            {
                this.endsItEarly = endsItEarly;
            }

            /**
             * Whether THIS JOB is ending a comparison that had not ended by itself.
             * <p>
             * It selects which of EDT's two hand-back verbs the platform records, and nothing
             * else - see {@link SlotHandback.Ending}, which carries the bytecode reading showing
             * the two are one operation. It is a property of the ending rather than an argument
             * at the call site, because "did I end this or did it end?" is exactly the kind of
             * question eight sites answered eight ways.
             *
             * @return {@code true} when the comparison was still going and this job ended it
             */
            boolean endsItEarly()
            {
                return endsItEarly;
            }
        }

        private final Kind kind;
        private final String detail;

        private Conclusion(Kind kind, String detail)
        {
            this.kind = kind;
            this.detail = detail;
        }

        /**
         * @param kind how the wait ended
         * @param detail what was observed, in the words the caller will read
         * @return the ending
         */
        static Conclusion of(Kind kind, String detail)
        {
            return new Conclusion(kind, detail);
        }

        /**
         * @return how the wait ended
         */
        Kind kind()
        {
            return kind;
        }

        /**
         * @return what was observed - never a status EDT did not give
         */
        String detail()
        {
            return detail;
        }

        @Override
        public String toString()
        {
            return kind + "(" + detail + ')'; //$NON-NLS-1$
        }
    }

    /**
     * The state one launch shares with the {@code cancel_job} handler, which can arrive at
     * any moment during it.
     * <p>
     * Three fields, and the third is the whole protocol: the id (nothing can be stopped before
     * there is one), the latch (the handler waits for the id instead of guessing how long a
     * launch takes), and ONE duty reference that says at every instant whether a cancellation is
     * outstanding and who owes it.
     *
     * <h2>Why one reference and not three flags</h2>
     * The duty used to be spread over "a cancellation was requested", "a handler is waiting for
     * the id" and "somebody has claimed the stop", each readable and writable on its own. Two
     * threads then decided one question by reading two of them in sequence, and the sequence had a
     * gap: the launch read "a handler is waiting" and skipped its own stop, and MICROSECONDS later
     * that handler ran out of time, wrote the flag back to false and returned "the launch is
     * stopping it". The duty was then owed by nobody, the report promised a stop nobody performed,
     * and the comparison kept EDT's single slot. A state with no representable "owed by nobody",
     * moved only by {@code compareAndSet}, cannot reach that.
     *
     * <h2>The hand-over needs somebody still looking, and looking is not taking</h2>
     * One atomic state is necessary and not sufficient: a hand-over that lands after the launch's
     * only look is still lost. So the launch does not look once - {@link #hasHandedOverStop()} is
     * asked at the top of EVERY poll, for as long as the comparison runs.
     * <p>
     * Looking is deliberately separate from taking. {@link #claimHandedOverStop()} is called from
     * exactly one place, {@link ComparisonJob#conclude}, and it is called for EVERY
     * ending rather than only for the one the loop noticed. The terminal ending is why: it used to
     * read the report and return without claiming anything, so a hand-over that landed while the
     * comparison was FINISHING - after the loop's last look, before the answer was built - was
     * owed by nobody, and the caller had been promised a stop that never came. A loop that claimed
     * as it looked could not fix that, because after the last tick there is no next tick.
     * <p>
     * A duty handed over after {@code conclude} has made its one claim goes back to the handler: whoever hands one
     * over asks {@link #launchOwesStop()} afterwards.
     */
    static final class Launch
    {
        /** Who owes the comparison a stop. */
        enum StopDuty
        {
            /** No cancellation has arrived. */
            NONE,
            /** A cancellation arrived and its handler is waiting for the id; the HANDLER stops it. */
            HANDLER,
            /** The handler ran out of time, or EDT cannot take the stop yet; the LAUNCH stops it. */
            LAUNCH,
            /** One party has taken the duty. Nobody else may, so the stop happens exactly once. */
            TAKEN
        }

        private final AtomicReference<String> comparisonId = new AtomicReference<>();
        private final CountDownLatch armed = new CountDownLatch(1);
        private final AtomicReference<StopDuty> duty = new AtomicReference<>(StopDuty.NONE);
        /** Set before the launch makes its one claim: a duty passed on later has nobody left to take it. */
        private volatile boolean concluded;
        /** Whether a cancellation arrived at all, whatever became of its duty. */
        private volatile boolean stopRequested;

        /** Records that a cancellation arrived and that its handler intends to perform the stop. */
        void requestStop()
        {
            stopRequested = true;
            duty.compareAndSet(StopDuty.NONE, StopDuty.HANDLER);
        }

        /**
         * Passes the duty from an out-of-time handler to the launch, in ONE step: there is no
         * instant at which the request exists and belongs to nobody.
         *
         * @return {@code true} when the duty is now the launch's; {@code false} when somebody had
         *     already taken it, in which case this handler must promise nothing of its own
         */
        boolean handOverStop()
        {
            return duty.compareAndSet(StopDuty.HANDLER, StopDuty.LAUNCH);
        }

        /**
         * @return {@code true} for the ONE caller that now owes the stop of an outstanding
         *     cancellation, whoever it was owed by a moment ago
         */
        boolean claimPendingStop()
        {
            return duty.compareAndSet(StopDuty.HANDLER, StopDuty.TAKEN)
                || duty.compareAndSet(StopDuty.LAUNCH, StopDuty.TAKEN);
        }

        /**
         * @return {@code true} only when the duty was HANDED to the launch and is taken here. A
         *     duty the handler still holds is left alone: it will do the stopping and can then
         *     report a verified stop, which racing it would downgrade for no gain
         */
        boolean claimHandedOverStop()
        {
            return duty.compareAndSet(StopDuty.LAUNCH, StopDuty.TAKEN);
        }

        /**
         * Passes a stop the handler has taken, and EDT could not take yet, to the launch.
         *
         * @return {@code true} when the launch owes the stop now; {@code false} when the launch had already
         *     concluded without it, so the stop is the handler's again
         */
        boolean passStopToLaunch()
        {
            duty.set(StopDuty.LAUNCH);
            return launchOwesStop();
        }

        /** Whether a duty just handed to the launch is its own; {@code false} gives it back to the handler. */
        boolean launchOwesStop()
        {
            return !(concluded && claimHandedOverStop());
        }

        /** Gives up a stop the handler has taken and EDT did not perform, so that it can be asked for again. */
        void returnStop()
        {
            duty.set(StopDuty.NONE);
        }

        /** Announces the launch's single exit and then claims; see {@link #claimHandedOverStop()}. */
        boolean concludeAndClaimHandedOverStop()
        {
            concluded = true;
            return claimHandedOverStop();
        }

        /**
         * Whether a duty has been handed to the launch, WITHOUT taking it.
         * <p>
         * The poll loop looks with this and the single exit claims with
         * {@link #claimHandedOverStop()}. Splitting looking from taking is what lets the claim
         * happen exactly once, at the one place every ending passes through: a loop that claimed
         * as it looked would leave the endings it does not run through - the terminal one above
         * all - with no claim at all, which is the defect this split removes.
         *
         * @return {@code true} while the launch owes an outstanding cancellation
         */
        boolean hasHandedOverStop()
        {
            return duty.get() == StopDuty.LAUNCH;
        }

        /**
         * @return {@code true} when a cancellation was requested through this launch at all -
         *     the launch's own first-hand evidence, and the only thing that entitles it to
         *     report a vanished session as a cancellation rather than as a disappearance
         */
        boolean stopWasRequested()
        {
            return stopRequested;
        }
    }

}
