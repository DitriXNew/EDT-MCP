/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.launch;

import com.ditrix.edt.mcp.server.utils.LaunchApplicationUpdate;

import org.eclipse.core.resources.IProject;

import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.base.OperationJob;
import com.ditrix.edt.mcp.server.utils.ApplicationSupport;
import com.ditrix.edt.mcp.server.utils.BackgroundJobAdmission;
import com.ditrix.edt.mcp.server.utils.BackgroundJobAdmission.ProjectUse;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.PublicationScope;
import com.ditrix.edt.mcp.server.utils.DebugServerTargetSupport;
import com.ditrix.edt.mcp.server.utils.LaunchConfigUtils;
import com.ditrix.edt.mcp.server.utils.clientwindow.ClientWindowLaunch;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker;
import com.e1c.g5.dt.applications.ApplicationException;
import com.e1c.g5.dt.applications.IApplication;
import com.e1c.g5.dt.applications.IApplicationManager;
import com.ditrix.edt.mcp.server.tools.launch.ApplicationLaunch.ApplicationTarget;
import com.ditrix.edt.mcp.server.tools.launch.NamedClientLaunch.ConfigurationResolution;
import com.ditrix.edt.mcp.server.tools.launch.LaunchRequest.LaunchOptions;

/** Application resolution and pre-launch update checks. */
final class ClientPreflight
{
    private ClientPreflight() { }

    /**
     * Runtime-client DB-update preflight for the by-name path. Returns a ready
     * error-JSON string when the project is not ready or the deferred update cannot
     * proceed ({@link #updateDatabaseIfNeeded}), or {@code null} to proceed. Both checks only read, so a refusal
     * launched nothing; it still reports a restartIfRunning stop of this call.
     */
    static String runUpdatePreflight(boolean isAttach, boolean updateBeforeLaunch, String configProject,
        String effectiveAppId, RestartTermination.State restarted, String configName)
    {
        if (!isAttach && updateBeforeLaunch && configProject != null && !configProject.isEmpty())
        {
            String notReady = ProjectStateChecker.checkReadyOrError(configProject);
            if (notReady != null)
            {
                return RestartTermination.notLaunched(ToolResult.error(notReady).toJson(), restarted, configName);
            }
            String updateError = updateDatabaseIfNeeded(configProject, effectiveAppId);
            if (updateError != null)
            {
                return RestartTermination.notLaunched(ToolResult.error(updateError).toJson(), restarted, configName);
            }
        }
        return null;
    }

