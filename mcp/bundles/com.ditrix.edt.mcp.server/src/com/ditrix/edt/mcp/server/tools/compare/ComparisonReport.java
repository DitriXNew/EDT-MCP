/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.compare;

import static com.ditrix.edt.mcp.server.tools.compare.CompareConfigurationsTool.MAX_UNREADABLE_TICKS;
import static com.ditrix.edt.mcp.server.tools.compare.ComparisonErrors.messageOf;
import static com.ditrix.edt.mcp.server.tools.compare.ComparisonErrors.unreadableTreeMessage;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;

import com._1c.g5.v8.dt.compare.core.ComparisonProcessHandle;
import com._1c.g5.v8.dt.compare.model.ComparisonNode;
import com._1c.g5.v8.dt.compare.model.ComparisonNodeStatus;
import com._1c.g5.v8.dt.compare.model.TopComparisonNode;
import com.ditrix.edt.mcp.server.tools.compare.CompareConfigurationsTool.ComparisonException;
import com.ditrix.edt.mcp.server.tools.compare.CompareConfigurationsTool.LaunchRequest;
import com.ditrix.edt.mcp.server.utils.compare.ComparisonEngine;
import com.ditrix.edt.mcp.server.utils.compare.ComparisonFailures;
import com.ditrix.edt.mcp.server.utils.compare.ComparisonTreeReport;
import com.ditrix.edt.mcp.server.utils.compare.ComparisonView;
import com.ditrix.edt.mcp.server.utils.compare.PlatformAnswer;

/** Reads the finished comparison tree inside its own transaction and renders the report. */
final class ComparisonReport
{
    private ComparisonReport()
    {
    }

    /**
     * Names a revision the way a report has to: what the caller asked for, and what it resolved
     * to.
     *
     * <h2>Why the resolved id is not optional</h2>
     * A revision may be written as a MOVING expression - a branch, a tag, {@code HEAD},
     * {@code @{u}} - and the comparison is not run against the expression. It is run against the
     * commit the expression named at the instant it was resolved, which is what the git data
     * source descriptors are handed. A report that echoed only the expression described a
     * comparison of {@code vendor/2.5.14} against a working tree, and a day later the same words
     * name a different commit: the report cannot be reproduced, and it cannot be checked against
     * the state it was actually taken from. Naming the commit beside the expression is what makes
     * it an account of a run rather than of a request.
     *
     * <h2>The FULL id, not an abbreviation</h2>
     * The whole point is that the report stays checkable, and an abbreviation is a second
     * identifier that can turn ambiguous as the repository grows - the same class of failure as
     * the branch name it exists to pin down. It costs one table cell, so it is written out.
     *
     * @param requested the revision exactly as the caller wrote it
     * @param commitId the full commit id it resolved to, or {@code null} when nothing was resolved
     * @return {@code "<requested> (<commitId>)"}; the bare {@code requested} when nothing was
     *         resolved, and the bare id when the caller already named the commit itself, because
     *         printing it twice states nothing the first printing did not
     */
    static String revisionLabel(String requested, String commitId)
    {
        if (commitId == null || commitId.isBlank())
        {
            return requested;
        }
        if (commitId.equalsIgnoreCase(requested))
        {
            return commitId;
        }
        return requested + " (" + commitId + ')'; //$NON-NLS-1$
    }

    /**
     * Builds the report header from the request, naming both revisions as
     * {@link #revisionLabel} does.
     * <p>
     * The one place a header is built, so the resolved commits cannot reach the report through one
     * caller and be dropped by another.
     *
     * @param comparisonId this plugin's id for the comparison
     * @param request the request, carrying both the expressions and what they resolved to
     * @param state the comparison's own reported state, read in the same boundary that read the
     *     tree it describes - see {@link ComparisonReport#walkAndDescribeState}
     * @param globalScope the SESSION's own answer to whether this run covered the whole
     *     configuration, read off the live session rather than recomputed from the scope object -
     *     the engine extends that object while the run proceeds, and the report describes the
     *     setting the launch chose, not the scope the run ended up with
     * @return the header
     */
    static ComparisonTreeReport.Header headerFor(String comparisonId, LaunchRequest request,
        String state, boolean globalScope)
    {
        return new ComparisonTreeReport.Header(comparisonId, request.getProjectName(),
            request.otherRevisionLabel(), request.ancestorRevisionLabel(), state, globalScope);
    }

