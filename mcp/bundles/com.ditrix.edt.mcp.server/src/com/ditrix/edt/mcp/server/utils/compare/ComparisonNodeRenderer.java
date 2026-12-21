/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.compare;

import static com.ditrix.edt.mcp.server.utils.compare.ComparisonNodeDetails.appendFormStructure;
import static com.ditrix.edt.mcp.server.utils.compare.ComparisonNodeDetails.appendSupport;
import static com.ditrix.edt.mcp.server.utils.compare.ComparisonNodeLabels.kindOf;
import static com.ditrix.edt.mcp.server.utils.compare.ComparisonNodeLabels.nodeId;
import static com.ditrix.edt.mcp.server.utils.compare.ComparisonNodeLabels.symlinkOf;
import static com.ditrix.edt.mcp.server.utils.compare.ComparisonNodeOutline.appendChildren;
import static com.ditrix.edt.mcp.server.utils.compare.ComparisonNodeOutline.appendModuleSections;
import static com.ditrix.edt.mcp.server.utils.compare.ComparisonNodeProblems.appendPotentialProblems;
import static com.ditrix.edt.mcp.server.utils.compare.ComparisonProperties.digestProperties;
import static com.ditrix.edt.mcp.server.utils.compare.ComparisonPropertyTable.appendProperties;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com._1c.g5.v8.dt.common.StringUtils;
import com._1c.g5.v8.dt.compare.core.PotentialMergeProblemDescription;
import com._1c.g5.v8.dt.compare.model.ComparisonNode;
import com._1c.g5.v8.dt.compare.model.ComparisonNodeStatus;
import com._1c.g5.v8.dt.compare.model.ComparisonSide;
import com._1c.g5.v8.dt.compare.model.IComparedObjects;
import com.ditrix.edt.mcp.server.utils.MarkdownUtils;
import com.ditrix.edt.mcp.server.utils.compare.ComparisonProperties.PropertyDigest;

