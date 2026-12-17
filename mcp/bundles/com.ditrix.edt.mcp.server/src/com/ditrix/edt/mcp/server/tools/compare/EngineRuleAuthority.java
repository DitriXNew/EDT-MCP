/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.compare;

import static com.ditrix.edt.mcp.server.tools.compare.MergeRuleNodes.allowedRulesOf;
import static com.ditrix.edt.mcp.server.tools.compare.MergeRuleNodes.findNodes;
import static com.ditrix.edt.mcp.server.tools.compare.MergeRulesArguments.isSet;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.dt.compare.core.ComparisonProcessHandle;
import com._1c.g5.v8.dt.compare.model.ComparisonNode;
import com._1c.g5.v8.dt.compare.model.ComparisonNodeStatus;
import com.ditrix.edt.mcp.server.tools.compare.MergeRulesTool.MergeRuleAuthority;
import com.ditrix.edt.mcp.server.tools.compare.MergeRulesTool.MergeRuleAuthoritySupplier;
import com.ditrix.edt.mcp.server.tools.compare.MergeRulesTool.RuleSnapshot;
import com.ditrix.edt.mcp.server.utils.compare.ComparisonEngine;
import com.ditrix.edt.mcp.server.utils.compare.ComparisonSessionRegistry;
import com.ditrix.edt.mcp.server.utils.compare.ComparisonView;
import com.ditrix.edt.mcp.server.utils.compare.MergeRulesDocument;
import com.ditrix.edt.mcp.server.utils.compare.MergeRulesSnapshot;

/**
 * The one place in this file that touches the comparison facade - the production binding of
 * {@link MergeRuleAuthoritySupplier}.
 *
 * <p>It never receives an {@code IComparisonManager} or an {@code IComparisonSession}: it
 * holds {@link ComparisonEngine} and the read-only {@link ComparisonView} it hands out, which
 * is one of the three independent layers that make a merge unreachable from a tool.</p>
 *
 * <p><b>RULES are answered only from a FINISHED tree, and the readiness is read in the SAME
 * boundary as the rules.</b> The comparison tree is lazy, so a node that has not been compared
 * yet is simply absent from its parent's children - indistinguishable from a node the
 * comparison does not have. Answering from a half-built tree would turn "not compared yet"
 * into the refusal "that node is not in this comparison", which is a statement the tool would
 * not have observed. This supplier no longer decides that on its own: it used to prove the
 * tree finished in a boundary of its own and then answer each node in another, so the proof
 * and the answers could describe different trees. It hands back an authority that can read the
 * tree at all, and that authority's ONE read reports both - see
 * {@link MergeRuleAuthority#rulesFor(java.util.Collection)}.</p>
 *
 * <p><b>The ADDRESS is answered whenever the session is found.</b> The zip entry name is
 * {@code <main>_<other>_<ancestor>}, read straight off the handle's three descriptors, so it
 * needs neither the tree nor the comparison service. It used to be computed only after both
 * had answered, which threw a known name away and refused a zip write for want of it.</p>
 *
 * <p><b>Answering nothing is reserved for what it OBSERVED.</b> Every empty answer below is a
 * reading: no comparison named, no session under that id, no handle. A failure to obtain any
 * of those readings is not one of them, and is not caught - see {@link #authority(String)}.</p>
 */