    /**
     * Everything the terminal report rests on, read inside ONE comparison boundary.
     *
     * <h2>Why this is a type and not three local variables</h2>
     * The report is one picture of one comparison, and the comparison does not stand still:
     * the engine keeps walking, and it EXTENDS the handle's scope object IN PLACE as it pulls
     * dependencies in. So every reading the report states has to be taken beside the rows it
     * describes - and "taken beside the rows" is only enforceable if there is no way to hand
     * the renderer a value that was not. The constructor is private and
     * {@link #take(ComparisonView, ComparisonTreeReport.Collector)} is the only way to build
     * one, so reintroducing a late read means changing this type rather than moving one call.
     * <p>
     * That is the defect this closes, and it was live: the rows were collected inside
     * {@code engine.read}, while the scope table was rendered from
     * {@code handle.getFullScope()} afterwards - so the table could list objects, and reasons,
     * that the engine added AFTER the rows had been collected, with both presented as one
     * reading. The same family as the state the poll used to carry over: an answer assembled
     * from more than one observation while the output claims it is one.
     */
    static final class TreeReading
    {
        private final String state;

        private final boolean globalScope;

        private final ComparisonTreeReport.ScopeSnapshot scope;

        private TreeReading(String state, boolean globalScope,
            ComparisonTreeReport.ScopeSnapshot scope)
        {
            this.state = state;
            this.globalScope = globalScope;
            this.scope = scope;
        }

        /**
         * Takes the whole reading. Call ONLY from inside
         * {@code ComparisonEngine.inspection().read(view, ...)}: the walk needs that boundary for the BM
         * objects it touches, and the scope copy needs it for the reason this class exists.
         *
         * @param view the leased comparison
         * @param collector the report being accumulated
         * @return the reading
         */
        static TreeReading take(ComparisonView view,
            ComparisonTreeReport.Collector collector)
        {
            String state = walkAndDescribeState(view, collector);
            // The SESSION's own answer, computed once in its constructor and kept there. The
            // scope object cannot answer this: the engine extends it as it pulls dependencies
            // in, so deriving it from the scope would call a whole-configuration run scoped
            // the moment one name had been added.
            boolean global = view.isGlobalScope();
            // Dereferenced with NO null guard on the view's handle, deliberately. A view is
            // only ever built around one, so a missing handle is a broken view - and folding
            // that into ScopeSnapshot.copyOf(null) would print "the comparison reported no
            // scope", which is a claim about the HANDLE'S ANSWER made where there was no
            // handle to answer. Left to throw, it lands in the caller's "reading the
            // comparison tree" failure, which says only what was observed. The one thing
            // this may report as "no scope" is a real handle that carried none.
            // Bounded by the COLLECTOR's clamped limit and not by the raw request: the
            // scope section and the row table beside it must be cut by one number.
            return new TreeReading(state, global, ComparisonTreeReport.ScopeSnapshot
                .copyOf(view.handle().getFullScope(), collector.limit()));
        }

        /** @return the comparison's state, as the boundary that walked the tree saw it */
        String state()
        {
            return state;
        }

        /** @return the session's own answer to "did this run cover the whole configuration" */
        boolean isGlobalScope()
        {
            return globalScope;
        }

        /** @return the scope, copied in the boundary that collected the rows */
        ComparisonTreeReport.ScopeSnapshot scope()
        {
            return scope;
        }
    }

    /**
     * Walks one leased comparison tree and renders it.
     *
     * @param engine the read-only facade
     * @param handle the leased comparison's handle
     * @param comparisonId this plugin's id for it
     * @param request the request, for the page size and the filter
     * @param retryIntervalMs how long to wait between two attempts at an unreadable view
     * @return the rendered Markdown report
     * @throws ComparisonException when the tree could not be read
     */
    static String renderTree(ComparisonEngine engine, ComparisonProcessHandle handle,
        String comparisonId, LaunchRequest request, long retryIntervalMs)
        throws ComparisonException
    {
        ComparisonTreeReport.Collector collector = new ComparisonTreeReport.Collector(
            request.getLimit(), request.isChangedOnly());
        // Deliberately without an initialiser: the compiler then refuses a path that renders
        // the report without having read the session's answers, instead of quietly rendering
        // the scoped caveat - or the state, or the scope - on a default nobody observed.
        TreeReading reading;
        try
        {
            PlatformAnswer<ComparisonView> answer =
                readableView(engine, handle, retryIntervalMs);
            String unreadable = unreadableTreeMessage(answer, comparisonId);
            if (unreadable != null)
            {
                throw new ComparisonException(unreadable);
            }
            ComparisonView view = answer.orElse(null);
            // Read through the comparison's OWN transaction: the nodes are objects of the
            // comparison's private BM store, and BmTransactions.read(project, ...) would open
            // a transaction on a different store entirely (CLAUDE.md don't #1).
            reading = engine.inspection().read(view, "Read comparison tree", //$NON-NLS-1$
                (transaction, monitor) -> TreeReading.take(view, collector));
        }
        catch (RuntimeException e)
        {
            throw new ComparisonException(
                messageOf(ComparisonFailures.failed("reading the comparison tree", e)), e); //$NON-NLS-1$
        }
        // Nothing below this line asks the live comparison anything. The header's two facts
        // and the scope table all come out of the one reading above, so the report is one
        // picture of one instant rather than a composite of the instants it happened to be
        // assembled at.
        return ComparisonTreeReport.render(
            headerFor(comparisonId, request, reading.state(), reading.isGlobalScope()),
            reading.scope(), collector);
    }

