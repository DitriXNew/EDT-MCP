/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.problems;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.core.resources.IProject;

import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com.ditrix.edt.mcp.server.utils.BmModelResolver;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.ProjectContext;

/** Selects workspace projects and classifies exact addresses before opening the models. */
final class AddressLookup
{
    private AddressLookup()
    {
    }

    // ============================================================================================
    // objectFqns - the EXACT address filter
    // ============================================================================================

    /** What a resolved address scopes a scan to. */
    enum Scoping
    {
        /**
         * The address, its descendants and the node EDT reports a member's problems on
         * ({@link ProjectAddressLookup#markerOwnerFqn}, the owning form): a problem marker names that node, never
         * the member, so the problems tools scoped by the member alone would answer a false all-clear.
         */
        MARKER_OWNER,
        /** The address and its descendants only: a search hit names the file's own owner. */
        EXACT
    }

    /**
     * The per-request outcome of resolving every {@code objectFqns} entry: the entries that
     * resolved (and therefore scope the marker scan), the ones that resolve to nothing, and the
     * ones this filter cannot scope. Each list keeps the caller's request order and the caller's
     * own spelling, so a machine consumer can match a verdict back to what it sent.
     */
    static final class AddressResolution
    {
        final List<String> resolved = new ArrayList<>();
        final List<String> notFound = new ArrayList<>();
        final List<Map<String, String>> unsupported = new ArrayList<>();
        /**
         * The spellings that scope the marker scan, kept PER PROJECT: project name -&gt; every
         * spelling that resolved THERE (the requested address unless a yo-fallback, a handler's
         * other event spelling or a predefined item's stored name applied, in which case the STORED
         * one is here too, plus the owner node EDT actually reports a member's problems on - see
         * {@link ProjectAddressLookup#markerOwnerFqn}).
         *
         * <p>Per PROJECT, deliberately not one global set: with no {@code projectName} the same
         * requested address can legitimately resolve to DIFFERENT stored spellings in different
         * projects ({@code Catalog.M[yo]d} stored yo-normalized in one project and verbatim in
         * another). A single merged set would apply project A's spelling to project B's markers,
         * silently dropping every problem B stores under its own spelling. A project that resolved
         * NOTHING is absent from this map and contributes no marker at all: an exact address is a
         * claim about one node, and a project the node does not live in cannot own its problems.</p>
         *
         * <p>Internal only: the wire keeps the caller's spelling.</p>
         */
        final Map<String, Set<String>> scopeByProject = new LinkedHashMap<>();
        /**
         * Addresses that DID resolve but whose report cannot be complete: requested address -&gt; the
         * projects that could not be consulted about it (closed, still indexing, unreadable). Their
         * problems on that address, if any, are missing from the report, and that has to be said -
         * a partial answer must not read as a full one.
         */
        final Map<String, Set<String>> incompleteFor = new LinkedHashMap<>();
        /** A ready JSON refusal when resolution or the resulting scan could not support an answer. */
        String error;
    }

    /**
     * What ONE project could decide about the requested addresses: the spellings that resolved
     * HERE, the addresses this project could not decide at all, and whether it contributed any
     * completed decision.
     *
     * <p>The undecided set is per ADDRESS on purpose. A single "was anything inspected" flag cannot
     * separate "inspected and absent" from "nobody could look": with no {@code projectName} one
     * project whose form content model is unreadable leaves its addresses undecided while another
     * project completes normally, and a request-wide flag would then let those undecided addresses
     * be reported as {@code objectsNotFound} - the very false verdict this input exists to
     * prevent.</p>
     */
    static final class ProjectResolution
    {
        /** The name of the project this decision belongs to (the key of the per-project scope). */
        final String projectName;
        /** Requested address -&gt; the spellings that resolved in THIS project. */
        final Map<String, Set<String>> resolved = new LinkedHashMap<>();
        /** Requested addresses this project could not decide (infrastructure failure, never absence). */
        final Set<String> undecided = new LinkedHashSet<>();
        /** Whether this project contributed any completed decision. */
        boolean passCompleted;
        /**
         * The resolver's message when an address named two nodes that differ only in case (a nested
         * form's owner, #1149): the call is refused with it, never reported as undecided.
         */
        String ambiguity;

        ProjectResolution(String projectName)
        {
            this.projectName = projectName;
        }
    }

    /**
     * The UNIVERSE of projects an {@code objectFqns} entry is judged against: the named project, or
     * every workspace project - CLOSED ones included.
     *
     * <p>A closed project used to be dropped here, which quietly made it invisible to the whole
     * verdict: it was never asked, so it never disagreed, and an address that lives only in it came
     * back as {@code objectsNotFound} while its persisted markers were dropped from the scan. Being
     * unable to consult a project is not the same fact as that project not holding the address, so
     * it stays in the universe and is classified as UNDECIDED like any other unreadable project (see
     * {@link ProblemProjects#projectDecision}).</p>
     *
     * @param projectName the project filter, may be {@code null}/empty for all projects
     * @return the projects to judge against (never {@code null}; possibly empty)
     */
    static List<IProject> exactScopeProjects(String projectName)
    {
        if (projectName != null && !projectName.isEmpty())
        {
            ProjectContext ctx = ProjectContext.of(projectName);
            return ctx.exists() ? Collections.singletonList(ctx.project())
                : Collections.<IProject> emptyList();
        }
        return exactScopeProjects(ProjectContext.allProjects());
    }

