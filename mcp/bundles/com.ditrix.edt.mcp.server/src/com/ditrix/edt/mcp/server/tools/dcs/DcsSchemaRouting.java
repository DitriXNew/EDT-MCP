/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.dcs;

import static com.ditrix.edt.mcp.server.tools.dcs.DcsTool.ACTION_REPLACE;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import com.ditrix.edt.mcp.server.utils.DcsAddress;
import com.ditrix.edt.mcp.server.utils.DcsSettingsInput;
import com.google.gson.JsonObject;

/** Routes schema-layer and settings-layer members to their respective writers. */
final class DcsSchemaRouting
{
    private DcsSchemaRouting() { }

    /** Where a structured {@code type='schema'} body goes: its member check, the settings planner, the schema writer. */
    record SchemaBodyRoute(String membersError, boolean settingsWrite, JsonObject schemaBody)
    {
    }

    /**
     * Routes a structured body. A bare-root {@code type='schema'} body is split into its schema-layer
     * and settings members; a body at a node under the schema (a data-set link, a template, a grouping
     * binding) is that node's own body for the schema writer, never a root body.
     */
    static SchemaBodyRoute schemaBodyRoute(String action, String type, DcsAddress address, JsonObject body)
    {
        boolean schemaBody = "schema".equals(type) && body != null; //$NON-NLS-1$
        if (schemaBody && address != null && address.hasPointer())
        {
            return new SchemaBodyRoute(null, false, body);
        }
        boolean settingsWrite = DcsSettingsInput.supports(type) || schemaBody
            && (DcsSettingsInput.schemaMembers(body).size() > 0 || ACTION_REPLACE.equals(action));
        return new SchemaBodyRoute(schemaBody ? schemaRootMembersError(body) : null, settingsWrite,
            schemaBody ? schemaLayerMembers(body) : body);
    }

    private static JsonObject schemaLayerMembers(JsonObject body)
    {
        JsonObject result = new JsonObject();
        // dataSetLinks belongs here: a schema-root replace CLEARS the links
        // (DcsSchemaWriter.clearReplaceTarget), and DcsWriter can author them, so omitting the
        // member from the forwarded body made every accepted root replacement destroy every join
        // with no way for the caller to restate it.
        // templates/groupTemplates/groupHeaderTemplates go to the schema writer too (#662), which
        // takes them out of the legacy payload and plans them with the template writer.
        for (String member : List.of("dataSources", "dataSets", "dataSetLinks", "parameters", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "calculatedFields", "totalFields", "templates", "groupTemplates", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "groupHeaderTemplates")) //$NON-NLS-1$
        {
            if (body.has(member)) result.add(member, body.get(member).deepCopy());
        }
        return result;
    }

    private static String schemaRootMembersError(JsonObject body)
    {
        Set<String> allowed = new LinkedHashSet<>(List.of("dataSources", "dataSets", "dataSetLinks", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "parameters", "calculatedFields", "totalFields", "templates", "groupTemplates", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            "groupHeaderTemplates", "defaultSettings", "variants")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        for (String member : body.keySet())
        {
            if (!allowed.contains(member))
            {
                return "Unknown schema body member '" + member + "'. Use one of: " //$NON-NLS-1$ //$NON-NLS-2$
                    + String.join(", ", allowed) + "."; //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        return null;
    }
}
