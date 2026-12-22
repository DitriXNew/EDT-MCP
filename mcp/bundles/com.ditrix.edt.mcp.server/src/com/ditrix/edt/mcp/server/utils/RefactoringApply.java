// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.jobs.IJobChangeEvent;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.core.runtime.jobs.JobChangeAdapter;

import com._1c.g5.v8.derived.pipeline.DerivedDataSegmentBucket;
import com._1c.g5.v8.derived.DerivedDataStatus;
import com._1c.g5.v8.derived.IDerivedDataManager;
import com._1c.g5.v8.derived.pipeline.PipelineStatus;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.ToolResult;

/**
 * Applies an EDT refactoring as EDT's own rename and delete dialogs do: in one workspace operation that holds the
 * workspace root, so resource changes are delivered only after it. Delivered in between, the first rewritten module
 * starts EDT's background import, which waits for the computation pipeline the refactoring has blocked, while the
 * refactoring waits for that import: neither ends, and EDT's UI thread stays blocked. An import that is already in
 * flight ends the same way, so the apply waits for it first.
 */
public final class RefactoringApply
{
    /** Eclipse's job that delivers changes in the middle of an operation once another thread asks for it. */
    static final String EARLY_DELIVERY_JOB =
        "org.eclipse.core.internal.events.NotificationManager$NotifyJob"; //$NON-NLS-1$

    private static final long IMPORT_POLL_MS = 50L;

    private RefactoringApply()
    {
    }

    /**
     * Runs {@code apply} once the workspace root is free, Eclipse has no pending refresh, and no project the
     * refactoring may change is importing changed files; the wait is short on EDT's UI thread
     * ({@link BoundedRule#waitMsForThisThread()}). {@code apply} admits the mutation itself, so a refusal carries no
     * mutation marker.
     *
     * @param tool the tool name, for the refusal
     * @param project the project whose object changes; every project that depends on it counts as well
     * @param planned the other projects the caller already knows to take part
     * @param apply applies the refactoring
     * @return {@code null} when {@code apply} ran, or the refusal JSON: it did not run and never will
     */
    public static String run(String tool, IProject project, Collection<IProject> planned, Runnable apply)
    {
        Set<IProject> projects = scope(project, planned, RenameEditorGuard::dependents);
        return run(ResourcesPlugin.getWorkspace(), WriteStartGate.within(BoundedRule.waitMsForThisThread()), tool,
            () -> ProjectStateChecker.isWorkspaceRefreshPending()
                || projects.stream().anyMatch(changed -> isImporting(BuildUtils.resolveDerivedDataManager(changed))),
            apply);
    }

    /** Every project the refactoring may change, on a headless host too; an unreadable registry leaves the known ones. */
    static Set<IProject> scope(IProject project, Collection<IProject> planned,
        Function<IProject, Collection<IProject>> findDependents)
    {
        Set<IProject> projects = new LinkedHashSet<>(planned);
        projects.add(project);
        try
        {
            Collection<IProject> dependents = findDependents.apply(project);
            if (dependents != null)
            {
                projects.addAll(dependents);
            }
        }
        catch (RuntimeException e)
        {
            Log.error("Cannot read the projects that depend on " + project.getName(), e); //$NON-NLS-1$
        }
        return projects;
    }

    static String run(IWorkspace workspace, WriteStartGate gate, String tool, BooleanSupplier importing, Runnable apply)
    {
        boolean[] importInFlight = new boolean[1];
        try
        {
            do
            {
                // Not under the root: the import waits for Eclipse's refresh, and the refresh needs the root.
                // The gate is asked before every retry: a free root is taken without asking it.
                while (importInFlight[0])
                {
                    if (gate.monitor().isCanceled() || !InterruptiblePause.pause(IMPORT_POLL_MS))
                    {
                        return importRefusal(tool);
                    }
                    importInFlight[0] = importing.getAsBoolean();
                }
                BoundedRule.run(workspace, workspace.getRoot(), gate, monitor -> {
                    // Under the root no outside edit can start another import.
                    importInFlight[0] = importing.getAsBoolean();
                    if (!importInFlight[0] && gate.enter())
                    {
                        withoutEarlyDelivery(apply);
                    }
                });
            }
            while (importInFlight[0]);
        }
        catch (CoreException e)
        {
            if (!gate.entered())
            {
                throw new IllegalStateException(e.getMessage(), e);
            }
            // The refactoring has run; only the workspace's own end of the operation failed.
            Log.error("The workspace operation of " + tool + " ended with an error", e); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return gate.entered() ? null : gate.refusal(tool, "the workspace", workspace.getRoot()); //$NON-NLS-1$
    }

    /** Whether EDT's background import still waits for {@code manager}: the condition that import itself polls. */
    static boolean isImporting(IDerivedDataManager manager)
    {
        DerivedDataStatus status = manager == null ? null : manager.getDerivedDataStatus();
        return status != null && status.getPipelineStatus() != PipelineStatus.EMPTY && status.getActiveStage() != null
            && status.getActiveStage().compareTo(DerivedDataSegmentBucket.SYNC) <= 0;
    }

    /**
     * Runs {@code apply} with Eclipse's early delivery held back. AVOID_UPDATE covers only the calling thread: a
     * marker another thread writes meanwhile would deliver this apply's changes 1.5 s later, in the middle of it.
     * Nothing is lost, the end of the operation delivers every change.
     */
    private static void withoutEarlyDelivery(Runnable apply)
    {
        JobChangeAdapter holdBack = new JobChangeAdapter()
        {
            @Override
            public void scheduled(IJobChangeEvent event)
            {
                cancelEarlyDelivery(event.getJob());
            }
        };
        Job.getJobManager().addJobChangeListener(holdBack);
        try
        {
            for (Job job : Job.getJobManager().find(null))
            {
                cancelEarlyDelivery(job);
            }
            apply.run();
        }
        finally
        {
            Job.getJobManager().removeJobChangeListener(holdBack);
        }
    }

    private static void cancelEarlyDelivery(Job job)
    {
        if (EARLY_DELIVERY_JOB.equals(job.getClass().getName()))
        {
            job.cancel();
        }
    }

    private static String importRefusal(String tool)
    {
        return ToolResult.error(String.format(Locale.ROOT, McpConstants.EDT_DID_NOT_START, tool,
            "EDT is still importing changed project files") + " " + McpConstants.NOTHING_RAN_RETRY_IS_SAFE //$NON-NLS-1$ //$NON-NLS-2$
            + " Repeat the call once list_projects shows the project ready.").toJson(); //$NON-NLS-1$
    }
}
