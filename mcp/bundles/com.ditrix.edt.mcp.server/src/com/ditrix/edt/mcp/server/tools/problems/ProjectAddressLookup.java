/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.problems;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.eclipse.core.resources.IProject;

import com.ditrix.edt.mcp.server.host.Log;
import com._1c.g5.v8.bm.integration.IBmModel;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.FormMemberAddress;
import com.ditrix.edt.mcp.server.utils.FormElementWriter;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.ReferencedTopObjects;
import com.ditrix.edt.mcp.server.utils.SubsystemUtils;

import com.ditrix.edt.mcp.server.tools.problems.AddressLookup.ProjectResolution;
import com.ditrix.edt.mcp.server.tools.problems.ProblemFormScope.DeferredMember;

/** Resolves addresses in a project, deferring form reads until after the BM transaction. */
final class ProjectAddressLookup
{
    private ProjectAddressLookup()
    {
    }

    /**
     * Decides every candidate address against THIS project, mapping the ones that resolve to the
     * spelling(s) that actually resolved here (see {@link ProblemAddressShape#addressProbes},
     * {@link #scopeSpellingsOf} and {@link ProblemFormScope#formMemberScopeSpellings}).
     *
     * <p>The decision is kept per project on purpose: with no {@code projectName} the same requested
     * address is offered to every project in scope, and two projects may legitimately store it under
     * different spellings, each of which must scope the scan IN ITS OWN project. Merging them would
     * let one project's spelling select the other's markers.</p>
     *
     * <p>Two boundaries are used, because a form MEMBER does not live in the mdclass model: every
     * other family is decided inside ONE BM read transaction on this project's model, while a form
     * member is decided afterwards through {@link FormElementWriter#readEditableForm}, which opens
     * its own read transaction on the form CONTENT model. Nesting the two would put a read
     * transaction inside a read transaction, so the member addresses are deferred instead.</p>
     *
     * @param project the project being inspected
     * @param bmModel its BM model
     * @param metadataScope its metadata resolution root
     * @param candidates the addresses to decide
     * @return what this project decided: the spellings that resolved HERE, the addresses it could
     *     not decide at all (the pass threw, or a form's content model could not be read - never a
     *     "does not exist"), and whether any decision completed
     */
    static ProjectResolution resolveInProject(IProject project, IBmModel bmModel,
        MetadataScope metadataScope, List<String> candidates)
    {
        return resolveInProject(project, bmModel, metadataScope, candidates, AddressLookup.Scoping.MARKER_OWNER);
    }

    /**
     * {@link #resolveInProject(IProject, IBmModel, MetadataScope, List)} with the given scoping.
     *
     * @param project the project being inspected
     * @param bmModel its BM model
     * @param metadataScope its metadata resolution root
     * @param candidates the addresses to decide
     * @param scoping what a resolved address scopes the scan to
     * @return what this project decided
     */
    static ProjectResolution resolveInProject(IProject project, IBmModel bmModel,
        MetadataScope metadataScope, List<String> candidates, AddressLookup.Scoping scoping)
    {
        ProjectResolution decided = new ProjectResolution(project.getName());
        List<String> ownedCandidates = new ArrayList<>();
        for (String candidate : candidates)
        {
            if (ProblemProjects.belongsToProjectKind(metadataScope, candidate))
            {
                ownedCandidates.add(candidate);
            }
            else
            {
                // This absence is structural, so a later model failure cannot erase it.
                decided.passCompleted = true;
            }
        }
        if (ownedCandidates.isEmpty())
        {
            return decided;
        }
        List<DeferredMember> deferred = new ArrayList<>();
        try
        {
            BmTransactions.<Void>read(bmModel, "ResolveErrorObjectAddresses", (tx, pm) -> { //$NON-NLS-1$
                for (String fqn : ownedCandidates)
                {
                    resolveCandidate(metadataScope, fqn, scoping, decided.resolved, deferred);
                }
                return null;
            });
        }
        catch (Exception e)
        {
            MetadataNodeResolver.AmbiguousAddressException ambiguous = MetadataNodeResolver.AmbiguousAddressException.in(e);
            if (ambiguous != null)
            {
                // Not an infrastructure failure: the address itself is ambiguous, and saying so is the answer.
                decided.ambiguity = ambiguous.getMessage();
                decided.undecided.addAll(ownedCandidates);
                return decided;
            }
            // Only families this project can own become unknown; the others are already absent.
            Log.error("Failed to resolve " + ProblemFields.PARAM_OBJECT_FQNS + " in project " //$NON-NLS-1$ //$NON-NLS-2$
                + project.getName(), e);
            decided.resolved.clear();
            decided.undecided.addAll(ownedCandidates);
            return decided;
        }

        // Addresses whose ONLY attempt failed to read the form content model. They are undecided,
        // exactly like the addresses of a pass that threw - never "not found".
        resolveDeferredMembers(deferred, decided, member -> {
            try
            {
                return ProblemFormScope.formMemberScopeSpellings(project, metadataScope, member);
            }
            catch (MetadataNodeResolver.AmbiguousAddressException e)
            {
                decided.ambiguity = e.getMessage();
                return null;
            }
        });
        decided.passCompleted = true;
        return decided;
    }

