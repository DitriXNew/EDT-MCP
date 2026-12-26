/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.Collection;

import org.eclipse.core.resources.IProject;

import com.ditrix.edt.mcp.server.host.Log;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.core.platform.IDependentProject;
import com._1c.g5.v8.dt.core.platform.IDtProject;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;

/**
 * Resolves a project's BM model and reports the state where EDT has a project but has not registered its
 * model (or its model service is unavailable), without claiming why or for how long.
 * <p>
 * A non-null {@link IBmModelManager} does not imply that {@link IBmModelManager#getModel(IProject)}
 * returns a model. This happens while a project is initializing or its model is being recreated. BM
 * callers must refuse the operation before passing that null into a transaction or an EDT service.
 */
public final class BmModelResolver
{
    /** Recovery when waiting for the project's model does not help. */
    public static final String MODEL_RECOVERY = "run clean_project on it or close and reopen the project in EDT"; //$NON-NLS-1$

    private BmModelResolver()
    {
        // Utility class
    }

    /**
     * Resolves the model through the currently registered EDT service.
     *
     * @param project the project whose model is required
     * @return an available model or an unavailable result naming the project
     */
    public static Resolution resolve(IProject project)
    {
        IBmModelManager modelManager = EdtAccess.projects().getBmModelManager();
        return resolve(project, modelManager);
    }

    /**
     * Resolves the model through an explicit manager. This overload keeps the null-return contract
     * independently testable without an OSGi service registry.
     *
     * @param project the project whose model is required
     * @param modelManager the manager, or {@code null} while the service is unavailable
     * @return an available model or an unavailable result naming the project
     */
    public static Resolution resolve(IProject project, IBmModelManager modelManager)
    {
        if (project == null || modelManager == null)
        {
            return Resolution.unavailable(projectName(project), modelManager == null);
        }
        IBmModel model = modelManager.getModel(project);
        return model == null ? Resolution.unavailable(project.getName()) : Resolution.available(model);
    }

    /** Resolves a DT project using the manager's DT-project lookup, preserving that project's identity. */
    public static Resolution resolveDtProject(IDtProject project, IBmModelManager modelManager)
    {
        if (project == null || modelManager == null)
        {
            return Resolution.unavailable(projectName(project == null ? null : project.getWorkspaceProject()),
                modelManager == null);
        }
        IBmModel model = modelManager.getModel(project);
        return model == null ? Resolution.unavailable(projectName(project.getWorkspaceProject()))
            : Resolution.available(model);
    }

    /**
     * Verifies every model EDT's mdclass refactoring will use: the target project and each dependent
     * project. EDT's refactoring core maps dependent projects through {@code getModel(...)} without
     * filtering nulls, then immediately calls {@code model.getId()}. Checking the same dependency set
     * here turns that platform NPE into a controlled refusal.
     *
     * @param project the project containing the refactoring target
     * @return an available result, or an unavailable result naming the first project without a model
     */
    public static Resolution resolveForRefactoring(IProject project)
    {
        IBmModelManager modelManager = EdtAccess.projects().getBmModelManager();
        Resolution target = resolve(project, modelManager);
        if (!target.isAvailable())
        {
            return target;
        }

        IV8ProjectManager projectManager = EdtAccess.projects().getV8ProjectManager();
        if (projectManager == null)
        {
            return Resolution.unavailable(projectName(project), true);
        }

        try
        {
            Collection<IProject> dependentProjects =
                IDependentProject.getDependent(project, projectManager.getProjects());
            return resolveDependentModels(target, modelManager, dependentProjects);
        }
        catch (RuntimeException e)
        {
            Log.error("Could not verify BM models required by a refactoring for project '" //$NON-NLS-1$
                + projectName(project) + "'", e); //$NON-NLS-1$
            return Resolution.unavailable(projectName(project), true);
        }
    }

    /** Package-visible test seam for EDT's dependent-project collection. */
    static Resolution resolveForRefactoring(IProject project, IBmModelManager modelManager,
        Collection<IProject> dependentProjects)
    {
        Resolution target = resolve(project, modelManager);
        if (!target.isAvailable())
        {
            return target;
        }
        return resolveDependentModels(target, modelManager, dependentProjects);
    }

    private static Resolution resolveDependentModels(Resolution target, IBmModelManager modelManager,
        Collection<IProject> dependentProjects)
    {
        if (dependentProjects == null)
        {
            return target;
        }
        for (IProject dependentProject : dependentProjects)
        {
            Resolution dependent = resolve(dependentProject, modelManager);
            if (!dependent.isAvailable())
            {
                return dependent;
            }
        }
        return target;
    }

    private static String projectName(IProject project)
    {
        return project == null ? "<unknown>" : project.getName(); //$NON-NLS-1$
    }

    /** Result of resolving the target model and, when requested, its refactoring dependencies. */
    public static final class Resolution
    {
        private final IBmModel model;
        private final String unavailableProjectName;
        private final boolean registrationUnknown;

        private Resolution(IBmModel model, String unavailableProjectName, boolean registrationUnknown)
        {
            this.model = model;
            this.unavailableProjectName = unavailableProjectName;
            this.registrationUnknown = registrationUnknown;
        }

        private static Resolution available(IBmModel model)
        {
            return new Resolution(model, null, false);
        }

        private static Resolution unavailable(String projectName)
        {
            return new Resolution(null, projectName, false);
        }

        /** @param registrationUnknown the service that answers registration was missing or failed */
        private static Resolution unavailable(String projectName, boolean registrationUnknown)
        {
            return new Resolution(null, projectName, registrationUnknown);
        }

        /**
         * @return whether the EDT service that registers models was unavailable or failed, so whether the model
         *     is registered is unknown (as opposed to "EDT answered: not registered")
         */
        public boolean isRegistrationUnknown()
        {
            return registrationUnknown;
        }

        /** @return whether a non-null model is available for every checked project */
        public boolean isAvailable()
        {
            return model != null;
        }

        /**
         * @return the target project's model; valid only when {@link #isAvailable()} is {@code true}
         */
        public IBmModel getModel()
        {
            return model;
        }

        /** @return the project whose BM model is unavailable, or {@code null} when available */
        public String getUnavailableProjectName()
        {
            return unavailableProjectName;
        }

        /**
         * Builds the actionable error for a refused operation.
         *
         * @param operationName the MCP tool the caller may retry
         * @param stateStatement what is known about the refused mutation, including punctuation
         * @return a value-naming message that says what is known (not registered, or unknown), that the cause
         *     and duration are unknown, and what the agent can check before retrying
         */
        public String actionableError(String operationName, String stateStatement)
        {
            String what = registrationUnknown
                ? "EDT's model service is unavailable, so whether the model is registered is unknown." //$NON-NLS-1$
                : "EDT has no BM model registered for it."; //$NON-NLS-1$
            return "BM model is not available for project '" + unavailableProjectName + "': " + what + " " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + stateStatement + " The cause and how long it lasts are unknown: it is normal for a few seconds " //$NON-NLS-1$
                + "while EDT starts or restarts the project, but it may also persist. Call list_projects: its " //$NON-NLS-1$
                + "lifecycle shows contextStarted, restartPending and bmModelRegistered for the project. Retry " //$NON-NLS-1$
                + operationName + " once it reads 'ready'; if the model stays unregistered, " + MODEL_RECOVERY + "."; //$NON-NLS-1$ //$NON-NLS-2$
        }
    }
}
