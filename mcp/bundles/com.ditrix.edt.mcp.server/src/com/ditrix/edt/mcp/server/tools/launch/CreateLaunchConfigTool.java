/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.launch;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import java.util.Optional;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.ILaunchConfigurationType;
import org.eclipse.debug.core.ILaunchConfigurationWorkingCopy;
import org.eclipse.debug.core.ILaunchManager;

import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com.ditrix.edt.mcp.server.host.Log;
import com._1c.g5.v8.dt.platform.services.core.infobases.InfobaseReferences;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.utils.ApplicationSupport;
import com.ditrix.edt.mcp.server.utils.BranchInfobaseBinding;
import com.ditrix.edt.mcp.server.utils.InfobaseAccessSupport;
import com.ditrix.edt.mcp.server.utils.LaunchConfigUtils;
import com.ditrix.edt.mcp.server.utils.LaunchOverrides;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker;
import com.ditrix.edt.mcp.server.utils.BranchBindingLock;
import com.e1c.g5.dt.applications.ApplicationException;
import com.e1c.g5.dt.applications.IApplication;
import com.e1c.g5.dt.applications.IApplicationManager;

/**
 * Creates a 1C:EDT runtime-client launch configuration (thin / thick / web client).
 *
 * <p>The same configuration is usable for BOTH run and debug: run vs debug is the launch
 * <em>mode string</em> passed to {@code launch} / {@code run_yaxunit_tests}, never a
 * different config type or attribute. There is therefore no separate "debug configuration" type —
 * this one tool covers all launch / debug use-cases for runtime clients. (Attach-to-server configs
 * can also be created explicitly with clientType=attach.)
 *
 * <p>The created config carries a real {@code ATTR_APPLICATION_ID} (resolved from
 * {@link IApplicationManager} if the caller omits it) so it round-trips through
 * {@link ListConfigurationsTool} and is addressable by both name and
 * {@code projectName + applicationId} in {@code launch} / {@code run_yaxunit_tests}.
 *
 * <p>Mirrors the recipe used by EDT's own
 * {@code AbstractRuntimeClientLaunchShortcut.createLaunchConfiguration} (decompiled from
 * EDT 2025.2.6 bytecode).
 */
public class CreateLaunchConfigTool implements IMcpTool
{
    private static final String ATTACH = "attach"; //$NON-NLS-1$
    private static final String DEBUG_SERVER_URL = "debugServerUrl"; //$NON-NLS-1$
    private static final String INFOBASE_ALIAS = "infobaseAlias"; //$NON-NLS-1$

    public static final String NAME = "create_launch_config"; //$NON-NLS-1$

    /** Param/output key: client kind selector (thin/thick/web). */
    private static final String KEY_CLIENT_TYPE = "clientType"; //$NON-NLS-1$

    /** Input/output key: native EDT automated-testing mode. */
    private static final String KEY_AUTOMATED_TESTING_MODE = "automatedTestingMode"; //$NON-NLS-1$

    /** Input/output key: native EDT test-client port. */
    private static final String KEY_AUTOMATED_TESTING_PORT = "automatedTestingPort"; //$NON-NLS-1$

    /** clientType enum value: thick client. */
    private static final String KEY_THICK = "thick"; //$NON-NLS-1$

    // -------------------------------------------------------------------------
    // New constants (string literals from R-B javap -constants table, verified)
    // Added to this tool; also available via LaunchConfigUtils for future callers.
    // -------------------------------------------------------------------------

    /** Launch attribute: client type id string (one of the IRuntimeComponentTypes ids). */
    static final String ATTR_CLIENT_TYPE = "com._1c.g5.v8.dt.launching.core.ATTR_CLIENT_TYPE"; //$NON-NLS-1$

    /** Launch attribute: whether EDT auto-selects the client type. Set false to pin a kind. */
    static final String ATTR_CLIENT_AUTO_SELECT =
        "com._1c.g5.v8.dt.launching.core.ATTR_CLIENT_AUTO_SELECT"; //$NON-NLS-1$

    /** Eclipse standard attribute: which IProcessFactory to use for the spawned process. */
    static final String ATTR_PROCESS_FACTORY_ID = "process_factory_id"; //$NON-NLS-1$

    /** Value for ATTR_PROCESS_FACTORY_ID: marks the spawned process as an EDT runtime process. */
    static final String VALUE_PROCESS_FACTORY = "com._1c.g5.v8.dt.debug.core.RuntimeProcessFactory"; //$NON-NLS-1$

    /** ATTR_CLIENT_TYPE value for a thin client (verified from javap bytecode ldc). */
    static final String COMPONENT_TYPE_THIN =
        "com._1c.g5.v8.dt.platform.services.core.componentTypes.ThinClient"; //$NON-NLS-1$

    /** ATTR_CLIENT_TYPE value for a thick client (verified from javap bytecode ldc). */
    static final String COMPONENT_TYPE_THICK =
        "com._1c.g5.v8.dt.platform.services.core.componentTypes.ThickClient"; //$NON-NLS-1$

    /** ATTR_CLIENT_TYPE value for a web client (verified from javap bytecode ldc). */
    static final String COMPONENT_TYPE_WEB =
        "com._1c.g5.v8.dt.platform.services.core.componentTypes.WebClient"; //$NON-NLS-1$

