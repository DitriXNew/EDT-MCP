// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.impl;

import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.Path;

import com._1c.g5.v8.dt.core.platform.IConfigurationProject;
import com._1c.g5.v8.dt.core.platform.IExtensionProject;
import com._1c.g5.v8.dt.core.platform.IV8Project;
import com.ditrix.edt.mcp.server.Activator;
import com.ditrix.edt.mcp.server.HostKind;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.utils.AdoptedBasePairs;
import com.ditrix.edt.mcp.server.utils.ApplicationSupport;
import com.ditrix.edt.mcp.server.utils.ApplicationUpdateJobs;
import com.ditrix.edt.mcp.server.utils.BmModelResolver;
import com.ditrix.edt.mcp.server.utils.BoundedJob;
import com.ditrix.edt.mcp.server.utils.BuildUtils;
import com.ditrix.edt.mcp.server.utils.ExtensionOriginUtils;
import com.ditrix.edt.mcp.server.utils.LifecycleWaiter;
import com.ditrix.edt.mcp.server.utils.LifecycleWaiter.ProjectRestartWaiter;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.utils.ProjectImportValidation;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker;
import com.ditrix.edt.mcp.server.utils.RestartJobFailureSignal;
import com.ditrix.edt.mcp.server.utils.UnsavedModelContexts;
import com.ditrix.edt.mcp.server.utils.WorkspacePaths;
import com.e1c.g5.dt.applications.IApplication;

/**
 * Changes the base configuration project of an existing extension, as EDT's project editor does: one
 * {@code IDependentProjectManager.setParent} call. EDT rewrites {@code DT-INF/PROJECT.PMF} and restarts the
 * extension; adopted objects, their UUIDs and the applications stay as they are.
 *
 * <p>Two phases: a bare call previews (nothing changes), {@code confirm=true} applies. The change is reversible
 * by the same call with the old base, and EDT rewrites no extension file, so there is no destructive consent
 * gate. The core ({@link #run}) works against the {@link Platform} seam so every refusal and outcome is unit
 * tested without EDT.
 */
public class SetExtensionBaseProjectTool implements IMcpTool
{
    public static final String NAME = "set_extension_base_project"; //$NON-NLS-1$

    static final String KEY_BASE_PROJECT_NAME = "baseProjectName"; //$NON-NLS-1$
    static final String KEY_CONFIRM = "confirm"; //$NON-NLS-1$

    /** Budget of the {@code setParent} call itself (it returns once the manifest is saved). */
    static final long SET_PARENT_TIMEOUT_MS = 60_000L;

    /** Budget of the restart that follows, shared by every wait of one call (as {@code clean_project}). */
    static final long RESTART_BUDGET_MS = 3L * 60 * 1000;

    /** How long no restart job may appear before the restart counts as over (a follow-up one is scheduled late). */
    static final long RESTART_QUIET_MS = 1_500L;

    /** Deadline of one application listing. */
    static final long APPLICATIONS_TIMEOUT_MS = 10_000L;

    /** Discovery suffix of a missing or unknown base project name. */
    static final String BASE_DISCOVERY_HINT = ". Use list_projects to see the available configuration projects."; //$NON-NLS-1$

    private static final Path MANIFEST_PATH = new Path("DT-INF/PROJECT.PMF"); //$NON-NLS-1$
    private static final String PENDING = "pending"; //$NON-NLS-1$
    private static final String NOTHING_CHANGED = " Nothing was changed."; //$NON-NLS-1$

