/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.rename;

import java.util.Collection;
import java.util.List;
import java.util.Map;

import org.eclipse.ltk.core.refactoring.Change;
import org.eclipse.ltk.core.refactoring.CompositeChange;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.dt.refactoring.core.CleanReferenceProblem;
import com._1c.g5.v8.dt.refactoring.core.INativeChangeRefactoringItem;
import com._1c.g5.v8.dt.refactoring.core.IRefactoring;
import com._1c.g5.v8.dt.refactoring.core.IRefactoringItem;
import com._1c.g5.v8.dt.refactoring.core.IRefactoringProblem;
import com._1c.g5.v8.dt.refactoring.core.RefactoringStatus;
import com._1c.g5.v8.dt.refactoring.core.ltk.BmObjectTextContentChange;
import com._1c.g5.v8.dt.refactoring.core.ltk.BmObjectTextContentCompositeChange;
import com.ditrix.edt.mcp.server.tools.rename.MetadataRenameService.ChangePoint;
import com.ditrix.edt.mcp.server.tools.rename.MetadataRenameService.ChangePointState;
import com.ditrix.edt.mcp.server.tools.rename.MetadataRenameService.ChangePointIdentity;
import com.ditrix.edt.mcp.server.tools.rename.MetadataRenameService.CodeLocation;
import com.ditrix.edt.mcp.server.tools.rename.MetadataRenameService.ExactMatchInfo;
import com.ditrix.edt.mcp.server.tools.rename.MetadataRenameService.LeafScan;
import com.ditrix.edt.mcp.server.tools.rename.MetadataRenameService.ScanContext;
import com.ditrix.edt.mcp.server.utils.BmObjectAddress;

/** Enumerates preview rows using the same leaf numbering as execution. */
final class RenameChanges
{
    private final MetadataRenameService service;

    RenameChanges(MetadataRenameService service)
    {
        this.service = service;
    }

    /**
     * Phase 1 of the preview: walks every refactoring, flattening its items into change points and
     * accumulating its status problems, preserving the original collection (and index) ordering.
     */
    void collectChangesAndProblems(Collection<IRefactoring> refactorings,
        Map<String, ExactMatchInfo> exactMatches, List<ChangePoint> allChanges,
        List<String> allProblems)
    {
        int[] indexCounter = {0};
        for (IRefactoring refactoring : refactorings)
        {
            collectRefactoringItems(refactoring, exactMatches, allChanges, indexCounter);
            collectRefactoringProblems(refactoring, allProblems);
        }
    }

    /**
     * Flattens one refactoring's items into change points: native items recurse through the LTK change
     * tree, while plain rename items each consume one global index. Preserves the original ordering.
     */
    private void collectRefactoringItems(IRefactoring refactoring,
        Map<String, ExactMatchInfo> exactMatches, List<ChangePoint> allChanges, int[] indexCounter)
    {
        Collection<IRefactoringItem> items = refactoring.getItems();
        if (items == null)
        {
            return;
        }
        for (IRefactoringItem item : items)
        {
            if (item instanceof INativeChangeRefactoringItem nativeItem)
            {
                Change nativeChange = nativeItem.getNativeChange();
                if (nativeChange != null)
                {
                    ScanContext ctx = new ScanContext(exactMatches, allChanges, indexCounter,
                        nativeItem.isOptional(), nativeItem.isChecked());
                    collectFlatChanges(nativeChange, null, null, ctx);
                }
            }
            else
            {
                // Skippable is FALSE here whatever the platform says about the item, and that is the
                // column answering its own question: it means "can this be passed to disableIndices",
                // and a regular item owns no leaf Change to switch off, so the answer is no (#400).
                //
                // Not "the platform is wrong" - the platform's own optionality cannot be honoured
                // through it either. IRefactoringItem.setChecked(false) is only consulted for
                // operations executed as BM operations (AbstractBmObjectRefactoring.isEnabled, read
                // through the gated BmTopObjectRefactoringTask); the participant operations that a
                // regular item can stand for are also queued as plain eObject operations, and those
                // run unconditionally. Which of the two a given item stands for is not observable
                // from here, so promising a skip would be promising something we cannot deliver.
                allChanges.add(new ChangePoint(
                    indexCounter[0]++, "rename", "rename", //$NON-NLS-1$
                    item.getName(), new ChangePointState(false, item.isChecked(), null),
                    CodeLocation.of(null, null), ChangePointIdentity.forPlainItem(item)));
            }
        }
    }

    /** Appends one formatted problem line per problem in the refactoring's status (if any). */
    private void collectRefactoringProblems(IRefactoring refactoring, List<String> allProblems)
    {
        RefactoringStatus status = refactoring.getStatus();
        if (status == null)
        {
            return;
        }
        Collection<IRefactoringProblem> problems = status.getProblems();
        if (problems == null)
        {
            return;
        }
        for (IRefactoringProblem problem : problems)
        {
            allProblems.add(formatProblem(problem));
        }
    }

