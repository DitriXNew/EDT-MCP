/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.infobase;

import java.util.List;

import org.eclipse.core.resources.IProject;

import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationManager;
import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseManager;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.ApplicationSupport;
import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.utils.StandaloneServerSupport;
import com.e1c.g5.dt.applications.IApplication;
import com.e1c.g5.dt.applications.IApplicationManager;

/** Resolves the target application by id or by an exact supported display name. */
final class InfobaseDeletionTarget
{
    private InfobaseDeletionTarget()
    {
    }

    /** Infobase application type ID. */
    static final String INFOBASE_APP_TYPE = "com.e1c.g5.dt.applications.type.infobase"; //$NON-NLS-1$

    /**
     * Resolves the configuration project and the platform services needed for a file-infobase
     * deletion (read-only). Returns a {@link DeleteContext} whose {@code error} field carries the
     * tool-result JSON for the SAME early-return cases the inline code produced (project missing /
     * closed, {@code IApplicationManager} / {@code IInfobaseAssociationManager} unavailable);
     * otherwise {@code error} is {@code null} and the service fields are populated. The optional
     * {@code ibManager} (only needed for deleteRegistration) may be {@code null} with no error.
     */
    static DeleteContext resolveContext(String projectName)
    {
        ProjectContext ctx = ProjectContext.of(projectName);
        if (!ctx.exists())
        {
            return DeleteContext.failed(ToolResult.error(
                ProjectContext.notFoundMessage(projectName)).toJson());
        }
        if (!ctx.isOpen())
        {
            return DeleteContext.failed(
                ToolResult.error("Project is closed: " + projectName).toJson()); //$NON-NLS-1$
        }

        IApplicationManager appManager = EdtAccess.applications().getApplicationManager();
        if (appManager == null)
        {
            return DeleteContext.failed(
                ToolResult.error(ApplicationSupport.MANAGER_UNAVAILABLE).toJson()); //$NON-NLS-1$
        }

        IInfobaseAssociationManager assocManager =
            EdtAccess.applications().getInfobaseAssociationManager();
        if (assocManager == null)
        {
            return DeleteContext.failed(ToolResult.error(
                "IInfobaseAssociationManager service is not available.").toJson()); //$NON-NLS-1$
        }

        // ibManager is optional — only needed for deleteRegistration=true; null checked at use.
        IInfobaseManager ibManager = EdtAccess.applications().getInfobaseManager();

        return DeleteContext.of(ctx.project(), appManager, assocManager, ibManager);
    }

    /**
     * Finds the application to remove (read-only) either by {@code applicationId} (exact lookup) or,
     * when no id is given, by {@code infobaseName} among the project's file-infobase OR
     * standalone-server applications. Returns a {@link TargetApplication} whose {@code error} field
     * carries the tool-result JSON for the SAME early-return cases the inline code produced
     * (application id not found, error listing applications, name not found); otherwise {@code error}
     * is {@code null} and {@code app} is the resolved application.
     *
     * <p>Both reads are BOUNDED (#622). This resolution names what a DESTRUCTIVE call is about to
     * delete, so an expired deadline refuses with its own wording rather than fall into either
     * not-found branch.
     */
    static TargetApplication resolveTargetApplication(IApplicationManager appManager,
            IProject project, String projectName, String applicationId, String infobaseName)
    {
        return resolveTargetApplication(appManager, project, projectName, applicationId,
            infobaseName, ApplicationSupport.LOOKUP_TIMEOUT_MS);
    }

    /** Same resolution with an explicit deadline for the two bounded application reads. */
    static TargetApplication resolveTargetApplication(IApplicationManager appManager,
            IProject project, String projectName, String applicationId, String infobaseName,
            long timeoutMs)
    {
        if (applicationId != null && !applicationId.isEmpty())
        {
            ApplicationSupport.ApplicationResolution resolved = ApplicationSupport.resolveApplication(
                appManager, project, applicationId, timeoutMs,
                failure -> ToolResult.error("Could not resolve application '" + applicationId
                    + "' for project '" + projectName + "': " + failure + ". Nothing was deleted.").toJson(),
                ToolResult.error("Application not found: '" + applicationId + "' for project '"
                    + projectName + "'. Use get_applications to list available application IDs.").toJson());
            return resolved.errorJson() == null ? TargetApplication.of(resolved.application())
                : TargetApplication.failed(resolved.errorJson());
        }

        return findByName(appManager, project, projectName, infobaseName, timeoutMs);
    }