    /**
     * Decides the deferred form-MEMBER probes, running the resolver ONCE per distinct probe.
     *
     * <p>The array comes off the wire, and a form member that resolves to nothing is never recorded
     * in {@code resolved}, so without the memo N entries naming the same missing member opened N
     * content-model read transactions - and N differently spaced spellings of one address still
     * would, because they are distinct strings until canonicalization. The memo is keyed on the
     * PROBE, which is already canonical and type-normalized, so the work is bounded by the number of
     * real addresses asked about while the verdict lists still echo every entry the caller sent.</p>
     *
     * <p>The resolver is injected so a test can COUNT the reads: the bound is the whole point of
     * this method, and a test that could not see the call count would be pinning nothing.</p>
     *
     * @param deferred the member probes to decide, in encounter order
     * @param decided this project's accumulating decision
     * @param resolver decides one probe: the scoping spellings, an empty list for a proven absence,
     *     or {@code null} when the content model could not be read at all
     */
    static void resolveDeferredMembers(List<DeferredMember> deferred, ProjectResolution decided,
        java.util.function.Function<DeferredMember, List<String>> resolver)
    {
        Map<String, List<String>> decidedProbes = new HashMap<>();
        Set<String> asTypedResolved = new HashSet<>();
        Set<String> asTypedUndecided = new HashSet<>();
        for (DeferredMember member : deferred)
        {
            if (asTypedResolved.contains(member.requestFqn))
            {
                // Settled EXACTLY - later yo readings are irrelevant.
                continue;
            }
            // The memo key is case-INSENSITIVE because the member lookup is: four casings of one
            // attribute name are one node, and keying on the raw probe let external input multiply
            // the reads just by varying the case.
            // Locale-INDEPENDENT folding: the member lookup uses equalsIgnoreCase, but
            // toLowerCase() without a locale maps 'I' to a dotless i under tr-TR, so the memo key
            // and the lookup would disagree exactly where they must not.
            String memoKey = member.probeFqn.toLowerCase(Locale.ROOT);
            List<String> spellings = decidedProbes.containsKey(memoKey)
                ? decidedProbes.get(memoKey) : resolver.apply(member);
            decidedProbes.put(memoKey, spellings);
            if (spellings == null)
            {
                decided.undecided.add(member.requestFqn);
                if (member.asTyped)
                {
                    // The address AS TYPED could not be DECIDED. A yo reading that happens to
                    // resolve must not overwrite that: it would answer about a DIFFERENT node while
                    // the one the caller named was never looked at, which is the false verdict this
                    // whole input exists to prevent. Undecided wins, and the call is refused.
                    asTypedUndecided.add(member.requestFqn);
                }
            }
            else if (!spellings.isEmpty() && !asTypedUndecided.contains(member.requestFqn))
            {
                recordMemberResolution(member, decided, spellings, asTypedResolved);
            }
        }
    }