/**
 * Renders ONE expanded comparison-tree node to Markdown: the three-way property table, the per-side
 * form structure, the module section list, the vendor-support state, the child outline and the
 * POTENTIAL problems the engine reported for the subtree.
 *
 * <p>Three properties of this renderer are load-bearing and are each pinned by a test.</p>
 *
 * <ol>
 * <li><b>A SCOPED run says so, and says it about the run.</b> A scoped comparison turns on
 * {@code mergeObjectsContent}, and {@code MdCompareUtils.isExcludeObjectsContentFeature} then
 * drops the own features of every object whose qualified name is not at or under an entry of the
 * effective scope - per feature, sparing the containment-many collections of {@code MdObject}s.
 * Such a node is matched, it was compared without the features that were dropped, and its flags
 * read exactly like those of a node that WAS compared on all of them and found equal. So
 * {@link Request#coverage} carries the fact into the document: it opens with
 * {@link #SCOPED_RUN_NOTICE}, the engine-filled tables qualify their emptiness with
 * {@link #CONTENT_MAY_BE_EXCLUDED} instead of saying {@link #NO_DIFFERENCES}, and an
 * {@code identical} {@code State} cell is qualified. What it deliberately does NOT do is decide
 * which side of the scope line THIS node fell on - see {@link ContentCoverage} for why no reading
 * of the tree answers that. The property table is not covered either: it is this class's own read
 * of the matched objects, so it still answers, and the notice says so.</li>
 * <li><b>No phrase of equality contradicts a number in the same document.</b> The {@code State}
 * cell comes from the platform's flags and the property table from this class's own reading, and
 * they can disagree: a node whose flags say {@code identical} while the table beside it counts a
 * differing property was measured live. The cell is then qualified with
 * {@link #STATE_DISPUTED_BY_PROPERTIES} and both facts are stated, because the two answer
 * different questions and picking one would delete an observation.</li>
 * <li><b>An unfinished subtree is reported as unfinished.</b> The comparison tree is LAZY
 * ({@code Unfinished} / {@code HasUnfinishedChildren} / {@code Finished}), so a node whose status is
 * not {@code Finished} has an empty or partial child list for a reason that has nothing to do with
 * the objects being equal. Every place that would otherwise say {@link #NO_DIFFERENCES} says
 * {@link #NOT_DETERMINED} instead while the node is unfinished, every {@code State} cell reads
 * {@link ComparisonNodeState#NOT_COMPARED}, and the document opens with
 * {@link #NOT_FINISHED_NOTICE}. Rendering "no differences" over an uncompared subtree is the exact
 * lie this design exists to prevent.</li>
 * <li><b>The state of a node is decoded ONCE, for both views.</b> Every {@code State} cell here is
 * {@link ComparisonNodeState#label()}, the same text {@link ComparisonTreeReport} puts in its
 * {@code Change} column for the same node. This class decided it separately until that separation
 * made the two documents contradict each other on a node both sides had changed the same way; see
 * {@link ComparisonNodeState} for what the two answers were.</li>
 * <li><b>Every label this class COMPUTES is locale-free.</b> Names come from the raw symlink
 * segment and from {@link StringUtils#nameToText}. The platform's own node labeller is deliberately
 * NOT used: it routes through a label function that branches on {@code Locale.getDefault()}, which
 * would make the English-only tool surface render Russian on a Russian EDT - the same defect already
 * fixed in {@code MetadataReferenceService.getFeatureLabel}. The claim covers what this class
 * WRITES, and there is exactly one thing it does not write: a
 * {@link PotentialMergeProblemDescription} is a bare pair of strings that the PLATFORM builds from
 * its own NLS bundles after a {@code Locale.getDefault()} lookup (read off
 * {@code MdObjectComparisonParticipant} on 2026.2.0+289, which uses the same lookup to pick Russian
 * type names), and the value holder carries no code or kind that could be rendered in their place.
 * Those two columns are therefore reproduced verbatim, their language follows the workbench, and the
 * table SAYS so in {@link #PLATFORM_TEXT_NOTICE} instead of letting the reader assume otherwise. The
 * locale-free identity of such a row is its {@code Node id} column.</li>
 * <li><b>Reads happen inside the caller's boundary.</b> Every accessor here touches comparison-tree
 * nodes, which live in the comparison's OWN BM store; the caller must already be inside
 * {@code ComparisonEngine.inspection().read(...)}. This class opens no transaction of its own and holds no
 * platform service.</li>
 * </ol>
 *
 * <p>Support state is read by {@link SupportStateReader} from the child nodes the platform actually
 * builds - see its javadoc for why the top-node accessor named in the 2025.2 javadoc is not used.</p>
 */
public final class ComparisonNodeRenderer
{
    /**
     * Rendered for a SECTION of this document that is finished and holds nothing differing - the
     * property table, the module-section list, the child outline. NEVER rendered for an unfinished
     * node.
     * <p>
     * It is not the vocabulary of the {@code State} column: what a NODE is doing across the three
     * sides is named by {@link ComparisonNodeState}, so that this document and the report it was
     * reached from cannot word the same node differently.
     */
    public static final String NO_DIFFERENCES = "No differences"; //$NON-NLS-1$

    /** Rendered in place of {@link #NO_DIFFERENCES} while the node's own status is not {@code Finished}. */
    public static final String NOT_DETERMINED = "Not determined yet (subtree not finished)"; //$NON-NLS-1$

    /**
     * Rendered in place of {@link #NO_DIFFERENCES} in every document of a SCOPED run.
     * <p>
     * A scope does not narrow the tree, it narrows what is compared inside it: with
     * {@code mergeObjectsContent} on - which is what a scoped run sets -
     * {@code MdCompareUtils.isExcludeObjectsContentFeature} EXCLUDES a feature of an object whose
     * qualified name is not at or under an entry of the effective scope. It is applied per
     * FEATURE, and not to every one of them: a containment-many collection of {@code MdObject}s
     * is spared, so child object nodes can still be built under an object whose other features
     * were dropped.
     * <p>
     * So an empty table in such a run does not carry {@link #NO_DIFFERENCES}'s claim - and the
     * phrase put in its place says that and stops, without going on to state what WAS looked at.
     * Which objects of the run the exclusion reached is not readable from a node
     * ({@link ContentCoverage}), so the phrase states the run's limit and leaves the reader to
     * place the node in it rather than placing it wrongly.
     */
    public static final String CONTENT_MAY_BE_EXCLUDED = "this run was SCOPED: outside the scope " //$NON-NLS-1$
        + "EDT excluded an object's own features feature by feature, sparing its containment-many " //$NON-NLS-1$
        + "collections of metadata objects, so an empty table here is not by itself \"the sides " //$NON-NLS-1$
        + "agree\""; //$NON-NLS-1$

