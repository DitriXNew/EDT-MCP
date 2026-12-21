/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.launch;

import com.ditrix.edt.mcp.server.utils.LaunchApplications;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.ILaunchManager;

import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.BoundedJob;
import com.ditrix.edt.mcp.server.utils.DebugServerTargetSupport;
import com.ditrix.edt.mcp.server.utils.LaunchLifecycleUtils;
import com.ditrix.edt.mcp.server.utils.LaunchLifecycleUtils.LaunchOperation;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.utils.StandaloneServerPortConflictPolicy;
import com.ditrix.edt.mcp.server.utils.StandaloneServerStateRecovery;
import com.ditrix.edt.mcp.server.utils.StandaloneServerSupport;
import com.e1c.g5.dt.applications.ApplicationException;
import com.e1c.g5.dt.applications.IApplicationManager;
import com.ditrix.edt.mcp.server.tools.launch.StandaloneLaunchPublication.PreparationPublicationLock;
import com.ditrix.edt.mcp.server.tools.launch.StandaloneStart.StartOutcome;

/** Prepares and starts a named standalone server. */
final class StandaloneLaunch
{
    private StandaloneLaunch() { }

    /** Starts a standalone server through its self-contained EDT service operation. */
    static String launchStandaloneServer(ILaunchConfiguration config, String configName,
        String typeId, String projectName, StandaloneServerPortConflictPolicy portPolicy)
    {
        StandalonePreparation preparation = null;
        LaunchOperation operation = null;
        try
        {
            preparation = prepareStandaloneLaunch(config, configName, projectName, portPolicy,
                StandaloneServerSupport.SERVER_OPERATION_TIMEOUT_MS);
            StandalonePreparation preparedLaunch = preparation;
            if (preparedLaunch.failure != null)
            {
                return StandaloneStartResult.standalonePreconditionError(configName, preparedLaunch.failure);
            }
            operation = LaunchLifecycleUtils.tryLaunchOperation(projectName, preparedLaunch.applicationId);
            if (operation.error() != null)
            {
                return ToolResult.error(operation.error()).toJson();
            }
            StartOutcome start = StandaloneStart.startStandaloneServerGuarded(configName, preparedLaunch.project,
                () -> preparedLaunch.applyPreflight(
                    StandaloneServerStateRecovery::retainPreparedStop),
                () -> StandaloneStart.startStandaloneServerWithPolicy(new StandaloneStart.StartTarget(
                    preparedLaunch.service, preparedLaunch.lookup.server(), preparedLaunch.lookup.infobaseName(),
                    preparedLaunch.lookup.serverName()), configName,
                    // EDT ignores this argument and always starts standalone servers in debug.
                    ILaunchManager.DEBUG_MODE, preparedLaunch.portPolicy, preparedLaunch.startClaim));
            if (start.failure() != null)
            {
                return StandaloneStartResult.standaloneStartFailure(start.failure(), start.portsReassigned(),
                    start.portReassignmentOutcomeUnknown());
            }
            return StandaloneStartResult.standaloneStartSuccess(configName, typeId, projectName,
                preparedLaunch.applicationId, start.portsReassigned());
        }
        finally
        {
            if (preparation != null && preparation.startClaim != null)
            {
                preparation.startClaim.closeIfNotHandedOff();
            }
            if (operation != null) { operation.close(); }
        }
    }

    /** Resolves every standalone start prerequisite under one caller deadline. */
    private static StandalonePreparation prepareStandaloneLaunch(ILaunchConfiguration config,
        String configName, String projectName, StandaloneServerPortConflictPolicy requestedPortPolicy,
        long timeoutMs)
    {
        StandalonePreparationTask task = new StandalonePreparationTask(config, projectName, requestedPortPolicy);
        return task.prepare(configName, timeoutMs);
    }

    /** The worker and the waiting caller share only this attempt's progress and publication state. */
    private static final class StandalonePreparationTask
    {
        private final ILaunchConfiguration config;
        private final String projectName;
        private final StandaloneServerPortConflictPolicy requestedPortPolicy;
        private final AtomicReference<StandalonePreparation> prepared = new AtomicReference<>();
        private final AtomicReference<StandalonePreparationStage> stage =
            new AtomicReference<>(StandalonePreparationStage.PROJECT);
        private final AtomicReference<IProject> resolvedProject = new AtomicReference<>();
        private final AtomicReference<String> applicationId = new AtomicReference<>();
        private final AtomicBoolean staleServerStopped = new AtomicBoolean();
        private final PreparationPublicationLock publicationLock = new PreparationPublicationLock();
        private final AtomicBoolean acceptingPreparation = new AtomicBoolean(true);

