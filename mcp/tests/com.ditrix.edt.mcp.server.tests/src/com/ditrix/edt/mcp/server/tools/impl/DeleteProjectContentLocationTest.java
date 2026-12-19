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

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IPath;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.ditrix.edt.mcp.server.utils.LocationLeakAssert;

/** The consent dialog of a content delete names the folder that would be erased; the agent preview names its project. */
public class DeleteProjectContentLocationTest
{
    @Rule
    public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void testFolderOutsideTheWorkspaceIsNamedAndFlagged()
    {
        Path folder = Paths.get("/home/dev/trade-repo/Trade").toAbsolutePath();
        String note = DeleteProjectTool.contentLocationNote(folder.toString(), true, true, false);
        assertTrue(note, note.contains(folder.toString()));
        assertTrue(note, note.contains("OUTSIDE the workspace"));
        assertTrue(note, note.contains("deleteContent=false"));
        assertFalse(note, note.contains(".git"));
        assertFalse("the caller adds the period", note.endsWith("."));
    }

    @Test
    public void testCustomFolderInsideTheWorkspaceIsStillWarnedAbout()
    {
        Path folder = Paths.get("/workspace/group/Trade").toAbsolutePath();
        String note = DeleteProjectTool.contentLocationNote(folder.toString(), true, false, false);
        assertTrue(note, note.contains(folder.toString()));
        assertTrue(note, note.contains("NOT the project's default workspace folder"));
        assertTrue(note, note.contains("deleteContent=false"));
        assertFalse(note, note.contains("OUTSIDE"));
    }

    @Test
    public void testGitRepositoryIsNamed()
    {
        Path folder = Paths.get("/home/dev/trade-repo/Trade").toAbsolutePath();
        String note = DeleteProjectTool.contentLocationNote(folder.toString(), true, true, true);
        assertTrue(note, note.contains("contains .git"));
        assertTrue(note, note.contains("deleteContent=false"));
    }

    @Test
    public void testDefaultFolderIsNamedWithoutAWarning()
    {
        Path folder = Paths.get("/workspace/Trade").toAbsolutePath();
        String note = DeleteProjectTool.contentLocationNote(folder.toString(), false, false, false);
        assertTrue(note, note.contains(folder.toString()));
        assertFalse(note, note.contains("OUTSIDE"));
        assertFalse(note, note.contains("NOT the project's default"));
        assertFalse(note, note.contains("deleteContent=false"));
    }

    @Test
    public void testDefaultFolderWithGitMentionsIt()
    {
        Path folder = Paths.get("/workspace/Trade").toAbsolutePath();
        String note = DeleteProjectTool.contentLocationNote(folder.toString(), false, false, true);
        assertTrue(note, note.contains("It contains .git"));
        assertFalse(note, note.contains("NOT the project's default"));
    }

    @Test
    public void testProjectWithoutALocationAddsNothing()
    {
        IProject project = mock(IProject.class);
        when(project.getLocation()).thenReturn(null);
        assertEquals("", DeleteProjectTool.contentLocationNote(project, true));
        assertEquals("", DeleteProjectTool.contentLocationNote(project, false));
    }

    @Test
    public void testProjectLocationIsResolvedFromTheProject()
    {
        Path folder = Paths.get("/somewhere/Trade").toAbsolutePath();
        IProject project = mock(IProject.class);
        IPath location = org.eclipse.core.runtime.Path.fromOSString(folder.toString());
        when(project.getName()).thenReturn("Trade");
        when(project.getLocation()).thenReturn(location);
        String note = DeleteProjectTool.contentLocationNote(project, true);
        assertTrue(note, note.contains(folder.toString()));
        assertTrue("a folder away from <workspace>/<name> is not the default", note.contains("NOT the project's default"));
        String answer = DeleteProjectTool.contentLocationNote(project, false);
        assertTrue(answer, answer.startsWith("The folder of project 'Trade' will be erased"));
        assertTrue(answer, answer.contains("NOT the project's default"));
        LocationLeakAssert.assertNoLocation(answer, folder.toString());
    }

    @Test
    public void testGitFolderIsDetectedOnDisk() throws Exception
    {
        Path folder = temporary.newFolder("Trade").toPath();
        Files.createDirectory(folder.resolve(".git"));
        IProject project = mock(IProject.class);
        when(project.getName()).thenReturn("Trade");
        when(project.getLocation()).thenReturn(org.eclipse.core.runtime.Path.fromOSString(folder.toString()));
        assertTrue(DeleteProjectTool.contentLocationNote(project, false).contains("contains .git"));
    }
}
