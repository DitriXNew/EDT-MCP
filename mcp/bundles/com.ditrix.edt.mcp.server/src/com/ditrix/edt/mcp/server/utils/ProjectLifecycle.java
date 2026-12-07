// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.jobs.Job;
import com._1c.g5.v8.dt.core.lifecycle.IDtProjectResourceLifecycleBootstrap;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.core.platform.IDtProject;
import com._1c.g5.v8.dt.core.platform.IDtProjectManager;
import com.ditrix.edt.mcp.server.Activator;
import com.ditrix.edt.mcp.server.protocol.McpConstants;

/**
 * One cheap, read-only snapshot of a project's EDT lifecycle (#1106): whether EDT holds the project, whether its
 * context is started, whether a restart is about to happen or running, and whether its BM model is registered.
 * {@code list_projects} renders it; the metadata writers refuse on it before any settle, consent, SWT work or BM
 * transaction.
 *
 * <p>Every fact is read the way the rest of the plugin already reads it ({@code getDtProject},
 * {@code isStarted}, the restart queue through {@code isDtProjectScheduledToRestart} and the restart jobs through
 * {@link RestartJobFailureSignal#restarts}, {@code getModel}). Nothing waits, nothing opens a transaction, and no
 * derived-data or cached model-sync flag is read (#699). A read that fails or a service that is missing yields
 * {@code null} = unknown, which is never shown or treated as {@code false}. EDT publishes no exact startup phase
 * (only coarse service states), so none is reported.
 */
public final class ProjectLifecycle
{
    /** The derived lifecycle phase; its {@link #value()} is the wire value. */
    public enum Phase
    {
        /** Missing, closed or not an EDT project: lifecycle does not apply. */
        NOT_APPLICABLE("notApplicable"), //$NON-NLS-1$
        /** A restart request for it (or its base) is queued, or a restart job that reaches it has not ended. */
        RESTARTING("restarting"), //$NON-NLS-1$
        /** An EDT-nature project EDT does not hold (no DtProject) and no restart is known to be pending. */
        NOT_STARTED("notStarted"), //$NON-NLS-1$
        /** EDT holds the project but reports its context as not started. */
        STARTING("starting"), //$NON-NLS-1$
        /** EDT reports the context started. */
        STARTED("started"), //$NON-NLS-1$
        /** The facts needed to tell the phase could not be read. */
        UNKNOWN("unknown"); //$NON-NLS-1$

        private final String value;

        Phase(String value)
        {
            this.value = value;
        }

        public String value()
        {
            return value;
        }
    }

    /** The platform reads, a seam for headless tests. Every method answers {@code null} when it cannot tell. */
    public interface Platform
    {
        boolean existsAndOpen(IProject project);

        /** Whether the persistent description carries an EDT (BM-model) nature. */
        Boolean hasEdtNature(IProject project);

        /** Whether EDT holds a DtProject for it; {@code null} when the project manager is unavailable. */
        Boolean dtProjectRegistered(IProject project);

        Boolean contextStarted(IProject project);

        Boolean restartPending(IProject project);

        Boolean bmModelRegistered(IProject project);
    }

    /** The production reads. */
    public static final Platform PLATFORM = new EdtPlatform();

    /** An immutable reading. */
    public static final class Snapshot
    {
        private final boolean applicable;
        private final Boolean dtProjectRegistered;
        private final Boolean contextStarted;
        private final Boolean restartPending;
        private final Boolean bmModelRegistered;

        Snapshot(boolean applicable, Boolean dtProjectRegistered, Boolean contextStarted, Boolean restartPending,
            Boolean bmModelRegistered)
        {
            this.applicable = applicable;
            this.dtProjectRegistered = dtProjectRegistered;
            this.contextStarted = contextStarted;
            this.restartPending = restartPending;
            this.bmModelRegistered = bmModelRegistered;
        }

        static Snapshot notApplicable()
        {
            return new Snapshot(false, null, null, null, null);
        }

        public boolean isApplicable()
        {
            return applicable;
        }

        public Boolean dtProjectRegistered()
        {
            return dtProjectRegistered;
        }

        public Boolean contextStarted()
        {
            return contextStarted;
        }

        public Boolean restartPending()
        {
            return restartPending;
        }

        public Boolean bmModelRegistered()
        {
            return bmModelRegistered;
        }

