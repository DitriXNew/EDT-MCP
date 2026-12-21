/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.launch;

import com.ditrix.edt.mcp.server.utils.LaunchApplications;
import java.util.List;

import org.eclipse.core.resources.IProject;
import org.eclipse.debug.core.DebugPlugin;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.ILaunchConfigurationType;
import org.eclipse.debug.core.ILaunchManager;

import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.ApplicationSupport;
import com.ditrix.edt.mcp.server.utils.LaunchConfigUtils;
import com.ditrix.edt.mcp.server.utils.LaunchOverrides;
import com.ditrix.edt.mcp.server.utils.LaunchLifecycleUtils;
import com.ditrix.edt.mcp.server.utils.LaunchLifecycleUtils.LaunchOperation;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.e1c.g5.dt.applications.IApplicationManager;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.ditrix.edt.mcp.server.tools.launch.ClientPreflight.ApplicationResolution;
import com.ditrix.edt.mcp.server.tools.launch.NamedClientLaunch.ConfigurationResolution;
import com.ditrix.edt.mcp.server.tools.launch.LaunchRequest.LaunchOptions;

/** Launch by project and application identifier. */
final class ApplicationLaunch
{
    private ApplicationLaunch() { }

    static String launchProjectError(ProjectContext context, String projectName)
    {
        if (!context.exists()) { return ProjectContext.notFoundMessage(projectName); }
        return context.isOpen() ? null : "Project is closed: " + projectName; //$NON-NLS-1$
    }

    /**
     * Legacy path: launch a runtime-client config matched by project+application.
     */
    static String launch(String projectName, String applicationId, LaunchOptions options)
    {
        LaunchOperation operation = null;
        String target = applicationId;
        boolean dispatching = false;
        try
        {
            ProjectContext ctx = ProjectContext.of(projectName);
            String projectError = launchProjectError(ctx, projectName);
            if (projectError != null) { return ToolResult.error(projectError).toJson(); }

            IProject project = ctx.project();
            operation = LaunchLifecycleUtils.tryLaunchOperation(projectName, applicationId);
            if (operation.error() != null) { return ToolResult.error(operation.error()).toJson(); }
            String busy = ClientPreflight.publicationRefusal(BackgroundJobs.shared(), projectName,
                options.updateBeforeLaunch());
            if (busy != null) { return busy; }

            ApplicationTarget app = new ApplicationTarget(project, projectName, applicationId,
                EdtAccess.applications().getApplicationManager());
            ConfigurationResolution resolution = ClientPreflight.prepareApplication(app, options);
            if (resolution.error() != null) { return resolution.error(); }
            ILaunchConfiguration config = resolution.config();
            target = config.getName();
            // An unbound configuration's session is tracked under its own id.
            String trackedId = app.unboundTrackingId(config);
            String preflight = ClientPreflight.applicationPreflight(app, trackedId, options, config.getName());
            if (preflight != null) { return preflight; }

            final String configName = config.getName();
            Log.info("Launching " + options.mode() + ": config=" + configName //$NON-NLS-1$ //$NON-NLS-2$
                + ", project=" + projectName //$NON-NLS-1$
                + ", application=" + applicationId); //$NON-NLS-1$
            String duplicate = ClientLaunchSessions.handleDelegateDuplicateSession(config, projectName,
                false, LaunchConfigUtils.getConfigTypeId(config), options.restartIfRunning(), options.terminated());
            if (duplicate != null) { return duplicate; }

            // Apply last so the guards above read the saved runtime-client config.
            LaunchOverrides.Applied applied = options.prepared().applyTo(config, false);
            if (applied.errorJson != null)
            {
                // An unsaved working copy: nothing was launched.
                return RestartTermination.notLaunched(applied.errorJson, options.terminated().state(), configName);
            }
            boolean watch = LaunchDialogReport.dialogWatchNeeded(options.updateBeforeLaunch(), false, projectName, applicationId);
            LaunchOperation dispatchOperation = operation;
            operation = null;
            dispatching = true;
            return NamedClientLaunch.dispatchClient(dispatchOperation, new LaunchJobs.Lease(projectName,
                applicationId, () -> LaunchLifecycleUtils.tryLaunchOperation(projectName, applicationId)),
                applied.config, false, options, watch,
                () -> app.success(config, configName, trackedId, options, applied.config));
        }
        catch (Exception e)
        {
            Log.error("Unexpected error during launch", e); //$NON-NLS-1$
            return NamedClientLaunch.unexpected(e, dispatching, options, target);
        }
        finally
        {
            if (operation != null) { operation.close(); }
        }
    }

