/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.compare;

import static com.ditrix.edt.mcp.server.utils.compare.ComparisonNodeLabels.appendEmptyFinding;
import static com.ditrix.edt.mcp.server.utils.compare.ComparisonNodeLabels.kindOf;
import static com.ditrix.edt.mcp.server.utils.compare.ComparisonNodeLabels.nameOf;
import static com.ditrix.edt.mcp.server.utils.compare.ComparisonNodeLabels.nodeId;
import static com.ditrix.edt.mcp.server.utils.compare.ComparisonNodeLabels.stateOf;
import static com.ditrix.edt.mcp.server.utils.compare.ComparisonNodeRenderer.MAX_SECTION_WALK_NODES;
import static com.ditrix.edt.mcp.server.utils.compare.ComparisonNodeRenderer.dashIfEmpty;
import static com.ditrix.edt.mcp.server.utils.compare.ComparisonNodeWalk.childrenOf;
import static com.ditrix.edt.mcp.server.utils.compare.ComparisonNodeWalk.flatten;
import static com.ditrix.edt.mcp.server.utils.compare.ComparisonNodeWalk.hasWalkableChild;

import java.util.ArrayList;
import java.util.List;

import com._1c.g5.v8.dt.bsl.compare.BslModuleComparisonNode;
import com._1c.g5.v8.dt.bsl.compare.BslModuleSectionComparisonNode;
import com._1c.g5.v8.dt.compare.model.ComparisonNode;
import com._1c.g5.v8.dt.compare.model.ComparisonSide;
import com.ditrix.edt.mcp.server.utils.MarkdownUtils;
import com.ditrix.edt.mcp.server.utils.compare.ComparisonNodeRenderer.Request;
import com.ditrix.edt.mcp.server.utils.compare.ComparisonNodeWalk.WalkBound;
import com.ditrix.edt.mcp.server.utils.compare.ComparisonNodeWalk.WalkBounds;

/** Renders the bounded module sections and child outline. */
final class ComparisonNodeOutline
{
    private ComparisonNodeOutline()
    {
    }

    // ==================== Module sections ====================

