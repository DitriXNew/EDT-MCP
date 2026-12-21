/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsAppearanceWriter.findAppearanceParameter;
import static com.ditrix.edt.mcp.server.utils.DcsParameterChecks.AvailableParametersResult;
import static com.ditrix.edt.mcp.server.utils.DcsPlatformParameters.platformVersion;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsCommit.copy;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.array;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.arrayObject;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.bool;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.index;
import static com.ditrix.edt.mcp.server.utils.DcsPlatformParameters.parameterName;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsScope.parseScratch;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.*;

import java.util.ArrayList;
import java.util.List;

import com._1c.g5.v8.dt.dcs.model.core.DataCompositionParameter;
import com._1c.g5.v8.dt.dcs.model.core.DataCompositionParameterValue;
import com._1c.g5.v8.dt.dcs.model.core.ParameterValues;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionDataParameterValues;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionOutputParameterValues;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionSettings;
import com._1c.g5.v8.dt.dcs.model.settings.DcsFactory;
import com._1c.g5.v8.dt.dcs.model.settings.SettingsParameterValue;
import com._1c.g5.v8.dt.dcs.parameters.DcsAvailableParameter;
import com._1c.g5.v8.dt.dcs.parameters.DcsAvailableParameterCollection;
import com._1c.g5.v8.dt.mcore.Value;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/** Writes data and output parameter values on a detached settings tree. */
final class DcsParameterWriter
{
    private static final String PARAMETER_2 = ".parameter"; //$NON-NLS-1$
    private static final String VALUE_2 = ".value"; //$NON-NLS-1$

    private DcsParameterWriter() {}

    static String applyParameterPath(DataCompositionSettings settings, List<String> path,
        JsonObject body, String action, DcsPresentationParser.LanguageContext languages,
        Version version, boolean dataParameters)
    {
        String where = dataParameters ? "dataParameters" : "outputParameters"; //$NON-NLS-1$ //$NON-NLS-2$
        ParameterValues holder = initialParameters(settings, path, action, dataParameters);
        if (holder == null)
        {
            if (ACTION_UPDATE.equals(action))
            {
                return "action='update' cannot find " + where + ". Use action='upsert' to create it."; //$NON-NLS-1$ //$NON-NLS-2$
            }
            holder = dataParameters ? DcsFactory.eINSTANCE.createDataCompositionDataParameterValues()
                : DcsFactory.eINSTANCE.createDataCompositionOutputParameterValues();
        }
        String error = applyParameterValuesPath(holder, path, body, new DcsAuthoring(action, languages, version),
            dataParameters ? null : OutputParameterCatalogue.SETTINGS, where);
        if (error != null) return error;
        if (dataParameters)
        {
            settings.setDataParameters((DataCompositionDataParameterValues)holder);
        }
        else
        {
            settings.setOutputParameters((DataCompositionOutputParameterValues)holder);
        }
        return null;
    }

    private static ParameterValues initialParameters(DataCompositionSettings settings, List<String> path,
        String action, boolean dataParameters)
    {
        if (ACTION_REPLACE.equals(action) && path.isEmpty()) return null;
        return dataParameters ? copy(settings.getDataParameters()) : copy(settings.getOutputParameters());
    }

    static String applyParameterValuesPath(ParameterValues holder, List<String> path,
        JsonObject body, DcsAuthoring authoring, OutputParameterCatalogue catalogue, String where)
    {
        if (path.isEmpty())
        {
            return applyParameters(holder, body, authoring.action(), authoring.languages(), authoring.version(),
                catalogue, where);
        }
        if (path.size() == 2 && KEY_ITEMS.equals(path.get(0)))
        {
            int selected = index(path.get(1), holder.getItems().size(), where + "/items"); //$NON-NLS-1$
            if (parseScratch().indexError != null)
            {
                return parseScratch().indexError;
            }
            DataCompositionParameterValue item = holder.getItems().get(selected);
            if (!(item instanceof SettingsParameterValue))
            {
                return "Parameter item index '" + path.get(1) + "' is " //$NON-NLS-1$ //$NON-NLS-2$
                    + item.eClass().getName() + ", not SettingsParameterValue. Choose an address from get."; //$NON-NLS-1$
            }
            String at = where + "/items/" + path.get(1); //$NON-NLS-1$
            return applyParameterAt(holder, body, authoring, catalogue, at, selected, item);
        }
        return "Parameter-settings address at '" + where //$NON-NLS-1$
            + "' must end at the holder or items/<index>. Copy it from get."; //$NON-NLS-1$
    }

