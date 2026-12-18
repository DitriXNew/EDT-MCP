/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IProjectDescription;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.runtime.ICoreRunnable;
import org.eclipse.core.runtime.IPath;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.mockito.InOrder;

/** The registration mechanics shared by the startup importer and import_existing_project. */
public class WorkspaceProjectImportTest
{
    @Rule
    public TemporaryFolder temporary = new TemporaryFolder();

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
        when(root.getProjects(org.eclipse.core.resources.IContainer.INCLUDE_HIDDEN)).thenReturn(new IProject[0]);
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
    public void testDescriptorNamingAnotherProjectCreatesAndOpensNothing() throws Exception
    {
        wire();
        when(description.getName()).thenReturn("Changed");
        IProject other = mock(IProject.class);
        when(root.getProject("Changed")).thenReturn(other);
        try
        {
            WorkspaceProjectImport.register(workspace, folder, "Fixture", null);
            fail("a changed .project must be refused");
        }
        catch (WorkspaceProjectImport.DescriptorChangedException e)
        {
            assertEquals(".project changed while importing (expected 'Fixture', found 'Changed'); "
                + "nothing was imported - call again", e.getStatus().getMessage());
        }
        verify(project, never()).create(any(IProjectDescription.class), any());
        verify(project, never()).open(any());
        verify(other, never()).create(any(IProjectDescription.class), any());
        verify(other, never()).open(any());
        verify(description, never()).setLocation(any());
    }

    @Test
    public void testDescriptorWithTheExpectedNameIsRegistered() throws Exception
    {
        wire();
        assertTrue(WorkspaceProjectImport.register(workspace, folder, "Fixture", null).created());
        verify(project).create(description, null);
    }

    @Test
    public void testNameTakenByAProjectElsewhereIsRefusedInsideTheOperation() throws Exception
    {
        wire();
        when(project.exists()).thenReturn(true);
        IPath otherLocation = IPath.fromOSString("/elsewhere/Fixture");
        when(project.getLocation()).thenReturn(otherLocation);
        try
        {
            WorkspaceProjectImport.register(workspace, folder, "Fixture", null);
            fail("a project that took the name elsewhere must be refused");
        }
        catch (WorkspaceProjectImport.DescriptorChangedException e)
        {
            String message = e.getStatus().getMessage();
            assertTrue(message, message.contains("in another folder than " + folder.toOSString()));
            LocationLeakAssert.assertNoLocation(message, otherLocation.toOSString());
        }
        verify(project, never()).open(any());
        verify(project, never()).create(any(IProjectDescription.class), any());
    }

