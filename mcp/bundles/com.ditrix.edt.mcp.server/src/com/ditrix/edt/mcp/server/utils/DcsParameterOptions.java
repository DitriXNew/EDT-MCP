/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

import org.eclipse.emf.common.util.Enumerator;
import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.dcs.model.core.LocalString;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionGroupField;
import com._1c.g5.v8.dt.dcs.parameters.DcsAvailableParameter;
import com._1c.g5.v8.dt.dcs.parameters.DcsAvailableParameterCollection;
import com._1c.g5.v8.dt.dcs.path.DcsPathException;
import com._1c.g5.v8.dt.mcore.BooleanValue;
import com._1c.g5.v8.dt.mcore.ColorValue;
import com._1c.g5.v8.dt.mcore.DateValue;
import com._1c.g5.v8.dt.mcore.EnumValue;
import com._1c.g5.v8.dt.mcore.FontValue;
import com._1c.g5.v8.dt.mcore.NumberValue;
import com._1c.g5.v8.dt.mcore.StringValue;
import com._1c.g5.v8.dt.mcore.Value;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.utils.DcsOptions.Option;
import com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.AppearanceCatalogue;
import com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.OutputParameterCatalogue;
import com.ditrix.edt.mcp.server.utils.DcsTargetResolver.TargetKind;

/** Resolves platform catalogues and the writable parameter types for an options target. */
final class DcsParameterOptions
{
    private static final Map<String, OutputParameterCatalogue> OUTPUT_TYPES = Map.of(
        "outputParameter", OutputParameterCatalogue.SETTINGS, //$NON-NLS-1$
        "userSettings", OutputParameterCatalogue.SETTINGS, //$NON-NLS-1$
        "grouping", OutputParameterCatalogue.GROUP, //$NON-NLS-1$
        "table", OutputParameterCatalogue.TABLE, //$NON-NLS-1$
        "chart", OutputParameterCatalogue.CHART); //$NON-NLS-1$

    private DcsParameterOptions()
    {
        // Utility class
    }

    static String load(List<Option> options, TargetKind targetKind, DcsAddress address,
        String type, DcsReadPointers.OptionsNode node, Version version,
        DcsPresentationParser.LanguageContext languages)
    {
        try
        {
            if ("conditionalAppearance".equals(type)) //$NON-NLS-1$
            {
                AppearanceCatalogue catalogue = appearanceCatalogue(targetKind);
                addParameters(options, "appearance", //$NON-NLS-1$
                    DcsPlatformParameters.appearanceParameters(catalogue, version,
                        languages.resolvedCode()), languages);
            }
            OutputParameterCatalogue root = type == null ? null : OUTPUT_TYPES.get(type);
            if (!(node.value instanceof DataCompositionGroupField) && root != null)
            {
                OutputParameterCatalogue catalogue = address.hasPointer()
                    ? outputCatalogue(node.value, node.owner) : root;
                if (catalogue == null)
                {
                    return "Address '" + address //$NON-NLS-1$
                        + "' is not an output-parameter, grouping, table, or chart holder."; //$NON-NLS-1$
                }
                addParameters(options, "output parameter", //$NON-NLS-1$
                    DcsPlatformParameters.outputParameters(catalogue, version,
                        languages.resolvedCode()), languages);
            }
        }
        catch (DcsPathException | RuntimeException e)
        {
            return "Could not load DCS options for platform " //$NON-NLS-1$
                + (version == null ? Version.LATEST : version) + ": " + e.getMessage(); //$NON-NLS-1$
        }
        return null;
    }

    private static AppearanceCatalogue appearanceCatalogue(TargetKind targetKind)
    {
        if (targetKind == TargetKind.FORM) return AppearanceCatalogue.FORM;
        if (targetKind == TargetKind.DYNAMIC_LIST) return AppearanceCatalogue.DYNAMIC_LIST;
        return AppearanceCatalogue.SCHEMA;
    }

