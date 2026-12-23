/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.StandaloneServerRestoration.appendRestoration;
import static com.ditrix.edt.mcp.server.utils.StandaloneServerRestoration.beginOperation;
import static com.ditrix.edt.mcp.server.utils.StandaloneServerRestoration.endOperation;
import static com.ditrix.edt.mcp.server.utils.StandaloneServerStateRecovery.ABANDONED_LAUNCH_STATUS_CODE;
import static com.ditrix.edt.mcp.server.utils.StandaloneServerStateRecovery.applicationManager;
import static com.ditrix.edt.mcp.server.utils.StandaloneServerStateRecovery.ensureStartable;
import static com.ditrix.edt.mcp.server.utils.StandaloneServerStateRecovery.failureStatus;
import static com.ditrix.edt.mcp.server.utils.StandaloneServerStateRecovery.isAbandonedLaunch;
import static com.ditrix.edt.mcp.server.utils.StandaloneServerStateRecovery.refusalMessage;
import static com.ditrix.edt.mcp.server.utils.StandaloneServerStateRecovery.staleStateError;
import static com.ditrix.edt.mcp.server.utils.StandaloneServerStateRecovery.stopForRetry;
import static com.ditrix.edt.mcp.server.utils.StandaloneServerStateRecovery.stopServerForRefusal;

import java.util.function.Consumer;
import java.util.function.Supplier;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.ILaunchConfiguration;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.host.PluginContext;
import com.ditrix.edt.mcp.server.utils.StandaloneServerStateRecovery.Recovery;
import com.e1c.g5.dt.applications.ApplicationException;

/**
 * The launch path of {@link StandaloneServerStateRecovery}: one synchronous call of the launch delegate,
 * admitted as a publication, pre-flighted, and retried once after a stale-server stop.
 */
final class StandaloneServerLaunchRecovery
{
    private StandaloneServerLaunchRecovery()
    {
        // Utility class
    }

    /** {@link StandaloneServerStateRecovery#launchWithRecovery}: admits the launch and runs it with recovery. */
    static ILaunch launchWithRecovery(ILaunchConfiguration config, String mode,
        IProgressMonitor monitor, Supplier<String> abandonedMessage,
        Consumer<ILaunch> onLaunched) throws CoreException
    {
        Target target = resolveTarget(config);
        // EDT's launch delegate updates the infobase itself before it starts the client, so every launch is a
        // publication: admitted here, around the only call of the delegate, and held until that call returns.
        // Keyed by the name the configuration states, so it holds whether or not the project resolves.
        try (PublicationAdmission.Publication publication = PublicationAdmission.shared().admitReading(
            () -> PublicationScope.ofName(target.projectName), "the launch of '" + config.getName() + "'")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            if (!publication.admitted())
            {
                throw new CoreException(new Status(IStatus.ERROR, PluginContext.PLUGIN_ID,
                    PublicationAdmission.refusal(publication.reservedBy(), target.projectName)
                        + " Nothing was launched.")); //$NON-NLS-1$
            }
            return launchAdmitted(new LaunchCall(config, mode, monitor, abandonedMessage, onLaunched), target);
        }
    }

    /** One synchronous call of the launch delegate, as the caller asked for it. */
    private record LaunchCall(ILaunchConfiguration config, String mode, IProgressMonitor monitor,
        Supplier<String> abandonedMessage, Consumer<ILaunch> onLaunched)
    {
    }

    private static ILaunch launchAdmitted(LaunchCall call, Target target) throws CoreException
    {
        beginOperation();
        try
        {
            return attemptLaunch(call, target);
        }
        catch (CoreException failure)
        {
            String restored = appendRestoration(PlatformFailures.describe(failure), target.project);
            if (restored == null)
            {
                throw failure;
            }
            throw new CoreException(failureStatus(restored, failure));
        }
        catch (RuntimeException failure)
        {
            String restored = appendRestoration(PlatformFailures.describe(failure), target.project);
            if (restored == null)
            {
                throw failure;
            }
            throw new CoreException(new Status(IStatus.ERROR, PluginContext.PLUGIN_ID, restored,
                failure));
        }
        finally
        {
            endOperation();
        }
    }

