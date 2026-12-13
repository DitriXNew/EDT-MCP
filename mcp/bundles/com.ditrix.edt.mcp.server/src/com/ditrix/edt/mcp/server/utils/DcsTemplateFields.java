/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsTemplateAppearanceEntries.appearance;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateBody.AREA;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateBody.CORE;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateBody.KEY_APPEARANCE;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateBody.KEY_PARAMETER;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateBody.KEY_TEXT;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateJson.string;

import java.util.Collections;
import java.util.Set;

import com.ditrix.edt.mcp.server.utils.DcsTemplateAppearanceEntries.ItemsResult;
import com.ditrix.edt.mcp.server.utils.DcsTemplateBody.Context;
import com._1c.g5.v8.dt.dcs.model.areaTemplate.DataCompositionAreaTemplateField;
import com._1c.g5.v8.dt.dcs.model.areaTemplate.DataCompositionAreaTemplateFieldAppearance;
import com._1c.g5.v8.dt.dcs.model.core.DataCompositionParameter;
import com._1c.g5.v8.dt.dcs.model.core.Presentation;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.google.gson.JsonObject;

/** Validates and constructs the field items of a template cell. */
final class DcsTemplateFields
{
    private DcsTemplateFields() { }

    /**
     * One field. Its value is a text or a template parameter only: EDT's Template.dcs serializer
     * writes no other value kind into a template field (a number, a boolean, a date or a plain
     * string is dropped on export), so offering one would report a write the file never keeps.
     */
    static FieldResult buildField(JsonObject spec, Context context, String path,
        Set<String> references)
    {
        String members = JsonUtils.unknownMemberError(spec, path, KEY_TEXT, KEY_PARAMETER,
            KEY_APPEARANCE);
        if (members != null) return FieldResult.failure(members);
        if (spec.has(KEY_TEXT) == spec.has(KEY_PARAMETER))
        {
            return FieldResult.failure("'" + path + "' needs exactly one of text and parameter: " //$NON-NLS-1$ //$NON-NLS-2$
                + "text for a static text, parameter for a template parameter whose expression gives " //$NON-NLS-1$
                + "the value."); //$NON-NLS-1$
        }
        DataCompositionAreaTemplateField field = AREA.createDataCompositionAreaTemplateField();
        return populateField(spec, context, path, references, field);
    }

    private static FieldResult applyFieldAppearance(JsonObject spec, Context context, String path,
        Set<String> references, DataCompositionAreaTemplateField field)
    {
        if (spec.has(KEY_APPEARANCE))
        {
            ItemsResult appearance = appearance(spec.get(KEY_APPEARANCE), Collections.emptyList(),
                context, path + ".appearance", references); //$NON-NLS-1$
            if (appearance.error != null) return FieldResult.failure(appearance.error);
            DataCompositionAreaTemplateFieldAppearance holder =
                AREA.createDataCompositionAreaTemplateFieldAppearance();
            holder.getItems().addAll(appearance.items);
            field.setAppearance(holder);
        }
        return FieldResult.success(field);
    }

    private static FieldResult populateField(JsonObject spec, Context context, String path,
        Set<String> references, DataCompositionAreaTemplateField field)
    {
        if (spec.has(KEY_TEXT))
        {
            DcsPresentationParser.ParseResult parsed = DcsPresentationParser.parse(spec.get(KEY_TEXT),
                context.languages, path + ".text"); //$NON-NLS-1$
            if (!parsed.isSuccess()) return FieldResult.failure(parsed.error());
            Presentation presentation = DcsPresentationParser.build(parsed.plan());
            if (presentation == null || presentation.getLocalValue() == null)
            {
                return FieldResult.failure("'" + path + ".text' is empty. Pass a non-empty string " //$NON-NLS-1$ //$NON-NLS-2$
                    + "or {languageCode:text}, or leave the cell without a field."); //$NON-NLS-1$
            }
            field.setValue(presentation.getLocalValue());
        }
        else
        {
            String name = string(spec, KEY_PARAMETER);
            if (name == null || name.isEmpty())
            {
                return FieldResult.failure("'" + path + ".parameter' must be a non-empty template " //$NON-NLS-1$ //$NON-NLS-2$
                    + "parameter name."); //$NON-NLS-1$
            }
            DataCompositionParameter parameter = CORE.createDataCompositionParameter();
            parameter.setValue(name);
            field.setValue(parameter);
            references.add(name);
        }
        return applyFieldAppearance(spec, context, path, references, field);
    }

    static final class FieldResult
    {
        final DataCompositionAreaTemplateField value;
        final String error;

        private FieldResult(DataCompositionAreaTemplateField value, String error)
        {
            this.value = value;
            this.error = error;
        }

        static FieldResult success(DataCompositionAreaTemplateField value)
        {
            return new FieldResult(value, null);
        }

        static FieldResult failure(String error)
        {
            return new FieldResult(null, error);
        }
    }
}
