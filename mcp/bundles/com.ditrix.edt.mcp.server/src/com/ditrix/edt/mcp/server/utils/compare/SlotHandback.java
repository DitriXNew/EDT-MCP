/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.compare;

/**
 * What became of EDT's single comparison slot, and the sentence the caller publishes about it.
 *
 * <h2>The defect family this type ends</h2>
 * EDT runs ONE comparison per instance. Giving that slot back is two facts and one action, and the
 * two facts used to be re-derived at every site that ended a comparison - the poll loop's failed
 * branch, its cancelled branch, its terminal branch, the {@code cancel_job} handler, the
 * {@code releaseComparisonId} entry point and the idle sweep. Each of them combined the same three
 * questions in its own way:
 * <ol>
 *   <li>could the platform be ASKED at all ({@link PlatformAnswer})?</li>
 *   <li>did the hand-back COMPLETE?</li>
 *   <li>who owed the stop in the first place?</li>
 * </ol>
 * Three review rounds found nine, then eight, then six instances of the same mistake, each in a
 * different one of those sites: an answer discarded, a record dropped over a stop that never
 * happened, a service gap read as a failure. Patching them one at a time produced a new instance
 * per new call site, because the DECISION was the thing being duplicated.
 *
 * <h2>What replaces it</h2>
 * One owner - {@link ComparisonSessionRegistry#handBack(String, Ending)} - performs the whole
 * hand-back and answers with this value. Nothing else in the bundle can end a comparison:
 * {@link ComparisonEngine}'s two lifetime verbs are package-scoped and the session map is private,
 * so a caller has no way to drop a record, and no way to stop a comparison, other than through the
 * owner. What a caller may do with the answer is bounded to three things, none of which is a
 * judgement about the slot: publish {@link #sentence()} verbatim, branch on {@link #slotIsFree()},
 * and notice {@link #wasRegistered()}.
 *
 * <h2>The invariant that makes "forgetting" unrepresentable</h2>
 * <b>The record is dropped exactly when the slot is CONFIRMED free.</b> Never otherwise. A
 * comparison whose hand-back did not complete, or could not even be attempted, stays registered -
 * so it is still named by a refusal, still retried by the next sweep, and still addressable by
 * {@code releaseComparisonId}. There is therefore no state in which a caller holds a dropped
 * record and an occupied slot, which is what every one of the six findings produced in its own
 * way. A caller cannot "forget to account for a failed release" because it never sees the release:
 * it sees this value, and the failure is already written into the sentence it must publish.
 *
 * <h2>What this type does NOT guarantee</h2>
 * Stated here rather than left to be discovered, because the boundary was declared before the work
 * started and the remainder is architecture rather than a missing branch:
 * <ol>
 *   <li><b>A failed hand-back is not retried on its own.</b> {@link Verdict#NOT_FREED} keeps the
 *       record so the hand-back CAN be retried, but the retry rides on the next call that touches
 *       the registry - there is no timer. A workbench where nobody calls a comparison tool again
 *       keeps the session until the bundle stops. Only a stop EDT was not asked for is delivered
 *       by itself, see
 *       {@link ComparisonSessionRegistry#handBackWhenPossible(String, Ending, boolean)}.</li>
 *   <li><b>Liveness is a reading, not a subscription.</b> "EDT still holds this handle" is
 *       {@code getHandles} answered at one instant. Between the reading and the stop, a workbench
 *       cancellation or an EDT session restart can end the comparison; the hand-back then reports
 *       what it observed, which is one reading old.</li>
 *   <li><b>A lease keeps the SWEEP off a session, not a caller.</b>
 *       {@link ComparisonSessionRegistry.Lookup#lease(String)} exists so a long tree read is not
 *       reclaimed under itself. It deliberately does not block {@code releaseComparisonId} or
 *       {@code cancel_job}: those are somebody ASKING, and a read that dies because the caller
 *       ended the comparison fails with the platform's own message, which is the truth.</li>
 *   <li><b>When the platform is already gone, nothing is handed back at all.</b> The bundle's
 *       last act asks EDT once more; if EDT's comparison service has been unregistered first - an
 *       EDT shutdown that stops the compare bundle before ours, or a crash - every session answers
 *       {@link Verdict#UNREACHABLE}, no stop is attempted, and the virtual projects go away with
 *       the JVM. Nothing is written to disk, so the next EDT process starts with no comparison and
 *       nothing to clean up; there is no cross-process reclamation and this type does not pretend
 *       to one.</li>
 *   <li><b>"Free" is about the instant it was observed.</b> {@link Verdict#FREED} means EDT took
 *       the hand-back then. A comparison started from EDT's own interface a moment later takes the
 *       slot again under no id of ours, and this server can then only report that the slot is
 *       taken by something it cannot name.</li>
 *   <li><b>There is no partial hand-back, by construction.</b> Dropping the record is a removal
 *       from an in-memory map and cannot fail, so "the platform was told but the record could not
 *       be dropped" is unrepresentable. If the registry ever became durable that would stop being
 *       true, and the answer would be a different construction rather than one more verdict.</li>
 *   <li><b>The last-tick ownership window stays open.</b> A launch claims an outstanding
 *       cancellation once, at its single exit. A hand-over that lands after that claim is owed by
 *       nobody and is answered only by the job's own result - the handler's own sentence promises
 *       exactly that much and no more. Closing it needs the cancellation handler and the job to
 *       share one commit point, which is a change to the background-job registry and not to this
 *       feature.</li>
 * </ol>
 */
