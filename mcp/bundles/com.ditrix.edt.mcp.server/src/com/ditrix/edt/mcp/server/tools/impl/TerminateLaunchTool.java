/**
 * MCP Server for EDT
 * Copyright (C) 2026 Diversus23 (https://github.com/Diversus23)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import com.ditrix.edt.mcp.server.utils.BoundedJob;
import com.ditrix.edt.mcp.server.utils.LaunchSessionLookup;
import com.ditrix.edt.mcp.server.utils.LaunchTermination;
import java.util.Locale;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;

import org.eclipse.debug.core.DebugException;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.ILaunchManager;
import org.eclipse.debug.core.model.IDebugTarget;
import org.eclipse.debug.core.model.IDisconnect;
import org.eclipse.debug.core.model.IProcess;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.ToolParameterSettings;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.utils.MarkdownUtils;
import com.ditrix.edt.mcp.server.utils.DebugSessionRegistry;
import com.ditrix.edt.mcp.server.utils.LaunchConfigUtils;
import com.ditrix.edt.mcp.server.utils.ServerTiming;
import com.ditrix.edt.mcp.server.utils.StartingLaunches;
import com.ditrix.edt.mcp.server.utils.ToolWaitBudget;

/**
 * Terminates 1C launches started from this EDT instance. The set of
 * affectable launches is constrained by {@link ILaunchManager#getLaunches()} —
 * any 1C client started externally (Designer, ad-hoc {@code 1cv8c.exe},
 * another EDT instance) is invisible to this tool and therefore safe.
 *
 * <p>Three selection modes (mutually exclusive):
 * <ul>
 *   <li>{@code launchConfigurationName} — single live launch by exact config name.</li>
 *   <li>{@code projectName + applicationId} — single live launch by project + appId.</li>
 *   <li>{@code all=true} (requires {@code confirm=true}) — every live EDT launch,
 *       optionally narrowed by {@code projectName}.</li>
 * </ul>
 *
 * <p>In every mode the selection additionally includes already-terminated EDT
 * launches that still linger in {@link ILaunchManager} (a missed TERMINATE
 * event — the stale entry that blocks later runs). Those are reported as
 * {@code already_terminated} and evicted from the manager; see
 * {@link #selectStaleTerminated}.
 *
 * <p>Attach launches ({@code RemoteRuntime} / {@code LocalRuntime}) are
 * disconnected, not killed — the 1C cluster keeps running. Set
 * {@code includeAttach=false} to skip them entirely.
 *
 * <p>By default the tool waits up to {@code timeoutSeconds} for a polite
 * {@link ILaunch#terminate()} to take effect. With {@code force=true}, an
 * unfinished termination escalates to {@link IProcess#terminate()} on the
 * launch's processes — this can lose unsaved 1C state.
 */
public class TerminateLaunchTool implements IMcpTool
{
    public static final String NAME = "terminate_launch"; //$NON-NLS-1$

    /** Fallback polite-wait window in seconds, used when preferences cannot be read. */
    private static final int DEFAULT_TIMEOUT_SECONDS = 10;

    /** Hard cap on polite wait, prevents accidental long blocks. */
    private static final int MAX_TIMEOUT_SECONDS = 120;

    /** Extra grace given to force-terminate after the polite window expires. */
    static final int FORCE_GRACE_MS = 3000;

    /** Result codes (also written into the Markdown response). */
    private static final String R_TERMINATED = "terminated"; //$NON-NLS-1$
    private static final String R_FORCE_TERMINATED = "force_terminated"; //$NON-NLS-1$
    private static final String R_DETACHED = "detached"; //$NON-NLS-1$
    private static final String R_TIMEOUT = "timeout"; //$NON-NLS-1$
    private static final String R_ALREADY_TERMINATED = "already_terminated"; //$NON-NLS-1$
    private static final String R_ERROR = "error"; //$NON-NLS-1$
    private static final String R_STILL_STARTING = "still_starting"; //$NON-NLS-1$
    private static final String R_NOT_REACHED = "not_reached"; //$NON-NLS-1$

    /** The floor of an all=true call's total bound: the client answer budget less the answer's slack. */
    static final long ALL_MIN_TOTAL_BOUND_MS = ServerTiming.CLIENT_ANSWER_BUDGET_MS - ToolWaitBudget.PHASE_SLACK_MS;

    /**
     * The one bound of an all=true call over every launch: what one launch with the same {@code timeout} may take,
     * but at least {@link #ALL_MIN_TOTAL_BOUND_MS}. A launch whose turn comes after it is reported as still running,
     * with nothing sent to it.
     *
     * @param timeoutMs the per-launch polite wait
     * @param force whether a timed-out launch is force-terminated (its grace is part of one launch's time)
     * @return the bound of the whole call
     */
    static long allTotalBoundMs(long timeoutMs, boolean force)
    {
        return Math.max(timeoutMs + (force ? FORCE_GRACE_MS : 0L), ALL_MIN_TOTAL_BOUND_MS);
    }

    /** Input key: deprecated alias of the 'timeout' wait window in seconds. */
    private static final String KEY_TIMEOUT_SECONDS = "timeoutSeconds"; //$NON-NLS-1$

    /** Input key: exact launch configuration name (single-launch mode). */
    private static final String KEY_LAUNCH_CONFIGURATION_NAME = "launchConfigurationName"; //$NON-NLS-1$

    /** Input key: EDT project name. */
    private static final String KEY_PROJECT_NAME = "projectName"; //$NON-NLS-1$

    /** Input key: application ID from get_applications. */
    private static final String KEY_APPLICATION_ID = "applicationId"; //$NON-NLS-1$