    /** Opening notice for a document produced by a SCOPED run. */
    public static final String SCOPED_RUN_NOTICE = "Scoped comparison"; //$NON-NLS-1$

    /**
     * What the {@code State} cell adds when the platform calls a node identical while THIS
     * document's own property table counts a difference in it.
     * <p>
     * The two answer different questions - the flags are the engine's verdict for the node, the
     * table is this server reading every assignable property off each side - and a report may not
     * pick one of its own numbers and contradict it a paragraph later. Both are named.
     */
    public static final String STATE_DISPUTED_BY_PROPERTIES = " (EDT's node flags) - contradicted " //$NON-NLS-1$
        + "here: "; //$NON-NLS-1$

    /**
     * What the {@code State} cell adds in every document of a SCOPED run.
     * <p>
     * It qualifies the label without replacing it, and it stops at what the run did: it does not
     * go on to say which of this node's features the flags then speak for, because the exclusion
     * is per feature and spares the containment-many collections (see
     * {@link #CONTENT_MAY_BE_EXCLUDED}), so no such list is derivable here.
     */
    public static final String STATE_SCOPED_RUN =
        " - SCOPED run: outside the scope EDT excluded an object's own features feature by " //$NON-NLS-1$
            + "feature, sparing its containment-many collections of metadata objects, so if this " //$NON-NLS-1$
            + "object is one of those it was compared without the features that were excluded"; //$NON-NLS-1$

    /**
     * The cell for a property whose value could not be READ on that side.
     * <p>
     * It is not an empty cell, and that is the whole point: an empty cell is this document's way of
     * saying "no value there", so rendering a failed read as one turns a gap in what this server
     * could see into a statement about the configuration - the exact substitution the unfinished
     * guard and the one-side guard exist to prevent, one level further down.
     * <p>
     * It is a RENDERING and nothing else. Whether a side was read is carried beside the cell in
     * {@link com.ditrix.edt.mcp.server.utils.compare.ComparisonProperties.PropertyRow#readFailed}, never recovered by comparing the cell against this string: a
     * metadata property whose real value happens to be this text would otherwise be classified as
     * unread, and a difference it carries would be downgraded to {@link RowState#UNDETERMINED} and
     * dropped from the differing count while the document announced that the property cannot be
     * read.
     */
    public static final String UNREADABLE = "_(could not be read)_"; //$NON-NLS-1$

    /**
     * The cell for a side whose object does not HAVE this property at all.
     * <p>
     * Two matched sides need not be instances of the same concrete class - form elements are the
     * ordinary case - so a property assignable on one of them can be a property the other does not
     * carry. Rendering that as an empty cell said "this side has no value there", which is a
     * statement about the object's contents; the truth is that the object has no such slot. The
     * two then compared equal whenever the side that HAS the property left it empty, so the
     * differing count could be zero and the document could announce no property differences over
     * sides that do not even agree on which properties exist.
     * <p>
     * Like {@link #UNREADABLE} this is a RENDERING and nothing else, and for the same reason: any
     * text a cell can carry is text a metadata property can legitimately hold. Whether the side
     * carries the property is held beside the cell in {@link com.ditrix.edt.mcp.server.utils.compare.ComparisonProperties.PropertyRow#present}, and it is that
     * flag - never the rendered text - that {@link #compare} reads back.
     * <p>
     * It is not used for a side that carries no compared OBJECT: there the whole row is empty
     * because the object is absent, which the summary above the table already states.
     */
    public static final String NOT_ON_THIS_SIDE = "_(not a property of this side)_"; //$NON-NLS-1$