    /**
     * Formats a single refactoring problem as a one-line string: clean-reference source/feature
     * (when applicable) joined with the problem object's FQN, matching the original rendering.
     */
    private static String formatProblem(IRefactoringProblem problem)
    {
        StringBuilder pb = new StringBuilder();
        if (problem instanceof CleanReferenceProblem crp)
        {
            org.eclipse.emf.ecore.EObject refObj = crp.getReferencingObject();
            if (refObj instanceof IBmObject bmObj)
            {
                String label = BmObjectAddress.labelOrNull(bmObj);
                pb.append(label != null ? label : "an object EDT could not name"); //$NON-NLS-1$
            }
            org.eclipse.emf.ecore.EStructuralFeature feat = crp.getReference();
            if (feat != null)
            {
                pb.append(" \u2192 ").append(feat.getName()); //$NON-NLS-1$
            }
        }
        org.eclipse.emf.ecore.EObject obj = problem.getObject();
        if (obj instanceof IBmObject bmObj)
        {
            if (pb.length() > 0) pb.append(" | "); //$NON-NLS-1$
            String label = BmObjectAddress.labelOrNull(bmObj);
            pb.append(label != null ? label : "an object EDT could not name"); //$NON-NLS-1$
        }
        return pb.toString();
    }

    /**
     * Recursively collects leaf changes from LTK change tree into a flat list with global indices.
     * Extracts line number and code context (±3 lines + containing method) for TextChange leaves.
     */
    void collectFlatChanges(Change change, String currentFqn, String currentProject, ScanContext ctx)
    {
        if (change instanceof BmObjectTextContentCompositeChange<?> bmComposite)
        {
            currentProject = bmComposite.getProjectName();
            Object modifiedElement = bmComposite.getModifiedElement();
            if (modifiedElement instanceof IBmObject bmObj)
            {
                currentFqn = BmObjectAddress.topFqnOrNull(bmObj);
            }
        }
        if (change instanceof CompositeChange composite)
        {
            recurseComposite(composite, currentFqn, currentProject, ctx);
        }
        else
        {
            collectLeafChange(change, currentFqn, currentProject, ctx);
        }
    }

    /** Recurses into the children of a composite change, preserving the inherited fqn/project context. */
    private void recurseComposite(CompositeChange composite, String currentFqn, String currentProject,
        ScanContext ctx)
    {
        Change[] children = composite.getChildren();
        if (children != null && children.length > 0)
        {
            for (Change child : children)
            {
                collectFlatChanges(child, currentFqn, currentProject, ctx);
            }
        }
    }

    /**
     * Handles a single leaf (non-composite) change: consumes exactly one global index, then renders
     * either the exact-match rows, the BSL/source extracted rows, or the bare fallback row. Mirrors
     * the leaf numbering of {@link MetadataRenameService#walkLeafChanges} so a preview {@code #index} stays a stable handle.
     */
    private void collectLeafChange(Change change, String currentFqn, String currentProject, ScanContext ctx)
    {
        // One index per leaf change - this MUST match the leaf numbering in
        // walkLeafChanges()/applyDisableToChange() so a preview index stays a
        // stable cross-call handle for disableIndices. A leaf may render as
        // several display rows (multiple exact matches / text edits) or none
        // (suppressed), but it always consumes exactly one index. (card A2)
        // A leaf can load and parse its module, so a stopped preview stops here, between leaves.
        service.control.checkCanceled();
        int leafIndex = ctx.indexCounter()[0]++;
        boolean hasExactMatches = ctx.exactMatches() != null && !ctx.exactMatches().isEmpty();
        boolean isBslReferenceChange = RenameBslSource.isBslReferenceChange(change, currentFqn);
        boolean isFullTextSearchChange = RenameBslSource.isFullTextSearchSourceFileChange(change);
        LeafScan scan = new LeafScan(currentFqn, currentProject);
        scan.kind = service.texts.kindOf(change);
        scan.signatureIdentity = RenameEdits.changePointIdentity(change);
        List<ExactMatchInfo> exactMatchInfos = RenameReferenceMatches.findExactMatchInfos(change, ctx.exactMatches());
        RenameReferenceMatches.logPreviewMapping(change, scan.fqn, scan.project, exactMatchInfos.size());
        if (!exactMatchInfos.isEmpty())
        {
            RenameLeafRows.addExactMatchChangePoints(change, leafIndex, scan, exactMatchInfos, ctx);
            return;
        }
        else if (change instanceof BmObjectTextContentChange<?> bmChange)
        {
            RenameLeafRows.scanBmTextContentChange(change, bmChange, leafIndex, scan, ctx);
        }
        else
        {
            RenameLeafRows.scanSourceFileChange(change, leafIndex, scan, ctx, service.modules);
        }

        if (scan.addedFallbackChange)
        {
            return;
        }

        if (hasExactMatches && isBslReferenceChange && isFullTextSearchChange)
        {
            return;
        }

        // Reuse the index already taken at the top of this method - do NOT take a second one.
        // Whatever a leaf renders, it consumes exactly ONE index; taking a fresh one here made
        // the leaf consume two, shifting every later index away from walkLeafChanges() and
        // pointing disableIndices at a different change point than the caller saw. (issue #388)
        ctx.result().add(new ChangePoint(
            leafIndex, MetadataRenameService.BSL_REF, scan.kind,
            change.getName(), ctx.stateOf(change), CodeLocation.of(scan.fqn, scan.project),
            scan.signatureIdentity));
    }
}
