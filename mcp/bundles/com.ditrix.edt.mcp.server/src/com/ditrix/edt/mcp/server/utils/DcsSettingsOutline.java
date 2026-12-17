/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsReadFeatures.canonicalFeature;
import static com.ditrix.edt.mcp.server.utils.DcsReadFeatures.child;
import static com.ditrix.edt.mcp.server.utils.DcsReadSelectors.selector;

import java.util.List;

import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;

import com._1c.g5.v8.dt.dcs.model.core.DataCompositionAppearance;
import com._1c.g5.v8.dt.mcore.Value;

/** Renders settings containment trees and their writable values. */
final class DcsSettingsOutline
{
    private DcsSettingsOutline() {}

    static void appendContainedOutline(StringBuilder result, EObject object, String address,
        String language)
    {
        boolean hasContainment = false;
        for (EReference reference : object.eClass().getEAllContainments())
        {
            if (object.eIsSet(reference))
            {
                hasContainment = true;
                break;
            }
        }
        if (!hasContainment)
        {
            return;
        }
        result.append("## Contained structure\n\n"); //$NON-NLS-1$
        appendChildren(result, object, address, 0, language);
    }

    static void appendObjectOutline(StringBuilder result, EObject object, String address,
        int depth, String language)
    {
        indent(result, depth);
        if (DcsReadFeatures.isNestedDataSet(object))
        {
            result.append("- DataCompositionSchemaNestedDataSet — `").append(address) //$NON-NLS-1$
                .append("` — read-only; nested-data-set authoring is unsupported.\n"); //$NON-NLS-1$
            return;
        }
        result.append("- ").append(object.eClass().getName()).append(" — `").append(address) //$NON-NLS-1$ //$NON-NLS-2$
            .append("`\n"); //$NON-NLS-1$
        for (EAttribute attribute : object.eClass().getEAllAttributes())
        {
            if (!object.eIsSet(attribute))
            {
                continue;
            }
            indent(result, depth + 1);
            result.append("- ").append(attribute.getName()).append(": ") //$NON-NLS-1$ //$NON-NLS-2$
                .append(MarkdownUtils.escapeMarkdown(DcsReadPresentation.displayValue(object.eGet(attribute), language)))
                .append('\n');
        }
        appendChildren(result, object, address, depth + 1, language);
        appendWritableValue(result, object, address);
    }

    static void appendWritableValue(StringBuilder result, EObject object, String address)
    {
        com.google.gson.JsonElement body;
        if (object instanceof DataCompositionAppearance)
        {
            body = DcsAppearanceBody.appearanceBody((DataCompositionAppearance)object);
        }
        else if (object instanceof com._1c.g5.v8.dt.mcore.LineValue
            || object instanceof com._1c.g5.v8.dt.mcore.StandardPeriodValue)
        {
            body = DcsSettingsValues.valueSpec((Value)object);
        }
        else
        {
            body = null;
        }
        if (body != null) result.append("\nWritable value at `").append(address)
            .append("`:\n\n```json\n").append(body).append("\n```\n");
    }

    private static void appendChildren(StringBuilder result, EObject object, String address,
        int depth, String language)
    {
        for (EReference reference : object.eClass().getEAllContainments())
        {
            if (!object.eIsSet(reference))
            {
                continue;
            }
            Object value = object.eGet(reference);
            String feature = canonicalFeature(object, reference.getName());
            String featureAddress = child(address, feature);
            if (reference.isMany() && value instanceof List<?>)
            {
                List<?> children = (List<?>)value;
                indent(result, depth);
                result.append("- ").append(feature).append(" (").append(children.size()) //$NON-NLS-1$ //$NON-NLS-2$
                    .append(") — `").append(featureAddress).append("`\n"); //$NON-NLS-1$ //$NON-NLS-2$
                for (int i = 0; i < children.size(); i++)
                {
                    Object child = children.get(i);
                    if (child instanceof EObject)
                    {
                        String itemAddress = child(featureAddress,
                            selector(feature, object, (EObject)child, i));
                        appendObjectOutline(result, (EObject)child, itemAddress, depth + 1, language);
                    }
                }
            }
            else if (value instanceof EObject)
            {
                appendObjectOutline(result, (EObject)value, featureAddress, depth, language);
            }
        }
    }

    private static void indent(StringBuilder result, int depth)
    {
        for (int i = 0; i < depth; i++)
        {
            result.append("  "); //$NON-NLS-1$
        }
    }
}
