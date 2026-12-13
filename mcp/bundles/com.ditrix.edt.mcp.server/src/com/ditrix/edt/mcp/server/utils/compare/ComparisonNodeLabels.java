/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.compare;

import static com.ditrix.edt.mcp.server.utils.compare.ComparisonNodeRenderer.CONTENT_MAY_BE_EXCLUDED;
import static com.ditrix.edt.mcp.server.utils.compare.ComparisonNodeRenderer.NODE_SUFFIX;
import static com.ditrix.edt.mcp.server.utils.compare.ComparisonNodeRenderer.NOT_DETERMINED;
import static com.ditrix.edt.mcp.server.utils.compare.ComparisonNodeRenderer.NO_DIFFERENCES;
import static com.ditrix.edt.mcp.server.utils.compare.ComparisonNodeRenderer.label;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.compare.model.ComparisonNode;
import com._1c.g5.v8.dt.compare.model.ComparisonSide;
import com._1c.g5.v8.dt.compare.model.IComparedObjects;
import com._1c.g5.v8.dt.compare.model.SymlinkComparisonNode;
import com.ditrix.edt.mcp.server.utils.compare.ComparisonNodeRenderer.ContentCoverage;
import com.ditrix.edt.mcp.server.utils.compare.ComparisonNodeRenderer.Request;

/** Reads shared identifiers, side names and states from the matched comparison nodes. */
final class ComparisonNodeLabels
{
    private ComparisonNodeLabels()
    {
    }

    static long nodeId(ComparisonNode node)
    {
        return node == null ? 0L : node.bmGetId();
    }

    /**
     * The per-side symlink of a node that has one. A node without a symlink (a feature / collection
     * node) legitimately has none, and gets an empty string rather than an invented name.
     */
    static String symlinkOf(ComparisonNode node, ComparisonSide side)
    {
        if (node instanceof SymlinkComparisonNode)
        {
            String symlink = ((SymlinkComparisonNode)node).getSymlink(side);
            return symlink == null ? "" : symlink; //$NON-NLS-1$
        }
        return ""; //$NON-NLS-1$
    }

    /** The last segment of a node's per-side symlink - a deterministic, locale-free short name. */
    static String nameOf(ComparisonNode node, ComparisonSide side)
    {
        String symlink = symlinkOf(node, side);
        int dot = symlink.lastIndexOf('.');
        return dot >= 0 && dot < symlink.length() - 1 ? symlink.substring(dot + 1) : symlink;
    }

    /**
     * The node's structural kind, derived from its EClass name with the {@code ComparisonNode}
     * suffix removed - e.g. {@code ChildMdObjectComparisonNode} renders as "Child md object".
     */
    static String kindOf(ComparisonNode node)
    {
        if (node == null)
        {
            return ""; //$NON-NLS-1$
        }
        String name = node.eClass() == null ? node.getClass().getSimpleName() : node.eClass().getName();
        if (name == null || name.isEmpty())
        {
            return ""; //$NON-NLS-1$
        }
        if (name.endsWith(NODE_SUFFIX) && name.length() > NODE_SUFFIX.length())
        {
            name = name.substring(0, name.length() - NODE_SUFFIX.length());
        }
        return label(name);
    }

    /**
     * The sentence a table of ENGINE-BUILT rows prints when it found none, guarded by every reason
     * the emptiness might not mean agreement.
     * <p>
     * Two guards, and they are separate facts about separate mechanisms. An UNFINISHED subtree has
     * no rows because the lazy engine has not built them yet. In a SCOPED run a subtree can have
     * no rows because the engine excluded the object's own features one at a time and built no
     * child for the ones it dropped. The first is a fact about this node; the second is a fact
     * about the RUN, and it is worded as one, because which objects were excluded is not readable
     * from the tree (see {@link ContentCoverage}). Both make {@link ComparisonNodeRenderer#NO_DIFFERENCES} a claim
     * nothing observed - which is the whole of what either guard says, neither going on to state
     * what was looked at instead - and only the tables the ENGINE fills are guarded this way: the
     * property table is this server's own read and is left to say what it actually found.
     *
     * @param sb the document being assembled
     * @param request the call description, carrying the run's coverage
     * @param finished whether the subtree has been compared
     * @param where the table's own subject, as it reads inside the sentence
     */
    static void appendEmptyFinding(StringBuilder sb, Request request, boolean finished,
        String where)
    {
        if (!finished)
        {
            sb.append('_').append(NOT_DETERMINED).append(" in ").append(where).append("._\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
            return;
        }
        if (request.coverage == ContentCoverage.SCOPED_RUN)
        {
            sb.append("_No finding in ").append(where).append(" - ") //$NON-NLS-1$ //$NON-NLS-2$
                .append(CONTENT_MAY_BE_EXCLUDED).append("._\n\n"); //$NON-NLS-1$
            return;
        }
        sb.append('_').append(NO_DIFFERENCES).append(" in ").append(where).append("._\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * The node's difference state, decoded by {@link ComparisonNodeState} and by nothing here.
     * <p>
     * This method used to decide it, and it decided it from MAIN-vs-OTHER alone: a node both sides
     * had edited the SAME way away from the common ancestor answered {@code hasChangedMainOther()}
     * with false and fell through to {@link ComparisonNodeRenderer#NO_DIFFERENCES}, while the report the caller reached
     * this document FROM called the very same node "changed on both sides". One decision, rendered
     * by both views, is what stops that from coming back - see {@link ComparisonNodeState}.
     *
     * @param node the node, may be {@code null}
     * @param finished whether the addressed node's subtree has been compared
     * @return the state's wire text, or {@code ""} for a {@code null} node
     */
    static String stateOf(ComparisonNode node, boolean finished)
    {
        if (node == null)
        {
            return ""; //$NON-NLS-1$
        }
        return ComparisonNodeState.decode(node, finished).label();
    }

    static EObject asEObject(IComparedObjects<?> objects, ComparisonSide side)
    {
        if (objects == null)
        {
            return null;
        }
        Object value = objects.getComparedObject(side);
        return value instanceof EObject ? (EObject)value : null;
    }
}