    // Wizard-parity default attributes (from AbstractRuntimeClientLaunchShortcut.setDefaults bytecode).
    private static final String ATTR_RUNTIME_INSTALL_AUTO =
        "com._1c.g5.v8.dt.debug.core.ATTR_RUNTIME_INSTALLATION_USE_AUTO"; //$NON-NLS-1$
    private static final String ATTR_USE_LOCAL_DEBUG_SERVER =
        "com._1c.g5.v8.dt.debug.core.ATTR_USE_LOCAL_DEBUG_SERVER"; //$NON-NLS-1$
    private static final String ATTR_LAUNCH_USER_USE_INFOBASE_ACCESS =
        "com._1c.g5.v8.dt.launching.core.ATTR_LAUNCH_USER_USE_INFOBASE_ACCESS"; //$NON-NLS-1$
    private static final String ATTR_CALL_DELAY =
        "com._1c.g5.v8.dt.launching.core.ATTR_CALL_DELAY"; //$NON-NLS-1$
    private static final String ATTR_DATA_SENDING_DELAY =
        "com._1c.g5.v8.dt.launching.core.ATTR_DATA_SENDING_DELAY"; //$NON-NLS-1$
    private static final String ATTR_DATA_RECEIVING_DELAY =
        "com._1c.g5.v8.dt.launching.core.ATTR_DATA_RECEIVING_DELAY"; //$NON-NLS-1$
    private static final String ATTR_DO_NOT_DISPLAY_WARNINGS =
        "com._1c.g5.v8.dt.launching.core.ATTR_DO_NOT_DISPLAY_WARNINGS"; //$NON-NLS-1$
    private static final String ATTR_SHOW_PERFORMANCE =
        "com._1c.g5.v8.dt.launching.core.ATTR_SHOW_PERFORMANCE"; //$NON-NLS-1$
    private static final String ATTR_SHOW_ALL_FUNCTIONS =
        "com._1c.g5.v8.dt.launching.core.ATTR_SHOW_ALL_FUNCTIONS"; //$NON-NLS-1$

