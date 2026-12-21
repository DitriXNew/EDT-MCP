/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.debug.core.DebugPlugin;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.ILaunchManager;
import org.eclipse.debug.core.model.IDebugTarget;
import org.eclipse.debug.core.model.IStackFrame;
import org.eclipse.debug.core.model.IThread;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.utils.AsyncLaunchOutcomes;
import com.ditrix.edt.mcp.server.utils.DebugServerTargetSupport;
import com.ditrix.edt.mcp.server.utils.DebugSessionRegistry;
import com.ditrix.edt.mcp.server.utils.LaunchConfigUtils;
import com.ditrix.edt.mcp.server.utils.StartingLaunches;
import com.ditrix.edt.mcp.server.utils.clientwindow.ClientWindowRegistry;

/**
 * Reports active debug launches and their suspend state. If {@code applicationId}
 * is given the response is filtered to that one launch; otherwise all currently
 * tracked launches are returned. Covers both runtime-client and Attach debug
 * configurations (synthetic {@code attach:<configName>} ids are reported for
 * attach launches that don't carry {@code ATTR_APPLICATION_ID}).
 */
public class DebugStatusTool implements IMcpTool
{
    private static final String WINDOW_DIAGNOSTICS = "windowDiagnostics"; //$NON-NLS-1$

    public static final String NAME = "debug_status"; //$NON-NLS-1$

