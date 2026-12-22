/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.compare;

import static com.ditrix.edt.mcp.server.tools.compare.CompareConfigurationsTool.POLL_INTERVAL_MS;
import static com.ditrix.edt.mcp.server.tools.compare.ComparisonErrors.messageOf;
import static com.ditrix.edt.mcp.server.tools.compare.ComparisonLaunch.prepareLaunch;
import static com.ditrix.edt.mcp.server.tools.compare.ComparisonLaunch.scopeObject;
import static com.ditrix.edt.mcp.server.tools.compare.ComparisonReport.renderTree;

import java.util.List;
import java.util.Optional;

import com.ditrix.edt.mcp.server.tools.compare.CompareConfigurationsTool.Backend;
import com.ditrix.edt.mcp.server.tools.compare.CompareConfigurationsTool.ComparisonException;
import com.ditrix.edt.mcp.server.tools.compare.CompareConfigurationsTool.LaunchRequest;
import com.ditrix.edt.mcp.server.tools.compare.CompareConfigurationsTool.Progress;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.utils.compare.ComparisonEngine;
import com.ditrix.edt.mcp.server.utils.compare.ComparisonFailures;
import com.ditrix.edt.mcp.server.utils.compare.ComparisonReadFailures;
import com.ditrix.edt.mcp.server.utils.compare.ComparisonScopeBuilder;
import com.ditrix.edt.mcp.server.utils.compare.ComparisonSessionRegistry;
import com.ditrix.edt.mcp.server.utils.compare.PlatformAnswer;
import com.ditrix.edt.mcp.server.utils.compare.SlotClaim;
import com.ditrix.edt.mcp.server.utils.compare.SlotHandback.Ending;
import com.ditrix.edt.mcp.server.utils.compare.SlotHandback;
import com.ditrix.edt.mcp.server.utils.git.GitRevisionResolver;

/**
 * The production backend: the read-only {@link ComparisonEngine} facade plus the session
 * registry that owns the handle.
 * <p>
 * The registry, not the job record, owns the session on purpose — the background-job
 * registry evicts completed records with no dispose hook, so a live handle parked in a job
 * result would leak the comparison's virtual project and its private BM store.
 * <p>
 * This is the ONLY class in this file that touches the facade, and it never receives the
 * platform's comparison manager: the facade does not hand it out.
 */
final class EngineBackend implements Backend
{
    /** How long {@link ComparisonReport#readableView} waits between two attempts at an unreadable view. */
    private final long unreadableRetryIntervalMs;

    /** Production wiring: the same interval the poll loop ticks at. */
    EngineBackend()
    {
        this(POLL_INTERVAL_MS);
    }

    /**
     * The same seam the tool itself takes for its poll interval, and for the same reason:
     * {@link CompareConfigurationsTool#MAX_UNREADABLE_TICKS} attempts at the production
     * interval is three seconds of real sleeping, so the ending it governs could otherwise
     * only be pinned by a test that spent them. It shortens the WAIT and nothing else - the
     * attempt count, the answers and the sentences are the production ones.
     *
     * @param unreadableRetryIntervalMs how long to wait between two attempts
     */
    EngineBackend(long unreadableRetryIntervalMs)
    {
        this.unreadableRetryIntervalMs = unreadableRetryIntervalMs;
    }

    @Override
    public String precheck(LaunchRequest request)
    {
        if (!ProjectContext.of(request.getProjectName()).exists())
        {
            return ProjectContext.notFoundMessage(request.getProjectName());
        }
        return null;
    }

    @Override
    public String activeComparisonId()
    {
        Optional<ComparisonEngine> engine = ComparisonEngine.get();
        if (engine.isEmpty())
        {
            return null;
        }
        // The REGISTRY is asked first, and that order is load-bearing: its answer reclaims
        // every session that sat idle past its TTL, and reclaiming one hands EDT's single slot
        // back. Asking EDT first would refuse the launch on the strength of an abandoned
        // comparison this very call was entitled to release.
        // orElse(FALSE) collapses "the service could not be asked", and it is the right
        // collapse HERE precisely because this answer only ever refuses a launch: refusing on
        // a slot nobody observed taken would block a caller on a guess, while letting the
        // launch through costs nothing - it fails a moment later with the service-unavailable
        // sentence, which names what is actually wrong.
        return ComparisonStatus.resolveActiveComparisonId(engine.get().sessions().lookup().activeComparisonId(),
            engine.get().inspection().hasActiveComparison().orElse(Boolean.FALSE).booleanValue());
    }

    @Override
    public SlotClaim claimSlot(LaunchRequest request)
    {
        // The INSTALLED registry, like every other ownership question here: ComparisonEngine
        // .get() also reports "unavailable" while EDT's service is momentarily unregistered,
        // and the slot is this server's bookkeeping rather than the platform's.
        return ComparisonSessionRegistry.shared().registration().claimSlot(request.getProjectName());
    }

    @Override
    public void withdrawClaim(SlotClaim claim)
    {
        ComparisonSessionRegistry.shared().registration().withdrawClaim(claim.comparisonId());
    }

