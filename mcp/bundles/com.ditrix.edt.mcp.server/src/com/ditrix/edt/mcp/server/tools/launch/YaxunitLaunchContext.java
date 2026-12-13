/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.launch;

import com.ditrix.edt.mcp.server.utils.LaunchApplications;
import com.ditrix.edt.mcp.server.utils.LaunchUpdateScope;

import org.eclipse.core.resources.IProject;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.ILaunchConfigurationType;
import org.eclipse.debug.core.ILaunchManager;

import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.MarkdownUtils;
import com.ditrix.edt.mcp.server.utils.ApplicationSupport;
import com.ditrix.edt.mcp.server.utils.LaunchLifecycleUtils;
import com.ditrix.edt.mcp.server.utils.LaunchConfigUtils;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker;
import com.e1c.g5.dt.applications.ApplicationException;
import com.e1c.g5.dt.applications.IApplicationManager;

/** Resolve and validate the launch configuration, project and application. */
final class YaxunitLaunchContext
{
    private YaxunitLaunchContext() { }

    /**
     * Resolved launch context produced by {@link #resolveLaunchContext}: either a
     * ready {@link ToolResult#error} JSON payload in {@link #error} (the caller
     * returns it verbatim) or the fully derived launch inputs (config, effective
     * project/application names, project handle and application manager).
     */
    static final class LaunchContext
    {
        final String error;
        final ILaunchConfiguration config;
        final String projectName;
        final String applicationId;
        final IProject project;
        final IApplicationManager appManager;

        /** Failure result — only {@link #error} is meaningful. */
        static LaunchContext failure(String error)
        {
            return new LaunchContext(error, null, null, null, null, null);
        }

        /** Success result — {@link #error} is {@code null}. */
        static LaunchContext success(ILaunchConfiguration config, String projectName,
                String applicationId, IProject project, IApplicationManager appManager)
        {
            return new LaunchContext(null, config, projectName, applicationId, project, appManager);
        }

        private LaunchContext(String error, ILaunchConfiguration config, String projectName,
                String applicationId, IProject project, IApplicationManager appManager)
        {
            this.error = error;
            this.config = config;
            this.projectName = projectName;
            this.applicationId = applicationId;
            this.project = project;
            this.appManager = appManager;
        }
    }

    /**
     * Argument-validates {@code updateScope} as early as possible: when the caller
     * named the project directly a typo'd extension name fails fast with the
     * available names BEFORE launch-config resolution, so the validation is
     * reachable (and e2e-testable) without a launch configuration or a live
     * infobase. The same validation inside {@code prepareForFreshLaunch} stays as
     * the backstop for the by-name call style, where the project is only known
     * after the config resolves. Gated on {@code updateBeforeLaunch} because
     * {@code updateScope} only applies to the auto-chain; gated on the project
     * existing so an unknown project keeps its established no-config sentinel.
     *
     * @return a ready {@link ToolResult#error} JSON payload to return verbatim, or
     *         {@code null} when the scope is valid (or the guard does not apply)
     */
    static String validateUpdateScopeEarly(String projectName, String updateScope,
            boolean updateBeforeLaunch)
    {
        if (updateBeforeLaunch && projectName != null && !projectName.isEmpty())
        {
            ProjectContext scopeCtx = ProjectContext.of(projectName);
            if (scopeCtx.exists())
            {
                String scopeError =
                    LaunchUpdateScope.validateUpdateScope(scopeCtx.project(), updateScope);
                if (scopeError != null)
                {
                    return ToolResult.error(scopeError).toJson();
                }
            }
        }
        return null;
    }

    /**
     * Resolves and validates the runtime-client launch configuration and derives
     * the effective project/application from it (read-only — no launch is spawned).
     * Mirrors the exact early-return errors the inline flow produced; on success the
     * returned {@link LaunchContext} carries the resolved config, the possibly
     * config-derived project/application names, the project handle and the
     * application manager (with the project's default application substituted for a
     * missing applicationId).
     *
     * @return a {@link LaunchContext} whose {@link LaunchContext#error} is non-{@code null}
     *         when the caller must return that JSON payload, otherwise a populated success
     */
    static LaunchContext resolveLaunchContext(ILaunchManager launchManager, String configName,
            String projectName, String applicationId)
    {
        ILaunchConfiguration matchingConfig = LaunchConfigUtils.resolveLaunchConfig(
                launchManager, configName, projectName, applicationId);
        if (matchingConfig == null)
        {
            boolean hasName = configName != null && !configName.isEmpty();
            return LaunchContext.failure(hasName
                ? ToolResult.error("Launch configuration not found: '" + configName + "'. " //$NON-NLS-1$ //$NON-NLS-2$
                    + "Use list_configurations to see what's available.").toJson() //$NON-NLS-1$
                : buildNoConfigError(launchManager,
                    launchManager.getLaunchConfigurationType(LaunchConfigUtils.LAUNCH_CONFIG_TYPE_ID),
                    projectName, applicationId));
        }
        if (!LaunchConfigUtils.LAUNCH_CONFIG_TYPE_ID.equals(LaunchConfigUtils.getConfigTypeId(matchingConfig)))
        {
            return LaunchContext.failure(ToolResult.error("Launch configuration '" + matchingConfig.getName() //$NON-NLS-1$
                + "' is not a runtime-client config — YAXUnit tests require one.").toJson()); //$NON-NLS-1$
        }

        return deriveLaunchContext(matchingConfig, projectName, applicationId);
    }

