/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.infobase;

import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseAssociation.validateRegisterPath;
import static com.ditrix.edt.mcp.server.tools.infobase.StandaloneCreation.createStandaloneServer;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

import com.ditrix.edt.mcp.server.utils.AllowedRoots;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.base.OperationJob;
import com.ditrix.edt.mcp.server.tools.impl.CreateInfobaseTool;
import com.ditrix.edt.mcp.server.utils.InfobaseAccessSupport;
import com.ditrix.edt.mcp.server.utils.InfobaseTarget;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker;
import com.ditrix.edt.mcp.server.utils.ServerInfobaseTarget;

/** Validates creation options and dispatches to the requested infobase kind. */
public final class InfobaseCreation
{
    private InfobaseCreation()
    {
    }

    /** {@code applicationKind} value for the standalone-server path (autonomous server). */
    public static final String KIND_STANDALONE_SERVER = "standaloneServer"; //$NON-NLS-1$

    /** {@code applicationKind} value for the default file-infobase path. */
    public static final String KIND_INFOBASE = "infobase"; //$NON-NLS-1$

    /** Input/output key: the kind of application to create (file infobase vs standalone server). */
    public static final String KEY_APPLICATION_KIND = "applicationKind"; //$NON-NLS-1$

    /** Output key: applications bound to the project after creation. */
    public static final String KEY_APPLICATIONS = "applications"; //$NON-NLS-1$

    /**
     * Output key: whether the infobase actually surfaced as an application of the project, as
     * ESTABLISHED by the post-association read-back (issue #412). Omitted when the read-back itself
     * could not be completed — a failed read does not establish absence.
     */
    public static final String KEY_BOUND_TO_PROJECT = "boundToProject"; //$NON-NLS-1$

    /** Input/output key: absolute path to the infobase directory. */
    public static final String KEY_INFOBASE_FILE = "infobaseFile"; //$NON-NLS-1$

    public static final String KEY_INFOBASE_SERVER = "infobaseServer"; //$NON-NLS-1$
    public static final String KEY_INFOBASE_REF = "infobaseRef"; //$NON-NLS-1$

    /** Input/output key: display name of the infobase. */
    public static final String KEY_INFOBASE_NAME = "infobaseName"; //$NON-NLS-1$

    /** Input key: infobase connection user to store as access credentials (#194). */
    public static final String KEY_USER = "user"; //$NON-NLS-1$

    /** Input key: authentication kind (INFOBASE / OS) for the stored credentials (#194). */
    public static final String KEY_ACCESS = "access"; //$NON-NLS-1$

    /** Output key: consumer-facing credential read-back conclusion. */
    public static final String KEY_VERIFICATION = "verification"; //$NON-NLS-1$

    /** Output key: why credential read-back mismatched or could not prove persistence. */
    public static final String KEY_VERIFICATION_REASON = "verificationReason"; //$NON-NLS-1$

    /** The arguments the registry must not keep with the job. */
    private static final List<String> SECRET_KEYS = List.of(KEY_USER, "password"); //$NON-NLS-1$

    public static String execute(Map<String, String> params)
    {
        return execute(params, BackgroundJobs.shared());
    }

    /** {@link #execute(Map)} over a given registry; package-visible for tests. */
    static String execute(Map<String, String> params, BackgroundJobs jobs)
    {
        // Required parameters
        String err = JsonUtils.requireArgument(params, McpKeys.PROJECT_NAME);
        if (err != null)
        {
            return err;
        }
        String infobaseServer = JsonUtils.extractStringArgument(params, KEY_INFOBASE_SERVER);
        String infobaseRef = JsonUtils.extractStringArgument(params, KEY_INFOBASE_REF);
        boolean serverTarget = ServerInfobaseTarget.specified(infobaseServer)
            || ServerInfobaseTarget.specified(infobaseRef);
        if (!serverTarget)
        {
            String errFile = JsonUtils.requireArgument(params, KEY_INFOBASE_FILE,
                " (or infobaseServer + infobaseRef with mode='register' for an existing cluster infobase)"); //$NON-NLS-1$
            if (errFile != null)
            {
                return errFile;
            }
        }

        Integer waitSeconds = OperationJob.readWaitSeconds(params);
        if (waitSeconds == null)
        {
            return OperationJob.waitSecondsError(params);
        }
        InfobaseJob job = job(params, jobs, waitSeconds.intValue(), serverTarget);
        String busy = OperationJob.busyRefusal(jobs, job.call());
        return busy != null ? busy : dispatch(params, serverTarget, infobaseServer, infobaseRef, job);
    }

