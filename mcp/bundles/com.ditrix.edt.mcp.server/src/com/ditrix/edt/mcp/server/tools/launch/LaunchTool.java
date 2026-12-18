/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.launch;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.utils.BackgroundJobPolling;
import com.ditrix.edt.mcp.server.utils.ExternalInfobaseChangesPolicy;
import com.ditrix.edt.mcp.server.utils.LaunchConfigUtils;
import com.ditrix.edt.mcp.server.utils.LaunchOverrides;
import com.ditrix.edt.mcp.server.utils.clientwindow.ClientWindowLaunch;
import com.ditrix.edt.mcp.server.utils.clientwindow.WindowRequest;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker;
import com.ditrix.edt.mcp.server.utils.StandaloneServerPortConflictPolicy;
import com.ditrix.edt.mcp.server.tools.launch.LaunchRequest.LaunchOptions;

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
    private static final String ACCEPTED_VALUES = "'. Accepted values: "; //$NON-NLS-1$

    public static final String NAME = "launch"; //$NON-NLS-1$

    /** Input/output key: requested EDT launch mode. */
    private static final String KEY_WINDOW_MODE = "windowMode";
    private static final String KEY_SCREEN = "screen";
    static final String KEY_MODE = "mode"; //$NON-NLS-1$

    /** MCP launch-mode token preserving the historical behaviour. */
    static final String MODE_DEBUG = "debug"; //$NON-NLS-1$

    /** MCP launch-mode token for a regular EDT Run launch. */
    static final String MODE_RUN = "run"; //$NON-NLS-1$

    /** Output key: name of the launched/running launch configuration. */
    static final String KEY_LAUNCH_CONFIGURATION = "launchConfiguration"; //$NON-NLS-1$

    /** Output key: launch configuration type id. */
    static final String KEY_CONFIGURATION_TYPE = "configurationType"; //$NON-NLS-1$

    /** Output key: true if this is an Attach (server-side debug) configuration. */
    static final String KEY_ATTACH = "attach"; //$NON-NLS-1$

    /** Output key: launch status (e.g. "launching"). */
    static final String KEY_STATUS = "status"; //$NON-NLS-1$

    /** Output key: EDT reassigned a standalone server's ports during this call. */
    static final String KEY_STANDALONE_SERVER_PORTS_REASSIGNED =
        "standaloneServerPortsReassigned"; //$NON-NLS-1$

    /** Error-log prefix for an asynchronous launch failure. */
    static final String ERR_ASYNC_PREFIX = "launch failed asynchronously: "; //$NON-NLS-1$

    /** Recovery advice retained when the standalone-server start itself fails. */
    static final String STANDALONE_THIN_CLIENT_FALLBACK =
        "Try launch with the project's thin-client configuration instead: launching that client " //$NON-NLS-1$
            + "has been observed to bring its standalone server up with it."; //$NON-NLS-1$

    /**
     * Input param AND response field: the {@code /C} startup option applied to this launch only.
     *
     * <p>Declared as a tool-local constant, not imported from {@link LaunchOverrides}: the
     * schema/execute parity scan resolves constants from THIS source plus {@code McpKeys}, so a
     * key that lives elsewhere reads as an undeclared parameter.</p>
     */
    static final String KEY_STARTUP_OPTION = "startupOption"; //$NON-NLS-1$

    /** Input param and response field: the external-objects project holding the object to run. */
    static final String KEY_EXTERNAL_OBJECT_PROJECT_NAME = "externalObjectProjectName"; //$NON-NLS-1$

    /** Input param and response field: the external data processor / report to run on startup. */
    static final String KEY_EXTERNAL_OBJECT_NAME = "externalObjectName"; //$NON-NLS-1$

    /** Input param: how long a launch that runs as a job is waited for before its jobId is returned. */
    static final String KEY_WAIT_SECONDS = "waitSeconds"; //$NON-NLS-1$

    /** Output key: the job a launch runs as when it runs longer than waitSeconds. */
    static final String KEY_JOB_ID = "jobId"; //$NON-NLS-1$

    /** Input/output key: native EDT automated-testing mode. */
    static final String KEY_AUTOMATED_TESTING_MODE = "automatedTestingMode"; //$NON-NLS-1$

    /** Input/output key: native EDT test-client port. */
    static final String KEY_AUTOMATED_TESTING_PORT = "automatedTestingPort"; //$NON-NLS-1$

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
            + "instead TERMINATES that live session first. Headless EDT or windowMode=isolated: returns a " //$NON-NLS-1$
            + "jobId when not finished within waitSeconds; poll get_job_status. Parameters and examples: " //$NON-NLS-1$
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
            .integerProperty(KEY_WAIT_SECONDS,
                "Headless EDT or windowMode=isolated: seconds to wait before returning a jobId; defaults to " //$NON-NLS-1$
                    + LaunchJobs.DEFAULT_WAIT_SECONDS + ", accepts 0 to " + LaunchJobs.MAX_WAIT_SECONDS //$NON-NLS-1$
                    + ". A windowed launch returns at once.", 0, LaunchJobs.MAX_WAIT_SECONDS) //$NON-NLS-1$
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
                + "still starting, or \"running\" after a bounded standalone-server start or while the launch job " //$NON-NLS-1$
                + "named by jobId runs; absent on the " //$NON-NLS-1$
                + "alreadyRunning short-circuit. Poll debug_status for asynchronous-launch readiness.") //$NON-NLS-1$
            .stringProperty(KEY_JOB_ID, "Job the launch continues in when it runs longer than waitSeconds; " //$NON-NLS-1$
                + "poll get_job_status") //$NON-NLS-1$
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
        Integer waitSeconds = BackgroundJobPolling.readWaitSeconds(params, KEY_WAIT_SECONDS,
            LaunchJobs.DEFAULT_WAIT_SECONDS, LaunchJobs.MAX_WAIT_SECONDS);
        if (waitSeconds == null)
        {
            return BackgroundJobPolling.waitSecondsError(KEY_WAIT_SECONDS, params.get(KEY_WAIT_SECONDS),
                LaunchJobs.DEFAULT_WAIT_SECONDS, LaunchJobs.MAX_WAIT_SECONDS);
        }
        String rawMode = JsonUtils.extractStringArgument(params, KEY_MODE);
        String mode = LaunchRequest.extractLaunchMode(params);
        if (mode == null)
        {
            return ToolResult.error("Unknown mode value: '" + rawMode //$NON-NLS-1$
                + ACCEPTED_VALUES + MODE_DEBUG + ", " + MODE_RUN + ".").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
        }
        String projectName = JsonUtils.extractStringArgument(params, "projectName"); //$NON-NLS-1$
        String applicationId = JsonUtils.extractStringArgument(params, McpKeys.APPLICATION_ID);
        String configName = JsonUtils.extractStringArgument(params, "launchConfigurationName"); //$NON-NLS-1$
        boolean updateBeforeLaunch = JsonUtils.extractBooleanArgument(params, "updateBeforeLaunch", true); //$NON-NLS-1$
        boolean updateRequested = LaunchRequest.explicitUpdateRequest(params);
        boolean restartIfRunning = LaunchRequest.extractRestartIfRunning(params);
        String rawPolicy = JsonUtils.extractStringArgument(params, "externalInfobaseChanges"); //$NON-NLS-1$
        boolean policyRequested = LaunchRequest.explicitPolicyRequest(params);
        ExternalInfobaseChangesPolicy policy = ExternalInfobaseChangesPolicy.parse(rawPolicy);
        if (policy == null)
        {
            return ToolResult.error("Unknown externalInfobaseChanges value: '" + rawPolicy //$NON-NLS-1$
                + ACCEPTED_VALUES + ExternalInfobaseChangesPolicy.acceptedValues()).toJson();
        }
        String rawPortPolicy =
            JsonUtils.extractStringArgument(params, "standaloneServerPortConflict"); //$NON-NLS-1$
        StandaloneServerPortConflictPolicy portPolicy =
            StandaloneServerPortConflictPolicy.parse(rawPortPolicy);
        if (portPolicy == null)
        {
            return ToolResult.error("Unknown standaloneServerPortConflict value: '" + rawPortPolicy //$NON-NLS-1$
                + ACCEPTED_VALUES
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

        LaunchOptions options = new LaunchOptions(updateBeforeLaunch, restartIfRunning, policy,
            portPolicy, overrides, prepared, mode, windowRequest, waitSeconds.intValue(), new AtomicBoolean());
        return launchTarget(configName, projectName, applicationId, updateRequested, policyRequested, options);
    }

    private String launchTarget(String configName, String projectName, String applicationId,
        boolean updateRequested, boolean policyRequested, LaunchOptions options)
    {
        if (configName != null && !configName.isEmpty())
        {
            return NamedClientLaunch.launchByConfigName(configName, updateRequested, policyRequested, options);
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

        return ApplicationLaunch.launch(projectName, applicationId, options);
    }
}
