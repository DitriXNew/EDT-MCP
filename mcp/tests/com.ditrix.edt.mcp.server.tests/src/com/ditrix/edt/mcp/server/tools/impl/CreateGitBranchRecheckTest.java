/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

import org.eclipse.core.resources.IProject;
import org.eclipse.jgit.api.Git;
import org.junit.Test;

import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com.ditrix.edt.mcp.server.ActivatorSwap;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.CheckoutReloads;
import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com.ditrix.edt.mcp.server.utils.git.GitModelProject;
import com.ditrix.edt.mcp.server.utils.git.ModuleEditors;
import com.google.gson.JsonParser;

/**
 * #922 (Codex P2 on #928): {@code create_git_branch} re-reads the checked-out branch after work that ran outside the
 * branch lock - the reload wait and the application binding - before it reports {@code checkedOut}.
 */
public class CreateGitBranchRecheckTest
{
    @Test
    public void unreadableModelStateRefusesBeforeRefCreationOrSwitchButAllowsCreationAlone() throws Exception
    {
        withRepository(git -> {
            var repo = git.getRepository();
            IProject project = mock(IProject.class);
            when(project.getName()).thenReturn("Unreadable1592");
            when(project.isOpen()).thenReturn(true);
            when(project.getDescription()).thenThrow(new IllegalStateException("private detail"));
            var create = new CreateGitBranchTool();
            for (String answer : List.of(create.createBranch(project, repo, "blocked", null, 0, "app", false),
                new SwitchGitBranchTool().switchBranch(project, repo, "feature", 0)))
            {
                var json = JsonParser.parseString(answer).getAsJsonObject();
                assertFalse(answer, json.get("success").getAsBoolean());
                assertTrue(answer, json.get("error").getAsString().contains("Could not verify unsaved EDT model "
                    + "changes in 'Unreadable1592'"));
                assertTrue(answer, answer.contains("list_projects"));
                assertFalse(answer, answer.contains("private detail"));
                assertFalse(answer, json.has("jobId"));
                assertFalse(answer, json.has(ToolResult.KEY_MUTATION_COMMITTED));
                assertFalse(answer, json.has(ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN));
            }
            assertNull(repo.exactRef("refs/heads/blocked"));
            assertEquals("refs/heads/master", repo.getFullBranch());
            String answer = create.createBranch(project, repo, "allowed", null, null, null, false);
            assertTrue(answer, JsonParser.parseString(answer).getAsJsonObject().get("created").getAsBoolean());
            assertEquals(repo.resolve("HEAD"), repo.resolve("refs/heads/allowed"));
        });
    }

    @Test
    public void unsavedModuleTextRefusesBeforeRefCreationOrSwitchButAllowsCreationAlone() throws Exception
    {
        withRepository(git -> {
            var repo = git.getRepository();
            var manager = mock(IBmModelManager.class);
            try (var fixture = GitModelProject.open(repo.getWorkTree().toPath(), "Typed1658");
                var sibling = GitModelProject.open(repo.getWorkTree().toPath(), "Sibling1658");
                var swap = ActivatorSwap.install(activator -> when(activator.getBmModelManager()).thenReturn(manager));
                var editors = ModuleEditors.install())
            {
                var clean = GitModelProject.model(false);
                when(manager.getModel(fixture.project())).thenReturn(clean);
                when(manager.getModel(sibling.project())).thenReturn(clean);
                // The edited module belongs to a project the call does not address but the checkout rewrites.
                editors.unsaved("/Sibling1658/src/CommonModules/Calc/Module.bsl");
                var project = fixture.project();
                var create = new CreateGitBranchTool();
                for (String answer : List.of(create.createBranch(project, repo, "blocked", null, 0, null, false),
                    new SwitchGitBranchTool().switchBranch(project, repo, "feature", 0)))
                {
                    var json = JsonParser.parseString(answer).getAsJsonObject();
                    assertFalse(answer, json.get("success").getAsBoolean());
                    assertTrue(answer, json.get("error").getAsString().endsWith(": Unsaved module editors in "
                        + "'Sibling1658': CommonModule.Calc Module (if such an editor shows no unsaved changes, "
                        + "close it). Nothing ran. Ask the user to save or discard the "
                        + "edits in EDT. Retry the same call once that is done."));
                    assertFalse(answer, json.has(ToolResult.KEY_MUTATION_COMMITTED));
                }
                assertNull(repo.exactRef("refs/heads/blocked"));
                assertEquals("refs/heads/master", repo.getFullBranch());
                String answer = create.createBranch(project, repo, "allowed", null, null, null, false);
                assertTrue(answer, JsonParser.parseString(answer).getAsJsonObject().get("created").getAsBoolean());
            }
        });
    }

