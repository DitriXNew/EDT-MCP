/**
 * MCP Server for EDT
 * Copyright (C) 2026 Diversus23 (https://github.com/Diversus23)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.LongFunction;
import java.util.stream.Collectors;

import org.eclipse.core.resources.IProject;

import com.ditrix.edt.mcp.server.host.Log;
import com._1c.g5.v8.derived.IDerivedDataManager;
import com._1c.g5.v8.dt.core.platform.IConfigurationProject;
import com._1c.g5.v8.dt.core.platform.IExtensionProject;
import com._1c.g5.v8.dt.core.platform.IV8Project;
import com.ditrix.edt.mcp.server.utils.BuildUtils.BuildWait;
import com.ditrix.edt.mcp.server.utils.PreLaunchChangeTracker.PrepareSnapshot;

/** Recomputation and derived data barriers for a launch. */
public final class LaunchBuildPreparation
{
    /**
     * Bound on the workspace build drain of a preparation (#1352). The preparation runs as a background job that no
     * call waits for beyond its short per-call budget, so the bound matches the derived-data wait that follows.
     */
    static final long BUILD_SETTLE_TIMEOUT_MS = 5L * 60 * 1000;

    /** Bound on each open project's derived-data wait of a preparation; it joins a wait already out. */
    static final long DERIVED_DATA_SETTLE_TIMEOUT_MS = 5L * 60 * 1000;

    private LaunchBuildPreparation() { }

    /**
     * Forces a derived-data recompute for a single open project via the standard
     * {@code IDtProjectManager -> IDerivedDataManagerProvider -> IDerivedDataManager}
     * chain. Any missing EDT service makes this a no-op for the project, and a
     * {@link RuntimeException} is logged and swallowed — a recompute failure must
     * never abort the launch hot path.
     *
     * <p>It must, however, never be MISTAKEN FOR A DONE recompute: the caller marks
     * a project whose recompute did not run as dirty again, so the preparation
     * cannot record this content state as prepared and the next launch retries.
     * Without that, a swallowed failure plus a lagging {@code UPDATED} would store a
     * "prepared" marker for sources that were never regenerated, and every later
     * launch — in this session and in every future one — would ship the stale
     * {@code .cfe}.
     *
     * @param project an open project (callers guard {@code null}/closed projects)
     * @return {@code true} when {@code recomputeAll()} was actually issued
     */
    private static boolean forceRecompute(IProject project)
    {
        try
        {
            IDerivedDataManager ddManager = BuildUtils.resolveDerivedDataManager(project);
            if (ddManager == null)
            {
                return false;
            }
            Log.info("Pre-launch: forcing derived-data recompute for project: " //$NON-NLS-1$
                + project.getName());
            ddManager.recomputeAll();
            return true;
        }
        catch (RuntimeException e)
        {
            // A recompute failure must never abort the launch — log and move on.
            Log.error("Error forcing derived-data recompute for " //$NON-NLS-1$
                + project.getName(), e);
            return false;
        }
    }

    /**
     * Takes the persistent fingerprint/generation snapshot, then drains EDT's existing
     * incremental contexts. POST_CHANGE registers changed resources directly with the derived-data
     * manager even with auto-build disabled; waiting processes those contexts and their dependent
     * segments without enrolling unrelated forms. No explicit segment ids are needed.
     *
     * <p>Only dirty extensions retain the full recompute required to regenerate their .cfe.
     * Unchanged projects retain the persisted-fingerprint fast path across EDT restarts.
     * The caller marks the snapshot prepared only after the infobase update succeeds.
     *
     * @param projects the resolved update scope
     * @return the snapshot captured before any preparation work
     * @throws IllegalStateException if preparation cannot prove derived-data completion
     */
    public static PrepareSnapshot recomputeAndSettleIfDirty(Collection<IProject> projects)
    {
        return recomputeAndSettleIfDirty(projects, phase -> {
            // No sink: the caller does not report progress.
        });
    }

    /**
     * Same contract as {@link #recomputeAndSettleIfDirty(Collection)}, additionally publishing
     * the stage it is entering to {@code phaseSink}.
     *
     * <p>The sink is fed from HERE, not from the caller, because this is where the gate decides.
     * {@link LaunchLifecycleUtils#PHASE_RECOMPUTE} is published only for dirty extensions and {@link LaunchLifecycleUtils#PHASE_SETTLE}
     * for the incremental drain, so a label can only name work this call is really about to do. A
     * caller publishing "recompute" before handing the scope over would be guessing, and it
     * guessed wrong for every unchanged project — the whole of #310.
     *
     * @param projects scope after {@link LaunchUpdateScope#resolveUpdateScope} has been applied
     *            (may be {@code null} or empty — returns empty snapshot, publishes nothing)
     * @param phaseSink receives the label of each stage as it is entered; never {@code null}
     * @return the snapshot taken before the recompute (see the single-argument overload)
     */
    public static PrepareSnapshot recomputeAndSettleIfDirty(Collection<IProject> projects,
            Consumer<String> phaseSink)
    {
        return recomputeAndSettleIfDirty(projects, phaseSink, BuildUtils::awaitWorkspaceBuild);
    }