    private static final Map<String, ReentrantLock> LOCKS = new ConcurrentHashMap<>();

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Change the base configuration project of an existing extension project, as EDT's project editor " //$NON-NLS-1$
            + "does: EDT rewrites DT-INF/PROJECT.PMF and restarts the extension. Call once WITHOUT confirm to " //$NON-NLS-1$
            + "preview (adopted objects with no counterpart in the new base, which applications update_database " //$NON-NLS-1$
            + "would then target), then again with confirm=true to apply. Nothing is adopted, removed or " //$NON-NLS-1$
            + "re-linked. Full parameters and examples: call get_tool_guide('set_extension_base_project')."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .stringProperty(McpKeys.PROJECT_NAME, "Extension project whose base project changes.", true) //$NON-NLS-1$
            .stringProperty(KEY_BASE_PROJECT_NAME, "Open configuration project that becomes the base.", true) //$NON-NLS-1$
            .booleanProperty(KEY_CONFIRM, "true = apply; default false = preview only (no change).") //$NON-NLS-1$
            .build();
    }

    @Override
    public String getOutputSchema()
    {
        return JsonSchemaBuilder.object()
            .booleanProperty("success", "Whether the operation succeeded", true) //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty(McpKeys.ACTION, "'preview' (nothing changed), 'changed' or 'unchanged'.") //$NON-NLS-1$
            .booleanProperty("confirmationRequired", "true on a preview; absent otherwise.") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty(McpKeys.PROJECT, "The extension project.") //$NON-NLS-1$
            .stringProperty("previousBase", "The base project before the change (from the manifest when EDT cannot resolve it).") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("baseProject", "The requested (preview) or new base project.") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("manifestBase", "Base-Project read from DT-INF/PROJECT.PMF after the call.") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("restart", "'completed' or 'pending' (still restarting; do not call again); only when changed.") //$NON-NLS-1$ //$NON-NLS-2$
            .booleanProperty("keepMappingByIds", "The extension root's keepMappingToExtendedConfigurationObjectsByIDs.") //$NON-NLS-1$ //$NON-NLS-2$
            .objectProperty("adopted", //$NON-NLS-1$
                "Adopted objects against the base: total, linked, matchedByName, uuidDiffers, missing, rows[{fqn,pair}], " //$NON-NLS-1$
                + "truncated; or unavailable (reason) instead of the counts.") //$NON-NLS-1$
            .objectProperty("applications", //$NON-NLS-1$
                "before/after: {owner, ids[]} of the applications update_database would target, or unavailable (reason).") //$NON-NLS-1$
            .stringArrayProperty("warnings", "Consequences to check; only the applicable ones.") //$NON-NLS-1$ //$NON-NLS-2$
            .stringArrayProperty("next", "Suggested follow-up calls.") //$NON-NLS-1$ //$NON-NLS-2$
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
        String missing = JsonUtils.requireArgument(params, McpKeys.PROJECT_NAME);
        if (missing == null)
        {
            missing = JsonUtils.requireArgument(params, KEY_BASE_PROJECT_NAME, BASE_DISCOVERY_HINT);
        }
        if (missing != null)
        {
            return missing;
        }
        Request request = new Request(JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME).trim(),
            JsonUtils.extractStringArgument(params, KEY_BASE_PROJECT_NAME).trim(),
            JsonUtils.extractBooleanArgument(params, KEY_CONFIRM, false), RESTART_BUDGET_MS);
        return run(request, new EdtPlatform());
    }

    // ------------------------------------------------------------------ seam

    /** One call. */
    record Request(String projectName, String baseProjectName, boolean confirm, long restartBudgetMs)
    {
    }

    /** What an application listing found. {@code unavailable} (a reason) replaces the ids when it did not conclude. */
    record AppsView(String owner, List<String> ids, String unavailable)
    {
        static AppsView unavailable(String reason)
        {
            return new AppsView(null, List.of(), reason);
        }
    }

    /**
     * The reservation of the update admission: held when both {@code runningJob} and {@code heldBy} are null.
     * {@code release} may be null.
     */
    record UpdateGate(String runningJob, String heldBy, Runnable release) implements AutoCloseable
    {
        @Override
        public void close()
        {
            if (release != null)
            {
                release.run();
            }
        }
    }

    /** How a bounded {@code setParent} call ended. */
    record JobOutcome(BoundedJob.Outcome outcome, String failure)
    {
        boolean succeeded()
        {
            return outcome == BoundedJob.Outcome.COMPLETED && failure == null;
        }
    }

    /** The waits of one restart; prepared BEFORE the change so no event is missed. */
    interface Restart extends AutoCloseable
    {
        /** Waits for STOPPED then STARTED of the extension's context within the time left. */
        boolean awaitRestart(long timeoutMs);

        /**
         * Waits until no restart job of the extension has been pending for a quiet period (a second restart caused
         * by the manifest delta may be scheduled shortly after the first one ends).
         */
        boolean awaitRestartJobs(long timeoutMs);

        boolean hasFailed();

        String failure();

        @Override
        void close();
    }

    /** Everything the tool asks EDT. Production: {@link EdtPlatform}. */
    interface Platform
    {
        /** Refusal when EDT's project services are not available, else null. */
        String servicesRefusal();

        /** Refusal when the project is missing, closed or not an extension, else null. */
        String extensionRefusal(String project);

        /** Refusal when the base is missing, closed, not loaded or not a configuration, else null. */
        String baseRefusal(String base);

        /** The base EDT resolves for the extension, or null. */
        String runtimeBase(String extension);

        /** The Base-Project declared in DT-INF/PROJECT.PMF, or null. */
        String declaredBase(String extension);

        /**
         * The bytes of DT-INF/PROJECT.PMF as they are on disk now, or null when the file cannot be read (the
         * manifest is then reported as possibly changed).
         */
        byte[] manifestBytes(String extension);

        /** Refusal when the extension or the new base is not ready, else null. */
        String notReadyRefusal(String extension, String base);

        /** The id of a live update_database job on any of the projects, or null. */
        String runningUpdateJob(Collection<String> projects);

        /**
         * Reserves the update_database admission of the projects until the gate is closed, atomically with the
         * check for a live update job (a snapshot is not enough: an update admitted right after it would publish
         * while the base changes). The default only snapshots; production reserves for real.
         */
        default UpdateGate reserveUpdates(Collection<String> projects, String holder)
        {
            String job = runningUpdateJob(projects);
            return new UpdateGate(job, null, null);
        }

        /** Refusal when the extension has unsaved editor changes (or this could not be checked), else null. */
        String unsavedRefusal(String extension);

        /** The adopted objects of the extension against the base; throws when they cannot be read. */
        AdoptedBasePairs.Report adoptedReport(String extension, String base) throws Exception; // NOSONAR

        /** The applications of the project; with {@code inheriting}, those of its base when it has none. */
        AppsView applications(String project, boolean inheriting);

        /** Registers the failure signal and restart waiter BEFORE the change; null when EDT cannot provide them. */
        Restart prepareRestart(String extension);

        /** Runs {@code setParent(extension, base)} in a bounded job. */
        JobOutcome setParent(String extension, String base, long timeoutMs);

        boolean isStarted(String extension);

        boolean awaitDerivedData(String extension, long timeoutMs);
    }

    // ------------------------------------------------------------------ core

    /** The state both phases decide on. */
    private record State(String runtimeBase, String declaredBase, boolean unchanged, List<String> warnings)
    {
        /** The base the extension has now: what EDT resolves, else what the manifest declares. */
        String previousBase()
        {
            return runtimeBase != null ? runtimeBase : declaredBase;
        }
    }

    /** Either a refusal (error JSON) or the state. */
    private record Checked(String refusal, State state)
    {
    }

    static String run(Request request, Platform platform)
    {
        ReentrantLock lock = null;
        try
        {
            String services = platform.servicesRefusal();
            if (services != null)
            {
                return refuse(services);
            }
            if (request.confirm())
            {
                lock = LOCKS.computeIfAbsent(request.projectName(), key -> new ReentrantLock());
                if (!lock.tryLock())
                {
                    lock = null;
                    return refuse("Another " + NAME + " call is changing '" + request.projectName() //$NON-NLS-1$ //$NON-NLS-2$
                        + "'; retry after it ends."); //$NON-NLS-1$
                }
            }
            Checked checked = check(request, platform);
            if (checked.refusal() != null)
            {
                return checked.refusal();
            }
            State state = checked.state();
            if (state.unchanged())
            {
                return unchangedAnswer(request, state, platform);
            }
            if (!request.confirm())
            {
                return previewAnswer(request, state, platform);
            }
            return apply(request, state, platform);
        }
        catch (RuntimeException e)
        {
            Activator.logError("Error in " + NAME, e); //$NON-NLS-1$
            return ToolResult.error("Could not change the base project of '" + request.projectName() + "': " //$NON-NLS-1$ //$NON-NLS-2$
                + PlatformFailures.describe(e)).toJson();
        }
        finally
        {
            if (lock != null)
            {
                lock.unlock();
            }
        }
    }

    /** The refusal for a base project that does not exist (the generic "Project not found" does not say which). */
    static String baseNotFoundMessage(String base)
    {
        return "Base project '" + base + "' not found" + BASE_DISCOVERY_HINT; //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static String refuse(String message)
    {
        return ToolResult.error(message.endsWith(NOTHING_CHANGED.trim()) ? message : message + NOTHING_CHANGED)
            .toJson();
    }

    /** Refusals R2-R10: everything that can be decided before a change. */
    private static Checked check(Request request, Platform platform)
    {
        String extension = request.projectName();
        String base = request.baseProjectName();
        String refusal = platform.extensionRefusal(extension);
        if (refusal == null)
        {
            refusal = platform.baseRefusal(base);
        }
        if (refusal != null)
        {
            return new Checked(refuse(refusal), null);
        }
        String runtime = platform.runtimeBase(extension);
        String declared = platform.declaredBase(extension);
        boolean runtimeIsNew = base.equals(runtime);
        boolean declaredIsNew = base.equals(declared);
        if (runtimeIsNew && declaredIsNew)
        {
            return new Checked(null, new State(runtime, declared, true, List.of()));
        }
        if ((runtime != null && !runtime.equals(declared)) || (declaredIsNew && !runtimeIsNew))
        {
            return new Checked(refuse("EDT has not applied the base named in DT-INF/PROJECT.PMF ('" //$NON-NLS-1$
                + (declared == null ? "none" : declared) + "'; EDT resolves '" //$NON-NLS-1$ //$NON-NLS-2$
                + (runtime == null ? "none" : runtime) + "'). Wait for list_projects to show '" + extension //$NON-NLS-1$ //$NON-NLS-2$
                + "' ready, or run clean_project on it."), null); //$NON-NLS-1$
        }
        List<String> warnings = new ArrayList<>();
        if (runtime == null && declared != null)
        {
            warnings.add("The current base project '" + declared + "' (from DT-INF/PROJECT.PMF) is not available in " //$NON-NLS-1$ //$NON-NLS-2$
                + "EDT (missing, closed or not loaded), so the extension was working without a base."); //$NON-NLS-1$
        }
        refusal = platform.notReadyRefusal(extension, base);
        if (refusal == null)
        {
            String previous = runtime != null ? runtime : declared;
            String job = platform.runningUpdateJob(involvedProjects(extension, base, previous));
            if (job != null)
            {
                refusal = runningJobRefusal(job, extension);
            }
        }
        if (refusal == null)
        {
            refusal = platform.unsavedRefusal(extension);
        }
        if (refusal != null)
        {
            return new Checked(refuse(refusal), null);
        }
        return new Checked(null, new State(runtime, declared, false, warnings));
    }

    private static String runningJobRefusal(String job, String extension)
    {
        return "update_database job '" + job + "' is running for '" + extension + "' or its base " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + "project; a base change restarts the extension under it. Wait for it (get_job_status) and retry."; //$NON-NLS-1$
    }

    /** The projects an update_database call may be keyed by: the extension, the new base and the old base. */
    private static Set<String> involvedProjects(String extension, String base, String previous)
    {
        Set<String> involved = new LinkedHashSet<>();
        involved.add(extension);
        involved.add(base);
        if (previous != null)
        {
            involved.add(previous);
        }
        return involved;
    }

    // -------------------------------------------------------------- answers

    private static String unchangedAnswer(Request request, State state, Platform platform)
    {
        ToolResult result = ToolResult.success().put(McpKeys.ACTION, "unchanged") //$NON-NLS-1$
            .put(McpKeys.PROJECT, request.projectName())
            .put("previousBase", request.baseProjectName()) //$NON-NLS-1$
            .put("baseProject", request.baseProjectName()) //$NON-NLS-1$
            .put("manifestBase", state.declaredBase()); //$NON-NLS-1$
        AdoptedView adopted = readAdopted(request, platform);
        putAdopted(result, adopted);
        AppsView apps = platform.applications(request.projectName(), true);
        Map<String, Object> applications = new LinkedHashMap<>();
        applications.put("before", appsJson(apps)); //$NON-NLS-1$
        applications.put("after", appsJson(apps)); //$NON-NLS-1$
        result.put("applications", applications); //$NON-NLS-1$
        List<String> warnings = adoptedWarnings(adopted, request, true);
        result.put("warnings", warnings); //$NON-NLS-1$
        result.put("next", nextSteps(request, adopted)); //$NON-NLS-1$
        result.put(McpKeys.MESSAGE, "'" + request.projectName() + "' already has '" + request.baseProjectName() //$NON-NLS-1$ //$NON-NLS-2$
            + "' as its base project (EDT and DT-INF/PROJECT.PMF agree); nothing was changed."); //$NON-NLS-1$
        return result.toJson();
    }

    private static String previewAnswer(Request request, State state, Platform platform)
    {
        String extension = request.projectName();
        String previous = state.previousBase();
        AdoptedView adopted = readAdopted(request, platform);
        AppsView before = platform.applications(extension, true);
        AppsView after = forecastApplications(extension, before, platform, request.baseProjectName());
        ToolResult result = ToolResult.success().put(McpKeys.ACTION, "preview") //$NON-NLS-1$
            .put("confirmationRequired", true) //$NON-NLS-1$
            .put(McpKeys.PROJECT, extension)
            .put("previousBase", previous) //$NON-NLS-1$
            .put("baseProject", request.baseProjectName()); //$NON-NLS-1$
        putAdopted(result, adopted);
        Map<String, Object> applications = new LinkedHashMap<>();
        applications.put("before", appsJson(before)); //$NON-NLS-1$
        applications.put("after", appsJson(after)); //$NON-NLS-1$
        result.put("applications", applications); //$NON-NLS-1$
        List<String> warnings = new ArrayList<>(state.warnings());
        warnings.addAll(adoptedWarnings(adopted, request, false));
        warnings.addAll(applicationWarnings(extension, before, after, false));
        result.put("warnings", warnings); //$NON-NLS-1$
        result.put("next", List.of("Call " + NAME + " again with the same arguments and confirm=true to apply.")); //$NON-NLS-1$ //$NON-NLS-2$
        result.put(McpKeys.MESSAGE, "PREVIEW: '" + extension + "' would change its base project from '" //$NON-NLS-1$ //$NON-NLS-2$
            + (previous == null ? "none" : previous) + "' to '" + request.baseProjectName() //$NON-NLS-1$ //$NON-NLS-2$
            + "'. EDT would rewrite DT-INF/PROJECT.PMF and restart the extension. Re-call with confirm=true to apply."); //$NON-NLS-1$
        return result.toJson();
    }

    /** The adopted-object report, or why it is not available; a failed report never fails the call. */
    private record AdoptedView(AdoptedBasePairs.Report report, String unavailable)
    {
    }

    private static AdoptedView readAdopted(Request request, Platform platform)
    {
        try
        {
            return new AdoptedView(platform.adoptedReport(request.projectName(), request.baseProjectName()), null);
        }
        catch (Exception e) // NOSONAR the report is best effort
        {
            Activator.logWarning(NAME + ": could not read the adopted objects of '" + request.projectName() //$NON-NLS-1$
                + "': " + e); //$NON-NLS-1$
            String reason = PlatformFailures.describe(e);
            return new AdoptedView(null, reason == null || reason.isBlank() ? e.getClass().getSimpleName() : reason);
        }
    }

    private static void putAdopted(ToolResult result, AdoptedView adopted)
    {
        Map<String, Object> json = new LinkedHashMap<>();
        if (adopted.report() == null)
        {
            json.put("unavailable", adopted.unavailable()); //$NON-NLS-1$
        }
        else
        {
            AdoptedBasePairs.Report report = adopted.report();
            json.put("total", report.total()); //$NON-NLS-1$
            json.put("linked", report.linked()); //$NON-NLS-1$
            json.put("matchedByName", report.matchedByName()); //$NON-NLS-1$
            json.put("uuidDiffers", report.uuidDiffers()); //$NON-NLS-1$
            json.put("missing", report.missing()); //$NON-NLS-1$
            List<Map<String, Object>> rows = new ArrayList<>();
            for (AdoptedBasePairs.Row row : report.rows())
            {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("fqn", row.fqn()); //$NON-NLS-1$
                item.put("pair", row.pair().label()); //$NON-NLS-1$
                rows.add(item);
            }
            json.put("rows", rows); //$NON-NLS-1$
            json.put("truncated", report.truncated()); //$NON-NLS-1$
            result.put("keepMappingByIds", report.keepMappingByIds()); //$NON-NLS-1$
        }
        result.put("adopted", json); //$NON-NLS-1$
    }

    private static Map<String, Object> appsJson(AppsView apps)
    {
        Map<String, Object> json = new LinkedHashMap<>();
        if (apps.unavailable() != null)
        {
            json.put("unavailable", apps.unavailable()); //$NON-NLS-1$
        }
        else
        {
            json.put("owner", apps.owner()); //$NON-NLS-1$
            json.put("ids", apps.ids()); //$NON-NLS-1$
        }
        return json;
    }

    /** A forecast: the extension's own applications when it has any, else those of the new base. */
    private static AppsView forecastApplications(String extension, AppsView before, Platform platform, String base)
    {
        if (before.unavailable() != null)
        {
            return before;
        }
        if (extension.equals(before.owner()) && !before.ids().isEmpty())
        {
            return before;
        }
        AppsView ofBase = platform.applications(base, false);
        if (ofBase.unavailable() != null)
        {
            return ofBase;
        }
        return ofBase.ids().isEmpty() ? new AppsView(extension, List.of(), null) : ofBase;
    }

    private static List<String> adoptedWarnings(AdoptedView adopted, Request request, boolean unchanged)
    {
        List<String> warnings = new ArrayList<>();
        if (adopted.report() == null)
        {
            return warnings;
        }
        AdoptedBasePairs.Report report = adopted.report();
        String base = request.baseProjectName();
        String extension = request.projectName();
        if (report.missing() > 0)
        {
            warnings.add(report.missing() + " adopted object(s) have no same-named object in '" + base //$NON-NLS-1$
                + "'. EDT keeps them as they are and reports md-ext-legacy-* errors for them (get_project_errors on '" //$NON-NLS-1$
                + extension + "'); delete them with delete_metadata, or add the counterpart to the base."); //$NON-NLS-1$
        }
        if (report.uuidDiffers() > 0)
        {
            String tail = report.keepMappingByIds()
                ? " The extension keeps the mapping by IDs, so the platform refuses to apply it while they differ: " //$NON-NLS-1$
                    + "modify_metadata {name:\"extendedConfigurationObject\", state:\"Checked\"} re-links an object " //$NON-NLS-1$
                    + "to the base object, state:\"None\" turns the link off, or set " //$NON-NLS-1$
                    + "keepMappingToExtendedConfigurationObjectsByIDs=false on the root." //$NON-NLS-1$
                : " Their link points at another UUID; modify_metadata {name:\"extendedConfigurationObject\", " //$NON-NLS-1$
                    + "state:\"Checked\"} re-links an object to the base object."; //$NON-NLS-1$
            warnings.add(report.uuidDiffers() + " adopted object(s) are linked to a UUID that differs from the " //$NON-NLS-1$
                + "same-named object of '" + base + "' (get_project_errors on '" + extension + "' shows " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "md-ext-legacy-check-extended-configuration-object)." + tail); //$NON-NLS-1$
        }
        return warnings;
    }

    private static List<String> applicationWarnings(String extension, AppsView before, AppsView after,
        boolean applied)
    {
        List<String> warnings = new ArrayList<>();
        if (before.unavailable() != null || after.unavailable() != null)
        {
            String reason = before.unavailable() != null ? before.unavailable() : after.unavailable();
            warnings.add("The applications could not be read (" + reason + "); call get_applications for '" //$NON-NLS-1$ //$NON-NLS-2$
                + extension + "' before update_database."); //$NON-NLS-1$
            return warnings;
        }
        String verb = applied ? "now targets" : "would target"; //$NON-NLS-1$ //$NON-NLS-2$
        if (!Objects.equals(before.owner(), after.owner()))
        {
            warnings.add("update_database for '" + extension + "' " + verb + " the applications of '" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + after.owner() + "' " + after.ids() + " (was '" + before.owner() + "': " + before.ids() //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "). Check get_applications before updating a database."); //$NON-NLS-1$
        }
        else if (extension.equals(after.owner()) && !after.ids().isEmpty())
        {
            warnings.add("'" + extension + "' keeps its own applications " + after.ids() //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "; this tool does not change them. Check which infobase they are bound to before " //$NON-NLS-1$
                + "update_database."); //$NON-NLS-1$
        }
        return warnings;
    }

    private static List<String> nextSteps(Request request, AdoptedView adopted)
    {
        List<String> next = new ArrayList<>();
        next.add("get_project_errors with projectName='" + request.projectName() //$NON-NLS-1$
            + "' to see how EDT validates the extension against the new base."); //$NON-NLS-1$
        AdoptedBasePairs.Report report = adopted.report();
        if (report != null && report.linked() + report.matchedByName() > 0)
        {
            next.add("get_metadata_details with controlledMismatches=true for the paired objects (linked or " //$NON-NLS-1$
                + "matched by name) to compare their properties with the new base."); //$NON-NLS-1$
        }
        return next;
    }

    // --------------------------------------------------------------- apply

    private static String apply(Request request, State state, Platform platform)
    {
        String extension = request.projectName();
        String base = request.baseProjectName();
        String previous = state.previousBase();
        AppsView before = platform.applications(extension, true);
        long deadline = System.nanoTime() + request.restartBudgetMs() * 1_000_000L;
        // Once setParent has completed the manifest change is known; an exception after that is not "unknown".
        boolean applied = false;
        try (Restart restart = platform.prepareRestart(extension))
        {
            if (restart == null)
            {
                return refuse("EDT project services are unavailable; retry once EDT has started."); //$NON-NLS-1$
            }
            byte[] manifestBefore;
            // The reservation spans the check for a live update job, setParent and a compensation: an
            // update_database admitted in between would publish while the base changes.
            try (UpdateGate gate = platform.reserveUpdates(involvedProjects(extension, base, previous),
                NAME + " for '" + extension + "'")) //$NON-NLS-1$ //$NON-NLS-2$
            {
                if (gate.runningJob() != null)
                {
                    return refuse(runningJobRefusal(gate.runningJob(), extension));
                }
                if (gate.heldBy() != null)
                {
                    return refuse("Another base change (" + gate.heldBy() + ") is in progress for '" + extension //$NON-NLS-1$ //$NON-NLS-2$
                        + "' or its base project; retry after it ends."); //$NON-NLS-1$
                }
                manifestBefore = platform.manifestBytes(extension);
                JobOutcome job = platform.setParent(extension, base, SET_PARENT_TIMEOUT_MS);
                String notApplied = interpretSetParent(job, extension, base, state, platform);
                if (notApplied != null)
                {
                    return notApplied;
                }
                applied = true;
            }
            return afterChange(request, state, before, previous, restart, deadline, platform, manifestBefore);
        }
        catch (RuntimeException e)
        {
            Activator.logError("Error in " + NAME, e); //$NON-NLS-1$
            if (applied)
            {
                return ToolResult.errorAfterMutation("The base project of '" + extension + "' was changed to '" //$NON-NLS-1$ //$NON-NLS-2$
                    + base + "', but a later step failed unexpectedly: " + PlatformFailures.describe(e) //$NON-NLS-1$
                    + ". Check list_projects and get_project_errors for '" + extension //$NON-NLS-1$
                    + "'; do not call " + NAME + " again until it is ready.").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
            }
            return ToolResult.errorWithUnknownMutationOutcome("The base project change of '" + extension //$NON-NLS-1$
                + "' failed unexpectedly: " + PlatformFailures.describe(e) + ". The change may still have been " //$NON-NLS-1$ //$NON-NLS-2$
                + "applied; check list_projects and DT-INF/PROJECT.PMF before calling again.").toJson(); //$NON-NLS-1$
        }
    }

    /** The error JSON when {@code setParent} did not end cleanly, or null when it did. */
    private static String interpretSetParent(JobOutcome job, String extension, String base, State state,
        Platform platform)
    {
        String checkAdvice = "; check list_projects and DT-INF/PROJECT.PMF of '" + extension //$NON-NLS-1$
            + "' before calling again."; //$NON-NLS-1$
        switch (job.outcome())
        {
        case COMPLETED:
            if (job.failure() == null)
            {
                return null;
            }
            return compensate(job, extension, base, state, platform);
        case TIMED_OUT_BEFORE_START:
            return ToolResult.error("The base project change of '" + extension + "' did not start within " //$NON-NLS-1$ //$NON-NLS-2$
                + SET_PARENT_TIMEOUT_MS / 1000 + " seconds (EDT's job scheduler is saturated), so nothing was " //$NON-NLS-1$
                + "changed. Retry when EDT is less busy.").toJson(); //$NON-NLS-1$
        case TIMED_OUT:
        case INTERRUPTED:
        case NOT_RUN:
        default:
            return ToolResult.errorWithUnknownMutationOutcome("The base project change of '" + extension //$NON-NLS-1$
                + "' ended without a verified result (" + job.outcome() + "); the change may still apply" //$NON-NLS-1$ //$NON-NLS-2$
                + checkAdvice).toJson();
        }
    }

    /** {@code setParent} raised: restore the old base unless nothing changed. */
    private static String compensate(JobOutcome job, String extension, String base, State state,
        Platform platform)
    {
        String runtimeNow = platform.runtimeBase(extension);
        String declaredNow = platform.declaredBase(extension);
        if (Objects.equals(runtimeNow, state.runtimeBase()) && Objects.equals(declaredNow, state.declaredBase()))
        {
            return ToolResult.error("EDT could not change the base project of '" + extension + "' to '" + base //$NON-NLS-1$ //$NON-NLS-2$
                + "': " + job.failure() + ". The base project is unchanged.").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
        }
        String old = state.previousBase();
        String advice = " Close and reopen '" + extension + "' in EDT, then check DT-INF/PROJECT.PMF."; //$NON-NLS-1$ //$NON-NLS-2$
        if (old == null || platform.baseRefusal(old) != null)
        {
            return ToolResult.errorWithUnknownMutationOutcome("EDT failed while changing the base project of '" //$NON-NLS-1$
                + extension + "' to '" + base + "' (" + job.failure() + ") and left it half-changed; the old base " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "is not available to restore." + advice).toJson(); //$NON-NLS-1$
        }
        JobOutcome back = platform.setParent(extension, old, SET_PARENT_TIMEOUT_MS);
        if (back.succeeded())
        {
            // A completed call is not proof: it can be a no-op on one representation. Read both back.
            String runtimeBack = platform.runtimeBase(extension);
            String declaredBack = platform.declaredBase(extension);
            if (!old.equals(runtimeBack) || !old.equals(declaredBack))
            {
                return ToolResult.errorWithUnknownMutationOutcome("EDT failed while changing the base project of '" //$NON-NLS-1$
                    + extension + "' to '" + base + "' (" + job.failure() + ") and restoring '" + old //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + "' could not be verified: DT-INF/PROJECT.PMF declares '" //$NON-NLS-1$
                    + (declaredBack == null ? "none" : declaredBack) + "', EDT resolves '" //$NON-NLS-1$ //$NON-NLS-2$
                    + (runtimeBack == null ? "none" : runtimeBack) + "'." + advice).toJson(); //$NON-NLS-1$
            }
            return ToolResult.errorAfterMutation("EDT failed while changing the base project of '" + extension //$NON-NLS-1$
                + "' to '" + base + "' (" + job.failure() + "); the base was restored to '" + old //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "' and the project restarts. Wait for list_projects to show '" + extension //$NON-NLS-1$
                + "' ready, then check it.").toJson(); //$NON-NLS-1$
        }
        return ToolResult.errorWithUnknownMutationOutcome("EDT failed while changing the base project of '" //$NON-NLS-1$
            + extension + "' to '" + base + "' (" + job.failure() + ") and restoring '" + old //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + "' failed as well (" + (back.failure() == null ? back.outcome() : back.failure()) + ")." + advice) //$NON-NLS-1$ //$NON-NLS-2$
            .toJson();
    }

    private static long remainingMs(long deadlineNanos)
    {
        return Math.max(0L, (deadlineNanos - System.nanoTime()) / 1_000_000L);
    }

    private static String afterChange(Request request, State state, AppsView before, String previous,
        Restart restart, long deadline, Platform platform, byte[] manifestBefore)
    {
        String extension = request.projectName();
        String base = request.baseProjectName();
        boolean restarted = restart.awaitRestart(remainingMs(deadline));
        // A manifest delta can schedule one more restart; drain it within the same allowance.
        boolean jobsDone = restart.awaitRestartJobs(remainingMs(deadline));
        boolean started = platform.isStarted(extension);
        boolean derived = started && platform.awaitDerivedData(extension, remainingMs(deadline));
        if (restart.hasFailed())
        {
            return ToolResult.errorAfterMutation("The base project of '" + extension + "' was changed to '" + base //$NON-NLS-1$ //$NON-NLS-2$
                + "', but EDT's restart of the project failed: " + restart.failure() + ". Run clean_project on '" //$NON-NLS-1$ //$NON-NLS-2$
                + extension + "' and check list_projects.").toJson(); //$NON-NLS-1$
        }
        String declared = platform.declaredBase(extension);
        boolean settled = restarted && jobsDone && started && derived;
        if (!base.equals(declared))
        {
            return readBackError(extension, base, declared, platform.runtimeBase(extension));
        }
        String runtime = platform.runtimeBase(extension);
        // Nothing is restarting any more (no restart job, context started) yet EDT still resolves another base:
        // no restart is left to apply the manifest, so this is a disagreement, not a pending restart.
        boolean idle = jobsDone && started;
        if ((settled || idle) && !base.equals(runtime))
        {
            return readBackError(extension, base, declared, runtime);
        }
        ToolResult result = ToolResult.success().put(McpKeys.ACTION, "changed") //$NON-NLS-1$
            .put(McpKeys.PROJECT, extension)
            .put("previousBase", previous) //$NON-NLS-1$
            .put("baseProject", base) //$NON-NLS-1$
            .put("manifestBase", declared) //$NON-NLS-1$
            .put("restart", settled ? "completed" : PENDING); //$NON-NLS-1$ //$NON-NLS-2$
        List<String> warnings = new ArrayList<>(state.warnings());
        if (settled)
        {
            AdoptedView adopted = readAdopted(request, platform);
            putAdopted(result, adopted);
            AppsView after = platform.applications(extension, true);
            Map<String, Object> applications = new LinkedHashMap<>();
            applications.put("before", appsJson(before)); //$NON-NLS-1$
            applications.put("after", appsJson(after)); //$NON-NLS-1$
            result.put("applications", applications); //$NON-NLS-1$
            warnings.addAll(adoptedWarnings(adopted, request, false));
            warnings.addAll(applicationWarnings(extension, before, after, true));
            result.put("next", nextSteps(request, adopted)); //$NON-NLS-1$
            result.put(McpKeys.MESSAGE, "The base project of '" + extension + "' is now '" + base + "'."); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        else
        {
            result.put("adopted", Map.of("unavailable", "the extension is still restarting")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            result.put("applications", Map.of("before", appsJson(before))); //$NON-NLS-1$ //$NON-NLS-2$
            result.put("next", List.of("list_projects until '" + extension + "' is ready, then get_project_errors " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "for it. Do not call " + NAME + " again.")); //$NON-NLS-1$ //$NON-NLS-2$
            result.put(McpKeys.MESSAGE, "The base project of '" + extension + "' is changed to '" + base //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "' but EDT is still restarting it: do not call again; wait until list_projects shows '" //$NON-NLS-1$
                + extension + "' ready."); //$NON-NLS-1$
        }
        byte[] manifestAfter = platform.manifestBytes(extension);
        // Only a real difference is worth a warning: moving back to the original base leaves the file as it was.
        if (manifestBefore == null || manifestAfter == null)
        {
            warnings.add("Could not verify whether DT-INF/PROJECT.PMF of '" + extension + "' changed on disk (it " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "could not be read); check the extension's version-control status."); //$NON-NLS-1$
        }
        else if (!Arrays.equals(manifestBefore, manifestAfter))
        {
            warnings.add("DT-INF/PROJECT.PMF of '" + extension + "' changed on disk; commit or revert it with the " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "extension."); //$NON-NLS-1$
        }
        result.put("warnings", warnings); //$NON-NLS-1$
        return result.toJson();
    }

    private static String readBackError(String extension, String base, String declared, String runtime)
    {
        return ToolResult.errorAfterMutation("EDT did not settle on the requested base project for '" + extension //$NON-NLS-1$
            + "': requested '" + base + "', DT-INF/PROJECT.PMF declares '" + (declared == null ? "none" : declared) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + "', EDT resolves '" + (runtime == null ? "none" : runtime) + "'. Check list_projects and " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + "get_project_errors; call " + NAME + " again to retry or to restore the old base.").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
    }

    // ----------------------------------------------------------- production

    /** The EDT-backed platform. */
    static final class EdtPlatform implements Platform
    {
        @Override
        public String servicesRefusal()
        {
            Activator activator = Activator.getDefault();
            if (activator == null || activator.getExtensionProjectManager() == null
                || activator.getV8ProjectManager() == null || activator.getDtProjectManager() == null
                || activator.getWorkspaceOrchestrator() == null || activator.getServicesOrchestrator() == null)
            {
                return "EDT project services are unavailable; retry once EDT has started."; //$NON-NLS-1$
            }
            return null;
        }

        @Override
        public String extensionRefusal(String project)
        {
            ProjectContext context = ProjectContext.of(project);
            if (!context.exists())
            {
                return ProjectContext.notFoundMessage(project);
            }
            if (!context.isOpen())
            {
                return "Project '" + project + "' is closed. Open it in EDT first."; //$NON-NLS-1$ //$NON-NLS-2$
            }
            IProject handle = context.project();
            if (ExtensionOriginUtils.isClassificationUnknown(handle))
            {
                return "Cannot classify '" + project + "' (EDT may still be loading it). Retry when list_projects " //$NON-NLS-1$ //$NON-NLS-2$
                    + "shows it ready."; //$NON-NLS-1$
            }
            if (ExtensionOriginUtils.isExternalObjectsProject(handle))
            {
                return "'" + project + "' is an external-objects project; this tool changes the base of extension " //$NON-NLS-1$ //$NON-NLS-2$
                    + "projects only."; //$NON-NLS-1$
            }
            IV8Project v8 = ExtensionOriginUtils.resolveV8Project(handle);
            if (v8 instanceof IExtensionProject)
            {
                return null;
            }
            if (v8 == null)
            {
                return "EDT has not loaded '" + project + "' yet; retry when list_projects shows it ready."; //$NON-NLS-1$ //$NON-NLS-2$
            }
            return "'" + project + "' is a configuration project; only an extension has a base project. Pass the " //$NON-NLS-1$ //$NON-NLS-2$
                + "extension (list_projects)."; //$NON-NLS-1$
        }

        @Override
        public String baseRefusal(String base)
        {
            if (WorkspacePaths.projectNameProblem(base) != null || !ProjectContext.of(base).exists())
            {
                return baseNotFoundMessage(base);
            }
            java.util.concurrent.atomic.AtomicReference<IProject> resolved =
                new java.util.concurrent.atomic.AtomicReference<>();
            String refusal = ProjectImportValidation.validateConfigurationBase(base, "extension", resolved); //$NON-NLS-1$
            if (refusal != null)
            {
                return refusal;
            }
            if (!(ExtensionOriginUtils.resolveV8Project(resolved.get()) instanceof IConfigurationProject))
            {
                return "Base project '" + base + "' is not loaded yet; retry when list_projects shows it ready."; //$NON-NLS-1$ //$NON-NLS-2$
            }
            return null;
        }

        @Override
        public String runtimeBase(String extension)
        {
            IProject base = ExtensionOriginUtils.resolveBaseProject(ProjectContext.of(extension).project());
            return base == null ? null : base.getName();
        }

        @Override
        public String declaredBase(String extension)
        {
            return ExtensionOriginUtils.declaredBaseProjectName(ProjectContext.of(extension).project());
        }

        @Override
        public byte[] manifestBytes(String extension)
        {
            try
            {
                IFile file = ProjectContext.of(extension).project().getFile(MANIFEST_PATH);
                java.nio.file.Path location = file.getLocation() == null ? null : file.getLocation().toFile().toPath();
                return location == null || !Files.isRegularFile(location) ? null : Files.readAllBytes(location);
            }
            catch (IOException | RuntimeException e)
            {
                return null;
            }
        }

        @Override
        public String notReadyRefusal(String extension, String base)
        {
            return ApplicationSupport.notReadyRefusal(extension, base, ProjectStateChecker::strictWriteErrorOrNull);
        }

        @Override
        public String runningUpdateJob(Collection<String> projects)
        {
            return ApplicationUpdateJobs.shared().runningJobIdForAnyProject(projects);
        }

        @Override
        public UpdateGate reserveUpdates(Collection<String> projects, String holder)
        {
            ApplicationUpdateJobs.Reservation reservation = ApplicationUpdateJobs.shared().reserve(projects, holder);
            return new UpdateGate(reservation.runningJobId(), reservation.heldBy(), reservation::close);
        }

        @Override
        public String unsavedRefusal(String extension)
        {
            if (HostKind.current() != HostKind.WINDOWED)
            {
                return null;
            }
            String unverified = "Could not verify unsaved editor changes in '" + extension //$NON-NLS-1$
                + "'. Retry once the project finishes loading; if it keeps failing, check get_server_status."; //$NON-NLS-1$
            try
            {
                UnsavedModelContexts.Result inspected = UnsavedModelContexts.inspect(
                    List.of(ProjectContext.of(extension).project()), project -> {
                        BmModelResolver.Resolution resolution = BmModelResolver.resolve(project);
                        return resolution.isAvailable() ? resolution.getModel() : null;
                    });
                if (!inspected.isVerified())
                {
                    return unverified;
                }
                if (!inspected.dirtyProjects().isEmpty())
                {
                    return "Open EDT editors have unsaved changes in '" + extension + "'; the restart after a base " //$NON-NLS-1$ //$NON-NLS-2$
                        + "change would discard them. Save or discard them, then retry."; //$NON-NLS-1$
                }
                return null;
            }
            catch (RuntimeException e)
            {
                return unverified;
            }
        }

        @Override
        public AdoptedBasePairs.Report adoptedReport(String extension, String base)
        {
            BmModelResolver.Resolution extensionModel = BmModelResolver.resolve(ProjectContext.of(extension).project());
            if (!extensionModel.isAvailable())
            {
                throw new IllegalStateException("the model of '" + extension + "' is not available"); //$NON-NLS-1$ //$NON-NLS-2$
            }
            BmModelResolver.Resolution baseModel = BmModelResolver.resolve(ProjectContext.of(base).project());
            if (!baseModel.isAvailable())
            {
                throw new IllegalStateException("the model of '" + base + "' is not available"); //$NON-NLS-1$ //$NON-NLS-2$
            }
            return AdoptedBasePairs.report(extensionModel.getModel(), baseModel.getModel());
        }

        @Override
        public AppsView applications(String project, boolean inheriting)
        {
            try
            {
                var manager = Activator.getDefault().getApplicationManager();
                if (manager == null)
                {
                    return AppsView.unavailable("the application service is not available"); //$NON-NLS-1$
                }
                IProject handle = ProjectContext.of(project).project();
                if (inheriting)
                {
                    ApplicationSupport.InheritedApplications found = ApplicationSupport.listApplicationsInheriting(
                        manager, handle, APPLICATIONS_TIMEOUT_MS, ApplicationSupport.EDT_DEPENDENT_PROJECTS);
                    if (!found.concluded())
                    {
                        return AppsView.unavailable(found.deadlineFailure());
                    }
                    String owner = found.inheritedFromProject() != null ? found.inheritedFromProject() : project;
                    return new AppsView(owner, ids(found.applications()), null);
                }
                var own = ApplicationSupport.getApplicationsBounded(manager, handle, APPLICATIONS_TIMEOUT_MS);
                if (!own.concluded())
                {
                    return AppsView.unavailable(own.deadlineFailure());
                }
                return new AppsView(project, ids(own.valueOrRethrow()), null);
            }
            catch (RuntimeException e)
            {
                return AppsView.unavailable(PlatformFailures.describe(e));
            }
        }

        private static List<String> ids(List<IApplication> applications)
        {
            List<String> ids = new ArrayList<>();
            if (applications != null)
            {
                for (IApplication application : applications)
                {
                    ids.add(application.getId());
                }
            }
            return ids;
        }

        @Override
        public Restart prepareRestart(String extension)
        {
            IV8Project v8 = ExtensionOriginUtils.resolveV8Project(ProjectContext.of(extension).project());
            if (v8 == null || v8.getDtProject() == null)
            {
                return null;
            }
            RestartJobFailureSignal signal = RestartJobFailureSignal.forProject(extension);
            ProjectRestartWaiter waiter = LifecycleWaiter.prepareForRestart(v8.getDtProject());
            if (waiter == null)
            {
                signal.close();
                return null;
            }
            return new Restart()
            {
                @Override
                public boolean awaitRestart(long timeoutMs)
                {
                    // One clock: the caller's remaining time becomes an absolute deadline here.
                    return waiter.awaitUntil(System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs), signal);
                }

                @Override
                public boolean awaitRestartJobs(long timeoutMs)
                {
                    return LifecycleWaiter.waitForRestartQuiescence(signal, timeoutMs, RESTART_QUIET_MS);
                }

                @Override
                public boolean hasFailed()
                {
                    return signal.hasFailed();
                }

                @Override
                public String failure()
                {
                    return signal.getFailure();
                }

                @Override
                public void close()
                {
                    waiter.cleanup();
                    signal.close();
                }
            };
        }

        @Override
        public JobOutcome setParent(String extension, String base, long timeoutMs)
        {
            BoundedJob.Result result = BoundedJob.run(NAME + ": change the base project of " + extension, timeoutMs, //$NON-NLS-1$
                monitor -> {
                    IV8Project ext = ExtensionOriginUtils.resolveV8Project(ProjectContext.of(extension).project());
                    IV8Project parent = ExtensionOriginUtils.resolveV8Project(ProjectContext.of(base).project());
                    if (!(ext instanceof IExtensionProject) || !(parent instanceof IConfigurationProject))
                    {
                        throw new IllegalStateException("EDT has not loaded '" + extension + "' or '" + base //$NON-NLS-1$ //$NON-NLS-2$
                            + "' as an extension and a configuration project"); //$NON-NLS-1$
                    }
                    Activator.getDefault().getExtensionProjectManager().setParent((IExtensionProject)ext,
                        (IConfigurationProject)parent, monitor);
                });
            Throwable failure = result.getFailure();
            return new JobOutcome(result.getOutcome(), failure == null ? null : PlatformFailures.describe(failure));
        }

        @Override
        public boolean isStarted(String extension)
        {
            try
            {
                IV8Project v8 = ExtensionOriginUtils.resolveV8Project(ProjectContext.of(extension).project());
                return v8 != null && v8.getDtProject() != null
                    && Activator.getDefault().getWorkspaceOrchestrator().isStarted(v8.getDtProject());
            }
            catch (RuntimeException e)
            {
                Activator.logWarning("Could not verify the restart of '" + extension + "': " + e.getMessage()); //$NON-NLS-1$ //$NON-NLS-2$
                return false;
            }
        }

        @Override
        public boolean awaitDerivedData(String extension, long timeoutMs)
        {
            return BuildUtils.awaitDerivedData(ProjectContext.of(extension).project(), timeoutMs);
        }
    }
}
