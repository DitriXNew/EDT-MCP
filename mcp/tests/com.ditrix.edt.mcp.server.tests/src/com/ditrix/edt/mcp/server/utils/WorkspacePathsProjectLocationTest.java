/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.*;

import java.nio.file.Files;
import java.nio.file.Path;

import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IProjectDescription;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class WorkspacePathsProjectLocationTest
{
    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    @Test
    public void testLocationMustBeAbsoluteAndValid() throws Exception
    {
        assertTrue(assertThrows(IllegalArgumentException.class, () -> ProjectLocation.parse("relative"))
            .getMessage().contains("'relative'"));
        String invalid = temp.getRoot().toPath().resolve("example").toString() + (char)0;
        assertTrue(assertThrows(IllegalArgumentException.class, () -> ProjectLocation.parse(invalid))
            .getMessage().contains(invalid));
        Path root = temp.getRoot().toPath();
        assertEquals(root.resolve("Target"), ProjectLocation.parse(root.resolve("old/../Target").toString()));
    }

    @Test
    public void testExplicitFolderCanBeMissingOrEmpty()
    {
        Path root = temp.getRoot().toPath();
        assertNull(ProjectLocation.validate("Probe", root));
        assertNull(ProjectLocation.validate("Probe", root.resolve("new")));
    }

    @Test
    public void testExplicitFolderRejectsNonEmptyDirectoryAndRegularFile() throws Exception
    {
        Path root = temp.getRoot().toPath();
        Path file = temp.newFile("keep.txt").toPath();
        assertTrue(ProjectLocation.validate("Probe", root).contains("non-empty directory"));
        assertTrue(ProjectLocation.validate("Probe", file).contains(file.toString()));
        assertTrue(ProjectLocation.validate("Probe", file).contains("directory"));
        assertTrue(Files.isRegularFile(file));
    }

    @Test
    public void testNestedLocationReturnsWorkspaceValidationMessage()
    {
        IWorkspace workspace = ResourcesPlugin.getWorkspace();
        Path nested = WorkspacePaths.defaultProjectFolder("OtherProbe");
        IStatus status = workspace.validateProjectLocation(workspace.getRoot().getProject("Probe"),
            org.eclipse.core.runtime.Path.fromOSString(nested.toString()));
        assertFalse(status.isOK());
        String problem = ProjectLocation.validate("Probe", nested);
        assertTrue(problem, problem.contains(nested.toString()));
        assertTrue(problem, problem.contains(status.getMessage()));
    }

    @Test
    public void testDeeplyNestedWorkspaceFolderIsAlsoRefused()
    {
        Path nested = WorkspacePaths.defaultProjectFolder("OtherProbe").resolve("nested");
        String problem = ProjectLocation.validate("Probe", nested);
        assertTrue(problem, problem.contains("nested in the workspace") && problem.contains(nested.toString()));
    }

    @Test
    public void testLocationCannotBeInsideAnotherExternalProject() throws Exception
    {
        IWorkspace workspace = ResourcesPlugin.getWorkspace();
        Path folder = temp.newFolder().toPath();
        IProjectDescription description = workspace.newProjectDescription("ExternalLocationOwner");
        description.setLocation(org.eclipse.core.runtime.Path.fromOSString(folder.toString()));
        IProject project = workspace.getRoot().getProject(description.getName());
        NullProgressMonitor monitor = new NullProgressMonitor();
        try
        {
            project.create(description, monitor);
            Path nested = folder.resolve("nested");
            String problem = ProjectLocation.validate("Probe", nested);
            assertTrue(problem, problem.contains("overlaps project 'ExternalLocationOwner'")
                && problem.contains(nested.toString()));
        }
        finally
        {
            if (project.exists())
            {
                project.delete(false, true, monitor);
            }
        }
    }

    @Test
    public void testImportNameIsDerivedOrMustMatchExactly()
    {
        Path location = temp.getRoot().toPath().resolve("Trade");
        assertEquals("Trade", ProjectLocation.importProjectName(location, null));
        assertEquals("Trade", ProjectLocation.importProjectName(location, "Trade"));
        String message = assertThrows(IllegalArgumentException.class,
            () -> ProjectLocation.importProjectName(location, "trade")).getMessage();
        assertTrue(message, message.contains("'trade'") && message.contains("'Trade'") && message.contains("equal"));
    }

    @Test
    public void testOverlapIsSymmetricAndExcludesSiblings()
    {
        Path root = temp.getRoot().toPath();
        assertTrue(WorkspacePaths.overlap(root.resolve("Parent"), root.resolve("Parent/Child")));
        assertTrue(WorkspacePaths.overlap(root.resolve("Parent/Child"), root.resolve("Parent")));
        assertTrue(WorkspacePaths.overlap(root.resolve("Parent"), root.resolve("Parent")));
        assertFalse(WorkspacePaths.overlap(root.resolve("Parent"), root.resolve("ParentTwo")));
    }

    @Test
    public void testCaseInsensitiveOverlapFoldsMissingSuffixes()
    {
        Path root = temp.getRoot().toPath();
        Path parent = root.resolve("Parent");
        Path child = root.resolve("parent").resolve("Child");
        assertTrue(WorkspacePaths.overlap(parent, child, false));
        assertTrue(WorkspacePaths.overlap(child, parent, false));
        assertFalse(WorkspacePaths.overlap(parent, root.resolve("ParentTwo").resolve("Child"), false));
        assertEquals("case-sensitive mode defers to the platform's Path rule",
            child.startsWith(parent), WorkspacePaths.overlap(parent, child, true));
    }
}
