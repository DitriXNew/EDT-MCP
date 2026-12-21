/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.compare;

import static com.ditrix.edt.mcp.server.tools.compare.CompareConfigurationsTool.MAX_STARTING_TICKS;
import static com.ditrix.edt.mcp.server.tools.compare.CompareConfigurationsTool.MAX_UNREADABLE_TICKS;
import static com.ditrix.edt.mcp.server.tools.compare.CompareConfigurationsTool.PROGRESS_EVERY_TICKS;

import com.ditrix.edt.mcp.server.tools.compare.CompareConfigurationsTool.Backend;
import com.ditrix.edt.mcp.server.tools.compare.CompareConfigurationsTool.Progress;
import com.ditrix.edt.mcp.server.tools.compare.ComparisonJob.Conclusion;
import com.ditrix.edt.mcp.server.tools.compare.ComparisonJob.Launch;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.ProgressReporter;

/** Polls the active session until it finishes or a wait budget expires. */
final class ComparisonPolling
{
    private ComparisonPolling()
    {
    }

    /**
     * Watches one comparison until there is nothing left to wait for, and says WHAT it saw.
     *
     * <h2>Why it says and does not act</h2>
     * This loop used to be the place where a comparison was ended: three of its branches called
     * the stop themselves, two of those threw away what it answered, and the terminal one forgot
     * that a cancellation could still be owed. Those were three instances of one defect, and the
     * defect was that each exit decided for itself.
     * <p>
     * So the loop performs NO hand-back and publishes NO verdict. It answers a {@link Conclusion},
     * and {@link ComparisonJob#conclude} does both, for every exit, in one place. A branch added here cannot
     * forget to give EDT's slot back, because giving it back is not something this method is able
     * to do.
     *
     * @param progress the job's reporter
     * @param launch the state shared with the cancellation handler
     * @param id this plugin's id for the started comparison
     * @return how the wait ended; never {@code null}
     * @throws InterruptedException when the job thread is interrupted while waiting for EDT
     */
    static Conclusion pollUntilConcluded(Backend backend, long pollIntervalMs,
        ProgressReporter progress, Launch launch, String id)
        throws InterruptedException
    {
        int ticks = 0;
        int unreadableTicks = 0;
        int startingTicks = 0;
        while (true) // NOSONAR the exits are the terminal states below and the job's own budget
        {
            // While EDT is still starting the comparison a stop would only be withheld, so the duty stays
            // outstanding and the tick goes on to the ordinary poll and its budgets.
            if (launch.hasHandedOverStop() && !backend.isStarting(id))
            {
                // A cancellation arrived during the start-up and its handler passed the duty here:
                // either it ran out of time waiting for the id, or EDT could not take the stop yet.
                // Looked at on EVERY tick and not once after the launch: a hand-over that lands just
                // after a single check is owed by nobody, and the report then promises a stop that never happens. It
                // is only READ here - the atomic claim belongs to the single exit, which makes it
                // for every ending rather than for this one.
                return Conclusion.of(Conclusion.Kind.HANDED_OVER_STOP, "the cancellation " //$NON-NLS-1$
                    + "arrived while EDT was still starting it, so this job delivered the stop once " //$NON-NLS-1$
                    + "EDT could take it."); //$NON-NLS-1$
            }
            Progress state = backend.poll(id);
            // Counted CONSECUTIVELY and reset by any tick that did get an answer: a status the
            // engine could not read says nothing about the comparison, so one of them must not
            // end it, and a run of them must not be waited out for two hours either.
            unreadableTicks = state.isUnknown() ? unreadableTicks + 1 : 0;
            // A SEPARATE budget, because a comparison EDT has not listed yet is not an unreadable
            // one - see MAX_STARTING_TICKS.
            startingTicks = state.isStarting() ? startingTicks + 1 : 0;
            Conclusion result = conclusionOf(progress, state, startingTicks, unreadableTicks);
            if (result != null)
            {
                return result;
            }
            if (++ticks % PROGRESS_EVERY_TICKS == 0)
            {
                // "Still comparing" is a claim about the comparison, and neither an unreadable
                // tick nor a launch EDT has not surfaced yet supports it: say what was actually
                // observed instead.
                progress.add(progressLine(state));
            }
            Thread.sleep(pollIntervalMs);
        }
    }

    private static Conclusion conclusionOf(ProgressReporter progress, Progress state,
        int startingTicks, int unreadableTicks) throws InterruptedException
    {
        if (state.isGone())
        {
            return Conclusion.of(Conclusion.Kind.VANISHED, state.getDetail());
        }
        if (state.isFailed())
        {
            return Conclusion.of(Conclusion.Kind.FAILED, state.getDetail());
        }
        if (state.isCancelled())
        {
            return Conclusion.of(Conclusion.Kind.CANCELLED, state.getDetail());
        }
        if (state.isFinished())
        {
            return Conclusion.of(Conclusion.Kind.FINISHED, state.getDetail());
        }
        if (startingTicks >= MAX_STARTING_TICKS)
        {
            // EDT accepted the batch and then never listed the handle. Named as itself: this
            // is not an unreadable comparison, it is one the platform never began, so the
            // remedy is different too.
            return Conclusion.of(Conclusion.Kind.NEVER_STARTED, state.getDetail());
        }
        if (unreadableTicks >= MAX_UNREADABLE_TICKS)
        {
            // Not "EDT said something odd" - EDT said NOTHING, several times running. The
            // detail names what WAS observed, because quoting a status here would credit the
            // platform with a report it never made.
            return Conclusion.of(Conclusion.Kind.UNREADABLE, state.getDetail());
        }
        return checkDeadline(progress, state);
    }

    private static Conclusion checkDeadline(ProgressReporter progress, Progress state) throws InterruptedException
    {
        if (Thread.currentThread().isInterrupted())
        {
            throw new InterruptedException(
                "The comparison job was interrupted while waiting for EDT."); //$NON-NLS-1$
        }
        // The job is COMMITTED, so the registry's own deadline will not fail it - a
        // committed job is left to finish on purpose. That makes this loop the only thing
        // bounding the wait, and an unbounded one would hold a shared worker until EDT
        // restarts. Spend the budget, then end the comparison and say so.
        if (progress.remainingMillis() <= 0L)
        {
            return Conclusion.of(Conclusion.Kind.OUT_OF_TIME, state.getDetail());
        }
        return null;
    }

    /**
     * The progress line for one tick, saying what was OBSERVED rather than assuming the
     * comparison is running.
     *
     * @param state the tick's answer
     * @return the line to record
     */
    private static String progressLine(Progress state)
    {
        if (state.isStarting())
        {
            return "Still waiting; EDT has not started the comparison yet (" //$NON-NLS-1$
                + state.getDetail() + ")."; //$NON-NLS-1$
        }
        if (state.isUnknown())
        {
            return "Still waiting; EDT's status could not be read (" + state.getDetail() + ")."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        return "Still comparing (" + state.getDetail() + ")."; //$NON-NLS-1$ //$NON-NLS-2$
    }
}
