/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.LongFunction;
import java.util.function.Supplier;
import java.util.stream.Stream;

import org.eclipse.core.resources.IResourceChangeEvent;
import org.eclipse.core.resources.IResourceChangeListener;
import org.eclipse.core.resources.IResourceDelta;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.IncrementalProjectBuilder;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.ICoreRunnable;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.Job;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.BuildUtils.BuildWait;

/**
 * Brings the BSL index up to date with the module files. A build writes a changed module's entry, and the check
 * that follows it completes the entry.
 * <p>
 * An empty build queue does not prove that the changed modules were built. EDT plans a rename or a delete with an
 * explicit workspace build, and Eclipse skips the automatic build that follows an explicit one, together with
 * every change made in between.
 */
public final class BslIndexBuild
{
    /** How long the follow-up build waits for the automatic build that Eclipse may skip. */
    private static final long FOLLOW_UP_WAIT_MS = 30_000L;

    private static final List<Object> PENDING_FAMILIES = Stream.concat(
        Stream.of(ResourcesPlugin.FAMILY_AUTO_REFRESH), BuildUtils.WORKSPACE_BUILD_FAMILIES.stream()).toList();

    // AUTO_BUILD is the one explicit build that does not make Eclipse skip the next automatic one.
    private static final Job FOLLOW_UP = new FollowUpJob(BuildUtils::isAutoBuilding, BslIndexBuild::watchWorkspace,
        monitor -> ResourcesPlugin.getWorkspace().build(IncrementalProjectBuilder.AUTO_BUILD, monitor),
        () -> BuildUtils.awaitJobFamilies(Job.getJobManager(), List.of(ResourcesPlugin.FAMILY_AUTO_BUILD),
            FOLLOW_UP_WAIT_MS));

    private BslIndexBuild()
    {
        // Utility class
    }

    /**
     * Waits for the pending workspace builds, then builds the changes no build is scheduled for. With no change
     * the build does nothing. The checks it starts are waited for by the caller's derived-data settle.
     *
     * @param timeoutMs the budget of both steps together
     * @return {@link BuildWait#DRAINED} when every change was handed to the builders, else why not
     */
    public static BuildWait bringUpToDate(long timeoutMs)
    {
        return bringUpToDate(new BoundedJob.Deadline(timeoutMs), BslIndexBuild::awaitPending,
            BslIndexBuild::buildChanges);
    }

    /**
     * Waits for what already is on its way to the index: a workspace refresh that takes up files changed outside
     * EDT, and the workspace builds. Costs nothing when none is pending.
     *
     * @param timeoutMs how long to wait at most
     * @return {@link BuildWait#DRAINED} when nothing is pending any more, else why not
     */
    public static BuildWait awaitPending(long timeoutMs)
    {
        // The refresh comes first: it is what schedules the build. Its own failure says nothing about the index.
        return BuildUtils.awaitJobFamilies(Job.getJobManager(), PENDING_FAMILIES, timeoutMs,
            job -> !job.belongsTo(ResourcesPlugin.FAMILY_AUTO_REFRESH));
    }

    static BuildWait bringUpToDate(BoundedJob.Deadline deadline, LongFunction<BuildWait> drain,
        LongFunction<BuildWait> build)
    {
        BuildWait drained = drain.apply(deadline.remainingMs());
        if (drained != BuildWait.DRAINED)
        {
            return drained;
        }
        // A caller that stopped waiting has scheduled its follow-up already: no explicit build may come after it.
        ToolWaitBudget.checkActive();
        return build.apply(deadline.remainingMs());
    }

    private static BuildWait buildChanges(long timeoutMs)
    {
        return outcomeOf(BoundedJob.run("Index the changed BSL modules", timeoutMs, //$NON-NLS-1$
            monitor -> ResourcesPlugin.getWorkspace().build(IncrementalProjectBuilder.INCREMENTAL_BUILD, monitor)));
    }

    static BuildWait outcomeOf(BoundedJob.Result result)
    {
        switch (result.getOutcome())
        {
        case COMPLETED:
            if (result.getFailure() == null)
            {
                return BuildWait.DRAINED;
            }
            Log.warning("The workspace build failed: " + result.getFailure()); //$NON-NLS-1$
            return BuildWait.FAILED;
        case INTERRUPTED:
            return BuildWait.INTERRUPTED;
        case NOT_RUN:
            return BuildWait.SUSPENDED;
        default:
            return BuildWait.TIMED_OUT;
        }
    }

    /**
     * Runs the pre-flight of a cascade whose callers EDT reads from the index: the update first, then
     * {@code settle}, which waits for the checks that complete the index, with what is left of the budget. Run it
     * under the hold of {@link #cascadeCall()}.
     *
     * @param timeoutMs the budget of both steps together
     * @param update brings the index up to date; production is {@link #bringUpToDate(long)}
     * @param settle the derived-data settle: a refusal, or {@code null} to go on
     * @param cascade what would miss references, such as {@code "the rename"}
     * @param stateStatement what is known about the refused change, including punctuation
     * @return a refusal, or {@code null} when the cascade may start
     */
    public static String beforeCascade(long timeoutMs, LongFunction<BuildWait> update, LongFunction<String> settle,
        String cascade, String stateStatement)
    {
        return beforeCascade(timeoutMs, new BoundedJob.Deadline(timeoutMs), update, settle, cascade, stateStatement);
    }

