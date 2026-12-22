/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.git;

import static com.ditrix.edt.mcp.server.tools.git.SetBranchInfobaseTool.applyResolved;

import java.util.Collection;
import java.util.Optional;

import org.eclipse.core.resources.IProject;

import com._1c.g5.v8.dt.core.platform.IDependentProject;
import com._1c.g5.v8.dt.core.platform.IExtensionProject;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationManager;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.ApplicationSupport;
import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com.ditrix.edt.mcp.server.utils.InfobaseAccessSupport;
import com.e1c.g5.dt.applications.IApplication;
import com.e1c.g5.dt.applications.IApplicationManager;

/** Resolves a project application and the extensions that share its bindings. */
final class BranchApplication
{
    private BranchApplication()
    {
    }

    static String apply(IProject project, String branch, String applicationId, boolean attach, boolean setDefault)
    {
        IInfobaseAssociationManager assocManager = EdtAccess.applications().getInfobaseAssociationManager();
        if (assocManager == null)
        {
            return ToolResult.error("IInfobaseAssociationManager service is not available.").toJson(); //$NON-NLS-1$
        }

        ApplicationReferenceResolution appRef = resolveApplicationReference(project, applicationId);
        if (appRef.error() != null)
        {
            return appRef.error();
        }
        return applyResolved(new ProjectBindings(assocManager,
            EdtAccess.applications().getInfobaseAssociationContextProvider(), () -> dependentExtensionProjects(project),
            project), branch, applicationId, appRef.reference(), attach, setDefault);
    }

    /**
     * The extension projects EDT's association handler also acts on when a binding of {@code project} is
     * removed: {@code IDependentProject.getDependent(project, getProjects(IExtensionProject.class))}, the
     * same collection EDT builds.
     *
     * @throws IllegalStateException when the project manager service is not available
     */
    private static Collection<IProject> dependentExtensionProjects(IProject project)
    {
        IV8ProjectManager projectManager = EdtAccess.projects().getV8ProjectManager();
        if (projectManager == null)
        {
            throw new IllegalStateException("IV8ProjectManager service is not available"); //$NON-NLS-1$
        }
        return IDependentProject.getDependent(project, projectManager.getProjects(IExtensionProject.class));
    }

    /**
     * Resolves {@code applicationId} to an {@link IApplication} (mirrors how
     * {@code SetInfobaseCredentialsTool} / {@code CreateLaunchConfigTool} resolve an
     * applicationId) and then its {@link InfobaseReference} via
     * {@link InfobaseAccessSupport#resolveInfobaseReference(IApplication)}.
     */
    private static ApplicationReferenceResolution resolveApplicationReference(IProject project, String applicationId)
    {
        IApplicationManager appManager = EdtAccess.applications().getApplicationManager();
        if (appManager == null)
        {
            return ApplicationReferenceResolution.error(ToolResult.error(
                ApplicationSupport.MANAGER_UNAVAILABLE + ". EDT may still be starting up — retry " //$NON-NLS-1$
                + "in a moment.").toJson()); //$NON-NLS-1$
        }
        // Bounded (#622): an unbounded lookup would hold this call open with nothing bound.
        ApplicationSupport.BoundedRead<Optional<IApplication>> read =
            ApplicationSupport.getApplicationBounded(appManager, project, applicationId,
                ApplicationSupport.LOOKUP_TIMEOUT_MS);
        if (!read.concluded())
        {
            Log.warning("set_branch_infobase: " + read.deadlineFailure()); //$NON-NLS-1$
            return ApplicationReferenceResolution.error(ToolResult.error("Could not resolve application '" //$NON-NLS-1$
                + applicationId + "': " + read.deadlineFailure() //$NON-NLS-1$
                + ". Nothing was bound.").toJson()); //$NON-NLS-1$
        }
        Optional<IApplication> appOpt;
        try
        {
            appOpt = read.valueOrRethrow();
        }
        catch (Exception e) // NOSONAR EDT application lookup — surface as an actionable error
        {
            Log.error("set_branch_infobase: error resolving application '" + applicationId + "'", e); //$NON-NLS-1$ //$NON-NLS-2$
            return ApplicationReferenceResolution.error(ToolResult.error("Could not resolve application '" //$NON-NLS-1$
                + applicationId + "': " + e.getMessage()).toJson()); //$NON-NLS-1$
        }
        if (appOpt.isEmpty())
        {
            return ApplicationReferenceResolution.error(ToolResult.error("Application not found: " + applicationId //$NON-NLS-1$
                + ". Use get_applications to get valid application IDs.").toJson()); //$NON-NLS-1$
        }
        InfobaseReference ref = InfobaseAccessSupport.resolveInfobaseReference(appOpt.get());
        if (ref == null)
        {
            return ApplicationReferenceResolution.error(ToolResult.error("Application '" + applicationId //$NON-NLS-1$
                + "' has no infobase reference — it cannot be bound to a branch context.").toJson()); //$NON-NLS-1$
        }
        return ApplicationReferenceResolution.resolved(ref);
    }

    /**
     * Outcome of {@link #resolveApplicationReference}: either the resolved
     * {@link InfobaseReference}, or an actionable error tool-result JSON.
     */
    private static final class ApplicationReferenceResolution
    {
        private final InfobaseReference reference;

        private final String error;

        private ApplicationReferenceResolution(InfobaseReference reference, String error)
        {
            this.reference = reference;
            this.error = error;
        }

        static ApplicationReferenceResolution resolved(InfobaseReference reference)
        {
            return new ApplicationReferenceResolution(reference, null);
        }

        static ApplicationReferenceResolution error(String error)
        {
            return new ApplicationReferenceResolution(null, error);
        }

        InfobaseReference reference()
        {
            return reference;
        }

        String error()
        {
            return error;
        }
    }
}
