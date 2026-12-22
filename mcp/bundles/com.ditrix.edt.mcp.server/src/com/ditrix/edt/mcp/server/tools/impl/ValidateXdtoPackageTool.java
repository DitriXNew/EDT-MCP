/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import com.ditrix.edt.mcp.server.tools.problems.ProjectProblems;

import java.util.List;
import java.util.Map;

import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.XDTOPackage;

import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.ReferencedTopObjects;
import com.ditrix.edt.mcp.server.utils.Pagination;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker;
import com.ditrix.edt.mcp.server.utils.SkippedChecks;

/**
 * Read-only "validate this XDTO package" verb: runs EDT's OWN validation (the same
 * configuration-problem markers {@code get_project_errors} exposes) scoped to a single
 * {@code XDTOPackage.<Name>} top object, and reframes the result with a one-line verdict.
 * <p>
 * This is a THIN wrapper over {@link ProjectProblems#getProjectErrors}: it does not
 * hand-roll any XDTO validation rule of its own. The {@code objects} filter of
 * {@code get_project_errors}, when passed an {@code XDTOPackage.<Name>} FQN, already scopes to
 * that package's problems (a dangling XDTO type reference surfaces as a marker located at
 * {@code XDTOPackage.<Name>.Package}, which the substring-matched {@code objects} filter picks
 * up), so the only work this tool adds is: resolve + type-check the FQN, delegate, and prepend
 * a verdict line to the returned Markdown table.
 */
public class ValidateXdtoPackageTool implements IMcpTool
{
    private static final String XDTO_PACKAGE = "**XDTO package `"; //$NON-NLS-1$

    public static final String NAME = "validate_xdto_package"; //$NON-NLS-1$

    /** Default result cap when {@code limit} is omitted (mirrors get_project_errors). */
    private static final int DEFAULT_LIMIT = 100;

    /** Markdown heading {@code get_project_errors} emits when no problem matched the filters. */
    private static final String NO_ERRORS_MARKER = "# No Errors Found"; //$NON-NLS-1$

