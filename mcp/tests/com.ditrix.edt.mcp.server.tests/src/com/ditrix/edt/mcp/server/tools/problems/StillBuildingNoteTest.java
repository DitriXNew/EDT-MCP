// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.problems;

import static org.junit.Assert.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;

import org.eclipse.core.resources.IProject;
import org.junit.Test;

/** An answer over every project names the projects whose markers are still being computed. */
public class StillBuildingNoteTest
{
    private static IProject project(String name, boolean open)
    {
        IProject project = mock(IProject.class);
        when(project.getName()).thenReturn(name);
        when(project.isOpen()).thenReturn(open);
        return project;
    }

    @Test
    public void onlyOpenBuildingProjectsAreNamed()
    {
        IProject trade = project("Trade", true); //$NON-NLS-1$
        IProject ready = project("Ready", true); //$NON-NLS-1$
        IProject closed = project("Closed", false); //$NON-NLS-1$
        List<String> names = ProblemWarnings.stillBuilding(new IProject[] {trade, ready, closed},
            p -> p != ready);
        assertEquals(List.of("Trade"), names); //$NON-NLS-1$
    }

    @Test
    public void theLineNamesThemAndNothingIsAddedWithoutThem()
    {
        StringBuilder md = new StringBuilder();
        ProblemWarnings.appendStillBuilding(md, List.of());
        assertEquals("", md.toString()); //$NON-NLS-1$
        ProblemWarnings.appendStillBuilding(md, List.of("Trade", "Ext")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("\n> \u26a0\ufe0f Still building (markers may be incomplete): Trade, Ext. " //$NON-NLS-1$
            + "Retry once the build ends.", md.toString()); //$NON-NLS-1$
    }
}
