/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.problems;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com.ditrix.edt.mcp.server.utils.ObjectScopeFilter;

import com.ditrix.edt.mcp.server.tools.problems.AddressLookup.AddressResolution;

/**
 * The {@code objectFqns} filter for a tool outside get_project_errors: each address is resolved against the
 * model of every project in scope (bilingual tokens, programmatic Names, the yo fallback), and each project is then
 * matched by the spellings that resolved THERE, at a segment boundary, through {@link ObjectScopeFilter}. The
 * verdicts are get_project_errors' own. A marker scope also takes the owner a member's markers are reported on; a
 * search scope is the address and its descendants only.
 */
public final class ExactObjectScope
{
    private final AddressResolution resolution;
    private final Map<String, Set<String>> variantsByProject;
    private final String errorJson;

    private ExactObjectScope(AddressResolution resolution, String errorJson)
    {
        this.resolution = resolution;
        this.variantsByProject = AddressProblemReport.filterVariantsByProject(resolution.scopeByProject);
        this.errorJson = errorJson;
    }

    /**
     * Resolves the addresses for a marker scan, in the named project or in every workspace project. Opens its own BM
     * reads.
     *
     * @param projectName the project, or {@code null}/empty for every project
     * @param objectFqns the requested addresses, cleaned, in request order
     * @return the scope; check {@link #errorJson()} first
     */
    public static ExactObjectScope forMarkers(String projectName, List<String> objectFqns)
    {
        return resolve(projectName, objectFqns, AddressLookup.Scoping.MARKER_OWNER);
    }

    /**
     * Resolves the addresses for a search: a template does not select its sibling. Opens its own BM reads.
     *
     * @param projectName the project, or {@code null}/empty for every project
     * @param objectFqns the requested addresses, cleaned, in request order
     * @return the scope; check {@link #errorJson()} first
     */
    public static ExactObjectScope forSearch(String projectName, List<String> objectFqns)
    {
        return resolve(projectName, objectFqns, AddressLookup.Scoping.EXACT);
    }

    private static ExactObjectScope resolve(String projectName, List<String> objectFqns,
        AddressLookup.Scoping scoping)
    {
        AddressResolution resolution = AddressLookup.resolveAddresses(objectFqns,
            AddressLookup.exactScopeProjects(projectName), EdtAccess.projects().getBmModelManager(), scoping);
        String error = resolution.error;
        if (error == null && resolution.resolved.isEmpty()
            && (!resolution.notFound.isEmpty() || !resolution.unsupported.isEmpty()))
        {
            error = ToolResult.error(AddressProblemReport.unscannableRefusal(resolution)).toJson();
        }
        return new ExactObjectScope(resolution, error);
    }

    /** @return the refusal when nothing could be scanned, else {@code null} */
    public String errorJson()
    {
        return errorJson;
    }

    /**
     * @param projectName a project in scope
     * @return its variants for {@link ObjectScopeFilter} with {@code exactScope}, or {@code null} when the project
     *     resolved nothing and contributes nothing
     */
    public Set<String> variantsFor(String projectName)
    {
        return ProblemMarkers.objectsForProject(variantsByProject, Collections.<String> emptySet(), projectName);
    }

    /** @return the addresses that resolved, as requested */
    public List<String> resolved()
    {
        return Collections.unmodifiableList(resolution.resolved);
    }

    /** @return the addresses that resolve to nothing */
    public List<String> notFound()
    {
        return Collections.unmodifiableList(resolution.notFound);
    }

    /** @return {@code {fqn, reason}} for each address this filter cannot scope */
    public List<Map<String, String>> unsupported()
    {
        return Collections.unmodifiableList(resolution.unsupported);
    }

    /**
     * Appends the not-found, unsupported and incomplete-scope notes, worded as get_project_errors words them.
     *
     * @param md the Markdown builder
     */
    public void appendWarnings(StringBuilder md)
    {
        ProblemWarnings.appendObjectsNotFoundWarning(md, resolution.notFound);
        ProblemWarnings.appendObjectsUnsupportedWarning(md, resolution.unsupported);
        ProblemWarnings.appendIncompleteScopeWarning(md, resolution.incompleteFor);
    }
}
