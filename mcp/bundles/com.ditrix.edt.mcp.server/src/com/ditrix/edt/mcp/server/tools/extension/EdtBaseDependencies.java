// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.extension;

import java.util.ArrayList;
import java.util.List;

import com.ditrix.edt.mcp.server.utils.AdoptedBasePairs;
import com.ditrix.edt.mcp.server.utils.ApplicationSupport;
import com.ditrix.edt.mcp.server.utils.BmModelResolver;
import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.e1c.g5.dt.applications.IApplication;

import org.eclipse.core.resources.IProject;

final class EdtBaseDependencies implements BaseDependencies
{
    /** Deadline of one application listing. */
    static final long APPLICATIONS_TIMEOUT_MS = 10_000L;

    @Override
    public AdoptedBasePairs.Report adoptedReport(String extension, String base)
    {
        BmModelResolver.Resolution extensionModel = BmModelResolver.resolve(ProjectContext.of(extension).project());
        if (!extensionModel.isAvailable())
        {
            throw new IllegalStateException("the model of '" + extension + "' is not available"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        BmModelResolver.Resolution baseModel = BmModelResolver.resolve(ProjectContext.of(base).project());
        if (!baseModel.isAvailable())
        {
            throw new IllegalStateException("the model of '" + base + "' is not available"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return AdoptedBasePairs.report(extensionModel.getModel(), baseModel.getModel());
    }

    @Override
    public AppsView applications(String project, boolean inheriting)
    {
        try
        {
            var manager = EdtAccess.applications().getApplicationManager();
            if (manager == null)
            {
                return AppsView.unavailable("the application service is not available"); //$NON-NLS-1$
            }
            IProject handle = ProjectContext.of(project).project();
            if (inheriting)
            {
                ApplicationSupport.InheritedApplications found = ApplicationSupport.listApplicationsInheriting(
                    manager, handle, APPLICATIONS_TIMEOUT_MS, ApplicationSupport.EDT_DEPENDENT_PROJECTS);
                if (!found.concluded())
                {
                    return AppsView.unavailable(found.deadlineFailure());
                }
                String owner = found.inheritedFromProject() != null ? found.inheritedFromProject() : project;
                return new AppsView(owner, ids(found.applications()), null);
            }
            var own = ApplicationSupport.getApplicationsBounded(manager, handle, APPLICATIONS_TIMEOUT_MS);
            if (!own.concluded())
            {
                return AppsView.unavailable(own.deadlineFailure());
            }
            return new AppsView(project, ids(own.valueOrRethrow()), null);
        }
        catch (RuntimeException e)
        {
            return AppsView.unavailable(PlatformFailures.describe(e));
        }
    }

    private static List<String> ids(List<IApplication> applications)
    {
        List<String> ids = new ArrayList<>();
        if (applications != null)
        {
            for (IApplication application : applications)
            {
                ids.add(application.getId());
            }
        }
        return ids;
    }
}
