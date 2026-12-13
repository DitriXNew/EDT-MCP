/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.compare;

import static com.ditrix.edt.mcp.server.utils.compare.ComparisonNodeRenderer.MAX_SECTION_WALK_NODES;
import static com.ditrix.edt.mcp.server.utils.compare.ComparisonNodeRenderer.SECTION_WALK_CUT_SHORT;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import com._1c.g5.v8.dt.compare.model.ComparisonNode;
import com.ditrix.edt.mcp.server.utils.Pagination;

/** Shared bounds and child enumeration for the three subtree reports. */
final class ComparisonNodeWalk
{
    private ComparisonNodeWalk()
    {
    }

    /**
     * A boundary that can stop a bounded walk before it has seen the whole subtree.
     * <p>
     * An enum rather than a flag apiece so that {@link WalkBounds#complete()} is a question about
     * the SET and not a conjunction that has to be extended at every site that reads it. The
     * defect that produced it was exactly that conjunction being one term short.
     */
    enum WalkBound
    {
        /** A row this table renders was DECLINED because the row limit was already full. */
        ROW_LIMIT,
        /**
         * The walk stopped descending because {@link ComparisonNodeRenderer#MAX_SECTION_WALK_NODES}
         * ran out.
         */
        NODE_BUDGET,
        /** The walk turned back at the caller's {@code depth} with children still below. */
        DEPTH_LIMIT
    }

    /**
     * How much of a subtree a bounded walk actually covered: the ONE predicate any "there is
     * nothing here" sentence is allowed to depend on.
     *
     * <h2>The defect family this ends</h2>
     * Every bound narrows what was LOOKED AT, and a document that reports a narrowed answer as a
     * whole one is the same lie in three costumes - "no differences in the module sections", "no
     * differences in the child nodes", "none reported". Each of them used to name the bounds it
     * knew about, and each list was written at the site that printed the sentence: the section one
     * listed the node budget and not the depth limit, so a module whose only sections sat one
     * level below a node that is not a section reported "no differences" over sections nothing had
     * visited. Adding the missing term at that site would have produced the same shape again on
     * the next bound.
     * <p>
     * So completeness is not a conjunction any more. A bound is recorded through
     * {@link #stoppedAt(WalkBound)} - the ONE place completeness is lost - and every sentence that
     * claims an absence asks {@link #complete()}. A future bound joins {@link WalkBound} and every
     * such sentence is guarded by it without being touched.
     */
    static final class WalkBounds
    {
        private final Set<WalkBound> stops = new LinkedHashSet<>();

        /**
         * Records that a boundary stopped the walk short. The one place completeness is lost.
         *
         * @param bound what stopped it
         */
        void stoppedAt(WalkBound bound)
        {
            stops.add(bound);
        }

        /**
         * @return {@code true} when the walk covered the whole subtree it was pointed at, so a
         *             statement about what is NOT there is a reading rather than an assumption
         */
        boolean complete()
        {
            return stops.isEmpty();
        }

        /**
         * Whether the walk must UNWIND rather than carry on with the next sibling.
         * <p>
         * Only the two GLOBAL bounds count here: after them nothing more can be collected or even
         * looked at, so continuing produces no row and can only raise a second, wrong warning. The
         * depth limit is LOCAL - it turned back on one branch and the siblings beside it are still
         * within the caller's depth.
         *
         * @return {@code true} when nothing further can be collected
         */
        boolean exhausted()
        {
            return stops.contains(WalkBound.ROW_LIMIT)
                || stops.contains(WalkBound.NODE_BUDGET);
        }

        /**
         * Whether ONE bound stopped the walk - private on purpose.
         * <p>
         * Asking about a single bound is how every defect in this family started: a sentence
         * guarded by the one bound its author had in mind, silent about the others. The only
         * legitimate readers are the two renderings below, which ask about every constant in
         * turn; a caller outside asks {@link #complete()}.
         *
         * @param bound the bound to ask about
         * @return whether that bound stopped the walk
         */
        private boolean hit(WalkBound bound)
        {
            return stops.contains(bound);
        }