public final class SlotHandback
{
    /**
     * Why the comparison is ending, which is the ONE thing a caller knows that the owner cannot.
     *
     * <h2>Why this is not a decision about the slot</h2>
     * It selects between EDT's two hand-back verbs, and those two verbs are the same operation.
     * Measured from {@code ComparisonManager} bytecode (EDT 2026.2,
     * {@code com._1c.g5.v8.dt.compare} 29.0.0), {@code stop(handle)} and {@code cancel(handle)}
     * compile to the same instructions apart from three things: the tracing call, the telemetry
     * string ("Comparison is finished without merging" against "Comparison is cancelled without
     * merging"), and a status stamp {@code cancel} writes onto the session it is discarding. Both
     * stop the running comparison job when the batch is under active comparison, both return early
     * under an active merge - which cannot happen here - and both discard the session.
     * <p>
     * That measurement is what lets the accounting be identical for the two, and it is also why
     * the old code's cancel-THEN-stop pair was redundant: the first call had already discarded the
     * session, so the second one found nothing and reported "already gone" as its ordinary answer.
     * ONE call is made now, and this enum only decides which name EDT records it under.
     */
    public enum Ending
    {
        /** The caller has finished with the comparison, or it ended by itself. */
        CLOSED,
        /** Somebody asked for the comparison to end before it was done. */
        CANCELLED
    }

