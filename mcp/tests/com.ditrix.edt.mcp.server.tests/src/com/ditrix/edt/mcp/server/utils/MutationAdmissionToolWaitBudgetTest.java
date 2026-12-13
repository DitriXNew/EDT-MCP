/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.MutationMarkers;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * MODEL.md I3/I6 for the enveloped debug phases (step, debug_pause; wait_for_break never admits): every
 * {@link MutationAdmissionMatrix} case through the real {@link ToolWaitBudget#call} and its one boundary.
 */
public class MutationAdmissionToolWaitBudgetTest
{
    @Test
    public void everyExpiryPointAndEndingHasTheOneOutcome() throws Exception
    {
        for (MutationAdmissionMatrix.Case c : MutationAdmissionMatrix.cases())
        {
            String answer = ToolWaitBudget.call("step", MutationAdmissionMatrix.OPERATION_MS, //$NON-NLS-1$
                () -> MutationAdmissionMatrix.body(c), false, c.clock());
            c.answeredThenAwaitWork();
            MutationAdmissionMatrix.check(c, answer, null);
        }
    }

    @Test
    public void consentOperationBoundaryFollowsTheSameMatrix() throws Exception
    {
        for (MutationAdmissionMatrix.Case c : MutationAdmissionMatrix.cases())
        {
            ConsentOperationBudget budget = c.budget();
            String[] worker = new String[1];
            BoundedJob.Result result = ConsentOperationBudget.run("consent operation", //$NON-NLS-1$
                MutationAdmissionMatrix.OPERATION_MS, budget, monitor -> worker[0] = MutationAdmissionMatrix.body(c),
                null);
            String answer = result.isSuccess() ? ConsentOperationBudget.markAfterAdmission(budget, worker[0])
                : budget.mutationAdmitted() ? ToolResult.errorWithUnknownMutationOutcome("unfinished").toJson() //$NON-NLS-1$
                : ToolWaitBudget.unadmittedMutation("op", MutationAdmissionMatrix.OPERATION_MS).toJson(); //$NON-NLS-1$
            if (result.getOutcome() == BoundedJob.Outcome.COMPLETED && result.getFailure() != null)
            {
                answer = ConsentOperationBudget.markAfterAdmission(budget, ToolResult.error("raised").toJson()); //$NON-NLS-1$
            }
            c.answeredThenAwaitWork();
            MutationAdmissionMatrix.check(c, answer, McpConstants.CHANGED_NOTHING);
            assertEquals(c + ": admission is final after the answer", c.mutated.get(), budget.mutationAdmitted()); //$NON-NLS-1$
        }
    }

    @Test
    public void aPreviewRunIsClampedToItsOwnOperationDeadline()
    {
        long[] inner = new long[1];
        BoundedJob.Result result = ConsentOperationBudget.run("preview", 10_000L, null, //$NON-NLS-1$
            monitor -> inner[0] = ToolWaitBudget.innerWaitMs(30_000L), null);
        assertTrue(result.isSuccess());
        assertTrue("a preview's inner wait never exceeds its operation minus slack: " + inner[0], //$NON-NLS-1$
            inner[0] <= 10_000L - ToolWaitBudget.PHASE_SLACK_MS && inner[0] > 0L);
    }

    @Test
    public void anErrorAfterAdmissionSaysTheOutcomeIsUnknownAndACommitOutranksIt()
    {
        String plain = MutationMarkers.markErrorAfterAdmittedMutation(ToolResult.error("interrupted").toJson()); //$NON-NLS-1$
        JsonObject json = JsonParser.parseString(plain).getAsJsonObject();
        assertTrue(json.get("mutationOutcomeUnknown").getAsBoolean()); //$NON-NLS-1$
        assertTrue(json.get("error").getAsString().endsWith(McpConstants.OUTCOME_UNKNOWN)); //$NON-NLS-1$
        String committed = MutationMarkers.markErrorAfterAdmittedMutation(
            ToolResult.errorAfterMutation("exported late").toJson()); //$NON-NLS-1$
        JsonObject kept = JsonParser.parseString(committed).getAsJsonObject();
        assertFalse(kept.has("mutationOutcomeUnknown")); //$NON-NLS-1$
        assertFalse(kept.get("error").getAsString().contains(McpConstants.OUTCOME_UNKNOWN)); //$NON-NLS-1$
        String success = ToolResult.success().toJson();
        assertEquals(success, MutationMarkers.markErrorAfterAdmittedMutation(success));
    }

    @Test
    public void theBoundaryRefusesWhileConsentIsStillOpen()
    {
        MutationAdmissionMatrix.Case c = MutationAdmissionMatrix.cases().get(0);
        ConsentOperationBudget budget = c.budget();
        boolean[] refused = new boolean[1];
        ConsentOperationBudget.bind(budget, () -> {
            try (ConsentOperationBudget.Consent open = ConsentOperationBudget.beginConsent())
            {
                ToolWaitBudget.beginMutation();
            }
            catch (org.eclipse.core.runtime.OperationCanceledException e)
            {
                refused[0] = true;
            }
        }).run();
        assertTrue(refused[0]);
        assertFalse(budget.mutationAdmitted());
    }
}
