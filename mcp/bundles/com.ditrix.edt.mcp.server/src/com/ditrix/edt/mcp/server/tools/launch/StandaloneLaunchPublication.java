/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.launch;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.core.resources.IProject;

import com.ditrix.edt.mcp.server.utils.BoundedJob;
import com.ditrix.edt.mcp.server.utils.StandaloneServerStateRecovery;
import com.ditrix.edt.mcp.server.utils.StandaloneServerSupport;
import com.ditrix.edt.mcp.server.tools.launch.StandaloneLaunch.StandalonePreparation;
import com.ditrix.edt.mcp.server.tools.launch.StandaloneLaunch.StandalonePreparationStage;

/** Publishes standalone preparation results under the bounded job lock. */
final class StandaloneLaunchPublication
{
    private StandaloneLaunchPublication() { }

    /** Preserves a completed stop even when a previously published failure omitted that fact. */
    static StandalonePreparation preserveCompletedStaleStop(
        StandalonePreparation preparation, IProject project, String applicationId,
        boolean staleServerStopped)
    {
        if (!staleServerStopped || applicationId == null || !preparation.hasFailure())
        {
            return preparation;
        }
        String failure = preparation.preflightFailure == null ? preparation.failure
            : preparation.preflightFailure;
        return StandalonePreparation.preflightFailed(project, applicationId, failure, true);
    }

    /**
     * How far an unfinished preparation got: its project and application, whether it stopped a stale server, and
     * the step it was on.
     */
    record PreparationProgress(IProject project, String applicationId, boolean staleServerStopped,
        StandalonePreparationStage stage)
    {
    }

    /** Classifies an inconclusive preparation while retaining any stop it actually completed. */
    static StandalonePreparation finishIncompleteStandalonePreparation(PreparationProgress progress,
        String configName, String projectName, long timeoutMs, BoundedJob.Result bounded)
    {
        IProject project = progress.project();
        String applicationId = progress.applicationId();
        boolean staleServerStopped = progress.staleServerStopped();
        StandalonePreparationStage stage = progress.stage();
        if (stage == StandalonePreparationStage.APPLICATION && applicationId != null)
        {
            return standalonePreparationFailure(project, applicationId, staleServerStopped,
                StandaloneServerSupport.applicationLookupFailure(applicationId, timeoutMs, bounded));
        }
        if (stage == StandalonePreparationStage.STALE_STOP && applicationId != null
            && !staleServerStopped)
        {
            String detail = bounded.getOutcome() == BoundedJob.Outcome.INTERRUPTED
                ? "the wait for it was interrupted" //$NON-NLS-1$
                : "stopping it did not finish within " + (timeoutMs / 1000L) + "s"; //$NON-NLS-1$ //$NON-NLS-2$
            return StandalonePreparation.preflightFailed(project, applicationId,
                StandaloneServerStateRecovery.preflightStopInFlightFailure(applicationId, detail),
                false);
        }
        String target = StandaloneLaunch.standalonePreparationTarget(stage, configName, projectName, applicationId);
        return standalonePreparationFailure(project, applicationId, staleServerStopped,
            StandaloneServerSupport.boundedPhaseFailure(target, timeoutMs, bounded));
    }

    /** Turns every failed exit after a completed stale stop into a restorable pre-flight failure. */
    static StandalonePreparation standalonePreparationFailure(IProject project,
        String applicationId, boolean staleServerStopped, String failure)
    {
        return staleServerStopped && applicationId != null
            ? StandalonePreparation.preflightFailed(project, applicationId, failure, true)
            : StandalonePreparation.failed(failure);
    }

    /** Owns the single monitor shared by preparation publication and caller closure. */
    static final class PreparationPublicationLock
    {
        private final Object monitor = new Object();
    }

    /** Publishes a preparation result only while the bounded caller can still accept it. */
    static void publishStandalonePreparation(
        AtomicReference<StandalonePreparation> prepared, PreparationPublicationLock publicationLock,
        AtomicBoolean acceptingPreparation, StandalonePreparation candidate)
    {
        synchronized (publicationLock.monitor)
        {
            if (acceptingPreparation.get())
            {
                prepared.set(candidate);
            }
            else
            {
                candidate.releaseUnstartedClaim();
            }
        }
    }

    /** Atomically refuses later publication and returns any result already handed to the caller. */
    static StandalonePreparation closeStandalonePreparationPublication(
        AtomicReference<StandalonePreparation> prepared, PreparationPublicationLock publicationLock,
        AtomicBoolean acceptingPreparation)
    {
        synchronized (publicationLock.monitor)
        {
            acceptingPreparation.set(false);
            return prepared.get();
        }
    }

    /** One scheduling boundary for the complete standalone precondition phase. */
    static BoundedJob.Result runStandalonePreparationBounded(String configName, long timeoutMs,
        BoundedJob.IBoundedWork work)
    {
        return BoundedJob.run("Preparing standalone server: " + configName, timeoutMs, work); //$NON-NLS-1$
    }

    /** Accepts a known failure, but never a success published after an inconclusive wait. */
    static StandalonePreparation acceptPublishedStandalonePreparation(
        StandalonePreparation published, BoundedJob.Result bounded)
    {
        if (bounded.isSuccess())
        {
            return published;
        }
        return BoundedJob.isInconclusive(bounded.getOutcome()) && published != null
            && published.hasFailure() ? published : null;
    }
}