    /**
     * The comparison's view, waiting out a service gap on the SAME budget the poll spends.
     *
     * <h2>Why the terminal read gets to wait at all</h2>
     * Everything the poll rides out on
     * {@link CompareConfigurationsTool#MAX_UNREADABLE_TICKS} applies here unchanged: a
     * service that could not be asked has observed nothing about the comparison, so one
     * such reading must not end it. The difference is only WHEN it is taken - the poll's last
     * tick said FINISHED, and this read follows it - and that makes the stakes higher rather
     * than lower: there is no next tick to correct a wrong answer, and the tree this gives up
     * on is a completed one nothing will produce again.
     * <p>
     * So the budget is reused rather than restated.
     * {@link CompareConfigurationsTool#MAX_UNREADABLE_TICKS} attempts spaced
     * {@code retryIntervalMs} apart is the same three seconds, spent in the same
     * place: on the background job. It cannot lengthen the caller's own call, which
     * {@code BackgroundJobPolling.await} bounds by {@code waitSeconds} whatever the job is
     * doing, and three seconds against the job's own two-hour budget is what the poll already
     * spends on one unreadable run.
     * <p>
     * Only "could not ask" is retried. An ANSWERED absence - EDT saying it no longer knows
     * this handle - is a fact about the comparison and is returned at once, because waiting
     * on a verdict only delays it. The fork itself is not made here: this returns the
     * platform's answer and {@code unreadableTreeMessage} decides, so there is one place
     * that tells the three apart.
     *
     * @param engine the attached facade
     * @param handle the leased comparison's handle
     * @param retryIntervalMs how long to wait between two attempts
     * @return the platform's answer - a view, an answered absence, or an unavailability that
     *     outlasted the budget
     */
    private static PlatformAnswer<ComparisonView> readableView(ComparisonEngine engine,
        ComparisonProcessHandle handle, long retryIntervalMs)
    {
        PlatformAnswer<ComparisonView> answer = engine.view(handle);
        for (int attempt = 1; attempt < MAX_UNREADABLE_TICKS && answer.isUnavailable();
            attempt++)
        {
            try
            {
                Thread.sleep(retryIntervalMs);
            }
            catch (InterruptedException e)
            {
                // Somebody is ending this job. The flag is restored and the LAST answer is
                // returned rather than a fresh one: an interrupted wait has not made the
                // service any more reachable, and re-asking after it would spend the caller's
                // cancellation on one more platform call.
                Thread.currentThread().interrupt();
                return answer;
            }
            answer = engine.view(handle);
        }
        return answer;
    }

    /**
     * Walks the tree and reads HOW FAR IT HAD GOT, both inside the one boundary, and answers
     * what the report may call the run.
     *
     * <h2>Why the poll's answer is not that word</h2>
     * The poll loop's FINISHED is a reading taken before this one, and the comparison does not
     * stand still between them: EDT rebuilds a subtree of its own accord, so the tick that saw
     * FINISHED can be followed by a tree that is being built again. The walk then collects a
     * partial tree while the header, taken from the earlier tick, publishes it as the finished
     * comparison's terminal result - rows reading "not compared yet" under a heading saying
     * the opposite, and no later poll can correct it, because the job that would answer one
     * has already ended.
     * <p>
     * So the completeness is read HERE, beside the nodes it describes, exactly as
     * {@code get_comparison_node} reads a node and its status together: a pair assembled from
     * two moments states something neither moment observed.
     *
     * @param view the leased comparison
     * @param collector the report being accumulated
     * @return the state to print; never {@code null}
     */
    static String walkAndDescribeState(ComparisonView view,
        ComparisonTreeReport.Collector collector)
    {
        ComparisonNode root = view.nodes().rootNode();
        collectTopNodes(root, collector);
        if (root == null)
        {
            // Nothing was walked, and there is nothing to ask for a status. Said as itself
            // rather than borrowed from the poll: the poll looked at a tree this read did not
            // find.
            return "no root node when the tree was read"; //$NON-NLS-1$
        }
        // Read AFTER the walk, not before it. Inside one boundary the order does not change
        // what is observed - the boundary is what makes the two readings one - but taken
        // second the status also covers everything the rows above were copied from, which is
        // the direction that stays true if that boundary is ever weakened.
        return describeState(view.nodes().topNodeStatus(root.bmGetId()));
    }

