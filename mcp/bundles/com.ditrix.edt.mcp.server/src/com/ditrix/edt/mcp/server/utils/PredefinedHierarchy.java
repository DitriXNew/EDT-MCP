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

/** Checks the final placement of new, moved and converted predefined items. */
final class PredefinedHierarchy
{
    private static final String PLAIN_ITEM_HINT = " Use a plain item at the top level."; //$NON-NLS-1$

    private PredefinedHierarchy()
    {
    }

    /** A resolved parent (or {@code null} for top-level), or a ready error. */
    static final class WriteResultOrParent
    {
        final PredefinedItem parent;
        final String error;

        private WriteResultOrParent(PredefinedItem parent, String error)
        {
            this.parent = parent;
            this.error = error == null ? null : error + " Nothing was changed."; //$NON-NLS-1$
        }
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

    /** A new item is detached. A conversion without a move keeps its actual container. */
    static WriteResultOrParent resolveTarget(EObject owner, PredefinedItem item, ItemProps props,
        boolean folderAfter)
    {
        PredefinedItem current = item.eContainer() instanceof PredefinedItem parentItem ? parentItem : null;
        if (!folderAfter && PredefinedContainers.isFolder(item))
        {
            WriteResultOrParent converted = folderToPlain(owner, item, props, current);
            if (converted != null)
            {
                return converted;
            }
        }
        // A nested item can return to the root as a plain item even after nesting was disabled.
        if (folderAfter || props.parentName != null || (props.parentSet && current == null))
        {
            WriteResultOrParent refusal = rejectUnsupportedPlacement(owner, folderAfter);
            if (refusal != null)
            {
                return refusal;
            }
        }
        PredefinedItem parent = props.parentSet ? null : current;
        if (props.parentName != null)
        {
            Located located = PredefinedLookup.locateYo(owner, props.parentName);
            if (located == null)
            {
                return missingParent(owner, props);
            }
            parent = located.item;
        }
        return validatePlacement(owner, item, parent, folderAfter);
    }

    /** The result for a folder that becomes a plain item in place, or its refusal; {@code null} when it also moves. */
    private static WriteResultOrParent folderToPlain(EObject owner, PredefinedItem item, ItemProps props,
        PredefinedItem current)
    {
        if (!PredefinedContainers.childrenOf(item).isEmpty() && !hierarchyOfItems(owner))
        {
            return new WriteResultOrParent(null, "Cannot change '" + item.getName() //$NON-NLS-1$
                + PredefinedOwnerRules.ITEM_ON_OWNER + PredefinedOwnerRules.ownerLabel(owner)
                + " from a folder to a plain item. It has " + PredefinedContainers.childrenOf(item).size() //$NON-NLS-1$
                + " child item(s). Move or delete them first."); //$NON-NLS-1$
        }
        // An explicit root destination on a root folder also clears the flag in place.
        if (!props.parentSet || (current == null && props.parentName == null))
        {
            return new WriteResultOrParent(current, null);
        }
        return null;
    }

    private static WriteResultOrParent missingParent(EObject owner, ItemProps props)
    {
        if (props.parentSet)
        {
            return new WriteResultOrParent(null, "Parent predefined item not found: '" + props.parentName //$NON-NLS-1$
                + PredefinedOwnerRules.ITEM_ON_OWNER + PredefinedOwnerRules.ownerLabel(owner)
                + ". Use get_metadata_details on the owner to list its predefined items, " //$NON-NLS-1$
                + "or omit the value to move the item to the top level."); //$NON-NLS-1$
        }
        String kind = owner instanceof ChartOfAccounts ? " (account)" : " (folder)"; //$NON-NLS-1$ //$NON-NLS-2$
        return new WriteResultOrParent(null, "Parent predefined item" + (hierarchyOfItems(owner) ? "" : kind) //$NON-NLS-1$ //$NON-NLS-2$
            + " not found: '" + props.parentName //$NON-NLS-1$
            + PredefinedOwnerRules.ITEM_ON_OWNER + PredefinedOwnerRules.ownerLabel(owner)
            + ". Create it first, or omit 'parent' for a top-level item."); //$NON-NLS-1$
    }

