/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.rename;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import org.eclipse.core.resources.IProject;

import com._1c.g5.v8.dt.refactoring.core.IRefactoring;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.rename.MetadataRenameService.DisableOutcome;
import com.ditrix.edt.mcp.server.utils.ConsentPreview;
import com.ditrix.edt.mcp.server.utils.DestructiveConsentGate;
import com.ditrix.edt.mcp.server.utils.ReadToolExecution;
import com.ditrix.edt.mcp.server.utils.RefactoringApply;
import com.ditrix.edt.mcp.server.utils.ToolWaitBudget;

/** Checks the preview and consent before admitting and applying the rename. */
final class RenameExecution
{
    private final MetadataRenameService service;

    RenameExecution(MetadataRenameService service)
    {
        this.service = service;
    }

    /**
     * What an apply carries out: EDT's refactorings, the subject the consent prompt names, the projects the
     * plan saw, and the last guard before the rename starts (a refusal, or {@code null} to go on).
     */
    record ApplyPlan(Collection<IRefactoring> refactorings, String subject, Collection<IProject> planningProjects,
        Supplier<String> beforeApply)
    {
        /** A plan with no guard of its own before the apply. */
        ApplyPlan(Collection<IRefactoring> refactorings, String subject, Collection<IProject> planningProjects)
        {
            this(refactorings, subject, planningProjects, () -> null);
        }
    }

    String performRename(IProject project, String objectFqn, String newName, RenameRun run, ApplyPlan plan)
    {
        Collection<IRefactoring> refactorings = plan.refactorings();
        DisableRequest disableRequest = run.disableRequest();
        String expectedHash = run.expectedHash();
        RenameProgress progress = run.progress();
        String subject = plan.subject();
        Collection<IProject> planningProjects = plan.planningProjects();
        Supplier<String> beforeApply = plan.beforeApply();
        int textOccurrencesSkipped = ReadToolExecution.readOnHost(project, "Prepare rename text policy",
            () -> new RenameTextOccurrences(service).applyTextOccurrencePolicy(refactorings));
        String hashError = ReadToolExecution.readOnHost(project, "Check rename preview hash",
            () -> service.signature.expectedHashError(refactorings, disableRequest, expectedHash));
        if (hashError != null)
        {
            return ToolResult.error(hashError).toJson();
        }

        // Destructive-operation consent gate: authorize the requested cascade rename before its
        // final safety check and before rewriting references. Built from the refactorings
        // the tool already resolved; on ALLOW the behaviour is byte-identical, on REJECT nothing is
        // mutated. This runs inside the tool's UI-thread syncExec scope, so the dialog (when armed)
        // opens directly. Headless / env-bypass / non-ASK never block.
        // The subject is passed in rather than hardcoded: this path now also renames FORM elements,
        // and a prompt saying "metadata object" about a form field would misdescribe what is being
        // authorized (issue #381).
        ConsentPreview preview = ReadToolExecution.readOnHost(project, "Read rename consent preview",
            () -> new ConsentPreview("Rename " + subject, //$NON-NLS-1$
            "This renames '" + objectFqn + "' to '" + newName //$NON-NLS-1$ //$NON-NLS-2$
                + "' and cascades the change across the references EDT resolves for it.", //$NON-NLS-1$
            RenameReport.countRefactoringItems(refactorings), RenameReport.collectRefactoringTitles(refactorings)));
        // The tool NAME literal is intentionally inlined here (matching the frozen value in
        // DestructiveConsentGate.GATED_TOOLS, asserted by DestructiveConsentGateTest) rather than
        // read from RenameMetadataObjectTool.NAME, so this domain service in tools.rename does not
        // take a reverse dependency on the tool adapter in tools.impl.
        // Entered immediately around the gate and nowhere wider: the gate can block for as long as
        // the consent policy allows (an ASK dialog, bounded by the confirmation wait, #277/#997), and a timed-out caller
        // told "it was waiting for consent" must not in fact have been counting items.
        progress.enter(RenameProgress.Phase.AWAITING_CONSENT);
        DestructiveConsentGate.ConsentDecision consentDecision =
            DestructiveConsentGate.getInstance().requireConsent("rename_metadata_object", preview); //$NON-NLS-1$
        if (consentDecision != DestructiveConsentGate.ConsentDecision.ALLOW)
        {
            return ToolResult.error(
                DestructiveConsentGate.consentDeniedMessage(consentDecision, "rename_metadata_object")) //$NON-NLS-1$
                .toJson();
        }

        // Check the current model and saved file after consent, on the same UI call before
        // any native rename operation has been performed.
        progress.enter(RenameProgress.Phase.CHECKING_SAFETY);
        // A project no longer listed as a dependent can still have a native group in this plan.
        var applyEditors = service.verifyEditors.apply(project, planningProjects);
        if (applyEditors.refusal() != null)
        {
            return ToolResult.error(applyEditors.refusal()).toJson();
        }
        String guardRefusal = beforeApply.get();
        if (guardRefusal != null)
        {
            return ToolResult.error(guardRefusal).toJson();
        }

        AtomicReference<String> answer = new AtomicReference<>();
        Collection<IProject> changed = new ArrayList<>(planningProjects);
        changed.add(project);
        String busy = RefactoringApply.run("rename_metadata_object", changed, //$NON-NLS-1$
            () -> answer.set(apply(project, objectFqn, newName, run, new Applied(refactorings, textOccurrencesSkipped))));
        return busy != null ? busy : answer.get();
    }

