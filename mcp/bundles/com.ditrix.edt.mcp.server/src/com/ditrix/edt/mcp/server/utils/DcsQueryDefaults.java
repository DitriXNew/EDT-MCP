/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.util.List;

import org.eclipse.emf.ecore.util.EcoreUtil;

import com._1c.g5.v8.bm.integration.IBmEditingContext;
import com._1c.g5.v8.dt.common.StringUtils;
import com._1c.g5.v8.dt.core.V8Commands;
import com._1c.g5.v8.dt.dcs.DcsDataSetInfoAvailableParameterInfo;
import com._1c.g5.v8.dt.dcs.DcsDataSetInfoV8LocalQuery;
import com._1c.g5.v8.dt.dcs.dataset.fields.EmptyQueryDataSetWrapperBase;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetQuery;
import com._1c.g5.v8.dt.dcs.model.schema.DcsFactory;
import com._1c.g5.v8.dt.dcs.model.schema.DcsPackage;
import com._1c.g5.v8.dt.dcs.path.DcsPath;
import com._1c.g5.v8.dt.dcs.typedvalue.TypedValueFactory;
import com._1c.g5.v8.dt.mcore.UndefinedValue;
import com._1c.g5.v8.dt.platform.core.typeinfo.TypeProviderService;

/** Applies designer defaults for query fields and parameters in the supplied editing context. */
final class DcsQueryDefaults
{
    private DcsQueryDefaults() { }

    static void fillFields(DataCompositionSchemaDataSetQuery dataSet, DcsDataSetInfoV8LocalQuery info,
        String language, int alias, IBmEditingContext editing)
    {
        var wrapper = new EmptyQueryDataSetWrapperBase(dataSet, false, language, alias);
        V8Commands.CompoundV8Command command = wrapper.fillDataSetFields(
            info.getAvailableUserFields(new DcsPath()));
        command.execute(editing);
    }

    /** The designer's Parameters.fillDSParameters creation rules; existing authored parameters survive. */
    static void addParameters(DataCompositionSchema schema,
        List<DcsDataSetInfoAvailableParameterInfo> available, String language, int alias)
    {
        for (var source : available)
        {
            DcsPath path = source.name[alias];
            if (path == null || path.isEmpty()) path = source.name[0];
            String name = path.toString();
            if (schema.getParameters().stream().anyMatch(p -> name.equalsIgnoreCase(p.getName()))) continue;
            var parameter = DcsFactory.eINSTANCE.createDataCompositionSchemaParameter();
            parameter.setName(name);
            var core = com._1c.g5.v8.dt.dcs.model.core.DcsFactory.eINSTANCE;
            var title = core.createPresentation();
            var text = core.createLocalString();
            text.getContent().put(language, StringUtils.nameToText(name));
            title.setLocalValue(text);
            parameter.setTitle(title);
            if (source.valueType != null)
            {
                var types = source.valueType.cloneSource().toTypeDescription();
                var allowed = TypeProviderService.INSTANCE.getTypeDescriptionInfo(parameter,
                    DcsPackage.Literals.DATA_COMPOSITION_SCHEMA_PARAMETER__VALUE_TYPE);
                types.getTypes().removeIf(type -> !allowed.contains(type));
                parameter.setValueType(types);
            }
            parameter.setValueListAllowed(source.valueListAllowed);
            parameter.setUseRestriction(source.mandatory);
            if (source.defaultValue instanceof UndefinedValue)
            {
                if (source.valueType != null) parameter.getValues().add(
                    TypedValueFactory.INSTANCE.createValue(source.valueType.toTypeDescription()));
            }
            else if (source.defaultValue != null)
                parameter.getValues().add(EcoreUtil.copy(source.defaultValue));
            schema.getParameters().add(parameter);
        }
    }
}
