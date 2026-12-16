/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsMemberExpressions.optionalBoolean;
import static com.ditrix.edt.mcp.server.utils.DcsMemberExpressions.optionalString;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaModel.findParameter;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaPlan.ParameterPlan;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaPlan.ResolvedMembers;
import static com.ditrix.edt.mcp.server.utils.DcsWriter.*;

import com._1c.g5.v8.dt.dcs.model.core.DataCompositionAppearance;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaParameter;
import com._1c.g5.v8.dt.mcore.TypeDescription;
import com._1c.g5.v8.dt.mcore.Value;
import com._1c.g5.v8.dt.platform.version.Version;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Resolves schema members on detached plans before any schema mutation. */
final class DcsMemberResolver
{
    private final TypeResolver typeResolver;
    private final DcsPresentationParser.LanguageContext languages;
    private final Version version;
    private final StyleValueBuilder.NamedColorResolver namedColors;

    private DcsMemberResolver(TypeResolver typeResolver, DcsPresentationParser.LanguageContext languages,
        Version version, StyleValueBuilder.NamedColorResolver namedColors)
    {
        this.typeResolver = typeResolver;
        this.languages = languages;
        this.version = version;
        this.namedColors = namedColors;
    }

    /** Resolves every new member on detached values before any schema mutation. */
    static String resolveMembers(DataCompositionSchema schema, DcsSchemaPlan plan,
        TypeResolver typeResolver, DcsPresentationParser.LanguageContext languages, Version version,
        StyleValueBuilder.NamedColorResolver namedColors)
    {
        DcsMemberResolver resolver = new DcsMemberResolver(typeResolver, languages, version, namedColors);
        DcsFieldMembers fields = new DcsFieldMembers(resolver);
        String error = fields.resolveDataSetMembers(schema.getDataSets(), plan.dataSets, KEY_DATA_SETS);
        if (error != null) return error;
        error = fields.resolveCalculatedMembers(schema, plan);
        if (error != null) return error;
        return resolver.resolveParameterMembers(schema, plan);
    }

    private String resolveParameterMembers(DataCompositionSchema schema, DcsSchemaPlan plan)
    {
        for (int i = 0; i < plan.parameters.size(); i++)
        {
            ParameterPlan item = plan.parameters.get(i);
            DataCompositionSchemaParameter current = findParameter(schema, item.name);
            String error = resolveParameter(item, current, KEY_PARAMETERS + "[" + i + "]"); //$NON-NLS-1$ //$NON-NLS-2$
            if (error != null) return error;
        }
        return null;
    }

    private String resolveParameter(ParameterPlan item, DataCompositionSchemaParameter current, String path)
    {
        item.resolved = new ResolvedMembers();
        String error = resolveCommonMembers(item.members, item.resolved,
            current == null ? null : current.getValueType(), null, path);
        if (error != null) return error;
        TypeDescription effectiveType;
        if (item.members.has(KEY_VALUE_TYPE))
        {
            effectiveType = item.resolved.valueType;
        }
        else
        {
            effectiveType = current == null ? null : current.getValueType();
        }
        if (item.members.has(KEY_VALUES))
        {
            var values = DcsMemberValues.values(item.members.get(KEY_VALUES), effectiveType,
                languages, path + "." + KEY_VALUES); //$NON-NLS-1$
            if (values.error != null) return values.error;
            item.resolved.values = values.values;
        }
        return resolveParameterScalars(item.members, item.resolved, path);
    }

    String resolveCommonMembers(JsonObject members, ResolvedMembers resolved,
        TypeDescription currentType, DataCompositionAppearance currentAppearance, String path)
    {
        String typeError = resolveFieldType(members, resolved, typeResolver, path);
        if (typeError != null) return typeError;
        String appearanceError = resolveFieldAppearance(members, resolved, currentAppearance, languages, version, namedColors, path);
        if (appearanceError != null) return appearanceError;
        var presentation = optionalString(members, KEY_PRESENTATION_EXPRESSION, path);
        if (presentation.error != null) return presentation.error;
        resolved.presentationExpression = presentation.value;
        TypeDescription effectiveType = members.has(KEY_VALUE_TYPE) ? resolved.valueType : currentType;
        if (members.has(KEY_AVAILABLE_VALUES))
        {
            var available = DcsMemberValues.availableValues(members.get(KEY_AVAILABLE_VALUES),
                effectiveType, languages, path + "." + KEY_AVAILABLE_VALUES); //$NON-NLS-1$
            if (available.error != null) return available.error;
            resolved.availableValues = available.values;
        }
        if (members.has(KEY_INPUT_PARAMETERS))
        {
            var inputs = DcsInputParameters.inputParameters(members.get(KEY_INPUT_PARAMETERS),
                languages, path + "." + KEY_INPUT_PARAMETERS); //$NON-NLS-1$
            if (inputs.error != null) return inputs.error;
            resolved.inputParameters = inputs.value;
        }
        return null;
    }

