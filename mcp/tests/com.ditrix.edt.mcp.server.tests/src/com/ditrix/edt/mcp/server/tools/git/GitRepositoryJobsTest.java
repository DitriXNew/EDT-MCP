// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.git;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IProjectDescription;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.util.FileUtils;
import org.junit.After;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.Timeout;

import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com.ditrix.edt.mcp.server.ActivatorSwap;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.base.OperationJob;
import com.ditrix.edt.mcp.server.utils.ApplicationUpdateJobs;
import com.ditrix.edt.mcp.server.utils.BackgroundJobAdmission;
import com.ditrix.edt.mcp.server.utils.BackgroundJobAdmission.ProjectUse;
import com.ditrix.edt.mcp.server.utils.BackgroundJobRenderer;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.CancellationOutcome;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.Status;
import com.ditrix.edt.mcp.server.utils.BranchBindingLock;
import com.ditrix.edt.mcp.server.utils.CheckoutReloads;
import com.ditrix.edt.mcp.server.utils.LocationScrubber;
import com.ditrix.edt.mcp.server.utils.git.GitModelProject;
import com.ditrix.edt.mcp.server.utils.git.ModuleEditors;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** The job mode of git fetch, pull, push and merge (#1080), over a real git and a real repository. */
public class GitRepositoryJobsTest
{
    private static final String PROJECT = "GitJobs1080"; //$NON-NLS-1$

    private static final Supplier<String> ALLOWED = () -> null;

    @Rule
    public final Timeout timeout = Timeout.seconds(120);

    private final BackgroundJobs jobs = new BackgroundJobs(10, 2);

    private final GitRepositoryJobs git = new GitRepositoryJobs(jobs);

    private Path repository;

    private HangingRemote remote;

    @Before
    public void createRepository() throws Exception
    {
        Assume.assumeTrue("git is not on PATH", gitRuns()); //$NON-NLS-1$
        repository = Files.createTempDirectory("git-jobs"); //$NON-NLS-1$
        try (Git setup = Git.init().setInitialBranch("trunk").setDirectory(repository.toFile()).call()) //$NON-NLS-1$
        {
            commit(setup, "first"); //$NON-NLS-1$
            setup.checkout().setCreateBranch(true).setName("side").call(); //$NON-NLS-1$
            commit(setup, "second"); //$NON-NLS-1$
            setup.checkout().setName("trunk").call(); //$NON-NLS-1$
        }
    }

    @After
    public void tearDown() throws Exception
    {
        if (remote != null)
        {
            remote.close();
        }
        jobs.close();
        if (repository != null)
        {
            FileUtils.delete(repository.toFile(), FileUtils.RECURSIVE | FileUtils.RETRY | FileUtils.IGNORE_ERRORS);
        }
    }

    @Test
    public void onlyTheFourLongSubcommandsRunAsAJob() throws Exception
    {
        for (String command : List.of("fetch", "pull", "push", "merge side")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        {
            assertTrue(command, GitRepositoryJobs.runsAsJob(GitCommand.parseCommand(command)));
        }
        for (String command : List.of("status", "commit -m x", "checkout side", "stash")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        {
            assertFalse(command, GitRepositoryJobs.runsAsJob(GitCommand.parseCommand(command)));
        }
    }

    @Test
    public void aCommandThatEndsInTimeAnswersAsAnInlineCommandDoes() throws Exception
    {
        JsonObject result = json(start("merge side", 45, ALLOWED)); //$NON-NLS-1$

        // The inline shape, and nothing about the job.
        assertEquals(java.util.Set.of("success", "exitCode", "command", "output"), result.keySet()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertTrue(result.toString(), result.get("success").getAsBoolean()); //$NON-NLS-1$
        assertEquals("git merge side", result.get("command").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("second", content()); //$NON-NLS-1$
    }

    @Test
    public void dirtyModelStopsNativeGitAndWithdrawsAnyReload() throws Exception
    {
        IBmModelManager manager = mock(IBmModelManager.class);
        try (var fixture = GitModelProject.open(repository, PROJECT);
            var swap = ActivatorSwap.install(activator -> when(activator.getBmModelManager()).thenReturn(manager));
            var editors = ModuleEditors.install();
            Git setup = Git.open(workTree()))
        {
            var dirty = GitModelProject.model(true);
            var head = setup.getRepository().resolve("HEAD");
            AtomicBoolean registered = new AtomicBoolean();
            when(manager.getModel(fixture.project())).thenAnswer(call -> {
                registered.set(CheckoutReloads.isPending(PROJECT));
                return dirty;
            });
            for (String command : List.of("checkout -- tracked.txt", "checkout -b topic", "switch -c topic",
                "switch side", "pull", "stash branch topic",
                "merge side", "restore tracked.txt", "cherry-pick side", "revert HEAD", "stash"))
            {
                registered.set(false);
                String before = command.startsWith("checkout") ? "local" : "first";
                Files.writeString(repository.resolve("tracked.txt"), before + "\n");
                var args = argv(command);
                var result = json(GitRepositoryCommand.runGitWith(args, workTree(), change -> {
                    throw new AssertionError("Unexpected process or refresh for " + command);
                }));
                assertFalse(command, result.get("success").getAsBoolean());
                assertEquals(command, "git " + command, result.get("command").getAsString());
                assertEquals(command, "EDT did not start git " + args.get(1) + ": Unsaved EDT model changes in '"
                    + PROJECT + "'. Nothing ran. Ask the user to save or discard the edits in EDT. "
                    + "Retry the same call once that is done.", result.get("error").getAsString());
                assertUnmarked(result);
                assertFalse(command, result.has("exitCode"));
                assertEquals(command, List.of("checkout", "switch", "pull", "stash branch").stream()
                    .anyMatch(command::startsWith), registered.get());
                assertFalse(command, CheckoutReloads.isPending(PROJECT));
                assertEquals(command, "refs/heads/trunk", setup.getRepository().getFullBranch());
                assertEquals(command, head, setup.getRepository().resolve("HEAD"));
                assertNull(command, setup.getRepository().exactRef("refs/heads/topic"));
                assertEquals(command, before + "\n", Files.readString(repository.resolve("tracked.txt")));
            }
        }
    }

    @Test
    public void unsavedModuleTextStopsTheFileChangingFormsAndNoOthers() throws Exception
    {
        var manager = mock(IBmModelManager.class);
        try (var fixture = GitModelProject.open(repository, PROJECT);
            var swap = ActivatorSwap.install(activator -> when(activator.getBmModelManager()).thenReturn(manager));
            var editors = ModuleEditors.install())
        {
            var clean = GitModelProject.model(false);
            when(manager.getModel(fixture.project())).thenReturn(clean);
            editors.unsaved("/" + PROJECT + "/src/CommonModules/Calc/Module.bsl");
            Files.writeString(repository.resolve("tracked.txt"), "local\n");
            for (String command : List.of("checkout -- tracked.txt", "switch side", "pull", "merge side",
                "restore tracked.txt", "cherry-pick side", "revert HEAD", "stash", "stash pop"))
            {
                var args = argv(command);
                var result = json(GitRepositoryCommand.runGitWith(args, workTree(), change -> {
                    throw new AssertionError("Unexpected process or refresh for " + command);
                }));
                assertEquals(command, "EDT did not start git " + args.get(1) + ": Unsaved module editors in '"
                    + PROJECT + "': CommonModule.Calc Module (if such an editor shows no unsaved changes, close it). "
                    + "Nothing ran. Ask the user to save or discard the edits "
                    + "in EDT. Retry the same call once that is done.", result.get("error").getAsString());
                assertUnmarked(result);
                assertFalse(command, CheckoutReloads.isPending(PROJECT));
                assertEquals(command, "local\n", Files.readString(repository.resolve("tracked.txt")));
            }
            for (String command : List.of("status", "stash list", "restore --staged tracked.txt"))
            {
                var result = json(GitRepositoryCommand.runGitWith(argv(command), workTree(), change -> { }));
                assertEquals(command, 0, result.get("exitCode").getAsInt());
            }
        }
    }

    @Test
    public void pullRefusedAtTheFinalCheckRedactsTheCommandAndNeverReportsAStart() throws Exception
    {
        var manager = mock(IBmModelManager.class);
        try (var fixture = GitModelProject.open(repository, PROJECT);
            var swap = ActivatorSwap.install(activator -> when(activator.getBmModelManager()).thenReturn(manager));
            var editors = ModuleEditors.install())
        {
            var dirty = GitModelProject.model(true);
            when(manager.getModel(fixture.project())).thenReturn(dirty);
            CountDownLatch release = new CountDownLatch(1);
            String pending = start("pull --server-option=private-value origin side", 0, held(null, release));
            release.countDown();
            JobSnapshot failed = jobs.await(id(pending), 60_000);
            var result = refusedBeforeStart(failed);
            assertEquals("git pull --server-option=[REDACTED] origin side", result.get("command").getAsString());
            assertTrue(result.toString(), result.get("error").getAsString().contains(
                "Unsaved EDT model changes in '" + PROJECT + "'. Nothing ran."));
            assertFalse(BackgroundJobRenderer.render(failed).contains("private-value"));
            assertFalse(CheckoutReloads.isPending(PROJECT));
        }
    }

    private JsonObject refusedBeforeStart(JobSnapshot failed) throws IOException
    {
        assertEquals(Status.FAILED, failed.getStatus());
        assertFalse(failed.getProgress().stream().anyMatch(p -> p.getMessage().equals("git started.")));
        var result = json(failed.getErrorMessage());
        assertFalse(result.toString(), result.get("success").getAsBoolean());
        assertFalse(result.has("exitCode"));
        assertUnmarked(result);
        assertEquals("first", content());
        return result;
    }

    @Test
    public void mergeRefusesIfProjectEnumerationFailsAfterTheJobRecheck() throws Exception
    {
        AtomicBoolean rechecked = new AtomicBoolean();
        // Admission sees the real work tree. Make only the later project scan fail, without moving any files.
        File tree = new File(repository.toString())
        {
            private static final long serialVersionUID = 1L;

            @Override
            public Path toPath()
            {
                if (rechecked.get())
                {
                    throw new IllegalStateException("private work tree detail");
                }
                return super.toPath();
            }
        };
        CountDownLatch release = new CountDownLatch(1);
        String pending = git.start(argv("merge side"), tree, PROJECT, 0, () -> {
            rechecked.set(true);
            return held(null, release).get();
        });
        release.countDown();
        JsonObject result = refusedBeforeStart(jobs.await(id(pending), 60_000));
        assertTrue(rechecked.get());
        String error = result.get("error").getAsString();
        assertTrue(error, error.contains("Could not verify unsaved EDT model changes") && error.contains("Nothing ran."));
        assertTrue(error, error.contains("run clean_project on it or close and reopen the project in EDT."));
        assertEquals("git merge side", result.get("command").getAsString());
        assertFalse(error, error.contains("private work tree detail"));
    }

    @Test
    public void aFailedCommandAnswersGitsOwnExitCodeAndFailsItsJobWithoutAMarker() throws Exception
    {
        JsonObject result = json(start("merge no-such-branch", 45, ALLOWED)); //$NON-NLS-1$

        assertFalse(result.toString(), result.get("success").getAsBoolean()); //$NON-NLS-1$
        assertNotEquals(0, result.get("exitCode").getAsInt()); //$NON-NLS-1$
        assertFalse(result.toString(), result.has("jobId")); //$NON-NLS-1$
        assertUnmarked(result);
    }

    @Test
    public void aLongCommandAnswersItsJobIdAndTheJobDeliversTheInlineAnswer() throws Exception
    {
        CountDownLatch release = new CountDownLatch(1);
        JsonObject running = json(start("merge side", 0, held(null, release))); //$NON-NLS-1$

        assertTrue(running.toString(), running.get("success").getAsBoolean()); //$NON-NLS-1$
        assertEquals("running", running.get("status").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("git merge side", running.get("command").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse("nothing is reported as run yet", running.has("exitCode")); //$NON-NLS-1$ //$NON-NLS-2$
        String next = running.get("nextStep").getAsString(); //$NON-NLS-1$
        assertTrue(next, next.contains("get_job_status") && next.contains("only before git starts")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("first", content()); //$NON-NLS-1$

        release.countDown();
        JobSnapshot done = jobs.await(running.get("jobId").getAsString(), 60_000); //$NON-NLS-1$
        assertEquals(Status.DONE, done.getStatus());
        assertEquals(1L, done.getProgress().stream().filter(p -> p.getMessage().equals("git started.")).count());
        JsonObject result = json((String)done.getResult());
        assertEquals(java.util.Set.of("success", "exitCode", "command", "output"), result.keySet()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertEquals("second", content()); //$NON-NLS-1$
    }

    @Test
    public void aCancelBeforeGitStartsRunsNothing() throws Exception
    {
        CountDownLatch waiting = new CountDownLatch(1);
        String id = id(start("merge side", 0, held(waiting, new CountDownLatch(1)))); //$NON-NLS-1$
        await(waiting);

        assertEquals(CancellationOutcome.CANCELLED, jobs.cancel(id).getOutcome());

        assertEquals(Status.CANCELLED, jobs.await(id, 60_000).getStatus());
        assertEquals("the work tree is untouched", "first", content()); //$NON-NLS-1$ //$NON-NLS-2$
        awaitRepositoryFree();
    }

    @Test
    public void aCancelOfAStartedPullIsRefusedAndTheJobReportsGitsOutcome() throws Exception
    {
        hangingRemote();
        String id = id(start("pull " + remote.url + " side", 0, ALLOWED)); //$NON-NLS-1$ //$NON-NLS-2$
        await(remote.connected);

        assertEquals(CancellationOutcome.ALREADY_COMMITTED, jobs.cancel(id).getOutcome());
        assertEquals("git still runs", Status.RUNNING, jobs.get(id).getStatus()); //$NON-NLS-1$

        remote.close();
        JobSnapshot ended = jobs.await(id, 60_000);
        assertEquals(Status.FAILED, ended.getStatus());
        JsonObject result = json(ended.getErrorMessage());
        assertTrue("git's own failure: " + result, result.has("exitCode")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("the branch-binding lock is free again", BranchBindingLock.tryLock()); //$NON-NLS-1$
        BranchBindingLock.unlock();
    }

    @Test
    public void aCancelledPushIsKilledAndSaysTheRemoteOutcomeIsUnknown() throws Exception
    {
        JsonObject report = cancelStarted("push " + hangingRemote() + " side"); //$NON-NLS-1$ //$NON-NLS-2$

        String error = report.get("error").getAsString(); //$NON-NLS-1$
        assertTrue(error, error.contains("cancelled (cancel_job)") && error.contains("remote accepted the update is not known")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(report.toString(), report.get(ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN).getAsBoolean());
    }

    @Test
    public void aCancelledFetchIsKilledAndIsSafeToRepeat() throws Exception
    {
        JsonObject report = cancelStarted("fetch " + hangingRemote()); //$NON-NLS-1$

        String error = report.get("error").getAsString(); //$NON-NLS-1$
        assertTrue(error, error.contains("cancelled (cancel_job)") && error.contains("repeating the fetch is safe")); //$NON-NLS-1$ //$NON-NLS-2$
        assertUnmarked(report);
    }

    private JsonObject cancelStarted(String command) throws Exception
    {
        String id = id(start(command, 0, ALLOWED));
        await(remote.connected);

        assertEquals(CancellationOutcome.TERMINATED, jobs.cancel(id).getOutcome());

        await(remote.closed); // git is gone
        JobSnapshot cancelled = jobs.await(id, 60_000);
        assertEquals(Status.CANCELLED, cancelled.getStatus());
        JsonObject report = json((String)cancelled.getResult());
        assertFalse(report.toString(), report.get("success").getAsBoolean()); //$NON-NLS-1$
        assertEquals("git " + command, report.get("command").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        return report;
    }

    @Test
    public void aCancelThatWinsAfterGitSucceededKeepsTheSuccess() throws Exception
    {
        git.controls = () -> new GitRunControl(new GitProcessTree.ProcessWatch())
        {
            @Override
            boolean conclude()
            {
                requestStop(); // the cancel arrives between git's exit and the worker's decision
                return super.conclude();
            }
        };

        JsonObject result = json(start("merge side", 45, ALLOWED)); //$NON-NLS-1$

        assertTrue(result.toString(), result.get("success").getAsBoolean()); //$NON-NLS-1$
        assertEquals("second", content()); //$NON-NLS-1$
    }

    @Test
    public void aPullOrPushKilledAtItsLimitIsMarkedAndAFetchIsNot() throws Exception
    {
        git.timeoutMillis = 1;
        String url = hangingRemote();

        JsonObject pull = json(start("pull " + url + " side", 45, ALLOWED)); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(pull.toString(), pull.get("error").getAsString().contains("timed out")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(pull.toString(), pull.get("error").getAsString().contains("check 'status'")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(pull.toString(), pull.get(ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN).getAsBoolean());
        JsonObject push = json(start("push " + url + " side", 45, ALLOWED)); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(push.toString(), push.get(ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN).getAsBoolean());
        JsonObject fetch = json(start("fetch " + url, 45, ALLOWED)); //$NON-NLS-1$
        assertTrue(fetch.toString(), fetch.get("error").getAsString().contains("timed out")); //$NON-NLS-1$ //$NON-NLS-2$
        assertUnmarked(fetch);
    }

    @Test
    public void aRunningJobHoldsTheRepositoryAndItsProjectsUntilItEnds() throws Exception
    {
        CountDownLatch release = new CountDownLatch(1);
        String id = id(start("merge side", 0, held(null, release))); //$NON-NLS-1$

        for (String command : List.of("commit -m x", "fetch", "pull", "checkout side")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        {
            // Addressed through another project: the repository is held, not only the project.
            String refusal = git.activeJobRefusal(argv(command), workTree(), "Sibling1080"); //$NON-NLS-1$
            assertNotNull(command, refusal);
            assertTrue(refusal, refusal.contains(id) && refusal.contains("Nothing ran.")); //$NON-NLS-1$
        }
        assertNull("reading stays possible", git.activeJobRefusal(argv("status"), workTree(), PROJECT)); //$NON-NLS-1$ //$NON-NLS-2$
        JobSnapshot holder = BackgroundJobAdmission.activeProjectJob(jobs, PROJECT);
        assertEquals("a merge holds its project against every tool", id, holder.getId()); //$NON-NLS-1$
        AtomicInteger rechecks = new AtomicInteger();
        String second = start("merge side", 0, () -> { //$NON-NLS-1$
            rechecks.incrementAndGet();
            return null;
        });
        assertTrue(second, ToolResult.isErrorPayload(second) && second.contains(id));

        release.countDown();
        assertEquals(Status.DONE, jobs.await(id, 60_000).getStatus());
        assertEquals("the refused command never ran", 0, rechecks.get()); //$NON-NLS-1$
        assertNull(git.activeJobRefusal(argv("commit -m x"), workTree(), PROJECT)); //$NON-NLS-1$
        assertNull(BackgroundJobAdmission.activeProjectJob(jobs, PROJECT));
    }

    @Test
    public void aFetchHoldsTheRepositoryButNotTheProject() throws Exception
    {
        String id = id(start("fetch " + hangingRemote(), 0, ALLOWED)); //$NON-NLS-1$

        String refusal = git.activeJobRefusal(argv("commit -m x"), workTree(), PROJECT); //$NON-NLS-1$
        assertTrue(refusal, refusal.contains("(job " + id + ", git fetch)")); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(BackgroundJobAdmission.activeProjectJob(jobs, PROJECT));

        remote.close();
        jobs.await(id, 60_000);
    }

    @Test
    public void aFetchOrPushAndADeletionOfAProjectOfTheWorkTreeRefuseEachOther() throws Exception
    {
        String sibling = "GitJobsSibling1080"; //$NON-NLS-1$
        IWorkspace workspace = ResourcesPlugin.getWorkspace();
        IProject project = workspace.getRoot().getProject(sibling);
        IProjectDescription description = workspace.newProjectDescription(sibling);
        description.setLocation(org.eclipse.core.runtime.Path.fromOSString(repository.resolve(sibling).toString()));
        project.create(description, null);
        try
        {
            project.open(null);
            for (String command : List.of("fetch no-such-remote", "push no-such-remote side")) //$NON-NLS-1$ //$NON-NLS-2$
            {
                CountDownLatch running = new CountDownLatch(1);
                String id = id(start(command, 0, held(null, running)));
                for (String held : List.of(PROJECT, sibling))
                {
                    assertEquals(command, id, json(OperationJob.busyRefusal(jobs, deletion(held))).get("blockingJobId") //$NON-NLS-1$
                        .getAsString());
                    for (ProjectUse free : List.of(ProjectUse.PUBLISH, ProjectUse.EXCLUSIVE, ProjectUse.APPLICATION))
                    {
                        assertNull(command + ' ' + free, BackgroundJobAdmission.activeProjectJob(jobs, free, List.of(held)));
                    }
                }
                running.countDown();
                jobs.await(id, 60_000);
                awaitRepositoryFree();

                CountDownLatch deleting = new CountDownLatch(1);
                String deletion = OperationJob.start(jobs, deletion(sibling), steps -> held(null, deleting).get()).getId();
                String refused = start(command, 0, () -> {
                    throw new AssertionError("git must not start beside the deletion"); //$NON-NLS-1$
                });
                assertEquals(command, deletion, json(refused).get("blockingJobId").getAsString()); //$NON-NLS-1$
                deleting.countDown();
                jobs.await(deletion, 60_000);
                awaitRepositoryFree();
            }
        }
        finally
        {
            project.delete(false, true, null);
        }
    }

    private static OperationJob.Call deletion(String project)
    {
        return new OperationJob.Call("delete_project", "the deletion of '" + project + "'", "Check it.", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            60_000L, OperationJob.Hold.project(ProjectUse.DELETE, project), java.util.Map.of());
    }

    @Test
    public void aRefusalOfTheRecheckIsTheAnswerAndGitDoesNotStart() throws Exception
    {
        String refusal = ToolResult.error("the repository moved").toJson(); //$NON-NLS-1$

        assertEquals(refusal, start("merge side", 45, () -> refusal)); //$NON-NLS-1$
        assertEquals("first", content()); //$NON-NLS-1$
    }

    @Test
    public void aFullRegistryRunsNothing() throws Exception
    {
        jobs.close();

        JsonObject result = json(start("merge side", 45, ALLOWED)); //$NON-NLS-1$

        assertFalse(result.toString(), result.get("success").getAsBoolean()); //$NON-NLS-1$
        assertTrue(result.toString(), result.get("error").getAsString().contains("Nothing ran")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("first", content()); //$NON-NLS-1$
    }

    // ---- helpers ----

    private String start(String command, int waitSeconds, Supplier<String> recheck) throws Exception
    {
        return git.start(argv(command), workTree(), PROJECT, waitSeconds, recheck);
    }

    private static List<String> argv(String command) throws Exception
    {
        return GitCommand.parseCommand(command);
    }

    private java.io.File workTree()
    {
        return repository.toFile();
    }

    /** A recheck that holds the job right before git until {@code release}, or until a cancel interrupts it. */
    private static Supplier<String> held(CountDownLatch waiting, CountDownLatch release)
    {
        return () -> {
            if (waiting != null)
            {
                waiting.countDown();
            }
            try
            {
                release.await();
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
            }
            return null;
        };
    }

    private String content() throws IOException
    {
        return Files.readString(repository.resolve("tracked.txt"), StandardCharsets.UTF_8).trim(); //$NON-NLS-1$
    }

    private void commit(Git setup, String text) throws Exception
    {
        Files.writeString(repository.resolve("tracked.txt"), text + "\n", StandardCharsets.UTF_8); //$NON-NLS-1$ //$NON-NLS-2$
        setup.add().addFilepattern("tracked.txt").call(); //$NON-NLS-1$
        setup.commit().setSign(Boolean.FALSE).setAuthor("Tests", "tests@example.com") //$NON-NLS-1$ //$NON-NLS-2$
            .setCommitter("Tests", "tests@example.com").setMessage(text).call(); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static JsonObject json(String answer)
    {
        return JsonParser.parseString(answer).getAsJsonObject();
    }

    private static String id(String answer)
    {
        JsonObject running = json(answer);
        assertEquals(answer, "running", running.get("status").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        return running.get("jobId").getAsString(); //$NON-NLS-1$
    }

    private static void assertUnmarked(JsonObject result)
    {
        assertFalse(result.toString(), result.has(ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN));
        assertFalse(result.toString(), result.has(ToolResult.KEY_MUTATION_COMMITTED));
    }

    private static void await(CountDownLatch latch) throws InterruptedException
    {
        assertTrue(latch.await(60, TimeUnit.SECONDS));
    }

    private static boolean gitRuns()
    {
        try
        {
            Process probe = new ProcessBuilder("git", "--version").redirectErrorStream(true).start(); //$NON-NLS-1$ //$NON-NLS-2$
            probe.getInputStream().readAllBytes();
            return probe.waitFor() == 0;
        }
        catch (IOException e)
        {
            return false;
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** Opens a remote that accepts the connection and never answers. */
    private String hangingRemote() throws IOException
    {
        remote = new HangingRemote();
        return remote.url;
    }

    private static final class HangingRemote implements AutoCloseable
    {
        final CountDownLatch connected = new CountDownLatch(1);
        final CountDownLatch closed = new CountDownLatch(1);
        final String url;
        private final ServerSocket server = new ServerSocket(0, 5, InetAddress.getLoopbackAddress());
        private volatile Socket socket;

        HangingRemote() throws IOException
        {
            url = "git://127.0.0.1:" + server.getLocalPort() + "/repo.git"; //$NON-NLS-1$ //$NON-NLS-2$
            Thread holder = new Thread(this::hold, "git-jobs-remote"); //$NON-NLS-1$
            holder.setDaemon(true);
            holder.start();
        }

        private void hold()
        {
            try (Socket accepted = server.accept())
            {
                socket = accepted;
                connected.countDown();
                InputStream in = accepted.getInputStream();
                while (in.read() != -1)
                {
                    // read the request and say nothing back
                }
            }
            catch (IOException e)
            {
                // a reset or closed connection ends the wait too
            }
            finally
            {
                closed.countDown();
            }
        }

        @Override
        public void close() throws IOException
        {
            server.close();
            Socket open = socket;
            if (open != null)
            {
                open.close();
            }
        }
    }

    @Test
    public void aRunningUpdateRefusesEveryCommandThatRewritesItsProject() throws Exception
    {
        CountDownLatch release = new CountDownLatch(1);
        var update = new ApplicationUpdateJobs(jobs).start(PROJECT, "app", () -> { //$NON-NLS-1$
            try
            {
                release.await();
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
            }
            return "{}"; //$NON-NLS-1$
        });
        String id = update.job().getId();
        for (String command : List.of("pull", "merge side", "checkout side", "switch side", "stash")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        {
            String refusal = git.activeJobRefusal(argv(command), workTree(), PROJECT);
            assertNotNull(command, refusal);
            assertEquals(command, id, json(refusal).get("blockingJobId").getAsString()); //$NON-NLS-1$
        }
        for (String command : List.of("fetch", "push", "commit -m x")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            assertNull(command, git.activeJobRefusal(argv(command), workTree(), PROJECT));
        }
        String merge = start("merge side", 0, ALLOWED); //$NON-NLS-1$
        assertEquals(merge, id, json(merge).get("blockingJobId").getAsString()); //$NON-NLS-1$
        assertEquals("the merge did not run", "first", content()); //$NON-NLS-1$ //$NON-NLS-2$

        release.countDown();
        jobs.await(id, 60_000);
    }

    @Test
    public void aTextForTheServerStaysOutOfEveryAnswerAndOfTheJobsRecord() throws Exception
    {
        String token = "TOKEN-do-not-echo"; //$NON-NLS-1$
        assertServerTextIsNowhere("push --push-option=" + token + " -o " + token + "-2 no-such-remote side", token); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        // Git takes the "--" as the value of --repo, so the option after it is still one.
        assertServerTextIsNowhere("push --repo -- --push-option=" + token + " no-such-remote side", token); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private void assertServerTextIsNowhere(String command, String token) throws Exception
    {
        CountDownLatch release = new CountDownLatch(1);
        String pending;
        String refused;
        try (var caller = LocationScrubber.asCaller(List.of(command)))
        {
            LocationScrubber.keepAsCaller(argv(command));
            pending = start(command, 0, held(null, release));
            refused = start(command, 0, ALLOWED);
        }
        release.countDown();
        JobSnapshot failed = jobs.await(id(pending), 60_000);

        assertEquals(Status.FAILED, failed.getStatus());
        assertTrue(failed.getCallerValues().toString(), failed.getCallerValues().contains("no-such-remote")); //$NON-NLS-1$
        assertTrue(failed.getErrorMessage(), failed.getErrorMessage().contains("--push-option=[REDACTED]")); //$NON-NLS-1$
        for (String text : List.of(pending, refused, failed.getCallerValues().toString(), failed.getErrorMessage(),
            BackgroundJobRenderer.render(failed)))
        {
            assertFalse(text, text.contains(token));
        }
        awaitRepositoryFree();
    }

    /** The end of a job is published before its worker lets the repository go. */
    private void awaitRepositoryFree() throws Exception
    {
        while (git.activeJobRefusal(argv("commit -m x"), workTree(), PROJECT) != null) //$NON-NLS-1$
        {
            Thread.sleep(10);
        }
    }

    @Test
    public void aKilledGitThatHasNotExitedKeepsTheRepository() throws Exception
    {
        AtomicReference<Runnable> exited = new AtomicReference<>();
        git.controls = () -> new GitRunControl(new GitProcessTree.ProcessWatch()
        {
            @Override
            void whenExited(Runnable action)
            {
                exited.set(action);
            }
        });

        String json = start("merge side", 45, ALLOWED); //$NON-NLS-1$

        assertTrue(json, json(json).get("success").getAsBoolean()); //$NON-NLS-1$
        assertNotNull("the repository is held", git.activeJobRefusal(argv("commit -m x"), workTree(), PROJECT)); //$NON-NLS-1$ //$NON-NLS-2$
        assertNotNull("and its project", BackgroundJobAdmission.activeProjectJob(jobs, PROJECT)); //$NON-NLS-1$
        exited.get().run();
        assertNull(git.activeJobRefusal(argv("commit -m x"), workTree(), PROJECT)); //$NON-NLS-1$
    }

    @Test
    public void theWatchReportsTheExitOfALiveProcessAndNothingAliveAtOnce() throws Exception
    {
        CountDownLatch none = new CountDownLatch(1);
        new GitProcessTree.ProcessWatch().whenExited(none::countDown);
        assertEquals(0, none.getCount());

        // Waits for its input: alive until it is killed.
        Process process = new ProcessBuilder("git", "hash-object", "--stdin").start(); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        try
        {
            GitProcessTree.ProcessWatch watch = new GitProcessTree.ProcessWatch();
            watch.started(process);
            CountDownLatch gone = new CountDownLatch(1);
            watch.whenExited(gone::countDown);
            assertEquals("still running", 1, gone.getCount()); //$NON-NLS-1$
            process.destroyForcibly();
            await(gone);
        }
        finally
        {
            process.destroyForcibly();
        }
    }

    @Test
    public void aRefreshThatOutlivesItsWaitKeepsTheRepositoryAndItsProject() throws Exception
    {
        IWorkspace workspace = ResourcesPlugin.getWorkspace();
        IProject project = workspace.getRoot().getProject(PROJECT);
        IProjectDescription description = workspace.newProjectDescription(PROJECT);
        description.setLocation(org.eclipse.core.runtime.Path.fromOSString(repository.toRealPath().toString()));
        project.create(description, null);
        project.open(null);
        OperationJob.Call call = new OperationJob.Call(GitCommand.NAME, "git merge", "Check it.", 60_000L, //$NON-NLS-1$ //$NON-NLS-2$
            OperationJob.Hold.project(PROJECT), java.util.Map.of());
        try
        {
            // The refresh needs the project's rule and waits for it.
            Job.getJobManager().beginRule(project, null);
            try
            {
                OperationJob.run(jobs, call, 45, steps -> {
                    GitRefresh.refreshWorkTree(repository.toFile(), () -> 100L, null);
                    return ToolResult.success().toJson();
                });
                assertNotNull(BackgroundJobAdmission.activeProjectJob(jobs, PROJECT));
            }
            finally
            {
                Job.getJobManager().endRule(project);
            }
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
            while (BackgroundJobAdmission.activeProjectJob(jobs, PROJECT) != null)
            {
                assertTrue("the project was never released", System.nanoTime() < end); //$NON-NLS-1$
                Thread.sleep(10);
            }
        }
        finally
        {
            project.delete(false, true, null);
        }
    }
}