    // Nature id for V8 configuration projects (same constant used in GenerateTranslationStringsTool).
    private static final String V8_CONFIGURATION_NATURE = "com._1c.g5.v8.dt.core.V8ConfigurationNature"; //$NON-NLS-1$

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Configure an EDT runtime client or attach to an existing 1C debug server. Parameters and examples: " //$NON-NLS-1$
            + "get_tool_guide('create_launch_config')."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .stringProperty(McpKeys.PROJECT_NAME,
                "V8 configuration project name (required). Must be a V8ConfigurationNature project. " //$NON-NLS-1$
                + "Use list_projects to discover available projects.", //$NON-NLS-1$
                true)
            .enumProperty(KEY_CLIENT_TYPE,
                "Client kind: thin (default), thick, web, or attach.", //$NON-NLS-1$
                "thin", KEY_THICK, "web", ATTACH) //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty(DEBUG_SERVER_URL, "Explicit local HTTP debug server URL for attach.")
            .stringProperty(INFOBASE_ALIAS, "Exact debug alias of the selected infobase for attach.")
            .stringProperty("name", //$NON-NLS-1$
                "Config name; default '<Project> Thin|Thick|Web Client', uniquified. " //$NON-NLS-1$
                + "If a config with this name already exists the call is rejected.") //$NON-NLS-1$
            .stringProperty(McpKeys.APPLICATION_ID,
                "Application (infobase) ID from get_applications. " //$NON-NLS-1$
                + "If omitted the project's default application is used. " //$NON-NLS-1$
                + "If the project has no applications, the call is rejected with a hint.") //$NON-NLS-1$
            .enumProperty(KEY_AUTOMATED_TESTING_MODE,
                "Native EDT testing mode; runtime-client configurations only.", //$NON-NLS-1$
                LaunchConfigUtils.VALUE_AUTOMATED_TESTING_TEST_CLIENT,
                LaunchConfigUtils.VALUE_AUTOMATED_TESTING_TEST_MANAGER)
            .integerProperty(KEY_AUTOMATED_TESTING_PORT,
                "TESTCLIENT only: port 1..65535; omitted uses EDT default 1538.") //$NON-NLS-1$
            .build();
    }

    @Override
    public String getOutputSchema()
    {
        return JsonSchemaBuilder.object()
            .booleanProperty("success", "Whether the operation succeeded", true) //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty(McpKeys.ACTION, "Always 'created' on success.") //$NON-NLS-1$
            .stringProperty("name", "Exact name of the created launch configuration.") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty(McpKeys.PROJECT, "Project the configuration targets.") //$NON-NLS-1$
            .stringProperty(KEY_CLIENT_TYPE, "Client kind: thin, thick, web, or attach.")
            .stringProperty(DEBUG_SERVER_URL, "Saved debug server URL for attach.")
            .stringProperty(INFOBASE_ALIAS, "Saved infobase debug alias for attach.") //$NON-NLS-1$
            .stringProperty(McpKeys.APPLICATION_ID,
                "Application ID stored in the config (real IApplicationManager id).") //$NON-NLS-1$
            .stringProperty("type", "Launch configuration type id.") //$NON-NLS-1$ //$NON-NLS-2$
            .enumProperty(KEY_AUTOMATED_TESTING_MODE,
                "Persisted native EDT testing mode; absent when not requested.", //$NON-NLS-1$
                LaunchConfigUtils.VALUE_AUTOMATED_TESTING_TEST_CLIENT,
                LaunchConfigUtils.VALUE_AUTOMATED_TESTING_TEST_MANAGER)
            .integerProperty(KEY_AUTOMATED_TESTING_PORT,
                "Configured TESTCLIENT port from the saved configuration or EDT default 1538; absent without " //$NON-NLS-1$
                    + "TESTCLIENT or when unreadable. This launch setting does not confirm a listening socket.") //$NON-NLS-1$
            .stringProperty("message", "Human-readable status message.") //$NON-NLS-1$ //$NON-NLS-2$
            .build();
    }

    @Override
    public ResponseType getResponseType()
    {
        return ResponseType.JSON;
    }

    @Override
    public String execute(Map<String, String> params)
    {
        // ── 1. Required argument ───────────────────────────────────────────────
        String err = JsonUtils.requireArgument(params, McpKeys.PROJECT_NAME);
        if (err != null)
        {
            return err;
        }

        String projectName = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);
        String clientTypeParam = JsonUtils.extractStringArgument(params, KEY_CLIENT_TYPE);
        String nameParam = JsonUtils.extractStringArgument(params, "name"); //$NON-NLS-1$
        String applicationIdParam = JsonUtils.extractStringArgument(params, McpKeys.APPLICATION_ID);
        if (ATTACH.equalsIgnoreCase(clientTypeParam))
        {
            return createAttach(params, projectName, applicationIdParam, nameParam);
        }
        if (params.containsKey(DEBUG_SERVER_URL) || params.containsKey(INFOBASE_ALIAS))
        {
            return ToolResult.error("debugServerUrl and infobaseAlias require clientType=attach.").toJson();
        }
        String automatedTestingPortInput = JsonUtils.extractStringArgument(params, KEY_AUTOMATED_TESTING_PORT);
        LaunchOverrides testingOverrides = testingOverrides(params);
        LaunchOverrides.Prepared testing = testingOverrides.prepare(automatedTestingPortInput);
        if (testing.errorJson != null)
        {
            return testing.errorJson;
        }

        // ── 2. Resolve client type ─────────────────────────────────────────────
        ClientTypeResolution clientTypeResolution = resolveClientType(clientTypeParam);
        if (clientTypeResolution.error != null)
        {
            return clientTypeResolution.error;
        }
        String clientType = clientTypeResolution.clientType;
        String componentTypeId = clientTypeResolution.componentTypeId;
        String clientLabel = clientTypeResolution.clientLabel;

        // ── 3. Resolve project ─────────────────────────────────────────────────
        ProjectResolution projectResolution = resolveOpenProject(projectName);
        if (projectResolution.error != null)
        {
            return projectResolution.error;
        }
        IProject project = projectResolution.project;

        // ── 4. Reject non-configuration projects ───────────────────────────────
        String natureErr = checkConfigurationNature(project, projectName);
        if (natureErr != null)
        {
            return natureErr;
        }

        // ── 5. Resolve application id ──────────────────────────────────────────
        AppIdResolution appIdResolution = resolveApplicationId(project, projectName, applicationIdParam);
        if (appIdResolution.error != null)
        {
            return appIdResolution.error;
        }
        String effectiveApplicationId = appIdResolution.applicationId;

        // ── 6. Acquire launch manager and type ────────────────────────────────
        LaunchTypeResolution launchTypeResolution = resolveLaunchType();
        if (launchTypeResolution.error != null)
        {
            return launchTypeResolution.error;
        }
        ILaunchManager lm = launchTypeResolution.launchManager;
        ILaunchConfigurationType type = launchTypeResolution.type;

        // ── 7. Resolve effective name ──────────────────────────────────────────
        NameResolution nameResolution = resolveEffectiveName(lm, nameParam, projectName, clientLabel);
        if (nameResolution.error != null)
        {
            return nameResolution.error;
        }
        String effectiveName = nameResolution.name;

        // ── 8. Create and save the working copy ───────────────────────────────
        try
        {
            Log.info("create_launch_config: name=" + effectiveName //$NON-NLS-1$
                + ", project=" + projectName //$NON-NLS-1$
                + ", clientType=" + clientType //$NON-NLS-1$
                + ", applicationId=" + effectiveApplicationId); //$NON-NLS-1$

            // null container -> workspace-local config persisted in workspace .metadata.
            ILaunchConfigurationWorkingCopy wc = type.newInstance(null, effectiveName);

            populateWorkingCopy(wc, project, projectName, effectiveApplicationId, componentTypeId, testing);

            ILaunchConfiguration saved = wc.doSave();

            ToolResult result = ToolResult.success()
                .put(McpKeys.ACTION, "created") //$NON-NLS-1$
                .put("name", saved.getName()) //$NON-NLS-1$
                .put(McpKeys.PROJECT, projectName)
                .put(KEY_CLIENT_TYPE, clientType)
                .put(McpKeys.APPLICATION_ID, effectiveApplicationId)
                .put("type", LaunchConfigUtils.LAUNCH_CONFIG_TYPE_ID) //$NON-NLS-1$
                .put("message", "Created '" + saved.getName() + "' (" + clientLabel //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + ") for project '" + projectName + "'. Use launch or " //$NON-NLS-1$ //$NON-NLS-2$
                    + "run_yaxunit_tests with launchConfigurationName='" + saved.getName() //$NON-NLS-1$
                    + "' to launch it."); //$NON-NLS-1$
            putAutomatedTesting(result, testingOverrides, saved);
            return result.toJson();
        }
        catch (CoreException e)
        {
            Log.error("Error creating launch config: " + effectiveName, e); //$NON-NLS-1$
            return ToolResult.error("Failed to create launch configuration '" + effectiveName //$NON-NLS-1$
                + "': " + e.getMessage()).toJson(); //$NON-NLS-1$
        }
    }

    /** The automated-testing overrides the call asks for: its mode and, when given, its port. */
    private static LaunchOverrides testingOverrides(Map<String, String> params)
    {
        return LaunchOverrides.of(null, null, null,
            JsonUtils.extractStringArgument(params, KEY_AUTOMATED_TESTING_MODE),
            params != null && params.containsKey(KEY_AUTOMATED_TESTING_PORT)
                ? JsonUtils.extractIntArgument(params, KEY_AUTOMATED_TESTING_PORT, 0) : null);
    }

    /** Adds the requested automated-testing mode and, for a test client, its saved port. */
    private static void putAutomatedTesting(ToolResult result, LaunchOverrides testingOverrides,
        ILaunchConfiguration saved)
    {
        if (testingOverrides.automatedTestingMode() != null)
        {
            result.put(KEY_AUTOMATED_TESTING_MODE, testingOverrides.automatedTestingMode());
            if (LaunchConfigUtils.VALUE_AUTOMATED_TESTING_TEST_CLIENT.equals(testingOverrides.automatedTestingMode()))
            {
                putAutomatedTestingPort(result, testingOverrides, saved);
            }
        }
    }

    /** Adds the saved test client's port; an unreadable port is left absent. */
    private static void putAutomatedTestingPort(ToolResult result, LaunchOverrides testingOverrides,
        ILaunchConfiguration saved)
    {
        try
        {
            result.put(KEY_AUTOMATED_TESTING_PORT, testingOverrides.effectiveAutomatedTestingPort(saved));
        }
        catch (CoreException e) // Response enrichment must not fail an already-saved configuration.
        {
            // Leave an unreadable port absent.
        }
    }

    private static String createAttach(Map<String, String> params, String projectName,
        String applicationId, String name)
    {
        if (applicationId == null || name == null || name.isBlank()
            || params.containsKey(KEY_AUTOMATED_TESTING_MODE) || params.containsKey(KEY_AUTOMATED_TESTING_PORT))
        {
            return ToolResult.error("Attach requires explicit name and applicationId and accepts no testing options.").toJson();
        }
        String alias = JsonUtils.extractStringArgument(params, INFOBASE_ALIAS);
        String url = JsonUtils.extractStringArgument(params, DEBUG_SERVER_URL);
        if (alias == null || alias.isBlank() || !validLocalDebugUrl(url))
        {
            return ToolResult.error("Attach requires infobaseAlias and a loopback HTTP debug server URL with an explicit port.").toJson();
        }
        return withAttachCreationGuard(projectName, ProjectStateChecker::checkoutReloadErrorOrNull,
            () -> createBoundAttach(projectName, applicationId, name, alias, url));
    }

    static String withAttachCreationGuard(String projectName, UnaryOperator<String> checkoutReloadCheck,
        Supplier<String> create)
    {
        if (!BranchBindingLock.tryLock())
        {
            return ToolResult.error("Refusing Attach: " + BranchBindingLock.busyReason()).toJson(); //$NON-NLS-1$
        }
        try
        {
            String refusal = BranchInfobaseBinding.attachBranchTransitionError(projectName, checkoutReloadCheck);
            return refusal == null ? create.get() : ToolResult.error(refusal).toJson();
        }
        finally
        {
            BranchBindingLock.unlock();
        }
    }

    private static String createBoundAttach(String projectName, String applicationId, String name, String alias, String url)
    {
        ProjectResolution resolved = resolveOpenProject(projectName);
        if (resolved.error != null)
        {
            return resolved.error;
        }
        String natureError = checkConfigurationNature(resolved.project, projectName);
        if (natureError != null)
        {
            return natureError;
        }
        String bindingError = validateAttachBinding(resolved.project, applicationId, alias);
        if (bindingError != null)
        {
            return bindingError;
        }
        ILaunchManager manager = LaunchConfigUtils.getLaunchManager();
        ILaunchConfigurationType type = manager == null ? null
            : manager.getLaunchConfigurationType(LaunchConfigUtils.TYPE_REMOTE_RUNTIME);
        if (type == null)
        {
            return ToolResult.error("EDT RemoteRuntime configuration type is unavailable.").toJson();
        }
        synchronized (CreateLaunchConfigTool.class)
        {
            NameResolution resolvedName = resolveEffectiveName(manager, name, projectName, "Attach");
            if (resolvedName.error != null)
            {
                return resolvedName.error;
            }
            try
            {
                ILaunchConfigurationWorkingCopy wc = type.newInstance(null, resolvedName.name);
                wc.setAttribute(LaunchConfigUtils.ATTR_PROJECT_NAME, projectName);
                wc.setAttribute(LaunchConfigUtils.ATTR_APPLICATION_ID, applicationId);
                wc.setAttribute(LaunchConfigUtils.ATTR_DEBUG_INFOBASE_ALIAS, alias);
                wc.setAttribute(LaunchConfigUtils.ATTR_DEBUG_SERVER_URL, url);
                wc.setAttribute(LaunchConfigUtils.ATTR_MCP_MANAGED_ATTACH, true);
                wc.setMappedResources(new IProject[] {resolved.project});
                ILaunchConfiguration saved = wc.doSave();
                return ToolResult.success().put(McpKeys.ACTION, "created").put("name", saved.getName())
                    .put(McpKeys.PROJECT, projectName).put(McpKeys.APPLICATION_ID, applicationId)
                    .put(KEY_CLIENT_TYPE, ATTACH).put("type", LaunchConfigUtils.TYPE_REMOTE_RUNTIME)
                    .put(INFOBASE_ALIAS, alias).put(DEBUG_SERVER_URL, url).toJson();
            }
            catch (CoreException e)
            {
                Log.error("Error creating Attach configuration", e);
                return ToolResult.error("Failed to create Attach configuration: " + e.getMessage()).toJson();
            }
        }
    }

    /** Checks the infobase selected by both a new and a saved RemoteRuntime Attach configuration. */
    static String validateAttachBinding(IProject project, String applicationId, String alias)
    {
        String projectName = project.getName();
        if (!project.exists())
        {
            return ToolResult.error(ProjectContext.notFoundMessage(projectName)).toJson();
        }
        if (!project.isOpen())
        {
            return ToolResult.error("Project is closed: " + projectName //$NON-NLS-1$
                + ". Open the project first.").toJson(); //$NON-NLS-1$
        }
        try
        {
            UUID.fromString(applicationId);
        }
        catch (IllegalArgumentException e)
        {
            return ToolResult.error("Attach requires the real infobase application UUID.").toJson();
        }
        IApplicationManager applicationManager = EdtAccess.applications().getApplicationManager();
        if (applicationManager == null)
        {
            return ToolResult.error(ApplicationSupport.MANAGER_UNAVAILABLE).toJson();
        }
        return checkApplicationBinding(project, applicationId, alias, applicationManager);
    }

    private static String checkApplicationBinding(IProject project, String applicationId,
        String alias, IApplicationManager applicationManager)
    {
        var lookup = ApplicationSupport.getApplicationBounded(applicationManager, project,
            applicationId, ApplicationSupport.LOOKUP_TIMEOUT_MS);
        if (!lookup.concluded())
        {
            return ToolResult.error("Attach application lookup did not complete: " + lookup.deadlineFailure()).toJson();
        }
        try
        {
            Optional<IApplication> application = lookup.valueOrRethrow();
            if (application.isEmpty())
            {
                return buildAppNotFoundError(project.getName(), applicationId);
            }
            String refusal = BranchInfobaseBinding.attachRefusalOrNull(project, application.get(), applicationId);
            if (refusal != null)
            {
                return ToolResult.error(refusal).toJson();
            }
            var infobase = InfobaseAccessSupport.resolveInfobaseReference(application.get());
            if (infobase == null || alias == null || !alias.equals(InfobaseReferences.getAlias(infobase)))
            {
                return ToolResult.error("The Attach debug alias does not match the selected application. Check the current branch binding and recreate the configuration.").toJson();
            }
        }
        catch (ApplicationException e)
        {
            Log.error("Error resolving the Attach application", e);
            return ToolResult.error("Could not resolve the selected Attach application.").toJson();
        }
        return null;
    }

    static boolean validLocalDebugUrl(String url)
    {
        if (url == null)
        {
            return false;
        }
        try
        {
            URI uri = URI.create(url);
            String host = uri.getHost();
            String path = uri.getRawPath();
            return "http".equalsIgnoreCase(uri.getScheme())
                && uri.getPort() > 0 && uri.getPort() <= 65535
                && uri.getRawUserInfo() == null && uri.getRawQuery() == null && uri.getRawFragment() == null
                && ("".equals(path) || "/".equals(path))
                && isDebugLoopbackHost(host);
        }
        catch (IllegalArgumentException | UnknownHostException e)
        {
            return false;
        }
    }

    private static boolean isDebugLoopbackHost(String host) throws UnknownHostException
    {
        if ("localhost".equalsIgnoreCase(host)) //$NON-NLS-1$
        {
            return true;
        }
        // URI accepts brackets only for IPv6 literals. Limit IPv4 to dotted decimal and
        // exclude IPv6 zone ids so only numeric addresses reach getByName, without DNS.
        return host != null && (host.matches("\\d{1,3}(?:\\.\\d{1,3}){3}") //$NON-NLS-1$
            || (host.startsWith("[") && host.indexOf('%') < 0)) //$NON-NLS-1$
            && InetAddress.getByName(host).isLoopbackAddress();
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    /**
     * Resolves the client-type selector (read-only): defaults a blank value to {@code "thin"} and
     * lower-cases it, then maps it to its component-type id and human-readable label. Rejects an
     * unrecognised token with the same JSON error the original inline block produced. Returns a
     * {@link ClientTypeResolution} carrying either an error or the {@code clientType}/{@code componentTypeId}
     * /{@code clientLabel} triple.
     *
     * @param clientTypeParam the raw client-type argument (may be {@code null}/empty)
     * @return the resolved client-type triple, or an error to return as-is
     */
    private static ClientTypeResolution resolveClientType(String clientTypeParam)
    {
        String clientType = (clientTypeParam == null || clientTypeParam.isEmpty()) ? "thin" : clientTypeParam.toLowerCase(java.util.Locale.ROOT); //$NON-NLS-1$
        String componentTypeId = componentTypeIdFor(clientType);
        if (componentTypeId == null)
        {
            return ClientTypeResolution.error(ToolResult.error("Invalid clientType: '" + clientType //$NON-NLS-1$
                + "'. Must be one of: thin, thick, web, attach.").toJson()); //$NON-NLS-1$
        }
        return ClientTypeResolution.of(clientType, componentTypeId, clientLabelFor(clientType));
    }

    /**
     * Maps the user-facing client type token to the component-type id stored in
     * {@code ATTR_CLIENT_TYPE}. Returns {@code null} for an unrecognised token.
     */
    private static String componentTypeIdFor(String clientType)
    {
        switch (clientType)
        {
            case "thin": //$NON-NLS-1$
                return COMPONENT_TYPE_THIN;
            case KEY_THICK:
                return COMPONENT_TYPE_THICK;
            case "web": //$NON-NLS-1$
                return COMPONENT_TYPE_WEB;
            default:
                return null;
        }
    }

    /** Human-readable label for the name suffix and the created-config message. */
    private static String clientLabelFor(String clientType)
    {
        switch (clientType)
        {
            case "thin": //$NON-NLS-1$
                return "Thin Client"; //$NON-NLS-1$
            case KEY_THICK:
                return "Thick Client"; //$NON-NLS-1$
            case "web": //$NON-NLS-1$
                return "Web Client"; //$NON-NLS-1$
            default:
                return "Client"; //$NON-NLS-1$
        }
    }

    /**
     * Resolves the target project and verifies it is open (read-only). Returns a {@link ProjectResolution}
     * carrying either the open {@link IProject} or the same "not found" / "closed" JSON error the original
     * inline block produced.
     *
     * @param projectName the requested project name
     * @return the open project, or an error to return as-is
     */
    private static ProjectResolution resolveOpenProject(String projectName)
    {
        ProjectContext ctx = ProjectContext.of(projectName);
        if (!ctx.exists())
        {
            return ProjectResolution.error(ToolResult.error(ProjectContext.notFoundMessage(projectName)).toJson());
        }
        if (!ctx.isOpen())
        {
            return ProjectResolution.error(ToolResult.error("Project is closed: " + projectName //$NON-NLS-1$
                + ". Open the project first.").toJson()); //$NON-NLS-1$
        }
        return ProjectResolution.project(ctx.project());
    }

    /**
     * Acquires the Eclipse launch manager and the EDT runtime-client launch configuration type
     * (read-only). Returns a {@link LaunchTypeResolution} carrying both, or the same
     * "manager unavailable" / "type not registered" JSON error the original inline block produced.
     *
     * @return the launch manager and config type, or an error to return as-is
     */
    private static LaunchTypeResolution resolveLaunchType()
    {
        ILaunchManager lm = LaunchConfigUtils.getLaunchManager();
        if (lm == null)
        {
            return LaunchTypeResolution.error(ToolResult.error("Eclipse launch manager is not available. " //$NON-NLS-1$
                + "The debug plugin may not have started yet — retry in a moment.").toJson()); //$NON-NLS-1$
        }
        ILaunchConfigurationType type = lm.getLaunchConfigurationType(LaunchConfigUtils.LAUNCH_CONFIG_TYPE_ID);
        if (type == null)
        {
            return LaunchTypeResolution.error(ToolResult.error("Launch configuration type '" //$NON-NLS-1$
                + LaunchConfigUtils.LAUNCH_CONFIG_TYPE_ID + "' is not registered. " //$NON-NLS-1$
                + "Verify that the EDT launching.core plugin is installed.").toJson()); //$NON-NLS-1$
        }
        return LaunchTypeResolution.of(lm, type);
    }

    /** Formats the "application not found" error with an actionable message. */
    private static String buildAppNotFoundError(String projectName, String applicationId)
    {
        return ToolResult.error("Application '" + applicationId //$NON-NLS-1$
            + "' was not found for project '" + projectName //$NON-NLS-1$
            + "'. Use get_applications(projectName='" + projectName //$NON-NLS-1$
            + "') to see the valid application IDs for this project.").toJson(); //$NON-NLS-1$
    }

    /**
     * Resolves the launch configuration's effective name (read-only — creates nothing). When the caller
     * supplied an explicit non-empty {@code nameParam} it is used as-is, but a duplicate is rejected with
     * the same error as the original inline block; otherwise a unique name is generated from
     * {@code "<project> <clientLabel>"} via the launch manager. Returns a {@link NameResolution} carrying
     * either an error JSON string or the resolved name.
     *
     * @param lm          the launch manager (used for duplicate lookup / name generation)
     * @param nameParam   the caller-supplied name (may be {@code null}/empty)
     * @param projectName the target project name (used to build the default base name)
     * @param clientLabel the human-readable client-kind label (default-name suffix)
     * @return the resolved name, or an error to return as-is
     */
    private static NameResolution resolveEffectiveName(ILaunchManager lm, String nameParam,
        String projectName, String clientLabel)
    {
        if (nameParam != null && !nameParam.isEmpty())
        {
            // Caller provided an explicit name — reject duplicates.
            ILaunchConfiguration existing = LaunchConfigUtils.findLaunchConfigByName(lm, nameParam);
            if (existing != null)
            {
                return NameResolution.error(ToolResult.error("A launch configuration named '" + nameParam //$NON-NLS-1$
                    + "' already exists. Use list_configurations to see existing configs, " //$NON-NLS-1$
                    + "or omit 'name' to auto-generate a unique name.").toJson()); //$NON-NLS-1$
            }
            return NameResolution.name(nameParam);
        }
        // Generate a unique name mirroring the EDT shortcut convention.
        String baseName = projectName + " " + clientLabel; //$NON-NLS-1$
        return NameResolution.name(lm.generateLaunchConfigurationName(baseName));
    }

    /**
     * Sets every launch attribute on the in-memory working copy exactly as the former inline block did
     * (identity/binding, process factory, client kind, runtime/debug-server defaults, the wizard-parity
     * UX defaults and the mapped project resource). This is in-memory configuration only — the working
     * copy is persisted by the {@code wc.doSave()} call that stays inline in {@code execute}.
     *
     * @param wc                     the working copy to populate (mutated in memory; not saved here)
     * @param project                the project resource to map the config to
     * @param projectName            the project name attribute value
     * @param effectiveApplicationId the resolved application (infobase) id attribute value
     * @param componentTypeId        the pinned client component-type id attribute value
     * @param testing                validated automated-testing attributes
     */
    private static void populateWorkingCopy(ILaunchConfigurationWorkingCopy wc, IProject project,
        String projectName, String effectiveApplicationId, String componentTypeId,
        LaunchOverrides.Prepared testing)
    {
        // Identity / binding (required by RuntimeClientLaunchDelegate.getProject + ATTR_APPLICATION_ID
        // must be real so getApplicationIdFor takes branch A, not the synthetic 'launch:' fallback).
        wc.setAttribute(LaunchConfigUtils.ATTR_PROJECT_NAME, projectName);
        wc.setAttribute(LaunchConfigUtils.ATTR_APPLICATION_ID, effectiveApplicationId);

        // Process factory (marks the process as an EDT runtime process in the Debug view).
        wc.setAttribute(ATTR_PROCESS_FACTORY_ID, VALUE_PROCESS_FACTORY);

        // Client kind (pin the specific kind exactly as the shortcut does).
        wc.setAttribute(ATTR_CLIENT_AUTO_SELECT, false);
        wc.setAttribute(ATTR_CLIENT_TYPE, componentTypeId);
        testing.applyToWorkingCopy(wc);

        // Runtime + debug-server defaults (from AbstractLaunchShortcut.setDefaults bytecode).
        wc.setAttribute(ATTR_RUNTIME_INSTALL_AUTO, true);
        wc.setAttribute(ATTR_USE_LOCAL_DEBUG_SERVER, "AUTO"); //$NON-NLS-1$

        // UX defaults from AbstractRuntimeClientLaunchShortcut.setDefaults (wizard parity).
        wc.setAttribute(ATTR_LAUNCH_USER_USE_INFOBASE_ACCESS, true);
        wc.setAttribute(ATTR_CALL_DELAY, 145);
        wc.setAttribute(ATTR_DATA_SENDING_DELAY, 45);
        wc.setAttribute(ATTR_DATA_RECEIVING_DELAY, 15);
        wc.setAttribute(ATTR_DO_NOT_DISPLAY_WARNINGS, true);
        wc.setAttribute(ATTR_SHOW_PERFORMANCE, true);
        wc.setAttribute(ATTR_SHOW_ALL_FUNCTIONS, true);

        // Link the config to the project resource (cosmetic; shown in Eclipse Run Configurations UI).
        wc.setMappedResources(new org.eclipse.core.resources.IResource[]{ project });
    }

    /**
     * Outcome of {@link #resolveEffectiveName}: exactly one of {@link #error} (a JSON error string to
     * return) or {@link #name} (the resolved configuration name) is non-null.
     */
    private static final class NameResolution
    {
        private final String error;
        private final String name;

        private NameResolution(String error, String name)
        {
            this.error = error;
            this.name = name;
        }

        static NameResolution error(String error)
        {
            return new NameResolution(error, null);
        }

        static NameResolution name(String name)
        {
            return new NameResolution(null, name);
        }
    }

    /**
     * Outcome of {@link #resolveOpenProject}: exactly one of {@link #error} (a JSON error string to
     * return) or {@link #project} (the resolved open project) is non-null.
     */
    private static final class ProjectResolution
    {
        private final String error;
        private final IProject project;

        private ProjectResolution(String error, IProject project)
        {
            this.error = error;
            this.project = project;
        }

        static ProjectResolution error(String error)
        {
            return new ProjectResolution(error, null);
        }

        static ProjectResolution project(IProject project)
        {
            return new ProjectResolution(null, project);
        }
    }

    /**
     * Outcome of {@link #resolveLaunchType}: either {@link #error} (a JSON error string to return) is
     * non-null, or both {@link #launchManager} and {@link #type} are non-null.
     */
    private static final class LaunchTypeResolution
    {
        private final String error;
        private final ILaunchManager launchManager;
        private final ILaunchConfigurationType type;

        private LaunchTypeResolution(String error, ILaunchManager launchManager, ILaunchConfigurationType type)
        {
            this.error = error;
            this.launchManager = launchManager;
            this.type = type;
        }

        static LaunchTypeResolution error(String error)
        {
            return new LaunchTypeResolution(error, null, null);
        }

        static LaunchTypeResolution of(ILaunchManager launchManager, ILaunchConfigurationType type)
        {
            return new LaunchTypeResolution(null, launchManager, type);
        }
    }

    /**
     * Outcome of {@link #resolveClientType}: either {@link #error} (a JSON error string to return) is
     * non-null, or the {@link #clientType} / {@link #componentTypeId} / {@link #clientLabel} triple is set.
     */
    private static final class ClientTypeResolution
    {
        private final String error;
        private final String clientType;
        private final String componentTypeId;
        private final String clientLabel;

        private ClientTypeResolution(String error, String clientType, String componentTypeId, String clientLabel)
        {
            this.error = error;
            this.clientType = clientType;
            this.componentTypeId = componentTypeId;
            this.clientLabel = clientLabel;
        }

        static ClientTypeResolution error(String error)
        {
            return new ClientTypeResolution(error, null, null, null);
        }

        static ClientTypeResolution of(String clientType, String componentTypeId, String clientLabel)
        {
            return new ClientTypeResolution(null, clientType, componentTypeId, clientLabel);
        }
    }

    /**
     * Rejects a project that is not a V8 configuration project (a runtime-client launch config requires
     * {@code V8ConfigurationNature}). Returns a JSON error to reject, or {@code null} to proceed. The
     * nature check is a read-only query; a {@link CoreException} is logged and surfaced as an error
     * exactly as in the original inline block.
     */
    private static String checkConfigurationNature(IProject project, String projectName)
    {
        try
        {
            if (!project.hasNature(V8_CONFIGURATION_NATURE))
            {
                return ToolResult.error("Not a V8 configuration project: '" + projectName //$NON-NLS-1$
                    + "'. A runtime-client launch configuration requires a V8ConfigurationNature " //$NON-NLS-1$
                    + "project (e.g. use list_projects and look for type='configuration').").toJson(); //$NON-NLS-1$
            }
        }
        catch (CoreException e)
        {
            Log.error("Error checking project nature for: " + projectName, e); //$NON-NLS-1$
            return ToolResult.error("Cannot check project nature for '" + projectName //$NON-NLS-1$
                + "': " + e.getMessage()).toJson(); //$NON-NLS-1$
        }
        return null;
    }

    /**
     * Resolves the effective application (infobase) id for the config: validates the caller-supplied
     * {@code applicationIdParam} against the project when present, otherwise resolves the project's
     * default application. Read-only (no config is created here); the resolution distinguishes
     * "not found" (an empty {@link Optional}) from a transient {@link ApplicationException} (EDT
     * mid-index) with the same messages as the original inline block. Returns an
     * {@link AppIdResolution} carrying either an error JSON string or the resolved id.
     *
     * <p>Both reads are BOUNDED (#622), and a third outcome joins the two: a deadline that expired
     * says NOTHING about the application, so it is neither a not-found nor "the project has no
     * applications" — it gets its own wording.
     */
    private static AppIdResolution resolveApplicationId(IProject project, String projectName,
        String applicationIdParam)
    {
        IApplicationManager appManager = EdtAccess.applications().getApplicationManager();
        if (appManager == null)
        {
            return AppIdResolution.error(ToolResult.error(ApplicationSupport.MANAGER_UNAVAILABLE + ". " //$NON-NLS-1$
                + "EDT may still be starting up — retry in a moment.").toJson()); //$NON-NLS-1$
        }

        if (applicationIdParam != null && !applicationIdParam.isEmpty())
        {
            // Caller supplied an explicit id — validate it exists for this project.
            // Distinguish "not found" (empty Optional) from a transient service failure
            // (exception while EDT is mid-index) so the diagnosis is not misleading.
            ApplicationSupport.BoundedRead<Optional<IApplication>> read =
                ApplicationSupport.getApplicationBounded(appManager, project, applicationIdParam,
                    ApplicationSupport.LOOKUP_TIMEOUT_MS);
            if (!read.concluded())
            {
                return AppIdResolution.error(ToolResult.error("Could not resolve application '" //$NON-NLS-1$
                    + applicationIdParam + "' for project '" + projectName + "': " //$NON-NLS-1$ //$NON-NLS-2$
                    + read.deadlineFailure()
                    + ". No launch configuration was created.").toJson()); //$NON-NLS-1$
            }
            try
            {
                Optional<IApplication> appOpt = read.valueOrRethrow();
                if (!appOpt.isPresent())
                {
                    return AppIdResolution.error(buildAppNotFoundError(projectName, applicationIdParam));
                }
                return AppIdResolution.id(applicationIdParam);
            }
            catch (ApplicationException e)
            {
                Log.error("Error resolving application for: " + projectName, e); //$NON-NLS-1$
                return AppIdResolution.error(ToolResult.error("Could not resolve application '" //$NON-NLS-1$
                    + applicationIdParam
                    + "' for project '" + projectName + "': " + e.getMessage() //$NON-NLS-1$ //$NON-NLS-2$
                    + ". The project may still be indexing — retry in a moment.").toJson()); //$NON-NLS-1$
            }
        }
        // Resolve the project's default application.
        ApplicationSupport.BoundedRead<Optional<IApplication>> defaultRead =
            ApplicationSupport.getDefaultApplicationBounded(appManager, project,
                ApplicationSupport.LOOKUP_TIMEOUT_MS);
        if (!defaultRead.concluded())
        {
            return AppIdResolution.error(ToolResult.error("Cannot resolve default application for '" //$NON-NLS-1$
                + projectName + "': " + defaultRead.deadlineFailure() //$NON-NLS-1$
                + ". This does not mean the project has no applications — use get_applications " //$NON-NLS-1$
                + "to list them, or pass applicationId explicitly.").toJson()); //$NON-NLS-1$
        }
        try
        {
            Optional<IApplication> defaultApp = defaultRead.valueOrRethrow();
            if (!defaultApp.isPresent())
            {
                return AppIdResolution.error(ToolResult.error("Project '" + projectName //$NON-NLS-1$
                    + "' has no applications (infobases). Create an infobase first " //$NON-NLS-1$
                    + "(Window -> Preferences -> EDT -> Applications or the 1C Administrator " //$NON-NLS-1$
                    + "console), then retry. Use get_applications to check available applications.").toJson()); //$NON-NLS-1$
            }
            return AppIdResolution.id(defaultApp.get().getId());
        }
        catch (ApplicationException e)
        {
            Log.error("Error resolving default application for: " + projectName, e); //$NON-NLS-1$
            return AppIdResolution.error(ToolResult.error("Cannot resolve default application for '" //$NON-NLS-1$
                + projectName
                + "': " + e.getMessage() + ". Use get_applications to list available applications.").toJson()); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    /**
     * Outcome of {@link #resolveApplicationId}: exactly one of {@link #error} (a JSON error string to
     * return) or {@link #applicationId} (the resolved id) is non-null.
     */
    private static final class AppIdResolution
    {
        private final String error;
        private final String applicationId;

        private AppIdResolution(String error, String applicationId)
        {
            this.error = error;
            this.applicationId = applicationId;
        }

        static AppIdResolution error(String error)
        {
            return new AppIdResolution(error, null);
        }

        static AppIdResolution id(String applicationId)
        {
            return new AppIdResolution(null, applicationId);
        }
    }
}
