/**
 * MCP Server for EDT
 * Copyright (C) 2026 Diversus (https://github.com/Diversus23)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import com.ditrix.edt.mcp.server.utils.ExtensionOriginUtils;
import java.util.Locale;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.emf.common.util.EMap;

import com.ditrix.edt.mcp.server.host.Log;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.Subsystem;
import com.ditrix.edt.mcp.server.utils.ReadToolExecution;
import com.ditrix.edt.mcp.server.utils.ToolParameterSettings;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.utils.MarkdownUtils;
import com.ditrix.edt.mcp.server.utils.Pagination;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.utils.SubsystemUtils;

/**
 * Tool to list 1C subsystems of a configuration as a flat table with FQN, synonym,
 * command interface flag, content/children counts. Supports recursive listing of
 * nested subsystems.
 */
public class ListSubsystemsTool implements IMcpTool
{
    public static final String NAME = "list_subsystems"; //$NON-NLS-1$

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Discover the subsystem hierarchy of a 1C configuration. Parameters and examples: " //$NON-NLS-1$
            + "get_tool_guide('list_subsystems')."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .stringProperty(McpKeys.PROJECT_NAME,
                "EDT project name (required)", true) //$NON-NLS-1$
            .stringProperty("nameFilter", //$NON-NLS-1$
                "Case-insensitive partial match on Name only (not Synonym)") //$NON-NLS-1$
            .booleanProperty("recursive", //$NON-NLS-1$
                "Include nested subsystems (default: true)") //$NON-NLS-1$
            .integerProperty(McpKeys.LIMIT,
                "Max results (default from preferences: 100, max 1000)") //$NON-NLS-1$
            .stringProperty("language", //$NON-NLS-1$
                "Synonym language code, e.g. 'en'/'ru' (default: configuration default)") //$NON-NLS-1$
            .build();
    }

    @Override
    public ResponseType getResponseType()
    {
        return ResponseType.MARKDOWN;
    }

    @Override
    public String getResultFileName(Map<String, String> params)
    {
        String projectName = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);
        if (projectName != null && !projectName.isEmpty())
        {
            return "subsystems-" + projectName.toLowerCase(Locale.ROOT) + ".md"; //$NON-NLS-1$ //$NON-NLS-2$
        }
        return "subsystems.md"; //$NON-NLS-1$
    }

    @Override
    public String execute(Map<String, String> params)
    {
        String err = JsonUtils.requireArgument(params, McpKeys.PROJECT_NAME);
        if (err != null)
        {
            return err;
        }

        String projectName = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);
        String nameFilter = JsonUtils.extractStringArgument(params, "nameFilter"); //$NON-NLS-1$
        String language = JsonUtils.extractStringArgument(params, "language"); //$NON-NLS-1$

        boolean recursive = JsonUtils.extractBooleanArgument(params, "recursive", true); //$NON-NLS-1$

        int defaultLimit = ToolParameterSettings.getInstance()
            .getParameterValue(NAME, McpKeys.LIMIT, 100);
        int limit = JsonUtils.extractIntArgument(params, McpKeys.LIMIT, defaultLimit);
        limit = Pagination.clampLimit(limit, 1000);

        AtomicReference<String> resultRef = new AtomicReference<>();
        final String filter = nameFilter;
        final boolean recursiveMode = recursive;
        final int maxResults = limit;
        final String lang = language;

        ReadToolExecution.dispatchOnCaller(() -> {
            try
            {
                resultRef.set(ReadToolExecution.readOnHost(projectName, NAME, () -> listSubsystemsInternal(projectName, filter, recursiveMode, maxResults, lang)));
            }
            catch (Exception e)
            {
                Log.error("Error listing subsystems", e); //$NON-NLS-1$
                resultRef.set(ToolResult.error(e.getMessage()).toJson());
            }
        });

        return resultRef.get();
    }

    private String listSubsystemsInternal(String projectName, String nameFilter,
        boolean recursive, int limit, String language)
    {
        ProjectContext.ConfigurationResult resolved = ProjectContext.resolveConfiguration(projectName);
        if (!resolved.ok())
        {
            return resolved.errorJson();
        }
        Configuration config = resolved.configuration();

        String effectiveLanguage = SubsystemUtils.resolveLanguage(language, config);

        List<SubsystemRow> rows = new ArrayList<>();
        for (Subsystem subsystem : config.getSubsystems())
        {
            collect(subsystem, "Subsystem." + subsystem.getName(), nameFilter, recursive, rows); //$NON-NLS-1$
        }

        String scope = ExtensionOriginUtils.isExtensionProject(resolved.project())
            ? ExtensionOriginUtils.extensionScope("This extension's subsystem flags and content counts",
                ExtensionOriginUtils.baseProjectName(resolved.project())) : "";
        return formatOutput(projectName, rows, limit, effectiveLanguage, recursive, scope);
    }

    private void collect(Subsystem subsystem, String fqn, String nameFilter,
        boolean recursive, List<SubsystemRow> rows)
    {
        if (matchesFilter(subsystem.getName(), nameFilter))
        {
            rows.add(toRow(subsystem, fqn));
        }

        if (recursive)
        {
            for (Subsystem child : subsystem.getSubsystems())
            {
                collect(child, fqn + ".Subsystem." + child.getName(), nameFilter, true, rows); //$NON-NLS-1$
            }
        }
    }

    private SubsystemRow toRow(Subsystem subsystem, String fqn)
    {
        SubsystemRow row = new SubsystemRow();
        row.fqn = fqn;
        row.synonyms = subsystem.getSynonym();
        row.comment = subsystem.getComment();
        row.includeInCommandInterface = subsystem.isIncludeInCommandInterface();
        row.contentCount = subsystem.getContent() != null ? subsystem.getContent().size() : 0;
        row.childrenCount = subsystem.getSubsystems() != null ? subsystem.getSubsystems().size() : 0;
        return row;
    }

    private boolean matchesFilter(String name, String filter)
    {
        if (filter == null || filter.isEmpty())
        {
            return true;
        }
        return name != null && name.toLowerCase(Locale.ROOT).contains(filter.toLowerCase(Locale.ROOT));
    }

    private String formatOutput(String projectName, List<SubsystemRow> rows, int limit,
        String language, boolean recursive, String scope)
    {
        StringBuilder sb = new StringBuilder();
        sb.append("## Subsystems: ").append(projectName).append("\n\n"); //$NON-NLS-1$ //$NON-NLS-2$

        int total = rows.size();
        int shown = Math.min(total, limit);

        if (!recursive)
        {
            sb.append("**Mode:** top-level only\n"); //$NON-NLS-1$
        }
        sb.append("**Total:** ").append(total).append(" subsystems"); //$NON-NLS-1$ //$NON-NLS-2$
        sb.append(Pagination.truncationNotice(shown, total));
        sb.append("\n\n"); //$NON-NLS-1$

        sb.append(scope);
        if (rows.isEmpty())
        {
            sb.append("No subsystems found.\n"); //$NON-NLS-1$
            return sb.toString();
        }

        sb.append("| FQN | Synonym | Comment | InCommandInterface | Content | Children |\n"); //$NON-NLS-1$
        sb.append("|-----|---------|---------|--------------------|---------|----------|\n"); //$NON-NLS-1$

        int count = 0;
        for (SubsystemRow row : rows)
        {
            if (count >= limit)
            {
                break;
            }
            String synonym = SubsystemUtils.getSynonymForLanguage(row.synonyms, language);
            String comment = row.comment != null ? row.comment : ""; //$NON-NLS-1$

            sb.append("| ").append(MarkdownUtils.escapeForTable(row.fqn)); //$NON-NLS-1$
            sb.append(" | ").append(MarkdownUtils.escapeForTable(synonym)); //$NON-NLS-1$
            sb.append(" | ").append(MarkdownUtils.escapeForTable(comment)); //$NON-NLS-1$
            sb.append(" | ").append(row.includeInCommandInterface ? "Yes" : "No"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            sb.append(" | ").append(row.contentCount); //$NON-NLS-1$
            sb.append(" | ").append(row.childrenCount); //$NON-NLS-1$
            sb.append(" |\n"); //$NON-NLS-1$
            count++;
        }
        return sb.toString();
    }

    private static class SubsystemRow
    {
        String fqn;
        EMap<String, String> synonyms;
        String comment;
        boolean includeInCommandInterface;
        int contentCount;
        int childrenCount;
    }
}