    private static boolean hierarchyOfItems(EObject owner)
    {
        return owner instanceof Catalog catalog && catalog.isHierarchical() && catalog.getOwners().isEmpty()
            && catalog.getHierarchyType() == HierarchyType.HIERARCHY_OF_ITEMS;
    }

    private static WriteResultOrParent rejectUnsupportedPlacement(EObject owner, boolean folderAfter)
    {
        if (owner instanceof ChartOfCalculationTypes)
        {
            return new WriteResultOrParent(null, "Property 'parent' is not supported for a " + PredefinedOwnerRules.ownerLabel(owner) //$NON-NLS-1$
                + " predefined item: calculation types are a flat list."); //$NON-NLS-1$
        }
        if (owner instanceof Catalog catalog && !catalog.getOwners().isEmpty())
        {
            return new WriteResultOrParent(null, PredefinedOwnerRules.ownerLabel(owner)
                + " is a subordinate catalog." + PLAIN_ITEM_HINT); //$NON-NLS-1$
        }
        boolean hierarchical = owner instanceof ChartOfAccounts
            || (owner instanceof Catalog catalog && catalog.isHierarchical())
            || (owner instanceof ChartOfCharacteristicTypes types && types.isHierarchical());
        if (!hierarchical)
        {
            if (ExtensionServices.isAdopted(owner))
            {
                return new WriteResultOrParent(null, "The extension's adopted copy of " //$NON-NLS-1$
                    + PredefinedOwnerRules.ownerLabel(owner)
                    + " does not carry the hierarchy settings needed for folders or nesting." + PLAIN_ITEM_HINT); //$NON-NLS-1$
            }
            return new WriteResultOrParent(null, PredefinedOwnerRules.ownerLabel(owner)
                + " is not hierarchical. Use a plain item at the top level without 'parent' or 'isFolder=true'."); //$NON-NLS-1$
        }
        if (folderAfter && hierarchyOfItems(owner))
        {
            return new WriteResultOrParent(null, PredefinedOwnerRules.ownerLabel(owner)
                + " has a hierarchy of items. Omit 'isFolder=true' and nest plain items with 'parent'."); //$NON-NLS-1$
        }
        return null;
    }

    private static WriteResultOrParent validatePlacement(EObject owner, PredefinedItem item,
        PredefinedItem parent, boolean folderAfter)
    {
        for (EObject up = parent; up instanceof PredefinedItem; up = up.eContainer())
        {
            if (up == item)
            {
                return new WriteResultOrParent(null, "Cannot move '" + item.getName() + "' under '" //$NON-NLS-1$ //$NON-NLS-2$
                    + parent.getName() + "': that is the item itself or one of its own descendants."); //$NON-NLS-1$
            }
        }
        boolean itemsInItems = owner instanceof ChartOfAccounts || hierarchyOfItems(owner);
        if (parent != null && !itemsInItems && !PredefinedContainers.isFolder(parent))
        {
            return new WriteResultOrParent(null, "Parent '" + parent.getName() //$NON-NLS-1$
                + PredefinedOwnerRules.ITEM_ON_OWNER + PredefinedOwnerRules.ownerLabel(owner)
                + " is not a folder (isFolder=false); in a hierarchy of folders and items only a folder can " //$NON-NLS-1$
                + "hold items."); //$NON-NLS-1$
        }
        String depthErr = levelLimitError(owner, item, depthOf(parent), folderAfter);
        return new WriteResultOrParent(depthErr == null ? parent : null, depthErr);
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
     * Whether placing {@code item} under a parent at {@code parentDepth} (0 = top level) keeps every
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
            int maxLevel = folder ? levelCount : levelCount + 1;
            if (level > maxLevel)
            {
                return "Placing '" + item.getName() + "' there would put " + (folder ? "folder" : "item") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                    + " '" + node.getName() + "' at level " + level + ", past the limit of " + maxLevel //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + " on " + PredefinedOwnerRules.ownerLabel(owner) //$NON-NLS-1$
                    + ". Choose a shallower parent."; //$NON-NLS-1$
            }
            for (PredefinedItem child : PredefinedContainers.childrenOf(node))
            {
                stack.push(new Object[] { child, Integer.valueOf(level + 1) });
            }
        }
        return null;
    }
}