    /** What the hand-back observed. */
    public enum Verdict
    {
        /** EDT held the comparison, was asked to end it, did not refuse, and the record is gone. */
        FREED,
        /**
         * EDT no longer held the comparison, so nothing was asked of it and nothing was left to
         * give back. The record is gone and THIS comparison holds nothing.
         * <p>
         * This is the ORDINARY answer after a cancellation, not a warning: ending a comparison is
         * what makes EDT forget its handle.
         * <p>
         * <b>It is not a reading of the slot.</b> What was observed is the absence of ONE handle -
         * ours - and the slot is EDT-wide: the platform drops its active batch when a comparison
         * ends, and a comparison launched from EDT's own comparison window is never registered
         * here, so the slot can be occupied by something this server cannot name at the very
         * moment this verdict is produced. The sentence says only what was seen, and the next
         * launch is what actually establishes whether the slot can be taken.
         */
        ALREADY_FREE,
        /**
         * Nothing is registered under that id. This says nothing at all about EDT's slot - the id
         * may never have existed, or may have been given back already.
         */
        NOT_REGISTERED,
        /**
         * The launch this id was reserved for NEVER REACHED EDT, so there was nothing to end and
         * the reservation is withdrawn. The record is gone and THIS comparison holds nothing.
         * <p>
         * Distinct from {@link #ALREADY_FREE}, which is a READING of EDT and is produced by asking
         * it. Nothing is asked here, and nothing needs to be: the registration is made before the
         * batch is handed to the platform, and the one caller that may produce this verdict holds
         * the platform's own proof that the hand-over failed -
         * {@link ComparisonEngine.ServiceUnavailableException}, which the facade throws precisely
         * so that a launch cannot be mistaken for a quiet success. Going through a hand-back
         * instead answered {@link #UNREACHABLE} - the same missing service cannot be asked to end
         * anything either - and that verdict deliberately KEEPS the record, so a launch that was
         * refused before EDT saw it left a registration behind that named EDT's single slot as
         * taken and made every later launch refuse.
         */
        NEVER_STARTED,
        /**
         * EDT was REACHED, REFUSED the launch, and then ANSWERED that it is not running the
         * comparison. There is nothing to end, so the reservation is withdrawn. The record is gone
         * and THIS comparison holds nothing.
         *
         * <h2>Two answers, both the platform's own</h2>
         * {@link #NEVER_STARTED} rests on a proof that the batch never left this process. Here it
         * did leave: {@code startComparison} was called and threw, so what the platform did with
         * the batch on the way is not established by the throw alone. The second answer is what
         * settles it - after the registry's platform-start budget, EDT
         * still reports no status for the handle, which is EDT saying it is not running this
         * comparison. A refused hand-over plus "not running" is a refusal, and a refusal leaves
         * nothing behind to give back.
         * <p>
         * <b>It is produced ONLY from a definite answer.</b> "EDT could not be asked" is
         * {@link #UNREACHABLE} and "the hand-back was attempted and failed" is {@link #NOT_FREED};
         * both KEEP the record, because neither of them is the platform answering no. That is the
         * rule this verdict does not weaken: the record survives not knowing, and goes only on
         * being told.
         * <p>
         * <b>What it does not close.</b> A platform that accepted and scheduled the batch, threw
         * anyway, and then took longer than the budget to begin would be withdrawn here and would
         * go on to run under an id this server no longer holds. The alternative was measured and
         * is worse: keeping the record names EDT's single slot as taken by a comparison that was
         * refused, and every later launch is refused by it until the idle TTL expires.
         */
        LAUNCH_REFUSED,
        /**
         * EDT still held the comparison, the hand-back was attempted, and it did NOT complete. The
         * record is KEPT so the attempt can be repeated and so a refusal can still name it.
         */
        NOT_FREED,
        /**
         * EDT is not RUNNING the comparison yet - it may have been accepted and scheduled, or the
         * hand-over may have failed on the way - so nothing was asked of the platform at all and
         * the record is KEPT.
         *
         * <h2>Why a hand-back is withheld rather than attempted</h2>
         * Measured from {@code ComparisonManager} bytecode (EDT 2026.2,
         * {@code com._1c.g5.v8.dt.compare} 29.0.0): {@code startComparison} runs
         * {@code startBatchComparison} on the CALLING thread, which registers the session and then
         * SCHEDULES an Eclipse job; the comparison itself happens in that job's {@code run}, and
         * {@code run} is also the only caller of {@code comparisonFinished} - the method that
         * clears {@code activeComparisonBatch} and tells the batch scheduler the slot is free.
         * Both hand-back verbs cancel that job. Cancelling it while it is still WAITING removes it
         * before it ever runs, so {@code comparisonFinished} never happens: EDT then reports a
         * comparison as active for the rest of the session, every later launch is queued instead of
         * run, and no restart of this server can undo it. Withholding the hand-back for those few
         * milliseconds costs a retry; performing it costs EDT's comparison support until EDT is
         * restarted.
         */
        NOT_STARTED_YET,
        /**
         * EDT runs the comparison but is still starting the temporary projects it compares, so nothing was
         * asked of the platform and the record is KEPT.
         * <p>
         * EDT checks the cancellation between the phases of a project's start. A start abandoned there leaves the
         * project in EDT's project list without its operation pipeline, and nothing removes it: every XML export
         * locks all listed projects and then fails until EDT is restarted.
         */
        STILL_OPENING,
        /**
         * The hand-back was attempted and NEVER REACHED the platform: EDT's comparison service was
         * not registered at that moment. The record is KEPT, for the same two reasons as
         * {@link #NOT_FREED}.
         * <p>
         * Distinct from {@link #NOT_FREED} because the caller's next move differs - this one is
         * retried once EDT has finished starting, that one is looked up in the EDT error log.
         * <p>
         * This is the verdict that used to be spelled as a stop: a momentary service gap dropped
         * the record while the comparison went on holding the slot with nothing able to address it.
         */
        UNREACHABLE
    }

