/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsTemplateProjection.TEMPLATES;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateProjection.templateSelector;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateSummary.UNSET;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateSummary.feature;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaGroupTemplate;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaTemplateDescription;

/** Resolves the named and indexed addresses referenced by grouping bindings. */
final class DcsTemplateAddresses
{
    private DcsTemplateAddresses() { }

    static String templateAddress(String name, DataCompositionSchema schema,
        String schemaAddress)
    {
        if (name == null || name.isEmpty())
        {
            return UNSET;
        }
        List<String> matches = namedAddresses(name, schema, schemaAddress);
        if (matches.isEmpty())
        {
            return "(no template named '" + name + "' in this schema)"; //$NON-NLS-1$ //$NON-NLS-2$
        }
        return matches.size() == 1 ? matches.get(0)
            : "(ambiguous: " + ambiguity(matches.size(), name) + ": " //$NON-NLS-1$ //$NON-NLS-2$
                + String.join(", ", matches) + ")"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** The addresses of every template whose name is exactly {@code name}, in model order. */
    private static List<String> namedAddresses(String name, DataCompositionSchema schema,
        String schemaAddress)
    {
        List<String> result = new ArrayList<>();
        if (schema == null) return result;
        String collection = DcsReadFeatures.child(schemaAddress, TEMPLATES);
        for (int i = 0; i < schema.getTemplates().size(); i++)
        {
            DataCompositionSchemaTemplateDescription template = schema.getTemplates().get(i);
            if (name.equals(template.getName()))
            {
                result.add(DcsReadFeatures.child(collection, templateSelector(schema, template, i)));
            }
        }
        return result;
    }

    static String ambiguity(int count, String name)
    {
        return count + " templates are named '" + name + "'"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    @SuppressWarnings("unchecked")
    static List<DataCompositionSchemaGroupTemplate> bindings(DataCompositionSchema schema,
        String collectionName)
    {
        Object value = feature(schema, collectionName);
        return value instanceof List<?> ? (List<DataCompositionSchemaGroupTemplate>)value
            : Collections.<DataCompositionSchemaGroupTemplate> emptyList();
    }
}
