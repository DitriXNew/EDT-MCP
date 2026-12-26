// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.jgit.api.CheckoutResult;
import org.junit.Test;
import org.mockito.Mockito;

import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.git.GitCheckoutJobs;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * The job mode of switch_git_branch and of create_git_branch with a checkout (#1080): the wait parameter, and what
 * each answer says has already happened.
 */
public class GitBranchJobModeTest
{
    private static JsonObject json(String answer)
    {
        return JsonParser.parseString(answer).getAsJsonObject();
    }

    private static CheckoutResult checkoutResult(CheckoutResult.Status status)
    {
        CheckoutResult result = Mockito.mock(CheckoutResult.class);
        Mockito.when(result.getStatus()).thenReturn(status);
        Mockito.when(result.getUndeletedList()).thenReturn(List.of("locked.txt")); //$NON-NLS-1$
        Mockito.when(result.getConflictList()).thenReturn(List.of("a.txt")); //$NON-NLS-1$
        return result;
    }

    private static boolean flag(JsonObject json, String key)
    {
        return json.has(key) && json.get(key).getAsBoolean();
    }

    @Test
    public void bothToolsDeclareTheWaitWithItsRange()
    {
        for (String schema : List.of(new SwitchGitBranchTool().getInputSchema(),
            new CreateGitBranchTool().getInputSchema()))
        {
            JsonObject wait = json(schema).getAsJsonObject("properties").getAsJsonObject("waitSeconds"); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals("integer", wait.get("type").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals(0, wait.get("minimum").getAsInt()); //$NON-NLS-1$
            assertEquals(GitCheckoutJobs.MAX_WAIT_SECONDS, wait.get("maximum").getAsInt()); //$NON-NLS-1$
        }
        assertTrue(new SwitchGitBranchTool().getDescription().contains("get_job_status")); //$NON-NLS-1$
        assertTrue(new CreateGitBranchTool().getDescription().contains("get_job_status")); //$NON-NLS-1$
    }

    @Test
    public void anOutOfRangeWaitIsRefusedBeforeAnythingElse()
    {
        Map<String, String> params = new HashMap<>();
        params.put("waitSeconds", "46"); //$NON-NLS-1$ //$NON-NLS-2$
        for (String answer : List.of(new SwitchGitBranchTool().execute(params),
            new CreateGitBranchTool().execute(params)))
        {
            String error = json(answer).get("error").getAsString(); //$NON-NLS-1$
            assertTrue(error, error.contains("waitSeconds") && error.contains("46") && error.contains("0 to 45")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
    }

    @Test
    public void aCancelledSwitchSaysTheWorkingTreeWasNotTouched()
    {
        GitCheckoutJobs.Call call = SwitchGitBranchTool.jobCall("P", "main", "feature"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        JsonObject cancelled = json(call.cancelled());
        assertFalse(flag(cancelled, "success")); //$NON-NLS-1$
        assertFalse(flag(cancelled, ToolResult.KEY_MUTATION_COMMITTED));
        assertFalse(flag(cancelled, ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN));
        String error = cancelled.get("error").getAsString(); //$NON-NLS-1$
        assertTrue(error, error.contains("still on 'main'") && error.contains("not touched")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(call.accepted(), call.accepted().contains("'main'") && call.accepted().contains("'feature'")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("main", call.identity().get("previousBranch")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(call.lost(), call.lost().contains("list_git_branches")); //$NON-NLS-1$
    }

    @Test
    public void aSwitchThatHappenedAndThenFailedSaysTheChangeIsIn()
    {
        assertTrue(flag(json(SwitchGitBranchTool.movedAwayError("feature", "main")), //$NON-NLS-1$ //$NON-NLS-2$
            ToolResult.KEY_MUTATION_COMMITTED));
        JsonObject nondeleted = json(SwitchGitBranchTool.mapCheckoutResult(
            checkoutResult(CheckoutResult.Status.NONDELETED), null, "main", "feature", //$NON-NLS-1$ //$NON-NLS-2$
            null));
        assertTrue(nondeleted.toString(), flag(nondeleted, ToolResult.KEY_MUTATION_COMMITTED));
        // Conflicts leave the tree on the original branch: nothing changed.
        JsonObject conflicts = json(SwitchGitBranchTool.mapCheckoutResult(
            checkoutResult(CheckoutResult.Status.CONFLICTS), null, "main", "feature", null)); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(flag(conflicts, ToolResult.KEY_MUTATION_COMMITTED));
        assertFalse(flag(conflicts, ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN));
        // Without a pre-checkout refusal, NOT_TRIED alone does not establish what EGit did.
        JsonObject unknown = json(SwitchGitBranchTool.mapCheckoutResult(
            CheckoutResult.NOT_TRIED_RESULT, null, "main", "feature", null));
        assertTrue(unknown.toString(), flag(unknown, ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN));
        assertFalse(unknown.has(ToolResult.KEY_MUTATION_COMMITTED));
    }

    @Test
    public void aTimedOutSwitchHasAnUnknownOutcomeAndSaysWhatToCheck()
    {
        JsonObject timedOut = json(SwitchGitBranchTool.timedOutError("feature")); //$NON-NLS-1$

        assertTrue(flag(timedOut, ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN));
        String error = timedOut.get("error").getAsString(); //$NON-NLS-1$
        assertTrue(error, error.contains("list_git_branches") && error.contains("list_projects")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void aCreatedBranchWhoseCheckoutNeverHappenedIsACommittedCreationNotCheckedOut()
    {
        JsonObject withAttach = json(CreateGitBranchTool.notCheckedOutError("feature", "HEAD", "app-1", "why")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$

        assertFalse(flag(withAttach, "success")); //$NON-NLS-1$
        assertTrue(flag(withAttach, ToolResult.KEY_MUTATION_COMMITTED));
        assertTrue(flag(withAttach, "created")); //$NON-NLS-1$
        assertFalse(flag(withAttach, "checkedOut")); //$NON-NLS-1$
        String error = withAttach.get("error").getAsString(); //$NON-NLS-1$
        assertTrue(error, error.contains("switch_git_branch") && error.contains("set_branch_infobase")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(error, error.contains("'app-1' was not attached")); //$NON-NLS-1$

        String plain = json(CreateGitBranchTool.notCheckedOutError("feature", "HEAD", null, "why")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            .get("error").getAsString(); //$NON-NLS-1$
        assertFalse(plain, plain.contains("set_branch_infobase")); //$NON-NLS-1$
    }

    @Test
    public void theCreateJobSaysTheBranchExistsInEveryUnfinishedAnswer()
    {
        GitCheckoutJobs.Call call = CreateGitBranchTool.jobCall("P", "feature", "HEAD", null); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        assertTrue(call.accepted(), call.accepted().contains("'feature' was created")); //$NON-NLS-1$
        assertTrue(flag(json(call.cancelled()), "created")); //$NON-NLS-1$
        assertTrue(flag(json(call.cancelled()), ToolResult.KEY_MUTATION_COMMITTED));
        assertTrue(call.lost(), call.lost().contains("was created") && call.lost().contains("list_git_branches")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(Boolean.TRUE, call.identity().get("created")); //$NON-NLS-1$
    }
}