    /** Sanitization pattern: any char outside [a-zA-Z0-9._-] for safe file names. */
    private static final String UNSAFE_FILENAME_CHARS = "[^a-zA-Z0-9._-]"; //$NON-NLS-1$

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Stop 1C sessions started by EDT. NOT two-phase for a single launch: selecting one " //$NON-NLS-1$
            + "(launchConfigurationName, or projectName + applicationId) stops it IMMEDIATELY, with " //$NON-NLS-1$
            + "no preview call. Only mass termination is gated - all=true is rejected without " //$NON-NLS-1$
            + "confirm=true. Either way, list_configurations first to see what is running. " //$NON-NLS-1$
            + "Parameters and examples: get_tool_guide('terminate_launch')."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .stringProperty(KEY_LAUNCH_CONFIGURATION_NAME,
                "Exact launch configuration name from list_configurations (single-launch mode).") //$NON-NLS-1$
            .stringProperty(KEY_PROJECT_NAME,
                "EDT project name; pair with applicationId for one launch, or with all=true.") //$NON-NLS-1$
            .stringProperty(KEY_APPLICATION_ID,
                "Application ID from get_applications; requires projectName.") //$NON-NLS-1$
            .booleanProperty("all", //$NON-NLS-1$
                "Terminate every live EDT launch (optionally narrowed by projectName); " //$NON-NLS-1$
                    + "requires confirm=true. Default false.") //$NON-NLS-1$
            .booleanProperty("confirm", //$NON-NLS-1$
                "Required (true) when all=true; guards against accidental mass termination.") //$NON-NLS-1$
            .booleanProperty("force", //$NON-NLS-1$
                "On polite-termination timeout, escalate to an OS-level process kill; " //$NON-NLS-1$
                    + "may lose unsaved 1C state. Also required to abort a launch EDT is still " //$NON-NLS-1$
                    + "starting (refused otherwise). Default false. Ignored for Attach.") //$NON-NLS-1$
            .integerProperty(R_TIMEOUT,
                "Polite-wait window per launch in seconds, clamped to [1, 120]; all=true also stops at one " //$NON-NLS-1$
                    + "total bound, reporting the launches left as not_reached. " //$NON-NLS-1$
                    + "Default from EDT preferences (factory default 10).") //$NON-NLS-1$
            .integerProperty(KEY_TIMEOUT_SECONDS,
                "Deprecated alias of 'timeout' (kept for backward compatibility).") //$NON-NLS-1$
            .booleanProperty("includeAttach", //$NON-NLS-1$
                "Whether to act on Attach configs (disconnected, server keeps running). " //$NON-NLS-1$
                    + "Default true; set false to skip them.") //$NON-NLS-1$
            .build();
    }

    @Override
    public ResponseType getResponseType()
    {
        return ResponseType.MARKDOWN;
    }

    @Override
    public String getResultFileName(Map<String, String> params)
    {
        String name = JsonUtils.extractStringArgument(params, KEY_LAUNCH_CONFIGURATION_NAME);
        if (name != null && !name.isEmpty())
        {
            String safe = name.replaceAll(UNSAFE_FILENAME_CHARS, "-").toLowerCase(Locale.ROOT); //$NON-NLS-1$
            return "terminate-" + safe + ".md"; //$NON-NLS-1$ //$NON-NLS-2$
        }
        boolean all = JsonUtils.extractBooleanArgument(params, "all", false); //$NON-NLS-1$
        if (all)
        {
            String project = JsonUtils.extractStringArgument(params, KEY_PROJECT_NAME);
            if (project != null && !project.isEmpty())
            {
                String safe = project.replaceAll(UNSAFE_FILENAME_CHARS, "-").toLowerCase(Locale.ROOT); //$NON-NLS-1$
                return "terminate-all-" + safe + ".md"; //$NON-NLS-1$ //$NON-NLS-2$
            }
            return "terminate-all.md"; //$NON-NLS-1$
        }
        // projectName + applicationId mode — include both in the filename so
        // parallel calls against different IBs don't overwrite each other's
        // result file.
        String project = JsonUtils.extractStringArgument(params, KEY_PROJECT_NAME);
        String appId = JsonUtils.extractStringArgument(params, KEY_APPLICATION_ID);
        return projectResultFileName(project, appId);
    }

    private String projectResultFileName(String project, String appId)
    {
        if (project != null && !project.isEmpty() && appId != null && !appId.isEmpty())
        {
            String safeProject = project.replaceAll(UNSAFE_FILENAME_CHARS, "-").toLowerCase(Locale.ROOT); //$NON-NLS-1$
            String safeAppId = appId.replaceAll(UNSAFE_FILENAME_CHARS, "-").toLowerCase(Locale.ROOT); //$NON-NLS-1$
            // Truncate to keep the path short — agents sometimes pass long UUIDs.
            if (safeAppId.length() > 16)
            {
                safeAppId = safeAppId.substring(0, 16);
            }
            return "terminate-" + safeProject + "-" + safeAppId + ".md"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        return "terminate-launch.md"; //$NON-NLS-1$
    }

    @Override
    public String execute(Map<String, String> params)
    {
        String configName = JsonUtils.extractStringArgument(params, KEY_LAUNCH_CONFIGURATION_NAME);
        String projectName = JsonUtils.extractStringArgument(params, KEY_PROJECT_NAME);
        String applicationId = JsonUtils.extractStringArgument(params, KEY_APPLICATION_ID);
        boolean all = JsonUtils.extractBooleanArgument(params, "all", false); //$NON-NLS-1$
        boolean confirm = JsonUtils.extractBooleanArgument(params, "confirm", false); //$NON-NLS-1$
        boolean force = JsonUtils.extractBooleanArgument(params, "force", false); //$NON-NLS-1$
        boolean includeAttach = JsonUtils.extractBooleanArgument(params, "includeAttach", true); //$NON-NLS-1$
        int configuredDefault = ToolParameterSettings.getInstance()
            .getParameterValue(NAME, KEY_TIMEOUT_SECONDS, DEFAULT_TIMEOUT_SECONDS);
        // Canonical 'timeout' (aligned with run_yaxunit_tests); 'timeoutSeconds' is a
        // back-compat alias. Prefer 'timeout' when present, else the alias, else the default.
        int timeoutSeconds = JsonUtils.extractIntArgument(params, R_TIMEOUT,
            JsonUtils.extractIntArgument(params, KEY_TIMEOUT_SECONDS, configuredDefault));
        if (timeoutSeconds < 1)
        {
            timeoutSeconds = 1;
        }
        else if (timeoutSeconds > MAX_TIMEOUT_SECONDS)
        {
            timeoutSeconds = MAX_TIMEOUT_SECONDS;
        }

        boolean hasName = configName != null && !configName.isEmpty();
        boolean hasProject = projectName != null && !projectName.isEmpty();
        boolean hasAppId = applicationId != null && !applicationId.isEmpty();

        String validationError = validateSelection(hasName, hasProject, hasAppId, all, confirm);
        if (validationError != null)
        {
            return validationError;
        }

        try
        {
            ILaunchManager launchManager = LaunchConfigUtils.getLaunchManager();
            if (launchManager == null)
            {
                return ToolResult.error("Launch manager is not available.").toJson(); //$NON-NLS-1$
            }

            SelectionCriteria criteria = new SelectionCriteria(configName, projectName,
                applicationId, all, hasName, hasProject, hasAppId);
            List<ILaunch> targets = selectTargets(launchManager, criteria);

            // Second pass: the live-selection helpers skip
            // terminated launches by design, so an ALREADY-terminated launch
            // lingering in ILaunchManager — the very stale entry the
            // eviction below targets — was never selected and could never be cleaned.
            // Re-scan the manager with the same criteria but WITHOUT the
            // isTerminated filter; matches flow through the already_terminated →
            // removeFromManager path below and get evicted and reported.
            targets.addAll(selectStaleTerminated(launchManager.getLaunches(), targets,
                configName, projectName, applicationId, all, hasName, hasProject, hasAppId));

            if (!includeAttach)
            {
                removeAttachLaunches(targets);
            }

            if (targets.isEmpty())
            {
                return renderNothingToTerminate(configName, projectName, applicationId, all,
                    includeAttach);
            }

            long timeoutMs = timeoutSeconds * 1000L;
            List<TerminationResult> results = terminateTargets(launchManager, targets, timeoutMs, force,
                all ? allTotalBoundMs(timeoutMs, force) : 0L);

            return renderResults(results, configName, projectName, applicationId, all,
                includeAttach);
        }
        catch (RuntimeException e)
        {
            Log.error("Error in terminate_launch", e); //$NON-NLS-1$
            return ToolResult.error(e.getMessage()).toJson();
        }
    }

    /**
     * Drops every attach launch (RemoteRuntime / LocalRuntime) from the target
     * list in place, used when {@code includeAttach=false}.
     */
    private static void removeAttachLaunches(List<ILaunch> targets)
    {
        Iterator<ILaunch> it = targets.iterator();
        while (it.hasNext())
        {
            if (LaunchConfigUtils.isAttachConfig(it.next().getLaunchConfiguration()))
            {
                it.remove();
            }
        }
    }

    private static String validateSelection(boolean hasName, boolean hasProject, boolean hasAppId,
            boolean all, boolean confirm)
    {
        // Count engaged modes — each set of params that activates a selection mode.
        int modeCount = 0;
        if (hasName)
        {
            modeCount++;
        }
        if (hasProject && hasAppId)
        {
            modeCount++;
        }
        if (all)
        {
            modeCount++;
        }

        if (modeCount > 1)
        {
            return ToolResult.error("Selection modes are mutually exclusive. " //$NON-NLS-1$
                + "Choose ONE of: `launchConfigurationName`, " //$NON-NLS-1$
                + "`projectName + applicationId`, or `all=true`.").toJson(); //$NON-NLS-1$
        }
        // applicationId without all=true makes sense only paired with projectName.
        // When hasName is set, name fully determines the target — extras are ignored.
        if (hasAppId && !hasProject && !all && !hasName)
        {
            return ToolResult.error("`applicationId` requires `projectName`.").toJson(); //$NON-NLS-1$
        }
        // applicationId is meaningless with all=true — that mode is project-scoped at best.
        if (hasAppId && all)
        {
            return ToolResult.error("`applicationId` cannot be combined with `all=true`. " //$NON-NLS-1$
                + "Use `projectName + applicationId` for a single launch, or " //$NON-NLS-1$
                + "`all=true` (optionally with `projectName`) for mass termination.").toJson(); //$NON-NLS-1$
        }
        // projectName alone, without applicationId and without all=true, is ambiguous.
        if (hasProject && !hasAppId && !all && !hasName)
        {
            return ToolResult.error("`projectName` alone is not a selection. " //$NON-NLS-1$
                + "Add `applicationId` for a single launch, or `all=true` " //$NON-NLS-1$
                + "to terminate every live launch of that project.").toJson(); //$NON-NLS-1$
        }
        if (modeCount == 0)
        {
            return ToolResult.error("Provide exactly one of: `launchConfigurationName`, " //$NON-NLS-1$
                + "`projectName + applicationId`, or `all=true`.").toJson(); //$NON-NLS-1$
        }
        if (all && !confirm)
        {
            return ToolResult.error("Confirmation required: pass `confirm=true` to terminate " //$NON-NLS-1$
                + "ALL EDT-launched 1C instances. Use `list_configurations` first to see " //$NON-NLS-1$
                + "what is currently running.").toJson(); //$NON-NLS-1$
        }
        return null;
    }

    private static List<ILaunch> selectTargets(ILaunchManager launchManager,
            SelectionCriteria criteria)
    {
        List<ILaunch> targets = new ArrayList<>();
        if (criteria.hasName)
        {
            ILaunch launch =
                LaunchConfigUtils.findLiveLaunchByName(launchManager, criteria.configName);
            if (launch != null)
            {
                targets.add(launch);
            }
            return targets;
        }
        if (criteria.hasProject && criteria.hasAppId)
        {
            // Scope search to the project first, then match applicationId. Avoids a false
            // not_found if some other project happens to carry the same applicationId
            // (ATTR_APPLICATION_ID is an arbitrary EDT-assigned string with per-project
            // uniqueness only).
            for (ILaunch launch : LaunchConfigUtils.getAllLiveLaunches(launchManager,
                criteria.projectName))
            {
                if (criteria.applicationId.equals(LaunchConfigUtils.getApplicationIdFor(launch)))
                {
                    targets.add(launch);
                    break;
                }
            }
            return targets;
        }
        if (criteria.all)
        {
            String projectFilter = criteria.hasProject ? criteria.projectName : null;
            targets.addAll(LaunchConfigUtils.getAllLiveLaunches(launchManager, projectFilter));
        }
        return targets;
    }

    /**
     * Immutable bundle of the seven selection-criteria fields shared by the live
     * ({@link #selectTargets}) and stale ({@link #matchesStaleSelection}) target
     * selectors. Carries the three raw inputs ({@code configName} /
     * {@code projectName} / {@code applicationId}, the {@code all} flag) together
     * with their pre-computed presence flags ({@code hasName} / {@code hasProject}
     * / {@code hasAppId}), so the selectors read the very same values in the very
     * same order as the previous flat parameter lists.
     */
    private static final class SelectionCriteria
    {
        final String configName;
        final String projectName;
        final String applicationId;
        final boolean all;
        final boolean hasName;
        final boolean hasProject;
        final boolean hasAppId;

        SelectionCriteria(String configName, String projectName, String applicationId,
                boolean all, boolean hasName, boolean hasProject, boolean hasAppId)
        {
            this.configName = configName;
            this.projectName = projectName;
            this.applicationId = applicationId;
            this.all = all;
            this.hasName = hasName;
            this.hasProject = hasProject;
            this.hasAppId = hasAppId;
        }
    }

    /**
     * Second-chance selection for the stale-entry eviction: returns
     * already-terminated EDT launches still present in the launch manager that
     * match the same selection criteria as the live lookup (config name /
     * project + applicationId / all, with the optional project narrowing).
     *
     * <p>The live-selection helpers ({@code findLiveLaunchByName} /
     * {@code getAllLiveLaunches}) skip {@code isTerminated()} launches by
     * design — correct for termination, but it made the
     * {@code already_terminated} eviction unreachable for its target scenario:
     * a launch whose TERMINATE event was missed lingers in
     * {@link ILaunchManager}, blocks later runs, yet was never selected.
     * Matches found here are routed through the {@code already_terminated} →
     * {@code removeFromManager} path by the caller.
     *
     * <p>Restricted to EDT/1C configs ({@link LaunchConfigUtils#isEdtConfig})
     * so unrelated Eclipse launches (Java apps, Ant tasks, …) are never
     * evicted. Launches already picked by the live selection are skipped via
     * an identity check, so the rare terminate-between-scans race cannot
     * produce duplicate entries. Package-private for unit testing.
     *
     * @param launches        snapshot of {@link ILaunchManager#getLaunches()}
     *                        (may be {@code null})
     * @param alreadySelected launches the live selection already picked
     *                        (never modified here)
     * @return matching already-terminated launches (possibly empty)
     */
    static List<ILaunch> selectStaleTerminated(ILaunch[] launches, List<ILaunch> alreadySelected, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
            String configName, String projectName, String applicationId, boolean all,
            boolean hasName, boolean hasProject, boolean hasAppId)
    {
        List<ILaunch> stale = new ArrayList<>();
        if (launches == null)
        {
            return stale;
        }
        SelectionCriteria criteria = new SelectionCriteria(configName, projectName, applicationId,
            all, hasName, hasProject, hasAppId);
        for (ILaunch launch : launches)
        {
            if (matchesStaleSelection(launch, alreadySelected, criteria))
            {
                stale.add(launch);
            }
        }
        return stale;
    }

    /**
     * Decides whether a single launch belongs to the stale-terminated selection,
     * applying exactly the same skip/match logic as the in-loop body it was
     * extracted from (terminated + EDT-config gate, then config name / project +
     * applicationId / all scope). Pure predicate: reads the launch and the
     * selection criteria, never mutates anything.
     *
     * @param launch          candidate launch (may be {@code null})
     * @param alreadySelected launches the live selection already picked
     * @param criteria        the shared selection criteria
     * @return {@code true} if the launch should be added to the stale list
     */
    private static boolean matchesStaleSelection(ILaunch launch, List<ILaunch> alreadySelected,
            SelectionCriteria criteria)
    {
        // Live launches are the primary selection's job; the identity skip
        // covers a launch that terminated between the two scans.
        if (launch == null || !launch.isTerminated()
            || containsIdentity(alreadySelected, launch))
        {
            return false;
        }
        ILaunchConfiguration config = launch.getLaunchConfiguration();
        if (config == null || !LaunchConfigUtils.isEdtConfig(config))
        {
            return false;
        }
        return matchConfiguration(launch, criteria, config);
    }

    private static boolean matchConfiguration(ILaunch launch, SelectionCriteria criteria, ILaunchConfiguration config)
    {
        if (criteria.hasName)
        {
            return criteria.configName.equals(config.getName());
        }
        if (criteria.hasProject && criteria.hasAppId)
        {
            String project = LaunchConfigUtils.readAttribute(config,
                LaunchConfigUtils.ATTR_PROJECT_NAME, ""); //$NON-NLS-1$
            return criteria.projectName.equals(project)
                && criteria.applicationId.equals(LaunchConfigUtils.getApplicationIdFor(launch));
        }
        if (criteria.all)
        {
            return matchesAllScope(config, criteria.projectName, criteria.hasProject);
        }
        return false;
    }

    /**
     * The {@code all}-scope branch of {@link #matchesStaleSelection}: with no name
     * and no project+applicationId narrowing, every EDT launch matches, optionally
     * restricted to a single project when {@code hasProject} is set.
     *
     * @param config      the launch configuration (non-{@code null})
     * @param projectName project to restrict to when {@code hasProject}
     * @param hasProject  whether the project narrowing applies
     * @return {@code true} if the launch matches the all-scope
     */
    private static boolean matchesAllScope(ILaunchConfiguration config, String projectName,
            boolean hasProject)
    {
        if (hasProject)
        {
            String project = LaunchConfigUtils.readAttribute(config,
                LaunchConfigUtils.ATTR_PROJECT_NAME, ""); //$NON-NLS-1$
            if (!projectName.equals(project))
            {
                return false;
            }
        }
        return true;
    }

    /** Identity-based contains — {@link ILaunch} has no value equality. */
    private static boolean containsIdentity(List<ILaunch> list, ILaunch launch)
    {
        if (list == null)
        {
            return false;
        }
        for (ILaunch candidate : list)
        {
            if (candidate == launch)
            {
                return true;
            }
        }
        return false;
    }

    /**
     * Terminates {@code targets} one after another, each waiting up to {@code timeoutMs}. A positive
     * {@code totalBoundMs} bounds the whole loop (all=true): a launch's wait is cut to what is left of it, and a live
     * launch whose turn comes after it is reported {@code not_reached} with nothing sent to it.
     *
     * @param launchManager the launch manager, for evicting ended launches
     * @param targets the selected launches, in order
     * @param timeoutMs the per-launch polite wait
     * @param force whether to escalate an unfinished polite termination
     * @param totalBoundMs the bound of the whole loop, or {@code 0} for none (a single launch)
     * @return one result per target, in order
     */
    static List<TerminationResult> terminateTargets(ILaunchManager launchManager, List<ILaunch> targets,
            long timeoutMs, boolean force, long totalBoundMs)
    {
        return terminateTargets(targets, timeoutMs, force, totalBoundMs, System::nanoTime,
            (launch, waitMs) -> terminateOne(launchManager, launch, waitMs, force));
    }

    /** Ends one launch within the wait it is granted. */
    interface Terminator
    {
        TerminationResult terminate(ILaunch launch, long waitMs);
    }

    /** {@link #terminateTargets(ILaunchManager, List, long, boolean, long)} with its clock and terminator injected. */
    static List<TerminationResult> terminateTargets(List<ILaunch> targets, long timeoutMs, boolean force,
            long totalBoundMs, LongSupplier nanoTime, Terminator terminator)
    {
        BoundedJob.Deadline total = totalBoundMs > 0L ? new BoundedJob.Deadline(totalBoundMs, nanoTime) : null;
        List<TerminationResult> results = new ArrayList<>();
        for (ILaunch launch : targets)
        {
            long waitMs = timeoutMs;
            if (total != null)
            {
                waitMs = Math.min(timeoutMs, total.remainingMs() - (force ? FORCE_GRACE_MS : 0L));
                if (waitMs <= 0L && !launch.isTerminated())
                {
                    results.add(notReached(launch, totalBoundMs));
                    continue;
                }
            }
            TerminationResult result = terminator.terminate(launch, Math.max(1L, waitMs));
            noteCutShortWait(result, waitMs, timeoutMs);
            results.add(result);
        }
        return results;
    }

    /** Says so in the note of a launch that timed out on a wait the total bound had shortened. */
    private static void noteCutShortWait(TerminationResult result, long waitMs, long timeoutMs)
    {
        if (waitMs < timeoutMs && R_TIMEOUT.equals(result.code))
        {
            result.note = (result.note == null ? "" : result.note + " ") //$NON-NLS-1$ //$NON-NLS-2$
                + "Its wait was cut short by the call's total bound."; //$NON-NLS-1$
        }
    }

    /** A live launch the total bound left no time for: nothing was sent to it. */
    private static TerminationResult notReached(ILaunch launch, long totalBoundMs)
    {
        TerminationResult result = new TerminationResult(launch);
        result.code = R_NOT_REACHED;
        result.note = "Still running: the call's total bound of " + totalBoundMs / 1000L //$NON-NLS-1$
            + " s was reached before its turn, so nothing was sent to it."; //$NON-NLS-1$
        return result;
    }

    /**
     * Terminates a single launch and reports the outcome. Attach launches are
     * disconnected via {@link IDisconnect}; runtime-client launches go through
     * {@link ILaunch#terminate()} with optional {@link IProcess#terminate()}
     * escalation on timeout.
     */
    private static TerminationResult terminateOne(ILaunchManager launchManager, ILaunch launch,
            long waitMs, boolean force)
    {
        TerminationResult result = new TerminationResult(launch);
        if (launch.isTerminated())
        {
            result.code = R_ALREADY_TERMINATED;
            // Stale/orphaned case: a launch that is already
            // terminated but still lingers in ILaunchManager would block a later
            // run (e.g. run_yaxunit_tests sees it as a stale session). A plain
            // terminate() is a no-op here, so removing it from the manager is the
            // only way to clear it. We do this unconditionally for an
            // already-terminated launch (no live process is at risk), and also
            // clear any registry entry the missed TERMINATE event left behind.
            // Reached both via the terminate-between-scans race and — the main
            // route — via the selectStaleTerminated second pass.
            removeFromManager(launchManager, launch, result);
            return result;
        }

        long start = System.currentTimeMillis();
        boolean attach = result.attach;
        try
        {
            if (attach)
            {
                disconnectAll(launch);
                // For attach launches, "done" means every debug target is either
                // terminated or disconnected — NOT that ILaunch.isTerminated() flips.
                // Per Eclipse Debug Platform contract, disconnect leaves the debuggee
                // running, so isTerminated may stay false indefinitely.
                if (waitForAttachDone(launch, waitMs))
                {
                    result.code = R_DETACHED;
                }
                else
                {
                    result.code = R_TIMEOUT;
                    result.note = "Attach disconnect did not complete in time. " //$NON-NLS-1$
                        + "The debugger may still be detaching."; //$NON-NLS-1$
                }
            }
            else
            {
                terminateRuntimeLaunch(launch, waitMs, force, result);
            }
        }
        catch (DebugException e)
        {
            Log.error("Error terminating launch " + result.configName, e); //$NON-NLS-1$
            result.code = R_ERROR;
            result.note = e.getMessage();
        }
        // Once the launch is finished (terminated, force-terminated, or — for an
        // Attach — detached), evict it from ILaunchManager so no stale entry
        // lingers for a later run to trip over. On R_TIMEOUT /
        // R_ERROR the launch may still be live, so we leave it in place. Removal
        // also clears this app's DebugSessionRegistry entry.
        if (R_TERMINATED.equals(result.code) || R_FORCE_TERMINATED.equals(result.code)
            || R_DETACHED.equals(result.code))
        {
            removeFromManager(launchManager, launch, result);
        }
        result.durationMs = System.currentTimeMillis() - start;
        return result;
    }

    /**
     * Terminates a runtime-client (non-attach) launch via {@link ILaunch#terminate()},
     * waiting up to {@code timeoutSeconds}. On timeout with {@code force=true}, escalates
     * to {@link IProcess#terminate()} with a short grace wait. Records the outcome code
     * and any note on {@code result}; propagates {@link DebugException} to the caller.
     */
    /** The OS process is gone; only EDT's debug session outlived it, so force cannot help. */
    static final String CLIENT_EXITED_NOTE = "The 1C client process has exited, but EDT has not finished " //$NON-NLS-1$
        + "ending its debug session (seen after terminating while profiling). launch with " //$NON-NLS-1$
        + "restartIfRunning=true replaces it."; //$NON-NLS-1$

    /** Nothing to kill: the launch has no process and no debug target yet. */
    static final String EMPTY_LAUNCH_NOTE = "The launch has no 1C client process or debug target: it is still " //$NON-NLS-1$
        + "starting (check edt_dialog action=list) or was cancelled at an EDT dialog. launch with " //$NON-NLS-1$
        + "restartIfRunning=true replaces it."; //$NON-NLS-1$

    /** EDT is still starting the launch, and the call did not ask to interrupt that. */
    static String stillStartingNote(StartingLaunches.Phase phase)
    {
        return "Not terminated: EDT is still starting this launch (state: " + phase.token() + "). " //$NON-NLS-1$ //$NON-NLS-2$
            + StartingLaunches.note(phase) + " Pass force=true to abort the start anyway."; //$NON-NLS-1$
    }

    /** The start was cancelled on request. */
    static final String START_CANCELLED_NOTE = "The start was cancelled before the 1C client started. An " //$NON-NLS-1$
        + "interrupted infobase load leaves an EDT 'Error synchronizing application' dialog: dismiss it with " //$NON-NLS-1$
        + "edt_dialog, and expect the next launch to load the configuration again."; //$NON-NLS-1$

    /** The launch ended without a client; only its leftover entry was removed. */
    static final String ABANDONED_REMOVED_NOTE = "Its start had already ended without a 1C client; the leftover " //$NON-NLS-1$
        + "launch was removed."; //$NON-NLS-1$

    /**
     * Ends a launch that has no client yet, which a plain terminate cannot: Eclipse never reports an empty launch
     * as terminated. A start this tool's sibling {@code launch} is still running is left alone unless
     * {@code force} is set, because cancelling it interrupts EDT's infobase load.
     *
     * @return {@code true} when the launch was handled here
     */
    static boolean endEmptyLaunch(ILaunch launch, int timeoutSeconds, boolean force, TerminationResult result)
    {
        return endEmptyLaunch(launch, timeoutSeconds * 1000L, force, result);
    }

    private static boolean endEmptyLaunch(ILaunch launch, long waitMs, boolean force, TerminationResult result)
    {
        if (!LaunchSessionLookup.emptyLaunch(launch))
        {
            return false;
        }
        boolean jobActive = StartingLaunches.startJobActive(launch);
        if (!jobActive && !StartingLaunches.delegateReturned(launch))
        {
            return false; // started from EDT's UI: no start job of ours to read or cancel
        }
        if (jobActive && !force)
        {
            result.code = R_STILL_STARTING;
            result.note = stillStartingNote(StartingLaunches.phase(launch));
            return true;
        }
        switch (StartingLaunches.cancel(launch, result.applicationId, waitMs))
        {
            case REMOVED:
                result.code = R_TERMINATED;
                result.note = jobActive ? START_CANCELLED_NOTE : ABANDONED_REMOVED_NOTE;
                break;
            case CLIENT_NOT_STOPPED:
                result.code = R_TIMEOUT;
                result.note = "The cancelled start had already started a 1C client, which did not confirm " //$NON-NLS-1$
                    + "termination; retry terminate_launch."; //$NON-NLS-1$
                break;
            default:
                result.code = R_TIMEOUT;
                result.note = "The start was cancelled but EDT has not stopped it yet (an EDT dialog may be " //$NON-NLS-1$
                    + "open - check edt_dialog action=list); retry terminate_launch."; //$NON-NLS-1$
                break;
        }
        return true;
    }

    private static void terminateRuntimeLaunch(ILaunch launch, long waitMs, boolean force,
            TerminationResult result) throws DebugException
    {
        if (endEmptyLaunch(launch, waitMs, force, result))
        {
            return;
        }
        launch.terminate();
        if (LaunchTermination.waitForTerminated(launch, waitMs))
        {
            result.code = R_TERMINATED;
        }
        else if (force)
        {
            forceTerminateProcesses(launch);
            if (LaunchTermination.waitForTerminated(launch, FORCE_GRACE_MS))
            {
                result.code = R_FORCE_TERMINATED;
            }
            else
            {
                result.code = R_TIMEOUT;
                result.note = timeoutNote(launch,
                    "Force-terminate sent but launch still not marked terminated."); //$NON-NLS-1$
            }
        }
        else
        {
            result.code = R_TIMEOUT;
            result.note = timeoutNote(launch, "Still terminating in background. " //$NON-NLS-1$
                + "Re-run with `force=true` to kill the OS process."); //$NON-NLS-1$
        }
    }

    /** The note of a termination that timed out: an empty launch, an exited client, or {@code otherwise}. */
    private static String timeoutNote(ILaunch launch, String otherwise)
    {
        if (LaunchSessionLookup.emptyLaunch(launch))
        {
            return EMPTY_LAUNCH_NOTE;
        }
        return LaunchSessionLookup.clientExited(launch) ? CLIENT_EXITED_NOTE : otherwise;
    }

    /**
     * Evicts the given launch from {@link ILaunchManager} (so a terminated-but-not-
     * removed launch cannot linger and block a later run) and clears any cached
     * {@link DebugSessionRegistry} state for its applicationId. Strictly targeted:
     * it removes only the one resolved launch, never an unrelated one. Best-effort —
     * a failure to remove is logged and recorded as a note, not thrown.
     */
    private static void removeFromManager(ILaunchManager launchManager, ILaunch launch,
            TerminationResult result)
    {
        // Clear registry state first — even if removeLaunch were to fail, a missed
        // TERMINATE event should not leave a stale suspend snapshot behind.
        if (result.applicationId != null && !result.applicationId.isEmpty())
        {
            DebugSessionRegistry.get().markEnded(result.applicationId);
            DebugSessionRegistry.get().forgetApplication(result.applicationId);
        }
        if (launchManager == null)
        {
            return;
        }
        try
        {
            launchManager.removeLaunch(launch);
            result.removed = true;
        }
        catch (RuntimeException e)
        {
            Log.error("Error removing launch " + result.configName //$NON-NLS-1$
                + " from the launch manager", e); //$NON-NLS-1$
            String detail = "Launch ended but could not be removed from the registry: " //$NON-NLS-1$
                + e.getMessage();
            result.note = result.note == null || result.note.isEmpty()
                ? detail : result.note + " " + detail; //$NON-NLS-1$
        }
    }

    private static void disconnectAll(ILaunch launch) throws DebugException
    {
        boolean any = false;
        for (IDebugTarget target : launch.getDebugTargets())
        {
            if (target instanceof IDisconnect)
            {
                IDisconnect d = (IDisconnect) target;
                if (d.canDisconnect())
                {
                    d.disconnect();
                    any = true;
                }
            }
        }
        // If no debug target supports disconnect, fall back to a regular terminate —
        // for attach configs this is rare, but we should not silently no-op.
        if (!any && launch.canTerminate())
        {
            launch.terminate();
        }
    }

    private static void forceTerminateProcesses(ILaunch launch)
    {
        for (IProcess process : launch.getProcesses())
        {
            if (process == null || process.isTerminated())
            {
                continue;
            }
            try
            {
                process.terminate();
            }
            catch (DebugException e)
            {
                Log.error("Error force-terminating process for launch " //$NON-NLS-1$
                    + safeConfigName(launch), e);
            }
        }
    }

    /**
     * Wait criterion for attach launches: success when every debug target is
     * either terminated OR disconnected. Per Eclipse Debug Platform contract,
     * {@link IDisconnect#disconnect()} does not flip {@link ILaunch#isTerminated()};
     * the 1C server keeps running, only the debugger detaches.
     */
    private static boolean waitForAttachDone(ILaunch launch, long maxMillis)
    {
        long deadline = System.currentTimeMillis() + maxMillis;
        while (System.currentTimeMillis() < deadline)
        {
            if (isAttachDetached(launch))
            {
                return true;
            }
            try
            {
                Thread.sleep(LaunchConfigUtils.LAUNCH_POLL_INTERVAL_MS);
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
                return isAttachDetached(launch);
            }
        }
        return isAttachDetached(launch);
    }

    private static boolean isAttachDetached(ILaunch launch)
    {
        if (launch.isTerminated())
        {
            return true;
        }
        IDebugTarget[] targets = launch.getDebugTargets();
        if (targets.length == 0)
        {
            // Eclipse Launch is "terminated" only when all processes AND targets
            // are terminated; with zero targets we already know the launch state.
            return false;
        }
        for (IDebugTarget target : targets) // NOSONAR intentional multiple loop exits; restructuring with flags would reduce readability
        {
            if (target == null)
            {
                continue;
            }
            if (target.isTerminated())
            {
                continue;
            }
            if (target instanceof IDisconnect && ((IDisconnect) target).isDisconnected())
            {
                continue;
            }
            return false;
        }
        return true;
    }

    private static String safeConfigName(ILaunch launch)
    {
        ILaunchConfiguration cfg = launch.getLaunchConfiguration();
        return cfg != null ? cfg.getName() : "<unknown>"; //$NON-NLS-1$
    }

    // === Rendering ===

    private static String renderNothingToTerminate(String configName, String projectName,
            String applicationId, boolean all, boolean includeAttach)
    {
        StringBuilder sb = new StringBuilder();
        sb.append("# No Running Launches\n\n"); //$NON-NLS-1$
        sb.append("**Result:** not_found\n"); //$NON-NLS-1$
        sb.append("**Scope:** ").append(formatScope(configName, projectName, applicationId, all)) //$NON-NLS-1$
            .append('\n');
        if (!includeAttach)
        {
            sb.append("**includeAttach:** false\n"); //$NON-NLS-1$
        }
        sb.append('\n');
        // Keep the canonical sentinel "No live EDT launch matched the request" CONTIGUOUS —
        // callers (and the upstream e2e suite) match it as a substring; the stale-entry
        // clarification lives in the trailing parenthetical instead of splitting the phrase.
        sb.append("No live EDT launch matched the request " //$NON-NLS-1$
            + "(no lingering already-terminated entries matched either). " //$NON-NLS-1$
            + "Use `list_configurations` to see what is currently running " //$NON-NLS-1$
            + "(look for entries with `running: true`)."); //$NON-NLS-1$
        return sb.toString();
    }

    static String renderResults(List<TerminationResult> results, String configName,
            String projectName, String applicationId, boolean all, boolean includeAttach)
    {
        Counts counts = countResults(results);
        int terminated = counts.terminated;
        int detached = counts.detached;
        int timedOut = counts.timedOut;
        int errors = counts.errors;
        int alreadyTerminated = counts.alreadyTerminated;
        int removed = counts.removed;
        int staleCleaned = counts.staleCleaned;

        int notReached = counts.notReached;
        boolean hasIssues = timedOut > 0 || errors > 0 || notReached > 0;
        StringBuilder sb = new StringBuilder();
        if (results.size() == 1 && !hasIssues)
        {
            renderSingle(sb, results.get(0));
        }
        else
        {
            sb.append("# Launches Terminated"); //$NON-NLS-1$
            if (hasIssues)
            {
                sb.append(" (with issues)"); //$NON-NLS-1$
            }
            sb.append("\n\n"); //$NON-NLS-1$
            sb.append("**Total:** ").append(results.size()) //$NON-NLS-1$
                .append(" (terminated: ").append(terminated) //$NON-NLS-1$
                .append(", detached: ").append(detached) //$NON-NLS-1$
                .append(", timeout: ").append(timedOut) //$NON-NLS-1$
                .append(", already_terminated: ").append(alreadyTerminated) //$NON-NLS-1$
                .append(", errors: ").append(errors) //$NON-NLS-1$
                .append(notReached > 0 ? ", not_reached: " + notReached : "").append(")\n"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            sb.append("**Removed from registry:** ").append(removed).append('\n'); //$NON-NLS-1$
            if (alreadyTerminated > 0)
            {
                sb.append("**Stale already-terminated launches cleaned:** ") //$NON-NLS-1$
                    .append(staleCleaned).append('\n');
            }
            sb.append("**Scope:** ").append(formatScope(configName, projectName, applicationId, all)) //$NON-NLS-1$
                .append('\n');
            if (!includeAttach)
            {
                sb.append("**includeAttach:** false\n"); //$NON-NLS-1$
            }

            appendSection(sb, "## Terminated", results, //$NON-NLS-1$
                r -> R_TERMINATED.equals(r.code) || R_FORCE_TERMINATED.equals(r.code), false);
            appendSection(sb, "## Detached (Attach configurations)", results, //$NON-NLS-1$
                r -> R_DETACHED.equals(r.code), true);
            appendSection(sb, "## Already Terminated", results, //$NON-NLS-1$
                r -> R_ALREADY_TERMINATED.equals(r.code), false);
            appendIssueSection(sb, "## Still Starting (not terminated)", results, R_STILL_STARTING); //$NON-NLS-1$
            appendIssueSection(sb, "## Timed Out", results, R_TIMEOUT); //$NON-NLS-1$
            appendIssueSection(sb, "## Errors", results, R_ERROR); //$NON-NLS-1$
            appendIssueSection(sb, "## Not Reached (still running)", results, R_NOT_REACHED); //$NON-NLS-1$
        }
        if (notReached > 0)
        {
            sb.append("\n> The call's total bound was reached: launches under Not Reached are still running, and " //$NON-NLS-1$
                + "nothing was sent to them. Repeating the same call is safe - it acts only on launches still " //$NON-NLS-1$
                + "live and cleans up ones already terminated.\n"); //$NON-NLS-1$
        }

        if (detached > 0)
        {
            sb.append("\n> Attach configurations only disconnect the debugger — " //$NON-NLS-1$
                + "the 1C server (ragent/rphost) keeps running. " //$NON-NLS-1$
                + "Pass `includeAttach=false` to skip Attach launches entirely.\n"); //$NON-NLS-1$
        }
        sb.append("\n> Only launches started from this EDT instance are affected. " //$NON-NLS-1$
            + "Externally launched 1C clients are not touched by this tool.\n"); //$NON-NLS-1$
        return sb.toString();
    }

    /** Aggregated per-outcome tallies for a batch of {@link TerminationResult}s. */
    private static final class Counts
    {
        int terminated;
        int detached;
        int timedOut;
        int errors;
        int alreadyTerminated;
        int removed;
        int staleCleaned;
        int notReached;
    }

    private static Counts countResults(List<TerminationResult> results)
    {
        Counts c = new Counts();
        for (TerminationResult r : results)
        {
            if (r.removed)
            {
                c.removed++;
            }
            switch (r.code)
            {
                case R_TERMINATED:
                case R_FORCE_TERMINATED:
                    c.terminated++;
                    break;
                case R_DETACHED:
                    c.detached++;
                    break;
                case R_TIMEOUT:
                case R_STILL_STARTING:
                    c.timedOut++;
                    break;
                case R_ERROR:
                    c.errors++;
                    break;
                case R_NOT_REACHED:
                    c.notReached++;
                    break;
                case R_ALREADY_TERMINATED:
                    c.alreadyTerminated++;
                    // Stale entry (was already terminated, only lingered in the
                    // manager) that this call actually evicted — report these
                    // distinctly from real terminations.
                    if (r.removed)
                    {
                        c.staleCleaned++;
                    }
                    break;
                default:
                    break;
            }
        }
        return c;
    }

    private static void renderSingle(StringBuilder sb, TerminationResult r)
    {
        switch (r.code)
        {
            case R_TERMINATED:
            case R_FORCE_TERMINATED:
                sb.append("# Launch Terminated\n\n"); //$NON-NLS-1$
                break;
            case R_DETACHED:
                sb.append("# Launch Detached\n\n"); //$NON-NLS-1$
                break;
            case R_ALREADY_TERMINATED:
                sb.append("# Launch Already Terminated\n\n"); //$NON-NLS-1$
                break;
            case R_TIMEOUT:
                sb.append("# Launch Termination Timed Out\n\n"); //$NON-NLS-1$
                break;
            case R_STILL_STARTING:
                sb.append("# Launch Still Starting - Not Terminated\n\n"); //$NON-NLS-1$
                break;
            case R_ERROR:
                sb.append("# Launch Termination Failed\n\n"); //$NON-NLS-1$
                break;
            default:
                sb.append("# Launch Termination Result\n\n"); //$NON-NLS-1$
                break;
        }
        sb.append("**Result:** ").append(r.code).append('\n'); //$NON-NLS-1$
        sb.append("**Launch configuration:** ").append(r.configName).append('\n'); //$NON-NLS-1$
        if (r.projectName != null && !r.projectName.isEmpty())
        {
            sb.append("**Project:** ").append(r.projectName).append('\n'); //$NON-NLS-1$
        }
        if (r.applicationId != null && !r.applicationId.isEmpty())
        {
            sb.append("**Application ID:** ").append(r.applicationId).append('\n'); //$NON-NLS-1$
        }
        if (r.mode != null && !r.mode.isEmpty())
        {
            sb.append("**Mode:** ").append(r.mode).append('\n'); //$NON-NLS-1$
        }
        sb.append("**Attach:** ").append(r.attach ? "Yes" : "No").append('\n'); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        sb.append("**Removed from registry:** ").append(r.removed ? "Yes" : "No").append('\n'); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        sb.append("**Duration:** ").append(r.durationMs).append(" ms\n"); //$NON-NLS-1$ //$NON-NLS-2$
        if (r.note != null && !r.note.isEmpty())
        {
            sb.append("**Note:** ").append(r.note).append('\n'); //$NON-NLS-1$
        }
    }

    private static void appendSection(StringBuilder sb, String heading,
            List<TerminationResult> results, java.util.function.Predicate<TerminationResult> filter,
            boolean attachSection)
    {
        List<TerminationResult> matching = new ArrayList<>();
        for (TerminationResult r : results)
        {
            if (filter.test(r))
            {
                matching.add(r);
            }
        }
        if (matching.isEmpty())
        {
            return;
        }
        sb.append('\n').append(heading).append("\n\n"); //$NON-NLS-1$
        if (attachSection)
        {
            sb.append("| Configuration | Project | Debug Server URL | Infobase Alias | Duration |\n"); //$NON-NLS-1$
            sb.append("|---|---|---|---|---|\n"); //$NON-NLS-1$
            for (TerminationResult r : matching)
            {
                sb.append("| ").append(MarkdownUtils.escapeForTable(r.configName)) //$NON-NLS-1$
                    .append(" | ").append(MarkdownUtils.escapeForTable(r.projectName)) //$NON-NLS-1$
                    .append(" | ").append(MarkdownUtils.escapeForTable(r.debugServerUrl)) //$NON-NLS-1$
                    .append(" | ").append(MarkdownUtils.escapeForTable(r.infobaseAlias)) //$NON-NLS-1$
                    .append(" | ").append(r.durationMs).append(" ms |\n"); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        else
        {
            sb.append("| Configuration | Project | Application ID | Mode | Result | Duration |\n"); //$NON-NLS-1$
            sb.append("|---|---|---|---|---|---|\n"); //$NON-NLS-1$
            for (TerminationResult r : matching)
            {
                sb.append("| ").append(MarkdownUtils.escapeForTable(r.configName)) //$NON-NLS-1$
                    .append(" | ").append(MarkdownUtils.escapeForTable(r.projectName)) //$NON-NLS-1$
                    .append(" | ").append(MarkdownUtils.escapeForTable(r.applicationId)) //$NON-NLS-1$
                    .append(" | ").append(MarkdownUtils.escapeForTable(r.mode)) //$NON-NLS-1$
                    .append(" | ").append(r.code) //$NON-NLS-1$
                    .append(" | ").append(r.durationMs).append(" ms |\n"); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
    }

    private static void appendIssueSection(StringBuilder sb, String heading,
            List<TerminationResult> results, String code)
    {
        List<TerminationResult> matching = new ArrayList<>();
        for (TerminationResult r : results)
        {
            if (code.equals(r.code))
            {
                matching.add(r);
            }
        }
        if (matching.isEmpty())
        {
            return;
        }
        sb.append('\n').append(heading).append("\n\n"); //$NON-NLS-1$
        sb.append("| Configuration | Project | Application ID | Attach | Note |\n"); //$NON-NLS-1$
        sb.append("|---|---|---|---|---|\n"); //$NON-NLS-1$
        for (TerminationResult r : matching)
        {
            sb.append("| ").append(MarkdownUtils.escapeForTable(r.configName)) //$NON-NLS-1$
                .append(" | ").append(MarkdownUtils.escapeForTable(r.projectName)) //$NON-NLS-1$
                .append(" | ").append(MarkdownUtils.escapeForTable(r.applicationId)) //$NON-NLS-1$
                .append(" | ").append(r.attach ? "Yes" : "No") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                .append(" | ").append(MarkdownUtils.escapeForTable(r.note)).append(" |\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    private static String formatScope(String configName, String projectName, String applicationId,
            boolean all)
    {
        if (configName != null && !configName.isEmpty())
        {
            return "launchConfigurationName=" + configName; //$NON-NLS-1$
        }
        if (all)
        {
            return projectName != null && !projectName.isEmpty()
                ? "all live launches of project=" + projectName //$NON-NLS-1$
                : "all live EDT launches"; //$NON-NLS-1$
        }
        return describeProjectScope(projectName, applicationId);
    }

    private static String describeProjectScope(String projectName, String applicationId)
    {
        StringBuilder sb = new StringBuilder();
        if (projectName != null && !projectName.isEmpty())
        {
            sb.append("project=").append(projectName); //$NON-NLS-1$
        }
        if (applicationId != null && !applicationId.isEmpty())
        {
            if (sb.length() > 0)
            {
                sb.append(", "); //$NON-NLS-1$
            }
            sb.append("applicationId=").append(applicationId); //$NON-NLS-1$
        }
        return sb.length() > 0 ? sb.toString() : "<empty>"; //$NON-NLS-1$
    }

    /**
     * Captured snapshot of a launch's identity at termination time, plus the
     * outcome of the termination attempt. Built eagerly so the rendering code
     * can read the values after the underlying {@link ILaunch} is gone.
     */
    static final class TerminationResult
    {
        final String configName;
        final String projectName;
        final String applicationId;
        final boolean attach;
        final String mode;
        final String debugServerUrl;
        final String infobaseAlias;
        String code;
        String note;
        long durationMs;
        /** True once the launch has been evicted from {@link ILaunchManager}. */
        boolean removed;

        TerminationResult(ILaunch launch)
        {
            ILaunchConfiguration cfg = launch.getLaunchConfiguration();
            this.configName = cfg != null ? cfg.getName() : "<unknown>"; //$NON-NLS-1$
            this.projectName = cfg != null
                ? LaunchConfigUtils.readAttribute(cfg, LaunchConfigUtils.ATTR_PROJECT_NAME, "") //$NON-NLS-1$
                : ""; //$NON-NLS-1$
            this.applicationId = LaunchConfigUtils.getApplicationIdFor(launch);
            this.attach = LaunchConfigUtils.isAttachConfig(cfg);
            this.mode = launch.getLaunchMode();
            this.debugServerUrl = cfg != null
                ? LaunchConfigUtils.readAttribute(cfg, LaunchConfigUtils.ATTR_DEBUG_SERVER_URL, "") //$NON-NLS-1$
                : ""; //$NON-NLS-1$
            this.infobaseAlias = cfg != null
                ? LaunchConfigUtils.readAttribute(cfg, LaunchConfigUtils.ATTR_DEBUG_INFOBASE_ALIAS, "") //$NON-NLS-1$
                : ""; //$NON-NLS-1$
        }
    }
}
