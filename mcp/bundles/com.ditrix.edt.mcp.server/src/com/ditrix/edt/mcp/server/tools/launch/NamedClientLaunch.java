/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.launch;

import com.ditrix.edt.mcp.server.utils.LaunchSessionLookup;
import com.ditrix.edt.mcp.server.utils.LaunchApplications;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.ILaunchManager;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.EdtDialogs;
import com.ditrix.edt.mcp.server.utils.LaunchConfigUtils;
import com.ditrix.edt.mcp.server.utils.LaunchOverrides;
import com.ditrix.edt.mcp.server.utils.LaunchLifecycleUtils;
import com.ditrix.edt.mcp.server.utils.clientwindow.ClientWindowLaunch;
import com.ditrix.edt.mcp.server.utils.LaunchLifecycleUtils.LaunchOperation;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;
import com.ditrix.edt.mcp.server.tools.launch.LaunchRequest.LaunchOptions;

/** Resolves a saved configuration and dispatches its launch. */
final class NamedClientLaunch
{
    private NamedClientLaunch() { }

    /** Identity from the saved configuration, before applying transient launch overrides. */
    record NamedTarget(ILaunchConfiguration config, String typeId, boolean attach,
        String project, String applicationId)
    {
        static NamedTarget read(ILaunchConfiguration config)
        {
            String typeId = LaunchConfigUtils.getConfigTypeId(config);
            return new NamedTarget(config, typeId, LaunchConfigUtils.isAttachConfigTypeId(typeId),
                LaunchConfigUtils.readAttribute(config, LaunchConfigUtils.ATTR_PROJECT_NAME, ""), //$NON-NLS-1$
                LaunchConfigUtils.getApplicationIdFor(config));
        }

        String delegateId()
        {
            return LaunchApplications.resolveDelegateApplicationId(config, project);
        }

        LaunchOperation acquire(String id)
        {
            if (attach && (id == null || project == null || project.isBlank())) { return null; }
            return LaunchLifecycleUtils.tryLaunchOperation(project, id);
        }
    }

    /** Launches a specific EDT configuration by name. */
    static String launchByConfigName(String configName, boolean updateRequested, boolean policyRequested,
        LaunchOptions options)
    {
        try
        {
            ConfigurationResolution named = namedConfiguration(configName, options.mode());
            if (named.error() != null) { return named.error(); }
            String refusal = ClientWindowLaunch.configurationRefusal(named.config(), options.windowRequest());
            if (refusal != null) { return refusal; }
            NamedTarget target = NamedTarget.read(named.config());
            if (StandaloneLaunchPolicy.isStandaloneServerConfiguration(target.typeId()))
            {
                return launchNamedServer(target, updateRequested, policyRequested, options);
            }
            // Refuse invalid Attach requests before a restart can terminate somebody's live client.
            if (target.attach() && LaunchTool.MODE_RUN.equals(options.mode()))
            {
                return ToolResult.error("mode 'run' is not supported for Attach launch " //$NON-NLS-1$
                    + "configurations. Use mode 'debug'.").toJson(); //$NON-NLS-1$
            }
            String attachRefusal = options.prepared().attachRefusalOrNull(target.config(), target.attach());
            if (attachRefusal != null) { return attachRefusal; }
            return launchNamedClient(target, options);
        }
        catch (Exception e)
        {
            Log.error("Unexpected error during launch by name", e); //$NON-NLS-1$
            return ToolResult.error(
                "Unexpected error: " + PlatformFailures.describe(e)).toJson(); //$NON-NLS-1$
        }
    }

    private static ConfigurationResolution namedConfiguration(String configName, String mode)
    {
        ILaunchManager manager = LaunchConfigUtils.getLaunchManager();
        if (manager == null) { return ConfigurationResolution.noManager(); }
        ConfigurationResolution named = resolveNamedConfiguration(manager, configName);
        if (named.config() != null || named.error() != null) { return named; }
        ToolResult error = ToolResult.error("Launch configuration not found: '" + configName //$NON-NLS-1$
            + "'. Create it in EDT first."); //$NON-NLS-1$
        error.put(LaunchTool.KEY_MODE, mode);
        return ConfigurationResolution.withAlternatives(error, manager);
    }

