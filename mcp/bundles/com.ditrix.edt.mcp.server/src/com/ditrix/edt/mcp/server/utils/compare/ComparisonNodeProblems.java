/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.compare;

import static com.ditrix.edt.mcp.server.utils.compare.ComparisonNodeLabels.nodeId;
import static com.ditrix.edt.mcp.server.utils.compare.ComparisonNodeRenderer.PLATFORM_TEXT_NOTICE;
import static com.ditrix.edt.mcp.server.utils.compare.ComparisonNodeRenderer.POTENTIAL_HEADING;
import static com.ditrix.edt.mcp.server.utils.compare.ComparisonNodeWalk.childrenOf;
import static com.ditrix.edt.mcp.server.utils.compare.ComparisonNodeWalk.flatten;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

import com._1c.g5.v8.dt.compare.core.PotentialMergeProblemDescription;
import com._1c.g5.v8.dt.compare.model.ComparisonNode;
import com.ditrix.edt.mcp.server.utils.MarkdownUtils;
import com.ditrix.edt.mcp.server.utils.Pagination;
import com.ditrix.edt.mcp.server.utils.compare.ComparisonNodeRenderer.NodeAccess;
import com.ditrix.edt.mcp.server.utils.compare.ComparisonNodeRenderer.Request;
import com.ditrix.edt.mcp.server.utils.compare.ComparisonNodeWalk.WalkBounds;

/** Renders potential merge problems, distinguishing a partial walk from an empty result. */
final class ComparisonNodeProblems
{
    private ComparisonNodeProblems()
    {
    }

    // ==================== Potential problems ====================

