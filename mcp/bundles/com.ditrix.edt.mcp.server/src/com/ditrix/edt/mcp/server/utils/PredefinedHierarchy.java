/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayDeque;
import java.util.Set;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.metadata.mdclass.Catalog;
import com._1c.g5.v8.dt.metadata.mdclass.ChartOfAccounts;
import com._1c.g5.v8.dt.metadata.mdclass.ChartOfCalculationTypes;
import com._1c.g5.v8.dt.metadata.mdclass.ChartOfCharacteristicTypes;
import com._1c.g5.v8.dt.metadata.mdclass.HierarchyType;
import com._1c.g5.v8.dt.metadata.mdclass.Predefined;
import com._1c.g5.v8.dt.metadata.mdclass.PredefinedItem;
import com.ditrix.edt.mcp.server.utils.PredefinedLookup.Located;
import com.ditrix.edt.mcp.server.utils.PredefinedWriter.ItemProps;

/** Validates parent changes and moves items within the owner hierarchy. */
final class PredefinedHierarchy
{
    private PredefinedHierarchy()
    {
    }

    /** A resolved create-time parent (or {@code null} for top-level), or a ready error. */
    static final class WriteResultOrParent
    {
        final PredefinedItem parent;
        final String error;

        private WriteResultOrParent(PredefinedItem parent, String error)
        {
            this.parent = parent;
            this.error = error;
        }
    }

    /**
     * Resolves the create-time {@code parent} nesting target. {@code ChartOfCalculationTypes} is FLAT and
     * has no {@code parent} at all (rejected up front in {@link PredefinedOwnerRules#rejectCrossOwnerProps}). For
     * {@code Catalog} / {@code ChartOfCharacteristicTypes} the parent must be an existing FOLDER; for
     * {@code ChartOfAccounts} it is an existing parent ACCOUNT (no folder concept - it nests via
     * {@code childItems}).
     */
    static WriteResultOrParent resolveCreateParent(EObject owner, ItemProps props)
    {
        if (props.parentName == null || props.parentName.trim().isEmpty())
        {
            return new WriteResultOrParent(null, null);
        }
        Located parentLoc = PredefinedLookup.locateYo(owner, props.parentName);
        if (parentLoc == null)
        {
            boolean account = owner instanceof ChartOfAccounts;
            return new WriteResultOrParent(null, "Parent predefined item (" //$NON-NLS-1$
                + (account ? "account" : "folder") + ") not found: '" + props.parentName //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + PredefinedOwnerRules.ITEM_ON_OWNER + PredefinedOwnerRules.ownerLabel(owner)
                + ". Create it first, or omit 'parent' for a top-level item."); //$NON-NLS-1$
        }
        // A ChartOfAccounts nests accounts under a parent account (no folder flag); Catalog / CCT nest
        // only under a folder item.
        if (!(owner instanceof ChartOfAccounts) && !PredefinedContainers.isFolder(parentLoc.item))
        {
            return new WriteResultOrParent(null, "Parent '" + props.parentName + PredefinedOwnerRules.ITEM_ON_OWNER //$NON-NLS-1$
                + PredefinedOwnerRules.ownerLabel(owner) + " is not a folder (isFolder=false); only a folder item can hold " //$NON-NLS-1$
                + "children."); //$NON-NLS-1$
        }
        return new WriteResultOrParent(parentLoc.item, null);
    }

    static void moveIfNeeded(EObject owner, PredefinedItem item, PredefinedItem parent)
    {
        Predefined predefined = PredefinedContainers.getPredefinedContainer(owner);
        EObject newContainer = parent != null ? parent : predefined;
        // Re-adding to the current list would only reorder it, so a move in place changes nothing.
        if (item.eContainer() != newContainer)
        {
            PredefinedContainers.attach(predefined, parent, item);
        }
    }

    /**
     * The checked target of a move, following EDT's own Move command: a hierarchical owner that is not
     * a subordinate catalog; the top level, a folder, or any item where the owner nests items in items
     * (a hierarchy of items, a chart of accounts); never the item itself or one of its descendants; and
     * within a catalog's level limit.
     */
    static WriteResultOrParent resolveMoveTarget(EObject owner, PredefinedItem item, String parentName,
        boolean folderAfter)
    {
        String nothing = " Nothing was changed."; //$NON-NLS-1$
        WriteResultOrParent refusal = rejectUnsupportedMove(owner, nothing);
        if (refusal != null)
        {
            return refusal;
        }
        if (parentName == null)
        {
            String depthErr = levelLimitError(owner, item, 0, folderAfter);
            return new WriteResultOrParent(null, depthErr == null ? null : depthErr + nothing);
        }
        Located parentLoc = PredefinedLookup.locateYo(owner, parentName);
        if (parentLoc == null)
        {
            return new WriteResultOrParent(null, "Parent predefined item not found: '" + parentName //$NON-NLS-1$
                + PredefinedOwnerRules.ITEM_ON_OWNER + PredefinedOwnerRules.ownerLabel(owner)
                + ". Use get_metadata_details on the owner to list its predefined items, " //$NON-NLS-1$
                + "or omit the value to move the item to the top level." + nothing); //$NON-NLS-1$
        }
        PredefinedItem parent = parentLoc.item;
        return validateMoveParent(owner, item, parent, folderAfter, nothing);
    }