    @Override
    public Prepared prepare(LaunchRequest request, SlotClaim claim) throws ComparisonException
    {
        ComparisonEngine engine = ComparisonEngine.get().orElseThrow(
            () -> new ComparisonException(messageOf(ComparisonFailures.serviceUnavailable())));

        GitRevisionResolver.Revision other =
            GitRevisionResolver.resolve(request.getProjectName(), request.getOtherRevision());
        if (!other.ok())
        {
            throw new ComparisonException(messageOf(other.errorJson()));
        }
        GitRevisionResolver.Revision ancestor = GitRevisionResolver.resolve(
            request.getProjectName(), request.getAncestorRevision());
        if (!ancestor.ok())
        {
            throw new ComparisonException(messageOf(ancestor.errorJson()));
        }
        // Recorded HERE, where the expressions were turned into commits, because this is the
        // only moment the two are known together. The descriptors below are handed the commit
        // ids; a report that named the expressions alone would describe a comparison of names
        // that point somewhere else by the time anybody re-reads it.
        request.recordResolvedRevisions(other.commitId(), ancestor.commitId());

        ComparisonScopeBuilder.Scoping scoping =
            ComparisonScopeBuilder.build(request.getScope());
        if (!scoping.ok())
        {
            throw new ComparisonException(messageOf(scoping.errorJson()));
        }
        return prepareLaunch(engine, request, claim, other, ancestor, scopeObject(scoping));
    }

    @Override
    public Progress poll(String comparisonId)
    {
        return ComparisonStatus.poll(comparisonId);
    }

    /**
     * {@inheritDoc}
     * <p>
     * <b>The ATTACHED facade, not {@link ComparisonEngine#get()}, and for the reason
     * {@link #poll} and {@code get_comparison_node} already use it.</b> {@code get()} answers
     * empty while EDT's comparison service is momentarily unregistered, and this method turned
     * that empty into "the comparison service is not available in this workbench" - a verdict
     * reached before one question had been asked. The tick that saw FINISHED had just been
     * answered by that same service, so this is the narrow gap between the two reads and
     * nothing else: the session is still registered, the handle still resolves, and the tree
     * the caller asked for exists. What the job produced instead was a terminal ERROR carrying
     * no tree, while the finished comparison went on holding EDT's single slot - the one
     * ending that keeps it open by decision.
     * <p>
     * Going through the attached facade lets the READ answer for itself, exactly as the poll
     * does: the absence arrives as {@link PlatformAnswer#unavailable()} at
     * {@link ComparisonReport#readableView}, which rides it out on the SAME budget the poll spends on an
     * unreadable tick, and only a gap that outlasts the budget becomes the retryable refusal.
     */
    @Override
    public String report(String comparisonId, LaunchRequest request) throws ComparisonException
    {
        ComparisonEngine engine = ComparisonEngine.attached().orElseThrow(
            () -> new ComparisonException(messageOf(ComparisonFailures.serviceUnavailable())));
        // LEASED for the whole read, not looked up for an instant at the start of it. The
        // sweep measures idleness from the last lookup, and walking a large configuration is
        // one lookup followed by minutes of BM reads: a comparison whose tree takes longer
        // than the idle TTL would be ended underneath the very read that is walking it. The
        // lease also carries the handle, so the liveness question is asked once rather than
        // twice with two answers that can disagree.
        try (ComparisonSessionRegistry.Lease lease = engine.sessions().lookup().lease(comparisonId))
        {
            if (!lease.held())
            {
                throw new ComparisonException(
                    messageOf(ComparisonReadFailures.sessionGone(comparisonId)));
            }
            return renderTree(engine, lease.handle(), comparisonId, request,
                unreadableRetryIntervalMs);
        }
    }

    @Override
    public SlotHandback handBack(String comparisonId, Ending ending)
    {
        // ONE line, and it is the whole implementation on purpose. Ending a comparison and
        // dropping its record are halves of one decision, and this file used to make that
        // decision in two methods and five call sites: one branch stopped the platform and
        // let the record go on a hand-back that had failed, another dropped the record with
        // no stop attempted at all because EDT's service had blinked, and a third threw the
        // answer away. None of those is expressible now - the registry owns the decision, its
        // verdict says what happened, and the platform's two lifetime verbs cannot even be
        // named from here.
        //
        // Reached through the registry's own entry point rather than through
        // ComparisonEngine.get(): get() also reports "unavailable" while EDT's service is
        // momentarily unregistered, and a session must stay addressable across such a gap -
        // it still owns a virtual project, and the hand-back is exactly the thing that has to
        // be able to say "I could not ask" instead of dropping it.
        return ComparisonSessionRegistry.shared().handBack(comparisonId, ending);
    }

    @Override
    public SlotHandback handBackWhenPossible(String comparisonId, Ending ending, boolean lastParty)
    {
        return ComparisonSessionRegistry.shared().handBackWhenPossible(comparisonId, ending, lastParty);
    }

    @Override
    public boolean isStarting(String comparisonId)
    {
        return ComparisonSessionRegistry.shared().isStarting(comparisonId);
    }

    @Override
    public List<String> liveComparisonIds()
    {
        return ComparisonSessionRegistry.shared().lookup().ids();
    }

    @Override
    public PlatformAnswer<Boolean> edtHasActiveComparison()
    {
        Optional<ComparisonEngine> engine = ComparisonEngine.attached();
        return engine.isEmpty() ? PlatformAnswer.unavailable()
            : engine.get().inspection().hasActiveComparison();
    }
}
