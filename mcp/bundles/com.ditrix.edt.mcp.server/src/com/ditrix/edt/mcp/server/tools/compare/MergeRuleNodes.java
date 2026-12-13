/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.compare;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import com._1c.g5.v8.dt.compare.model.CollectionElementComparisonNode;
import com._1c.g5.v8.dt.compare.model.ComparisonNode;
import com._1c.g5.v8.dt.compare.model.MergeRule;
import com._1c.g5.v8.dt.compare.model.TopComparisonNode;
import com.ditrix.edt.mcp.server.utils.compare.MergeRulesDocument;

/** Matches serialized key paths with comparison nodes in one tree walk. */
final class MergeRuleNodes
{
    private MergeRuleNodes()
    {
    }

    /**
     * Turns what the tree answered about ONE node into the answer the authority contract is
     * written in: {@code null} means "the comparison has no such node", and a list - EMPTY
     * included - means "the comparison has this node, and this is what it offers".
     * <p>
     * <b>The two used to be one.</b> A node that was FOUND but carried no {@code MergeSettings}
     * returned {@code null} as well, which the caller renders as "Node 'x' is not in comparison
     * 'y'" - a statement about the tree that is simply untrue, and one that sends the caller to
     * {@code get_comparison_node} to look for a node it will find sitting right there. The tool
     * already has the right sentence for the observed fact ("offers no merge rule on node 'x':
     * the platform offers a choice only where a node may be merged"), and it was unreachable
     * from the live comparison because both facts arrived as the same missing answer.
     * <p>
     * No settings and settings with an empty rule list are deliberately NOT split further: both
     * are the platform saying this node carries no choice, and
     * {@code ComparisonView.Merge#availableMergeRules} already answers an empty list for either.
     *
     * @param node the node the key chain resolved to, or {@code null} when it resolved to none
     * @param available what the platform offers on that node (empty when it offers nothing)
     * @return the literals, or {@code null} only when there is no such node
     */
    static List<String> allowedRulesOf(ComparisonNode node, List<MergeRule> available)
    {
        if (node == null)
        {
            return null;
        }
        List<String> literals = new ArrayList<>();
        for (MergeRule rule : available)
        {
            if (rule != null)
            {
                literals.add(rule.getLiteral());
            }
        }
        return literals;
    }

    // ==================== key chain -> node ====================

    /**
     * Resolves MANY key chains in ONE walk down from the root, matching each key against the key
     * the PLATFORM would serialize that child under. The two must agree, or a rule validated
     * against one node would be written under a key addressing another.
     *
     * <h2>One walk, and why it is not an optimisation</h2>
     * This used to resolve ONE chain, and the pass called it once per decision - so every decision
     * re-scanned the children of every node on its way down, and each of those descents ran in a
     * read boundary of its own. The boundaries are the defect the batch exists to close; the
     * repeated descents are what would have made keeping them in ONE boundary expensive. Folding
     * the chains into a prefix tree makes the walk visit each node of the requested chains exactly
     * once, so the single boundary is held for less work than the old sequence of boundaries did
     * in total.
     *
     * <h2>Which child a key resolves to</h2>
     * The FIRST child carrying that key, exactly as the one-chain walk did: siblings are scanned in
     * the platform's own order and the first match wins. A key already taken at this level is not
     * matched again by a later sibling, so two children keyed alike cannot both claim one branch.
     * <p>
     * A level is left as soon as every key IT was asked for has been matched. That follows from
     * first-wins and changes no answer - the siblings behind the last match could only carry keys
     * nobody asked for, or keys already taken - it only stops a two-key request from reading a
     * ten-thousand-element collection to the end.
     *
     * @param root the comparison tree's root node
     * @param relativePaths the chains of keys below the root; an EMPTY chain addresses the root
     *            itself
     * @param featureNameOf resolves a node's model feature name, which only the session knows
     * @return the node each chain resolved to; a chain no child carries is ABSENT from the map
     */
    static Map<List<String>, ComparisonNode> findNodes(ComparisonNode root,
        Collection<List<String>> relativePaths, Function<ComparisonNode, String> featureNameOf)
    {
        Map<List<String>, ComparisonNode> found = new HashMap<>();
        if (root == null || relativePaths == null || relativePaths.isEmpty())
        {
            return found;
        }
        PathNode wanted = new PathNode();
        for (List<String> path : relativePaths)
        {
            if (path != null)
            {
                wanted.want(path);
            }
        }
        walk(root, wanted, featureNameOf, found);
        return found;
    }