    /** Opening notice for a node the engine has not finished comparing. */
    public static final String NOT_FINISHED_NOTICE = "Subtree not finished"; //$NON-NLS-1$

    /**
     * Rendered with the problem table, and only with it. The two text columns are the platform's own
     * NLS wording, which makes that table the ONE part of this document whose language follows the
     * workbench locale rather than the tool - see the class javadoc for why it cannot be replaced.
     */
    public static final String PLATFORM_TEXT_NOTICE =
        "Problem and Details below are EDT's OWN diagnostic text, reproduced verbatim: the platform " //$NON-NLS-1$
            + "builds them from its NLS bundles under the workbench locale, so on a Russian EDT they " //$NON-NLS-1$
            + "read in Russian and two workbenches word the same problem differently. The Node id " //$NON-NLS-1$
            + "column is the locale-free identity of the row."; //$NON-NLS-1$

    /**
     * How many nodes the module-section walk may VISIT before it stops descending - the bound the
     * row limit stopped providing.
     *
     * <h2>Why it has to exist</h2>
     * The walk collects only sections but descends through children of ANY type, because
     * {@code BslModuleSectionComparisonNode.getChildren()} is a BRIDGE into the generic
     * {@code TopComparisonNode} implementation: it returns {@code topChildren} plus
     * {@code containmentChildren} with no filtering by type at all, so the narrow element type in
     * the interface is a generics declaration and nothing more. A node that costs no row costs no
     * row budget either, so the number of nodes visited is no longer capped by {@code limit}, and
     * depth alone bounds it at {@code branching} raised to the requested depth - which is not a
     * bound.
     *
     * <h2>Why this number</h2>
     * 10 000 is twenty times the largest page this table can render (the tool's {@code limit}
     * caps at 500), so no module whose sections would have fitted in a page can reach it. It
     * exists for a pathological subtree, and reaching it is REPORTED rather than swallowed - see
     * {@link #SECTION_WALK_CUT_SHORT}.
     */
    static final int MAX_SECTION_WALK_NODES = 10_000;

    /**
     * What the section table appends when its walk ran into {@link #MAX_SECTION_WALK_NODES}.
     * <p>
     * Its own sentence rather than the row-limit notice, because raising {@code limit} would not
     * widen it: no row was declined, the nodes carrying them were never looked at. Telling a
     * caller to pass a higher limit for that would be a wrong number in a third direction.
     */
    static final String SECTION_WALK_CUT_SHORT =
        " (the section walk stopped after " + MAX_SECTION_WALK_NODES + " nodes, so anything " //$NON-NLS-1$ //$NON-NLS-2$
            + "below that point was never looked at - this is NOT a statement that there are no " //$NON-NLS-1$
            + "more sections; lower depth, or expand the module's parts one at a time)"; //$NON-NLS-1$

    /** Heading of the POTENTIAL-problem section; the word POTENTIAL is part of the contract. */
    static final String POTENTIAL_HEADING = "## Potential problems\n\n"; //$NON-NLS-1$

    /** Suffix stripped from an EClass name before it is turned into a human kind label. */
    static final String NODE_SUFFIX = "ComparisonNode"; //$NON-NLS-1$

    /** The three sides, in the order every table renders them. */
    static final ComparisonSide[] SIDES =
        {ComparisonSide.MAIN, ComparisonSide.OTHER, ComparisonSide.COMMON_ANCESTOR};

    private ComparisonNodeRenderer()
    {
        // Utility class
    }

    /**
     * The narrow read port the renderer needs from the comparison session. Kept to two methods so a
     * unit test can drive the renderer over a stub node graph with no EDT present.
     */
    public interface NodeAccess
    {
        /**
         * The main / other / common-ancestor objects matched onto {@code node}.
         *
         * @param node the node to resolve
         * @return the compared objects, or {@code null} when the node carries none
         */
        IComparedObjects<?> comparedObjects(ComparisonNode node);