    private static final String STOP_RECORDED =
        "The stop is recorded and this server delivers it as soon as EDT can take it; until then the " //$NON-NLS-1$
            + "comparison holds EDT's single comparison slot."; //$NON-NLS-1$

    private final Verdict verdict;
    private final String comparisonId;
    /** Whether the registry owns the stop EDT did not perform; otherwise it is the caller's to ask for again. */
    private final boolean stopRecorded;

    private SlotHandback(Verdict verdict, String comparisonId, boolean stopRecorded)
    {
        this.verdict = verdict;
        this.comparisonId = comparisonId;
        this.stopRecorded = stopRecorded;
    }

    /**
     * Package-scoped: only the owner may state what became of the slot.
     *
     * @param verdict what was observed
     * @param comparisonId the comparison it was observed about
     * @return the value the caller must publish
     */
    static SlotHandback of(Verdict verdict, String comparisonId)
    {
        return new SlotHandback(verdict, comparisonId, false);
    }

    /** @return this hand-back, saying that the registry owns the stop */
    SlotHandback withStopRecorded()
    {
        return new SlotHandback(verdict, comparisonId, true);
    }

    /**
     * @return what the hand-back observed; never {@code null}
     */
    public Verdict verdict()
    {
        return verdict;
    }

    /**
     * @return the id the hand-back was aimed at
     */
    public String comparisonId()
    {
        return comparisonId;
    }

    /**
     * Whether THIS comparison is done with EDT's single comparison slot as a RESULT of this
     * hand-back.
     * <p>
     * The one predicate a caller is meant to branch on, and the reason the verdicts are not
     * branched on outside the owner: "free" is a two-way question and the verdicts answer a
     * seven-way one, so every site that split them itself split them slightly differently.
     * <p>
     * It is a statement about the NAMED comparison and not a reading of the slot. {@link
     * Verdict#FREED} saw EDT take the hand-back; {@link Verdict#ALREADY_FREE} saw that EDT no
     * longer held this handle at all. Neither observation can see a comparison started from EDT's
     * own comparison window, which this server never registers - see {@link Verdict#ALREADY_FREE}.
     * What the predicate is FOR is the record-dropping invariant: the record goes exactly when
     * this comparison is known to hold nothing.
     *
     * @return {@code true} for {@link Verdict#FREED}, {@link Verdict#ALREADY_FREE},
     *     {@link Verdict#NEVER_STARTED} and {@link Verdict#LAUNCH_REFUSED} only
     */
    public boolean slotIsFree()
    {
        return verdict == Verdict.FREED || verdict == Verdict.ALREADY_FREE
            || verdict == Verdict.NEVER_STARTED || verdict == Verdict.LAUNCH_REFUSED;
    }