    private static void recordMemberResolution(DeferredMember member, ProjectResolution decided,
        List<String> spellings, Set<String> asTypedResolved)
    {
        // NOT removed from `undecided`: within ONE project a requested address can be
        // both OWNED (one spelling resolved) and UNDECIDED (another spelling's form content
        // could not be read). Letting ownership erase that lost the third state at this
        // seam - the scan was scoped only by the readable spelling, and the markers stored
        // under the unreadable one vanished with no warning and no refusal.
        if (member.asTyped)
        {
            // EXACT-FIRST: as typed it exists, so no yo reading may widen the scope.
            decided.resolved.put(member.requestFqn, new LinkedHashSet<>(spellings));
            asTypedResolved.add(member.requestFqn);
        }
        else
        {
            // Ambiguous: as typed it resolved to nothing, so EVERY yo reading that resolves
            // contributes. Stopping at the first scoped the scan to one of two real forms
            // and called the other's problems absent.
            decided.resolved.computeIfAbsent(member.requestFqn, k -> new LinkedHashSet<>())
                .addAll(spellings);
        }
    }

    /**
     * Decides ONE candidate address inside the open read transaction: the first probe spelling that
     * resolves wins, and a form-MEMBER probe is deferred out of the transaction instead (see
     * {@link #resolveInProject}).
     *
     * @param metadataScope the metadata root to resolve against
     * @param fqn the requested address, as the caller wrote it
     * @param scoping what a resolved address scopes the scan to
     * @param found this project's accumulator: requested address -&gt; the spellings that resolved
     * @param deferred the accumulator of form-member probes to decide after the transaction
     */
    private static void resolveCandidate(MetadataScope metadataScope, String fqn, AddressLookup.Scoping scoping,
        Map<String, Set<String>> found, List<DeferredMember> deferred)
    {
        if (found.containsKey(fqn))
        {
            return;
        }
        // Canonicalize BEFORE the type normalization, not after: normalizeFqn only rewrites the
        // leading TYPE token and copies the rest verbatim, so a segment with stray whitespace would
        // otherwise reach the resolvers untrimmed - and some of them trim internally, which is how a
        // spaced address could resolve while the scan stayed scoped by the spaced spelling.
        String canonical = ProblemAddressShape.canonicalAddress(fqn);
        if (canonical == null)
        {
            // Malformed: it addresses nothing, and must not be repaired into a neighbouring node.
            return;
        }
        List<String> probes = ProblemAddressShape.addressProbes(MetadataTypeUtils.normalizeFqn(canonical));
        for (int i = 0; i < probes.size(); i++)
        {
            String probe = probes.get(i);
            // addressProbes puts the address AS TYPED first; the rest are yo readings of it.
            boolean asTyped = i == 0;
            FormElementWriter.FormMemberRef memberRef = ProblemObjectScope.formMemberRefOf(probe);
            if (memberRef != null)
            {
                deferred.add(new DeferredMember(fqn, probe, memberRef, asTyped, scoping));
            }
            else
            {
                Set<String> storedSet = ProblemObjectScope.resolvedSpellings(metadataScope, probe);
                if (!storedSet.isEmpty())
                {
                    if (asTyped)
                    {
                        // EXACT-FIRST, exactly like the write/delete resolver
                        // (MetadataNodeResolver.resolveExistingWithYoFallback): when the address AS
                        // TYPED resolves, that IS the answer and no yo reading is considered.
                        // Widening here scoped an unambiguous 'Catalog.M[yo]d' onto a sibling
                        // 'Catalog.M[ye]d' the caller never asked about.
                        found.put(fqn, scopeSpellingsOf(storedSet, scoping));
                        return;
                    }
                    // As typed it resolved to NOTHING, so the yo readings are all that is left - and
                    // more than one can be real: with both 'Catalog.M[yo]d' (holding 'V[ye]s') and
                    // 'Catalog.M[ye]d' (holding 'V[yo]s'), 'Catalog.M[yo]d.Attribute.V[yo]s' matches
                    // one by normalizing the ancestor and the other the leaf. Taking whichever came
                    // first scoped the scan to one and called the other's problems absent - a false
                    // clean decided by probe order. Where the input is genuinely ambiguous, every
                    // reading counts.
                    found.computeIfAbsent(fqn, k -> new LinkedHashSet<>())
                        .addAll(scopeSpellingsOf(storedSet, scoping));
                }
            }
        }
    }

