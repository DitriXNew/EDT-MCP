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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IProjectDescription;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.runtime.IPath;
import org.junit.Test;
import org.mockito.InOrder;

/** The registration mechanics shared by the startup importer and import_existing_project. */
public class WorkspaceProjectImportTest
{
    private final IWorkspace workspace = mock(IWorkspace.class);
    private final IWorkspaceRoot root = mock(IWorkspaceRoot.class);
    private final IProject project = mock(IProject.class);
    private final IProjectDescription description = mock(IProjectDescription.class);
    private final IPath folder = IPath.fromOSString("/clone/Fixture");

    private void wire() throws Exception
    {
        when(workspace.getRoot()).thenReturn(root);
        when(description.getName()).thenReturn("Fixture");
        when(workspace.loadProjectDescription(any(IPath.class))).thenReturn(description);
        when(root.getProject("Fixture")).thenReturn(project);
    }

    @Test
    public void testNewProjectIsCreatedAtTheFolderThenOpened() throws Exception
    {
        wire();
        WorkspaceProjectImport.Result result = WorkspaceProjectImport.register(workspace, folder, null);
        assertTrue(result.created());
        assertSame(project, result.project());
        InOrder order = inOrder(workspace, description, project);
        order.verify(workspace).loadProjectDescription(folder.append(".project"));
        order.verify(description).setLocation(folder);
        order.verify(project).create(description, null);
        order.verify(project).open(null);
    }

    @Test
    public void testExistingClosedProjectIsOnlyOpened() throws Exception
    {
        wire();
        when(project.exists()).thenReturn(true);
        WorkspaceProjectImport.Result result = WorkspaceProjectImport.register(workspace, folder, null);
        assertFalse(result.created());
        verify(project).open(null);
        verify(project, never()).create(any(IProjectDescription.class), any());
        verify(description, never()).setLocation(any());
    }

    @Test
    public void testExistingOpenProjectIsLeftAlone() throws Exception
    {
        wire();
        when(project.exists()).thenReturn(true);
        when(project.isOpen()).thenReturn(true);
        WorkspaceProjectImport.register(workspace, folder, null);
        verify(project, never()).open(any());
        assertEquals(folder.append(".project"), WorkspaceProjectImport.descriptorOf(folder));
    }
}