        /**
         * What a COUNT LINE must say beside its number, one clause per bound that bit - the
         * wording for a table that renders the very nodes the walk collected.
         * <p>
         * Enumerated over {@link WalkBound#values()} and worded by a switch EXPRESSION, so this
         * list cannot go one term short the way the hand-written lists it replaced did: a constant
         * added to the enum and not answered below fails the COMPILE. The order is the enum's own
         * and therefore does not move with the order the bounds happened to be recorded in.
         *
         * @param limit the row limit the caller passed
         * @param depth the depth the caller passed
         * @return the clauses, empty when the walk was complete
         */
        String notices(int limit, int depth)
        {
            StringBuilder text = new StringBuilder();
            for (WalkBound bound : WalkBound.values())
            {
                if (hit(bound))
                {
                    text.append(countNotice(bound, limit, depth));
                }
            }
            return text.toString();
        }

        /**
         * The same bounds worded for a SCAN whose product is not the walked list itself - the
         * potential-problem section, which only reads its rows OFF the nodes the walk collected.
         * <p>
         * A second wording, not a second list, and the difference is a fact rather than a style:
         * for a table that renders the walked nodes a drained row budget is "showing the first N",
         * while for a scan that merely VISITED them nothing is being shown from that list at all -
         * and in the empty case nothing is being shown, full stop. Both renderings iterate the
         * same {@link WalkBound#values()} through the same exhaustive switch, so neither of them
         * can lose a bound while the other keeps it.
         *
         * @param limit the row limit the caller passed
         * @param depth the depth the caller passed
         * @return the clauses, each opening with ", and"; empty when the walk was complete
         */
        String scopeNotices(int limit, int depth)
        {
            StringBuilder text = new StringBuilder();
            for (WalkBound bound : WalkBound.values())
            {
                if (hit(bound))
                {
                    text.append(scopeNotice(bound, limit, depth));
                }
            }
            return text.toString();
        }

        private static String countNotice(WalkBound bound, int limit, int depth)
        {
            // A switch EXPRESSION over the enum, with no default: the compiler requires every
            // constant to be answered, which is what makes "every bound is announced" a property
            // of the build rather than of somebody remembering to extend a list.
            return switch (bound)
            {
                case ROW_LIMIT -> Pagination.limitReachedNotice(limit);
                case NODE_BUDGET -> SECTION_WALK_CUT_SHORT;
                // Its own sentence for the same reason the other two have theirs: this bound is
                // the caller's own `depth`, so that parameter - and nothing else - is the way to
                // widen it. It is also the only one of the three that can bite while NOTHING has
                // been collected, which is exactly when a bare count reads as "there is nothing".
                case DEPTH_LIMIT -> " (the walk turned back at depth " + depth //$NON-NLS-1$
                    + ", the deepest level requested, so anything below it was never looked " //$NON-NLS-1$
                    + "at - this is NOT a statement that there is nothing there; raise " //$NON-NLS-1$
                    + "depth to widen it)"; //$NON-NLS-1$
            };
        }

        private static String scopeNotice(WalkBound bound, int limit, int depth)
        {
            return switch (bound)
            {
                case ROW_LIMIT -> ", and only the first " + limit //$NON-NLS-1$
                    + " descendant nodes were examined - the rest were never asked, so this is " //$NON-NLS-1$
                    + "NOT a statement that the subtree has no problems; raise limit to widen it"; //$NON-NLS-1$
                // Unreachable from `flatten` today, which has no node budget - and written anyway,
                // because "today's caps" is what the two lists this replaces were built on.
                case NODE_BUDGET -> ", and the walk stopped looking after " //$NON-NLS-1$
                    + MAX_SECTION_WALK_NODES + " nodes, so anything past that point was never " //$NON-NLS-1$
                    + "asked - this is NOT a statement that the subtree has no problems"; //$NON-NLS-1$
                case DEPTH_LIMIT -> ", and the scan turned back at depth " + depth //$NON-NLS-1$
                    + " - nothing deeper was asked, so this is NOT a statement that the subtree " //$NON-NLS-1$
                    + "has no problems; raise depth to widen it"; //$NON-NLS-1$
            };
        }
    }

