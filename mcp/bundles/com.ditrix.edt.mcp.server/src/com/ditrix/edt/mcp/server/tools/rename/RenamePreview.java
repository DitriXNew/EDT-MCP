/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.rename;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.SortedSet;
import java.util.TreeSet;

import org.eclipse.core.resources.IProject;
import org.eclipse.ltk.core.refactoring.Change;

import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.refactoring.core.IRefactoring;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.tools.rename.MetadataRenameService.ChangePoint;
import com.ditrix.edt.mcp.server.tools.rename.MetadataRenameService.ChangePointState;
import com.ditrix.edt.mcp.server.tools.rename.MetadataRenameService.CodeLocation;
import com.ditrix.edt.mcp.server.tools.rename.MetadataRenameService.ExactMatchInfo;
import com.ditrix.edt.mcp.server.tools.rename.MetadataRenameService.ExactPass;
import com.ditrix.edt.mcp.server.tools.rename.MetadataRenameService.ScanContext;
import com.ditrix.edt.mcp.server.tools.rename.RenamePreviewMarkdown.PreviewSummary;

/** Combines native refactorings and Xtext reference data for the preview. */
final class RenamePreview
{
    private final MetadataRenameService service;

    RenamePreview(MetadataRenameService service)
    {
        this.service = service;
    }

    /**
     * Builds the preview response: markdown with YAML frontmatter, change points table with line
     * numbers, and code context snippets (±3 lines + containing method name).
     */
    String buildPreview(IProject project, String objectFqn, String newName, MdObject targetObject,
        Collection<IRefactoring> refactorings, int maxResults)
    {
        // The two Xtext passes run with NO BM read of ours open (#975): they may hand work to EDT's
        // UI thread (DefaultRefactoringDocumentProvider asks it for an open editor's document), while
        // a read transaction holds resource read locks that a UI-thread write transaction must wait
        // for - each thread would then wait for the other. What they produce is only read afterwards,
        // in one short read, by code that never dispatches to the UI thread.
        ExactPass exact = service.xtextPasses.exactMatches(project, targetObject, newName);
        Change edtChange = service.xtextPasses.edtBslChange(project, targetObject, newName);
        service.control.checkCanceled();
        return service.readBoundary(project, "Render metadata rename preview", () -> {
            Map<String, ExactMatchInfo> exactMatches = exactMatchesOf(exact);
            List<ChangePoint> edtBslPreviewChanges = edtBslPreviewChangesOf(edtChange, exactMatches);
            return renderPreview(objectFqn, newName, refactorings, maxResults,
                exactMatches, edtBslPreviewChanges) + crossReferenceNote();
        });
    }

    /**
     * The preview note of an mdclass rename: EDT rewrites the references OTHER objects hold to the target
     * (a section's command interface, role rights, an owner's default form) in its generic cross-reference
     * pass, and that pass produces no change point the table could list - measured on EDT 2026.2 for a
     * command (the {@code .cmi} and {@code Rights.rights} change, the preview has one row) and an owned form
     * (the owner's default-form property changes, one row). Without the note a "think twice" preview
     * understates what the confirm writes (issue #994).
     *
     * @return the note, ending with a line break
     */
    static String crossReferenceNote()
    {
        return "> EDT also rewrites the metadata references OTHER objects hold to the target (a section's " //$NON-NLS-1$
            + "command interface, role rights, an owner's default form, ...) when the rename is confirmed; " //$NON-NLS-1$
            + "those updates may not be listed as rows above.\n"; //$NON-NLS-1$
    }

