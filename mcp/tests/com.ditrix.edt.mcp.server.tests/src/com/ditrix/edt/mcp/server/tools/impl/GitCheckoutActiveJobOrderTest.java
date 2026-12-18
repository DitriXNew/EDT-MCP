// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import org.eclipse.core.resources.IProject;
import org.eclipse.jgit.api.Git;
import org.junit.Test;

import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.BackgroundJobAdmission;
import com.ditrix.edt.mcp.server.utils.BackgroundJobPolling;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * #1080: while a project job (e.g. a switch moving the repository away from a branch) is active, switch_git_branch
 * and create_git_branch with a checkout answer the admission refusal before their pre-checks read the repository.
 */
public class GitCheckoutActiveJobOrderTest
{
    private interface GitWork
    {
        void run(Git git, IProject project, String jobId) throws Exception;
    }

    @Test(timeout = 60_000)
    public void aSwitchToTheBranchAJobIsLeavingAnswersTheActiveJobNotAlreadyOn() throws Exception
    {
        withBusyProject((git, project, jobId) -> {
            String answer = new SwitchGitBranchTool().switchBranch(project, git.getRepository(), "master", 0); //$NON-NLS-1$
            assertActiveJobRefusal(answer, project.getName(), jobId);
            assertFalse(answer, answer.contains("Already on branch")); //$NON-NLS-1$
        });
    }

    @Test(timeout = 60_000)
    public void aCreateWithCheckoutCreatesNothingWhileTheProjectHasAnActiveJob() throws Exception
    {
        withBusyProject((git, project, jobId) -> {
            String answer = new CreateGitBranchTool().createBranch(project, git.getRepository(), "feature/new", null, //$NON-NLS-1$
                Integer.valueOf(0), null, false);
            assertActiveJobRefusal(answer, project.getName(), jobId);
            assertNull("the branch must not be created", git.getRepository().findRef("feature/new")); //$NON-NLS-1$ //$NON-NLS-2$
        });
    }

    private static void assertActiveJobRefusal(String answer, String projectName, String jobId)
    {
        assertTrue(answer, ToolResult.isErrorPayload(answer));
        JsonObject json = JsonParser.parseString(answer).getAsJsonObject();
        assertFalse(answer, json.has(ToolResult.KEY_MUTATION_COMMITTED));
        assertFalse(answer, json.has(ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN));
        assertTrue(answer, json.get(ToolResult.KEY_ERROR).getAsString().contains("project '" + projectName //$NON-NLS-1$
            + "' already has an active project job '" + jobId + "' (poll it with get_job_status)")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(answer, answer.contains(McpConstants.NOTHING_RAN_RETRY_IS_SAFE));
    }

    private static void withBusyProject(GitWork work) throws Exception
    {
        String projectName = "GitBusy" + UUID.randomUUID(); //$NON-NLS-1$
        IProject project = mock(IProject.class);
        when(project.getName()).thenReturn(projectName);
        CountDownLatch release = new CountDownLatch(1);
        BackgroundJobAdmission.Submission busy = new BackgroundJobAdmission(BackgroundJobs.shared(),
            "test_busy_tool", "busy").startProject(projectName, null, progress -> { //$NON-NLS-1$ //$NON-NLS-2$
                release.await(30, TimeUnit.SECONDS);
                return "{\"success\":true}"; //$NON-NLS-1$
            });
        assertTrue(busy.admitted());
        Path dir = Files.createTempDirectory("gitbusy1080"); //$NON-NLS-1$
        try (Git git = Git.init().setDirectory(dir.toFile()).setInitialBranch("master").call()) //$NON-NLS-1$
        {
            git.commit().setMessage("base").setAllowEmpty(true) //$NON-NLS-1$
                .setAuthor("t", "t@example.invalid").setCommitter("t", "t@example.invalid").call(); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            work.run(git, project, busy.job().getId());
        }
        finally
        {
            release.countDown();
            assertEquals(BackgroundJobs.Status.DONE,
                BackgroundJobPolling.await(BackgroundJobs.shared(), busy.job().getId(), 30).getStatus());
            try (Stream<Path> walk = Files.walk(dir))
            {
                walk.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }
    }
}