    private static TargetApplication findByName(IApplicationManager appManager, IProject project, String projectName,
        String infobaseName, long timeoutMs)
    {
        // Find by display name among the project's infobase-type OR standalone-server applications.
        IApplication targetApp = null;
        ApplicationSupport.BoundedRead<List<IApplication>> listRead =
            ApplicationSupport.getApplicationsBounded(appManager, project, timeoutMs);
        if (!listRead.concluded())
        {
            return TargetApplication.failed(ToolResult.error("Error listing applications: " //$NON-NLS-1$
                + listRead.deadlineFailure() + ". Nothing was deleted.").toJson()); //$NON-NLS-1$
        }
        try
        {
            List<IApplication> apps = listRead.valueOrRethrow();
            if (apps == null)
            {
                return TargetApplication.failed(ToolResult.error(
                    "EDT returned no application list; retry get_applications before deleting. Nothing was deleted.").toJson()); //$NON-NLS-1$
            }
            targetApp = matchingApplication(apps, infobaseName);
        }
        catch (Exception e)
        {
            return TargetApplication.failed(
                ToolResult.error("Error listing applications: " + e.getMessage()).toJson()); //$NON-NLS-1$
        }
        if (targetApp == null)
        {
            return TargetApplication.absent(ToolResult.error("Infobase with name '" + infobaseName //$NON-NLS-1$
                + "' not found in project '" + projectName //$NON-NLS-1$
                + "'. Use get_applications to list available infobases.").toJson()); //$NON-NLS-1$
        }
        return TargetApplication.of(targetApp);
    }

    private static IApplication matchingApplication(List<IApplication> apps, String infobaseName)
    {
        for (IApplication app : apps)
        {
            String appTypeId = app.getType() != null ? app.getType().getId() : null;
            if (infobaseName.equals(app.getName())
                && (INFOBASE_APP_TYPE.equals(appTypeId)
                    || StandaloneServerSupport.WST_SERVER_APP_TYPE.equals(appTypeId)))
            {
                return app;
            }
        }
        return null;
    }

    /**
     * Holder for the project + platform services resolved by {@link #resolveContext(String)}. When
     * {@code error} is non-null it carries a ready tool-result JSON and the other fields are unset;
     * otherwise {@code error} is {@code null} and the fields are populated (ibManager may be null).
     */
    static final class DeleteContext
    {
        final String error;
        final IProject project;
        final IApplicationManager appManager;
        final IInfobaseAssociationManager assocManager;
        final IInfobaseManager ibManager;

        private DeleteContext(String error, IProject project, IApplicationManager appManager,
                IInfobaseAssociationManager assocManager, IInfobaseManager ibManager)
        {
            this.error = error;
            this.project = project;
            this.appManager = appManager;
            this.assocManager = assocManager;
            this.ibManager = ibManager;
        }

        static DeleteContext failed(String error)
        {
            return new DeleteContext(error, null, null, null, null);
        }

        static DeleteContext of(IProject project, IApplicationManager appManager,
                IInfobaseAssociationManager assocManager, IInfobaseManager ibManager)
        {
            return new DeleteContext(null, project, appManager, assocManager, ibManager);
        }
    }

    /**
     * Holder for the application resolved by
     * {@link #resolveTargetApplication(IApplicationManager, IProject, String, String, String)}. When
     * {@code error} is non-null it carries a ready tool-result JSON and {@code app} is {@code null};
     * otherwise {@code error} is {@code null} and {@code app} is the resolved application.
     */
    static final class TargetApplication
    {
        final String error;
        final IApplication app;
        final boolean nameAbsent;

        private TargetApplication(String error, IApplication app, boolean nameAbsent)
        {
            this.error = error;
            this.app = app;
            this.nameAbsent = nameAbsent;
        }

        static TargetApplication failed(String error)
        {
            return new TargetApplication(error, null, false);
        }

        static TargetApplication absent(String error)
        {
            return new TargetApplication(error, null, true);
        }

        static TargetApplication of(IApplication app)
        {
            return new TargetApplication(null, app, false);
        }
    }
}
