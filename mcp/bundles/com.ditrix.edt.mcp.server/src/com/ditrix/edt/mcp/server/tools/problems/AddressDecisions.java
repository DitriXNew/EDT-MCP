/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.problems;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.ditrix.edt.mcp.server.protocol.ToolResult;

import com.ditrix.edt.mcp.server.tools.problems.AddressLookup.AddressResolution;
import com.ditrix.edt.mcp.server.tools.problems.AddressLookup.ProjectResolution;

/** Combines per-project evidence without treating unreadable projects as misses. */
final class AddressDecisions
{
    private AddressDecisions()
    {
    }

    /**
     * The state of ONE (address, project) pair - the real unit of this filter's knowledge.
     *
     * <p>Everything the tool answers is an aggregation of these. Tracking the state per ADDRESS
     * alone (or per RUN) is what produced three separate defects in a row: a project that could not
     * be consulted disappeared from the verdict, from the scan scope, or from both, and the answer
     * still looked complete.</p>
     */
    enum AddressState
    {
        /** The project was inspected and HOLDS the address. */
        OWNS,
        /** The project was inspected and does NOT hold the address. */
        ABSENT,
        /** The project could not be consulted at all - never evidence of absence. */
        UNKNOWN
    }

    /**
     * The aggregated knowledge about ONE address across every project in the universe.
     *
     * <p>Deliberately separate from the wire shape: {@link #applyWireContract} is the ONLY place
     * that turns this into {@code objectsResolved} / {@code objectsNotFound} / a refusal, so the
     * open question of a fourth {@code objectsUndecided} bucket is a change to that one method and
     * to nothing else.</p>
     */
    static final class AddressKnowledge
    {
        /** Names of the projects that HOLD the address. */
        final Set<String> owners = new LinkedHashSet<>();
        /** Names of the projects that could not be consulted about it. */
        final Set<String> unknown = new LinkedHashSet<>();
        /**
         * The address was decided WITHOUT any model - its shape belongs to no supported grammar, so
         * no configuration anywhere could hold it.
         *
         * <p>A TERMINAL verdict, and that is the point of storing it here rather than re-deriving it
         * at each site. This same ordering - knowledge that needs no model outranks the state of the
         * inspection - was got wrong three times in a row, each time in a different place that had
         * to remember it: the project classification, the withholding from projects, and the two
         * inspection guards. As a property of the verdict it cannot be forgotten: every predicate
         * below already accounts for it, so a new consumer inherits the rule instead of re-stating
         * it.</p>
         */
        boolean settledWithoutModel;

        /** The address exists somewhere we could look. */
        boolean isFound()
        {
            return !settledWithoutModel && !owners.isEmpty();
        }

        /**
         * Nobody could decide it: no owner, and at least one project that could not answer. NOT the
         * same as absent - the difference this whole input exists to preserve.
         */
        boolean isUndecided()
        {
            return !settledWithoutModel && owners.isEmpty() && !unknown.isEmpty();
        }

        /** Proven absent: every project in the universe was consulted and none holds it. */
        boolean isAbsent()
        {
            return settledWithoutModel || (owners.isEmpty() && unknown.isEmpty());
        }

        /**
         * Found, but the answer about it cannot be complete: some project could not be consulted, so
         * its problems on this address (if any) are missing from the report. Saying nothing here is
         * how a partial answer used to pass for a full one.
         */
        boolean isIncomplete()
        {
            return !settledWithoutModel && !owners.isEmpty() && !unknown.isEmpty();
        }
    }

    /**
     * Folds every project's own decision into the request-level verdicts.
     *
     * <p>Two stages, on purpose. First the (address, project) states are collected into one
     * {@link AddressKnowledge} per address - the model. Then {@link #applyWireContract} maps that
     * model onto the response. Every completeness decision this tool makes is taken in the second
     * stage and nowhere else: the marker scan is scoped purely from {@link
     * AddressResolution#scopeByProject}, which is filled here, so a project can no longer be dropped
     * from the verdict and from the scan independently.</p>
     *
     * @param resolution the resolution being filled (its {@code unsupported} entries are already in)
     * @param candidates the addresses that need resolution, in request order
     * @param perProject what each project in the universe decided, in scope order
     */
    static void foldProjectDecisions(AddressResolution resolution, List<String> candidates,
        List<String> resolvable, List<ProjectResolution> perProject)
    {
        Map<String, AddressKnowledge> knowledge = new LinkedHashMap<>();
        for (String fqn : candidates)
        {
            AddressKnowledge known = new AddressKnowledge();
            // Settled by shape alone - see classifyRequestedAddresses. Recorded ONCE, here, and
            // honoured by every predicate from now on.
            known.settledWithoutModel = !resolvable.contains(fqn);
            knowledge.put(fqn, known);
        }

        for (ProjectResolution decided : perProject)
        {
            if (decided.ambiguity != null)
            {
                // An ambiguous address refuses the call with the resolver's own message (#1149).
                resolution.error = ToolResult.error(decided.ambiguity).toJson();
                return;
            }
        }
        boolean inspectedAny = false;
        for (ProjectResolution decided : perProject)
        {
            // Structural absence is completed before a model read; a total read failure is not.
            inspectedAny |= decided.passCompleted;
            recordOwners(candidates, knowledge, decided);
            if (decided.resolved.isEmpty())
            {
                continue;
            }
            Set<String> projectScope = new LinkedHashSet<>();
            for (Set<String> spellings : decided.resolved.values())
            {
                projectScope.addAll(spellings);
            }
            resolution.scopeByProject.put(decided.projectName, projectScope);
        }

        applyWireContract(resolution, candidates, knowledge, inspectedAny);
    }

