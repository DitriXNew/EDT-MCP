// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.extension;

import static com.ditrix.edt.mcp.server.tools.extension.BaseProjectChange.RESTART_BUDGET_MS;
import static com.ditrix.edt.mcp.server.tools.extension.ParentJobs.runSetParentJob;
import static com.ditrix.edt.mcp.server.tools.impl.SetExtensionBaseProjectTool.NAME;

import java.util.Collection;

import com._1c.g5.v8.dt.core.platform.IConfigurationProject;
import com._1c.g5.v8.dt.core.platform.IExtensionProject;
import com._1c.g5.v8.dt.core.platform.IExtensionProjectManager;
import com._1c.g5.v8.dt.core.platform.IV8Project;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.ApplicationUpdateJobs;
import com.ditrix.edt.mcp.server.utils.BuildUtils;
import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com.ditrix.edt.mcp.server.utils.ExtensionOriginUtils;
import com.ditrix.edt.mcp.server.utils.McpJobs;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.utils.ProjectRestartBarrier;

/** The EDT-backed platform. */
final class EdtPlatform implements Platform
{
    /**
     * How long nothing may be about to restart the extension before its restart counts as over.
     *
     * <p>What EDT is known to be doing needs no such allowance: a restart request waiting in EDT's queue (for its
     * two-second watchdog, or because restarts are blocked) and a restart job are both observed for as long as
     * they exist ({@link ProjectRestartBarrier}). The quiet period covers only what cannot be observed - a request
     * that an event of the restart that has just ended is still about to make (EDT asks for a second restart when
     * the manifest delta is processed). Nothing in EDT tells that such an event is in flight, so this is a settle
     * time and not a proof: a request that comes later than this is still caught while the call waits for the
     * derived data (the stability pass of {@code settle}), but not after the answer was given.
     */
    static final long RESTART_QUIET_MS = 1_500L;

    private final BaseProjects projects = new EdtBaseProjects();
    private final BaseDependencies dependencies = new EdtBaseDependencies();

    @Override
    public BaseProjects projects()
    {
        return projects;
    }

    @Override
    public BaseDependencies dependencies()
    {
        return dependencies;
    }

    @Override
    public String runningUpdateJob(Collection<String> projects)
    {
        return ApplicationUpdateJobs.shared().runningJobIdForAnyProject(projects);
    }

    @Override
    public UpdateGate reserveUpdates(Collection<String> projects, String holder)
    {
        return UpdateGate.gateOf(ApplicationUpdateJobs.shared().reserve(projects, holder));
    }

    @Override
    public Restart prepareRestart(String extension, Collection<String> bases)
    {
        ProjectRestartBarrier barrier =
            ProjectRestartBarrier.prepare(ProjectContext.of(extension).project(), bases);
        if (barrier == null)
        {
            return null;
        }
        return new Restart()
        {
            @Override
            public boolean awaitRestart(long timeoutMs)
            {
                return barrier.awaitRestart(timeoutMs);
            }

            @Override
            public boolean awaitRestartJobs(long timeoutMs)
            {
                return barrier.awaitQuiet(timeoutMs, RESTART_QUIET_MS);
            }

            @Override
            public boolean restartPending()
            {
                return barrier.restartPending();
            }

            @Override
            public long lifecycleEvents()
            {
                return barrier.lifecycleEvents();
            }

            @Override
            public boolean hasFailed()
            {
                return barrier.hasFailed();
            }

            @Override
            public String failure()
            {
                return barrier.failure();
            }

            @Override
            public void close()
            {
                barrier.close();
            }
        };
    }

    @Override
    public void releaseAfterRestart(String extension, Collection<String> bases, Runnable release)
    {
        RestartJobs.releaseAfterRestart(this, extension, bases, RESTART_BUDGET_MS, release,
            McpJobs::schedule);
    }

    @Override
    public void setParent(String extension, String base, long timeoutMs, SetParentCall call, Runnable ended)
    {
        runSetParentJob(NAME + ": change the base project of " + extension, timeoutMs, //$NON-NLS-1$
            () -> {
                // Everything the manager call needs is resolved here, before it: a failure up to this
                // point is one of a call that did not enter the manager.
                IV8Project ext = ExtensionOriginUtils.resolveV8Project(ProjectContext.of(extension).project());
                IV8Project parent = ExtensionOriginUtils.resolveV8Project(ProjectContext.of(base).project());
                if (!(ext instanceof IExtensionProject) || !(parent instanceof IConfigurationProject))
                {
                    throw new IllegalStateException("EDT has not loaded '" + extension + "' or '" + base //$NON-NLS-1$ //$NON-NLS-2$
                        + "' as an extension and a configuration project"); //$NON-NLS-1$
                }
                IExtensionProjectManager manager = EdtAccess.projects().getExtensionProjectManager();
                if (manager == null)
                {
                    throw new IllegalStateException("EDT's extension project manager is not available"); //$NON-NLS-1$
                }
                return monitor -> manager.setParent((IExtensionProject)ext, (IConfigurationProject)parent,
                    monitor);
            }, call, ended, McpJobs::schedule);
    }

    @Override
    public boolean isStarted(String extension)
    {
        try
        {
            IV8Project v8 = ExtensionOriginUtils.resolveV8Project(ProjectContext.of(extension).project());
            return v8 != null && v8.getDtProject() != null
                && EdtAccess.projects().getWorkspaceOrchestrator().isStarted(v8.getDtProject());
        }
        catch (RuntimeException e)
        {
            Log.warning("Could not verify the restart of '" + extension + "': " + e.getMessage()); //$NON-NLS-1$ //$NON-NLS-2$
            return false;
        }
    }

    @Override
    public boolean awaitDerivedData(String extension, long timeoutMs)
    {
        // Bounded on this side: EDT's own timeout is not a limit (and one that is not positive is none).
        return BuildUtils.awaitDerivedDataWithin(ProjectContext.of(extension).project(),
            timeoutMs) == BuildUtils.DerivedDataState.COMPUTED;
    }
}
