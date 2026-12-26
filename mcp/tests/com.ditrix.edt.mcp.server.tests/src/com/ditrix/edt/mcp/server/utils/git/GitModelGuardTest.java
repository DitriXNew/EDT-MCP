// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils.git;

import static com.ditrix.edt.mcp.server.utils.git.GitModelProject.model;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IProjectDescription;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.jgit.api.Git;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com.ditrix.edt.mcp.server.ActivatorSwap;
import com.ditrix.edt.mcp.server.host.HostKind;
import com.ditrix.edt.mcp.server.utils.BranchBindingLock;
import com.ditrix.edt.mcp.server.utils.CheckoutReloads;
import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com.ditrix.edt.mcp.server.utils.McpJobs;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker.NotReadyReason;

public class GitModelGuardTest
{
    private static final String CONFIGURATION = "com._1c.g5.v8.dt.core.V8ConfigurationNature";
    private static final String EXTENSION = "com._1c.g5.v8.dt.core.V8ExtensionNature";
    private static final String EXTERNAL = "com._1c.g5.v8.dt.core.V8ExternalObjectsNature";
    private static final String RECOVERY = "Check list_projects and wait briefly for 'ready'. If a project's model "
        + "stays unreadable, ask the user to save any edits first, then run clean_project on it or close and reopen "
        + "the project in EDT";

    @Rule
    public TemporaryFolder temporary = new TemporaryFolder();

    private final IBmModelManager manager = mock(IBmModelManager.class);
    private ActivatorSwap swap;

    @Before
    public void installManager() throws Exception
    {
        swap = ActivatorSwap.install(activator -> when(activator.getBmModelManager()).thenReturn(manager));
    }

    @After
    public void restoreManager() throws Exception
    {
        swap.close();
    }

    @Test
    public void onlyWindowedHostsInspectEditors() throws Exception
    {
        IProject base = project("Base", CONFIGURATION);
        GitModelGuard.check(HostKind.HEADLESS, () -> {
            throw new AssertionError("Headless host enumerated projects");
        });
        IBmModel dirty = model(true);
        when(manager.getModel(base)).thenReturn(dirty);
        var refusal = assertThrows(GitModelGuard.Refusal.class,
            () -> GitModelGuard.check(HostKind.WINDOWED, () -> List.of(base)));
        assertEquals("Unsaved EDT model changes in 'Base'", refusal.getMessage());
    }

    @Test
    public void dirtySiblingsBlockACleanAddressedProjectAndAreNamedInOrder() throws Exception
    {
        IProject base = project("Base", CONFIGURATION);
        IProject extension = project("Tests", EXTENSION);
        IProject external = project("Reports", EXTERNAL);
        when(manager.getModel(any(IProject.class))).thenAnswer(call -> model(call.getArgument(0) != base));
        assertEquals("Unsaved EDT model changes in 'Tests'",
            GitModelGuard.refusal(List.of(base, extension), p -> NotReadyReason.NONE).getMessage());
        assertEquals("Unsaved EDT model changes in 'Reports', 'Tests'",
            GitModelGuard.refusal(List.of(base, extension, external), p -> NotReadyReason.NONE).getMessage());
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
        verify(manager, never()).getModel(any(IProject.class));
    }

    @Test
    public void onlyAKnownUnstartedContextCanPassWithoutARegisteredModel() throws Exception
    {
        IProject loading = project("Loading", EXTERNAL);
        assertNull(GitModelGuard.refusal(List.of(loading), p -> NotReadyReason.CONTEXT_NOT_STARTED));
        for (var state : List.of(NotReadyReason.CONTEXT_STARTING, NotReadyReason.CONTEXT_RESTARTING,
            NotReadyReason.MANAGER_UNAVAILABLE, NotReadyReason.MODEL_NOT_REGISTERED, NotReadyReason.NONE))
        {
            assertEquals(state.name(), "Could not verify unsaved EDT model changes in 'Loading'. " + RECOVERY,
                GitModelGuard.refusal(List.of(loading), p -> state).getMessage());
        }
        IBmModel ready = model(false);
        when(manager.getModel(loading)).thenReturn(ready);
        assertNull(GitModelGuard.refusal(List.of(loading), p -> NotReadyReason.CONTEXT_STARTING));
        verify(ready).executeReadonlyTask(any());
        verify(ready).getAllLocalContexts();
        when(EdtAccess.projects().getBmModelManager()).thenReturn(null);
        assertEquals("Could not verify unsaved EDT model changes in 'Loading'. " + RECOVERY,
            GitModelGuard.refusal(List.of(loading), p -> NotReadyReason.CONTEXT_NOT_STARTED).getMessage());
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
        when(manager.getModel(absent)).thenThrow(new IllegalStateException("private service text"));
        when(manager.getModel(dirty)).thenReturn(edited);
        when(manager.getModel(broken)).thenReturn(unreadable);
        var result = GitModelGuard.refusal(List.of(unknown, dirty, broken, absent), p -> NotReadyReason.CONTEXT_NOT_STARTED);
        assertEquals("Unsaved EDT model changes in 'Dirty'. "
            + "Could not verify unsaved EDT model changes in 'Absent', 'Broken', 'Unknown'. "
            + RECOVERY, result.getMessage());
    }

