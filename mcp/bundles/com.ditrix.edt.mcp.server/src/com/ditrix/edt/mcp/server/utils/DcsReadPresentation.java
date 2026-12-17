/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsReadFeatures.asEObject;
import static com.ditrix.edt.mcp.server.utils.DcsReadFeatures.featureValue;
import static com.ditrix.edt.mcp.server.utils.DcsReadFeatures.stringFeature;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.dcs.model.core.LocalString;
import com._1c.g5.v8.dt.dcs.model.core.Presentation;

/** Formats names and scalar values using the selected presentation language. */
final class DcsReadPresentation
{
    private DcsReadPresentation() {}

    static String itemName(Object value, String language)
    {
        if (!(value instanceof EObject))
        {
            return displayValue(value, language);
        }
        EObject object = (EObject)value;
        String name = stringFeature(object, "name"); //$NON-NLS-1$
        if (!name.isEmpty())
        {
            return name;
        }
        name = stringFeature(object, "dataPath"); //$NON-NLS-1$
        if (!name.isEmpty())
        {
            return name;
        }
        name = presentationFeature(object, "presentation", language); //$NON-NLS-1$
        return name.isEmpty() ? "(unnamed)" : name; //$NON-NLS-1$
    }

    static String itemKind(Object value)
    {
        if (value instanceof EObject)
        {
            return ((EObject)value).eClass().getName();
        }
        return value == null ? "null" : value.getClass().getSimpleName(); //$NON-NLS-1$
    }

    static String presentationFeature(EObject owner, String featureName, String language)
    {
        EObject presentation = asEObject(featureValue(owner, featureName));
        if (presentation == null)
        {
            return ""; //$NON-NLS-1$
        }
        if (presentation instanceof Presentation typed)
        {
            return presentationText(typed, language);
        }
        String neutral = stringFeature(presentation, "value"); //$NON-NLS-1$
        EObject local = asEObject(featureValue(presentation, "localValue")); //$NON-NLS-1$
        Object content = featureValue(local, "content"); //$NON-NLS-1$
        Object map;
        if (content instanceof Map<?, ?>)
        {
            map = content;
        }
        else if (content instanceof EObject)
        {
            map = featureValue((EObject)content, "map"); //$NON-NLS-1$
        }
        else
        {
            map = null;
        }
        if (map instanceof Map<?, ?>)
        {
            String localized = localizedText((Map<?, ?>)map, language);
            if (!localized.isEmpty())
            {
                return localized;
            }
        }
        return neutral;
    }

    private static String presentationText(Presentation typed, String language)
    {
        LocalString localized = typed.getLocalValue();
        if (localized != null)
        {
            String value = MetadataLanguageUtils.getSynonymForLanguage(
                localized.getContent().map(), language);
            if (!value.isEmpty())
            {
                return value;
            }
        }
        return typed.getValue() == null ? "" : typed.getValue(); //$NON-NLS-1$
    }

    private static String localizedText(Map<?, ?> content, String language)
    {
        Map<String, String> localized = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : content.entrySet())
        {
            if (entry.getKey() != null && entry.getValue() != null)
            {
                localized.put(entry.getKey().toString(), entry.getValue().toString());
            }
        }
        return MetadataLanguageUtils.getSynonymForLanguage(localized, language);
    }

    static String displayValue(Object value, String language)
    {
        if (value == null)
        {
            return ""; //$NON-NLS-1$
        }
        if (value instanceof EObject)
        {
            EObject object = (EObject)value;
            String name = stringFeature(object, "name"); //$NON-NLS-1$
            if (!name.isEmpty())
            {
                return name;
            }
            String presentation = presentationFeature(object, "presentation", language); //$NON-NLS-1$
            return presentation.isEmpty() ? object.eClass().getName() : presentation;
        }
        if (value instanceof List<?>)
        {
            List<String> parts = new ArrayList<>();
            for (Object item : (List<?>)value)
            {
                parts.add(displayValue(item, language));
            }
            return String.join(", ", parts); //$NON-NLS-1$
        }
        return value.toString();
    }
}
