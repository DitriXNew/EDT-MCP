/**
 * Copyright (c) 2025 DitriX
 */
package com.ditrix.edt.mcp.server.utils;

import java.util.List;

import org.eclipse.emf.common.util.Enumerator;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;

/** Reflective feature reads used by structural form validation. */
final class FormValidationValues
{
    private FormValidationValues() { }

    private static final String FEATURE_NAME = "name"; //$NON-NLS-1$
    private static final String FEATURE_NAME_RU = "nameRu"; //$NON-NLS-1$

    /** An event names itself in either language; the first spelling it answers to labels it. */
    static String eventLabel(EObject event)
    {
        String name = nameOf(event);
        if (!name.isEmpty())
        {
            return name;
        }
        Object ru = value(event, FEATURE_NAME_RU);
        return ru instanceof String ? (String)ru : ""; //$NON-NLS-1$
    }

    static String enumName(Object literal)
    {
        return literal == null ? "" : String.valueOf(literal); //$NON-NLS-1$
    }

    static String nameOf(EObject object)
    {
        Object name = value(object, FEATURE_NAME);
        return name instanceof String ? (String)name : ""; //$NON-NLS-1$
    }

    /** The literal of an EEnum-valued feature, or {@code null} when it is absent or not an enum. */
    static String literalOf(EObject object, String featureName)
    {
        Object raw = value(object, featureName);
        return raw instanceof Enumerator ? ((Enumerator)raw).getLiteral() : null;
    }

    static Object value(EObject object, String featureName)
    {
        if (object == null)
        {
            return null;
        }
        EStructuralFeature feature = object.eClass().getEStructuralFeature(featureName);
        return feature == null ? null : object.eGet(feature);
    }

    @SuppressWarnings("unchecked")
    static List<EObject> list(EObject object, String featureName)
    {
        Object value = value(object, featureName);
        return value instanceof List ? (List<EObject>)value : List.of();
    }

    @SuppressWarnings("unchecked")
    static List<String> strings(EObject object, String featureName)
    {
        Object value = value(object, featureName);
        return value instanceof List ? (List<String>)value : List.of();
    }

    static EObject single(EObject object, String featureName)
    {
        Object value = value(object, featureName);
        return value instanceof EObject ? (EObject)value : null;
    }
}
