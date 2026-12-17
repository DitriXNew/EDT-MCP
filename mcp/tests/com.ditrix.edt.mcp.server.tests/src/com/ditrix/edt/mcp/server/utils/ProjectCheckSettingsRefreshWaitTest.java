// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import org.junit.Before;
import org.junit.Test;

import com.ditrix.edt.mcp.server.protocol.McpConstants;

/** project_checks bounds the .settings refresh's wait for its rule (#1352). */
public class ProjectCheckSettingsRefreshWaitTest
{
    private static final long BOUND_MS = 30_000L;

    private final long[] now = { 0L };
    private final int[] polls = { 0 };
    private final IProject project = mock(IProject.class);
    private final IFolder settings = mock(IFolder.class);

    private WriteStartGate gate()
    {
        return WriteStartGate.of(() -> now[0] >= BOUND_MS, () -> true, BOUND_MS);
    }

    @Before
    public void setUp() throws Exception
    {
        when(project.getName()).thenReturn("Demo"); //$NON-NLS-1$
        when(project.getFolder(".settings")).thenReturn(settings); //$NON-NLS-1$
        // The refresh rule is held for the given polls of 10 s each; the platform throws once its monitor cancels.
        doAnswer(call -> {
            IProgressMonitor monitor = call.getArgument(1);
            while (polls[0] > 0)
            {
                if (monitor.isCanceled())
                {
                    throw new OperationCanceledException();
                }
                polls[0]--;
                now[0] += 10_000L;
            }
            return null;
        }).when(settings).refreshLocal(eq(IResource.DEPTH_ONE), any(IProgressMonitor.class));
    }

    @Test
    public void aRefreshHeldPastTheBoundBeforeTheChangeRefusesWithNothingChanged() throws Exception
    {
        polls[0] = 10;

        String error = ProjectCheckSettingsSupport.refreshSettings(project, false, gate());

        assertTrue(error, error.contains(McpConstants.NOTHING_RAN_RETRY_IS_SAFE));
        assertTrue(error, error.contains("Nothing was changed.")); //$NON-NLS-1$
        assertTrue(error, error.contains(".settings of project 'Demo'")); //$NON-NLS-1$
        // Released: the next call refreshes as before.
        polls[0] = 0;
        now[0] = 0L;
        assertNull(ProjectCheckSettingsSupport.refreshSettings(project, false, gate()));
        verify(settings, times(2)).refreshLocal(eq(IResource.DEPTH_ONE), any(IProgressMonitor.class));
    }

    @Test
    public void aRefreshHeldPastTheBoundAfterTheChangeIsTheAppliedWarning() throws Exception
    {
        polls[0] = 10;

        String warning = ProjectCheckSettingsSupport.refreshSettings(project, true, gate());

        assertTrue(warning, warning.startsWith("Check settings were applied")); //$NON-NLS-1$
        assertTrue(warning, warning.contains("poll get_project_errors")); //$NON-NLS-1$
        assertFalse(warning, warning.contains(McpConstants.NOTHING_RAN));
    }

    @Test
    public void aFreeRefreshAnswersNothing() throws Exception
    {
        assertNull(ProjectCheckSettingsSupport.refreshSettings(project, false, gate()));
        assertNull(ProjectCheckSettingsSupport.refreshSettings(project, true, gate()));
    }
}