    @Test
    public void editAfterCreationRefusesCheckoutAndSkipsTheRequestedBinding() throws Exception
    {
        withRepository(git -> {
            var repo = git.getRepository();
            var manager = mock(IBmModelManager.class);
            try (var fixture = GitModelProject.open(repo.getWorkTree().toPath(), "Created1592");
                var swap = ActivatorSwap.install(activator -> when(activator.getBmModelManager()).thenReturn(manager));
                var editors = ModuleEditors.install())
            {
                var project = fixture.project();
                var clean = GitModelProject.model(false);
                var dirty = GitModelProject.model(true);
                when(manager.getModel(project)).thenAnswer(call ->
                    repo.exactRef("refs/heads/topic") == null ? clean : dirty);
                String answer = new CreateGitBranchTool().createBranch(project, repo, "topic", null, 45, "app", true);
                var json = JsonParser.parseString(answer).getAsJsonObject();
                assertFalse(answer, json.get("success").getAsBoolean());
                assertTrue(answer, json.get(ToolResult.KEY_MUTATION_COMMITTED).getAsBoolean());
                assertFalse(answer, json.has(ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN));
                assertTrue(answer, json.get("created").getAsBoolean());
                assertFalse(answer, json.get("checkedOut").getAsBoolean());
                assertFalse(answer, json.has("bound"));
                String error = json.get("error").getAsString();
                assertTrue(error, error.contains("Unsaved EDT model changes in 'Created1592'. "
                    + "Ask the user to save or discard the edits in EDT. The branch is not checked out"));
                assertTrue(error, error.contains("application 'app' was not attached"));
                assertFalse(error, error.contains("Retry the same call"));
                verify(clean).getAllLocalContexts();
                verify(dirty).getAllLocalContexts();
                verify(EdtAccess.applications(), never()).getInfobaseAssociationManager();
                assertFalse(CheckoutReloads.isPending(project.getName()));
                assertEquals("refs/heads/master", repo.getFullBranch());
                assertEquals(repo.resolve("HEAD"), repo.resolve("refs/heads/topic"));
            }
        });
    }

    @Test
    public void shortStartPointUsesTheBranchAndFullTagRemainsExplicit() throws Exception
    {
        withRepository(git -> {
            var repo = git.getRepository();
            git.commit().setMessage("tag commit").setAllowEmpty(true).setAuthor("t", "t@example.invalid")
                .setCommitter("t", "t@example.invalid").call();
            git.tag().setName("feature").setAnnotated(false).call();
            var tool = new CreateGitBranchTool();
            IProject project = mock(IProject.class);
            String duplicate = tool.createBranch(project, repo, "feature", null, null, null, false);
            assertTrue(duplicate, ToolResult.isErrorPayload(duplicate) && duplicate.contains("refs/heads/feature"));
            for (String start : List.of("feature", "refs/tags/feature"))
            {
                String name = start.equals("feature") ? "from-branch" : "from-tag";
                String answer = tool.createBranch(project, repo, name, start, null, null, false);
                assertTrue(answer, JsonParser.parseString(answer).getAsJsonObject().get("created").getAsBoolean());
            }
            assertEquals(repo.resolve("refs/heads/feature"), repo.resolve("refs/heads/from-branch"));
            assertEquals(repo.resolve("HEAD"), repo.resolve("refs/heads/from-tag"));
        });
    }

    @Test
    public void theNewBranchStillCheckedOutAddsNoWarning() throws Exception
    {
        withRepository(git -> {
            git.checkout().setName("feature").call(); //$NON-NLS-1$
            List<String> warnings = new ArrayList<>();
            assertTrue(CreateGitBranchTool.stillCheckedOut(git.getRepository(), "feature", "during", warnings)); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(warnings.isEmpty());
        });
    }

    @Test
    public void aRepositoryMovedAwayIsNotReportedCheckedOut() throws Exception
    {
        withRepository(git -> {
            List<String> warnings = new ArrayList<>();
            assertFalse(CreateGitBranchTool.stillCheckedOut(git.getRepository(), "feature", //$NON-NLS-1$
                "while this call attached the application", warnings)); //$NON-NLS-1$
            assertEquals(1, warnings.size());
            String warning = warnings.get(0);
            assertTrue(warning, warning.contains("'feature'") && warning.contains("'master'") //$NON-NLS-1$ //$NON-NLS-2$
                && warning.contains("while this call attached the application")); //$NON-NLS-1$
        });
    }

    /** Codex P2 on #928 (round 3): an unreadable branch never reports the new branch as checked out. */
    @Test
    public void anUnreadableBranchIsNotReportedCheckedOut() throws Exception
    {
        org.eclipse.jgit.lib.Repository repo = org.mockito.Mockito.mock(org.eclipse.jgit.lib.Repository.class);
        org.mockito.Mockito.when(repo.getFullBranch()).thenThrow(new java.io.IOException("HEAD unreadable")); //$NON-NLS-1$
        List<String> warnings = new ArrayList<>();

        assertFalse(CreateGitBranchTool.stillCheckedOut(repo, "feature", "during", warnings)); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(warnings.toString(), warnings.size() == 1 && warnings.get(0).contains("current branch became unreadable") //$NON-NLS-1$
            && !warnings.get(0).contains("moved the repository")); //$NON-NLS-1$
    }

    private interface GitWork
    {
        void run(Git git) throws Exception;
    }

    private static void withRepository(GitWork work) throws Exception
    {
        Path dir = Files.createTempDirectory("wt922create"); //$NON-NLS-1$
        try (Git git = Git.init().setDirectory(dir.toFile()).setInitialBranch("master").call()) //$NON-NLS-1$
        {
            git.commit().setMessage("base").setAllowEmpty(true) //$NON-NLS-1$
                .setAuthor("t", "t@example.invalid").setCommitter("t", "t@example.invalid").call(); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            git.branchCreate().setName("feature").call(); //$NON-NLS-1$
            work.run(git);
        }
        finally
        {
            try (Stream<Path> walk = Files.walk(dir))
            {
                walk.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }
    }
}