        /**
         * The POTENTIAL problems the engine recorded for one node.
         *
         * @param nodeId the node id
         * @return the descriptions, never {@code null}
         */
        List<PotentialMergeProblemDescription> potentialProblems(long nodeId);
    }

    /**
     * Whether the comparison compared content everywhere, or ran under a SCOPE that excluded the
     * own features of everything outside it.
     * <p>
     * The document has to carry it because the two look identical from inside a node: a node
     * whose own features the engine excluded reports exactly the flags of one it compared on all
     * of them and found equal.
     *
     * <h2>Why this is a fact about the RUN and not about the node</h2>
     * It used to claim the node, decided by {@code IComparisonSession.isInScope(node)}. Read off
     * the bytecode of {@code com._1c.g5.v8.dt.compare} 29.0.0, that predicate answers
     * {@code false} for every node that is not a {@code SymlinkComparisonNode}, and for one that
     * IS it calls {@code ComparisonUtils.isSubsymlinkOf} BOTH WAYS - so a scope entry's ANCESTORS
     * count as in scope too. The exclusion the document is describing is decided by a different
     * predicate: {@code MdCompareUtils.isObjectAndContentInScope} tests the compared object's
     * QUALIFIED NAME against {@code handle.getScope(side)} in ONE direction only (at or UNDER an
     * entry), and it is applied per FEATURE, sparing the containment-many collections of
     * {@code MdObject}s. The two disagree in both directions - with a scope of
     * {@code Catalog.Products.Form.X} the session calls the parent {@code Catalog.Products} in
     * scope while EDT excluded its own features, and it calls a non-symlink member of a genuinely
     * compared object out of scope - and nothing else readable from a node reproduces the real
     * predicate either, because the qualified name it tests comes from an
     * {@code IQualifiedNameProvider} over the compared objects and the carve-out is per feature.
     * <p>
     * So the coverage says what the run did and leaves the node's place in it to the reader. That
     * is weaker than a per-node verdict and it is the strongest thing that cannot be wrong - and
     * it is the same statement {@link ComparisonTreeReport} already prints once for the whole
     * comparison, so the two documents now agree instead of one of them claiming more.
     */
    public enum ContentCoverage
    {
        /**
         * A whole-configuration run: {@code mergeObjectsContent} is off, nothing was excluded
         * anywhere, so this node's own features WERE compared.
         */
        COMPARED,

        /**
         * A SCOPED run: outside the effective scope EDT excluded an object's own features from
         * the comparison, per feature and sparing the containment-many collections of
         * {@code MdObject}s. Whether THIS node was one of the objects that reached is not
         * knowable from the tree, so the document states the run's limit.
         */
        SCOPED_RUN;

        /**
         * The coverage every node of a run of this shape carries.
         *
         * @param wholeConfigurationRun the session's OWN saved answer
         *     ({@code IComparisonSession.isGlobalScope}), which is what decided
         *     {@code mergeObjectsContent} at launch; recomputing it from the scope object would
         *     answer about the scope as the engine extended it rather than about the setting the
         *     run started with
         * @return {@link #COMPARED} for a whole-configuration run, {@link #SCOPED_RUN} otherwise
         */
        public static ContentCoverage ofRun(boolean wholeConfigurationRun)
        {
            return wholeConfigurationRun ? COMPARED : SCOPED_RUN;
        }
    }

    /**
     * How far the rendered document reaches: child levels to descend and maximum rows per table.
     *
     * @param depth child levels to descend (clamped to at least 1 by {@link Request})
     * @param limit maximum rows per table (clamped to at least 1 by {@link Request})
     */
    public record Bounds(int depth, int limit)
    {
    }