    /**
     * Whether the session is still registered here, so that the hand-back can be retried and a
     * refusal can still name the comparison.
     *
     * @return {@code true} for {@link Verdict#NOT_FREED}, {@link Verdict#UNREACHABLE} and the two verdicts of
     *     {@link #withheldWhileStarting()}
     */
    public boolean recordKept()
    {
        return verdict == Verdict.NOT_FREED || verdict == Verdict.UNREACHABLE
            || withheldWhileStarting();
    }

    /**
     * Whether nothing was asked of the platform because EDT is still starting the comparison: the same request
     * succeeds once the start is over, so whoever owes the stop keeps owing it.
     *
     * @return {@code true} for {@link Verdict#NOT_STARTED_YET} and {@link Verdict#STILL_OPENING}
     */
    public boolean withheldWhileStarting()
    {
        return verdict == Verdict.NOT_STARTED_YET || verdict == Verdict.STILL_OPENING;
    }

    /**
     * Whether EDT was asked for nothing and the same request can succeed by itself a moment later: it is still
     * starting the comparison, or its comparison service was away.
     *
     * @return {@code true} for {@link #withheldWhileStarting()} and {@link Verdict#UNREACHABLE}
     */
    public boolean stopCanFollow()
    {
        return withheldWhileStarting() || verdict == Verdict.UNREACHABLE;
    }

    /**
     * Whether the hand-back was WITHHELD because EDT has not begun the comparison yet.
     * <p>
     * Separate from {@link #recordKept()} because the caller's next move differs: this one becomes
     * possible on its own within milliseconds and is simply repeated, while the other two wait on
     * something outside the comparison - EDT finishing its start-up, or a failure in the EDT error
     * log. It is not a judgement about the slot: nothing was asked of the platform, so nothing was
     * observed about it.
     *
     * @return {@code true} only for {@link Verdict#NOT_STARTED_YET}
     */
    public boolean platformHasNotBegun()
    {
        return verdict == Verdict.NOT_STARTED_YET;
    }

    /**
     * Whether anything answered to the id at all.
     * <p>
     * Separate from {@link #slotIsFree()} on purpose: an unknown id is not a freed slot, and a
     * caller that reported it as one told somebody a slot was given back that somebody else may
     * still hold.
     *
     * @return {@code false} only for {@link Verdict#NOT_REGISTERED}
     */
    public boolean wasRegistered()
    {
        return verdict != Verdict.NOT_REGISTERED;
    }

