/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.List;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.dcs.model.core.DataCompositionAppearance;
import com._1c.g5.v8.dt.dcs.model.core.DataCompositionParameter;
import com._1c.g5.v8.dt.dcs.model.core.DataCompositionParameterValue;
import com._1c.g5.v8.dt.dcs.model.core.InputParameters;
import com._1c.g5.v8.dt.dcs.model.core.ParameterValues;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionDataParameterValues;
import com._1c.g5.v8.dt.dcs.parameters.DcsAvailableParameter;
import com._1c.g5.v8.dt.dcs.parameters.DcsAvailableParameterCollection;
import com._1c.g5.v8.dt.mcore.Value;

/** Validates input, data, output and appearance parameters against the corresponding writer. */
final class DcsParameterGuard
{
    private DcsParameterGuard() {}

    /** Tests each item against the constructor of its containing parameter collection. */
    static String parameterValueRefusal(DataCompositionParameterValue item,
        DcsWriterCatalogues catalogues)
    {
        EObject appearanceRoot = item.eContainer();
        while (appearanceRoot instanceof DataCompositionParameterValue) appearanceRoot = appearanceRoot.eContainer();
        boolean appearance = appearanceRoot instanceof DataCompositionAppearance;
        if (!item.getNestedParameterValues().isEmpty() && !appearance)
        {
            return "nested parameter values cannot be written"; //$NON-NLS-1$
        }
        EObject holder = item.eContainer();
        List<Value> values = item.getValues();
        // The parameter name is written through the same untyped 'parameter' ValueSpec everywhere.
        String identity = item.getParameter() == null ? null
            : DcsSettingsValues.untypedValueRefusal(item.getParameter());
        if (holder instanceof InputParameters)
        {
            return inputParameterRefusal(item, values, identity);
        }
        if (holder instanceof DataCompositionDataParameterValues)
        {
            if (identity != null) return "its parameter: " + identity; //$NON-NLS-1$
            // One value is restated by 'value', several by 'values'; each through value().
            return eachValueRefusal(values, DcsSettingsValues::untypedValueRefusal);
        }
        if (isBlankOutputParameter(item, holder, values)) return null;
        return typedParameterRefusal(item, catalogues, appearance, values, holder);
    }

    private static boolean isBlankOutputParameter(DataCompositionParameterValue item, EObject holder,
        List<Value> values)
    {
        // Like applyParameterValuesPath, a blank output item needs no typed definition.
        return holder instanceof ParameterValues && !(holder instanceof DataCompositionAppearance)
            && item.getParameter() == null && values.isEmpty();
    }

    private static String inputParameterRefusal(DataCompositionParameterValue item, List<Value> values,
        String identity)
    {
        if (item.getParameter() == null)
        {
            return "the item has no parameter; an input-parameter body needs a parameter ValueSpec"; //$NON-NLS-1$
        }
        if (identity != null) return "its parameter: " + identity; //$NON-NLS-1$
        for (int i = 0; i < values.size(); i++)
        {
            String refusal = DcsSettingsValues.untypedValueRefusal(values.get(i));
            if (refusal != null)
            {
                return "value #" + i + ": " + refusal //$NON-NLS-1$ //$NON-NLS-2$
                    + "; input-parameter values are untyped ValueSpecs"; //$NON-NLS-1$
            }
        }
        return null;
    }

    private static String typedValuesRefusal(DataCompositionParameterValue item,
        DcsWriterCatalogues catalogues, boolean appearance, String name, List<Value> values,
        DcsAvailableParameter declared)
    {
        if (values.size() > 1)
        {
            if (appearance)
            {
                return values.size() + " values; an appearance key writes one typed value"; //$NON-NLS-1$
            }
            return values.size() + " values; '" + name //$NON-NLS-1$
                + "' takes one typed value; only data parameters accept 'values'"; //$NON-NLS-1$
        }
        if (values.isEmpty())
        {
            // An appearance parent may carry only nested values; a leaf needs its own value.
            return appearance && item.getNestedParameterValues().isEmpty()
                ? "no value; an appearance body has no valueless form - pass a value or nestedParameterValues" : null;
        }
        return eachValueRefusal(values, value -> appearance
            ? DcsSettingsValues.typedValueRefusal(declared.defValue(),
                value, catalogues.languages(), catalogues.namedColors())
            : DcsSettingsValueGuard.outputValueRefusal(declared,
                value, catalogues.languages(), catalogues.namedColors()));
    }

    private static String declaredParameterRefusal(DataCompositionParameterValue item,
        DcsWriterCatalogues catalogues, boolean appearance, String name, List<Value> values, EObject holder,
        DcsWriterCatalogues.Lookup catalogue)
    {
        DcsAvailableParameterCollection parameters = catalogue.parameters();
        if (appearance && holder instanceof DataCompositionParameterValue)
        {
            DataCompositionParameter parent = ((DataCompositionParameterValue)holder).getParameter();
            DcsAvailableParameter parentDefinition = parent == null ? null
                : DcsAppearanceWriter.findAppearanceParameter(parameters, parent.getValue());
            if (parentDefinition == null) return "nested appearance parameter needs a declared parent; copy its name from options";
            parameters = parentDefinition.getSubParameters();
        }
        DcsAvailableParameter declared = appearance
            ? DcsAppearanceWriter.findAppearanceParameter(parameters, name) : parameters.findItem(name);
        if (declared == null)
        {
            return "'" + name + "' is not in the platform catalogue for " + catalogues.version(); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return typedValuesRefusal(item, catalogues, appearance, name, values, declared);
    }

    private static String typedParameterRefusal(DataCompositionParameterValue item,
        DcsWriterCatalogues catalogues, boolean appearance, List<Value> values, EObject holder)
    {
        DcsWriterCatalogues.Lookup catalogue;
        if (appearance)
        {
            catalogue = catalogues.appearanceCatalogue();
        }
        else if (holder instanceof ParameterValues)
        {
            catalogue = catalogues.outputCatalogue((ParameterValues)holder);
        }
        else
        {
            catalogue = null;
        }
        if (catalogue == null || catalogue.failure() != null)
        {
            return "typed catalogue for platform " + catalogues.version() + " unavailable: " //$NON-NLS-1$ //$NON-NLS-2$
                + (catalogue == null ? "missing parameter-value holder" : catalogue.failure()); //$NON-NLS-1$
        }
        String name = item.getParameter() == null ? null : item.getParameter().getValue();
        if (name == null)
        {
            return "the item has no parameter name; the typed writer needs one"; //$NON-NLS-1$
        }
        return declaredParameterRefusal(item, catalogues, appearance, name, values, holder, catalogue);
    }

    /**
     * A data parameter's values are judged individually against its ValueSpec writer. Typed output
     * and appearance callers have already refused several values; a data-parameter refusal names
     * the position of the value it cannot restate.
     */
    private static String eachValueRefusal(List<Value> values,
        java.util.function.Function<Value, String> writerRefusal)
    {
        if (values.size() == 1) return writerRefusal.apply(values.get(0));
        for (int i = 0; i < values.size(); i++)
        {
            String refusal = writerRefusal.apply(values.get(i));
            if (refusal != null) return "value #" + i + ": " + refusal; //$NON-NLS-1$ //$NON-NLS-2$
        }
        return null;
    }
}