    /** Everything about the CALL that the rendered document reports back to the caller. */
    public static final class Request
    {
        /** The comparison this node belongs to. */
        public final String comparisonId;
        /** How the caller addressed the node (an FQN or a node id), used as the document heading. */
        public final String address;
        /** The side the caller addressed the node from. */
        public final ComparisonSide side;
        /** The node's OWN status, as observed after the bounded wait; may be {@code null}. */
        public final ComparisonNodeStatus status;
        /** How many child levels to descend (at least 1). */
        public final int depth;
        /** Maximum rows per table. */
        public final int limit;
        /** Language code for the form snapshot's titles, or {@code null} for the configuration default. */
        public final String language;
        /** Whether the RUN compared content everywhere, or ran under a scope that excluded some. */
        public final ContentCoverage coverage;

        /**
         * @param comparisonId the comparison id
         * @param address how the caller addressed the node
         * @param side the addressed side
         * @param status the node's own comparison status (may be {@code null} when unknown)
         * @param bounds child levels to descend and maximum rows per table
         * @param language language code for the form snapshot (may be {@code null})
         * @param coverage whether the RUN compared content everywhere; {@code null} is read as
         *     {@link ContentCoverage#COMPARED}, which is what a whole-configuration run always is
         */
        public Request(String comparisonId, String address, ComparisonSide side,
            ComparisonNodeStatus status, Bounds bounds, String language,
            ContentCoverage coverage)
        {
            this.comparisonId = comparisonId == null ? "" : comparisonId; //$NON-NLS-1$
            this.address = address == null ? "" : address; //$NON-NLS-1$
            this.side = side == null ? ComparisonSide.MAIN : side;
            this.status = status;
            this.depth = Math.max(1, bounds.depth());
            this.limit = Math.max(1, bounds.limit());
            this.language = language;
            this.coverage = coverage == null ? ContentCoverage.COMPARED : coverage;
        }
    }

    /**
     * Renders the expanded node.
     *
     * @param request the call description (never {@code null})
     * @param node the resolved comparison node (never {@code null})
     * @param access the read port; may be {@code null}, in which case the property and
     *            potential-problem sections degrade to an explicit "not read" line rather than to a
     *            silent empty table
     * @return the Markdown document
     */
    public static String render(Request request, ComparisonNode node, NodeAccess access)
    {
        boolean finished = request.status == ComparisonNodeStatus.FINISHED;
        // Read BEFORE the summary, because the summary's State cell has to be able to name a
        // disagreement between the platform's verdict and this document's own property count.
        // Counting the properties twice - once for the cell, once for the table - would let the
        // two halves of one document disagree about the very number the cell exists to reconcile.
        PropertyDigest properties = digestProperties(node, access);
        StringBuilder sb = new StringBuilder();
        // The address is either a qualified name read off the compared configuration or the very
        // string the caller sent, and it is written OUTSIDE a table - the one place in this
        // document where MarkdownUtils is not already escaping. A line break in it ended the
        // heading and let the rest be read as the report's own blocks, which in a document an
        // agent acts on is injected instruction rather than broken layout. A code span forecloses
        // that by construction; see MarkdownUtils.inlineCode.
        sb.append("# Comparison node: ").append(MarkdownUtils.inlineCode(request.address)) //$NON-NLS-1$
            .append("\n\n"); //$NON-NLS-1$
        if (!finished)
        {
            appendNotFinishedNotice(sb, request.status);
        }
        // Independent of finishedness, and printed alongside it rather than instead of it: a
        // document can be both unfinished and produced by a scoped run, and each notice governs
        // different words further down.
        if (request.coverage == ContentCoverage.SCOPED_RUN)
        {
            appendScopedRunNotice(sb);
        }
        appendSummary(sb, request, node, finished, properties);
        appendProperties(sb, request, properties, finished);
        appendSupport(sb, node);
        appendFormStructure(sb, request, node, access);
        appendModuleSections(sb, request, node, finished);
        appendChildren(sb, request, node, finished);
        appendPotentialProblems(sb, request, node, access, finished);
        return sb.toString();
    }

    // ==================== Notice + summary ====================

    private static void appendNotFinishedNotice(StringBuilder sb, ComparisonNodeStatus status)
    {
        sb.append("> **").append(NOT_FINISHED_NOTICE).append("** - the engine has not finished ") //$NON-NLS-1$ //$NON-NLS-2$
            .append("comparing this node (status: ").append(statusText(status)) //$NON-NLS-1$
            .append("). Everything below is PARTIAL: an empty table here means \"not compared yet\", ") //$NON-NLS-1$
            .append("not \"the sides agree\". Call the tool again with a larger waitSeconds.\n\n"); //$NON-NLS-1$
    }

