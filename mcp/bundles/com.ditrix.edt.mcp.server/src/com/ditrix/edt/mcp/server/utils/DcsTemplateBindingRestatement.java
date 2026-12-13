/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsTemplateBody.KEY_GROUP_FIELDS;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateBody.KEY_GROUP_NAME;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateBody.KEY_TEMPLATE;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateBody.KEY_TEMPLATE_TYPE;

import java.util.List;

import com._1c.g5.v8.dt.dcs.model.core.DataCompositionField;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaGroupTemplate;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/** Restates grouping bindings and their field paths. */
final class DcsTemplateBindingRestatement
{
    private DcsTemplateBindingRestatement() { }

    static void restateBinding(DataCompositionSchemaGroupTemplate binding, JsonObject body,
        List<String> unsupported)
    {
        String className = binding.eClass().getName();
        boolean named = binding.getGroupName() != null && !binding.getGroupName().isEmpty();
        if (named && !binding.getGroupFields().isEmpty())
        {
            unsupported.add(className + ": it names a grouping both by name and by fields"); //$NON-NLS-1$
        }
        else if (!named && binding.getGroupFields().isEmpty())
        {
            unsupported.add(className + ": it names no grouping"); //$NON-NLS-1$
        }
        if (named)
        {
            body.addProperty(KEY_GROUP_NAME, binding.getGroupName());
        }
        restateGroupFields(binding, body, unsupported, className);
        if (binding.getTemplateType() != null)
        {
            body.addProperty(KEY_TEMPLATE_TYPE, binding.getTemplateType().getLiteral());
        }
        if (binding.getTemplate() == null || binding.getTemplate().isEmpty())
        {
            unsupported.add(className + ": it names no template"); //$NON-NLS-1$
        }
        else
        {
            body.addProperty(KEY_TEMPLATE, binding.getTemplate());
        }
    }

    private static void restateGroupFields(DataCompositionSchemaGroupTemplate binding, JsonObject body,
        List<String> unsupported, String className)
    {
        if (!binding.getGroupFields().isEmpty())
        {
            JsonArray fields = new JsonArray();
            for (DataCompositionField field : binding.getGroupFields())
            {
                String value = field == null ? null : field.getValue();
                if (value == null || value.isEmpty())
                {
                    unsupported.add(className + ": a group field has no data path"); //$NON-NLS-1$
                    continue;
                }
                fields.add(value);
            }
            body.add(KEY_GROUP_FIELDS, fields);
        }
    }
}