    @Test
    public void testExistingClosedProjectAtTheFolderIsOpenedWhenNameIsExpected() throws Exception
    {
        wire();
        when(project.exists()).thenReturn(true);
        when(project.getLocation()).thenReturn(folder);
        assertFalse(WorkspaceProjectImport.register(workspace, folder, "Fixture", null).created());
        verify(project).open(null);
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

    @Test
    public void testFolderThatIsTheDefaultPlaceGetsNoExplicitLocation() throws Exception
    {
        wire();
        IPath workspaceRoot = IPath.fromOSString("/ws");
        when(root.getLocation()).thenReturn(workspaceRoot);
        IPath inWorkspace = workspaceRoot.append("Fixture");
        WorkspaceProjectImport.register(workspace, inWorkspace, null);
        verify(description).setLocation(null);
        verify(project).create(description, null);
    }

    @Test
    public void testLocationOfAFreeFolderIsAccepted() throws Exception
    {
        wire();
        when(root.getLocation()).thenReturn(IPath.fromOSString("/ws"));
        when(root.getProjects(org.eclipse.core.resources.IContainer.INCLUDE_HIDDEN)).thenReturn(new IProject[0]);
        assertNull(WorkspaceProjectImport.locationProblem(workspace, "Fixture", folder));
        verify(workspace).validateProjectLocation(project, folder);
    }

    @Test
    public void testDefaultFolderIsValidatedAsTheDefaultLocation() throws Exception
    {
        wire();
        IPath workspaceRoot = IPath.fromOSString("/ws");
        when(root.getLocation()).thenReturn(workspaceRoot);
        when(root.getProjects(org.eclipse.core.resources.IContainer.INCLUDE_HIDDEN)).thenReturn(new IProject[0]);
        assertNull(WorkspaceProjectImport.locationProblem(workspace, "Fixture", workspaceRoot.append("Fixture")));
        verify(workspace).validateProjectLocation(project, null);
    }

    @Test
    public void testPlatformRefusalOfTheLocationIsReported() throws Exception
    {
        wire();
        when(workspace.validateProjectLocation(project, folder))
            .thenReturn(org.eclipse.core.runtime.Status.error("overlaps something"));
        String problem = WorkspaceProjectImport.locationProblem(workspace, "Fixture", folder);
        assertTrue(problem, problem.contains("overlaps something"));
        assertTrue(problem, problem.contains("Fixture"));
    }

    @Test
    public void testFolderDirectlyInTheWorkspaceUnderAnotherNameIsRefused() throws Exception
    {
        wire();
        IPath workspaceRoot = IPath.fromOSString("/ws");
        when(root.getLocation()).thenReturn(workspaceRoot);
        String problem = WorkspaceProjectImport.locationProblem(workspace, "Fixture", workspaceRoot.append("Other"));
        assertTrue(problem, problem.contains("named after its folder"));
    }

    @Test
    public void testFolderInsideAnotherProjectIsRefused() throws Exception
    {
        wire();
        IProject outer = projectAt("Outer", "/clone");
        when(root.getProjects(org.eclipse.core.resources.IContainer.INCLUDE_HIDDEN)).thenReturn(new IProject[] { outer });
        String problem = WorkspaceProjectImport.locationProblem(workspace, "Fixture", folder);
        assertTrue(problem, problem.contains("inside the folder"));
        assertTrue(problem, problem.contains("'Outer'"));
        // The caller's own folder starts with the other project's; that location must not appear on its own.
        String own = folder.toOSString();
        LocationLeakAssert.assertNoLocation(problem.replace(own, ""), IPath.fromOSString("/clone").toOSString());
    }

    @Test
    public void testFolderContainingAnotherProjectIsRefused() throws Exception
    {
        wire();
        IProject inner = projectAt("Inner", "/clone/Fixture/sub");
        when(root.getProjects(org.eclipse.core.resources.IContainer.INCLUDE_HIDDEN)).thenReturn(new IProject[] { inner });
        String problem = WorkspaceProjectImport.locationProblem(workspace, "Fixture", folder);
        assertTrue(problem, problem.contains("contains the folder of the workspace project 'Inner'"));
        LocationLeakAssert.assertNoLocation(problem, IPath.fromOSString("/clone/Fixture/sub").toOSString());
    }

    @Test
    public void testSiblingProjectAndTheProjectItselfDoNotConflict() throws Exception
    {
        wire();
        IProject sibling = projectAt("Sibling", "/clone/Sibling");
        IProject itself = projectAt("Fixture", "/clone/Fixture/sub");
        when(root.getProjects(org.eclipse.core.resources.IContainer.INCLUDE_HIDDEN))
            .thenReturn(new IProject[] { sibling, itself });
        assertNull(WorkspaceProjectImport.locationProblem(workspace, "Fixture", folder));
    }

    private static IProject projectAt(String name, String location)
    {
        IProject other = mock(IProject.class);
        when(other.getName()).thenReturn(name);
        when(other.getLocation()).thenReturn(IPath.fromOSString(location));
        return other;
    }

    @Test
    public void testMissingBaseProjectIsRefusedInsideTheOperationBeforeAnythingIsCreated() throws Exception
    {
        wire();
        doAnswer(invocation -> {
            ((ICoreRunnable)invocation.getArgument(0)).run(null);
            return null;
        }).when(workspace).run(any(ICoreRunnable.class), any(), anyInt(), any());
        Path dir = temporary.newFolder().toPath();
        Files.createDirectories(dir.resolve("DT-INF"));
        Files.writeString(dir.resolve(".project"),
            "<?xml version=\"1.0\" encoding=\"UTF-8\"?><projectDescription><name>Fixture</name><natures><nature>"
                + ProjectImportValidation.NATURE_EXTENSION + "</nature></natures></projectDescription>",
            StandardCharsets.UTF_8);
        String base = "NoSuchBase" + UUID.randomUUID().toString().replace("-", "");
        Files.writeString(dir.resolve("DT-INF/PROJECT.PMF"),
            "Manifest-Version: 1.0\nRuntime-Version: 8.5.1\nBase-Project: " + base + "\n", StandardCharsets.UTF_8);
        ExistingProjectFolder inspected = ExistingProjectFolder.inspect(dir).folder();

        try
        {
            WorkspaceProjectImport.registerInWorkspace(workspace, inspected, WriteStartGate.within(60_000L));
            fail("a missing base must refuse the registration");
        }
        catch (WorkspaceProjectImport.DescriptorChangedException e)
        {
            assertTrue(e.getStatus().getMessage(), e.getStatus().getMessage().contains(base));
        }
        verify(project, never()).create(any(IProjectDescription.class), any());
        verify(project, never()).open(any());
    }
}