    /**
     * Fragment of the {@code get_project_errors} warning shown when some marker's location could not
     * be resolved (so its package membership could not be decided). When it appears alongside "no
     * problems", the "valid" verdict must be qualified rather than asserted.
     */
    private static final String UNRESOLVED_WARNING_FRAGMENT = "could not be resolved"; //$NON-NLS-1$

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Check an XDTO package for configuration validation problems. Reads the markers EDT " //$NON-NLS-1$
            + "computed EARLIER - it does not validate on demand, so a verdict right after an edit " //$NON-NLS-1$
            + "can be stale; run revalidate_objects first when you need it current. Parameters and " //$NON-NLS-1$
            + "examples: get_tool_guide('validate_xdto_package')."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .stringProperty(McpKeys.PROJECT_NAME,
                "EDT project name (required).", true) //$NON-NLS-1$
            .stringProperty("fqn", //$NON-NLS-1$
                "FQN of the XDTO package to validate, as 'XDTOPackage.<Name>' (required). Must " //$NON-NLS-1$
                + "already exist; list the packages with " //$NON-NLS-1$
                + "get_metadata_objects(metadataType: 'xdtoPackages').", true) //$NON-NLS-1$
            .integerProperty(McpKeys.LIMIT, "Max problem rows to report; default 100, max 1000 (optional)") //$NON-NLS-1$
            .build();
    }

    @Override
    public String execute(Map<String, String> params)
    {
        String err = JsonUtils.requireArguments(params, McpKeys.PROJECT_NAME, "fqn"); //$NON-NLS-1$
        if (err != null)
        {
            return err;
        }

        String projectName = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);
        String fqn = JsonUtils.extractStringArgument(params, "fqn"); //$NON-NLS-1$
        String memberRefusal = ReferencedTopObjects.memberOperationRefusal(NAME, fqn);
        if (memberRefusal != null)
        {
            return ToolResult.error(memberRefusal).toJson();
        }
        int limit = JsonUtils.extractIntArgument(params, McpKeys.LIMIT, DEFAULT_LIMIT);
        limit = Pagination.clampLimit(limit, 1000);

        String building = ProjectStateChecker.buildingErrorOrNull(projectName);
        if (building != null)
        {
            return ToolResult.error(building).toJson();
        }

        ProjectContext.ConfigurationResult resolved = ProjectContext.resolveConfiguration(projectName);
        if (!resolved.ok())
        {
            return resolved.errorJson();
        }
        Configuration config = resolved.configuration();

        String normFqn = MetadataTypeUtils.normalizeFqn(fqn);
        // Yo-fallback resolution (mirrors modify/delete): create_metadata normalizes ё->е in the stored
        // name by default, so validating the ORIGINAL spelling must still find the stored package.
        MetadataNodeResolver.MetadataNode node =
            MetadataNodeResolver.resolveExistingWithYoFallback(config, normFqn).node;
        if (node == null || !(node.object instanceof XDTOPackage))
        {
            return ToolResult.error("Not an XDTOPackage: '" + fqn + "'. validate_xdto_package only " //$NON-NLS-1$ //$NON-NLS-2$
                + "validates an existing XDTO package top object, addressed as 'XDTOPackage.<Name>'. " //$NON-NLS-1$
                + "List the packages with get_metadata_objects(metadataType: 'xdtoPackages'), or " //$NON-NLS-1$
                + "call get_project_errors directly for a general (not XDTO-scoped) problem " //$NON-NLS-1$
                + "query.").toJson(); //$NON-NLS-1$
        }

        // Scope by the RESOLVED package's canonical FQN (not the raw input): this ignores a
        // malformed-but-resolvable literal (e.g. a stray trailing dot) that would otherwise be used
        // verbatim as a filter and match nothing (a false "valid"). Report ALL severities (a
        // severity-filtered "no matches" is NOT a validity guarantee), with EXACT per-package scope
        // (exactScope=true) so a prefix-sharing sibling package's problems are not attributed here.
        String pkgFqn = "XDTOPackage." + ((XDTOPackage)node.object).getName(); //$NON-NLS-1$
        String problems = ProjectProblems.getProjectErrors(projectName, null, null,
            List.of(pkgFqn), limit, false, true);
        return withVerdict(pkgFqn, problems);
    }

    /**
     * Prepends a one-line verdict to the {@code get_project_errors} Markdown result: valid,
     * problems found, or - when nothing matched but a marker's location was unresolvable - undecided,
     * derived from whether it opens with the "No Errors Found" heading. A JSON error payload
     * (e.g. the marker manager being unavailable) is returned verbatim - it is a whole-call
     * failure, not a validation outcome, so it gets no verdict wrapping.
     *
     * @param fqn the validated package FQN (already normalized), echoed in the verdict
     * @param problems the Markdown (or JSON error) returned by {@code getProjectErrors}
     * @return the final Markdown response, or the untouched JSON error
     */
    static String withVerdict(String fqn, String problems)
    {
        if (problems == null || problems.startsWith("{")) //$NON-NLS-1$
        {
            // A ready JSON error (ToolResult.error(...).toJson()) from the delegate: propagate
            // unchanged rather than wrapping a failure in a "valid"/"problems found" verdict.
            return problems;
        }

        StringBuilder md = new StringBuilder();
        if (problems.startsWith(NO_ERRORS_MARKER))
        {
            if (problems.contains(SkippedChecks.PROBLEMS_NOTE_START))
            {
                // EDT skips the checks, so the absence of problems proves nothing.
                md.append(XDTO_PACKAGE).append(fqn).append("`: no problems matched, but EDT skips its checks** " //$NON-NLS-1$
                    + "(see the note below).\n\n"); //$NON-NLS-1$
            }
            else if (problems.contains(UNRESOLVED_WARNING_FRAGMENT))
            {
                // No problem matched, but at least one marker's location was unresolvable, so
                // membership in this package could not be decided - do not assert validity.
                md.append(XDTO_PACKAGE).append(fqn).append("`: no problems matched, but some " //$NON-NLS-1$
                    + "markers could not be checked** — run revalidate_objects and validate again.\n\n"); //$NON-NLS-1$
            }
            else
            {
                md.append(XDTO_PACKAGE).append(fqn).append("` is valid** — no problems reported.\n\n"); //$NON-NLS-1$
            }
        }
        else
        {
            md.append(XDTO_PACKAGE).append(fqn).append("`: problems found**\n\n"); //$NON-NLS-1$
        }
        md.append(problems);
        return md.toString();
    }
}
