/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.problems;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;

import org.eclipse.core.resources.IProject;

import com._1c.g5.v8.bm.integration.IBmModel;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.ProjectContext;

import com.ditrix.edt.mcp.server.tools.problems.AddressLookup.ProjectResolution;

/** Determines which requested addresses a given project can own. */
final class ProblemProjects
{
    private ProblemProjects()
    {
    }

    /**
     * The three project natures 1C:EDT gives a project that can hold metadata. Declared by
     * {@code com._1c.g5.v8.dt.core} (verified against the installed EDT 2026.1) - a workspace
     * project carrying none of them is an ordinary Eclipse/Java/Maven project.
     *
     * <p>The nature is read from the project description, NOT from the model, on purpose: an EDT
     * project that is still indexing - or one that is CLOSED - has no readable BM model but already
     * carries its nature, which is exactly the case that must be told apart from a non-EDT
     * project.</p>
     */
    private static final List<String> V8_CONFIGURATION_NATURES = Arrays.asList(
        "com._1c.g5.v8.dt.core.V8ConfigurationNature", //$NON-NLS-1$
        "com._1c.g5.v8.dt.core.V8ExtensionNature"); //$NON-NLS-1$

    /**
     * The EDT nature of a project that holds EXTERNAL objects (external reports / data processors).
     *
     * <p>It is a 1C:EDT project, but its addressable roots are standalone external data processors
     * and reports rather than a {@link com._1c.g5.v8.dt.metadata.mdclass.Configuration}. Configuration-only families are absent there;
     * its own external-object families require the project's root set to be readable.</p>
     */
    private static final List<String> V8_EXTERNAL_OBJECTS_NATURE = Collections.singletonList(
        "com._1c.g5.v8.dt.core.V8ExternalObjectsNature"); //$NON-NLS-1$

    /**
     * What ONE project in scope contributes to the request: a real resolve pass when its model is
     * readable, an UNDECIDED verdict when it is a 1C:EDT project whose model is not (yet) readable,
     * and {@code null} when it is not an EDT project at all and is legitimately skipped.
     *
     * <p>The whole per-project branch lives here, and not inline in the scope loop, so the choice
     * between "skip" and "undecided" is exercised by tests rather than only reasoned about.</p>
     *
     * @param project the project in scope
     * @param bmModel its BM model, or {@code null} when it could not be obtained
     * @param metadataScope its metadata root, or {@code null} when it could not be resolved
     * @param candidates the addresses this request is asking about
     * @return this project's decision, or {@code null} when it contributes nothing at all
     */
    static ProjectResolution projectDecision(IProject project, IBmModel bmModel,
        MetadataScope metadataScope, List<String> candidates)
    {
        return projectDecision(project, bmModel, metadataScope, candidates, AddressLookup.Scoping.MARKER_OWNER);
    }

    /**
     * {@link #projectDecision(IProject, IBmModel, MetadataScope, List)} with the given scoping.
     *
     * @param project the project in scope
     * @param bmModel its BM model, or {@code null} when it could not be obtained
     * @param metadataScope its metadata root, or {@code null} when it could not be resolved
     * @param candidates the addresses this request is asking about
     * @param scoping what a resolved address scopes the scan to
     * @return this project's decision, or {@code null} when it contributes nothing at all
     */
    static ProjectResolution projectDecision(IProject project, IBmModel bmModel,
        MetadataScope metadataScope, List<String> candidates, AddressLookup.Scoping scoping)
    {
        if (bmModel == null || metadataScope == null || metadataScope.externalRootUnavailable()
            || (!metadataScope.isExternalObjects() && metadataScope.configuration() == null))
        {
            // It cannot answer - but WHY decides everything (see unreadableProjectDecision).
            return unreadableProjectDecision(project, metadataScope, candidates);
        }
        return ProjectAddressLookup.resolveInProject(project, bmModel, metadataScope, candidates, scoping);
    }