    /**
     * Says what a SCOPED run did not compare, and says exactly which parts of the document that
     * governs.
     * <p>
     * It states the RUN, not this node. Which objects EDT excluded is decided by a predicate no
     * reading of the tree reproduces (see {@link ContentCoverage}), so the notice hands the reader
     * the rule and the scope list - which {@code compare_configurations} prints - instead of a
     * verdict that would be wrong in both directions.
     * <p>
     * Named part by part on purpose. The exclusion is applied by the ENGINE, to an object's own
     * features and one feature at a time, so it governs the {@code State} cell, the child
     * outline, the module sections and the potential problems. It does NOT govern the property
     * table, which this server builds by reading the matched objects itself: that table is why a
     * node reported {@code identical} here can still show a property differing across the sides.
     * Blanketing the whole document with one caveat would hide the one section that still carries
     * an answer.
     * <p>
     * And it describes the exclusion no more widely than the predicate applies it. The carve-out
     * for a containment-many collection of {@code MdObject}s means an excluded object can still
     * have child object nodes built under it, so the notice never says that nothing below such a
     * node was looked at: it says an empty table is not by itself agreement, which is all that
     * follows.
     *
     * @param sb the document being assembled
     */
    private static void appendScopedRunNotice(StringBuilder sb)
    {
        sb.append("> **").append(SCOPED_RUN_NOTICE).append("** - this comparison ran with a ") //$NON-NLS-1$
            .append("`scope`. Outside the scope EDT EXCLUDED an object's own features from the ") //$NON-NLS-1$
            .append("comparison, feature by feature and sparing its containment-many collections ") //$NON-NLS-1$
            .append("of metadata objects; such an object is still MATCHED, so it is still ") //$NON-NLS-1$
            .append("reported as added or deleted. **Whether THIS object is one of them is not ") //$NON-NLS-1$
            .append("stated here** - the comparison tree does not answer it; the ") //$NON-NLS-1$
            .append("compare_configurations report lists the effective scope, and an object is ") //$NON-NLS-1$
            .append("inside it when its qualified name IS an entry or sits under one. So an ") //$NON-NLS-1$
            .append("empty child or section table below is not by itself a statement that ") //$NON-NLS-1$
            .append("\"the sides agree\". The property table is this server's own read of the ") //$NON-NLS-1$
            .append("matched objects and is NOT affected. Re-run compare_configurations with ") //$NON-NLS-1$
            .append("this object in `scope`, or with no `scope` at all, to have its content ") //$NON-NLS-1$
            .append("compared for certain.\n\n"); //$NON-NLS-1$
    }

    private static void appendSummary(StringBuilder sb, Request request, ComparisonNode node,
        boolean finished, PropertyDigest properties)
    {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("Comparison", request.comparisonId); //$NON-NLS-1$
        fields.put("Node id", Long.toString(nodeId(node))); //$NON-NLS-1$
        fields.put("Kind", kindOf(node)); //$NON-NLS-1$
        fields.put("Addressed side", sideLabel(request.side)); //$NON-NLS-1$
        for (ComparisonSide side : SIDES)
        {
            fields.put(sideLabel(side), dashIfEmpty(symlinkOf(node, side)));
        }
        fields.put("Node status", statusText(request.status)); //$NON-NLS-1$
        fields.put("State", summaryState(request, node, finished, properties)); //$NON-NLS-1$
        sb.append(MarkdownUtils.keyValueTable("Field", "Value", fields)).append('\n'); //$NON-NLS-1$ //$NON-NLS-2$
        if (disputedByProperties(node, finished, properties))
        {
            sb.append("> **The State cell and the property table below disagree, and both are ") //$NON-NLS-1$
                .append("reported.** EDT's own comparison flags call this node identical, while ") //$NON-NLS-1$
                .append(properties.differing.size())
                .append(properties.differing.size() == 1 ? " property read off the matched " //$NON-NLS-1$
                    : " properties read off the matched ") //$NON-NLS-1$
                .append("objects differ across the sides. The two answer different questions - ") //$NON-NLS-1$
                .append("the flags are the engine's verdict for the node, which is what a merge ") //$NON-NLS-1$
                .append("acts on, and the table is this server reading every assignable property ") //$NON-NLS-1$
                .append("off each side - so neither is dropped here. A scope that excluded this ") //$NON-NLS-1$
                .append("node's content is one way to get this state; see the notice above when ") //$NON-NLS-1$
                .append("there is one.\n\n"); //$NON-NLS-1$
        }
    }

