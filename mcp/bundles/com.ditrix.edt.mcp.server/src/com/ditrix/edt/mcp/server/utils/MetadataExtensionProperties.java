/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;

import com.ditrix.edt.mcp.server.utils.MetadataPropertyIntrospector.PropertyInfo;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyIntrospector.ValueKind;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyRead.Rendered;

/** Merges form element properties and those on its extension, preserving precedence. */
final class MetadataExtensionProperties
{
    private MetadataExtensionProperties()
    {
    }

    /**
     * Shared body of the extInfo-aware {@link MetadataPropertyIntrospector#introspect(EObject, EClass)} /
     * {@link MetadataPropertyIntrospector#introspect(EObject, EObject)}: the direct properties of {@code element} followed by the
     * assignable features of {@code extInfoEClass} (DIRECT-precedence on a name collision), the latter
     * marked {@code onExtInfo}, their current value rendered from {@code extInfo} when it is non-null.
     */
    static List<PropertyInfo> introspectWithExtInfo(EObject element, EClass extInfoEClass,
        EObject extInfo)
    {
        List<PropertyInfo> result = MetadataPropertyIntrospector.introspect(element);
        if (extInfoEClass == null)
        {
            return result;
        }
        List<String> directNames = new ArrayList<>();
        for (PropertyInfo p : result)
        {
            directNames.add(p.name);
        }
        for (EStructuralFeature feature : extInfoEClass.getEAllStructuralFeatures())
        {
            if (!MetadataFeatureKinds.isAssignable(feature) || containsIgnoreCase(directNames, feature.getName()))
            {
                continue;
            }
            ValueKind kind = MetadataFeatureKinds.classify(feature);
            if (kind != null)
            {
                Rendered current = extInfo != null ? MetadataPropertyRead.renderCurrent(extInfo, feature, kind) : Rendered.ABSENT;
                result.add(new PropertyInfo(feature.getName(), kind, current.text, current.identity,
                    MetadataPropertyChoices.allowedValuesFor(extInfo, feature, kind), feature, true, current.failed, current.items));
            }
        }
        return result;
    }

    /** Whether {@code names} already contains {@code name}, case-insensitively (DIRECT-precedence check). */
    static boolean containsIgnoreCase(List<String> names, String name)
    {
        for (String existing : names)
        {
            if (existing.equalsIgnoreCase(name))
            {
                return true;
            }
        }
        return false;
    }
}