    /**
     * Descends into the children this level still wants, and records the nodes the chains ending
     * here resolved to.
     *
     * @param node the node reached so far
     * @param wanted the chains still to satisfy below it
     * @param featureNameOf resolves a node's model feature name
     * @param found collects chain to node
     */
    private static void walk(ComparisonNode node, PathNode wanted,
        Function<ComparisonNode, String> featureNameOf, Map<List<String>, ComparisonNode> found)
    {
        if (wanted.chain != null)
        {
            found.put(wanted.chain, node);
        }
        if (wanted.children.isEmpty())
        {
            return;
        }
        Set<String> taken = new HashSet<>();
        for (ComparisonNode child : childrenOf(node))
        {
            if (child == null)
            {
                // The list is the PLATFORM's now, and its elements may be null. The filtering the
                // copy used to do has to happen HERE instead, and it is not cosmetic: this loop
                // does not test its element with instanceof and walk away, it keys it - and
                // serializedKey hands anything it does not recognise to featureNameOf, which asks
                // the live comparison view for the model feature of the node. There is no such
                // question about nothing.
                continue;
            }
            String key = serializedKey(child, featureNameOf);
            PathNode next = key == null ? null : wanted.children.get(key);
            if (next == null || !taken.add(key))
            {
                continue;
            }
            walk(child, next, featureNameOf, found);
            if (taken.size() == wanted.children.size())
            {
                // Every key this level was asked for has now been matched, and 'taken' only ever
                // receives keys that are in 'wanted', so the two sizes meeting means exactly that.
                // Matching is first-wins per key, so a later sibling can carry only a key nobody
                // asked for or one already taken - neither of which can add an answer. WHICH nodes
                // resolve is therefore unchanged; only how many siblings are read to find them.
                // Without this, addressing one common module read every common module in the
                // configuration, and each of those reads goes to the BM store.
                break;
            }
        }
    }

    /**
     * The requested chains folded into a prefix tree, so one walk answers all of them.
     * <p>
     * Depth is bounded by the LONGEST requested chain and not by the comparison, because the walk
     * only descends where a chain still wants a child - a document addresses a handful of levels,
     * whatever the size of the tree beside it.
     */
    private static final class PathNode
    {
        private final Map<String, PathNode> children = new HashMap<>();

        /** The chain that ends here, or {@code null} when nothing was asked for this node. */
        private List<String> chain;

        /**
         * @param path the keys below this node
         */
        void want(List<String> path)
        {
            PathNode current = this;
            for (String key : path)
            {
                current = current.children.computeIfAbsent(key, k -> new PathNode());
            }
            // The chain as the CALLER spelled it, so the answer is keyed by what was asked for.
            current.chain = Collections.unmodifiableList(new ArrayList<>(path));
        }
    }

    /**
     * The key the platform's own path generators write for a node: the three side NAMES for a top
     * object, the position for a collection element, the model feature name otherwise. Measured
     * against {@code TopNodePathGenerator} / {@code ContainmentNodePathGenerator}, not guessed.
     *
     * @param node the node to key
     * @param featureNameOf resolves a node's model feature name
     * @return the key, or {@code null} when the node has none
     */
    static String serializedKey(ComparisonNode node, Function<ComparisonNode, String> featureNameOf)
    {
        if (node instanceof TopComparisonNode)
        {
            TopComparisonNode top = (TopComparisonNode)node;
            return MergeRulesDocument.TopObjectKey.format(nameFromSymlink(top.getMainSymlink()),
                nameFromSymlink(top.getOtherSymlink()),
                nameFromSymlink(top.getCommonAncestorSymlink()));
        }
        if (node instanceof CollectionElementComparisonNode)
        {
            return Integer.toString(((CollectionElementComparisonNode)node).getPositionAfterMerge());
        }
        return featureNameOf.apply(node);
    }

    /**
     * The last segment of a symlink, which is what the platform puts in a top-object key. Computed
     * here rather than taken from a platform label helper: the label helpers branch on
     * {@code Locale.getDefault()}, so their output depends on the machine the server runs on.
     *
     * @param symlink a qualified name, or {@code null} when the side has no such object
     * @return the name, or {@code null}
     */
    private static String nameFromSymlink(String symlink)
    {
        if (symlink == null)
        {
            return null;
        }
        int dot = symlink.lastIndexOf('.');
        return dot < 0 ? symlink : symlink.substring(dot + 1);
    }

    /**
     * Direct children of a node, tolerating a null node and a null child list.
     * <p>
     * <b>The platform's own list, not a copy of it</b> - the third site of the same fix, after
     * {@code ComparisonNodeRenderer.childrenOf} and {@code SupportStateReader.children}. The copy
     * charged the FULL width of every level to a walk that descends only where a requested chain
     * still wants a child and now stops as soon as the level has nothing left to give: addressing
     * one common module used to duplicate every common module in the configuration first, and
     * these are BM-backed nodes, so each element is a store read rather than an array slot.
     * <p>
     * What the copy also did was drop nulls, and {@link #walk} does that itself now - it must,
     * because unlike the other two sites its loop KEYS every element instead of testing it with
     * {@code instanceof}.
     *
     * @param node the node to read
     * @return the live child list, or an empty one; elements may be {@code null}
     */
    private static List<ComparisonNode> childrenOf(ComparisonNode node)
    {
        if (node == null)
        {
            return Collections.emptyList();
        }
        List<ComparisonNode> children = node.<ComparisonNode> getChildren();
        return children == null ? Collections.emptyList() : children;
    }
}
