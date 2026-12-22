/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.compare;

import java.util.Optional;

import com._1c.g5.v8.dt.compare.core.CompareMergeProcessBatch;
import com._1c.g5.v8.dt.compare.core.ComparisonProcessHandle;
import com._1c.g5.v8.dt.compare.core.ComparisonProcessStatus;
import com.ditrix.edt.mcp.server.tools.compare.CompareConfigurationsTool.Progress;
import com.ditrix.edt.mcp.server.utils.compare.ComparisonEngine;
import com.ditrix.edt.mcp.server.utils.compare.ComparisonFailures;
import com.ditrix.edt.mcp.server.utils.compare.ComparisonSessionRegistry.ComparisonSession;
import com.ditrix.edt.mcp.server.utils.compare.ComparisonSessionRegistry;

/** Translates the platform’s status and any batch failure into one polling result. */
final class ComparisonStatus
{
    private ComparisonStatus()
    {
    }

    static Progress poll(String comparisonId)
    {
        // The INSTALLED facade, not the available one. A poll that cannot reach EDT's
        // comparison service has observed nothing about the comparison, and this facade
        // already has a word for that: every reading call answers PlatformAnswer.unavailable(),
        // which becomes Phase.UNKNOWN and costs the loop one tick of its unreadable budget.
        // Going through ComparisonEngine.get() short-circuited all of it - a service
        // unregistered for a moment produced a FAILED verdict before a single question was
        // asked, and the failed branch then ended a healthy comparison and stranded it holding
        // EDT's single slot under an id nobody could quote. The one case left here is a facade
        // that was never installed, which is the bundle not being started at all.
        Optional<ComparisonEngine> engine = ComparisonEngine.attached();
        if (engine.isEmpty())
        {
            return Progress.gone("This server's comparison facade is not installed, so the " //$NON-NLS-1$
                + "comparison cannot be reached at all."); //$NON-NLS-1$
        }
        ComparisonSessionRegistry sessions = engine.get().sessions();
        // ONE lookup, not three. Each of them re-asks EDT for the live handles and can answer
        // differently from the last, so reading the handle, the batch and the launch latch
        // separately let the session disappear BETWEEN them - and the tool then reported a
        // cancellation the platform never performed, out of two answers that disagreed.
        ComparisonSession session = sessions.lookup().find(comparisonId).orElse(null);
        if (session == null)
        {
            // Reported as a disappearance and nothing more. It has several causes - EDT
            // dropped the handle, something released the session, the idle sweep reclaimed
            // it - and the caller, not this method, holds the evidence that picks one.
            return Progress.gone("Its session is no longer registered here."); //$NON-NLS-1$
        }
        ComparisonProcessHandle handle = session.handle();
        CompareMergeProcessBatch batch = session.batch();
        if (handle == null || batch == null)
        {
            return Progress.gone("Its session carries no handle to read."); //$NON-NLS-1$
        }
        // One call answers BOTH questions, and the failure cause wins: the platform's status
        // enum has no failed literal, so a failed comparison keeps whatever status it last
        // reached and a poll that read only the status would call it "running" forever.
        ComparisonEngine.Progress progress = engine.get().inspection().progress(batch, handle);
        if (progress.isTerminal())
        {
            session.markEnded();
        }
        return classify(progress, session);
    }

