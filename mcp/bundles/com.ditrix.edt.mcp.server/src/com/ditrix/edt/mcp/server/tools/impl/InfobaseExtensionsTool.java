/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.impl;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import com.ditrix.edt.mcp.server.utils.AllowedRoots;
import com.ditrix.edt.mcp.server.utils.LocationScrubber;
import com.ditrix.edt.mcp.server.host.HostKind;
import com.ditrix.edt.mcp.server.utils.MetadataCascadeBudget;
import com.ditrix.edt.mcp.server.utils.ToolWaitBudget;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonNumbers;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.utils.ApplicationSupport;
import com.ditrix.edt.mcp.server.utils.BoundedJob;
import com.ditrix.edt.mcp.server.utils.ConsentOperationBudget;
import com.ditrix.edt.mcp.server.utils.BranchInfobaseBinding;
import com.ditrix.edt.mcp.server.utils.ConsentPreview;
import com.ditrix.edt.mcp.server.utils.DesignerExtensionBackend;
import com.ditrix.edt.mcp.server.utils.DestructiveConsentGate;
import com.ditrix.edt.mcp.server.utils.DestructiveConsentGate.ConsentDecision;
import com.ditrix.edt.mcp.server.utils.InfobaseAuthDialogSuppressor;
import com.ditrix.edt.mcp.server.utils.InfobaseSessionSupport;
import com.ditrix.edt.mcp.server.utils.InfobaseSessionErrorProjection;
import com.ditrix.edt.mcp.server.utils.InfobaseExtensionLifecycle;
import com.ditrix.edt.mcp.server.utils.InfobaseExtensionLifecycle.Request;
import com.ditrix.edt.mcp.server.utils.InfobaseExtensionLifecycle.Target;
import com.ditrix.edt.mcp.server.utils.LaunchLifecycleUtils;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;
import com.e1c.g5.dt.applications.IApplication;

/** Lists and manages compiled extensions directly in an application's infobase. */
public class InfobaseExtensionsTool implements IMcpTool
{
    private static final String EXTENSION_NAME = "extensionName"; //$NON-NLS-1$
    private static final String SAFE_MODE = "safeMode"; //$NON-NLS-1$
    private static final String PROTECTION_FROM_DANGEROUS_ACTIONS = "protectionFromDangerousActions"; //$NON-NLS-1$
    private static final String CONFIRM = "confirm"; //$NON-NLS-1$
    private static final String VERIFICATION = "verification"; //$NON-NLS-1$
    private static final String CFE_PATH = "cfePath"; //$NON-NLS-1$

    /** Two application lookup windows precede the operation, whose job also reserves consent. */
    static final int MAX_TIMEOUT_SECONDS = MetadataCascadeBudget.MAX_EXTENSION_TIMEOUT_SECONDS;

    public static final String NAME = "infobase_extensions";

    /** The timeoutSeconds argument, or null when it is not an integer in range. */
    private static Integer timeoutSecondsArgument(Map<String, String> params)
    {
        try
        {
            return JsonNumbers.extractStrictInt(params, "timeoutSeconds", 120, 10, MAX_TIMEOUT_SECONDS); //$NON-NLS-1$
        }
        catch (IllegalArgumentException e)
        {
            return null;
        }
    }

