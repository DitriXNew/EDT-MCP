/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import java.util.List;
import java.util.Map;

import org.eclipse.core.resources.IProject;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tags.TagService;
import com.ditrix.edt.mcp.server.tags.model.Tag;
import com.ditrix.edt.mcp.server.tags.model.TagStorage;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.utils.MarkdownUtils;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker;

/**
 * Tool to get all tags defined in a project with their descriptions.
 * Tags are user-defined labels that can be applied to metadata objects
 * for organization and filtering purposes.
 */
public class GetTagsTool implements IMcpTool
{
    public static final String NAME = "get_tags"; //$NON-NLS-1$
    
    @Override
    public String getName()
    {
        return NAME;
    }
    
    @Override
    public String getDescription()
    {
        return "Discover user-defined tags used to organize project metadata. Parameters and examples: " //$NON-NLS-1$
            + "get_tool_guide('get_tags')."; //$NON-NLS-1$
    }
    
    @Override
    public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .stringProperty(McpKeys.PROJECT_NAME,
                "EDT project name (required)", true) //$NON-NLS-1$
            .build();
    }
    
    @Override
    public String execute(Map<String, String> params)
    {
        String projectName = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);

        String err = JsonUtils.requireArgument(params, McpKeys.PROJECT_NAME);
        if (err != null)
        {
            return err;
        }
        
        // Refuse only the transient BUILDING state; a missing/closed project falls
        // through to the value-naming "Project not found: <name>" below instead of a
        // misleading "Project does not exist. Please wait and retry." (a retry never
        // resolves a genuinely missing project).
        String building = ProjectStateChecker.buildingErrorOrNull(projectName);
        if (building != null)
        {
            return ToolResult.error(building).toJson();
        }
        
        ProjectContext ctx = ProjectContext.of(projectName);
        if (!ctx.exists())
        {
            return ToolResult.error(ProjectContext.notFoundMessage(projectName)).toJson();
        }
        IProject project = ctx.project();

        try
        {
            return getTags(project);
        }
        catch (Exception e)
        {
            Log.error("Error getting tags for project: " + projectName, e); //$NON-NLS-1$
            return ToolResult.error("Error getting tags: " + e.getMessage()).toJson(); //$NON-NLS-1$
        }
    }
    
    /**
     * Gets all tags from the project.
     * 
     * @param project the project
     * @return Markdown formatted string with tag details
     */
    private String getTags(IProject project)
    {
        TagService tagService = TagService.getInstance();
        var current = tagService.getCurrentTags(project);
        TagStorage storage = current.storage();
        List<Tag> tags = storage.getTags();
        
        if (tags.isEmpty())
        {
            String note = current.unparseable() ? TagService.UNPARSEABLE_NOTE : ""; //$NON-NLS-1$
            return note + "No tags defined in project: " + project.getName(); //$NON-NLS-1$
        }
        
        StringBuilder sb = new StringBuilder();
        sb.append("# Tags in project: ").append(project.getName()).append("\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
        // Cells are escaped by MarkdownUtils.tableRow, so tag names/colors/
        // descriptions containing '|' can no longer break the table.
        sb.append(MarkdownUtils.tableHeader("#", "Name", "Color", "Description", "Objects")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$

        int index = 1;
        for (Tag tag : tags)
        {
            int objectCount = storage.getObjectsByTag(tag.getName()).size();
            String description = tag.getDescription();
            if (description == null || description.isEmpty())
            {
                description = "-"; //$NON-NLS-1$
            }

            sb.append(MarkdownUtils.tableRow(
                String.valueOf(index++),
                tag.getName(),
                tag.getColor(),
                description,
                String.valueOf(objectCount)));
        }

        sb.append("\n**Total tags:** ").append(tags.size()); //$NON-NLS-1$

        return sb.toString();
    }
    
    @Override
    public ResponseType getResponseType()
    {
        return ResponseType.MARKDOWN;
    }
}
