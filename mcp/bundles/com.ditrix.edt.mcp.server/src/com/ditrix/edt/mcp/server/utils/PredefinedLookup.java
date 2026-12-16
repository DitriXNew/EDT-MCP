/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayDeque;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.Predefined;
import com._1c.g5.v8.dt.metadata.mdclass.PredefinedItem;

/** Locates an item by exact name or the supported Russian spelling fallback. */
public final class PredefinedLookup
{
    private PredefinedLookup()
    {
    }

    /** An item found by {@link #locate}, with the list it is contained in and its parent's Name. */
    static final class Located
    {
        final PredefinedItem item;
        final List<? extends PredefinedItem> containerList;
        /** The containing item's Name, or {@code null} when the item is at the owner's top level. */
        final String parentName;

        Located(PredefinedItem item, List<? extends PredefinedItem> containerList, String parentName)
        {
            this.item = item;
            this.containerList = containerList;
            this.parentName = parentName;
        }
    }

    /**
     * One frame of the ITERATIVE pre-order walks below: a containing list, its owning folder's Name,
     * its depth and a cursor. All tree walks here are iterative (explicit stack, not recursion) so a
     * pathologically deep authored hierarchy degrades into an actionable "not found"/slow walk, never
     * an uncatchable {@link StackOverflowError} on the wire thread.
     */
    static final class WalkFrame
    {
        final List<? extends PredefinedItem> list;
        final String parentName;
        final int depth;
        int index;

        WalkFrame(List<? extends PredefinedItem> list, String parentName, int depth)
        {
            this.list = list;
            this.parentName = parentName;
            this.depth = depth;
        }
    }

    /**
     * A fresh identity-based visited set for the tree walks below. A disk-loaded {@code .mdo} cannot
     * express a containment cycle (nested XML serializes each item under exactly one parent), and this
     * writer only ever attaches freshly-created items, so a cycle is not reachable in practice - but an
     * in-memory graph COULD contain one, and an unguarded iterative walk would then loop forever on the
     * wire/UI thread. Marking every item on first visit bounds the walk (skip-on-revisit), the same
     * guard the reference-scan walk in {@code MetadataReferenceService} uses (issue #293 P2).
     */
    static Set<PredefinedItem> newVisitedSet()
    {
        return Collections.newSetFromMap(new IdentityHashMap<>());
    }