    /**
     * The workspace half of {@link #exactScopeProjects(String)}, taking the project list so the
     * membership rule is testable without a live workspace.
     *
     * <p>The rule is deliberately "everything": OPEN or CLOSED, EDT or not. Filtering here is what
     * made a closed project invisible to the verdict; the classification into
     * OWNS / ABSENT / UNKNOWN belongs to {@link ProblemProjects#projectDecision}, which is the single place that
     * may decide a project contributes nothing.</p>
     *
     * @param allProjects every project in the workspace
     * @return the universe to judge against (never {@code null})
     */
    static List<IProject> exactScopeProjects(IProject[] allProjects)
    {
        List<IProject> scope = new ArrayList<>();
        if (allProjects != null)
        {
            Collections.addAll(scope, allProjects);
        }
        return scope;
    }

    /**
     * Reaches a verdict for every requested address. An address that resolves in ANY inspected
     * project counts as resolved; one that resolves nowhere is reported as missing.
     *
     * <p>The whole answer is refused (via {@link AddressResolution#error}) when NO project in scope
     * could be inspected: without a readable model every address would be declared missing, which
     * is exactly the false verdict this input exists to avoid.</p>
     *
     * @param objectFqns the requested addresses, in request order
     * @param scope the projects to resolve in
     * @param bmModelManager the BM model manager, may be {@code null}
     * @return the resolution (never {@code null})
     */
    static AddressResolution resolveAddresses(List<String> objectFqns, List<IProject> scope,
        IBmModelManager bmModelManager)
    {
        return resolveAddresses(objectFqns, scope, bmModelManager, Scoping.MARKER_OWNER);
    }

    /**
     * {@link #resolveAddresses(List, List, IBmModelManager)} with the given scoping.
     *
     * @param objectFqns the requested addresses, in request order
     * @param scope the projects to resolve in
     * @param bmModelManager the BM model manager, may be {@code null}
     * @param scoping what a resolved address scopes the scan to
     * @return the resolution (never {@code null})
     */
    static AddressResolution resolveAddresses(List<String> objectFqns, List<IProject> scope,
        IBmModelManager bmModelManager, Scoping scoping)
    {
        AddressResolution resolution = new AddressResolution();

        List<String> candidates = new ArrayList<>();
        List<String> resolvable = classifyRequestedAddresses(objectFqns, resolution, candidates);
        if (candidates.isEmpty())
        {
            return resolution;
        }

        List<ProjectResolution> perProject = new ArrayList<>();
        for (IProject project : scope)
        {
            IBmModel bmModel = null;
            MetadataScope metadataScope = null;
            if (project.isOpen())
            {
                // Only an OPEN project can be asked; a closed one goes straight to the unreadable
                // branch instead of being probed (and instead of being silently dropped).
                bmModel = bmModelManager != null ? BmModelResolver.resolve(project, bmModelManager).getModel() : null;
                ProjectContext.ConfigurationResult rootResult =
                    ProjectContext.of(project.getName()).resolveMetadataRoot();
                metadataScope = rootResult.scope();
                if (metadataScope == null)
                {
                    // Preserve the project kind when root resolution failed, because it decides
                    // whether an external-object address is absent or merely unreadable.
                    metadataScope = MetadataScope.of(project, rootResult.configuration());
                }
            }
            ProjectResolution decided = ProblemProjects.projectDecision(project, bmModel, metadataScope, resolvable,
                scoping);
            if (decided != null)
            {
                perProject.add(decided);
            }
        }
        AddressDecisions.foldProjectDecisions(resolution, candidates, resolvable, perProject);
        return resolution;
    }

    /**
     * Splits the requested addresses by what can be decided WITHOUT a model, before any project is
     * consulted.
     *
     * <p>Three outcomes, and the order between them is the point:</p>
     * <ul>
     *   <li>an XDTO MEMBER is {@code objectsUnsupported} - a family this filter cannot scope at
     *       all;</li>
     *   <li>an address whose SHAPE is impossible ({@link ProblemAddressShape#possibleAddressShape}) stays a candidate,
     *       so it still gets a verdict and keeps its place in request order, but is NOT offered to
     *       any project. It is already settled: no configuration anywhere could hold it;</li>
     *   <li>everything else is resolvable and goes to the projects.</li>
     * </ul>
     *
     * <p>Withholding the impossible ones is what keeps model-INDEPENDENT knowledge above
     * model-DEPENDENT uncertainty. Handing them to the projects meant one closed or still-indexing
     * project marked them "undecided", and a call that should have named the typo was refused
     * instead - the same inversion that once made an external-objects project look unreadable
     * rather than incapable.</p>
     *
     * @param objectFqns the requested addresses, in request order
     * @param resolution the resolution being filled (its {@code unsupported} list is populated here)
     * @param candidates out-parameter: every address that still needs a verdict, in request order
     * @return the subset the projects are actually asked about
     */
    static List<String> classifyRequestedAddresses(List<String> objectFqns,
        AddressResolution resolution, List<String> candidates)
    {
        List<String> resolvable = new ArrayList<>();
        for (String fqn : objectFqns)
        {
            // A MALFORMED address is never "unsupported" - it addresses nothing at all, so it must
            // reach the ordinary not-found verdict rather than a family-level explanation.
            String canonical = ProblemAddressShape.canonicalAddress(fqn);
            String unsupportedReason = canonical == null ? null : ProblemObjectScope.unsupportedAddressReason(canonical);
            if (unsupportedReason != null)
            {
                Map<String, String> entry = new LinkedHashMap<>();
                entry.put("fqn", fqn); //$NON-NLS-1$
                entry.put("reason", unsupportedReason); //$NON-NLS-1$
                resolution.unsupported.add(entry);
                continue;
            }
            candidates.add(fqn);
            if (ProblemAddressShape.possibleAddressShape(fqn))
            {
                resolvable.add(fqn);
            }
        }
        return resolvable;
    }
}