    private static String launchNamedServer(NamedTarget target, boolean updateRequested, boolean policyRequested,
        LaunchOptions options)
    {
        String updateRefusal = StandaloneLaunchPolicy.standaloneUpdateRefusal(target.config().getName(),
            updateRequested, policyRequested, options.policy());
        if (updateRefusal != null) { return updateRefusal; }
        String refusal = StandaloneLaunchPolicy.standaloneOverridesRefusal(target.config().getName(), options.overrides());
        if (refusal != null) { return refusal; }
        return StandaloneLaunch.launchStandaloneServer(target.config(), target.config().getName(), target.typeId(), target.project(),
            options.portPolicy());
    }

    private static String launchNamedClient(NamedTarget target, LaunchOptions options)
    {
        String leaseId = target.delegateId();
        String configName = target.config().getName();
        LaunchOperation operation = target.acquire(leaseId);
        boolean dispatching = false;
        try
        {
            if (operation != null && operation.error() != null)
            {
                return ToolResult.error(operation.error()).toJson();
            }
            String busy = ClientPreflight.publicationRefusal(BackgroundJobs.shared(), target.project(),
                !target.attach() && options.updateBeforeLaunch());
            if (busy != null) { return busy; }
            String existing = existingNamedSession(target, options);
            if (existing != null) { return existing; }
            String preflight = ClientPreflight.runUpdatePreflight(target.attach(), options.updateBeforeLaunch(),
                target.project(), target.applicationId(), options.terminated().state(), configName);
            if (preflight != null) { return preflight; }

            // Every guard above must read the saved identity. Only dispatch uses the overrides.
            LaunchOverrides.Applied applied = options.prepared().applyTo(target.config(), target.attach());
            if (applied.errorJson != null)
            {
                // An unsaved working copy: nothing was launched.
                return RestartTermination.notLaunched(applied.errorJson, options.terminated().state(), configName);
            }
            boolean watch = LaunchDialogReport.dialogWatchNeeded(options.updateBeforeLaunch(), target.attach(),
                target.project(), target.applicationId());
            LaunchOperation dispatchOperation = operation;
            operation = null;
            dispatching = true;
            return dispatchClient(dispatchOperation,
                new LaunchJobs.Lease(target.project(), leaseId, () -> target.acquire(leaseId)),
                applied.config, target.attach(), options, watch,
                () -> ClientLaunchResult.buildLaunchSuccess(applied.config, target.typeId(), target.attach(),
                    target.project(), target.applicationId(), options.overrides(), options.prepared(), options.mode()));
        }
        catch (RuntimeException e)
        {
            Log.error("Unexpected error during launch by name", e); //$NON-NLS-1$
            return unexpected(e, dispatching, options, configName);
        }
        finally
        {
            if (operation != null) { operation.close(); }
        }
    }

    private static String existingNamedSession(NamedTarget target, LaunchOptions options)
    {
        String existing = ClientLaunchSessions.handleExistingNamedClientSession(target, options.restartIfRunning(),
            options.terminated(), LaunchSessionLookup::resolveExistingClientSession);
        if (existing != null || target.attach() || target.project() == null || target.project().isEmpty())
        {
            return existing;
        }
        // EDT's delegate scans its own target manager and uses the default application for
        // unbound configurations. ILaunchManager alone misses some UI-started debug sessions.
        return ClientLaunchSessions.handleDelegateDuplicateSession(target.config(), target.project(), false, target.typeId(),
            options.restartIfRunning(), options.terminated());
    }

    /**
     * The catch-all answer of a launch: once dispatch began EDT may have the launch, before it nothing was launched.
     */
    static String unexpected(Exception e, boolean dispatching, LaunchOptions options, String configName)
    {
        String error = ToolResult.error("Unexpected error: " + PlatformFailures.describe(e)).toJson(); //$NON-NLS-1$
        RestartTermination.State restarted = options.terminated().state();
        return dispatching ? RestartTermination.mayHaveLaunched(error, restarted, configName)
            : RestartTermination.notLaunched(error, restarted, configName);
    }