    /** What an update or a launch that updates first publishes, as its refusal names it. */
    static String publishedProject(String projectName)
    {
        return "project '" + projectName + "' or its base project"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * The refusal of a launch that updates the infobase first while a job rewrites or deletes the project, or
     * {@code null}. Asked before restartIfRunning stops anything.
     */
    static String publicationRefusal(BackgroundJobs jobs, String projectName, boolean updates)
    {
        JobSnapshot holder = updates ? BackgroundJobAdmission.activeProjectJob(jobs, ProjectUse.PUBLISH,
            PublicationScope.ofName(projectName)) : null;
        return holder == null ? null
            : OperationJob.busy(LaunchTool.NAME, publishedProject(projectName), holder).toJson();
    }

    static ConfigurationResolution prepareApplication(ApplicationTarget target, LaunchOptions options)
    {
        if (target.resolved().error != null) { return new ConfigurationResolution(null, target.resolved().error); }
        String existing = ClientLaunchSessions.handleExistingByAppSession(target.applicationId(), target.projectName(),
            options.restartIfRunning(), options.terminated());
        if (existing != null) { return new ConfigurationResolution(null, existing); }
        // Past the session check a restart may have stopped a client; both lookups below launch nothing.
        RestartTermination.State restarted = options.terminated().state();
        ConfigurationResolution resolution = target.configuration();
        if (resolution.error() != null)
        {
            return new ConfigurationResolution(null,
                RestartTermination.notLaunched(resolution.error(), restarted, target.applicationId()));
        }
        String refusal = ClientWindowLaunch.configurationRefusal(resolution.config(), options.windowRequest());
        return refusal == null ? resolution : new ConfigurationResolution(null,
            RestartTermination.notLaunched(refusal, restarted, resolution.config().getName()));
    }

    /** The by-application pre-launch checks; the update step only reads ({@link #runPreLaunchUpdateStep}). */
    static String applicationPreflight(ApplicationTarget target, String trackedId, LaunchOptions options,
        String configName)
    {
        if (trackedId != null)
        {
            String existing = ClientLaunchSessions.handleExistingByAppSession(trackedId, target.projectName(),
                options.restartIfRunning(), options.terminated());
            if (existing != null) { return existing; }
        }
        if (target.appManager() == null || target.resolved().application == null) { return null; }
        String error = runPreLaunchUpdateStep(target.project(), target.applicationId(),
            target.appManager(), options.updateBeforeLaunch());
        return error == null ? null
            : RestartTermination.notLaunched(ToolResult.error(error).toJson(), options.terminated().state(), configName);
    }

    /**
     * Resolves the application by id and its display name for the legacy
     * project+applicationId path. When {@code appManager} is null the application stays unresolved
     * (name defaults to the id); a present manager that cannot find the id yields an {@code error}
     * payload.
     *
     * <p>BOUNDED (#622), and a lookup that did not ANSWER REFUSES rather than degrading — both
     * ways of not answering, the expired deadline and the raised {@link ApplicationException}.
     * Degrading looked harmless — log it, leave {@code application} null, fall through — but that
     * null is exactly what gates {@link #runPreLaunchUpdateStep} off, so the call returned
     * {@code success:true, status:"launching"} having silently skipped the database update
     * {@code updateBeforeLaunch} (default true) asked for. The by-NAME route already hard-errors on
     * the identical wedge ("the configuration's application could not be resolved"); the same tool
     * must not answer the same condition two opposite ways. On a healthy EDT neither branch is
     * reachable, and on a wedged one the pre-change code hung here.
     *
     * @param project the project to look the application up in
     * @param applicationId the application id to resolve
     * @param appManager the application manager (may be null)
     * @return an {@link ApplicationResolution}; its {@code error} is non-null when the id was
     *     definitively not found OR when the lookup did not answer — the three say so differently
     */
    static ApplicationResolution resolveApplication(IProject project, String applicationId,
        IApplicationManager appManager)
    {
        return resolveApplication(project, applicationId, appManager,
            ApplicationSupport.LOOKUP_TIMEOUT_MS);
    }

    /** Same resolution with an explicit deadline for the bounded application read. */
    static ApplicationResolution resolveApplication(IProject project, String applicationId,
        IApplicationManager appManager, long timeoutMs)
    {
        ApplicationResolution resolution = new ApplicationResolution();
        resolution.applicationName = applicationId; // Default to ID if can't get name

        if (appManager != null)
        {
            try
            {
                ApplicationSupport.ApplicationResolution resolved = ApplicationSupport.resolveApplication(
                    appManager, project, applicationId, timeoutMs, failure -> {
                        Log.warning("Error checking application: " + failure);
                        return ToolResult.error("Could not resolve application '" + applicationId + "': " + failure
                            + ". Nothing was launched, and this is NOT a not-found - whether that "
                            + "application exists was never established. Retry once EDT is responsive.").toJson();
                    }, ToolResult.error("Application not found: " + applicationId
                        + ". Use get_applications to get valid application IDs.").toJson());
                if (resolved.errorJson() != null)
                {
                    resolution.error = resolved.errorJson();
                    return resolution;
                }
                resolution.application = resolved.application();
                resolution.applicationName = resolution.application.getName();
            }
            catch (ApplicationException e)
            {
                // Same refusal as the expired deadline above, for the same reason: a RAISED lookup
                // establishes nothing either, and leaving `application` null is what gates
                // runPreLaunchUpdateStep off - so "continue and find a launch config" returned
                // success:true, status:"launching" with updateBeforeLaunch silently skipped.
                Log.error("Error checking application", e); //$NON-NLS-1$
                resolution.error = ToolResult.error("Could not resolve application '" //$NON-NLS-1$
                    + applicationId + "': the EDT application lookup failed (" //$NON-NLS-1$
                    + PlatformFailures.describe(e)
                    + "). Nothing was launched, and this is NOT a not-found - whether that " //$NON-NLS-1$
                    + "application exists was never established. Retry once EDT is responsive.") //$NON-NLS-1$
                    .toJson();
                return resolution;
            }
        }
        return resolution;
    }

    /**
     * Holder for {@link #resolveApplication}: the resolved {@link IApplication} (may stay
     * null) and its display name, or an {@code error} payload the caller returns as-is.
     */
    static class ApplicationResolution
    {
        IApplication application;
        String applicationName;
        String error;
    }

    /**
     * The by-name pre-launch check of the "update database before launch" step: the update itself
     * runs in EDT's launch delegate ({@link LaunchApplicationUpdate#deferredUpdatePreflight}).
     * Returns {@code null} to launch, or an error message.
     *
     * <p>Synthetic application ids — {@code attach:<configName>},
     * {@code launch:<configName>} and {@code ServerApplication.<app>}, see
     * {@link LaunchConfigUtils#isSyntheticApplicationId} — skip the preflight.
     * They are minted by
     * {@link LaunchConfigUtils#getApplicationIdFor(ILaunchConfiguration)} (or, for
     * the {@code ServerApplication.} form, by
     * {@code DebugServerTargetSupport}) for sessions with no readable
     * {@code ATTR_APPLICATION_ID}. The two {@code :}-forms cannot be
     * resolved through {@link IApplicationManager} at all; the
     * {@code ServerApplication.} form mirrors the id REAL standalone-server
     * applications carry, and is skipped for the separate reason spelled out
     * below. Feeding one of the {@code :}-forms into
     * {@code updateApplicationIfNeeded} fails with "Application not found:
     * launch:&lt;name&gt;" and would refuse a perfectly launchable configuration.
     * (The original guard knew only the {@code attach:} prefix, so introducing the
     * {@code launch:} fallback for UI-started-session tracking silently turned
     * such by-name launches into errors.) Skipping is safe:
     * if the launch delegate still detects an out-of-date IB it shows its update
     * modal, which the armed {@link LaunchUpdateDialogAutoConfirmer} presses.
     *
     * <p>For the {@code ServerApplication.*} form the skip is not merely an
     * "unresolvable id" technicality — it is the INTENDED behavior: a
     * standalone-server application must never be DB-updated out-of-band,
     * because {@code IApplicationManager.update} on it starts the standalone server
     * in RUN mode and holds a cached designer-agent connection that wedges the
     * subsequent debug restart. The update is deferred to the launch delegate's
     * coordinated path (server prepared in debug mode FIRST, then updated), whose
     * dialog the armed confirmer auto-presses — see
     * {@link DebugServerTargetSupport#isServerApplicationId} and
     * {@link #runPreLaunchUpdateStep}, the same gate on the
     * project+applicationId path.
     */
    private static String updateDatabaseIfNeeded(String projectName, String applicationId)
    {
        if (applicationId == null || applicationId.isEmpty()
            || LaunchConfigUtils.isSyntheticApplicationId(applicationId))
        {
            return null;
        }
        ProjectContext ctx = ProjectContext.of(projectName);
        if (!ctx.isOpen())
        {
            return null;
        }
        IProject project = ctx.project();
        IApplicationManager appManager = EdtAccess.applications().getApplicationManager();
        if (appManager == null)
        {
            return null;
        }
        // EDT's launch delegate updates the infobase inside the launch Job; see runPreLaunchUpdateStep.
        return LaunchApplicationUpdate.deferredUpdatePreflight(project, applicationId, appManager).orElse(null);
    }

    /**
     * The pre-launch DB-update step of the project+applicationId path, with the
     * server-application gate. Returns {@code null} to proceed with
     * the launch, or an error message that aborts the call.
     *
     * <ul>
     *   <li>{@code updateBeforeLaunch=false} — documented opt-out: no programmatic
     *       update is run (and {@link ClientLaunchDispatch#performLaunch} leaves the update confirmer
     *       unarmed, so the platform's update modal — if any — is a human's).</li>
     *   <li>{@code ServerApplication.*} id ({@link
     *       DebugServerTargetSupport#isServerApplicationId}) — the programmatic
     *       update is SKIPPED and deferred to the launch delegate's coordinated
     *       path. Updating a standalone-server application out-of-band starts the
     *       server in RUN mode and caches a live designer-agent connection
     *       (DesignerSessionPool); the launch delegate then restarts the server in
     *       DEBUG mode and the connection teardown wedges the launch. EDT's native
     *       order (prepare the server in debug mode FIRST, then update) has no such
     *       restart; its "Application update" dialog — shown only when the IB is
     *       stale — is auto-pressed by the confirmer {@link ClientLaunchDispatch#performLaunch} arms
     *       exactly when {@code updateBeforeLaunch=true}. Trade-off: the synchronous
     *       "stale IB" refusal disappears for server apps (the update happens
     *       asynchronously inside the launch); failures surface via
     *       {@code debug_status} / the EDT log — matching EDT-native UX.</li>
     *   <li>Any other (file / client-server infobase) application — the update is deferred the
     *       same way, so the call returns "launching" at once and {@code debug_status} reports
     *       {@code state: starting} until the client is up. Only an unreadable or missing
     *       application, or an update already running, refuses synchronously
     *       ({@link LaunchApplicationUpdate#deferredUpdatePreflight}).</li>
     * </ul>
     *
     * <p>Package-private (static, mock-friendly) so the headless unit tests can
     * assert the gate decision without a live workbench.
     */
    static String runPreLaunchUpdateStep(IProject project, String applicationId,
        IApplicationManager appManager, boolean updateBeforeLaunch)
    {
        if (!updateBeforeLaunch)
        {
            return null;
        }
        if (DebugServerTargetSupport.isServerApplicationId(applicationId))
        {
            Log.info("launch: server application: deferring DB update to the " //$NON-NLS-1$
                + "launch delegate's coordinated path (auto-confirmed): applicationId=" //$NON-NLS-1$
                + applicationId);
            return null;
        }
        return LaunchApplicationUpdate.deferredUpdatePreflight(project, applicationId, appManager).orElse(null);
    }
}