    static WriteResultOrParent rejectUnsupportedMove(EObject owner, String nothing)
    {
        if (owner instanceof ChartOfCalculationTypes)
        {
            return new WriteResultOrParent(null, "Property 'parent' is not supported for a " + PredefinedOwnerRules.ownerLabel(owner) //$NON-NLS-1$
                + " predefined item: calculation types are a flat list." + nothing); //$NON-NLS-1$
        }
        boolean hierarchical = owner instanceof ChartOfAccounts
            || owner instanceof Catalog catalog && catalog.isHierarchical()
            || owner instanceof ChartOfCharacteristicTypes types && types.isHierarchical();
        if (!hierarchical)
        {
            return new WriteResultOrParent(null, PredefinedOwnerRules.ownerLabel(owner) + " is not hierarchical, so its predefined " //$NON-NLS-1$
                + "items stay at the top level." + nothing); //$NON-NLS-1$
        }
        if (owner instanceof Catalog catalog && !catalog.getOwners().isEmpty())
        {
            return new WriteResultOrParent(null, PredefinedOwnerRules.ownerLabel(owner) + " is subordinate to owners, and EDT does " //$NON-NLS-1$
                + "not move the predefined items of a subordinate catalog." + nothing); //$NON-NLS-1$
        }
        return null;
    }

    static WriteResultOrParent validateMoveParent(EObject owner, PredefinedItem item,
        PredefinedItem parent, boolean folderAfter, String nothing)
    {
        for (EObject up = parent; up instanceof PredefinedItem; up = up.eContainer())
        {
            if (up == item)
            {
                return new WriteResultOrParent(null, "Cannot move '" + item.getName() + "' under '" //$NON-NLS-1$ //$NON-NLS-2$
                    + parent.getName() + "': that is the item itself or one of its own descendants." + nothing); //$NON-NLS-1$
            }
        }
        boolean itemsInItems = owner instanceof ChartOfAccounts
            || owner instanceof Catalog catalog && catalog.getHierarchyType() == HierarchyType.HIERARCHY_OF_ITEMS;
        if (!itemsInItems && !PredefinedContainers.isFolder(parent))
        {
            return new WriteResultOrParent(null, "Parent '" + parent.getName() //$NON-NLS-1$
                + PredefinedOwnerRules.ITEM_ON_OWNER + PredefinedOwnerRules.ownerLabel(owner)
                + " is not a folder (isFolder=false); in a hierarchy of folders and items only a folder can " //$NON-NLS-1$
                + "hold items." + nothing); //$NON-NLS-1$
        }
        String depthErr = levelLimitError(owner, item, depthOf(parent), folderAfter);
        return new WriteResultOrParent(depthErr == null ? parent : null, depthErr == null ? null : depthErr + nothing);
    }

    /** The 1-based level of {@code item} (a top-level item is level 1). */
    private static int depthOf(PredefinedItem item)
    {
        int depth = 0;
        for (EObject up = item; up instanceof PredefinedItem; up = up.eContainer())
        {
            depth++;
        }
        return depth;
    }

    /**
     * Whether moving {@code item} under a parent at {@code parentDepth} (0 = top level) keeps every
     * item of its subtree within the catalog's level limit, by EDT's rule: a folder at most at level
     * {@code levelCount}, an item one level deeper (an unset count means 2).
     */
    private static String levelLimitError(EObject owner, PredefinedItem item, int parentDepth, boolean folderAfter)
    {
        if (!(owner instanceof Catalog catalog) || !catalog.isLimitLevelCount())
        {
            return null;
        }
        int levelCount = catalog.getLevelCount() == 0 ? 2 : catalog.getLevelCount();
        return checkSubtreeLevels(owner, item, parentDepth, folderAfter, levelCount);
    }

    private static String checkSubtreeLevels(EObject owner, PredefinedItem item, int parentDepth,
        boolean folderAfter, int levelCount)
    {
        ArrayDeque<Object[]> stack = new ArrayDeque<>();
        stack.push(new Object[] { item, Integer.valueOf(parentDepth + 1) });
        Set<PredefinedItem> seen = PredefinedLookup.newVisitedSet();
        while (!stack.isEmpty())
        {
            Object[] frame = stack.pop();
            PredefinedItem node = (PredefinedItem)frame[0];
            int level = ((Integer)frame[1]).intValue();
            if (!seen.add(node))
            {
                continue;
            }
            boolean folder = node == item ? folderAfter : PredefinedContainers.isFolder(node);
            if (level > (folder ? levelCount : levelCount + 1))
            {
                return "Moving '" + item.getName() + "' there would put " + (folder ? "folder" : "item") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                    + " '" + node.getName() + "' at level " + level + ", past the limit of " + levelCount //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + " level(s) set on " + PredefinedOwnerRules.ownerLabel(owner) + "."; //$NON-NLS-1$ //$NON-NLS-2$
            }
            for (PredefinedItem child : PredefinedContainers.childrenOf(node))
            {
                stack.push(new Object[] { child, Integer.valueOf(level + 1) });
            }
        }
        return null;
    }

    // ---- delete (two-phase: preview + confirm) ----------------------------------------------------
}
