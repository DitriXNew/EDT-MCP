/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.runtime.ICoreRunnable;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.ditrix.edt.mcp.server.utils.LocationLeakAssert;
import com.ditrix.edt.mcp.server.protocol.InputSchemaCompactor;
import com.ditrix.edt.mcp.server.tools.impl.DeleteProjectTool.IReleaseWait;
import com.ditrix.edt.mcp.server.utils.WriteStartGate;
import com.ditrix.edt.mcp.server.utils.ConsentPreview;
import com.ditrix.edt.mcp.server.utils.DestructiveConsentGate.ConsentDecision;
import com.ditrix.edt.mcp.server.utils.WorkspacePaths;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Exercises the production sequence without EDT, including the branches which bypass UI consent. */
public class DeleteProjectExternalContentTest
{
    @Rule
    public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void insideOutsideContentOptInAndConfirmMatrix() throws Exception
    {
        Path workspace = temporary.newFolder("workspace").toPath(); //$NON-NLS-1$
        Path internal = Files.createDirectories(workspace.resolve("nested/Project")); //$NON-NLS-1$
        Path external = temporary.newFolder("external").toPath(); //$NON-NLS-1$
        for (boolean inside : new boolean[] {false, true})
        {
            IProject project = project(inside ? internal : external, workspace);
            for (boolean content : new boolean[] {false, true})
            {
                for (boolean optIn : new boolean[] {false, true})
                {
                    for (boolean confirm : new boolean[] {false, true})
                    {
                        AtomicInteger consent = new AtomicInteger();
                        AtomicInteger deletion = new AtomicInteger();
                        String result = DeleteProjectTool.executeForProject(project, content, optIn, confirm,
                            preview -> { consent.incrementAndGet(); return ConsentDecision.ALLOW; },
                            () -> { deletion.incrementAndGet(); return "deleted"; }); //$NON-NLS-1$
                        String label = "inside=" + inside + ", content=" + content + ", optIn=" + optIn //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                            + ", confirm=" + confirm; //$NON-NLS-1$
                        boolean refused = !inside && content && !optIn;
                        assertEquals(label, !refused && confirm ? 1 : 0, consent.get());
                        assertEquals(label, !refused && confirm ? 1 : 0, deletion.get());
                        if (refused)
                        {
                            assertRefusal(result, external);
                        }
                        else if (!confirm)
                        {
                            JsonObject json = JsonParser.parseString(result).getAsJsonObject();
                            assertEquals(label, "preview", json.get("action").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
                            assertTrue(label, json.get("confirmationRequired").getAsBoolean()); //$NON-NLS-1$
                            assertEquals(label, content, json.get("deleteContent").getAsBoolean()); //$NON-NLS-1$
                        }
                        else
                        {
                            assertEquals(label, "deleted", result); //$NON-NLS-1$
                        }
                    }
                }
            }
        }
    }

    @Test
    public void refusalNeverConsultsAnyConsentDecision() throws Exception
    {
        Path folder = temporary.newFolder("external").toPath(); //$NON-NLS-1$
        IProject project = project(folder, temporary.newFolder("workspace").toPath()); //$NON-NLS-1$
        for (ConsentDecision decision : ConsentDecision.values())
        {
            String result = DeleteProjectTool.executeForProject(project, true, false, true,
                preview -> { fail("Consent must not run, even when it would return " + decision); return decision; }, //$NON-NLS-1$
                () -> { fail("Deletion must not run"); return null; }); //$NON-NLS-1$
            assertRefusal(result, folder);
        }
    }

    @Test
    public void gitDirectoryIsNamedInRefusalPreviewAndConsent() throws Exception
    {
        Path folder = temporary.newFolder("clone").toPath(); //$NON-NLS-1$
        Files.createDirectory(folder.resolve(".git")); //$NON-NLS-1$
        assertGitWarning(folder);
    }

    @Test
    public void gitFileIsAlsoNamed() throws Exception
    {
        Path folder = temporary.newFolder("worktree").toPath(); //$NON-NLS-1$
        Files.writeString(folder.resolve(".git"), "gitdir: /unrelated/location"); //$NON-NLS-1$ //$NON-NLS-2$
        assertGitWarning(folder);
    }

    @Test
    public void symlinkInsideWorkspacePointingOutRequiresOptIn() throws Exception
    {
        Path workspace = temporary.newFolder("workspace").toPath(); //$NON-NLS-1$
        Path external = temporary.newFolder("external").toPath(); //$NON-NLS-1$
        Path link = Files.createSymbolicLink(workspace.resolve("Project"), external); //$NON-NLS-1$
        assertFalse(WorkspacePaths.isWithinWorkspace(link, workspace));
        assertRefusal(DeleteProjectTool.executeForProject(project(link, workspace), true, false, false,
            preview -> { fail("preview must refuse before consent"); return null; }, //$NON-NLS-1$
            () -> { fail("preview must not mutate"); return null; }), link); //$NON-NLS-1$
        String preview = DeleteProjectTool.executeForProject(project(link, workspace), true, true, false,
            ignored -> { fail("preview must not ask consent"); return null; }, () -> null); //$NON-NLS-1$
        assertTrue(preview, preview.contains("OUTSIDE the workspace")); //$NON-NLS-1$
    }

    @Test
    public void workspaceSymlinkAndProjectSymlinkInwardAreInternal() throws Exception
    {
        Path workspace = temporary.newFolder("workspace").toPath(); //$NON-NLS-1$
        Path internal = Files.createDirectories(workspace.resolve("Project")); //$NON-NLS-1$
        Path workspaceLink = Files.createSymbolicLink(temporary.getRoot().toPath().resolve("ws-link"), workspace); //$NON-NLS-1$
        Path projectLink = Files.createSymbolicLink(temporary.getRoot().toPath().resolve("project-link"), internal); //$NON-NLS-1$
        assertTrue(WorkspacePaths.isWithinWorkspace(internal, workspaceLink));
        assertTrue(WorkspacePaths.isWithinWorkspace(workspaceLink.resolve("Project"), workspace)); //$NON-NLS-1$
        assertTrue(WorkspacePaths.isWithinWorkspace(projectLink, workspace));
        assertNull(DeleteProjectTool.contentDeletionRefusal(project(projectLink, workspaceLink), true, false));
    }

    @Test
    public void pathNormalizationAndSiblingPrefixRespectTheBoundary() throws Exception
    {
        Path workspace = temporary.newFolder("workspace").toPath(); //$NON-NLS-1$
        Path internal = Files.createDirectories(workspace.resolve("Project")); //$NON-NLS-1$
        Path sibling = temporary.newFolder("workspace-other").toPath(); //$NON-NLS-1$
        assertTrue(WorkspacePaths.isWithinWorkspace(internal.resolve("../Project"), workspace)); //$NON-NLS-1$
        assertFalse(WorkspacePaths.isWithinWorkspace(sibling, workspace));
        assertFalse(WorkspacePaths.isWithinWorkspace(workspace, workspace));
    }

    @Test
    public void caseVariantsFollowActualVolumeIdentity() throws Exception
    {
        Path workspace = temporary.newFolder("CaseWorkspace").toPath(); //$NON-NLS-1$
        Path internal = Files.createDirectories(workspace.resolve("Project")); //$NON-NLS-1$
        Path variant = workspace.resolveSibling("caseworkspace"); //$NON-NLS-1$
        if (Files.exists(variant))
        {
            assertTrue(Files.isSameFile(workspace, variant));
            assertTrue(WorkspacePaths.isWithinWorkspace(internal, variant));
        }
        else
        {
            Files.createDirectory(variant);
            assertFalse(WorkspacePaths.isWithinWorkspace(internal, variant));
        }
    }

    @Test
    public void unknownLocationsFailClosedEvenWithOptInButUnregisterStillWorks() throws Exception
    {
        Path workspace = temporary.newFolder("workspace").toPath(); //$NON-NLS-1$
        Path folder = temporary.newFolder("external").toPath(); //$NON-NLS-1$
        IProject unknown = project(null, workspace);
        IProject missing = project(folder.resolve("missing"), workspace); //$NON-NLS-1$
        IProject noRoot = project(folder, null);
        for (IProject project : new IProject[] {unknown, missing, noRoot})
        {
            for (boolean optIn : new boolean[] {false, true})
            {
                String result = DeleteProjectTool.contentDeletionRefusal(project, true, optIn);
                assertFalse(JsonParser.parseString(result).getAsJsonObject().get("success").getAsBoolean()); //$NON-NLS-1$
                assertTrue(result, result.contains("deleteContent=false")); //$NON-NLS-1$
                assertTrue(result, result.contains("nothing was deleted")); //$NON-NLS-1$
                assertNull(DeleteProjectTool.contentDeletionRefusal(project, false, optIn));
            }
        }
    }

    @Test
    public void changedLocationAfterConsentIsCheckedAgain() throws Exception
    {
        Path workspace = temporary.newFolder("workspace").toPath(); //$NON-NLS-1$
        Path internal = Files.createDirectories(workspace.resolve("Project")); //$NON-NLS-1$
        Path external = temporary.newFolder("external").toPath(); //$NON-NLS-1$
        IProject project = project(internal, workspace);
        String result = DeleteProjectTool.executeForProject(project, true, false, true,
            preview -> { when(project.getLocation()).thenReturn(eclipsePath(external)); return ConsentDecision.ALLOW; },
            () -> { fail("A changed external location must not be deleted"); return null; }); //$NON-NLS-1$
        assertRefusal(result, external);
    }

    @Test
    public void moveWhileAcquiringRootRuleRefusesWithoutDeletingOrAwaitingRelease() throws Exception
    {
        Path workspace = temporary.newFolder("workspace").toPath(); //$NON-NLS-1$
        Path internal = Files.createDirectories(workspace.resolve("Project")); //$NON-NLS-1$
        Path external = temporary.newFolder("external").toPath(); //$NON-NLS-1$
        Files.writeString(external.resolve(".git"), "gitdir: /unrelated/location"); //$NON-NLS-1$ //$NON-NLS-2$
        Path sentinel = Files.writeString(external.resolve("keep.txt"), "untouched"); //$NON-NLS-1$ //$NON-NLS-2$
        IProject project = project(internal, workspace);
        AtomicBoolean held = new AtomicBoolean();
        AtomicReference<Path> location = new AtomicReference<>(internal);
        AtomicInteger guardedReads = new AtomicInteger();
        AtomicInteger consents = new AtomicInteger();
        AtomicInteger preparations = new AtomicInteger();
        AtomicInteger cleanups = new AtomicInteger();
        when(project.getLocation()).thenAnswer(call -> {
            if (held.get())
            {
                guardedReads.incrementAndGet();
            }
            return eclipsePath(location.get());
        });
        runUnderRootRule(project, held, () -> location.set(external));
        IReleaseWait waiter = new IReleaseWait()
        {
            @Override public boolean await(long timeoutMs)
            {
                fail("A refused deletion must not await project release"); //$NON-NLS-1$
                return false;
            }

            @Override public void cleanup()
            {
                assertFalse("Cleanup must run after leaving the workspace rule", held.get()); //$NON-NLS-1$
                cleanups.incrementAndGet();
            }
        };
        String result = DeleteProjectTool.executeForProject(project, true, false, true,
            preview -> { consents.incrementAndGet(); return ConsentDecision.ALLOW; },
            () -> DeleteProjectTool.deleteProject(project, "Project", true, //$NON-NLS-1$
                () -> { preparations.incrementAndGet(); return waiter; },
                () -> DeleteProjectTool.deleteProjectResources(project, true, false, WriteStartGate.within(DeleteProjectTool.RULE_WAIT_MS),
                    project.getLocation())));

        assertEquals(1, consents.get());
        assertEquals(1, preparations.get());
        assertEquals(1, guardedReads.get());
        assertRefusal(result, external);
        assertTrue(result, result.contains("including .git")); //$NON-NLS-1$
        assertEquals(DeleteProjectTool.contentDeletionRefusal(project, true, false), result);
        assertNoMutationMarkers(result);
        verify(project, never()).delete(anyBoolean(), anyBoolean(), any(IProgressMonitor.class));
        assertEquals(1, cleanups.get());
        assertEquals("untouched", Files.readString(sentinel)); //$NON-NLS-1$
        assertTrue(Files.isRegularFile(external.resolve(".git"))); //$NON-NLS-1$
    }

    @Test
    public void finalGuardPreservesContentAndOptInMatrixUnderRootRule() throws Exception
    {
        Path workspace = temporary.newFolder("workspace").toPath(); //$NON-NLS-1$
        Path internal = Files.createDirectories(workspace.resolve("Project")); //$NON-NLS-1$
        Path external = temporary.newFolder("external").toPath(); //$NON-NLS-1$
        for (boolean inside : new boolean[] {false, true})
        {
            for (boolean content : new boolean[] {false, true})
            {
                for (boolean optIn : new boolean[] {false, true})
                {
                    IProject project = project(inside ? internal : external, workspace);
                    IWorkspace ws = project.getWorkspace();
                    IWorkspaceRoot root = ws.getRoot();
                    AtomicBoolean held = new AtomicBoolean();
                    runUnderRootRule(project, held, () -> {});
                    doAnswer(call -> {
                        assertTrue("Delete must run under the same root rule as the guard", held.get()); //$NON-NLS-1$
                        return null;
                    }).when(project).delete(eq(content), eq(true), any(IProgressMonitor.class));
                    String result = DeleteProjectTool.deleteProjectResources(project, content, optIn,
                        WriteStartGate.within(DeleteProjectTool.RULE_WAIT_MS), project.getLocation());
                    if (!inside && content && !optIn)
                    {
                        assertRefusal(result, external);
                        verify(project, never()).delete(anyBoolean(), anyBoolean(), any(IProgressMonitor.class));
                    }
                    else
                    {
                        assertNull(result);
                        verify(project).delete(eq(content), eq(true), any(IProgressMonitor.class));
                    }
                    verify(ws).run(any(ICoreRunnable.class), same(root), eq(IWorkspace.AVOID_UPDATE),
                        any(IProgressMonitor.class));
                    assertFalse(held.get());
                }
            }
        }
    }

    @Test
    public void inaccessibleLocationsAtRuleAcquisitionFailClosedEvenWithOptIn() throws Exception
    {
        Path workspace = temporary.newFolder("workspace").toPath(); //$NON-NLS-1$
        Path internal = Files.createDirectories(workspace.resolve("Project")); //$NON-NLS-1$
        for (boolean optIn : new boolean[] {false, true})
        {
            for (int change = 0; change < 3; change++)
            {
                IProject project = project(internal, workspace);
                IWorkspaceRoot root = project.getWorkspace().getRoot();
                int locationChange = change;
                runUnderRootRule(project, new AtomicBoolean(), () -> {
                    if (locationChange == 0)
                    {
                        when(project.getLocation()).thenReturn(null);
                    }
                    else if (locationChange == 1)
                    {
                        when(project.getLocation()).thenReturn(eclipsePath(workspace.resolve("missing"))); //$NON-NLS-1$
                    }
                    else
                    {
                        when(root.getLocation()).thenReturn(null);
                    }
                });
                String result = DeleteProjectTool.executeForProject(project, true, optIn, true,
                    preview -> ConsentDecision.ALLOW,
                    () -> DeleteProjectTool.deleteProject(project, "Project", true, () -> null, //$NON-NLS-1$
                        () -> DeleteProjectTool.deleteProjectResources(project, true, optIn,
                            WriteStartGate.within(DeleteProjectTool.RULE_WAIT_MS), project.getLocation())));
                JsonObject json = JsonParser.parseString(result).getAsJsonObject();
                assertFalse(result, json.get("success").getAsBoolean()); //$NON-NLS-1$
                assertTrue(result, result.contains("nothing was deleted")); //$NON-NLS-1$
                assertTrue(result, result.contains("deleteContent=false")); //$NON-NLS-1$
                assertNoMutationMarkers(result);
                verify(project, never()).delete(anyBoolean(), anyBoolean(), any(IProgressMonitor.class));
            }
        }
    }

    @Test
    public void optInDoesNotBypassConsent() throws Exception
    {
        IProject project = project(temporary.newFolder("external").toPath(), temporary.newFolder("workspace").toPath()); //$NON-NLS-1$ //$NON-NLS-2$
        for (ConsentDecision decision : ConsentDecision.values())
        {
            if (decision == ConsentDecision.ALLOW)
            {
                continue;
            }
            String result = DeleteProjectTool.executeForProject(project, true, true, true, preview -> decision,
                () -> { fail("Opt-in must not bypass denied consent"); return null; }); //$NON-NLS-1$
            assertFalse(result, JsonParser.parseString(result).getAsJsonObject().get("success").getAsBoolean()); //$NON-NLS-1$
        }
    }

    @Test
    public void conditionalRequirementSurvivesSchemaCompaction()
    {
        JsonObject schema = InputSchemaCompactor.compact("delete_project", //$NON-NLS-1$
            JsonParser.parseString(new DeleteProjectTool().getInputSchema())).getAsJsonObject();
        JsonObject parameter = schema.getAsJsonObject("properties") //$NON-NLS-1$
            .getAsJsonObject("deleteExternalContent"); //$NON-NLS-1$
        assertTrue(parameter.toString(),
            parameter.get("description").getAsString().contains("Required with deleteContent=true")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private void assertGitWarning(Path folder) throws Exception
    {
        IProject project = project(folder, temporary.newFolder("workspace").toPath()); //$NON-NLS-1$
        String refusal = DeleteProjectTool.contentDeletionRefusal(project, true, false);
        assertRefusal(refusal, folder);
        assertTrue(refusal, refusal.contains("including .git")); //$NON-NLS-1$
        String preview = DeleteProjectTool.executeForProject(project, true, true, false,
            ignored -> { fail("preview must not ask consent"); return null; }, () -> null); //$NON-NLS-1$
        // Read the decoded text: the raw JSON escapes a Windows path's backslashes.
        String previewText = JsonParser.parseString(preview).getAsJsonObject().get("message").getAsString(); //$NON-NLS-1$
        assertTrue(preview, previewText.contains("The folder of project 'Project' will be erased") //$NON-NLS-1$
            && previewText.contains("contains .git")); //$NON-NLS-1$
        LocationLeakAssert.assertNoLocation(preview, folder.toString());
        AtomicReference<ConsentPreview> consent = new AtomicReference<>();
        assertEquals("deleted", DeleteProjectTool.executeForProject(project, true, true, true, //$NON-NLS-1$
            warning -> { consent.set(warning); return ConsentDecision.ALLOW; }, () -> "deleted")); //$NON-NLS-1$
        assertTrue(consent.get().getSubtitle(), consent.get().getSubtitle().contains(folder.toString()));
        assertTrue(consent.get().getSubtitle(), consent.get().getSubtitle().contains("contains .git")); //$NON-NLS-1$
    }

    private static void assertRefusal(String result, Path folder)
    {
        JsonObject json = JsonParser.parseString(result).getAsJsonObject();
        assertFalse(result, json.get("success").getAsBoolean()); //$NON-NLS-1$
        assertTrue(result, json.get("error").getAsString().contains("the folder of project 'Project'")); //$NON-NLS-1$
        LocationLeakAssert.assertNoLocation(result, folder.toString());
        assertTrue(result, result.contains("entire folder")); //$NON-NLS-1$
        assertTrue(result, result.contains("deleteContent=false")); //$NON-NLS-1$
        assertTrue(result, result.contains("deleteExternalContent=true")); //$NON-NLS-1$
    }

    private static void assertNoMutationMarkers(String result)
    {
        JsonObject json = JsonParser.parseString(result).getAsJsonObject();
        assertFalse(result, json.has("mutationCommitted")); //$NON-NLS-1$
        assertFalse(result, json.has("mutationOutcomeUnknown")); //$NON-NLS-1$
        assertFalse(result, json.has("state")); //$NON-NLS-1$
        assertFalse(result, json.has("action")); //$NON-NLS-1$
    }

    private static void runUnderRootRule(IProject project, AtomicBoolean held, Runnable afterAcquisition)
        throws Exception
    {
        IWorkspace workspace = project.getWorkspace();
        IWorkspaceRoot root = workspace.getRoot();
        doAnswer(call -> {
            held.set(true);
            try
            {
                afterAcquisition.run();
                ((ICoreRunnable)call.getArgument(0)).run(new NullProgressMonitor());
            }
            finally
            {
                held.set(false);
            }
            return null;
        }).when(workspace).run(any(ICoreRunnable.class), same(root), eq(IWorkspace.AVOID_UPDATE),
            any(IProgressMonitor.class));
    }

    private static IProject project(Path folder, Path workspace)
    {
        IProject project = mock(IProject.class);
        IWorkspace ws = mock(IWorkspace.class);
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(project.getName()).thenReturn("Project"); //$NON-NLS-1$
        when(project.getLocation()).thenReturn(eclipsePath(folder));
        when(project.getWorkspace()).thenReturn(ws);
        when(ws.getRoot()).thenReturn(root);
        when(root.getLocation()).thenReturn(eclipsePath(workspace));
        return project;
    }

    private static org.eclipse.core.runtime.IPath eclipsePath(Path path)
    {
        return path == null ? null : org.eclipse.core.runtime.Path.fromOSString(path.toString());
    }
}
