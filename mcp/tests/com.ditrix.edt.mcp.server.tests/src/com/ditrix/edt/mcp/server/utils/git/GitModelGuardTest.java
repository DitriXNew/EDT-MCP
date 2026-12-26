// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils.git;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IProjectDescription;
import org.eclipse.jgit.api.Git;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.bm.integration.IBmLocalEditingContext;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.bm.integration.IBmTask;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com.ditrix.edt.mcp.server.ActivatorSwap;
import com.ditrix.edt.mcp.server.utils.CheckoutReloads;

public class GitModelGuardTest
{
    private static final String CONFIGURATION = "com._1c.g5.v8.dt.core.V8ConfigurationNature";
    private static final String EXTENSION = "com._1c.g5.v8.dt.core.V8ExtensionNature";
    private static final String EXTERNAL = "com._1c.g5.v8.dt.core.V8ExternalObjectsNature";

    @Rule
    public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void dirtySiblingsBlockACleanAddressedProjectAndAreNamedInOrder() throws Exception
    {
        IProject base = project("Base", CONFIGURATION);
        IProject extension = project("Tests", EXTENSION);
        IProject external = project("Reports", EXTERNAL);
        var models = Map.of(base, model(false), extension, model(true), external, model(true));
        assertEquals("Unsaved EDT model changes in 'Tests'. Save or discard the edits in EDT before retrying",
            GitModelGuard.refusal(List.of(base, extension), models::get));
        assertEquals("Unsaved EDT model changes in 'Reports', 'Tests'. Save or discard the edits in EDT before retrying",
            GitModelGuard.refusal(List.of(base, extension, external), models::get));
    }

    @Test
    public void closedAndPlainProjectsNeedNoModel() throws Exception
    {
        IProject closed = project("Closed", CONFIGURATION);
        when(closed.isOpen()).thenReturn(false);
        assertNull(GitModelGuard.refusal(List.of(closed, project("Plain", "other.nature")), p -> {
            throw new AssertionError("Unexpected model lookup for " + p.getName());
        }));
        verify(closed, never()).getDescription();
    }

    @Test
    public void unregisteredModelBlocksOnlyUntilItCanBeRead() throws Exception
    {
        IProject loading = project("Loading", EXTERNAL);
        assertEquals("Could not verify unsaved EDT model changes in 'Loading'. "
            + "Check list_projects and retry once the projects are ready",
            GitModelGuard.refusal(List.of(loading), p -> null));
        IBmModel ready = model(false);
        assertNull(GitModelGuard.refusal(List.of(loading), p -> ready));
        verify(ready).executeReadonlyTask(any());
        verify(ready).getAllLocalContexts();
    }

    @Test
    public void unknownNatureFailedLookupAndUnreadableContextsPreserveOtherDirtyNames() throws Exception
    {
        IProject unknown = project("Unknown", CONFIGURATION);
        when(unknown.getDescription()).thenThrow(new IllegalStateException("private descriptor text"));
        IProject broken = project("Broken", EXTENSION);
        IProject absent = project("Absent", EXTERNAL);
        IProject dirty = project("Dirty", CONFIGURATION);
        IBmModel unreadable = model(false);
        when(unreadable.getAllLocalContexts()).thenThrow(new IllegalStateException("private model text"));
        IBmModel edited = model(true);
        String result = GitModelGuard.refusal(List.of(unknown, dirty, broken, absent), p -> {
            if (p == absent)
            {
                throw new IllegalStateException("private service text");
            }
            return p == dirty ? edited : unreadable;
        });
        assertEquals("Unsaved EDT model changes in 'Dirty'. Save or discard the edits in EDT before retrying. "
            + "Could not verify unsaved EDT model changes in 'Absent', 'Broken', 'Unknown'. "
            + "Check list_projects and retry once the projects are ready", result);
    }

    @Test
    public void checkoutJobChecksAgainAfterAdmissionAndWithdrawsItsReloadOnRefusal() throws Exception
    {
        IProject project = project("Queued1592", EXTENSION);
        AtomicBoolean admitted = new AtomicBoolean();
        IBmModel clean = model(false);
        IBmModel dirty = model(true);
        IBmModelManager manager = mock(IBmModelManager.class);
        when(manager.getModel(project)).thenAnswer(call -> admitted.get() ? dirty : clean);
        try (var swap = ActivatorSwap.install(activator -> when(activator.getBmModelManager()).thenReturn(manager));
            Git git = Git.init().setDirectory(temporary.newFolder()).setInitialBranch("trunk").call())
        {
            git.commit().setMessage("base").setAllowEmpty(true).setAuthor("t", "t@example.invalid")
                .setCommitter("t", "t@example.invalid").call();
            git.branchCreate().setName("target").call();
            var repo = git.getRepository();
            assertNull(GitModelGuard.checkoutRefusal("switch_git_branch", project, repo.getWorkTree()));
            var result = GitCheckoutSupport.checkout(project, repo, "refs/heads/target",
                new GitCheckoutSupport.CheckoutSteps()
                {
                    @Override
                    public boolean beforeCheckout()
                    {
                        admitted.set(true);
                        return true;
                    }
                });
            assertTrue(result.jobError() instanceof GitModelGuard.Refusal);
            assertTrue(result.jobError().getMessage().contains("Unsaved EDT model changes in 'Queued1592'"));
            verify(dirty).getAllLocalContexts();
            assertFalse(result.ranToCompletion());
            assertTrue(result.refreshedProjects().isEmpty());
            assertFalse(CheckoutReloads.isPending(project.getName()));
            assertEquals("refs/heads/trunk", repo.getFullBranch());
        }
    }

    private static IProject project(String name, String... natures) throws Exception
    {
        IProjectDescription description = mock(IProjectDescription.class);
        when(description.getNatureIds()).thenReturn(natures);
        IProject project = mock(IProject.class);
        when(project.getName()).thenReturn(name);
        when(project.isOpen()).thenReturn(true);
        when(project.getDescription()).thenReturn(description);
        return project;
    }

    private static IBmModel model(boolean dirty)
    {
        IBmLocalEditingContext context = mock(IBmLocalEditingContext.class);
        when(context.isDirty()).thenReturn(dirty);
        IBmModel model = mock(IBmModel.class);
        when(model.getAllLocalContexts()).thenReturn(List.of(context));
        when(model.executeReadonlyTask(any())).thenAnswer(call -> {
            IBmTask<?> task = call.getArgument(0);
            return task.execute(mock(IBmTransaction.class), null);
        });
        return model;
    }
}
