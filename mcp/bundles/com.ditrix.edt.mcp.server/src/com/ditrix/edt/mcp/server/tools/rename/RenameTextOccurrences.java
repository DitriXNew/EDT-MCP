/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.rename;

import java.util.Collection;

import org.eclipse.ltk.core.refactoring.Change;

import com._1c.g5.v8.dt.lcore.refactoring.IFullTextSearchChange;
import com._1c.g5.v8.dt.refactoring.core.INativeChangeRefactoringItem;
import com._1c.g5.v8.dt.refactoring.core.IRefactoring;
import com._1c.g5.v8.dt.refactoring.core.IRefactoringItem;
import com._1c.g5.v8.dt.refactoring.core.ltk.BmObjectTextContentChange;

/** Applies the requested text occurrence policy to native changes. */
final class RenameTextOccurrences
{
    private final MetadataRenameService service;

    RenameTextOccurrences(MetadataRenameService service)
    {
        this.service = service;
    }

    /**
     * The only text-policy mutation point, shared by preview and confirm before either signs the
     * tree. The existing leaf walk preserves numbering and never disables composites or plain items.
     * EDT makes every whole-word match its own leaf: the file-level composite that groups a file's
     * matches carries no full-text marker, and each child edit becomes a separate full-text leaf
     * with its own '#' index, so the policy (like disableIndices) skips matches one by one.
     * Ambiguous model-side text edits stay references.
     *
     * @return excluded leaf count, or -1 when the caller kept the default include policy
     */
    int applyTextOccurrencePolicy(Collection<IRefactoring> refactorings)
    {
        if (!service.excludeTextOccurrences)
        {
            return -1;
        }
        int[] skipped = {0};
        int[] index = {0};
        for (IRefactoring refactoring : refactorings)
        {
            Collection<IRefactoringItem> items = refactoring.getItems();
            if (items == null)
            {
                continue;
            }
            excludeTextOccurrences(items, index, skipped);
        }
        return skipped[0];
    }

    private static void excludeTextOccurrences(Collection<IRefactoringItem> items, int[] index, int[] skipped)
    {
        for (IRefactoringItem item : items)
        {
            if (item instanceof INativeChangeRefactoringItem nativeItem
                && nativeItem.getNativeChange() != null)
            {
                MetadataRenameService.walkLeafChanges(nativeItem.getNativeChange(), index, (leaf, idx) -> {
                    if (isTextOccurrence(leaf))
                    {
                        leaf.setEnabled(false);
                        skipped[0]++;
                    }
                });
            }
        }
    }

    /**
     * EDT also marks BmObjectTextContentChange as full text; that class cannot distinguish
     * model-side textual hits from semantic edits. Keep those leaves as references on every version.
     */
    private static boolean isTextOccurrence(Change leaf)
    {
        return leaf instanceof IFullTextSearchChange && !(leaf instanceof BmObjectTextContentChange<?>);
    }

    /** Marker is asserted per leaf, subject to the model-side ambiguity above. */
    static String changeKind(Change leaf)
    {
        return isTextOccurrence(leaf) ? "text" : "reference"; //$NON-NLS-1$ //$NON-NLS-2$
    }
}
