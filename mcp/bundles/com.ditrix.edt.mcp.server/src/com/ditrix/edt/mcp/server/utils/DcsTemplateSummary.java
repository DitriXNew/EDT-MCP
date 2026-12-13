/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.dt.dcs.model.core.DataCompositionField;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaGroupTemplate;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaTemplateDescription;

/** Reads template shape and formats compact values for the DCS projection. */
final class DcsTemplateSummary
{
    private DcsTemplateSummary() { }

    static final String UNSET = "(unset)"; //$NON-NLS-1$

    /** The area body of one template and the counts a read reports for it. */
    static final class Body
    {
        final EObject node;
        final int rows;
        final int cells;
        final List<?> parameters;

        private Body(EObject node, int rows, int cells, List<?> parameters)
        {
            this.node = node;
            this.rows = rows;
            this.cells = cells;
            this.parameters = parameters;
        }

        static Body of(EObject template)
        {
            EObject node = asEObject(feature(template, "template")); //$NON-NLS-1$
            int rows = 0;
            int cells = 0;
            for (Object item : list(node, "items")) //$NON-NLS-1$
            {
                rows++;
                cells += list(asEObject(item), "cells").size(); //$NON-NLS-1$
            }
            return new Body(node, rows, cells, list(template, "parameters")); //$NON-NLS-1$
        }
    }

    static String parameterExpression(EObject parameter)
    {
        EStructuralFeature expression = parameter.eClass().getEStructuralFeature("expression"); //$NON-NLS-1$
        if (expression != null)
        {
            Object value = parameter.eGet(expression);
            return value == null ? "" : value.toString(); //$NON-NLS-1$
        }
        EStructuralFeature fields = parameter.eClass().getEStructuralFeature("fieldExpression"); //$NON-NLS-1$
        if (fields != null)
        {
            return "(details: " + count(list(parameter, "fieldExpression").size(), //$NON-NLS-1$ //$NON-NLS-2$
                "field expression") + ")"; //$NON-NLS-1$ //$NON-NLS-2$
        }
        return ""; //$NON-NLS-1$
    }

    static String groupFields(DataCompositionSchemaGroupTemplate binding)
    {
        List<String> values = new ArrayList<>();
        for (DataCompositionField field : binding.getGroupFields())
        {
            values.add(field == null || field.getValue() == null ? UNSET : field.getValue());
        }
        return String.join(", ", values); //$NON-NLS-1$
    }

    static String nameOf(DataCompositionSchemaTemplateDescription template)
    {
        return orUnset(template.getName());
    }

    static String orUnset(String value)
    {
        return value == null || value.isEmpty() ? UNSET : value;
    }

    static String count(int count, String noun)
    {
        return count + " " + noun + (count == 1 ? "" : "s"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    static Object feature(EObject object, String name)
    {
        if (object == null) return null;
        EStructuralFeature feature = object.eClass().getEStructuralFeature(name);
        return feature == null ? null : object.eGet(feature);
    }

    static String string(EObject object, String name)
    {
        Object value = feature(object, name);
        return value == null ? "" : value.toString(); //$NON-NLS-1$
    }

    private static List<?> list(EObject object, String name)
    {
        Object value = feature(object, name);
        return value instanceof List<?> ? (List<?>)value : Collections.emptyList();
    }

    static EObject asEObject(Object value)
    {
        return value instanceof EObject ? (EObject)value : null;
    }
}
