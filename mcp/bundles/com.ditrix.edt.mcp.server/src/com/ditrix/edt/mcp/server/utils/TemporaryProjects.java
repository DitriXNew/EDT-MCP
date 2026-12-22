// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import java.util.Collection;
import java.util.List;
import java.util.Objects;

import com._1c.g5.v8.dt.core.platform.IDtProject;
import com._1c.g5.v8.dt.core.platform.IV8Project;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import com._1c.g5.v8.dt.core.platform.IWorkspaceOrchestrator;

/**
 * The projects EDT keeps outside the workspace, which it makes for comparisons.
 * <p>
 * One that is listed but not started is normal while a comparison opens, and EDT operations wait for it. It is permanent
 * when the start was abandoned, and then every operation that locks all listed projects fails.
 */
public final class TemporaryProjects
{
    private TemporaryProjects()
    {
    }

    /**
     * @return the temporary projects EDT lists and has not started, each as its id and the project it was made
     *     for; empty also when EDT cannot be asked
     */
    public static List<String> unstarted()
    {
        EdtAccess.Projects edt = EdtAccess.projects();
        IV8ProjectManager projects = edt == null ? null : edt.getV8ProjectManager();
        IWorkspaceOrchestrator orchestrator = edt == null ? null : edt.getWorkspaceOrchestrator();
        return projects == null || orchestrator == null ? List.of()
            : unstarted(projects.getProjects(), orchestrator);
    }

    /** {@link #unstarted()} over the projects EDT lists and the service that starts them. */
    static List<String> unstarted(Collection<? extends IV8Project> listed, IWorkspaceOrchestrator orchestrator)
    {
        return listed.stream()
            .map(IV8Project::getDtProject)
            .filter(Objects::nonNull)
            .filter(project -> project.getWorkspaceProject() == null && !orchestrator.isStarted(project))
            .map(TemporaryProjects::describe)
            .toList();
    }

    private static String describe(IDtProject project)
    {
        return project.getId() + " (made for " + project.getName() + ')'; //$NON-NLS-1$
    }
}
