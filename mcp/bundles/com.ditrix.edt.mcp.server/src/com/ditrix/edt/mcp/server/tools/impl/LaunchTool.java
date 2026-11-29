/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.debug.core.DebugPlugin;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.ILaunchConfigurationType;
import org.eclipse.debug.core.ILaunchManager;
import org.eclipse.debug.core.model.IDebugTarget;
import org.eclipse.swt.widgets.Display;

import com.ditrix.edt.mcp.server.Activator;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.utils.ApplicationSupport;
import com.ditrix.edt.mcp.server.utils.AsyncLaunchOutcomes;
import com.ditrix.edt.mcp.server.utils.BoundedJob;
import com.ditrix.edt.mcp.server.utils.DebugServerTargetSupport;
import com.ditrix.edt.mcp.server.utils.ExternalInfobaseChangesPolicy;
import com.ditrix.edt.mcp.server.utils.EdtDialogs;
import com.ditrix.edt.mcp.server.utils.InfobaseAuthDialogSuppressor;
import com.ditrix.edt.mcp.server.utils.LaunchAbortReason;
import com.ditrix.edt.mcp.server.utils.LaunchConfigUtils;
import com.ditrix.edt.mcp.server.utils.LaunchOverrides;
import com.ditrix.edt.mcp.server.utils.LaunchLifecycleUtils;
import com.ditrix.edt.mcp.server.utils.clientwindow.ClientWindowLaunch;
import com.ditrix.edt.mcp.server.utils.clientwindow.WindowRequest;
import com.ditrix.edt.mcp.server.utils.LaunchLifecycleUtils.ExistingClientSession;
import com.ditrix.edt.mcp.server.utils.LaunchLifecycleUtils.LaunchOperation;
import com.ditrix.edt.mcp.server.utils.LaunchUpdateDialogAutoConfirmer;
import com.ditrix.edt.mcp.server.utils.McpJobs;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;
import com.ditrix.edt.mcp.server.utils.BranchInfobaseBinding;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.utils.git.BranchBindingLock;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker;
import com.ditrix.edt.mcp.server.utils.StandaloneServerPortConflictPolicy;
import com.ditrix.edt.mcp.server.utils.StandaloneServerStateRecovery;
import com.ditrix.edt.mcp.server.utils.StandaloneServerSupport;
import com.ditrix.edt.mcp.server.utils.StartingLaunches;
import com.e1c.g5.dt.applications.ApplicationException;
import com.e1c.g5.dt.applications.ApplicationUpdateState;
import com.e1c.g5.dt.applications.IApplication;
import com.e1c.g5.dt.applications.IApplicationManager;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Tool to launch an EDT session in debug or run mode.
 *
 * <p>Two target-selection forms:
 * <ul>
 *   <li>{@code launchConfigurationName} — start an existing EDT launch configuration
 *       by its exact name. Runtime-client configs spawn 1cv8c, Attach configurations connect
 *       to {@code ragent}/{@code rphost}, and standalone-server configurations start their
 *       server through EDT's server service. Does not require {@code applicationId}.</li>
 *   <li>{@code projectName} + {@code applicationId} — legacy path: searches the
 *       runtime-client configs for a match and launches it.</li>
 * </ul>
 */
public class LaunchTool implements IMcpTool
{
    public static final String NAME = "launch"; //$NON-NLS-1$

    /** Input/output key: requested EDT launch mode. */
    private static final String KEY_WINDOW_MODE = "windowMode";
    private static final String KEY_SCREEN = "screen";
    private static final String KEY_MODE = "mode"; //$NON-NLS-1$

    /** MCP launch-mode token preserving the historical behaviour. */
    static final String MODE_DEBUG = "debug"; //$NON-NLS-1$

    /** MCP launch-mode token for a regular EDT Run launch. */
    static final String MODE_RUN = "run"; //$NON-NLS-1$

    /** Output key: name of the launched/running launch configuration. */
    private static final String KEY_LAUNCH_CONFIGURATION = "launchConfiguration"; //$NON-NLS-1$

    /** Output key: launch configuration type id. */
    private static final String KEY_CONFIGURATION_TYPE = "configurationType"; //$NON-NLS-1$

    /** Output key: true if this is an Attach (server-side debug) configuration. */
    private static final String KEY_ATTACH = "attach"; //$NON-NLS-1$

    /** Output key: launch status (e.g. "launching"). */
    private static final String KEY_STATUS = "status"; //$NON-NLS-1$

    /** Output key: EDT reassigned a standalone server's ports during this call. */
    private static final String KEY_STANDALONE_SERVER_PORTS_REASSIGNED =
        "standaloneServerPortsReassigned"; //$NON-NLS-1$

    /** Error-log prefix for an asynchronous launch failure. */
    private static final String ERR_ASYNC_PREFIX = "launch failed asynchronously: "; //$NON-NLS-1$

    /** Recovery advice retained when the standalone-server start itself fails. */
    private static final String STANDALONE_THIN_CLIENT_FALLBACK =
        "Try launch with the project's thin-client configuration instead: launching that client " //$NON-NLS-1$
            + "has been observed to bring its standalone server up with it."; //$NON-NLS-1$

    /**
     * Input param AND response field: the {@code /C} startup option applied to this launch only.
     *
     * <p>Declared as a tool-local constant, not imported from {@link LaunchOverrides}: the
     * schema/execute parity scan resolves constants from THIS source plus {@code McpKeys}, so a
     * key that lives elsewhere reads as an undeclared parameter.</p>
     */
    private static final String KEY_STARTUP_OPTION = "startupOption"; //$NON-NLS-1$

    /** Input param and response field: the external-objects project holding the object to run. */
    private static final String KEY_EXTERNAL_OBJECT_PROJECT_NAME = "externalObjectProjectName"; //$NON-NLS-1$

    /** Input param and response field: the external data processor / report to run on startup. */
    private static final String KEY_EXTERNAL_OBJECT_NAME = "externalObjectName"; //$NON-NLS-1$

    /** Input/output key: native EDT automated-testing mode. */
    private static final String KEY_AUTOMATED_TESTING_MODE = "automatedTestingMode"; //$NON-NLS-1$

