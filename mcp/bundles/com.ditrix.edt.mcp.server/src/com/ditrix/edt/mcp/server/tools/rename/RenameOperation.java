/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.rename;

import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import org.eclipse.swt.widgets.Display;

import com.ditrix.edt.mcp.server.host.HostKind;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.rename.HostedRename.IRenameAction;
import com.ditrix.edt.mcp.server.tools.rename.HostedRename.RenameWork;
import com.ditrix.edt.mcp.server.tools.rename.RenamePreviewJobs.PreviewRequest;
import com.ditrix.edt.mcp.server.utils.AutosortWait;
import com.ditrix.edt.mcp.server.utils.BackgroundJobPolling;
import com.ditrix.edt.mcp.server.utils.ConsentOperationBudget;
import com.ditrix.edt.mcp.server.utils.MetadataCascadeBudget;
import com.ditrix.edt.mcp.server.utils.ModuleMarkers;
import com.ditrix.edt.mcp.server.utils.ProjectMarkerDiff;
import com.ditrix.edt.mcp.server.utils.ReadToolExecution;
import com.ditrix.edt.mcp.server.utils.RenamedModulePaths;
import com.ditrix.edt.mcp.server.utils.SharedRelease;
import com.ditrix.edt.mcp.server.utils.ToolWaitBudget;

/** Coordinates the preview and confirm paths with their lifecycle guards. */
public final class RenameOperation
{
    @FunctionalInterface
    public interface Preview
    {
        String submit(PreviewRequest request, int waitSeconds, IRenameAction action);
    }

    /**
     * The project lifecycle questions the operation asks.
     *
     * @param refusal the refusal for a project that is restarting or starting, or {@code null}
     * @param registered whether the project is registered before the hand-off, or {@code null} when not known
     * @param uiRefusal the refusal asked on the UI thread, given whether the project was registered, or {@code null}
     */
    public record LifecycleChecks(java.util.function.UnaryOperator<String> refusal,
        java.util.function.Function<String, Boolean> registered,
        java.util.function.BiFunction<String, Boolean, String> uiRefusal)
    {
    }

    private final RenameReports reports;
    private final AutosortWait.Environment autosortEnvironment;
    private final LifecycleChecks lifecycle;
    private final Preview preview;

    public RenameOperation(RenameConfirmJobs confirms, ModuleMarkers.Environment markerEnvironment,
        RenameReports reports, LifecycleChecks lifecycle, Preview preview, AutosortWait.Environment autosortEnvironment)
    {
        this.autosortEnvironment = autosortEnvironment;
        this.confirms = confirms;
        this.markerEnvironment = markerEnvironment;
        this.reports = reports;
        this.lifecycle = lifecycle;
        this.preview = preview;
    }

    /** The platform calls of the marker report that follows a confirm. */
    private final ModuleMarkers.Environment markerEnvironment;

    private final RenameConfirmJobs confirms;

    public String execute(Map<String, String> params)
    {
        String projectName = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);
        String objectFqn = JsonUtils.extractStringArgument(params, RenameOptions.KEY_OBJECT_FQN);
        String newName = JsonUtils.extractStringArgument(params, RenameOptions.KEY_NEW_NAME);
        boolean confirm = JsonUtils.extractBooleanArgument(params, "confirm", false); //$NON-NLS-1$
        boolean awaitMarkers = JsonUtils.extractBooleanArgument(params, RenameOptions.KEY_AWAIT_MARKERS, true);
        String disableIndicesStr = JsonUtils.extractStringArgument(params, "disableIndices"); //$NON-NLS-1$
        String expectedHash = JsonUtils.extractStringArgument(params, "expectedHash"); //$NON-NLS-1$
        final RenamePreviewPage page = RenameOptions.page(params);

        // Parse disable indices. An entry that is not an index is KEPT as a fact rather than thrown
        // away at the split, because the refusal below has to be able to count it: a value discarded
        // where it is parsed no longer exists to refuse over (#401).
        DisableRequest disableRequest = DisableRequest.parse(disableIndicesStr);

