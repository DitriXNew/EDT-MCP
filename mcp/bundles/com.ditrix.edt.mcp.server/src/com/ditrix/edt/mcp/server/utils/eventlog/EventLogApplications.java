/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.eventlog;

import java.util.ArrayList;
import java.util.List;

import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.ApplicationSupport;
import com.ditrix.edt.mcp.server.utils.InfobaseSessionSupport;
import com.ditrix.edt.mcp.server.utils.eventlog.EventLogLocator.Resolution;
import com.ditrix.edt.mcp.server.utils.eventlog.EventLogLocator.SelectResult;
import com.e1c.g5.dt.applications.IApplication;
import com.e1c.g5.dt.applications.infobases.IInfobaseApplication;

final class EventLogApplications
{
    private EventLogApplications() { }

    static SelectResult selectInfobase(List<IApplication> apps, String applicationId, String projectName)
    {
        List<IApplication> infobases = new ArrayList<>();
        List<IApplication> servers = new ArrayList<>();
        classify(apps, infobases, servers);
        List<IApplication> candidates = new ArrayList<>(infobases);
        candidates.addAll(servers);
        if (applicationId != null && !applicationId.trim().isEmpty())
        {
            return byId(candidates, applicationId.trim(), projectName);
        }
        if (candidates.isEmpty())
        {
            return SelectResult.failed(ToolResult.error(
                "No infobase applications found in project '" + projectName //$NON-NLS-1$
                    + "'. The event log is stored per infobase; create/associate a FILE infobase " //$NON-NLS-1$
                    + "(see create_infobase) or pass logDir to point at a 1Cv8Log directory " //$NON-NLS-1$
                    + "directly.").toJson()); //$NON-NLS-1$
        }
        if (candidates.size() > 1)
        {
            String kinds;
            if (servers.isEmpty())
            {
                kinds = " infobase applications"; //$NON-NLS-1$
            }
            else if (infobases.isEmpty())
            {
                kinds = " standalone server applications"; //$NON-NLS-1$
            }
            else
            {
                kinds = " infobase and standalone server applications"; //$NON-NLS-1$
            }
            return SelectResult.failed(ToolResult.error(
                "Project '" + projectName + "' has " + candidates.size() + kinds //$NON-NLS-1$ //$NON-NLS-2$
                    + "; pass applicationId to select one. Available IDs: " //$NON-NLS-1$
                    + joinIds(candidates) + " (see get_applications).").toJson()); //$NON-NLS-1$
        }
        return SelectResult.of(candidates.get(0));
    }

    private static void classify(List<IApplication> apps, List<IApplication> infobases, List<IApplication> servers)
    {
        if (apps != null)
        {
            for (IApplication app : apps)
            {
                if (app instanceof IInfobaseApplication) infobases.add(app);
                else if (InfobaseSessionSupport.appliesTo(app)) servers.add(app);
            }
        }
    }

    static Resolution resolveSelected(String projectName, String applicationId,
        ApplicationSupport.InheritedApplications found, ApplicationSupport.PinnedTarget target)
    {
        List<IApplication> apps = found.applications();
        String inheritedFrom = found.inheritedFromProject();
        SelectResult sel = selectInfobase(apps, applicationId, inheritedFrom == null ? projectName : inheritedFrom);
        if (sel.errorJson != null)
        {
            return Resolution.failed(ApplicationSupport.markInherited(sel.errorJson, projectName,
                inheritedFrom, null));
        }
        // Every listing above is a bounded wait - the project's own as much as its base's: the shared
        // re-check confirms, right before a log is read, that the request still resolves the way it did when
        // it was pinned (project open, same kind, same base). A project with applications of its own is
        // checked too; only the base-specific parts of the check do not apply to it.
        String stale = EventLogLocator.targetChanged(target, found, sel.app.getId());
        if (stale != null)
        {
            return Resolution.failed(ApplicationSupport.markInherited(ToolResult.error(stale
                + " No event log was read.").toJson(), projectName, inheritedFrom, null)); //$NON-NLS-1$
        }
        // An ordinary infobase and a standalone server (wst-server) take the same selection and the same
        // re-check above; only where the log directory comes from differs.
        Resolution resolved = sel.app instanceof IInfobaseApplication
            ? EventLogLocator.fromInfobaseReference(((IInfobaseApplication)sel.app).getInfobase())
            : EventLogLocator.fromStandaloneServer(sel.app);
        return resolved.withInheritedFrom(projectName, inheritedFrom);
    }

    private static SelectResult byId(List<IApplication> candidates, String wanted, String projectName)
    {
        for (IApplication candidate : candidates)
        {
            if (wanted.equals(candidate.getId()))
            {
                return SelectResult.of(candidate);
            }
        }
        return SelectResult.failed(ToolResult.error(
            "Infobase application '" + wanted + "' not found in project '" + projectName //$NON-NLS-1$ //$NON-NLS-2$
                + "'. Use get_applications to list available application IDs.").toJson()); //$NON-NLS-1$
    }

    /** Joins the infobase application ids for an ambiguity message. */
    private static String joinIds(List<IApplication> infobases)
    {
        StringBuilder ids = new StringBuilder();
        for (IApplication ib : infobases)
        {
            if (ids.length() > 0)
            {
                ids.append(", "); //$NON-NLS-1$
            }
            ids.append(ib.getId());
        }
        return ids.toString();
    }
}