    private static String applyParameterAt(ParameterValues holder, JsonObject body, DcsAuthoring authoring,
        OutputParameterCatalogue catalogue, String at, int selected, DataCompositionParameterValue item)
    {
        DcsPresentationParser.LanguageContext languages = authoring.languages();
        Version version = authoring.version();
        boolean needsTypedDefinition = body.has(DcsWriter.KEY_PARAMETER) || body.has(DcsWriter.KEY_VALUE)
            || body.has(KEY_VALUES);
        AvailableParametersResult typed = needsTypedDefinition
            ? DcsParameterChecks.availableOutputParameters(catalogue, version, languages, at)
            : AvailableParametersResult.success(null);
        if (typed.error != null) return typed.error;
        if (ACTION_REPLACE.equals(authoring.action()))
        {
            // Rebuilt, not patched: value, use, viewMode and the user-setting scaffolding must
            // not survive a replace that never named them. There is only one shape here, so
            // the rebuild is the factory call itself.
            SettingsParameterValue fresh = DcsFactory.eINSTANCE.createSettingsParameterValue();
            String error = applyParameterItem(fresh, body, languages, typed.parameters,
                platformVersion(version), at);
            if (error == null)
            {
                holder.getItems().set(selected, fresh);
            }
            return error;
        }
        return applyParameterItem((SettingsParameterValue)item, body, languages,
            typed.parameters, platformVersion(version), at);
    }

    static String applyParameters(ParameterValues holder, JsonObject body, String action,
        DcsPresentationParser.LanguageContext languages, Version version,
        OutputParameterCatalogue catalogue, String path)
    {
        String members = JsonUtils.unknownMemberError(body, path, KEY_ITEMS);
        if (members != null)
        {
            return members;
        }
        if (!body.has(KEY_ITEMS))
        {
            return null;
        }
        JsonArray items = array(body, KEY_ITEMS, path);
        if (items == null)
        {
            return parseScratch().arrayError;
        }
        if (ACTION_UPDATE.equals(action) && !items.isEmpty())
        {
            return "action='update' needs an exact parameter item index at '" + path //$NON-NLS-1$
                + "'. Copy it from get; use upsert to append an item."; //$NON-NLS-1$
        }
        AvailableParametersResult typed = items.isEmpty()
            ? AvailableParametersResult.success(null)
            : DcsParameterChecks.availableOutputParameters(catalogue, version, languages, path);
        if (typed.error != null) return typed.error;
        if (ACTION_REPLACE.equals(action)) holder.getItems().clear();
        return appendParameters(holder, items, languages, version, typed.parameters, path);
    }

    private static String appendParameters(ParameterValues holder, JsonArray items,
        DcsPresentationParser.LanguageContext languages, Version version,
        DcsAvailableParameterCollection parameters, String path)
    {
        for (int i = 0; i < items.size(); i++)
        {
            JsonObject bodyItem = arrayObject(items, i, path + ".items"); //$NON-NLS-1$
            if (bodyItem == null)
            {
                return parseScratch().arrayObjectError;
            }
            SettingsParameterValue item = DcsFactory.eINSTANCE.createSettingsParameterValue();
            String error = applyParameterItem(item, bodyItem, languages, parameters,
                platformVersion(version), path + ".items[" + i + "]"); //$NON-NLS-1$ //$NON-NLS-2$
            if (error != null)
            {
                return error;
            }
            holder.getItems().add(item);
        }
        return null;
    }

