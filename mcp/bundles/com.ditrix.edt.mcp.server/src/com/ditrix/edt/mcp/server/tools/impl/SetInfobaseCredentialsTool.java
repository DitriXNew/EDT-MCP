/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import com.ditrix.edt.mcp.server.utils.LaunchApplications;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiFunction;
import java.util.function.Consumer;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.debug.core.DebugPlugin;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.ILaunchManager;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.CredentialWriteControl;
import com._1c.g5.v8.dt.platform.services.model.InfobaseAccess;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.InfobaseBindings;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.utils.ApplicationSupport;
import com.ditrix.edt.mcp.server.utils.BoundedJob;
import com.ditrix.edt.mcp.server.utils.InfobaseAccessSupport;
import com.ditrix.edt.mcp.server.utils.InfobaseAccessSupport.BoundedStoreResult;
import com.ditrix.edt.mcp.server.utils.InfobaseAccessSupport.StoreResult;
import com.ditrix.edt.mcp.server.utils.LaunchConfigUtils;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker;
import com.e1c.g5.dt.applications.IApplication;
import com.e1c.g5.dt.applications.IApplicationManager;

/**
 * Stores the <em>infobase connection credentials</em> (user/password) EDT uses
 * to authenticate the designer agent for {@code update_database} and
 * {@code launch} against an infobase that requires user authentication
 * (issue #194) — including a standalone-server ({@code wst-server}) application
 * wrapping an already-registered infobase (issue #275).
 *
 * <p>Without stored credentials the update agent is started without the infobase
 * user and fails to authenticate, popping a blocking "Configure Infobase access
 * Settings" dialog that hangs the unattended call. This tool reports the UUID-keyed
 * storage target and what the same consumer-facing resolver reads back.
 *
 * <p>These credentials select an <b>existing</b> infobase user — they do NOT
 * create users. Demo bases typically have a user with an empty password, so an
 * empty {@code password} is valid.
 *
 * <p><strong>Two consumers, two stores (issue #359).</strong> The infobase access
 * settings above are read by the designer AGENT. The 1C CLIENT a launch starts is a
 * different process and reads its user from the launch configuration's own attributes,
 * so a target given as {@code launchConfigurationName} configures BOTH — see
 * {@link #configureClient}. A target given as {@code projectName} + {@code applicationId}
 * names no launch configuration, so only the agent is configured and the success message
 * says so: otherwise a caller reads {@code success:true} and is surprised by the
 * platform's login dialog on the next {@code run_yaxunit_tests} / {@code launch}.
 *
 * <p><strong>Unattended-safety:</strong> the model work (resolve application -&gt;
 * {@link InfobaseAccessSupport#storeCredentials(IApplication, String, String, InfobaseAccess)}
 * -&gt; settings read-back -&gt; display-name read-back) runs in a
 * bounded background Eclipse Job joined with a short {@link #CREDENTIALS_TIMEOUT_SECONDS}-second
 * timeout — never on the UI thread. Resolving an application can provoke EDT's background
 * application-update-state recompute, which can loop for a long time on an unbounded worker
 * thread; the bounded Job guarantees the call returns. The persistent write is recorded before
 * read-back begins, and a conclusive or honestly inconclusive verification refines it before the
 * cosmetic name read-back.
 *
 * <p>A Job that outran the deadline is cancelled, but cancellation is cooperative and this one has
 * no monitor poll to honour it, so it keeps running. It therefore checks — on the writing side —
 * whether the caller has already been answered before it touches the launch configuration: a call
 * that reported a failure must not leave a user and a password behind it.
 */
public class SetInfobaseCredentialsTool implements IMcpTool
{
    private static final String STORED_FOR = "storedFor"; //$NON-NLS-1$
    private static final String VERIFICATION = "verification"; //$NON-NLS-1$
    private static final String PASSWORD_MATCHED = "passwordMatched"; //$NON-NLS-1$
    private static final String LAUNCH_CONFIGURATION = "Launch configuration '"; //$NON-NLS-1$

    public static final String NAME = "set_infobase_credentials"; //$NON-NLS-1$

    /** Bounded-Job timeout for the credential store + read-back (model work off the worker thread). */
    private static final int CREDENTIALS_TIMEOUT_SECONDS =
        (int)(InfobaseAccessSupport.CREDENTIAL_STORE_TIMEOUT_MS / 1000L);

    /** Output key: display name of the target application. */
    private static final String KEY_APPLICATION_NAME = "applicationName"; //$NON-NLS-1$
    /** Output key: stored user name. */
    private static final String KEY_USER = "user"; //$NON-NLS-1$
    /** Output key: stored access kind (INFOBASE / OS). */
    private static final String KEY_ACCESS = "access"; //$NON-NLS-1$
    /** Output key: whether a non-empty password was stored (the password itself is never returned). */
    private static final String KEY_PASSWORD_SET = "passwordSet"; //$NON-NLS-1$
    /** Output key: whether the launched CLIENT was configured too (issue #359). */
    private static final String KEY_CLIENT_CONFIGURED = "clientConfigured"; //$NON-NLS-1$

