/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSchemaModel.replace;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaPlan.ParameterPlan;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaPlan.ResolvedMembers;
import static com.ditrix.edt.mcp.server.utils.DcsWriter.*;

import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaParameter;

/** Applies schema parameter properties and values to the resolved model. */
final class DcsSchemaParameters
{
    private DcsSchemaParameters() {}

    /**
     * Writes one schema parameter: find-or-creates the {@link DataCompositionSchemaParameter} by name and
     * sets its (already-resolved) value type, an optional {@code title} {@link Presentation}, and an
     * optional {@link com._1c.g5.v8.dt.dcs.model.core.DataCompositionParameterUse use}.
     */
    static void applyParameter(DataCompositionSchema schema, ParameterPlan plan)
    {
        DataCompositionSchemaParameter parameter = getOrCreateParameter(schema, plan.name);
        ResolvedMembers resolved = plan.resolved;
        if (plan.members.has(KEY_VALUE_TYPE))
        {
            parameter.setValueType(resolved.valueType);
        }
        if (plan.title != null)
        {
            parameter.setTitle(DcsPresentationParser.build(plan.title));
        }
        if (plan.use != null)
        {
            parameter.setUse(plan.use);
        }
        if (plan.members.has(KEY_VALUES)) replace(parameter.getValues(), resolved.values);
        if (plan.members.has(KEY_AVAILABLE_VALUES))
            replace(parameter.getAvailableValues(), resolved.availableValues);
        if (plan.members.has(KEY_EXPRESSION)) parameter.setExpression(resolved.expression);
        applyParameterFlags(parameter, resolved);
        if (plan.members.has(KEY_FUNCTIONAL_OPTIONS_PARAMETER))
            parameter.setFunctionalOptionsParameter(resolved.functionalOptionsParameter);
        if (plan.members.has(KEY_INPUT_PARAMETERS))
            parameter.setInputParameters(resolved.inputParameters);
    }

    private static void applyParameterFlags(DataCompositionSchemaParameter parameter,
        ResolvedMembers resolved)
    {
        if (resolved.useRestriction != null)
            parameter.setUseRestriction(resolved.useRestriction.booleanValue());
        if (resolved.valueListAllowed != null)
            parameter.setValueListAllowed(resolved.valueListAllowed.booleanValue());
        if (resolved.availableAsField != null)
            parameter.setAvailableAsField(resolved.availableAsField.booleanValue());
        if (resolved.denyIncompleteValues != null)
            parameter.setDenyIncompleteValues(resolved.denyIncompleteValues.booleanValue());
    }

    /** Find-or-creates a schema parameter by name. */
    private static DataCompositionSchemaParameter getOrCreateParameter(DataCompositionSchema schema,
        String name)
    {
        for (DataCompositionSchemaParameter existing : schema.getParameters())
        {
            if (name.equals(existing.getName()))
            {
                return existing;
            }
        }
        DataCompositionSchemaParameter parameter =
            com._1c.g5.v8.dt.dcs.model.schema.DcsFactory.eINSTANCE.createDataCompositionSchemaParameter();
        parameter.setName(name);
        schema.getParameters().add(parameter);
        return parameter;
    }
}
