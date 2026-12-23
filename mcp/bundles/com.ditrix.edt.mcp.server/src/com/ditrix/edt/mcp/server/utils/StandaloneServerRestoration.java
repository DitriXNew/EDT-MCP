/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.StandaloneServerStateRecovery.MIN_RESTORATION_START_WAIT_MS;
import static com.ditrix.edt.mcp.server.utils.StandaloneServerStateRecovery.STATE_STARTED;
import static com.ditrix.edt.mcp.server.utils.StandaloneServerStateRecovery.STATE_STOPPED;
import static com.ditrix.edt.mcp.server.utils.StandaloneServerStateRecovery.THE_EDT_APPLICATION_MANAGER_IS;
import static com.ditrix.edt.mcp.server.utils.StandaloneServerStateRecovery.THE_STANDALONE_SERVER;
import static com.ditrix.edt.mcp.server.utils.StandaloneServerStateRecovery.applicationManager;
import static com.ditrix.edt.mcp.server.utils.StandaloneServerStateRecovery.hasLiveLaunch;
import static com.ditrix.edt.mcp.server.utils.StandaloneServerStateRecovery.inconclusiveStartGuidance;
import static com.ditrix.edt.mcp.server.utils.StandaloneServerStateRecovery.recoveryDeadline;
import static com.ditrix.edt.mcp.server.utils.StandaloneServerStateRecovery.recoveryLockFailure;
import static com.ditrix.edt.mcp.server.utils.StandaloneServerStateRecovery.remainingRecoveryTimeMs;
import static com.ditrix.edt.mcp.server.utils.StandaloneServerStateRecovery.serverState;
import static com.ditrix.edt.mcp.server.utils.StandaloneServerStateRecovery.stateName;
import static com.ditrix.edt.mcp.server.utils.StandaloneServerStateRecovery.stopInFlightDetail;
import static com.ditrix.edt.mcp.server.utils.StandaloneServerStateRecovery.stopLockFor;
import static com.ditrix.edt.mcp.server.utils.StandaloneServerStateRecovery.stopStaleServerGuarded;

import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.ILaunchConfigurationType;
import org.eclipse.debug.core.ILaunchManager;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.LaunchLifecycleUtils.Acquisition;
import com.ditrix.edt.mcp.server.utils.StandaloneServerStateRecovery.Recovery;
import com.ditrix.edt.mcp.server.utils.StandaloneServerStateRecovery.RecoveryGuard;
import com.ditrix.edt.mcp.server.utils.StandaloneServerStateRecovery.StartClaim;
import com.ditrix.edt.mcp.server.utils.StandaloneServerStateRecovery.StopInFlight;
import com.e1c.g5.dt.applications.ApplicationException;
import com.e1c.g5.dt.applications.IApplication;
import com.e1c.g5.dt.applications.IApplicationManager;

/**
 * Restores a standalone server that {@link StandaloneServerStateRecovery} stopped for the current operation:
 * the operation-local record of that stop, the bounded preparation and the guarded restoration start, and
 * the sentence appended to the operation's failure that says what became of the server.
 */
final class StandaloneServerRestoration
{
    private static final String NOT_RESTORED_BECAUSE = "was not restored because "; //$NON-NLS-1$

    /** The server a successful recovery stop changes during the current operation. */
    private static final ThreadLocal<OperationStop> OPERATION_STOP = new ThreadLocal<>();

    private StandaloneServerRestoration()
    {
        // Utility class
    }

    /** Starts a fresh operation-local stop record. */
    static void beginOperation()
    {
        OPERATION_STOP.set(new OperationStop());
    }

    /** Clears the current operation-local stop record. */
    static void endOperation()
    {
        OPERATION_STOP.remove();
    }

    /** Marks that this operation completed the stop of the named server. */
    static void recordStoppedServer(String applicationId)
    {
        OperationStop operation = OPERATION_STOP.get();
        if (operation != null)
        {
            operation.applicationId = applicationId;
        }
    }

    /** Appends one restore outcome when the current operation stopped a server. */
    static String appendRestoration(String original, IProject project)
    {
        OperationStop stopped = OPERATION_STOP.get();
        if (stopped == null || stopped.applicationId == null)
        {
            return null;
        }
        RestorationAttempt attempt = restoreStoppedServer(project, stopped.applicationId, true);
        return appendRestorationOutcome(original, attempt.launchConfigurationName,
            applicationId -> attempt.outcome);
    }