        String error = RenameOptions.validate(params, objectFqn, newName, disableRequest, confirm, expectedHash);
        if (error != null)
        {
            return error;
        }
        Integer waitSeconds = RenameOptions.waitSeconds(params);
        if (waitSeconds == null)
        {
            return BackgroundJobPolling.waitSecondsError(RenameOptions.KEY_WAIT_SECONDS,
                params.get(RenameOptions.KEY_WAIT_SECONDS), RenameOptions.DEFAULT_WAIT_SECONDS, RenameOptions.MAX_WAIT_SECONDS);
        }
        final RenameTextPolicy textPolicy = RenameOptions.textPolicy(params);
        if (textPolicy == null)
        {
            return RenameOptions.textPolicyError(params);
        }
        long timeoutMs = RenameOptions.resolveRenameTimeoutMs(params);

        // Resolve the workbench only INSIDE the bounded action. Settling, the hand-off and the
        // unchanged EDT pipeline all belong to the registry worker, never the HTTP caller.
        RenameWork rename = (progress, monitor) -> new MetadataRenameService(textPolicy).rename(projectName,
            objectFqn, newName, new RenameRun(confirm, disableRequest, expectedHash, page, progress), monitor);
        // #1106: the confirm's rename is dispatched to the UI thread and may wait there while a restart begins, so
        // the cheap UI-thread lifecycle re-check runs inside that body, right before the rename.
        AtomicBoolean registeredAtLateCheck = new AtomicBoolean();
        IRenameAction hosted = HostedRename.hostedAction(objectFqn, newName, confirm, ReadToolExecution::dispatch, !confirm ? rename
            : HostedRename.recheckedWork(() -> lifecycle.uiRefusal().apply(projectName, registeredAtLateCheck.get()), rename));
        IRenameAction action = (progress, monitor) -> HeadlessRename.afterRename(hosted.rename(progress, monitor),
            progress, projectName, objectFqn, newName);
        // #1106: a project EDT is known to be restarting or starting is refused here, before a job is started
        // (which would first answer "accepted"). The settler asks again inside the job, and the confirm once
        // more right before the rename.
        String refusal = lifecycle.refusal().apply(projectName);
        if (refusal != null)
        {
            return ToolResult.error(refusal).toJson();
        }
        if (!confirm)
        {
            PreviewRequest request = new PreviewRequest(projectName, objectFqn, newName, textPolicy, page,
                timeoutMs);
            return preview.submit(request, waitSeconds.intValue(), action);
        }
        return confirms.submit(projectName, objectFqn, newName, timeoutMs, waitSeconds.intValue(),
            (commitApply, slot) -> {
                IRenameAction committing = (progress, monitor) -> {
                    progress.admitApplyWith(commitApply);
                    return action.rename(progress, monitor);
                };
                return confirm(new Confirmed(projectName, objectFqn, newName, timeoutMs, awaitMarkers), committing,
                    registeredAtLateCheck, slot);
            });
    }

    record Confirmed(String projectName, String objectFqn, String newName, long timeoutMs, boolean awaitMarkers)
    {
    }

    /**
     * The bounded rename and its report, on the job's worker after the settle. The worker holds no BM read and no
     * scheduling rule while it waits for the UI thread.
     */
    private String confirm(Confirmed request, IRenameAction action, AtomicBoolean registeredAtLateCheck,
        Supplier<Runnable> slot)
    {
        String projectName = request.projectName();
        String objectFqn = request.objectFqn();
        String newName = request.newName();
        long timeoutMs = request.timeoutMs();
        boolean awaitMarkers = request.awaitMarkers();
        // Created only after the preflight phase returned: the two phases never share a deadline.
        ConsentOperationBudget budget = new ConsentOperationBudget(timeoutMs, HostKind.current());
        // The markers before the rename: taken by the rename worker after the settle, outside the UI thread
        // and any transaction. A report only - it never changes the rename or its outcome (#1067 part C).
        boolean uiThread = onUiThread();
        ProjectMarkerDiff.Observation markers = awaitMarkers && !uiThread
            ? ProjectMarkerDiff.Observation.of(markerEnvironment) : ProjectMarkerDiff.Observation.unobserved();
        // Not thread-safe and used by two bounded workers in turn: the LAST holder closes it, so a caller whose
        // wait expired never closes the build watch under a worker that still runs.
        SharedRelease observation = new SharedRelease(markers::close);
        AtomicReference<AutosortWait> autosort = new AtomicReference<>(AutosortWait.none());
        try
        {
            IRenameAction withBaseline = (progress, monitor) -> {
                // After the settle, off the UI thread, right before the rename: a restart that began during the
                // pre-flight refuses here instead of running into the restarting project (#1106). Registration is
                // read first: one lost while the rename waits for the UI thread is refused there.
                registeredAtLateCheck.set(Boolean.TRUE.equals(lifecycle.registered().apply(projectName)));
                String late = lifecycle.refusal().apply(projectName);
                if (late != null)
                {
                    return ToolResult.error(late).toJson();
                }
                try
                {
                    markers.takeBaseline(projectName, RenamedModulePaths.forRename(objectFqn, newName));
                }
                catch (RuntimeException e)
                {
                    Log.warning("Could not take the marker baseline of the rename: " + e); //$NON-NLS-1$
                }
                if (!uiThread)
                {
                    autosort.set(AutosortWait.beforeRename(autosortEnvironment, projectName, objectFqn, newName));
                }
                return action.rename(progress, monitor);
            };
            String result = RenameDeadline.runRenameBounded(objectFqn, newName, true,
                timeoutMs, withBaseline, both(observation.hold(), slot.get()), budget);
            if (result == null || !result.startsWith(RenameReports.EXECUTED_PREFIX)) return result;
            return report(request, result, autosort.get(), uiThread, markers, observation);
        }
        finally
        {
            observation.creatorHold().run();
        }
    }

    /** The answer of a rename that applied: autosort's order of its list first, then the reports. */
    String report(Confirmed request, String result, AutosortWait autosort, boolean uiThread,
        ProjectMarkerDiff.Observation markers, SharedRelease observation)
    {
        String report = ToolWaitBudget.call(RenameOptions.NAME + " report", //$NON-NLS-1$
            MetadataCascadeBudget.RENAME_REPORT_TIMEOUT_MS,
            () -> {
                // Before the marker report, which then also covers the validation autosort's change starts.
                // awaitMarkers=false promises an immediate answer: the note alone.
                if (request.awaitMarkers())
                {
                    autosort.await(ToolWaitBudget.innerWaitMs(AutosortWait.BUDGET_MS),
                        () -> ToolWaitBudget.innerWaitMs(1L) == 0L);
                }
                return reports.appendConfirmReports(RenameReports.withNote(result, autosort.note()),
                    new RenameReports.RenamedObject(request.projectName(), request.objectFqn(), request.newName()),
                    request.awaitMarkers(), uiThread, markers,
                    ToolWaitBudget.innerWaitMs(MetadataCascadeBudget.RENAME_REPORT_WAIT_MS));
            }, false, observation.hold());
        return ToolResult.isErrorPayload(report) ? RenameReports.withNote(result, autosort.note())
            + "\nValidation report did not complete within its budget; inspect get_project_errors.\n" : report; //$NON-NLS-1$
    }

    /** The rename work's end: the observation's hold, then the job's hold on the project. */
    private static Runnable both(Runnable first, Runnable second)
    {
        return () -> {
            try
            {
                first.run();
            }
            finally
            {
                second.run();
            }
        };
    }

    /** Whether the calling thread is the SWT thread (the in-process bridge runs on its caller's thread). */
    private static boolean onUiThread()
    {
        return Display.getCurrent() != null;
    }
}