    static Located locate(EObject owner, String name)
    {
        if (name == null || name.isEmpty())
        {
            return null;
        }
        Predefined predefined = PredefinedContainers.getPredefinedContainer(owner);
        if (predefined == null)
        {
            return null;
        }
        Set<PredefinedItem> seen = newVisitedSet();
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
            PredefinedItem it = frame.list.get(frame.index++);
            if (seen.add(it))
            {
                if (name.equalsIgnoreCase(it.getName()))
                {
                    return new Located(it, frame.list, frame.parentName);
                }
                List<? extends PredefinedItem> children = PredefinedContainers.childrenOf(it);
                if (!children.isEmpty())
                {
                    stack.push(new WalkFrame(children, it.getName(), frame.depth + 1));
                }
            }
        }
        return null;
    }

    /**
     * Locates a predefined item EXACT-first, then retries with the yo-normalized name ('ё'-&gt;'е') on
     * a miss - the SAME addressing tolerance {@code MetadataNodeResolver#resolveExistingWithYoFallback}
     * gives the generic mdclass and XDTO paths. Used by every READ/MODIFY/DELETE lookup: create_metadata
     * normalizes a new item's Name (and its {@code parent} reference) by default, so a caller who later
     * re-types the original 'ё' spelling ({@code ...Predefined.Мёд}) must still resolve the stored
     * (normalized) item. The create-time DUPLICATE check deliberately does NOT use this (it stays exact,
     * the #291 lesson: with normalizeYo=false a caller may author distinct yo-variant names).
     */
    static Located locateYo(EObject owner, String name)
    {
        Located exact = locate(owner, name);
        if (exact != null || name == null)
        {
            return exact;
        }
        String normalized = MdNameNormalizer.normalizeYo(name);
        return normalized.equals(name) ? null : locate(owner, normalized);
    }

    /**
     * Finds a predefined item by recursive name match over the owner's items+content tree, EXACT-first
     * with a yo-normalized fallback (see {@link #locateYo}) - a read/modify/delete lookup, not the
     * create-time duplicate check.
     *
     * @param owner the owner object (a {@link Catalog}, {@link ChartOfCharacteristicTypes},
     *     {@code ChartOfAccounts} or {@code ChartOfCalculationTypes})
     * @param name the item's programmatic Name
     * @return the found item, or {@code null}
     */
    public static PredefinedItem findByName(EObject owner, String name)
    {
        Located l = locateYo(owner, name);
        return l != null ? l.item : null;
    }

    /**
     * Finds a predefined item by an EXACT name match, with NO yo tolerance.
     *
     * <p>{@link #findByName} is deliberately lenient: on a miss it retries the yo-normalized
     * spelling, so a probe written {@code M[yo]d} answers for an item stored {@code M[ye]d}. That is
     * right for a read/modify/delete, which only needs to reach the object. It is WRONG for a caller
     * that enumerates the spellings itself and treats the first hit as the stored one: the lenient
     * answer makes the as-typed probe succeed for a DIFFERENTLY spelled item, the enumeration stops
     * there, and every other item that address can mean is never looked for.</p>
     *
     * @param owner the owner object
     * @param name the item's programmatic Name, taken literally
     * @return the found item, or {@code null}
     */
    public static PredefinedItem findByNameExact(EObject owner, String name)
    {
        Located l = locate(owner, name);
        return l != null ? l.item : null;
    }

    /** A found item plus its parent's Name (for rendering), or {@code null} when not found. */
    public static final class ItemLookup
    {
        public final PredefinedItem item;
        /** The containing folder's Name, or {@code null} when the item is top-level. */
        public final String parentName;

        ItemLookup(PredefinedItem item, String parentName)
        {
            this.item = item;
            this.parentName = parentName;
        }
    }

    /**
     * Like {@link #findByName}, but also returns the item's parent Name (for a single-item render).
     *
     * @param owner the owner object
     * @param name the item's programmatic Name
     * @return the lookup result, or {@code null} when not found
     */
    public static ItemLookup lookup(EObject owner, String name)
    {
        Located l = locateYo(owner, name);
        return l != null ? new ItemLookup(l.item, l.parentName) : null;
    }

    /** Where {@code item} sits: {@code "top level"} or {@code "under 'Parent'"}. */
    public static String locationOf(PredefinedItem item)
    {
        return item.eContainer() instanceof PredefinedItem parent ? "under '" + parent.getName() + "'" //$NON-NLS-1$ //$NON-NLS-2$
            : "top level"; //$NON-NLS-1$
    }

    /**
     * Resolves a named {@link MdObject} in a live list by case-insensitive Name (1C identifiers),
     * EXACT-first then with a yo-normalized ('ё'->'е') retry - the SAME tolerance the predefined
     * SIBLING references already get via {@link #locateYo}. create_metadata normalizes a new
     * AccountingFlag / ExtDimensionAccountingFlag Name by default, so a caller who later cites the
     * flag with its natural 'ё' spelling must still resolve the stored (normalized) flag.
     */
    static <T extends MdObject> T findByName(List<T> list, String name)
    {
        if (name == null || list == null)
        {
            return null;
        }
        T exact = findByNameExact(list, name);
        if (exact != null)
        {
            return exact;
        }
        String normalized = MdNameNormalizer.normalizeYo(name);
        return normalized.equals(name) ? null : findByNameExact(list, normalized);
    }

    private static <T extends MdObject> T findByNameExact(List<T> list, String name)
    {
        for (T candidate : list)
        {
            if (name.equalsIgnoreCase(candidate.getName()))
            {
                return candidate;
            }
        }
        return null;
    }
}
