/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.ditrix.edt.mcp.server.protocol.JsonArrayArguments;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.tools.metadata.details.ControlledMismatches.MismatchPage;
import com.ditrix.edt.mcp.server.tools.metadata.details.MetadataDetailsRead;
import com.ditrix.edt.mcp.server.utils.Pagination;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;
import com.ditrix.edt.mcp.server.utils.ReadToolExecution;
import com.ditrix.edt.mcp.server.utils.ExecutingToolCall;
import com.ditrix.edt.mcp.server.utils.ObjectRightRoles;

/**
 * Tool to get detailed properties of metadata objects from 1C configuration.
 * Supports sections: basic, attributes, tabular, forms, commands.
 */
public class GetMetadataDetailsTool implements IMcpTool
{
    public static final String NAME = "get_metadata_details"; //$NON-NLS-1$

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Inspect metadata objects and members, including managed-form root properties and " //$NON-NLS-1$
            + "structure, and a section's command interface. Parameters and examples: " //$NON-NLS-1$
            + "get_tool_guide('get_metadata_details')."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .stringProperty(McpKeys.PROJECT_NAME,
                "EDT project name (required)", true) //$NON-NLS-1$
            .stringArrayProperty("objectFqns", //$NON-NLS-1$
                "Required. FQNs as Type.Name, e.g. ['Catalog.Products', 'Document.SalesOrder'], or " + //$NON-NLS-1$
                "'Configuration' for the configuration root itself; a form, one of its elements " + //$NON-NLS-1$
                "('CommonForm.Main.Group.Header') or a handler ('...Field.Price.Handler.OnChange') by its own FQN; " + //$NON-NLS-1$
                "Russian type tokens also work (e.g. '\u0421\u043F\u0440\u0430\u0432\u043E\u0447\u043D\u0438\u043A.Products').", //$NON-NLS-1$
                true)
            .booleanProperty("full", //$NON-NLS-1$
                "All reflected properties (true) or only key info (false). Default: false") //$NON-NLS-1$
            .stringProperty("right", "List project roles for one objectFqns entry and right (Read or Чтение), including defaults. Page by role.")
            .integerProperty("roleObjectOffset", //$NON-NLS-1$
                "For a ROLE FQN only: 0-based object offset into the rights matrix, for paging past the " + //$NON-NLS-1$
                "first 100 authored objects in the default (non-full) view (default: 0; ignored when " + //$NON-NLS-1$
                "'full: true', which renders every object up to 1000). Use it (or 'full: true') to read a " + //$NON-NLS-1$
                "role that authors more than 100 objects.") //$NON-NLS-1$
            .booleanProperty("assignable", //$NON-NLS-1$
                "Instead of the details view, return the ASSIGNABLE-property schema (default false): " + //$NON-NLS-1$
                "per property its value kind, current value and ALLOWED values (enum literals). This " + //$NON-NLS-1$
                "is what modify_metadata can set; FQNs may address managed-form roots " + //$NON-NLS-1$
                "('Catalog.Products.Form.ItemForm' / 'CommonForm.Main') and members (e.g. " + //$NON-NLS-1$
                "'Catalog.Products.Attribute.Weight'), and 'Configuration' the configuration root (only the " + //$NON-NLS-1$
                "properties modify_metadata sets on it). For CommonForm.Main the mdclass properties " + //$NON-NLS-1$
                "remain first and content-root properties are added in a labeled second section. " + //$NON-NLS-1$
                "This mode does NOT cover a predefined item " + //$NON-NLS-1$
                "('...Predefined.<Item>' is not resolvable in this mode - its settable surface is " + //$NON-NLS-1$
                "FIXED and depends on the OWNER: description / code everywhere; isFolder on a Catalog " + //$NON-NLS-1$
                "/ ChartOfCharacteristicTypes; valueType (alias 'type') on a " + //$NON-NLS-1$
                "ChartOfCharacteristicTypes; accountType / offBalance / order / accountingFlags / " + //$NON-NLS-1$
                "extDimensionTypes on a ChartOfAccounts; base / displaced / leading / " + //$NON-NLS-1$
                "actionPeriodIsBase on a ChartOfCalculationTypes; and 'parent' at CREATE time only " + //$NON-NLS-1$
                "(Catalog / ChartOfCharacteristicTypes / ChartOfAccounts). " + //$NON-NLS-1$
                "modify_metadata names the same set in its own description, and its guide says which " + //$NON-NLS-1$
                "owner each belongs to).") //$NON-NLS-1$
            .stringProperty("language", //$NON-NLS-1$
                "Synonym language code, e.g. 'en'/'ru' (default: configuration default)") //$NON-NLS-1$
            .booleanProperty("controlledMismatches",
                "Compare adopted objects and nested members with the base project (extension only, excludes full and assignable).")
            .integerProperty(McpKeys.LIMIT,
                "Page of one object's content, max 1000: a form's elements (default: as many as fit), " //$NON-NLS-1$
                    + "controlledMismatches or XDTO rows (default 100).") //$NON-NLS-1$
            .integerProperty("offset", //$NON-NLS-1$
                "Rows of that content to skip; a cut form names the next offset.") //$NON-NLS-1$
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
            return "metadata-details-" + projectName.toLowerCase(Locale.ROOT) + ".md"; //$NON-NLS-1$ //$NON-NLS-2$
        }
        return "metadata-details.md"; //$NON-NLS-1$
    }

    @Override
    public String execute(Map<String, String> params)
    {
        String projectName = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);
        List<String> objectFqns = JsonArrayArguments.extractArrayArgument(params, "objectFqns"); //$NON-NLS-1$
        boolean assignable = JsonUtils.extractBooleanArgument(params, "assignable", false); //$NON-NLS-1$
        String language = JsonUtils.extractStringArgument(params, "language"); //$NON-NLS-1$
        // Role-matrix pagination offset (0-based objects). Only the ROLE branch consumes it; a negative
        // request is clamped to 0 downstream. Ignored in full mode.
        int roleObjectOffset = JsonUtils.extractIntArgument(params, "roleObjectOffset", 0); //$NON-NLS-1$
        boolean controlledMismatches = JsonUtils.extractBooleanArgument(params, "controlledMismatches", false);
        int limit = pageLimit(params);
        int offset = JsonUtils.extractIntArgument(params, "offset", 0);

        // Validate required parameters
        String err = JsonUtils.requireArgument(params, McpKeys.PROJECT_NAME);
        if (err != null)
        {
            return err;
        }

        if (objectFqns == null || objectFqns.isEmpty())
        {
            return ToolResult.error("objectFqns is required (array of FQNs like 'Catalog.Products')").toJson(); //$NON-NLS-1$
        }

        boolean full = JsonUtils.extractBooleanArgument(params, "full", false); //$NON-NLS-1$
        String right = JsonUtils.extractStringArgument(params, "right");
        if (right != null)
        {
            if (right.isBlank() || objectFqns.size() != 1 || full || assignable || controlledMismatches
                || roleObjectOffset != 0)
            {
                return ToolResult.error("For right='" + right + "', pass one objectFqns entry and a nonblank right"
                    + " such as Read. Omit full, assignable, controlledMismatches and roleObjectOffset."
                    + " Page roles with limit and offset.").toJson();
            }
            int size = Pagination.clampLimit(limit == 0 ? Pagination.DEFAULT_LIMIT : limit, Pagination.MAX_LIMIT);
            var cancelled = ExecutingToolCall.captureCancellation();
            return ReadToolExecution.dispatchReadToolOnCaller(projectName, "Error reading object rights",
                () -> ReadToolExecution.read(projectName, NAME,
                    () -> ObjectRightRoles.read(projectName, objectFqns.get(0), right, size, Math.max(offset, 0), cancelled)),
                e -> ToolResult.error("Cannot read roles for " + objectFqns.get(0) + ": "
                    + PlatformFailures.describe(e) + ". Check project readiness and retry.").toJson());
        }
        if (controlledMismatches && (full || assignable))
        {
            return ToolResult.error("controlledMismatches:true requires full and assignable to be false or omitted.").toJson();
        }
        MismatchPage page = controlledMismatches
            ? new MismatchPage(Pagination.clampLimit(limit == 0 ? Pagination.DEFAULT_LIMIT : limit, Pagination.MAX_LIMIT),
                Math.max(0, offset)) : null;

        // Preserve windowed dispatch; headless reads stay on the calling thread.
        final List<String> fqns = objectFqns;
        final MetadataDetailsRead.ReadOptions options = new MetadataDetailsRead.ReadOptions(full, assignable, language,
            roleObjectOffset, limit, offset);

        return ReadToolExecution.dispatchReadTool(projectName, "Error getting metadata details", //$NON-NLS-1$
            () -> MetadataDetailsRead.getMetadataDetailsInternal(projectName, fqns, options, page),
            e -> ToolResult.error(PlatformFailures.describe(e)).toJson());
    }

    /** The given page size, at least one row, or 0 when none is given. */
    static int pageLimit(Map<String, String> params)
    {
        // Only an absent or unusable value follows the default, so two defaults tell it from any given one.
        int given = JsonUtils.extractIntArgument(params, McpKeys.LIMIT, 1);
        return given == JsonUtils.extractIntArgument(params, McpKeys.LIMIT, 2) ? Math.max(1, given) : 0;
    }
}
