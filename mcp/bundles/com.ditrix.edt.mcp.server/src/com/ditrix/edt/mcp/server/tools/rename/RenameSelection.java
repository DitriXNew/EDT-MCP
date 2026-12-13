/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.rename;

import java.util.Collection;

import org.eclipse.ltk.core.refactoring.Change;
import org.eclipse.ltk.core.refactoring.CompositeChange;

import com._1c.g5.v8.dt.refactoring.core.INativeChangeRefactoringItem;
import com._1c.g5.v8.dt.refactoring.core.IRefactoring;
import com._1c.g5.v8.dt.refactoring.core.IRefactoringItem;
import com.ditrix.edt.mcp.server.tools.rename.MetadataRenameService.DisableOutcome;

/** Applies disabled indices to optional items and records the actual result. */
final class RenameSelection
{
    private RenameSelection()
    {
    }

    /**
     * Toggles the LTK change-tree flags for the requested {@code disableIndices} BEFORE the rename is
     * performed: walks every refactoring item, disables the matching leaf changes of the SKIPPABLE ones
     * (via {@link #applyDisableToChange}) and unchecks an optional native item this request emptied.
     * Mutates the in-memory refactoring objects' enabled/checked state only - it does NOT perform the
     * rename. Runs at the same point as before, under the same "the caller asked for indices" guard.
     * <p>
     * Records into {@code outcome} what each requested index actually did - the report states THAT,
     * not the request (#394).
     */
    static void applyDisableIndices(Collection<IRefactoring> refactorings,
        java.util.Set<Integer> disableIndices, DisableOutcome outcome)
    {
        int[] indexCounter = {0};
        for (IRefactoring refactoring : refactorings)
        {
            Collection<IRefactoringItem> items = refactoring.getItems();
            if (items == null)
                continue;
            for (IRefactoringItem item : items)
            {
                applyDisableToItem(item, disableIndices, indexCounter, outcome);
            }
        }
    }

    /**
     * Applies {@code disableIndices} to a single refactoring item, advancing {@code indexCounter} by the
     * same amount as the preview-side walk: native items disable their matching leaf changes when the item
     * is optional (and uncheck the item when this request disabled every leaf under it), while plain rename
     * items consume one index without ever being disabled.
     * <p>
     * A NON-optional native item consumes its indices exactly as before but keeps its leaves enabled: the
     * preview footer and the guide both promise that only optional change points can be skipped and that
     * "required ones are always applied", and before #393 that promise was enforced for plain items only -
     * {@link #applyDisableToChange} was reached unconditionally, so a leaf under a REQUIRED native item was
     * switched off just the same. The index is still consumed either way, because dropping it here is how
     * preview and confirm numbering drift apart (#388).
     */
    private static void applyDisableToItem(IRefactoringItem item, java.util.Set<Integer> disableIndices,
        int[] indexCounter, DisableOutcome outcome)
    {
        if (item instanceof INativeChangeRefactoringItem nativeItem)
        {
            Change nativeChange = nativeItem.getNativeChange();
            if (nativeChange == null)
            {
                return;
            }
            int disabledBefore = outcome.disabledCount();
            applyDisableToChange(nativeChange, disableIndices, indexCounter, nativeItem.isOptional(), outcome);
            // Uncheck the item only when THIS request NAMED at least one skippable leaf under it. The
            // walk visits EVERY item, so an optional item whose leaves were already all disabled - or
            // whose change tree is empty, which isCompletelyDisabled() also reports as completely
            // disabled - would otherwise be unchecked by a request that never mentioned any of its
            // indices. Naming is the criterion rather than a state TRANSITION: asking to skip a leaf
            // that was already off is still asking for this item, and the caller who named every leaf
            // of an item means the item, whatever its leaves happened to be set to beforehand.
            boolean requestedHere = outcome.disabledCount() > disabledBefore;
            if (requestedHere && isCompletelyDisabled(nativeChange))
            {
                nativeItem.setChecked(false);
            }
        }
        else
        {
            // Regular rename item: it owns no leaf Change to switch off, so this branch cannot honour
            // a request for it either way. WHY it cannot differs, though, and the report must not blur
            // the two: a non-optional item is one the refactoring itself requires, while an OPTIONAL one
            // is a point only this implementation cannot switch off. Since #400 the preview prints the
            // latter as Skippable=no too, but a caller can still guess its index; calling it "mandatory"
            // would still be the report asserting something untrue about the refactoring.
            int index = indexCounter[0]++;
            if (disableIndices.contains(index))
            {
                if (item.isOptional())
                {
                    outcome.recordUnsupported(index);
                }
                else
                {
                    outcome.recordNotSkippable(index);
                }
            }
        }
    }

    /**
     * Recursively walks the LTK change tree and calls setEnabled(false) on leaves whose global index is
     * in the disableIndices set - but only when the owning item is {@code skippable}; a requested index
     * under a non-skippable item is recorded and left ENABLED (#393). In production, requested leaves
     * have already passed the per-row stable-identity guard in {@link RenameSignature#expectedHashError}; an opaque
     * leaf is refused before this mutation path rather than being silently left enabled.
     * <p>
     * The {@code skippable} argument carries the remaining item-level decision - whether EDT marks the
     * owning item optional - because this leaf walk cannot see its owner. The index is consumed by
     * {@link MetadataRenameService#walkLeafChanges} itself, ahead of and independently of that decision, so no branch here
     * can leave the counter behind the preview's (#388).
     */
    private static void applyDisableToChange(Change change, java.util.Set<Integer> disableIndices,
        int[] indexCounter, boolean skippable, DisableOutcome outcome)
    {
        MetadataRenameService.walkLeafChanges(change, indexCounter, (leaf, idx) -> {
            if (!disableIndices.contains(idx))
            {
                return;
            }
            if (skippable)
            {
                leaf.setEnabled(false);
                outcome.recordDisabled(idx);
            }
            else
            {
                outcome.recordNotSkippable(idx);
            }
        });
    }

    /**
     * Returns true if all leaf changes under the given change are disabled.
     */
    private static boolean isCompletelyDisabled(Change change)
    {
        if (change instanceof CompositeChange composite)
        {
            Change[] children = composite.getChildren();
            if (children == null || children.length == 0)
                return true;
            for (Change child : children)
            {
                if (!isCompletelyDisabled(child))
                    return false;
            }
            return true;
        }
        return !change.isEnabled();
    }
}
