// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;

import org.eclipse.core.resources.IProject;
import org.junit.Test;

import com._1c.g5.v8.dt.core.platform.IDtProject;
import com._1c.g5.v8.dt.core.platform.IV8Project;
import com._1c.g5.v8.dt.core.platform.IWorkspaceOrchestrator;

/** Which listed projects count as temporary ones EDT has not started. */
public class TemporaryProjectsTest
{
    private final IWorkspaceOrchestrator orchestrator = mock(IWorkspaceOrchestrator.class);

    @Test
    public void onlyAProjectOutsideTheWorkspaceThatIsNotStartedIsNamed()
    {
        IV8Project workspaceProject = project("Main", mock(IProject.class), false); //$NON-NLS-1$
        IV8Project started = project("Main.virtual.3", null, true); //$NON-NLS-1$
        IV8Project leftover = project("Main.virtual.4", null, false); //$NON-NLS-1$
        IV8Project withoutDtProject = mock(IV8Project.class);

        assertEquals(List.of("Main.virtual.4 (made for Main)"), //$NON-NLS-1$
            TemporaryProjects.unstarted(List.of(workspaceProject, started, leftover, withoutDtProject), orchestrator));
    }

    private IV8Project project(String id, IProject workspaceProject, boolean started)
    {
        IDtProject dtProject = mock(IDtProject.class);
        when(dtProject.getId()).thenReturn(id);
        when(dtProject.getName()).thenReturn("Main"); //$NON-NLS-1$
        when(dtProject.getWorkspaceProject()).thenReturn(workspaceProject);
        when(orchestrator.isStarted(dtProject)).thenReturn(started);
        IV8Project project = mock(IV8Project.class);
        when(project.getDtProject()).thenReturn(dtProject);
        return project;
    }
}
