/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.compare;

import static com.ditrix.edt.mcp.server.tools.compare.MergeRulesContainer.containerClause;
import static com.ditrix.edt.mcp.server.tools.compare.MergeRulesContainer.otherEntriesClause;
import static com.ditrix.edt.mcp.server.tools.compare.MergeRulesContainer.replacedEntryMetadataClause;
import static com.ditrix.edt.mcp.server.tools.compare.MergeRulesRead.unreachableRuleClause;
import static com.ditrix.edt.mcp.server.tools.compare.MergeRulesTool.KEY_BASED_ON;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import com.ditrix.edt.mcp.server.tools.compare.MergeRuleDecisions.RequestedDecision;
import com.ditrix.edt.mcp.server.tools.compare.MergeRulesTool.MergeRuleAuthority;
import com.ditrix.edt.mcp.server.utils.MarkdownUtils;
import com.ditrix.edt.mcp.server.utils.Pagination;
import com.ditrix.edt.mcp.server.utils.compare.MergeRulesDocument;

/** Reports the decisions written, including decisions carried over from the base file. */
final class MergeRulesReport
{
    private MergeRulesReport()
    {
    }

    /** What a write did to the decisions: how many the starting document held, those requested, how many replaced. */
    record DecisionCounts(int existingDecisions, List<RequestedDecision> requested, int replaced)
    {
    }