    /** Restores an operation-local stop, using the caller's known launch configuration name. */
    static String appendRestoration(String original, IProject project,
        String launchConfigurationName)
    {
        return appendRestorationOutcome(original, launchConfigurationName,
            applicationId -> restoreStoppedServer(project, applicationId));
    }

    /** Explains why an operation-local stop is not restored while the original start is in flight. */
    static String appendInconclusiveStartNotice(String original)
    {
        OperationStop stopped = OPERATION_STOP.get();
        if (stopped == null || stopped.applicationId == null)
        {
            return null;
        }
        String separator = original.endsWith(".") || original.endsWith("!") //$NON-NLS-1$ //$NON-NLS-2$
            || original.endsWith("?") ? " " : ". "; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        return original + separator + THE_STANDALONE_SERVER + stopped.applicationId
            + "' was stopped for this operation and was left stopped instead of scheduling a " //$NON-NLS-1$
            + "second start because the original start may still be running."; //$NON-NLS-1$
    }

    /** Testable composition of the operation record, restore attempt, and exact message. */
    static String appendRestoration(String original, String launchConfigurationName,
        Restarter restarter)
    {
        return appendRestorationOutcome(original, launchConfigurationName,
            applicationId -> new RestorationStartOutcome(restarter.restore(applicationId), true));
    }

