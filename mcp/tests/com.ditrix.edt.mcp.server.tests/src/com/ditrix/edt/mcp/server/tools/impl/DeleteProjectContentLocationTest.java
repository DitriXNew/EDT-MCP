/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.file.Path;
import java.nio.file.Paths;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IPath;
import org.junit.Test;

/** The delete preview and consent text of a content delete name the folder that would be erased. */
public class DeleteProjectContentLocationTest
{
    @Test
    public void testFolderOutsideTheWorkspaceIsNamedAndFlagged()
    {
        Path folder = Paths.get("/home/dev/trade-repo/Trade").toAbsolutePath();
        String note = DeleteProjectTool.contentLocationNote(folder, true);
        assertTrue(note, note.contains(folder.toString()));
        assertTrue(note, note.contains("OUTSIDE the workspace"));
        assertTrue(note, note.contains("deleteContent=false"));
        assertFalse("the caller adds the period", note.endsWith("."));
    }

    @Test
    public void testFolderInsideTheWorkspaceIsNamedWithoutAWarning()
    {
        Path folder = Paths.get("/workspace/Trade").toAbsolutePath();
        String note = DeleteProjectTool.contentLocationNote(folder, false);
        assertTrue(note, note.contains(folder.toString()));
        assertFalse(note, note.contains("OUTSIDE"));
    }

    @Test
    public void testProjectWithoutALocationAddsNothing()
    {
        IProject project = mock(IProject.class);
        when(project.getLocation()).thenReturn(null);
        assertEquals("", DeleteProjectTool.contentLocationNote(project));
    }

    @Test
    public void testProjectLocationIsResolvedFromTheProject()
    {
        Path folder = Paths.get("/somewhere/Trade").toAbsolutePath();
        IProject project = mock(IProject.class);
        IPath location = org.eclipse.core.runtime.Path.fromOSString(folder.toString());
        when(project.getLocation()).thenReturn(location);
        String note = DeleteProjectTool.contentLocationNote(project);
        assertTrue(note, note.contains(folder.toString()));
    }
}
