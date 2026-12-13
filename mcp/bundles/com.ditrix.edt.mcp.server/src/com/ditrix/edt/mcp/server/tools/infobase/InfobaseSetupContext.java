/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.infobase;

import java.util.function.Supplier;

import org.eclipse.core.resources.IProject;

import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationManager;
import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseManager;
import com._1c.g5.v8.dt.platform.services.core.infobases.InfobaseAssociationContext;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.ApplicationSupport;
import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.e1c.g5.dt.applications.IApplicationManager;

/** Resolves project services and detects a context change during setup. */
final class InfobaseSetupContext
{
    private InfobaseSetupContext()
    {
    }

    static final class ContextChangedException extends IllegalStateException
    {
        private static final long serialVersionUID = 1L;
    }

    static Runnable contextGuard(InfobaseAssociationContext associationContext,
        Supplier<InfobaseAssociationContext> currentContext)
    {
        return () -> {
            boolean matches;
            try
            {
                matches = associationContext.equals(currentContext.get());
            }
            catch (Exception unavailable)
            {
                matches = false;
            }
            if (!matches)
            {
                throw new ContextChangedException();
            }
        };
    }

    record ApplicationContext(IProject project, IApplicationManager manager, String error) { }

    static ApplicationContext resolveApplicationContext(String projectName)
    {
        ProjectContext context = ProjectContext.of(projectName);
        return resolveApplicationContext(projectName, context.exists() ? context.project() : null,
            () -> EdtAccess.applications().getApplicationManager());
    }

    static ApplicationContext resolveApplicationContext(String projectName, IProject project,
            Supplier<IApplicationManager> managerLookup)
    {
        if (project == null)
        {
            return new ApplicationContext(null, null,
                ToolResult.error(ProjectContext.notFoundMessage(projectName)).toJson());
        }
        if (!project.isOpen())
        {
            return new ApplicationContext(null, null, ToolResult.error("Project is closed: " + projectName //$NON-NLS-1$
                + ". Open the project in EDT first.").toJson()); //$NON-NLS-1$
        }
        IApplicationManager manager = managerLookup.get();
        return manager == null
            ? new ApplicationContext(null, null,
                ToolResult.error(ApplicationSupport.MANAGER_UNAVAILABLE).toJson()) //$NON-NLS-1$
            : new ApplicationContext(project, manager, null);
    }

    /**
     * Resolves the configuration project and the platform services needed for a file-infobase
     * creation (read-only). Returns a {@link CreateContext} whose {@code error} field carries the
     * tool-result JSON for the SAME early-return cases the inline code produced (project missing /
     * closed; {@code IApplicationManager} / {@code IInfobaseManager} / {@code IInfobaseAssociationManager}
     * unavailable); otherwise {@code error} is {@code null} and the service fields are populated.
     */
    static CreateContext resolveCreateContext(String projectName)
    {
        ApplicationContext application = resolveApplicationContext(projectName);
        if (application.error() != null)
        {
            return CreateContext.failed(application.error());
        }

        IInfobaseManager ibManager = EdtAccess.applications().getInfobaseManager();
        if (ibManager == null)
        {
            return CreateContext.failed(ToolResult.error("IInfobaseManager service is not available. " //$NON-NLS-1$
                + "Ensure EDT platform-services are running.").toJson()); //$NON-NLS-1$
        }

        IInfobaseAssociationManager assocManager =
            EdtAccess.applications().getInfobaseAssociationManager();
        if (assocManager == null)
        {
            return CreateContext.failed(ToolResult.error(
                "IInfobaseAssociationManager service is not available. " //$NON-NLS-1$
                + "Ensure EDT platform-services are running.").toJson()); //$NON-NLS-1$
        }

        return CreateContext.of(application.project(), application.manager(), ibManager, assocManager);
    }

    /**
     * Holder for the project + platform services resolved by {@link #resolveCreateContext(String)}.
     * When {@code error} is non-null it carries a ready tool-result JSON and the other fields are unset;
     * otherwise {@code error} is {@code null} and the fields are populated.
     */
    static final class CreateContext
    {
        final String error;
        final IProject project;
        final IApplicationManager appManager;
        final IInfobaseManager ibManager;
        final IInfobaseAssociationManager assocManager;

        private CreateContext(String error, IProject project, IApplicationManager appManager,
                IInfobaseManager ibManager, IInfobaseAssociationManager assocManager)
        {
            this.error = error;
            this.project = project;
            this.appManager = appManager;
            this.ibManager = ibManager;
            this.assocManager = assocManager;
        }

        static CreateContext failed(String error)
        {
            return new CreateContext(error, null, null, null, null);
        }

        static CreateContext of(IProject project, IApplicationManager appManager,
                IInfobaseManager ibManager, IInfobaseAssociationManager assocManager)
        {
            return new CreateContext(null, project, appManager, ibManager, assocManager);
        }
    }
}