    /**
     * Turns the tree's own status into the state the report prints.
     *
     * @param treeStatus the root's status as THIS read saw it, or {@code null} when the
     *     platform answered none
     * @return the state; {@code "finished"} for a finished tree and for no other
     */
    static String describeState(ComparisonNodeStatus treeStatus)
    {
        if (treeStatus == ComparisonNodeStatus.FINISHED)
        {
            return "finished"; //$NON-NLS-1$
        }
        if (treeStatus == null)
        {
            // The root exists and answered nothing. That is not the same as having no root,
            // and it is not a state either: what is reported is that the question got no
            // answer.
            return "the tree reported no status when it was read"; //$NON-NLS-1$
        }
        // The platform's own literal, so the caller sees WHICH unfinished state it was; the
        // sentence around it says when the reading was taken, because that is what separates
        // it from the poll's.
        return "still building when the tree was read (" + treeStatus.getLiteral() + ')'; //$NON-NLS-1$
    }

    /**
     * Walks the WHOLE comparison tree, reporting every top node it contains.
     * <p>
     * Descent goes through {@code getChildren()} and not through {@code getTopChildren()},
     * and that is the difference between a report and a wrong report. {@code Compare.xcore}
     * gives {@code ComparisonNode} two child collections - {@code refers
     * TopComparisonNode[] topChildren} and {@code contains ContainmentComparisonNode[]
     * containmentChildren} - and only {@code getChildren()} yields both, as its own javadoc
     * says ("all node's children, containment- and bmTop ones"). A top object that hangs
     * under a containment node for its collection is invisible to the narrow walk, so a
     * scope that matched such objects collected ZERO nodes and the report said the
     * comparison found nothing.
     *
     * <h2>The descent uses an explicit stack, and that is not a matter of taste</h2>
     * This walk used to re-enter itself once per level, and it is the last thing that runs
     * before the TERMINAL report is handed back - so on a deeply nested hierarchy it did not
     * produce a bad answer, it produced a {@code StackOverflowError} at the moment of
     * answering, with the comparison already finished and its work thrown away. Nothing above
     * it bounded the depth either: {@code limit} bounds the ROWS KEPT while the counters are
     * taken over the whole tree, so the walk visits every node whatever the caller asked for.
     * Heap is a bound the workbench can be given more of; the walking thread's stack is not.
     * <p>
     * <b>The ORDER is the recursion's own, and is what the report prints.</b> A node is
     * collected before anything below it, and everything below one child is collected before
     * the next child is reached - plain pre-order. The stack reproduces it by pushing a node's
     * children in REVERSE, so the first child is the next one popped. The starting node is
     * descended from and never collected itself, exactly as before.
     * <p>
     * What it deliberately does NOT add is a seen-set. {@code topChildren} is a {@code refers}
     * collection, so a node reachable by two paths is walked twice and reported twice - the
     * recursion did that too, and de-duplicating here would change the counters this report
     * publishes rather than the mechanism it walks with.
     *
     * @param node the node to descend from (may be {@code null})
     * @param collector the report being accumulated
     */
    static void collectTopNodes(ComparisonNode node, ComparisonTreeReport.Collector collector)
    {
        if (node == null)
        {
            return;
        }
        collector.coverRoot();
        Deque<ComparisonNode> pending = new ArrayDeque<>();
        pushChildren(node, pending);
        while (!pending.isEmpty())
        {
            ComparisonNode current = pending.pop();
            if (current instanceof TopComparisonNode)
            {
                collector.accept((TopComparisonNode)current);
            }
            // Descended into unconditionally: a containment node carries no verdict of its
            // own and exists precisely to hold the top nodes below it.
            pushChildren(current, pending);
        }
    }

    /**
     * Puts one node's children on the walk's stack in the order that reproduces the descent
     * the recursion made: REVERSED, so the first child is the next one popped.
     *
     * @param node the node whose children are to be walked
     * @param pending the walk's stack
     */
    private static void pushChildren(ComparisonNode node, Deque<ComparisonNode> pending)
    {
        List<ComparisonNode> children = node.<ComparisonNode> getChildren();
        if (children == null)
        {
            return;
        }
        for (int i = children.size() - 1; i >= 0; i--)
        {
            ComparisonNode child = children.get(i);
            if (child != null)
            {
                pending.push(child);
            }
        }
    }
}
