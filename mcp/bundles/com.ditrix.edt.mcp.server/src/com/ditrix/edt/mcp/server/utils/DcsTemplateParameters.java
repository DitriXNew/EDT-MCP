/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsTemplateBody.AREA;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateBody.KEY_EXPRESSION;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateBody.KEY_FIELD;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateBody.KEY_FIELD_EXPRESSION;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateBody.KEY_KIND;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateBody.KEY_MAIN_ACTION;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateBody.KEY_NAME;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateBody.KEY_PARAMETERS;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateBody.KIND_DETAILS;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateBody.KIND_EXPRESSION;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateJson.array;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateJson.literal;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateJson.literals;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateJson.string;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import com._1c.g5.v8.dt.dcs.model.areaTemplate.AreaTemplateParameter;
import com._1c.g5.v8.dt.dcs.model.areaTemplate.DataCompositionDetailsAreaParameter;
import com._1c.g5.v8.dt.dcs.model.areaTemplate.DataCompositionDetailsAreaParameterFieldExpression;
import com._1c.g5.v8.dt.dcs.model.areaTemplate.DataCompositionExpressionAreaParameter;
import com._1c.g5.v8.dt.dcs.model.details.DataCompositionDetailsProcessingAction;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaTemplateDescription;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/** Builds area template expressions and drill-down parameter definitions. */
final class DcsTemplateParameters
{
    private DcsTemplateParameters() { }

