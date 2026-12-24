/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata;

import org.eclipse.emf.common.util.EMap;
import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.mcore.TypeDescription;
import com.ditrix.edt.mcp.server.utils.MetadataLanguageUtils;
import com.ditrix.edt.mcp.server.utils.MetadataTypeLabels;
import com.ditrix.edt.mcp.server.utils.MetadataTypeLabels.TypeList;

/** Formats localized scalar metadata values and feature labels. */
final class MetadataScalarValues
{
    private MetadataScalarValues()
    {
    }

    protected static final String YES = "Yes"; //$NON-NLS-1$
    protected static final String NO = "No"; //$NON-NLS-1$
    /**
     * Gets synonym for the specified language with fallback.
     */
    static String getSynonym(EMap<String, String> synonymMap, String language)
    {
        return MetadataLanguageUtils.getSynonymForLanguage(synonymMap == null ? null : synonymMap.map(), language);
    }

    /**
     * Formats TypeDescription to a human-readable string.
     */
    static String formatType(TypeDescription typeDesc)
    {
        return formatType(typeDesc, TypeList.ALL);
    }

    static String formatType(TypeDescription typeDesc, TypeList view)
    {
        return MetadataTypeLabels.formatTypeDescription(typeDesc, view);
    }

    /**
     * Formats boolean value.
     */
    static String formatBoolean(boolean value)
    {
        return value ? YES : NO;
    }

    /**
     * Formats enum value - returns name or dash if null.
     */
    static String formatEnum(Object enumValue)
    {
        if (enumValue == null)
        {
            return AbstractMetadataFormatter.DASH;
        }
        return enumValue.toString();
    }

    /**
     * Format an EObject reference to a readable string.
     * Uses EObjectInspector for proper type detection.
     */
    static String formatEObjectReference(EObject eObj)
    {
        if (eObj == null)
        {
            return AbstractMetadataFormatter.DASH;
        }

        // Use EObjectInspector to format the reference
        return EObjectReferenceText.formatReference(eObj);
    }

    /**
     * Convert camelCase feature name to human-readable format.
     * e.g., "codeLength" -> "Code Length"
     */
    static String formatFeatureName(String name)
    {
        if (name == null || name.isEmpty())
        {
            return name;
        }
        StringBuilder sb = new StringBuilder();
        sb.append(Character.toUpperCase(name.charAt(0)));
        for (int i = 1; i < name.length(); i++)
        {
            char c = name.charAt(i);
            if (Character.isUpperCase(c))
            {
                sb.append(' ');
            }
            sb.append(c);
        }
        return sb.toString();
    }
}