    static void appendPotentialProblems(StringBuilder sb, Request request,
        ComparisonNode node, NodeAccess access, boolean finished)
    {
        sb.append(POTENTIAL_HEADING);
        if (access == null)
        {
            sb.append("_(potential problems were not read for this call)_\n\n"); //$NON-NLS-1$
            return;
        }
        sb.append("> POTENTIAL only: the engine reports these BEFORE anything is applied. A ") //$NON-NLS-1$
            .append("definitive blocking / non-blocking verdict is produced only by a merge run, ") //$NON-NLS-1$
            .append("which this read-only toolset never performs.\n\n"); //$NON-NLS-1$

        // flatten() pairs its two output lists positionally and stops on flat.size() >= limit, so it
        // gets its OWN list: seeding it with the addressed node would offset the pairing by one and
        // spend one row of the cap before the first child is even visited. The addressed node is
        // prepended afterwards, because problems recorded on it belong to the report too.
        WalkBounds scopeBounds = new WalkBounds();
        List<ComparisonNode> scope = problemScope(node, request, scopeBounds);
        ProblemRows result = collectProblems(scope, request.limit, access);
        int count = result.count;
        StringBuilder rows = result.rows;
        boolean truncated = result.truncated;
        if (count == 0)
        {
            // "None reported" is a claim about what was LOOKED AT, so it is allowed by the ONE
            // predicate every such claim in this class is allowed by, and by nothing else. This
            // site used to print the phrase unconditionally and merely APPEND the bounds it knew
            // about, which is the same sentence with a footnote: a reader who takes "none
            // reported" at its word has already been told the wrong thing, and the list of
            // footnotes was itself one term short of the bounds that exist.
            if (scopeBounds.complete())
            {
                sb.append("_(none reported").append(notFinishedNote(finished)) //$NON-NLS-1$
                    .append(")_\n\n"); //$NON-NLS-1$
            }
            else
            {
                // Not an absence: a statement about the part that was covered, plus the bound
                // that cut the rest, from the one enumeration.
                sb.append("_(no problem in the part of the subtree this scan covered") //$NON-NLS-1$
                    .append(notFinishedNote(finished))
                    .append(scopeBounds.scopeNotices(request.limit, request.depth))
                    .append(")_\n\n"); //$NON-NLS-1$
            }
            return;
        }
        // The count is a rendered-row count, not a subtree total: collection stops at the cap, so
        // the cap being reached must be SAID, exactly as the child outline says it. A bare capped
        // number read as a total is the same class of lie as "no differences" over an unfinished
        // subtree.
        sb.append("**Potential problems:** ").append(count) //$NON-NLS-1$
            .append(truncated ? Pagination.limitReachedNotice(request.limit) : "") //$NON-NLS-1$
            .append("\n\n"); //$NON-NLS-1$
        // A capped ROW list and a narrowed SCOPE are different caps, and only the first is
        // announced by the notice above. This branch used to ask about the row limit ALONE, so a
        // problem hidden below the requested depth left "Potential problems: 1" reading as a
        // total, and a scan cut by BOTH bounds announced only the second. A non-empty answer is
        // qualified by the same predicate the empty one is, and names every bound through the same
        // enumeration.
        if (!scopeBounds.complete())
        {
            sb.append("> The scan was partial, so this count is for the nodes that were visited " //$NON-NLS-1$
                + "and not for the whole subtree") //$NON-NLS-1$
                .append(scopeBounds.scopeNotices(request.limit, request.depth))
                .append(".\n\n"); //$NON-NLS-1$
        }
        // Attached to the TABLE, not to the section: with no rows there is no platform-authored text
        // to disclaim, and a disclaimer printed on every node render regardless would be noise that
        // stops being read exactly when it starts mattering.
        sb.append("> ").append(PLATFORM_TEXT_NOTICE).append("\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
        sb.append(MarkdownUtils.tableHeader("Node id", "Problem", "Details")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        sb.append(rows).append('\n');
    }

    /**
     * The clause a "nothing found" answer in the problem section carries when the addressed node's
     * own subtree has not been compared yet.
     * <p>
     * The lazy tree is a SECOND narrowing, beside the bounded walk, and it lives here rather than
     * in {@link WalkBounds} because it is not a bound: no walk stopped at it, {@code stoppedAt}
     * was never called, and {@link WalkBounds#complete()} has nothing to say about it. What DID
     * live here - a hand-written list of the bounds - is gone: that list is
     * {@link WalkBounds#scopeNotices(int, int)}, in the one place the bounds are enumerated.
     *
     * @param finished whether the addressed node's own status is {@code Finished}
     * @return the clause, empty when the node is finished
     */
    private static String notFinishedNote(boolean finished)
    {
        return finished ? "" //$NON-NLS-1$
            : ", and this subtree is not finished, so the list is incomplete"; //$NON-NLS-1$
    }

    private static List<ComparisonNode> problemScope(ComparisonNode node, Request request, WalkBounds scopeBounds)
    {
        List<ComparisonNode> descendants = new ArrayList<>();
        List<Integer> depths = new ArrayList<>();
        for (ComparisonNode child : childrenOf(node))
        {
            if (scopeBounds.exhausted())
            {
                break;
            }
            flatten(child, 1, request.depth, request.limit, descendants, depths, scopeBounds);
        }
        List<ComparisonNode> scope = new ArrayList<>(descendants.size() + 1);
        scope.add(node);
        scope.addAll(descendants);

        return scope;
    }

    private record ProblemRows(StringBuilder rows, int count, boolean truncated)
    {
    }

    private static ProblemRows collectProblems(List<ComparisonNode> scope, int limit, NodeAccess access)
    {
        StringBuilder rows = new StringBuilder();
        int count = 0;
        // Truncation is a row that was DECLINED, never a budget that merely ran out: exactly `limit`
        // problems is a complete page. The scan continues past a full budget only until the first
        // real row has to be refused, and `scope` is itself bounded by the same limit, so this
        // cannot walk more than one capped page further.
        boolean truncated = false;
        Iterator<ComparisonNode> candidates = scope.iterator();
        while (!truncated && candidates.hasNext())
        {
            ComparisonNode candidate = candidates.next();
            List<PotentialMergeProblemDescription> problems =
                access.potentialProblems(nodeId(candidate));
            if (problems == null)
            {
                continue;
            }
            for (PotentialMergeProblemDescription problem : problems)
            {
                if (problem != null)
                {
                    if (count >= limit)
                    {
                        truncated = true;
                        break;
                    }
                    rows.append(MarkdownUtils.tableRow(Long.toString(nodeId(candidate)),
                        problem.getShortDescription(), problem.getFullDescription()));
                    count++;
                }
            }
        }
        return new ProblemRows(rows, count, truncated);
    }
}
