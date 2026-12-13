/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.fileexport;

import com.ditrix.edt.mcp.server.utils.LaunchApplications;
import java.util.Optional;

import org.eclipse.core.resources.IProject;

import com.ditrix.edt.mcp.server.utils.ApplicationSupport;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.ProgressReporter;
import com.ditrix.edt.mcp.server.utils.LaunchLifecycleUtils;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;
import com.ditrix.edt.mcp.server.utils.Refusals;
import com.e1c.g5.dt.applications.IApplication;
import com.e1c.g5.dt.applications.IApplicationManager;

import com.ditrix.edt.mcp.server.tools.fileexport.FileExport.Request;

/** Resolves the infobase application for the selected project. */
public final class FileExportApplications
{
    private FileExportApplications()
    {
    }

    static String resolveApplicationId(Request request, IApplicationManager manager,
        ProgressReporter progress)
    {
        if (request.applicationId != null)
        {
            return request.applicationId;
        }
        IProject project = request.target.configurationProject;
        LaunchLifecycleUtils.DefaultApplicationLookup lookup = LaunchApplications.resolveDefaultApplication(
            project, null, manager, FileExportPreparation.boundedBy(progress, ApplicationSupport.LOOKUP_TIMEOUT_MS));
        if (lookup.inconclusive())
        {
            throw new IllegalStateException("Could not resolve the default application of project '" //$NON-NLS-1$
                + project.getName() + "': " + lookup.failure() + ". Pass applicationId " //$NON-NLS-1$ //$NON-NLS-2$
                + "explicitly (get_applications lists them). Nothing was exported."); //$NON-NLS-1$
        }
        String id = trimToNull(lookup.id());
        if (id == null)
        {
            throw Refusals.state("Project '" + project.getName() + "' has no default application. " //$NON-NLS-1$ //$NON-NLS-2$
                + "Pass applicationId (get_applications lists them), or create an infobase with " //$NON-NLS-1$
                + "create_infobase. Nothing was exported."); //$NON-NLS-1$
        }
        return id;
    }

    static IApplication resolveApplication(IApplicationManager manager, IProject project,
        String applicationId, ProgressReporter progress) throws InterruptedException
    {
        ApplicationSupport.BoundedRead<Optional<IApplication>> read = ApplicationSupport
            .getApplicationBounded(manager, project, applicationId,
                FileExportPreparation.boundedBy(progress, ApplicationSupport.LOOKUP_TIMEOUT_MS));
        if (read.interrupted())
        {
            throw new InterruptedException("cancelled while resolving the application"); //$NON-NLS-1$
        }
        if (!read.concluded())
        {
            throw new IllegalStateException("Could not resolve application '" + applicationId //$NON-NLS-1$
                + "': " + read.deadlineFailure() + ". Nothing was exported."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        Optional<IApplication> application;
        try
        {
            application = read.valueOrRethrow();
        }
        catch (RuntimeException e)
        {
            throw new IllegalStateException("Could not resolve application '" + applicationId //$NON-NLS-1$
                + "' in project '" + project.getName() + "': " + PlatformFailures.describe(e) //$NON-NLS-1$ //$NON-NLS-2$
                + ". Check it with get_applications. Nothing was exported.", e); //$NON-NLS-1$
        }
        if (application.isEmpty())
        {
            throw Refusals.state("Application not found in project '" + project.getName() + "': " //$NON-NLS-1$ //$NON-NLS-2$
                + applicationId + ". Use get_applications for valid ids. Nothing was exported."); //$NON-NLS-1$
        }
        return application.get();
    }

    public static String trimToNull(String value)
    {
        if (value == null)
        {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