    /**
     * Takes ownership of the operation. Window adjustment and response formatting run after release. A dispatch
     * that holds the caller until the client is up runs as a job under the same lease, re-taken by the job.
     */
    static String dispatchClient(LaunchOperation operation, LaunchJobs.Lease lease, ILaunchConfiguration config,
        boolean attach, LaunchOptions options, boolean watchDialogs, Supplier<String> success)
    {
        if (LaunchJobs.synchronous(options.windowRequest()))
        {
            return LaunchJobs.run(operation, lease, !attach && options.updateBeforeLaunch(),
                options.terminated().state(), config.getName(),
                options.waitSeconds(), held -> dispatchClient(held, config, attach, options, watchDialogs, success));
        }
        return dispatchClient(operation, config, attach, options, watchDialogs, success);
    }

    private static String dispatchClient(LaunchOperation operation, ILaunchConfiguration config, boolean attach,
        LaunchOptions options, boolean watchDialogs, Supplier<String> success)
    {
        // Attach neither updates the DB nor starts a server. Leave both modal matchers unarmed
        // so a concurrent launch's server cannot be cancelled or re-addressed.
        AtomicBoolean handedOver = new AtomicBoolean();
        ClientWindowLaunch.Execution execution = ClientLaunchDispatch.startClientWindow(operation, () ->
            ClientWindowLaunch.start(config, options.windowRequest(), LaunchRequest.eclipseLaunchMode(options.mode()),
                new ClientWindowLaunch.InfobasePreparation(options.updateBeforeLaunch(), options.policy(),
                    options.portPolicy(), options.prepared()),
                windowConfig -> ClientLaunchDispatch.performLaunch(windowConfig, options.updateBeforeLaunch(),
                    attach ? null : options.policy(), attach ? null : options.portPolicy(),
                    LaunchRequest.eclipseLaunchMode(options.mode()), () -> handedOver.set(true))));
        String error = execution.error();
        if (error != null)
        {
            String failed = ToolResult.error("Failed to launch " + options.mode() + " session: " //$NON-NLS-1$ //$NON-NLS-2$
                + error).toJson();
            RestartTermination.State restarted = options.terminated().state();
            return execution.launchHandedOver() || handedOver.get()
                ? RestartTermination.mayHaveLaunched(failed, restarted, config.getName())
                : RestartTermination.notLaunched(failed, restarted, config.getName());
        }
        return execution.decorate(LaunchDialogReport.reportLaunchDialogs(success.get(), watchDialogs, EdtDialogs.getInstance()));
    }

    /** Resolves by-name targets supported here without expanding the shared debug lookup. */
    static ConfigurationResolution resolveNamedConfiguration(ILaunchManager launchManager,
            String configName)
    {
        ILaunchConfiguration config =
            LaunchConfigUtils.findLaunchConfigByName(launchManager, configName);
        if (config != null)
        {
            return ConfigurationResolution.config(config);
        }
        ILaunchConfiguration standalone = LaunchConfigUtils.findLaunchConfigByTypeAndName(
            launchManager, LaunchConfigUtils.STANDALONE_SERVER_LAUNCH_CONFIG_TYPE_ID, configName);
        return ConfigurationResolution.config(standalone);
    }

    /** A saved configuration or a refusal ready to return to the caller. */
    record ConfigurationResolution(ILaunchConfiguration config, String error)
    {
        static ConfigurationResolution config(ILaunchConfiguration config)
        {
            return new ConfigurationResolution(config, null);
        }

        static ConfigurationResolution noManager()
        {
            return new ConfigurationResolution(null, ToolResult.error("Launch manager is not available").toJson()); //$NON-NLS-1$
        }

        static ConfigurationResolution withAlternatives(ToolResult error, ILaunchManager manager)
        {
            error.put("availableConfigurations", ApplicationLaunch.listAvailableConfigs(manager)); //$NON-NLS-1$
            return new ConfigurationResolution(null, error.toJson());
        }
    }
}