    /** A refusal permits one retry after a stale stop. A cancelled delegate never does. */
    private static ILaunch attemptLaunch(LaunchCall call, Target target) throws CoreException
    {
        try
        {
            ensureStartable(target.project, null, target.applicationId);
        }
        catch (ApplicationException abort)
        {
            // The launch path reports the pre-flight refusal in the same CoreException shape.
            throw new CoreException(
                new Status(IStatus.ERROR, PluginContext.PLUGIN_ID, abort.getMessage(), abort));
        }
        try
        {
            return launchOnce(call);
        }
        catch (CoreException | RuntimeException e)
        {
            if (e instanceof CoreException && isAbandonedLaunch((CoreException)e))
            {
                throw e;
            }
            String refusal = refusalMessage(e);
            if (refusal == null)
            {
                throw e;
            }
            return relaunchAfterStop(call, e, refusal, target);
        }
    }

    /** Runs one synchronous delegate call and rejects only a cancellation attributable to it. */
    private static ILaunch launchOnce(LaunchCall call) throws CoreException
    {
        AttributableCancel attributable = new AttributableCancel(call.monitor());
        ILaunch launch = call.config().launch(call.mode(), attributable);
        if (call.onLaunched() != null)
        {
            call.onLaunched().accept(launch);
        }
        if (attributable.wasCanceledByLaunchingThread())
        {
            String message = call.abandonedMessage() == null ? null : call.abandonedMessage().get();
            if (message == null || message.isEmpty())
            {
                message = "The launch delegate cancelled the launch."; //$NON-NLS-1$
            }
            throw new CoreException(new Status(IStatus.ERROR, PluginContext.PLUGIN_ID,
                ABANDONED_LAUNCH_STATUS_CODE, message, null));
        }
        return launch;
    }

    /**
     * Stops the stale server and starts the launch again, once.
     *
     * @param call the launch configuration, mode, progress monitor and abandonment handling
     * @param failure the refused first attempt
     * @param refusal EDT's refusal message
     * @param target the launch's project and application id, resolved once by
     *     {@link #resolveTarget(ILaunchConfiguration)} before the first attempt
     * @return the launch started by the retry
     * @throws CoreException when the server could not be stopped or the retry failed too
     */
    private static ILaunch relaunchAfterStop(LaunchCall call, Exception failure, String refusal,
        Target target) throws CoreException
    {
        String applicationId = target.applicationId;
        IProject project = target.project;
        Recovery recovery;
        try
        {
            recovery = stopForRetry(project, applicationId,
                () -> stopServerForRefusal(project, null, applicationId, applicationManager(),
                    refusal));
        }
        catch (ApplicationException held)
        {
            // Same CoreException shape as the pre-flight's refusal in launchWithRecovery.
            throw new CoreException(
                new Status(IStatus.ERROR, PluginContext.PLUGIN_ID, held.getMessage(), held));
        }
        if (!recovery.recovered())
        {
            throw new CoreException(new Status(IStatus.ERROR, PluginContext.PLUGIN_ID,
                staleStateError(applicationId, refusal, recovery, null), failure));
        }
        try
        {
            return launchOnce(call);
        }
        catch (CoreException | RuntimeException retry)
        {
            String message = staleStateError(applicationId, refusal, recovery,
                PlatformFailures.describe(retry));
            throw new CoreException(failureStatus(message, retry));
        }
    }

    /** The project and application id a launch configuration targets. */
    private static final class Target
    {
        /** The launch's project, or {@code null} when it is unknown or not open. */
        final IProject project;
        /** The project name the configuration states, or {@code null} when it could not be read. */
        final String projectName;
        /** The delegate-resolved application id, or {@code null} when it could not be read. */
        final String applicationId;

        Target(IProject project, String projectName, String applicationId)
        {
            this.project = project;
            this.projectName = projectName;
            this.applicationId = applicationId;
        }
    }

    /**
     * The project and application a launch configuration targets, read ONCE per launch and shared
     * by the pre-flight and the recovery (both need exactly this pair, and the recovery must not
     * re-read a configuration whose launch has already failed).
     *
     * @param config the launch configuration (never {@code null})
     * @return the target, never {@code null}; its fields are {@code null} when the configuration
     *     could not be read
     */
    private static Target resolveTarget(ILaunchConfiguration config)
    {
        String projectName = null;
        try
        {
            projectName = config.getAttribute(LaunchConfigUtils.ATTR_PROJECT_NAME, ""); //$NON-NLS-1$
            String applicationId =
                LaunchApplications.resolveDelegateApplicationId(config, projectName);
            ProjectContext ctx = ProjectContext.of(projectName);
            return new Target(ctx.isOpen() ? ctx.project() : null, projectName, applicationId);
        }
        catch (Exception e) // NOSONAR an unreadable config costs the pre-flight and the recovery, never the launch
        {
            Log.error("Standalone server: cannot read the launch configuration", e); //$NON-NLS-1$
            // The name read so far still keys the launch's admission against a base project change.
            return new Target(null, projectName, null);
        }
    }
}