    /**
     * The ONLY mapping from the {@link AddressKnowledge} model onto the response contract.
     *
     * <p>Today: {@code OWNS somewhere} -&gt; {@code objectsResolved}; {@code ABSENT everywhere} -&gt;
     * {@code objectsNotFound}; {@code UNDECIDED} -&gt; the call is REFUSED naming those addresses;
     * {@code INCOMPLETE} (found, but some project could not be consulted) -&gt; reported as a warning
     * next to the results, because the report about that address is a partial one.</p>
     *
     * <p>The undecided verdict has no wire field of its own yet - whether it should become a fourth
     * {@code objectsUndecided} bucket is an open question for the tool's owner. Keeping the mapping
     * in ONE method is what makes that decision a local change: the model above already distinguishes
     * all four outcomes regardless of how they are published.</p>
     *
     * @param resolution the resolution being filled
     * @param candidates the addresses that need resolution, in request order
     * @param knowledge what is known about each address across the whole universe
     * @param inspectedAny whether ANY project contributed a completed decision
     */
    private static void applyWireContract(AddressResolution resolution, List<String> candidates,
        Map<String, AddressKnowledge> knowledge, boolean inspectedAny)
    {
        // Both guards below are about what INSPECTION could not settle, so neither may speak for an
        // address that never needed one. They ask the VERDICT rather than re-deriving the rule:
        // an address settled without a model is neither found nor undecided by construction
        // (AddressKnowledge), so it can no longer be swept up by a guard that forgot about it.
        boolean anythingNeededAModel = false;
        for (String fqn : candidates)
        {
            anythingNeededAModel |= !knowledge.get(fqn).settledWithoutModel;
        }
        if (!inspectedAny && anythingNeededAModel)
        {
            resolution.error = ToolResult.error("Cannot resolve " + ProblemFields.PARAM_OBJECT_FQNS //$NON-NLS-1$
                + ": no project in scope could answer - its metadata model is not readable" //$NON-NLS-1$
                + " (still indexing, closed, or not a 1C:EDT project), or a form's content" //$NON-NLS-1$
                + " model could not be read." //$NON-NLS-1$
                + " Wait for indexing to finish, name an indexed project with projectName," //$NON-NLS-1$
                + " check the state with list_projects, or use the loose '" + ProblemFields.PARAM_OBJECTS //$NON-NLS-1$
                + "' filter, which needs no resolution.").toJson(); //$NON-NLS-1$
            return;
        }

        // An address that resolved NOWHERE but stayed UNDECIDED somewhere is not missing - nobody
        // could look. Reporting it as objectsNotFound is the false verdict this input exists to
        // prevent, so the call is refused instead, exactly as an entirely uninspectable scope is.
        List<String> undecidedMisses = new ArrayList<>();
        for (String fqn : candidates)
        {
            if (knowledge.get(fqn).isUndecided())
            {
                undecidedMisses.add(fqn);
            }
        }
        if (!undecidedMisses.isEmpty())
        {
            resolution.error = ToolResult.error("Cannot decide " + ProblemFields.PARAM_OBJECT_FQNS + ": " //$NON-NLS-1$ //$NON-NLS-2$
                + String.join(", ", undecidedMisses) //$NON-NLS-1$
                + " - a project in scope could not be read (a form's content model, or the whole" //$NON-NLS-1$
                + " resolve pass), so nothing can be said about these addresses. They are NOT" //$NON-NLS-1$
                + " reported as missing, because no project ever decided them." //$NON-NLS-1$
                + " Wait for indexing to finish, name the project that owns them with projectName," //$NON-NLS-1$
                + " check the state with list_projects, or use the loose '" + ProblemFields.PARAM_OBJECTS //$NON-NLS-1$
                + "' filter, which needs no resolution.").toJson(); //$NON-NLS-1$
            return;
        }

        recordResolved(resolution, candidates, knowledge);
    }

    private static void recordOwners(List<String> candidates, Map<String, AddressKnowledge> knowledge,
        ProjectResolution decided)
    {
        for (String fqn : candidates)
        {
            AddressKnowledge known = knowledge.get(fqn);
            // Independent, NOT else-if: owning and being unable to decide can hold at the
            // same time in the same project, and the answer is then a PARTIAL one.
            if (decided.resolved.containsKey(fqn))
            {
                known.owners.add(decided.projectName);
            }
            if (decided.undecided.contains(fqn))
            {
                known.unknown.add(decided.projectName);
            }
            // else: inspected and ABSENT here - it contributes nothing but its own silence.
        }
    }

    private static void recordResolved(AddressResolution resolution, List<String> candidates,
        Map<String, AddressKnowledge> knowledge)
    {
        for (String fqn : candidates)
        {
            AddressKnowledge known = knowledge.get(fqn);
            if (known.isFound())
            {
                // The wire keeps the caller's spelling; the scan uses the per-project spellings.
                resolution.resolved.add(fqn);
                if (known.isIncomplete())
                {
                    // Found, but a project that could hold it too was never consulted: its rows are
                    // missing from the report. Say so instead of letting a partial answer read as a
                    // complete one.
                    resolution.incompleteFor.put(fqn, new LinkedHashSet<>(known.unknown));
                }
            }
            else
            {
                resolution.notFound.add(fqn);
            }
        }
    }
}