        private void publish(StandalonePreparation candidate)
        {
            StandaloneLaunchPublication.publishStandalonePreparation(prepared, publicationLock, acceptingPreparation, candidate);
        }

        StandalonePreparationTask(ILaunchConfiguration config, String projectName,
            StandaloneServerPortConflictPolicy requestedPortPolicy)
        {
            this.config = config;
            this.projectName = projectName;
            this.requestedPortPolicy = requestedPortPolicy;
        }

        StandalonePreparation prepare(String configName, long timeoutMs)
        {
            BoundedJob.Result bounded;
            try
            {
                bounded = StandaloneLaunchPublication.runStandalonePreparationBounded(configName, timeoutMs, this::resolve);
            }
            catch (RuntimeException | Error failure) // NOSONAR undo the partial launch, then rethrow the same failure
            {
                StandalonePreparation abandoned = StandaloneLaunchPublication.closeStandalonePreparationPublication(prepared,
                    publicationLock, acceptingPreparation);
                if (abandoned != null)
                {
                    abandoned.releaseUnstartedClaim();
                }
                throw failure;
            }

            StandalonePreparation published = StandaloneLaunchPublication.closeStandalonePreparationPublication(prepared,
                publicationLock, acceptingPreparation);
            return finish(published, bounded, configName, timeoutMs);
        }

        private StandalonePreparation finish(StandalonePreparation published, BoundedJob.Result bounded,
            String configName, long timeoutMs)
        {
            StandalonePreparation accepted = StandaloneLaunchPublication.acceptPublishedStandalonePreparation(published, bounded);
            String resolvedId = applicationId.get();
            if (accepted != null)
            {
                return StandaloneLaunchPublication.preserveCompletedStaleStop(accepted, resolvedProject.get(), resolvedId,
                    staleServerStopped.get());
            }
            if (published != null)
            {
                published.releaseUnstartedClaim();
            }
            if (bounded.isSuccess())
            {
                return StandaloneLaunchPublication.standalonePreparationFailure(resolvedProject.get(), resolvedId,
                    staleServerStopped.get(),
                    "the standalone-server precondition phase produced no result"); //$NON-NLS-1$
            }
            if (bounded.getFailure() != null
                && bounded.getOutcome() == BoundedJob.Outcome.COMPLETED)
            {
                return completedFailure(bounded, resolvedId);
            }
            return StandaloneLaunchPublication.finishIncompleteStandalonePreparation(
                new StandaloneLaunchPublication.PreparationProgress(resolvedProject.get(), resolvedId,
                    staleServerStopped.get(), stage.get()), configName, projectName, timeoutMs, bounded);
        }

        private StandalonePreparation completedFailure(BoundedJob.Result bounded, String resolvedId)
        {
            if (staleServerStopped.get() && resolvedId != null)
            {
                return StandalonePreparation.preflightFailed(resolvedProject.get(), resolvedId,
                    PlatformFailures.describe(bounded.getFailure()), true);
            }
            if (stage.get() == StandalonePreparationStage.APPLICATION)
            {
                return StandalonePreparation.failed("the application could not be resolved: " //$NON-NLS-1$
                    + PlatformFailures.describe(bounded.getFailure()));
            }
            if (bounded.getFailure() instanceof RuntimeException)
            {
                throw (RuntimeException)bounded.getFailure();
            }
            return StandalonePreparation.failed(PlatformFailures.describe(bounded.getFailure()));
        }

        private void resolve(IProgressMonitor monitor)
        {
            ProjectContext context = ProjectContext.of(projectName);
            String projectError = ApplicationLaunch.launchProjectError(context, projectName);
            if (projectError != null)
            {
                publish(StandalonePreparation.failed(projectError));
                return;
            }
            resolvedProject.set(context.project());
            if (monitor.isCanceled())
            {
                return;
            }

            stage.set(StandalonePreparationStage.APPLICATION_MANAGER);
            EdtAccess.Applications activator = EdtAccess.applications();
            IApplicationManager manager =
                activator == null ? null : activator.getApplicationManager();
            if (monitor.isCanceled())
            {
                return;
            }
            stage.set(StandalonePreparationStage.DELEGATE_APPLICATION);
            String resolvedId = LaunchApplications.resolveDelegateApplicationId(config,
                context.project(), manager);
            applicationId.set(resolvedId);
            if (monitor.isCanceled())
            {
                return;
            }
            if (resolvedId == null || resolvedId.isEmpty())
            {
                publish(StandalonePreparation.failed(
                    "the configuration's application could not be resolved")); //$NON-NLS-1$
                return;
            }
            if (manager == null)
            {
                publish(StandalonePreparation.failed(
                    "the EDT application manager is not available")); //$NON-NLS-1$
                return;
            }

            prepareApplication(context, manager, resolvedId, monitor);
        }