    /**
     * Depth-first flattening of the child tree, bounded by BOTH the requested depth and the row
     * limit. Bounded on entry so a pathological subtree cannot be materialised before the cap runs.
     * <p>
     * {@link WalkBound#ROW_LIMIT} is raised only when a node was actually DECLINED. Draining the
     * budget is not truncation: a subtree with exactly {@code limit} nodes renders every one of
     * them, and inferring truncation from an exhausted budget would tell the caller to re-run with
     * a higher limit for a page that is already complete. Same shape, and the same reason, as
     * {@code FormStructureReader.renderItems}.
     * <p>
     * It shares {@link WalkBounds} with the section walk, and for the reason stated there: what
     * narrowed the walk is what every "nothing found" sentence downstream has to be guarded by,
     * and the two walks answer that question the same way or they answer it differently.
     *
     * @param node the node to collect and descend from
     * @param depth its depth below the addressed node, counted from 1
     * @param maxDepth the deepest level the caller asked for
     * @param limit the largest number of rows the caller allowed
     * @param flat the collected nodes, in render order
     * @param depths their depths, paired positionally with {@code flat}
     * @param bounds what stopped the walk short, if anything
     */
    static void flatten(ComparisonNode node, int depth, int maxDepth, int limit,
        List<ComparisonNode> flat, List<Integer> depths, WalkBounds bounds)
    {
        if (node == null || bounds.exhausted())
        {
            return;
        }
        if (flat.size() >= limit)
        {
            bounds.stoppedAt(WalkBound.ROW_LIMIT);
            return;
        }
        flat.add(node);
        depths.add(Integer.valueOf(depth));
        if (depth >= maxDepth)
        {
            if (hasWalkableChild(node))
            {
                bounds.stoppedAt(WalkBound.DEPTH_LIMIT);
            }
            return;
        }
        for (ComparisonNode child : childrenOf(node))
        {
            if (bounds.exhausted())
            {
                return;
            }
            flatten(child, depth + 1, maxDepth, limit, flat, depths, bounds);
        }
    }

    /**
     * Direct children of a node, tolerating a null node and a null child list.
     * <p>
     * <b>The platform's own list, not a copy of it.</b> Copying charged the FULL width of every
     * level to a walk that is bounded and, past its first refusal, unwinds without reading another
     * child - a module with 10 001 direct sections and {@code limit=500} paid for all 10 001 twice
     * over before the walk had collected 500. Every caller is a {@code flatten*} that tolerates a
     * null element on entry, which is what the copy was buying.
     *
     * @param node the node to read
     * @return the live child list, or an empty one; elements may be {@code null}
     */
    static List<ComparisonNode> childrenOf(ComparisonNode node)
    {
        if (node == null)
        {
            return Collections.emptyList();
        }
        List<ComparisonNode> children = node.<ComparisonNode> getChildren();
        return children == null ? Collections.emptyList() : children;
    }

    /**
     * Whether a node has a child a walk could actually descend INTO - asked lazily, so a wide
     * level costs one element rather than a copy of the list.
     * <p>
     * "The list is not empty" was the wrong question, and it became wrong the moment
     * {@link #childrenOf(ComparisonNode)} stopped copying: what comes back is the PLATFORM's own
     * list, and its elements may be {@code null}. Every walk here tolerates that by returning on
     * entry, so a node whose only child is {@code null} has nothing below it - yet an emptiness
     * test called the level occupied and recorded {@link WalkBound#DEPTH_LIMIT}. One such flag
     * suppresses the honest {@link ComparisonNodeRenderer#NO_DIFFERENCES} phrase, adds a "raise depth" clause to a walk
     * that had covered everything, and does the same again in the problem section beside it. A
     * bound is the statement that something was NOT looked at, so it may only be raised for a
     * child that is there to look at.
     *
     * @param node the node to read
     * @return {@code true} when at least one child is non-{@code null}
     */
    static boolean hasWalkableChild(ComparisonNode node)
    {
        for (ComparisonNode child : childrenOf(node))
        {
            if (child != null)
            {
                return true;
            }
        }
        return false;
    }
}