    @Test
    public void checkoutJobChecksAgainAfterAdmissionAndWithdrawsItsReloadOnRefusal() throws Exception
    {
        IProject project = project("Queued1592", EXTENSION);
        AtomicBoolean admitted = new AtomicBoolean();
        IBmModel clean = model(false);
        IBmModel dirty = model(true);
        when(manager.getModel(project)).thenAnswer(call -> admitted.get() ? dirty : clean);
        try (Git git = Git.init().setDirectory(temporary.newFolder()).setInitialBranch("trunk").call())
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

    @Test
    public void projectAddedAfterSchedulingRuleSelectionRefusesBeforeCheckout() throws Exception
    {
        try (Git git = Git.init().setDirectory(temporary.newFolder()).setInitialBranch("trunk").call();
            var base = GitModelProject.open(git.getRepository().getWorkTree().toPath(), "Base1592"))
        {
            git.commit().setMessage("base").setAllowEmpty(true).setAuthor("t", "t@example.invalid")
                .setCommitter("t", "t@example.invalid").call();
            git.branchCreate().setName("target").call();
            var repo = git.getRepository();
            var job = new EGitCheckoutJob(base.project(), repo, "refs/heads/target");
            assertTrue(job.getRule().contains(base.project()));
            try (var added = GitModelProject.open(repo.getWorkTree().toPath(), "Added1592"))
            {
                assertFalse(job.getRule().contains(added.project()));
                var clean = model(false);
                when(manager.getModel(any(IProject.class))).thenReturn(clean);
                McpJobs.schedule(job);
                assertTrue(job.join(30_000, null));
                verify(manager).getModel(added.project());
                assertFalse(job.entered());
                assertTrue(job.failure() instanceof GitModelGuard.Refusal);
                var refusal = (GitModelGuard.Refusal)job.failure();
                assertEquals("The checkout now covers additional workspace projects", refusal.getMessage());
                assertTrue(refusal.nothingChanged("switch_git_branch").contains("Nothing ran."));
                assertEquals("refs/heads/trunk", repo.getFullBranch());
            }
        }
    }

    @Test
    public void checkoutReadsEditsMadeWhileWaitingForTheWorkspaceRule() throws Exception
    {
        waitForProjectRule(false);
    }

    @Test
    public void cancellingTheRuleWaitPreventsCheckoutAndReportsNothingRan() throws Exception
    {
        waitForProjectRule(true);
    }

    private void waitForProjectRule(boolean cancel) throws Exception
    {
        try (Git git = Git.init().setDirectory(temporary.newFolder()).setInitialBranch("trunk").call();
            var fixture = GitModelProject.open(git.getRepository().getWorkTree().toPath(), "Held1592"))
        {
            git.commit().setMessage("base").setAllowEmpty(true).setAuthor("t", "t@example.invalid")
                .setCommitter("t", "t@example.invalid").call();
            git.branchCreate().setName("target").call();
            var repo = git.getRepository();
            var project = fixture.project();
            var clean = model(false);
            var dirty = model(true);
            when(manager.getModel(project)).thenReturn(clean);
            assertNull(GitModelGuard.checkoutRefusal("switch_git_branch", project, repo.getWorkTree()));
            var job = new EGitCheckoutJob(project, repo, "refs/heads/target");
            assertNotNull(job.getRule());
            assertTrue(job.getRule().contains(project));
            assertTrue(BranchBindingLock.tryLock());
            try
            {
                Job.getJobManager().beginRule(project, null);
                try
                {
                    McpJobs.schedule(job);
                    assertEquals(Job.WAITING, job.getState());
                    if (cancel)
                    {
                        var late = new GitCheckoutSupport.LateConclusion(() -> {
                            throw new AssertionError("A cancelled wait needs no late checkout");
                        });
                        assertNull(GitCheckoutSupport.awaitCheckoutOrHandOff(job, 0, () -> List.of(project.getName()), late));
                        late.jobEnded();
                    }
                    else
                    {
                        when(manager.getModel(project)).thenReturn(dirty);
                    }
                }
                finally
                {
                    Job.getJobManager().endRule(project);
                }
                assertTrue(job.join(30_000, null));
            }
            finally
            {
                BranchBindingLock.unlock();
            }
            assertFalse(job.entered());
            assertTrue(job.failure() instanceof GitModelGuard.Refusal);
            var refusal = (GitModelGuard.Refusal)job.failure();
            assertEquals(cancel ? "The wait for other work on these projects to end was cancelled or timed out" : "Unsaved EDT model changes in 'Held1592'",
                refusal.getMessage());
            assertTrue(refusal.nothingChanged("switch_git_branch").contains("Nothing ran."));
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
}
