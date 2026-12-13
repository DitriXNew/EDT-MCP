/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.FormModelNames.*;

import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.Set;

import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;

/** Collects standard and custom names available for generated object fields. */
final class FormBindableAttributes
{
    private FormBindableAttributes()
    {
    }

    /**
     * Collects the owner's bindable sub-attribute names - the names a generated object form's field can
     * bind to via {@code Object.<name>}: its custom attributes (the {@code attributes} feature) and its
     * standard attributes ({@code getStandardAttributes()}). Fully reflective (by feature name / method),
     * so no extra compile dependency; best-effort (a name source that does not resolve is skipped).
     * Issue #208 (round 2 review).
     */
    static Set<String> collectBindableSubAttributeNames(EObject owner)
    {
        Set<String> names = new HashSet<>();
        addNamedElementNames(owner, FEATURE_ATTRIBUTES, names);
        addStandardAttributeNames(owner, names);
        // getStandardAttributes() returns an EMPTY list for a FRESH object (the standard attributes are
        // derived data not yet materialized in the create transaction), so back the bindable set with the
        // per-kind standard default attribute names - the same ones resolveObjectFields seeds - in BOTH
        // the English and Russian programmatic forms, so an explicit objectFields name validates for the
        // common kinds regardless of the configuration script variant. Issue #208 (round 2 review).
        String englishType = owner != null ? owner.eClass().getName() : null;
        if ("Document".equals(englishType)) //$NON-NLS-1$
        {
            names.add(EN_DOCUMENT_NUMBER);
            names.add(EN_DOCUMENT_DATE);
            names.add(RU_DOCUMENT_NUMBER);
            names.add(RU_DOCUMENT_DATE);
        }
        else if ("Catalog".equals(englishType)) //$NON-NLS-1$
        {
            names.add(EN_CATALOG_CODE);
            names.add(EN_CATALOG_DESCRIPTION);
            names.add(RU_CATALOG_CODE);
            names.add(RU_CATALOG_DESCRIPTION);
        }
        return names;
    }

    /** Adds the {@code name} of each element of the owner's {@code featureName} list (best-effort). */
    private static void addNamedElementNames(EObject owner, String featureName, Set<String> out)
    {
        EStructuralFeature feature = owner.eClass().getEStructuralFeature(featureName);
        if (feature == null || !(owner.eGet(feature) instanceof EList<?>))
        {
            return;
        }
        for (Object element : (EList<?>)owner.eGet(feature))
        {
            String name = namedElementName(element);
            if (name != null && !name.isEmpty())
            {
                out.add(name);
            }
        }
    }

    /** Adds the owner's standard-attribute names via the reflective {@code getStandardAttributes()}. */
    private static void addStandardAttributeNames(EObject owner, Set<String> out)
    {
        try
        {
            Method getter = owner.getClass().getMethod("getStandardAttributes"); //$NON-NLS-1$
            Object value = getter.invoke(owner);
            if (value instanceof Iterable<?>)
            {
                for (Object element : (Iterable<?>)value)
                {
                    String name = namedElementName(element);
                    if (name != null && !name.isEmpty())
                    {
                        out.add(name);
                    }
                }
            }
        }
        catch (ReflectiveOperationException e)
        {
            // No getStandardAttributes() on this owner type - the custom attributes alone are the
            // bindable set (best-effort, like the rest of the reflective form writer).
        }
    }

    /** The programmatic {@code name} of a model element, via its {@code name} EStructuralFeature. */
    private static String namedElementName(Object element)
    {
        return element instanceof EObject ? FormModelValues.stringFeature((EObject)element, FEATURE_NAME) : null;
    }
}
