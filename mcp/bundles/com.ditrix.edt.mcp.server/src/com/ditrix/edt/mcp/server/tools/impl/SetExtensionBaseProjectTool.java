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
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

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
import com.ditrix.edt.mcp.server.utils.McpJobs;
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
 *
 * <p><b>The change and a publication never overlap.</b> A confirmed call reserves the extension, its old base
 * and its new base ({@link UpdateGate}) atomically with the check that nothing publishes for them, and while
 * it holds them nothing is admitted to publish: no {@code update_database} job, no platform update, no launch.
 * The reservation is held through {@code setParent}, a compensating {@code setParent} and the wait for the
 * restart, and beyond the call for as long as a {@code setParent} job it started has not ended - a job that
 * timed out, was interrupted or has not run yet can still change the base, so it keeps its hold until EDT
 * reports it done. There is deliberately no time cap on that: releasing early would let a publication meet a
 * late change, the very thing the reservation exists to prevent, while holding on only refuses publications
 * and base changes of these projects until the job ends (restarting EDT ends a job that never does). Not
 * covered: a restart still pending when the restart budget runs out, which the answer reports as pending.
 *
 * <p><b>How a failure is labelled</b> follows from how far {@code setParent} got ({@code Progress}):
 * not called - a plain error, nothing was changed; called but not ended - the outcome is unknown, the change
 * may still apply; ended - never unknown again: a plain error only when the manifest and the runtime base were
 * both read back equal to what they were, otherwise {@code mutationCommitted}, whatever fails afterwards.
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

    /**
     * The extensions a confirmed call is working on. Adding the name is the whole admission: atomic, one answer
     * per name, nothing to wait on. The name is removed when the call ends, so the set is bounded by the calls
     * in flight whatever names are passed (a name is not checked against the workspace before it is added).
     * After the call the reservation, which always includes the extension, refuses a second change for as
     * long as the first one can still run.
     */
    private static final Set<String> IN_FLIGHT = ConcurrentHashMap.newKeySet();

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
     * The reservation that keeps publications away from the projects of one base change.
     *
     * <p>Refused when {@code runningJob}, {@code publishing} or {@code heldBy} is set; otherwise held. A held gate
     * is released when its last hold is given back: the caller's own ({@link #close()}) and one for every
     * {@code setParent} job started under it ({@link #retain()}), which the job gives back only when it has
     * ended. So closing the gate does not end the reservation while such a job can still change the base.
     */
    static final class UpdateGate implements AutoCloseable
    {
        private final String runningJob;
        private final String publishing;
        private final String heldBy;
        private final Runnable release;
        private final AtomicInteger holds = new AtomicInteger(1);
        private final AtomicBoolean closed = new AtomicBoolean();

        private UpdateGate(String runningJob, String publishing, String heldBy, Runnable release)
        {
            this.runningJob = runningJob;
            this.publishing = publishing;
            this.heldBy = heldBy;
            this.release = release;
        }

        /** A held gate; {@code release} (may be null) runs once, when the last hold is given back. */
        static UpdateGate held(Runnable release)
        {
            return new UpdateGate(null, null, null, release);
        }

        /** A refused gate: exactly one of the reasons is expected to be set. Nothing is held. */
        static UpdateGate refused(String runningJob, String publishing, String heldBy)
        {
            return new UpdateGate(runningJob, publishing, heldBy, null);
        }

        /** The live update_database job that prevented the reservation, or null. */
        String runningJob()
        {
            return runningJob;
        }

        /** What is publishing (a platform update, a launch) and so prevented the reservation, or null. */
        String publishing()
        {
            return publishing;
        }

        /** The other base change that prevented the reservation, or null. */
        String heldBy()
        {
            return heldBy;
        }

        /**
         * Takes one more hold for a {@code setParent} job about to start.
         *
         * @return what gives that hold back; running it more than once gives it back once
         */
        Runnable retain()
        {
            holds.incrementAndGet();
            AtomicBoolean given = new AtomicBoolean();
            return () -> {
                if (given.compareAndSet(false, true))
                {
                    drop();
                }
            };
        }

        /** Gives the caller's own hold back, once. */
        @Override
        public void close()
        {
            if (closed.compareAndSet(false, true))
            {
                drop();
            }
        }

        private void drop()
        {
            if (holds.decrementAndGet() == 0 && release != null)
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
         * Reserves the projects against every publication until the gate is released, atomically with the check
         * that nothing publishes for them now (a snapshot is not enough: an update admitted right after it would
         * publish while the base changes). The default only snapshots; production reserves for real.
         */
        default UpdateGate reserveUpdates(Collection<String> projects, String holder)
        {
            String job = runningUpdateJob(projects);
            return job == null ? UpdateGate.held(null) : UpdateGate.refused(job, null, null);
        }

        /** Refusal when the extension has unsaved editor changes (or this could not be checked), else null. */
        String unsavedRefusal(String extension);

        /** The adopted objects of the extension against the base; throws when they cannot be read. */
        AdoptedBasePairs.Report adoptedReport(String extension, String base) throws Exception; // NOSONAR

        /** The applications of the project; with {@code inheriting}, those of its base when it has none. */
        AppsView applications(String project, boolean inheriting);

        /** Registers the failure signal and restart waiter BEFORE the change; null when EDT cannot provide them. */
        Restart prepareRestart(String extension);

        /**
         * Runs {@code setParent(extension, base)} in a bounded job.
         *
         * @param ended run exactly once, when the job has ended and can change nothing any more: before this
         *     method returns when its wait proved that, otherwise later, when EDT reports the job done. It is
         *     also run when the job could not be started at all.
         */
        JobOutcome setParent(String extension, String base, long timeoutMs, Runnable ended);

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
        boolean entered = false;
        try
        {
            String services = platform.servicesRefusal();
            if (services != null)
            {
                return refuse(services);
            }
            if (request.confirm())
            {
                if (!IN_FLIGHT.add(request.projectName()))
                {
                    return refuse("Another " + NAME + " call is changing '" + request.projectName() //$NON-NLS-1$ //$NON-NLS-2$
                        + "'; retry after it ends."); //$NON-NLS-1$
                }
                entered = true;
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
            if (entered)
            {
                IN_FLIGHT.remove(request.projectName());
            }
        }
    }

    /** How many extensions have a confirmed call in flight; for tests of the registry's bound. */
    static int inFlightCount()
    {
        return IN_FLIGHT.size();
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

    /** How far {@code setParent} got; it decides how a failure is labelled (see the class comment). */
    private enum Progress
    {
        /** {@code setParent} was not called: nothing was changed. */
        NOT_CALLED,
        /** {@code setParent} was called and is not known to have ended: the change may still apply. */
        CALLED,
        /** {@code setParent} ended with a failure: the base is unchanged only if a read-back proves it. */
        FAILED,
        /** {@code setParent} ended without a failure: the base was changed. */
        APPLIED
    }

    private static String apply(Request request, State state, Platform platform)
    {
        String extension = request.projectName();
        String base = request.baseProjectName();
        String previous = state.previousBase();
        AppsView before = platform.applications(extension, true);
        long deadline = System.nanoTime() + request.restartBudgetMs() * 1_000_000L;
        Progress progress = Progress.NOT_CALLED;
        String failure = null;
        try (Restart restart = platform.prepareRestart(extension))
        {
            if (restart == null)
            {
                return refuse("EDT project services are unavailable; retry once EDT has started."); //$NON-NLS-1$
            }
            // The reservation spans the check that nothing publishes, setParent, a compensation and the wait for
            // the restart: a publication admitted in between would run while the base changes.
            try (UpdateGate gate = platform.reserveUpdates(involvedProjects(extension, base, previous),
                NAME + " for '" + extension + "'")) //$NON-NLS-1$ //$NON-NLS-2$
            {
                String refusal = gateRefusal(gate, extension);
                if (refusal == null)
                {
                    refusal = baseMovedRefusal(state, extension, platform);
                }
                if (refusal != null)
                {
                    return refuse(refusal);
                }
                byte[] manifestBefore = platform.manifestBytes(extension);
                Runnable ended = gate.retain();
                progress = Progress.CALLED;
                JobOutcome job = platform.setParent(extension, base, SET_PARENT_TIMEOUT_MS, ended);
                if (job.outcome() == BoundedJob.Outcome.COMPLETED)
                {
                    // Recorded before the outcome is interpreted or compensated: the call has ended, so nothing
                    // that fails from here on is an unknown outcome.
                    failure = job.failure();
                    progress = failure == null ? Progress.APPLIED : Progress.FAILED;
                }
                String notApplied = interpretSetParent(job, extension, base, state, platform, gate);
                if (notApplied != null)
                {
                    return notApplied;
                }
                return afterChange(request, state, before, previous, restart, deadline, platform, manifestBefore);
            }
        }
        catch (RuntimeException e)
        {
            Activator.logError("Error in " + NAME, e); //$NON-NLS-1$
            String reason = PlatformFailures.describe(e);
            switch (progress)
            {
            case NOT_CALLED:
                return refuse("Could not start the base project change of '" + extension + "': " + reason + "."); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case APPLIED:
                return ToolResult.errorAfterMutation("The base project of '" + extension + "' was changed to '" //$NON-NLS-1$ //$NON-NLS-2$
                    + base + "', but a later step failed unexpectedly: " + reason //$NON-NLS-1$
                    + ". Check list_projects and get_project_errors for '" + extension //$NON-NLS-1$
                    + "'; do not call " + NAME + " again until it is ready.").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
            case FAILED:
                return ToolResult.errorAfterMutation("EDT failed while changing the base project of '" + extension //$NON-NLS-1$
                    + "' to '" + base + "' (" + failure + "), and reading the result back or restoring the old " //$NON-NLS-1$ //$NON-NLS-2$
                    + "base failed unexpectedly: " + reason + ". Treat the base project as changed: check " //$NON-NLS-1$ //$NON-NLS-2$
                    + "list_projects and DT-INF/PROJECT.PMF of '" + extension + "' before calling again.").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
            case CALLED:
            default:
                return ToolResult.errorWithUnknownMutationOutcome("The base project change of '" + extension //$NON-NLS-1$
                    + "' failed unexpectedly: " + reason + ". The change may still have been " //$NON-NLS-1$ //$NON-NLS-2$
                    + "applied; check list_projects and DT-INF/PROJECT.PMF before calling again.").toJson(); //$NON-NLS-1$
            }
        }
    }

    /** Why the reservation was not given, or null when the gate is held. */
    private static String gateRefusal(UpdateGate gate, String extension)
    {
        if (gate.runningJob() != null)
        {
            return runningJobRefusal(gate.runningJob(), extension);
        }
        if (gate.publishing() != null)
        {
            return "EDT is publishing for '" + extension + "' or its base project (" + gate.publishing() //$NON-NLS-1$ //$NON-NLS-2$
                + "); a base change restarts the extension under it. Retry after it ends."; //$NON-NLS-1$
        }
        if (gate.heldBy() != null)
        {
            return "Another base change (" + gate.heldBy() + ") is in progress for '" + extension //$NON-NLS-1$ //$NON-NLS-2$
                + "' or its base project; retry after it ends. A change that timed out keeps the projects " //$NON-NLS-1$
                + "until EDT ends it; restart EDT if it never does."; //$NON-NLS-1$
        }
        return null;
    }

    /**
     * The checks read the current base before the reservation, and the reservation was taken for that base. An
     * earlier change of the same extension that timed out can have ended in between and moved it. Under the
     * reservation no other change can run, so one more reading settles it: refused when the base is no longer
     * what the checks saw, because the reservation would then not cover the base the extension really has.
     */
    private static String baseMovedRefusal(State state, String extension, Platform platform)
    {
        String runtimeNow = platform.runtimeBase(extension);
        String declaredNow = platform.declaredBase(extension);
        if (Objects.equals(runtimeNow, state.runtimeBase()) && Objects.equals(declaredNow, state.declaredBase()))
        {
            return null;
        }
        return "The base project of '" + extension + "' changed while this call was being prepared: " //$NON-NLS-1$ //$NON-NLS-2$
            + "DT-INF/PROJECT.PMF declares '" + noneIfNull(declaredNow) + "', EDT resolves '" //$NON-NLS-1$ //$NON-NLS-2$
            + noneIfNull(runtimeNow) + "'. Preview again, then retry."; //$NON-NLS-1$
    }

    /** The error JSON when {@code setParent} did not end cleanly, or null when it did. */
    private static String interpretSetParent(JobOutcome job, String extension, String base, State state,
        Platform platform, UpdateGate gate)
    {
        switch (job.outcome())
        {
        case COMPLETED:
            if (job.failure() == null)
            {
                return null;
            }
            return compensate(job, extension, base, state, platform, gate);
        case TIMED_OUT_BEFORE_START:
            return ToolResult.error("The base project change of '" + extension + "' did not start within " //$NON-NLS-1$ //$NON-NLS-2$
                + SET_PARENT_TIMEOUT_MS / 1000 + " seconds (EDT's job scheduler is saturated), so nothing was " //$NON-NLS-1$
                + "changed. Retry when EDT is less busy.").toJson(); //$NON-NLS-1$
        case TIMED_OUT:
        case INTERRUPTED:
        case NOT_RUN:
        default:
            // The job keeps its hold on the reservation until it ends, so nothing publishes under a late change.
            return ToolResult.errorWithUnknownMutationOutcome("The base project change of '" + extension //$NON-NLS-1$
                + "' ended without a verified result (" + job.outcome() + "); the change may still apply. " //$NON-NLS-1$ //$NON-NLS-2$
                + "Until EDT ends it, update_database, launches and other base changes of these projects are " //$NON-NLS-1$
                + "refused. Check list_projects and DT-INF/PROJECT.PMF of '" + extension //$NON-NLS-1$
                + "' before calling again.").toJson(); //$NON-NLS-1$
        }
    }

    /**
     * {@code setParent} ended with a failure: a plain error when both the manifest and the runtime base still
     * read as before, otherwise the old base is restored and every answer is a committed one.
     */
    private static String compensate(JobOutcome job, String extension, String base, State state,
        Platform platform, UpdateGate gate)
    {
        String runtimeNow = platform.runtimeBase(extension);
        String declaredNow = platform.declaredBase(extension);
        if (Objects.equals(runtimeNow, state.runtimeBase()) && Objects.equals(declaredNow, state.declaredBase()))
        {
            return ToolResult.error("EDT could not change the base project of '" + extension + "' to '" + base //$NON-NLS-1$ //$NON-NLS-2$
                + "': " + job.failure() + ". The base project is unchanged.").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
        }
        String old = state.previousBase();
        String failed = "EDT failed while changing the base project of '" + extension + "' to '" + base + "' (" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + job.failure() + ")"; //$NON-NLS-1$
        String advice = " Close and reopen '" + extension + "' in EDT, then check DT-INF/PROJECT.PMF."; //$NON-NLS-1$ //$NON-NLS-2$
        if (old == null || platform.baseRefusal(old) != null)
        {
            return ToolResult.errorAfterMutation(failed + " and left it half-changed: DT-INF/PROJECT.PMF declares '" //$NON-NLS-1$
                + noneIfNull(declaredNow) + "', EDT resolves '" + noneIfNull(runtimeNow) //$NON-NLS-1$
                + "'; the old base is not available to restore." + advice).toJson(); //$NON-NLS-1$
        }
        JobOutcome back = platform.setParent(extension, old, SET_PARENT_TIMEOUT_MS, gate.retain());
        switch (back.outcome())
        {
        case COMPLETED:
            if (back.failure() != null)
            {
                return ToolResult.errorAfterMutation(failed + " and restoring '" + old + "' failed as well (" //$NON-NLS-1$ //$NON-NLS-2$
                    + back.failure() + ")." + advice).toJson(); //$NON-NLS-1$
            }
            // A completed call is not proof: it can be a no-op on one representation. Read both back.
            String runtimeBack = platform.runtimeBase(extension);
            String declaredBack = platform.declaredBase(extension);
            if (!old.equals(runtimeBack) || !old.equals(declaredBack))
            {
                return ToolResult.errorAfterMutation(failed + " and restoring '" + old //$NON-NLS-1$
                    + "' could not be verified: DT-INF/PROJECT.PMF declares '" + noneIfNull(declaredBack) //$NON-NLS-1$
                    + "', EDT resolves '" + noneIfNull(runtimeBack) + "'." + advice).toJson(); //$NON-NLS-1$ //$NON-NLS-2$
            }
            return ToolResult.errorAfterMutation(failed + "; the base was restored to '" + old //$NON-NLS-1$
                + "' and the project restarts. Wait for list_projects to show '" + extension //$NON-NLS-1$
                + "' ready, then check it.").toJson(); //$NON-NLS-1$
        case TIMED_OUT_BEFORE_START:
            return ToolResult.errorAfterMutation(failed + " and left it half-changed; restoring '" + old //$NON-NLS-1$
                + "' did not start within " + SET_PARENT_TIMEOUT_MS / 1000 + " seconds." + advice).toJson(); //$NON-NLS-1$ //$NON-NLS-2$
        case TIMED_OUT:
        case INTERRUPTED:
        case NOT_RUN:
        default:
            // The restoring job keeps its hold on the reservation until it ends, like the change itself would.
            return ToolResult.errorAfterMutation(failed + " and left it half-changed; restoring '" + old //$NON-NLS-1$
                + "' ended without a verified result (" + back.outcome() + ") and may still apply. Do not call " //$NON-NLS-1$
                + NAME + " again until list_projects shows '" + extension + "' ready; then check " //$NON-NLS-1$ //$NON-NLS-2$
                + "DT-INF/PROJECT.PMF.").toJson(); //$NON-NLS-1$
        }
    }

    private static String noneIfNull(String name)
    {
        return name == null ? "none" : name; //$NON-NLS-1$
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

    /**
     * Runs the {@code setParent} work in a bounded job and gives {@code ended} back only when that job can
     * change nothing any more.
     *
     * <p>{@link BoundedJob.Outcome#COMPLETED} proves the job is over, and so does an exception out of the
     * bounded run (it is raised only for a job that ended or was never scheduled): {@code ended} runs before
     * this method returns. After any other outcome the job may still run - it timed out or was interrupted
     * while running, or a suspended job manager still holds it - so {@code ended} waits for the job's terminal
     * notification, with no time cap (see the class comment for why).
     *
     * @param scheduler what hands the job to the job manager; a test holds the job back with it
     */
    static JobOutcome runSetParentJob(String jobName, long timeoutMs, BoundedJob.IBoundedWork work, Runnable ended,
        BoundedJob.IJobScheduler scheduler)
    {
        BoundedJob.DeferredCleanup hold = BoundedJob.DeferredCleanup.untilJobFinished(ended);
        BoundedJob.Result result = null;
        try
        {
            result = BoundedJob.run(jobName, timeoutMs, work, hold::jobFinished, scheduler);
        }
        finally
        {
            hold.afterBoundedWait(BoundedJob.provablyEnded(result));
        }
        Throwable failure = result.getFailure();
        return new JobOutcome(result.getOutcome(), failure == null ? null : PlatformFailures.describe(failure));
    }

    /** The gate of a reservation: a hold that releases it, or the reasons it was refused with. */
    static UpdateGate gateOf(ApplicationUpdateJobs.Reservation reservation)
    {
        return reservation.acquired() ? UpdateGate.held(reservation::close)
            : UpdateGate.refused(reservation.runningJobId(), reservation.publishing(), reservation.heldBy());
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
            return gateOf(ApplicationUpdateJobs.shared().reserve(projects, holder));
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
        public JobOutcome setParent(String extension, String base, long timeoutMs, Runnable ended)
        {
            return runSetParentJob(NAME + ": change the base project of " + extension, timeoutMs, //$NON-NLS-1$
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
                }, ended, McpJobs::schedule);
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