        /** The phase: a definite restart first, then registration, then the context state. */
        public Phase phase()
        {
            if (!applicable)
            {
                return Phase.NOT_APPLICABLE;
            }
            if (Boolean.TRUE.equals(restartPending))
            {
                return Phase.RESTARTING;
            }
            if (Boolean.FALSE.equals(dtProjectRegistered))
            {
                return Phase.NOT_STARTED;
            }
            if (Boolean.TRUE.equals(dtProjectRegistered) && Boolean.FALSE.equals(contextStarted))
            {
                return Phase.STARTING;
            }
            if (Boolean.TRUE.equals(dtProjectRegistered) && Boolean.TRUE.equals(contextStarted))
            {
                return Phase.STARTED;
            }
            return Phase.UNKNOWN;
        }

        /**
         * The machine form for {@code list_projects}: {@code phase} and, for an EDT project, each fact as
         * {@code true}/{@code false} or the string {@code "unknown"}.
         */
        public Map<String, Object> toMap()
        {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("phase", phase().value()); //$NON-NLS-1$
            if (applicable)
            {
                map.put("dtProjectRegistered", fact(dtProjectRegistered)); //$NON-NLS-1$
                map.put("contextStarted", fact(contextStarted)); //$NON-NLS-1$
                map.put("restartPending", fact(restartPending)); //$NON-NLS-1$
                map.put("bmModelRegistered", fact(bmModelRegistered)); //$NON-NLS-1$
            }
            return map;
        }

        /** One sentence with the same facts, for the Markdown reason cell; {@code null} when not applicable. */
        public String describe()
        {
            if (!applicable)
            {
                return null;
            }
            return "Lifecycle: " + phase().value() //$NON-NLS-1$
                + " (context started: " + text(contextStarted) //$NON-NLS-1$
                + ", restart pending: " + text(restartPending) //$NON-NLS-1$
                + ", BM model registered: " + text(bmModelRegistered) + ")"; //$NON-NLS-1$ //$NON-NLS-2$
        }

        /**
         * The writers' refusal: only for a DEFINITE incompatible lifecycle (a restart pending, or a registered
         * context EDT reports not started). Unknown facts, a stranded context without a pending restart and a
         * started context whose model is momentarily missing return {@code null}: the existing specific errors
         * and the bounded settle handle them.
         *
         * @param projectName the project named in the call
         * @param operationName the tool that did not run
         * @return the refusal, ending with the transient retry rule, or {@code null}
         */
        public String writeRefusalOrNull(String projectName, String operationName)
        {
            switch (phase())
            {
                case RESTARTING:
                    return "EDT is restarting project '" + projectName + "': a restart request for it or its base " //$NON-NLS-1$ //$NON-NLS-2$
                        + "is queued, or a project-restart job that reaches it has not ended (clean_project, a " //$NON-NLS-1$
                        + "base change or EDT itself). " + McpConstants.NOTHING_RAN + " " + operationName //$NON-NLS-1$ //$NON-NLS-2$
                        + " was refused before any change. " + describe() //$NON-NLS-1$
                        + ". Poll list_projects until the project reads 'ready'. Please wait and retry."; //$NON-NLS-1$
                case STARTING:
                    return "EDT has not finished starting the context of project '" + projectName //$NON-NLS-1$
                        + "' (EDT holds the project, but its context has not reached the STARTED state yet). " //$NON-NLS-1$
                        + McpConstants.NOTHING_RAN + " " + operationName //$NON-NLS-1$
                        + " was refused before any change. " + describe() //$NON-NLS-1$
                        + ". Poll list_projects until the project reads 'ready'; if it stays 'starting', run " //$NON-NLS-1$
                        + "clean_project on it or close and reopen the project in EDT. Please wait and retry."; //$NON-NLS-1$
                default:
                    return null;
            }
        }

        private static Object fact(Boolean value)
        {
            return value == null ? "unknown" : value; //$NON-NLS-1$
        }

        private static String text(Boolean value)
        {
            return value == null ? "unknown" : value.toString(); //$NON-NLS-1$
        }
    }

    private ProjectLifecycle()
    {
        // Utility class
    }

    /** Reads the snapshot of a project through the production platform. */
    public static Snapshot read(IProject project)
    {
        return read(project, PLATFORM);
    }

    /** Reads the snapshot of the named project; a blank name or a missing/closed project is not applicable. */
    public static Snapshot read(String projectName)
    {
        if (projectName == null || projectName.isBlank())
        {
            return Snapshot.notApplicable();
        }
        try
        {
            return read(ProjectContext.of(projectName).project(), PLATFORM);
        }
        catch (RuntimeException e)
        {
            Activator.logInfo("Cannot read the lifecycle of project '" + projectName + "': " + e); //$NON-NLS-1$ //$NON-NLS-2$
            return Snapshot.notApplicable();
        }
    }

