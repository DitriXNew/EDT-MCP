/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.metadata.mdclass.Predefined;
import com._1c.g5.v8.dt.metadata.mdclass.PredefinedItem;
import com.ditrix.edt.mcp.server.utils.PredefinedLookup.WalkFrame;

/** Enumerates predefined rows and subtrees in document order. */
public final class PredefinedTree
{
    private PredefinedTree()
    {
    }

    /** Counts every descendant of {@code item} (its whole content tree), NOT including itself. */
    public static int countDescendants(PredefinedItem item)
    {
        int count = 0;
        Set<PredefinedItem> seen = PredefinedLookup.newVisitedSet();
        seen.add(item);
        ArrayDeque<PredefinedItem> stack = new ArrayDeque<>(PredefinedContainers.childrenOf(item));
        while (!stack.isEmpty())
        {
            PredefinedItem next = stack.pop();
            if (!seen.add(next))
            {
                continue;
            }
            count++;
            stack.addAll(PredefinedContainers.childrenOf(next));
        }
        return count;
    }

    /**
     * Flattened {@code {name, eClassName}} rows for every DESCENDANT of {@code item} (depth-first,
     * document order), NOT including {@code item} itself - the delete preview's cascade listing.
     *
     * @param item the folder whose content tree to flatten
     * @return the descendant rows (empty for a plain item)
     */
    public static List<String[]> descendantRows(PredefinedItem item)
    {
        List<String[]> out = new ArrayList<>();
        Set<PredefinedItem> seen = PredefinedLookup.newVisitedSet();
        seen.add(item);
        ArrayDeque<WalkFrame> stack = new ArrayDeque<>();
        stack.push(new WalkFrame(PredefinedContainers.childrenOf(item), item.getName(), 0));
        while (!stack.isEmpty())
        {
            WalkFrame frame = stack.peek();
            if (frame.index >= frame.list.size())
            {
                stack.pop();
                continue;
            }
            PredefinedItem next = frame.list.get(frame.index++);
            if (!seen.add(next))
            {
                continue;
            }
            out.add(new String[] { next.getName(), next.eClass().getName() });
            List<? extends PredefinedItem> children = PredefinedContainers.childrenOf(next);
            if (!children.isEmpty())
            {
                stack.push(new WalkFrame(children, next.getName(), frame.depth + 1));
            }
        }
        return out;
    }

    /**
     * Every DESCENDANT {@link PredefinedItem} of {@code item} (its whole content tree), NOT including
     * {@code item} itself - the OBJECT counterpart of {@link #descendantRows} (which flattens to
     * display rows). Used by {@code delete_metadata}'s incoming-reference check (issue #296 P1): a
     * FOLDER delete cascades its whole subtree, so the back-reference scan must cover every item the
     * delete would actually remove, not just the folder itself. Order is irrelevant to that caller
     * (a plain traversal, not the depth-tagged {@link #descendantRows} walk).
     *
     * @param item the folder whose content tree to flatten
     * @return the descendant items (empty for a plain item)
     */
    public static List<PredefinedItem> descendants(PredefinedItem item)
    {
        List<PredefinedItem> out = new ArrayList<>();
        Set<PredefinedItem> seen = PredefinedLookup.newVisitedSet();
        seen.add(item);
        ArrayDeque<PredefinedItem> stack = new ArrayDeque<>(PredefinedContainers.childrenOf(item));
        while (!stack.isEmpty())
        {
            PredefinedItem next = stack.pop();
            if (!seen.add(next))
            {
                continue;
            }
            out.add(next);
            stack.addAll(PredefinedContainers.childrenOf(next));
        }
        return out;
    }

