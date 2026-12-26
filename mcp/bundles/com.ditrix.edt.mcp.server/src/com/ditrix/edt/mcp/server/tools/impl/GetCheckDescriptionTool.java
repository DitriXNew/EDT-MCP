/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import java.util.Map;

import org.eclipse.core.resources.IProject;

import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com.ditrix.edt.mcp.server.host.Log;
import com.e1c.g5.v8.dt.check.settings.CheckUid;
import com.e1c.g5.v8.dt.check.settings.ICheckRepository;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.utils.CheckDescriptionLoader;
import com.ditrix.edt.mcp.server.utils.CheckIdentifiers;
import com.ditrix.edt.mcp.server.utils.MarkdownUtils;
import com.ditrix.edt.mcp.server.utils.ProjectCheckSettingsSupport;
import com.ditrix.edt.mcp.server.utils.ProjectContext;

/**
 * Tool to get check description by check ID.
 * <p>
 * The descriptions ship with the plugin; see {@link CheckDescriptionLoader}, which also honours
 * the optional checks-folder preference as a per-file override.
 * </p>
 */
public class GetCheckDescriptionTool implements IMcpTool
{
    public static final String NAME = "get_check_description"; //$NON-NLS-1$

    /** Input param: the check id (symbolic dash-cased id or short UID code). */
    private static final String KEY_CHECK_ID = "checkId"; //$NON-NLS-1$

    @Override
    public String getName()
    {
        return NAME;
    }
    
    @Override
    public String getDescription()
    {
        return "Understand an EDT validation rule and how to fix its diagnostic. Parameters and examples: " //$NON-NLS-1$
            + "get_tool_guide('get_check_description')."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .stringProperty(KEY_CHECK_ID,
                "Check id: the symbolic dash-cased id (e.g. 'begin-transaction', " //$NON-NLS-1$
                + "'ql-temp-table-index') OR the short UID code from get_project_errors " //$NON-NLS-1$
                + "(e.g. 'SU23'); a UID is resolved when projectName is also supplied.", true) //$NON-NLS-1$
            .stringProperty("projectName", //$NON-NLS-1$
                "Uses the project's severity instead of the EDT default. Required for a short UID.") //$NON-NLS-1$
            .build();
    }
    
    @Override
    public String getResultFileName(Map<String, String> params)
    {
        String checkId = JsonUtils.extractStringArgument(params, KEY_CHECK_ID);
        if (checkId != null && !checkId.isEmpty())
        {
            return checkId + ".md"; //$NON-NLS-1$
        }
        return getName() + ".md"; //$NON-NLS-1$
    }
    
    @Override
    public String execute(Map<String, String> params)
    {
        String checkId = JsonUtils.extractStringArgument(params, KEY_CHECK_ID);
        String projectName = JsonUtils.extractStringArgument(params, "projectName"); //$NON-NLS-1$
        return getCheckDescription(checkId, projectName);
    }
    
    /**
     * Checks if documentation exists for a given check ID.
     *
     * @param checkId the check ID
     * @return true if a description is available (shipped or overridden), false otherwise
     */
    public static boolean hasCheckDocumentation(String checkId)
    {
        return CheckDescriptionLoader.has(checkId);
    }
    
    /**
     * Gets check description from the configured folder, by symbolic check id only.
     *
     * @param checkId the symbolic check ID
     * @return Markdown string with check description or error
     */
    public static String getCheckDescription(String checkId)
    {
        return getCheckDescription(checkId, null);
    }