    /**
     * The scan-scoping spellings of ONE resolved non-form address: the spelling that really
     * resolved, plus the node EDT actually reports its problems on when the address names a MEMBER
     * (see {@link #markerOwnerFqn}).
     *
     * @param resolvedFqns the spellings that resolved
     * @param scoping whether the owner node is added
     * @return the spellings, in order, without duplicates
     */
    private static Set<String> scopeSpellingsOf(Set<String> resolvedFqns, AddressLookup.Scoping scoping)
    {
        Set<String> spellings = new LinkedHashSet<>();
        for (String resolvedFqn : resolvedFqns)
        {
            spellings.add(resolvedFqn);
            String owner = scoping == AddressLookup.Scoping.MARKER_OWNER ? markerOwnerFqn(resolvedFqn) : null;
            if (owner != null)
            {
                spellings.add(owner);
            }
        }
        return spellings;
    }

    /**
     * The node a MEMBER address' problems are really reported on, or {@code null} when the address
     * already names that node itself.
     *
     * <p>{@link com._1c.g5.v8.dt.validation.marker.Marker#getObjectPresentation()} - the ONLY thing this filter can compare against -
     * names the object EDT indexed the problem under, and that is never a member inside it. Verified
     * live on EDT 2026.1: an attribute with no type produces two {@code md-legacy-emf-check} markers
     * whose presentation is the OWNING catalog ({@code Catalog.Catalog}), and a form item's dangling
     * event handler produces a {@code form-legacy-check-event-handler} marker on the form CONTENT
     * object ({@code Catalog.Catalog.Form.ItemForm.Form}) - in neither case is the member itself in
     * the presentation. The member detail lives in {@code Marker#getLocation()}, which this filter
     * deliberately does not read (matching it is a separate feature - see the XDTO note in
     * {@link ProblemObjectScope#unsupportedAddressReason}).</p>
     *
     * <p>So a member address scoped by its own spelling alone matches NOTHING and hands the caller
     * {@code objectsResolved} next to a clean report - the false-clean this input exists to
     * prevent. Scoping by the owning node instead widens the answer to that node's problems, which
     * is visible in every row's Location and never hides one.</p>
     *
     * <p>Referenced top objects are marker roots too: their contained members use the file owner
     * declared by the shared metadata grammar, while a Table/Cube address itself stays exact.</p>
     *
     * @param normFqn the type-normalized address that resolved
     * @return the owning node's address, or {@code null} when {@code normFqn} is already it
     */
    static String markerOwnerFqn(String normFqn)
    {
        // A Subsystem chain IS the addressed node - a nested subsystem is a top object of its own.
        if (SubsystemUtils.parseSubsystemPath(normFqn) != null)
        {
            return null;
        }
        // A FORM object's own presentation already starts with its address ("....ItemForm.Form").
        if (FormMemberAddress.parseFormPath(normFqn) != null)
        {
            return null;
        }
        String[] parts = Objects.requireNonNull(normFqn).split("\\."); //$NON-NLS-1$
        if (parts.length <= 2)
        {
            // Type.Name is the object itself, and a one-segment address names nothing narrower.
            return null;
        }
        String owner = ReferencedTopObjects.fileOwnerFqn(normFqn);
        return normFqn.equals(owner) ? null : owner;
    }
}
