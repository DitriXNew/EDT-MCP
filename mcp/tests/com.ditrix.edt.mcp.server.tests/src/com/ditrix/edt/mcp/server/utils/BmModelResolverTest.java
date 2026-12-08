/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.never;

import java.util.Collections;

import org.eclipse.core.resources.IProject;
import org.junit.Test;

import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.core.platform.IDtProject;

/** Tests the transient null-model state independently of a live EDT service registry. */
public class BmModelResolverTest
{
    @Test
    public void testNullModelReturnsActionableResolutionNamingProject()
    {
        IProject project = project("TestConfiguration"); //$NON-NLS-1$
        IBmModelManager manager = mock(IBmModelManager.class);
        when(manager.getModel(project)).thenReturn(null);

        BmModelResolver.Resolution result = BmModelResolver.resolve(project, manager);

        assertFalse(result.isAvailable());
        assertEquals("TestConfiguration", result.getUnavailableProjectName()); //$NON-NLS-1$
        assertFalse(result.isRegistrationUnknown());
        assertEquals("BM model is not available for project 'TestConfiguration': EDT has no BM model " //$NON-NLS-1$
            + "registered for it. Nothing was deleted. " //$NON-NLS-1$
            + "The cause and how long it lasts are unknown: it is normal for a few seconds while EDT starts or " //$NON-NLS-1$
            + "restarts the project, but it may also persist. Call list_projects: its lifecycle shows " //$NON-NLS-1$
            + "contextStarted, restartPending and bmModelRegistered for the project. Retry delete_metadata once it " //$NON-NLS-1$
            + "reads 'ready'; if the model stays unregistered, run clean_project on it or close and reopen " //$NON-NLS-1$
            + "the project in EDT.", //$NON-NLS-1$
            result.actionableError("delete_metadata", "Nothing was deleted.")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse("a lookup does not prove the window is transient", //$NON-NLS-1$
            result.actionableError("delete_metadata", "Nothing was deleted.").contains("transient")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    public void testMissingModelManagerSaysRegistrationIsUnknown()
    {
        IProject project = project("TestConfiguration"); //$NON-NLS-1$

        BmModelResolver.Resolution result = BmModelResolver.resolve(project, null);

        assertFalse(result.isAvailable());
        assertTrue(result.isRegistrationUnknown());
        String error = result.actionableError("delete_metadata", "Nothing was deleted."); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(error, error.contains("whether the model is registered is unknown")); //$NON-NLS-1$
        assertFalse(error, error.contains("has no BM model registered")); //$NON-NLS-1$
    }

    @Test
    public void testRefactoringResolutionNamesDependentProjectWithoutModel()
    {
        IProject project = project("TestConfiguration"); //$NON-NLS-1$
        IProject extension = project("TestConfiguration.tests"); //$NON-NLS-1$
        IBmModelManager manager = mock(IBmModelManager.class);
        IBmModel model = mock(IBmModel.class);
        when(manager.getModel(project)).thenReturn(model);
        when(manager.getModel(extension)).thenReturn(null);

        BmModelResolver.Resolution result = BmModelResolver.resolveForRefactoring(project, manager,
            Collections.singletonList(extension));

        assertFalse(result.isAvailable());
        assertEquals("TestConfiguration.tests", result.getUnavailableProjectName()); //$NON-NLS-1$
        assertTrue(result.actionableError("delete_metadata", "Nothing was deleted.") //$NON-NLS-1$ //$NON-NLS-2$
            .contains("project 'TestConfiguration.tests'")); //$NON-NLS-1$
    }

    @Test
    public void testRefactoringResolutionReturnsTargetModelWhenEveryModelExists()
    {
        IProject project = project("TestConfiguration"); //$NON-NLS-1$
        IProject extension = project("TestConfiguration.tests"); //$NON-NLS-1$
        IBmModelManager manager = mock(IBmModelManager.class);
        IBmModel model = mock(IBmModel.class);
        when(manager.getModel(project)).thenReturn(model);
        when(manager.getModel(extension)).thenReturn(mock(IBmModel.class));

        BmModelResolver.Resolution result = BmModelResolver.resolveForRefactoring(project, manager,
            Collections.singletonList(extension));

        assertTrue(result.isAvailable());
        assertSame(model, result.getModel());
    }

    @Test
    public void testDtProjectResolutionUsesTheOriginalLookupIdentity()
    {
        IProject workspace = project("QueryProject");
        IDtProject project = mock(IDtProject.class);
        when(project.getWorkspaceProject()).thenReturn(workspace);
        IBmModelManager manager = mock(IBmModelManager.class);
        IBmModel model = mock(IBmModel.class);
        when(manager.getModel(project)).thenReturn(model);

        assertSame(model, BmModelResolver.resolveDtProject(project, manager).getModel());
        verify(manager, never()).getModel(workspace);
        when(manager.getModel(project)).thenReturn(null);
        var unavailable = BmModelResolver.resolveDtProject(project, manager);
        assertFalse(unavailable.isAvailable());
        assertEquals("QueryProject", unavailable.getUnavailableProjectName());
        assertFalse(BmModelResolver.resolveDtProject(null, manager).isAvailable());
        assertEquals("QueryProject", BmModelResolver.resolveDtProject(project, null).getUnavailableProjectName());
    }

    private static IProject project(String name)
    {
        IProject project = mock(IProject.class);
        when(project.getName()).thenReturn(name);
        return project;
    }
}
