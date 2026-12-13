/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.compare;

import static com.ditrix.edt.mcp.server.utils.compare.ComparisonTreeReport.NONE;

import java.util.List;

import com._1c.g5.v8.dt.compare.model.ComparisonSide;
import com.ditrix.edt.mcp.server.utils.MarkdownUtils;
import com.ditrix.edt.mcp.server.utils.Pagination;
import com.ditrix.edt.mcp.server.utils.compare.ComparisonTreeReport.ScopeSnapshot;

/** Explains the requested and effective comparison scope and its coverage limits. */
final class ComparisonScopeReport
{
    private ComparisonScopeReport()
    {
    }

    private static final String WHOLE_CONFIGURATION = "whole configuration (nothing requested)"; //$NON-NLS-1$

    /**
     * Renders the requested scope and, separately, whatever the engine added to it.
     *
     * @param out the report being assembled
     * @param scope the scope as the tree's own reading saw it, already bounded to what may be
     *     printed (may be {@code null})
     * @param globalScope the session's own answer to whether the run covered everything
     */
    static void appendScope(StringBuilder out, ScopeSnapshot scope, boolean globalScope)
    {
        out.append("\n## Scope\n\n"); //$NON-NLS-1$
        if (scope == null || !scope.isPresent())
        {
            out.append("The comparison reported no scope, so what it covered is unknown.\n"); //$NON-NLS-1$
            return;
        }
        out.append(MarkdownUtils.tableHeader("Side", "Requested", "Added by the engine")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        // ONE bounded reading per side, read TWICE here - by the cell beside it and by the
        // bullet list below - because both describe the same names under the same bound. Nothing
        // in this method orders, copies or counts anything: the prefix, the totals and the
        // reasons all come out of the snapshot, which cut them where the LIVE collections were
        // and while the comparison read was still held. It used to be the other way round - the
        // whole scope copied out, then ordered here, twice per side - so limit=1 over a
        // comparison that pulled in ten thousand dependencies copied and ordered sixty thousand
        // entries to print three lines. See ScopeSnapshot.copyOf for what is bounded, and
        // smallestKeys for what cannot be.
        for (ComparisonSide side : ComparisonSide.values())
        {
            // Two accessors, deliberately never merged: the snapshot keeps the caller's
            // request and the engine's own additions apart, because presenting the second as the
            // first is the lie this report exists to avoid.
            out.append(MarkdownUtils.tableRow(sideName(side),
                describeRequested(scope.requested(side), scope.requestedTotal(side)),
                describeAdded(scope.addedNames(side), scope.addedTotal(side))));
        }

        // Bounded by the SAME limit as the cell above, and by the same count per side, so the
        // bullets explain exactly the names the table listed. Unbounded, this loop printed one
        // line per addition per side while the cell beside it was already truncated: a comparison
        // with plentiful dependencies answers with thousands of lines to a report that was asked
        // for one, which defeats the report's own limit. The truncation is NAMED rather than
        // silent - a list that simply stops reads as the whole of what the engine did.
        StringBuilder reasons = new StringBuilder();
        int shown = 0;
        int total = 0;
        for (ComparisonSide side : ComparisonSide.values())
        {
            // The WHOLE count, carried by the reading rather than derived from what it kept: a
            // bounded report may not know every name, but it must still know how many there were.
            total += scope.addedTotal(side);
            // Already at most 'limit' long, so this loop needs no counter to stop itself. The
            // bound is applied where the live collections are - see ScopeSnapshot.copyOf - which
            // is the only place it saves anything.
            for (String name : scope.addedNames(side))
            {
                shown++;
                // Backticks BY CONSTRUCTION rather than by hand: this line used to write its own
                // pair around the name, which a name carrying a backtick or a line break simply
                // stepped out of - and a bullet that ends early lets what follows it be read as
                // the report's own text. The rendering of a benign name is unchanged, because a
                // one-character fence is what the hand-rolled pair already wrote.
                reasons.append("- ").append(MarkdownUtils.inlineCode(sideName(side))) //$NON-NLS-1$
                    .append(" / ").append(MarkdownUtils.inlineCode(name)).append(" — ") //$NON-NLS-1$ //$NON-NLS-2$
                    .append(joinReasons(scope.reasons(side, name), scope.reasonTotal(side, name)))
                    .append('\n');
            }
        }
        if (reasons.length() > 0)
        {
            out.append("\nWhy the engine added a qualified name of its own") //$NON-NLS-1$
                .append(Pagination.truncationNotice(shown, total))
                .append(":\n\n") //$NON-NLS-1$
                .append(reasons);
        }
        out.append(contentClause(globalScope));
    }

    /**
     * What a SCOPED comparison did not compare, said out loud.
     *
     * <h2>Why the report has to say it</h2>
     * A scope does not narrow the TREE, it narrows what is compared inside it.
     * {@code compare_configurations} turns the platform's {@code mergeObjectsContent} setting on
     * for a scoped run, and {@code MdCompareUtils.isExcludeObjectsContentFeature} then excludes an
     * object's own features from the comparison whenever that object's qualified name is not under
     * an entry of the comparison's scope. Such a node is still matched - it is still reported as
     * added or deleted - and it can land in the table as {@code identical} having been compared
     * without the features that were excluded. That word means "compared, and equal" everywhere
     * else in this report, and there is no way to tell the two apart from the row itself.
     * <p>
     * The clause says that and no more. The exclusion is applied per FEATURE and spares a
     * containment-many collection of {@code MdObject}s, so a row outside the scope is NOT a row
     * nothing was looked at under: what the caveat withdraws from {@code identical} there is the
     * claim that the excluded features were compared, not the whole of the row.
     * <p>
     * Emitted ONLY for a scoped comparison, because it is only true of one: a whole-configuration
     * run has the setting off and compares content everywhere, and printing the caveat there would
     * describe a limit that was not applied.
     * <p>
     * Which of the two it was is READ FROM THE HEADER, not recomputed from the scope object. The
     * scope object is extended by the engine as the run proceeds, so recomputing here answers a
     * question about the scope as it ended up rather than about the setting the launch chose - and
     * the caveat describes that setting.
     *
     * @param globalScope the session's own saved answer: the run covered the whole configuration
     * @return the clause, or an empty string for a whole-configuration comparison
     */
    private static String contentClause(boolean globalScope)
    {
        if (globalScope)
        {
            return ""; //$NON-NLS-1$
        }
        return "\n> **Content was compared INSIDE THE SCOPE ONLY.** For an object in the scope " //$NON-NLS-1$
            + "above, EDT compared its own features - module text, form and template content, " //$NON-NLS-1$
            + "every plain property. Everywhere else those features were EXCLUDED from the " //$NON-NLS-1$
            + "comparison, feature by feature and sparing an object's containment-many " //$NON-NLS-1$
            + "collections of metadata objects: such an object is still matched, so it is still " //$NON-NLS-1$
            + "reported as added or deleted. What `identical` does NOT establish for a node " //$NON-NLS-1$
            + "outside the scope is that the excluded features were compared. Add that object " //$NON-NLS-1$
            + "to `scope`, or omit `scope` entirely, to have its content compared.\n"; //$NON-NLS-1$
    }

    /**
     * The reasons ONE added qualified name carries, bounded by the same limit as the bullet list
     * around it and named when it is cut, for the same reason that list is.
     * <p>
     * The outer limit does not bound this one, and the two are not the same quantity. The engine
     * reports an addition once, with a reason PER requested object that pulled it in, so a common
     * dependency of a large request - one module referenced by a thousand requested objects - is a
     * SINGLE bullet carrying a thousand reasons. The list around it was already cut to the limit
     * while that one line ran past every other section of the report: the report's own limit
     * undone one level further in.
     *
     * @param reasons the reasons kept for the name - already at most the bound's worth, from
     *     {@link ScopeSnapshot#reasons(ComparisonSide, String)}
     * @param total how many reasons the engine gave for it, whether kept or not; passed in rather
     *     than derived from {@code reasons}, which would answer "showing 2 of 2" of a list that
     *     was cut
     * @return the reasons, semicolon separated, carrying the whole count when it was cut
     */
    private static String joinReasons(List<String> reasons, int total)
    {
        if (total == 0)
        {
            return ""; //$NON-NLS-1$
        }
        // ONE span around the joined reasons, and the notice outside it. The reasons are the
        // engine's free text and they are the LAST thing on their bullet, so a line break in one
        // does not merely end a code span - it ends the list item, and the next line is read as a
        // block of the report. Spanning the join rather than each reason keeps the separator
        // inside the value a reader sees, which is what it has always been; the notice stays
        // outside because it is ours, and a reader must be able to see it is not part of the text.
        return MarkdownUtils.inlineCode(String.join("; ", reasons)) //$NON-NLS-1$
            + Pagination.truncationNotice(reasons.size(), total);
    }

    /**
     * @param requested the names kept for the side - already at most the bound's worth
     * @param total how many the caller asked for on that side, whether kept or not
     * @return the cell text, saying so when nothing was requested
     */
    private static String describeRequested(List<String> requested, int total)
    {
        // An empty input scope is not a refusal and not an empty comparison: the platform
        // treats it as "compare everything", so say that rather than printing nothing. Asked of
        // the TOTAL and not of the kept prefix: those agree here, but only the total is a
        // statement about the request rather than about the bound.
        if (total == 0)
        {
            return WHOLE_CONFIGURATION;
        }
        return join(requested, total);
    }

    /**
     * @param prefix the ordered names to print - already at most the bound's worth, from
     *     {@link ScopeSnapshot#addedNames(ComparisonSide)}
     * @param total how many the engine added ON THIS SIDE, whether printed or not; the truncation
     *     notice is the only place the ones NOT printed are still reported, so it is passed in
     *     rather than derived from {@code prefix}
     * @return the cell text
     */
    private static String describeAdded(List<String> prefix, int total)
    {
        if (total == 0)
        {
            return NONE;
        }
        return String.join(", ", prefix) + Pagination.truncationNotice(prefix.size(), total); //$NON-NLS-1$
    }

    /**
     * @param values the values to list - already at most the bound's worth
     * @param total how many there were, whether listed or not; passed in rather than derived from
     *     {@code values}, which would answer "showing 2 of 2" of a list that was cut
     * @return the values, comma separated, with the whole count kept when truncated
     */
    private static String join(List<String> values, int total)
    {
        String text = String.join(", ", values); //$NON-NLS-1$
        return text + Pagination.truncationNotice(values.size(), total);
    }

    /**
     * @param side the comparison side
     * @return its stable lower-case wire name
     */
    private static String sideName(ComparisonSide side)
    {
        if (side == ComparisonSide.MAIN)
        {
            return "main"; //$NON-NLS-1$
        }
        if (side == ComparisonSide.OTHER)
        {
            return "other"; //$NON-NLS-1$
        }
        return "ancestor"; //$NON-NLS-1$
    }
}
