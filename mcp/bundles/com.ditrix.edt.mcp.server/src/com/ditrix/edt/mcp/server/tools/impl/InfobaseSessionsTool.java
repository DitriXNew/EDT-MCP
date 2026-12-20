/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.function.UnaryOperator;

import org.eclipse.core.resources.IProject;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonNumbers;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.utils.ApplicationSupport;
import com.ditrix.edt.mcp.server.utils.ConsentPreview;
import com.ditrix.edt.mcp.server.utils.DestructiveConsentGate;
import com.ditrix.edt.mcp.server.utils.InfobaseSessionErrorProjection;
import com.ditrix.edt.mcp.server.utils.InfobaseSessionSupport;
import com.ditrix.edt.mcp.server.utils.InfobaseSessionSupport.ReadResult;
import com.ditrix.edt.mcp.server.utils.InfobaseSessionSupport.SessionInfo;
import com.ditrix.edt.mcp.server.utils.InfobaseSessionSupport.TerminationResult;
import com.ditrix.edt.mcp.server.utils.LaunchLifecycleUtils;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker;
import com.e1c.g5.dt.applications.IApplication;
import com.e1c.g5.dt.applications.IApplicationManager;
import com.google.gson.JsonNull;

/** Lists and terminates sessions of a running standalone-server infobase. */
public class InfobaseSessionsTool implements IMcpTool
{
    private static final String SESSION_ID = "sessionId"; //$NON-NLS-1$
    private static final String TERMINATED_COUNT = "terminatedCount"; //$NON-NLS-1$
    private static final String ATTEMPTED_COUNT = "attemptedCount"; //$NON-NLS-1$
    private static final String OUTSTANDING_COUNT = "outstandingCount"; //$NON-NLS-1$
    private static final String OUTSTANDING_SESSION_IDS = "outstandingSessionIds"; //$NON-NLS-1$
    private static final String APPLICATION_ID_2 = "', applicationId='"; //$NON-NLS-1$

    /** MCP tool name. */
    public static final String NAME = "infobase_sessions"; //$NON-NLS-1$

    private static final String ACTION_LIST = "list"; //$NON-NLS-1$
    private static final String ACTION_TERMINATE = "terminate"; //$NON-NLS-1$
    private static final String KEY_REACHABLE = "reachable"; //$NON-NLS-1$
    private static final String KEY_UNREACHABLE_REASON = "unreachableReason"; //$NON-NLS-1$
    private static final String KEY_SESSIONS = "sessions"; //$NON-NLS-1$
    private static final String KEY_VERIFICATION = "verification"; //$NON-NLS-1$
    private static final String KEY_VERIFICATION_REASON = "verificationReason"; //$NON-NLS-1$
    private static final String VERIFICATION_VERIFIED = "verified"; //$NON-NLS-1$
    private static final String VERIFICATION_MISMATCHED = "mismatched"; //$NON-NLS-1$
    private static final String VERIFICATION_NOT_VERIFIABLE = "not_verifiable"; //$NON-NLS-1$
    /**
     * Aggregate budget for a bulk terminate. Each command is bounded on its own, but all=true
     * lets the caller choose HOW MANY run, so without this the call lasts as long as the
     * session count demands and the per-command bound buys nothing.
     */
    private static final long BULK_TERMINATION_BUDGET_MS = 60_000L;

    /**
     * Bound on resolving the target application (#622). This tool advertises a bounded answer, so
     * its application read refuses with a named reason rather than queue behind EDT's provision
     * delegates; 15 seconds is the same order as the lock bound it already refuses on, and well
     * above a healthy read, which returns in milliseconds.
     */
    static final long APPLICATION_LOOKUP_TIMEOUT_MS = 15_000L;