    record ApplicationTarget(IProject project, String projectName, String applicationId,
        IApplicationManager appManager, ApplicationResolution resolved)
    {
        ApplicationTarget(IProject project, String projectName, String applicationId, IApplicationManager manager)
        {
            this(project, projectName, applicationId, manager, ClientPreflight.resolveApplication(project, applicationId, manager));
        }

        private String unboundTrackingId(ILaunchConfiguration config)
        {
            String id = LaunchConfigUtils.getApplicationIdFor(config);
            return applicationId.equals(id) ? null : id;
        }

        ConfigurationResolution configuration()
        {
            // Resolve before updating the infobase so a missing config fails immediately.
            ILaunchManager manager = DebugPlugin.getDefault().getLaunchManager();
            if (manager == null) { return ConfigurationResolution.noManager(); }
            ILaunchConfigurationType type = manager.getLaunchConfigurationType(LaunchConfigUtils.LAUNCH_CONFIG_TYPE_ID);
            if (type == null)
            {
                return new ConfigurationResolution(null, ToolResult.error("Launch configuration type not found: " //$NON-NLS-1$
                    + LaunchConfigUtils.LAUNCH_CONFIG_TYPE_ID).toJson());
            }
            ILaunchConfiguration bound = LaunchConfigUtils.findLaunchConfig(manager, type, projectName, applicationId);
            if (bound != null) { return ConfigurationResolution.config(bound); }
            UnboundChoice choice = unboundConfiguration(manager, type);
            if (choice.error() != null)
            {
                return ConfigurationResolution.withAlternatives(ToolResult.error(choice.error()), manager);
            }
            if (choice.config() != null) { return ConfigurationResolution.config(choice.config()); }
            ToolResult error = ToolResult.error("No launch configuration found for project '" //$NON-NLS-1$
                + projectName + "' and application '" + resolved.applicationName + "' (" //$NON-NLS-1$ //$NON-NLS-2$
                + applicationId + "). " + choice.hint() + "Create one with create_launch_config, " //$NON-NLS-1$ //$NON-NLS-2$
                + "or pass launchConfigurationName to start an existing configuration."); //$NON-NLS-1$
            return ConfigurationResolution.withAlternatives(error, manager);
        }

        private UnboundChoice unboundConfiguration(ILaunchManager manager, ILaunchConfigurationType type)
        {
            List<ILaunchConfiguration> unbound = LaunchConfigUtils.findUnboundLaunchConfigs(manager, type, projectName);
            if (unbound.isEmpty()) { return UnboundChoice.NONE; }
            LaunchLifecycleUtils.DefaultApplicationLookup lookup = LaunchApplications
                .resolveDefaultApplication(project, null, appManager, ApplicationSupport.LOOKUP_TIMEOUT_MS);
            return chooseUnboundConfig(unbound, applicationId, lookup.inconclusive() ? null : lookup.id());
        }

        private String success(ILaunchConfiguration saved, String configName, String trackedId, LaunchOptions options,
            ILaunchConfiguration applied)
        {
            String message = ClientLaunchResult.startingMessage(options.mode(), false);
            if (trackedId != null)
            {
                message = "Started '" + configName + "', which is not bound to an application, so EDT runs it " //$NON-NLS-1$
                    + "against the project's default application " + applicationId + "; debug tools track " //$NON-NLS-1$ //$NON-NLS-2$
                    + "it as applicationId '" + trackedId + "'. " + message; //$NON-NLS-1$ //$NON-NLS-2$
            }
            return ClientLaunchResult.echoOverrides(ToolResult.success()
                .put(McpKeys.PROJECT, projectName)
                .put(McpKeys.APPLICATION_ID, trackedId != null ? trackedId : applicationId)
                .put(LaunchTool.KEY_LAUNCH_CONFIGURATION, configName)
                .put(LaunchTool.KEY_CONFIGURATION_TYPE, LaunchConfigUtils.getConfigTypeId(saved))
                .put(LaunchTool.KEY_ATTACH, false), options.overrides(), options.prepared(), applied)
                .put(LaunchTool.KEY_MODE, options.mode())
                .put(LaunchTool.KEY_STATUS, "launching") //$NON-NLS-1$
                .put(McpKeys.MESSAGE, message)
                .toJson();
        }
    }

