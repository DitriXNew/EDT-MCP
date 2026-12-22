// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.problems;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com.ditrix.edt.mcp.server.ActivatorSwap;
import com.ditrix.edt.mcp.server.tools.impl.GetProblemSummaryTool;
import com.ditrix.edt.mcp.server.utils.MarkerIndexFixture;
import com.e1c.g5.v8.dt.check.settings.ICheckRepository;

/** An empty problem list of a project whose checks EDT skips does not read as clean. */
public class SkippedChecksNoteTest
{
    private static final String NAME = "SkippedChecksNoteTest"; //$NON-NLS-1$

    private static final String JVM_FLAG = "disableProjectChecks"; //$NON-NLS-1$

    private final IProject project = ResourcesPlugin.getWorkspace().getRoot().getProject(NAME);

    private final ICheckRepository repository = mock(ICheckRepository.class);

    private String savedFlag;

    @Before
    public void createProject() throws Exception
    {
        savedFlag = System.getProperty(JVM_FLAG);
        System.clearProperty(JVM_FLAG);
        project.create(new NullProgressMonitor());
        project.open(new NullProgressMonitor());
    }

    @After
    public void deleteProject() throws Exception
    {
        if (savedFlag == null)
        {
            System.clearProperty(JVM_FLAG);
        }
        else
        {
            System.setProperty(JVM_FLAG, savedFlag);
        }
        project.delete(true, true, new NullProgressMonitor());
    }

    /** The answers over the project, by name and over every open project. */
    private List<String> answers() throws Exception
    {
        try (ActivatorSwap swap = ActivatorSwap.install(a -> {
            when(a.getMarkerManager()).thenReturn(new MarkerIndexFixture().manager());
            when(a.getCheckRepository()).thenReturn(repository);
        }))
        {
            return List.of(ProjectProblems.getProjectErrors(NAME, null, null, List.of(), 100, false),
                ProjectProblems.getProjectErrors(null, null, null, List.of(), 100, false),
                GetProblemSummaryTool.getProblemSummary(NAME), GetProblemSummaryTool.getProblemSummary(null),
                new GetProblemSummaryTool().execute(Map.of("groupBy", "check"))); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    @Test
    public void theProjectSettingIsNamed() throws Exception
    {
        when(repository.isMassiveCheckProcessDisabled(project)).thenReturn(true);
        for (String answer : answers())
        {
            assertTrue(answer, answer.contains("Checks skipped: the setting 'Disable massive checks computation' is on " //$NON-NLS-1$
                + "in project(s) " + NAME + ", so problems may be missing from this answer.")); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    @Test
    public void theJvmFlagIsNamed() throws Exception
    {
        System.setProperty(JVM_FLAG, "true"); //$NON-NLS-1$
        for (String answer : answers())
        {
            assertTrue(answer, answer.contains("Checks skipped: EDT runs with project checks disabled")); //$NON-NLS-1$
        }
    }

    @Test
    public void nothingIsAddedWhenTheChecksRun() throws Exception
    {
        for (String answer : answers())
        {
            assertFalse(answer, answer.contains("Checks skipped")); //$NON-NLS-1$
        }
    }
}