    /** What the call's answers say about its job, and what the job's record must not keep. */
    static InfobaseJob job(Map<String, String> params, BackgroundJobs jobs, int waitSeconds, boolean serverTarget)
    {
        String projectName = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);
        String infobase = serverTarget ? JsonUtils.extractStringArgument(params, KEY_INFOBASE_SERVER) + "/" //$NON-NLS-1$
            + JsonUtils.extractStringArgument(params, KEY_INFOBASE_REF)
            : JsonUtils.extractStringArgument(params, KEY_INFOBASE_FILE);
        OperationJob.Call call = new OperationJob.Call(CreateInfobaseTool.NAME, "the creation or registration of infobase '" //$NON-NLS-1$
            + infobase + "' for project '" + projectName + "'", //$NON-NLS-1$ //$NON-NLS-2$
            "Check get_applications for project '" + projectName + "' and the infobase itself before creating or " //$NON-NLS-1$ //$NON-NLS-2$
                + "registering it again.", OperationJob.DEFAULT_BUDGET_MS, OperationJob.Hold.project(projectName), //$NON-NLS-1$
            Map.of(McpKeys.PROJECT, projectName));
        return new InfobaseJob(jobs, waitSeconds, call, SECRET_KEYS.stream()
            .map(key -> JsonUtils.extractStringArgument(params, key)).filter(Objects::nonNull).collect(Collectors.toSet()));
    }

    static String dispatch(Map<String, String> params, boolean serverTarget, String infobaseServer,
        String infobaseRef, InfobaseJob job)
    {
        String projectName = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);
        String infobaseFileStr = JsonUtils.extractStringArgument(params, KEY_INFOBASE_FILE);
        String infobaseName = JsonUtils.extractStringArgument(params, KEY_INFOBASE_NAME);
        String platform = JsonUtils.extractStringArgument(params, "platform"); //$NON-NLS-1$
        boolean setDefault = JsonUtils.extractBooleanArgument(params, "setDefault", false); //$NON-NLS-1$
        String modeStr = JsonUtils.extractStringArgument(params, "mode"); //$NON-NLS-1$
        String applicationKind = JsonUtils.extractStringArgument(params, KEY_APPLICATION_KIND);
        String credUser = JsonUtils.extractStringArgument(params, KEY_USER);
        String credPassword = JsonUtils.extractStringArgument(params, "password"); //$NON-NLS-1$
        String credAccess = JsonUtils.extractStringArgument(params, KEY_ACCESS);
        Credentials credentials = new Credentials(credUser, credPassword, credAccess);

        // Reject an out-of-enum access value before doing any work (the schema enum is advisory).
        String credAccessError = InfobaseAccessSupport.accessError(credAccess);
        if (credAccessError != null)
        {
            return ToolResult.error(credAccessError).toJson();
        }

        // Validate applicationKind (default 'infobase'). When absent or 'infobase' the behaviour is
        // byte-identical to the original file-infobase tool.
        FlagResult kind = parseApplicationKind(applicationKind);
        if (kind.error != null)
        {
            return kind.error;
        }
        boolean standaloneServer = kind.value;

        // Validate mode (default 'create'). Parsed BEFORE the credentials guard below (issue #275
        // needs to know register to decide whether standaloneServer+credentials is allowed).
        FlagResult mode = parseMode(modeStr);
        if (mode.error != null)
        {
            return mode.error;
        }
        boolean register = mode.value;

        String targetError = ServerInfobaseTarget.validationError(infobaseServer, infobaseRef,
            infobaseFileStr, register, standaloneServer);
        if (targetError != null)
        {
            return ToolResult.error(targetError).toJson();
        }
        if (serverTarget)
        {
            String building = ProjectStateChecker.buildingErrorOrNull(projectName);
            if (building != null)
            {
                return ToolResult.error(building).toJson();
            }
            return InfobaseSetup.prepareInfobase(projectName,
                new InfobaseTarget(null, new ServerInfobaseTarget(infobaseServer, infobaseRef)),
                new CreationOptions(infobaseName, null, setDefault, true, credentials), job);
        }

        return fileTarget(projectName, infobaseFileStr, standaloneServer,
            new CreationOptions(infobaseName, platform, setDefault, register, credentials), job);
    }

    static String fileTarget(String projectName, String infobaseFileStr, boolean standaloneServer,
        CreationOptions options, InfobaseJob job)
    {
        boolean register = options.register();
        // Credentials (#194) always apply to a FILE infobase's access settings. A newly created
        // standalone server (mode='create') has no existing infobase reference to store them
        // against at this point and would silently drop them — reject up front (before any
        // workspace/service access) rather than no-op. mode='register' wraps an EXISTING file
        // infobase that already has users, so credentials DO apply there (issue #275): the
        // read-back wst-server application is adapted to an InfobaseReference via the widened
        // InfobaseAccessSupport.storeCredentials(IApplication, ...), which is exactly what EDT's
        // own launch path (ServerApplicationBehaviourDelegate) resolves against later.
        if (standaloneServer && !register && options.credentials().any())
        {
            return ToolResult.error("user/password/access are supported only with " //$NON-NLS-1$
                + "applicationKind='infobase' (a file infobase), or with applicationKind=" //$NON-NLS-1$
                + "'standaloneServer' AND mode='register' (a standalone server wrapping an existing, " //$NON-NLS-1$
                + "already-registered infobase). A newly created standalone server " //$NON-NLS-1$
                + "(mode='create') has no existing infobase users yet — omit these parameters or " //$NON-NLS-1$
                + "use mode='register'.").toJson(); //$NON-NLS-1$
        }

        return createAtPath(projectName, infobaseFileStr, standaloneServer, options, job);
    }

    static String createAtPath(String projectName, String infobaseFileStr, boolean standaloneServer,
        CreationOptions options, InfobaseJob job)
    {
        // Validate and normalize the infobase path early (before acquiring services)
        Path infobaseDir;
        try
        {
            infobaseDir = AllowedRoots.resolve(infobaseFileStr, KEY_INFOBASE_FILE).path();
        }
        catch (IllegalArgumentException refused)
        {
            return ToolResult.error(refused.getMessage()).toJson();
        }

        // Standalone server + mode='register': the served infobase must ALREADY exist on disk. Validate
        // the 1Cv8.1CD up front — the SAME check the plain register path uses — BEFORE the (workspace-
        // touching) building-state check and before any service lookup or Job, so a wrong path fails
        // fast and cleanly. (The plain register path runs this same check later, inside createInfobase.)
        if (standaloneServer && options.register())
        {
            String registerError = validateRegisterPath(infobaseDir);
            if (registerError != null)
            {
                return registerError;
            }
        }

        // Refuse only the transient BUILDING state; missing/closed project falls through below.
        String building = ProjectStateChecker.buildingErrorOrNull(projectName);
        if (building != null)
        {
            return ToolResult.error(building).toJson();
        }

        if (standaloneServer)
        {
            // mode='create' creates and serves a NEW infobase; mode='register' wraps an EXISTING file
            // infobase (1Cv8.1CD already on disk) with a standalone server — same registration, minus
            // the database materialization. credentials (issue #275) are only ever non-empty here
            // when register==true — the guard above already rejected mode='create'+credentials.
            return createStandaloneServer(projectName, infobaseDir, options, job);
        }

        return InfobaseSetup.prepareInfobase(projectName, new InfobaseTarget(infobaseDir, null), options, job);
    }

    /**
     * Validates {@code applicationKind} (default {@code 'infobase'}): {@link FlagResult#value} is
     * {@code true} for {@code 'standaloneServer'}, {@code false} for {@code 'infobase'} / absent, and
     * {@link FlagResult#error} carries a ready JSON error for any other value.
     */
    static FlagResult parseApplicationKind(String applicationKind)
    {
        if (applicationKind == null || applicationKind.isEmpty() || KIND_INFOBASE.equals(applicationKind))
        {
            return FlagResult.of(false);
        }
        if (KIND_STANDALONE_SERVER.equals(applicationKind))
        {
            return FlagResult.of(true);
        }
        return FlagResult.failed(ToolResult.error("Invalid applicationKind: '" + applicationKind //$NON-NLS-1$
            + "'. Allowed values: '" + KIND_INFOBASE + "', '" + KIND_STANDALONE_SERVER //$NON-NLS-1$ //$NON-NLS-2$
            + "'.").toJson()); //$NON-NLS-1$
    }

    /**
     * Validates {@code mode} (default {@code 'create'}): {@link FlagResult#value} is {@code true} for
     * {@code 'register'}, {@code false} for {@code 'create'} / absent, and {@link FlagResult#error} carries
     * a ready JSON error for any other value.
     */
    static FlagResult parseMode(String modeStr)
    {
        if (modeStr == null || modeStr.isEmpty() || "create".equals(modeStr)) //$NON-NLS-1$
        {
            return FlagResult.of(false);
        }
        if ("register".equals(modeStr)) //$NON-NLS-1$
        {
            return FlagResult.of(true);
        }
        return FlagResult.failed(ToolResult.error("Invalid mode: '" + modeStr //$NON-NLS-1$
            + "'. Allowed values: 'create', 'register'.").toJson()); //$NON-NLS-1$
    }

    /**
     * A parsed boolean flag, or a ready JSON {@code error} when the input value was out of range. Lets the
     * mode / applicationKind validations early-return out of {@link #execute} without inflating its
     * cognitive complexity.
     */
    static final class FlagResult
    {
        final boolean value;
        final String error;

        private FlagResult(boolean value, String error)
        {
            this.value = value;
            this.error = error;
        }

        static FlagResult of(boolean value)
        {
            return new FlagResult(value, null);
        }

        static FlagResult failed(String error)
        {
            return new FlagResult(false, error);
        }
    }

    /**
     * The per-request options shared by the file-infobase and standalone-server creation paths:
     * display name, platform mask, setDefault, mode='register' and the connection credentials.
     */
    record CreationOptions(String infobaseName, String platform, boolean setDefault, boolean register,
        Credentials credentials)
    {
    }

    /**
     * The infobase connection credentials (#194); any field may be {@code null}/empty when not
     * supplied. Package-visible so the unit tests can drive the result builders.
     */
    static final class Credentials
    {
        final String user;
        final String password;
        final String access;

        Credentials(String user, String password, String access)
        {
            this.user = user;
            this.password = password;
            this.access = access;
        }

        /** Whether the caller supplied any connection-credential argument (user / password / access). */
        boolean any()
        {
            return (user != null && !user.isEmpty())
                || (password != null && !password.isEmpty())
                || (access != null && !access.isEmpty());
        }
    }
}