    private static final String APPLICATION_ID = "applicationId"; //$NON-NLS-1$

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Check which EDT debug sessions are running or paused. Parameters and examples: " //$NON-NLS-1$
            + "get_tool_guide('debug_status')."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .stringProperty(APPLICATION_ID, "Optional application id filter") //$NON-NLS-1$
            .stringProperty(WINDOW_DIAGNOSTICS, "Windows isolated launch only. Use text or screenshot with applicationId.")
            .stringProperty("windowId", "For screenshot only. Copy the windowId from text diagnostics.")
            .build();
    }

    @Override
    public String getOutputSchema()
    {
        return JsonSchemaBuilder.object()
            .booleanProperty("success", "Whether the operation succeeded", true) //$NON-NLS-1$ //$NON-NLS-2$
            .objectArrayProperty("launches", "Live launches with frame info and state: starting|synchronizing " //$NON-NLS-1$
                + "(no 1C client yet - wait, do not terminate), running, or abandoned (ended without a client)") //$NON-NLS-1$
            .integerProperty("count", "Number of active debug launches returned") //$NON-NLS-1$ //$NON-NLS-2$
            .objectProperty("registry", "Debug session registry snapshot counters") //$NON-NLS-1$ //$NON-NLS-2$
            .objectArrayProperty("debugServerTargets", //$NON-NLS-1$
                "1C debug-server targets (server-side / EDT-UI sessions) with real suspend state") //$NON-NLS-1$
            .integerProperty("debugServerTargetCount", "Number of debug-server targets returned") //$NON-NLS-1$ //$NON-NLS-2$
            .objectArrayProperty("recentLaunchFailures", //$NON-NLS-1$
                "Failures of asynchronous (fire-and-forget) launches from the last hour, which the " //$NON-NLS-1$
                    + "launch call itself could not report because it had already returned: " //$NON-NLS-1$
                    + "{launchConfiguration, applicationId, message, ageSeconds}. Filtered by " //$NON-NLS-1$
                    + "applicationId like the launches above (strictly: call without it to see " //$NON-NLS-1$
                    + "failures whose application could not be resolved). Includes an external-changes " //$NON-NLS-1$
                    + "conflict the configured externalInfobaseChanges policy declined to resolve " //$NON-NLS-1$
                    + "while EDT updated the infobase inside the launch.") //$NON-NLS-1$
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
        String filterAppId = JsonUtils.extractStringArgument(params, APPLICATION_ID);

        String diagnostics = JsonUtils.extractStringArgument(params, WINDOW_DIAGNOSTICS);
        String windowId = JsonUtils.extractStringArgument(params, "windowId");
        String argumentError = validateDiagnostics(diagnostics, filterAppId, windowId);
        if (argumentError != null)
        {
            return argumentError;
        }

        DebugSessionRegistry.get().ensureListenerRegistered();

        try
        {
            DebugPlugin debugPlugin = DebugPlugin.getDefault();
            if (debugPlugin == null)
            {
                return ToolResult.error("DebugPlugin not available").toJson(); //$NON-NLS-1$
            }
            ILaunchManager mgr = debugPlugin.getLaunchManager();

            LaunchSelection selection = selectLaunches(mgr, filterAppId);
            List<Map<String, Object>> launches = selection.launches();
            ILaunch selected = selection.selected();

            if (diagnostics != null)
            {
                if (launches.size() != 1)
                {
                    return ToolResult.error("Window diagnostics require exactly one active launch for applicationId. "
                        + "Check debug_status and select a unique launch.").toJson();
                }
                Map<String, Object> details = ClientWindowRegistry.diagnose(selected, windowId);
                if (details.get("error") instanceof String error) { return ToolResult.error(error).toJson(); }
                launches.get(0).put(WINDOW_DIAGNOSTICS, details);
            }

            Map<String, Object> registryInfo = DebugSessionRegistry.get().snapshotInfo();
            List<Map<String, Object>> serverTargets = listDebugServerTargets(filterAppId);

            return ToolResult.success()
                .put("recentLaunchFailures", recentLaunchFailures(filterAppId)) //$NON-NLS-1$
                .put("launches", launches) //$NON-NLS-1$
                .put("count", launches.size()) //$NON-NLS-1$
                .put("registry", registryInfo) //$NON-NLS-1$
                .put("debugServerTargets", serverTargets) //$NON-NLS-1$
                .put("debugServerTargetCount", serverTargets.size()) //$NON-NLS-1$
                .toJson();
        }
        catch (Exception e)
        {
            Log.error("Error in debug_status", e); //$NON-NLS-1$
            return ToolResult.error(e.getMessage()).toJson(); //$NON-NLS-1$
        }
    }

    /** Validates windowDiagnostics, applicationId and windowId together; a ready error, or null when valid. */
    private static String validateDiagnostics(String diagnostics, String filterAppId, String windowId)
    {
        if (diagnostics != null && !"text".equals(diagnostics) && !"screenshot".equals(diagnostics))
        {
            return ToolResult.error("Unknown windowDiagnostics. Use text or screenshot.").toJson();
        }
        if (diagnostics != null && (filterAppId == null || filterAppId.isBlank()))
        {
            return ToolResult.error("Specify applicationId for windowDiagnostics. List launches with debug_status first.").toJson();
        }
        if ("screenshot".equals(diagnostics) ? windowId == null || windowId.isBlank() : windowId != null)
        {
            return ToolResult.error("Supply windowId only with screenshot. Get it from windowDiagnostics=text.").toJson();
        }
        return null;
    }

    /** The active EDT launches' entries, and the last such launch (or {@code null} when there is none). */
    private record LaunchSelection(List<Map<String, Object>> launches, ILaunch selected)
    {
    }

    /** Collects the non-terminated EDT launches, narrowed to {@code filterAppId} when one is given. */
    private static LaunchSelection selectLaunches(ILaunchManager mgr, String filterAppId)
    {
        List<Map<String, Object>> launches = new ArrayList<>();
        ILaunch selected = null;
        for (ILaunch launch : mgr.getLaunches()) // NOSONAR intentional multiple loop exits; restructuring with flags would reduce readability
        {
            if (launch.isTerminated())
            {
                continue;
            }
            String appId = DebugSessionRegistry.findApplicationIdFor(launch);
            // Skip non-EDT launches entirely (e.g. Java apps, Ant tasks).
            if (appId == null)
            {
                continue;
            }
            if (filterAppId != null && !filterAppId.isEmpty() && !filterAppId.equals(appId))
            {
                continue;
            }

            selected = launch;
            launches.add(buildLaunchEntry(launch, appId));
        }
        return new LaunchSelection(launches, selected);
    }

    /**
     * Builds the descriptor map for a single (non-terminated, EDT) debug launch in the
     * exact field order/shape the JSON response expects: applicationId, mode/debug,
     * launch-configuration attributes (when a config is present), thread count, suspend
     * state and the registered flag.
     *
     * @param launch the live launch
     * @param appId the resolved (real or synthetic) application id for the launch
     * @return the launch entry map
     */
    private static Map<String, Object> buildLaunchEntry(ILaunch launch, String appId)
    {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put(APPLICATION_ID, appId);
        entry.put("mode", launch.getLaunchMode()); //$NON-NLS-1$
        entry.put("debug", ILaunchManager.DEBUG_MODE.equals(launch.getLaunchMode())); //$NON-NLS-1$

        ILaunchConfiguration config = launch.getLaunchConfiguration();
        if (config != null)
        {
            appendLaunchConfigInfo(entry, config);
        }

        appendSuspendState(entry, launch.getDebugTargets());
        entry.put("registered", DebugSessionRegistry.get().hasSnapshot(appId)); //$NON-NLS-1$
        StartingLaunches.Phase phase = StartingLaunches.phase(launch);
        entry.put("state", phase.token()); //$NON-NLS-1$
        String note = StartingLaunches.note(phase);
        if (note != null)
        {
            entry.put("stateNote", note); //$NON-NLS-1$
        }
        entry.putAll(ClientWindowRegistry.describe(launch));
        return entry;
    }

    /**
     * Adds the launch-configuration-derived fields to the entry: configuration name,
     * type id and attach flag (always), plus project/infobaseAlias/debugServerUrl only
     * when those attributes are non-empty (matching the original conditional emission).
     *
     * @param entry the launch entry being populated
     * @param config the launch configuration (non-null)
     */
    private static void appendLaunchConfigInfo(Map<String, Object> entry, ILaunchConfiguration config)
    {
        entry.put("launchConfiguration", config.getName()); //$NON-NLS-1$
        String typeId = LaunchConfigUtils.getConfigTypeId(config);
        entry.put("configurationType", typeId); //$NON-NLS-1$
        entry.put("attach", LaunchConfigUtils.isAttachConfigTypeId(typeId)); //$NON-NLS-1$
        String project = LaunchConfigUtils.readAttribute(config,
            LaunchConfigUtils.ATTR_PROJECT_NAME, ""); //$NON-NLS-1$
        if (!project.isEmpty())
        {
            entry.put("project", project); //$NON-NLS-1$
        }
        String alias = LaunchConfigUtils.readAttribute(config,
            LaunchConfigUtils.ATTR_DEBUG_INFOBASE_ALIAS, ""); //$NON-NLS-1$
        if (!alias.isEmpty())
        {
            entry.put("infobaseAlias", alias); //$NON-NLS-1$
        }
        String url = LaunchConfigUtils.readAttribute(config,
            LaunchConfigUtils.ATTR_DEBUG_SERVER_URL, ""); //$NON-NLS-1$
        if (!url.isEmpty())
        {
            entry.put("debugServerUrl", url); //$NON-NLS-1$
        }
    }

    /**
     * Walks the launch's debug targets/threads (best-effort, swallowing per-target
     * exceptions as before) and adds threadCount, suspended and — when a suspended
     * thread with a top frame is found — suspendedAt to the entry. The first suspended
     * top frame seen wins suspendedAt, matching the original iteration order.
     *
     * @param entry the launch entry being populated
     * @param targets the launch's debug targets
     */
    private static void appendSuspendState(Map<String, Object> entry, IDebugTarget[] targets)
    {
        SuspendState state = new SuspendState();
        for (IDebugTarget t : targets)
        {
            if (t == null || t.isTerminated())
            {
                continue;
            }
            scanTargetThreads(t, state);
        }
        entry.put("threadCount", state.threadCount); //$NON-NLS-1$
        entry.put("clientThreadCount", state.clientThreadCount); //$NON-NLS-1$
        entry.put("suspended", state.anySuspended); //$NON-NLS-1$
        if (state.suspendedAt != null)
        {
            entry.put("suspendedAt", state.suspendedAt); //$NON-NLS-1$
        }
    }

    /**
     * Walks one debug target's threads (best-effort, swallowing per-target exceptions
     * exactly as the original inline loop) and folds the result into {@code state}:
     * increments the thread count, flags any suspended thread, and records the
     * {@code name @ line} of the first suspended thread's top frame. Read-only with
     * respect to the target; only the accumulator is mutated.
     *
     * @param target the (non-null, non-terminated) debug target to scan
     * @param state the accumulator to fold thread results into
     */
    private static void scanTargetThreads(IDebugTarget target, SuspendState state)
    {
        try
        {
            // The shared discriminator: a standalone-server launch has no client threads of its own.
            boolean clientCapable = DebugServerTargetSupport.findFirstLiveClientThread(target) != null;
            for (IThread th : target.getThreads())
            {
                if (clientCapable && th != null && !th.isTerminated() && DebugServerTargetSupport.isClientThread(th))
                {
                    state.clientThreadCount++;
                }
                foldThread(th, state);
            }
        }
        catch (Exception ex)
        {
            // best-effort
        }
    }

    /**
     * Folds a single thread into the accumulator, mirroring the innermost block of the
     * original suspend scan: counts the thread, flags suspension, and — only while no
     * suspend location has been recorded yet — captures the {@code name @ line} of its
     * top stack frame.
     *
     * @param th the thread to inspect (may throw on access; caller swallows)
     * @param state the accumulator to update
     * @throws org.eclipse.debug.core.DebugException if the thread or frame cannot be read
     */
    private static void foldThread(IThread th, SuspendState state) throws org.eclipse.debug.core.DebugException
    {
        state.threadCount++;
        if (!th.isSuspended())
        {
            return;
        }
        state.anySuspended = true;
        if (state.suspendedAt != null)
        {
            return;
        }
        IStackFrame top = th.getTopStackFrame();
        if (top != null)
        {
            state.suspendedAt = top.getName() + " @ " + top.getLineNumber(); //$NON-NLS-1$
        }
    }

    /** Mutable accumulator for the aggregated suspend state across a launch's targets. */
    private static final class SuspendState
    {
        int threadCount;
        /** Live client-side threads: a thin client attached, unlike a server debuggee's threads. */
        int clientThreadCount;
        boolean anySuspended;
        String suspendedAt;
    }

    /**
     * Enumerates the debug-server targets {@code DebugServerTargetSupport} reports
     * and enriches each with its REAL suspend state (walking the target's threads
     * through the Eclipse {@link IThread} interface — the 1C target implements
     * {@code org.eclipse.debug.core.model.IDebugTarget}). Surfaces server-side
     * suspends from {@code run_yaxunit_tests(debug=true)} and EDT-UI-started "Debug As"
     * sessions that the Eclipse {@code ILaunchManager} view misses, and exposes a
     * stable, addressable {@code applicationId} so the other debug tools can resolve
     * them. A thin-client session owned by a registered launch is NOT listed here —
     * it already appears in {@code launches[]}, and duplicating it under a minted
     * {@code ServerApplication.<app>} id misreported every client session as a
     * server target. Fully guarded — never throws (empty when the manager service
     * is absent).
     *
     * @param filterAppId optional applicationId filter — matched with the SAME
     *     predicate the resolver uses
     *     ({@link DebugServerTargetSupport#matchesServerTargetId}): the minted
     *     {@code ServerApplication.<app>} id (exact or bare form), the bare
     *     application name, the debug server URL, or the owning launch's id
     * @return list of server-target descriptors (possibly empty)
     */
    private static List<Map<String, Object>> listDebugServerTargets(String filterAppId)
    {
        List<Map<String, Object>> out = new ArrayList<>();
        for (DebugServerTargetSupport.ServerTarget st : DebugServerTargetSupport.listServerTargets())
        {
            if (filterAppId != null && !filterAppId.isEmpty()
                && !DebugServerTargetSupport.matchesServerTargetId(st, filterAppId))
            {
                continue;
            }
            out.add(DebugServerTargetSupport.describe(st));
        }
        return out;
    }

    /**
     * The recent failures of fire-and-forget launches, as plain maps for the JSON result.
     *
     * <p>{@code launch} answers {@code status: "launching"} and returns; anything that fails
     * afterwards - including an external-changes conflict the call's policy declined to resolve
     * while EDT performed the DB update inside the launch - would otherwise reach the caller only
     * as an absent session. This is the follow-up call an agent already makes, so it is where the
     * reason belongs.
     *
     * @param filterAppId the caller's application filter, or {@code null} for all
     * @return one entry per recorded failure, oldest first (empty when there were none)
     */
    private static List<Map<String, Object>> recentLaunchFailures(String filterAppId)
    {
        List<Map<String, Object>> failures = new ArrayList<>();
        for (AsyncLaunchOutcomes.Outcome outcome : AsyncLaunchOutcomes.recent())
        {
            // Filtered like the launches above, and strictly: an entry whose application could not
            // be resolved is NOT handed to a filtered caller, who would have no way to tell whether
            // it is theirs. Call debug_status without applicationId to see everything.
            if (filterAppId != null && !filterAppId.isEmpty()
                && !filterAppId.equals(outcome.applicationId()))
            {
                continue;
            }
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("launchConfiguration", outcome.launchConfiguration()); //$NON-NLS-1$
            entry.put(APPLICATION_ID, outcome.applicationId());
            entry.put("message", outcome.message()); //$NON-NLS-1$
            entry.put("ageSeconds", outcome.ageSeconds()); //$NON-NLS-1$
            failures.add(entry);
        }
        return failures;
    }
}
