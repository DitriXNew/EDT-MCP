/**
 * MCP Server for EDT
 * Copyright (C) 2026 Diversus23 (https://github.com/Diversus23)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.NullProgressMonitor;

import com.ditrix.edt.mcp.server.host.Log;
import com._1c.g5.v8.derived.IDerivedDataManager;
import com._1c.g5.v8.dt.core.platform.IConfigurationProject;
import com._1c.g5.v8.dt.core.platform.IExtensionProject;
import com._1c.g5.v8.dt.core.platform.IV8Project;
import com.ditrix.edt.mcp.server.utils.PreLaunchChangeTracker.PrepareSnapshot;

/** Recomputation and derived data barriers for a launch. */
public final class LaunchBuildPreparation
{
    private LaunchBuildPreparation() { }

    /**
     * Waits for the incremental build and derived-data computations of the
     * launch's project <em>and every extension project that depends on it</em>
     * to settle before the pre-launch DB update runs.
     *
     * <p>This closes a stale-extension race: after a test module inside an
     * <strong>extension</strong> ({@code .cfe}) is edited, EDT schedules an
     * asynchronous incremental rebuild of that extension. The rebuild lives in a
     * <em>separate</em> {@link IProject} from the launch's configuration project,
     * so the application's update state can read "ready" while the extension is
     * still being rebuilt and exported. The pre-launch update then either no-ops
     * or pushes the stale {@code .cfe} into the infobase, so the first test run
     * executes the old extension and a freshly added test is silently missing —
     * only a second run (after the rebuild settled) picks it up.
     *
     * <p>Thin wrapper over {@link #recomputeAndSettle(Collection)} for the full
     * launch-project-plus-extensions scope, preserved so existing callers/tests
     * keep working. Prefer {@link #recomputeAndSettle(Collection)} +
     * {@link LaunchUpdateScope#resolveUpdateScope(IProject, String)} for a narrowable scope.
     *
     * @param launchProject the configuration project the launch targets
     */
    public static void waitForLaunchBuildSettled(IProject launchProject)
    {
        if (launchProject == null || !launchProject.exists() || !launchProject.isOpen())
        {
            return;
        }
        recomputeAndSettle(LaunchExtensionProjects.collectLaunchAndExtensionProjects(launchProject));
    }

    /**
     * Forces a derived-data recompute of the given projects and then waits for the
     * workspace build and per-project derived data to settle, so a freshly edited
     * <strong>extension</strong> ({@code .cfe}) is regenerated and exported to disk
     * before the pre-launch DB update reads the application's update state.
     *
     * <p>This is the FORCE lever the stale-extension fix needs. The previous pre-launch chain
     * only <em>waited</em> for derived data, but the wait returns immediately when
     * nothing is scheduled — so a stale extension {@code .cfe} was never
     * regenerated and {@code appManager.update(...)} simply consumed the existing
     * (stale) export artifact. {@link IDerivedDataManager#recomputeAll()} — EDT's
     * forced derived-data recompute — forces the extension's model, and thus its
     * {@code .cfe}, to be rebuilt before the update.
     *
     * <p>Sequence:
     * <ol>
     *   <li>schedule {@code recomputeAll()} for EVERY project first (so all rebuilds
     *       are queued before we start blocking on any of them);</li>
     *   <li>drain the workspace-wide build job families once via
     *       {@link BuildUtils#waitForBuildJobs};</li>
     *   <li>wait on each project's derived data via {@link BuildUtils#waitForDerivedData}.</li>
     * </ol>
     *
     * <p>Null-safe and defensive: a {@code null}/closed project, or unavailable EDT
     * services ({@code IDtProjectManager}, {@code IDerivedDataManagerProvider}, the
     * per-project {@code IDtProject} or {@code IDerivedDataManager}), make the
     * recompute a per-project no-op. Nothing here is allowed to throw into the
     * launch hot path — failures are logged and the loop continues.
     *
     * @param projects projects to force-recompute and settle (may be {@code null} or
     *            contain {@code null}/closed entries — all skipped)
     */
    public static void recomputeAndSettle(Collection<IProject> projects)
    {
        if (projects == null || projects.isEmpty())
        {
            return;
        }

        // Phase 1: schedule a forced recompute for every open project up front,
        // so all extension rebuilds are queued before we start blocking, via the
        // standard IDtProjectManager -> IDerivedDataManagerProvider ->
        // IDerivedDataManager.recomputeAll() chain.
        for (IProject project : projects)
        {
            if (!isOpen(project))
            {
                continue;
            }
            if (!forceRecompute(project))
            {
                // The recompute did not run (no EDT service, or it threw and was
                // swallowed above). Keep the project dirty so the preparation
                // cannot certify content that was never regenerated: markPrepared's
                // conditional remove then fails and the marker is erased.
                PreLaunchChangeTracker.markDirty(project.getName());
                Log.info("Pre-launch: recompute did not run for " //$NON-NLS-1$
                    + project.getName() + " - it stays dirty for the next launch"); //$NON-NLS-1$
            }
        }

        // Phase 2: drain the workspace-wide build job families once. This is not
        // project-scoped, so it covers the extension's incremental rebuild
        // regardless of which project owns it.
        BuildUtils.waitForBuildJobs(new NullProgressMonitor());

        // Phase 3: wait on each project's derived data so the recomputed model
        // (and the regenerated .cfe) is fully exported before the DB update runs.
        for (IProject project : projects)
        {
            if (!isOpen(project))
            {
                continue;
            }
            BuildUtils.waitForDerivedData(project);
        }
    }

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
        settleOpenProjects(open, phaseSink);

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

    private static void settleOpenProjects(List<IProject> open, Consumer<String> phaseSink)
    {
        if (!open.isEmpty())
        {
            phaseSink.accept(LaunchLifecycleUtils.PHASE_SETTLE);
            BuildUtils.waitForBuildJobs(new NullProgressMonitor());
        }
        for (IProject project : open)
        {
            if (!BuildUtils.awaitDerivedData(project))
            {
                throw preparationIncomplete(project);
            }
        }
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