    /**
     * What a project whose metadata root could NOT be read contributes to the request.
     *
     * <p>"No configuration" has THREE causes and they are three different facts. Collapsing any two
     * of them is what produced this defect twice:</p>
     * <ul>
     *   <li><b>Not a 1C:EDT project</b> (ordinary Eclipse/Java/Maven): it has no BM model BY
     *       DEFINITION and cannot hold 1C metadata. It leaves the universe ({@code null}) - treating
     *       it as undecidable would let ONE such project mute the missing-address report for the
     *       whole workspace.</li>
     *   <li><b>An EXTERNAL OBJECTS project whose root cannot be read</b>. Configuration-only
     *       families are structurally ABSENT there, while addresses rooted in a standalone external
     *       object stay UNDECIDED because the project's own roots were never inspected.</li>
     *   <li><b>A configuration / extension project that is not readable now</b> - still indexing,
     *       or closed. Its configuration families stay UNDECIDED, while standalone external-object
     *       families are structurally ABSENT there.</li>
     * </ul>
     *
     * <p>Natures that cannot be determined at all fall into the LAST bucket: unknowable is never
     * evidence that a project holds nothing. Nor does the nature list overrule the scope: a
     * project whose Configuration was read IS a 1C:EDT project, and only a project with no such
     * evidence is judged by its descriptor.</p>
     *
     * @param project the in-scope project whose configuration could not be read
     * @param metadataScope the project's metadata scope, when its kind could be resolved
     * @param candidates the addresses this request is asking about
     * @return an UNDECIDED resolution, an ABSENT (completed, empty) one, or {@code null} to leave
     *     the universe entirely
     */
    static ProjectResolution unreadableProjectDecision(IProject project, MetadataScope metadataScope,
        List<String> candidates)
    {
        Set<String> natures = ProjectContext.naturesOf(project);
        boolean externalObjects = metadataScope != null && metadataScope.isExternalObjects();
        if (!externalObjects && natures != null)
        {
            externalObjects = containsAny(natures, V8_EXTERNAL_OBJECTS_NATURE);
        }
        if (externalObjects)
        {
            return unreadableKnownProjectKindDecision(project, candidates, true);
        }
        // A project that HANDED OVER a Configuration is a 1C:EDT project by evidence, whatever
        // its .project descriptor lists: the nature allowlist is the fallback for a root that
        // could not be read, never a veto over a root that was.
        boolean holdsConfiguration = metadataScope != null && metadataScope.configuration() != null;
        if (holdsConfiguration || (natures != null && containsAny(natures, V8_CONFIGURATION_NATURES)))
        {
            return unreadableKnownProjectKindDecision(project, candidates, false);
        }
        if (natures != null)
        {
            // Not a 1C:EDT project at all.
            return null;
        }
        // Its project kind is unknowable, so no family can be excluded safely.
        ProjectResolution unreadable = new ProjectResolution(project.getName());
        unreadable.undecided.addAll(candidates);
        return unreadable;
    }

    /** Whether the address is rooted in a standalone external-object family. */
    private static boolean isStandaloneAddress(String fqn)
    {
        String canonical = ProblemAddressShape.canonicalAddress(fqn);
        if (canonical == null)
        {
            return false;
        }
        int dot = canonical.indexOf('.');
        String typeToken = dot < 0 ? canonical : canonical.substring(0, dot);
        MetadataTypeUtils.MetadataTypeInfo info = MetadataTypeUtils.resolve(typeToken);
        return info != null && info.isStandalone();
    }

    /** Decides incompatible families before an unreadable project root can obscure them. */
    private static ProjectResolution unreadableKnownProjectKindDecision(IProject project,
        List<String> candidates, boolean externalObjects)
    {
        ProjectResolution decided = new ProjectResolution(project.getName());
        for (String candidate : candidates)
        {
            if (isStandaloneAddress(candidate) == externalObjects)
            {
                decided.undecided.add(candidate);
            }
            else
            {
                decided.passCompleted = true;
            }
        }
        return decided;
    }

    /** Whether this project kind can own the address family. */
    static boolean belongsToProjectKind(MetadataScope metadataScope, String fqn)
    {
        return metadataScope.isExternalObjects() == isStandaloneAddress(fqn);
    }

    /** Whether {@code natures} carries any of {@code wanted}. */
    private static boolean containsAny(Set<String> natures, List<String> wanted)
    {
        for (String nature : wanted)
        {
            if (natures.contains(nature))
            {
                return true;
            }
        }
        return false;
    }
}
