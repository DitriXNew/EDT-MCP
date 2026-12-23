/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.impl;

import java.io.IOException;
import java.nio.file.Path;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;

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
import com.ditrix.edt.mcp.server.tools.base.OperationJob;
import com.ditrix.edt.mcp.server.utils.ApplicationSupport;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.BackgroundJobAdmission.ProjectUse;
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
import com.ditrix.edt.mcp.server.utils.InfobaseExtensionLifecycle.Inventories;
import com.ditrix.edt.mcp.server.utils.InfobaseExtensionLifecycle.Request;
import com.ditrix.edt.mcp.server.utils.InfobaseExtensionLifecycle.Target;
import com.ditrix.edt.mcp.server.utils.LaunchLifecycleUtils;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;
import com.ditrix.edt.mcp.server.utils.PublicationScope;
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


    /** The operation bound; it runs inside the job, not inside the open call. */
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

    /** The budget of a confirmed write; its consent was given before the job, so nothing pauses it. */
    static ConsentOperationBudget operationBudget(long operationMs, boolean confirm)
    {
        return confirm ? new ConsentOperationBudget(operationMs, HostKind.current()) : null;
    }

    private final BackgroundJobs jobs;

    private final Environment environment;

    private final Inventories inventories = new Inventories();

    public InfobaseExtensionsTool()
    {
        this(null, Environment.PRODUCTION);
    }

    /** Test seam: the job registry ({@code null} for the shared one) and the platform. */
    InfobaseExtensionsTool(BackgroundJobs jobs, Environment environment)
    {
        this.jobs = jobs;
        this.environment = environment;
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
            + "An unfinished call returns a jobId for get_job_status. "
            + "Full parameters and examples: call get_tool_guide('infobase_extensions').";
    }

    @Override
    public String getInputSchema()
    {
        return OperationJob.waitProperty(JsonSchemaBuilder.object()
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
                + "; default 120; bounds the job, planning included. A timeout does not imply rollback.")) //$NON-NLS-1$
            .build();
    }

    @Override
    public String getOutputSchema()
    {
        return OperationJob.jobProperties(JsonSchemaBuilder.object()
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
            .stringProperty("message", "Preview instructions, or what to do while the job runs.")
            .integerProperty("count", "Number of installed extensions.")
            .booleanProperty("requiresConfirmation", "True for a write preview.")
            .stringProperty("contentHash", "Preview state hash; pass as expectedHash with confirm=true.")
            .booleanProperty("extensionInstalled", "Actual presence after a completed write.")
            .stringProperty(VERIFICATION, "verified, verifiedFlagsOnly (changed flags confirmed, content not verified), mismatched or notVerified.")
            .stringProperty("verificationReason", "Why read-back could not verify the operation.")
            .stringProperty("verificationScope", "The observations this verification proves.")
            .booleanProperty("mutationOutcomeUnknown", "A failed or cancelled write may have changed the infobase.")
            .stringProperty("error", "Actionable error when success=false."))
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
            String booleanError = booleanArgumentError(params);
            if (booleanError != null)
            {
                return booleanError;
            }
            String action = JsonUtils.extractStringArgument(params, McpKeys.ACTION);
            action = action == null ? "list" : action;
            String file = JsonUtils.extractStringArgument(params, CFE_PATH);
            CfeCheck cfe = checkCfe(action, file);
            if (cfe.refusal() != null)
            {
                return cfe.refusal();
            }
            Request request = buildRequest(params, action, cfe.path());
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
            Integer waitSeconds = OperationJob.readWaitSeconds(params);
            if (waitSeconds == null)
            {
                return OperationJob.waitSecondsError(params);
            }
            Resolved resolved = environment.resolve(projectName, applicationId);
            if (resolved.errorJson() != null)
            {
                return resolved.errorJson();
            }
            return start(request, new Target(projectName, applicationId), resolved, timeout, waitSeconds);
        }
        catch (Exception e)
        {
            return unexpected(applicationId, e);
        }
    }

    /** The refusal of the first boolean argument that is not {@code true} or {@code false}, or {@code null}. */
    private static String booleanArgumentError(Map<String, String> params)
    {
        for (String key : List.of(CONFIRM, SAFE_MODE, PROTECTION_FROM_DANGEROUS_ACTIONS))
        {
            if (params.containsKey(key) && !List.of("true", "false").contains(params.get(key)))
            {
                return ToolResult.error(key + " must be a JSON boolean true or false; correct the value and retry.").toJson();
            }
        }
        return null;
    }

    /** The resolved .cfe path ({@code null} without one), or the refusal when the Allowed root refuses it. */
    private record CfeCheck(Path path, String refusal)
    {
    }

    private static CfeCheck checkCfe(String action, String file)
    {
        try
        {
            return new CfeCheck(resolveCfe(action, file), null);
        }
        catch (IllegalArgumentException refused)
        {
            return new CfeCheck(null, ToolResult.error(refused.getMessage()).toJson());
        }
    }

    /** The resolved .cfe path; {@code null} without one. Throws IllegalArgumentException when the root refuses it. */
    private static Path resolveCfe(String action, String file)
    {
        if (file == null)
        {
            return null;
        }
        // Only install and update read the file; other actions refuse it as a parameter.
        boolean reads = "install".equals(action) || "update".equals(action); //$NON-NLS-1$ //$NON-NLS-2$
        return reads ? AllowedRoots.resolve(file, "cfePath").path() : Path.of(""); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** The lifecycle request of the call's arguments. */
    private static Request buildRequest(Map<String, String> params, String action, Path cfe)
    {
        return new Request(action, JsonUtils.extractStringArgument(params, EXTENSION_NAME),
            cfe,
            params.containsKey(SAFE_MODE) ? JsonUtils.extractBooleanArgument(params, SAFE_MODE, true) : null,
            params.containsKey(PROTECTION_FROM_DANGEROUS_ACTIONS)
                ? JsonUtils.extractBooleanArgument(params, PROTECTION_FROM_DANGEROUS_ACTIONS, true) : null,
            JsonUtils.extractStringArgument(params, "expectedVersion"),
            JsonUtils.extractBooleanArgument(params, CONFIRM, false),
            JsonUtils.extractStringArgument(params, "expectedHash"));
    }

    private static String unexpected(String applicationId, Exception e)
    {
        return ToolResult.error("Could not manage extensions for application '" + applicationId + "': "
            + PlatformFailures.describeWithRootCause(e)
            + ". Check get_applications and the supplied parameters, then retry.").toJson();
    }

    /** Obtains consent for a confirmed write, then runs the operation as a job and waits up to {@code waitSeconds}. */
    private String start(Request request, Target target, Resolved resolved, int timeoutSeconds, int waitSeconds)
        throws IOException, NoSuchAlgorithmException
    {
        String applicationId = target.applicationId();
        long timeoutMs = timeoutSeconds * 1000L;
        BackgroundJobs registry = jobs != null ? jobs : BackgroundJobs.shared();
        boolean write = request.confirm();
        String where = "application '" + applicationId + "'"; //$NON-NLS-1$ //$NON-NLS-2$
        // A write uses the project too, so it and a delete_project refuse each other.
        // Reads never exclude each other here; the application lock orders them inside the job.
        OperationJob.Call call = new OperationJob.Call(NAME, "the extension " + request.action() //$NON-NLS-1$
            + (write || "list".equals(request.action()) ? "" : " preview") + " in " + where, write //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                ? "Check the installed extensions with action='list' before writing again; nothing rolls a write back." //$NON-NLS-1$
                : null,
            // The operation's own deadline answers first; the registry's covers a job still queued.
            timeoutMs + ToolWaitBudget.PHASE_SLACK_MS,
            write ? new OperationJob.Hold(where + " or its project", target, ProjectUse.APPLICATION, //$NON-NLS-1$
                PublicationScope.ofName(target.projectName())) : OperationJob.Hold.NOTHING,
            Map.of(McpKeys.PROJECT_NAME, target.projectName(), McpKeys.APPLICATION_ID, applicationId,
                McpKeys.ACTION, request.action()));
        if (write)
        {
            String busy = OperationJob.busyRefusal(registry, call);
            if (busy != null)
            {
                return busy;
            }
            ToolResult refusal = InfobaseExtensionLifecycle.approve(request, target, inventories,
                preview -> consentRefusal(preview, applicationId));
            if (refusal != null)
            {
                return identified(refusal, request, target);
            }
        }
        return OperationJob.run(registry, call, waitSeconds, steps -> {
            try
            {
                // Answers name a location by its Allowed root in the job's record too.
                return LocationScrubber.scrubAnswer(operate(request, target, resolved, timeoutMs, steps));
            }
            catch (RuntimeException e)
            {
                return steps.markUnproven(unexpected(applicationId, e));
            }
        });
    }

    /** Asks for consent; the refusal, or {@code null} when allowed. */
    private String consentRefusal(ConsentPreview preview, String applicationId)
    {
        ConsentDecision decision = environment.consent(new ConsentPreview(preview.getTitle(), "Application "
            + applicationId + ": " + preview.getSubtitle(), preview.getTotalCount(), preview.getTopNames()));
        return decision == ConsentDecision.ALLOW ? null : DestructiveConsentGate.consentDeniedMessage(decision, NAME);
    }

    private static String identified(ToolResult result, Request request, Target target)
    {
        return result.put(McpKeys.PROJECT_NAME, target.projectName())
            .put(McpKeys.APPLICATION_ID, target.applicationId()).put(McpKeys.ACTION, request.action()).toJson();
    }

    /** The job: the application lock, the Designer connection and the lifecycle under one {@code timeoutSeconds}. */
    private String operate(Request request, Target target, Resolved resolved, long timeoutMs,
        OperationJob.Steps steps)
    {
        String projectName = target.projectName();
        String applicationId = target.applicationId();
        // Queue time is spent timeout; the slack is the registry's own.
        long operationMs = Math.max(1L, Math.min(timeoutMs, steps.remainingMillis() - ToolWaitBudget.PHASE_SLACK_MS));
        ConsentOperationBudget budget = operationBudget(operationMs, request.confirm());
        AtomicReference<ToolResult> result = new AtomicReference<>();
        AtomicBoolean sessionsChecked = new AtomicBoolean();
        BoundedJob.Result bounded = ConsentOperationBudget.run("Infobase extensions: " + applicationId, //$NON-NLS-1$
            operationMs, budget, monitor -> {
                InfobaseAuthDialogSuppressor.markActivityStart();
                // Carried explicitly into the Designer connection's action: its thread is EDT's, not ours.
                ConsentOperationBudget operation = ConsentOperationBudget.current();
                try
                {
                    steps.reached("Waiting for the application lock."); //$NON-NLS-1$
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
                        steps.reached("Connecting to the Designer and reading the installed extensions."); //$NON-NLS-1$
                        result.set(environment.withConnection(resolved, monitor,
                            backend -> ConsentOperationBudget.call(operation,
                                () -> InfobaseExtensionLifecycle.execute(request, target, backend, inventories,
                                    () -> {
                                        DesignerExtensionBackend.checkCancelled(monitor);
                                        environment.checkWritable(resolved, applicationId,
                                            sessionsChecked.compareAndSet(false, true));
                                        String invalidFile = InfobaseExtensionLifecycle.validate(request);
                                        if (invalidFile != null)
                                        {
                                            throw new IllegalArgumentException(invalidFile);
                                        }
                                    }, () -> enterMutation(steps)))));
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
        String response = result.get() == null ? null : identified(result.get(), request, target);
        return answer(bounded, budget, operationMs, applicationId, response);
    }

    /** The point of no return: the job commits before the write is admitted, so a won cancellation writes nothing. */
    private static void enterMutation(OperationJob.Steps steps)
    {
        if (!steps.commit("The Designer write starts; it can no longer be cancelled.")) //$NON-NLS-1$
        {
            throw new OperationCanceledException("The job was cancelled before the write started."); //$NON-NLS-1$
        }
        ToolWaitBudget.beginMutation();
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

    /** The resolved application, or the refusal that replaces it. */
    record Resolved(String errorJson, IProject project, IApplication application)
    {
    }

    /** The platform and the consent gate the tool depends on; a seam for unit tests. */
    interface Environment
    {
        /** Resolves the application within the preflight bound. */
        Resolved resolve(String projectName, String applicationId);

        /** @return the consent decision for a write */
        ConsentDecision consent(ConsentPreview preview);

        /** Runs the work over a Designer connection to the application's infobase. */
        ToolResult withConnection(Resolved target, IProgressMonitor monitor, DesignerExtensionBackend.Work work)
            throws Exception; // NOSONAR platform calls throw unrelated checked exceptions

        /** Throws when the branch binding, or a session when {@code sessions}, refuses a write. */
        void checkWritable(Resolved target, String applicationId, boolean sessions) throws Exception; // NOSONAR as above

        /** The live platform. */
        Environment PRODUCTION = new Environment()
        {
            @Override
            public Resolved resolve(String projectName, String applicationId)
            {
                AtomicReference<Resolved> found = new AtomicReference<>();
                String error = ToolWaitBudget.call(NAME + " preflight", //$NON-NLS-1$
                    MetadataCascadeBudget.PREFLIGHT_TIMEOUT_MS, () -> {
                        var manager = ApplicationSupport.resolveManager(projectName);
                        if (manager.errorJson() != null) return manager.errorJson();
                        ToolWaitBudget.checkActive();
                        var read = ApplicationSupport.getApplicationBounded(manager.manager(), manager.project(),
                            applicationId, ToolWaitBudget.innerWaitMs(ApplicationSupport.LOOKUP_TIMEOUT_MS));
                        if (!read.concluded()) return ToolResult.error(read.deadlineFailure()).toJson();
                        var application = read.valueOrRethrow();
                        if (application.isEmpty()) return ToolResult.error("Application '" + applicationId //$NON-NLS-1$
                            + "' was not found in project '" + projectName //$NON-NLS-1$
                            + "'; use get_applications to select the target infobase.").toJson(); //$NON-NLS-1$
                        found.set(new Resolved(null, manager.project(), application.get()));
                        return null;
                    }, false);
                return error != null ? new Resolved(error, null, null) : found.get();
            }

            @Override
            public ConsentDecision consent(ConsentPreview preview)
            {
                return DestructiveConsentGate.getInstance().requireConsent(NAME, preview);
            }

            @Override
            public ToolResult withConnection(Resolved target, IProgressMonitor monitor,
                DesignerExtensionBackend.Work work) throws Exception
            {
                return DesignerExtensionBackend.withConnection(target.project(), target.application(), monitor, work);
            }

            @Override
            public void checkWritable(Resolved target, String applicationId, boolean sessions)
            {
                String refusal = BranchInfobaseBinding.refusalOrNull(target.project(), target.application(),
                    applicationId);
                if (refusal == null && sessions && InfobaseSessionSupport.appliesTo(target.application()))
                {
                    refusal = sessionRefusal(InfobaseSessionSupport.listSessions(target.application(),
                        ToolWaitBudget.innerWaitMs(InfobaseSessionSupport.LIST_TIMEOUT_MS)));
                }
                if (refusal != null)
                {
                    throw new IllegalStateException(refusal);
                }
            }
        };
    }
}