    /**
     * Gets check description from the configured folder.
     * <p>
     * {@code checkId} may be the symbolic dash-cased id (looked up directly as
     * {@code <id>.md}) or a short UID code (e.g. {@code "SU23"}) as emitted by
     * get_project_errors. When the direct lookup misses and {@code projectName} is
     * supplied, the id is treated as a UID and resolved to its symbolic id via the
     * check repository (the same mechanism get_project_errors uses) before retrying.
     *
     * @param checkId the symbolic check ID or a short UID code
     * @param projectName project for effective severity and short UID lookup
     * @return Markdown string with check description or error
     */
    public static String getCheckDescription(String checkId, String projectName)
    {
        // Validate checkId parameter
        if (checkId == null || checkId.isEmpty())
        {
            return ToolResult.error("checkId is required").toJson(); //$NON-NLS-1$
        }

        try
        {
            ProjectContext context = ProjectContext.of(projectName);
            String projectError = context.optionalProjectError();
            if (projectError != null) return projectError;
            IProject project = context.project();
            var validation = EdtAccess.validation();
            ICheckRepository repo = validation == null ? null : validation.getCheckRepository();
            var description = CheckDescriptionLoader.description(checkId);

            // Missed: checkId may be a short UID (e.g. "SU23"). When a project is known,
            // resolve the UID to its symbolic id and retry, so the get_project_errors ->
            // get_check_description chain works for UID-only codes.
            if (description == null && project != null)
            {
                String symbolic = resolveSymbolicCheckUid(checkId, project, repo);
                if (symbolic != null && !symbolic.equals(checkId))
                {
                    description = CheckDescriptionLoader.description(symbolic);
                }
            }

            if (description == null)
            {
                // The descriptions ship with the plugin, so a miss is about THIS id and not
                // about a setup step the operator skipped - name the id and the two ways to
                // get a usable one, rather than sending the caller to Preferences.
                return ToolResult.error("No check description for: " + checkId //$NON-NLS-1$
                    + ". Use the symbolic dash-cased id (e.g. 'begin-transaction'); a short UID " //$NON-NLS-1$
                    + "code from get_project_errors (e.g. 'SU23') resolves only when projectName " //$NON-NLS-1$
                    + "is supplied too. Not every EDT check has a description written for it.") //$NON-NLS-1$
                    .toJson();
            }

            if (!description.shipped()) return description.body();
            if (project != null && repo != null)
            {
                try
                {
                    ProjectCheckSettingsSupport.refreshSettingsBeforeRead(project);
                }
                catch (IllegalArgumentException e)
                {
                    return unavailable(description.body());
                }
            }
            return withSettings(description.body(), checkId, project, repo);
        }
        catch (Exception e)
        {
            Log.error("Error getting check description", e); //$NON-NLS-1$
            return ToolResult.error(e.getMessage()).toJson();
        }
    }

    /** Only the two rows in the bundled information table are owned by EDT. */
    static String withSettings(String body, String id, IProject project, ICheckRepository repo)
    {
        if (repo != null)
        {
            try
            {
                CheckUid uid = CheckIdentifiers.resolveUid(repo, project, id);
                var rule = repo.getChecksWithDescriptions().get(uid);
                if (rule != null)
                {
                    String severity = project == null ? rule.getSeverity().name()
                        : repo.getSettings(uid, project).getSeverity().name();
                    return settingsRows(body, "`" + severity + "`", "`" + rule.getType().name() + "`");
                }
            }
            catch (RuntimeException e)
            {
                // A bundled article can outlive its check or an installed contributor.
                return unavailable(body);
            }
        }
        return unavailable(body);
    }

    private static String unavailable(String body)
    {
        return settingsRows(body, "Unavailable", "Unavailable")
            + "\n\n> EDT check settings unavailable. Check project_checks with the project name and check ID.\n";
    }

    private static String settingsRows(String body, String severity, String type)
    {
        return body.replaceFirst("(?m)^\\| \\*\\*Severity\\*\\* \\| [^\\r\\n]*",
            MarkdownUtils.tableRow("**Severity**", severity).stripTrailing())
            .replaceFirst("(?m)^\\| \\*\\*Type\\*\\* \\| [^\\r\\n]*",
                MarkdownUtils.tableRow("**Type**", type).stripTrailing());
    }

    /**
     * Pure UID -> symbolic check-id resolution via {@link ICheckRepository}, mirroring
     * {@code MarkerCheckIds.resolveSymbolicCheckId}. Separated from runtime
     * service lookup so it is unit-testable with a mocked repository. Returns
     * {@code null} when anything is missing or the UID does not resolve.
     *
     * @param shortUid the short UID code
     * @param project the project the UID belongs to
     * @param repo the check repository
     * @return the symbolic check id, or {@code null}
     */
    static String resolveSymbolicCheckUid(String shortUid, IProject project, ICheckRepository repo)
    {
        if (repo == null || project == null || shortUid == null || shortUid.isEmpty())
        {
            return null;
        }
        try
        {
            CheckUid uid = repo.getUidForShortUid(shortUid, project);
            return uid != null ? uid.getCheckId() : null;
        }
        catch (Exception e)
        {
            // Ignore - caller falls back to the original checkId / not-found error.
            return null;
        }
    }
}
