/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.compare;

import static com.ditrix.edt.mcp.server.tools.compare.MergeRulesTool.MODE_READ;

import java.util.List;

import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.compare.MergeRuleDecisions.RequestedDecision;
import com.ditrix.edt.mcp.server.utils.compare.MergeRulesDocument;

/** Validates object keys and disambiguates absent sides. */
final class MergeRulePaths
{
    private MergeRulePaths()
    {
    }

    static String validatePath(List<String> path, int position)
    {
        if (path.size() > MergeRulesDocument.MAX_AUTHORABLE_DEPTH)
        {
            return ToolResult.error("Decision #" + position + " addresses a node " + path.size() //$NON-NLS-1$ //$NON-NLS-2$
                + " levels below the root; this tool authors at most " //$NON-NLS-1$
                + MergeRulesDocument.MAX_AUTHORABLE_DEPTH
                + " (the whole configuration, a collection, or one object). Below the object the " //$NON-NLS-1$
                + "platform keys nodes by a computed POSITION that shifts as soon as another rule " //$NON-NLS-1$
                + "changes, so a rule written there would land on whatever ends up at that " //$NON-NLS-1$
                + "position. Set the rule on the object and refine it in the comparison window.") //$NON-NLS-1$
                .toJson();
        }
        for (int i = 0; i < path.size(); i++)
        {
            String key = path.get(i);
            if (MergeRulesDocument.Keys.isPositionKey(key))
            {
                return ToolResult.error("Decision #" + position + " uses the key '" + key //$NON-NLS-1$ //$NON-NLS-2$
                    + "', which is a computed POSITION, not a name. Positions shift when other " //$NON-NLS-1$
                    + "rules change, so they are reported but never authored - address the " //$NON-NLS-1$
                    + "collection or the object by name instead.").toJson(); //$NON-NLS-1$
            }
            String emptySide = emptyTopObjectSideRefusal(key, position);
            if (emptySide != null)
            {
                return emptySide;
            }
            boolean topObjectLevel = i == MergeRulesDocument.MAX_AUTHORABLE_DEPTH - 1;
            if (topObjectLevel && !MergeRulesDocument.Keys.isTopObjectKey(key))
            {
                return ToolResult.error("Decision #" + position + ": '" + key + "' addresses an object, " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + "so it needs the object's name on all three sides - '" + key + ":" + key + ":" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + key + "' when the name is the same everywhere, '" + key //$NON-NLS-1$
                    + ":NONE:NONE' when only the main side has it, and three different names when " //$NON-NLS-1$
                    + "it was renamed. Read an existing rules file with mode 'read' to see the " //$NON-NLS-1$
                    + "exact keys.").toJson(); //$NON-NLS-1$
            }
            if (!topObjectLevel && MergeRulesDocument.Keys.hasTopObjectKeyShape(key))
            {
                return ToolResult.error("Decision #" + position + ": '" + key + "' is an object key " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + "(three names) at the collection level. A collection is keyed by the model " //$NON-NLS-1$
                    + "feature name alone, e.g. ['commonModules','" + key + "'].").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        return null;
    }

    /**
     * Refuses a key that is SHAPED like a top-object key but leaves one of its three sides empty.
     * <p>
     * <b>Two colons are not proof of the shape.</b> {@code A::A} carries exactly two separators, so
     * the shape test passed it, and the middle component is not a name and not the platform's
     * {@code NONE} either - it is nothing. EDT matches these keys by string equality, so a decision
     * recorded under one matches no node in any comparison: reported as written, never applicable.
     * That is the failure mode this tool refuses everywhere else, and without a live comparison to
     * consult it is the only place the key can be caught at all.
     * <p>
     * Asked of EVERY level, not just the object level, so that the collection level keeps refusing
     * a three-part key rather than quietly recording one as a collection name.
     *
     * @param key one key of the chain, exactly as the caller sent it
     * @param position the decision's position, for the message
     * @return the refusal, or {@code null} when the key is not a malformed top-object key
     */
    private static String emptyTopObjectSideRefusal(String key, int position)
    {
        List<String> empty = MergeRulesDocument.Keys.emptyTopObjectKeySides(key);
        if (empty.isEmpty())
        {
            return null;
        }
        String sides = empty.size() == 1 ? "the " + empty.get(0) + " side is" //$NON-NLS-1$ //$NON-NLS-2$
            : "the " + String.join(" and ", empty) + " sides are"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        return ToolResult.error("Decision #" + position + ": '" + key + "' has the three parts of " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + "an object key, but " + sides + " empty. Nothing was written. Every part must NAME " //$NON-NLS-1$ //$NON-NLS-2$
            + "something: the object's name on that side, or the literal " //$NON-NLS-1$
            + MergeRulesDocument.SIDE_ABSENT + " when the object does not exist there. An empty " //$NON-NLS-1$
            + "part matches no node in any comparison, so the decision would be recorded and " //$NON-NLS-1$
            + "never applied. Send 'A:A:A' when the name is the same everywhere, 'A:" //$NON-NLS-1$
            + MergeRulesDocument.SIDE_ABSENT + ":" + MergeRulesDocument.SIDE_ABSENT //$NON-NLS-1$ //$NON-NLS-2$
            + "' when only the main side has it.").toJson(); //$NON-NLS-1$
    }

    /**
     * Refuses a key that spells the platform's {@code NONE} on all three sides, and ONLY when
     * nothing was in a position to resolve what it spells.
     *
     * <h2>Why this is not decided next to {@link #emptyTopObjectSideRefusal(String, int)}</h2>
     * That refusal is certain: a component that is empty is not a name and not the absence marker
     * either, so no comparison anywhere has a node for it. This one is NOT. {@code NONE} is how
     * the platform spells "this side has no such object" AND a legal 1C name - the platform's own
     * identifier predicate has no keyword list - so {@code NONE:NONE:NONE} reads two ways: an
     * object present on no side, which no comparison has a node for, or an object called
     * {@code NONE} on all three, which is an ordinary node that a comparison resolves by the same
     * string equality as any other. It used to be refused unconditionally, next to the empty-side
     * check, stating the first reading as fact - so a decision about a real node was rejected for
     * naming no object, while the running comparison would have found it.
     * <p>
     * <b>So the key is put to the comparison, and this is what happens when there is none.</b>
     * A validated write has already asked: {@code firstRefusedDecision} looks every decision up in
     * the snapshot and refuses the ones the comparison does not have, this key included and with a
     * message that says which node was missing. Unvalidated, nothing can tell the readings apart,
     * and the refusal says exactly that instead of picking one.
     *
     * <p>
     * <b>It is only ever reached with no comparison NAMED - which is not the same as none having
     * ANSWERED.</b> A call that names one and cannot be validated has already been refused above,
     * so {@code idGiven} is false by the time this runs; but with no id this tool still resolves
     * whichever comparison is RUNNING, and that one may have answered with a tree it could not
     * read. The two states get different sentences, because the way out differs: start a
     * comparison, against wait for the one already there. Told to "pass comparisonId" in the
     * second state, the caller lands on the unreadable-tree refusal above - advice that resolves
     * nothing.
     *
     * @param key one key of the chain, exactly as the caller sent it
     * @param position the decision's position, for the message
     * @param comparisonAnswered whether a comparison answered at all, though without a readable
     *            tree - the difference between "start one" and "wait for this one"
     * @return the refusal, or {@code null} when the key is not spelled that way
     */
    static String unresolvedAbsentSpellingRefusal(String key, int position,
        boolean comparisonAnswered)
    {
        if (!MergeRulesDocument.Keys.spellsSideAbsentOnEveryTopObjectKeySide(key))
        {
            return null;
        }
        return ToolResult.error("Decision #" + position + ": '" + key + "' spells " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + MergeRulesDocument.SIDE_ABSENT + " on every side, and nothing here can tell what " //$NON-NLS-1$
            + "that means. Nothing was written. '" + MergeRulesDocument.SIDE_ABSENT //$NON-NLS-1$
            + "' is the platform's marker for 'the object does not exist on this side', and it " //$NON-NLS-1$
            + "is also a legal 1C name, so EACH of the three parts reads both ways on its own: " //$NON-NLS-1$
            + "this key addresses an ordinary node as soon as ANY side holds an object NAMED '" //$NON-NLS-1$
            + MergeRulesDocument.SIDE_ABSENT + "', and addresses nothing only if every side is " //$NON-NLS-1$
            + "truly absent - which no comparison has a node for, so the decision would be " //$NON-NLS-1$
            + "recorded and never applied. Only a comparison can say which: " //$NON-NLS-1$
            + (comparisonAnswered
                ? "the running comparison answered here, but its tree could not be read, so " //$NON-NLS-1$
                    + "nothing could look the key up. get_comparison_node says whether that " //$NON-NLS-1$
                    + "tree is still building; re-send this write once it has finished" //$NON-NLS-1$
                : "no comparison answered at all - start one with compare_configurations and " //$NON-NLS-1$
                    + "re-send this write, and the key is looked up instead of guessed at here") //$NON-NLS-1$
            + ". If you meant an object with a name, spell the name: 'A:A:A' when it is the same " //$NON-NLS-1$
            + "everywhere, 'A:" + MergeRulesDocument.SIDE_ABSENT + ":" //$NON-NLS-1$ //$NON-NLS-2$
            + MergeRulesDocument.SIDE_ABSENT + "' when only the main side has it. Read an existing " //$NON-NLS-1$
            + "rules file with mode '" + MODE_READ + "' to see the exact keys.").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * The first decision THIS CALL sent whose key spells {@code NONE} on every side, when no
     * comparison was in a position to resolve it.
     * <p>
     * Asked of every key of the chain, though in practice only the object level reaches it: a
     * three-part key at the COLLECTION level is refused during the parse by the shape rule, and
     * that refusal is certain where this one is not. The loop stays general so the question does
     * not depend on which level the shape rule happens to police.
     * <p>
     * Only the keys this call sent, matching where the check used to live (the parse of the
     * request). A key inherited through {@code basedOn} is already in a file somebody wrote, and
     * this tool does not refuse to rewrite what it can read.
     *
     * @param requested the decisions this call sent, in the order they arrived
     * @param comparisonAnswered whether a comparison answered without a readable tree
     * @return the refusal, or {@code null} when no requested key is spelled that way
     */
    static String unresolvedAbsentSpellingRefusal(List<RequestedDecision> requested,
        boolean comparisonAnswered)
    {
        for (int i = 0; i < requested.size(); i++)
        {
            for (String key : requested.get(i).path)
            {
                String refusal = unresolvedAbsentSpellingRefusal(key, i + 1, comparisonAnswered);
                if (refusal != null)
                {
                    return refusal;
                }
            }
        }
        return null;
    }
}