    private static String appendTemplateParameter(String path, int i, JsonArray parameters,
        List<AreaTemplateParameter> built, Set<String> names)
    {
        String parameterPath = path + ".parameters[" + i + "]"; //$NON-NLS-1$ //$NON-NLS-2$
        if (!parameters.get(i).isJsonObject())
        {
            return "'" + parameterPath + "' must be a template parameter object."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        ParameterResult parameter = buildParameter(parameters.get(i).getAsJsonObject(), parameterPath);
        if (parameter.error != null) return parameter.error;
        if (!names.add(parameter.value.getName().toLowerCase(Locale.ROOT)))
        {
            return "Template parameter '" + parameter.value.getName() + "' at '" + parameterPath //$NON-NLS-1$ //$NON-NLS-2$
                + "' repeats an earlier name (names are compared case-insensitively). Give each " //$NON-NLS-1$
                + "parameter its own name."; //$NON-NLS-1$
        }
        built.add(parameter.value);
        return null;
    }

    static String applyParameters(DataCompositionSchemaTemplateDescription target, JsonObject spec,
        String path, boolean authoritative)
    {
        if (spec.has(KEY_PARAMETERS))
        {
            JsonArray parameters = array(spec, KEY_PARAMETERS);
            if (parameters == null)
            {
                return "'" + path + ".parameters' must be an array of template parameters."; //$NON-NLS-1$ //$NON-NLS-2$
            }
            List<AreaTemplateParameter> built = new ArrayList<>();
            Set<String> names = new LinkedHashSet<>();
            for (int i = 0; i < parameters.size(); i++)
            {
                String parameterError = appendTemplateParameter(path, i, parameters, built, names);
                if (parameterError != null) return parameterError;
            }
            target.getParameters().clear();
            target.getParameters().addAll(built);
        }
        else if (authoritative)
        {
            target.getParameters().clear();
        }
        return null;
    }
    private static ParameterResult buildParameter(JsonObject spec, String path)
    {
        String kind = spec.has(KEY_KIND) ? string(spec, KEY_KIND) : KIND_EXPRESSION;
        if (!KIND_EXPRESSION.equals(kind) && !KIND_DETAILS.equals(kind))
        {
            return ParameterResult.failure("'" + path + ".kind' is '" + spec.get(KEY_KIND) //$NON-NLS-1$ //$NON-NLS-2$
                + "'. Use 'expression' (the default) or 'details'."); //$NON-NLS-1$
        }
        String members = KIND_EXPRESSION.equals(kind)
            ? JsonUtils.unknownMemberError(spec, path, KEY_NAME, KEY_KIND, KEY_EXPRESSION)
            : JsonUtils.unknownMemberError(spec, path, KEY_NAME, KEY_KIND, KEY_FIELD_EXPRESSION,
                KEY_MAIN_ACTION);
        if (members != null) return ParameterResult.failure(members);
        String name = string(spec, KEY_NAME);
        if (name == null || name.isEmpty())
        {
            return ParameterResult.failure("'" + path + ".name' must be a non-empty template parameter name."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (KIND_EXPRESSION.equals(kind))
        {
            return buildExpressionParameter(spec, path, name);
        }
        return buildDetailsParameter(spec, path, name);
    }

    private static ParameterResult buildExpressionParameter(JsonObject spec, String path, String name)
    {
        DataCompositionExpressionAreaParameter parameter =
            AREA.createDataCompositionExpressionAreaParameter();
        parameter.setName(name);
        if (spec.has(KEY_EXPRESSION))
        {
            String expression = string(spec, KEY_EXPRESSION);
            if (expression == null) return ParameterResult.failure("'" + path + ".expression' must be a string."); //$NON-NLS-1$ //$NON-NLS-2$
            parameter.setExpression(expression);
        }
        return ParameterResult.success(parameter);
    }

    private static String appendFieldExpression(JsonObject item, String itemPath,
        DataCompositionDetailsAreaParameter parameter)
    {
        DataCompositionDetailsAreaParameterFieldExpression built =
            AREA.createDataCompositionDetailsAreaParameterFieldExpression();
        for (String member : List.of(KEY_FIELD, KEY_EXPRESSION))
        {
            if (!item.has(member)) continue;
            String text = string(item, member);
            if (text == null) return "'" + itemPath + "." + member //$NON-NLS-1$ //$NON-NLS-2$
                + "' must be a string."; //$NON-NLS-1$
            if (KEY_FIELD.equals(member)) built.setField(text);
            else built.setExpression(text);
        }
        parameter.getFieldExpression().add(built);
        return null;
    }

    private static ParameterResult setMainAction(JsonObject spec, String path,
        DataCompositionDetailsAreaParameter parameter)
    {
        if (spec.has(KEY_MAIN_ACTION))
        {
            DataCompositionDetailsProcessingAction action = literal(string(spec, KEY_MAIN_ACTION),
                DataCompositionDetailsProcessingAction.VALUES);
            if (action == null)
            {
                return ParameterResult.failure("'" + path + ".mainAction' is " + spec.get(KEY_MAIN_ACTION) //$NON-NLS-1$ //$NON-NLS-2$
                    + ". Use one of the platform literals: " //$NON-NLS-1$
                    + literals(DataCompositionDetailsProcessingAction.VALUES) + "."); //$NON-NLS-1$
            }
            parameter.setMainAction(action);
        }
        return ParameterResult.success(parameter);
    }

    private static ParameterResult buildDetailsParameter(JsonObject spec, String path, String name)
    {
        DataCompositionDetailsAreaParameter parameter = AREA.createDataCompositionDetailsAreaParameter();
        parameter.setName(name);
        if (spec.has(KEY_FIELD_EXPRESSION))
        {
            JsonArray expressions = array(spec, KEY_FIELD_EXPRESSION);
            if (expressions == null)
            {
                return ParameterResult.failure("'" + path + ".fieldExpression' must be an array of " //$NON-NLS-1$ //$NON-NLS-2$
                    + "{field, expression} objects."); //$NON-NLS-1$
            }
            for (int i = 0; i < expressions.size(); i++)
            {
                String itemPath = path + ".fieldExpression[" + i + "]"; //$NON-NLS-1$ //$NON-NLS-2$
                if (!expressions.get(i).isJsonObject()) return ParameterResult.failure("'" + itemPath //$NON-NLS-1$
                    + "' must be a {field, expression} object."); //$NON-NLS-1$
                JsonObject item = expressions.get(i).getAsJsonObject();
                String itemMembers = JsonUtils.unknownMemberError(item, itemPath, KEY_FIELD, KEY_EXPRESSION);
                if (itemMembers != null) return ParameterResult.failure(itemMembers);
                String expressionError = appendFieldExpression(item, itemPath, parameter);
                if (expressionError != null) return ParameterResult.failure(expressionError);
            }
        }
        return setMainAction(spec, path, parameter);
    }
    private static final class ParameterResult
    {
        final AreaTemplateParameter value;
        final String error;

        private ParameterResult(AreaTemplateParameter value, String error)
        {
            this.value = value;
            this.error = error;
        }

        static ParameterResult success(AreaTemplateParameter value)
        {
            return new ParameterResult(value, null);
        }

        static ParameterResult failure(String error)
        {
            return new ParameterResult(null, error);
        }
    }
}