    static String renderWrite(Path file, String basedOn, DecisionCounts counts, MergeRulesCheck check,
        MergeRulesDocument document, int limit)
    {
        int existingDecisions = counts.existingDecisions();
        List<RequestedDecision> requested = counts.requested();
        int replaced = counts.replaced();
        Optional<MergeRuleAuthority> comparison = check.comparison();
        boolean validated = check.validated();
        String zipEntryId = check.zipEntryId();
        // The target path through the SAME helper as the read report's source label, and for the
        // same reason: the path is the caller's text, not this server's. A file name may hold a
        // line break on the filesystems this server runs on, and concatenated into a heading that
        // break ends the heading and lets what follows be read as a new block - a second document
        // growing inside the report, indistinguishable from the real one. inlineCode cannot be
        // read as markup at all, so the heading stays one heading whatever the path is spelled
        // with.
        StringBuilder out = new StringBuilder("# Merge rules written: ") //$NON-NLS-1$
            .append(MarkdownUtils.inlineCode(file.toString())).append("\n\n"); //$NON-NLS-1$
        if (validated)
        {
            // "ONE reading" is claimed because it is now true, and it was the missing half of this
            // sentence: the decisions used to be checked one boundary each, against a tree the
            // engine may rebuild in between, so "checked against the comparison" named a state of
            // the comparison that never existed as a whole at any instant.
            out.append("**Validated against comparison `").append(comparison.get().comparisonId()) //$NON-NLS-1$
                .append("`.** Every decision IN THE FILE was checked against the rules its own " //$NON-NLS-1$
                    + "node allows before anything was written - the ones written now and the " //$NON-NLS-1$
                    + "ones carried in from " + KEY_BASED_ON + " alike - and all of them against " //$NON-NLS-1$ //$NON-NLS-2$
                    + "ONE reading of a tree that reported itself FINISHED, so no two of them " //$NON-NLS-1$
                    + "were judged by different states of it. The table below lists " //$NON-NLS-1$
                    + "only what this call requested.\n\n"); //$NON-NLS-1$
        }
        else if (comparison.isPresent())
        {
            // A comparison answered - which is why a zip written here IS addressed - but it could
            // not give a verdict on a single rule. Both facts are stated, because reporting only
            // the first would read as a checked file and reporting only the second would hide
            // where the entry name came from.
            //
            // The address half is claimed only where an address exists. An '.xml' document
            // carries none - which is what the Container line two lines below says about it, and
            // what makes it readable by any comparison - so on that target this branch used to
            // contradict its own report a paragraph later. zipEntryId is exactly the fact
            // "this file got an address", so it is what the sentence branches on.
            out.append("**NOT VALIDATED - comparison `").append(comparison.get().comparisonId()) //$NON-NLS-1$
                .append("` answered, but its tree could not be read.**") //$NON-NLS-1$
                .append(zipEntryId == null
                    ? " Not one rule was checked against it: the literals were checked" //$NON-NLS-1$
                    : " It named this file's entry, and nothing else: the literals were checked") //$NON-NLS-1$
                .append(" against the platform's rule vocabulary, while whether each rule is " //$NON-NLS-1$
                    + "legal for its own node needs a FINISHED tree, which an unfinished one " //$NON-NLS-1$
                    + "cannot substitute for - there a node that has not been compared yet is " //$NON-NLS-1$
                    + "indistinguishable from a node the comparison does not have. Re-run this " //$NON-NLS-1$
                    + "write once get_comparison_node reports the tree finished to have every " //$NON-NLS-1$
                    + "rule checked.\n\n"); //$NON-NLS-1$
        }
        else
        {
            // "without a comparison to check them against" and not "with no comparison running":
            // this branch is also reached when a comparison IS running but none answered for these
            // nodes, and the report may not name a cause it did not observe.
            out.append("**NOT VALIDATED - authored from names, without a comparison to check them " //$NON-NLS-1$
                + "against.** The literals were checked against the platform's rule vocabulary, but " //$NON-NLS-1$
                + "whether each rule is legal for its own node is knowable only from a live " //$NON-NLS-1$
                + "comparison whose tree has FINISHED. Start one with compare_configurations, wait " //$NON-NLS-1$
                + "until get_comparison_node reports its tree finished, and re-run this write to " //$NON-NLS-1$
                + "have every rule checked.\n\n"); //$NON-NLS-1$
        }
        out.append(containerClause(zipEntryId));
        out.append("- Decisions recorded: ").append(requested.size()).append(" (") //$NON-NLS-1$ //$NON-NLS-2$
            .append(requested.size() - replaced).append(" new, ").append(replaced).append(" replaced)\n"); //$NON-NLS-1$ //$NON-NLS-2$
        if (basedOn != null)
        {
            // Presence, not emptiness: a blank 'basedOn' is refused before any of this runs, so by
            // here the two questions have the same answer - and asking the one that matches the
            // refusal keeps them from drifting apart if that refusal is ever narrowed.
            // The same label, through the same helper, for the same reason: 'basedOn' may name a
            // zip, and the label then ends in that archive's ENTRY name. See renderRead.
            out.append("- Based on: ").append(MarkdownUtils.inlineCode(document.source().sourceLabel())) //$NON-NLS-1$
                .append(carriedOverClause(existingDecisions, replaced));
            // Beside it, and only when there is something to say: what the starting archive held
            // that this file does NOT. The same-path rewrite that would have DESTROYED those
            // entries never gets here - it is refused - so reaching this line means the starting
            // archive still has them and the caller is being told the new file is not a copy.
            out.append(otherEntriesClause(document, basedOn));
            out.append(replacedEntryMetadataClause(document));
        }
        out.append("- Decisions in the file now: ").append(document.rules().decisions().size()).append('\n'); //$NON-NLS-1$
        out.append("- Preserved sections this tool does not interpret: ") //$NON-NLS-1$
            .append(document.rules().preservedSectionCount()).append("\n\n"); //$NON-NLS-1$
        // The SAME disclosure the read report makes, for the same reason and against the same
        // counter. A rule at an unreachable node arrives through basedOn and the rewrite carries it
        // through verbatim - so the file this call just wrote holds it - while neither number above
        // covers it: decisions() has no address to return it under, and the preserved-section count
        // measures BLOCKS rather than rules. Reported only by the read half, the write report
        // presented the file as holding exactly the rules it had listed, and the one rule nobody
        // can address stayed invisible to the caller who had just copied it forward.
        int unreachable = document.rules().unreachableRuleCount();
        if (unreachable > 0)
        {
            out.append(unreachableRuleClause(unreachable)).append('\n');
        }
        out.append(MarkdownUtils.tableHeader("#", "Node", "Rule")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        int shown = Math.min(limit, requested.size());
        for (int i = 0; i < shown; i++)
        {
            RequestedDecision decision = requested.get(i);
            out.append(MarkdownUtils.tableRow(String.valueOf(i + 1), renderPath(decision.path), decision.rule));
        }
        if (shown < requested.size())
        {
            out.append('\n').append(Pagination.truncationNotice(shown, requested.size())).append('\n');
        }
        out.append("\n> Launch a comparison with this file to apply the decisions; the merge itself " //$NON-NLS-1$
            + "stays a human action in the comparison window.\n"); //$NON-NLS-1$
        return out.toString();
    }

    /**
     * What became of the decisions the {@code basedOn} document already held.
     *
     * <h2>Why the count is split rather than printed whole</h2>
     * A decision this call writes at a path the starting document already carried OVERWRITES the
     * rule that was there - that is what the {@code replaced} counter one line above counts - so
     * the rule that arrived in the document is not the rule that leaves it. Printing the whole
     * count as "kept" reported a file of ten carried-in decisions, one of them just overwritten,
     * as "1 replaced" and "10 decisions it already held were kept" in the same breath: an audit of
     * what was really carried over cannot be taken from that, because the two numbers describe
     * overlapping sets and the report never says which.
     * <p>
     * <b>Kept means the RULE, not the address.</b> The number below counts the decisions that
     * leave this write carrying the rule they arrived with. A replaced one keeps its address - it
     * is still a decision on that node, and it is still counted in "Decisions in the file now" -
     * but the rule at it is this call's, which is exactly what an audit of the starting document
     * must not be told was preserved. The replaced ones are named on the same line so neither
     * number has to be read as the other's complement.
     *
     * @param existingDecisions how many addressable decisions the starting document held
     * @param replaced how many of them this call wrote over
     * @return the parenthesised clause, newline-terminated
     */
    static String carriedOverClause(int existingDecisions, int replaced)
    {
        if (replaced == 0)
        {
            return " (" + existingDecisions + " decisions it already held were kept)\n"; //$NON-NLS-1$ //$NON-NLS-2$
        }
        return " (of the " + existingDecisions + " decisions it already held, " //$NON-NLS-1$ //$NON-NLS-2$
            + (existingDecisions - replaced) + " kept the rule they arrived with; this call " //$NON-NLS-1$
            + "replaced " + replaced + ")\n"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    static String renderPath(List<String> path)
    {
        return renderFullPath(fullPathOf(path));
    }

    /**
     * @param path the keys below the root
     * @return the full key chain, starting at {@link MergeRulesDocument#ROOT_KEY}
     */
    static List<String> fullPathOf(List<String> path)
    {
        List<String> full = new ArrayList<>();
        full.add(MergeRulesDocument.ROOT_KEY);
        full.addAll(path);
        return full;
    }

    /**
     * @param fullPath a key chain that already starts at {@link MergeRulesDocument#ROOT_KEY}
     * @return the chain as one readable address
     */
    static String renderFullPath(List<String> fullPath)
    {
        return String.join(" / ", fullPath); //$NON-NLS-1$
    }
}