        private void prepareApplication(ProjectContext context, IApplicationManager manager,
            String resolvedId, IProgressMonitor monitor)
        {
            try (LaunchOperation operation = LaunchLifecycleUtils.tryLaunchOperation(projectName, resolvedId))
            {
                if (operation.error() != null)
                {
                    publish(StandalonePreparation.failed(operation.error()));
                    return;
                }
                stage.set(StandalonePreparationStage.APPLICATION);
                StandaloneServerSupport.ApplicationLookup lookup =
                    StandaloneServerSupport.lookupApplication(manager, context.project(), resolvedId);
                if (monitor.isCanceled())
                {
                    return;
                }
                if (lookup.application() == null)
                {
                    publish(StandalonePreparation.failed("application '" + resolvedId //$NON-NLS-1$
                        + "' was not found in project " + projectName)); //$NON-NLS-1$
                    return;
                }

                prepareServer(context, manager, resolvedId, monitor, lookup);
            }
        }

        private void prepareServer(ProjectContext context, IApplicationManager manager,
            String resolvedId, IProgressMonitor monitor, StandaloneServerSupport.ApplicationLookup lookup)
        {
            stage.set(StandalonePreparationStage.SERVICE);
            Object service = StandaloneServerSupport.acquireService();
            if (monitor.isCanceled())
            {
                return;
            }
            if (service == null)
            {
                publish(StandalonePreparation.failed(
                    "the EDT standalone-server service is not available")); //$NON-NLS-1$
                return;
            }
            if (lookup.server() == null)
            {
                publish(StandalonePreparation.failed(
                    "the application's standalone server could not be resolved")); //$NON-NLS-1$
                return;
            }

            stage.set(StandalonePreparationStage.STALE_PREFLIGHT);
            StandaloneServerStateRecovery.StartClaim startClaim;
            try
            {
                StandaloneServerStateRecovery.ensureStartableWithinBound(context.project(),
                    lookup.application(), lookup.server(), resolvedId, manager, monitor,
                    new StandaloneServerStateRecovery.StaleStopHooks(
                        () -> stage.set(StandalonePreparationStage.STALE_STOP),
                        () -> staleServerStopped.set(true)));
                stage.set(StandalonePreparationStage.START_CLAIM);
                startClaim = StandaloneServerStateRecovery.claimStartWithinBound(
                    context.project(), resolvedId, lookup.server(), monitor);
            }
            catch (ApplicationException failure)
            {
                publish(StandalonePreparation.preflightFailed(context.project(), resolvedId,
                    failure.getMessage(), staleServerStopped.get()));
                return;
            }
            if (startClaim == null)
            {
                String failure = "the standalone server could not be claimed before starting; " //$NON-NLS-1$
                    + "another start may already own it or its ownership could not be confirmed"; //$NON-NLS-1$
                publish(staleServerStopped.get()
                    ? StandalonePreparation.preflightFailed(context.project(), resolvedId,
                        failure, true)
                    : StandalonePreparation.failed(failure));
                return;
            }
            StandaloneServerPortConflictPolicy effectivePortPolicy =
                DebugServerTargetSupport.isServerApplicationId(resolvedId)
                    ? requestedPortPolicy : null;
            publish(StandalonePreparation.ready(context.project(), resolvedId, lookup,
                service, effectivePortPolicy, staleServerStopped.get(), startClaim));
        }
    }

