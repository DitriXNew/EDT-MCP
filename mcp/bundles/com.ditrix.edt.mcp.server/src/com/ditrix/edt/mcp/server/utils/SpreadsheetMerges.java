/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.List;

import com._1c.g5.v8.dt.moxel.Cell;
import com._1c.g5.v8.dt.moxel.Merge;
import com._1c.g5.v8.dt.moxel.MoxelFactory;
import com._1c.g5.v8.dt.moxel.Rect;
import com._1c.g5.v8.dt.moxel.Row;
import com._1c.g5.v8.dt.moxel.SpreadsheetDocument;
import com.ditrix.edt.mcp.server.utils.SpreadsheetTemplateWriter.MergePlan;
import com.ditrix.edt.mcp.server.utils.SpreadsheetTemplateWriter.Plan;

/**
 * Plans merge coverage and limits the cells touched by each unmerge.
 *
 * <ul>
 * <li>A merge is a {@link Merge} whose {@link Merge#setPosition(Rect) position} is a {@link Rect}
 * {@code (x=leftColumn, y=topRow, width=rightColumn-leftColumn, height=bottomRow-topRow)} - the
 * width/height are DELTAS (last minus first), the same encoding EDT's own
 * {@code SheetFactory.createRect} uses.</li>
 * </ul>
 */
final class SpreadsheetMerges
{
    private SpreadsheetMerges()
    {
    }

    /**
     * The most cells one call's unmerges may re-format. A merge stores only its rectangle, but unmerging
     * it gives EVERY cell of that rectangle its own format (as EDT's editor does), so an accidental
     * whole-sheet merge would otherwise turn into millions of model objects inside the write transaction.
     * A print form's merged header or total spans a few dozen cells.
     */
    static final long MAX_UNMERGE_CELLS = 10_000L;

    static int removeMerges(SpreadsheetDocument document, Plan plan)
    {
        // Removals run first, so one call can clear an old layout and author the new one.
        // Which merges have a top-left cell is decided once, before anything changes - the same snapshot
        // the size check counted, so a cell materialized by an earlier unmerge cannot enlarge the work.
        java.util.Set<Merge> anchored = anchoredMerges(document, plan);
        int unmerged = 0;
        for (MergePlan unmerge : plan.unmerges)
        {
            unmerged += applyUnmerge(document, unmerge, anchored);
        }
        return unmerged;
    }

    static List<Rect> plannedMerges(SpreadsheetDocument document, Plan plan)
    {
        var removed = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<Merge, Boolean>());
        for (MergePlan unmerge : plan.unmerges) removed.addAll(touchingMerges(document, unmerge));
        List<Rect> ranges = new ArrayList<>();
        for (Merge merge : document.getMerges())
            if (!removed.contains(merge)) ranges.add(merge.getPosition());
        for (MergePlan merge : plan.merges)
            ranges.add(SpreadsheetGrid.rect(merge.fromRow, merge.fromCol, merge.toRow, merge.toCol));
        return ranges;
    }

    /** Adds a merged region as a {@link Merge} over the delta-encoded {@link Rect}. */
    static void applyMerge(SpreadsheetDocument document, MergePlan plan)
    {
        Merge merge = MoxelFactory.eINSTANCE.createMerge();
        merge.setPosition(SpreadsheetGrid.rect(plan.fromRow, plan.fromCol, plan.toRow, plan.toCol));
        document.getMerges().add(merge);
    }

    /**
     * Unmerges a range the way EDT's template editor does ({@code MergeAndUnmergeOperation} with
     * {@code doMerge=false} over a cell selection): every cell {@link Merge} touching the range is removed
     * ({@code SheetAccessor.getMergesInRect} collects the merge of each cell, {@code removeCellsMerge}
     * drops it), and the cells it covered are re-formatted by {@link SpreadsheetMergeFormat#distributeMergedFormat}.
     *
     * @return how many merges were removed
     */
    private static int applyUnmerge(SpreadsheetDocument document, MergePlan plan, java.util.Set<Merge> anchored)
    {
        List<Merge> touching = touchingMerges(document, plan);
        for (Merge merge : touching)
        {
            Rect position = merge.getPosition();
            document.getMerges().remove(merge);
            if (anchored.contains(merge))
            {
                SpreadsheetMergeFormat.distributeMergedFormat(document, position);
            }
        }
        return touching.size();
    }

    /** The merges the unmerges touch that have a top-left cell now, before anything changes. */
    private static java.util.Set<Merge> anchoredMerges(SpreadsheetDocument document, Plan plan)
    {
        java.util.Set<Merge> anchored = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        for (MergePlan unmerge : plan.unmerges)
        {
            for (Merge merge : touchingMerges(document, unmerge))
            {
                if (topLeftCell(document, merge.getPosition()) != null)
                {
                    anchored.add(merge);
                }
            }
        }
        return anchored;
    }

    /** The cell merges of the document whose rectangle shares at least one cell with the range. */
    private static List<Merge> touchingMerges(SpreadsheetDocument document, MergePlan plan)
    {
        List<Merge> touching = new ArrayList<>();
        for (Merge merge : document.getMerges())
        {
            Rect position = merge.getPosition();
            // long arithmetic: a stored far corner may sit at the top of the int range.
            if (position != null && position.getX() <= plan.toCol
                && (long)position.getX() + position.getWidth() >= plan.fromCol && position.getY() <= plan.toRow
                && (long)position.getY() + position.getHeight() >= plan.fromRow)
            {
                touching.add(merge);
            }
        }
        return touching;
    }

    /**
     * Refuses unmerges that would re-format more than {@link #MAX_UNMERGE_CELLS} cells in total, before
     * anything changes. Each merge counts once, however many ranges touch it, and a merge without a top-left
     * cell counts nothing: removing it re-formats no cell ({@link SpreadsheetMergeFormat#distributeMergedFormat}).
     */
    static String unmergeSizeError(SpreadsheetDocument document, Plan plan)
    {
        java.util.Set<Merge> counted = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        java.util.Set<Merge> anchored = anchoredMerges(document, plan);
        long cells = 0;
        for (MergePlan unmerge : plan.unmerges)
        {
            for (Merge merge : touchingMerges(document, unmerge))
            {
                if (counted.add(merge) && anchored.contains(merge))
                {
                    Rect position = merge.getPosition();
                    cells += ((long)position.getWidth() + 1) * ((long)position.getHeight() + 1);
                }
                if (cells > MAX_UNMERGE_CELLS)
                {
                    Rect position = merge.getPosition();
                    return "The unmerges of this call would re-format " + cells + " cells (the merge from row " //$NON-NLS-1$ //$NON-NLS-2$
                        + position.getY() + ", col " + position.getX() + " to row " //$NON-NLS-1$ //$NON-NLS-2$
                        + ((long)position.getY() + position.getHeight()) + ", col " //$NON-NLS-1$
                        + ((long)position.getX() + position.getWidth())
                        + " among them); at most " + MAX_UNMERGE_CELLS + " are allowed, because every freed cell " //$NON-NLS-1$ //$NON-NLS-2$
                        + "gets its own format. Unmerge it in EDT's template editor, or delete the template " //$NON-NLS-1$
                        + "and create it again."; //$NON-NLS-1$
                }
            }
        }
        return null;
    }

    /** The stored top-left cell of a merged range, or {@code null} when that cell does not exist. */
    static Cell topLeftCell(SpreadsheetDocument document, Rect range)
    {
        Row topRow = document.getRows().get(Integer.valueOf(range.getY()));
        return topRow == null ? null : topRow.getCells().get(Integer.valueOf(range.getX()));
    }
}
