/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IProjectDescription;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.ditrix.edt.mcp.server.tools.impl.BuildExternalObjectsTool;
import com.ditrix.edt.mcp.server.tools.compare.CompareConfigurationsTool;
import com.ditrix.edt.mcp.server.tools.impl.CreateInfobaseTool;
import com.ditrix.edt.mcp.server.tools.impl.CreateProjectTool;
import com.ditrix.edt.mcp.server.tools.impl.ExportConfigurationToXmlTool;
import com.ditrix.edt.mcp.server.tools.impl.GetEventLogTool;
import com.ditrix.edt.mcp.server.tools.impl.GetTechLogTool;
import com.ditrix.edt.mcp.server.tools.impl.ImportExistingProjectTool;
import com.ditrix.edt.mcp.server.tools.impl.ManageTechLogTool;

public class WorkspacePathsProjectLocationTest
{
    @org.junit.ClassRule
    public static final AllowedRootsFixture ALLOWED_ROOTS = new AllowedRootsFixture();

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
        String workspaceRoot = workspace.getRoot().getLocation().toOSString();
        assertTrue(problem, problem.contains(WorkspacePaths.withoutWorkspaceLocation(status.getMessage())));
        // The caller's own folder starts with the workspace folder; the bare workspace folder must not appear.
        LocationLeakAssert.assertNoLocation(problem.replace(nested.toString(), ""), workspaceRoot);
    }

    @Test
    public void testBareWorkspaceLocationIsReplacedButLongerPathsAreKept()
    {
        String root = "C:\\Users\\someone\\ws";
        assertEquals("D:\\x overlaps the workspace location: the workspace folder",
            WorkspacePaths.withoutLocation("D:\\x overlaps the workspace location: " + root, root,
                "the workspace folder"));
        assertEquals(root + "\\Trade overlaps the workspace folder.",
            WorkspacePaths.withoutLocation(root + "\\Trade overlaps " + root + ".", root, "the workspace folder"));
        assertEquals(root + "Other", WorkspacePaths.withoutLocation(root + "Other", root, "x"));
        assertNull(WorkspacePaths.withoutLocation(null, root, "x"));
        assertEquals("text", WorkspacePaths.withoutWorkspaceLocation("text", null));
    }

    @Test
    public void testEquivalentSpellingsOfTheWorkspaceAreReplaced()
    {
        String root = "C:\\Users\\someone\\ws";
        String word = "the workspace folder";
        // Flipped separators, JSON-escaped backslashes and another case name the same Windows folder.
        assertEquals("in the workspace folder", WorkspacePaths.withoutLocation("in C:/Users/someone/ws", root, word));
        assertEquals("{\"m\":\"the workspace folder\"}",
            WorkspacePaths.withoutLocation("{\"m\":\"C:\\\\Users\\\\someone\\\\ws\"}", root, word));
        assertEquals("in the workspace folder", WorkspacePaths.withoutLocation("in c:\\USERS\\someone\\WS", root, word));
        // A POSIX folder is case-sensitive: another case is another folder.
        assertEquals("in /home/someone/WS", WorkspacePaths.withoutLocation("in /home/someone/WS", "/home/someone/ws", word));
        assertEquals("in the workspace folder", WorkspacePaths.withoutLocation("in /home/someone/ws", "/home/someone/ws", word));
        // On POSIX a backslash is a filename character: no flipped spelling, no case folding, JSON-escaped still found.
        String posix = "/tmp/Alpha\\ws";
        assertEquals("in /tmp/alpha\\ws", WorkspacePaths.withoutLocation("in /tmp/alpha\\ws", posix, word));
        assertEquals("in /tmp/Alpha/ws", WorkspacePaths.withoutLocation("in /tmp/Alpha/ws", posix, word));
        assertEquals("\"the workspace folder\"", WorkspacePaths.withoutLocation("\"/tmp/Alpha\\\\ws\"", posix, word));
    }

    @Test
    public void testOnlyACompleteOccurrenceOfTheWorkspaceIsReplaced()
    {
        String root = "C:\\Users\\someone\\ws";
        String word = "the workspace folder";
        // A sibling whose name continues with a space, a Cyrillic letter or a dot-suffix is another folder.
        assertEquals(root + " copy\\Trade", WorkspacePaths.withoutLocation(root + " copy\\Trade", root, word));
        assertEquals(root + "\u0442\\Trade", WorkspacePaths.withoutLocation(root + "\u0442\\Trade", root, word));
        assertEquals(root + ".bak", WorkspacePaths.withoutLocation(root + ".bak", root, word));
        assertEquals("D:\\data" + root.substring(2), WorkspacePaths.withoutLocation("D:\\data" + root.substring(2),
            root.substring(2), word));
        // A child path is the caller's own longer path and is kept as spelled.
        assertEquals(root + "\\Project", WorkspacePaths.withoutLocation(root + "\\Project", root, word));
        assertEquals(root + "/Project", WorkspacePaths.withoutLocation(root + "/Project", root, word));
        // The workspace itself, followed by the end, punctuation, a quote or a plain word, is replaced.
        assertEquals(word + " overlaps", WorkspacePaths.withoutLocation(root + " overlaps", root, word));
        assertEquals("'" + word + "'.", WorkspacePaths.withoutLocation("'" + root + "'.", root, word));
        assertEquals("(" + word + "), x", WorkspacePaths.withoutLocation("(" + root + "), x", root, word));
        assertEquals(word + ": x", WorkspacePaths.withoutLocation(root + ": x", root, word));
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
            assertTrue(problem, problem.contains("overlaps the folder of project 'ExternalLocationOwner'")
                && problem.contains(nested.toString()));
            LocationLeakAssert.assertNoLocation(problem.replace(nested.toString(), ""), folder.toString());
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

    @Test
    public void defaultsAllowWorkspaceAndSiblingsButNeverEscapeTheirParent() throws Exception
    {
        Path parent = temp.newFolder("parent").toPath();
        Path workspace = Files.createDirectory(parent.resolve("workspace"));
        assertTrue(WorkspacePaths.isAllowed(workspace.resolve("Project"), workspace, ""));
        assertTrue(WorkspacePaths.isAllowed(parent.resolve("db/new"), workspace, ""));
        assertFalse(WorkspacePaths.isAllowed(parent.resolveSibling("elsewhere"), workspace, ""));
        assertFalse(WorkspacePaths.isAllowed(parent.resolve("db/../../escape"), workspace, ""));
        assertFalse(WorkspacePaths.isAllowed(parent, null, ""));
        assertFalse(WorkspacePaths.isAllowed(Path.of("relative"), workspace, ""));
    }

    @Test
    public void explicitRootsReplaceDefaultsAndInvalidEntriesNeverBroadenAccess() throws Exception
    {
        Path workspace = temp.newFolder("workspace").toPath();
        Path first = temp.newFolder("first").toPath();
        Path second = temp.newFolder("second").toPath();
        String configured = first + "; " + second;
        assertTrue(WorkspacePaths.isAllowed(first.resolve("new"), workspace, configured));
        assertTrue(WorkspacePaths.isAllowed(second, null, configured));
        assertFalse(WorkspacePaths.isAllowed(workspace, workspace, configured));
        assertFalse(WorkspacePaths.isAllowed(first.resolveSibling("firstOther"), workspace, configured));
        assertFalse(WorkspacePaths.isAllowed(first, workspace, first + ";relative"));
    }

    @Test
    public void linkToUnlistedDirectoryCannotAuthorizeAnExistingOrNewPath() throws Exception
    {
        Path root = temp.newFolder("allowed").toPath();
        Path outside = temp.newFolder("outside").toPath();
        Path link = root.resolve("link");
        try
        {
            Files.createSymbolicLink(link, outside);
        }
        catch (UnsupportedOperationException | java.nio.file.FileSystemException unavailable)
        {
            org.junit.Assume.assumeNoException(unavailable);
        }
        assertFalse(WorkspacePaths.isAllowed(link, null, root.toString()));
        assertFalse(WorkspacePaths.isAllowed(link.resolve("new"), null, root.toString()));
    }

    @Test
    public void existingAndMissingFilesOutsideExplicitRootsHaveIdenticalRefusals() throws Exception
    {
        var node = org.eclipse.core.runtime.preferences.InstanceScope.INSTANCE.getNode(
            com.ditrix.edt.mcp.server.Activator.PLUGIN_ID);
        String key = ToolPreferences.PREF_ALLOWED_ROOTS;
        String old = node.get(key, null);
        try
        {
            Path allowed = temp.newFolder("allowedRootProbe").toPath();
            node.put(key, allowed.toString());
            assertNull(WorkspacePaths.allowedRootProblem(allowed.resolve("new"), "location"));
            Path blocked = temp.newFolder("blockedPathProbe").toPath();
            String refusal = WorkspacePaths.allowedRootProblem(blocked, "location");
            assertEquals("location is outside Allowed roots or cannot be verified. "
                + "Ask the user for an absolute path under Allowed roots (by default the EDT workspace folder "
                + "and its parent), or ask the user to add that folder to Allowed roots in EDT Preferences > "
                + "MCP Server.", refusal);
            String relative = WorkspacePaths.allowedRootProblem(Path.of("relativeOut"), "outputPath");
            assertTrue(relative, relative.startsWith(
                "outputPath must be an absolute path; a relative path is not accepted. Ask the user for "));
            assertFalse(relative, relative.contains("relativeOut"));
            assertEquals(refusal, WorkspacePaths.allowedRootProblem(blocked.resolve("new"), "location"));
            assertEquals(refusal, assertThrows(IllegalArgumentException.class,
                () -> ProjectLocation.parse(blocked.toString())).getMessage());
            assertToolRefusals(blocked.resolve("new"));
        }
        finally
        {
            if (old == null)
            {
                node.remove(key);
            }
            else
            {
                node.put(key, old);
            }
        }
    }

    private static void assertToolRefusals(Path missing)
    {
        String path = missing.toString();
        String project = "NoSuchPathProbe";
        for (String result : new String[] {
            new ImportExistingProjectTool().execute(Map.of("path", path)),
            new CreateProjectTool().execute(Map.of("projectKind", "configuration", "name", project,
                "location", path)),
            new CreateInfobaseTool().execute(Map.of("projectName", project, "infobaseFile", path)),
            new ExportConfigurationToXmlTool().execute(Map.of("projectName", project, "outputPath", path)),
            new BuildExternalObjectsTool().execute(Map.of("projectName", project, "outputDir", path)),
            new CompareConfigurationsTool().execute(Map.of("projectName", project, "otherRevision", "main",
                "ancestorRevision", "v1.0", "mergeRulesFile", path)),
            new GetEventLogTool().execute(Map.of("logDir", path)),
            new GetTechLogTool().execute(Map.of("path", path)),
            new ManageTechLogTool().execute(Map.of("mode", "preview", "location", path))})
        {
            assertTrue(result, result.contains("\"success\":false"));
            assertTrue(result, result.contains("ask the user to add that folder to Allowed roots"));
            // The refusal never names a configured root (a tool may echo the caller's own path).
            assertFalse(result, result.contains("allowedRootProbe"));
            assertFalse(result, result.contains("mcpAllowedRoots"));
        }
        assertFalse(Files.exists(missing));
    }
}