    /** Same composition while retaining whether the restoration start is still in flight. */
    static String appendRestorationOutcome(String original, String launchConfigurationName,
        RestorationRestarter restarter)
    {
        OperationStop stopped = OPERATION_STOP.get();
        if (stopped == null || stopped.applicationId == null)
        {
            return null;
        }
        String applicationId = stopped.applicationId;
        RestorationStartOutcome restoration = restarter.restore(applicationId);
        String restoreFailure = restoration.failure;
        String separator = sentenceSeparator(original);
        if (restoration.skippedMessage != null)
        {
            return original + separator + THE_STANDALONE_SERVER + applicationId + "' " //$NON-NLS-1$
                + restoration.skippedMessage;
        }
        if (restoreFailure == null)
        {
            return original + separator + THE_STANDALONE_SERVER + applicationId
                + "' was stopped for this operation and has been started again."; //$NON-NLS-1$
        }
        String reason = restoreFailure.trim();
        if (reason.endsWith(".")) //$NON-NLS-1$
        {
            reason = reason.substring(0, reason.length() - 1);
        }
        String name = launchConfigurationName == null || launchConfigurationName.isEmpty()
            ? applicationId : launchConfigurationName;
        if (!restoration.conclusive)
        {
            return original + separator + THE_STANDALONE_SERVER + applicationId
                + "' was stopped for this operation, but its restoration start did not finish " //$NON-NLS-1$
                + "conclusively: " + reason + ". " + inconclusiveStartGuidance(name); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return original + separator + THE_STANDALONE_SERVER + applicationId
            + "' was stopped for this operation and could NOT be started again: " //$NON-NLS-1$
            + reason + ". Start it with launch(launchConfigurationName='" + name + "')."; //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static String sentenceSeparator(String original)
    {
        return original.endsWith(".") || original.endsWith("!") //$NON-NLS-1$ //$NON-NLS-2$
            || original.endsWith("?") ? " " : ". "; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /** Starts the stopped server once and retains whether a failed start may still be running. */
    private static RestorationStartOutcome restoreStoppedServer(IProject project, String applicationId)
    {
        return restoreStoppedServer(project, applicationId, false).outcome;
    }

    /** Resolves every restoration prerequisite, optionally including its launch name, together. */
    private static RestorationAttempt restoreStoppedServer(IProject project, String applicationId,
        boolean resolveLaunchConfigurationName)
    {
        AtomicReference<String> launchConfigurationName = new AtomicReference<>(applicationId);
        return runRestorationAttempt(launchConfigurationName,
            () -> restoreStoppedServerAttempt(project, applicationId,
                resolveLaunchConfigurationName, launchConfigurationName));
    }

    /**
     * Keeps restoration scheduling trouble subordinate to the operation's original failure. An interrupted caller
     * restores too: the server was stopped for its operation.
     */
    static RestorationAttempt runRestorationAttempt(
        AtomicReference<String> launchConfigurationName, Supplier<RestorationAttempt> attempt)
    {
        try
        {
            return PendingInterrupt.setAside(attempt);
        }
        catch (Exception failure) // NOSONAR restoration must not hide the original failure
        {
            return new RestorationAttempt(launchConfigurationName.get(),
                new RestorationStartOutcome(PlatformFailures.describe(failure), true));
        }
    }

    /** Complete bounded preparation and separately bounded start for one restoration. */
    private static RestorationAttempt restoreStoppedServerAttempt(IProject project,
        String applicationId, boolean resolveLaunchConfigurationName,
        AtomicReference<String> launchConfigurationName)
    {
        AtomicReference<RestorationPreparation> prepared = new AtomicReference<>();
        AtomicReference<RestorationPreparationStage> stage =
            new AtomicReference<>(RestorationPreparationStage.PHASE);
        BoundedJob.Result bounded = BoundedJob.run(
            "Preparing standalone-server restoration: " + applicationId, //$NON-NLS-1$
            StandaloneServerSupport.SERVER_OPERATION_TIMEOUT_MS, monitor ->
                prepareRestoration(project, applicationId, resolveLaunchConfigurationName,
                    launchConfigurationName, stage, prepared, monitor));

        RestorationPreparation preparation = prepared.get();
        if (BoundedJob.isInconclusive(bounded.getOutcome()) && preparation != null
            && preparation.failure != null)
        {
            return new RestorationAttempt(launchConfigurationName.get(),
                new RestorationStartOutcome(preparation.failure, true));
        }
        if (!bounded.isSuccess())
        {
            String failure = preparationFailure(applicationId, bounded, stage);
            return new RestorationAttempt(launchConfigurationName.get(),
                new RestorationStartOutcome(failure, true));
        }
        if (preparation == null)
        {
            return new RestorationAttempt(launchConfigurationName.get(),
                new RestorationStartOutcome(
                    "the standalone-server restoration precondition phase produced no result", //$NON-NLS-1$
                    true));
        }
        if (preparation.failure != null)
        {
            return new RestorationAttempt(launchConfigurationName.get(),
                new RestorationStartOutcome(preparation.failure, true));
        }
        RestorationStartOutcome outcome = restoreIfStillUnownedClaimed(project,
            preparation.lookup.server(), applicationId,
            StandaloneServerSupport.SERVER_OPERATION_TIMEOUT_MS,
            remainingMs -> stopStaleServerGuarded(project, preparation.lookup.application(),
                applicationId, preparation.manager, remainingMs),
            (claim, remainingMs) -> startRestorationWithPortGuardOutcome(preparation.service,
                preparation.lookup.server(), applicationId, preparation.lookup.infobaseName(),
                preparation.lookup.serverName(), new StandaloneServerSupport.StartBounds(remainingMs,
                    StandaloneServerSupport.INCONCLUSIVE_START_GUARD_CAP_MS), claim));
        return new RestorationAttempt(launchConfigurationName.get(), outcome);
    }

    private static void prepareRestoration(IProject project, String applicationId,
        boolean resolveLaunchConfigurationName, AtomicReference<String> launchConfigurationName,
        AtomicReference<RestorationPreparationStage> stage, AtomicReference<RestorationPreparation> prepared,
        IProgressMonitor monitor) throws ApplicationException
    {
        if (project == null)
        {
            prepared.set(RestorationPreparation.failed("the project is unknown")); //$NON-NLS-1$
            return;
        }
        if (resolveLaunchConfigurationName)
        {
            stage.set(RestorationPreparationStage.LAUNCH_CONFIGURATION);
            try
            {
                launchConfigurationName.set(
                    standaloneLaunchConfigurationName(project, applicationId));
            }
            catch (Exception failure) // NOSONAR discovery must not prevent restoration
            {
                Log.error(
                    "Standalone server: cannot resolve its launch configuration", failure); //$NON-NLS-1$
            }
            if (monitor.isCanceled())
            {
                return;
            }
        }
        stage.set(RestorationPreparationStage.PHASE);
        IApplicationManager manager = applicationManager();
        if (monitor.isCanceled())
        {
            return;
        }
        if (manager == null)
        {
            prepared.set(RestorationPreparation.failed(
                THE_EDT_APPLICATION_MANAGER_IS));
            return;
        }
        stage.set(RestorationPreparationStage.APPLICATION);
        StandaloneServerSupport.ApplicationLookup lookup =
            StandaloneServerSupport.lookupApplication(manager, project, applicationId);
        if (monitor.isCanceled())
        {
            return;
        }
        prepared.set(resolveRestorationService(manager, lookup, stage));
    }

    private static RestorationPreparation resolveRestorationService(IApplicationManager manager,
        StandaloneServerSupport.ApplicationLookup lookup, AtomicReference<RestorationPreparationStage> stage)
    {
        IApplication application = lookup.application();
        if (application == null)
        {
            return RestorationPreparation.failed(
                "the application could not be resolved"); //$NON-NLS-1$
        }
        Object server = lookup.server();
        if (server == null)
        {
            return RestorationPreparation.failed(
                "the application's standalone server could not be resolved"); //$NON-NLS-1$
        }
        stage.set(RestorationPreparationStage.SERVICE);
        Object service = StandaloneServerSupport.acquireService();
        if (service == null)
        {
            return RestorationPreparation.failed(
                "the EDT standalone-server service is not available"); //$NON-NLS-1$
        }
        return RestorationPreparation.ready(manager, service, lookup);
    }

    private static String preparationFailure(String applicationId, BoundedJob.Result bounded,
        AtomicReference<RestorationPreparationStage> stage)
    {
        if (bounded.getFailure() != null
            && bounded.getOutcome() == BoundedJob.Outcome.COMPLETED)
        {
            return stage.get() == RestorationPreparationStage.APPLICATION
                ? "the application could not be resolved: " //$NON-NLS-1$
                    + PlatformFailures.describe(bounded.getFailure())
                : PlatformFailures.describe(bounded.getFailure());
        }
        if (stage.get() == RestorationPreparationStage.APPLICATION)
        {
            return StandaloneServerSupport.applicationLookupFailure(applicationId,
                StandaloneServerSupport.SERVER_OPERATION_TIMEOUT_MS, bounded);
        }
        String target;
        if (stage.get() == RestorationPreparationStage.SERVICE)
        {
            target = "the EDT standalone-server service lookup"; //$NON-NLS-1$
        }
        else if (stage.get() == RestorationPreparationStage.LAUNCH_CONFIGURATION)
        {
            target = "the standalone-server launch-configuration lookup"; //$NON-NLS-1$
        }
        else
        {
            target = "the standalone-server restoration precondition phase"; //$NON-NLS-1$
        }
        return StandaloneServerSupport.boundedPhaseFailure(target,
            StandaloneServerSupport.SERVER_OPERATION_TIMEOUT_MS, bounded);
    }

    /** Revalidates current ownership under the same guard used by the stale stop. */
    static RestorationStartOutcome restoreIfStillUnowned(IProject project, Object server,
        String applicationId, Supplier<RestorationStartOutcome> restarter)
    {
        return restoreIfStillUnowned(project, server, applicationId,
            StandaloneServerSupport.SERVER_OPERATION_TIMEOUT_MS, restarter);
    }

    /** Testable deadline form of the guarded ownership revalidation. */
    static RestorationStartOutcome restoreIfStillUnowned(IProject project, Object server,
        String applicationId, long timeoutMs, Supplier<RestorationStartOutcome> restarter)
    {
        return restoreIfStillUnownedClaimed(project, server, applicationId, timeoutMs,
            remainingMs -> stopStaleServerGuarded(project, null, applicationId,
                applicationManager(), remainingMs),
            (claim, remainingMs) -> restarter.get());
    }

    /** Test seam that exercises the real stale-stop machinery with already-resolved EDT objects. */
    static RestorationStartOutcome restoreIfStillUnowned(IProject project, IApplication application,
        Object server, String applicationId, IApplicationManager manager, long timeoutMs,
        Supplier<RestorationStartOutcome> restarter)
    {
        return restoreIfStillUnownedClaimed(project, server, applicationId, timeoutMs,
            remainingMs -> stopStaleServerGuarded(project, application, applicationId, manager,
                remainingMs),
            (claim, remainingMs) -> restarter.get());
    }

    /** Test seam exposing the actual allowances handed to normalization and restoration. */
    static RestorationStartOutcome restoreIfStillUnowned(IProject project, Object server,
        String applicationId, long timeoutMs, StaleStateNormalizer normalizer,
        TimedRestarter restarter)
    {
        return restoreIfStillUnownedClaimed(project, server, applicationId, timeoutMs, normalizer,
            (claim, remainingMs) -> restarter.restore(remainingMs));
    }

    /** Normalizes stale state, then claims and dispatches restoration under the remaining wait. */
    private static RestorationStartOutcome restoreIfStillUnownedClaimed(IProject project,
        Object server, String applicationId, long timeoutMs, StaleStateNormalizer normalizer,
        ClaimedRestarter restarter)
    {
        long deadline = recoveryDeadline(timeoutMs);
        RecoveryGuard guard = stopLockFor(project, applicationId);
        Acquisition acquisition = guard.lock.tryAcquire(timeoutMs, null);
        if (!acquisition.acquired())
        {
            return RestorationStartOutcome.skipped(
                NOT_RESTORED_BECAUSE + recoveryLockFailure(acquisition) + "."); //$NON-NLS-1$
        }
        try
        {
            RestorationStartOutcome refusal = restorationGuardRefusal(guard);
            if (refusal != null) { return refusal; }
            refusal = prepareRestoration(server, deadline, normalizer);
            if (refusal != null) { return refusal; }
            return claimAndRestore(guard, deadline, restarter);
        }
        finally
        {
            guard.lock.unlock();
        }
    }

    private static RestorationStartOutcome restorationGuardRefusal(RecoveryGuard guard)
    {
        if (guard.startClaim.get() != null)
        {
            return RestorationStartOutcome.skipped(
                "is claimed by another launch that has not started it yet, so restoration " //$NON-NLS-1$
                    + "was skipped."); //$NON-NLS-1$
        }
        StopInFlight stopping = guard.stopInFlight.get();
        if (stopping != null)
        {
            return RestorationStartOutcome.skipped(NOT_RESTORED_BECAUSE
                + stopInFlightDetail(stopping) + "."); //$NON-NLS-1$
        }
        if (guard.hold.get() != null)
        {
            return RestorationStartOutcome.skipped(NOT_RESTORED_BECAUSE
                + "standalone_server(action='stop') holds it stopped; start it with " //$NON-NLS-1$
                + "standalone_server(action='start')."); //$NON-NLS-1$
        }
        return null;
    }

    private static RestorationStartOutcome prepareRestoration(Object server, long deadline,
        StaleStateNormalizer normalizer)
    {
        Integer state = serverState(server);
        Boolean liveLaunch = hasLiveLaunch(server);
        RestorationStartOutcome refusal = restorationStateRefusal(state, liveLaunch);
        if (refusal != null) { return refusal; }
        boolean stale = state.intValue() == STATE_STARTED && Boolean.FALSE.equals(liveLaunch);
        if (stale)
        {
            refusal = normalizeForRestoration(deadline, normalizer);
            if (refusal != null) { return refusal; }
            state = serverState(server);
            liveLaunch = hasLiveLaunch(server);
            refusal = restorationStateRefusal(state, liveLaunch);
            if (refusal != null) { return refusal; }
        }
        if (state.intValue() != STATE_STOPPED)
        {
            if (stale)
            {
                return RestorationStartOutcome.skipped(
                    "was not restored because its stale state could not be normalized to " //$NON-NLS-1$
                        + "STOPPED; its current state is " + stateName(state.intValue()) + "."); //$NON-NLS-1$ //$NON-NLS-2$
            }
            return RestorationStartOutcome.skipped(
                "was not restored because its current state is " + stateName(state.intValue()) //$NON-NLS-1$
                    + ", not STOPPED."); //$NON-NLS-1$
        }
        if (liveLaunch == null)
        {
            return RestorationStartOutcome.skipped(
                "was not restored because its owning launch could not be confirmed."); //$NON-NLS-1$
        }
        return null;
    }

    private static RestorationStartOutcome restorationStateRefusal(Integer state, Boolean liveLaunch)
    {
        if (Boolean.TRUE.equals(liveLaunch))
        {
            return RestorationStartOutcome.skipped(
                "is already running under another launch, so restoration was skipped."); //$NON-NLS-1$
        }
        if (state == null)
        {
            return RestorationStartOutcome.skipped(
                "was not restored because its current state could not be confirmed."); //$NON-NLS-1$
        }
        return null;
    }

    private static RestorationStartOutcome normalizeForRestoration(long deadline, StaleStateNormalizer normalizer)
    {
        long remainingMs = remainingRecoveryTimeMs(deadline);
        if (remainingMs <= 0L)
        {
            return RestorationStartOutcome.skipped(
                "was not restored because its stale state could not be normalized before " //$NON-NLS-1$
                    + "the operation deadline."); //$NON-NLS-1$
        }
        // Re-entry stays on this thread. The reused stop's bounded Job executes only EDT
        // cleanup; it never waits on the recovery lock held here. Give it the full
        // remainder so a stop that fits the caller's deadline can confirm STOPPED.
        Recovery normalization = normalizer.normalize(remainingMs);
        if (!normalization.recovered())
        {
            return RestorationStartOutcome.skipped(
                "was not restored because its stale state could not be normalized to " //$NON-NLS-1$
                    + "STOPPED: " + normalization.detail() + "."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return null;
    }

    private static RestorationStartOutcome claimAndRestore(RecoveryGuard guard, long deadline,
        ClaimedRestarter restarter)
    {
        long remainingMs = remainingRecoveryTimeMs(deadline);
        if (remainingMs < MIN_RESTORATION_START_WAIT_MS)
        {
            return RestorationStartOutcome.skipped(
                "was stopped for this operation and was left stopped because too little " //$NON-NLS-1$
                    + "time remained to observe a restoration start. Start it again with " //$NON-NLS-1$
                    + "the launch tool."); //$NON-NLS-1$
        }
        // The guarded start gets only this remainder; an inconclusive start retains the
        // claim through cleanup.
        StartClaim claim = new StartClaim(guard);
        guard.startClaim.set(claim);
        try
        {
            return restarter.restore(claim, remainingMs);
        }
        finally
        {
            claim.closeIfNotHandedOff();
        }
    }

    /** Starts a restoration while refusing any port rewrite and retaining its specific failure. */
    static String startRestorationWithPortGuard(Object service, Object server, String applicationId,
        String infobaseName, String serverName)
    {
        return startRestorationWithPortGuardOutcome(service, server, applicationId, infobaseName,
            serverName).failure;
    }

    /** Testable deadline form of the real guarded restoration path. */
    static String startRestorationWithPortGuard(Object service, Object server, String applicationId,
        String infobaseName, String serverName, long timeoutMs, long cleanupCapMs)
    {
        return startRestorationWithPortGuardOutcome(service, server, applicationId, infobaseName,
            serverName, new StandaloneServerSupport.StartBounds(timeoutMs, cleanupCapMs), null).failure;
    }

    /** Same guarded restoration while preserving whether its start is still in flight. */
    private static RestorationStartOutcome startRestorationWithPortGuardOutcome(Object service,
        Object server, String applicationId, String infobaseName, String serverName)
    {
        return startRestorationWithPortGuardOutcome(service, server, applicationId, infobaseName,
            serverName, new StandaloneServerSupport.StartBounds(StandaloneServerSupport.SERVER_OPERATION_TIMEOUT_MS,
                StandaloneServerSupport.INCONCLUSIVE_START_GUARD_CAP_MS), null);
    }

    /** Runs restoration through the same bounded, composite-guard helper as the direct start. */
    private static RestorationStartOutcome startRestorationWithPortGuardOutcome(Object service,
        Object server, String applicationId, String infobaseName, String serverName,
        StandaloneServerSupport.StartBounds bounds, StartClaim startClaim)
    {
        StandaloneServerPortConflictPolicy portPolicy = StandaloneServerPortConflictPolicy.CANCEL;
        Runnable claimCleanup = startClaim == null ? null : startClaim::close;
        Runnable claimHandoff = startClaim == null ? null : startClaim::handoff;
        StandaloneServerSupport.GuardedStartResult result =
            StandaloneServerSupport.startServerGuarded(service, server,
                "Restoring standalone server: " + applicationId, ILaunchManager.DEBUG_MODE, //$NON-NLS-1$
                new StandaloneServerSupport.ConflictGuard(infobaseName, serverName, portPolicy), bounds,
                new StandaloneServerSupport.OperationClaim(claimCleanup, claimHandoff));
        return new RestorationStartOutcome(result.failure(), result.conclusive());
    }

    /** Failure plus whether the underlying restoration start has definitely ended. */
    static final class RestorationStartOutcome
    {
        private final String failure;
        private final boolean conclusive;
        private final String skippedMessage;

        RestorationStartOutcome(String failure, boolean conclusive)
        {
            this(failure, conclusive, null);
        }

        private RestorationStartOutcome(String failure, boolean conclusive, String skippedMessage)
        {
            this.failure = failure;
            this.conclusive = conclusive;
            this.skippedMessage = skippedMessage;
        }

        static RestorationStartOutcome skipped(String message)
        {
            return new RestorationStartOutcome(null, true, message);
        }
    }


    /** Step active when a bounded restoration preparation stops answering. */
    private enum RestorationPreparationStage
    {
        PHASE,
        LAUNCH_CONFIGURATION,
        APPLICATION,
        SERVICE
    }

    /** Name resolved under the preparation deadline plus the separately bounded start outcome. */
    static final class RestorationAttempt
    {
        final String launchConfigurationName;
        final RestorationStartOutcome outcome;

        RestorationAttempt(String launchConfigurationName, RestorationStartOutcome outcome)
        {
            this.launchConfigurationName = launchConfigurationName;
            this.outcome = outcome;
        }
    }

    /** Values resolved together before the separately bounded restoration start. */
    private static final class RestorationPreparation
    {
        private final IApplicationManager manager;
        private final Object service;
        private final StandaloneServerSupport.ApplicationLookup lookup;
        private final String failure;

        private RestorationPreparation(IApplicationManager manager, Object service,
            StandaloneServerSupport.ApplicationLookup lookup, String failure)
        {
            this.manager = manager;
            this.service = service;
            this.lookup = lookup;
            this.failure = failure;
        }

        static RestorationPreparation ready(IApplicationManager manager, Object service,
            StandaloneServerSupport.ApplicationLookup lookup)
        {
            return new RestorationPreparation(manager, service, lookup, null);
        }

        static RestorationPreparation failed(String failure)
        {
            return new RestorationPreparation(null, null, null, failure);
        }
    }

    /** Finds the standalone configuration that addresses this project application. */
    private static String standaloneLaunchConfigurationName(IProject project, String applicationId)
    {
        if (project == null || applicationId == null)
        {
            return applicationId;
        }
        ILaunchManager launchManager = LaunchConfigUtils.getLaunchManager();
        if (launchManager == null)
        {
            return applicationId;
        }
        ILaunchConfigurationType type = launchManager.getLaunchConfigurationType(
            LaunchConfigUtils.STANDALONE_SERVER_LAUNCH_CONFIG_TYPE_ID);
        if (type == null)
        {
            return applicationId;
        }
        ILaunchConfiguration exact = LaunchConfigUtils.findLaunchConfig(launchManager, type,
            project.getName(), applicationId);
        if (exact != null)
        {
            return exact.getName();
        }
        return delegatedConfigurationName(project, applicationId, launchManager, type);
    }

    private static String delegatedConfigurationName(IProject project, String applicationId,
        ILaunchManager launchManager, ILaunchConfigurationType type)
    {
        try
        {
            for (ILaunchConfiguration config : launchManager.getLaunchConfigurations(type))
            {
                String projectName = LaunchConfigUtils.readAttribute(config,
                    LaunchConfigUtils.ATTR_PROJECT_NAME, ""); //$NON-NLS-1$
                if (project.getName().equals(projectName)
                    && applicationId.equals(
                        LaunchApplications.resolveDelegateApplicationId(config, projectName)))
                {
                    return config.getName();
                }
            }
        }
        catch (CoreException e)
        {
            Log.error("Standalone server: cannot find its launch configuration", e); //$NON-NLS-1$
        }
        return applicationId;
    }

    /** One operation's successfully stopped application. */
    private static final class OperationStop
    {
        String applicationId;
    }

    /** Normalizes one stale STARTED/no-live-launch tuple inside the remaining deadline. */
    @FunctionalInterface
    interface StaleStateNormalizer
    {
        Recovery normalize(long timeoutMs);
    }

    /** Starts restoration with the portion of the shared deadline still available. */
    @FunctionalInterface
    interface TimedRestarter
    {
        RestorationStartOutcome restore(long timeoutMs);
    }

    /** Starts restoration while owning its persistent claim and remaining deadline. */
    @FunctionalInterface
    private interface ClaimedRestarter
    {
        RestorationStartOutcome restore(StartClaim claim, long timeoutMs);
    }

    /** Performs one conclusive restoration; {@code null} means it succeeded. */
    @FunctionalInterface
    interface Restarter
    {
        String restore(String applicationId);
    }

    /** Performs one restoration while preserving whether a failed start is still in flight. */
    @FunctionalInterface
    interface RestorationRestarter
    {
        RestorationStartOutcome restore(String applicationId);
    }
}