    /**
     * Whether the platform called this node identical while this document's own property table
     * counts a difference in it.
     *
     * @param node the node (may be {@code null})
     * @param finished whether its subtree has been compared
     * @param properties this document's own reading of the matched objects
     * @return {@code true} when the two disagree
     */
    private static boolean disputedByProperties(ComparisonNode node, boolean finished,
        PropertyDigest properties)
    {
        return node != null && !properties.differing.isEmpty()
            && ComparisonNodeState.decode(node, finished) == ComparisonNodeState.IDENTICAL;
    }

    /**
     * The {@code State} cell of the summary, carrying every qualification the rest of this
     * document forces on it.
     * <p>
     * Only {@link ComparisonNodeState#IDENTICAL} is ever qualified, and that is the point: it is
     * the one label that asserts SAMENESS, so it is the only one a differing property count or an
     * excluded subtree can contradict. Every other label already says something happened.
     *
     * @param request the call description
     * @param node the node (may be {@code null})
     * @param finished whether its subtree has been compared
     * @param properties this document's own reading of the matched objects
     * @return the cell text
     */
    private static String summaryState(Request request, ComparisonNode node, boolean finished,
        PropertyDigest properties)
    {
        if (node == null)
        {
            return ""; //$NON-NLS-1$
        }
        ComparisonNodeState state = ComparisonNodeState.decode(node, finished);
        if (state != ComparisonNodeState.IDENTICAL)
        {
            return state.label();
        }
        StringBuilder cell = new StringBuilder(state.label());
        if (!properties.differing.isEmpty())
        {
            cell.append(STATE_DISPUTED_BY_PROPERTIES).append(properties.differing.size())
                .append(properties.differing.size() == 1 ? " property below differs" //$NON-NLS-1$
                    : " properties below differ"); //$NON-NLS-1$
        }
        if (request.coverage == ContentCoverage.SCOPED_RUN)
        {
            cell.append(STATE_SCOPED_RUN);
        }
        return cell.toString();
    }

    /** The English side names used by every table and by the {@code side} parameter. */
    static String sideLabel(ComparisonSide side)
    {
        if (side == ComparisonSide.OTHER)
        {
            return "Other"; //$NON-NLS-1$
        }
        if (side == ComparisonSide.COMMON_ANCESTOR)
        {
            return "Ancestor"; //$NON-NLS-1$
        }
        return "Main"; //$NON-NLS-1$
    }

    static String statusText(ComparisonNodeStatus status)
    {
        return status == null ? "unknown" : status.getName(); //$NON-NLS-1$
    }

    /**
     * The language-neutral rendering of a programmatic name, the same fallback EDT itself uses.
     * Deliberately not the platform node labeller, which branches on the IDE locale.
     */
    static String label(String name)
    {
        if (name == null || name.isEmpty())
        {
            return ""; //$NON-NLS-1$
        }
        try
        {
            String text = StringUtils.nameToText(name);
            if (text != null && !text.isEmpty())
            {
                return text;
            }
        }
        catch (RuntimeException e) // NOSONAR a label must never fail the read; the raw name is a fine fallback
        {
            // fall through to the raw name
        }
        return name;
    }

    static String dashIfEmpty(String value)
    {
        return value == null || value.isEmpty() ? "-" : value; //$NON-NLS-1$
    }
}
