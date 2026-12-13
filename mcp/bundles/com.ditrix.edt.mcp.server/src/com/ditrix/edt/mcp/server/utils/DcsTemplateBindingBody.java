/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsTemplateBody.CORE;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateBody.KEY_GROUP_FIELDS;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateBody.KEY_GROUP_NAME;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateBody.KEY_TEMPLATE;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateBody.KEY_TEMPLATE_TYPE;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateJson.array;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateJson.literal;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateJson.literals;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateJson.string;

import java.util.ArrayList;
import java.util.List;

import com._1c.g5.v8.dt.dcs.model.common.DataCompositionAreaTemplateType;
import com._1c.g5.v8.dt.dcs.model.core.DataCompositionField;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaGroupTemplate;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Validates and applies a grouping binding body. */
final class DcsTemplateBindingBody
{
    private DcsTemplateBindingBody() { }

    // ----- bindings ------------------------------------------------------------------------------

    /**
     * Applies a binding body to {@code target}, a detached binding (new or a copy of the stored one).
     * A non-empty {@code groupName} clears {@code groupFields} and vice versa, as EDT's dialog does.
     *
     * @param authoritative whether the binding is rebuilt from the body alone (create or replace)
     * @return {@code null} on success, otherwise the error
     */
    static String applyBinding(DataCompositionSchemaGroupTemplate target, JsonObject spec, String path,
        boolean authoritative)
    {
        String members = JsonUtils.unknownMemberError(spec, path, KEY_GROUP_NAME, KEY_GROUP_FIELDS,
            KEY_TEMPLATE_TYPE, KEY_TEMPLATE);
        if (members != null) return members;
        String groupName = null;
        if (spec.has(KEY_GROUP_NAME))
        {
            groupName = string(spec, KEY_GROUP_NAME);
            if (groupName == null || groupName.isEmpty())
            {
                return "'" + path + ".groupName' must be a non-empty grouping name."; //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        return applyBindingFields(target, spec, path, authoritative, groupName);
    }

    private static String readGroupFields(String path, JsonArray fields, List<String> groupFields)
    {
        for (int i = 0; i < fields.size(); i++)
        {
            JsonElement field = fields.get(i);
            if (field == null || !field.isJsonPrimitive() || !field.getAsJsonPrimitive().isString()
                || field.getAsString().isEmpty())
            {
                return "'" + path + ".groupFields[" + i + "]' must be a non-empty data path string."; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            }
            groupFields.add(field.getAsString());
        }
        return null;
    }

    private static String validateBinding(DataCompositionSchemaGroupTemplate target, String path)
    {
        boolean named = target.getGroupName() != null && !target.getGroupName().isEmpty();
        if (named == !target.getGroupFields().isEmpty() || target.getTemplate() == null
            || target.getTemplate().isEmpty())
        {
            return "The binding at '" + path + "' needs exactly one of groupName and groupFields, " //$NON-NLS-1$ //$NON-NLS-2$
                + "and template (the name of a template of this schema)."; //$NON-NLS-1$
        }
        return null;
    }

    private static String commitBinding(DataCompositionSchemaGroupTemplate target, String path,
        boolean authoritative, String groupName, List<String> groupFields,
        DataCompositionAreaTemplateType type, String template)
    {
        if (authoritative)
        {
            target.setGroupName(null);
            target.getGroupFields().clear();
            target.setTemplateType(DataCompositionAreaTemplateType.HEADER);
            target.setTemplate(null);
        }
        if (groupName != null)
        {
            target.setGroupName(groupName);
            target.getGroupFields().clear();
        }
        if (groupFields != null)
        {
            target.setGroupName(null);
            target.getGroupFields().clear();
            for (String value : groupFields)
            {
                DataCompositionField field = CORE.createDataCompositionField();
                field.setValue(value);
                target.getGroupFields().add(field);
            }
        }
        if (type != null) target.setTemplateType(type);
        if (template != null) target.setTemplate(template);
        return validateBinding(target, path);
    }

    private static String applyBindingTemplate(DataCompositionSchemaGroupTemplate target, JsonObject spec,
        String path, boolean authoritative, String groupName, List<String> groupFields)
    {
        DataCompositionAreaTemplateType type = null;
        if (spec.has(KEY_TEMPLATE_TYPE))
        {
            type = literal(string(spec, KEY_TEMPLATE_TYPE), DataCompositionAreaTemplateType.VALUES);
            if (type == null)
            {
                return "'" + path + ".templateType' is " + spec.get(KEY_TEMPLATE_TYPE) //$NON-NLS-1$ //$NON-NLS-2$
                    + ". Use one of the platform literals: " //$NON-NLS-1$
                    + literals(DataCompositionAreaTemplateType.VALUES) + "."; //$NON-NLS-1$
            }
        }
        String template = null;
        if (spec.has(KEY_TEMPLATE))
        {
            template = string(spec, KEY_TEMPLATE);
            if (template == null || template.isEmpty())
            {
                return "'" + path + ".template' must be the non-empty name of a template of this schema."; //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        return commitBinding(target, path, authoritative, groupName, groupFields, type, template);
    }

    private static String applyBindingFields(DataCompositionSchemaGroupTemplate target, JsonObject spec,
        String path, boolean authoritative, String groupName)
    {
        List<String> groupFields = null;
        if (spec.has(KEY_GROUP_FIELDS))
        {
            JsonArray fields = array(spec, KEY_GROUP_FIELDS);
            if (fields == null || fields.size() == 0)
            {
                return "'" + path + ".groupFields' must be a non-empty array of field data paths."; //$NON-NLS-1$ //$NON-NLS-2$
            }
            groupFields = new ArrayList<>();
            String fieldsError = readGroupFields(path, fields, groupFields);
            if (fieldsError != null) return fieldsError;
        }
        if (groupName != null && groupFields != null)
        {
            return "'" + path + "' carries both groupName and groupFields. A binding names its " //$NON-NLS-1$ //$NON-NLS-2$
                + "grouping either by name or by its fields, as EDT's dialog does; send one."; //$NON-NLS-1$
        }
        return applyBindingTemplate(target, spec, path, authoritative, groupName, groupFields);
    }
}