    static void appendModuleSections(StringBuilder sb, Request request, ComparisonNode node,
        boolean finished)
    {
        if (!(node instanceof BslModuleComparisonNode))
        {
            return;
        }
        sb.append("## Module sections\n\n"); //$NON-NLS-1$
        // Collected as SECTIONS, which is what this table renders. The generic flattening walks
        // whatever a node's children are and spends the caller's row budget on every one of them,
        // so at depth > 1 a descendant that is not a section - and this table never renders one -
        // took a row away from a section that would have been rendered: the table came back
        // shorter than the limit, and a section that fitted was announced as cut. Everything
        // collected below IS a row, so the budget counts rendered rows and the cap is raised
        // exactly when a row was declined - which is how the child outline and the problem table
        // beside it already work.
        SectionWalk walk = new SectionWalk();
        // Read through childrenOf rather than the module's own narrowly typed accessor, for the
        // same reason the walk below takes a ComparisonNode: that accessor is a bridge into the
        // generic implementation and its list is not filtered by type at runtime.
        for (ComparisonNode child : childrenOf(node))
        {
            if (walk.bounds.exhausted())
            {
                break;
            }
            flattenSections(child, 1, request.depth, request.limit, walk);
        }
        // The phrase is allowed by ONE predicate, and every bound clears it in one place - see
        // WalkBounds. It used to be guarded by a list of the bounds instead, and the list was one
        // short: a module whose sections sit under a node that is not one had them hidden by the
        // DEPTH limit, nothing was collected, no other bound had bitten, and the document answered
        // "no differences in the module sections" over sections it had never looked at.
        if (walk.sections.isEmpty() && walk.bounds.complete())
        {
            appendEmptyFinding(sb, request, finished, "the module sections"); //$NON-NLS-1$
            return;
        }
        // `flattenSections` raises the flag when a section was DECLINED, and until this line
        // nothing read it: the table was cut and looked whole, while the child outline and the
        // problem table beside it both announce the very same cap. A module whose sections were
        // cut is exactly the case where a reader concludes "that procedure is not in the module".
        sb.append("**Sections shown:** ").append(walk.sections.size()) //$NON-NLS-1$
            .append(walk.bounds.notices(request.limit, request.depth))
            .append("\n\n"); //$NON-NLS-1$
        if (walk.sections.isEmpty())
        {
            // Nothing to tabulate, and the line above already says what stopped the walk. A table
            // header over no rows would read as an empty answer rather than as an unfinished one.
            return;
        }
        sb.append(MarkdownUtils.tableHeader("Depth", "Type", "Main", "Other", "Ancestor", "State")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
        for (int i = 0; i < walk.sections.size(); i++)
        {
            BslModuleSectionComparisonNode section = walk.sections.get(i);
            sb.append(MarkdownUtils.tableRow(walk.depths.get(i).toString(),
                sectionType(section), dashIfEmpty(section.getName(ComparisonSide.MAIN)),
                dashIfEmpty(section.getName(ComparisonSide.OTHER)),
                dashIfEmpty(section.getName(ComparisonSide.COMMON_ANCESTOR)),
                stateOf(section, finished)));
        }
        sb.append('\n');
    }

    /**
     * Depth-first walk of the module's subtree, collecting the SECTIONS in it - bounded by the
     * requested depth, by the row limit, and by {@link ComparisonNodeRenderer#MAX_SECTION_WALK_NODES}.
     *
     * <h2>Walked past, not stopped at</h2>
     * The difference from {@link ComparisonNodeWalk#flatten} is what the budget is spent ON. That one collects every
     * child of every kind, because the table it feeds renders every child. This table renders
     * sections, so a descendant that is not one costs no row and cannot raise the cap - but it is
     * still DESCENDED THROUGH, and the parameter is a {@code ComparisonNode} for exactly that
     * reason. Refusing to descend through it dropped every section beneath it out of the table
     * while the walk reported itself COMPLETE, because those sections were never visited: rows
     * vanished, and the document said the page was whole. That is a worse
     * answer than the wrong counter this walk was written to fix.
     * <p>
     * It is reachable rather than theoretical: {@code BslModuleSectionComparisonNodeImpl
     * .getChildren()} is a bridge method delegating straight into
     * {@code TopComparisonNodeImpl.getChildren()}, which answers {@code topChildren} plus
     * {@code containmentChildren} with no filtering by type. The narrow {@code EList} element type
     * on the interface is a generics declaration, and at runtime the list may carry any
     * {@code ComparisonNode}.
     *
     * <h2>The three ways it can stop short, and they say different things</h2>
     * {@link WalkBound#ROW_LIMIT} is raised only when a SECTION was actually DECLINED for want of
     * a row. Draining the row budget exactly is a complete page, and telling a caller to raise the
     * limit for a page that is already whole is a wrong number in the other direction.
     * {@link WalkBound#NODE_BUDGET} is the second: the walk stopped LOOKING, so nothing is known
     * about what lay beyond, and raising the limit would not reveal it.
     * {@link WalkBound#DEPTH_LIMIT} is the third, and it is the one that can bite while nothing at
     * all has been collected - see {@link WalkBounds}.
     *
     * <h2>The first refusal ends the walk</h2>
     * A declined row and an exhausted node budget are both GLOBAL: no later node can be collected
     * either, so everything after them is work whose only possible product is a second warning.
     * That warning was measurably wrong - a module with more direct sections than the limit
     * declined a row and then went on to spend the whole node budget, printing "the section walk
     * stopped after 10 000 nodes" beside it, which tells the caller to lower a depth that had
     * nothing to do with it. {@link WalkBounds#exhausted()} is checked on entry AND in the sibling
     * loops, so the DFS unwinds instead of running to the end of the graph.
     *
     * @param node the node to walk; collected only when it is a section
     * @param depth its depth below the module, counted from 1 - counted per LEVEL, so a node the
     *            table does not render still occupies the level it sits at
     * @param maxDepth the deepest level the caller asked for
     * @param limit the largest number of rows the table may hold
     * @param walk the collected rows and the bounds the walk ran into
     */
    private static void flattenSections(ComparisonNode node, int depth, int maxDepth, int limit,
        SectionWalk walk)
    {
        if (node == null || walk.bounds.exhausted())
        {
            return;
        }
        if (walk.visited >= MAX_SECTION_WALK_NODES)
        {
            walk.bounds.stoppedAt(WalkBound.NODE_BUDGET);
            return;
        }
        walk.visited++;
        if (node instanceof BslModuleSectionComparisonNode)
        {
            if (walk.sections.size() >= limit)
            {
                walk.bounds.stoppedAt(WalkBound.ROW_LIMIT);
                return;
            }
            walk.sections.add((BslModuleSectionComparisonNode)node);
            walk.depths.add(Integer.valueOf(depth));
        }
        descendSections(node, depth, maxDepth, limit, walk);
    }

    private static void descendSections(ComparisonNode node, int depth, int maxDepth, int limit,
        SectionWalk walk)
    {
        if (depth >= maxDepth)
        {
            if (hasWalkableChild(node))
            {
                walk.bounds.stoppedAt(WalkBound.DEPTH_LIMIT);
            }
            return;
        }
        for (ComparisonNode child : childrenOf(node))
        {
            if (walk.bounds.exhausted())
            {
                return;
            }
            flattenSections(child, depth + 1, maxDepth, limit, walk);
        }
    }

    /**
     * What the section walk collected, and the bounds it ran into.
     * <p>
     * One value rather than three out-parameters because the bounds are NOT interchangeable and
     * were becoming easy to conflate: one says a row was refused, one says a region was never
     * examined, one says the walk stopped at the level it was told to - and the table prints a
     * different sentence for each.
     */
    private static final class SectionWalk
    {
        /** The sections to render, in render order. */
        final List<BslModuleSectionComparisonNode> sections = new ArrayList<>();

        /** Their depths, paired positionally with {@link #sections}. */
        final List<Integer> depths = new ArrayList<>();

        /** What stopped the walk short, if anything. */
        final WalkBounds bounds = new WalkBounds();

        /** Nodes visited so far - sections and walked-past nodes alike. */
        int visited;
    }

    private static String sectionType(BslModuleSectionComparisonNode section)
    {
        return section.getSectionType() == null ? "" : section.getSectionType().getName(); //$NON-NLS-1$
    }

    // ==================== Children ====================

    static void appendChildren(StringBuilder sb, Request request, ComparisonNode node,
        boolean finished)
    {
        if (node instanceof BslModuleComparisonNode)
        {
            // Its children ARE the sections, already rendered with their own columns.
            return;
        }
        sb.append("## Children\n\n"); //$NON-NLS-1$
        List<ComparisonNode> flat = new ArrayList<>();
        List<Integer> depths = new ArrayList<>();
        WalkBounds bounds = new WalkBounds();
        for (ComparisonNode child : childrenOf(node))
        {
            if (bounds.exhausted())
            {
                break;
            }
            flatten(child, 1, request.depth, request.limit, flat, depths, bounds);
        }
        // Guarded by the same ONE predicate as the module-section table. Here the phrase happens to
        // be unreachable while a bound is up - the first child is collected before any bound can
        // bite - but that is a property of today's caps, not a promise, and stating the rule once
        // is what keeps the next cap from re-opening the hole it opened there.
        if (flat.isEmpty() && bounds.complete())
        {
            appendEmptyFinding(sb, request, finished, "the child nodes"); //$NON-NLS-1$
            return;
        }
        sb.append("**Children shown:** ").append(flat.size()) //$NON-NLS-1$
            .append(bounds.notices(request.limit, request.depth))
            .append("\n\n"); //$NON-NLS-1$
        if (flat.isEmpty())
        {
            return;
        }
        sb.append(MarkdownUtils.tableHeader("Depth", "Node id", "Kind", "Main", "Other", "Ancestor", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
            "State")); //$NON-NLS-1$
        for (int i = 0; i < flat.size(); i++)
        {
            ComparisonNode child = flat.get(i);
            sb.append(MarkdownUtils.tableRow(depths.get(i).toString(), Long.toString(nodeId(child)),
                kindOf(child), dashIfEmpty(nameOf(child, ComparisonSide.MAIN)),
                dashIfEmpty(nameOf(child, ComparisonSide.OTHER)),
                dashIfEmpty(nameOf(child, ComparisonSide.COMMON_ANCESTOR)),
                stateOf(child, finished)));
        }
        sb.append('\n');
    }
}
