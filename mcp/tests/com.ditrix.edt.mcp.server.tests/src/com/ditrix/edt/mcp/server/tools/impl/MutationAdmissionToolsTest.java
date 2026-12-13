/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.impl;

import com.ditrix.edt.mcp.server.tools.rename.RenameDeadline;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.Test;

import com.ditrix.edt.mcp.server.tools.base.MetadataWriteTestAccess;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.utils.WriteScope;
import com.ditrix.edt.mcp.server.utils.BoundedJob;
import com.ditrix.edt.mcp.server.utils.ConsentOperationBudget;
import com.ditrix.edt.mcp.server.utils.ConsentPreview;
import com.ditrix.edt.mcp.server.utils.DestructiveConsentGate.ConsentDecision;
import com.ditrix.edt.mcp.server.utils.MutationAdmissionMatrix;
import com.ditrix.edt.mcp.server.utils.ToolWaitBudget;

/**
 * MODEL.md I3/I6 for the consent-operation tools: every {@link MutationAdmissionMatrix} case - deadline closed
 * before the boundary, after the answer, after admission, or not at all, times return / error / exception -
 * through each tool's real boundary and its real classification of the bounded outcome.
 */
public class MutationAdmissionToolsTest
{
    @Test
    public void renameConfirmAdmitsItsApplyPhaseOnlyAgainstTheLiveDeadline() throws Exception
    {
        for (MutationAdmissionMatrix.Case c : MutationAdmissionMatrix.cases())
        {
            ConsentOperationBudget budget = c.budget();
            String answer = RenameDeadline.runRenameBounded("Catalog.A", "B", true, //$NON-NLS-1$ //$NON-NLS-2$
                MutationAdmissionMatrix.OPERATION_MS, (progress, monitor) -> MutationAdmissionMatrix.body(c), null,
                budget);
            c.answeredThenAwaitWork();
            MutationAdmissionMatrix.check(c, answer, McpConstants.CHANGED_NOTHING);
        }
    }

    @Test
    public void extensionWritesAreAdmittedAtTheBackendCallbackOnly() throws Exception
    {
        for (MutationAdmissionMatrix.Case c : MutationAdmissionMatrix.cases())
        {
            ConsentOperationBudget budget = c.budget();
            AtomicReference<String> worker = new AtomicReference<>();
            // The tool hands ToolWaitBudget::beginMutation to the lifecycle as its mutationEntered callback.
            Runnable mutationEntered = ToolWaitBudget::beginMutation;
            BoundedJob.Result bounded = ConsentOperationBudget.run("Infobase extensions: app", //$NON-NLS-1$
                MutationAdmissionMatrix.OPERATION_MS, budget, monitor -> {
                    try
                    {
                        MutationAdmissionMatrix.beforeBoundary(c);
                        if (MutationAdmissionMatrix.endsBeforeBoundary(c))
                        {
                            worker.set(MutationAdmissionMatrix.end(c));
                            return;
                        }
                        try
                        {
                            mutationEntered.run();
                        }
                        catch (RuntimeException e)
                        {
                            c.lateRefused.set(true);
                            throw e;
                        }
                        worker.set(MutationAdmissionMatrix.afterAdmission(c));
                    }
                    finally
                    {
                        c.workDone.countDown();
                    }
                }, null);
            String answer = InfobaseExtensionsTool.answer(bounded, budget, MutationAdmissionMatrix.OPERATION_MS,
                "app", worker.get()); //$NON-NLS-1$
            c.answeredThenAwaitWork();
            MutationAdmissionMatrix.check(c, answer, McpConstants.CHANGED_NOTHING);
        }
    }

    @Test
    public void deleteWritesOnlyThroughTheAdmissionAfterConsent() throws Exception
    {
        for (MutationAdmissionMatrix.Case c : MutationAdmissionMatrix.cases())
        {
            ConsentOperationBudget budget = c.budget();
            DeleteMetadataTool tool = new DeleteMetadataTool((name, preview) -> {
                if (MutationAdmissionMatrix.endsBeforeBoundary(c) && c.ending != MutationAdmissionMatrix.Ending.RETURN)
                {
                    if (c.ending == MutationAdmissionMatrix.Ending.THROW)
                    {
                        throw new IllegalStateException("gate failed"); //$NON-NLS-1$
                    }
                    return ConsentDecision.REJECT;
                }
                return ConsentDecision.ALLOW;
            });
            BoundedJob.CallEvidence call = new BoundedJob.CallEvidence();
            AtomicReference<String> worker = new AtomicReference<>();
            BoundedJob.Result bounded = ConsentOperationBudget.run("delete_metadata: UI-thread work", //$NON-NLS-1$
                MutationAdmissionMatrix.OPERATION_MS, budget, monitor -> {
                    try
                    {
                        call.enter();
                        if (MutationAdmissionMatrix.endsBeforeBoundary(c)
                            && c.ending == MutationAdmissionMatrix.Ending.RETURN)
                        {
                            worker.set(MutationAdmissionMatrix.end(c));
                            return;
                        }
                        // The pre-boundary work of a confirm (planning, consent, final checks) runs before the gate.
                        if (!MutationAdmissionMatrix.endsBeforeBoundary(c)) MutationAdmissionMatrix.beforeBoundary(c);
                        String result;
                        try
                        {
                            result = tool.deleteWithConsent(new ConsentPreview("Delete", "x", 1, List.of("A")), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                                () -> MutationAdmissionMatrix.afterAdmission(c));
                        }
                        catch (org.eclipse.core.runtime.OperationCanceledException e)
                        {
                            c.lateRefused.set(true);
                            throw e;
                        }
                        worker.set(result);
                    }
                    finally
                    {
                        c.workDone.countDown();
                    }
                }, null);
            Map<String, String> params = new HashMap<>();
            params.put("fqn", "Catalog.A"); //$NON-NLS-1$ //$NON-NLS-2$
            params.put("confirm", "true"); //$NON-NLS-1$ //$NON-NLS-2$
            String answer;
            if (bounded.getOutcome() != BoundedJob.Outcome.COMPLETED)
            {
                answer = MetadataWriteTestAccess.operationOutcomeError(tool, params, MutationAdmissionMatrix.OPERATION_MS, bounded.getOutcome(),
                    new WriteScope(), call, budget);
            }
            else
            {
                String completed = bounded.getFailure() != null
                    ? com.ditrix.edt.mcp.server.protocol.ToolResult.error(bounded.getFailure().getMessage()).toJson()
                    : worker.get();
                answer = ConsentOperationBudget.markAfterAdmission(budget, completed);
            }
            c.answeredThenAwaitWork();
            MutationAdmissionMatrix.check(c, answer, McpConstants.CHANGED_NOTHING);
        }
    }
}