    /**
     * One row of the owner-level predefined-items listing (a flattened, depth-tagged tree walk). Carries
     * the shared columns (name/code/description/folder/valueType) plus the OWNER-SPECIFIC columns, each
     * rendered to display text and {@code null} when not applicable (the dash-when-N/A precedent of
     * {@code valueType}): {@code accountType}/{@code offBalance}/{@code order} and the reference-name
     * lists ({@code base}/{@code displaced}/{@code leading} for a calc type; {@code accountingFlags} and
     * {@code extDimensionTypes} for an account) - all computed from the item via the public
     * {@code display*} helpers so the read caller consumes only strings.
     */
    public static final class ItemRow
    {
        public final String name;
        /** The item's display code (String or Number, already unwrapped), or {@code null} if unset. */
        public final String code;
        public final String description;
        public final boolean isFolder;
        /** The containing folder's Name, or {@code null} for a top-level item. */
        public final String parentName;
        /** Nesting depth, 0 = top-level. */
        public final int depth;
        /**
         * The item's VALUE TYPE, already rendered as text (e.g. {@code "String, CatalogRef.Products"}),
         * or {@code null} when unset / not applicable (only a {@code ChartOfCharacteristicTypes} item
         * carries one - issue #296 P2).
         */
        public final String valueType;
        /** ChartOfAccounts account type (e.g. {@code "ActivePassive"}), or {@code null} for other kinds. */
        public final String accountType;
        /** ChartOfAccounts off-balance flag, or {@code null} for other kinds. */
        public final Boolean offBalance;
        /** ChartOfAccounts order String, or {@code null} when unset / other kinds. */
        public final String order;
        /** ChartOfCalculationTypes action-period-is-base flag, or {@code null} for other kinds. */
        public final Boolean actionPeriodIsBase;
        /** ChartOfCalculationTypes base sibling names, comma-joined, or {@code null} when empty / other kinds. */
        public final String base;
        /** ChartOfCalculationTypes displaced sibling names, comma-joined, or {@code null}. */
        public final String displaced;
        /** ChartOfCalculationTypes leading sibling names, comma-joined, or {@code null}. */
        public final String leading;
        /** ChartOfAccounts accounting-flag names, comma-joined, or {@code null} when empty / other kinds. */
        public final String accountingFlags;
        /** ChartOfAccounts ext-dimension-type rows, rendered, or {@code null} when empty / other kinds. */
        public final String extDimensionTypes;

        ItemRow(PredefinedItem item, String parentName, int depth)
        {
            this.name = item.getName();
            this.code = PredefinedDisplay.displayCode(item);
            this.description = item.getDescription();
            this.isFolder = PredefinedContainers.isFolder(item);
            this.parentName = parentName;
            this.depth = depth;
            this.valueType = PredefinedDisplay.displayValueType(item);
            this.accountType = PredefinedAccountDisplay.displayAccountType(item);
            this.offBalance = PredefinedAccountDisplay.displayOffBalance(item);
            this.order = PredefinedAccountDisplay.displayOrder(item);
            this.actionPeriodIsBase = PredefinedCalculationDisplay.displayActionPeriodIsBase(item);
            this.base = PredefinedCalculationDisplay.displayBase(item);
            this.displaced = PredefinedCalculationDisplay.displayDisplaced(item);
            this.leading = PredefinedCalculationDisplay.displayLeading(item);
            this.accountingFlags = PredefinedAccountDisplay.displayAccountingFlags(item);
            this.extDimensionTypes = PredefinedAccountDisplay.displayExtDimensionTypes(item);
        }
    }

    /**
     * Lists every predefined item on {@code owner} (recursively, items + content), depth-first, in
     * document order. Returns an empty list when the owner has no {@code predefined} content yet
     * (never {@code null}).
     *
     * @param owner the owner object ({@link Catalog} or {@link ChartOfCharacteristicTypes})
     * @return the flattened rows
     */
    public static List<ItemRow> listAll(EObject owner)
    {
        List<ItemRow> rows = new ArrayList<>();
        Predefined predefined = PredefinedContainers.getPredefinedContainer(owner);
        if (predefined == null)
        {
            return rows;
        }
        Set<PredefinedItem> seen = PredefinedLookup.newVisitedSet();
        ArrayDeque<WalkFrame> stack = new ArrayDeque<>();
        stack.push(new WalkFrame(PredefinedContainers.topItems(predefined), null, 0));
        while (!stack.isEmpty())
        {
            WalkFrame frame = stack.peek();
            if (frame.index >= frame.list.size())
            {
                stack.pop();
                continue;
            }
            PredefinedItem item = frame.list.get(frame.index++);
            if (!seen.add(item))
            {
                continue;
            }
            rows.add(new ItemRow(item, frame.parentName, frame.depth));
            List<? extends PredefinedItem> children = PredefinedContainers.childrenOf(item);
            if (!children.isEmpty())
            {
                stack.push(new WalkFrame(children, item.getName(), frame.depth + 1));
            }
        }
        return rows;
    }
}
