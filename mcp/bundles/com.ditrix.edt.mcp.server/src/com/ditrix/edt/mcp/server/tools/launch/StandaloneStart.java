/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.launch;

import java.util.function.Supplier;

import org.eclipse.core.resources.IProject;

import com.ditrix.edt.mcp.server.utils.PlatformFailures;
import com.ditrix.edt.mcp.server.utils.StandaloneServerPortConflictPolicy;
import com.ditrix.edt.mcp.server.utils.StandaloneServerStateRecovery;
import com.ditrix.edt.mcp.server.utils.StandaloneServerSupport;
import com.ditrix.edt.mcp.server.tools.launch.StandaloneStartResult.RestorationAppender;

/** Starts the server and handles inconclusive outcomes. */
final class StandaloneStart
{
    private StandaloneStart() { }

    /** Bounded standalone-start outcome plus the known or possible port-configuration mutation. */
    static record StartOutcome(String failure, boolean conclusive, boolean portsReassigned,
        boolean portReassignmentOutcomeUnknown)
    {
        StartOutcome(String failure, boolean conclusive, boolean portsReassigned)
        {
            this(failure, conclusive, portsReassigned, false);
        }
    }

    /** Restores a stale server stopped by this call only after a conclusive direct-start failure. */
    static StartOutcome startStandaloneServerGuarded(String configName, IProject project,
        Runnable preflight, Supplier<StartOutcome> starter)
    {
        return startStandaloneServerGuarded(configName, project, preflight, starter,
            StandaloneServerStateRecovery::appendRestoration);
    }

    /** Same guarded start with an observable restoration seam. */
    static StartOutcome startStandaloneServerGuarded(String configName, IProject project,
        Runnable preflight, Supplier<StartOutcome> starter, RestorationAppender restorer)
    {
        StandaloneServerStateRecovery.beginOperation();
        try
        {
            try
            {
                preflight.run();
            }
            catch (RuntimeException e)
            {
                return finishConclusiveStandaloneFailure(configName, project,
                    PlatformFailures.describe(e), false, false, false, restorer);
            }
            StartOutcome outcome;
            try
            {
                outcome = starter.get();
            }
            catch (RuntimeException e)
            {
                return finishConclusiveStandaloneFailure(configName, project,
                    PlatformFailures.describe(e), true, false, false, restorer);
            }
            if (outcome == null)
            {
                return finishConclusiveStandaloneFailure(configName, project,
                    "the standalone-server start produced no result", true, false, false, //$NON-NLS-1$
                    restorer);
            }
            if (outcome.failure() == null)
            {
                return outcome;
            }
            if (!outcome.conclusive())
            {
                String notice = StandaloneServerStateRecovery.appendInconclusiveStartNotice(outcome.failure());
                return new StartOutcome(StandaloneStartResult.standaloneInconclusiveAttemptError(configName,
                    notice == null ? outcome.failure() : notice), false,
                    outcome.portsReassigned(), outcome.portReassignmentOutcomeUnknown());
            }
            return finishConclusiveStandaloneFailure(configName, project, outcome.failure(), true,
                outcome.portsReassigned(), outcome.portReassignmentOutcomeUnknown(), restorer);
        }
        finally
        {
            StandaloneServerStateRecovery.endOperation();
        }
    }

    /** Attempts restoration before one conclusive failure leaves the stop-record scope. */
    private static StartOutcome finishConclusiveStandaloneFailure(String configName,
        IProject project, String failure, boolean startAttempted, boolean portsReassigned,
        boolean portReassignmentOutcomeUnknown, RestorationAppender restorer)
    {
        String restored = restorer.append(failure, project, configName);
        String reason = restored == null ? failure : restored;
        String reported = startAttempted ? StandaloneStartResult.standaloneAttemptError(configName, reason)
            : StandaloneStartResult.standalonePreconditionError(configName, reason);
        return new StartOutcome(reported, true, portsReassigned,
            portReassignmentOutcomeUnknown);
    }

    /**
     * What EDT's standalone-server service starts: the service, its server and the server's infobase and name.
     *
     * @param service the EDT standalone-server service
     * @param server the server the service starts
     * @param infobaseName the server's infobase name
     * @param serverName the server's name
     */
    record StartTarget(Object service, Object server, String infobaseName, String serverName)
    {
    }

    /** Arms the targeted port-conflict answer while the bounded service start is running. */
    static StartOutcome startStandaloneServerWithPolicy(Object service, Object server, String configName,
        String launchMode, String infobaseName, String serverName,
        StandaloneServerPortConflictPolicy portPolicy)
    {
        return startStandaloneServerWithPolicy(new StartTarget(service, server, infobaseName, serverName),
            configName, launchMode, portPolicy, StandaloneServerSupport.SERVER_OPERATION_TIMEOUT_MS,
            StandaloneServerSupport.INCONCLUSIVE_START_GUARD_CAP_MS);
    }

    /** Production start that hands its preparation claim to the underlying Job lifecycle. */
    static StartOutcome startStandaloneServerWithPolicy(StartTarget target, String configName, String launchMode,
        StandaloneServerPortConflictPolicy portPolicy, StandaloneServerStateRecovery.StartClaim startClaim)
    {
        return startStandaloneServerWithPolicy(target, configName, launchMode, portPolicy,
            StandaloneServerSupport.SERVER_OPERATION_TIMEOUT_MS,
            StandaloneServerSupport.INCONCLUSIVE_START_GUARD_CAP_MS, startClaim);
    }

    /** Testable deadline form retaining both unattended-start guards under the same cleanup. */
    static StartOutcome startStandaloneServerWithPolicy(StartTarget target, String configName, String launchMode,
        StandaloneServerPortConflictPolicy portPolicy, long timeoutMs, long cleanupCapMs)
    {
        return startStandaloneServerWithPolicy(target, configName, launchMode, portPolicy, timeoutMs, cleanupCapMs,
            null);
    }

    /** Same deadline form with an optional start claim sharing the deferred cleanup. */
    static StartOutcome startStandaloneServerWithPolicy(StartTarget target, String configName, String launchMode,
        StandaloneServerPortConflictPolicy portPolicy, long timeoutMs, long cleanupCapMs,
        StandaloneServerStateRecovery.StartClaim startClaim)
    {
        Runnable claimCleanup = startClaim == null ? null : startClaim::close;
        Runnable claimHandoff = startClaim == null ? null : startClaim::handoff;
        StandaloneServerSupport.GuardedStartResult result;
        try
        {
            result = StandaloneServerSupport.startServerGuarded(target.service(), target.server(),
                "Starting standalone server: " + configName, launchMode, //$NON-NLS-1$
                new StandaloneServerSupport.ConflictGuard(target.infobaseName(), target.serverName(), portPolicy),
                new StandaloneServerSupport.StartBounds(timeoutMs, cleanupCapMs),
                new StandaloneServerSupport.OperationClaim(claimCleanup, claimHandoff));
        }
        catch (RuntimeException | Error failure) // NOSONAR undo the partial start, then rethrow the same failure
        {
            if (startClaim != null)
            {
                startClaim.close();
            }
            throw failure;
        }
        String failure = result.failure();
        if (result.portReassignmentOutcomeUnknown())
        {
            failure = StandaloneStartResult.appendPossiblePortReassignmentNotice(failure);
        }
        return new StartOutcome(failure, result.conclusive(), result.portsReassigned(),
            result.portReassignmentOutcomeUnknown());
    }
}