    /** What the apply works on: EDT's refactorings, and the text changes the policy already switched off. */
    private record Applied(Collection<IRefactoring> refactorings, int textOccurrencesSkipped)
    {
    }

    /** Admits and applies the rename; runs under the workspace root. */
    private static String apply(IProject project, String objectFqn, String newName, RenameRun run, Applied plan)
    {
        Collection<IRefactoring> refactorings = plan.refactorings();
        DisableRequest disableRequest = run.disableRequest();
        RenameProgress progress = run.progress();
        // The confirm job's point of no return, after every check: a cancelled job never starts the cascade.
        if (!progress.admitApply())
        {
            return ToolResult.error(String.format(Locale.ROOT, McpConstants.EDT_DID_NOT_START,
                "the rename of '" + objectFqn + "' to '" + newName + "'", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                "it was cancelled or its job budget ran out") + " " + McpConstants.NOTHING_RAN_RETRY_IS_SAFE).toJson(); //$NON-NLS-1$ //$NON-NLS-2$
        }

        // Past the gate the rename is authorised to rewrite the model, and from here on a caller
        // that stops waiting must be told the configuration CAN be partially renamed - the one
        // outcome it must not mistake for "nothing happened". Entered before applyDisableIndices
        // (which only flips in-memory LTK flags) deliberately: erring towards the warning costs a
        // check, erring the other way costs a silent half-renamed configuration.
        // The mutation boundary (I6): admitted atomically with the operation deadline, so a caller already told
        // that the rename timed out before this point is never followed by a rename that starts afterwards.
        ToolWaitBudget.beginMutation();
        progress.enter(RenameProgress.Phase.APPLYING);

        // Apply disableIndices by traversing items and their native changes. Malformed entries cannot
        // reach this point: the tool refuses them before the cascade starts (#401).
        DisableOutcome disableOutcome = new DisableOutcome(disableRequest);
        disableOutcome.textOccurrencesSkipped = plan.textOccurrencesSkipped();
        if (!disableRequest.indices().isEmpty())
        {
            ReadToolExecution.readOnHost(project, "Select rename changes", () -> {
                RenameSelection.applyDisableIndices(refactorings, disableRequest.indices(), disableOutcome); return null;
            });
        }

        List<String> performed = new ArrayList<>();
        List<String> errors = new ArrayList<>();

        for (IRefactoring refactoring : refactorings)
        {
            try
            {
                refactoring.perform();
                performed.add(refactoring.getTitle());
            }
            catch (Exception e)
            {
                Log.error("Error performing rename refactoring: " + refactoring.getTitle(), e); //$NON-NLS-1$
                errors.add(refactoring.getTitle() + ": " + e.getMessage()); //$NON-NLS-1$
            }
        }
        // The apply LOOP is over - which is not the same as "every change point succeeded":
        // errors above and disableIndices both survive into the report. The phase says only that
        // nothing is left to apply.
        progress.enter(RenameProgress.Phase.APPLIED);

        return RenameReport.renderExecutedReport(objectFqn, newName, disableOutcome, performed, errors);
    }
}