    /**
     * Stand-in "client write failed" reason for the persist-first record taken BEFORE the client
     * half runs. It only ever reaches the caller when the call ends between the agent commit and
     * the moment the client's outcome is recorded (the bounded Job's deadline), so the agent
     * credentials really are stored. The launch-configuration save is skipped once the bounded
     * runner closes write permission (see {@link #configureClient}), but the two events can
     * interleave, so this deliberately UNDER-claims: reporting a client that turns out to be
     * configured is harmless, the reverse is the bug issue #359 is about.
     */
    private static final String CLIENT_WRITE_UNFINISHED =
        "the call ended before the launch configuration's outcome was known"; //$NON-NLS-1$

    /**
     * Reason recorded when the client half is skipped because the caller has already been answered.
     * It is what keeps a call that reported a failure from mutating a launch configuration behind
     * the caller's back — see {@link #configureClient}.
     */
    private static final String CLIENT_WRITE_ABANDONED =
        "the call had already returned, so the launch configuration was left untouched"; //$NON-NLS-1$

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "STORE infobase credentials (user/password) in EDT settings so update_database and " //$NON-NLS-1$
            + "launch can authenticate. The secret PERSISTS beyond this call, and addressing a " //$NON-NLS-1$
            + "launch configuration also rewrites that configuration's client authentication. " //$NON-NLS-1$
            + "Parameters and examples: get_tool_guide('set_infobase_credentials')."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .stringProperty("launchConfigurationName", //$NON-NLS-1$
                "Exact runtime-client config name from list_configurations (preferred target: the " //$NON-NLS-1$
                + "only shape that also configures the launched 1C client).") //$NON-NLS-1$
            .stringProperty(McpKeys.PROJECT_NAME,
                "EDT project name; required if launchConfigurationName is omitted. Configures the " //$NON-NLS-1$
                + "designer agent only - this call does not touch any launch configuration's own " //$NON-NLS-1$
                + "client-user settings.") //$NON-NLS-1$
            .stringProperty(McpKeys.APPLICATION_ID,
                "Application ID from get_applications; required if launchConfigurationName is omitted.") //$NON-NLS-1$
            .stringProperty(KEY_USER,
                "Infobase user name to authenticate as (an EXISTING user). Optional: empty stores " //$NON-NLS-1$
                + "no-user credentials (OS-authenticated or userless base / reset).") //$NON-NLS-1$
            .stringProperty("password", //$NON-NLS-1$
                "Infobase user password. Optional; default empty (demo bases use an empty password).") //$NON-NLS-1$
            .enumProperty(KEY_ACCESS,
                "Authentication kind: 'INFOBASE' (default, 1C user auth) or 'OS' (OS authentication).", //$NON-NLS-1$
                "INFOBASE", "OS") //$NON-NLS-1$ //$NON-NLS-2$
            .build();
    }

    @Override
    public String getOutputSchema()
    {
        return JsonSchemaBuilder.object()
            .booleanProperty("success", "Whether storage and its required read-back checks succeeded", true) //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty(McpKeys.PROJECT, "Target EDT project name.") //$NON-NLS-1$
            .stringProperty(McpKeys.APPLICATION_ID, "Target application ID.") //$NON-NLS-1$
            .stringProperty(KEY_APPLICATION_NAME,
                "Display name of the target application (falls back to the application ID).") //$NON-NLS-1$
            .stringProperty(KEY_USER, "Stored infobase user name.") //$NON-NLS-1$
            .stringProperty(KEY_ACCESS, "Stored access kind (INFOBASE or OS).") //$NON-NLS-1$
            .booleanProperty(KEY_PASSWORD_SET, "True when a non-empty password was stored.") //$NON-NLS-1$
            .objectProperty(STORED_FOR,
                "Infobase name and UUID key used by EDT secure preferences.") //$NON-NLS-1$
            .enumProperty(VERIFICATION,
                "Read-back outcome: verified, mismatched, or not_verifiable.", //$NON-NLS-1$
                "verified", "mismatched", "not_verifiable") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            .stringProperty("verificationReason", //$NON-NLS-1$
                "Why read-back mismatched or could not prove a stored entry exists.") //$NON-NLS-1$
            .booleanProperty(PASSWORD_MATCHED,
                "Whether the read-back password matched; omitted when no comparison ran.") //$NON-NLS-1$
            .booleanProperty(KEY_CLIENT_CONFIGURED,
                "True when THIS call also wrote the launched client's own authentication onto a " //$NON-NLS-1$
                + "launch configuration - only possible when the target was given as " //$NON-NLS-1$
                + "launchConfigurationName. False means this call did not configure the client " //$NON-NLS-1$
                + "(no configuration named, or the write failed); see message.") //$NON-NLS-1$
            .stringProperty(McpKeys.MESSAGE, "Human-readable status message.") //$NON-NLS-1$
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
        String configName = JsonUtils.extractStringArgument(params, "launchConfigurationName"); //$NON-NLS-1$
        String projectName = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);
        String applicationId = JsonUtils.extractStringArgument(params, McpKeys.APPLICATION_ID);
        String user = JsonUtils.extractStringArgument(params, KEY_USER);
        String password = JsonUtils.extractStringArgument(params, "password"); //$NON-NLS-1$
        String access = JsonUtils.extractStringArgument(params, KEY_ACCESS);

        // Reject an out-of-enum access value (the schema declares a closed enum, but a client need
        // not validate against it before sending) — a typo must not silently store a different mode.
        String accessError = InfobaseAccessSupport.accessError(access);
        if (accessError != null)
        {
            return ToolResult.error(accessError).toJson();
        }

        boolean hasName = configName != null && !configName.isEmpty();
        // Stays null for a projectName + applicationId target: there is then no launch
        // configuration in play, which is an ANSWER configureClient returns — not a skipped step.
        ILaunchConfiguration clientConfig = null;
        boolean derivedApplicationId = false;
        if (hasName)
        {
            // Resolve the project + applicationId from the launch configuration when a name was given.
            TargetResolution resolved = resolveFromLaunchConfig(configName);
            if (resolved.error() != null)
            {
                return resolved.error();
            }
            projectName = resolved.projectName();
            applicationId = resolved.applicationId();
            clientConfig = resolved.config();
            derivedApplicationId = resolved.derivedApplicationId();
        }
        else
        {
            String targetError = validateExplicitTarget(projectName, applicationId);
            if (targetError != null)
            {
                return targetError;
            }
        }

        String building = ProjectStateChecker.buildingErrorOrNull(projectName);
        if (building != null)
        {
            return ToolResult.error(building).toJson();
        }

        return store(new StoreTarget(projectName, applicationId, derivedApplicationId), user, password, access,
            new ClientLaunch(hasName ? configName : null, clientConfig));
    }

    /**
     * Configures the launched CLIENT — when there is a launch configuration to configure.
     *
     * <p>The credentials {@link #store} writes below are the <em>infobase access settings</em>, and
     * those are read by the designer AGENT. The client 1C launches is a different process and takes
     * its user from the launch configuration's own attributes, so writing only the former leaves the
     * client popping the platform's "Infobase access" dialog at every launch — a call that reported
     * {@code success:true} while the very next {@code run_yaxunit_tests} still blocked on a login
     * prompt (issue #359).
     *
     * <p>Called on BOTH target shapes, on purpose. "No launch configuration was named" is a value
     * this method returns, not a call site that quietly does not exist, so the one place that
     * decides whether the client is configured is testable for both answers.
     *
     * <p>It runs only AFTER the agent's credentials have committed. There is no transaction across
     * EDT's secure storage and a launch configuration, so one of the two writes is always second —
     * but this way the second one's failure is REPORTED ({@code clientConfigured:false} plus the
     * reason), whereas the reverse order would leave a launch configuration silently rewritten by a
     * call that answered {@code success:false}.
     *
     * <p><strong>It also runs only while the caller is still waiting.</strong> The store Job is
     * joined with a bounded timeout; when that deadline elapses the caller is answered and
     * the shared bounded-store runner cancels the Job — but cancellation is COOPERATIVE and cannot
     * stop a Job that is inside {@code getApplication}/{@code storeCredentials}. The Job therefore
     * reaches this point regardless, which is why the check lives HERE, on the side that writes: an
     * answered call must not go on to put a user and a password into a launch configuration behind
     * the caller's back. The same permission also gates result publication and closes before the
     * bounded runner returns, so there is no second flag or hand-off window before result mapping.
     *
     * @param writeAllowed the bounded runner's deadline state; {@code null} is treated as allowed
     * @param configName the launch configuration named as the target, or {@code null}/empty when the
     *     target was given as projectName + applicationId
     * @param config the resolved launch configuration to write to; only read when {@code configName}
     *     is non-empty
     * @param user the infobase user the client connects as (may be {@code null}/empty for OS auth)
     * @param password the user's password (may be {@code null}; an empty password is legitimate)
     * @param osAuth {@code true} to select OS authentication instead of an explicit user
     * @return {@code null} when nothing failed — including the case where no launch configuration
     *     was named and nothing was written; otherwise the reason the write failed
     */
    static String configureClient(CredentialWriteControl writeAllowed, String configName,
            ILaunchConfiguration config, String user, String password, boolean osAuth)
    {
        if (configName == null || configName.isEmpty())
        {
            // projectName + applicationId target: no launch configuration exists to write to. The
            // client stays unconfigured, and buildSuccess() says so out loud rather than letting the
            // caller read "credentials stored" as "a launch will now work".
            return null;
        }
        if (writeAllowed != null && !writeAllowed.getAsBoolean())
        {
            return CLIENT_WRITE_ABANDONED;
        }
        return LaunchConfigUtils.applyClientCredentials(config, user, password, osAuth, writeAllowed);
    }

    /**
     * Validates that an explicit (project + applicationId) target was supplied when no launch
     * configuration name was given.
     *
     * @return an error tool-result JSON, or {@code null} when both values are present
     */
    private static String validateExplicitTarget(String projectName, String applicationId)
    {
        if (projectName == null || projectName.isEmpty())
        {
            return ToolResult.error("projectName is required (or pass launchConfigurationName).").toJson(); //$NON-NLS-1$
        }
        if (applicationId == null || applicationId.isEmpty())
        {
            return ToolResult.error("applicationId is required (or pass launchConfigurationName). " //$NON-NLS-1$
                + "Use get_applications or list_configurations.").toJson(); //$NON-NLS-1$
        }
        return null;
    }

    /**
     * Resolves the target project + applicationId from a runtime-client launch configuration name.
     *
     * @return a {@link TargetResolution} carrying either the resolved project/applicationId or an
     *         error tool-result JSON
     */
    private static TargetResolution resolveFromLaunchConfig(String configName)
    {
        ILaunchManager launchManager = DebugPlugin.getDefault().getLaunchManager();
        if (launchManager == null)
        {
            return TargetResolution.error(ToolResult.error("Launch manager is not available").toJson()); //$NON-NLS-1$
        }
        ILaunchConfiguration cfg = LaunchConfigUtils.findLaunchConfigByName(launchManager, configName);
        if (cfg == null)
        {
            return TargetResolution.error(ToolResult.error("Launch configuration not found: '" + configName //$NON-NLS-1$
                + "'. Use list_configurations to see what's available.").toJson()); //$NON-NLS-1$
        }
        // findLaunchConfigByName also matches Attach/debug configs, not just runtime-client ones.
        // Credentials target a runtime-client config — the same guard update_database applies — and
        // an attach config has no project or applicationId to derive from.
        if (!LaunchConfigUtils.LAUNCH_CONFIG_TYPE_ID.equals(LaunchConfigUtils.getConfigTypeId(cfg)))
        {
            return TargetResolution.error(ToolResult.error(LAUNCH_CONFIGURATION + cfg.getName()
                + "' is not a runtime-client config — set_infobase_credentials requires one.").toJson()); //$NON-NLS-1$
        }
        return resolveLaunchConfigTarget(cfg, LaunchApplications::resolveDelegateApplicationId);
    }

    /**
     * Resolves the two target attributes of a runtime-client configuration, deriving the
     * application exactly as EDT's launch delegate does when only the project was persisted.
     *
     * <p>The resolver is an argument solely to keep this decision headless-testable. Production
     * passes {@link LaunchApplications#resolveDelegateApplicationId(ILaunchConfiguration, String)};
     * no target-resolution logic is duplicated here.
     *
     * @param cfg the configuration to inspect
     * @param applicationIdResolver the existing EDT-delegate application resolver
     * @return a resolved target or a truthful refusal naming the exact missing attribute
     */
    static TargetResolution resolveLaunchConfigTarget(ILaunchConfiguration cfg,
            BiFunction<ILaunchConfiguration, String, String> applicationIdResolver)
    {
        String cfgProject;
        try
        {
            cfgProject = cfg.getAttribute(LaunchConfigUtils.ATTR_PROJECT_NAME, ""); //$NON-NLS-1$
        }
        catch (CoreException e)
        {
            return TargetResolution.error(ToolResult.error("The project binding could not be " //$NON-NLS-1$
                + "read from launch configuration '" + cfg.getName() //$NON-NLS-1$
                + "' — refusing to derive a credential target. Fix the configuration, or pass " //$NON-NLS-1$
                + "projectName + applicationId explicitly.").toJson()); //$NON-NLS-1$
        }
        String cfgAppId;
        try
        {
            // This path selects where a SECRET is written. LaunchConfigUtils.readAttribute is
            // intentionally lenient and conflates a failed read with an absent attribute, so use
            // the platform accessor directly here and preserve that distinction.
            cfgAppId = cfg.getAttribute(LaunchConfigUtils.ATTR_APPLICATION_ID, ""); //$NON-NLS-1$
        }
        catch (CoreException e)
        {
            return TargetResolution.error(ToolResult.error("The application binding could not be " //$NON-NLS-1$
                + "read from launch configuration '" + cfg.getName() //$NON-NLS-1$
                + "' — refusing to derive a credential target. Fix the configuration, or pass " //$NON-NLS-1$
                + "projectName + applicationId explicitly.").toJson()); //$NON-NLS-1$
        }
        if (cfgProject.isEmpty())
        {
            return TargetResolution.error(ToolResult.error(LAUNCH_CONFIGURATION + cfg.getName()
                + "' is missing ATTR_PROJECT_NAME (read project='', applicationId='" + cfgAppId //$NON-NLS-1$
                + "') — cannot derive the target. Bind it to a project in EDT, or pass " //$NON-NLS-1$
                + "projectName + applicationId explicitly.").toJson()); //$NON-NLS-1$
        }
        if (!cfgAppId.isEmpty())
        {
            return TargetResolution.resolved(cfgProject, cfgAppId, cfg, false);
        }
        String derived = null;
        try
        {
            derived = applicationIdResolver.apply(cfg, cfgProject);
        }
        catch (Exception e) // NOSONAR resolution failure becomes the refusal below
        {
            // The resolver already owns platform access. Do not replace its decision with a
            // hand-rolled fallback, and do not let an unchecked platform failure escape the tool.
            // But do not swallow it in SILENCE either: this whole issue (#545) is about a caller
            // being told one thing while the log says another, and a bare catch here would leave a
            // platform API change looking exactly like a configuration that has no application -
            // with nothing anywhere to tell the two apart. WARNING, not ERROR: the caller's own
            // answer below is a legitimate refusal, not a server fault.
            Log.warning("Could not derive the application id for launch configuration '" //$NON-NLS-1$
                + cfg.getName() + "' of project '" + cfgProject + "': " //$NON-NLS-1$ //$NON-NLS-2$
                + e.getClass().getName() + ": " + e.getMessage()); //$NON-NLS-1$
        }
        if (!isApplicationManagerId(derived))
        {
            String returned = derived == null || derived.isEmpty()
                // Name what the id IS, not who produced it: EDT answers a synthetic
                // "launch:<config name>" for a configuration that carries no application, and no
                // application manager resolves that. Reporting it as a target would hand the caller
                // an id that fails one call later - the exact shape of failure this issue is about.
                ? "" : " EDT derived only the placeholder id '" + derived //$NON-NLS-1$ //$NON-NLS-2$
                    + "', which names no application."; //$NON-NLS-1$
            return TargetResolution.error(ToolResult.error(LAUNCH_CONFIGURATION + cfg.getName()
                + "' is missing ATTR_APPLICATION_ID (read project='" + cfgProject //$NON-NLS-1$
                + "', applicationId=''); EDT could not derive a project-default application " //$NON-NLS-1$
                + "from that project." + returned + " Cannot derive the target. Bind the " //$NON-NLS-1$ //$NON-NLS-2$
                + "configuration to an application in EDT, or pass projectName + applicationId " //$NON-NLS-1$
                + "explicitly.").toJson()); //$NON-NLS-1$
        }
        return TargetResolution.resolved(cfgProject, derived, cfg, true);
    }

    /** Whether a derived id can be handed to {@code IApplicationManager.getApplication}. */
    private static boolean isApplicationManagerId(String applicationId)
    {
        return applicationId != null && !applicationId.isEmpty()
            && !applicationId.startsWith(LaunchConfigUtils.LAUNCH_APP_ID_PREFIX)
            && !applicationId.startsWith(LaunchConfigUtils.ATTACH_APP_ID_PREFIX);
    }

    /**
     * Outcome of resolving a launch-configuration name: either the resolved project + applicationId,
     * or an error tool-result JSON.
     */
    private static final class TargetResolution
    {
        private final String projectName;
        private final String applicationId;
        private final String error;
        /** The resolved configuration itself - the CLIENT's credentials are written onto it. */
        private final ILaunchConfiguration config;
        /** Whether EDT's project-default application supplied the id. */
        private final boolean derivedApplicationId;

        private TargetResolution(String projectName, String applicationId, String error,
            ILaunchConfiguration config, boolean derivedApplicationId)
        {
            this.projectName = projectName;
            this.applicationId = applicationId;
            this.error = error;
            this.config = config;
            this.derivedApplicationId = derivedApplicationId;
        }

        static TargetResolution resolved(String projectName, String applicationId,
                ILaunchConfiguration config, boolean derivedApplicationId)
        {
            return new TargetResolution(projectName, applicationId, null, config,
                derivedApplicationId);
        }

        ILaunchConfiguration config()
        {
            return config;
        }

        static TargetResolution error(String error)
        {
            return new TargetResolution(null, null, error, null, false);
        }

        String projectName()
        {
            return projectName;
        }

        String applicationId()
        {
            return applicationId;
        }

        String error()
        {
            return error;
        }

        boolean derivedApplicationId()
        {
            return derivedApplicationId;
        }
    }

    /**
     * The application whose infobase the credentials are stored for.
     *
     * @param projectName the project
     * @param applicationId the application
     * @param derivedApplicationId whether EDT's project-default application supplied the id
     */
    record StoreTarget(String projectName, String applicationId, boolean derivedApplicationId)
    {
    }

    /**
     * The launch configuration whose CLIENT credentials are written as well.
     *
     * @param name the launch configuration named as the target, or {@code null} when the target was
     *     given as projectName + applicationId
     * @param config the resolved launch configuration, or {@code null}
     */
    record ClientLaunch(String name, ILaunchConfiguration config)
    {
    }

    /**
     * What the store wrote, as the success answer reports it.
     *
     * @param user the stored user, or empty for none
     * @param passwordSet whether a non-empty password was stored
     * @param access the access kind
     * @param result the store's verification outcome
     */
    record Stored(String user, boolean passwordSet, InfobaseAccess access, StoreResult result)
    {
    }

    private String store(StoreTarget target, String user, String password, String access, ClientLaunch client)
    {
        // Prelude on the calling thread: resolving the IApplicationManager is a cheap service lookup.
        ApplicationSupport.ManagerResult mr = ApplicationSupport.resolveManager(target.projectName());
        if (!mr.ok())
        {
            return mr.errorJson();
        }
        final IProject project = mr.project();
        final IApplicationManager appManager = mr.manager();
        return storeWithBindings(project, appManager, target, user, password, access, client);
    }

    InfobaseBindings captureBindings(IApplicationManager manager)
    {
        return InfobaseBindings.capture(manager);
    }

    String storeWithBindings(IProject project, IApplicationManager appManager, StoreTarget target, String user,
            String password, String access, ClientLaunch client)
    {
        return captureBindings(appManager).run(() -> storeResolved(project, appManager, target, user, password,
            access, client), target.projectName(), false, false);
    }

    String storeResolved(IProject project, IApplicationManager appManager, StoreTarget target, String user,
            String password, String access, ClientLaunch client)
    {
        final String finalProjectName = target.projectName();
        final String finalApplicationId = target.applicationId();
        final String finalUser = user;
        final String finalPassword = password;
        final String finalAccess = access;
        final String finalClientConfigName = client.name();
        final ILaunchConfiguration finalClientConfig = client.config();
        final boolean finalDerivedApplicationId = target.derivedApplicationId();

        // The model work (getApplication -> storeCredentials -> getName) runs in a bounded background
        // Job. Resolving an application can provoke EDT's background application-update-state recompute,
        // which can loop indefinitely on an unbounded worker thread (DesignerSessionPool retries); the
        // Job + short join keeps the call unattended-safe (the UI thread is never blocked).
        BoundedStoreResult<String> storeRun = InfobaseAccessSupport.runBoundedCredentialStore(
            finalApplicationId, InfobaseAccessSupport.CREDENTIAL_STORE_TIMEOUT_MS,
            (publish, writeCommitted, writeAllowed) -> {
                IApplication application = resolveApplication(appManager, project, finalApplicationId, publish);
                if (application == null)
                {
                    return;
                }

                InfobaseAccess accessKind = InfobaseAccessSupport.parseAccess(finalAccess);
                StoreResult storeResult =
                    storeCredentials(application, finalUser, finalPassword,
                        accessKind, writeCommitted, writeAllowed);
                if (storeResult.error() != null)
                {
                    publish.accept(ToolResult.error(storeResult.error()).toJson());
                    return;
                }
                if (StoreResult.Verification.MISMATCHED == storeResult.verification())
                {
                    publish.accept(buildVerificationError(finalProjectName, finalApplicationId,
                        storeResult));
                    return;
                }

                // The credentials have committed and verification has concluded. Record the result
                // before the cosmetic display-name read-back and before the client half starts.
                boolean passwordSet = finalPassword != null && !finalPassword.isEmpty();
                Stored stored = new Stored(storedUserOf(finalUser), passwordSet, accessKind, storeResult);
                publish.accept(buildSuccess(finalProjectName, finalApplicationId,
                    finalDerivedApplicationId, finalApplicationId, stored, finalClientConfigName,
                    CLIENT_WRITE_UNFINISHED));

                // The agent half has committed, so now — and only now — the CLIENT half. Writing it
                // after the commit means a failure of the agent half leaves the launch configuration
                // untouched instead of silently rewritten by a call that answered success:false.
                String clientError = configureClient(writeAllowed, finalClientConfigName,
                    finalClientConfig, finalUser, finalPassword,
                    InfobaseAccessSupport.isOsAccess(finalAccess));
                publish.accept(buildSuccess(finalProjectName, finalApplicationId,
                    finalDerivedApplicationId, finalApplicationId, stored, finalClientConfigName, clientError));

                // Best-effort enrich: replace the applicationId-named success with the real display name.
                try
                {
                    String name = application.getName();
                    if (name != null && !name.isEmpty())
                    {
                        publish.accept(buildSuccess(finalProjectName, finalApplicationId,
                            finalDerivedApplicationId, name, stored, finalClientConfigName, clientError));
                    }
                }
                catch (Exception e) // NOSONAR cosmetic read-back — keep the applicationId-named success
                {
                    // The credentials are already stored; keep the success recorded above.
                }
            });
        return finishBoundedStore(storeRun, finalProjectName, finalApplicationId);
    }

    /** The application to store for; {@code null} after publishing why it could not be resolved. */
    private static IApplication resolveApplication(IApplicationManager appManager, IProject project,
        String applicationId, Consumer<String> publish)
    {
        Optional<IApplication> appOpt;
        try
        {
            appOpt = appManager.getApplication(project, applicationId);
        }
        catch (Exception e) // NOSONAR EDT application lookup — surface as an actionable error
        {
            publish.accept(ToolResult.error("Error resolving application '" + applicationId //$NON-NLS-1$
                + "': " + e.getMessage()).toJson()); //$NON-NLS-1$
            return null;
        }
        if (!appOpt.isPresent())
        {
            publish.accept(ToolResult.error("Application not found: " + applicationId //$NON-NLS-1$
                + ". Use get_applications to get valid application IDs.").toJson()); //$NON-NLS-1$
            return null;
        }
        return appOpt.get();
    }

    /** The user the answer reports: the stored one, or empty for none. */
    private static String storedUserOf(String user)
    {
        return user == null ? "" : user; //$NON-NLS-1$
    }

    StoreResult storeCredentials(IApplication application, String user, String password,
            InfobaseAccess access, Runnable writeCommitted, CredentialWriteControl writeAllowed)
    {
        return InfobaseAccessSupport.storeCredentials(application, user, password, access, writeCommitted, writeAllowed);
    }

    /** Maps the shared bounded-store snapshot after its write permission has closed. */
    static String finishBoundedStore(BoundedStoreResult<String> storeRun, String projectName,
        String applicationId)
    {
        return boundedStoreOutcome(storeRun, projectName, applicationId);
    }

    /** Maps the shared bounded credential-store outcome onto this tool's existing result contract. */
    private static String boundedStoreOutcome(BoundedStoreResult<String> storeRun,
        String projectName, String applicationId)
    {
        BoundedJob.Result bounded = storeRun.boundedResult();
        if (storeRun.writeInProgress())
        {
            ToolResult pending = ToolResult.errorWithUnknownMutationOutcome(
                "Credential storage stopped waiting while an admitted native write " //$NON-NLS-1$
                + "was still in progress; it may still complete. Inspect secure storage and the launch " //$NON-NLS-1$
                + "configuration after the operation finishes before retrying.") //$NON-NLS-1$
                .put("mutationPending", true); //$NON-NLS-1$
            if (storeRun.writeCommitted())
            {
                pending.put("mutationCommitted", true); //$NON-NLS-1$
            }
            return pending.toJson();
        }
        if (bounded.getOutcome() == BoundedJob.Outcome.INTERRUPTED)
        {
            if (storeRun.publishedResult() != null)
            {
                return storeRun.publishedResult();
            }
            return storeRun.writeCommitted()
                ? ToolResult.errorAfterMutation("Storing infobase credentials was interrupted " //$NON-NLS-1$
                    + "after the credentials write committed; EDT may still be verifying the " //$NON-NLS-1$
                    + "read-back.").toJson() //$NON-NLS-1$
                : ToolResult.error("Storing infobase credentials was interrupted.").toJson(); //$NON-NLS-1$
        }
        boolean finished = bounded.getOutcome() == BoundedJob.Outcome.COMPLETED
            || bounded.getOutcome() == BoundedJob.Outcome.NOT_RUN;
        return storeOutcome(finished, storeRun.publishedResult(), storeRun.writeCommitted(),
            projectName, applicationId);
    }

    /**
     * The sentence that tells the caller whether the launched CLIENT is covered as well.
     *
     * <p>The two consumers are different processes: the designer agent reads the infobase access
     * settings, the client reads its own launch-configuration attributes. Saying only "credentials
     * stored" made a caller believe a launch would now work when it still popped the platform's
     * login dialog (issue #359), so the answer names exactly what was configured.
     *
     * <p>It reports what THIS call did, not what a launch will do. A launch configuration nobody
     * touched here may already carry a user somebody set by hand, and one this call did write can
     * still fail at connect on a user that does not exist or a wrong password — so the wording says
     * "not configured by this call", never "will fail".
     *
     * @param clientConfigName the launch configuration that was updated, or {@code null} when the
     *     target was given as projectName + applicationId and no configuration was touched
     * @param clientError the reason the launch configuration could not be updated, or {@code null}
     * @return the sentence to append to the success message
     */
    static String clientNote(String clientConfigName, String clientError)
    {
        if (clientConfigName == null)
        {
            return "The launched CLIENT reads its user from a launch configuration instead, which is " //$NON-NLS-1$
                + "NOT covered here: call this tool with launchConfigurationName to configure that " //$NON-NLS-1$
                + "too, or the client will keep asking for a password at launch unless its " //$NON-NLS-1$
                + "'Client application user' section was already filled in by hand."; //$NON-NLS-1$
        }
        if (clientError != null)
        {
            return "The launch configuration '" + clientConfigName + "' could NOT be updated (" //$NON-NLS-1$ //$NON-NLS-2$
                + clientError + "), so its client user is whatever it was before - set it in the " //$NON-NLS-1$
                + "'Client application user' section by hand if the client still asks for a " //$NON-NLS-1$
                + "password."; //$NON-NLS-1$
        }
        // Deliberately says nothing about a "user": with access=OS the section carries none.
        return "The launch configuration '" + clientConfigName + "' was updated as well, so the " //$NON-NLS-1$ //$NON-NLS-2$
            + "launched client authenticates from its own settings instead of asking - as long as " //$NON-NLS-1$
            + "what was stored is valid for this infobase."; //$NON-NLS-1$
    }

    /**
     * Builds the SUCCESS tool-result JSON. The same field set, including storage and verification,
     * is emitted whether
     * the display name is the applicationId (persist-first) or the real read-back name, so the
     * output shape is identical across branches.
     */
    static String buildSuccess(String projectName, String applicationId, String displayName, Stored stored,
            String clientConfigName, String clientError)
    {
        return buildSuccess(projectName, applicationId, false, displayName, stored, clientConfigName, clientError);
    }

    /** Same success payload, explicitly reporting a project-default application derivation. */
    static String buildSuccess(String projectName, String applicationId,
            boolean derivedApplicationId, String displayName, Stored stored, String clientConfigName,
            String clientError)
    {
        String storedUser = stored.user();
        InfobaseAccess accessKind = stored.access();
        StoreResult storeResult = stored.result();
        String derivedNote = derivedApplicationId
            ? " The launch configuration had no applicationId attribute, so EDT's project-default " //$NON-NLS-1$
                + "application '" + applicationId + "' was derived for project '" + projectName + "'." //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            : ""; //$NON-NLS-1$
        String storageStatement = StoreResult.Verification.VERIFIED == storeResult.verification()
            ? "Stored infobase access credentials" //$NON-NLS-1$
            : "EDT accepted the infobase access-settings update"; //$NON-NLS-1$
        String locationConnector = StoreResult.Verification.VERIFIED == storeResult.verification()
            ? ") in EDT secure preferences keyed by infobase '" //$NON-NLS-1$
            : ") targeting EDT secure preferences keyed by infobase '"; //$NON-NLS-1$
        ToolResult result = ToolResult.success()
            .put(KEY_CLIENT_CONFIGURED, clientConfigName != null && clientError == null)
            .put(McpKeys.PROJECT, projectName)
            .put(McpKeys.APPLICATION_ID, applicationId)
            .put(KEY_APPLICATION_NAME, displayName)
            .put(KEY_USER, storedUser)
            .put(KEY_ACCESS, accessKind.name())
            .put(KEY_PASSWORD_SET, stored.passwordSet())
            .put(STORED_FOR, storedFor(storeResult))
            .put(VERIFICATION, verificationName(storeResult))
            .put("verificationReason", storeResult.verificationReason()); //$NON-NLS-1$
        if (storeResult.passwordMatched() != null)
        {
            result.put(PASSWORD_MATCHED, storeResult.passwordMatched());
        }
        return result.put(McpKeys.MESSAGE, storageStatement + " for application '" //$NON-NLS-1$
                + displayName + "' (user '" + storedUser + "', access " //$NON-NLS-1$ //$NON-NLS-2$
                + accessKind.name() + locationConnector //$NON-NLS-1$
                + storeResult.storedForName() + "' (UUID " + storeResult.storedForUuid() + ")." //$NON-NLS-1$ //$NON-NLS-2$
                + derivedNote + verificationNote(storeResult) //$NON-NLS-1$
                + " A wrong credential value is reported only when EDT connects. " //$NON-NLS-1$
                + clientNote(clientConfigName, clientError))
            .toJson();
    }

    static String buildVerificationError(String projectName, String applicationId,
            StoreResult storeResult)
    {
        ToolResult result = ToolResult.errorAfterMutation(
            "Infobase access-settings read-back did not match the requested values: " //$NON-NLS-1$
                + storeResult.verificationReason())
            .put(McpKeys.PROJECT, projectName)
            .put(McpKeys.APPLICATION_ID, applicationId)
            .put(STORED_FOR, storedFor(storeResult))
            .put(VERIFICATION, verificationName(storeResult))
            .put(PASSWORD_MATCHED, storeResult.passwordMatched());
        return result.toJson();
    }

    private static Map<String, String> storedFor(StoreResult storeResult)
    {
        Map<String, String> storedFor = new LinkedHashMap<>();
        storedFor.put("name", storeResult.storedForName()); //$NON-NLS-1$
        storedFor.put("uuid", storeResult.storedForUuid()); //$NON-NLS-1$
        return storedFor;
    }

    private static String verificationName(StoreResult storeResult)
    {
        return storeResult.verificationName();
    }

    private static String verificationNote(StoreResult storeResult)
    {
        if (StoreResult.Verification.NOT_VERIFIABLE == storeResult.verification())
        {
            return " Verification could not distinguish the stored settings from EDT's fallback: " //$NON-NLS-1$
                + storeResult.verificationReason();
        }
        return " The access kind, user name, and password matched when read back; the password " //$NON-NLS-1$
            + "itself is not returned."; //$NON-NLS-1$
    }

    /**
     * Pure, headless-testable seam mapping the bounded-Job outcome to the tool-result JSON. When the
     * Job recorded a result it is returned verbatim. Otherwise a graceful error is produced: a
     * post-mutation timeout when the write committed but read-back did not finish, the original
     * uncertainty wording when the write had not committed, or a "no result" message when the Job
     * finished without recording anything.
     *
     * @param finished whether the Job completed within the timeout budget
     * @param recordedJson the JSON the Job recorded (success or error), or {@code null} if none
     * @param projectName the target project name (for the timeout message)
     * @param applicationId the target application ID (for the timeout message)
     * @return the tool-result JSON
     */
    static String storeOutcome(boolean finished, String recordedJson, String projectName,
            String applicationId)
    {
        return storeOutcome(finished, recordedJson, recordedJson != null, projectName, applicationId);
    }

    /** Same mapper with the persistent-write boundary represented independently of final JSON. */
    static String storeOutcome(boolean finished, String recordedJson, boolean writeCommitted,
            String projectName, String applicationId)
    {
        if (recordedJson != null)
        {
            return recordedJson;
        }
        if (!finished)
        {
            if (writeCommitted)
            {
                return ToolResult.errorAfterMutation("Storing infobase credentials timed out after " //$NON-NLS-1$
                    + CREDENTIALS_TIMEOUT_SECONDS + " seconds for application " + applicationId //$NON-NLS-1$
                    + " in project " + projectName //$NON-NLS-1$
                    + ". The credentials write did commit, but EDT did not finish read-back " //$NON-NLS-1$
                    + "verification before the deadline; do not retry based on this timeout.") //$NON-NLS-1$
                    .toJson();
            }
            return ToolResult.error("Storing infobase credentials timed out after " //$NON-NLS-1$
                + CREDENTIALS_TIMEOUT_SECONDS + " seconds for application " + applicationId //$NON-NLS-1$
                + " in project " + projectName //$NON-NLS-1$
                + ". The credentials may not be stored; retry, or set them after the project " //$NON-NLS-1$
                + "finishes building.").toJson(); //$NON-NLS-1$
        }
        return ToolResult.error("Storing infobase credentials produced no result.").toJson(); //$NON-NLS-1$
    }
}