    /**
     * {@link #recomputeAndSettleIfDirty(Collection, Consumer)} with the workspace build drain supplied, given the
     * milliseconds it may wait; package-visible for tests.
     */
    static PrepareSnapshot recomputeAndSettleIfDirty(Collection<IProject> projects, Consumer<String> phaseSink,
            LongFunction<BuildWait> buildDrain)
    {
        // Take the snapshot BEFORE the recompute so any change arriving during
        // the recompute stores a HIGHER generation in DIRTY; markPrepared's
        // conditional remove will then leave that entry in place.
        PrepareSnapshot snapshot = PreLaunchChangeTracker.snapshot(projects);

        if (projects == null || projects.isEmpty())
        {
            return snapshot;
        }

        List<IProject> open = new ArrayList<>();
        List<IProject> fullRecompute = new ArrayList<>();
        collectBuildProjects(projects, snapshot, open, fullRecompute);

        boolean changed = open.stream().anyMatch(snapshot::isDirty);
        if (!changed)
        {
            Log.info("Pre-launch: all " + open.size() //$NON-NLS-1$
                + " project(s) up-to-date — skipping recompute"); //$NON-NLS-1$
        }
        else
        {
            Log.info("Pre-launch: draining incremental derived data; forced recompute only for extensions: [" //$NON-NLS-1$
                + fullRecompute.stream().map(IProject::getName).collect(Collectors.joining(", ")) + "]"); //$NON-NLS-1$ //$NON-NLS-2$
        }

        recomputeExtensions(fullRecompute, phaseSink);
        settleOpenProjects(open, phaseSink, buildDrain);

        return snapshot;
    }

    private static boolean isOpen(IProject project)
    {
        return project != null && project.exists() && project.isOpen();
    }

    private static void collectBuildProjects(Collection<IProject> projects, PrepareSnapshot snapshot,
            List<IProject> open, List<IProject> fullRecompute)
    {
        for (IProject project : projects)
        {
            if (!isOpen(project))
            {
                continue;
            }
            if (!snapshot.hasSynchronizedSources(project))
            {
                throw preparationIncomplete(project);
            }
            open.add(project);
            if (snapshot.isDirty(project))
            {
                IV8Project v8Project = ExtensionOriginUtils.resolveV8Project(project);
                if (v8Project instanceof IExtensionProject)
                {
                    fullRecompute.add(project);
                }
                else if (!(v8Project instanceof IConfigurationProject))
                {
                    // An unavailable project kind cannot prove an extension's .cfe is fresh.
                    throw preparationIncomplete(project);
                }
            }
        }
    }

    private static void recomputeExtensions(List<IProject> fullRecompute, Consumer<String> phaseSink)
    {
        if (!fullRecompute.isEmpty())
        {
            phaseSink.accept(LaunchLifecycleUtils.PHASE_RECOMPUTE);
            for (IProject project : fullRecompute)
            {
                if (!forceRecompute(project))
                {
                    throw preparationIncomplete(project);
                }
            }
        }
    }

    private static void settleOpenProjects(List<IProject> open, Consumer<String> phaseSink,
            LongFunction<BuildWait> buildDrain)
    {
        if (!open.isEmpty())
        {
            phaseSink.accept(LaunchLifecycleUtils.PHASE_SETTLE);
            BuildWait build = drainBuild(buildDrain, BUILD_SETTLE_TIMEOUT_MS);
            if (build != BuildWait.DRAINED)
            {
                throw buildIncomplete(open, build);
            }
        }
        for (IProject project : open)
        {
            if (BuildUtils.awaitDerivedDataJoining(project, DERIVED_DATA_SETTLE_TIMEOUT_MS)
                != BuildUtils.DerivedDataState.COMPUTED)
            {
                throw preparationIncomplete(project);
            }
        }
    }

    /**
     * Drains the workspace build within {@code budgetMs}. A build that ended failed stops a pass before later builds
     * are joined, so the drain is repeated in what is left of the budget; only {@link BuildWait#DRAINED} settles.
     */
    static BuildWait drainBuild(LongFunction<BuildWait> buildDrain, long budgetMs)
    {
        BoundedJob.Deadline deadline = new BoundedJob.Deadline(budgetMs);
        BuildWait build = buildDrain.apply(budgetMs);
        while (build == BuildWait.FAILED)
        {
            long remaining = deadline.remainingMs();
            if (remaining <= 0)
            {
                return BuildWait.FAILED;
            }
            build = buildDrain.apply(remaining);
        }
        return build;
    }

    /** The workspace build did not finish: every open project stays dirty, so nothing is certified. */
    private static IllegalStateException buildIncomplete(List<IProject> open, BuildWait build)
    {
        open.forEach(project -> PreLaunchChangeTracker.markDirty(project.getName()));
        String why;
        switch (build)
        {
        case TIMED_OUT:
            why = "did not finish within " + BUILD_SETTLE_TIMEOUT_MS / 1000L + " s"; //$NON-NLS-1$ //$NON-NLS-2$
            break;
        case FAILED:
            why = "ended canceled or with an error"; //$NON-NLS-1$
            break;
        default:
            why = "could not be waited for (" + build.name().toLowerCase(Locale.ROOT) + ")"; //$NON-NLS-1$ //$NON-NLS-2$
            break;
        }
        return new IllegalStateException("Pre-launch preparation incomplete: the workspace build " + why //$NON-NLS-1$
            + ". The infobase was not updated. Wait for EDT's build to finish and retry; " //$NON-NLS-1$
            + "check the EDT log if it stays busy."); //$NON-NLS-1$
    }

    private static IllegalStateException preparationIncomplete(IProject project)
    {
        PreLaunchChangeTracker.markDirty(project.getName());
        return new IllegalStateException("Pre-launch derived data did not complete for project '" //$NON-NLS-1$
            + project.getName() + "' (source synchronization, project services or computations). " //$NON-NLS-1$
            + "The infobase was not updated. Wait for EDT's project computations to finish and retry; " //$NON-NLS-1$
            + "check the EDT log if the project remains busy."); //$NON-NLS-1$
    }
}
