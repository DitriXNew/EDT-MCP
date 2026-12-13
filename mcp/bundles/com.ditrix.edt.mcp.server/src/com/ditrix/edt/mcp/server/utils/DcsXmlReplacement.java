/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;

/** Transfers the detached schema copy one structural feature at a time. */
final class DcsXmlReplacement
{
    private DcsXmlReplacement() { }

    static void replaceFeature(EObject target, EObject copied, EStructuralFeature feature)
    {
        if (feature.isMany())
        {
            replaceMany(target, copied, feature);
        }
        else if (copied.eIsSet(feature))
        {
            Object replacement = copied.eGet(feature);
            copied.eSet(feature, null);
            target.eSet(feature, replacement);
        }
        else
        {
            target.eUnset(feature);
        }
    }

    @SuppressWarnings("unchecked")
    private static void replaceMany(EObject target, EObject copied, EStructuralFeature feature)
    {
        EList<Object> targetValues = (EList<Object>)target.eGet(feature);
        List<Object> replacements = new ArrayList<>((List<Object>)copied.eGet(feature));
        ((List<?>)copied.eGet(feature)).clear();
        targetValues.clear();
        targetValues.addAll(replacements);
    }
}