    /**
     * Reads the snapshot through {@code platform}. A project EDT holds, or one with an EDT nature, is applicable;
     * a plain or unreadable project is not (its own resolver error stays in charge).
     */
    public static Snapshot read(IProject project, Platform platform)
    {
        if (project == null || !platform.existsAndOpen(project))
        {
            return Snapshot.notApplicable();
        }
        Boolean registered = platform.dtProjectRegistered(project);
        if (!Boolean.TRUE.equals(registered) && !Boolean.TRUE.equals(platform.hasEdtNature(project)))
        {
            return Snapshot.notApplicable();
        }
        return new Snapshot(true, registered, platform.contextStarted(project), platform.restartPending(project),
            platform.bmModelRegistered(project));
    }

    /**
     * The writers' pre-gate on the named project (see {@link Snapshot#writeRefusalOrNull}).
     *
     * @return the refusal text, or {@code null} to go on
     */
    public static String writeRefusalOrNull(String projectName, String operationName)
    {
        return read(projectName).writeRefusalOrNull(projectName, operationName);
    }

    private static final class EdtPlatform implements Platform
    {
        @Override
        public boolean existsAndOpen(IProject project)
        {
            return project.exists() && project.isOpen();
        }

        @Override
        public Boolean hasEdtNature(IProject project)
        {
            return ProjectStateChecker.hasBmModelProjectNature(project);
        }

        @Override
        public Boolean dtProjectRegistered(IProject project)
        {
            IDtProjectManager manager = dtProjectManager();
            if (manager == null)
            {
                return null;
            }
            try
            {
                return manager.getDtProject(project) != null;
            }
            catch (RuntimeException e)
            {
                return null;
            }
        }

        @Override
        public Boolean contextStarted(IProject project)
        {
            return ProjectStateChecker.readStarted(Activator.getDefault(), project);
        }

        /**
         * The queue is asked first, then the jobs: the watchdog moves a request from the queue into a job under
         * the lock the queue query takes (see {@link ProjectRestartBarrier}), so this order cannot miss the
         * hand-over. A request for the base restarts the project as its dependent.
         */
        @Override
        public Boolean restartPending(IProject project)
        {
            Activator activator = Activator.getDefault();
            IDtProjectManager manager = activator == null ? null : activator.getDtProjectManager();
            IDtProjectResourceLifecycleBootstrap bootstrap =
                activator == null ? null : activator.getDtProjectLifecycleBootstrap();
            if (manager == null || bootstrap == null)
            {
                return null;
            }
            try
            {
                IProject base = ExtensionOriginUtils.resolveBaseProject(project);
                if (queued(manager, bootstrap, project) || base != null && queued(manager, bootstrap, base))
                {
                    return Boolean.TRUE;
                }
                Collection<String> bases = base == null ? List.of() : List.of(base.getName());
                Job[] jobs = Job.getJobManager().find(null);
                if (jobs == null)
                {
                    return null;
                }
                for (Job job : jobs)
                {
                    if (job.getState() != Job.NONE && RestartJobFailureSignal.restarts(job, project.getName(), bases,
                        RestartJobFailureSignal::restartJobRoots, RestartJobFailureSignal::dependentsOf))
                    {
                        return Boolean.TRUE;
                    }
                }
                return Boolean.FALSE;
            }
            catch (RuntimeException e)
            {
                Activator.logInfo("Cannot read pending restarts of project '" + project.getName() + "': " + e); //$NON-NLS-1$ //$NON-NLS-2$
                return null;
            }
        }

        private static boolean queued(IDtProjectManager manager, IDtProjectResourceLifecycleBootstrap bootstrap,
            IProject project)
        {
            IDtProject dtProject = manager.getDtProject(project);
            return dtProject != null && bootstrap.isDtProjectScheduledToRestart(dtProject);
        }

        @Override
        public Boolean bmModelRegistered(IProject project)
        {
            Activator activator = Activator.getDefault();
            IBmModelManager manager = activator == null ? null : activator.getBmModelManager();
            if (manager == null)
            {
                return null;
            }
            try
            {
                return BmModelResolver.resolve(project, manager).isAvailable();
            }
            catch (RuntimeException e)
            {
                return null;
            }
        }

        private static IDtProjectManager dtProjectManager()
        {
            Activator activator = Activator.getDefault();
            return activator == null ? null : activator.getDtProjectManager();
        }
    }
}