    static ConsentOperationBudget operationBudget(int timeoutSeconds, boolean confirm, HostKind host)
    {
        return confirm ? new ConsentOperationBudget(timeoutSeconds * 1000L, host) : null;
    }

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "List installed infobase extensions and install, update or uninstall .cfe files. "
            + "DESTRUCTIVE: call once WITHOUT confirm to preview a write, then with confirm=true and expectedHash from the preview's contentHash; "
            + "writes require user consent; update verification requires a changed expectedVersion, or a changed safeMode/protectionFromDangerousActions confirmed by read-back with no new version claimed (verifiedFlagsOnly, content not verified). "
            + "Full parameters and examples: call get_tool_guide('infobase_extensions').";
    }

    @Override
    public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .stringProperty(McpKeys.PROJECT_NAME, "Configuration project owning the application.", true)
            .stringProperty(McpKeys.APPLICATION_ID, "Exact target ID from get_applications; never inferred.", true)
            .enumProperty(McpKeys.ACTION, "Default list.", "list", "install", "update", "uninstall")
            .stringProperty(EXTENSION_NAME, "Required for writes: exact programmatic extension name.")
            .stringProperty(CFE_PATH, AllowedRoots.describe("The .cfe file; required for install/update"))
            .booleanProperty(SAFE_MODE, "Install defaults true; update preserves the installed value.")
            .booleanProperty(PROTECTION_FROM_DANGEROUS_ACTIONS, "Install defaults true; update preserves the installed value.")
            .stringProperty("expectedVersion", "Optional exact read-back version; update verification requires a value different from the installed version unless only a runtime flag changed and no new version is claimed.")
            .booleanProperty(CONFIRM, "Default false previews; true requests consent and executes the write.")
            .stringProperty("expectedHash", "Required with confirm=true: contentHash from the preview; changed inputs require a fresh preview.")
            .integerProperty("timeoutSeconds", "Operation deadline, 10.." + MAX_TIMEOUT_SECONDS //$NON-NLS-1$ //$NON-NLS-2$
                + "; default 120; includes planning; consent pauses this deadline. A timeout does not imply rollback.") //$NON-NLS-1$
            .build();
    }

    @Override
    public String getOutputSchema()
    {
        return JsonSchemaBuilder.object()
            .booleanProperty("success", "Whether the requested operation succeeded.", true)
            .stringProperty(McpKeys.PROJECT_NAME, "Resolved project.")
            .stringProperty(McpKeys.APPLICATION_ID, "Resolved target application ID.")
            .stringProperty(McpKeys.ACTION, "Requested operation.")
            .objectArrayProperty("extensions", "Installed extension records with name, version, active, safeMode and protectionFromDangerousActions; versionReported:false replaces version when the Designer agent did not report it.")
            .objectProperty("actualState", "Observed extension state after a write; absent after uninstall.")
            .objectProperty("stateBefore", "Observed extension state before a write.")
            .stringProperty(EXTENSION_NAME, "Exact name selected by the caller.")
            .booleanProperty("requestedSafeMode", "Effective safeMode in the preview.")
            .booleanProperty("requestedProtectionFromDangerousActions", "Effective protection in the preview.")
            .stringProperty("message", "Preview instructions.")
            .integerProperty("count", "Number of installed extensions.")
            .booleanProperty("requiresConfirmation", "True for a write preview.")
            .stringProperty("contentHash", "Preview state hash; pass as expectedHash with confirm=true.")
            .booleanProperty("extensionInstalled", "Actual presence after a completed write.")
            .stringProperty(VERIFICATION, "verified, verifiedFlagsOnly (changed flags confirmed, content not verified), mismatched or notVerified.")
            .stringProperty("verificationReason", "Why read-back could not verify the operation.")
            .stringProperty("verificationScope", "The observations this verification proves.")
            .booleanProperty("mutationOutcomeUnknown", "A failed or cancelled write may have changed the infobase.")
            .stringProperty("error", "Actionable error when success=false.")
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
        return true;
    }

    @Override
    public boolean returnsInfobaseData()
    {
        return true;
    }

    @Override
    public String execute(Map<String, String> params)
    {
        // Answers name a location by its Allowed root, never by the folder.
        return LocationScrubber.scrubAnswer(executeInRoots(params));
    }

    private String executeInRoots(Map<String, String> params)
    {
        String required = JsonUtils.requireArguments(params, McpKeys.PROJECT_NAME, McpKeys.APPLICATION_ID);
        if (required != null)
        {
            return required;
        }
        String projectName = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);
        String applicationId = JsonUtils.extractStringArgument(params, McpKeys.APPLICATION_ID);
        try
        {
            for (String key : List.of(CONFIRM, SAFE_MODE, PROTECTION_FROM_DANGEROUS_ACTIONS))
            {
                if (params.containsKey(key) && !List.of("true", "false").contains(params.get(key)))
                {
                    return ToolResult.error(key + " must be a JSON boolean true or false; correct the value and retry.").toJson();
                }
            }
            String action = JsonUtils.extractStringArgument(params, McpKeys.ACTION);
            action = action == null ? "list" : action;
            String file = JsonUtils.extractStringArgument(params, CFE_PATH);
            Path cfe;
            try
            {
                // Only install and update read the file; other actions refuse it as a parameter.
                boolean reads = "install".equals(action) || "update".equals(action); //$NON-NLS-1$ //$NON-NLS-2$
                cfe = file == null ? null : reads ? AllowedRoots.resolve(file, "cfePath").path() : Path.of(""); //$NON-NLS-1$ //$NON-NLS-2$
            }
            catch (IllegalArgumentException refused)
            {
                return ToolResult.error(refused.getMessage()).toJson();
            }
            Request request = new Request(action, JsonUtils.extractStringArgument(params, EXTENSION_NAME),
                cfe,
                params.containsKey(SAFE_MODE) ? JsonUtils.extractBooleanArgument(params, SAFE_MODE, true) : null,
                params.containsKey(PROTECTION_FROM_DANGEROUS_ACTIONS)
                    ? JsonUtils.extractBooleanArgument(params, PROTECTION_FROM_DANGEROUS_ACTIONS, true) : null,
                JsonUtils.extractStringArgument(params, "expectedVersion"),
                JsonUtils.extractBooleanArgument(params, CONFIRM, false),
                JsonUtils.extractStringArgument(params, "expectedHash"));
            String validation = InfobaseExtensionLifecycle.validate(request);
            if (validation != null)
            {
                return ToolResult.error(validation).toJson();
            }
            Integer timeoutArgument = timeoutSecondsArgument(params);
            if (timeoutArgument == null)
            {
                return ToolResult.error("timeoutSeconds must be an integer from 10 to " + MAX_TIMEOUT_SECONDS //$NON-NLS-1$
                    + "; correct it and retry.").toJson(); //$NON-NLS-1$
            }
            int timeout = timeoutArgument;
            AtomicReference<ApplicationSupport.ManagerResult> manager = new AtomicReference<>();
            AtomicReference<IApplication> targetApplication = new AtomicReference<>();
            String lookupError = ToolWaitBudget.call(NAME + " preflight", //$NON-NLS-1$
                MetadataCascadeBudget.PREFLIGHT_TIMEOUT_MS, () -> {
                    var resolved = ApplicationSupport.resolveManager(projectName);
                    if (resolved.errorJson() != null) return resolved.errorJson();
                    manager.set(resolved);
                    ToolWaitBudget.checkActive();
                    var read = ApplicationSupport.getApplicationBounded(resolved.manager(), resolved.project(),
                        applicationId, ToolWaitBudget.innerWaitMs(ApplicationSupport.LOOKUP_TIMEOUT_MS));
                    if (!read.concluded()) return ToolResult.error(read.deadlineFailure()).toJson();
                    var found = read.valueOrRethrow();
                    if (found.isEmpty()) return ToolResult.error("Application '" + applicationId //$NON-NLS-1$
                        + "' was not found in project '" + projectName //$NON-NLS-1$
                        + "'; use get_applications to select the target infobase.").toJson(); //$NON-NLS-1$
                    targetApplication.set(found.get());
                    return null;
                }, false);
            if (lookupError != null) return lookupError;
            // Created only after the preflight phase returned: the two phases never share a deadline.
            ConsentOperationBudget budget = operationBudget(timeout, request.confirm(), HostKind.current());
            var resolved = manager.get();
            IApplication application = targetApplication.get();
            AtomicReference<ToolResult> result = new AtomicReference<>();
            AtomicBoolean sessionsChecked = new AtomicBoolean();
            BoundedJob.Result bounded = ConsentOperationBudget.run("Infobase extensions: " + applicationId, //$NON-NLS-1$
                timeout * 1000L, budget, monitor -> {
                    InfobaseAuthDialogSuppressor.markActivityStart();
                    // Carried explicitly into the Designer connection's action: its thread is EDT's, not ours.
                    ConsentOperationBudget operation = ConsentOperationBudget.current();
                    try
                    {
                        var lock = LaunchLifecycleUtils.lockFor(projectName, applicationId);
                        // I2: never past the live operation remainder minus slack, so the lock refusal is the answer.
                        long lockWaitMs = ToolWaitBudget.innerWaitMs(LaunchLifecycleUtils.SESSIONS_LOCK_TIMEOUT_MS);
                        var acquisition = lock.tryAcquire(lockWaitMs, monitor);
                        if (!acquisition.acquired())
                        {
                            result.set(ToolResult.error(LaunchLifecycleUtils.lockNotAcquiredMessage(acquisition,
                                projectName, applicationId, lockWaitMs)));
                            return;
                        }
                        try
                        {
                            result.set(DesignerExtensionBackend.withConnection(resolved.project(), application,
                                monitor, backend -> ConsentOperationBudget.call(operation,
                                    () -> InfobaseExtensionLifecycle.execute(request,
                                    new Target(projectName, applicationId), backend,
                                    preview -> {
                                        ConsentDecision decision = DestructiveConsentGate.getInstance().requireConsent(NAME,
                                            new ConsentPreview(preview.getTitle(), "Application " + applicationId + ": "
                                                + preview.getSubtitle(), preview.getTotalCount(), preview.getTopNames()));
                                        if (decision != ConsentDecision.ALLOW)
                                        {
                                            throw new IllegalStateException(DestructiveConsentGate.consentDeniedMessage(decision, NAME));
                                        }
                                        return true;
                                    },
                                    () -> {
                                        DesignerExtensionBackend.checkCancelled(monitor);
                                        String refusal = BranchInfobaseBinding.refusalOrNull(resolved.project(), application, applicationId);
                                        if (refusal != null)
                                        {
                                            throw new IllegalStateException(refusal);
                                        }
                                        if (InfobaseSessionSupport.appliesTo(application) && sessionsChecked.compareAndSet(false, true))
                                        {
                                            String sessionRefusal = sessionRefusal(InfobaseSessionSupport.listSessions(
                                                application,
                                                ToolWaitBudget.innerWaitMs(InfobaseSessionSupport.LIST_TIMEOUT_MS)));
                                            if (sessionRefusal != null)
                                            {
                                                throw new IllegalStateException(sessionRefusal);
                                            }
                                        }
                                        String invalidFile = InfobaseExtensionLifecycle.validate(request);
                                        if (invalidFile != null)
                                        {
                                            throw new IllegalArgumentException(invalidFile);
                                        }
                                    }, ToolWaitBudget::beginMutation))));
                        }
                        finally
                        {
                            lock.unlock();
                        }
                    }
                    finally
                    {
                        InfobaseAuthDialogSuppressor.markActivityEnd();
                    }
                }, null);
            String response = result.get() == null ? null : result.get().put(McpKeys.PROJECT_NAME, projectName)
                .put(McpKeys.APPLICATION_ID, applicationId).put(McpKeys.ACTION, action).toJson();
            return answer(bounded, budget, timeout * 1000L, applicationId, response);
        }
        catch (Exception e)
        {
            return ToolResult.error("Could not manage extensions for application '" + applicationId + "': "
                + PlatformFailures.describeWithRootCause(e)
                + ". Check get_applications and the supplied parameters, then retry.").toJson();
        }
    }

    /**
     * The answer of the operation phase (I3, I6): a failed or unfinished run goes to {@link #failure}; a completed
     * one is the worker's answer, marked unknown when it is an error after the write was admitted. Package-visible
     * for the admission matrix.
     */
    static String answer(BoundedJob.Result bounded, ConsentOperationBudget budget, long timeoutMs,
        String applicationId, String response)
    {
        if (!bounded.isSuccess() || response == null)
        {
            return failure(bounded, budget, timeoutMs, applicationId);
        }
        return ConsentOperationBudget.markAfterAdmission(budget, response);
    }

    /**
     * The answer of an operation that did not complete (I3, I6): the only evidence of a write is the admission of the
     * mutation boundary against the operation deadline. Not admitted - lock, connection, staging, consent, pre-read
     * or a preview - means nothing was written and, the deadline being closed, nothing will be; an unfinished wait
     * says so. Package-visible for the outcome matrix.
     */
    static String failure(BoundedJob.Result bounded, ConsentOperationBudget budget, long timeoutMs,
        String applicationId)
    {
        boolean unknown = ConsentOperationBudget.mutationAdmitted(budget);
        if (!unknown && budget != null && BoundedJob.isInconclusive(bounded.getOutcome()))
        {
            return ToolWaitBudget.unadmittedMutation(NAME, timeoutMs).put(VERIFICATION, "notVerified") //$NON-NLS-1$
                .put(McpKeys.APPLICATION_ID, applicationId).toJson();
        }
        String reason = bounded.getFailure() != null ? PlatformFailures.describeWithRootCause(bounded.getFailure())
            : "operation ended with " + bounded.getOutcome() + " after " + bounded.getElapsedMs() + " ms"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        return ToolWaitBudget.markAfterAdmission(budget,
            ToolResult.error("Infobase extension operation failed: " + reason //$NON-NLS-1$
            + ". Check set_infobase_credentials for authentication, infobase_sessions for locks, " //$NON-NLS-1$
            + "and the EDT Error Log. Read action=list before retrying.") //$NON-NLS-1$
            .put(VERIFICATION, "notVerified") //$NON-NLS-1$
            .put(McpKeys.APPLICATION_ID, applicationId).toJson());
    }

    /** Unreadable is never an empty inventory; Designer kind alone does not identify EDT ownership. */
    static String sessionRefusal(InfobaseSessionSupport.ReadResult sessions)
    {
        if (!sessions.isReadable())
        {
            return "Cannot verify infobase sessions: " + sessions.unreachableReason()
                + ". Inspect infobase_sessions(action='list') and retry after the server is reachable.";
        }
        var blockers = sessions.sessions().stream().filter(s -> !InfobaseSessionSupport.isDesignerSession(s)).toList();
        return blockers.isEmpty() ? null : "Infobase has active non-Designer sessions: "
            + InfobaseSessionErrorProjection.fields(blockers)
            + ". Inspect infobase_sessions and obtain separate consent before terminating sessions, then retry.";
    }
}
