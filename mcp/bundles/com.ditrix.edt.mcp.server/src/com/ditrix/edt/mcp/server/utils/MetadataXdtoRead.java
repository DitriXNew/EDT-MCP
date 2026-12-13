/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.dt.mcore.ReferenceValue;
import com._1c.g5.v8.dt.mcore.StringValue;
import com._1c.g5.v8.dt.metadata.mdclass.XDTOPackage;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyRead.Rendered;
import com.google.gson.JsonArray;

/** Reads package references and namespace strings without accepting incomplete lists. */
final class MetadataXdtoRead
{
    private MetadataXdtoRead()
    {
    }

    /**
     * Renders a contained mcore Value list to the same JSON array of strings accepted on the wire.
     *
     * <h2>Why every giving-up branch here answers {@link Rendered#READ_FAILED} and not {@code null}</h2>
     * {@link MetadataPropertyRead#renderCurrent} has already asked {@code eGet}, and a property nobody set answered
     * {@code null} THERE, before this method was called. An empty list answers {@code []}, which is
     * a text. So by the time any branch below gives up, there IS a value: a non-empty list this
     * method could not turn into text. Handing that back as an absent rendering published a failure
     * as a fact about the model.
     * <p>
     * The path the branches actually cover in a live configuration is a {@code ReferenceValue}
     * pointing at an XDTO package that will not resolve. {@code EcoreUtil.resolve} swallows the
     * exception and hands back the proxy itself, whose {@code name} is unset - so the entry falls
     * out here with nothing read about which package it named.
     * <p>
     * The cost of calling that absence was paid one consumer further out. The comparison renderer
     * turns an absent value into an empty cell AND an empty {@code valueIdentity}, and two sides
     * whose entries both failed to resolve then carry the same empty identity - so
     * {@code ComparisonNodeRenderer.compare} finds one distinct value and reports SAME for two
     * lists that may name entirely different packages. {@link Rendered#READ_FAILED} is what makes that
     * row {@code UNDETERMINED} instead: not a claim that the sides differ, just the refusal to
     * claim they agree on something neither side was read for.
     *
     * @param value the feature's value, never {@code null}
     * @return the JSON array, or {@link Rendered#READ_FAILED} for a list that could not be read
     */
    static Rendered renderMcoreValueList(Object value)
    {
        if (!(value instanceof EList<?>))
        {
            return Rendered.READ_FAILED;
        }
        JsonArray rendered = new JsonArray();
        for (Object element : (EList<?>)value)
        {
            String entry = packageName(element);
            if (entry == null)
            {
                return Rendered.READ_FAILED;
            }
            rendered.add(entry);
        }
        return Rendered.array(rendered);
    }

    private static String packageName(Object element)
    {
        if (!(element instanceof ReferenceValue) && !(element instanceof StringValue))
        {
            return null;
        }
        Object value = featureValue((EObject)element, "value"); //$NON-NLS-1$
        if (element instanceof StringValue)
        {
            return value == null || value.toString().isEmpty() ? null : value.toString();
        }
        if (!(value instanceof XDTOPackage))
        {
            return null;
        }
        Object name = featureValue((EObject)value, "name"); //$NON-NLS-1$
        return name == null || name.toString().isEmpty() ? null : McoreValueListBuilder.XDTO_PREFIX + name;
    }

    private static Object featureValue(EObject element, String name)
    {
        EStructuralFeature feature = element.eClass().getEStructuralFeature(name);
        return feature == null ? null : MetadataPropertyRead.resolvingGet(element, feature);
    }
}