    /**
     * What happened to EDT's single comparison slot, in the words every caller uses.
     * <p>
     * The caller supplies the context it was in ("the comparison failed", "you asked to close
     * it") and this supplies the slot half. That split is the point: the slot half is the sentence
     * a caller ACTS on, so writing it per site is how five sites came to describe the same
     * observation five ways, two of them wrongly.
     *
     * @return a complete sentence, actionable when there is anything to act on
     */
    public String sentence()
    {
        switch (verdict)
        {
            case FREED:
                return "Comparison '" + comparisonId + "' was ended and its temporary workspace " //$NON-NLS-1$ //$NON-NLS-2$
                    + "released, so EDT's single comparison slot is free again."; //$NON-NLS-1$
            case ALREADY_FREE:
                return "EDT no longer held comparison '" + comparisonId + "', so there was " //$NON-NLS-1$ //$NON-NLS-2$
                    + "nothing to stop and its record here is dropped. That is the whole of what " //$NON-NLS-1$
                    + "was observed: comparison '" + comparisonId + "' does not occupy EDT's " //$NON-NLS-1$ //$NON-NLS-2$
                    + "single comparison slot. Whether the slot is taken by something else was " //$NON-NLS-1$
                    + "NOT asked - a comparison started from EDT's own comparison window is never " //$NON-NLS-1$
                    + "registered here, so it would hold the slot under no id this server knows. " //$NON-NLS-1$
                    + "compare_configurations names the occupant when the next start is refused."; //$NON-NLS-1$
            case NEVER_STARTED:
                return "Comparison '" + comparisonId + "' never reached EDT - the launch was " //$NON-NLS-1$ //$NON-NLS-2$
                    + "refused before the platform was asked to run anything - so its " //$NON-NLS-1$
                    + "registration here is withdrawn and it holds none of EDT's single " //$NON-NLS-1$
                    + "comparison slot."; //$NON-NLS-1$
            case LAUNCH_REFUSED:
                return "EDT refused to start comparison '" + comparisonId + "' and then " //$NON-NLS-1$ //$NON-NLS-2$
                    + "answered that it is not running it, so there was nothing to end - its " //$NON-NLS-1$
                    + "registration here is withdrawn and it holds none of EDT's single " //$NON-NLS-1$
                    + "comparison slot."; //$NON-NLS-1$
            case NOT_REGISTERED:
                return "Nothing is registered here under comparison '" + comparisonId //$NON-NLS-1$
                    + "', so nothing was stopped and nothing is claimed about EDT's single " //$NON-NLS-1$
                    + "comparison slot."; //$NON-NLS-1$
            case NOT_STARTED_YET:
                return "EDT is not running comparison '" + comparisonId + "' YET, and ending a " //$NON-NLS-1$ //$NON-NLS-2$
                    + "comparison in that state leaves EDT unable to run ANY comparison until it " //$NON-NLS-1$
                    + "is restarted - so nothing was asked of the platform and comparison '" //$NON-NLS-1$
                    + comparisonId + "' may still be about to start. " + afterWithholding(); //$NON-NLS-1$
            case STILL_OPENING:
                return "EDT is still starting the temporary projects of comparison '" + comparisonId //$NON-NLS-1$
                    + "', and a comparison stopped at that moment leaves one of them behind, which makes every " //$NON-NLS-1$
                    + "XML export fail until EDT is restarted - so nothing was asked of the platform and the " //$NON-NLS-1$
                    + "comparison goes on. " + afterWithholding(); //$NON-NLS-1$
            case NOT_FREED:
                return "EDT still held comparison '" + comparisonId + "' and ending it did NOT " //$NON-NLS-1$ //$NON-NLS-2$
                    + "complete - the failure is in the EDT error log. Its record here is KEPT, " //$NON-NLS-1$
                    + (stopRecorded ? "and this server tries again at the next comparison call; " //$NON-NLS-1$
                        : "so compare_configurations with releaseComparisonId='" + comparisonId //$NON-NLS-1$
                            + "' can retry it; ") //$NON-NLS-1$
                    + "do NOT assume EDT's single comparison slot is free."; //$NON-NLS-1$
            default:
                return "EDT's comparison service could not be asked, so comparison '" //$NON-NLS-1$
                    + comparisonId + "' was NOT ended and may still hold EDT's single comparison " //$NON-NLS-1$
                    + "slot. " + (stopRecorded ? STOP_RECORDED //$NON-NLS-1$
                        : "Its record here is KEPT, so compare_configurations with " //$NON-NLS-1$
                            + "releaseComparisonId='" + comparisonId + "' retries it once EDT has " //$NON-NLS-1$ //$NON-NLS-2$
                            + "finished starting."); //$NON-NLS-1$
        }
    }

    /** Who ends the comparison after a withheld hand-back. */
    private String afterWithholding()
    {
        if (stopRecorded)
        {
            return STOP_RECORDED;
        }
        return "Its record here is KEPT: repeat the request, or use compare_configurations with " //$NON-NLS-1$
            + "releaseComparisonId='" + comparisonId + "' once it is under way."; //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Override
    public String toString()
    {
        return verdict + "(" + comparisonId + ')'; //$NON-NLS-1$
    }
}