    /** What every refusal before the sessions are touched says was NOT done. */
    private static final String NOTHING_DONE = "No session was listed or terminated"; //$NON-NLS-1$

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "List or terminate sessions on a running standalone-server infobase. " //$NON-NLS-1$
            + "DESTRUCTIVE for terminate: pass confirm=true; bulk termination skips Designer, " //$NON-NLS-1$
            + "while its exact full UUID can target it. Full parameters and examples: call " //$NON-NLS-1$
            + "get_tool_guide('infobase_sessions')."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .stringProperty(McpKeys.PROJECT_NAME,
                "EDT project whose standalone-server application owns the sessions (required). An " //$NON-NLS-1$
                    + "extension/external-objects project without applications of its own uses its " //$NON-NLS-1$
                    + "base project's application.", true) //$NON-NLS-1$
            .stringProperty(McpKeys.APPLICATION_ID,
                "Application ID from get_applications; defaults to the project's default application.") //$NON-NLS-1$
            .enumProperty(McpKeys.ACTION,
                "list (default) reads sessions; terminate ends the selected session(s).", //$NON-NLS-1$
                ACTION_LIST, ACTION_TERMINATE)
            .stringProperty(SESSION_ID,
                "For terminate, the full session UUID or numeric session-id returned by list; " //$NON-NLS-1$
                    + "a Designer session requires its exact full UUID.") //$NON-NLS-1$
            .booleanProperty("all", //$NON-NLS-1$
                "For terminate, true selects every non-agent session; Designer is always excluded.") //$NON-NLS-1$
            .booleanProperty("confirm", //$NON-NLS-1$
                "Required true for terminate; list never changes sessions.") //$NON-NLS-1$
            .stringProperty(McpKeys.MESSAGE,
                "Optional text shown to a terminated user through ibcmd --error-message.") //$NON-NLS-1$
            .build();
    }

    @Override
    public String getOutputSchema()
    {
        return JsonSchemaBuilder.object()
            .booleanProperty("success", "Whether the tool call succeeded.", true) //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("error", "Human-readable failure message when success=false.") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty(McpKeys.ACTION,
                "The requested action that this result refers to: list or terminate.") //$NON-NLS-1$
            .stringProperty(McpKeys.PROJECT, "Requested EDT project name.") //$NON-NLS-1$
            .stringProperty(ApplicationSupport.KEY_INHERITED_FROM_PROJECT,
                "Base project whose application was used; present only when the requested " //$NON-NLS-1$
                    + "extension/external-objects project has no applications of its own.") //$NON-NLS-1$
            .stringProperty(McpKeys.APPLICATION_ID, "Resolved standalone-server application ID.") //$NON-NLS-1$
            .booleanProperty(KEY_REACHABLE,
                "true only when ibcmd produced a real result; false never means an empty list.") //$NON-NLS-1$
            .stringProperty(KEY_UNREACHABLE_REASON,
                "Present with reachable=false and names why sessions could not be inspected.") //$NON-NLS-1$
            .objectArrayProperty(KEY_SESSIONS,
                "For list, observed sessions; for terminate, only sessions observed gone. " //$NON-NLS-1$
                    + "Successful records include applicationKindIsDesigner, which reports " //$NON-NLS-1$
                    + "whether the raw app-id is Designer without claiming EDT ownership.") //$NON-NLS-1$
            .integerProperty("count", "Number of observed sessions on a readable list.") //$NON-NLS-1$ //$NON-NLS-2$
            .integerProperty(TERMINATED_COUNT,
                "Number of sessions observed gone after the terminate command.") //$NON-NLS-1$
            .integerProperty(ATTEMPTED_COUNT,
                "Number of terminate commands accepted when the session list could not be re-read.") //$NON-NLS-1$
            .integerProperty(OUTSTANDING_COUNT,
                "Non-agent sessions the re-read still reports after a bulk terminate.") //$NON-NLS-1$
            .stringArrayProperty(OUTSTANDING_SESSION_IDS,
                "UUIDs of those sessions, so they can be terminated by id without " //$NON-NLS-1$
                    + "depending on list order.") //$NON-NLS-1$
            .enumProperty(KEY_VERIFICATION,
                "Terminate read-back: verified, mismatched, or not_verifiable.", //$NON-NLS-1$
                VERIFICATION_VERIFIED, VERIFICATION_MISMATCHED, VERIFICATION_NOT_VERIFIABLE)
            .stringProperty(KEY_VERIFICATION_REASON,
                "Why the terminate read-back mismatched or could not be performed.") //$NON-NLS-1$
            .booleanProperty("mutationCommitted", //$NON-NLS-1$
                "Present as true when read-back confirms at least one targeted session is gone.") //$NON-NLS-1$
            .booleanProperty("mutationOutcomeUnknown", //$NON-NLS-1$
                "Present as true when a failed terminate may have changed session state.") //$NON-NLS-1$
            .stringProperty(McpKeys.MESSAGE, "Human-readable status or protection note.") //$NON-NLS-1$
            .build();
    }

    @Override
    public ResponseType getResponseType()
    {
        return ResponseType.JSON;
    }

    @Override
    public boolean returnsInfobaseData()
    {
        // Successful list and verified-termination payloads carry live user and host values.
        return true;
    }

    @Override
    public String execute(Map<String, String> params)
    {
        String required = JsonUtils.requireArgument(params, McpKeys.PROJECT_NAME);
        if (required != null)
        {
            return required;
        }

        String projectName = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);
        String applicationId = JsonUtils.extractStringArgument(params, McpKeys.APPLICATION_ID);
        String action = JsonUtils.extractStringArgument(params, McpKeys.ACTION);
        action = action == null || action.isBlank() ? ACTION_LIST : action.toLowerCase(Locale.ROOT);
        String sessionId = JsonUtils.extractStringArgument(params, SESSION_ID);
        sessionId = canonicalSessionSelector(sessionId);
        boolean all = JsonUtils.extractBooleanArgument(params, "all", false); //$NON-NLS-1$
        boolean confirm = JsonUtils.extractBooleanArgument(params, "confirm", false); //$NON-NLS-1$
        String message = JsonUtils.extractStringArgument(params, McpKeys.MESSAGE);

        String validation = validate(action, sessionId, all, confirm, message);
        if (validation != null)
        {
            return ToolResult.error(validation).toJson();
        }

        String building = ProjectStateChecker.buildingErrorOrNull(projectName);
        if (building != null)
        {
            return ToolResult.error(building).toJson();
        }

        // Known once the application resolved through the base project: a later failure still names it.
        String inheritedFrom = null;
        try
        {
            ResolvedApplication resolved = resolveApplication(projectName, applicationId);
            if (resolved.errorJson != null)
            {
                return resolved.errorJson;
            }
            inheritedFrom = resolved.inheritedFromProject;
            // Bounded, and short: this tool advertises an answer in seconds, so queueing behind a
            // publish would break its own contract - it refuses with the reason instead.
            // Keyed by the project that OWNS the application, so a call through an extension
            // project and one through its base project exclude each other.
            LaunchLifecycleUtils.LaunchLock lock = lockFor(resolved);
            LaunchLifecycleUtils.Acquisition acquisition =
                lock.tryAcquire(LaunchLifecycleUtils.SESSIONS_LOCK_TIMEOUT_MS, null);
            if (!acquisition.acquired())
            {
                return ApplicationSupport.markInherited(ToolResult.error(
                    LaunchLifecycleUtils.lockNotAcquiredMessage(acquisition,
                        resolved.ownerProjectName, resolved.application.getId(),
                        LaunchLifecycleUtils.SESSIONS_LOCK_TIMEOUT_MS)
                    + " No session was listed or terminated. Wait for that operation to finish " //$NON-NLS-1$
                    + "and call infobase_sessions again.").toJson(), //$NON-NLS-1$
                    projectName, resolved.inheritedFromProject, null);
            }
            try
            {
                // The lock can wait: the one shared re-check of the routed target (owner, base, kind,
                // application, readiness) runs before anything is read, and again after the consent.
                java.util.function.Supplier<String> recheck = () -> recheckJson(projectName, resolved,
                    ProjectStateChecker::buildingErrorOrNull);
                String stale = recheck.get();
                if (stale != null)
                {
                    return stale;
                }
                return ApplicationSupport.markInherited(ACTION_LIST.equals(action)
                    ? list(projectName, resolved.application) : terminate(projectName,
                        resolved.application, sessionId, all, message, resolved.inheritedFromProject, recheck),
                    projectName, resolved.inheritedFromProject, null);
            }
            finally
            {
                lock.unlock();
            }
        }
        catch (Exception e)
        {
            return failure(projectName, e, inheritedFrom);
        }
    }

    /**
     * The refusal when the routed target of the request no longer holds after a wait - the shared
     * {@link ApplicationSupport.PinnedTarget#recheck} of {@code update_database} and {@code get_event_log}
     * too; {@code null} when the target is unchanged and ready.
     *
     * @param projectName the requested project
     * @param resolved the application resolved before the wait
     * @param state the readiness check of a project name ({@code null} = ready)
     */
    static String recheckJson(String projectName, ResolvedApplication resolved, UnaryOperator<String> state)
    {
        String stale = resolved.target == null ? "The target of '" + projectName //$NON-NLS-1$
            + "' was not routed, so it cannot be confirmed." : resolved.target.recheck(state); //$NON-NLS-1$
        return stale == null ? null : ApplicationSupport.markInherited(ToolResult.error(stale + " " //$NON-NLS-1$
            + NOTHING_DONE + ".").toJson(), projectName, resolved.inheritedFromProject, null); //$NON-NLS-1$
    }

    /** The error result of an unexpected failure; it names the base project when the call was redirected to it. */
    static String failure(String projectName, Exception e, String inheritedFromProject)
    {
        Log.error("Infobase sessions failed for project " + projectName, e); //$NON-NLS-1$
        return ApplicationSupport.markInherited(ToolResult.error("Infobase sessions failed: " //$NON-NLS-1$
            + PlatformFailures.describe(e)).toJson(), projectName, inheritedFromProject, null);
    }

    /** Normalizes a numeric selector before both validation and session matching. */
    static String canonicalSessionSelector(String sessionId)
    {
        return sessionId == null ? null : JsonNumbers.canonicalIntegerText(sessionId.trim());
    }

    /** Validates action-specific safety and selector rules before platform access. */
    static String validate(String action, String sessionId, boolean all, boolean confirm,
        String message)
    {
        if (!ACTION_LIST.equals(action) && !ACTION_TERMINATE.equals(action))
        {
            return "Invalid action: '" + action + "'. Allowed values: list, terminate."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (ACTION_LIST.equals(action))
        {
            if ((sessionId != null && !sessionId.isBlank()) || all || confirm)
            {
                return "sessionId, all, and confirm apply only to action='terminate'."; //$NON-NLS-1$
            }
            return null;
        }
        return validateTermination(sessionId, all, confirm, message);
    }

    private static String validateTermination(String sessionId, boolean all,
        boolean confirm, String message)
    {
        if (!confirm)
        {
            return "action='terminate' requires confirm=true."; //$NON-NLS-1$
        }
        boolean hasSession = sessionId != null && !sessionId.isBlank();
        if (hasSession == all)
        {
            return "For action='terminate', specify exactly one of sessionId or all=true."; //$NON-NLS-1$
        }
        if (hasSession && !InfobaseSessionErrorProjection.isSessionSelector(sessionId))
        {
            return "sessionId must be a full UUID or the numeric session-id returned by list."; //$NON-NLS-1$
        }
        // ProcessBuilder.start() refuses a NUL-bearing argument BEFORE it creates anything, so a
        // message carrying one could only ever fail - and would do it late, as an unknown
        // mutation outcome. Refusing it here keeps the answer definitive and actionable.
        if (message != null && message.stripLeading().startsWith("-")) //$NON-NLS-1$
        {
            return "Remove the leading dash from message before terminating sessions."; //$NON-NLS-1$
        }
        if (message != null && message.indexOf(0) >= 0)
        {
            return "message must not contain a NUL character (U+0000): the platform refuses " //$NON-NLS-1$
                + "such an argument, so nothing would be terminated. Remove it and retry."; //$NON-NLS-1$
        }
        return null;
    }

    /** Resolves the explicit application or the project's default application. */
    private static ResolvedApplication resolveApplication(String projectName, String applicationId)
    {
        ApplicationSupport.ManagerResult managerResult = ApplicationSupport.resolveManager(projectName);
        if (!managerResult.ok())
        {
            return ResolvedApplication.error(managerResult.errorJson());
        }
        return resolveApplication(managerResult.manager(), managerResult.project(), projectName,
            applicationId, APPLICATION_LOOKUP_TIMEOUT_MS, ApplicationSupport.EDT_DEPENDENT_PROJECTS,
            name -> ProjectStateChecker.buildingErrorOrNull(name));
    }

    /** The per-infobase lock of a resolved application, keyed by the project that OWNS it. */
    static LaunchLifecycleUtils.LaunchLock lockFor(ResolvedApplication resolved)
    {
        return LaunchLifecycleUtils.lockFor(resolved.ownerProjectName, resolved.application.getId());
    }

    /**
     * Resolution through the project that OWNS the applications: an extension or external-objects
     * project that has none of its own addresses its base project's application, exactly as
     * {@code get_applications} lists it. A refusal for such a project says which base project the
     * lookup went to.
     *
     * @param manager the resolved application manager
     * @param project the requested open project
     * @param projectName the requested project name
     * @param applicationId the explicit application id, or {@code null}/blank for the default
     * @param timeoutMs the caller-side deadline of each application read
     * @param dependents how dependent projects and their base are found
     * @param state the readiness check of a project name ({@code null} = ready); the requested project and its
     *     base are checked before any application of either is read
     * @return the resolved application with its owning project, or the error JSON
     */
    static ResolvedApplication resolveApplication(IApplicationManager manager, IProject project,
        String projectName, String applicationId, long timeoutMs,
        ApplicationSupport.DependentProjects dependents, UnaryOperator<String> state)
    {
        // Pinned before the owner is read: every later wait is followed by the re-check against it.
        ApplicationSupport.PinnedTarget target = ApplicationSupport.PinnedTarget.capture(projectName, project,
            dependents, false);
        // A base that is building is not listed: the owner read below lists its applications.
        String notReady = ApplicationSupport.notReadyRefusal(projectName, target.routedBase(), state);
        if (notReady != null)
        {
            return ResolvedApplication.error(ToolResult.error(notReady + " " + NOTHING_DONE + ".").toJson()); //$NON-NLS-1$ //$NON-NLS-2$
        }
        ApplicationSupport.ApplicationOwner owner = ApplicationSupport.resolveApplicationOwner(manager,
            project, timeoutMs, NOTHING_DONE, dependents);
        if (!owner.ok())
        {
            return ResolvedApplication.error(owner.errorJson());
        }
        String inheritedFrom = owner.inheritedFromProject();
        target.owner(owner, () -> ApplicationSupport.resolveApplicationOwner(manager, project, timeoutMs,
            NOTHING_DONE, dependents));
        if (target.dependent())
        {
            // The owner read is a wait: the base, the kind and the readiness pinned before it are confirmed
            // against what it listed before the application is resolved through that owner.
            String moved = target.recheckWithoutRead(state);
            if (moved != null)
            {
                return ResolvedApplication.error(ApplicationSupport.markInherited(ToolResult.error(moved + " " //$NON-NLS-1$
                    + NOTHING_DONE + ".").toJson(), projectName, inheritedFrom, null)); //$NON-NLS-1$
            }
        }
        String ownerName = inheritedFrom == null ? projectName : owner.project().getName();
        ResolvedApplication resolved;
        try
        {
            resolved = resolveApplication(manager, owner.project(), ownerName, applicationId, timeoutMs);
        }
        catch (Exception e)
        {
            // The base is already known here: the failure must name it, like any later one.
            return ResolvedApplication.error(failure(projectName, e, inheritedFrom));
        }
        if (resolved.errorJson != null)
        {
            return ResolvedApplication.error(
                ApplicationSupport.markInherited(resolved.errorJson, projectName, inheritedFrom, null));
        }
        // An omitted applicationId selects the owner's default application: that rule is run again after
        // every wait, so a default that moved to another application meanwhile is refused, not acted on.
        boolean byDefault = applicationId == null || applicationId.isBlank();
        IProject ownerProject = owner.project();
        target.application(resolved.application.getId(), byDefault
            ? () -> ApplicationSupport.defaultApplicationIdOrNull(manager, ownerProject, timeoutMs) : null);
        return ResolvedApplication.of(resolved.application, ownerName, target);
    }

    /**
     * The manager-dependent half of the resolution, with the deadline explicit.
     *
     * @param manager the resolved application manager
     * @param project the resolved open project
     * @param projectName the project name echoed into the messages
     * @param applicationId the explicit application id, or {@code null}/blank for the default
     * @param timeoutMs the caller-side deadline for the one bounded application read
     * @return the resolved application, or the error JSON to return verbatim
     */
    static ResolvedApplication resolveApplication(IApplicationManager manager, IProject project,
        String projectName, String applicationId, long timeoutMs)
    {
        ApplicationSupport.ApplicationResolution resolution = ApplicationSupport.resolveApplication(
            manager, project, projectName, applicationId, timeoutMs,
            NOTHING_DONE);
        return resolution.errorJson() != null ? ResolvedApplication.error(resolution.errorJson())
            : ResolvedApplication.of(resolution.application());
    }

    /** Renders a readable list or an explicit unreachable observation. */
    private static String list(String projectName, IApplication application)
    {
        ReadResult result = InfobaseSessionSupport.listSessions(application);
        ToolResult response = baseResult(ACTION_LIST, projectName, application);
        if (!result.isReadable())
        {
            return response.put(KEY_REACHABLE, false)
                .put(KEY_UNREACHABLE_REASON, result.unreachableReason())
                .put(McpKeys.MESSAGE, "Sessions could not be inspected; this is not proof that " //$NON-NLS-1$
                    + "the infobase has no sessions.").toJson(); //$NON-NLS-1$
        }
        List<Map<String, Object>> sessions = sessionMaps(result.sessions());
        return response.put(KEY_REACHABLE, true)
            .put(KEY_SESSIONS, sessions)
            .put("count", sessions.size()) //$NON-NLS-1$
            .put(McpKeys.MESSAGE, sessions.isEmpty()
                ? "The readable session list is empty." //$NON-NLS-1$
                : "Read " + sessions.size() + " infobase session(s).").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** Lists first, applies Designer selection rules, obtains consent, and terminates the selection. */
    private static String terminate(String projectName, IApplication application,
        String requestedSessionId, boolean all, String message, String inheritedFromProject,
        java.util.function.Supplier<String> recheck)
    {
        ReadResult current = InfobaseSessionSupport.listSessions(application);
        if (!current.isReadable())
        {
            return baseError("Sessions could not be inspected, so none were terminated.", //$NON-NLS-1$
                projectName, application).put(KEY_REACHABLE, false)
                    .put(KEY_UNREACHABLE_REASON, current.unreachableReason()).toJson();
        }

        Selection selection = selectSessions(current.sessions(), requestedSessionId, all);
        if (selection.error != null)
        {
            return baseError(selection.error, projectName, application)
                .put(KEY_REACHABLE, true).toJson();
        }
        if (selection.sessions.isEmpty())
        {
            return baseResult(ACTION_TERMINATE, projectName, application)
                .put(KEY_REACHABLE, true)
                .put(KEY_SESSIONS, List.of())
                .put(TERMINATED_COUNT, 0)
                .put(McpKeys.MESSAGE, emptySelectionMessage(current.sessions())).toJson();
        }

        ConsentPreview preview = terminatePreview(selection.sessions, application, inheritedFromProject,
            projectName);
        DestructiveConsentGate.ConsentDecision decision =
            DestructiveConsentGate.getInstance().requireConsent(NAME, preview);
        if (decision != DestructiveConsentGate.ConsentDecision.ALLOW)
        {
            return baseError(DestructiveConsentGate.consentDeniedMessage(decision, NAME),
                projectName, application).put(KEY_REACHABLE, true).toJson();
        }

        // The consent prompt can stay open for long: the owner may have changed meanwhile.
        String stale = recheck.get();
        if (stale != null)
        {
            return stale;
        }

        // Not re-checked between the terminations: the consent named this application and these exact
        // sessions, every command targets them by id, and no further prompt or lock wait follows; stopping
        // half-way on an owner change would leave a partial termination that nobody consented to either.
        List<SessionInfo> attempted = new ArrayList<>();
        List<SessionInfo> notAttempted = List.of();
        long startedAt = System.nanoTime();
        for (SessionInfo session : selection.sessions)
        {
            if (!bulkBudgetAllowsAnotherAttempt(attempted.size(), System.nanoTime() - startedAt))
            {
                // Hand the rest back by id: re-running all=true re-selects survivors first.
                notAttempted = List.copyOf(
                    selection.sessions.subList(attempted.size(), selection.sessions.size()));
                break;
            }
            TerminationResult result = InfobaseSessionSupport.terminateSession(application,
                session.sessionId(), message);
            if (!result.terminated())
            {
                if (attempted.isEmpty())
                {
                    return firstTerminationFailureResult(projectName, application.getId(), result);
                }
                return terminationSequenceStoppedResult(projectName, application.getId(),
                    attempted.size(), result.unreachableReason());
            }
            attempted.add(session);
        }

        // ibcmd exits 0 for a session UUID that no longer exists, so its exit code cannot say a
        // session was terminated. A terminate completes before ibcmd returns, so re-reading the
        // list once reports what is actually gone.
        ReadResult after = InfobaseSessionSupport.listSessions(application);
        return terminationReadBackResult(projectName, application.getId(), attempted, after,
            notAttempted, all);
    }

    /** Builds the consent preview naming the selected sessions and the application they run on. */
    private static ConsentPreview terminatePreview(List<SessionInfo> sessions, IApplication application,
        String inheritedFromProject, String projectName)
    {
        List<String> targets = new ArrayList<>();
        for (SessionInfo session : sessions)
        {
            targets.add(displayId(session));
        }
        boolean designerSelected = sessions.stream()
            .anyMatch(InfobaseSessionSupport::isDesignerSession);
        return new ConsentPreview("Terminate infobase sessions", //$NON-NLS-1$
            "This terminates " + (designerSelected
                ? "the exact Designer/configurator session" //$NON-NLS-1$
                : sessions.size() + " live non-agent session(s)") + " on " //$NON-NLS-1$ //$NON-NLS-2$
                + "application '" + application.getName() + "'" //$NON-NLS-1$ //$NON-NLS-2$
                + (inheritedFromProject == null ? "" //$NON-NLS-1$
                    : " of base project '" + inheritedFromProject + "' (project '" + projectName //$NON-NLS-1$ //$NON-NLS-2$
                        + "' has no applications of its own, so this is the base infobase's session list)") //$NON-NLS-1$
                + ".", //$NON-NLS-1$
            sessions.size(), targets);
    }

    /**
     * Whether the bulk loop may start another terminate command.
     *
     * <p>The first attempt always runs. A budget that could refuse before anything was tried
     * would turn a legitimate request into a silent no-op, and the per-command bound already
     * caps how long that one attempt can take.
     *
     * @param attemptedCount commands already accepted in this call
     * @param elapsedNanos time spent in the loop so far
     * @return true while another command may start
     */
    static boolean bulkBudgetAllowsAnotherAttempt(int attemptedCount, long elapsedNanos)
    {
        return attemptedCount == 0
            || elapsedNanos < TimeUnit.MILLISECONDS.toNanos(BULK_TERMINATION_BUDGET_MS);
    }

    /** Selects the honest first-attempt error from whether a command may have started. */
    static String firstTerminationFailureResult(String projectName, String applicationId,
        TerminationResult result)
    {
        return result.mutationOutcomeUnknown()
            ? firstTerminationAttemptFailedResult(projectName, applicationId,
                result.unreachableReason())
            : firstTerminationAttemptNotStartedResult(projectName, applicationId,
                result.unreachableReason());
    }

    /** Builds an ordinary error when the first terminate command never reached launch. */
    static String firstTerminationAttemptNotStartedResult(String projectName, String applicationId,
        String reason)
    {
        return ToolResult.error("Session termination did not start: " + reason //$NON-NLS-1$
            + " No terminate command was launched, so this call did not remove a session.") //$NON-NLS-1$
                .put(McpKeys.ACTION, ACTION_TERMINATE)
                .put(McpKeys.PROJECT, projectName)
                .put(McpKeys.APPLICATION_ID, applicationId)
                .put(KEY_REACHABLE, false)
                .put(KEY_UNREACHABLE_REASON, reason)
                .toJson();
    }

    /** Builds an unverified error after the first terminate command fails. */
    static String firstTerminationAttemptFailedResult(String projectName, String applicationId,
        String reason)
    {
        return ToolResult.errorWithUnknownMutationOutcome(
            "Session termination command failed: " + reason //$NON-NLS-1$
            + " The session list was not re-read, so it is unknown whether the targeted session " //$NON-NLS-1$
            + "was removed. Run infobase_sessions(action='list', projectName='" + projectName //$NON-NLS-1$
            + APPLICATION_ID_2 + applicationId + "') to see who still holds sessions.") //$NON-NLS-1$
                .put(McpKeys.ACTION, ACTION_TERMINATE)
                .put(McpKeys.PROJECT, projectName)
                .put(McpKeys.APPLICATION_ID, applicationId)
                .put(KEY_REACHABLE, false)
                .put(KEY_UNREACHABLE_REASON, reason)
                .put(KEY_VERIFICATION, VERIFICATION_NOT_VERIFIABLE)
                .put(KEY_VERIFICATION_REASON, "The session list was not re-read after the " //$NON-NLS-1$
                    + "terminate command failed, so it is unknown whether the targeted session " //$NON-NLS-1$
                    + "was removed.") //$NON-NLS-1$
                .toJson();
    }

    /** Builds an unverified error after a later terminate command stops the sequence. */
    static String terminationSequenceStoppedResult(String projectName, String applicationId,
        int attemptedCount, String reason)
    {
        return ToolResult.errorWithUnknownMutationOutcome("Session termination stopped after " //$NON-NLS-1$
            + attemptedCount + " accepted attempt(s): " + reason //$NON-NLS-1$
            + " The session list was not re-read, so no attempted termination is reported as " //$NON-NLS-1$
            + "completed. Run infobase_sessions(action='list', projectName='" + projectName //$NON-NLS-1$
            + APPLICATION_ID_2 + applicationId + "') to see who still holds sessions.") //$NON-NLS-1$
                .put(McpKeys.ACTION, ACTION_TERMINATE)
                .put(McpKeys.PROJECT, projectName)
                .put(McpKeys.APPLICATION_ID, applicationId)
                .put(KEY_REACHABLE, false)
                .put(KEY_UNREACHABLE_REASON, reason)
                .put(ATTEMPTED_COUNT, attemptedCount)
                .put(KEY_VERIFICATION, VERIFICATION_NOT_VERIFIABLE)
                .put(KEY_VERIFICATION_REASON, "The session list was not re-read because the " //$NON-NLS-1$
                    + "termination sequence stopped after a later command failed.") //$NON-NLS-1$
                .toJson();
    }

    /** Builds the terminate result from the accepted targets and the authoritative re-read. */
    static String terminationReadBackResult(String projectName, String applicationId,
        List<SessionInfo> attempted, ReadResult after)
    {
        return terminationReadBackResult(projectName, applicationId, attempted, after,
            List.of(), false);
    }

    /**
     * Reports a bulk terminate, including one stopped by its aggregate budget.
     *
     * <p>For {@code all=true} the verdict comes from the re-read itself, not from arithmetic
     * against the selection taken before the loop. That request asks for a clear infobase, and
     * the only thing the tool can establish about it is what the authoritative list showed: a
     * session that joined while the loop ran blocks an update exactly like one the budget never
     * reached, and a session in the unreached tail that left on its own blocks nothing. An
     * unreadable list settles neither, so it falls back to what the loop knows it skipped.
     *
     * @param projectName target EDT project
     * @param applicationId resolved standalone-server application
     * @param attempted sessions whose terminate command was accepted
     * @param after the list re-read after the loop
     * @param notAttempted selected sessions the loop never reached
     * @param bulk whether the caller asked to clear every non-agent session
     * @return the serialized tool result
     */
    static String terminationReadBackResult(String projectName, String applicationId,
        List<SessionInfo> attempted, ReadResult after, List<SessionInfo> notAttempted,
        boolean bulk)
    {
        List<SessionInfo> outstanding = List.of();
        if (bulk)
        {
            outstanding = after.isReadable() ? nonAgentSessions(after.sessions()) : notAttempted;
        }
        if (!outstanding.isEmpty())
        {
            return bulkTerminationIncompleteResult(projectName, applicationId, attempted, after,
                outstanding, notAttempted.size());
        }
        if (!after.isReadable())
        {
            return ToolResult.success().put(McpKeys.ACTION, ACTION_TERMINATE)
                .put(McpKeys.PROJECT, projectName)
                .put(McpKeys.APPLICATION_ID, applicationId)
                .put(KEY_REACHABLE, true)
                .put(ATTEMPTED_COUNT, attempted.size())
                .put(KEY_VERIFICATION, VERIFICATION_NOT_VERIFIABLE)
                .put(KEY_VERIFICATION_REASON, after.unreachableReason())
                .put(McpKeys.MESSAGE, "ibcmd accepted " + attempted.size() //$NON-NLS-1$
                    + " termination attempt(s), but the list could not be re-read to confirm they " //$NON-NLS-1$
                    + "are gone. List again before treating the infobase as clear.") //$NON-NLS-1$
                .toJson();
        }

        return describeTerminatedSessions(projectName, applicationId, attempted, after);
    }

    private static String describeTerminatedSessions(String projectName, String applicationId,
        List<SessionInfo> attempted, ReadResult after)
    {
        List<SessionInfo> gone = goneAmong(attempted, after);
        List<SessionInfo> stillPresent = stillPresentAmong(attempted, after);
        if (!stillPresent.isEmpty())
        {
            List<String> stillPresentIds = stillPresent.stream()
                .map(InfobaseSessionErrorProjection::identifier)
                .flatMap(Optional::stream)
                .toList();
            boolean onlyDesignerSessions = stillPresent.stream()
                .allMatch(InfobaseSessionSupport::isDesignerSession);
            String message = "ibcmd accepted every termination, but " + stillPresent.size() //$NON-NLS-1$
                + " of " + attempted.size() //$NON-NLS-1$
                + (onlyDesignerSessions ? " Designer session(s)" : " session(s)") //$NON-NLS-1$ //$NON-NLS-2$
                + " are still present after a terminate command that reported success" //$NON-NLS-1$
                + (stillPresentIds.isEmpty() ? "" : ": " + String.join(", ", stillPresentIds)) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + ". " //$NON-NLS-1$
                + (onlyDesignerSessions
                    ? "Designer sessions are not treated as blockers by update_database. " //$NON-NLS-1$
                    : "Non-Designer sessions in that list still block a database update. ") //$NON-NLS-1$
                + "Run infobase_sessions(action='list', projectName='" + projectName //$NON-NLS-1$
                + APPLICATION_ID_2 + applicationId + "') to see who holds them."; //$NON-NLS-1$
            // Unlike an unread sequence stop, this re-read is evidence that nothing changed.
            ToolResult result = gone.isEmpty() ? ToolResult.error(message)
                : ToolResult.errorAfterMutation(message);
            return result.put(McpKeys.ACTION, ACTION_TERMINATE)
                .put(McpKeys.PROJECT, projectName)
                .put(McpKeys.APPLICATION_ID, applicationId)
                .put(KEY_REACHABLE, true)
                .put(KEY_SESSIONS, InfobaseSessionErrorProjection.fields(gone))
                .put(TERMINATED_COUNT, gone.size())
                .put(KEY_VERIFICATION, VERIFICATION_MISMATCHED)
                .put(KEY_VERIFICATION_REASON, "The session list still reports them after a " //$NON-NLS-1$
                    + "terminate command that reported success.") //$NON-NLS-1$
                .toJson();
        }

        ToolResult result = ToolResult.success().put(McpKeys.ACTION, ACTION_TERMINATE)
            .put(McpKeys.PROJECT, projectName)
            .put(McpKeys.APPLICATION_ID, applicationId)
            .put(KEY_REACHABLE, true)
            .put(KEY_SESSIONS, sessionMaps(gone))
            .put(TERMINATED_COUNT, gone.size())
            .put(KEY_VERIFICATION, VERIFICATION_VERIFIED);
        if (gone.stream().anyMatch(InfobaseSessionSupport::isDesignerSession))
        {
            return result.put(McpKeys.MESSAGE, "A session that reported app-id: " //$NON-NLS-1$
                + "Designer is gone after the terminate command. It may have been " //$NON-NLS-1$
                + "EDT's own update agent or a human Configurator. If it was EDT's, EDT re-creates " //$NON-NLS-1$
                + "its agent on its next connect and an update running at the moment of " //$NON-NLS-1$
                + "termination can fail; a person's Configurator session will simply have been " //$NON-NLS-1$
                + "closed.") //$NON-NLS-1$
                .toJson();
        }
        // ibcmd reports success for a session that had already gone, so a re-read establishes
        // the state but never who ended it. The wording claims the state only.
        return result.put(McpKeys.MESSAGE, gone.size() //$NON-NLS-1$
            + " targeted non-agent infobase session(s) are gone, confirmed by re-reading the " //$NON-NLS-1$
            + "session list; the EDT Designer agent was not targeted.") //$NON-NLS-1$
            .toJson();
    }

    /**
     * Builds the result for a bulk terminate that did not leave the infobase clear.
     *
     * <p>Re-running all=true is NOT a continuation: a session that survives a terminate keeps
     * its place in the list and would spend the next budget too, so the tail is never reached.
     * The ids are the only order-independent way back in.
     *
     * @param projectName target EDT project
     * @param applicationId resolved standalone-server application
     * @param attempted sessions whose terminate command was accepted
     * @param after the list re-read after the loop
     * @param outstanding non-agent sessions that list still reports
     * @param skippedCount how many of the selection the budget did not reach
     * @return the serialized tool result
     */
    static String bulkTerminationIncompleteResult(String projectName, String applicationId,
        List<SessionInfo> attempted, ReadResult after, List<SessionInfo> outstanding,
        int skippedCount)
    {
        String message = "Bulk termination did not leave the infobase clear: " //$NON-NLS-1$
            + outstanding.size() + " non-agent session(s) are still reported after " //$NON-NLS-1$
            + attempted.size() + " accepted attempt(s)" //$NON-NLS-1$
            + (skippedCount == 0 ? "" //$NON-NLS-1$
                : ", and this call stopped " + skippedCount + " selection(s) short to stay " //$NON-NLS-1$ //$NON-NLS-2$
                    + "bounded") //$NON-NLS-1$
            + ". Terminate them by id from outstandingSessionIds - re-running all=true would " //$NON-NLS-1$
            + "re-select any session that survived a terminate and could spend the budget on " //$NON-NLS-1$
            + "it again, never reaching the rest."; //$NON-NLS-1$
        if (!after.isReadable())
        {
            // The commands were accepted but nothing re-read them, so no count is evidence.
            return ToolResult.errorWithUnknownMutationOutcome(message)
                .put(McpKeys.ACTION, ACTION_TERMINATE)
                .put(McpKeys.PROJECT, projectName)
                .put(McpKeys.APPLICATION_ID, applicationId)
                .put(KEY_REACHABLE, true)
                .put(ATTEMPTED_COUNT, attempted.size())
                .put(OUTSTANDING_COUNT, outstanding.size())
                .put(OUTSTANDING_SESSION_IDS, sessionIds(outstanding))
                .put(KEY_VERIFICATION, VERIFICATION_NOT_VERIFIABLE)
                .put(KEY_VERIFICATION_REASON, after.unreachableReason()).toJson();
        }
        List<SessionInfo> gone = goneAmong(attempted, after);
        // Same rule as an ordinary read-back: only an observed absence claims a mutation.
        ToolResult result = gone.isEmpty() ? ToolResult.error(message)
            : ToolResult.errorAfterMutation(message);
        result = result.put(McpKeys.ACTION, ACTION_TERMINATE)
            .put(McpKeys.PROJECT, projectName)
            .put(McpKeys.APPLICATION_ID, applicationId)
            .put(KEY_REACHABLE, true)
            .put(KEY_SESSIONS, InfobaseSessionErrorProjection.fields(gone))
            .put(ATTEMPTED_COUNT, attempted.size())
            .put(OUTSTANDING_COUNT, outstanding.size())
            .put(OUTSTANDING_SESSION_IDS, sessionIds(outstanding))
            .put(TERMINATED_COUNT, gone.size());
        if (gone.size() < attempted.size())
        {
            return result.put(KEY_VERIFICATION, VERIFICATION_MISMATCHED)
                .put(KEY_VERIFICATION_REASON, "The session list still reports " //$NON-NLS-1$
                    + (attempted.size() - gone.size())
                    + " of them after a terminate command that reported success.") //$NON-NLS-1$
                .toJson();
        }
        return result.put(KEY_VERIFICATION, VERIFICATION_VERIFIED).toJson();
    }

    /**
     * The raw UUIDs of the given sessions, for a continuation that ignores list order.
     *
     * <p>Every id is emitted. The parser never builds a session without one - a record whose
     * id is missing or blank is dropped before a {@code SessionInfo} exists - so filtering here
     * would protect against nothing while letting the returned ids silently disagree with
     * {@code outstandingCount}, which is exactly the set the caller needs to be complete.
     *
     * @param sessions the sessions to name
     * @return one id per session, in selection order
     */
    static List<String> sessionIds(List<SessionInfo> sessions)
    {
        List<String> ids = new ArrayList<>();
        for (SessionInfo session : sessions)
        {
            ids.add(session.sessionId());
        }
        return ids;
    }

    /**
     * The sessions a bulk terminate targets, out of any list the tool holds.
     *
     * <p>The single definition of that rule: {@link #selectSessions} picks its targets with it
     * and the read-back decides what is still outstanding with it, so the two cannot drift into
     * disagreeing about whether a surviving agent session is unfinished work.
     *
     * @param sessions the sessions the re-read reported
     * @return those a bulk terminate would target
     */
    static List<SessionInfo> nonAgentSessions(List<SessionInfo> sessions)
    {
        List<SessionInfo> selectable = new ArrayList<>();
        for (SessionInfo session : sessions)
        {
            if (!InfobaseSessionSupport.isDesignerSession(session))
            {
                selectable.add(session);
            }
        }
        return selectable;
    }

    /** The attempted sessions the re-read list no longer reports. */
    static List<SessionInfo> goneAmong(List<SessionInfo> attempted, ReadResult after)
    {
        List<SessionInfo> gone = new ArrayList<>();
        for (SessionInfo session : attempted)
        {
            if (!containsSessionId(after.sessions(), session.sessionId()))
            {
                gone.add(session);
            }
        }
        return gone;
    }

    /** The attempted sessions the re-read list still reports. */
    static List<SessionInfo> stillPresentAmong(List<SessionInfo> attempted, ReadResult after)
    {
        List<SessionInfo> stillPresent = new ArrayList<>();
        for (SessionInfo session : attempted)
        {
            if (containsSessionId(after.sessions(), session.sessionId()))
            {
                stillPresent.add(session);
            }
        }
        return stillPresent;
    }

    /** Whether a re-read list still reports the given session UUID. */
    static boolean containsSessionId(List<SessionInfo> sessions, String sessionId)
    {
        for (SessionInfo session : sessions)
        {
            if (session.sessionId() != null && session.sessionId().equalsIgnoreCase(sessionId))
            {
                return true;
            }
        }
        return false;
    }

    /** Resolves a UUID/numeric selector or filters all non-agent sessions. */
    static Selection selectSessions(List<SessionInfo> sessions, String requestedSessionId,
        boolean all)
    {
        if (all)
        {
            return Selection.of(nonAgentSessions(sessions));
        }
        for (SessionInfo session : sessions)
        {
            if (requestedSessionId.equalsIgnoreCase(session.sessionId()))
            {
                return Selection.of(List.of(session));
            }
            if (session.sessionNumber() != null
                && requestedSessionId.equals(session.sessionNumber().toString()))
            {
                if (InfobaseSessionSupport.isDesignerSession(session))
                {
                    return Selection.failed("A Designer/configurator session may be terminated only " //$NON-NLS-1$
                        + "by its exact full UUID, not its numeric session-id."); //$NON-NLS-1$
                }
                return Selection.of(List.of(session));
            }
        }
        List<String> available = new ArrayList<>();
        for (SessionInfo session : sessions)
        {
            InfobaseSessionErrorProjection.identifier(session).ifPresent(available::add);
        }
        return Selection.failed("Session '" + requestedSessionId //$NON-NLS-1$
            + "' was not found in the readable session list. Available session identifiers: " //$NON-NLS-1$
            + (available.isEmpty() ? "none" : String.join(", ", available)) + "."); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /** Describes an empty bulk selection from what the readable list actually contained. */
    static String emptySelectionMessage(List<SessionInfo> sessions)
    {
        if (sessions.stream().anyMatch(InfobaseSessionSupport::isDesignerSession))
        {
            return "A session reporting app-id: Designer was skipped because bulk termination " //$NON-NLS-1$
                + "never selects that kind."; //$NON-NLS-1$
        }
        return "There were no sessions to terminate."; //$NON-NLS-1$
    }

    /** Converts records to the stable JSON field names exposed by the tool. */
    static List<Map<String, Object>> sessionMaps(List<SessionInfo> sessions)
    {
        List<Map<String, Object>> result = new ArrayList<>();
        for (SessionInfo session : sessions)
        {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put(SESSION_ID, session.sessionId());
            item.put("sessionNumber", session.sessionNumber() == null //$NON-NLS-1$
                ? JsonNull.INSTANCE : session.sessionNumber());
            item.put("applicationKind", session.applicationKind()); //$NON-NLS-1$
            item.put("userName", session.userName()); //$NON-NLS-1$
            item.put("host", session.host()); //$NON-NLS-1$
            item.put("startedAt", session.startedAt()); //$NON-NLS-1$
            item.put("lastActiveAt", session.lastActiveAt()); //$NON-NLS-1$
            item.put("applicationKindIsDesigner", InfobaseSessionSupport.isDesignerSession(session)); //$NON-NLS-1$
            result.add(item);
        }
        return result;
    }

    private static String displayId(SessionInfo session)
    {
        return session.sessionNumber() == null ? session.sessionId()
            : session.sessionId() + " (session-id " + session.sessionNumber() + ")"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static ToolResult baseResult(String action, String projectName, IApplication application)
    {
        return ToolResult.success().put(McpKeys.ACTION, action)
            .put(McpKeys.PROJECT, projectName)
            .put(McpKeys.APPLICATION_ID, application.getId());
    }

    private static ToolResult baseError(String message, String projectName, IApplication application)
    {
        return ToolResult.error(message).put(McpKeys.ACTION, ACTION_TERMINATE)
            .put(McpKeys.PROJECT, projectName)
            .put(McpKeys.APPLICATION_ID, application.getId());
    }

    /** Project/application resolution outcome. */
    static final class ResolvedApplication
    {
        final IApplication application;
        final String errorJson;
        /** The project that owns the application: the requested one, or its base project. */
        final String ownerProjectName;
        /** The base project name when the request was redirected to it, otherwise {@code null}. */
        final String inheritedFromProject;
        /** What the routing saw, confirmed again after every wait; {@code null} until routed. */
        final ApplicationSupport.PinnedTarget target;

        private ResolvedApplication(IApplication application, String errorJson, String ownerProjectName,
            ApplicationSupport.PinnedTarget target)
        {
            this.application = application;
            this.errorJson = errorJson;
            this.ownerProjectName = ownerProjectName;
            this.inheritedFromProject = target == null ? null : target.inheritedFromProject();
            this.target = target;
        }

        static ResolvedApplication of(IApplication application)
        {
            return new ResolvedApplication(application, null, null, null);
        }

        static ResolvedApplication of(IApplication application, String ownerProjectName,
            ApplicationSupport.PinnedTarget target)
        {
            return new ResolvedApplication(application, null, ownerProjectName, target);
        }

        static ResolvedApplication error(String errorJson)
        {
            return new ResolvedApplication(null, errorJson, null, null);
        }
    }

    /** Pure session-selection outcome used by validation tests and the live termination path. */
    static final class Selection
    {
        final List<SessionInfo> sessions;
        final String error;

        private Selection(List<SessionInfo> sessions, String error)
        {
            this.sessions = List.copyOf(sessions);
            this.error = error;
        }

        static Selection of(List<SessionInfo> sessions)
        {
            return new Selection(sessions, null);
        }

        static Selection failed(String error)
        {
            return new Selection(List.of(), error);
        }
    }
}