    /**
     * Second half of {@link #resolveLaunchContext} (extracted, behaviour-identical):
     * derives the effective project/application from the already-validated runtime-client
     * config, then runs the project-state / existence / open / application-manager /
     * application-exists gates in the SAME order, returning the first failure or a
     * populated success. Pure (read-only) — no launch is spawned.
     *
     * @return a {@link LaunchContext} whose {@link LaunchContext#error} is non-{@code null}
     *         when the caller must return that JSON payload, otherwise a populated success
     */
    private static LaunchContext deriveLaunchContext(ILaunchConfiguration matchingConfig,
            String projectName, String applicationId)
    {
        // Derive effective project/application from the resolved config.
        String effectiveProject = LaunchConfigUtils.readAttribute(matchingConfig,
            LaunchConfigUtils.ATTR_PROJECT_NAME, ""); //$NON-NLS-1$
        String effectiveAppId = LaunchConfigUtils.readAttribute(matchingConfig,
            LaunchConfigUtils.ATTR_APPLICATION_ID, ""); //$NON-NLS-1$
        if (projectName == null || projectName.isEmpty())
        {
            projectName = effectiveProject;
        }
        if (applicationId == null || applicationId.isEmpty())
        {
            applicationId = effectiveAppId;
        }
        if (projectName == null || projectName.isEmpty())
        {
            return LaunchContext.failure(ToolResult.error("Launch configuration '" + matchingConfig.getName() //$NON-NLS-1$
                + "' has no project attribute set").toJson()); //$NON-NLS-1$
        }

        return resolveLaunchProject(matchingConfig, projectName, applicationId);
    }

    private static LaunchContext resolveLaunchProject(ILaunchConfiguration matchingConfig, String projectName,
        String applicationId)
    {
        LaunchContext projectError = checkProjectGate(projectName);
        if (projectError != null)
        {
            return projectError;
        }
        IProject project = ProjectContext.of(projectName).project();

        IApplicationManager appManager = EdtAccess.applications().getApplicationManager();
        if (appManager == null)
        {
            return LaunchContext.failure(
                ToolResult.error(ApplicationSupport.MANAGER_UNAVAILABLE).toJson()); //$NON-NLS-1$
        }

        // A runtime-client launch config may carry no applicationId (it was not
        // bound to an application). Fall back to the project's default application
        // so updateBeforeLaunch has a target and the EDT launch delegate does not
        // pop its blocking "Update infobase before launch?" modal.
        LaunchLifecycleUtils.DefaultApplicationLookup defaultApp =
            LaunchApplications.resolveDefaultApplication(project, applicationId, appManager,
                ApplicationSupport.LOOKUP_TIMEOUT_MS);
        if (defaultApp.inconclusive())
        {
            // REFUSED, not degraded. The degraded value here is the EMPTY id this config came
            // with, and an empty id is not merely "no target for the update": lockFor(project, "")
            // is a DIFFERENT mutex from lockFor(project, realId), so the run would stop serialising
            // against update_database and the other launches of that very infobase - and the
            // "Update infobase before launch?" modal this fallback exists to close would reopen.
            // Neither is worth starting a test run over an unanswered question.
            return LaunchContext.failure(
                unresolvedDefaultApplicationError(projectName, defaultApp.failure()));
        }
        applicationId = defaultApp.id();

        if (applicationId != null && !applicationId.isEmpty())
        {
            String appError = validateApplicationExists(appManager, project, applicationId);
            if (appError != null)
            {
                return LaunchContext.failure(appError);
            }
        }

        return LaunchContext.success(matchingConfig, projectName, applicationId, project, appManager);
    }

    /**
     * The refusal for a launch configuration with no persisted applicationId whose project default
     * could not be READ (#622).
     *
     * <p>Deliberately an error rather than the empty-id degradation the unbounded code produced:
     * that empty id keys a different {@link LaunchLifecycleUtils#lockFor} mutex than the real
     * application's, which silently drops the serialisation against {@code update_database} and
     * the other launches of the same infobase — and it re-opens the EDT modal the fallback exists
     * to close.
     *
     * @param projectName the project whose default could not be resolved
     * @param failure the non-concluded read's own diagnosis
     * @return the structured error JSON, never {@code null}
     */
    static String unresolvedDefaultApplicationError(String projectName, String failure)
    {
        return ToolResult.error(
            "The launch configuration carries no applicationId and the default application of " //$NON-NLS-1$
            + "project '" + projectName + "' could not be resolved: " + failure //$NON-NLS-1$ //$NON-NLS-2$
            + ". No test run was started, and nothing about that project was established. Pass " //$NON-NLS-1$
            + "applicationId explicitly (get_applications lists them), or retry once EDT is " //$NON-NLS-1$
            + "responsive.").toJson(); //$NON-NLS-1$
    }