    /** How the project's unbound configurations answer a project + application request. */
    record UnboundChoice(ILaunchConfiguration config, String error, String hint)
    {
        static final UnboundChoice NONE = new UnboundChoice(null, null, ""); //$NON-NLS-1$
    }

    /**
     * Picks the unbound configuration that launches {@code applicationId}: EDT runs an unbound configuration
     * against the project's default application, so one matches only when that default is the requested id.
     *
     * @param unbound the project's configurations without an application binding (not empty)
     * @param applicationId the requested application id
     * @param defaultApplicationId the project's default application id, or {@code null} when it is unknown
     * @return the choice; {@link UnboundChoice#NONE}-like with a hint when nothing matches
     */
    static UnboundChoice chooseUnboundConfig(List<ILaunchConfiguration> unbound, String applicationId,
        String defaultApplicationId)
    {
        List<String> names = unbound.stream().map(ILaunchConfiguration::getName).toList();
        if (defaultApplicationId == null || defaultApplicationId.isEmpty())
        {
            return new UnboundChoice(null, null, "The configuration(s) " + names //$NON-NLS-1$
                + " carry no application binding and run against the project's default application, which " //$NON-NLS-1$
                + "could not be determined; pass launchConfigurationName to start one. "); //$NON-NLS-1$
        }
        if (!defaultApplicationId.equals(applicationId))
        {
            return new UnboundChoice(null, null, "The configuration(s) " + names //$NON-NLS-1$
                + " carry no application binding and run against the project's default application " //$NON-NLS-1$
                + defaultApplicationId + ", not this one. "); //$NON-NLS-1$
        }
        if (unbound.size() > 1)
        {
            return new UnboundChoice(null, "Several configurations of this project run against its default " //$NON-NLS-1$
                + "application " + applicationId + ": " + names //$NON-NLS-1$ //$NON-NLS-2$
                + ". Pass launchConfigurationName to choose one.", ""); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return new UnboundChoice(unbound.get(0), null, ""); //$NON-NLS-1$
    }

    /**
     * Builds a diagnostic list of every debug-capable launch configuration known
     * to EDT (runtime client + attach types), so the MCP client can discover
     * what's available when a lookup fails.
     */
    static JsonArray listAvailableConfigs(ILaunchManager launchManager)
    {
        JsonArray arr = new JsonArray();
        for (ILaunchConfiguration cfg : LaunchConfigUtils.getAllDebugConfigs(launchManager))
        {
            JsonObject obj = new JsonObject();
            obj.addProperty("name", cfg.getName()); //$NON-NLS-1$
            String typeId = LaunchConfigUtils.getConfigTypeId(cfg);
            obj.addProperty("type", typeId); //$NON-NLS-1$
            obj.addProperty(LaunchTool.KEY_ATTACH, LaunchConfigUtils.isAttachConfigTypeId(typeId));
            obj.addProperty(McpKeys.PROJECT, LaunchConfigUtils.readAttribute(cfg,
                LaunchConfigUtils.ATTR_PROJECT_NAME, "")); //$NON-NLS-1$
            obj.addProperty(McpKeys.APPLICATION_ID, LaunchConfigUtils.readAttribute(cfg,
                LaunchConfigUtils.ATTR_APPLICATION_ID, "")); //$NON-NLS-1$
            String alias = LaunchConfigUtils.readAttribute(cfg, LaunchConfigUtils.ATTR_DEBUG_INFOBASE_ALIAS, ""); //$NON-NLS-1$
            if (!alias.isEmpty())
            {
                obj.addProperty("infobaseAlias", alias); //$NON-NLS-1$
            }
            String url = LaunchConfigUtils.readAttribute(cfg, LaunchConfigUtils.ATTR_DEBUG_SERVER_URL, ""); //$NON-NLS-1$
            if (!url.isEmpty())
            {
                obj.addProperty("debugServerUrl", url); //$NON-NLS-1$
            }
            arr.add(obj);
        }
        return arr;
    }
}
