/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.compare;

import static com.ditrix.edt.mcp.server.tools.compare.MergeRulesReport.renderFullPath;
import static com.ditrix.edt.mcp.server.tools.compare.MergeRulesTool.KEY_BASED_ON;
import static com.ditrix.edt.mcp.server.tools.compare.MergeRulesTool.KEY_COMPARISON_ID;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.compare.MergeRulesTool.RuleSnapshot;
import com.ditrix.edt.mcp.server.utils.compare.MergeRulesDocument.Decision;
import com.ditrix.edt.mcp.server.utils.compare.MergeRulesDocument;

/** Checks the whole document against one live comparison snapshot. */
final class MergeRuleValidation
{
    private MergeRuleValidation()
    {
    }

    /**
     * Checks every decision THE FILE WOULD CARRY against the comparison, stopping at the first one
     * it refuses.
     * <p>
     * The document and not the request, because the report says the rules were checked and the
     * file is what the platform will read. A write started from {@code basedOn} carries decisions
     * this call never sent; validating only the new ones stamped "checked" on a file whose
     * inherited half nobody had looked at, and an inherited rule the comparison does not allow is
     * exactly as inapplicable as a fresh one.
     *
     * <p>
     * It reads ONE snapshot and never the live tree: the snapshot was taken in a single boundary,
     * so the whole document is judged by one state of the comparison. Asking the tree per decision
     * - which is what this used to do - let successive decisions be judged by successive states of
     * a tree the engine rebuilds as it goes, while the report claimed one comparison had checked
     * them all.
     *
     * @param comparisonId the comparison the snapshot was taken from, as refusals name it
     * @param snapshot the one reading every decision is judged by
     * @param document the document as it would be written
     * @param requestedPaths the full key chains this call set, so a refusal can say where the
     *            offending decision came from
     * @return the refusal for the first decision the comparison does not allow, or {@code null}
     *         when the whole document passed
     */
    static String firstRefusedDecision(String comparisonId, RuleSnapshot snapshot,
        MergeRulesDocument document, Set<List<String>> requestedPaths)
    {
        for (Decision decision : document.rules().decisions())
        {
            String refusal = validateAgainstNode(comparisonId, snapshot, decision.path(),
                decision.rule(), !requestedPaths.contains(decision.path()));
            if (refusal != null)
            {
                return refusal;
            }
        }
        return null;
    }

    /**
     * @param comparisonId the comparison the snapshot was taken from
     * @param snapshot the one reading this decision is judged by
     * @param fullPath the key chain, starting at {@link MergeRulesDocument#ROOT_KEY}
     * @param rule the rule literal recorded at that node
     * @param inherited whether the decision came from {@code basedOn} rather than from this call
     * @return the refusal, or {@code null} when the comparison allows the rule
     */
    private static String validateAgainstNode(String comparisonId, RuleSnapshot snapshot,
        List<String> fullPath, String rule, boolean inherited)
    {
        String node = renderFullPath(fullPath);
        String origin = inherited ? originNote(fullPath) : ""; //$NON-NLS-1$
        Optional<List<String>> allowed = snapshot.rulesAt(fullPath);
        if (allowed.isEmpty())
        {
            return ToolResult.error("Node '" + node + "' is not in comparison '" //$NON-NLS-1$ //$NON-NLS-2$
                + comparisonId + "'. A rule on a node the comparison does not have " //$NON-NLS-1$
                + "would never be applied - check the keys with get_comparison_node, or omit " //$NON-NLS-1$
                + KEY_COMPARISON_ID + " to author the file unvalidated." + origin).toJson(); //$NON-NLS-1$
        }
        if (allowed.get().isEmpty())
        {
            // An allowed set that is EMPTY is an answer, not a missing one: the comparison has the
            // node and offers no rule on it. Falling through would print "That node allows: " with
            // nothing after it, which reads as a broken message rather than as the platform's
            // verdict.
            return ToolResult.error("Comparison '" + comparisonId //$NON-NLS-1$
                + "' offers no merge rule on node '" + node //$NON-NLS-1$
                + "': the platform offers a choice only where a node may be merged. Nothing was " //$NON-NLS-1$
                + "written - set the rule on a node that does carry a choice (get_comparison_node " //$NON-NLS-1$
                + "shows the tree), or omit " + KEY_COMPARISON_ID //$NON-NLS-1$
                + " to author the file unvalidated." + origin).toJson(); //$NON-NLS-1$
        }
        if (!allowed.get().contains(rule))
        {
            return ToolResult.error("Rule '" + rule + "' is not allowed for node '" //$NON-NLS-1$ //$NON-NLS-2$
                + node + "' in comparison '" + comparisonId //$NON-NLS-1$
                + "'. That node allows: " + String.join(", ", allowed.get()) //$NON-NLS-1$ //$NON-NLS-2$
                + ". Nothing was written - the whole set is applied only once every decision " //$NON-NLS-1$
                + "passes." + origin).toJson(); //$NON-NLS-1$
        }
        return null;
    }

    /**
     * Says that the offending decision is one this call never sent, so the caller looks in the
     * right file for it.
     *
     * @param fullPath the key chain of the decision
     * @return the sentence to append to the refusal
     */
    private static String originNote(List<String> fullPath)
    {
        return " This decision was NOT sent by this call: it came in from " + KEY_BASED_ON //$NON-NLS-1$
            + " and would have been written to the new file, so it is checked too. Fix it in " //$NON-NLS-1$
            + "the " + KEY_BASED_ON + " file, or send a decision for '" + renderFullPath(fullPath) //$NON-NLS-1$ //$NON-NLS-2$
            + "' that this comparison allows."; //$NON-NLS-1$
    }

    // ==================== helpers ====================

    /**
     * Every address the file WOULD carry, deduplicated and in document order.
     * <p>
     * The whole set travels to the comparison at once, because the point of the batch is that ONE
     * boundary answers for all of them. Duplicates are dropped here rather than in the walk: two
     * decisions at one address are one question, and asking it twice would only widen the window
     * the batch exists to close.
     *
     * @param document the document as it would be written
     * @return the full key chains, each starting at {@link MergeRulesDocument#ROOT_KEY}
     */
    static Set<List<String>> decisionPaths(MergeRulesDocument document)
    {
        Set<List<String>> paths = new LinkedHashSet<>();
        for (Decision decision : document.rules().decisions())
        {
            paths.add(decision.path());
        }
        return paths;
    }
}
