/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.compare;

import static com.ditrix.edt.mcp.server.utils.compare.ComparisonNodeRenderer.SIDES;
import static com.ditrix.edt.mcp.server.utils.compare.ComparisonNodeRenderer.sideLabel;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.ditrix.edt.mcp.server.utils.MarkdownUtils;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyIntrospector.CollectionItem;
import com.ditrix.edt.mcp.server.utils.compare.ComparisonProperties.PropertyRow;

/** Matches occurrences of collection items and distinguishes additions from reordered shared items. */
final class ComparisonCollectionDelta
{
    private ComparisonCollectionDelta()
    {
    }

    /** Pairwise deltas keep three-way edits visible, including edits shared by Main and Other. */
    static String collectionDelta(PropertyRow row, int side)
    {
        List<CollectionItem> items = row.collections.get(side);
        if (items == null)
        {
            return row.values[side];
        }
        Map<Integer, List<String>> onlyAgainst = new HashMap<>();
        List<String> orderDifferences = new ArrayList<>();
        List<String> sharedOrderDifferences = new ArrayList<>();
        boolean comparedAny = false;
        for (int peer = 0; peer < SIDES.length; peer++)
        {
            List<CollectionItem> compared = row.collections.get(peer);
            if (peer == side || compared == null || row.identities[side].equals(row.identities[peer]))
            {
                continue;
            }
            comparedAny = true;
            comparePeer(items, compared, peer, onlyAgainst, orderDifferences, sharedOrderDifferences);
        }
        if (!comparedAny)
        {
            return row.values[side];
        }
        return describe(items, side, onlyAgainst, orderDifferences, sharedOrderDifferences);
    }

    private static void comparePeer(List<CollectionItem> items, List<CollectionItem> compared, int peer,
        Map<Integer, List<String>> onlyAgainst, List<String> orderDifferences, List<String> sharedOrderDifferences)
    {
        Map<String, Integer> remaining = new HashMap<>();
        for (CollectionItem item : compared)
        {
            remaining.merge(item.identity(), 1, Integer::sum);
        }
        int added = 0;
        List<String> shared = new ArrayList<>();
        Map<String, Integer> sharedRemaining = new HashMap<>();
        for (int index = 0; index < items.size(); index++)
        {
            CollectionItem item = items.get(index);
            int count = remaining.getOrDefault(item.identity(), 0);
            if (count == 0)
            {
                onlyAgainst.computeIfAbsent(index, unused -> new ArrayList<>())
                    .add(sideLabel(SIDES[peer]));
                added++;
            }
            else
            {
                remaining.put(item.identity(), count - 1);
                shared.add(item.identity());
                sharedRemaining.merge(item.identity(), 1, Integer::sum);
            }
        }
        // Compare only matched occurrences: insertions/deletions do not imply a reorder,
        // but they must not hide a change in the relative order of the shared items.
        List<String> peerShared = matchedOccurrences(compared, sharedRemaining);
        if (!shared.equals(peerShared))
        {
            boolean sameItems = added == 0 && remaining.values().stream().allMatch(count -> count == 0);
            if (sameItems || orderChanged(items, compared, shared.size()))
            {
                (sameItems ? orderDifferences : sharedOrderDifferences).add(sideLabel(SIDES[peer]));
            }
        }
    }

    private static boolean orderChanged(List<CollectionItem> items, List<CollectionItem> compared, int sharedCount)
    {
        // Surplus duplicates can make the earliest matches disagree even when another
        // matching preserves the order of every shared occurrence. Without duplicates the
        // earliest matching is the only one, so the quadratic check is skipped.
        return !hasDuplicates(items) && !hasDuplicates(compared)
            || !canMatchSharedItemsInOrder(items, compared, sharedCount);
    }

    private static List<String> matchedOccurrences(List<CollectionItem> compared, Map<String, Integer> sharedRemaining)
    {
        List<String> peerShared = new ArrayList<>();
        for (CollectionItem item : compared)
        {
            int count = sharedRemaining.getOrDefault(item.identity(), 0);
            if (count > 0)
            {
                peerShared.add(item.identity());
                sharedRemaining.put(item.identity(), count - 1);
            }
        }
        return peerShared;
    }

    private static String describe(List<CollectionItem> items, int side, Map<Integer, List<String>> onlyAgainst,
        List<String> orderDifferences, List<String> sharedOrderDifferences)
    {
        List<String> only = new ArrayList<>();
        for (int index = 0; index < items.size(); index++)
        {
            List<String> peers = onlyAgainst.get(index);
            if (peers != null)
            {
                only.add(items.get(index).identity() + " (vs " //$NON-NLS-1$
                    + String.join(", ", peers) + ")"); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        String delta = "Only in " + sideLabel(SIDES[side]) + ": " //$NON-NLS-1$ //$NON-NLS-2$
            + (only.isEmpty() ? "(none)" : MarkdownUtils.cappedList(only)); //$NON-NLS-1$
        if (!orderDifferences.isEmpty())
        {
            delta += "; same items, different order vs " + String.join(", ", orderDifferences); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (!sharedOrderDifferences.isEmpty())
        {
            delta += "; shared items, different order vs " + String.join(", ", sharedOrderDifferences); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return delta;
    }

    private static boolean hasDuplicates(List<CollectionItem> items)
    {
        Set<String> seen = new HashSet<>();
        for (CollectionItem item : items)
        {
            if (!seen.add(item.identity()))
            {
                return true;
            }
        }
        return false;
    }

    /** Whether a common subsequence can include the full shared multiset, including duplicates. */
    private static boolean canMatchSharedItemsInOrder(List<CollectionItem> first,
        List<CollectionItem> second, int sharedCount)
    {
        List<CollectionItem> items = first.size() < second.size() ? second : first;
        List<CollectionItem> compared = first.size() < second.size() ? first : second;
        // One row of longest-common-subsequence lengths bounds memory by the shorter list.
        int[] lengths = new int[compared.size() + 1];
        for (CollectionItem item : items)
        {
            int diagonal = 0;
            for (int index = 0; index < compared.size(); index++)
            {
                int previous = lengths[index + 1];
                lengths[index + 1] = item.identity().equals(compared.get(index).identity())
                    ? diagonal + 1 : Math.max(previous, lengths[index]);
                diagonal = previous;
            }
            if (lengths[compared.size()] == sharedCount)
            {
                return true;
            }
        }
        return false;
    }
}