    private static Progress classify(ComparisonEngine.Progress progress, ComparisonSession session)
    {
        ComparisonProcessStatus reported = progress.status();
        switch (progress.phase())
        {
            case FAILED:
                return Progress.failed(ComparisonFailures.describe(progress.failure()));
            case CANCELLED:
                return Progress.cancelled("EDT reported the comparison as cancelled."); //$NON-NLS-1$
            case FINISHED:
                return Progress.finished(reported.name());
            case UNKNOWN:
                // EDT reported NO status this tick - the read threw, the service could not be
                // asked, or its manager answers nothing because it no longer holds the
                // handle's session. An absence is not a status: it is neither quoted as one
                // nor treated as a verdict here, since a single unreadable tick is no
                // evidence that a live comparison has died. The loop above decides how many
                // CONSECUTIVE ones it will tolerate - unless the launch has not surfaced at
                // all, which is a different thing on a different budget.
                return session.seenAliveByEdt()
                    ? Progress.unknown(unreadableStatusText(progress))
                    : Progress.starting("EDT has accepted the comparison and has not " //$NON-NLS-1$
                        + "listed it yet, so it answers no status for it"); //$NON-NLS-1$
            case UNEXPECTED:
                // Every remaining literal of the platform enum belongs to merging, which
                // cannot happen here. Reported as a failure with the raw literal rather than
                // folded into "running", which would spin until the budget ran out. There is
                // always a literal to quote in this branch: the engine answers UNKNOWN, not
                // UNEXPECTED, when there is no status at all.
                return Progress.failed("EDT reported comparison status '" + reported.name() //$NON-NLS-1$
                    + "', which a read-only comparison never produces."); //$NON-NLS-1$
            default:
                return Progress.running(reported.name());
        }
    }

    /**
     * What to say about a tick that got no status. Never a status literal and never the
     * word EDT would have used: the caller is told what was OBSERVED.
     * <p>
     * Three observations, not two, and the third used to be reported as the second. When the
     * comparison service is not registered at the moment of the read, EDT says nothing
     * because nobody asked it - and "EDT answered no status, which its manager does when it
     * no longer holds the session" is then a claim about a comparison this server never
     * reached.
     *
     * @param progress the facade's reading
     * @return the observation, for the poll answer's detail
     */
    private static String unreadableStatusText(ComparisonEngine.Progress progress)
    {
        if (progress.statusReadFailure() != null)
        {
            return "reading the status from EDT failed: " //$NON-NLS-1$
                + ComparisonFailures.describe(progress.statusReadFailure());
        }
        if (!progress.statusWasAsked())
        {
            return "EDT's comparison service was not registered when the status was asked, " //$NON-NLS-1$
                + "so nothing was asked of the platform at all"; //$NON-NLS-1$
        }
        return "EDT answered no status for this comparison, which its manager does when it " //$NON-NLS-1$
            + "no longer holds the session"; //$NON-NLS-1$
    }

    /**
     * Decides which comparison holds EDT's single slot, from the two independent things that
     * can know about one.
     * <p>
     * <b>The registry's answer is never discarded, and that is the whole point of this method
     * existing separately.</b> EDT's own flag is cleared the instant a comparison FINISHES -
     * its job calls {@code comparisonFinished(batch)} on both the normal and the throwing path,
     * and that sets the active batch to {@code null} - while the session keeps its virtual
     * project, its private BM store and every {@code nodeId} already handed to the caller.
     * Gating the registry on that flag therefore reported a finished-but-open comparison as no
     * comparison at all: a second launch started on top of the first, and the refusal that
     * names {@code releaseComparisonId} - the only way back once the job is terminal - could
     * never be reached.
     * <p>
     * The flag still answers one question the registry cannot: a comparison started in EDT's
     * own interface takes the slot under no id of ours. That is reported as an EMPTY id rather
     * than {@code null}, because the slot IS taken and only its name is unknown.
     *
     * @param registeredComparisonId the id the session registry holds, or {@code null}
     * @param edtReportsActiveBatch what EDT says about its own active batch
     * @return the live comparison's id, {@code ""} when the slot is taken by a comparison this
     *     server cannot name, or {@code null} when nothing holds it
     */
    static String resolveActiveComparisonId(String registeredComparisonId,
        boolean edtReportsActiveBatch)
    {
        if (registeredComparisonId != null)
        {
            return registeredComparisonId;
        }
        return edtReportsActiveBatch ? "" : null; //$NON-NLS-1$
    }
}