    /** Names the precondition call that owned the shared deadline when it elapsed. */
    static String standalonePreparationTarget(StandalonePreparationStage stage,
        String configName, String projectName, String applicationId)
    {
        switch (stage)
        {
        case PROJECT:
            return "the standalone-server project precondition for project '" //$NON-NLS-1$
                + projectName + "'"; //$NON-NLS-1$
        case APPLICATION_MANAGER:
            return "the EDT application-manager lookup"; //$NON-NLS-1$
        case DELEGATE_APPLICATION:
            return "the EDT delegate-application resolution for launch configuration '" //$NON-NLS-1$
                + configName + "'"; //$NON-NLS-1$
        case SERVICE:
            return "the EDT standalone-server service lookup"; //$NON-NLS-1$
        case STALE_PREFLIGHT:
            return "the stale-server pre-flight for application '" + applicationId + "'"; //$NON-NLS-1$ //$NON-NLS-2$
        case START_CLAIM:
            return "the standalone-server start claim for application '" //$NON-NLS-1$
                + applicationId + "'"; //$NON-NLS-1$
        case STALE_STOP:
            return "the stale-server post-stop pre-flight for application '" //$NON-NLS-1$
                + applicationId + "'"; //$NON-NLS-1$
        case APPLICATION:
        default:
            return "the standalone-server precondition phase"; //$NON-NLS-1$
        }
    }

    /** Step active when the shared standalone-preparation deadline elapses. */
    enum StandalonePreparationStage
    {
        PROJECT,
        APPLICATION_MANAGER,
        DELEGATE_APPLICATION,
        APPLICATION,
        SERVICE,
        STALE_PREFLIGHT,
        STALE_STOP,
        START_CLAIM
    }

    /** Complete prerequisite snapshot handed to the separately bounded start. */
    static final class StandalonePreparation
    {
        private final IProject project;
        private final String applicationId;
        private final StandaloneServerSupport.ApplicationLookup lookup;
        private final Object service;
        private final StandaloneServerPortConflictPolicy portPolicy;
        final String failure;
        final String preflightFailure;
        private final boolean staleServerStopped;
        private final StandaloneServerStateRecovery.StartClaim startClaim;

        /** The resolved start services of a ready preparation; {@link #NONE} for a failed one. */
        private record StartServices(StandaloneServerSupport.ApplicationLookup lookup, Object service,
            StandaloneServerPortConflictPolicy portPolicy)
        {
            static final StartServices NONE = new StartServices(null, null, null);
        }

        private StandalonePreparation(IProject project, String applicationId, StartServices services,
            String failure, String preflightFailure, boolean staleServerStopped,
            StandaloneServerStateRecovery.StartClaim startClaim)
        {
            this.project = project;
            this.applicationId = applicationId;
            this.lookup = services.lookup();
            this.service = services.service();
            this.portPolicy = services.portPolicy();
            this.failure = failure;
            this.preflightFailure = preflightFailure;
            this.staleServerStopped = staleServerStopped;
            this.startClaim = startClaim;
        }

        static StandalonePreparation ready(IProject project, String applicationId,
            StandaloneServerSupport.ApplicationLookup lookup, Object service,
            StandaloneServerPortConflictPolicy portPolicy, boolean staleServerStopped)
        {
            return ready(project, applicationId, lookup, service, portPolicy, staleServerStopped,
                null);
        }

        static StandalonePreparation ready(IProject project, String applicationId,
            StandaloneServerSupport.ApplicationLookup lookup, Object service,
            StandaloneServerPortConflictPolicy portPolicy, boolean staleServerStopped,
            StandaloneServerStateRecovery.StartClaim startClaim)
        {
            return new StandalonePreparation(project, applicationId, new StartServices(lookup, service, portPolicy),
                null, null, staleServerStopped, startClaim);
        }

        static StandalonePreparation failed(String failure)
        {
            return new StandalonePreparation(null, null, StartServices.NONE, failure, null, false,
                null);
        }

        static StandalonePreparation preflightFailed(IProject project, String applicationId,
            String failure, boolean staleServerStopped)
        {
            return new StandalonePreparation(project, applicationId, StartServices.NONE, null,
                failure, staleServerStopped, null);
        }

        boolean hasFailure()
        {
            return failure != null || preflightFailure != null;
        }

        /** Transfers a completed stale stop before surfacing its pre-flight failure. */
        void applyPreflight(Consumer<String> stopRetainer)
        {
            if (staleServerStopped)
            {
                stopRetainer.accept(applicationId);
            }
            if (preflightFailure != null)
            {
                throw new ApplicationException(preflightFailure);
            }
        }

        void releaseUnstartedClaim()
        {
            if (startClaim != null)
            {
                startClaim.closeIfNotHandedOff();
            }
        }
    }
}