    /** The clock seam: {@code deadline} is {@code timeoutMs} long. */
    static String beforeCascade(long timeoutMs, BoundedJob.Deadline deadline, LongFunction<BuildWait> update,
        LongFunction<String> settle, String cascade, String stateStatement)
    {
        BuildWait updated = update.apply(deadline.remainingMs());
        return updated != BuildWait.DRAINED ? refusal(updated, timeoutMs, cascade, stateStatement)
            : settle.apply(deadline.remainingMs());
    }

    /**
     * Opens a call that runs {@link #beforeCascade}: from before its pre-flight until its cascade has ended, or is
     * known never to start. Then a build is scheduled, so the changes made since the explicit ones, ours and those
     * of EDT's planning, are indexed and checked. It is pending in the manual build family until it ends, so every
     * wait for the workspace build covers it.
     *
     * @return the call's holds: the creator lets go on every exit, a cascade takes over with
     *         {@link SharedRelease#handOver()}
     */
    public static SharedRelease cascadeCall()
    {
        return new SharedRelease(BslIndexBuild::scheduleFollowUp);
    }

    private static void scheduleFollowUp()
    {
        if (BuildUtils.isAutoBuilding())
        {
            FOLLOW_UP.schedule();
        }
    }

    /**
     * The refusal of a cascade whose callers could not be read from a current index.
     *
     * @param outcome why the index is not known to be current
     * @param timeoutMs the budget that was given
     * @param cascade what would miss references, such as {@code "the rename"}
     * @param stateStatement what is known about the refused change, including punctuation
     * @return the retryable refusal
     */
    static String refusal(BuildWait outcome, long timeoutMs, String cascade, String stateStatement)
    {
        String why;
        String advice = "Please wait and retry."; //$NON-NLS-1$
        switch (outcome)
        {
        case SUSPENDED:
            why = "is pending, but EDT's job manager is suspended (EDT is still starting), so it " //$NON-NLS-1$
                + "cannot run"; //$NON-NLS-1$
            break;
        case FAILED:
            why = "ended canceled or with an error"; //$NON-NLS-1$
            advice = "Build the project (Project > Build Project, or clean_project), then retry."; //$NON-NLS-1$
            break;
        case INTERRUPTED:
            why = "could not be waited for: the call was interrupted"; //$NON-NLS-1$
            break;
        default:
            why = "did not finish within " + (timeoutMs / 1000) + "s"; //$NON-NLS-1$ //$NON-NLS-2$
            break;
        }
        return "Project is building: the workspace build that indexes the BSL modules " + why //$NON-NLS-1$
            + ", so references written since the last build (for example by write_module_source) " //$NON-NLS-1$
            + "would be missed by " + cascade + ". " + stateStatement + ' ' + advice; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** Whether a module file changed since it was opened; markers do not count. */
    interface ChangeWatch extends AutoCloseable
    {
        boolean changed();

        @Override
        void close();
    }

    private static ChangeWatch watchWorkspace()
    {
        AtomicBoolean changed = new AtomicBoolean();
        IResourceChangeListener listener = event -> {
            if (changesModule(event.getDelta()))
            {
                changed.set(true);
            }
        };
        IWorkspace workspace = ResourcesPlugin.getWorkspace();
        workspace.addResourceChangeListener(listener, IResourceChangeEvent.POST_CHANGE);
        return new ChangeWatch()
        {
            @Override
            public boolean changed()
            {
                return changed.get();
            }

            @Override
            public void close()
            {
                workspace.removeResourceChangeListener(listener);
            }
        };
    }

    static boolean changesModule(IResourceDelta delta)
    {
        if (delta == null)
        {
            return false;
        }
        if (BslModuleAddress.BSL_EXTENSION.equalsIgnoreCase('.' + delta.getFullPath().getFileExtension())
            && (delta.getKind() != IResourceDelta.CHANGED || (delta.getFlags() & ~IResourceDelta.MARKERS) != 0))
        {
            return true;
        }
        for (IResourceDelta child : delta.getAffectedChildren())
        {
            if (changesModule(child))
            {
                return true;
            }
        }
        return false;
    }

    /**
     * Builds the changes made so far, then waits for the automatic build Eclipse may skip, and builds again only
     * when a module changed in between.
     */
    static final class FollowUpJob extends Job
    {
        private final BooleanSupplier autoBuilding;
        private final Supplier<ChangeWatch> watch;
        private final ICoreRunnable build;
        private final Runnable awaitAutoBuild;

        FollowUpJob(BooleanSupplier autoBuilding, Supplier<ChangeWatch> watch, ICoreRunnable build,
            Runnable awaitAutoBuild)
        {
            super("Index the BSL modules changed by a refactoring"); //$NON-NLS-1$
            this.autoBuilding = autoBuilding;
            this.watch = watch;
            this.build = build;
            this.awaitAutoBuild = awaitAutoBuild;
            setSystem(true);
            setPriority(Job.BUILD);
        }

        @Override
        public boolean belongsTo(Object family)
        {
            return family == ResourcesPlugin.FAMILY_MANUAL_BUILD;
        }

        @Override
        protected IStatus run(IProgressMonitor monitor)
        {
            if (!autoBuilding.getAsBoolean())
            {
                return Status.OK_STATUS;
            }
            try (ChangeWatch changes = watch.get())
            {
                build.run(monitor);
                awaitAutoBuild.run();
                if (changes.changed())
                {
                    build.run(monitor);
                }
                return Status.OK_STATUS;
            }
            catch (OperationCanceledException e)
            {
                return Status.CANCEL_STATUS;
            }
            catch (CoreException e)
            {
                return e.getStatus();
            }
        }
    }
}