    /**
     * Assembles the preview markdown from data the caller already gathered. Split out of
     * {@link #buildPreview} so the FORM-element branch can reuse the identical rendering without the
     * two mdclass-only inputs it has no equivalent for: {@code exactMatchPass} and
     * {@code edtBslPass} both take an {@code MdObject} and describe the supplemental
     * BSL pipeline for a metadata object. A form element's BSL change points arrive inside EDT's own
     * form refactoring instead, so that branch passes an empty map and list (issue #381).
     *
     * @param objectFqn the FQN being renamed
     * @param newName the new programmatic Name
     * @param refactorings the refactorings EDT created for the rename
     * @param maxResults cap on the change points listed (0 = no limit)
     * @param exactMatches the mdclass exact-match data, or an empty map
     * @param edtBslPreviewChanges the mdclass supplemental BSL change points, or an empty list
     * @return the Markdown preview report
     */
    String renderPreview(String objectFqn, String newName,
        Collection<IRefactoring> refactorings, int maxResults,
        Map<String, ExactMatchInfo> exactMatches, List<ChangePoint> edtBslPreviewChanges)
    {
        new RenameTextOccurrences(service).applyTextOccurrencePolicy(refactorings);
        // Phase 1: collect all changes and problems
        List<ChangePoint> allChanges = new ArrayList<>();
        List<String> allProblems = new ArrayList<>();
        service.changes.collectChangesAndProblems(refactorings, exactMatches, allChanges, allProblems);

        applyEdtBslPreviewData(allChanges, edtBslPreviewChanges);

        long enabledCount = allChanges.stream().filter(c -> c.enabled).count();
        int shown = (maxResults > 0) ? Math.min(allChanges.size(), maxResults) : allChanges.size();

        // Phase 2: build markdown with YAML frontmatter
        StringBuilder sb = new StringBuilder();
        // A leaf without a stable identity now costs only THAT row its ability to be skipped. The
        // signature records an explicit no-identity marker for it, so the preview can always issue
        // the optimistic-lock token that keeps every independently verifiable index usable. Confirm
        // refuses only requested indices whose rows cannot be proven to denote the same leaf.
        String contentHash = service.signature.changePointContentHash(refactorings);
        PreviewSummary summary = new PreviewSummary(objectFqn, newName, allChanges.size(), enabledCount,
            allProblems.size(), exactMatches.size(), shown, contentHash,
            allChanges.stream().filter(c -> "reference".equals(c.kind)).map(c -> c.index).distinct().count(), //$NON-NLS-1$
            allChanges.stream().filter(c -> "text".equals(c.kind)).map(c -> c.index).distinct().count()); //$NON-NLS-1$
        RenamePreviewMarkdown.appendFrontmatter(sb, summary);
        RenamePreviewMarkdown.appendChangePointsTable(sb, allChanges, shown);
        RenamePreviewMarkdown.appendCodeContext(sb, allChanges, shown);
        RenamePreviewMarkdown.appendProblemsSection(sb, allProblems);
        boolean hasUnverifiableRows = allChanges.subList(0, shown).stream()
            .anyMatch(changePoint -> !RenameSignature.hasStableIdentity(changePoint));
        RenamePreviewMarkdown.appendFooter(sb, hasUnverifiableRows);
        SortedSet<Integer> textIndices = new TreeSet<>();
        allChanges.stream().filter(c -> "text".equals(c.kind)).forEach(c -> textIndices.add(c.index)); //$NON-NLS-1$
        if (!textIndices.isEmpty())
        {
            sb.append("> Text occurrences (whole-word matches of the old name that EDT's text search kept, " //$NON-NLS-1$
                + "such as comments) are change points ") //$NON-NLS-1$
                .append(RenameReport.join(textIndices, index -> "#" + index)) //$NON-NLS-1$
                .append(service.excludeTextOccurrences
                    ? "; textOccurrences=exclude has already switched them off, and a confirm with " //$NON-NLS-1$
                        + "the same textOccurrences leaves them untouched.\n" //$NON-NLS-1$
                    : "; pass them in disableIndices with this preview's contentHash to leave them untouched.\n"); //$NON-NLS-1$
        }

        return sb.toString();
    }

    /**
     * Turns the exact-match pass's raw matches into locations - reading BM objects, files and
     * modules, which is why the caller runs it inside the render read. A failure here degrades to
     * "no exact matches", as a failure of the whole pass always did.
     */
    private Map<String, ExactMatchInfo> exactMatchesOf(ExactPass exact)
    {
        if (exact.matches == null)
        {
            return Map.of();
        }
        try
        {
            return service.matches.toExactMatchMap(exact.matches);
        }
        catch (Exception e)
        {
            service.control.rethrowIfCanceled();
            Log.error("Error collecting exact rename matches", e); //$NON-NLS-1$
            return Map.of();
        }
    }

    /**
     * Flattens EDT's BSL rename change into change points - reading BM objects, files and modules,
     * which is why the caller runs it inside the render read.
     */
    private List<ChangePoint> edtBslPreviewChangesOf(Change edtChange, Map<String, ExactMatchInfo> exactMatches)
    {
        if (edtChange == null)
        {
            return List.of();
        }
        try
        {
            List<ChangePoint> edtChanges = new ArrayList<>();
            int[] indexCounter = {0};
            ScanContext ctx = new ScanContext(exactMatches, edtChanges, indexCounter, false, true);
            service.changes.collectFlatChanges(edtChange, null, null, ctx);
            return edtChanges;
        }
        catch (Exception e)
        {
            service.control.rethrowIfCanceled();
            Log.error("Error building EDT BSL preview changes", e); //$NON-NLS-1$
            return List.of();
        }
    }

    private void applyEdtBslPreviewData(List<ChangePoint> allChanges, List<ChangePoint> edtBslPreviewChanges)
    {
        if (allChanges == null || edtBslPreviewChanges == null || edtBslPreviewChanges.isEmpty())
        {
            return;
        }

        List<Integer> bslIndices = bslIndices(allChanges);
        if (bslIndices.size() != edtBslPreviewChanges.size())
        {
            return;
        }

        for (int i = 0; i < bslIndices.size(); i++)
        {
            int changeIndex = bslIndices.get(i).intValue();
            ChangePoint original = allChanges.get(changeIndex);
            ChangePoint edt = edtBslPreviewChanges.get(i);
            allChanges.set(changeIndex, new ChangePoint(
                original.index, original.type, original.kind,
                original.description,
                new ChangePointState(original.optional, original.enabled, original.nativeItemChecked),
                new CodeLocation(
                    edt.fqn != null ? edt.fqn : original.fqn,
                    edt.project != null ? edt.project : original.project,
                    edt.lineNumber,
                    edt.columnNumber,
                    edt.codeContext,
                    edt.methodName),
                original.signatureIdentity));
        }
    }

    private static List<Integer> bslIndices(List<ChangePoint> allChanges)
    {
        List<Integer> bslIndices = new ArrayList<>();
        for (int i = 0; i < allChanges.size(); i++)
        {
            if (MetadataRenameService.BSL_REF.equals(allChanges.get(i).type))
            {
                bslIndices.add(Integer.valueOf(i));
            }
        }
        return bslIndices;
    }
}