    static String applyParameterItem(SettingsParameterValue item, JsonObject body,
        DcsPresentationParser.LanguageContext languages,
        DcsAvailableParameterCollection available, Version version, String path)
    {
        return applyParameterItem(item, body, languages, available, version, path, false);
    }

    static String applyParameterItem(SettingsParameterValue item, JsonObject body,
        DcsPresentationParser.LanguageContext languages,
        DcsAvailableParameterCollection available, Version version, String path, boolean appearance)
    {
        return new ParameterItemWriter(languages, available, version, path, appearance).apply(item, body);
    }

    private record ParameterItemWriter(DcsPresentationParser.LanguageContext languages,
        DcsAvailableParameterCollection available, Version version, String path, boolean appearance)
    {
        String apply(SettingsParameterValue item, JsonObject body)
        {
            String members = JsonUtils.unknownMemberError(body, path, DcsWriter.KEY_PARAMETER, DcsWriter.KEY_VALUE, KEY_VALUES, KEY_USE,
                KEY_VIEW_MODE, KEY_USER_SETTING_ID, KEY_USER_SETTING_PRESENTATION);
            if (members != null)
            {
                return members;
            }
            if (available == null && body.has(DcsWriter.KEY_VALUE) && body.has(KEY_VALUES))
            {
                return "Parameter item at '" + path + "' takes 'value' or 'values', not both. Pass one " //$NON-NLS-1$ //$NON-NLS-2$
                    + "value in 'value', or every value of the item in 'values'."; //$NON-NLS-1$
            }
            if (body.has(DcsWriter.KEY_PARAMETER)) return setParameter(item, body);
            boolean writesValues = body.has(DcsWriter.KEY_VALUE) || body.has(KEY_VALUES);
            if (available != null && writesValues) return useExistingParameter(item, body);
            return applyValues(item, body, null);
        }

        private String setParameter(SettingsParameterValue item, JsonObject body)
        {
            ValueResult parameter = DcsSettingsValueWriter.value(body.get(DcsWriter.KEY_PARAMETER), path + PARAMETER_2);
            if (parameter.error != null)
            {
                return parameter.error;
            }
            if (!(parameter.value instanceof DataCompositionParameter identity))
            {
                return "Value at '" + path //$NON-NLS-1$
                    + ".parameter' must use kind='parameter'. Change its kind and retry."; //$NON-NLS-1$
            }
            DcsAvailableParameter declared = null;
            if (available != null)
            {
                String name = identity.getValue();
                declared = findDeclaration(name);
                if (declared == null) return unknownOutputParameter(name, available, version, path + PARAMETER_2);
                identity.setValue(parameterName(declared, languages));
            }
            item.setParameter(identity);
            return applyValues(item, body, declared);
        }

        private String useExistingParameter(SettingsParameterValue item, JsonObject body)
        {
            String name = item.getParameter() == null ? null : item.getParameter().getValue();
            if (name == null || name.isEmpty())
            {
                return "Output parameter value at '" + path //$NON-NLS-1$
                    + ".value' needs a declared 'parameter'. Pass a typed parameter name."; //$NON-NLS-1$
            }
            DcsAvailableParameter declared = findDeclaration(name);
            if (declared == null)
            {
                return unknownOutputParameter(name, available, version,
                    path + PARAMETER_2);
            }
            item.getParameter().setValue(parameterName(declared, languages));
            return applyValues(item, body, declared);
        }

        private DcsAvailableParameter findDeclaration(String name)
        {
            return appearance ? findAppearanceParameter(available, name) : available.findItem(name);
        }

        private String applyValues(SettingsParameterValue item, JsonObject body, DcsAvailableParameter declared)
        {
            if (declared != null && body.has(KEY_VALUES))
            {
                return "Output parameter '" + declared.key(0) + "' at '" + path //$NON-NLS-1$ //$NON-NLS-2$
                    + ".values' accepts one typed 'value', not a 'values' array. Pass it in 'value'; " //$NON-NLS-1$
                    + "only data parameters accept 'values'."; //$NON-NLS-1$
            }
            if (body.has(DcsWriter.KEY_VALUE))
            {
                ValueResult mapped = available == null
                    ? DcsSettingsValueWriter.value(body.get(DcsWriter.KEY_VALUE), path + VALUE_2)
                    : DcsParameterChecks.outputParameterValue(body.get(DcsWriter.KEY_VALUE), declared, languages,
                        path + VALUE_2);
                if (mapped.error != null)
                {
                    return mapped.error;
                }
                item.getValues().clear();
                item.getValues().add(mapped.value);
            }
            else if (body.has(KEY_VALUES))
            {
                ValuesResult mapped = parameterValues(body, path);
                if (mapped.error != null)
                {
                    return mapped.error;
                }
                item.getValues().clear();
                item.getValues().addAll(mapped.values);
            }
            else if (existingValueMismatch(item, declared))
            {
                return DcsParameterChecks.typedValueMismatch(declared.defValue(), item.getValues().get(0),
                    path + VALUE_2).error;
            }
            return applyParameterUse(item, body, languages, path);
        }

        private boolean existingValueMismatch(SettingsParameterValue item, DcsAvailableParameter declared)
        {
            return declared != null && !item.getValues().isEmpty()
                && !DcsParameterChecks.hasExpectedType(declared.defValue(), item.getValues().get(0));
        }

        private static String applyParameterUse(SettingsParameterValue item, JsonObject body,
            DcsPresentationParser.LanguageContext languages, String path)
        {
            if (body.has(KEY_USE))
            {
                Boolean use = bool(body, KEY_USE, path);
                if (use == null)
                {
                    return parseScratch().booleanError;
                }
                item.setUse(use.booleanValue());
            }
            return DcsSettingsScaffold.applyParameterScaffold(item, body, languages, path);
        }

        /** Every data-parameter value is built by its own untyped ValueSpec writer. */
        private static ValuesResult parameterValues(JsonObject body, String path)
        {
            JsonArray raw = array(body, KEY_VALUES, path);
            if (raw == null)
            {
                return new ValuesResult(null, parseScratch().arrayError);
            }
            List<Value> values = new ArrayList<>();
            for (int i = 0; i < raw.size(); i++)
            {
                String at = path + ".values[" + i + "]"; //$NON-NLS-1$ //$NON-NLS-2$
                ValueResult mapped = DcsSettingsValueWriter.value(raw.get(i), at);
                if (mapped.error != null)
                {
                    return new ValuesResult(null, mapped.error);
                }
                values.add(mapped.value);
            }
            return new ValuesResult(values, null);
        }

        private record ValuesResult(List<Value> values, String error)
        {
        }

        private static String unknownOutputParameter(String name,
            DcsAvailableParameterCollection parameters, Version version, String path)
        {
            return "Unknown output parameter '" + name + "' at '" + path //$NON-NLS-1$ //$NON-NLS-2$
                + "'. Use one of the typed keys for platform " + version + ": " //$NON-NLS-1$ //$NON-NLS-2$
                + parameterKeys(parameters) + ". Remove '" + name + "' or correct its spelling."; //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    static String parameterKeys(DcsAvailableParameterCollection parameters)
    {
        final int limit = 24;
        List<String> keys = new ArrayList<>();
        int shown = Math.min(parameters.itemsCount(), limit);
        for (int i = 0; i < shown; i++)
        {
            keys.add(parameters.getItemAt(i).key(0));
        }
        String result = String.join(", ", keys); //$NON-NLS-1$
        int remaining = parameters.itemsCount() - shown;
        return remaining == 0 ? result : result + ", ... (" + remaining + " more)"; //$NON-NLS-1$ //$NON-NLS-2$
    }
}