    private static String resolveFieldType(JsonObject members, ResolvedMembers resolved,
        TypeResolver typeResolver, String path)
    {
        if (members.has(KEY_VALUE_TYPE) && !members.get(KEY_VALUE_TYPE).isJsonNull())
        {
            JsonElement spec = members.get(KEY_VALUE_TYPE);
            if (!spec.isJsonObject()) return "Member '" + KEY_VALUE_TYPE + "' at '" + path //$NON-NLS-1$ //$NON-NLS-2$
                + "' must be an object like {types:[{kind:'String'}]}."; //$NON-NLS-1$
            if (typeResolver == null) return "Member '" + KEY_VALUE_TYPE + "' at '" + path //$NON-NLS-1$ //$NON-NLS-2$
                + "' needs the project type resolver; retry through the dcs tool."; //$NON-NLS-1$
            TypeResolution type = typeResolver.resolve(spec);
            if (type.error != null) return "Member '" + KEY_VALUE_TYPE + "' at '" + path //$NON-NLS-1$ //$NON-NLS-2$
                + "' is invalid: " + type.error; //$NON-NLS-1$
            resolved.valueType = type.typeDescription;
        }
        return null;
    }

    private static String resolveFieldAppearance(JsonObject members, ResolvedMembers resolved,
        DataCompositionAppearance currentAppearance, DcsPresentationParser.LanguageContext languages,
        Version version, StyleValueBuilder.NamedColorResolver namedColors, String path)
    {
        if (members.has(KEY_APPEARANCE))
        {
            JsonElement appearance = members.get(KEY_APPEARANCE);
            if (appearance == null || appearance.isJsonNull())
            {
                resolved.appearance = null;
            }
            else if (!appearance.isJsonObject())
            {
                return "Member '" + KEY_APPEARANCE + "' at '" + path //$NON-NLS-1$ //$NON-NLS-2$
                    + "' must be an object of typed appearance keys, or null to clear it."; //$NON-NLS-1$
            }
            else
            {
                DcsSettingsWriter.AppearanceResult built = DcsAppearanceWriter.buildAppearance(
                    appearance.getAsJsonObject(), currentAppearance, languages, version,
                    namedColors, path + "." + KEY_APPEARANCE); //$NON-NLS-1$
                if (built.error != null) return built.error;
                resolved.appearance = built.value;
            }
        }
        return null;
    }

    private static String resolveParameterScalars(JsonObject members, ResolvedMembers resolved,
        String path)
    {
        var expression = optionalString(members, KEY_EXPRESSION, path);
        if (expression.error != null) return expression.error;
        resolved.expression = expression.value;
        var functional = optionalString(members, KEY_FUNCTIONAL_OPTIONS_PARAMETER, path);
        if (functional.error != null) return functional.error;
        resolved.functionalOptionsParameter = functional.value;
        var flag = optionalBoolean(members, KEY_USE_RESTRICTION_FLAG, path);
        if (flag.error != null) return flag.error;
        resolved.useRestriction = flag.value;
        flag = optionalBoolean(members, KEY_VALUE_LIST_ALLOWED, path);
        if (flag.error != null) return flag.error;
        resolved.valueListAllowed = flag.value;
        flag = optionalBoolean(members, KEY_AVAILABLE_AS_FIELD, path);
        if (flag.error != null) return flag.error;
        resolved.availableAsField = flag.value;
        flag = optionalBoolean(members, KEY_DENY_INCOMPLETE_VALUES, path);
        if (flag.error != null) return flag.error;
        resolved.denyIncompleteValues = flag.value;
        return null;
    }

    /** Restates a schema default/available value through the same declared-value writer. */
    static String declaredValueRefusal(TypeDescription declared, Value stored,
        DcsPresentationParser.LanguageContext languages)
    {
        return DcsDeclaredValues.declaredValueRefusal(declared, stored, languages);
    }
}