    private static void addParameters(List<Option> result, String kind,
        DcsAvailableParameterCollection parameters,
        DcsPresentationParser.LanguageContext languages)
    {
        for (int i = 0; i < parameters.itemsCount(); i++)
        {
            DcsAvailableParameter parameter = parameters.getItemAt(i);
            Value value = parameter.defValue();
            Enumerator enumerator = value instanceof EnumValue ? ((EnumValue)value).getValue() : null;
            result.add(new Option(kind, DcsPlatformParameters.parameterName(parameter, languages),
                declaredValueType(parameter, value, enumerator),
                DcsSettingsEnums.enumeratorLiterals(enumerator)));
            addParameters(result, kind, parameter.getSubParameters(), languages);
        }
    }

    /**
     * Describes the value the writer actually validates, rather than the EMF records in the
     * catalogue's type description. The latter can contain anonymous {@code Type} entries and can
     * describe a wider union than the catalogue's single writable default value (notably Text).
     */
    private static String declaredValueType(DcsAvailableParameter parameter, Value value,
        Enumerator enumerator)
    {
        String primitive = primitiveType(value);
        if (primitive != null) return primitive;
        String platformType = usefulPlatformType(parameter);
        if (!platformType.isEmpty()) return platformType;
        if (value instanceof EnumValue)
        {
            return enumerator == null ? "platform enum" : enumerator.getClass().getSimpleName(); //$NON-NLS-1$
        }
        if (value == null) return "unknown"; //$NON-NLS-1$
        String modelType = value.eClass().getName();
        return modelType.endsWith("Value") //$NON-NLS-1$
            ? modelType.substring(0, modelType.length() - "Value".length()) : modelType; //$NON-NLS-1$
    }

    private static String primitiveType(Value value)
    {
        if (value instanceof ColorValue) return "Color"; //$NON-NLS-1$
        if (value instanceof FontValue) return "Font"; //$NON-NLS-1$
        if (value instanceof BooleanValue) return "Boolean"; //$NON-NLS-1$
        if (value instanceof NumberValue) return "Number"; //$NON-NLS-1$
        if (value instanceof StringValue) return "String"; //$NON-NLS-1$
        if (value instanceof DateValue) return "Date"; //$NON-NLS-1$
        if (value instanceof LocalString)
        {
            return "LocalString"; //$NON-NLS-1$
        }
        return null;
    }

    private static String usefulPlatformType(DcsAvailableParameter parameter)
    {
        String declared = DcsStructureReader.describeType(parameter.getType());
        List<String> concepts = Arrays.stream(declared.split(",")) //$NON-NLS-1$
            .map(String::trim)
            .filter(concept -> !concept.isEmpty())
            .filter(concept -> !"Type".equals(concept)) //$NON-NLS-1$
            .distinct()
            .toList();
        return concepts.size() == 1 ? concepts.get(0) : ""; //$NON-NLS-1$
    }

    private static OutputParameterCatalogue outputCatalogue(Object value, EObject owner)
    {
        EObject current = value instanceof EObject ? (EObject)value : owner;
        while (current != null)
        {
            OutputParameterCatalogue catalogue = holderCatalogue(current.eClass().getName());
            if (catalogue != null) return catalogue;
            current = current.eContainer();
        }
        return null;
    }

    private static OutputParameterCatalogue holderCatalogue(String name)
    {
        if (name.contains("ChartGroup")) return OutputParameterCatalogue.CHART_GROUP; //$NON-NLS-1$
        if (name.contains("Chart")) return OutputParameterCatalogue.CHART; //$NON-NLS-1$
        if (name.contains("TableGroup")) return OutputParameterCatalogue.TABLE_GROUP; //$NON-NLS-1$
        if (name.contains("Table")) return OutputParameterCatalogue.TABLE; //$NON-NLS-1$
        if (name.contains("GroupOutputParameter") //$NON-NLS-1$
            || "DataCompositionGroup".equals(name)) //$NON-NLS-1$
        {
            return OutputParameterCatalogue.GROUP;
        }
        if (name.contains("OutputParameterValues") //$NON-NLS-1$
            || "DataCompositionSettings".equals(name)) //$NON-NLS-1$
        {
            return OutputParameterCatalogue.SETTINGS;
        }
        return null;
    }
}