final class EngineRuleAuthority
    implements MergeRuleAuthoritySupplier
{
    /**
     * The resolution step, named so a test can drive both of its outcomes headlessly.
     * <p>
     * A seam and not a fake of the platform: what has to be exercised is which outcomes this
     * class collapses into "no validation" and which it lets through, and that is a property
     * of this class alone. Without EDT installed the real resolution answers empty on its
     * first line, so no behavioural test could otherwise tell "answered nothing" from
     * "could not be asked".
     */
    @FunctionalInterface
    interface Resolution
    {
        /**
         * @param comparisonId the comparison the caller named, or {@code null} for whichever
         *            comparison is running
         * @return the authority, or empty when there is no comparison to validate against
         */
        Optional<MergeRuleAuthority> resolve(String comparisonId);
    }

    private final Resolution resolution;

    /** Creates the shipped supplier, which resolves against the installed comparison facade. */
    EngineRuleAuthority()
    {
        this(EngineRuleAuthority::resolve);
    }

    /**
     * @param resolution the resolution step, never {@code null}
     */
    EngineRuleAuthority(Resolution resolution)
    {
        this.resolution = resolution;
    }

    /**
     * {@inheritDoc}
     * <p>
     * <b>A failure is NOT caught here, and that is the fix for a report that lied.</b> This
     * method used to wrap the resolution in {@code catch (RuntimeException)} and answer empty,
     * which put two different facts through one door: "there is no comparison to check these
     * rules against" and "there is one, the check was attempted, and the attempt failed". The
     * caller can only read empty as the first, so a write made while the tree-readiness read
     * threw was written anyway and stamped NOT VALIDATED - a file the caller was told nobody
     * had checked, when in truth the check had started and broken. The caller asked to write
     * under conditions where validation was possible, and it is entitled to hear that it was
     * not carried out.
     * <p>
     * Naming an id already behaved this way: with {@code comparisonId} given, an empty answer
     * is refused rather than degraded, so the same failure reached the caller through that
     * branch and vanished through this one. The two branches now agree.
     * <p>
     * The ABSENCE of a comparison still answers empty and still degrades to NOT VALIDATED -
     * that is the honest report, not a refusal - so the split is between "nothing answered"
     * and "the attempt failed", not between "validated" and "refused".
     */
    @Override
    public Optional<MergeRuleAuthority> authority(String comparisonId)
    {
        return resolution.resolve(comparisonId);
    }

    private static Optional<MergeRuleAuthority> resolve(String comparisonId)
    {
        // Through the registry's own entry point, not the engine's: a live session must stay
        // findable while EDT's service is momentarily unregistered. Asked BEFORE the engine,
        // and that order is the fix: the entry name is a property of the handle alone, so a
        // deployment whose comparison service is momentarily away still knows which projects
        // the running comparison covers.
        ComparisonSessionRegistry registry = ComparisonSessionRegistry.shared();
        String id = isSet(comparisonId) ? comparisonId : registry.lookup().activeComparisonId();
        if (id == null)
        {
            return Optional.empty();
        }
        // LEASED, not merely looked up: the validation pass reads the tree once per decision in
        // the file, and the session must survive from here to the last of those reads. The
        // lease also carries the handle it leased - asking the registry for it separately would
        // be a second liveness question, and the two can disagree.
        ComparisonSessionRegistry.Lease lease = registry.lookup().lease(id);
        boolean handedOver = false;
        try // NOSONAR the lease is closed only when not handed to the authority
        {
            ComparisonProcessHandle handle = lease.handle();
            if (handle == null)
            {
                return Optional.empty();
            }
            // Computed HERE, from the handle the lease is holding, and carried as a value: the
            // write happens after the lease has been given back, and the descriptors the names
            // come from are reachable only through it. It is a pure function of the handle -
            // three project names - so it is known whether or not the tree can be read.
            String entryId = MergeRulesSnapshot.mergeRulesEntryId(handle);
            ComparisonEngine engine = ComparisonEngine.get().orElse(null);
            // Both "the service could not be asked" and "EDT no longer knows the handle" land
            // the same way HERE and only here: this path degrades to no validation, which the
            // report states, so it draws no conclusion from either and needs to tell them apart
            // nowhere.
            ComparisonView view = engine == null ? null : engine.view(handle).orElse(null);
            if (view == null)
            {
                // The comparison is REGISTERED and names its own projects; only the verdict is
                // missing. Answering empty here - which is what this used to do - threw the
                // address away with the verdict and left a zip write refused for want of a
                // name that was in hand. The lease is given back on the way out: nothing below
                // this line reads the tree.
                //
                // Whether the tree has FINISHED is deliberately NOT asked here any more. It
                // used to be, in a read of its own, and the rules were then read in further
                // reads - so "the tree was finished" and "these are its rules" were statements
                // about different instants. The readiness now comes back from the same
                // boundary as the rules, which is the only place it can be true of the same
                // tree.
                return Optional.of(new AddressOnlyAuthority(id, entryId));
            }
            handedOver = true;
            return Optional.of(new LiveComparisonAuthority(engine, view, id, entryId, lease));
        }
        finally
        {
            if (!handedOver)
            {
                // Every path that does not hand out a TREE-READING authority gives the lease
                // back here; only the authority that reads the tree owns one, and it closes it
                // itself.
                lease.close();
            }
        }
    }

    /**
     * A comparison that named itself and can say nothing else.
     * <p>
     * It exists because "which projects is this comparison over" and "is this rule legal on that
     * node" are answered by different parts of the platform: the first by the handle's three
     * descriptors, the second by a tree that has to be FINISHED. When the second is unavailable
     * the first still is, and a write that needs only the address - a zip, which is addressed by
     * the project triple - has no reason to fail. Holding nothing, it closes to nothing.
     */
    private static final class AddressOnlyAuthority
        implements MergeRuleAuthority
    {
        private final String comparisonId;

        private final String mergeRulesEntryId;

        AddressOnlyAuthority(String comparisonId, String mergeRulesEntryId)
        {
            this.comparisonId = comparisonId;
            this.mergeRulesEntryId = mergeRulesEntryId;
        }

        @Override
        public String comparisonId()
        {
            return comparisonId;
        }

        @Override
        public String mergeRulesEntryId()
        {
            return mergeRulesEntryId;
        }

        /**
         * {@inheritDoc}
         * <p>
         * The reading that carries no verdict, and it is an ANSWER rather than a silence: this
         * comparison exists and its tree could not be read, so nothing here refuses a decision and
         * nothing here accepts one. The caller reports NOT VALIDATED, or refuses the write when a
         * checked one was asked for - never an illegal-rule refusal drawn from a tree nobody read.
         */
        @Override
        public RuleSnapshot rulesFor(Collection<List<String>> nodePaths)
        {
            return RuleSnapshot.unreadable();
        }
    }

    /**
     * Answers which rules a node allows, from one live comparison, through the read-only view.
     *
     * <p>Every lookup runs inside {@link ComparisonEngine.Inspection#read} - the comparison tree lives in the
     * comparison's OWN BM store, so a project transaction is the wrong boundary (CLAUDE.md don't
     * #1) - and nothing from that store escapes: only rule literals come back.</p>
     */
    private static final class LiveComparisonAuthority
        implements MergeRuleAuthority
    {
        private final ComparisonEngine engine;

        private final ComparisonView view;

        private final String comparisonId;

        private final String mergeRulesEntryId;

        /** Held for the whole validation pass, so the idle sweep cannot reclaim it mid-read. */
        private final ComparisonSessionRegistry.Lease lease;

        LiveComparisonAuthority(ComparisonEngine engine, ComparisonView view, String comparisonId,
            String mergeRulesEntryId, ComparisonSessionRegistry.Lease lease)
        {
            this.engine = engine;
            this.view = view;
            this.comparisonId = comparisonId;
            this.mergeRulesEntryId = mergeRulesEntryId;
            this.lease = lease;
        }

        @Override
        public String comparisonId()
        {
            return comparisonId;
        }

        @Override
        public String mergeRulesEntryId()
        {
            return mergeRulesEntryId;
        }

        @Override
        public void close()
        {
            // Lease.close() is idempotent, so a caller that closes in a finally AND in a
            // try-with-resources cannot decrement the count twice and expose a live read.
            lease.close();
        }

        /**
         * {@inheritDoc}
         * <p>
         * ONE {@code engine.read}, and everything the verdict rests on comes out of it: the root's
         * own status, and the rules at every address that resolved. Inside it the tree is walked
         * ONCE along the requested chains rather than descended from the root once per address -
         * a file built from {@code basedOn} can carry hundreds of them, and repeating the descent
         * inside a single boundary would hold that boundary open for a multiple of the work it
         * needs. Nothing from the comparison's store leaves: only rule literals come back.
         */
        @Override
        public RuleSnapshot rulesFor(Collection<List<String>> nodePaths)
        {
            Map<List<String>, List<String>> byFull = addressable(nodePaths);
            RuleSnapshot snapshot = engine.inspection().read(view, "Read the rules a comparison allows", //$NON-NLS-1$
                (transaction, monitor) -> readSnapshot(byFull));
            // The facade answers null only if the platform handed the task back without running
            // it; that is not a reading either, so it degrades to the one that refuses nothing.
            return snapshot == null ? RuleSnapshot.unreadable() : snapshot;
        }

        /**
         * The addresses this pass will answer for, each mapped to the chain BELOW the root that
         * the walk matches. An address that is not rooted at {@link MergeRulesDocument#ROOT_KEY}
         * is dropped here: it addresses nothing the walk could reach, so it comes back absent,
         * which the caller renders as "the comparison has no such node".
         *
         * @param nodePaths the full key chains
         * @return full chain to relative chain, in the order they were asked
         */
        private static Map<List<String>, List<String>> addressable(Collection<List<String>> nodePaths)
        {
            Map<List<String>, List<String>> byFull = new LinkedHashMap<>();
            if (nodePaths == null)
            {
                return byFull;
            }
            for (List<String> path : nodePaths)
            {
                if (path != null && !path.isEmpty()
                    && MergeRulesDocument.ROOT_KEY.equals(path.get(0)))
                {
                    byFull.put(new ArrayList<>(path),
                        new ArrayList<>(path.subList(1, path.size())));
                }
            }
            return byFull;
        }

        /** The one reading: the tree's own status and the rules at every address that resolved. */
        private RuleSnapshot readSnapshot(Map<List<String>, List<String>> byFull)
        {
            ComparisonNode root = view.nodes().rootNode();
            if (root == null || view.nodes().topNodeStatus(root.bmGetId()) != ComparisonNodeStatus.FINISHED)
            {
                // Read HERE and not before: the status and the rules below it are one observation
                // of one tree, which is the whole point of the batch.
                return RuleSnapshot.unreadable();
            }
            Map<List<String>, ComparisonNode> found =
                findNodes(root, byFull.values(), this::featureNameOf);
            Map<List<String>, List<String>> allowed = new LinkedHashMap<>();
            for (Map.Entry<List<String>, List<String>> asked : byFull.entrySet())
            {
                ComparisonNode node = found.get(asked.getValue());
                if (node != null)
                {
                    // Absent from the map is "no such node"; an EMPTY list is "the node is here and
                    // offers no choice". allowedRulesOf keeps the two apart.
                    allowed.put(asked.getKey(),
                        allowedRulesOf(node, view.merge().availableMergeRules(node)));
                }
            }
            return RuleSnapshot.of(allowed);
        }

        private String featureNameOf(ComparisonNode node)
        {
            EStructuralFeature feature = view.matches().relatedFeature(node);
            return feature == null ? null : feature.getName();
        }
    }

}