    /**
     * Runs the project-readiness / existence / open gates for {@code projectName}
     * in the exact order {@link #deriveLaunchContext} previously ran them inline.
     *
     * @return a failure {@link LaunchContext} for the first gate that fails, or
     *         {@code null} when the project is ready, present and open
     */
    private static LaunchContext checkProjectGate(String projectName)
    {
        String notReadyError = ProjectStateChecker.checkReadyOrError(projectName);
        if (notReadyError != null)
        {
            return LaunchContext.failure(ToolResult.error(notReadyError).toJson());
        }

        ProjectContext ctx = ProjectContext.of(projectName);
        if (!ctx.exists())
        {
            return LaunchContext.failure(ToolResult.error(ProjectContext.notFoundMessage(projectName)).toJson());
        }

        if (!ctx.isOpen())
        {
            return LaunchContext.failure(ToolResult.error("Project is closed: " + projectName).toJson()); //$NON-NLS-1$
        }
        return null;
    }

    /**
     * Validates that the given application exists for the project. Returns {@code null} when the
     * application resolves, or a JSON error string (identical to the previous inline handling) when
     * the application is not found or the lookup throws.
     *
     * <p>BOUNDED (#622): a validation that never returns would hold the whole test run open. An
     * expired deadline refuses with its own message and is deliberately NOT worded as a
     * not-found, because nothing about the application was established.
     */
    static String validateApplicationExists(IApplicationManager appManager, IProject project,
            String applicationId)
    {
        return validateApplicationExists(appManager, project, applicationId,
            ApplicationSupport.LOOKUP_TIMEOUT_MS);
    }

    /** Same validation with an explicit deadline for the bounded application read. */
    static String validateApplicationExists(IApplicationManager appManager, IProject project,
            String applicationId, long timeoutMs)
    {
        try
        {
            return ApplicationSupport.resolveApplication(appManager, project, applicationId, timeoutMs,
                failure -> ToolResult.error("Failed to validate application: " + applicationId + " ("
                    + failure + "). No test run was started.").toJson(),
                ToolResult.error("Application not found: " + applicationId
                    + ". Use get_applications to get valid application IDs.").toJson()).errorJson();
        }
        catch (ApplicationException e)
        {
            Log.error("Error checking application", e); //$NON-NLS-1$
            return ToolResult.error("Failed to validate application: " + applicationId //$NON-NLS-1$
                    + " (" + e.getMessage() + ")").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    /**
     * Builds an error message when no launch configuration is found.
     */
    private static String buildNoConfigError(ILaunchManager launchManager,
            ILaunchConfigurationType configType, String projectName, String applicationId)
    {
        StringBuilder sb = new StringBuilder();
        sb.append("No launch configuration found for project '"); //$NON-NLS-1$
        sb.append(projectName);
        sb.append("' and application '"); //$NON-NLS-1$
        sb.append(applicationId);
        sb.append("'.\n\n"); //$NON-NLS-1$
        sb.append("Create a launch configuration in EDT first (Run > Run Configurations > 1C:Enterprise Runtime Client).\n\n"); //$NON-NLS-1$

        ILaunchConfiguration[] allConfigs = LaunchConfigUtils.getAllRuntimeClientConfigs(launchManager, configType);
        if (allConfigs.length > 0)
        {
            sb.append("Available launch configurations:\n\n"); //$NON-NLS-1$
            sb.append("| Name | Project | Application ID |\n"); //$NON-NLS-1$
            sb.append("|------|---------|----------------|\n"); //$NON-NLS-1$
            for (ILaunchConfiguration config : allConfigs)
            {
                sb.append("| ").append(MarkdownUtils.escapeForTable(config.getName())); //$NON-NLS-1$
                sb.append(" | ").append(MarkdownUtils.escapeForTable(LaunchConfigUtils.readAttribute(config, LaunchConfigUtils.ATTR_PROJECT_NAME, ""))); //$NON-NLS-1$ //$NON-NLS-2$
                sb.append(" | ").append(MarkdownUtils.escapeForTable(LaunchConfigUtils.readAttribute(config, LaunchConfigUtils.ATTR_APPLICATION_ID, ""))); //$NON-NLS-1$ //$NON-NLS-2$
                sb.append(" |\n"); //$NON-NLS-1$
            }
        }

        return ToolResult.error(sb.toString()).toJson();
    }
}