    /** Input/output key: native EDT test-client port. */
    private static final String KEY_AUTOMATED_TESTING_PORT = "automatedTestingPort"; //$NON-NLS-1$

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Start a 1C application in EDT debug (default) or run mode. An already-running " //$NON-NLS-1$
            + "session is NOT " //$NON-NLS-1$
            + "relaunched - the call short-circuits with alreadyRunning:true; restartIfRunning=true " //$NON-NLS-1$
            + "instead TERMINATES that live session first. Parameters and examples: " //$NON-NLS-1$
            + "get_tool_guide('launch')."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .stringProperty("projectName", //$NON-NLS-1$
                "EDT project name; required unless launchConfigurationName is given.") //$NON-NLS-1$
            .stringProperty(McpKeys.APPLICATION_ID,
                "Application ID from get_applications; required in the projectName+applicationId mode.") //$NON-NLS-1$
            .stringProperty("launchConfigurationName", //$NON-NLS-1$
                "Exact name of an EDT launch config (runtime client, Attach, or standalone server); " //$NON-NLS-1$
                    + "skips projectName/applicationId.") //$NON-NLS-1$
            .enumProperty(KEY_MODE,
                "Launch mode: debug (default) or run. Attach configurations support debug only; " //$NON-NLS-1$
                    + "standalone servers always start in debug mode.", //$NON-NLS-1$
                MODE_DEBUG, MODE_RUN)
            .property(KEY_WINDOW_MODE, "Client window; default normal.", Map.of("type", "string",
                "enum", List.of("normal", "minimized", "otherScreen", "isolated"), "default", "normal"))
            .integerProperty(KEY_SCREEN, "1-based monitor index for otherScreen; default first non-primary.")
            .booleanProperty("updateBeforeLaunch", //$NON-NLS-1$
                "Default true: runs the configuration->DB update before launching and auto-confirms its " //$NON-NLS-1$
                + "modal; false skips it, and the platform may then show that modal (answer it with " //$NON-NLS-1$
                + "edt_dialog). Ignored " //$NON-NLS-1$
                + "for Attach. A standalone server never updates on this route and refuses true: run " //$NON-NLS-1$
                + "update_database.") //$NON-NLS-1$
            .stringProperty("externalInfobaseChanges", //$NON-NLS-1$
                ExternalInfobaseChangesPolicy.PARAMETER_DESCRIPTION)
            .stringProperty("standaloneServerPortConflict", //$NON-NLS-1$
                StandaloneServerPortConflictPolicy.PARAMETER_DESCRIPTION)
            .stringProperty(KEY_STARTUP_OPTION,
                "The 1C /C startup option for THIS launch only (e.g. 'xddRun ...; xddReport ...'); " //$NON-NLS-1$
                    + "applied to a working copy, the saved EDT configuration is not modified. " //$NON-NLS-1$
                    + "Runtime-client configs only - an Attach config ignores it and is refused.") //$NON-NLS-1$
            .stringProperty(KEY_EXTERNAL_OBJECT_PROJECT_NAME,
                "Name of an EXTERNAL-OBJECTS project (not the configuration being debugged) whose " //$NON-NLS-1$
                    + "data processor / report to run on startup; pair with externalObjectName. " //$NON-NLS-1$
                    + "EDT builds the .epf itself - there is no way to run a prebuilt file with " //$NON-NLS-1$
                    + "breakpoints, so import such a file into a project first.") //$NON-NLS-1$
            .stringProperty(KEY_EXTERNAL_OBJECT_NAME,
                "Name of the external data processor / report inside externalObjectProjectName " //$NON-NLS-1$
                    + "(the object NAME, not a file path); required together with it. Qualify it as " //$NON-NLS-1$
                    + "'ExternalDataProcessor.Name' / 'ExternalReport.Name' when a processor and a " //$NON-NLS-1$
                    + "report share the name.") //$NON-NLS-1$
            .enumProperty(KEY_AUTOMATED_TESTING_MODE,
                "Native EDT testing mode; runtime-client configurations only.", //$NON-NLS-1$
                LaunchConfigUtils.VALUE_AUTOMATED_TESTING_TEST_CLIENT,
                LaunchConfigUtils.VALUE_AUTOMATED_TESTING_TEST_MANAGER)
            .integerProperty(KEY_AUTOMATED_TESTING_PORT,
                "TESTCLIENT only: port 1..65535; omitted uses the saved port or EDT default 1538.") //$NON-NLS-1$
            .booleanProperty("restartIfRunning", //$NON-NLS-1$
                "Default false: a running matching session is not relaunched (alreadyRunning:true). true " //$NON-NLS-1$
                + "TERMINATES it without a prompt, then relaunches.") //$NON-NLS-1$
            .build();
    }

    @Override
    public String getOutputSchema()
    {
        return JsonSchemaBuilder.object()
            .booleanProperty("success", "Whether the operation succeeded", true) //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty(KEY_LAUNCH_CONFIGURATION, "Name of the launched/running launch configuration") //$NON-NLS-1$
            .stringProperty(KEY_CONFIGURATION_TYPE, "Launch configuration type id") //$NON-NLS-1$
            .stringProperty(KEY_WINDOW_MODE, "Requested client window mode")
            .booleanProperty("windowModeApplied", "Whether the requested window mode was applied")
            .stringProperty("windowModeReason", "Adjustment failure or platform limitation")
            .integerProperty("pid", "Client process id")
            .booleanProperty(KEY_ATTACH, "True if this is an Attach (server-side debug) configuration") //$NON-NLS-1$
            .stringProperty(McpKeys.PROJECT, "EDT project name associated with the launch") //$NON-NLS-1$
            .stringProperty(McpKeys.APPLICATION_ID, "Application id of the launched configuration") //$NON-NLS-1$
            .booleanProperty("alreadyRunning", "True if a matching session was already alive; re-launch skipped") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty(KEY_STARTUP_OPTION,
                "Echoed back when a /C startup option was applied to this launch; absent otherwise.") //$NON-NLS-1$
            .stringProperty(KEY_EXTERNAL_OBJECT_PROJECT_NAME,
                "Echoed back when an external object was launched; absent otherwise.") //$NON-NLS-1$
            .stringProperty(KEY_EXTERNAL_OBJECT_NAME,
                "The external data processor / report this launch runs; absent when none was requested.") //$NON-NLS-1$
            .enumProperty(KEY_AUTOMATED_TESTING_MODE,
                "Effective native EDT testing setting from the dispatched configuration, saved or overridden; " //$NON-NLS-1$
                    + "absent when unset, unreadable or no launch was dispatched. Does not confirm a testing listener is ready.", //$NON-NLS-1$
                LaunchConfigUtils.VALUE_AUTOMATED_TESTING_TEST_CLIENT,
                LaunchConfigUtils.VALUE_AUTOMATED_TESTING_TEST_MANAGER)
            .integerProperty(KEY_AUTOMATED_TESTING_PORT,
                "Configured TESTCLIENT port, saved, overridden or EDT default 1538; absent without TESTCLIENT " //$NON-NLS-1$
                    + "or when unreadable. Does not confirm a listening socket.") //$NON-NLS-1$
            .stringProperty(KEY_MODE,
                "Effective launch mode; standalone servers report debug because EDT always starts them in debug mode") //$NON-NLS-1$
            .stringProperty(KEY_STATUS, "\"launching\" when the launch was dispatched asynchronously and is " //$NON-NLS-1$
                + "still starting, or \"running\" after a bounded standalone-server start; absent on the " //$NON-NLS-1$
                + "alreadyRunning short-circuit. Poll debug_status for asynchronous-launch readiness.") //$NON-NLS-1$
            .booleanProperty(KEY_STANDALONE_SERVER_PORTS_REASSIGNED,
                "True when EDT moved a standalone server to free ports and rewrote its configuration") //$NON-NLS-1$
            .objectArrayProperty("edtDialogs", "EDT modal dialogs observed shortly after dispatch; call edt_dialog to answer")
            .stringProperty(McpKeys.MESSAGE, "Human-readable status message") //$NON-NLS-1$
            .build();
    }

    @Override
    public ResponseType getResponseType()
    {
        return ResponseType.JSON;
    }

    @Override
    public boolean connectsToInfobase()
    {
        // Runtime-client launches and standalone-server starts both connect to an infobase.
        return true;
    }

    @Override
    public String execute(Map<String, String> params)
    {
        WindowRequest windowRequest;
        try
        {
            windowRequest = WindowRequest.parse(JsonUtils.extractStringArgument(params, KEY_WINDOW_MODE),
                JsonUtils.extractStringArgument(params, KEY_SCREEN));
        }
        catch (IllegalArgumentException e)
        {
            return ToolResult.error(e.getMessage()).toJson();
        }
        String rawMode = JsonUtils.extractStringArgument(params, KEY_MODE);
        String mode = extractLaunchMode(params);
        if (mode == null)
        {
            return ToolResult.error("Unknown mode value: '" + rawMode //$NON-NLS-1$
                + "'. Accepted values: " + MODE_DEBUG + ", " + MODE_RUN + ".").toJson(); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        String projectName = JsonUtils.extractStringArgument(params, "projectName"); //$NON-NLS-1$
        String applicationId = JsonUtils.extractStringArgument(params, McpKeys.APPLICATION_ID);
        String configName = JsonUtils.extractStringArgument(params, "launchConfigurationName"); //$NON-NLS-1$
        boolean updateBeforeLaunch = JsonUtils.extractBooleanArgument(params, "updateBeforeLaunch", true); //$NON-NLS-1$
        boolean updateRequested = explicitUpdateRequest(params);
        boolean restartIfRunning = extractRestartIfRunning(params);
        String rawPolicy = JsonUtils.extractStringArgument(params, "externalInfobaseChanges"); //$NON-NLS-1$
        boolean policyRequested = explicitPolicyRequest(params);
        ExternalInfobaseChangesPolicy policy = ExternalInfobaseChangesPolicy.parse(rawPolicy);
        if (policy == null)
        {
            return ToolResult.error("Unknown externalInfobaseChanges value: '" + rawPolicy //$NON-NLS-1$
                + "'. Accepted values: " + ExternalInfobaseChangesPolicy.acceptedValues()).toJson(); //$NON-NLS-1$
        }
        String rawPortPolicy =
            JsonUtils.extractStringArgument(params, "standaloneServerPortConflict"); //$NON-NLS-1$
        StandaloneServerPortConflictPolicy portPolicy =
            StandaloneServerPortConflictPolicy.parse(rawPortPolicy);
        if (portPolicy == null)
        {
            return ToolResult.error("Unknown standaloneServerPortConflict value: '" + rawPortPolicy //$NON-NLS-1$
                + "'. Accepted values: " //$NON-NLS-1$
                + StandaloneServerPortConflictPolicy.acceptedValues()).toJson();
        }

        // Read here, in execute(), rather than inside LaunchOverrides: rule #6 parity is checked
        // by scanning THIS method for the project's accessor idioms.
        String automatedTestingPortInput = JsonUtils.extractStringArgument(params, KEY_AUTOMATED_TESTING_PORT);
        LaunchOverrides overrides = LaunchOverrides.of(
            JsonUtils.extractStringArgument(params, KEY_STARTUP_OPTION),
            JsonUtils.extractStringArgument(params, KEY_EXTERNAL_OBJECT_PROJECT_NAME),
            JsonUtils.extractStringArgument(params, KEY_EXTERNAL_OBJECT_NAME),
            JsonUtils.extractStringArgument(params, KEY_AUTOMATED_TESTING_MODE),
            params != null && params.containsKey(KEY_AUTOMATED_TESTING_PORT)
                ? JsonUtils.extractIntArgument(params, KEY_AUTOMATED_TESTING_PORT, 0) : null);
        // Validated up front, before EITHER launch route: both can terminate a live client
        // session and update the infobase on the way to the launch, and a mistyped external object
        // must not cost the caller those. The standalone-server refusal stays after type
        // resolution, where the type is known.
        LaunchOverrides.Prepared prepared = overrides.prepare(automatedTestingPortInput);
        if (prepared.errorJson != null)
        {
            return prepared.errorJson;
        }

        String windowPreflight = ClientWindowLaunch.preflight(windowRequest);
        if (windowPreflight != null) { return ToolResult.error(windowPreflight).toJson(); }

        // Target form 1: explicit config name — no project/application required.
        if (configName != null && !configName.isEmpty())
        {
            return launchByConfigName(configName, updateBeforeLaunch, updateRequested, policyRequested,
                restartIfRunning, policy, portPolicy, overrides, prepared, mode, windowRequest);
        }

        // Target form 2: project + application (runtime-client only).
        if (projectName == null || projectName.isEmpty())
        {
            return ToolResult.error("projectName is required (or pass launchConfigurationName)").toJson(); //$NON-NLS-1$
        }

        if (applicationId == null || applicationId.isEmpty())
        {
            return ToolResult.error("applicationId is required. Use get_applications to get application list, " //$NON-NLS-1$
                + "or pass launchConfigurationName to start a config by name (e.g. an Attach config).").toJson(); //$NON-NLS-1$
        }

        // Refuse only the transient BUILDING state; a missing/closed project falls
        // through to the value-naming "Project not found" below.
        String building = ProjectStateChecker.buildingErrorOrNull(projectName);
        if (building != null)
        {
            return ToolResult.error(building).toJson();
        }

        return launch(projectName, applicationId, updateBeforeLaunch, restartIfRunning, policy,
            portPolicy, overrides, prepared, mode, windowRequest);
    }

    /**
     * Extracts and validates the public launch mode. Omission preserves the old
     * launch behaviour by selecting {@code debug}.
     *
     * @param params tool arguments
     * @return {@code debug}, {@code run}, or {@code null} for an unknown value
     */
    static String extractLaunchMode(Map<String, String> params)
    {
        String mode = JsonUtils.extractStringArgument(params, KEY_MODE);
        if (mode == null || mode.isEmpty())
        {
            return MODE_DEBUG;
        }
        return MODE_DEBUG.equals(mode) || MODE_RUN.equals(mode) ? mode : null;
    }

    /** Maps the public mode token to Eclipse's launch-manager token. */
    private static String eclipseLaunchMode(String mode)
    {
        return MODE_RUN.equals(mode) ? ILaunchManager.RUN_MODE : ILaunchManager.DEBUG_MODE;
    }

    /**
     * Extracts the {@code restartIfRunning} flag with its documented default:
     * {@code false} — an already-running session short-circuits with
     * {@code alreadyRunning:true} rather than being terminated. Package-private
     * seam so the default is unit-assertable headlessly; the launch path that
     * consumes the flag needs a live workbench.
     */
    static boolean extractRestartIfRunning(Map<String, String> params)
    {
        return JsonUtils.extractBooleanArgument(params, "restartIfRunning", false); //$NON-NLS-1$
    }

    /**
     * Launches a specific EDT configuration by name.
     * Works for both runtime-client and Attach configuration types.
     */
    private String launchByConfigName(String configName, boolean updateBeforeLaunch, // NOSONAR one argument per independent caller-visible decision; a parameter object would only rename them
        boolean updateRequested, boolean policyRequested, boolean restartIfRunning,
        ExternalInfobaseChangesPolicy policy, StandaloneServerPortConflictPolicy portPolicy, LaunchOverrides overrides,
        LaunchOverrides.Prepared prepared, String mode, WindowRequest windowRequest)
    {
        LaunchOperation operation = null;
        try
        {
            ILaunchManager launchManager = LaunchConfigUtils.getLaunchManager();
            if (launchManager == null)
            {
                return ToolResult.error("Launch manager is not available").toJson(); //$NON-NLS-1$
            }

            NamedConfigurationResolution named =
                resolveNamedConfiguration(launchManager, configName);
            if (named.error() != null)
            {
                return named.error();
            }
            ILaunchConfiguration config = named.config();
            if (config == null)
            {
                ToolResult err = ToolResult.error("Launch configuration not found: '" + configName //$NON-NLS-1$
                    + "'. Create it in EDT first."); //$NON-NLS-1$
                err.put(KEY_MODE, mode);
                err.put("availableConfigurations", listAvailableConfigs(launchManager)); //$NON-NLS-1$
                return err.toJson();
            }

            String windowRefusal = ClientWindowLaunch.configurationRefusal(config, windowRequest);
            if (windowRefusal != null) { return windowRefusal; }
            String typeId = LaunchConfigUtils.getConfigTypeId(config);
            boolean isAttach = LaunchConfigUtils.isAttachConfigTypeId(typeId);
            String configProject = LaunchConfigUtils.readAttribute(config,
                LaunchConfigUtils.ATTR_PROJECT_NAME, ""); //$NON-NLS-1$
            String effectiveAppId = LaunchConfigUtils.getApplicationIdFor(config);

            if (isStandaloneServerConfiguration(typeId))
            {
                String updateRefusal = standaloneUpdateRefusal(config.getName(),
                    updateRequested, policyRequested, policy);
                if (updateRefusal != null)
                {
                    return updateRefusal;
                }
                String refusal = standaloneOverridesRefusal(config.getName(), overrides);
                if (refusal != null)
                {
                    return refusal;
                }
                return launchStandaloneServer(config, config.getName(), typeId, configProject,
                    portPolicy);
            }

            if (isAttach && MODE_RUN.equals(mode))
            {
                return ToolResult.error("mode 'run' is not supported for Attach launch " //$NON-NLS-1$
                    + "configurations. Use mode 'debug'.").toJson(); //$NON-NLS-1$
            }

            // Asked here, the moment isAttach is known, and NOT where the overrides are stamped:
            // the existing-session block below can terminate a live client when
            // restartIfRunning=true, and a request that is going to be refused anyway must not
            // cost somebody their session on the way to the refusal.
            String attachRefusal = prepared.attachRefusalOrNull(config, isAttach);
            if (attachRefusal != null)
            {
                return attachRefusal;
            }

            String lockApplicationId = LaunchLifecycleUtils.resolveDelegateApplicationId(config, configProject);
            operation = isAttach && (lockApplicationId == null || configProject == null || configProject.isBlank()) ? null
                : LaunchLifecycleUtils.tryLaunchOperation(configProject, lockApplicationId);
            if (operation != null && operation.error() != null)
            {
                return ToolResult.error(operation.error()).toJson();
            }

            String existingClientResult = handleExistingNamedClientSession(isAttach, effectiveAppId,
                restartIfRunning, config, typeId, configProject, LaunchLifecycleUtils::resolveExistingClientSession);
            if (existingClientResult != null)
            {
                return existingClientResult;
            }

            // Delegate-criterion duplicate guard. Runtime-client DEBUG
            // path only: the "Debug session already exists" code-1003 modal is raised
            // by RuntimeClientLaunchDelegate, which scans
            // IRuntimeDebugClientTargetManager.listDebugTargets() (NOT ILaunchManager)
            // and keys on ATTR_PROJECT_NAME + (ATTR_APPLICATION_ID else default app).
            // Our findActiveTarget/findActiveLaunch guards above scan ILaunchManager
            // and key on getApplicationIdFor() — so a UI-started ("Debug As") session,
            // or a config with no readable ATTR_APPLICATION_ID (we mint a synthetic
            // launch:<name> the delegate never uses), slips past them and the unattended
            // call then hangs on the human modal. This supplements them with the
            // delegate's own set + key.
            if (!isAttach && configProject != null && !configProject.isEmpty())
            {
                String dupResult = handleDelegateDuplicateSession(config, configProject,
                    isAttach, typeId, restartIfRunning);
                if (dupResult != null)
                {
                    return dupResult;
                }
            }

            // For runtime-client configs, run the usual DB-update preflight.
            String preflightError =
                runUpdatePreflight(isAttach, updateBeforeLaunch, configProject, effectiveAppId);
            if (preflightError != null)
            {
                return preflightError;
            }

            // An Attach configuration performs no DB update at all (the preflight above is
            // skipped for it), so the conflict matcher must stay unarmed: an "Infobase
            // configuration changes" dialog appearing during an Attach is somebody else's.
            // An Attach neither updates the DB nor STARTS a server, so it must leave BOTH modals
            // to their owners: a port policy forwarded here would arm the matcher for the whole
            // Attach window and could cancel — or, with reassign, re-address — a server some other
            // launch or a human is starting (review of #435).
            // Last step before the launch, so every guard above still reads the SAVED
            // configuration: the overrides change what the client is told to run, never the
            // project / application identity those guards key on.
            LaunchOverrides.Applied applied = prepared.applyTo(config, isAttach);
            if (applied.errorJson != null)
            {
                return applied.errorJson;
            }

            boolean watchDialogs = dialogWatchNeeded(updateBeforeLaunch, isAttach, configProject, effectiveAppId);
            LaunchOperation dispatchOperation = operation;
            operation = null;
            ClientWindowLaunch.Execution windowExecution = startClientWindow(dispatchOperation, () ->
                ClientWindowLaunch.start(applied.config, windowRequest,
                eclipseLaunchMode(mode), updateBeforeLaunch, policy, portPolicy, prepared,
                windowConfig -> performLaunch(windowConfig, updateBeforeLaunch,
                    isAttach ? null : policy, isAttach ? null : portPolicy, eclipseLaunchMode(mode))));
            String launchError = windowExecution.error();
            if (launchError != null)
            {
                return ToolResult.error("Failed to launch " + mode + " session: " //$NON-NLS-1$ //$NON-NLS-2$
                    + launchError).toJson();
            }

            return windowExecution.decorate(reportLaunchDialogs(buildLaunchSuccess(applied.config, typeId, isAttach,
                configProject, effectiveAppId, overrides, prepared, mode), watchDialogs, EdtDialogs.getInstance()));
        }
        catch (Exception e)
        {
            Activator.logError("Unexpected error during launch by name", e); //$NON-NLS-1$
            return ToolResult.error(
                "Unexpected error: " + PlatformFailures.describe(e)).toJson(); //$NON-NLS-1$
        }
        finally
        {
            if (operation != null) { operation.close(); }
        }
    }

    /**
     * Applies client restart policy only to runtime-client configurations. Attach configs may
     * carry the same real application ID, but that ID is only their infobase identity here.
     */
    String handleExistingNamedClientSession(boolean attach, String applicationId, boolean restartIfRunning,
        ILaunchConfiguration config, String typeId, String projectName,
        Function<String, ExistingClientSession> lookup)
    {
        if (attach)
        {
            return null;
        }
        ExistingClientSession existing = lookup.apply(applicationId);
        if (existing == null)
        {
            return null;
        }
        AlreadyRunningContext ctx = new AlreadyRunningContext(alreadyRunningMessage(existing.launch));
        ctx.launchConfiguration = config.getName();
        ctx.configurationType = typeId;
        ctx.attach = Boolean.FALSE;
        ctx.project = projectName;
        return handleExistingClientSession(existing, applicationId, restartIfRunning, ctx);
    }

    @FunctionalInterface
    interface AttachBindingCheck
    {
        String validate(String projectName, String applicationId, String alias);
    }

    static String savedAttachBindingError(ILaunchConfiguration config, String typeId, String projectName,
        AttachBindingCheck bindingCheck) throws CoreException
    {
        if (!isManagedRemoteAttach(config, typeId))
        {
            return null;
        }
        String applicationId = config.getAttribute(LaunchConfigUtils.ATTR_APPLICATION_ID, (String) null);
        if (applicationId == null || applicationId.isBlank())
        {
            return ToolResult.error("The MCP Attach configuration has no saved application. Recreate it for the current branch.").toJson(); //$NON-NLS-1$
        }
        if (projectName.isBlank())
        {
            return ToolResult.error("The bound Attach configuration has no EDT project. Recreate it for the current branch.").toJson();
        }
        String alias = config.getAttribute(LaunchConfigUtils.ATTR_DEBUG_INFOBASE_ALIAS, (String) null);
        return bindingCheck.validate(projectName, applicationId, alias);
    }

    private static String validateSavedAttachBinding(String projectName, String applicationId, String alias)
    {
        IProject project = ProjectContext.of(projectName).project();
        return project == null ? ToolResult.error(ProjectContext.notFoundMessage(projectName)).toJson()
            : CreateLaunchConfigTool.validateAttachBinding(project, applicationId, alias);
    }

    private static boolean isManagedRemoteAttach(ILaunchConfiguration config, String typeId) throws CoreException
    {
        return LaunchConfigUtils.TYPE_REMOTE_RUNTIME.equals(typeId)
            && config.getAttribute(LaunchConfigUtils.ATTR_MCP_MANAGED_ATTACH, false);
    }

    private static final class AttachRefusal extends CoreException
    {
        private static final long serialVersionUID = 1L;

        AttachRefusal(String message)
        {
            super(new Status(IStatus.INFO, Activator.PLUGIN_ID, message));
        }
    }

    @FunctionalInterface
    interface LaunchDispatch
    {
        void run() throws CoreException;
    }

    // Validate at the dispatch boundary only: an earlier association lookup can see the previous
    // branch while EDT imports the checked-out model.
    static void dispatchWithAttachBinding(ILaunchConfiguration config, Function<String, String> checkoutReloadCheck,
        AttachBindingCheck bindingCheck, LaunchDispatch dispatch) throws CoreException
    {
        String typeId = LaunchConfigUtils.getConfigTypeId(config);
        if (!isManagedRemoteAttach(config, typeId))
        {
            dispatch.run();
            return;
        }

        if (!BranchBindingLock.tryLock())
        {
            throw new AttachRefusal("Refusing Attach: " + BranchBindingLock.busyReason()); //$NON-NLS-1$
        }

        try
        {
            String projectName = config.getAttribute(LaunchConfigUtils.ATTR_PROJECT_NAME, ""); //$NON-NLS-1$
            String branchTransition = BranchInfobaseBinding.attachBranchTransitionError(projectName, checkoutReloadCheck);
            if (branchTransition != null)
            {
                throw new AttachRefusal(branchTransition);
            }
            String refusal = savedAttachBindingError(config, typeId, projectName, bindingCheck);
            if (refusal != null)
            {
                String message = JsonParser.parseString(refusal).getAsJsonObject().get("error").getAsString(); //$NON-NLS-1$
                throw new AttachRefusal(message);
            }
            dispatch.run();
        }
        finally
        {
            BranchBindingLock.unlock();
        }
    }

    /** Resolves by-name targets supported here without expanding the shared debug lookup. */
    static NamedConfigurationResolution resolveNamedConfiguration(ILaunchManager launchManager,
            String configName)
    {
        ILaunchConfiguration config =
            LaunchConfigUtils.findLaunchConfigByName(launchManager, configName);
        if (config != null)
        {
            return NamedConfigurationResolution.config(config);
        }
        ILaunchConfiguration standalone = LaunchConfigUtils.findLaunchConfigByTypeAndName(
            launchManager, LaunchConfigUtils.STANDALONE_SERVER_LAUNCH_CONFIG_TYPE_ID, configName);
        if (standalone == null)
        {
            return NamedConfigurationResolution.notFound();
        }
        return NamedConfigurationResolution.config(standalone);
    }

    /** Whether the configuration type routes to the standalone-server service. */
    static boolean isStandaloneServerConfiguration(String typeId)
    {
        return LaunchConfigUtils.STANDALONE_SERVER_LAUNCH_CONFIG_TYPE_ID.equals(typeId);
    }

    /** Refuses parameters that require a runtime client before a standalone server is started. */
    static String standaloneOverridesRefusal(String configName, LaunchOverrides overrides)
    {
        if (overrides == null || overrides.isEmpty())
        {
            return null;
        }
        List<String> parameters = new ArrayList<>();
        if (!LaunchOverrides.blank(overrides.startupOption()))
        {
            parameters.add(KEY_STARTUP_OPTION);
        }
        if (!LaunchOverrides.blank(overrides.externalObjectProjectName()))
        {
            parameters.add(KEY_EXTERNAL_OBJECT_PROJECT_NAME);
        }
        if (!LaunchOverrides.blank(overrides.externalObjectName()))
        {
            parameters.add(KEY_EXTERNAL_OBJECT_NAME);
        }
        if (!LaunchOverrides.blank(overrides.automatedTestingMode()))
        {
            parameters.add(KEY_AUTOMATED_TESTING_MODE);
        }
        if (overrides.automatedTestingPort() != null)
        {
            parameters.add(KEY_AUTOMATED_TESTING_PORT);
        }
        String names = parameters.stream().map(name -> "'" + name + "'") //$NON-NLS-1$ //$NON-NLS-2$
            .collect(java.util.stream.Collectors.joining(", ")); //$NON-NLS-1$
        String subject = parameters.size() == 1 ? "Parameter " : "Parameters "; //$NON-NLS-1$ //$NON-NLS-2$
        String remove = parameters.size() == 1 ? "Remove it" : "Remove them"; //$NON-NLS-1$ //$NON-NLS-2$
        return ToolResult.error(subject + names + " cannot be used with standalone-server " //$NON-NLS-1$
            + "launch configuration '" + configName + "' because a standalone server starts " //$NON-NLS-1$ //$NON-NLS-2$
            + "no client. " + remove + " or use a runtime-client configuration.") //$NON-NLS-1$ //$NON-NLS-2$
            .toJson();
    }

    /**
     * Whether the caller ASKED for a pre-launch update. The schema default is true, so reading
     * the defaulted value would refuse every plain standalone start; only an explicit value counts.
     */
    static boolean explicitUpdateRequest(Map<String, String> params)
    {
        return params != null && params.containsKey("updateBeforeLaunch") //$NON-NLS-1$
            && JsonUtils.extractBooleanArgument(params, "updateBeforeLaunch", false); //$NON-NLS-1$
    }

    /** Whether the caller explicitly supplied a non-blank external-change policy. */
    static boolean explicitPolicyRequest(Map<String, String> params)
    {
        String value = JsonUtils.extractStringArgument(params, "externalInfobaseChanges"); //$NON-NLS-1$
        return params != null && params.containsKey("externalInfobaseChanges") //$NON-NLS-1$
            && value != null && !value.trim().isEmpty();
    }

    /** Refuses update options that the direct standalone-server start cannot honour. */
    static String standaloneUpdateRefusal(String configName, boolean updateRequested,
        boolean policyRequested, ExternalInfobaseChangesPolicy policy)
    {
        if (!updateRequested && !policyRequested)
        {
            return null;
        }
        if (updateRequested && policyRequested)
        {
            return ToolResult.error("Parameters 'updateBeforeLaunch' and " //$NON-NLS-1$
                + "'externalInfobaseChanges' cannot be honoured for standalone-server launch " //$NON-NLS-1$
                + "configuration '" + configName + "'. This direct route only starts the server " //$NON-NLS-1$ //$NON-NLS-2$
                + "and performs no database update. Run update_database with " //$NON-NLS-1$
                + "externalInfobaseChanges='" + policy.wireValue() //$NON-NLS-1$
                + "' first, then call launch with updateBeforeLaunch=false and omit " //$NON-NLS-1$
                + "externalInfobaseChanges.").toJson(); //$NON-NLS-1$
        }
        if (updateRequested)
        {
            return ToolResult.error("Parameter 'updateBeforeLaunch' cannot be true for " //$NON-NLS-1$
                + "standalone-server launch configuration '" + configName + "'. This direct " //$NON-NLS-1$ //$NON-NLS-2$
                + "route only starts the server and performs no database update. Run " //$NON-NLS-1$
                + "update_database first, then call launch with updateBeforeLaunch=false.") //$NON-NLS-1$
                .toJson();
        }
        return ToolResult.error("Parameter 'externalInfobaseChanges'='" + policy.wireValue() //$NON-NLS-1$
            + "' cannot be honoured for standalone-server launch configuration '" + configName //$NON-NLS-1$
            + "' because this direct route performs no database update. Run update_database " //$NON-NLS-1$
            + "with externalInfobaseChanges='" + policy.wireValue() //$NON-NLS-1$
            + "' first, then call launch with updateBeforeLaunch=false and omit " //$NON-NLS-1$
            + "externalInfobaseChanges.").toJson(); //$NON-NLS-1$
    }

    /** Starts a standalone server through its self-contained EDT service operation. */
    private String launchStandaloneServer(ILaunchConfiguration config, String configName,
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
                return standalonePreconditionError(configName, preparedLaunch.failure);
            }
            operation = LaunchLifecycleUtils.tryLaunchOperation(projectName, preparedLaunch.applicationId);
            if (operation.error() != null)
            {
                return ToolResult.error(operation.error()).toJson();
            }
            StartOutcome start = startStandaloneServerGuarded(configName, preparedLaunch.project,
                () -> preparedLaunch.applyPreflight(
                    StandaloneServerStateRecovery::retainPreparedStop),
                () -> startStandaloneServerWithPolicy(preparedLaunch.service,
                    preparedLaunch.lookup.server(), configName,
                    // EDT ignores this argument and always starts standalone servers in debug.
                    ILaunchManager.DEBUG_MODE, preparedLaunch.lookup.infobaseName(),
                    preparedLaunch.lookup.serverName(), preparedLaunch.portPolicy,
                    preparedLaunch.startClaim));
            if (start.failure() != null)
            {
                return standaloneStartFailure(start.failure(), start.portsReassigned(),
                    start.portReassignmentOutcomeUnknown());
            }
            return standaloneStartSuccess(configName, typeId, projectName,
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
        AtomicReference<StandalonePreparation> prepared = new AtomicReference<>();
        AtomicReference<StandalonePreparationStage> stage =
            new AtomicReference<>(StandalonePreparationStage.PROJECT);
        AtomicReference<IProject> resolvedProject = new AtomicReference<>();
        AtomicReference<String> applicationId = new AtomicReference<>();
        AtomicBoolean staleServerStopped = new AtomicBoolean();
        PreparationPublicationLock publicationLock = new PreparationPublicationLock();
        AtomicBoolean acceptingPreparation = new AtomicBoolean(true);
        Consumer<StandalonePreparation> publish = candidate -> publishStandalonePreparation(
            prepared, publicationLock, acceptingPreparation, candidate);
        BoundedJob.Result bounded;
        try
        {
            bounded = runStandalonePreparationBounded(configName, timeoutMs, monitor -> {
                ProjectContext context = ProjectContext.of(projectName);
                if (!context.exists())
                {
                    publish.accept(StandalonePreparation.failed(
                        ProjectContext.notFoundMessage(projectName)));
                    return;
                }
                if (!context.isOpen())
                {
                    publish.accept(StandalonePreparation.failed(
                        "Project is closed: " + projectName)); //$NON-NLS-1$
                    return;
                }
                resolvedProject.set(context.project());
                if (monitor.isCanceled())
                {
                    return;
                }

                stage.set(StandalonePreparationStage.APPLICATION_MANAGER);
                Activator activator = Activator.getDefault();
                IApplicationManager manager =
                    activator == null ? null : activator.getApplicationManager();
                if (monitor.isCanceled())
                {
                    return;
                }
                stage.set(StandalonePreparationStage.DELEGATE_APPLICATION);
                String resolvedId = LaunchLifecycleUtils.resolveDelegateApplicationId(config,
                    context.project(), manager);
                applicationId.set(resolvedId);
                if (monitor.isCanceled())
                {
                    return;
                }
                if (resolvedId == null || resolvedId.isEmpty())
                {
                    publish.accept(StandalonePreparation.failed(
                        "the configuration's application could not be resolved")); //$NON-NLS-1$
                    return;
                }
                if (manager == null)
                {
                    publish.accept(StandalonePreparation.failed(
                        "the EDT application manager is not available")); //$NON-NLS-1$
                    return;
                }

                try (LaunchOperation operation = LaunchLifecycleUtils.tryLaunchOperation(projectName, resolvedId))
                {
                    if (operation.error() != null)
                    {
                        publish.accept(StandalonePreparation.failed(operation.error()));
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
                        publish.accept(StandalonePreparation.failed("application '" + resolvedId //$NON-NLS-1$
                            + "' was not found in project " + projectName)); //$NON-NLS-1$
                        return;
                    }

                    stage.set(StandalonePreparationStage.SERVICE);
                    Object service = StandaloneServerSupport.acquireService();
                    if (monitor.isCanceled())
                    {
                        return;
                    }
                    if (service == null)
                    {
                        publish.accept(StandalonePreparation.failed(
                            "the EDT standalone-server service is not available")); //$NON-NLS-1$
                        return;
                    }
                    if (lookup.server() == null)
                    {
                        publish.accept(StandalonePreparation.failed(
                            "the application's standalone server could not be resolved")); //$NON-NLS-1$
                        return;
                    }

                    stage.set(StandalonePreparationStage.STALE_PREFLIGHT);
                    StandaloneServerStateRecovery.StartClaim startClaim;
                    try
                    {
                        StandaloneServerStateRecovery.ensureStartableWithinBound(context.project(),
                            lookup.application(), lookup.server(), resolvedId, manager, monitor,
                            () -> stage.set(StandalonePreparationStage.STALE_STOP),
                            () -> staleServerStopped.set(true));
                        stage.set(StandalonePreparationStage.START_CLAIM);
                        startClaim = StandaloneServerStateRecovery.claimStartWithinBound(
                            context.project(), resolvedId, lookup.server(), monitor);
                    }
                    catch (ApplicationException failure)
                    {
                        publish.accept(StandalonePreparation.preflightFailed(context.project(), resolvedId,
                            failure.getMessage(), staleServerStopped.get()));
                        return;
                    }
                    if (startClaim == null)
                    {
                        String failure = "the standalone server could not be claimed before starting; " //$NON-NLS-1$
                            + "another start may already own it or its ownership could not be confirmed"; //$NON-NLS-1$
                        publish.accept(staleServerStopped.get()
                            ? StandalonePreparation.preflightFailed(context.project(), resolvedId,
                                failure, true)
                            : StandalonePreparation.failed(failure));
                        return;
                    }
                    StandaloneServerPortConflictPolicy effectivePortPolicy =
                        DebugServerTargetSupport.isServerApplicationId(resolvedId)
                            ? requestedPortPolicy : null;
                    publish.accept(StandalonePreparation.ready(context.project(), resolvedId, lookup,
                        service, effectivePortPolicy, staleServerStopped.get(), startClaim));
                }
            });
        }
        catch (RuntimeException | Error failure)
        {
            StandalonePreparation abandoned = closeStandalonePreparationPublication(prepared,
                publicationLock, acceptingPreparation);
            if (abandoned != null)
            {
                abandoned.releaseUnstartedClaim();
            }
            throw failure;
        }

        StandalonePreparation published = closeStandalonePreparationPublication(prepared,
            publicationLock, acceptingPreparation);
        StandalonePreparation accepted = acceptPublishedStandalonePreparation(published, bounded);
        String resolvedId = applicationId.get();
        if (accepted != null)
        {
            return preserveCompletedStaleStop(accepted, resolvedProject.get(), resolvedId,
                staleServerStopped.get());
        }
        if (published != null)
        {
            published.releaseUnstartedClaim();
        }
        if (bounded.isSuccess())
        {
            return standalonePreparationFailure(resolvedProject.get(), resolvedId,
                staleServerStopped.get(),
                "the standalone-server precondition phase produced no result"); //$NON-NLS-1$
        }
        if (bounded.getFailure() != null
            && bounded.getOutcome() == BoundedJob.Outcome.COMPLETED)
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
        return finishIncompleteStandalonePreparation(resolvedProject.get(), resolvedId,
            staleServerStopped.get(), stage.get(), configName, projectName, timeoutMs, bounded);
    }

    /** Preserves a completed stop even when a previously published failure omitted that fact. */
    private static StandalonePreparation preserveCompletedStaleStop(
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

    /** Classifies an inconclusive preparation while retaining any stop it actually completed. */
    static StandalonePreparation finishIncompleteStandalonePreparation(IProject project,
        String applicationId, boolean staleServerStopped, StandalonePreparationStage stage,
        String configName, String projectName, long timeoutMs, BoundedJob.Result bounded)
    {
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
        String target = standalonePreparationTarget(stage, configName, projectName, applicationId);
        return standalonePreparationFailure(project, applicationId, staleServerStopped,
            StandaloneServerSupport.boundedPhaseFailure(target, timeoutMs, bounded));
    }

    /** Turns every failed exit after a completed stale stop into a restorable pre-flight failure. */
    private static StandalonePreparation standalonePreparationFailure(IProject project,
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
    private static void publishStandalonePreparation(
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
    private static StandalonePreparation closeStandalonePreparationPublication(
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

    /** Names the precondition call that owned the shared deadline when it elapsed. */
    private static String standalonePreparationTarget(StandalonePreparationStage stage,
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
        private final String failure;
        private final String preflightFailure;
        private final boolean staleServerStopped;
        private final StandaloneServerStateRecovery.StartClaim startClaim;

        private StandalonePreparation(IProject project, String applicationId,
            StandaloneServerSupport.ApplicationLookup lookup, Object service,
            StandaloneServerPortConflictPolicy portPolicy, String failure,
            String preflightFailure, boolean staleServerStopped,
            StandaloneServerStateRecovery.StartClaim startClaim)
        {
            this.project = project;
            this.applicationId = applicationId;
            this.lookup = lookup;
            this.service = service;
            this.portPolicy = portPolicy;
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
            return new StandalonePreparation(project, applicationId, lookup, service, portPolicy,
                null, null, staleServerStopped, startClaim);
        }

        static StandalonePreparation failed(String failure)
        {
            return new StandalonePreparation(null, null, null, null, null, failure, null, false,
                null);
        }

        static StandalonePreparation preflightFailed(IProject project, String applicationId,
            String failure, boolean staleServerStopped)
        {
            return new StandalonePreparation(project, applicationId, null, null, null, null,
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
                String notice = StandaloneServerStateRecovery.appendInconclusiveStartNotice(
                    outcome.failure(), configName);
                return new StartOutcome(standaloneInconclusiveAttemptError(configName,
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
        String reported = startAttempted ? standaloneAttemptError(configName, reason)
            : standalonePreconditionError(configName, reason);
        return new StartOutcome(reported, true, portsReassigned,
            portReassignmentOutcomeUnknown);
    }

    @FunctionalInterface
    interface RestorationAppender
    {
        String append(String original, IProject project, String launchConfigurationName);
    }

    /** Builds the completed standalone-server result with EDT's effective DEBUG mode. */
    static String standaloneStartSuccess(String configName, String typeId, String projectName,
        String applicationId, boolean portsReassigned)
    {
        ToolResult result = ToolResult.success()
            .put(KEY_LAUNCH_CONFIGURATION, configName)
            .put(KEY_CONFIGURATION_TYPE, typeId)
            .put(KEY_ATTACH, false)
            .put(KEY_MODE, MODE_DEBUG)
            .put(KEY_STATUS, "running") //$NON-NLS-1$
            .put(McpKeys.PROJECT, projectName)
            .put(McpKeys.APPLICATION_ID, applicationId);
        if (portsReassigned)
        {
            result.put(KEY_STANDALONE_SERVER_PORTS_REASSIGNED, true);
        }
        return result.put(McpKeys.MESSAGE, "Standalone server '" + configName //$NON-NLS-1$
                + "' is running in DEBUG mode. EDT starts standalone servers in DEBUG mode " //$NON-NLS-1$
                + "regardless of the requested mode. No database update was performed." //$NON-NLS-1$
                + (portsReassigned
                    ? " NOTE: the standalone server's ports were busy, so EDT moved it to free " //$NON-NLS-1$
                        + "ports and rewrote its configuration " //$NON-NLS-1$
                        + "(standaloneServerPortConflict=reassign) — clients must use the new address." //$NON-NLS-1$
                    : "")) //$NON-NLS-1$
            .toJson();
    }

    /** Carries a persistent port reassignment on the failed direct-start path as well. */
    static String standaloneStartFailure(String failure, boolean portsReassigned)
    {
        return standaloneStartFailure(failure, portsReassigned, false);
    }

    /** Carries either the observed port rewrite or an inconclusive mutation outcome. */
    static String standaloneStartFailure(String failure, boolean portsReassigned,
        boolean portReassignmentOutcomeUnknown)
    {
        if (portReassignmentOutcomeUnknown)
        {
            return ToolResult.markErrorWithUnknownMutationOutcome(failure);
        }
        if (!portsReassigned)
        {
            return failure;
        }
        String marked = ToolResult.markErrorAfterMutation(failure);
        try
        {
            JsonObject result = JsonParser.parseString(marked).getAsJsonObject();
            result.addProperty(KEY_STANDALONE_SERVER_PORTS_REASSIGNED, true);
            return ToolResult.toJsonStatic(result);
        }
        catch (RuntimeException e)
        {
            // All callers supply ToolResult JSON. Preserve an unexpected legacy payload rather than
            // replacing its error text with a parser failure.
            return marked;
        }
    }

    /** Arms the targeted port-conflict answer while the bounded service start is running. */
    static StartOutcome startStandaloneServerWithPolicy(Object service, Object server, String configName,
        String launchMode, String infobaseName, String serverName,
        StandaloneServerPortConflictPolicy portPolicy)
    {
        return startStandaloneServerWithPolicy(service, server, configName, launchMode, infobaseName,
            serverName, portPolicy, StandaloneServerSupport.SERVER_OPERATION_TIMEOUT_MS,
            StandaloneServerSupport.INCONCLUSIVE_START_GUARD_CAP_MS);
    }

    /** Production start that hands its preparation claim to the underlying Job lifecycle. */
    private static StartOutcome startStandaloneServerWithPolicy(Object service, Object server,
        String configName, String launchMode, String infobaseName, String serverName,
        StandaloneServerPortConflictPolicy portPolicy,
        StandaloneServerStateRecovery.StartClaim startClaim)
    {
        return startStandaloneServerWithPolicy(service, server, configName, launchMode, infobaseName,
            serverName, portPolicy, StandaloneServerSupport.SERVER_OPERATION_TIMEOUT_MS,
            StandaloneServerSupport.INCONCLUSIVE_START_GUARD_CAP_MS, startClaim);
    }

    /** Testable deadline form retaining both unattended-start guards under the same cleanup. */
    static StartOutcome startStandaloneServerWithPolicy(Object service, Object server, String configName,
        String launchMode, String infobaseName, String serverName,
        StandaloneServerPortConflictPolicy portPolicy, long timeoutMs, long cleanupCapMs)
    {
        return startStandaloneServerWithPolicy(service, server, configName, launchMode, infobaseName,
            serverName, portPolicy, timeoutMs, cleanupCapMs, null);
    }

    /** Same deadline form with an optional start claim sharing the deferred cleanup. */
    private static StartOutcome startStandaloneServerWithPolicy(Object service, Object server,
        String configName, String launchMode, String infobaseName, String serverName,
        StandaloneServerPortConflictPolicy portPolicy, long timeoutMs, long cleanupCapMs,
        StandaloneServerStateRecovery.StartClaim startClaim)
    {
        Runnable claimCleanup = startClaim == null ? null : startClaim::close;
        Runnable claimHandoff = startClaim == null ? null : startClaim::handoff;
        StandaloneServerSupport.GuardedStartResult result;
        try
        {
            result = StandaloneServerSupport.startServerGuarded(service, server,
                "Starting standalone server: " + configName, launchMode, infobaseName, //$NON-NLS-1$
                serverName, portPolicy, timeoutMs, cleanupCapMs, claimCleanup, claimHandoff);
        }
        catch (RuntimeException | Error failure)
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
            failure = appendPossiblePortReassignmentNotice(failure);
        }
        return new StartOutcome(failure, result.conclusive(), result.portsReassigned(),
            result.portReassignmentOutcomeUnknown());
    }

    /** Explains why a reassigning policy has an unknown mutation outcome after an in-flight start. */
    private static String appendPossiblePortReassignmentNotice(String failure)
    {
        String separator = failure.endsWith(".") || failure.endsWith("!") || failure.endsWith("?") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            ? " " : ". "; //$NON-NLS-1$ //$NON-NLS-2$
        return failure + separator + "The standalone server's ports may have been rewritten while " //$NON-NLS-1$
            + "the start continued under standaloneServerPortConflict='reassign'; check the " //$NON-NLS-1$
            + "standalone-server configuration before connecting or retrying."; //$NON-NLS-1$
    }

    /** Builds a precondition error without suggesting an inapplicable thin-client fallback. */
    static String standalonePreconditionError(String configName, String reason)
    {
        return ToolResult.error("Failed to start standalone server '" + configName + "': " //$NON-NLS-1$ //$NON-NLS-2$
            + reason).toJson();
    }

    /** Builds an attempted-start error with the measured thin-client fallback. */
    static String standaloneAttemptError(String configName, String reason)
    {
        String separator = reason.endsWith(".") || reason.endsWith("!") || reason.endsWith("?") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            ? " " : ". "; //$NON-NLS-1$ //$NON-NLS-2$
        return ToolResult.error("Failed to start standalone server '" + configName + "': " //$NON-NLS-1$ //$NON-NLS-2$
            + reason + separator + STANDALONE_THIN_CLIENT_FALLBACK).toJson();
    }

    /** Builds an inconclusive attempted-start error without recommending a duplicate start. */
    static String standaloneInconclusiveAttemptError(String configName, String reason)
    {
        String separator = reason.endsWith(".") || reason.endsWith("!") || reason.endsWith("?") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            ? " " : ". "; //$NON-NLS-1$ //$NON-NLS-2$
        return ToolResult.error("Failed to start standalone server '" + configName + "': " //$NON-NLS-1$ //$NON-NLS-2$
            + reason + separator
            + StandaloneServerStateRecovery.inconclusiveStartGuidance(configName)).toJson();
    }

    /** Result of the supported-plus-diagnostic by-name lookup. */
    private static final class NamedConfigurationResolution
    {
        private final ILaunchConfiguration config;
        private final String error;

        private NamedConfigurationResolution(ILaunchConfiguration config, String error)
        {
            this.config = config;
            this.error = error;
        }

        static NamedConfigurationResolution config(ILaunchConfiguration config)
        {
            return new NamedConfigurationResolution(config, null);
        }

        static NamedConfigurationResolution notFound()
        {
            return new NamedConfigurationResolution(null, null);
        }

        ILaunchConfiguration config()
        {
            return config;
        }

        String error()
        {
            return error;
        }
    }

    /**
     * Runtime-client DB-update preflight for the by-name path. Returns a ready
     * error-JSON string when the project is not ready or the deferred update cannot
     * proceed ({@link #updateDatabaseIfNeeded}), or {@code null} to proceed.
     */
    private String runUpdatePreflight(boolean isAttach, boolean updateBeforeLaunch, String configProject,
        String effectiveAppId)
    {
        if (!isAttach && updateBeforeLaunch && configProject != null && !configProject.isEmpty())
        {
            String notReady = ProjectStateChecker.checkReadyOrError(configProject);
            if (notReady != null)
            {
                return ToolResult.error(notReady).toJson();
            }
            String updateError = updateDatabaseIfNeeded(configProject, effectiveAppId);
            if (updateError != null)
            {
                return ToolResult.error(updateError).toJson();
            }
        }
        return null;
    }

    /** Builds the by-name response with testing settings from the dispatched configuration. */
    private String buildLaunchSuccess(ILaunchConfiguration config, String typeId, boolean isAttach, // NOSONAR one argument per independent caller-visible decision; a parameter object would only rename them
        String configProject, String effectiveAppId, LaunchOverrides overrides,
        LaunchOverrides.Prepared prepared, String mode)
    {
        ToolResult result = ToolResult.success()
            .put(KEY_LAUNCH_CONFIGURATION, config.getName())
            .put(KEY_CONFIGURATION_TYPE, typeId)
            .put(KEY_ATTACH, isAttach)
            .put(KEY_MODE, mode)
            .put(KEY_STATUS, "launching") //$NON-NLS-1$
            .put(McpKeys.MESSAGE, startingMessage(mode, isAttach));
        if (configProject != null && !configProject.isEmpty())
        {
            result.put(McpKeys.PROJECT, configProject);
        }
        if (effectiveAppId != null)
        {
            result.put(McpKeys.APPLICATION_ID, effectiveAppId);
        }
        return echoOverrides(result, overrides, prepared, config).toJson();
    }

    /** Returns a mode-appropriate asynchronous-launch status message. */
    private static String startingMessage(String mode, boolean isAttach)
    {
        if (isAttach)
        {
            return "Attach debug session is connecting — poll debug_status to confirm it is " //$NON-NLS-1$
                + "running, then wait_for_break to block until a breakpoint is hit."; //$NON-NLS-1$
        }
        String then = MODE_RUN.equals(mode) ? "." : ", then use wait_for_break."; //$NON-NLS-1$ //$NON-NLS-2$
        return (MODE_RUN.equals(mode) ? "Run" : "Debug") //$NON-NLS-1$ //$NON-NLS-2$
            + " session is starting asynchronously; this call does NOT wait for it. When the configuration " //$NON-NLS-1$
            + "changed, EDT first updates the infobase (minutes on a large configuration; debug_status " //$NON-NLS-1$
            + "state 'starting'), then starts the 1C client. Poll debug_status until the launch state is " //$NON-NLS-1$
            + "'running'" + then + " Do not terminate_launch or relaunch while it is starting: that interrupts " //$NON-NLS-1$ //$NON-NLS-2$
            + "the load and leaves an EDT error dialog."; //$NON-NLS-1$
    }

    /** Reports effective testing settings and applied startup overrides, without asserting readiness. */
    private static ToolResult echoOverrides(ToolResult result, LaunchOverrides overrides,
        LaunchOverrides.Prepared prepared, ILaunchConfiguration config)
    {
        try
        {
            String testingMode = config.getAttribute(LaunchConfigUtils.ATTR_AUTOMATED_TESTING_MODE, ""); //$NON-NLS-1$
            if (LaunchConfigUtils.VALUE_AUTOMATED_TESTING_TEST_CLIENT.equals(testingMode)
                || LaunchConfigUtils.VALUE_AUTOMATED_TESTING_TEST_MANAGER.equals(testingMode))
            {
                result.put(KEY_AUTOMATED_TESTING_MODE, testingMode);
                if (LaunchConfigUtils.VALUE_AUTOMATED_TESTING_TEST_CLIENT.equals(testingMode))
                {
                    result.put(KEY_AUTOMATED_TESTING_PORT, overrides.effectiveAutomatedTestingPort(config));
                }
            }
        }
        catch (CoreException e) // Response enrichment must not fail an already-dispatched launch.
        {
            // Leave unreadable settings absent.
        }
        if (!LaunchOverrides.blank(overrides.startupOption()))
        {
            result.put(KEY_STARTUP_OPTION, overrides.startupOption());
        }
        // The RESOLVED name, so the echo names what is running - a qualified request resolves to
        // a bare name, and that bare name is what was stamped onto the launch.
        String resolved = prepared.resolvedExternalObjectName();
        if (!LaunchOverrides.blank(resolved))
        {
            result.put(KEY_EXTERNAL_OBJECT_PROJECT_NAME, overrides.externalObjectProjectName());
            result.put(KEY_EXTERNAL_OBJECT_NAME, resolved);
        }
        return result;
    }

    /**
     * Legacy path: launch a runtime-client config matched by project+application.
     */
    private String launch(String projectName, String applicationId, boolean updateBeforeLaunch, // NOSONAR one argument per independent caller-visible decision; a parameter object would only rename them
        boolean restartIfRunning, ExternalInfobaseChangesPolicy policy,
        StandaloneServerPortConflictPolicy portPolicy, LaunchOverrides overrides,
        LaunchOverrides.Prepared prepared, String mode, WindowRequest windowRequest)
    {
        LaunchOperation operation = null;
        try
        {
            ProjectContext ctx = ProjectContext.of(projectName);

            if (!ctx.exists())
            {
                return ToolResult.error(ProjectContext.notFoundMessage(projectName)).toJson();
            }

            if (!ctx.isOpen())
            {
                return ToolResult.error("Project is closed: " + projectName).toJson(); //$NON-NLS-1$
            }

            IProject project = ctx.project();
            operation = LaunchLifecycleUtils.tryLaunchOperation(projectName, applicationId);
            if (operation.error() != null)
            {
                return ToolResult.error(operation.error()).toJson();
            }

            // Verify application exists and get its name
            IApplicationManager appManager = Activator.getDefault().getApplicationManager();
            ApplicationResolution appResolution = resolveApplication(project, applicationId, appManager);
            if (appResolution.error != null)
            {
                return appResolution.error;
            }
            String applicationName = appResolution.applicationName;
            IApplication application = appResolution.application;

            // Unified existing-session decision (see helper): a live DEBUG client target
            // OR a debug-target-less RUN-mode launch short-circuits; a standalone-SERVER
            // session sharing this app id does NOT. Returns null to fall through and
            // (re)launch, otherwise the short-circuit / already-running payload.
            String existingSessionResult =
                handleExistingByAppSession(applicationId, projectName, restartIfRunning);
            if (existingSessionResult != null)
            {
                return existingSessionResult;
            }

            // Resolve the launch configuration BEFORE the database update, so a missing
            // configuration refuses at once instead of after a long update.
            ILaunchManager launchManager = DebugPlugin.getDefault().getLaunchManager();
            if (launchManager == null)
            {
                return ToolResult.error("Launch manager is not available").toJson(); //$NON-NLS-1$
            }

            // Get launch configuration type
            ILaunchConfigurationType configType = launchManager
                    .getLaunchConfigurationType(LaunchConfigUtils.LAUNCH_CONFIG_TYPE_ID);
            if (configType == null)
            {
                return ToolResult.error("Launch configuration type not found: " //$NON-NLS-1$
                        + LaunchConfigUtils.LAUNCH_CONFIG_TYPE_ID).toJson();
            }

            // Find matching launch configuration via the shared helper.
            ILaunchConfiguration matchingConfig = LaunchConfigUtils.findLaunchConfig(
                    launchManager, configType, projectName, applicationId);

            // A configuration without a binding runs against the project's default application.
            String unboundHint = ""; //$NON-NLS-1$
            if (matchingConfig == null)
            {
                List<ILaunchConfiguration> unbound =
                    LaunchConfigUtils.findUnboundLaunchConfigs(launchManager, configType, projectName);
                UnboundChoice choice = UnboundChoice.NONE;
                if (!unbound.isEmpty())
                {
                    LaunchLifecycleUtils.DefaultApplicationLookup lookup = LaunchLifecycleUtils
                        .resolveDefaultApplication(project, null, appManager, ApplicationSupport.LOOKUP_TIMEOUT_MS);
                    choice = chooseUnboundConfig(unbound, applicationId, lookup.inconclusive() ? null : lookup.id());
                }
                if (choice.error() != null)
                {
                    ToolResult errorResult = ToolResult.error(choice.error());
                    errorResult.put("availableConfigurations", listAvailableConfigs(launchManager)); //$NON-NLS-1$
                    return errorResult.toJson();
                }
                matchingConfig = choice.config();
                unboundHint = choice.hint();
            }

            if (matchingConfig == null)
            {
                ToolResult errorResult = ToolResult.error("No launch configuration found for project '" //$NON-NLS-1$
                    + projectName + "' and application '" + applicationName + "' (" //$NON-NLS-1$ //$NON-NLS-2$
                    + applicationId + "). " + unboundHint + "Create one with create_launch_config, " //$NON-NLS-1$ //$NON-NLS-2$
                    + "or pass launchConfigurationName to start an existing configuration."); //$NON-NLS-1$
                errorResult.put("availableConfigurations", listAvailableConfigs(launchManager)); //$NON-NLS-1$
                return errorResult.toJson();
            }

            String windowRefusal = ClientWindowLaunch.configurationRefusal(matchingConfig, windowRequest);
            if (windowRefusal != null) { return windowRefusal; }

            // An unbound configuration's launch is tracked under its own id, not the application's.
            String trackedId = LaunchConfigUtils.getApplicationIdFor(matchingConfig);
            boolean unboundMatch = trackedId != null && !trackedId.equals(applicationId);
            if (unboundMatch)
            {
                String existingUnbound = handleExistingByAppSession(trackedId, projectName, restartIfRunning);
                if (existingUnbound != null)
                {
                    return existingUnbound;
                }
            }

            // The infobase update itself runs in EDT's launch delegate; this only refuses what
            // that path cannot recover from - see runPreLaunchUpdateStep.
            if (appManager != null && application != null)
            {
                String updateError = runPreLaunchUpdateStep(project, applicationId,
                    appManager, updateBeforeLaunch);
                if (updateError != null)
                {
                    return ToolResult.error(updateError).toJson();
                }
            }

            final String configName = matchingConfig.getName();
            Activator.logInfo("Launching " + mode + ": config=" + configName //$NON-NLS-1$ //$NON-NLS-2$
                + ", project=" + projectName //$NON-NLS-1$
                + ", application=" + applicationId); //$NON-NLS-1$

            // Delegate-criterion duplicate guard — same supplement as
            // the by-name path: catch a UI-started / target-manager-only DEBUG session
            // the ILaunchManager guards above cannot see, BEFORE config.launch raises
            // the human "Debug session already exists" modal. See
            // handleDelegateDuplicateSession.
            String dupResult = handleDelegateDuplicateSession(matchingConfig, projectName,
                false, LaunchConfigUtils.getConfigTypeId(matchingConfig), restartIfRunning);
            if (dupResult != null)
            {
                return dupResult;
            }

            // See the by-name path: applied last so the guards above read the saved config.
            // This path is runtime-client by construction, so isAttach is false.
            LaunchOverrides.Applied applied = prepared.applyTo(matchingConfig, false);
            if (applied.errorJson != null)
            {
                return applied.errorJson;
            }

            boolean watchDialogs = dialogWatchNeeded(updateBeforeLaunch, false, projectName, applicationId);
            LaunchOperation dispatchOperation = operation;
            operation = null;
            ClientWindowLaunch.Execution windowExecution = startClientWindow(dispatchOperation, () ->
                ClientWindowLaunch.start(applied.config, windowRequest,
                eclipseLaunchMode(mode), updateBeforeLaunch, policy, portPolicy, prepared,
                windowConfig -> performLaunch(windowConfig, updateBeforeLaunch, policy, portPolicy, eclipseLaunchMode(mode))));
            String launchError = windowExecution.error();
            if (launchError != null)
            {
                return ToolResult.error("Failed to launch " + mode + " session: " //$NON-NLS-1$ //$NON-NLS-2$
                    + launchError).toJson();
            }

            String message = startingMessage(mode, false);
            if (unboundMatch)
            {
                message = "Started '" + configName + "', which is not bound to an application, so EDT runs it " //$NON-NLS-1$ //$NON-NLS-2$
                    + "against the project's default application " + applicationId + "; debug tools track " //$NON-NLS-1$ //$NON-NLS-2$
                    + "it as applicationId '" + trackedId + "'. " + message; //$NON-NLS-1$ //$NON-NLS-2$
            }
            return windowExecution.decorate(reportLaunchDialogs(echoOverrides(ToolResult.success()
                .put(McpKeys.PROJECT, projectName)
                .put(McpKeys.APPLICATION_ID, unboundMatch ? trackedId : applicationId)
                .put(KEY_LAUNCH_CONFIGURATION, configName)
                .put(KEY_CONFIGURATION_TYPE, LaunchConfigUtils.getConfigTypeId(matchingConfig))
                .put(KEY_ATTACH, false), overrides, prepared, applied.config)
                .put(KEY_MODE, mode)
                .put(KEY_STATUS, "launching") //$NON-NLS-1$
                .put(McpKeys.MESSAGE, message)
                .toJson(), watchDialogs, EdtDialogs.getInstance()));
        }
        catch (Exception e)
        {
            Activator.logError("Unexpected error during launch", e); //$NON-NLS-1$
            return ToolResult.error(
                "Unexpected error: " + PlatformFailures.describe(e)).toJson(); //$NON-NLS-1$
        }
        finally
        {
            if (operation != null) { operation.close(); }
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

    private static boolean dialogWatchNeeded(boolean updateBeforeLaunch, boolean attach,
        String projectName, String applicationId)
    {
        if (!shouldWatchDialogs(updateBeforeLaunch, attach, ApplicationUpdateState.UNKNOWN)
            || LaunchLifecycleUtils.workbenchDisplayOrNull() == null)
        {
            return false;
        }
        EdtDialogs.getInstance().ensureInstalled();
        IApplicationManager manager = Activator.getDefault() != null
            ? Activator.getDefault().getApplicationManager() : null;
        if (manager == null || projectName == null || applicationId == null)
        {
            return true;
        }
        IProject project = ProjectContext.of(projectName).project();
        var read = ApplicationSupport.readBounded("Read launch update state", applicationId, 200,
            () -> manager.getApplication(project, applicationId)
                .map(manager::getUpdateState).orElse(ApplicationUpdateState.UNKNOWN));
        try
        {
            return shouldWatchDialogs(updateBeforeLaunch, attach,
                read.concluded() ? read.valueOrRethrow() : ApplicationUpdateState.UNKNOWN);
        }
        catch (Exception e)
        {
            return true;
        }
    }

    static boolean shouldWatchDialogs(boolean updateBeforeLaunch, boolean attach, ApplicationUpdateState state)
    {
        return !updateBeforeLaunch && !attach && state != ApplicationUpdateState.UPDATED;
    }

    static String reportLaunchDialogs(String result, boolean watch, EdtDialogs observer)
    {
        JsonArray dialogs = observer.awaitDialogs(watch, 750);
        if (dialogs.isEmpty())
        {
            return result;
        }
        JsonObject response = JsonParser.parseString(result).getAsJsonObject();
        response.add("edtDialogs", dialogs);
        return response.toString();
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
                        Activator.logWarning("Error checking application: " + failure);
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
                Activator.logError("Error checking application", e); //$NON-NLS-1$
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
     * Unified existing-session decision for the project+applicationId path — the SAME
     * CLIENT-typed-thread-discriminated detector + restartIfRunning handling the by-name
     * path uses, so both call styles behave identically. A live DEBUG client target OR a
     * debug-target-less RUN-mode launch short-circuits (the legacy already-running guard);
     * a standalone-SERVER session sharing this app id — even a debug-mode one with a live
     * SERVER-typed thread — does NOT (the client proceeds and attaches). To force a fresh
     * launch when restartIfRunning is false, terminate_launch first.
     *
     * @param applicationId the application id to match an existing client session on
     * @param projectName the project name echoed into the already-running payload
     * @param restartIfRunning whether to terminate an existing client and relaunch
     * @return the short-circuit / already-running payload, or {@code null} to fall through
     *     and (re)launch (no existing client, or restartIfRunning terminated the old one)
     */
    private String handleExistingByAppSession(String applicationId, String projectName,
        boolean restartIfRunning)
    {
        ExistingClientSession existingByApp =
            LaunchLifecycleUtils.resolveExistingClientSession(applicationId);
        if (existingByApp != null)
        {
            ILaunchConfiguration activeConfig = existingByApp.launch != null
                ? existingByApp.launch.getLaunchConfiguration() : null;
            AlreadyRunningContext runningCtx = new AlreadyRunningContext(alreadyRunningMessage(existingByApp.launch));
            runningCtx.project = projectName;
            runningCtx.attach = Boolean.FALSE;
            if (activeConfig != null)
            {
                runningCtx.launchConfiguration = activeConfig.getName();
            }
            String shortCircuit = handleExistingClientSession(existingByApp, applicationId,
                restartIfRunning, runningCtx);
            if (shortCircuit != null)
            {
                return shortCircuit;
            }
            // restartIfRunning=true: the old client was terminated — fall through
            // and relaunch.
        }
        return null;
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
     * runs in EDT's launch delegate ({@link LaunchLifecycleUtils#deferredUpdatePreflight}).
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
    private String updateDatabaseIfNeeded(String projectName, String applicationId)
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
        IApplicationManager appManager = Activator.getDefault().getApplicationManager();
        if (appManager == null)
        {
            return null;
        }
        // EDT's launch delegate updates the infobase inside the launch Job; see runPreLaunchUpdateStep.
        return LaunchLifecycleUtils.deferredUpdatePreflight(project, applicationId, appManager).orElse(null);
    }

    /**
     * The pre-launch DB-update step of the project+applicationId path, with the
     * server-application gate. Returns {@code null} to proceed with
     * the launch, or an error message that aborts the call.
     *
     * <ul>
     *   <li>{@code updateBeforeLaunch=false} — documented opt-out: no programmatic
     *       update is run (and {@link #performLaunch} leaves the update confirmer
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
     *       stale — is auto-pressed by the confirmer {@link #performLaunch} arms
     *       exactly when {@code updateBeforeLaunch=true}. Trade-off: the synchronous
     *       "stale IB" refusal disappears for server apps (the update happens
     *       asynchronously inside the launch); failures surface via
     *       {@code debug_status} / the EDT log — matching EDT-native UX.</li>
     *   <li>Any other (file / client-server infobase) application — the update is deferred the
     *       same way, so the call returns "launching" at once and {@code debug_status} reports
     *       {@code state: starting} until the client is up. Only an unreadable or missing
     *       application, or an update already running, refuses synchronously
     *       ({@link LaunchLifecycleUtils#deferredUpdatePreflight}).</li>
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
            Activator.logInfo("launch: server application: deferring DB update to the " //$NON-NLS-1$
                + "launch delegate's coordinated path (auto-confirmed): applicationId=" //$NON-NLS-1$
                + applicationId);
            return null;
        }
        return LaunchLifecycleUtils.deferredUpdatePreflight(project, applicationId, appManager).orElse(null);
    }

    /**
     * The single existing-CLIENT-session handler all {@code ILaunchManager}-sourced
     * call sites funnel through, so {@code restartIfRunning} is honored identically
     * everywhere:
     * <ul>
     *   <li>{@code restartIfRunning=false} (default) → returns the
     *       {@code alreadyRunning:true} short-circuit JSON (no launch), carrying the
     *       identity fields the caller supplied.</li>
     *   <li>{@code restartIfRunning=true} → non-interactively terminates the existing
     *       client session (its live DEBUG target, or — for a RUN-mode launch — the
     *       launch) via the shared
     *       {@link LaunchLifecycleUtils#terminateExistingSessionAndWait} /
     *       {@link LaunchLifecycleUtils#terminateExistingLaunchAndWait} helpers
     *       (terminate + {@code forgetApplication} + ≤3s wait), then returns
     *       {@code null} so the caller relaunches — exactly what the target-manager
     *       path ({@link #handleDelegateDuplicateSession}) already does.</li>
     * </ul>
     *
     * @param session the resolved live client session (never {@code null})
     * @param applicationId the application id under which the session was found
     * @param restartIfRunning the flag from the request
     * @param ctx identity fields to echo into the {@code alreadyRunning} payload
     * @return the short-circuit JSON, or {@code null} to proceed with the launch
     */
    String handleExistingClientSession(ExistingClientSession session, String applicationId,
        boolean restartIfRunning, AlreadyRunningContext ctx)
    {
        if (!restartIfRunning)
        {
            Activator.logInfo("launch short-circuit (alreadyRunning): applicationId=" //$NON-NLS-1$
                + applicationId + ", mode=" + session.mode //$NON-NLS-1$
                + ", config=" + ctx.launchConfiguration); //$NON-NLS-1$
            return ctx.buildAlreadyRunning(session.mode, applicationId).toJson();
        }

        // restartIfRunning: stop the existing client session non-interactively, then
        // proceed. resolveExistingClientSession only ever returns a real client (a
        // DEBUG target with a live CLIENT-typed thread, or a RUN-mode launch), NEVER
        // a server/profiling target — a debug-mode standalone server's live thread is
        // typed SERVER and is filtered out — so this terminate can never kill a debug
        // server.
        if (session.liveTarget != null)
        {
            Activator.logInfo("launch restartIfRunning: terminating existing client debug " //$NON-NLS-1$
                + "target: applicationId=" + applicationId); //$NON-NLS-1$
            LaunchLifecycleUtils.terminateExistingSessionAndWait(session.liveTarget, applicationId);
        }
        else if (LaunchLifecycleUtils.emptyLaunch(session.launch))
        {
            // Cancelling a start interrupts EDT's infobase synchronization and leaves an error dialog.
            if (StartingLaunches.startJobActive(session.launch))
            {
                return ToolResult.error(stillStartingRefusal(StartingLaunches.phase(session.launch))).toJson();
            }
            // The start ended without a client (or is foreign): remove what is left of it.
            Activator.logInfo("launch restartIfRunning: removing a launch whose start ended without a client: " //$NON-NLS-1$
                + "applicationId=" + applicationId); //$NON-NLS-1$
            String refusal = cancelStartingLaunch(session.launch, applicationId, CANCEL_WAIT_MS);
            if (refusal != null)
            {
                return ToolResult.error(refusal).toJson();
            }
        }
        else
        {
            Activator.logInfo("launch restartIfRunning: terminating existing client launch " //$NON-NLS-1$
                + "(mode=" + session.mode + "): applicationId=" + applicationId); //$NON-NLS-1$ //$NON-NLS-2$
            LaunchLifecycleUtils.terminateExistingLaunchAndWait(session.launch, applicationId);
        }
        return null;
    }

    /** How long restartIfRunning waits for a cancelled launch job to stop. */
    static final long CANCEL_WAIT_MS = 30_000;

    static final String STARTING_NOT_STOPPED_MESSAGE =
        "The previous launch of this configuration is still starting and did not stop within " //$NON-NLS-1$
            + CANCEL_WAIT_MS / 1000 + " s of being cancelled (a database update, or an EDT dialog - check " //$NON-NLS-1$
            + "edt_dialog action=list). It stays cancelled, and a client it still starts is terminated when " //$NON-NLS-1$
            + "it ends; retry restartIfRunning=true then."; //$NON-NLS-1$

    static final String CLIENT_NOT_STOPPED_MESSAGE =
        "The previous launch started a 1C client while being cancelled, and that client did not confirm " //$NON-NLS-1$
            + "termination. No new client was started; retry terminate_launch, then launch."; //$NON-NLS-1$

    static final String FOREIGN_STARTING_MESSAGE =
        "The existing launch of this configuration has no 1C client yet and was not started by this tool " //$NON-NLS-1$
            + "(EDT's UI), so it may still be starting and cannot be cancelled safely. Wait for its client " //$NON-NLS-1$
            + "(or answer its dialog - edt_dialog action=list) and retry restartIfRunning=true, or remove the " //$NON-NLS-1$
            + "launch in EDT's Debug view."; //$NON-NLS-1$

    /**
     * Eclipse removes a cancelled launch even after its delegate started the client, and an abandoned launch
     * then throws; a client of a launch no longer registered is undiscoverable, so this tool's launch job
     * terminates it whatever way the call ended and whoever is still waiting.
     */
    static void endOrphanedLaunch(org.eclipse.debug.core.ILaunch launch, boolean registered)
    {
        endOrphanedLaunch(launch, registered, l -> {
            DebugPlugin debug = DebugPlugin.getDefault();
            if (debug != null)
            {
                debug.getLaunchManager().addLaunch(l);
            }
        });
    }

    static void endOrphanedLaunch(org.eclipse.debug.core.ILaunch launch, boolean registered,
        java.util.function.Consumer<org.eclipse.debug.core.ILaunch> reRegister)
    {
        if (launch != null && !registered && launch.hasChildren())
        {
            Activator.logInfo("launch: terminating a client its removed launch left behind: " //$NON-NLS-1$
                + launch.getLaunchConfiguration());
            if (!LaunchLifecycleUtils.terminateExistingLaunchAndWait(launch, null))
            {
                // Unconfirmed: register it again so terminate_launch and the launch guard can still find it.
                Activator.logWarning("launch: the client of a removed launch did not confirm termination; " //$NON-NLS-1$
                    + "re-registered it so it stays discoverable: " + launch.getLaunchConfiguration()); //$NON-NLS-1$
                if (!launch.isTerminated())
                {
                    reRegister.accept(launch);
                }
            }
        }
    }

    /** Whether the launch manager still lists the launch. */
    static boolean isRegistered(org.eclipse.debug.core.ILaunch launch)
    {
        DebugPlugin debug = DebugPlugin.getDefault();
        if (debug == null || launch == null)
        {
            return false;
        }
        for (org.eclipse.debug.core.ILaunch registered : debug.getLaunchManager().getLaunches())
        {
            if (registered == launch)
            {
                return true;
            }
        }
        return false;
    }

    /** Records a launch whose delegate has returned inside this tool's launch job. */
    static void recordFinishedLaunch(org.eclipse.debug.core.ILaunch launch)
    {
        StartingLaunches.markDelegateReturned(launch);
    }

    /**
     * Ends a launch that has no client yet. This tool's launch job for the configuration is cancelled and
     * awaited (the delegate checks the monitor before starting the client, and Eclipse removes a cancelled
     * launch even when a client did start), so a client started past that check is terminated, not
     * orphaned. An empty launch whose delegate has not returned in this tool's job may still be starting
     * elsewhere and is left alone.
     *
     * @return {@code null} once the old launch is gone, else the refusal text
     */
    static String cancelStartingLaunch(org.eclipse.debug.core.ILaunch launch, String applicationId, long waitMs)
    {
        switch (StartingLaunches.cancel(launch, applicationId, waitMs))
        {
            case JOB_STILL_RUNNING:
                return STARTING_NOT_STOPPED_MESSAGE;
            case FOREIGN:
                return FOREIGN_STARTING_MESSAGE;
            case CLIENT_NOT_STOPPED:
                return CLIENT_NOT_STOPPED_MESSAGE;
            default:
                return null;
        }
    }

    /** Refusal for restartIfRunning over a launch EDT is still starting: cancelling it breaks the start. */
    static String stillStartingRefusal(StartingLaunches.Phase phase)
    {
        return "The previous launch of this configuration is still starting (state: " + phase.token() //$NON-NLS-1$
            + "), so it was not restarted. " + StartingLaunches.note(phase) //$NON-NLS-1$
            + " To abort the start anyway, call terminate_launch with force=true."; //$NON-NLS-1$
    }

    /**
     * Identity fields echoed into an {@code alreadyRunning:true} short-circuit so the
     * unified {@link #handleExistingClientSession} can build a per-call-site payload
     * that matches what each legacy guard emitted (output-schema parity). Optional
     * fields ({@code null}/empty) are omitted.
     */
    static final class AlreadyRunningContext
    {
        String launchConfiguration;
        String configurationType;
        Boolean attach;
        String project;
        final String message;

        AlreadyRunningContext(String message)
        {
            this.message = message;
        }

        ToolResult buildAlreadyRunning(String mode, String applicationId)
        {
            ToolResult already = ToolResult.success()
                .put("alreadyRunning", true) //$NON-NLS-1$
                .put("mode", mode) //$NON-NLS-1$
                .put(McpKeys.MESSAGE, message);
            if (launchConfiguration != null && !launchConfiguration.isEmpty())
            {
                already.put(KEY_LAUNCH_CONFIGURATION, launchConfiguration);
            }
            if (configurationType != null && !configurationType.isEmpty())
            {
                already.put(KEY_CONFIGURATION_TYPE, configurationType);
            }
            if (attach != null)
            {
                already.put(KEY_ATTACH, attach.booleanValue());
            }
            if (project != null && !project.isEmpty())
            {
                already.put(McpKeys.PROJECT, project);
            }
            if (applicationId != null && !applicationId.isEmpty())
            {
                already.put(McpKeys.APPLICATION_ID, applicationId);
            }
            return already;
        }
    }

    /** Short-circuit for a session whose debug target outlived its exited 1C client process. */
    static final String CLIENT_EXITED_MESSAGE =
        "The launch still holds a debug session, but its 1C client process has exited; EDT has not " //$NON-NLS-1$
            + "finished ending the session (seen after terminating while profiling). terminate_launch " //$NON-NLS-1$
            + "may time out on it; pass restartIfRunning=true to replace it."; //$NON-NLS-1$

    /** The already-running message, naming the exited-client case instead of claiming a live client. */
    static String alreadyRunningMessage(org.eclipse.debug.core.ILaunch launch)
    {
        if (LaunchLifecycleUtils.emptyLaunch(launch))
        {
            StartingLaunches.Phase phase = StartingLaunches.phase(launch);
            return phase.starting() && StartingLaunches.startJobActive(launch)
                ? "The launch is still starting (state: " + phase.token() + "). " + StartingLaunches.note(phase) //$NON-NLS-1$ //$NON-NLS-2$
                : EMPTY_LAUNCH_MESSAGE;
        }
        return LaunchLifecycleUtils.clientExited(launch) ? CLIENT_EXITED_MESSAGE : ALREADY_RUNNING_MESSAGE;
    }

    /** Short-circuit for a launch that has neither a client process nor a debug target yet. */
    static final String EMPTY_LAUNCH_MESSAGE =
        "The launch is registered but has no 1C client process or debug target: it is still starting " //$NON-NLS-1$
            + "(a database update, or an EDT dialog - check edt_dialog action=list) or was cancelled at a " //$NON-NLS-1$
            + "dialog. Pass restartIfRunning=true to replace it (a launch started from EDT's UI must finish starting " //$NON-NLS-1$
            + "first)."; //$NON-NLS-1$

    /** Default short-circuit message for a still-running client session. */
    private static final String ALREADY_RUNNING_MESSAGE =
        "Launch configuration is already running — skipped re-launch. " //$NON-NLS-1$
            + "Call terminate_launch first, or pass restartIfRunning=true, to start a fresh session."; //$NON-NLS-1$

    /**
     * Detects a live runtime-client DEBUG session for {@code config}'s
     * {@code (project, delegate-app-id)} the EXACT way EDT's
     * {@code RuntimeClientLaunchDelegate.checkExistingDebugSessions} does — via
     * {@link DebugServerTargetSupport#findRuntimeClientDebugTarget} over the target
     * manager's {@code listDebugTargets()} set, keyed on the delegate's app id
     * ({@code ATTR_APPLICATION_ID} else {@code getDefaultApplication(project)}, see
     * {@link LaunchLifecycleUtils#resolveDelegateApplicationId}). This is the primary
     * duplicate-session guard: it fires BEFORE {@code config.launch} can raise the human
     * "Debug session already exists" code-1003 modal that hangs an unattended call.
     *
     * <ul>
     *   <li>No live duplicate → returns {@code null}; the caller proceeds to launch.</li>
     *   <li>Duplicate found, {@code restartIfRunning=false} (default) → returns the
     *       {@code alreadyRunning:true} short-circuit JSON (no dialog, no launch),
     *       consistent with the documented contract.</li>
     *   <li>Duplicate found, {@code restartIfRunning=true} → terminates the existing
     *       session NON-interactively, {@code forgetApplication}s it, waits up to
     *       ~3s for process death, then returns {@code null} so the caller relaunches.</li>
     * </ul>
     *
     * @return the short-circuit JSON, or {@code null} to proceed with the launch
     */
    private String handleDelegateDuplicateSession(ILaunchConfiguration config, String projectName,
        boolean isAttach, String typeId, boolean restartIfRunning)
    {
        String delegateAppId = LaunchLifecycleUtils.resolveDelegateApplicationId(config, projectName);
        IDebugTarget existing =
            DebugServerTargetSupport.findRuntimeClientDebugTarget(projectName, delegateAppId);
        if (existing == null)
        {
            return null;
        }

        // Defensive re-assert: findRuntimeClientDebugTarget already
        // required a live CLIENT-typed thread, but if the matched target lost its last
        // live client thread between detection and now it is no longer a client — do
        // NOT short-circuit or terminate; just proceed to launch.
        if (DebugServerTargetSupport.findFirstLiveClientThread(existing) == null)
        {
            Activator.logInfo("launch: target-manager match has no live CLIENT-typed thread " //$NON-NLS-1$
                + "(server/profiling target) — not short-circuiting; proceeding: project=" //$NON-NLS-1$
                + projectName + ", applicationId=" + delegateAppId); //$NON-NLS-1$
            return null;
        }

        // Funnel through the SAME restartIfRunning-aware handler the ILaunchManager
        // guards use, so the flag is honored identically across every path. The
        // matched target carries a live CLIENT-typed thread, so the handler's terminate
        // path stops a real client, never a debug server.
        ExistingClientSession session = new ExistingClientSession(existing.getLaunch(), existing,
            ILaunchManager.DEBUG_MODE);
        AlreadyRunningContext ctx = new AlreadyRunningContext(LaunchLifecycleUtils.clientExited(existing.getLaunch())
            ? CLIENT_EXITED_MESSAGE
            : "Debug session is already running (detected via EDT's debug target manager — e.g. a " //$NON-NLS-1$
                + "UI-started 'Debug As' session) — skipped re-launch to avoid the 'Debug session " //$NON-NLS-1$
                + "already exists' modal. Call terminate_launch first, or pass " //$NON-NLS-1$
                + "restartIfRunning=true, to start a fresh session."); //$NON-NLS-1$
        ctx.launchConfiguration = config.getName();
        ctx.configurationType = typeId;
        ctx.attach = Boolean.valueOf(isAttach);
        ctx.project = projectName;
        // Force mode "debug" in the short-circuit payload (this path is the runtime-
        // client DEBUG delegate) regardless of the synthetic launch's reported mode.
        return handleExistingClientSession(session, delegateAppId, restartIfRunning, ctx);
    }

    /**
     * The actionable message for a launch that was stopped by a modal this plugin auto-answered —
     * a standalone-server port conflict (the server never started) or an external-changes dialog
     * cancelled while the launch delegate performed the DB update — or {@code null} when neither
     * happened.
     *
     * @param policy the policy the call ran with (may be {@code null})
     * @param conflicts the cancel window opened around the launch
     * @return the message, or {@code null}
     */
    private static String declinedConflictMessage(ExternalInfobaseChangesPolicy policy,
        LaunchUpdateDialogAutoConfirmer.ConflictWatch conflicts)
    {
        if (conflicts == null)
        {
            return null;
        }
        // A standalone-server launch STARTS its server first, so a busy port stops it before the
        // DB update is even reached. That modal is auto-cancelled (it would otherwise hang the
        // launch Job forever), and EDT then reports a bare cancellation — checked first because it
        // is the earlier, more specific cause: nothing about the caller's data was declined.
        if (conflicts.portConflicted())
        {
            return LaunchUpdateDialogAutoConfirmer.portConflictError(conflicts.portConflictDetail(),
                conflicts.portConflictReason());
        }
        // Consulted ONLY when this launch armed the external-changes matcher: the window also
        // covers the port matcher (armed even with updateBeforeLaunch=false), and an
        // unattributed cancel from a concurrent operation is not this launch's declined update.
        if (policy == null || !conflicts.cancelled())
        {
            return null;
        }
        return ExternalInfobaseChangesPolicy.declinedUpdateError(policy, conflicts.reason());
    }

    /** Describes a launch delegate that returned normally after cancelling its monitor. */
    static String abandonedLaunchMessage(String configName, String reason)
    {
        String prefix = "Launch of '" + configName //$NON-NLS-1$
            + "' was abandoned by EDT (the launch delegate cancelled it)"; //$NON-NLS-1$
        if (reason == null || reason.isEmpty())
        {
            return prefix + "; no reason was logged."; //$NON-NLS-1$
        }
        return prefix + ". EDT logged while it ran: " + reason //$NON-NLS-1$
            + ". That error may belong to another operation running at the same time."; //$NON-NLS-1$
    }

    /**
     * The port-conflict policy this launch may act on: the caller's choice when the launch targets a
     * STANDALONE-SERVER application, {@code null} (matcher unarmed) otherwise.
     *
     * <p>A file or client-server application cannot raise that modal, and an arm held for the whole
     * of such a launch would claim a dialog belonging to a concurrent — or manual — server start.
     *
     * <p>The test uses the DELEGATE-resolved id ({@code ATTR_APPLICATION_ID}, else the project's
     * default application), NOT the synthetic {@code launch:<name>} form: a runtime-client
     * configuration with no application binding is exactly the shape that reaches a standalone
     * server through the project default, and gating on the synthetic id would leave the matcher
     * unarmed in the very case it exists for.
     *
     * @param config the configuration being launched (may be {@code null})
     * @param requested the policy the caller passed (may be {@code null})
     * @return the policy to arm with, or {@code null} to leave the matcher unarmed
     */
    static StandaloneServerPortConflictPolicy standaloneServerPortPolicy(
        ILaunchConfiguration config, StandaloneServerPortConflictPolicy requested)
    {
        if (requested == null || config == null)
        {
            return null;
        }
        try
        {
            String projectName = config.getAttribute(LaunchConfigUtils.ATTR_PROJECT_NAME, ""); //$NON-NLS-1$
            String delegateAppId =
                LaunchLifecycleUtils.resolveDelegateApplicationId(config, projectName);
            return DebugServerTargetSupport.isServerApplicationId(delegateAppId)
                ? requested : null;
        }
        catch (CoreException e) // NOSONAR an unreadable config must not arm the writing answer
        {
            return null;
        }
    }

    /**
     * Stores a failure of the fire-and-forget launch so {@code debug_status} can report it, tagged
     * with the configuration and application it belongs to (a {@code debug_status} filtered by
     * application must not surface someone else's failure).
     *
     * @param config the launch configuration that was started (may be {@code null})
     * @param message the actionable message, never {@code null}
     */
    private static void recordAsyncFailure(ILaunchConfiguration config, String message)
    {
        String name = null;
        String applicationId = null;
        if (config != null)
        {
            name = config.getName();
            applicationId = LaunchConfigUtils.getApplicationIdFor(config);
        }
        AsyncLaunchOutcomes.record(name, applicationId, message);
    }

    /**
     * Resolves BOTH attribution names for the application this launch configuration targets — the
     * infobase name EDT states in its "Infobase \"<name>\" configuration was changed…" conflict
     * modal, and the WST server name its port-conflict modal quotes — so the launch-time
     * auto-confirmer window can be armed with ATTRIBUTABLE names. Best-effort: absent names simply
     * refuse the writing answer.
     *
     * <p>HALF the bounded reads (#622). Each name previously cost a delegate-id resolution PLUS an
     * application read, and a launch needs both — four wedge-prone reads for two strings taken off
     * ONE application. Here the delegate id is resolved once and one application read serves both
     * names.
     *
     * <p><b>The two steps keep INDEPENDENT bounds, each the one it already had</b> — the
     * delegate-id step {@link ApplicationSupport#LOOKUP_TIMEOUT_MS}, the attribution read
     * {@link LaunchLifecycleUtils#ATTRIBUTION_LOOKUP_TIMEOUT_MS}. Sharing one budget was tried and
     * reverted: a slow first step left the second with milliseconds, so the name came back
     * {@code null} and {@code LaunchUpdateDialogAutoConfirmer.attributableAnswer} silently
     * downgraded the caller's {@code externalInfobaseChanges} policy to {@code cancel}. Halving
     * the read COUNT is the win here; squeezing each read's deadline only re-creates the failure
     * the names exist to prevent.
     *
     * @param config the launch configuration about to be started (may be {@code null})
     * @return the names, never {@code null}; {@code inconclusive()} separates "no such name" from
     *     "the read did not answer"
     */
    static LaunchLifecycleUtils.AttributionNames launchAttributionNames(ILaunchConfiguration config)
    {
        // Remote Attach does not update the infobase or start a server. Its application lookup
        // belongs exclusively to the guarded dispatch, after the checkout reload check.
        if (config == null
            || LaunchConfigUtils.TYPE_REMOTE_RUNTIME.equals(LaunchConfigUtils.getConfigTypeId(config)))
        {
            return LaunchLifecycleUtils.attributionNames(null, null, null);
        }
        try
        {
            String projectName = config.getAttribute(LaunchConfigUtils.ATTR_PROJECT_NAME, ""); //$NON-NLS-1$
            ProjectContext ctx = ProjectContext.of(projectName);
            if (!ctx.isOpen())
            {
                return LaunchLifecycleUtils.attributionNames(null, null, null);
            }
            // The DELEGATE application, the same one standaloneServerPortPolicy resolves (a
            // synthetic "launch:<name>" id is known to no IApplicationManager). An unanswered
            // default lookup stays inconclusive rather than becoming a definitive "no name".
            return LaunchLifecycleUtils.delegateAttributionNames(config, ctx.project(),
                Activator.getDefault().getApplicationManager());
        }
        catch (Exception e) // NOSONAR a best-effort hint must never break the launch
        {
            // A raised read answered nothing: unknown, not absent.
            return LaunchLifecycleUtils.attributionUnanswered();
        }
    }

    /**
     * Launches the given configuration asynchronously.
     *
     * <p>Uses a direct {@code config.launch(launchMode, monitor)} — not
     * {@code DebugUITools.launch} — because the latter may open modal dialogs
     * (save-prompt, perspective-switch, already-running-confirmation) that
     * block the MCP worker thread indefinitely and eventually close the HTTP
     * socket. {@code debug_yaxunit_tests} uses the same direct path.
     *
     * <p>The launch runs in a BACKGROUND {@link Job} — never
     * on the SWT UI thread — and this method returns immediately: it does NOT
     * wait for the 1C client to finish starting. The previous {@code asyncExec}
     * dispatch ran the ENTIRE {@code RuntimeClientLaunchDelegate.doLaunch} —
     * including the standalone-server non-debug→debug stop+restart, which takes
     * minutes — ON the UI thread, freezing the whole workbench ("not responding",
     * pale window) for that whole time. A manual EDT launch never freezes because
     * {@code DebugUIPlugin.launchInBackground} runs the launch in a background Job;
     * this Job mirrors that exact shape: {@link Job#INTERACTIVE} priority, no
     * scheduling rule, neither {@code setUser} nor {@code setSystem} — so it shows
     * in the Progress view like EDT's own launches. The delegate's modals
     * self-marshal to the UI thread ({@code syncCall}), so they still appear there
     * and the armed auto-confirmer (whose {@link Display} filter fires on the UI
     * thread regardless of which thread ran {@code launch()}) still presses them.
     * Callers therefore report {@code status: "launching"}; readiness is observed
     * separately via {@code debug_status} / {@code wait_for_break}.
     *
     * <p>Because the launch now runs after this method returns, any failure can no
     * longer be surfaced synchronously to the caller — it is logged from inside the
     * Job body ({@link #runLaunchJobBody}) and reflected in the Job's result
     * {@link IStatus}. Only the synchronous (headless, no workbench) path can
     * still return an error message.
     *
     * <p>The {@code config.launch(...)} call is always wrapped in
     * {@link LaunchUpdateDialogAutoConfirmer#arm(boolean, boolean)}/{@link LaunchUpdateDialogAutoConfirmer#disarm(boolean, boolean)}.
     * Two independently-gated matchers share one {@link Display} filter:
     * <ul>
     *   <li>the "Application update" matcher is armed only when
     *       {@code autoConfirmUpdateDialog} is {@code true}. Even though the
     *       pre-launch update ({@code updateApplicationIfNeeded}) normally leaves the
     *       IB {@code UPDATED} so the EDT launch delegate skips its modal, an IB whose
     *       DB config is genuinely behind (e.g. a restructure the delegate re-detects)
     *       can still pop the "Update then run / Run without update" dialog; while
     *       armed the filter auto-presses its default ("Update then run") button.</li>
     *   <li>the code-1003 "debug session already exists" matcher is armed only
     *       for debug launches (independent of
     *       {@code autoConfirmUpdateDialog}). With {@code restartIfRunning=true} and a
     *       {@code terminate()} that times out, the relaunch can still race a residual
     *       1003 modal; auto-pressing its "Keep existing and start new" button (located
     *       by label — never the destructive default "stop existing and start new")
     *       keeps an unattended call from hanging. Pressing it performs NO DB update,
     *       so it does not undo the {@code updateBeforeLaunch=false} opt-out.</li>
     * </ul>
     * The arm/disarm runs INSIDE the Job body's try/finally — both are thread-safe
     * from any thread (counters under a lock + a {@code syncExec} reconcile), and
     * the dialog shells are always created on the UI thread, so the filter fires
     * there no matter which thread ran the launch. The MCP worker has already
     * returned, so the server is never hung.
     *
     * <p>Callers pass {@code updateBeforeLaunch} for {@code autoConfirmUpdateDialog}:
     * with {@code updateBeforeLaunch=false} the documented contract is that the
     * platform "may then show that modal" — auto-pressing the UPDATE dialog's default
     * button would silently perform the very DB update the caller disabled, so the
     * UPDATE matcher is NOT armed and that dialog is left for a human. The 1003
     * matcher, which performs no update, stays armed regardless.
     *
     * <p>Package-private (not {@code private}) so the headless unit tests can
     * exercise the synchronous fallback directly.
     *
     * @return {@code null} when the launch was scheduled (or, in a headless test
     *         with no UI thread, completed) successfully; otherwise an error message.
     */
    String performLaunch(ILaunchConfiguration config, boolean autoConfirmUpdateDialog,
        ExternalInfobaseChangesPolicy policy)
    {
        // Kept so the unit seam stays three-argument: the port-conflict answer then defaults
        // to CANCEL, the behaviour that predates the parameter.
        return performLaunch(config, autoConfirmUpdateDialog, policy,
            StandaloneServerPortConflictPolicy.DEFAULT);
    }

    /**
     * Same launch, additionally choosing how EDT's standalone-server port-conflict modal is
     * answered while the launch starts the server.
     *
     * @param portPolicy the port-conflict answer for this launch (may be {@code null} = default)
     */
    String performLaunch(ILaunchConfiguration config, boolean autoConfirmUpdateDialog,
        ExternalInfobaseChangesPolicy policy, StandaloneServerPortConflictPolicy portPolicy)
    {
        return performLaunch(config, autoConfirmUpdateDialog, policy, portPolicy,
            ILaunchManager.DEBUG_MODE);
    }

    /**
     * Same launch, additionally selecting Eclipse's debug or run launch mode.
     *
     * @param launchMode {@link ILaunchManager#DEBUG_MODE} or {@link ILaunchManager#RUN_MODE}
     */
    String performLaunch(ILaunchConfiguration config, boolean autoConfirmUpdateDialog,
        ExternalInfobaseChangesPolicy policy, StandaloneServerPortConflictPolicy portPolicy,
        String launchMode)
    {
        try (LaunchOperation operation = configuredLaunchOperation(config))
        {
            if (operation != null && operation.error() != null) { return operation.error(); }
            return performLaunchLocked(config, autoConfirmUpdateDialog, policy, portPolicy, launchMode);
        }
    }

    /** Owns the caller's lease through dispatch, then adjusts windows after releasing it. */
    static ClientWindowLaunch.Execution startClientWindow(LaunchOperation operation,
        java.util.function.Supplier<ClientWindowLaunch.Started> dispatch)
    {
        ClientWindowLaunch.Started started;
        try (operation)
        {
            if (operation != null && operation.error() != null)
            {
                return new ClientWindowLaunch.Execution(operation.error(), Map.of());
            }
            started = dispatch.get();
        }
        return started.finish();
    }

    private String performLaunchLocked(ILaunchConfiguration config, boolean autoConfirmUpdateDialog,
        ExternalInfobaseChangesPolicy policy, StandaloneServerPortConflictPolicy portPolicy,
        String launchMode)
    {
        // Workbench-aware probe: never creates a display. It
        // decides Job-vs-headless ONLY: with a live workbench the launch is
        // dispatched as a background Job; a truly headless runtime takes the
        // synchronous fallback below instead of scheduling work nothing observes.
        Display display = LaunchLifecycleUtils.workbenchDisplayOrNull();
        if (display != null && !display.isDisposed())
        {
            // Fire-and-forget in a background Job (mirroring EDT's own
            // DebugUIPlugin.launchInBackground): returns control to the MCP worker
            // immediately, keeps the EDT UI thread free — a minutes-long delegate
            // (e.g. the standalone-server mode-switch restart) no longer freezes
            // the workbench. The launch outcome can no longer be returned to the
            // caller, so the Job body logs it and reports it as its result status.
            Job job = new Job("Launching " + config.getName()) //$NON-NLS-1$
            {
                @Override
                protected IStatus run(IProgressMonitor monitor)
                {
                    return runLaunchJobBody(config, autoConfirmUpdateDialog, policy, portPolicy,
                        launchMode, monitor);
                }

                @Override
                public boolean belongsTo(Object family)
                {
                    // restartIfRunning cancels a still-starting launch of the same configuration.
                    return config.equals(family);
                }
            };
            job.setPriority(Job.INTERACTIVE);
            McpJobs.schedule(job);
            return null;
        }
        // No workbench (headless tests): launch synchronously and surface errors.
        // The infobase auth-dialog suppression is held across the synchronous connect for
        // the same #230 reason as the async Job body above (kept symmetric with the
        // arm/disarm pattern; a no-op headless where no dialog can appear).
        // The conflict matcher follows the same opt-out as the update matcher. It matters
        // most for a STANDALONE-SERVER application: there the pre-launch update is deferred to
        // EDT's launch delegate, so this window is the ONLY one covering that update.
        // Resolved ONCE, both names together, and reused for the disarm: reading again later could
        // return a different server if the configuration was rebound meanwhile, and the arm would
        // then never be released by the value it was taken with.
        LaunchLifecycleUtils.AttributionNames names = launchAttributionNames(config);
        String launchInfobase = names.infobaseName();
        String launchServer = names.serverName();
        ExternalInfobaseChangesPolicy launchPolicy = autoConfirmUpdateDialog ? policy : null;
        StandaloneServerPortConflictPolicy launchPortPolicy = standaloneServerPortPolicy(config,
            portPolicy);
        boolean debugMode = ILaunchManager.DEBUG_MODE.equals(launchMode);
        boolean autoConfirmerArmed = LaunchUpdateDialogAutoConfirmer.arm(autoConfirmUpdateDialog,
            debugMode, autoConfirmUpdateDialog, launchPolicy, launchInfobase, launchPortPolicy,
            launchServer);
        InfobaseAuthDialogSuppressor.markActivityStart();
        try
        {
            dispatchWithAttachBinding(config, ProjectStateChecker::checkoutReloadErrorOrNull,
                LaunchTool::validateSavedAttachBinding,
                () -> recordFinishedLaunch(StandaloneServerStateRecovery.launchWithRecovery(config, launchMode, null)));
            return null;
        }
        catch (AttachRefusal e)
        {
            Activator.logInfo(e.getMessage());
            return e.getMessage();
        }
        catch (CoreException e)
        {
            Activator.logError("Error launching " + launchMode + " session", e); //$NON-NLS-1$ //$NON-NLS-2$
            return e.getMessage();
        }
        finally
        {
            InfobaseAuthDialogSuppressor.markActivityEnd();
            if (autoConfirmerArmed)
            {
                LaunchUpdateDialogAutoConfirmer.disarm(autoConfirmUpdateDialog, debugMode,
                    autoConfirmUpdateDialog, launchPolicy, launchInfobase, launchPortPolicy,
                    launchServer);
            }
        }
    }

    /**
     * The body of the background launch {@link Job} — the
     * seam {@link #performLaunch} schedules and the headless unit tests exercise
     * directly. Arms the {@link LaunchUpdateDialogAutoConfirmer} (update matcher
     * gated on {@code autoConfirmUpdateDialog}, code-1003 matcher debug-only —
     * the same flags the asyncExec dispatch used), runs the launch, and ALWAYS
     * releases any acquired arm in {@code finally} — both calls are thread-safe from a Job thread.
     *
     * <p>Failures are logged and returned as ERROR; a plain unreasoned delegate cancellation
     * is recorded and returned as CANCEL without an error-log entry.
     *
     * @param config the launch configuration to start
     * @param autoConfirmUpdateDialog arm the "Application update" matcher
     * @param monitor the Job's progress monitor, passed through to
     *        {@code config.launch} so the Progress view shows the delegate's steps
     * @return OK on success, CANCEL on plain unreasoned delegate cancellation, else an error status
     */
    static IStatus runLaunchJobBody(ILaunchConfiguration config, boolean autoConfirmUpdateDialog,
        ExternalInfobaseChangesPolicy policy, IProgressMonitor monitor)
    {
        // Kept so the unit seam (and any caller that does not care) stays four-argument: the
        // port-conflict answer then defaults to CANCEL, which is the behaviour that predates it.
        return runLaunchJobBody(config, autoConfirmUpdateDialog, policy,
            StandaloneServerPortConflictPolicy.DEFAULT, monitor);
    }

    /**
     * Same Job body, additionally choosing how EDT's standalone-server port-conflict modal is
     * answered while this launch starts the server.
     *
     * @param portPolicy the port-conflict answer for this launch (may be {@code null} = default)
     */
    static IStatus runLaunchJobBody(ILaunchConfiguration config, boolean autoConfirmUpdateDialog, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
        ExternalInfobaseChangesPolicy policy, StandaloneServerPortConflictPolicy portPolicy,
        IProgressMonitor monitor)
    {
        return runLaunchJobBody(config, autoConfirmUpdateDialog, policy, portPolicy,
            ILaunchManager.DEBUG_MODE, monitor);
    }

    /**
     * Same Job body, additionally selecting Eclipse's debug or run launch mode.
     *
     * @param launchMode {@link ILaunchManager#DEBUG_MODE} or {@link ILaunchManager#RUN_MODE}
     */
    static IStatus runLaunchJobBody(ILaunchConfiguration config, boolean autoConfirmUpdateDialog, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
        ExternalInfobaseChangesPolicy policy, StandaloneServerPortConflictPolicy portPolicy,
        String launchMode, IProgressMonitor monitor)
    {
        try (LaunchOperation operation = configuredLaunchOperation(config))
        {
            if (operation != null && operation.error() != null)
            {
                recordAsyncFailure(config, operation.error());
                return new Status(IStatus.ERROR, Activator.PLUGIN_ID, operation.error());
            }
            return runLaunchJobBodyLocked(config, autoConfirmUpdateDialog, policy, portPolicy,
                launchMode, monitor);
        }
    }

    private static LaunchOperation configuredLaunchOperation(ILaunchConfiguration config)
    {
        String project = LaunchConfigUtils.readAttribute(config, LaunchConfigUtils.ATTR_PROJECT_NAME, "");
        // Target-less low-level launches (including Attach) have no infobase to guard.
        if (project == null || project.isBlank()) { return null; }
        String applicationId = LaunchLifecycleUtils.resolveDelegateApplicationId(config, project);
        if (applicationId == null && LaunchConfigUtils.isAttachConfig(config)) { return null; }
        return LaunchLifecycleUtils.tryLaunchOperation(project, applicationId);
    }

    private static IStatus runLaunchJobBodyLocked(ILaunchConfiguration config, boolean autoConfirmUpdateDialog,
        ExternalInfobaseChangesPolicy policy, StandaloneServerPortConflictPolicy portPolicy,
        String launchMode, IProgressMonitor monitor)
    {
        // Auto-confirm EDT's blocking launch modals for the duration of this
        // single launch only. The "Application update" modal is pressed
        // only when the caller did NOT opt out of the DB update; the
        // code-1003 "debug session already exists" modal is auto-confirmed only
        // in debug mode (it is independent of the update opt-out). Manual EDT
        // launches outside this window still prompt.
        // Resolved ONCE, both names together, before anything uses them: the window, the arm and
        // its release must all carry the SAME name. Read twice, a rebound configuration (or one
        // best-effort lookup that momentarily fails) would address the window to one server and
        // the arm to another, and the arm would never be released by the value it was taken with.
        LaunchLifecycleUtils.AttributionNames names = launchAttributionNames(config);
        String launchInfobase = names.infobaseName();
        // The window lasts as long as the launch - minutes for a standalone-server mode switch -
        // so it must never answer a dialog blind. That is handled where the arm is recorded: an arm
        // whose infobase name could not be resolved (a by-name config with no persisted application
        // id) is degraded to 'cancel', which still answers the modal but writes nothing.
        ExternalInfobaseChangesPolicy launchPolicy = autoConfirmUpdateDialog ? policy : null;
        StandaloneServerPortConflictPolicy launchPortPolicy = standaloneServerPortPolicy(config,
            portPolicy);
        // This Job is where a STANDALONE-SERVER application's DB update actually happens (it is
        // deferred to EDT's launch delegate), so an external-changes dialog can be cancelled here —
        // long after launch returned "launching". The window records that outcome so
        // debug_status can report it; without it the caller would see a successful dispatch and
        // then simply no session, with the reason only in the workspace log.
        // Only a launch that actually ARMED the conflict matcher opens a window. An Attach
        // performs no DB update and passes no policy; giving it a window would let an unattributed
        // cancel from a concurrent launch be recorded as an Attach failure.
        // Opened for every launch that can START a server, NOT only for one that also performs
        // a DB update (review of #435): with updateBeforeLaunch=false launchPolicy is null, yet the
        // port-conflict matcher is armed and can refuse the launch - without a window that refusal
        // reached nobody. "policy != null" is the non-Attach signal (the caller passes null for an
        // Attach, which attaches to a running server and never starts one).
        String launchServer = names.serverName();
        boolean debugMode = ILaunchManager.DEBUG_MODE.equals(launchMode);
        // The window is told whether the names are null because there are none or because the
        // lookup expired: a cancel caused by the second is worth retrying, one caused by the
        // first is not, and only the window can still tell them apart.
        LaunchUpdateDialogAutoConfirmer.ConflictWatch conflicts = policy == null
            ? null
            : LaunchUpdateDialogAutoConfirmer.beginConflictWatch(launchInfobase, launchServer,
                names.inconclusive());
        LaunchAbortReason abortReason = LaunchAbortReason.open(launchInfobase);
        boolean autoConfirmerArmed = LaunchUpdateDialogAutoConfirmer.arm(autoConfirmUpdateDialog,
            debugMode, autoConfirmUpdateDialog, launchPolicy, launchInfobase, launchPortPolicy,
            launchServer);
        // Keep the infobase auth-dialog suppression active for the WHOLE async launch
        // (#230). This launch is fire-and-forget: tool.execute() has already returned and
        // stamped lastActivityEndMillis, and with updateBeforeLaunch=false there is no
        // synchronous preflight connect — the FIRST (and only) infobase connect happens
        // right here in config.launch, which can run for minutes (e.g. the standalone-
        // server mode-switch restart). The in-flight counter — not the short trailing
        // grace window — must therefore cover it, so a "Configure Infobase access Settings"
        // dialog raised by this connect (missing/wrong stored creds) is still auto-cancelled
        // instead of hanging the unattended call (mirrors the arm/disarm pattern above).
        // The counter is global, so movement proves only that a dialog appeared while this call ran.
        long accessDialogsBefore = InfobaseAuthDialogSuppressor.accessSettingsAutoCancelCount();
        InfobaseAuthDialogSuppressor.markActivityStart();
        // Every launch the delegate returned, kept even when the call then throws.
        java.util.List<org.eclipse.debug.core.ILaunch> started = new java.util.ArrayList<>();
        try
        {
            dispatchWithAttachBinding(config, ProjectStateChecker::checkoutReloadErrorOrNull,
                LaunchTool::validateSavedAttachBinding,
                () -> StandaloneServerStateRecovery.launchWithRecovery(config, launchMode, monitor,
                    () -> abandonedLaunchMessage(config.getName(), abortReason.reason()), started::add));
            String declined = declinedConflictMessage(launchPolicy, conflicts);
            if (declined != null)
            {
                declined = appendAccessSettingsDialogFailure(declined, accessDialogsBefore,
                    InfobaseAuthDialogSuppressor.accessSettingsAutoCancelCount());
                recordAsyncFailure(config, declined);
                Activator.logError(ERR_ASYNC_PREFIX + declined, null);
                // The launch itself did not throw, but the update inside it wrote nothing.
                return new Status(IStatus.ERROR, Activator.PLUGIN_ID, declined);
            }
            return Status.OK_STATUS;
        }
        catch (AttachRefusal e)
        {
            recordAsyncFailure(config, e.getMessage());
            Activator.logInfo(e.getMessage());
            return e.getStatus();
        }
        catch (CoreException e)
        {
            // Recorded, not just logged: this Job's caller was answered "launching" long ago, so the
            // log is the only place the reason would otherwise exist. A cancelled conflict is
            // preferred over the delegate's own message: it is the actual cause AND it names the
            // knob that would have let the launch through.
            String declined = declinedConflictMessage(launchPolicy, conflicts);
            if (declined != null)
            {
                declined = appendAccessSettingsDialogFailure(declined, accessDialogsBefore,
                    InfobaseAuthDialogSuppressor.accessSettingsAutoCancelCount());
                recordAsyncFailure(config, declined);
                Activator.logError(ERR_ASYNC_PREFIX + e.getMessage(), e);
                return new Status(IStatus.ERROR, Activator.PLUGIN_ID, declined, e);
            }
            if (StandaloneServerStateRecovery.isAbandonedLaunch(e))
            {
                long accessDialogsAfter = InfobaseAuthDialogSuppressor.accessSettingsAutoCancelCount();
                String message = appendAccessSettingsDialogFailure(e.getMessage(),
                    accessDialogsBefore, accessDialogsAfter);
                recordAsyncFailure(config, message);
                if (StandaloneServerStateRecovery.isPlainAbandonedLaunch(e)
                    && abortReason.reason() == null && accessDialogsAfter == accessDialogsBefore)
                {
                    Activator.logInfo("launch cancelled asynchronously: " + message); //$NON-NLS-1$
                    return new Status(IStatus.CANCEL, Activator.PLUGIN_ID, message);
                }
                Activator.logError(ERR_ASYNC_PREFIX + message, e);
                return new Status(IStatus.ERROR, Activator.PLUGIN_ID, message, e);
            }
            String recorded = appendAccessSettingsDialogFailure(ERR_ASYNC_PREFIX + e.getMessage(),
                accessDialogsBefore, InfobaseAuthDialogSuppressor.accessSettingsAutoCancelCount());
            recordAsyncFailure(config, recorded);
            Activator.logError(ERR_ASYNC_PREFIX + e.getMessage(), e);
            return appendAccessSettingsDialogFailure(e.getStatus(), accessDialogsBefore,
                InfobaseAuthDialogSuppressor.accessSettingsAutoCancelCount());
        }
        catch (Throwable t)
        {
            // Never let the Job die on an uncaught exception — it would vanish
            // without a trace for the MCP caller. Log + report an error status.
            String declined = declinedConflictMessage(launchPolicy, conflicts);
            if (declined != null)
            {
                declined = appendAccessSettingsDialogFailure(declined, accessDialogsBefore,
                    InfobaseAuthDialogSuppressor.accessSettingsAutoCancelCount());
                recordAsyncFailure(config, declined);
                Activator.logError(ERR_ASYNC_PREFIX + t.getMessage(), t);
                return new Status(IStatus.ERROR, Activator.PLUGIN_ID, declined, t);
            }
            String message = appendAccessSettingsDialogFailure(ERR_ASYNC_PREFIX + t.getMessage(),
                accessDialogsBefore, InfobaseAuthDialogSuppressor.accessSettingsAutoCancelCount());
            recordAsyncFailure(config, message);
            Activator.logError(ERR_ASYNC_PREFIX + t.getMessage(), t);
            return new Status(IStatus.ERROR, Activator.PLUGIN_ID, message, t);
        }
        finally
        {
            for (org.eclipse.debug.core.ILaunch launch : started)
            {
                endOrphanedLaunch(launch, isRegistered(launch));
                recordFinishedLaunch(launch);
            }
            InfobaseAuthDialogSuppressor.markActivityEnd();
            if (autoConfirmerArmed)
            {
                LaunchUpdateDialogAutoConfirmer.disarm(autoConfirmUpdateDialog, debugMode,
                    autoConfirmUpdateDialog, launchPolicy, launchInfobase, launchPortPolicy,
                    launchServer);
            }
            if (conflicts != null)
            {
                conflicts.close();
            }
            abortReason.close();
        }
    }

    static IStatus appendAccessSettingsDialogFailure(IStatus status, long before, long after)
    {
        return InfobaseAuthDialogSuppressor.appendFailureNote(status, before, after);
    }

    private static String appendAccessSettingsDialogFailure(String message, long before, long after)
    {
        return InfobaseAuthDialogSuppressor.appendFailureNote(message, before, after);
    }

    /**
     * Builds a diagnostic list of every debug-capable launch configuration known
     * to EDT (runtime client + attach types), so the MCP client can discover
     * what's available when a lookup fails.
     */
    private static JsonArray listAvailableConfigs(ILaunchManager launchManager)
    {
        JsonArray arr = new JsonArray();
        for (ILaunchConfiguration cfg : LaunchConfigUtils.getAllDebugConfigs(launchManager))
        {
            JsonObject obj = new JsonObject();
            obj.addProperty("name", cfg.getName()); //$NON-NLS-1$
            String typeId = LaunchConfigUtils.getConfigTypeId(cfg);
            obj.addProperty("type", typeId); //$NON-NLS-1$
            obj.addProperty(KEY_ATTACH, LaunchConfigUtils.isAttachConfigTypeId(typeId));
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
